package com.grandsumo.app

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.grandsumo.app.ui.capture.CaptureMode
import com.grandsumo.app.ui.capture.CaptureProgressState
import com.grandsumo.app.ui.capture.CapturePromptState
import com.grandsumo.app.ui.capture.LocalLongCaptureController
import com.grandsumo.app.ui.capture.LongCaptureController
import com.grandsumo.app.ui.components.CheckIconGlyph
import com.grandsumo.app.ui.components.GrandSumoBottomBar
import com.grandsumo.app.ui.components.GrandSumoNavigationRail
import com.grandsumo.app.ui.components.LocalNavigateHome
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.LocalTabReselectTick
import com.grandsumo.app.ui.components.SumoNavigator
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.denseFontDamp
import com.grandsumo.app.ui.components.sumoOpaqueCrossfade
import com.grandsumo.app.ui.screens.BanzukeScreen
import com.grandsumo.app.ui.screens.DataSyncScreen
import com.grandsumo.app.ui.screens.HeyaDetailScreen
import com.grandsumo.app.ui.screens.HeyaListScreen
import com.grandsumo.app.ui.screens.HomeScreen
import com.grandsumo.app.ui.screens.KimariteDetailScreen
import com.grandsumo.app.ui.screens.KimariteListScreen
import com.grandsumo.app.ui.screens.LaunchSplashScreen
import com.grandsumo.app.ui.screens.RecordsScreen
import com.grandsumo.app.ui.screens.RekidaiScreen
import com.grandsumo.app.ui.screens.RikishiBashoScreen
import com.grandsumo.app.ui.screens.RikishiDetailScreen
import com.grandsumo.app.ui.screens.RikishiKimariteBoutsScreen
import com.grandsumo.app.ui.screens.RikishiOpponentScreen
import com.grandsumo.app.ui.screens.SearchScreen
import com.grandsumo.app.ui.screens.TorikumiScreen
import com.grandsumo.app.ui.screens.YushoSanshoScreen
import com.grandsumo.app.ui.theme.GrandSumoTheme
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalImageReloadTick
import com.grandsumo.app.ui.theme.LocalIsCapturing
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.SumoWindowLayout

enum class NavTransitionDir { PUSH, POP, TAB_SWITCH }

@Immutable
data class NavEntry(
    val id: Long,
    val route: AppRoute
)

data class NavLiveContext(
    val bashoId: String? = null,
    val day: Int? = null,
    val div: Int? = null,
    val raceMode: Boolean = false,
    val hasFilter: Boolean = false,
    val isDefaultDay: Boolean = true,
    val searchQuery: String? = null,
    val searchRetiredFilter: Int = 0,
    val searchHeya: String? = null,
    val searchBirthplace: String? = null,
    val searchRankTier: String? = null,
    val searchUniversity: String? = null,
    val searchSortMode: String = "default",
    val asWinner: Boolean? = null
)

@Immutable
private data class NavSnapshot(
    val tab: Int,
    val depth: Int,
    val entry: NavEntry,
    val transition: NavTransitionDir
)

private val ZERO_TAB_RESELECT_TICK: State<Int> = mutableIntStateOf(0)

private fun normalizeHeyaKey(raw: String?): String? =
    raw?.trim()?.removeSuffix("部屋")?.ifBlank { null }

/**
 * Checks whether an existing stack entry (accounting for live in-screen basho/day/div/filter state)
 * already represents [target]. Used for both top-of-stack no-op deduplication and adjacent
 * A -> B -> A ping-pong folding.
 */
private fun matchesExistingEntry(
    entry: NavEntry,
    target: AppRoute,
    liveCtx: NavLiveContext?
): Boolean {
    val existing = entry.route
    if (existing::class != target::class) return false
    return when (target) {
        is AppRoute.Home,
        is AppRoute.HeyaList,
        is AppRoute.Kimarite,
        is AppRoute.Rekidai,
        is AppRoute.Records,
        is AppRoute.DataSync -> true

        is AppRoute.Banzuke -> {
            existing as AppRoute.Banzuke
            val effBasho = liveCtx?.bashoId?.ifBlank { null } ?: existing.bashoId.ifBlank { null }
            val tgtBasho = target.bashoId.ifBlank { null }
            effBasho != null && effBasho == tgtBasho
        }

        is AppRoute.Torikumi -> {
            existing as AppRoute.Torikumi
            val effBasho = liveCtx?.bashoId?.ifBlank { null } ?: existing.bashoId.ifBlank { null }
            val tgtBasho = target.bashoId.ifBlank { null }
            if (effBasho == null || effBasho != tgtBasho) return false
            if (target.initialDay == null && target.initialDiv == null) {
                true
            } else {
                if (liveCtx?.raceMode == true) return false
                val sameInitialBasho = liveCtx == null || liveCtx.bashoId == existing.bashoId
                val effDay = liveCtx?.day ?: if (sameInitialBasho) existing.initialDay else null
                val effDiv = liveCtx?.div ?: existing.initialDiv ?: 1
                (target.initialDay == null || effDay == target.initialDay) &&
                    (target.initialDiv == null || effDiv == target.initialDiv)
            }
        }

        is AppRoute.Rikishi -> (existing as AppRoute.Rikishi).rikishiId == target.rikishiId

        is AppRoute.RikishiBasho -> {
            existing as AppRoute.RikishiBasho
            if (existing.rikishiId != target.rikishiId) return false
            val tgtBasho = target.bashoId?.ifBlank { null }
            val effBasho = liveCtx?.bashoId?.ifBlank { null } ?: existing.bashoId?.ifBlank { null }
            tgtBasho == null || effBasho == tgtBasho
        }

        is AppRoute.RikishiOpponent -> {
            existing as AppRoute.RikishiOpponent
            existing.rikishiId == target.rikishiId && existing.opponentId == target.opponentId
        }

        is AppRoute.RikishiKimariteBouts -> {
            existing as AppRoute.RikishiKimariteBouts
            val effAsWinner = liveCtx?.asWinner ?: existing.asWinner
            existing.rikishiId == target.rikishiId &&
                existing.kimariteName == target.kimariteName &&
                effAsWinner == target.asWinner
        }

        is AppRoute.Search -> {
            existing as AppRoute.Search
            if (liveCtx != null) {
                liveCtx.searchQuery.isNullOrBlank() &&
                    liveCtx.searchRetiredFilter == 0 &&
                    liveCtx.searchSortMode == "default" &&
                    normalizeHeyaKey(liveCtx.searchHeya) == normalizeHeyaKey(target.initialHeya) &&
                    liveCtx.searchBirthplace?.trim()?.ifBlank { null } == target.initialBirthplace?.trim()?.ifBlank { null } &&
                    liveCtx.searchRankTier?.trim()?.ifBlank { null } == target.initialRankTier?.trim()?.ifBlank { null } &&
                    liveCtx.searchUniversity?.trim()?.ifBlank { null } == target.initialUniversity?.trim()?.ifBlank { null }
            } else {
                normalizeHeyaKey(existing.initialHeya) == normalizeHeyaKey(target.initialHeya) &&
                    existing.initialBirthplace?.trim()?.ifBlank { null } == target.initialBirthplace?.trim()?.ifBlank { null } &&
                    existing.initialRankTier?.trim()?.ifBlank { null } == target.initialRankTier?.trim()?.ifBlank { null } &&
                    existing.initialUniversity?.trim()?.ifBlank { null } == target.initialUniversity?.trim()?.ifBlank { null }
            }
        }

        is AppRoute.HeyaDetail -> (existing as AppRoute.HeyaDetail).heyaId == target.heyaId
        is AppRoute.KimariteDetail -> (existing as AppRoute.KimariteDetail).sekitorikunIdx == target.sekitorikunIdx
        is AppRoute.YushoSansho -> (existing as AppRoute.YushoSansho).initialTab == target.initialTab
    }
}

