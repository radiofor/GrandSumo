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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
data class SyncStatusToastData(
    val id: Long,
    val message: String,
    val isError: Boolean = false,
    val jumpTarget: Pair<String, Int>? = null,
    val jumpBanzukeBashoId: String? = null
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
                if (database.refreshImageInventory(force = false) > 0) {
                    _imageReloadTick.update { it + 1 }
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

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Do NOT wipe caches on TRIM_MEMORY_UI_HIDDEN (fires every time user glances at another app or locks screen).
        // Only shed memory under genuine system pressure so returning to the app stays instant.
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                clearLocalBitmapCache()
                database.trimMemoryCaches()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                clearLocalBitmapCache()
            }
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
            database.invalidateCaches(preserveImageInventory = !alsoClearImages)
        }
        if (alsoClearImages) {
            clearLocalBitmapCache()
            appScope.launch(Dispatchers.IO) {
                database.refreshImageInventory(force = true)
                _imageReloadTick.update { it + 1 }
            }
        }
        _dataRevision.update { it + 1 }
    }

    fun notifyImagesUpdated() {
        clearLocalBitmapCache()
        appScope.launch(Dispatchers.IO) {
            database.refreshImageInventory(force = true)
            _imageReloadTick.update { it + 1 }
        }
    }

    fun dismissStatusToast() {
        _syncState.update { it.copy(statusToast = null) }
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
     * suspends until completion (including awaiting any already-running sync) so PullToRefreshBox stops smoothly.
     */
    suspend fun runFastLiveRefresh() {
        if (!syncInFlight.compareAndSet(false, true)) {
            _syncState.first { !it.progress.busy }
            return
        }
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
        _syncState.update {
            it.copy(
                progress = SyncProgress(true, "最新データを確認中..."),
                statusToast = if (showErrors) null else it.statusToast
            )
        }
        var interimNotified = false
        try {
            val res = syncEngine.syncAllLatest(
                forceLiveCheck = forceLiveCheck,
                allowGitHubCooldown = allowGitHubCooldown,
                onProgress = { p ->
                    _syncState.update { it.copy(progress = p) }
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
                val newBanzukeBid = live.banzukeUpdatedBashoId?.takeIf { it.isNotBlank() }
                val jump = if (newBanzukeBid != null && !live.liveChanged) {
                    null
                } else {
                    live.bashoId.takeIf { it.isNotBlank() && live.dayParam > 0 }?.let { it to live.dayParam }
                }
                if (live.changed) {
                    val hasPatches = live.patchAppliedCount > 0
                    val hasBanzukeUpdate = newBanzukeBid != null
                    val needsFullCacheRefresh = hasPatches || hasBanzukeUpdate || live.awardsUpdated || live.rikishiInserted
                    if (needsFullCacheRefresh || !interimNotified || live.upsertedCount > 0) {
                        notifyDataUpdated(
                            alsoClearImages = hasPatches,
                            liveTorikumiOnly = !needsFullCacheRefresh,
                            alsoInvalidateBashos = live.insertedNewBasho || hasBanzukeUpdate
                        )
                    }
                    _syncState.update {
                        SyncUiState(
                            progress = SyncProgress(),
                            lastSyncEpochMs = syncedAt,
                            statusToast = SyncStatusToastData(
                                id = System.currentTimeMillis(),
                                message = live.message,
                                isError = false,
                                jumpTarget = jump,
                                jumpBanzukeBashoId = if (jump == null) newBanzukeBid else null
                            )
                        )
                    }
                } else {
                    _syncState.update {
                        it.copy(
                            progress = SyncProgress(),
                            lastSyncEpochMs = syncedAt
                        )
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                if (showErrors) {
                    _syncState.update {
                        it.copy(
                            progress = SyncProgress(),
                            statusToast = SyncStatusToastData(
                                id = System.currentTimeMillis(),
                                message = "更新失敗: ${err.message ?: "通信エラー"}",
                                isError = true
                            )
                        )
                    }
                }
            }
        } finally {
            _syncState.update { it.copy(progress = SyncProgress()) }
            syncInFlight.set(false)
        }
    }
}
