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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.grandsumo.app.ui.components.GrandSumoBottomBar
import com.grandsumo.app.ui.components.GrandSumoNavigationRail
import com.grandsumo.app.ui.components.LocalNavigateHome
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.SumoNavigator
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

@Immutable
private data class NavSnapshot(val depth: Int, val route: AppRoute)

@Immutable
sealed interface AppRoute {
    @Immutable data object Home : AppRoute
    @Immutable data class Banzuke(val bashoId: String, val reloadNonce: Int = 0) : AppRoute
    @Immutable data class Torikumi(
        val bashoId: String,
        val initialDay: Int? = null,
        val initialDiv: Int? = null,
        val reloadNonce: Int = 0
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
    private var popHandler: (() -> Unit)? = null
    private var captureCancelHandler: (() -> Boolean)? = null

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (captureCancelHandler?.invoke() == true) return
            val stack = app.navBackStack
            if (stack.size > 1) {
                popHandler?.invoke() ?: stack.removeAt(stack.lastIndex)
            } else {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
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
                val backStack = app.navBackStack
                val dataRevision by app.dataRevision.collectAsState()
                val imageReloadTick by app.imageReloadTick.collectAsState()

                var dataReady by remember { mutableStateOf(database.hasAllInitialDataQuick()) }
                var latestBashoId by remember { mutableStateOf(database.peekAllBashos().firstOrNull()?.bashoId ?: "") }
                var latestTorikumiBashoId by remember { mutableStateOf(database.peekLatestTorikumiBashoId() ?: latestBashoId) }

                // Verify DB & warm caches off Main Thread so Frame 0 never stalls on SQLite open/WAL switch
                LaunchedEffect(dataReady, dataRevision) {
                    if (dataReady) {
                        val valid = withContext(Dispatchers.IO) {
                            database.isReady() && database.hasImagesReadyQuick()
                        }
                        if (!valid) {
                            app.resetBootstrapForReacquire()
                            dataReady = false
                            return@LaunchedEffect
                        }
                        runCatching { database.getLatestBashoId() }.getOrNull()?.let { latestBashoId = it }
                        runCatching { database.getLatestTorikumiBashoId() }.getOrNull()?.let { latestTorikumiBashoId = it }
                        database.warmUpCoreCaches()
                    }
                }

                LaunchedEffect(dataReady) {
                    if (dataReady && syncEngine.autoCheckOnLaunch && syncEngine.baseUrl.isNotBlank()) {
                        app.startLaunchAutoSyncIfNeeded()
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
                        val stateHolder = rememberSaveableStateHolder()
                        val latestBashoState by rememberUpdatedState(latestBashoId)
                        val latestTorikumiBashoState by rememberUpdatedState(latestTorikumiBashoId)

                        fun rootStateKey(route: AppRoute): String = when (route) {
                            is AppRoute.Home -> "root:Home"
                            is AppRoute.Banzuke -> "root:Banzuke:${route.bashoId}${if (route.reloadNonce > 0) ":r${route.reloadNonce}" else ""}"
                            is AppRoute.Torikumi -> "root:Torikumi:${route.bashoId}:${route.initialDay ?: ""}${if (route.reloadNonce > 0) ":r${route.reloadNonce}" else ""}"
                            is AppRoute.Search -> "root:Search"
                            is AppRoute.Records -> "root:Records"
                            else -> "root:$route"
                        }

                        fun stateKeyOf(depth: Int, route: AppRoute): String =
                            if (depth == 1) rootStateKey(route) else "$depth:$route"

                        val pendingNavJob = remember { arrayOfNulls<Job>(1) }
                        val push: (AppRoute) -> Unit = remember(backStack) {
                            { route -> backStack.add(route) }
                        }
                        val pop: () -> Unit = remember(backStack, stateHolder) {
                            {
                                pendingNavJob[0]?.cancel()
                                pendingNavJob[0] = null
                                if (backStack.size > 1) {
                                    val removedDepth = backStack.size
                                    val removedRoute = backStack.removeAt(backStack.lastIndex)
                                    stateHolder.removeState(stateKeyOf(removedDepth, removedRoute))
                                }
                            }
                        }
                        SideEffect { popHandler = pop }

                        val switchRootTab: (Int) -> Unit = remember(backStack, stateHolder) {
                            { tabIdx ->
                                pendingNavJob[0]?.cancel()
                                pendingNavJob[0] = null
                                val bid = latestBashoState
                                val toriBid = latestTorikumiBashoState.ifBlank { bid }
                                val target = when (tabIdx) {
                                    0 -> AppRoute.Home
                                    1 -> AppRoute.Banzuke(bid)
                                    2 -> AppRoute.Torikumi(toriBid)
                                    3 -> AppRoute.Search()
                                    else -> AppRoute.Records
                                }
                                // Keep normal root tab saved states intact; clear popped detail screens (depth > 1)
                                // and any transient depth-1 reloadNonce / deep-linked day state keys.
                                for (idx in backStack.lastIndex downTo 1) {
                                    stateHolder.removeState(stateKeyOf(idx + 1, backStack[idx]))
                                }
                                val prevRoot = backStack.firstOrNull()
                                if (backStack.size != 1 || prevRoot == null || prevRoot::class != target::class) {
                                    if (prevRoot != null && (
                                            (prevRoot is AppRoute.Banzuke && prevRoot.reloadNonce > 0) ||
                                            (prevRoot is AppRoute.Torikumi && (prevRoot.reloadNonce > 0 || prevRoot.initialDay != null))
                                        )
                                    ) {
                                        stateHolder.removeState(stateKeyOf(1, prevRoot))
                                    }
                                    backStack.clear()
                                    backStack.add(target)
                                }
                            }
                        }

                        val cur = backStack.lastOrNull() ?: AppRoute.Home
                        val rootRoute = backStack.firstOrNull() ?: AppRoute.Home
                        val activeBottomTab = when (rootRoute) {
                            is AppRoute.Home -> 0
                            is AppRoute.Banzuke -> 1
                            is AppRoute.Torikumi -> 2
                            is AppRoute.Search -> 3
                            is AppRoute.Records -> 4
                            else -> 0
                        }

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
                                        val originDepth = backStack.size
                                        val originRoute = backStack.lastOrNull()
                                        pendingNavJob[0]?.cancel()
                                        pendingNavJob[0] = navScope.launch {
                                            val resolvedHid = withContext(Dispatchers.IO) { database.resolveHeyaIdSync(clean) }
                                            if (backStack.size == originDepth && backStack.lastOrNull() == originRoute) {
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
                                        val originDepth = backStack.size
                                        val originRoute = backStack.lastOrNull()
                                        pendingNavJob[0]?.cancel()
                                        pendingNavJob[0] = navScope.launch {
                                            val resolvedIdx = withContext(Dispatchers.IO) { database.resolveKimariteIdxSync(kName) }
                                            if (resolvedIdx != null && backStack.size == originDepth && backStack.lastOrNull() == originRoute) {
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

                        val navigateHome = remember(switchRootTab) { { switchRootTab(0) } }
                        val captureScope = rememberCoroutineScope()
                        val captureController = remember(captureScope) {
                            LongCaptureController(applicationContext, captureScope)
                        }
                        val shouldInterceptBack = backStack.size > 1 ||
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
                                        targetState = NavSnapshot(backStack.size, cur),
                                        transitionSpec = {
                                            val ease = FastOutSlowInEasing
                                            when {
                                                // Push: incoming slides & fades in ON TOP while outgoing stays 100% opaque underneath (zero white washout)
                                                targetState.depth > initialState.depth -> (
                                                    slideInHorizontally(tween(240, easing = ease)) { it / 5 } +
                                                        fadeIn(tween(185, easing = ease))
                                                ).togetherWith(
                                                    slideOutHorizontally(tween(240, easing = ease)) { -it / 12 } +
                                                        fadeOut(tween(30, delayMillis = 210, easing = LinearEasing))
                                                ).apply {
                                                    targetContentZIndex = 1f
                                                }
                                                // Pop: outgoing peels off ON TOP while incoming underneath is 100% opaque from Frame 0 (zero white washout)
                                                targetState.depth < initialState.depth -> (
                                                    slideInHorizontally(tween(210, easing = ease)) { -it / 12 }
                                                ).togetherWith(
                                                    slideOutHorizontally(tween(210, easing = ease)) { it / 5 } +
                                                        fadeOut(tween(190, easing = ease))
                                                ).apply {
                                                    targetContentZIndex = -1f
                                                }
                                                // Root tab switch: 100%-opaque over-blend crossfade (navy TopBar & cards never wash out)
                                                else -> sumoOpaqueCrossfade(180)
                                            }
                                        },
                                        label = "routeTransition"
                                    ) { snap ->
                                        val route = snap.route
                                        val isSnapRoot = snap.depth == 1
                                        stateHolder.SaveableStateProvider(stateKeyOf(snap.depth, route)) {
                                            when (route) {
                                                is AppRoute.Home -> HomeScreen(
                                                    app = app,
                                                    db = database,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                                    onOpenHeyaList = { push(AppRoute.HeyaList) },
                                                    onOpenKimariteList = { push(AppRoute.Kimarite) },
                                                    onOpenRekidai = { push(AppRoute.Rekidai) },
                                                    onOpenYushoSansho = { push(AppRoute.YushoSansho(it)) },
                                                    onOpenDataSync = { push(AppRoute.DataSync) }
                                                )
                                                is AppRoute.Banzuke -> BanzukeScreen(
                                                    db = database,
                                                    initialBashoId = route.bashoId.ifBlank { latestBashoId },
                                                    onBack = if (isSnapRoot) null else pop,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                                    onOpenTorikumi = { push(AppRoute.Torikumi(it)) }
                                                )
                                                is AppRoute.Torikumi -> TorikumiScreen(
                                                    db = database,
                                                    initialBashoId = route.bashoId.ifBlank { latestTorikumiBashoId.ifBlank { latestBashoId } },
                                                    initialDay = route.initialDay,
                                                    initialDiv = route.initialDiv,
                                                    onBack = if (isSnapRoot) null else pop,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                                    onOpenOpponent = { r1, r2 -> push(AppRoute.RikishiOpponent(r1, r2)) },
                                                    onOpenBanzuke = { push(AppRoute.Banzuke(it)) },
                                                    onRefreshLive = { app.runFastLiveRefresh() }
                                                )
                                                is AppRoute.Rikishi -> RikishiDetailScreen(
                                                    db = database,
                                                    rikishiId = route.rikishiId,
                                                    onBack = pop,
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
                                                    onBack = pop,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenBanzuke = { push(AppRoute.Banzuke(it)) },
                                                    onOpenTorikumi = { bid, day, div -> push(AppRoute.Torikumi(bid, day, div)) },
                                                    onOpenRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                                    onOpenOpponent = { r1, r2 -> push(AppRoute.RikishiOpponent(r1, r2)) },
                                                    onOpenKimariteBouts = { rid, kName, isWin -> push(AppRoute.RikishiKimariteBouts(rid, kName, isWin)) }
                                                )
                                                is AppRoute.RikishiOpponent -> RikishiOpponentScreen(
                                                    db = database,
                                                    rikishiId = route.rikishiId,
                                                    opponentId = route.opponentId,
                                                    onBack = pop,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenTorikumi = { bid, day, div -> push(AppRoute.Torikumi(bid, day, div)) }
                                                )
                                                is AppRoute.RikishiKimariteBouts -> RikishiKimariteBoutsScreen(
                                                    db = database,
                                                    rikishiId = route.rikishiId,
                                                    kimariteName = route.kimariteName,
                                                    initialAsWinner = route.asWinner,
                                                    onBack = pop,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenTorikumi = { bid, day, div -> push(AppRoute.Torikumi(bid, day, div)) },
                                                    onOpenOpponent = { r1, r2 -> push(AppRoute.RikishiOpponent(r1, r2)) }
                                                )
                                                is AppRoute.Search -> SearchScreen(
                                                    db = database,
                                                    initialHeya = route.initialHeya,
                                                    initialBirthplace = route.initialBirthplace,
                                                    initialRankTier = route.initialRankTier,
                                                    initialUniversity = route.initialUniversity,
                                                    onBack = if (isSnapRoot) null else pop,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) }
                                                )
                                                is AppRoute.HeyaList -> HeyaListScreen(
                                                    db = database,
                                                    onBack = pop,
                                                    onOpenHeya = { push(AppRoute.HeyaDetail(it)) }
                                                )
                                                is AppRoute.HeyaDetail -> HeyaDetailScreen(
                                                    db = database,
                                                    heyaId = route.heyaId,
                                                    onBack = pop,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) }
                                                )
                                                is AppRoute.Kimarite -> KimariteListScreen(
                                                    db = database,
                                                    onBack = pop,
                                                    onOpenKimariteDetail = { push(AppRoute.KimariteDetail(it)) }
                                                )
                                                is AppRoute.KimariteDetail -> KimariteDetailScreen(
                                                    db = database,
                                                    sekitorikunIdx = route.sekitorikunIdx,
                                                    onBack = pop,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenTorikumi = { bid, day, div -> push(AppRoute.Torikumi(bid, day, div)) }
                                                )
                                                is AppRoute.Rekidai -> RekidaiScreen(
                                                    db = database,
                                                    onBack = pop,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) }
                                                )
                                                is AppRoute.YushoSansho -> YushoSanshoScreen(
                                                    db = database,
                                                    initialTab = route.initialTab,
                                                    onBack = pop,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                                    onOpenBanzuke = { push(AppRoute.Banzuke(it)) }
                                                )
                                                is AppRoute.Records -> RecordsScreen(
                                                    db = database,
                                                    onBack = if (isSnapRoot) null else pop,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) }
                                                )
                                                is AppRoute.DataSync -> DataSyncScreen(
                                                    db = database,
                                                    onBack = pop
                                                )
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
                                                    activeTab = activeBottomTab,
                                                    isCapturing = captureController.isCapturing,
                                                    onSelectTab = switchRootTab,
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
                                                    activeTab = activeBottomTab,
                                                    isCapturing = captureController.isCapturing,
                                                    onSelectTab = switchRootTab,
                                                    onCapture = { captureController.requestCapture() }
                                                )
                                            }
                                        }
                                    }

                                    captureController.progress?.let { prog ->
                                        CaptureFreezeOverlay(
                                            progress = prog,
                                            onStopEarly = { captureController.requestStopEarly() }
                                        )
                                    }

                                    SyncFeedbackOverlay(
                                        app = app,
                                        useNavigationRail = windowLayout.useNavigationRail,
                                        onOpenLatestTorikumi = { bid, day ->
                                            val curTop = backStack.lastOrNull()
                                            if (curTop is AppRoute.Torikumi) {
                                                val target = AppRoute.Torikumi(bid, initialDay = day, reloadNonce = curTop.reloadNonce + 1)
                                                stateHolder.removeState(stateKeyOf(backStack.size, curTop))
                                                backStack[backStack.lastIndex] = target
                                            } else {
                                                push(AppRoute.Torikumi(bid, initialDay = day))
                                            }
                                        },
                                        onOpenLatestBanzuke = { bid ->
                                            val curTop = backStack.lastOrNull()
                                            if (curTop is AppRoute.Banzuke) {
                                                val target = AppRoute.Banzuke(bid, reloadNonce = curTop.reloadNonce + 1)
                                                stateHolder.removeState(stateKeyOf(backStack.size, curTop))
                                                backStack[backStack.lastIndex] = target
                                            } else {
                                                push(AppRoute.Banzuke(bid))
                                            }
                                        }
                                    )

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

    LaunchedEffect(toast?.id) {
        if (toast != null) {
            delay(3200L)
            app.dismissStatusToast()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(bottom = if (useNavigationRail) 18.dp else 76.dp, start = 16.dp, end = 16.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        AnimatedVisibility(
            visible = toast != null,
            enter = fadeIn(tween(220)) + slideInVertically(tween(240)) { it / 2 },
            exit = fadeOut(tween(220)) + slideOutVertically(tween(220)) { it / 2 }
        ) {
            toast?.let { t ->
                val bgColor = if (t.isError) SumoColors.Crimson else SumoColors.Indigo
                val borderColor = if (t.isError) Color.White.copy(alpha = 0.25f) else SumoColors.Gold.copy(alpha = 0.55f)
                val badgeBg = if (t.isError) Color.White.copy(alpha = 0.22f) else SumoColors.RefreshGreen
                val badgeSymbol = if (t.isError) "!" else "✓"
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
                            if (!t.isError) {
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
                        Text(badgeSymbol, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Text(
                        text = t.message,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!t.isError && (t.jumpTarget != null || t.jumpBanzukeBashoId != null)) {
                        Text(
                            text = if (t.jumpTarget != null) "取組へ ›" else "番付へ ›",
                            color = SumoColors.Gold,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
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
                .padding(bottom = 78.dp, start = 16.dp, end = 16.dp)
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
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                softWrap = false
            )
            if (progress.canStopEarly && progress.currentStep >= 2) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(SumoColors.Gold.copy(alpha = 0.22f))
                        .border(0.8.dp, SumoColors.Gold.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                        .clickable(onClick = onStopEarly)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "ここまで保存",
                        color = SumoColors.Gold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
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
            .padding(bottom = if (useNavigationRail) 18.dp else 76.dp, start = 16.dp, end = 16.dp),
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
                        Text(
                            if (t.isError) "!" else "✓",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    Text(
                        text = t.message,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!t.isError && t.savedUri != null) {
                        Text(
                            text = "開く",
                            color = SumoColors.Gold,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            softWrap = false,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.12f))
                                .clickable {
                                    controller.dismissResultToast()
                                    controller.openSavedImage(t)
                                }
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                        Text(
                            text = "共有",
                            color = SumoColors.Gold,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            softWrap = false,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.12f))
                                .clickable {
                                    controller.dismissResultToast()
                                    controller.shareSavedImage(t)
                                }
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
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
                                .height(40.dp)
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
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                fontSize = if (totalPillCount >= 5 && label.length >= 4) 10.5.sp else 11.5.sp,
                                fontWeight = if (isSel) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = if (isSel) Color.White else SumoColors.Heading,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    if (canCaptureAll) {
                        val isAllSel = isFullListSelected
                        Column(
                            modifier = Modifier
                                .weight(1.1f)
                                .height(40.dp)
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
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = "全件",
                                fontSize = 11.sp,
                                fontWeight = if (isAllSel) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = if (isAllSel) SumoColors.Gold else SumoColors.Heading,
                                maxLines = 1,
                                softWrap = false
                            )
                            Text(
                                text = "(${prompt.totalCount})",
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (isAllSel) Color.White.copy(alpha = 0.9f) else SumoColors.MutedText,
                                maxLines = 1,
                                softWrap = false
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
                            false to "先頭から（1〜${topEnd}）",
                            true to "現在位置から（${curStart}〜${curEnd}）"
                        ).forEach { (fromCur, label) ->
                            val isSel = startFromCurrent == fromCur
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(32.dp)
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
                                    .padding(horizontal = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 10.5.sp,
                                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSel) SumoColors.AwardGold else SumoColors.Text,
                                    maxLines = 1,
                                    softWrap = false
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
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "収録範囲",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SumoColors.MutedText
                    )
                    Text(
                        text = when {
                            !inValidRange -> "1〜${effectiveMax}${prompt.unit}を入力"
                            isFullListSelected -> "全${countFmt}${prompt.unit}をすべて収録"
                            else -> "${numFmt.format(startIdx)}〜${numFmt.format(endIdx)}${prompt.unit}（計${effectiveCount}${prompt.unit}）"
                        },
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (inValidRange) SumoColors.Indigo else SumoColors.MutedText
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
                            .height(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SumoColors.CardBg)
                            .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                            .clickable { onConfirm(CaptureMode.CURRENT_SCREEN_ONLY, null) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "この画面のみ",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SumoColors.Heading,
                            softWrap = false
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1.25f)
                            .height(40.dp)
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
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = when {
                                !canSubmit -> "件数を入力"
                                isFullListSelected -> "全${countFmt}${prompt.unit}を保存"
                                else -> "${effectiveCount}${prompt.unit}を保存"
                            },
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (canSubmit) SumoColors.Gold else SumoColors.MutedText,
                            softWrap = false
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