@Immutable
sealed interface AppRoute {
    @Immutable data object Home : AppRoute
    @Immutable data class Banzuke(val bashoId: String) : AppRoute
    @Immutable data class Torikumi(
        val bashoId: String,
        val initialDay: Int? = null,
        val initialDiv: Int? = null
    ) : AppRoute
    @Immutable data class Rikishi(val rikishiId: Int) : AppRoute
    @Immutable data class RikishiBasho(val rikishiId: Int, val bashoId: String?) : AppRoute
    @Immutable data class RikishiOpponent(val rikishiId: Int, val opponentId: Int) : AppRoute
    @Immutable data class RikishiKimariteBouts(val rikishiId: Int, val kimariteName: String, val asWinner: Boolean) : AppRoute
    @Immutable data class Search(
        val initialHeya: String? = null,
        val initialBirthplace: String? = null,
        val initialRankTier: String? = null,
        val initialUniversity: String? = null
    ) : AppRoute
    @Immutable data object HeyaList : AppRoute
    @Immutable data class HeyaDetail(val heyaId: Int) : AppRoute
    @Immutable data object Kimarite : AppRoute
    @Immutable data class KimariteDetail(val sekitorikunIdx: Int) : AppRoute
    @Immutable data object Rekidai : AppRoute
    @Immutable data class YushoSansho(val initialTab: Int = 0) : AppRoute
    @Immutable data object Records : AppRoute
    @Immutable data object DataSync : AppRoute
}

