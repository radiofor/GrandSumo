package com.grandsumo.app

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateListOf
import com.grandsumo.app.data.LiveRefreshResult
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.SyncEngine
import com.grandsumo.app.data.SyncProgress
import com.grandsumo.app.ui.theme.clearLocalBitmapCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
data class SyncStatusToastData(
    val id: Long,
    val message: String,
    val isError: Boolean = false,
    val jumpTarget: Pair<String, Int>? = null
)

@Immutable
data class SyncUiState(
    val progress: SyncProgress = SyncProgress(),
    val lastSyncEpochMs: Long = 0L,
    val statusToast: SyncStatusToastData? = null
)

class GrandSumoApp : Application() {

    lateinit var database: SumoDatabase
        private set

    lateinit var syncEngine: SyncEngine
        private set

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Navigation back stack retained across Activity configuration changes. */
    val navBackStack = mutableStateListOf<AppRoute>(AppRoute.Home)

    private val _dataRevision = MutableStateFlow(0)
    val dataRevision: StateFlow<Int> = _dataRevision.asStateFlow()

    private val _imageReloadTick = MutableStateFlow(0)
    val imageReloadTick: StateFlow<Int> = _imageReloadTick.asStateFlow()

    private val _syncState = MutableStateFlow(SyncUiState())
    val syncState: StateFlow<SyncUiState> = _syncState.asStateFlow()

    private val syncInFlight = AtomicBoolean(false)
    private val launchSyncTriggered = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        database = SumoDatabase(applicationContext)
        syncEngine = SyncEngine(applicationContext, database)
        _syncState.value = SyncUiState(lastSyncEpochMs = syncEngine.getLastSyncCompletedEpochMs())
        if (database.hasImagesReadyQuick()) {
            appScope.launch(Dispatchers.IO) {
                if (database.refreshImageInventory() > 0) {
                    _imageReloadTick.value += 1
                }
                if (database.hasAllInitialDataQuick()) {
                    runCatching {
                        val latest = database.getLatestBashoId()
                        if (!latest.isNullOrBlank()) {
                            database.getHomeBashoDigest(latest)
                        }
                    }
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            clearLocalBitmapCache()
            database.trimMemoryCaches()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        clearLocalBitmapCache()
        database.trimMemoryCaches()
    }

    fun notifyDataUpdated(alsoClearImages: Boolean = false, liveTorikumiOnly: Boolean = false, alsoInvalidateBashos: Boolean = false) {
        if (liveTorikumiOnly && !alsoClearImages) {
            database.invalidateLiveTorikumiCaches(alsoInvalidateBashos = alsoInvalidateBashos)
        } else {
            database.invalidateCaches()
        }
        if (alsoClearImages) {
            clearLocalBitmapCache()
            _imageReloadTick.value += 1
        }
        _dataRevision.value += 1
    }

    fun notifyImagesUpdated() {
        clearLocalBitmapCache()
        appScope.launch(Dispatchers.IO) {
            database.refreshImageInventory()
            _imageReloadTick.value += 1
        }
    }

    fun dismissStatusToast() {
        _syncState.value = _syncState.value.copy(statusToast = null)
    }

    fun startUnifiedRefresh() {
        if (!syncInFlight.compareAndSet(false, true)) return
        appScope.launch {
            runRefreshLocked(
                forceLiveCheck = true,
                allowGitHubCooldown = true,
                showErrors = true
            )
        }
    }

    /**
     * Fast live refresh intended for Torikumi Pull-to-Refresh:
     * suspends until completion so PullToRefreshBox stops spinning at the exact finish time.
     */
    suspend fun runFastLiveRefresh() {
        if (!syncInFlight.compareAndSet(false, true)) return
        runRefreshLocked(
            forceLiveCheck = true,
            allowGitHubCooldown = true,
            showErrors = true
        )
    }

    /**
     * Runs once per cold launch in the background:
     *  1. Checks & applies GitHub incremental patches (parallel with SumoDB when both due)
     *  2. Checks SumoDB live match-day results (smart-cooldown gated)
     *  3. Updates the Home header last-sync timestamp without shifting layout or showing modal popups.
     */
    fun startLaunchAutoSyncIfNeeded() {
        if (!launchSyncTriggered.compareAndSet(false, true)) return
        appScope.launch {
            delay(600L)
            if (!syncInFlight.compareAndSet(false, true)) return@launch
            runRefreshLocked(
                forceLiveCheck = false,
                allowGitHubCooldown = false,
                showErrors = false
            )
        }
    }

    private suspend fun runRefreshLocked(
        forceLiveCheck: Boolean,
        allowGitHubCooldown: Boolean,
        showErrors: Boolean
    ) {
        _syncState.value = _syncState.value.copy(
            progress = SyncProgress(true, "最新データを確認中..."),
            statusToast = if (showErrors) null else _syncState.value.statusToast
        )
        var interimNotified = false
        try {
            val res = syncEngine.syncAllLatest(
                forceLiveCheck = forceLiveCheck,
                allowGitHubCooldown = allowGitHubCooldown,
                onProgress = { p ->
                    _syncState.value = _syncState.value.copy(progress = p)
                },
                onInterimLiveUpdated = { insertedNewBasho ->
                    interimNotified = true
                    appScope.launch {
                        notifyDataUpdated(
                            alsoClearImages = false,
                            liveTorikumiOnly = true,
                            alsoInvalidateBashos = insertedNewBasho
                        )
                    }
                }
            )
            res.onSuccess { live ->
                val syncedAt = syncEngine.getLastSyncCompletedEpochMs()
                val jump = live.bashoId.takeIf { it.isNotBlank() }?.let { it to live.dayParam }
                if (live.changed) {
                    val hasPatches = live.patchAppliedCount > 0
                    if (hasPatches || !interimNotified || live.upsertedCount > 0) {
                        notifyDataUpdated(
                            alsoClearImages = hasPatches,
                            liveTorikumiOnly = !hasPatches,
                            alsoInvalidateBashos = live.insertedNewBasho
                        )
                    }
                    _syncState.value = SyncUiState(
                        progress = SyncProgress(),
                        lastSyncEpochMs = syncedAt,
                        statusToast = SyncStatusToastData(
                            id = System.currentTimeMillis(),
                            message = live.message,
                            isError = false,
                            jumpTarget = jump
                        )
                    )
                } else {
                    _syncState.value = _syncState.value.copy(
                        progress = SyncProgress(),
                        lastSyncEpochMs = syncedAt
                    )
                }
            }.onFailure { err ->
                if (showErrors) {
                    _syncState.value = _syncState.value.copy(
                        progress = SyncProgress(),
                        statusToast = SyncStatusToastData(
                            id = System.currentTimeMillis(),
                            message = "更新失敗: ${err.message ?: "通信エラー"}",
                            isError = true
                        )
                    )
                }
            }
        } finally {
            _syncState.value = _syncState.value.copy(progress = SyncProgress())
            syncInFlight.set(false)
        }
    }
}
