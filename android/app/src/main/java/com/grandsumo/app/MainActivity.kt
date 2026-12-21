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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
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
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.SumoWindowLayout

@Immutable
private data class NavSnapshot(val depth: Int, val route: AppRoute)

@Immutable
sealed interface AppRoute {
    @Immutable data object Home : AppRoute
    @Immutable data class Banzuke(val bashoId: String) : AppRoute
    @Immutable data class Torikumi(val bashoId: String, val initialDay: Int? = null, val initialDiv: Int? = null) : AppRoute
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

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            val stack = app.navBackStack
            if (stack.size > 1) {
                popHandler?.invoke() ?: stack.removeAt(stack.lastIndex)
            } else {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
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
                    LaunchSplashScreen(
                        syncEngine = syncEngine,
                        onReady = {
                            val ok = database.isReady() && database.hasImagesReadyQuick()
                            if (ok) {
                                app.notifyImagesUpdated()
                            }
                            dataReady = ok
                            ok
                        }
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
                            is AppRoute.Banzuke -> "root:Banzuke:${route.bashoId}"
                            is AppRoute.Torikumi -> "root:Torikumi:${route.bashoId}:${route.initialDay ?: ""}"
                            is AppRoute.Search -> "root:Search"
                            is AppRoute.Records -> "root:Records"
                            else -> "root:$route"
                        }

                        fun stateKeyOf(depth: Int, route: AppRoute): String =
                            if (depth == 1) rootStateKey(route) else "$depth:$route"

                        val push: (AppRoute) -> Unit = remember(backStack) {
                            { route -> backStack.add(route) }
                        }
                        val pop: () -> Unit = remember(backStack, stateHolder) {
                            {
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
                                val bid = latestBashoState
                                val toriBid = latestTorikumiBashoState.ifBlank { bid }
                                val target = when (tabIdx) {
                                    0 -> AppRoute.Home
                                    1 -> AppRoute.Banzuke(bid)
                                    2 -> AppRoute.Torikumi(toriBid)
                                    3 -> AppRoute.Search()
                                    else -> AppRoute.Records
                                }
                                // Keep root tab saved states intact; only clear popped detail screens (depth > 1)
                                for (idx in backStack.lastIndex downTo 1) {
                                    stateHolder.removeState(stateKeyOf(idx + 1, backStack[idx]))
                                }
                                if (backStack.size != 1 || backStack[0]::class != target::class) {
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

                        val sumoNavigator = remember(database, push) {
                            SumoNavigator(
                                openBanzuke = { push(AppRoute.Banzuke(it)) },
                                openRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                openOpponent = { r1, r2 -> push(AppRoute.RikishiOpponent(r1, r2)) },
                                openHeyaByName = { name ->
                                    val clean = name.trim().removeSuffix("部屋")
                                    val hid = database.resolveHeyaIdSync(clean)
                                    if (hid != null) {
                                        push(AppRoute.HeyaDetail(hid))
                                    } else if (clean.isNotBlank()) {
                                        push(AppRoute.Search(initialHeya = clean))
                                    }
                                },
                                openKimariteByName = { kName ->
                                    val idx = database.resolveKimariteIdxSync(kName)
                                    if (idx != null) {
                                        push(AppRoute.KimariteDetail(idx))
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
                                LocalSumoNavigator provides sumoNavigator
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
                                    if (windowLayout.useNavigationRail) {
                                        Row(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
                                            GrandSumoNavigationRail(
                                                activeTab = activeBottomTab,
                                                onSelectTab = switchRootTab
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight()
                                                    .background(SumoColors.Page)
                                                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End))
                                                    .navigationBarsPadding()
                                            ) {
                                                screenContent()
                                            }
                                        }
                                    } else {
                                        Column(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
                                            Box(modifier = Modifier.weight(1f).background(SumoColors.Page)) {
                                                screenContent()
                                            }
                                            GrandSumoBottomBar(
                                                activeTab = activeBottomTab,
                                                onSelectTab = switchRootTab
                                            )
                                        }
                                    }

                                    SyncFeedbackOverlay(
                                        app = app,
                                        useNavigationRail = windowLayout.useNavigationRail,
                                        onOpenLatestTorikumi = { bid, day ->
                                            val target = AppRoute.Torikumi(bid, initialDay = day)
                                            if (backStack.lastOrNull() is AppRoute.Torikumi) {
                                                backStack[backStack.lastIndex] = target
                                            } else {
                                                push(target)
                                            }
                                        },
                                        onOpenLatestBanzuke = { bid ->
                                            val target = AppRoute.Banzuke(bid)
                                            if (backStack.lastOrNull() is AppRoute.Banzuke) {
                                                backStack[backStack.lastIndex] = target
                                            } else {
                                                push(target)
                                            }
                                        }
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