class MainActivity : ComponentActivity() {
    private val app: GrandSumoApp get() = application as GrandSumoApp
    private var backHandler: (() -> Boolean)? = null
    private var captureCancelHandler: (() -> Boolean)? = null

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (captureCancelHandler?.invoke() == true) return
            if (backHandler?.invoke() == true) return
            isEnabled = false
            onBackPressedDispatcher.onBackPressed()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, backCallback)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        )

        setContent {
            GrandSumoTheme {
                val database = app.database
                val syncEngine = app.syncEngine
                val dataRevision by app.dataRevision.collectAsState()
                val imageReloadTick by app.imageReloadTick.collectAsState()

                val syncUiState by app.syncState.collectAsState()
                var dataReady by remember { mutableStateOf(database.hasAllInitialDataQuick()) }
                var latestBashoId by remember { mutableStateOf(database.peekAllBashos().firstOrNull()?.bashoId ?: "") }
                var latestTorikumiBashoId by remember { mutableStateOf(database.peekLatestTorikumiBashoId() ?: "") }

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner, dataReady) {
                    if (!dataReady) {
                        onDispose {}
                    } else {
                        val ownerToken = System.identityHashCode(lifecycleOwner)
                        val obs = LifecycleEventObserver { _, event ->
                            when (event) {
                                Lifecycle.Event.ON_START -> app.onAppForegroundStarted(ownerToken)
                                Lifecycle.Event.ON_RESUME -> app.onAppForegroundResumed()
                                Lifecycle.Event.ON_STOP -> app.onAppForegroundStopped(ownerToken)
                                else -> Unit
                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(obs)
                        onDispose {
                            lifecycleOwner.lifecycle.removeObserver(obs)
                            app.onAppForegroundStopped(ownerToken)
                        }
                    }
                }

                // Verify DB readiness strictly on dataReady transitions (avoid redundant isReady() on every sync tick)
                LaunchedEffect(dataReady) {
                    if (dataReady) {
                        val valid = withContext(Dispatchers.IO) {
                            database.isReady() && database.hasImagesReadyQuick()
                        }
                        if (!valid) {
                            app.resetBootstrapForReacquire()
                            dataReady = false
                            return@LaunchedEffect
                        }
                        if (syncEngine.autoCheckOnLaunch && syncEngine.baseUrl.isNotBlank()) {
                            app.startLaunchAutoSyncIfNeeded()
                        }
                    }
                }

                // Resolve latestBashoId & latestTorikumiBashoId atomically and warm caches once sync settles
                LaunchedEffect(dataReady, dataRevision, syncUiState.progress.busy) {
                    if (dataReady) {
                        val (newLatest, newLatestTori) = withContext(Dispatchers.IO) {
                            val b = runCatching { database.getLatestBashoId() }.getOrNull()
                            val t = runCatching { database.getLatestTorikumiBashoId() }.getOrNull()
                            b to t
                        }
                        if (!newLatest.isNullOrBlank()) latestBashoId = newLatest
                        if (!newLatestTori.isNullOrBlank()) latestTorikumiBashoId = newLatestTori
                        if (!syncUiState.progress.busy) {
                            database.warmUpCoreCaches()
                        }
                    }
                }

                if (!dataReady) {
                    SideEffect { backCallback.isEnabled = false }
                    LaunchSplashScreen(
                        app = app,
                        onReady = { dataReady = true }
                    )
                } else {
                    CompositionLocalProvider(
                        LocalImageReloadTick provides imageReloadTick,
                        LocalDataRevision provides dataRevision
                    ) {
                        val stateHolder = key(app.navSessionId) { rememberSaveableStateHolder() }
                        val latestBashoState by rememberUpdatedState(latestBashoId)
                        val latestTorikumiBashoState by rememberUpdatedState(latestTorikumiBashoId)
                        val tabReselectTicks = remember { Array(GrandSumoApp.TAB_COUNT) { mutableIntStateOf(0) } }
                        val pendingNavJob = remember { arrayOfNulls<Job>(1) }
                        val captureScope = rememberCoroutineScope()
                        val captureController = remember(captureScope) {
                            LongCaptureController(applicationContext, captureScope)
                        }

                        fun stateKeyOf(tab: Int, entryId: Long): String = "${app.navSessionId}:t$tab:$entryId"

                        fun removeEntryState(tab: Int, entry: NavEntry) {
                            stateHolder.removeState(stateKeyOf(tab, entry.id))
                            app.navLiveContexts.remove(entry.id)
                        }

                        fun defaultRootRouteOf(tabIdx: Int): AppRoute {
                            val bid = latestBashoState
                            val toriBid = latestTorikumiBashoState.ifBlank { bid }
                            return when (tabIdx) {
                                0 -> AppRoute.Home
                                1 -> AppRoute.Banzuke(bid)
                                2 -> AppRoute.Torikumi(toriBid)
                                else -> AppRoute.Search()
                            }
                        }

                        fun ensureTabRoot(tabIdx: Int): SnapshotStateList<NavEntry> {
                            val stack = app.tabBackStacks[tabIdx]
                            if (stack.isEmpty()) {
                                stack.add(app.allocateNavEntry(defaultRootRouteOf(tabIdx)))
                            }
                            return stack
                        }

                        fun clearSubPages(tabIdx: Int): Boolean {
                            val stack = app.tabBackStacks[tabIdx]
                            if (stack.size <= 1) return false
                            for (idx in stack.lastIndex downTo 1) {
                                removeEntryState(tabIdx, stack.removeAt(idx))
                            }
                            return true
                        }

                        fun isRootAtDefaultState(tabIdx: Int, root: NavEntry): Boolean {
                            val live = app.navLiveContexts[root.id]
                            return when (tabIdx) {
                                0 -> root.route is AppRoute.Home
                                1 -> {
                                    val r = root.route as? AppRoute.Banzuke ?: return false
                                    val targetBid = latestBashoState.ifBlank { null }
                                    val effBid = live?.bashoId?.ifBlank { null } ?: r.bashoId.ifBlank { null }
                                    val bidOk = targetBid == null || effBid == targetBid
                                    val divOk = (live?.div ?: 1) == 1
                                    val filterOk = live?.hasFilter != true
                                    bidOk && divOk && filterOk
                                }
                                2 -> {
                                    val r = root.route as? AppRoute.Torikumi ?: return false
                                    val targetBid = latestTorikumiBashoState.ifBlank { latestBashoState }.ifBlank { null }
                                    val effBid = live?.bashoId?.ifBlank { null } ?: r.bashoId.ifBlank { null }
                                    val bidOk = targetBid == null || effBid == targetBid
                                    val divOk = (live?.div ?: r.initialDiv ?: 1) == 1
                                    val modeOk = live?.raceMode != true
                                    val dayOk = if (live != null) live.isDefaultDay else (r.initialDay == null)
                                    bidOk && divOk && modeOk && dayOk
                                }
                                else -> {
                                    val r = root.route as? AppRoute.Search ?: return false
                                    if (live != null) {
                                        live.searchQuery.isNullOrBlank() &&
                                            live.searchRetiredFilter == 0 &&
                                            live.searchHeya.isNullOrBlank() &&
                                            live.searchBirthplace.isNullOrBlank() &&
                                            live.searchRankTier.isNullOrBlank() &&
                                            live.searchUniversity.isNullOrBlank() &&
                                            live.searchSortMode == "default"
                                    } else {
                                        r.initialHeya.isNullOrBlank() &&
                                            r.initialBirthplace.isNullOrBlank() &&
                                            r.initialRankTier.isNullOrBlank() &&
                                            r.initialUniversity.isNullOrBlank()
                                    }
                                }
                            }
                        }

                        val push: (AppRoute) -> Unit = remember(app, stateHolder, captureController) {
                            { route ->
                                if (!captureController.isCapturing) {
                                    captureController.dismissPrompt()
                                    pendingNavJob[0]?.cancel()
                                    pendingNavJob[0] = null
                                    val tab = app.activeNavTab
                                    val stack = ensureTabRoot(tab)
                                    val existingIdx = stack.indexOfLast { entry ->
                                        matchesExistingEntry(entry, route, app.navLiveContexts[entry.id])
                                    }
                                    if (existingIdx == stack.lastIndex) {
                                        // Already displaying this exact destination — no-op
                                    } else if (existingIdx >= 0) {
                                        // Cycle detected (A -> ... -> A): fold back to existing entry to prevent deep duplicate back stacks
                                        for (idx in stack.lastIndex downTo existingIdx + 1) {
                                            removeEntryState(tab, stack.removeAt(idx))
                                        }
                                        app.lastNavTransition = NavTransitionDir.POP
                                    } else {
                                        app.lastNavTransition = NavTransitionDir.PUSH
                                        stack.add(app.allocateNavEntry(route))
                                        while (stack.size > GrandSumoApp.MAX_TAB_STACK_DEPTH) {
                                            val evicted = stack.removeAt(1)
                                            removeEntryState(tab, evicted)
                                        }
                                    }
                                }
                            }
                        }

                        val popIfTop: (Int, Long) -> Unit = remember(app, stateHolder, captureController) {
                            { tab, entryId ->
                                if (!captureController.isCapturing) {
                                    captureController.dismissPrompt()
                                    pendingNavJob[0]?.cancel()
                                    pendingNavJob[0] = null
                                    val stack = app.tabBackStacks[tab]
                                    if (app.activeNavTab == tab && stack.size > 1 && stack.last().id == entryId) {
                                        val removed = stack.removeAt(stack.lastIndex)
                                        removeEntryState(tab, removed)
                                        app.lastNavTransition = NavTransitionDir.POP
                                    }
                                }
                            }
                        }

                        val handleSystemBack: () -> Boolean = remember(app, stateHolder, captureController) {
                            {
                                pendingNavJob[0]?.cancel()
                                pendingNavJob[0] = null
                                val tab = app.activeNavTab
                                val stack = app.tabBackStacks[tab]
                                when {
                                    stack.size > 1 -> {
                                        val removed = stack.removeAt(stack.lastIndex)
                                        removeEntryState(tab, removed)
                                        app.lastNavTransition = NavTransitionDir.POP
                                        true
                                    }
                                    tab != 0 -> {
                                        ensureTabRoot(0)
                                        clearSubPages(0)
                                        app.lastNavTransition = NavTransitionDir.TAB_SWITCH
                                        app.activeNavTab = 0
                                        true
                                    }
                                    else -> false
                                }
                            }
                        }
                        SideEffect { backHandler = handleSystemBack }

                        val selectTab: (Int) -> Unit = remember(app, stateHolder, captureController) {
                            { rawIdx ->
                                if (!captureController.isCapturing) {
                                    captureController.dismissPrompt()
                                    val tabIdx = rawIdx.coerceIn(0, GrandSumoApp.TAB_COUNT - 1)
                                    pendingNavJob[0]?.cancel()
                                    pendingNavJob[0] = null
                                    val prevTab = app.activeNavTab
                                    if (prevTab != tabIdx) {
                                        clearSubPages(prevTab)
                                    }
                                    val stack = ensureTabRoot(tabIdx)
                                    val hadSubPages = clearSubPages(tabIdx)
                                    val root = stack.first()
                                    val needResetRoot = hadSubPages || !isRootAtDefaultState(tabIdx, root)
                                    if (needResetRoot) {
                                        removeEntryState(tabIdx, stack.removeAt(0))
                                        stack.add(app.allocateNavEntry(defaultRootRouteOf(tabIdx)))
                                    }
                                    if (tabIdx != prevTab) {
                                        app.lastNavTransition = NavTransitionDir.TAB_SWITCH
                                        app.activeNavTab = tabIdx
                                    } else if (hadSubPages) {
                                        app.lastNavTransition = NavTransitionDir.POP
                                    } else if (needResetRoot) {
                                        app.lastNavTransition = NavTransitionDir.TAB_SWITCH
                                    } else {
                                        tabReselectTicks[tabIdx].intValue += 1
                                    }
                                }
                            }
                        }

                        val openBanzukeTab: (String, Boolean) -> Unit = remember(app, stateHolder, captureController) {
                            { bashoId, forceReload ->
                                if (!captureController.isCapturing) {
                                    captureController.dismissPrompt()
                                    pendingNavJob[0]?.cancel()
                                    pendingNavJob[0] = null
                                    val prevTab = app.activeNavTab
                                    if (prevTab != 1) {
                                        clearSubPages(prevTab)
                                    }
                                    val targetBid = bashoId.ifBlank { latestBashoState }
                                    val stack = app.tabBackStacks[1]
                                    val existingRoot = stack.firstOrNull()
                                    val existingLive = existingRoot?.let { app.navLiveContexts[it.id] }
                                    val existingBid = existingRoot?.let {
                                        existingLive?.bashoId?.ifBlank { null }
                                            ?: (it.route as? AppRoute.Banzuke)?.bashoId?.ifBlank { null }
                                    }
                                    val existingClean = existingRoot != null &&
                                        existingBid != null &&
                                        existingBid == targetBid &&
                                        (existingLive?.div ?: 1) == 1 &&
                                        existingLive?.hasFilter != true
                                    if (!forceReload && existingClean) {
                                        val hadSubPages = clearSubPages(1)
                                        if (prevTab != 1) {
                                            app.lastNavTransition = NavTransitionDir.TAB_SWITCH
                                            app.activeNavTab = 1
                                        } else if (hadSubPages) {
                                            app.lastNavTransition = NavTransitionDir.POP
                                        }
                                    } else {
                                        for (idx in stack.lastIndex downTo 0) {
                                            removeEntryState(1, stack.removeAt(idx))
                                        }
                                        stack.add(app.allocateNavEntry(AppRoute.Banzuke(targetBid)))
                                        app.lastNavTransition = NavTransitionDir.TAB_SWITCH
                                        app.activeNavTab = 1
                                    }
                                }
                            }
                        }

                        val openTorikumiTab: (String, Int) -> Unit = remember(app, stateHolder, captureController) {
                            { bashoId, day ->
                                if (!captureController.isCapturing) {
                                    captureController.dismissPrompt()
                                    pendingNavJob[0]?.cancel()
                                    pendingNavJob[0] = null
                                    val prevTab = app.activeNavTab
                                    if (prevTab != 2) {
                                        clearSubPages(prevTab)
                                    }
                                    val targetBid = bashoId.ifBlank { latestTorikumiBashoState.ifBlank { latestBashoState } }
                                    val stack = app.tabBackStacks[2]
                                    for (idx in stack.lastIndex downTo 0) {
                                        removeEntryState(2, stack.removeAt(idx))
                                    }
                                    stack.add(
                                        app.allocateNavEntry(
                                            AppRoute.Torikumi(
                                                bashoId = targetBid,
                                                initialDay = day
                                            )
                                        )
                                    )
                                    app.lastNavTransition = NavTransitionDir.TAB_SWITCH
                                    app.activeNavTab = 2
                                }
                            }
                        }

                        val navigateHome: () -> Unit = remember(selectTab) {
                            { selectTab(0) }
                        }

                        val activeTab = app.activeNavTab.coerceIn(0, GrandSumoApp.TAB_COUNT - 1)
                        val curStack = app.tabBackStacks[activeTab]
                        val curEntry = curStack.lastOrNull() ?: app.tabBackStacks[0].first()

                        val navScope = rememberCoroutineScope()
                        val sumoNavigator = remember(database, push, navScope) {
                            SumoNavigator(
                                openBanzuke = { push(AppRoute.Banzuke(it)) },
                                openRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                openOpponent = { r1, r2 -> push(AppRoute.RikishiOpponent(r1, r2)) },
                                openHeyaByName = { name ->
                                    val clean = name.substringAfterLast("→").trim().removeSuffix("部屋")
                                    if (database.isHeyaNameCacheReady()) {
                                        val cachedHid = database.peekHeyaIdSync(clean)
                                        if (cachedHid != null) {
                                            push(AppRoute.HeyaDetail(cachedHid))
                                        } else if (clean.isNotBlank()) {
                                            push(AppRoute.Search(initialHeya = clean))
                                        }
                                    } else if (clean.isNotBlank()) {
                                        val originTab = app.activeNavTab
                                        val originEntryId = app.tabBackStacks[originTab].lastOrNull()?.id
                                        pendingNavJob[0]?.cancel()
                                        pendingNavJob[0] = navScope.launch {
                                            val resolvedHid = withContext(Dispatchers.IO) { database.resolveHeyaIdSync(clean) }
                                            if (app.activeNavTab == originTab &&
                                                app.tabBackStacks[originTab].lastOrNull()?.id == originEntryId
                                            ) {
                                                if (resolvedHid != null) {
                                                    push(AppRoute.HeyaDetail(resolvedHid))
                                                } else {
                                                    push(AppRoute.Search(initialHeya = clean))
                                                }
                                            }
                                        }
                                    }
                                },
                                openKimariteByName = { kName ->
                                    val cachedIdx = database.peekKimariteIdxSync(kName)
                                    if (cachedIdx != null) {
                                        push(AppRoute.KimariteDetail(cachedIdx))
                                    } else if (kName.isNotBlank()) {
                                        val originTab = app.activeNavTab
                                        val originEntryId = app.tabBackStacks[originTab].lastOrNull()?.id
                                        pendingNavJob[0]?.cancel()
                                        pendingNavJob[0] = navScope.launch {
                                            val resolvedIdx = withContext(Dispatchers.IO) { database.resolveKimariteIdxSync(kName) }
                                            if (resolvedIdx != null &&
                                                app.activeNavTab == originTab &&
                                                app.tabBackStacks[originTab].lastOrNull()?.id == originEntryId
                                            ) {
                                                push(AppRoute.KimariteDetail(resolvedIdx))
                                            }
                                        }
                                    }
                                },
                                openSearchFiltered = { heya, bp, tier, uni ->
                                    push(
                                        AppRoute.Search(
                                            initialHeya = heya,
                                            initialBirthplace = bp,
                                            initialRankTier = tier,
                                            initialUniversity = uni
                                        )
                                    )
                                }
                            )
                        }

                        val shouldInterceptBack = curStack.size > 1 ||
                            activeTab != 0 ||
                            captureController.isCapturing ||
                            captureController.pendingPrompt != null
                        SideEffect {
                            backCallback.isEnabled = shouldInterceptBack
                            captureCancelHandler = {
                                when {
                                    captureController.pendingPrompt != null -> {
                                        captureController.dismissPrompt()
                                        true
                                    }
                                    captureController.isCapturing -> {
                                        captureController.cancelCapture()
                                        true
                                    }
                                    else -> false
                                }
                            }
                        }
                        val screenLayer = rememberGraphicsLayer()

                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(SumoColors.Page)
                        ) {
                            val windowLayout = remember(maxWidth, maxHeight) {
                                SumoWindowLayout(widthDp = maxWidth, heightDp = maxHeight)
                            }
                            CompositionLocalProvider(
                                LocalSumoWindowLayout provides windowLayout,
                                LocalNavigateHome provides navigateHome,
                                LocalSumoNavigator provides sumoNavigator,
                                LocalLongCaptureController provides captureController,
                                LocalIsCapturing provides captureController.isCapturing
                            ) {
                                val screenContent: @Composable () -> Unit = {
                                    AnimatedContent(
                                        targetState = NavSnapshot(
                                            tab = activeTab,
                                            depth = curStack.size,
                                            entry = curEntry,
                                            transition = app.lastNavTransition
                                        ),
                                        contentKey = { "${it.tab}:${it.entry.id}" },
                                        transitionSpec = {
                                            val ease = FastOutSlowInEasing
                                            when {
                                                targetState.tab != initialState.tab ||
                                                    targetState.transition == NavTransitionDir.TAB_SWITCH ->
                                                    sumoOpaqueCrossfade(180)
                                                targetState.transition == NavTransitionDir.PUSH -> (
                                                    slideInHorizontally(tween(240, easing = ease)) { it / 5 } +
                                                        fadeIn(tween(185, easing = ease))
                                                ).togetherWith(
                                                    slideOutHorizontally(tween(240, easing = ease)) { -it / 12 } +
                                                        fadeOut(tween(30, delayMillis = 210, easing = LinearEasing))
                                                ).apply {
                                                    targetContentZIndex = 1f
                                                }
                                                else -> (
                                                    slideInHorizontally(tween(210, easing = ease)) { -it / 12 }
                                                ).togetherWith(
                                                    slideOutHorizontally(tween(210, easing = ease)) { it / 5 } +
                                                        fadeOut(tween(190, easing = ease))
                                                ).apply {
                                                    targetContentZIndex = -1f
                                                }
                                            }
                                        },
                                        label = "routeTransition"
                                    ) { snap ->
                                        val route = snap.entry.route
                                        val isSnapRoot = snap.depth == 1
                                        val snapReselectTickState: State<Int> =
                                            if (isSnapRoot) tabReselectTicks[snap.tab] else ZERO_TAB_RESELECT_TICK
                                        val popThisEntry: () -> Unit = remember(snap.tab, snap.entry.id, popIfTop) {
                                            { popIfTop(snap.tab, snap.entry.id) }
                                        }
                                        val recordLiveContext: (NavLiveContext) -> Unit = remember(snap.tab, snap.entry.id) {
                                            { ctx ->
                                                if (app.tabBackStacks[snap.tab].any { it.id == snap.entry.id }) {
                                                    app.navLiveContexts[snap.entry.id] = ctx
                                                }
                                            }
                                        }
                                        CompositionLocalProvider(LocalTabReselectTick provides snapReselectTickState) {
                                        stateHolder.SaveableStateProvider(stateKeyOf(snap.tab, snap.entry.id)) {
                                            when (route) {
                                                is AppRoute.Home -> HomeScreen(
                                                    app = app,
                                                    db = database,
                                                    onOpenLatestBanzukeTab = { bid -> openBanzukeTab(bid, false) },
                                                    onOpenLatestTorikumiTab = { bid, day -> openTorikumiTab(bid, day) },
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                                    onOpenHeyaList = { push(AppRoute.HeyaList) },
                                                    onOpenKimariteList = { push(AppRoute.Kimarite) },
                                                    onOpenRekidai = { push(AppRoute.Rekidai) },
                                                    onOpenYushoSansho = { push(AppRoute.YushoSansho(it)) },
                                                    onOpenRecords = { push(AppRoute.Records) },
                                                    onOpenDataSync = { push(AppRoute.DataSync) }
                                                )
                                                is AppRoute.Banzuke -> {
                                                    val frozenInitialBasho = rememberSaveable(snap.entry.id) {
                                                        route.bashoId.ifBlank { latestBashoId }
                                                    }
                                                    BanzukeScreen(
                                                        db = database,
                                                        initialBashoId = frozenInitialBasho,
                                                        onBack = if (isSnapRoot) null else popThisEntry,
                                                        onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                        onOpenRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                                        onOpenTorikumi = { push(AppRoute.Torikumi(it)) },
                                                        onActiveStateChanged = { bid, div, hasFilter ->
                                                            recordLiveContext(
                                                                NavLiveContext(bashoId = bid, div = div, hasFilter = hasFilter)
                                                            )
                                                        }
                                                    )
                                                }
                                                is AppRoute.Torikumi -> {
                                                    val frozenInitialBasho = rememberSaveable(snap.entry.id) {
                                                        route.bashoId.ifBlank { latestTorikumiBashoId.ifBlank { latestBashoId } }
                                                    }
                                                    TorikumiScreen(
                                                        db = database,
                                                        initialBashoId = frozenInitialBasho,
                                                        initialDay = route.initialDay,
                                                        initialDiv = route.initialDiv,
                                                        onBack = if (isSnapRoot) null else popThisEntry,
                                                        onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                        onOpenRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                                        onOpenOpponent = { r1, r2 -> push(AppRoute.RikishiOpponent(r1, r2)) },
                                                        onOpenBanzuke = { push(AppRoute.Banzuke(it)) },
                                                        onRefreshLive = { app.runFastLiveRefresh() },
                                                        onActiveStateChanged = { bid, day, div, raceMode, isDefaultDay ->
                                                            recordLiveContext(
                                                                NavLiveContext(
                                                                    bashoId = bid,
                                                                    day = day,
                                                                    div = div,
                                                                    raceMode = raceMode,
                                                                    isDefaultDay = isDefaultDay
                                                                )
                                                            )
                                                        }
                                                    )
                                                }
                                                is AppRoute.Rikishi -> RikishiDetailScreen(
                                                    db = database,
                                                    rikishiId = route.rikishiId,
                                                    onBack = popThisEntry,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenBanzuke = { push(AppRoute.Banzuke(it)) },
                                                    onOpenRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                                    onOpenOpponent = { r1, r2 -> push(AppRoute.RikishiOpponent(r1, r2)) },
                                                    onOpenKimariteBouts = { rid, kName, isWin -> push(AppRoute.RikishiKimariteBouts(rid, kName, isWin)) },
                                                    onOpenHeya = { push(AppRoute.HeyaDetail(it)) }
                                                )
                                                is AppRoute.RikishiBasho -> RikishiBashoScreen(
                                                    db = database,
                                                    rikishiId = route.rikishiId,
                                                    initialBashoId = route.bashoId,
                                                    onBack = popThisEntry,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenBanzuke = { push(AppRoute.Banzuke(it)) },
                                                    onOpenTorikumi = { bid, day, div -> push(AppRoute.Torikumi(bid, day, div)) },
                                                    onOpenRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                                    onOpenOpponent = { r1, r2 -> push(AppRoute.RikishiOpponent(r1, r2)) },
                                                    onOpenKimariteBouts = { rid, kName, isWin -> push(AppRoute.RikishiKimariteBouts(rid, kName, isWin)) },
                                                    onActiveBashoChanged = { bid -> recordLiveContext(NavLiveContext(bashoId = bid)) }
                                                )
                                                is AppRoute.RikishiOpponent -> RikishiOpponentScreen(
                                                    db = database,
                                                    rikishiId = route.rikishiId,
                                                    opponentId = route.opponentId,
                                                    onBack = popThisEntry,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenTorikumi = { bid, day, div -> push(AppRoute.Torikumi(bid, day, div)) }
                                                )
                                                is AppRoute.RikishiKimariteBouts -> RikishiKimariteBoutsScreen(
                                                    db = database,
                                                    rikishiId = route.rikishiId,
                                                    kimariteName = route.kimariteName,
                                                    initialAsWinner = route.asWinner,
                                                    onBack = popThisEntry,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenTorikumi = { bid, day, div -> push(AppRoute.Torikumi(bid, day, div)) },
                                                    onOpenOpponent = { r1, r2 -> push(AppRoute.RikishiOpponent(r1, r2)) },
                                                    onActiveWinnerModeChanged = { isWin ->
                                                        recordLiveContext(NavLiveContext(asWinner = isWin))
                                                    }
                                                )
                                                is AppRoute.Search -> SearchScreen(
                                                    db = database,
                                                    initialHeya = route.initialHeya,
                                                    initialBirthplace = route.initialBirthplace,
                                                    initialRankTier = route.initialRankTier,
                                                    initialUniversity = route.initialUniversity,
                                                    onBack = if (isSnapRoot) null else popThisEntry,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onActiveFilterChanged = { q, ret, heya, bp, tier, uni, sort ->
                                                        recordLiveContext(
                                                            NavLiveContext(
                                                                searchQuery = q,
                                                                searchRetiredFilter = ret,
                                                                searchHeya = heya,
                                                                searchBirthplace = bp,
                                                                searchRankTier = tier,
                                                                searchUniversity = uni,
                                                                searchSortMode = sort
                                                            )
                                                        )
                                                    }
                                                )
                                                is AppRoute.HeyaList -> HeyaListScreen(
                                                    db = database,
                                                    onBack = popThisEntry,
                                                    onOpenHeya = { push(AppRoute.HeyaDetail(it)) }
                                                )
                                                is AppRoute.HeyaDetail -> HeyaDetailScreen(
                                                    db = database,
                                                    heyaId = route.heyaId,
                                                    onBack = popThisEntry,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) }
                                                )
                                                is AppRoute.Kimarite -> KimariteListScreen(
                                                    db = database,
                                                    onBack = popThisEntry,
                                                    onOpenKimariteDetail = { push(AppRoute.KimariteDetail(it)) }
                                                )
                                                is AppRoute.KimariteDetail -> KimariteDetailScreen(
                                                    db = database,
                                                    sekitorikunIdx = route.sekitorikunIdx,
                                                    onBack = popThisEntry,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenTorikumi = { bid, day, div -> push(AppRoute.Torikumi(bid, day, div)) }
                                                )
                                                is AppRoute.Rekidai -> RekidaiScreen(
                                                    db = database,
                                                    onBack = popThisEntry,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) }
                                                )
                                                is AppRoute.YushoSansho -> YushoSanshoScreen(
                                                    db = database,
                                                    initialTab = route.initialTab,
                                                    onBack = popThisEntry,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                                    onOpenBanzuke = { push(AppRoute.Banzuke(it)) }
                                                )
                                                is AppRoute.Records -> RecordsScreen(
                                                    db = database,
                                                    onBack = popThisEntry,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) }
                                                )
                                                is AppRoute.DataSync -> DataSyncScreen(
                                                    app = app,
                                                    db = database,
                                                    onBack = popThisEntry,
                                                    onOpenBanzuke = { push(AppRoute.Banzuke(it)) },
                                                    onOpenTorikumi = { bid, day -> push(AppRoute.Torikumi(bid, day.takeIf { it > 0 }, 1)) },
                                                    onOpenHeyaList = { push(AppRoute.HeyaList) },
                                                    onOpenKimariteList = { push(AppRoute.Kimarite) },
                                                    onOpenRekidai = { push(AppRoute.Rekidai) },
                                                    onOpenYushoSansho = { push(AppRoute.YushoSansho(it)) }
                                                )
                                            }
                                        }
                                        }
                                    }
                                }

                                Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
                                    // Record the ENTIRE app scaffold (TopBar + Content + BottomBar/NavigationRail)
                                    // so saved screenshots are 100% complete app pages while FreezeOverlay sits outside.
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(SumoColors.Page)
                                            .onGloballyPositioned { coords ->
                                                captureController.bindHost(screenLayer, coords.boundsInRoot())
                                            }
                                            .drawWithContent {
                                                if (captureController.isRecordingLayer) {
                                                    screenLayer.record {
                                                        this@drawWithContent.drawContent()
                                                    }
                                                    drawLayer(screenLayer)
                                                } else {
                                                    drawContent()
                                                }
                                            }
                                    ) {
                                        if (windowLayout.useNavigationRail) {
                                            Row(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
                                                GrandSumoNavigationRail(
                                                    activeTab = activeTab,
                                                    isCapturing = captureController.isCapturing,
                                                    onSelectTab = selectTab,
                                                    onCapture = { captureController.requestCapture() }
                                                )
                                                Box(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .fillMaxHeight()
                                                        .background(SumoColors.Page)
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .windowInsetsTopHeight(WindowInsets.statusBars)
                                                            .background(SumoColors.Indigo)
                                                    )
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End))
                                                            .windowInsetsPadding(
                                                                WindowInsets.navigationBars.only(
                                                                    WindowInsetsSides.End + WindowInsetsSides.Bottom
                                                                )
                                                            )
                                                    ) {
                                                        screenContent()
                                                    }
                                                }
                                            }
                                        } else {
                                            Column(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
                                                Box(modifier = Modifier.weight(1f).background(SumoColors.Page)) {
                                                    screenContent()
                                                }
                                                GrandSumoBottomBar(
                                                    activeTab = activeTab,
                                                    isCapturing = captureController.isCapturing,
                                                    onSelectTab = selectTab,
                                                    onCapture = { captureController.requestCapture() }
                                                )
                                            }
                                        }
                                    }

                                    SyncFeedbackOverlay(
                                        app = app,
                                        useNavigationRail = windowLayout.useNavigationRail,
                                        onOpenLatestTorikumi = { bid, day -> openTorikumiTab(bid, day) },
                                        onOpenLatestBanzuke = { bid -> openBanzukeTab(bid, true) }
                                    )

                                    captureController.progress?.let { prog ->
                                        CaptureFreezeOverlay(
                                            progress = prog,
                                            useNavigationRail = windowLayout.useNavigationRail,
                                            onStopEarly = { captureController.requestStopEarly() }
                                        )
                                    }

                                    CaptureResultOverlay(
                                        controller = captureController,
                                        useNavigationRail = windowLayout.useNavigationRail
                                    )

                                    captureController.pendingPrompt?.let { prompt ->
                                        CaptureRangeDialog(
                                            prompt = prompt,
                                            onConfirm = { mode, count -> captureController.confirmPrompt(mode, count) },
                                            onDismiss = { captureController.dismissPrompt() }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncFeedbackOverlay(
    app: GrandSumoApp,
    useNavigationRail: Boolean,
    onOpenLatestTorikumi: (String, Int) -> Unit,
    onOpenLatestBanzuke: (String) -> Unit
) {
    val syncState by app.syncState.collectAsState()
    val toast = syncState.statusToast
    // Home root already renders live progress + feedback cleanly inside its top status bar
    val onHomeRoot = app.activeNavTab == 0 && app.tabBackStacks[0].size <= 1

    Box(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(
                bottom = if (useNavigationRail) 18.dp else 76.dp,
                start = if (useNavigationRail) 84.dp else 16.dp,
                end = 16.dp
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        AnimatedVisibility(
            visible = toast != null && !onHomeRoot,
            enter = fadeIn(tween(220)) + slideInVertically(tween(240)) { it / 2 },
            exit = fadeOut(tween(220)) + slideOutVertically(tween(220)) { it / 2 }
        ) {
            toast?.let { t ->
                val isWarn = t.kind == SyncFeedbackKind.WARNING
                val isErr = t.kind == SyncFeedbackKind.ERROR || t.isError
                val bgColor = when {
                    isErr -> SumoColors.Crimson
                    isWarn -> Color(0xFFB7791F)
                    else -> SumoColors.Indigo
                }
                val borderColor = if (isErr || isWarn) Color.White.copy(alpha = 0.25f) else SumoColors.Gold.copy(alpha = 0.55f)
                val badgeBg = if (isErr || isWarn) Color.White.copy(alpha = 0.22f) else SumoColors.RefreshGreen
                Row(
                    modifier = Modifier
                        .shadow(6.dp, RoundedCornerShape(24.dp))
                        .clip(RoundedCornerShape(24.dp))
                        .background(bgColor)
                        .border(1.dp, borderColor, RoundedCornerShape(24.dp))
                        .clickable {
                            app.dismissStatusToast()
                            val jump = t.jumpTarget
                            val jumpBz = t.jumpBanzukeBashoId
                            if (!isErr) {
                                when {
                                    jump != null -> onOpenLatestTorikumi(jump.first, jump.second)
                                    jumpBz != null -> onOpenLatestBanzuke(jumpBz)
                                }
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(badgeBg),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isErr || isWarn) {
                            Text(
                                "!",
                                style = SumoTightTextStyle,
                                color = Color.White,
                                fontSize = 11.sp,
                                lineHeight = 11.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        } else {
                            CheckIconGlyph(color = Color.White, size = 10.dp)
                        }
                    }
                    Text(
                        text = t.message,
                        color = Color.White,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!t.isError && (t.jumpTarget != null || t.jumpBanzukeBashoId != null)) {
                        Text(
                            text = if (t.jumpTarget != null) "取組へ ›" else "番付へ ›",
                            style = SumoTightTextStyle,
                            color = SumoColors.Gold,
                            fontSize = 11.5.sp,
                            lineHeight = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

/**
 * Keeps the viewport visually frozen while LongCaptureController silently renders slices underneath,
 * preventing dizzying auto-scroll visuals and absorbing stray touches.
 */
@Composable
private fun CaptureFreezeOverlay(
    progress: CaptureProgressState,
    useNavigationRail: Boolean,
    onStopEarly: () -> Unit
) {
    val noRipple = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(interactionSource = noRipple, indication = null, onClick = {})
    ) {
        Image(
            bitmap = progress.frozenFrame,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.FillBounds
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.14f))
        )
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(
                    bottom = if (useNavigationRail) 20.dp else 78.dp,
                    start = if (useNavigationRail) 84.dp else 16.dp,
                    end = 16.dp
                )
                .shadow(8.dp, RoundedCornerShape(24.dp))
                .clip(RoundedCornerShape(24.dp))
                .background(SumoColors.Indigo)
                .border(1.dp, SumoColors.Gold.copy(alpha = 0.65f), RoundedCornerShape(24.dp))
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CircularProgressIndicator(
                color = SumoColors.Gold,
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = progress.statusText,
                style = SumoTightTextStyle,
                color = Color.White,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (progress.canStopEarly && progress.currentStep >= 2) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(SumoColors.Gold.copy(alpha = 0.22f))
                        .border(0.8.dp, SumoColors.Gold.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                        .clickable(onClick = onStopEarly)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "ここまで保存",
                        style = SumoTightTextStyle,
                        color = SumoColors.Gold,
                        fontSize = 11.sp,
                        lineHeight = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun CaptureResultOverlay(
    controller: LongCaptureController,
    useNavigationRail: Boolean
) {
    val toast = controller.resultToast
    LaunchedEffect(toast?.id) {
        if (toast != null) {
            delay(4800L)
            controller.dismissResultToast()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(
                bottom = if (useNavigationRail) 18.dp else 76.dp,
                start = if (useNavigationRail) 84.dp else 16.dp,
                end = 16.dp
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        AnimatedVisibility(
            visible = toast != null,
            enter = fadeIn(tween(200)) + slideInVertically(tween(220)) { it / 2 },
            exit = fadeOut(tween(200)) + slideOutVertically(tween(200)) { it / 2 }
        ) {
            toast?.let { t ->
                val bgColor = if (t.isError) SumoColors.Crimson else SumoColors.Indigo
                val borderColor = if (t.isError) Color.White.copy(alpha = 0.25f) else SumoColors.Gold.copy(alpha = 0.6f)
                val badgeBg = if (t.isError) Color.White.copy(alpha = 0.22f) else SumoColors.RefreshGreen
                Row(
                    modifier = Modifier
                        .shadow(6.dp, RoundedCornerShape(24.dp))
                        .clip(RoundedCornerShape(24.dp))
                        .background(bgColor)
                        .border(1.dp, borderColor, RoundedCornerShape(24.dp))
                        .clickable { controller.dismissResultToast() }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(badgeBg),
                        contentAlignment = Alignment.Center
                    ) {
                        if (t.isError) {
                            val exDamp = denseFontDamp(LocalDensity.current.fontScale, targetMaxScale = 1.05f, minFloor = 0.50f)
                            Text(
                                "!",
                                style = SumoTightTextStyle,
                                color = Color.White,
                                fontSize = (11f * exDamp).sp,
                                lineHeight = (11f * exDamp).sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        } else {
                            CheckIconGlyph(color = Color.White, size = 10.dp)
                        }
                    }
                    Text(
                        text = t.message,
                        color = Color.White,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!t.isError && t.savedUri != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.14f))
                                .clickable {
                                    controller.dismissResultToast()
                                    controller.openSavedImage(t)
                                }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "開く",
                                style = SumoTightTextStyle,
                                color = SumoColors.Gold,
                                fontSize = 11.5.sp,
                                lineHeight = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.14f))
                                .clickable {
                                    controller.dismissResultToast()
                                    controller.shareSavedImage(t)
                                }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "共有",
                                style = SumoTightTextStyle,
                                color = SumoColors.Gold,
                                fontSize = 11.5.sp,
                                lineHeight = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CaptureRangeDialog(
    prompt: CapturePromptState,
    onConfirm: (CaptureMode, Int?) -> Unit,
    onDismiss: () -> Unit
) {
    val numFmt = remember { java.text.NumberFormat.getNumberInstance(java.util.Locale.US) }
    val countFmt = remember(prompt.totalCount) { numFmt.format(prompt.totalCount) }
    var countText by remember(prompt) { mutableStateOf(prompt.defaultCount.toString()) }
    var startFromCurrent by remember(prompt) { mutableStateOf(false) }
    var rejectedOutOfRange by remember(prompt) { mutableStateOf(false) }

    val startIdx = if (startFromCurrent && prompt.isScrolledDown) prompt.currentStartItemOneBased else 1
    val remainingFromStart = (prompt.totalCount - startIdx + 1).coerceAtLeast(1)
    val effectiveMax = minOf(prompt.maxAllowedCount, remainingFromStart)

    val parsedRaw = countText.toIntOrNull()
    val inValidRange = parsedRaw != null && parsedRaw in 1..effectiveMax
    val validCount = if (inValidRange) parsedRaw else null
    val previewCount = validCount ?: effectiveMax.coerceAtMost(prompt.defaultCount)
    val endIdx = (startIdx + previewCount - 1).coerceAtMost(prompt.totalCount)
    val effectiveCount = (endIdx - startIdx + 1).coerceAtLeast(1)

    val canCaptureAll = prompt.totalCount <= prompt.maxAllowedCount
    val isFullListSelected = canCaptureAll && inValidRange && !startFromCurrent && startIdx == 1 && endIdx >= prompt.totalCount
    val showRangeError = rejectedOutOfRange || (countText.isNotEmpty() && !inValidRange)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SumoColors.Page,
        title = {
            Text(
                text = "保存する件数を選択",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = SumoColors.Heading
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "全${countFmt}${prompt.unit}の中から保存する件数を選ぶか、任意の数を入力してください。",
                    fontSize = 12.5.sp,
                    color = SumoColors.Text,
                    lineHeight = 18.sp
                )

                // Preset item-count selector row:
                // - When totalCount <= maxAllowedCount (<= 150 / 60): shows presets + 「全件(数量)」
                // - When totalCount > maxAllowedCount: shows presets + maxAllowedCount (e.g. 20 / 50 / 100 / 150)
                val numericPresets = remember(prompt.presets, effectiveMax, prompt.totalCount, canCaptureAll) {
                    buildList {
                        prompt.presets.forEach { p -> if (p < effectiveMax) add(p) }
                        if (!canCaptureAll && effectiveMax !in this) {
                            add(effectiveMax)
                        }
                    }
                }
                val totalPillCount = numericPresets.size + if (canCaptureAll) 1 else 0
                val dlgPillDamp = denseFontDamp(LocalDensity.current.fontScale, targetMaxScale = 1.15f, minFloor = 0.56f)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SumoColors.TrayBg)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    numericPresets.forEach { preset ->
                        val isSel = parsedRaw == preset && !isFullListSelected
                        val label = "${preset}${prompt.unit}"
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .heightIn(min = 40.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSel) SumoColors.Indigo else SumoColors.CardBg)
                                .border(
                                    width = if (isSel) 1.dp else 0.5.dp,
                                    color = if (isSel) SumoColors.Gold.copy(alpha = 0.8f) else SumoColors.TableBorder,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable {
                                    countText = preset.toString()
                                    rejectedOutOfRange = false
                                }
                                .padding(horizontal = 2.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            val pillFontSp = (if (totalPillCount >= 5 && label.length >= 4) 10f else 11f) * dlgPillDamp
                            Text(
                                text = label,
                                style = SumoTightTextStyle,
                                fontSize = pillFontSp.sp,
                                lineHeight = (pillFontSp + 2f).sp,
                                fontWeight = if (isSel) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = if (isSel) Color.White else SumoColors.Heading,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                    if (canCaptureAll) {
                        val isAllSel = isFullListSelected
                        Column(
                            modifier = Modifier
                                .weight(1.1f)
                                .fillMaxHeight()
                                .heightIn(min = 40.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isAllSel) SumoColors.Indigo else SumoColors.CardBg)
                                .border(
                                    width = if (isAllSel) 1.dp else 0.5.dp,
                                    color = if (isAllSel) SumoColors.Gold.copy(alpha = 0.8f) else SumoColors.TableBorder,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable {
                                    startFromCurrent = false
                                    countText = prompt.totalCount.toString()
                                    rejectedOutOfRange = false
                                }
                                .padding(horizontal = 2.dp, vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
                        ) {
                            Text(
                                text = "全件",
                                style = SumoTightTextStyle,
                                fontSize = (11f * dlgPillDamp).sp,
                                lineHeight = (13f * dlgPillDamp).sp,
                                fontWeight = if (isAllSel) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = if (isAllSel) SumoColors.Gold else SumoColors.Heading,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = "(${prompt.totalCount})",
                                style = SumoTightTextStyle,
                                fontSize = (9f * dlgPillDamp).sp,
                                lineHeight = (11f * dlgPillDamp).sp,
                                fontWeight = FontWeight.Medium,
                                color = if (isAllSel) Color.White.copy(alpha = 0.9f) else SumoColors.MutedText,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                // Custom count input field: strictly bounded to [1..effectiveMax] with explicit visible range
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = countText,
                        onValueChange = { raw ->
                            val digits = raw.filter { it in '0'..'9' }
                            if (digits.isEmpty()) {
                                countText = ""
                                rejectedOutOfRange = false
                            } else {
                                val normalized = digits.trimStart('0')
                                val num = normalized.toIntOrNull()
                                if (num != null && num in 1..effectiveMax) {
                                    countText = num.toString()
                                    rejectedOutOfRange = false
                                } else {
                                    rejectedOutOfRange = true
                                }
                            }
                        },
                        singleLine = true,
                        isError = showRangeError,
                        label = {
                            Text(
                                "件数を直接入力",
                                fontSize = 11.5.sp
                            )
                        },
                        placeholder = {
                            Text(
                                "1〜${effectiveMax}",
                                fontSize = 12.5.sp,
                                color = SumoColors.MutedText
                            )
                        },
                        suffix = {
                            Text(prompt.unit, fontSize = 12.sp, color = SumoColors.MutedText)
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = if (showRangeError) {
                            "入力可能範囲：1〜${effectiveMax}${prompt.unit}（範囲内の数値を入力してください）"
                        } else {
                            "入力可能範囲：1〜${effectiveMax}${prompt.unit}"
                        },
                        fontSize = 11.sp,
                        fontWeight = if (showRangeError) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (showRangeError) SumoColors.Crimson else SumoColors.MutedText
                    )
                }

                // Optional start-point toggle when user has scrolled down into the list
                if (prompt.isScrolledDown) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(SumoColors.TrayBg)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val topMax = prompt.maxAllowedCount
                        val curMax = minOf(prompt.maxAllowedCount, (prompt.totalCount - prompt.currentStartItemOneBased + 1).coerceAtLeast(1))
                        val topEnd = previewCount.coerceAtMost(topMax)
                        val curStart = prompt.currentStartItemOneBased
                        val curEnd = (curStart + previewCount.coerceAtMost(curMax) - 1).coerceAtMost(prompt.totalCount)
                        listOf(
                            Triple(false, "先頭から", "1〜${topEnd}${prompt.unit}"),
                            Triple(true, "現在位置から", "${curStart}〜${curEnd}${prompt.unit}")
                        ).forEach { (fromCur, titleLbl, rangeLbl) ->
                            val isSel = startFromCurrent == fromCur
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 40.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(if (isSel) SumoColors.GoldSoft else SumoColors.CardBg)
                                    .border(
                                        width = if (isSel) 1.dp else 0.5.dp,
                                        color = if (isSel) SumoColors.Gold else SumoColors.TableBorder,
                                        shape = RoundedCornerShape(7.dp)
                                    )
                                    .clickable {
                                        startFromCurrent = fromCur
                                        rejectedOutOfRange = false
                                        val nextMax = if (fromCur) curMax else topMax
                                        val curNum = countText.toIntOrNull()
                                        if (curNum != null && curNum > nextMax) {
                                            countText = nextMax.toString()
                                        }
                                    }
                                    .padding(horizontal = 4.dp, vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
                            ) {
                                Text(
                                    text = titleLbl,
                                    style = SumoTightTextStyle,
                                    fontSize = 11.sp,
                                    lineHeight = 13.sp,
                                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSel) SumoColors.AwardGold else SumoColors.Heading,
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = rangeLbl,
                                    style = SumoTightTextStyle,
                                    fontSize = 9.5.sp,
                                    lineHeight = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (isSel) SumoColors.AwardGold.copy(alpha = 0.9f) else SumoColors.MutedText,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }

                // Live range summary pill
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(9.dp))
                        .background(SumoColors.IndigoSoft)
                        .border(0.7.dp, SumoColors.Indigo.copy(alpha = 0.25f), RoundedCornerShape(9.dp))
                        .padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "収録範囲",
                        style = SumoTightTextStyle,
                        fontSize = 11.5.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SumoColors.MutedText,
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = when {
                            !inValidRange -> "1〜${effectiveMax}${prompt.unit}を入力"
                            isFullListSelected -> "全${countFmt}${prompt.unit}をすべて収録"
                            else -> "${numFmt.format(startIdx)}〜${numFmt.format(endIdx)}${prompt.unit}（計${effectiveCount}${prompt.unit}）"
                        },
                        style = SumoTightTextStyle,
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (inValidRange) SumoColors.Indigo else SumoColors.MutedText,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Primary + 1-screen action buttons
                val canSubmit = inValidRange
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(0.9f)
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SumoColors.CardBg)
                            .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                            .clickable { onConfirm(CaptureMode.CURRENT_SCREEN_ONLY, null) }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "この画面のみ",
                            style = SumoTightTextStyle,
                            fontSize = 12.sp,
                            lineHeight = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SumoColors.Heading,
                            textAlign = TextAlign.Center
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1.25f)
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (canSubmit) SumoColors.Indigo else SumoColors.TrayBg)
                            .border(
                                1.dp,
                                if (canSubmit) SumoColors.Gold.copy(alpha = 0.8f) else SumoColors.TableBorder,
                                RoundedCornerShape(10.dp)
                            )
                            .clickable(enabled = canSubmit) {
                                val targetCnt = validCount ?: return@clickable
                                val mode = when {
                                    isFullListSelected -> CaptureMode.FULL_FROM_TOP
                                    startFromCurrent && prompt.isScrolledDown -> CaptureMode.COUNT_FROM_CURRENT
                                    else -> CaptureMode.COUNT_FROM_TOP
                                }
                                onConfirm(mode, if (mode == CaptureMode.FULL_FROM_TOP) null else targetCnt)
                            }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = when {
                                !canSubmit -> "件数を入力"
                                isFullListSelected -> "全${countFmt}${prompt.unit}を保存"
                                else -> "${effectiveCount}${prompt.unit}を保存"
                            },
                            style = SumoTightTextStyle,
                            fontSize = 12.5.sp,
                            lineHeight = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (canSubmit) SumoColors.Gold else SumoColors.MutedText,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("キャンセル", color = SumoColors.MutedText, fontWeight = FontWeight.SemiBold)
            }
        }
    )
}
