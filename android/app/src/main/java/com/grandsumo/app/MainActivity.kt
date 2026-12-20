package com.grandsumo.app

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.SyncEngine
import com.grandsumo.app.ui.components.GrandSumoBottomBar
import com.grandsumo.app.ui.components.LocalNavigateHome
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.SumoNavigator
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
import com.grandsumo.app.ui.theme.LocalImageReloadTick
import com.grandsumo.app.ui.theme.SumoColors

private enum class NavTransitionKind { PUSH, POP, TAB }
private data class NavSnapshot(val depth: Int, val route: AppRoute)

sealed interface AppRoute {
    data object Home : AppRoute
    data class Banzuke(val bashoId: String) : AppRoute
    data class Torikumi(val bashoId: String, val initialDay: Int? = null, val initialDiv: Int? = null) : AppRoute
    data class Rikishi(val rikishiId: Int) : AppRoute
    data class RikishiBasho(val rikishiId: Int, val bashoId: String?) : AppRoute
    data class RikishiOpponent(val rikishiId: Int, val opponentId: Int) : AppRoute
    data class RikishiKimariteBouts(val rikishiId: Int, val kimariteName: String, val asWinner: Boolean) : AppRoute
    data class Search(
        val initialHeya: String? = null,
        val initialBirthplace: String? = null,
        val initialRankTier: String? = null,
        val initialUniversity: String? = null
    ) : AppRoute
    data object HeyaList : AppRoute
    data class HeyaDetail(val heyaId: Int) : AppRoute
    data object Kimarite : AppRoute
    data class KimariteDetail(val sekitorikunIdx: Int) : AppRoute
    data object Rekidai : AppRoute
    data class YushoSansho(val initialTab: Int = 0) : AppRoute
    data object Records : AppRoute
    data object DataSync : AppRoute
}

class MainActivity : ComponentActivity() {
    private lateinit var database: SumoDatabase
    private lateinit var syncEngine: SyncEngine
    private val backStack = mutableStateListOf<AppRoute>(AppRoute.Home)
    private var popHandler: (() -> Unit)? = null

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (backStack.size > 1) {
                popHandler?.invoke() ?: backStack.removeAt(backStack.lastIndex)
            } else {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        database = SumoDatabase(applicationContext)
        syncEngine = SyncEngine(applicationContext, database)
        onBackPressedDispatcher.addCallback(this, backCallback)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        )

