package com.grandsumo.app

import android.app.Application
import android.content.ComponentCallbacks2
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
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
        const val DAILY_SYNC_HOUR = 23
        const val DAILY_SYNC_MINUTE = 55
        private const val DAILY_SYNC_SECOND = 5
        private val RETRY_BACKOFF_DELAYS_MS = longArrayOf(
            2L * 60_000L,
            10L * 60_000L,
            30L * 60_000L
        )
        private const val RESUME_RETRY_COOLDOWN_MS = 5L * 60_000L
        private const val RESUME_MATCH_DAY_INTERVAL_MS = 30L * 60_000L
        private const val RESUME_REGULAR_INTERVAL_MS = 6L * 60L * 60_000L
        private const val NETWORK_RECOVERY_DEBOUNCE_MS = 2_000L
        private const val NETWORK_RECOVERY_MIN_GAP_MS = 15_000L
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
    private val inFlightAllowedCooldown = AtomicBoolean(false)
    private val pendingFullRefresh = AtomicBoolean(false)
    private var activeSyncJob: Job? = null
    private val manualFeedbackRequested = AtomicBoolean(false)
    private val launchSyncTriggered = AtomicBoolean(false)
    private val launchSyncAttempted = AtomicBoolean(false)
    private var toastDismissJob: Job? = null

    // Foreground daily 23:55 scheduler, resume catch-up, and failure self-healing state
    private val foregroundOwners = LinkedHashSet<Int>()
    private val isAppInForeground: Boolean get() = foregroundOwners.isNotEmpty()
    @Volatile private var lastSuccessfulFullSyncEpochMs = 0L
    @Volatile private var lastSuccessfulFullSyncLoaded = false
    @Volatile private var lastSyncAttemptEpochMs = 0L
    @Volatile private var lastNetworkRecoveryTriggerMs = 0L
    @Volatile private var lastFailedNetworkHandle: Long? = null
    private var networkRecoveryBaselineHandle: Long? = null
    private var networkRecoverySawLoss = false
    @Volatile private var pendingAutoRetry = false
    @Volatile private var pendingNetworkRecoveryRetry = false
    @Volatile private var autoRetryCount = 0
    private var daily2355SchedulerJob: Job? = null
    private var retryBackoffJob: Job? = null
    private var resumeCheckJob: Job? = null
    private var networkDebounceJob: Job? = null
    private var registeredNetworkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        database = SumoDatabase(applicationContext)
        syncEngine = SyncEngine(applicationContext, database)
        // Load SharedPreferences off Main Thread so Application.onCreate() never blocks TTID on disk I/O
        appScope.launch {
            val (summary, lastOkMs) = withContext(Dispatchers.IO) {
                val s = runCatching { syncEngine.getLastCheckSummary() }.getOrNull()
                val ok = runCatching { syncEngine.getLastSuccessfulFullSyncEpochMs() }.getOrDefault(0L)
                s to ok
            }
            if (lastOkMs > lastSuccessfulFullSyncEpochMs) {
                lastSuccessfulFullSyncEpochMs = lastOkMs
            }
            lastSuccessfulFullSyncLoaded = true
            if (summary != null && summary.checkedAtMs > 0L) {
                val initKind = when (summary.outcomeKind) {
                    "updated" -> SyncFeedbackKind.UPDATED
                    "up_to_date" -> SyncFeedbackKind.UP_TO_DATE
                    "warning" -> SyncFeedbackKind.WARNING
                    "error" -> SyncFeedbackKind.ERROR
                    else -> when {
                        summary.hadChanges -> SyncFeedbackKind.UPDATED
                        summary.statusMessage.contains("クラウド") && summary.statusMessage.contains("失敗") -> SyncFeedbackKind.WARNING
                        summary.statusMessage.contains("失敗") || summary.statusMessage.contains("エラー") -> SyncFeedbackKind.ERROR
                        else -> SyncFeedbackKind.UP_TO_DATE
                    }
                }
                if (lastSyncAttemptEpochMs == 0L && !syncInFlight.get() &&
                    (initKind == SyncFeedbackKind.ERROR || initKind == SyncFeedbackKind.WARNING)
                ) {
                    pendingAutoRetry = true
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

    fun notifyImagesUpdated(inventoryAlreadyRefreshed: Boolean = false) {
        clearLocalBitmapCache()
        if (inventoryAlreadyRefreshed) {
            _imageReloadTick.update { it + 1 }
        } else {
            appScope.launch(Dispatchers.IO) {
                database.refreshImageInventory(force = true)
                _imageReloadTick.update { it + 1 }
            }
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

    private fun buildShortSyncLabel(live: LiveRefreshResult, newBanzukeBid: String?): String {
        val partialCloudFail = live.cloudWarning != null && live.patchAppliedCount == 0 && live.healedImagesCount == 0
        if (partialCloudFail) {
            return when {
                !newBanzukeBid.isNullOrBlank() -> "新番付反映・クラウド失敗"
                live.upsertedCount > 0 -> "取組更新・クラウド失敗"
                else -> "一部更新・クラウド失敗"
            }
        }
        return when {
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
    }

    private fun isNetworkRelatedError(err: Throwable): Boolean {
        if (err is java.io.IOException) {
            val raw = err.message.orEmpty()
            if (raw.contains("ENOSPC", ignoreCase = true) || raw.contains("No space left", ignoreCase = true)) return false
            return true
        }
        val raw = err.message.orEmpty()
        return raw.startsWith("HTTP ") ||
            raw.contains("Unable to resolve host", ignoreCase = true) ||
            raw.contains("timed out", ignoreCase = true) ||
            raw.contains("ECONNREFUSED", ignoreCase = true) ||
            raw.contains("SSL", ignoreCase = true) ||
            raw.contains("プロキシ", ignoreCase = true) ||
            raw.contains("ダウンロード", ignoreCase = true) ||
            raw.contains("パッチ取得失敗", ignoreCase = true) ||
            raw.contains("manifest取得失敗", ignoreCase = true)
    }

    private fun classifySyncFailure(err: Throwable): Triple<String, String, String> {
        val raw = err.message?.trim().orEmpty()
        return when {
            raw.contains("ENOSPC", ignoreCase = true) || raw.contains("No space left", ignoreCase = true) ->
                Triple("更新失敗（容量不足）", "端末の空き容量が不足しています", "容量不足・再試行")
            raw.contains("SHA-256", ignoreCase = true) || raw.contains("整合性", ignoreCase = true) ->
                Triple("更新失敗（整合性検証）", raw.ifBlank { "データの整合性検証に失敗しました" }, "検証失敗・再試行")
            raw.contains("スキーマ", ignoreCase = true) || raw.contains("新しいアプリバージョン", ignoreCase = true) ->
                Triple("更新失敗（アプリ更新必要）", raw, "アプリ更新が必要")
            err is android.database.sqlite.SQLiteException ->
                Triple("更新失敗（DBエラー）", raw.take(64).ifBlank { "ローカルDBの更新中にエラーが発生しました" }, "DB失敗・再試行")
            isNetworkRelatedError(err) ->
                Triple("更新失敗（ネットワーク問題）", syncEngine.formatNetworkFailureDetail(err), "通信失敗・再試行")
            else ->
                Triple("更新失敗", raw.take(64).ifBlank { syncEngine.formatNetworkFailureDetail(err) }, "更新失敗・再試行")
        }
    }

    fun startUnifiedRefresh() {
        retryBackoffJob?.cancel()
        retryBackoffJob = null
        networkDebounceJob?.cancel()
        networkDebounceJob = null
        pendingNetworkRecoveryRetry = false
        autoRetryCount = 0
        if (!syncInFlight.compareAndSet(false, true)) {
            // If cold-launch auto-sync is already running, promote it so completion ALWAYS shows feedback!
            manualFeedbackRequested.set(true)
            // If the in-flight sync allowed GitHub cooldown (e.g. Torikumi pull-to-refresh), queue a full check next.
            if (inFlightAllowedCooldown.get()) {
                pendingFullRefresh.set(true)
            }
            return
        }
        inFlightAllowedCooldown.set(false)
        manualFeedbackRequested.set(true)
        _syncState.update {
            it.copy(
                progress = SyncProgress(true, "最新データを確認中..."),
                statusToast = null
            )
        }
        activeSyncJob = appScope.launch {
            runRefreshLocked(
                forceLiveCheck = true,
                allowGitHubCooldown = false,
                showErrors = true
            )
        }
    }

    /**
     * Fast live refresh intended for Torikumi Pull-to-Refresh:
     * runs the actual sync job inside appScope (so navigating away never cancels DB/image commits mid-flight)
     * and suspends the caller only to await completion for PullToRefreshBox.
     */
    suspend fun runFastLiveRefresh() {
        // When a previous cloud/live failure is awaiting recovery, run a full check (allowGitHubCooldown = false)
        // so the user's pull-to-refresh cleanly heals both cloud and live state instead of leaving retry flags half-cleared.
        val allowCooldown = !pendingAutoRetry
        retryBackoffJob?.cancel()
        retryBackoffJob = null
        networkDebounceJob?.cancel()
        networkDebounceJob = null
        pendingNetworkRecoveryRetry = false
        autoRetryCount = 0
        val jobToAwait = if (!syncInFlight.compareAndSet(false, true)) {
            manualFeedbackRequested.set(true)
            if (!allowCooldown && inFlightAllowedCooldown.get()) {
                pendingFullRefresh.set(true)
            }
            activeSyncJob
        } else {
            inFlightAllowedCooldown.set(allowCooldown)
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
                    allowGitHubCooldown = allowCooldown,
                    showErrors = true
                )
            }.also { activeSyncJob = it }
        }
        if (jobToAwait != null) {
            jobToAwait.join()
        } else {
            _syncState.first { !it.progress.busy }
        }
    }

    /**
     * Runs once per cold launch in the background using the exact same full check pipeline as manual refresh
     * (cloud patches + JSA banzuke + SumoDB live bouts via ETag/304), so launch sync and manual sync never diverge.
     */
    fun startLaunchAutoSyncIfNeeded() {
        if (!launchSyncTriggered.compareAndSet(false, true)) return
        appScope.launch {
            delay(600L)
            launchSyncAttempted.set(true)
            if (!syncInFlight.compareAndSet(false, true)) return@launch
            retryBackoffJob?.cancel()
            retryBackoffJob = null
            networkDebounceJob?.cancel()
            networkDebounceJob = null
            inFlightAllowedCooldown.set(false)
            _syncState.update {
                it.copy(progress = SyncProgress(true, "最新データを確認中..."))
            }
            activeSyncJob = appScope.launch {
                runRefreshLocked(
                    forceLiveCheck = true,
                    allowGitHubCooldown = false,
                    showErrors = true
                )
            }
        }
    }

    /** Computes the epoch ms of the most recent local 23:55 checkpoint at or before [nowMs]. */
    private fun computeLatest2355CheckpointEpochMs(
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): Long {
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
        val todayCheckpoint = nowZdt.toLocalDate()
            .atTime(LocalTime.of(DAILY_SYNC_HOUR, DAILY_SYNC_MINUTE, 0))
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
        return if (nowMs >= todayCheckpoint) {
            todayCheckpoint
        } else {
            nowZdt.toLocalDate().minusDays(1)
                .atTime(LocalTime.of(DAILY_SYNC_HOUR, DAILY_SYNC_MINUTE, 0))
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
        }
    }

    /** Computes epoch ms of the next local 23:55:05 trigger strictly after [nowMs]. */
    private fun computeNext2355TargetEpochMs(
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): Long {
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
        val todayTarget = nowZdt.toLocalDate()
            .atTime(LocalTime.of(DAILY_SYNC_HOUR, DAILY_SYNC_MINUTE, DAILY_SYNC_SECOND))
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
        return if (todayTarget > nowMs + 1_000L) {
            todayTarget
        } else {
            nowZdt.toLocalDate().plusDays(1)
                .atTime(LocalTime.of(DAILY_SYNC_HOUR, DAILY_SYNC_MINUTE, DAILY_SYNC_SECOND))
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
        }
    }

    /** Called when MainActivity enters ON_START with ready data. Arms the foreground 23:55 scheduler. */
    fun onAppForegroundStarted(ownerToken: Int) {
        val wasForeground = isAppInForeground
        foregroundOwners.add(ownerToken)
        if (!wasForeground || daily2355SchedulerJob?.isActive != true) {
            startDaily2355Scheduler()
        }
        // Only arm failure recovery callbacks after the cold-launch sync has had its turn (avoids racing 600ms launch delay)
        if (pendingAutoRetry && launchSyncAttempted.get()) {
            ensureNetworkRecoveryCallbackRegistered()
            if (retryBackoffJob?.isActive != true && autoRetryCount < RETRY_BACKOFF_DELAYS_MS.size && !syncInFlight.get()) {
                scheduleAutoRetryBackoff()
            }
        }
    }

    /**
     * Called when MainActivity enters ON_RESUME with ready data.
     * Catches up automatically whenever:
     *  1) a previous sync failed and network recovered/switched (>= 15s) or cooldown (>= 5m) elapsed;
     *  2) we crossed a 23:55 daily checkpoint without a clean full sync;
     *  3) >= 6 hours passed since the last clean full sync;
     *  4) the latest basho is active / incomplete and >= 30 min passed since last attempt.
     */
    fun onAppForegroundResumed() {
        if (!syncEngine.autoCheckOnLaunch || syncEngine.baseUrl.isBlank()) return
        if (!launchSyncAttempted.get()) return
        if (syncInFlight.get()) return
        resumeCheckJob?.cancel()
        resumeCheckJob = appScope.launch {
            if (!lastSuccessfulFullSyncLoaded) {
                val diskOk = withContext(Dispatchers.IO) {
                    runCatching { syncEngine.getLastSuccessfulFullSyncEpochMs() }.getOrDefault(0L)
                }
                if (diskOk > lastSuccessfulFullSyncEpochMs) {
                    lastSuccessfulFullSyncEpochMs = diskOk
                }
                lastSuccessfulFullSyncLoaded = true
            }
            if (!isAppInForeground || syncInFlight.get()) return@launch
            val now = System.currentTimeMillis()
            val sinceAttempt = now - lastSyncAttemptEpochMs
            if (sinceAttempt < 10_000L) return@launch

            val lastOk = lastSuccessfulFullSyncEpochMs
            val latestCheckpoint = computeLatest2355CheckpointEpochMs(now)
            val curValidatedHandle = currentValidatedNetworkHandle()
            val networkRecoveredOrSwitched = curValidatedHandle != null &&
                (lastFailedNetworkHandle == null || curValidatedHandle != lastFailedNetworkHandle)

            val shouldTrigger = when {
                pendingAutoRetry && networkRecoveredOrSwitched && sinceAttempt >= NETWORK_RECOVERY_MIN_GAP_MS -> true
                pendingAutoRetry && sinceAttempt >= RESUME_RETRY_COOLDOWN_MS -> true
                lastOk < latestCheckpoint && (lastSyncAttemptEpochMs < latestCheckpoint || sinceAttempt >= RESUME_RETRY_COOLDOWN_MS) -> true
                (now - lastOk) >= RESUME_REGULAR_INTERVAL_MS && sinceAttempt >= RESUME_RETRY_COOLDOWN_MS -> true
                sinceAttempt >= RESUME_MATCH_DAY_INTERVAL_MS ->
                    runCatching { database.hasActiveOrIncompleteLatestBashoTorikumi() }.getOrDefault(false)
                else -> false
            }
            if (shouldTrigger && isAppInForeground) {
                startBackgroundAutoSync(isRetry = pendingAutoRetry)
            }
        }
    }

    /** Called when MainActivity enters ON_STOP. Releases timers and network callbacks once no Activity remains started. */
    fun onAppForegroundStopped(ownerToken: Int) {
        foregroundOwners.remove(ownerToken)
        if (isAppInForeground) return
        daily2355SchedulerJob?.cancel()
        daily2355SchedulerJob = null
        retryBackoffJob?.cancel()
        retryBackoffJob = null
        resumeCheckJob?.cancel()
        resumeCheckJob = null
        networkDebounceJob?.cancel()
        networkDebounceJob = null
        unregisterNetworkRecoveryCallback()
    }

    private fun startDaily2355Scheduler() {
        daily2355SchedulerJob?.cancel()
        daily2355SchedulerJob = appScope.launch {
            while (isActive && isAppInForeground) {
                val targetMs = computeNext2355TargetEpochMs(System.currentTimeMillis())
                // Guard against NTP / wall-clock backward drift waking delay() before 23:55:00
                while (isActive && isAppInForeground) {
                    val rem = targetMs - System.currentTimeMillis()
                    if (rem <= 0L) break
                    delay(rem.coerceAtMost(30L * 60_000L))
                }
                if (!isActive || !isAppInForeground) break
                if (syncEngine.autoCheckOnLaunch && syncEngine.baseUrl.isNotBlank() && database.hasAllInitialDataQuick()) {
                    if (syncInFlight.get()) {
                        activeSyncJob?.join()
                    }
                    if (!isActive || !isAppInForeground) break
                    val checkpoint = computeLatest2355CheckpointEpochMs(System.currentTimeMillis())
                    if (lastSuccessfulFullSyncEpochMs < checkpoint) {
                        startBackgroundAutoSync(isRetry = false)
                    }
                }
                // Wait a moment past 23:55:05 before computing tomorrow's 23:55:05
                delay(5_000L)
            }
        }
    }

    private fun startBackgroundAutoSync(isRetry: Boolean): Boolean {
        if (!syncEngine.autoCheckOnLaunch || syncEngine.baseUrl.isBlank()) return false
        if (!database.hasAllInitialDataQuick()) return false
        if (!syncInFlight.compareAndSet(false, true)) return false
        if (!isRetry) {
            autoRetryCount = 0
        }
        retryBackoffJob?.cancel()
        retryBackoffJob = null
        networkDebounceJob?.cancel()
        networkDebounceJob = null
        pendingNetworkRecoveryRetry = false
        inFlightAllowedCooldown.set(false)
        _syncState.update {
            it.copy(progress = SyncProgress(true, "最新データを確認中..."))
        }
        activeSyncJob = appScope.launch {
            runRefreshLocked(
                forceLiveCheck = true,
                allowGitHubCooldown = false,
                showErrors = false
            )
        }
        return true
    }

    private fun isRetryableSyncFailure(err: Throwable): Boolean {
        if (err is android.database.sqlite.SQLiteFullException) return false
        val raw = err.message.orEmpty()
        if (raw.contains("ENOSPC", ignoreCase = true) ||
            raw.contains("No space left", ignoreCase = true) ||
            raw.contains("disk is full", ignoreCase = true) ||
            raw.contains("SQLITE_FULL", ignoreCase = true)
        ) return false
        if (raw.contains("スキーマ", ignoreCase = true) || raw.contains("新しいアプリバージョン", ignoreCase = true)) return false
        return true
    }

    private fun clearAutoRetryState() {
        pendingAutoRetry = false
        pendingNetworkRecoveryRetry = false
        lastFailedNetworkHandle = null
        networkRecoveryBaselineHandle = null
        networkRecoverySawLoss = false
        autoRetryCount = 0
        retryBackoffJob?.cancel()
        retryBackoffJob = null
        networkDebounceJob?.cancel()
        networkDebounceJob = null
        unregisterNetworkRecoveryCallback()
    }

    private fun markFullSyncSucceeded(epochMs: Long) {
        val okAt = epochMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        if (okAt > lastSuccessfulFullSyncEpochMs) {
            lastSuccessfulFullSyncEpochMs = okAt
        }
        lastSuccessfulFullSyncLoaded = true
        clearAutoRetryState()
        appScope.launch(Dispatchers.IO) {
            runCatching { syncEngine.markLastSuccessfulFullSync(okAt) }
        }
    }

    private fun markAutoSyncRetryableFailure(attemptStartNetworkHandle: Long?) {
        pendingAutoRetry = true
        networkDebounceJob?.cancel()
        networkDebounceJob = null
        val curNowHandle = currentValidatedNetworkHandle()
        val recoveredDuringFlight = curNowHandle != null && curNowHandle != attemptStartNetworkHandle
        lastFailedNetworkHandle = attemptStartNetworkHandle
        if (!isAppInForeground) return
        ensureNetworkRecoveryCallbackRegistered()
        if (recoveredDuringFlight) {
            // Network already switched/recovered while the old sync was timing out: drain in finally()
            pendingNetworkRecoveryRetry = true
            return
        }
        if (autoRetryCount < RETRY_BACKOFF_DELAYS_MS.size && retryBackoffJob?.isActive != true) {
            scheduleAutoRetryBackoff()
        }
    }

    private fun scheduleAutoRetryBackoff() {
        val idx = autoRetryCount
        if (idx >= RETRY_BACKOFF_DELAYS_MS.size || !isAppInForeground || !pendingAutoRetry) return
        retryBackoffJob?.cancel()
        retryBackoffJob = appScope.launch {
            delay(RETRY_BACKOFF_DELAYS_MS[idx])
            if (!isActive || !isAppInForeground || !pendingAutoRetry) return@launch
            autoRetryCount = idx + 1
            startBackgroundAutoSync(isRetry = true)
        }
    }

    /** Returns the active network's handle only if it currently has validated internet access, else null. */
    private fun currentValidatedNetworkHandle(): Long? {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return null
        return runCatching {
            val active = cm.activeNetwork ?: return null
            val caps = cm.getNetworkCapabilities(active) ?: return null
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            ) {
                active.networkHandle
            } else {
                null
            }
        }.getOrNull()
    }

    private fun ensureNetworkRecoveryCallbackRegistered() {
        if (registeredNetworkCallback != null || !isAppInForeground || !pendingAutoRetry) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        // Trigger immediate recovery retry whenever:
        // 1) device was offline when sync failed and internet becomes validated; or
        // 2) active network is lost and later regained; or
        // 3) user switches to a different validated network (e.g. broken Wi-Fi -> 5G / VPN toggled).
        // All state transitions run serialized on appScope (Main.immediate) so ConnectivityThread never races.
        val initialHandle = lastFailedNetworkHandle
        networkRecoveryBaselineHandle = initialHandle
        networkRecoverySawLoss = (initialHandle == null)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val cb = this
                val handle = network.networkHandle
                appScope.launch {
                    if (registeredNetworkCallback !== cb) return@launch
                    if (networkRecoveryBaselineHandle == null || handle != networkRecoveryBaselineHandle) {
                        networkRecoverySawLoss = true
                    }
                }
            }

            override fun onLost(network: Network) {
                val cb = this
                appScope.launch {
                    if (registeredNetworkCallback !== cb) return@launch
                    networkRecoverySawLoss = true
                    networkRecoveryBaselineHandle = null
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val cb = this
                val validated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val handle = network.networkHandle
                appScope.launch {
                    if (registeredNetworkCallback !== cb) return@launch
                    if (!validated) {
                        networkRecoverySawLoss = true
                        return@launch
                    }
                    val switchedNetwork = networkRecoveryBaselineHandle == null || handle != networkRecoveryBaselineHandle
                    if (!networkRecoverySawLoss && !switchedNetwork) return@launch
                    if (syncInFlight.get()) {
                        // Do not drop or advance baseline while another sync is in flight; drain in finally()
                        pendingNetworkRecoveryRetry = true
                        return@launch
                    }
                    scheduleDebouncedNetworkRecoveryRetry(sourceCallback = cb)
                }
            }
        }
        val registered = runCatching {
            cm.registerDefaultNetworkCallback(callback)
            true
        }.getOrDefault(false)
        if (registered) {
            registeredNetworkCallback = callback
        }
    }

    private fun scheduleDebouncedNetworkRecoveryRetry(
        sourceCallback: ConnectivityManager.NetworkCallback?
    ) {
        if (!isAppInForeground || !pendingAutoRetry) return
        val now = System.currentTimeMillis()
        val remainingGap = (NETWORK_RECOVERY_MIN_GAP_MS - (now - lastNetworkRecoveryTriggerMs)).coerceAtLeast(0L)
        val waitMs = maxOf(NETWORK_RECOVERY_DEBOUNCE_MS, remainingGap)
        networkDebounceJob?.cancel()
        networkDebounceJob = appScope.launch {
            delay(waitMs)
            if (!isActive || !isAppInForeground || !pendingAutoRetry) return@launch
            if (sourceCallback != null && registeredNetworkCallback !== sourceCallback) return@launch
            if (syncInFlight.get()) {
                pendingNetworkRecoveryRetry = true
                return@launch
            }
            if (currentValidatedNetworkHandle() == null) return@launch
            lastNetworkRecoveryTriggerMs = System.currentTimeMillis()
            startBackgroundAutoSync(isRetry = true)
        }
    }

    private fun unregisterNetworkRecoveryCallback() {
        val cb = registeredNetworkCallback ?: return
        registeredNetworkCallback = null
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private suspend fun runRefreshLocked(
        forceLiveCheck: Boolean,
        allowGitHubCooldown: Boolean,
        showErrors: Boolean
    ) {
        lastSyncAttemptEpochMs = System.currentTimeMillis()
        launchSyncAttempted.set(true)
        val attemptStartNetworkHandle = currentValidatedNetworkHandle()
        networkRecoveryBaselineHandle = attemptStartNetworkHandle
        networkRecoverySawLoss = (attemptStartNetworkHandle == null)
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
                    val loggedAt = syncEngine.recordSyncCheckLog(
                        kind = "warning",
                        title = "クラウド通信失敗（ネットワーク問題）",
                        details = listOf(live.cloudWarning),
                        hadChanges = false,
                        statusMessage = live.cloudWarning
                    )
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
                    val upToDateDetail = if (live.cloudChecked) {
                        "クラウド・取組ともに最新状態です"
                    } else {
                        "取組は最新状態です（クラウドは直近確認済）"
                    }
                    val upToDateStatus = if (live.cloudChecked) {
                        "確認成功（更新内容なし・最新状態です）"
                    } else {
                        "確認成功（取組最新・クラウド直近確認済）"
                    }
                    val loggedAt = syncEngine.recordSyncCheckLog(
                        kind = "up_to_date",
                        title = "確認成功（更新内容なし）",
                        details = listOf(upToDateDetail),
                        hadChanges = false,
                        statusMessage = upToDateStatus
                    )
                    _syncState.update {
                        SyncUiState(
                            progress = SyncProgress(),
                            lastSyncEpochMs = loggedAt,
                            lastCheckHadChanges = false,
                            lastOutcomeKind = SyncFeedbackKind.UP_TO_DATE,
                            lastOutcomeMessage = upToDateStatus,
                            statusToast = SyncStatusToastData(
                                id = toastId,
                                message = upToDateStatus,
                                shortMessage = "最新・更新なし",
                                kind = SyncFeedbackKind.UP_TO_DATE,
                                isError = false
                            )
                        )
                    }
                    scheduleToastAutoDismiss(toastId, SyncFeedbackKind.UP_TO_DATE)
                } else {
                    val bgKind = if (live.cloudWarning != null) SyncFeedbackKind.WARNING else SyncFeedbackKind.UP_TO_DATE
                    val loggedAt = if (live.cloudWarning != null) {
                        syncEngine.recordSyncCheckLog(
                            kind = "warning",
                            title = "クラウド通信失敗（ネットワーク問題）",
                            details = listOf(live.cloudWarning),
                            hadChanges = false,
                            statusMessage = live.cloudWarning
                        )
                    } else {
                        syncEngine.recordSyncCheckLog(
                            kind = "up_to_date",
                            title = "確認成功（更新内容なし）",
                            details = listOf(if (live.cloudChecked) "クラウド・取組ともに最新状態です" else "取組は最新状態です"),
                            hadChanges = false,
                            statusMessage = "確認成功（更新内容なし・最新状態です）"
                        )
                    }
                    _syncState.update {
                        it.copy(
                            progress = SyncProgress(),
                            lastSyncEpochMs = loggedAt,
                            lastCheckHadChanges = false,
                            lastOutcomeKind = bgKind,
                            lastOutcomeMessage = live.cloudWarning ?: "確認成功（更新内容なし・最新状態です）"
                        )
                    }
                }
                if (live.cloudWarning != null || !live.liveChecked) {
                    markAutoSyncRetryableFailure(attemptStartNetworkHandle)
                } else if (live.cloudChecked) {
                    // Use current wall-clock time (syncedAt can be stale when live.changed == false before recordSyncCheckLog)
                    val okAt = maxOf(syncedAt, System.currentTimeMillis())
                    markFullSyncSucceeded(okAt)
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val effectiveShowErrors = showErrors || manualFeedbackRequested.getAndSet(false)
                val (errTitle, brief, shortLabel) = classifySyncFailure(err)
                val errMsg = "$errTitle: $brief"
                val hintDetail = if (isNetworkRelatedError(err)) {
                    "ネットワーク接続や回線状況をご確認のうえ再試行してください"
                } else {
                    "状況をご確認のうえ再試行してください"
                }
                val loggedAt = syncEngine.recordSyncCheckLog(
                    kind = "error",
                    title = errTitle,
                    details = listOf(brief, hintDetail),
                    hadChanges = false,
                    statusMessage = errMsg
                )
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
                                shortMessage = shortLabel,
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
                if (isRetryableSyncFailure(err)) {
                    markAutoSyncRetryableFailure(attemptStartNetworkHandle)
                } else {
                    clearAutoRetryState()
                }
            }
        } finally {
            manualFeedbackRequested.set(false)
            inFlightAllowedCooldown.set(false)
            _syncState.update { it.copy(progress = SyncProgress()) }
            syncInFlight.set(false)
            if (pendingFullRefresh.getAndSet(false)) {
                startUnifiedRefresh()
            } else if (pendingNetworkRecoveryRetry && isAppInForeground && pendingAutoRetry) {
                pendingNetworkRecoveryRetry = false
                scheduleDebouncedNetworkRecoveryRetry(sourceCallback = null)
            }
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
        _bootstrapState.update { st ->
            st.copy(
                isPaused = false,
                errorMsg = null,
                progress = st.progress.copy(
                    stage = BootstrapStage.Checking,
                    message = "再開準備中...",
                    speedBytesPerSec = 0L
                )
            )
        }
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
                        notifyImagesUpdated(inventoryAlreadyRefreshed = true)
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
                    val cleanTotal = if (saved > 0L) total.coerceAtLeast(saved) else 0L
                    val cleanFrac = if (saved > 0L && cleanTotal > 0L) (saved.toFloat() / cleanTotal.toFloat()).coerceIn(0f, 0.99f) else null
                    _bootstrapState.update { st ->
                        st.copy(
                            hasDbReady = hasDb,
                            progress = st.progress.copy(
                                fraction = cleanFrac,
                                downloadedBytes = saved,
                                totalBytes = cleanTotal,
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
            raw.contains("ENOSPC", ignoreCase = true) || raw.contains("No space left", ignoreCase = true) ->
                "端末の空き容量が不足しています。空き容量を確保してから再試行してください。"
            err is java.net.UnknownHostException || raw.contains("Unable to resolve host", ignoreCase = true) ->
                "ネットワークに接続できません。Wi-Fiまたはモバイル通信を確認してください。"
            err is java.net.SocketTimeoutException || raw.contains("timed out", ignoreCase = true) ->
                "通信がタイムアウトしました。電波状況の良い場所で再試行してください。"
            raw.isNotBlank() -> raw
            else -> "データの初期化に失敗しました。再試行してください。"
        }
    }
}
