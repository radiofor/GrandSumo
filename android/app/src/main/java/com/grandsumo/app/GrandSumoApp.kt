package com.grandsumo.app

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.grandsumo.app.data.BootstrapProgress
import com.grandsumo.app.data.BootstrapStage
import com.grandsumo.app.data.LiveRefreshResult
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.SyncEngine
import com.grandsumo.app.data.SyncProgress
import com.grandsumo.app.ui.theme.clearLocalBitmapCache
import com.grandsumo.app.ui.theme.preloadLocalImages
import com.grandsumo.app.ui.theme.trimLocalBitmapCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@Immutable
data class BootstrapUiState(
    val progress: BootstrapProgress = BootstrapProgress(),
    val isPaused: Boolean = false,
    val errorMsg: String? = null,
    val hasDbReady: Boolean = false,
    val completed: Boolean = false
)

enum class SyncFeedbackKind {
    UPDATED,
    UP_TO_DATE,
    WARNING,
    ERROR
}

@Immutable
data class SyncStatusToastData(
    val id: Long,
    val message: String,
    val shortMessage: String = message,
    val kind: SyncFeedbackKind = SyncFeedbackKind.UPDATED,
    val isError: Boolean = (kind == SyncFeedbackKind.ERROR),
    val jumpTarget: Pair<String, Int>? = null,
    val jumpBanzukeBashoId: String? = null
)

@Immutable
data class SyncUiState(
    val progress: SyncProgress = SyncProgress(),
    val lastSyncEpochMs: Long = 0L,
    val lastCheckHadChanges: Boolean? = null,
    val lastOutcomeKind: SyncFeedbackKind? = null,
    val lastOutcomeMessage: String? = null,
    val statusToast: SyncStatusToastData? = null
)

class GrandSumoApp : Application() {

    lateinit var database: SumoDatabase
        private set

    lateinit var syncEngine: SyncEngine
        private set

    companion object {
        const val TAB_COUNT = 5
        const val MAX_TAB_STACK_DEPTH = 20
    }

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Unique per-process navigation session ID so process-death SavedInstanceState never collides with fresh stacks. */
    val navSessionId: String = UUID.randomUUID().toString()

    private var nextNavEntryId: Long = 1L

    fun allocateNavEntry(route: AppRoute): NavEntry = NavEntry(id = nextNavEntryId++, route = route)

    /** Active bottom/rail tab (0=Home, 1=Banzuke, 2=Torikumi, 3=Search, 4=Records), retained across config changes. */
    var activeNavTab by mutableIntStateOf(0)

    /** Direction hint for the latest route change so bounded-depth pushes always animate as push. */
    var lastNavTransition by mutableStateOf(NavTransitionDir.TAB_SWITCH)

    /** Independent per-tab back stacks (tabs 1..4 are lazily seeded on first visit). */
    val tabBackStacks: List<SnapshotStateList<NavEntry>> = List(TAB_COUNT) { idx ->
        if (idx == 0) mutableStateListOf(allocateNavEntry(AppRoute.Home))
        else mutableStateListOf()
    }

    /** Live in-screen basho/day/div state keyed by NavEntry.id for exact dedup & A->B->A ping-pong folding. */
    val navLiveContexts = HashMap<Long, NavLiveContext>()

    private val _dataRevision = MutableStateFlow(0)
    val dataRevision: StateFlow<Int> = _dataRevision.asStateFlow()

    private val _imageReloadTick = MutableStateFlow(0)
    val imageReloadTick: StateFlow<Int> = _imageReloadTick.asStateFlow()

    private val _syncState = MutableStateFlow(SyncUiState())
    val syncState: StateFlow<SyncUiState> = _syncState.asStateFlow()

    private val _bootstrapState = MutableStateFlow(BootstrapUiState())
    val bootstrapState: StateFlow<BootstrapUiState> = _bootstrapState.asStateFlow()
    private val bootstrapGen = AtomicLong(0L)
    private var bootstrapInitJob: Job? = null
    private var bootstrapJob: Job? = null
    private var bootstrapInitialized = false