        setContent {
            GrandSumoTheme {
                var dbReady by remember { mutableStateOf(database.isReady()) }
                var latestBashoId by remember { mutableStateOf("202611") }
                var imageReloadTick by remember { mutableIntStateOf(0) }
                var launchSyncBanner by remember { mutableStateOf<String?>(null) }

                // Once DB is ready: load latestBashoId, warm up core metadata caches for 0-frame tab switches,
                // unpack bundled images silently in background, and perform silent Layer A cloud patch check.
                LaunchedEffect(dbReady) {
                    if (dbReady) {
                        database.getOverviewStats().latestBashoId?.let { latestBashoId = it }
                        database.warmUpCoreCaches()
                        val unpacked = syncEngine.unpackBundledImagesInBackground()
                        if (unpacked) {
                            database.clearImagePathCache()
                            imageReloadTick++
                        }
                        if (syncEngine.autoCheckOnLaunch && syncEngine.baseUrl.isNotBlank()) {
                            val res = syncEngine.checkAndApplyCloudPatches()
                            res.onSuccess { msg ->
                                if (msg.contains("適用しました")) {
                                    database.invalidateCaches()
                                    launchSyncBanner = "最新データを自動反映しました"
                                    database.getOverviewStats().latestBashoId?.let { latestBashoId = it }
                                    database.warmUpCoreCaches()
                                }
                            }
                        }
                    }
                }

                if (!dbReady) {
                    LaunchSplashScreen(
                        syncEngine = syncEngine,
                        onReady = { dbReady = database.isReady() }
                    )
                } else {
                    CompositionLocalProvider(LocalImageReloadTick provides imageReloadTick) {
                        val stateHolder = rememberSaveableStateHolder()
                        val stateKeyOf: (Int, AppRoute) -> String = { depth, r -> "$depth:$r" }
                        var lastTransition by remember { mutableStateOf(NavTransitionKind.TAB) }
                        val push: (AppRoute) -> Unit = { route ->
                            lastTransition = NavTransitionKind.PUSH
                            backStack.add(route)
                        }
                        val pop: () -> Unit = {
                            if (backStack.size > 1) {
                                lastTransition = NavTransitionKind.POP
                                backStack.removeAt(backStack.lastIndex)
                            }
                        }
                        popHandler = pop
                        val switchRootTab: (Int) -> Unit = { tabIdx ->
                            val target = when (tabIdx) {
                                0 -> AppRoute.Home
                                1 -> AppRoute.Banzuke(latestBashoId)
                                2 -> AppRoute.Torikumi(latestBashoId)
                                3 -> AppRoute.Search()
                                else -> AppRoute.Records
                            }
                            if (!(backStack.size == 1 && backStack.last() == target)) {
                                lastTransition = NavTransitionKind.TAB
                                backStack.forEachIndexed { idx, r ->
                                    if (idx > 0 || r != target) {
                                        stateHolder.removeState(stateKeyOf(idx + 1, r))
                                    }
                                }
                                backStack.clear()
                                backStack.add(target)
                            }
                        }

                        val cur = backStack.last()
                        val activeBottomTab = when (cur) {
                            is AppRoute.Home -> 0
                            is AppRoute.Banzuke -> 1
                            is AppRoute.Torikumi -> 2
                            is AppRoute.Search, is AppRoute.Rikishi, is AppRoute.RikishiBasho,
                            is AppRoute.RikishiOpponent, is AppRoute.RikishiKimariteBouts -> 3
                            is AppRoute.Records, is AppRoute.YushoSansho, is AppRoute.Kimarite,
                            is AppRoute.KimariteDetail, is AppRoute.Rekidai -> 4
                            else -> 0
                        }
                        val isRootScreen = backStack.size == 1

                        val sumoNavigator = remember(push, switchRootTab) {
                            SumoNavigator(
                                openHome = { switchRootTab(0) },
                                openBanzuke = { push(AppRoute.Banzuke(it)) },
                                openTorikumi = { bid, day, div -> push(AppRoute.Torikumi(bid, day, div)) },
                                openRikishi = { push(AppRoute.Rikishi(it)) },
                                openRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                openOpponent = { r1, r2 -> push(AppRoute.RikishiOpponent(r1, r2)) },
                                openKimariteBouts = { rid, kName, isWin -> push(AppRoute.RikishiKimariteBouts(rid, kName, isWin)) },
                                openHeya = { push(AppRoute.HeyaDetail(it)) },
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

                        Column(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
                            Box(modifier = Modifier.weight(1f).background(SumoColors.Page)) {
                                CompositionLocalProvider(
                                    LocalNavigateHome provides { switchRootTab(0) },
                                    LocalSumoNavigator provides sumoNavigator
                                ) {
                                    AnimatedContent(
                                        targetState = NavSnapshot(backStack.size, cur),
                                        transitionSpec = {
                                            val ease = FastOutSlowInEasing
                                            when (lastTransition) {
                                                NavTransitionKind.PUSH -> (
                                                    slideInHorizontally(tween(220, easing = ease)) { it / 7 } +
                                                        fadeIn(tween(200, easing = ease))
                                                ) togetherWith (
                                                    slideOutHorizontally(tween(180, easing = ease)) { -it / 16 } +
                                                        fadeOut(tween(150, easing = ease))
                                                )
                                                NavTransitionKind.POP -> (
                                                    slideInHorizontally(tween(200, easing = ease)) { -it / 12 } +
                                                        fadeIn(tween(190, easing = ease))
                                                ) togetherWith (
                                                    slideOutHorizontally(tween(180, easing = ease)) { it / 7 } +
                                                        fadeOut(tween(150, easing = ease))
                                                )
                                                NavTransitionKind.TAB -> (
                                                    fadeIn(tween(170, easing = ease))
                                                ) togetherWith (
                                                    fadeOut(tween(140, easing = ease))
                                                )
                                            }
                                        },
                                        label = "routeTransition"
                                    ) { snap ->
                                        val route = snap.route
                                        val isSnapRoot = snap.depth == 1
                                        stateHolder.SaveableStateProvider(stateKeyOf(snap.depth, route)) {
                                            when (route) {
                                                is AppRoute.Home -> HomeScreen(
                                                    db = database,
                                                    syncEngine = syncEngine,
                                                    launchSyncBanner = launchSyncBanner,
                                                    onDataUpdated = { newBid ->
                                                        if (newBid > latestBashoId) latestBashoId = newBid
                                                        imageReloadTick++
                                                    },
                                                    onOpenLatestTorikumi = { bid, day ->
                                                        push(AppRoute.Torikumi(bid, initialDay = day))
                                                    },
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
                                                    initialBashoId = route.bashoId,
                                                    onBack = if (isSnapRoot) null else pop,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                                    onOpenTorikumi = { push(AppRoute.Torikumi(it)) }
                                                )
                                                is AppRoute.Torikumi -> TorikumiScreen(
                                                    db = database,
                                                    syncEngine = syncEngine,
                                                    initialBashoId = route.bashoId,
                                                    initialDay = route.initialDay,
                                                    initialDiv = route.initialDiv,
                                                    onBack = if (isSnapRoot) null else pop,
                                                    onOpenRikishi = { push(AppRoute.Rikishi(it)) },
                                                    onOpenRikishiBasho = { rid, bid -> push(AppRoute.RikishiBasho(rid, bid)) },
                                                    onOpenOpponent = { r1, r2 -> push(AppRoute.RikishiOpponent(r1, r2)) },
                                                    onOpenBanzuke = { push(AppRoute.Banzuke(it)) }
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
                                                    syncEngine = syncEngine,
                                                    onBack = pop,
                                                    onDataUpdated = {
                                                        database.invalidateCaches()
                                                        launchSyncBanner = "データを更新しました"
                                                        imageReloadTick++
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            GrandSumoBottomBar(
                                activeTab = activeBottomTab,
                                onSelectTab = switchRootTab
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        database.close()
    }
}