    private val syncInFlight = AtomicBoolean(false)
    private val manualFeedbackRequested = AtomicBoolean(false)
    private val launchSyncTriggered = AtomicBoolean(false)
    private var toastDismissJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        database = SumoDatabase(applicationContext)
        syncEngine = SyncEngine(applicationContext, database)
        // Load SharedPreferences off Main Thread so Application.onCreate() never blocks TTID on disk I/O
        appScope.launch(Dispatchers.IO) {
            val summary = runCatching { syncEngine.getLastCheckSummary() }.getOrNull()
            if (summary != null && summary.checkedAtMs > 0L) {
                val initKind = when {
                    summary.hadChanges -> SyncFeedbackKind.UPDATED
                    summary.statusMessage.contains("失敗") || summary.statusMessage.contains("エラー") -> SyncFeedbackKind.WARNING
                    else -> SyncFeedbackKind.UP_TO_DATE
                }
                _syncState.update { st ->
                    if (st.lastSyncEpochMs == 0L) {
                        st.copy(
                            lastSyncEpochMs = summary.checkedAtMs,
                            lastCheckHadChanges = summary.hadChanges,
                            lastOutcomeKind = initKind,
                            lastOutcomeMessage = summary.statusMessage.ifBlank { null }
                        )
                    } else st
                }
            }
        }
        // Stage 1 (Frame-0 critical path): load Home hero digest & pre-decode its visible portraits into RAM
        // FIRST, then run the 3,945-file image directory walk in Stage 2 so flash I/O never stalls top cards!
        if (database.hasAllInitialDataQuick()) {
            appScope.launch(Dispatchers.IO) {
                runCatching {
                    val latest = database.getLatestBashoId()
                    if (!latest.isNullOrBlank()) {
                        val digest = database.getHomeBashoDigest(latest)
                        if (digest != null) {
                            val heroPaths = buildList(12) {
                                digest.championThumbPath?.takeIf { it.isNotBlank() }?.let { add(it) }
                                digest.sanyakuList.forEach { s ->
                                    s.thumbLocalPath?.takeIf { it.isNotBlank() }?.let { add(it) }
                                }
                            }.distinct()
                            preloadLocalImages(database, heroPaths, maxDecodePx = 180)
                        }
                    }
                }
                if (database.hasImagesReadyQuick()) {
                    if (database.refreshImageInventory(force = false) > 0) {
                        _imageReloadTick.update { it + 1 }
                    }
                }
            }
        } else if (database.hasImagesReadyQuick()) {
            appScope.launch(Dispatchers.IO) {
                if (database.refreshImageInventory(force = false) > 0) {
                    _imageReloadTick.update { it + 1 }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Do NOT wipe caches on TRIM_MEMORY_UI_HIDDEN; on routine TRIM_MEMORY_BACKGROUND keep hottest ~4 MB
        // of decoded thumbnails warm so returning to the app renders Home & Banzuke portraits instantaneously.
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                clearLocalBitmapCache()
                database.trimMemoryCaches()
            }
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                clearLocalBitmapCache()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                trimLocalBitmapCache(4 * 1024)
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        clearLocalBitmapCache()
        database.trimMemoryCaches()
    }

    fun notifyDataUpdated(
        alsoClearImages: Boolean = false,
        liveTorikumiOnly: Boolean = false,
        alsoInvalidateBashos: Boolean = false,
        inventoryAlreadyRefreshed: Boolean = false
    ) {
        if (liveTorikumiOnly && !alsoClearImages) {
            database.invalidateLiveTorikumiCaches(alsoInvalidateBashos = alsoInvalidateBashos)
        } else {
            // Always preserve existingImagesSet synchronously so portraits never flash blank while IO re-scans imagesDir
            database.invalidateCaches(preserveImageInventory = true)
        }
        if (alsoClearImages) {
            if (inventoryAlreadyRefreshed) {
                // SyncEngine already ran refreshImageInventory(force=true) and clearLocalBitmapCache()
                _imageReloadTick.update { it + 1 }
            } else {
                clearLocalBitmapCache()
                appScope.launch(Dispatchers.IO) {
                    database.refreshImageInventory(force = true)
                    _imageReloadTick.update { it + 1 }
                }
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
        toastDismissJob?.cancel()
        toastDismissJob = null
        _syncState.update { it.copy(statusToast = null) }
    }

    private fun scheduleToastAutoDismiss(toastId: Long, kind: SyncFeedbackKind) {
        toastDismissJob?.cancel()
        val durationMs = when (kind) {
            SyncFeedbackKind.UP_TO_DATE -> 3_400L
            SyncFeedbackKind.UPDATED -> 4_200L
            SyncFeedbackKind.WARNING, SyncFeedbackKind.ERROR -> 6_500L
        }
        toastDismissJob = appScope.launch {
            delay(durationMs)
            _syncState.update { st ->
                if (st.statusToast?.id == toastId) st.copy(statusToast = null) else st
            }
        }
    }

    private fun buildShortSyncLabel(live: LiveRefreshResult, newBanzukeBid: String?): String = when {
        live.patchAppliedCount > 0 && live.healedImagesCount > 0 ->
            "更新${live.patchAppliedCount}・画像${live.healedImagesCount}枚"
        live.patchAppliedCount > 0 && !live.liveChanged ->
            "パッチ${live.patchAppliedCount}件反映"
        live.healedImagesCount > 0 && !live.liveChanged ->
            "画像${live.healedImagesCount}枚補完"
        !newBanzukeBid.isNullOrBlank() ->
            "新番付を反映"
        live.upsertedCount > 0 ->
            "取組${live.upsertedCount}番更新"
        live.awardsUpdated ->
            "優勝・三賞を更新"
        else ->
            "最新データを反映"
    }

    fun startUnifiedRefresh() {
        if (!syncInFlight.compareAndSet(false, true)) {
            // If cold-launch auto-sync is already running, promote it so completion ALWAYS shows feedback!
            manualFeedbackRequested.set(true)
            return
        }
        manualFeedbackRequested.set(true)
        _syncState.update {
            it.copy(
                progress = SyncProgress(true, "最新データを確認中..."),
                statusToast = null
            )
        }
        appScope.launch {
            runRefreshLocked(
                forceLiveCheck = true,
                allowGitHubCooldown = false,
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
            manualFeedbackRequested.set(true)
            _syncState.first { !it.progress.busy }
            return
        }
        manualFeedbackRequested.set(true)
        _syncState.update {
            it.copy(
                progress = SyncProgress(true, "最新データを確認中..."),
                statusToast = null
            )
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
            _syncState.update {
                it.copy(progress = SyncProgress(true, "最新データを確認中..."))
            }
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
                val effectiveShowErrors = showErrors || manualFeedbackRequested.getAndSet(false)
                val syncedAt = syncEngine.getLastSyncCompletedEpochMs()
                val newBanzukeBid = live.banzukeUpdatedBashoId?.takeIf { it.isNotBlank() }
                // Only attach Torikumi jump target when live bouts actually changed (not on patch/image-only heals)
                val jump = if (!live.liveChanged) {
                    null
                } else {
                    live.bashoId.takeIf { it.isNotBlank() && live.dayParam > 0 }?.let { it to live.dayParam }
                }
                val hasPatches = live.patchAppliedCount > 0
                val hasHealedImages = live.healedImagesCount > 0
                val hasBanzukeUpdate = newBanzukeBid != null
                if (live.changed) {
                    val needsFullCacheRefresh = hasPatches || hasHealedImages || hasBanzukeUpdate || live.awardsUpdated || live.rikishiInserted
                    if (needsFullCacheRefresh || !interimNotified || live.upsertedCount > 0) {
                        notifyDataUpdated(
                            alsoClearImages = hasPatches || hasHealedImages,
                            liveTorikumiOnly = !needsFullCacheRefresh,
                            alsoInvalidateBashos = live.insertedNewBasho || hasBanzukeUpdate,
                            inventoryAlreadyRefreshed = hasPatches || hasHealedImages
                        )
                    }
                    val toastId = System.currentTimeMillis()
                    val kind = if (live.cloudWarning != null && !hasPatches && !hasHealedImages) {
                        SyncFeedbackKind.WARNING
                    } else {
                        SyncFeedbackKind.UPDATED
                    }
                    val fullMsg = if (live.cloudWarning != null && !hasPatches) {
                        "${live.message}（${live.cloudWarning}）"
                    } else {
                        live.message
                    }
                    _syncState.update {
                        SyncUiState(
                            progress = SyncProgress(),
                            lastSyncEpochMs = syncedAt,
                            lastCheckHadChanges = true,
                            lastOutcomeKind = kind,
                            lastOutcomeMessage = fullMsg,
                            statusToast = SyncStatusToastData(
                                id = toastId,
                                message = fullMsg,
                                shortMessage = buildShortSyncLabel(live, newBanzukeBid),
                                kind = kind,
                                isError = false,
                                jumpTarget = jump,
                                jumpBanzukeBashoId = if (jump == null) newBanzukeBid else null
                            )
                        )
                    }
                    scheduleToastAutoDismiss(toastId, kind)
                } else if (live.cloudWarning != null && effectiveShowErrors) {
                    val toastId = System.currentTimeMillis()
                    syncEngine.recordSyncCheckLog(
                        kind = "warning",
                        title = "クラウド通信失敗（ネットワーク問題）",
                        details = listOf(live.cloudWarning),
                        hadChanges = false,
                        statusMessage = live.cloudWarning
                    )
                    val loggedAt = syncEngine.getLastSyncCompletedEpochMs()
                    _syncState.update {
                        SyncUiState(
                            progress = SyncProgress(),
                            lastSyncEpochMs = loggedAt,
                            lastCheckHadChanges = false,
                            lastOutcomeKind = SyncFeedbackKind.WARNING,
                            lastOutcomeMessage = live.cloudWarning,
                            statusToast = SyncStatusToastData(
                                id = toastId,
                                message = live.cloudWarning,
                                shortMessage = "クラウド通信失敗",
                                kind = SyncFeedbackKind.WARNING,
                                isError = false
                            )
                        )
                    }
                    scheduleToastAutoDismiss(toastId, SyncFeedbackKind.WARNING)
                } else if (effectiveShowErrors) {
                    val toastId = System.currentTimeMillis()
                    syncEngine.recordSyncCheckLog(
                        kind = "up_to_date",
                        title = "確認成功（更新内容なし）",
                        details = listOf("クラウド・取組ともに最新状態です"),
                        hadChanges = false,
                        statusMessage = "確認成功（更新内容なし・最新状態です）"
                    )
                    val loggedAt = syncEngine.getLastSyncCompletedEpochMs()
                    _syncState.update {
                        SyncUiState(
                            progress = SyncProgress(),
                            lastSyncEpochMs = loggedAt,
                            lastCheckHadChanges = false,
                            lastOutcomeKind = SyncFeedbackKind.UP_TO_DATE,
                            lastOutcomeMessage = "確認成功（更新内容なし・最新状態です）",
                            statusToast = SyncStatusToastData(
                                id = toastId,
                                message = "確認成功（更新内容なし・最新状態です）",
                                shortMessage = "最新・更新なし",
                                kind = SyncFeedbackKind.UP_TO_DATE,
                                isError = false
                            )
                        )
                    }
                    scheduleToastAutoDismiss(toastId, SyncFeedbackKind.UP_TO_DATE)
                } else {
                    val bgKind = if (live.cloudWarning != null) SyncFeedbackKind.WARNING else SyncFeedbackKind.UP_TO_DATE
                    if (live.cloudWarning != null) {
                        syncEngine.recordSyncCheckLog(
                            kind = "warning",
                            title = "クラウド通信失敗（ネットワーク問題）",
                            details = listOf(live.cloudWarning),
                            hadChanges = false,
                            statusMessage = live.cloudWarning
                        )
                    }
                    _syncState.update {
                        it.copy(
                            progress = SyncProgress(),
                            lastSyncEpochMs = syncedAt,
                            lastCheckHadChanges = false,
                            lastOutcomeKind = bgKind,
                            lastOutcomeMessage = live.cloudWarning ?: "確認成功（更新内容なし・最新状態です）"
                        )
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val effectiveShowErrors = showErrors || manualFeedbackRequested.getAndSet(false)
                val brief = syncEngine.formatNetworkFailureDetail(err)
                val errMsg = "更新失敗（ネットワーク問題）: $brief"
                syncEngine.recordSyncCheckLog(
                    kind = "error",
                    title = "更新失敗（ネットワーク問題）",
                    details = listOf(brief, "ネットワーク接続や回線状況をご確認のうえ再試行してください"),
                    hadChanges = false,
                    statusMessage = errMsg
                )
                val loggedAt = syncEngine.getLastSyncCompletedEpochMs()
                if (effectiveShowErrors) {
                    val toastId = System.currentTimeMillis()
                    _syncState.update {
                        it.copy(
                            progress = SyncProgress(),
                            lastSyncEpochMs = loggedAt,
                            lastCheckHadChanges = false,
                            lastOutcomeKind = SyncFeedbackKind.ERROR,
                            lastOutcomeMessage = errMsg,
                            statusToast = SyncStatusToastData(
                                id = toastId,
                                message = errMsg,
                                shortMessage = "通信失敗・再試行",
                                kind = SyncFeedbackKind.ERROR,
                                isError = true
                            )
                        )
                    }
                    scheduleToastAutoDismiss(toastId, SyncFeedbackKind.ERROR)
                } else {
                    _syncState.update {
                        it.copy(
                            progress = SyncProgress(),
                            lastSyncEpochMs = loggedAt,
                            lastCheckHadChanges = false,
                            lastOutcomeKind = SyncFeedbackKind.ERROR,
                            lastOutcomeMessage = errMsg
                        )
                    }
                }
            }
        } finally {
            manualFeedbackRequested.set(false)
            _syncState.update { it.copy(progress = SyncProgress()) }
            syncInFlight.set(false)
        }
    }

    /** Resets process-scoped bootstrap state when DB/image validation later fails and re-acquisition is needed. */
    fun resetBootstrapForReacquire() {
        bootstrapGen.incrementAndGet()
        bootstrapInitJob?.cancel()
        bootstrapInitJob = null
        bootstrapJob?.cancel()
        bootstrapJob = null
        bootstrapInitialized = false
        _bootstrapState.value = BootstrapUiState()
    }

    /** Starts first-launch DB + images bootstrap inside appScope so Activity rotation never interrupts extraction. */
    fun ensureBootstrapStarted() {
        val cur = _bootstrapState.value
        if (cur.completed || cur.isPaused || cur.errorMsg != null) return
        if (bootstrapJob?.isActive == true || bootstrapInitJob?.isActive == true) return
        val gen = bootstrapGen.incrementAndGet()
        if (!bootstrapInitialized) {
            bootstrapInitialized = true
            bootstrapInitJob = appScope.launch {
                val initial = withContext(Dispatchers.IO) { syncEngine.peekPartialBootstrapState() }
                if (bootstrapGen.get() != gen) return@launch
                _bootstrapState.value = BootstrapUiState(
                    progress = BootstrapProgress(
                        stage = BootstrapStage.Checking,
                        message = if (initial.third) "画像パック情報を確認中..." else "最新のデータ情報を確認中...",
                        fraction = if (initial.first > 0L && initial.second > 0L) {
                            (initial.first.toFloat() / initial.second.toFloat()).coerceIn(0f, 0.99f)
                        } else {
                            null
                        },
                        downloadedBytes = initial.first,
                        totalBytes = initial.second,
                        resumedFromBytes = initial.first
                    ),
                    hasDbReady = initial.third
                )
                launchBootstrapJob(gen)
            }
        } else {
            launchBootstrapJob(gen)
        }
    }

    fun pauseBootstrap() {
        val gen = bootstrapGen.incrementAndGet()
        bootstrapInitJob?.cancel()
        bootstrapInitJob = null
        bootstrapJob?.cancel()
        bootstrapJob = null
        _bootstrapState.update { st ->
            st.copy(
                isPaused = true,
                errorMsg = null,
                progress = st.progress.copy(
                    stage = BootstrapStage.Paused,
                    message = "ダウンロードを一時停止しました",
                    speedBytesPerSec = 0L
                )
            )
        }
        appScope.launch {
            val (saved, total, hasDb) = withContext(Dispatchers.IO) { syncEngine.peekPartialBootstrapState() }
            if (bootstrapGen.get() != gen) return@launch
            _bootstrapState.update { st ->
                val frac = if (total > 0L && saved > 0L) (saved.toFloat() / total.toFloat()).coerceIn(0f, 1f) else st.progress.fraction
                st.copy(
                    isPaused = true,
                    errorMsg = null,
                    hasDbReady = hasDb,
                    progress = st.progress.copy(
                        stage = BootstrapStage.Paused,
                        message = "ダウンロードを一時停止しました",
                        fraction = frac,
                        downloadedBytes = saved.coerceAtLeast(st.progress.downloadedBytes),
                        totalBytes = total.coerceAtLeast(st.progress.totalBytes),
                        speedBytesPerSec = 0L
                    )
                )
            }
        }
    }

    fun resumeOrRetryBootstrap() {
        if (_bootstrapState.value.completed) return
        val gen = bootstrapGen.incrementAndGet()
        bootstrapInitJob?.cancel()
        bootstrapInitJob = null
        bootstrapJob?.cancel()
        bootstrapJob = null
        bootstrapInitialized = true
        _bootstrapState.update { it.copy(isPaused = false, errorMsg = null) }
        launchBootstrapJob(gen)
    }

    private fun launchBootstrapJob(gen: Long) {
        if (bootstrapGen.get() != gen || bootstrapJob?.isActive == true) return
        bootstrapJob = appScope.launch {
            if (bootstrapGen.get() != gen) return@launch
            _bootstrapState.update { it.copy(isPaused = false, errorMsg = null) }
            try {
                val res = syncEngine.initializeAllInitialData { p ->
                    if (bootstrapGen.get() != gen) return@initializeAllInitialData
                    _bootstrapState.update { st ->
                        if (bootstrapGen.get() != gen) return@update st
                        val hasDb = when (p.stage) {
                            BootstrapStage.DownloadingDb,
                            BootstrapStage.VerifyingDb,
                            BootstrapStage.ExtractingDb,
                            BootstrapStage.ValidatingDb -> false
                            BootstrapStage.DownloadingImages,
                            BootstrapStage.VerifyingImages,
                            BootstrapStage.ExtractingImages,
                            BootstrapStage.Ready -> true
                            else -> st.hasDbReady
                        }
                        st.copy(progress = p, hasDbReady = hasDb)
                    }
                }
                if (bootstrapGen.get() != gen) return@launch
                res.onSuccess {
                    val ready = withContext(Dispatchers.IO) {
                        database.isReady() && database.hasImagesReadyQuick()
                    }
                    if (bootstrapGen.get() != gen) return@launch
                    if (ready) {
                        notifyImagesUpdated()
                        _bootstrapState.update { it.copy(completed = true, hasDbReady = true, errorMsg = null) }
                    } else {
                        _bootstrapState.update {
                            it.copy(errorMsg = "データの完全性検証に失敗しました。再試行してください。")
                        }
                    }
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    if (bootstrapGen.get() != gen) return@launch
                    val (saved, total, hasDb) = withContext(Dispatchers.IO) { syncEngine.peekPartialBootstrapState() }
                    if (bootstrapGen.get() != gen) return@launch
                    _bootstrapState.update { st ->
                        st.copy(
                            hasDbReady = hasDb,
                            progress = st.progress.copy(
                                downloadedBytes = saved,
                                totalBytes = total.coerceAtLeast(st.progress.totalBytes),
                                speedBytesPerSec = 0L
                            ),
                            errorMsg = friendlyBootstrapError(err)
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    private fun friendlyBootstrapError(err: Throwable): String {
        val raw = err.message.orEmpty()
        return when {
            err is java.net.UnknownHostException || raw.contains("Unable to resolve host", ignoreCase = true) ->
                "ネットワークに接続できません。Wi-Fiまたはモバイル通信を確認してください。"
            err is java.net.SocketTimeoutException || raw.contains("timed out", ignoreCase = true) ->
                "通信がタイムアウトしました。電波状況の良い場所で再試行してください。"
            raw.isNotBlank() -> raw
            else -> "データの初期化に失敗しました。再試行してください。"
        }
    }
}
