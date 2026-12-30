package com.grandsumo.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.DivisionNames
import com.grandsumo.app.data.H2HRecord
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.TorikumiBout
import com.grandsumo.app.data.YushoRaceEntry
import com.grandsumo.app.data.cleanSanyakuRankJp
import com.grandsumo.app.ui.components.BindTabReselectScrollToTop
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.PullRefreshDownIconGlyph
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SegmentedTabGrid
import com.grandsumo.app.ui.components.SumoEmptyState
import com.grandsumo.app.ui.components.SumoTabularTextStyle
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.TopBarActionButton
import com.grandsumo.app.ui.components.cleanRecordRaw
import com.grandsumo.app.ui.components.denseFontDamp
import com.grandsumo.app.ui.components.sumoOpaqueCrossfade
import com.grandsumo.app.ui.components.computeBashoDayIsoDate
import com.grandsumo.app.ui.components.formatBashoIdJp
import com.grandsumo.app.ui.components.formatIsoDateJp
import com.grandsumo.app.ui.components.isKinboshiBout
import com.grandsumo.app.ui.theme.AdaptiveGridRow
import com.grandsumo.app.ui.theme.HoshiStrip
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalIsCapturing
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.theme.ResultMarkGlyph
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberLazyCaptureTarget
import com.grandsumo.app.ui.theme.SumoBorders
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.SumoShapes

private val TORIKUMI_MODE_TABS = listOf(false to "取組一覧", true to "優勝争い")
private val TORIKUMI_SHAPE_12 = SumoShapes.Md
private val TORIKUMI_SHAPE_8 = SumoShapes.Sm
private val TORIKUMI_SHAPE_7 = RoundedCornerShape(7.dp)

@Immutable
private data class TorikumiViewSnapshot(
    val key: String,
    val bashoId: String,
    val day: Int,
    val div: Int,
    val raceMode: Boolean,
    val bouts: List<TorikumiBout>,
    val h2hMap: Map<Pair<Int, Int>, H2HRecord>,
    val yushoRace: List<com.grandsumo.app.data.YushoRaceEntry>,
    val hasUndecided: Boolean = false,
    val senshurakuPlayoffPending: Boolean = false
)

@Composable
fun TorikumiScreen(
    db: SumoDatabase,
    initialBashoId: String,
    initialDay: Int? = null,
    initialDiv: Int? = null,
    onBack: (() -> Unit)?,
    onOpenRikishi: (Int) -> Unit,
    onOpenRikishiBasho: (Int, String) -> Unit,
    onOpenOpponent: (Int, Int) -> Unit,
    onOpenBanzuke: (String) -> Unit,
    onRefreshLive: (suspend () -> Unit)? = null,
    onActiveStateChanged: ((bashoId: String, day: Int?, div: Int, raceMode: Boolean, isDefaultDay: Boolean) -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val dataRevision = LocalDataRevision.current
    var isPullRefreshing by remember { mutableStateOf(false) }

    var todayJstIso by remember { mutableStateOf(LocalDate.now(ZoneId.of("Asia/Tokyo")).toString()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val nowIso = LocalDate.now(ZoneId.of("Asia/Tokyo")).toString()
                if (nowIso != todayJstIso) todayJstIso = nowIso
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(dataRevision) {
        val nowIso = LocalDate.now(ZoneId.of("Asia/Tokyo")).toString()
        if (nowIso != todayJstIso) todayJstIso = nowIso
    }
    // Automatically advance todayJstIso across JST midnight even if TorikumiScreen stays open with no data changes
    LaunchedEffect(todayJstIso) {
        val jst = ZoneId.of("Asia/Tokyo")
        while (true) {
            val nowZdt = ZonedDateTime.now(jst)
            val curIso = nowZdt.toLocalDate().toString()
            if (curIso != todayJstIso) {
                todayJstIso = curIso
                break
            }
            val nextMidnightMs = nowZdt.toLocalDate().plusDays(1).atStartOfDay(jst).toInstant().toEpochMilli() + 1_000L
            val waitMs = (nextMidnightMs - System.currentTimeMillis()).coerceIn(1_000L, 60L * 60_000L)
            delay(waitMs)
        }
    }
    val kimMapRev by db.kimariteCacheVersion.collectAsState()
    LaunchedEffect(dataRevision, kimMapRev) {
        if (db.peekKimariteIdxSync("寄り切り") == null) {
            withContext(Dispatchers.IO) { db.resolveKimariteIdxSync("寄り切り") }
        }
    }
    var allBashos by remember { mutableStateOf(db.peekBashosSince1958()) }
    var selectedBashoId by rememberSaveable(initialBashoId) { mutableStateOf(initialBashoId) }
    val initialDivCode = initialDiv ?: 1
    val peekedInitDays = remember(initialBashoId, initialDivCode, dataRevision) {
        if (initialBashoId.isNotBlank()) db.peekAvailableTorikumiDays(initialBashoId, initialDivCode) else null
    }
    val resolvedInitDay = remember(initialBashoId, initialDay, peekedInitDays, todayJstIso) {
        if (initialDay != null) {
            initialDay
        } else if (peekedInitDays != null) {
            val bashoObj = allBashos.firstOrNull { it.bashoId == initialBashoId }
            val todayInBasho = (1..15).firstOrNull { d -> computeBashoDayIsoDate(bashoObj, d) == todayJstIso }
            todayInBasho ?: peekedInitDays.filter { it <= 15 }.maxOrNull() ?: 1
        } else {
            15
        }
    }
    var selectedDay by rememberSaveable(initialBashoId, initialDay) { mutableIntStateOf(resolvedInitDay) }
    var dayResolved by rememberSaveable(initialBashoId, initialDay) {
        mutableStateOf(initialDay != null || peekedInitDays != null)
    }
    var selectedDiv by rememberSaveable(initialBashoId, initialDiv) { mutableIntStateOf(initialDivCode) }
    var showRaceMode by rememberSaveable(initialBashoId) { mutableStateOf(false) }

    val initialEffDay = if (selectedDay == 16) 15 else selectedDay
    val initialPage = remember {
        if (selectedBashoId.isNotBlank() && dayResolved) {
            db.peekTorikumiPage(selectedBashoId, initialEffDay, selectedDiv, selectedDay == 16)
        } else null
    }
    val initialRace = remember {
        if (selectedBashoId.isNotBlank() && dayResolved) {
            db.peekYushoRace(selectedBashoId, initialEffDay, selectedDiv)
        } else null
    }

    var availableDays by remember(selectedBashoId, selectedDiv) {
        mutableStateOf(db.peekAvailableTorikumiDays(selectedBashoId, selectedDiv))
    }
    var hasPlayoffs by remember(selectedBashoId, selectedDiv) {
        mutableStateOf(
            availableDays?.contains(16)
                ?: (if (selectedBashoId == initialBashoId && selectedDiv == (initialDiv ?: 1)) initialPage?.hasPlayoffs else null)
                ?: false
        )
    }
    var bouts by remember { mutableStateOf(initialPage?.bouts ?: emptyList()) }
    val initSnap = remember {
        val initUndecided = initialPage?.bouts?.let { list ->
            list.isEmpty() || list.any { (it.winnerSide.isNullOrBlank() || it.winnerSide == "none") && !it.isFusensho }
        } ?: false
        when {
            !showRaceMode && initialPage != null -> TorikumiViewSnapshot(
                key = "${selectedBashoId}_${selectedDay}_${selectedDiv}_false",
                bashoId = selectedBashoId,
                day = selectedDay,
                div = selectedDiv,
                raceMode = false,
                bouts = initialPage.bouts,
                h2hMap = initialPage.h2hMap,
                yushoRace = emptyList(),
                hasUndecided = initUndecided,
                senshurakuPlayoffPending = false
            )
            showRaceMode && initialRace != null -> TorikumiViewSnapshot(
                key = "${selectedBashoId}_${selectedDay}_${selectedDiv}_true",
                bashoId = selectedBashoId,
                day = selectedDay,
                div = selectedDiv,
                raceMode = true,
                bouts = emptyList(),
                h2hMap = emptyMap(),
                yushoRace = initialRace,
                hasUndecided = if (initialPage != null) initUndecided else false,
                senshurakuPlayoffPending = false
            )
            else -> null
        }
    }
    var snapshotsByKey by remember {
        mutableStateOf<Map<String, TorikumiViewSnapshot>>(if (initSnap != null) mapOf(initSnap.key to initSnap) else emptyMap())
    }
    var activePageKey by remember { mutableStateOf(initSnap?.key) }
    var lastLoadedKey by remember { mutableStateOf(initSnap?.key) }
    var lastLoadedRev by remember { mutableIntStateOf(if (initSnap != null) dataRevision else -1) }
    var undecidedCheckedKey by remember { mutableStateOf(if (initialPage != null) initSnap?.key else null) }
    var showPicker by remember { mutableStateOf(false) }

    var resolvedDefaultDay by remember(selectedBashoId, selectedDiv) { mutableIntStateOf(resolvedInitDay) }

    LaunchedEffect(selectedBashoId, selectedDay, dayResolved, selectedDiv, showRaceMode, resolvedDefaultDay) {
        if (selectedBashoId.isNotBlank()) {
            val isDefaultDayNow = !dayResolved || selectedDay == resolvedDefaultDay
            onActiveStateChanged?.invoke(
                selectedBashoId,
                if (dayResolved) selectedDay else null,
                selectedDiv,
                showRaceMode,
                isDefaultDayNow
            )
        }
    }

    LaunchedEffect(dataRevision) {
        val loadedBashos = db.peekBashosSince1958().ifEmpty {
            db.getAllBashos()
            db.peekBashosSince1958()
        }
        if (allBashos !== loadedBashos) allBashos = loadedBashos
        if (selectedBashoId.isBlank()) {
            val latestTori = db.getLatestTorikumiBashoId()
            (latestTori ?: loadedBashos.firstOrNull()?.bashoId)?.let { selectedBashoId = it }
        }
    }

    val latestBashoIdInDb = allBashos.firstOrNull()?.bashoId

    // Single-pass resolution of available days + default day + page data in one coroutine
    // so cold-cache switches render immediately without bouncing through a second recomposition hop.
    LaunchedEffect(selectedBashoId, selectedDay, selectedDiv, showRaceMode, dataRevision, todayJstIso, latestBashoIdInDb) {
        if (selectedBashoId.isBlank()) return@LaunchedEffect
        val days = db.peekAvailableTorikumiDays(selectedBashoId, selectedDiv)
            ?: db.getAvailableTorikumiDays(selectedBashoId, selectedDiv)
        availableDays = days
        hasPlayoffs = (16 in days)

        val bashoObj = allBashos.firstOrNull { it.bashoId == selectedBashoId } ?: db.getBasho(selectedBashoId)
        val todayInBasho = (1..15).firstOrNull { d -> computeBashoDayIsoDate(bashoObj, d) == todayJstIso }
        val isLatest = latestBashoIdInDb != null && selectedBashoId == latestBashoIdInDb
        val elapsedInBasho = if (isLatest) {
            (1..15).filter { d -> computeBashoDayIsoDate(bashoObj, d)?.let { it <= todayJstIso } == true }.toSet()
        } else {
            emptySet()
        }

        val computedDefaultDay = todayInBasho ?: days.filter { it <= 15 }.maxOrNull() ?: elapsedInBasho.maxOrNull() ?: 1
        resolvedDefaultDay = computedDefaultDay
        val resolvedDay = if (!dayResolved) {
            // Active match day (todayInBasho): always allow landing on today even before Day N bouts are synced
            computedDefaultDay
        } else if (showRaceMode && selectedDay == 16) {
            days.filter { it <= 15 }.maxOrNull() ?: 15
        } else if (days.isNotEmpty() && selectedDay !in days && selectedDay != todayInBasho && selectedDay !in elapsedInBasho) {
            days.filter { it <= 15 }.maxOrNull() ?: days.max()
        } else {
            selectedDay
        }
        if (showRaceMode && selectedDay == 16 && resolvedDay != selectedDay) {
            selectedDay = resolvedDay
        }

        suspend fun computeSenshurakuPending(undecided: Boolean, preloadedRace: List<YushoRaceEntry>? = null): Boolean {
            val day15Iso = computeBashoDayIsoDate(bashoObj, 15)
            if (!isLatest || resolvedDay != 15 || day15Iso.isNullOrBlank() || day15Iso > todayJstIso || undecided || 16 in days || selectedDiv > 2) {
                return false
            }
            val race = preloadedRace
                ?: db.peekYushoRace(selectedBashoId, 15, selectedDiv)
                ?: db.getYushoRace(selectedBashoId, 15, selectedDiv)
            val maxW = race.firstOrNull()?.wins ?: 0
            return maxW > 0 && race.count { it.wins == maxW } >= 2
        }

        val keyNow = "${selectedBashoId}_${resolvedDay}_${selectedDiv}_$showRaceMode"
        if (lastLoadedKey == keyNow && lastLoadedRev == dataRevision && snapshotsByKey.containsKey(keyNow)) {
            val existingSnap = snapshotsByKey[keyNow]!!
            var effUndecided = existingSnap.hasUndecided
            if (showRaceMode && undecidedCheckedKey != keyNow) {
                val effDay = if (resolvedDay == 16) 15 else resolvedDay
                effUndecided = db.hasUndecidedTorikumiBouts(
                    bashoId = selectedBashoId,
                    divisionCode = selectedDiv,
                    day = effDay,
                    playoffsOnly = (resolvedDay == 16)
                )
                undecidedCheckedKey = keyNow
            }
            val effPlayoffPending = computeSenshurakuPending(
                undecided = effUndecided,
                preloadedRace = if (showRaceMode) existingSnap.yushoRace else null
            )
            if (existingSnap.hasUndecided != effUndecided || existingSnap.senshurakuPlayoffPending != effPlayoffPending) {
                snapshotsByKey = snapshotsByKey + (keyNow to existingSnap.copy(
                    hasUndecided = effUndecided,
                    senshurakuPlayoffPending = effPlayoffPending
                ))
            }
            if (!dayResolved) dayResolved = true
            if (resolvedDay != selectedDay) selectedDay = resolvedDay
            activePageKey = keyNow
            return@LaunchedEffect
        }

        val effectiveDay = if (resolvedDay == 16) 15 else resolvedDay
        val nextSnap = if (showRaceMode) {
            val loadedRace = db.peekYushoRace(selectedBashoId, effectiveDay, selectedDiv)
                ?: db.getYushoRace(selectedBashoId, effectiveDay, selectedDiv)
            val undecided = db.hasUndecidedTorikumiBouts(
                bashoId = selectedBashoId,
                divisionCode = selectedDiv,
                day = effectiveDay,
                playoffsOnly = (resolvedDay == 16)
            )
            val playoffPending = computeSenshurakuPending(undecided = undecided, preloadedRace = loadedRace)
            undecidedCheckedKey = keyNow
            TorikumiViewSnapshot(
                key = keyNow,
                bashoId = selectedBashoId,
                day = resolvedDay,
                div = selectedDiv,
                raceMode = true,
                bouts = emptyList(),
                h2hMap = emptyMap(),
                yushoRace = loadedRace,
                hasUndecided = undecided,
                senshurakuPlayoffPending = playoffPending
            )
        } else {
            val page = db.peekTorikumiPage(selectedBashoId, effectiveDay, selectedDiv, resolvedDay == 16)
                ?: db.getTorikumiPage(
                    bashoId = selectedBashoId,
                    day = effectiveDay,
                    divisionCode = selectedDiv,
                    playoffsOnly = (resolvedDay == 16)
                )
            bouts = page.bouts
            val undecided = page.bouts.isEmpty() ||
                page.bouts.any { (it.winnerSide.isNullOrBlank() || it.winnerSide == "none") && !it.isFusensho }
            val playoffPending = computeSenshurakuPending(undecided = undecided)
            undecidedCheckedKey = keyNow
            TorikumiViewSnapshot(
                key = keyNow,
                bashoId = selectedBashoId,
                day = resolvedDay,
                div = selectedDiv,
                raceMode = false,
                bouts = page.bouts,
                h2hMap = page.h2hMap,
                yushoRace = emptyList(),
                hasUndecided = undecided,
                senshurakuPlayoffPending = playoffPending
            )
        }
        // Keep only the current + previous page snapshots in map; commit day + snapshot atomically
        // so AnimatedContent never flashes blank and re-triggering on selectedDay update is an O(1) no-op.
        val keepPrev = activePageKey?.takeIf { it != keyNow }
        snapshotsByKey = buildMap(2) {
            if (keepPrev != null) snapshotsByKey[keepPrev]?.let { put(keepPrev, it) }
            put(keyNow, nextSnap)
        }
        activePageKey = keyNow
        lastLoadedKey = keyNow
        lastLoadedRev = dataRevision
        if (!dayResolved) dayResolved = true
        if (resolvedDay != selectedDay) selectedDay = resolvedDay
    }

    val currentBasho = remember(allBashos, selectedBashoId) { allBashos.firstOrNull { it.bashoId == selectedBashoId } }
    val displayDateIso = remember(selectedBashoId, selectedDiv, selectedDay, showRaceMode, bouts, currentBasho) {
        val fromBouts = if (!showRaceMode) {
            bouts.firstOrNull {
                it.bashoId == selectedBashoId &&
                    it.divisionCode == selectedDiv &&
                    !it.boutDate.isNullOrBlank() &&
                    ((selectedDay == 16 && it.isPlayoff) || (selectedDay != 16 && !it.isPlayoff && it.day == selectedDay))
            }?.boutDate
        } else null
        fromBouts ?: computeBashoDayIsoDate(currentBasho, selectedDay)
    }
    val dayTitleText = if (selectedDay == 16) "優勝決定戦" else "${selectedDay}日目"
    val topSubtitle = remember(dayTitleText, displayDateIso) {
        buildString {
            append(dayTitleText)
            formatIsoDateJp(displayDateIso)?.let { append("（$it）") }
        }
    }

    val layout = LocalSumoWindowLayout.current
    val tkFontScale = LocalDensity.current.fontScale
    val isWide = layout.contentWidthDp >= 780.dp
    val isSingleRowDays = isWide && tkFontScale <= 1.25f
    val boutCols = layout.boutColumns
    val screenHPad = if (layout.contentWidthDp < 380.dp) 10.dp else layout.horizontalPadding
    val tkContainerW = layout.contentWidthDp.coerceAtMost(if (isWide) 1180.dp else 780.dp)

    Column(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
        SumoTopBar(
            title = "${currentBasho?.sumodbLabel ?: formatBashoIdJp(selectedBashoId)} ${if (showRaceMode) "優勝争い" else "取組"}",
            subtitle = topSubtitle,
            onBack = onBack,
            actions = {
                TopBarActionButton("番付") { onOpenBanzuke(selectedBashoId) }
                TopBarActionButton("場所") { showPicker = true }
            }
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = if (isWide) 1180.dp else 780.dp)
                    .fillMaxSize()
            ) {
        if (isWide) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = screenHPad, end = screenHPad, top = 7.dp, bottom = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SegmentedTabGrid(
                    items = TORIKUMI_MODE_TABS,
                    selected = showRaceMode,
                    columnsPerRow = 2,
                    modifier = Modifier.weight(0.32f),
                    onSelect = { nextRace ->
                        showRaceMode = nextRace
                        if (nextRace && selectedDay == 16) {
                            selectedDay = availableDays?.filter { it <= 15 }?.maxOrNull() ?: 15
                        }
                    }
                )
                Row(
                    modifier = Modifier
                        .weight(0.68f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SumoColors.TrayBg)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    DivisionNames.TORIKUMI_DIVS.forEach { (code, name) ->
                        TorikumiDivisionTab(
                            label = name,
                            selected = selectedDiv == code,
                            modifier = Modifier.weight(1f),
                            onClick = { selectedDiv = code }
                        )
                    }
                }
            }
        } else {
            SegmentedTabGrid(
                items = TORIKUMI_MODE_TABS,
                selected = showRaceMode,
                columnsPerRow = 2,
                modifier = Modifier.padding(start = screenHPad, end = screenHPad, top = 7.dp, bottom = 5.dp),
                onSelect = { nextRace ->
                    showRaceMode = nextRace
                    if (nextRace && selectedDay == 16) {
                        selectedDay = availableDays?.filter { it <= 15 }?.maxOrNull() ?: 15
                    }
                }
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = screenHPad, end = screenHPad, bottom = 5.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(SumoColors.TrayBg)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                DivisionNames.TORIKUMI_DIVS.forEach { (code, name) ->
                    TorikumiDivisionTab(
                        label = name,
                        selected = selectedDiv == code,
                        modifier = Modifier.weight(1f),
                        onClick = { selectedDiv = code }
                    )
                }
            }
        }

        // Day Grid: 1 full row (16 cells) on wide tablets >= 780dp, 2 rows (8+8 cells) on phones & portrait tablets
        // Always show all 15 days + 決定戦; days without published torikumi (or no playoff) are grey & disabled.
        val dayRow1 = remember { (1..8).toList() }
        val dayRow2 = remember {
            buildList {
                for (d in 9..15) add(d to "${d}日")
                add(16 to "決定戦")
            }
        }
        val allDays = remember {
            buildList {
                for (d in 1..15) add(d to "${d}日")
                add(16 to "決")
            }
        }
        val todayInCurrentBasho = remember(currentBasho, todayJstIso) {
            (1..15).firstOrNull { d -> computeBashoDayIsoDate(currentBasho, d) == todayJstIso }
        }
        val isLatestBasho = latestBashoIdInDb != null && selectedBashoId == latestBashoIdInDb
        val elapsedDaysInLatest = remember(isLatestBasho, currentBasho, todayJstIso) {
            if (!isLatestBasho) emptySet()
            else (1..15).filter { d -> computeBashoDayIsoDate(currentBasho, d)?.let { it <= todayJstIso } == true }.toSet()
        }
        fun isDayEnabled(d: Int): Boolean {
            if (showRaceMode && d == 16) return false
            if (d == todayInCurrentBasho) return true
            if (isLatestBasho && d in elapsedDaysInLatest) return true
            val loaded = availableDays
            return if (loaded != null) {
                d in loaded
            } else {
                if (d == 16) hasPlayoffs else (d == selectedDay)
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = screenHPad, end = screenHPad, bottom = 4.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(SumoColors.TrayBg)
                .padding(3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (isSingleRowDays) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    allDays.forEach { (d, lbl) ->
                        val enabled = isDayEnabled(d)
                        TorikumiDayCell(
                            label = lbl,
                            selected = selectedDay == d,
                            isPlayoff = d == 16,
                            enabled = enabled,
                            modifier = Modifier.weight(1f),
                            onClick = { selectedDay = d; dayResolved = true }
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    dayRow1.forEach { d ->
                        val enabled = isDayEnabled(d)
                        TorikumiDayCell(
                            label = "${d}日",
                            selected = selectedDay == d,
                            isPlayoff = false,
                            enabled = enabled,
                            modifier = Modifier.weight(1f),
                            onClick = { selectedDay = d; dayResolved = true }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    dayRow2.forEach { (d, lbl) ->
                        val enabled = isDayEnabled(d)
                        TorikumiDayCell(
                            label = lbl,
                            selected = selectedDay == d,
                            isPlayoff = d == 16,
                            enabled = enabled,
                            modifier = Modifier.weight(1f),
                            onClick = { selectedDay = d; dayResolved = true }
                        )
                    }
                }
            }
        }

        // Pull-to-Refresh & banner hint are enabled whenever:
        // 1) Viewing today's actual match day (JST) — kept enabled all day even if local bouts look complete,
        //    so late corrections / missing results / playoffs are never blocked.
        // 2) Viewing any elapsed match day in the latest basho whose local bouts are still empty/undecided
        //    or awaiting a Senshuraku playoff (even on subsequent days after the tournament finished).
        // 3) The latest basho has elapsed match days not yet synced locally (or Day 1 is <= 2 days away with empty schedule).
        val latestElapsedDay = elapsedDaysInLatest.maxOrNull()
        val maxSyncedRegularDay = availableDays?.filter { it <= 15 }?.maxOrNull() ?: 0
        val hasUnsyncedElapsedDays = isLatestBasho &&
            latestElapsedDay != null &&
            availableDays != null &&
            maxSyncedRegularDay < latestElapsedDay
        val isPreBashoScheduleWindow = remember(isLatestBasho, currentBasho, todayJstIso, availableDays) {
            if (!isLatestBasho) false
            else {
                val day1Iso = computeBashoDayIsoDate(currentBasho, 1)
                if (day1Iso.isNullOrBlank()) false
                else runCatching {
                    val d1 = LocalDate.parse(day1Iso)
                    val today = LocalDate.parse(todayJstIso)
                    // Keep refresh enabled throughout [d1-2, d1-1] even after Day 1 schedule syncs (for kyujo / Day 2 updates)
                    val inPreWindow = !today.isBefore(d1.minusDays(2)) && today.isBefore(d1)
                    val inActiveEmpty = !today.isBefore(d1) && !today.isAfter(d1.plusDays(15)) && availableDays?.isEmpty() == true
                    inPreWindow || inActiveEmpty
                }.getOrDefault(false)
            }
        }
        val activeSnap = activePageKey?.let { snapshotsByKey[it] }
        val snapMatchesSelection = activeSnap != null &&
            activeSnap.bashoId == selectedBashoId &&
            activeSnap.day == selectedDay &&
            activeSnap.div == selectedDiv &&
            activeSnap.raceMode == showRaceMode
        val effectiveHasUndecided = if (snapMatchesSelection) activeSnap!!.hasUndecided else false
        val effectivePlayoffPending = if (snapMatchesSelection) activeSnap!!.senshurakuPlayoffPending else false
        val isTodayMatchDay = !displayDateIso.isNullOrBlank() && displayDateIso == todayJstIso
        val isPastOrTodayInLatestBasho = isLatestBasho && !displayDateIso.isNullOrBlank() && displayDateIso <= todayJstIso
        val allowPullRefresh = onRefreshLive != null && (
            isTodayMatchDay ||
                (isPastOrTodayInLatestBasho && (effectiveHasUndecided || effectivePlayoffPending)) ||
                hasUnsyncedElapsedDays ||
                isPreBashoScheduleWindow
            )
        val pullState = rememberPullToRefreshState()
        val isCapturing = LocalIsCapturing.current
        val triggerLiveRefresh: () -> Unit = {
            if (!isPullRefreshing && onRefreshLive != null) {
                isPullRefreshing = true
                scope.launch {
                    try {
                        onRefreshLive()
                    } finally {
                        val nowIso = LocalDate.now(ZoneId.of("Asia/Tokyo")).toString()
                        if (nowIso != todayJstIso) todayJstIso = nowIso
                        isPullRefreshing = false
                    }
                }
            }
        }
        val bannerRefreshHint: (@Composable () -> Unit)? =
            if ((allowPullRefresh || isPullRefreshing) && !isCapturing) {
                {
                    TorikumiPullRefreshHint(
                        isRefreshing = isPullRefreshing,
                        pullFraction = { pullState.distanceFraction },
                        onClick = triggerLiveRefresh
                    )
                }
            } else {
                null
            }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pullToRefresh(
                    isRefreshing = isPullRefreshing,
                    state = pullState,
                    enabled = allowPullRefresh,
                    onRefresh = triggerLiveRefresh
                )
        ) {
        AnimatedContent(
            targetState = activePageKey,
            transitionSpec = { sumoOpaqueCrossfade(185) },
            modifier = Modifier.fillMaxSize(),
            label = "torikumiContent"
        ) { pageKey ->
            val snap = pageKey?.let { snapshotsByKey[it] }
            if (snap == null) {
                Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page))
            } else if (snap.raceMode) {
                val snapRace = snap.yushoRace
                val snapDiv = snap.div
                val snapDay = snap.day
                val snapBashoId = snap.bashoId
                val pageListState = rememberLazyListState()
                BindTabReselectScrollToTop(pageListState)
                val raceCols = layout.listColumns
                val raceCaptureTarget = rememberLazyCaptureTarget(
                    listState = pageListState,
                    title = "優勝争い_${snapBashoId}_${DivisionNames.nameOf(snapDiv)}",
                    itemCount = snapRace.size,
                    alwaysFull = true,
                    countUnit = "名",
                    headerItemCount = 1,
                    itemsPerRow = raceCols
                )
                val raceCardW = if (raceCols > 1) {
                    (tkContainerW - screenHPad * 2 - 8.dp * (raceCols - 1)) / raceCols
                } else {
                    tkContainerW - screenHPad * 2
                }
                val raceDamp = denseFontDamp(tkFontScale, targetMaxScale = 1.15f, minFloor = 0.56f)
                val effRaceScale = (tkFontScale * raceDamp).coerceIn(1f, 1.15f)
                val compactRaceCard = raceCardW < 420.dp
                val raceRankW = remember(snapRace, compactRaceCard, effRaceScale) {
                    val maxRender = snapRace.maxOfOrNull { item ->
                        val sp = when {
                            item.rankShortJp.length >= 6 -> 8.5f
                            item.rankShortJp.length == 5 -> 9.5f
                            item.rankShortJp.length == 4 -> 10f
                            else -> 11f
                        }
                        item.rankShortJp.sumOf { ch -> if (ch.code < 128) (sp * 0.62f).toDouble() else sp.toDouble() }.toFloat()
                    } ?: 42f
                    ((maxRender + 4f).coerceIn(if (compactRaceCard) 42f else 50f, if (compactRaceCard) 58f else 66f) * effRaceScale).dp
                }
                val raceNameW = remember(snapRace, compactRaceCard, effRaceScale) {
                    val maxRender = snapRace.maxOfOrNull { item ->
                        val sn = item.shikona.substringBefore(" ")
                        val sp = when {
                            sn.length >= 6 -> 10.5f
                            sn.length == 5 -> 11.5f
                            else -> 12.5f
                        }
                        sn.sumOf { ch -> if (ch.code < 128) (sp * 0.62f).toDouble() else (sp * 1.04f).toDouble() }.toFloat()
                    } ?: 64f
                    ((maxRender + 4f).coerceIn(if (compactRaceCard) 66f else 78f, if (compactRaceCard) 84f else 98f) * effRaceScale).dp
                }
                val raceWlW = ((if (compactRaceCard) 38f else 42f) * effRaceScale).dp
                val grouped = remember(snapRace, snapDiv) {
                    if (snapDiv <= 2) {
                        snapRace.groupBy { "${it.wins}勝" }
                    } else {
                        snapRace.groupBy { "${it.wins}勝${it.losses}敗" }
                    }
                }
                Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
                    LazyColumn(state = pageListState, modifier = Modifier.fillMaxSize().captureViewport(raceCaptureTarget), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        item(key = "race_banner", contentType = "banner") {
                            val raceDayNum = if (snapDay == 16) 15 else snapDay
                            val raceTrailing = if (bannerRefreshHint != null && layout.contentWidthDp < 420.dp) {
                                "${raceDayNum}日目終了"
                            } else {
                                "${raceDayNum}日目終了時点"
                            }
                            SectionBanner(
                                title = "${DivisionNames.nameOf(snapDiv)} 優勝争い",
                                trailing = raceTrailing,
                                horizontalPadding = screenHPad,
                                centerContent = bannerRefreshHint
                            )
                        }
                        if (snapRace.isEmpty()) {
                            item(key = "race_empty", contentType = "empty") {
                                SumoEmptyState(message = "この階級の優勝争いデータはありません")
                            }
                        }
                        grouped.forEach { (groupLabel, list) ->
                            val raceRows = list.chunked(raceCols)
                            item(key = "hdr_$groupLabel", contentType = "group_hdr") {
                                Text(
                                    "$groupLabel（${list.size}名）",
                                    style = SumoTabularTextStyle,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.Indigo,
                                    modifier = Modifier.padding(horizontal = screenHPad, vertical = 4.dp)
                                )
                            }
                            items(raceRows, key = { row -> "race_${row.first().rikishiId}" }, contentType = { "race_row_$raceCols" }) { rowItems ->
                                AdaptiveGridRow(
                                    rowItems = rowItems,
                                    columns = raceCols,
                                    horizontalSpacing = 8.dp,
                                    modifier = Modifier.padding(horizontal = screenHPad)
                                ) { item, itemMod ->
                                    val shortName = remember(item.shikona) { item.shikona.substringBefore(" ") }
                                    val hoshiGlyphDp = when {
                                        raceCardW >= 520.dp -> 9.5.dp
                                        raceCardW >= 420.dp -> 8.dp
                                        raceCardW >= 365.dp -> 7.dp
                                        else -> 6.2.dp
                                    }
                                    val hoshiGapDp = if (raceCardW >= 520.dp) 1.8.dp else 0.8.dp
                                    Row(
                                        modifier = itemMod
                                            .defaultMinSize(minHeight = 44.dp)
                                            .clip(TORIKUMI_SHAPE_12)
                                            .background(SumoColors.CardBg)
                                            .border(SumoBorders.Thin, SumoColors.TableBorder, TORIKUMI_SHAPE_12)
                                            .clickable { onOpenRikishi(item.rikishiId) }
                                            .padding(horizontal = if (compactRaceCard) 8.dp else 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(if (compactRaceCard) 4.dp else 6.dp)
                                    ) {
                                        val raceRankBase = when {
                                            item.rankShortJp.length >= 6 -> 8.5f
                                            item.rankShortJp.length == 5 -> 9.5f
                                            item.rankShortJp.length == 4 -> 10f
                                            else -> 11f
                                        }
                                        val raceRankSp = (raceRankBase * raceDamp).sp
                                        Text(
                                            item.rankShortJp,
                                            style = SumoTightTextStyle,
                                            fontSize = raceRankSp,
                                            lineHeight = (raceRankSp.value + 2f).sp,
                                            color = SumoColors.MutedText,
                                            modifier = Modifier.width(raceRankW)
                                        )
                                        val raceNameBase = when {
                                            shortName.length >= 6 -> 10.5f
                                            shortName.length == 5 -> 11.5f
                                            else -> 12.5f
                                        }
                                        val raceNameSp = (raceNameBase * raceDamp).sp
                                        Text(
                                            shortName,
                                            style = SumoTightTextStyle,
                                            fontSize = raceNameSp,
                                            lineHeight = (raceNameSp.value + 2f).sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SumoColors.Heading,
                                            modifier = Modifier.width(raceNameW)
                                        )
                                        if (snapDiv <= 2) {
                                            val wlSp = (11f * raceDamp).sp
                                            Text(
                                                "${item.wins}-${item.losses}",
                                                style = SumoTabularTextStyle,
                                                fontSize = wlSp,
                                                lineHeight = (wlSp.value + 2f).sp,
                                                fontWeight = FontWeight.Bold,
                                                color = SumoColors.Indigo,
                                                textAlign = TextAlign.Center,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier
                                                    .width(raceWlW)
                                                    .clickable { onOpenRikishiBasho(item.rikishiId, snapBashoId) }
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clickable { onOpenRikishiBasho(item.rikishiId, snapBashoId) }
                                                .horizontalScroll(rememberScrollState())
                                        ) {
                                            HoshiStrip(
                                                item.hoshiUntilDay,
                                                glyphSize = hoshiGlyphDp,
                                                gap = hoshiGapDp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        item(key = "race_tail", contentType = "spacer") { Spacer(Modifier.height(20.dp)) }
                    }
                    ScrollToTopFab(pageListState)
                }
            } else {
                val snapBouts = snap.bouts
                val snapH2h = snap.h2hMap
                val snapDiv = snap.div
                val snapDayTitle = if (snap.day == 16) "優勝決定戦" else "${snap.day}日目"
                val pageListState = rememberLazyListState()
                BindTabReselectScrollToTop(pageListState)
                val boutsCaptureTarget = rememberLazyCaptureTarget(
                    listState = pageListState,
                    title = "取組_${snap.bashoId}_${DivisionNames.nameOf(snapDiv)}_${snapDayTitle}",
                    itemCount = snapBouts.size,
                    alwaysFull = true,
                    countUnit = "番",
                    headerItemCount = if (snapBouts.isNotEmpty()) 2 else 1,
                    itemsPerRow = boutCols
                )
                val boutRows = remember(snapBouts, boutCols) { snapBouts.chunked(boutCols) }
                val boutCardW = if (boutCols > 1) {
                    (tkContainerW - screenHPad * 2 - 8.dp * (boutCols - 1)) / boutCols
                } else {
                    tkContainerW - screenHPad * 2
                }
                val hdrSpineW = if (boutCardW < 380.dp) 74.dp else 80.dp
                val hdrColDamp = denseFontDamp(tkFontScale, targetMaxScale = 1.12f, minFloor = 0.56f)
                Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
                    LazyColumn(state = pageListState, modifier = Modifier.fillMaxSize().captureViewport(boutsCaptureTarget), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        item(key = "bouts_banner", contentType = "banner") {
                            SectionBanner(
                                title = "${DivisionNames.nameOf(snapDiv)} $snapDayTitle",
                                trailing = "${snapBouts.size}番",
                                horizontalPadding = screenHPad,
                                centerContent = bannerRefreshHint
                            )
                        }
                        if (snapBouts.isNotEmpty()) {
                            item(key = "bouts_col_hdr", contentType = "col_hdr") {
                                AdaptiveGridRow(
                                    rowItems = List(boutCols) { it },
                                    columns = boutCols,
                                    horizontalSpacing = 8.dp,
                                    modifier = Modifier.padding(horizontal = screenHPad)
                                ) { _, hdrMod ->
                                    Row(
                                        modifier = hdrMod
                                            .clip(SumoShapes.Sm)
                                            .background(SumoColors.IndigoSoft)
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "東方",
                                            style = SumoTightTextStyle,
                                            fontSize = (11f * hdrColDamp).sp,
                                            lineHeight = (13f * hdrColDamp).sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SumoColors.Indigo,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            "決まり手",
                                            style = SumoTightTextStyle,
                                            fontSize = (10f * hdrColDamp).sp,
                                            lineHeight = (13f * hdrColDamp).sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SumoColors.MutedText,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.width(hdrSpineW)
                                        )
                                        Text(
                                            "西方",
                                            style = SumoTightTextStyle,
                                            fontSize = (11f * hdrColDamp).sp,
                                            lineHeight = (13f * hdrColDamp).sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SumoColors.Indigo,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                        if (snapBouts.isEmpty()) {
                            item(key = "bouts_empty", contentType = "empty") {
                                val emptyMsg = when {
                                    snap.bashoId < "195801" -> "1958年より前の日別取組データは未収録です"
                                    allowPullRefresh -> "この日の取組データはまだ同期されていません"
                                    availableDays?.isEmpty() == true -> "この場所の取組はまだ発表されていません"
                                    else -> "この日の取組データはありません"
                                }
                                SumoEmptyState(
                                    message = emptyMsg,
                                    actionLabel = if (availableDays?.isEmpty() == true && snap.bashoId >= "195801") "この場所の番付を見る" else null,
                                    onAction = if (availableDays?.isEmpty() == true && snap.bashoId >= "195801") {
                                        { onOpenBanzuke(snap.bashoId) }
                                    } else null
                                )
                            }
                        }
                        itemsIndexed(
                            items = boutRows,
                            key = { rowIdx, row ->
                                val f = row.first()
                                "${f.bashoId}_${f.divisionCode}_${f.day}_${f.isPlayoff}_${f.eastRikishiId}_${f.westRikishiId}_$rowIdx"
                            },
                            contentType = { _, _ -> "bout_row_$boutCols" }
                        ) { _, rowItems ->
                            AdaptiveGridRow(
                                rowItems = rowItems,
                                columns = boutCols,
                                horizontalSpacing = 8.dp,
                                modifier = Modifier.padding(horizontal = screenHPad)
                            ) { b, itemMod ->
                                TorikumiBoutRow(
                                    db = db,
                                    bout = b,
                                    h2h = snapH2h[b.eastRikishiId to b.westRikishiId],
                                    cardWidthDp = boutCardW,
                                    modifier = itemMod,
                                    useOuterHorizontalPadding = false,
                                    kimMapRev = kimMapRev,
                                    onOpenRikishi = onOpenRikishi,
                                    onOpenRikishiBasho = { rid -> onOpenRikishiBasho(rid, b.bashoId) },
                                    onOpenOpponent = onOpenOpponent
                                )
                            }
                        }
                        item(key = "bouts_tail", contentType = "spacer") { Spacer(Modifier.height(20.dp)) }
                    }
                    ScrollToTopFab(pageListState)
                }
            }
        }
        if ((allowPullRefresh || isPullRefreshing) && !LocalIsCapturing.current) {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = isPullRefreshing,
                containerColor = SumoColors.CardBg,
                color = SumoColors.Indigo,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }
        }
            }
        }
    }

    if (showPicker) {
        BashoPickerDialog(
            allBashos = allBashos,
            currentBashoId = selectedBashoId,
            onSelect = {
                selectedBashoId = it
                dayResolved = false
                showPicker = false
            },
            onDismiss = { showPicker = false }
        )
    }
}

@Composable
private fun TorikumiPullRefreshHint(
    isRefreshing: Boolean,
    pullFraction: () -> Float,
    onClick: () -> Unit
) {
    val layout = LocalSumoWindowLayout.current
    val fontScale = LocalDensity.current.fontScale
    val textDamp = denseFontDamp(fontScale, targetMaxScale = 1.15f, minFloor = 0.62f)
    val shortHint = fontScale >= 1.5f && layout.contentWidthDp < 400.dp
    val highlighted by remember(isRefreshing) {
        derivedStateOf { isRefreshing || pullFraction() > 0.35f }
    }
    val bgColor = if (highlighted) SumoColors.Indigo.copy(alpha = 0.13f) else SumoColors.IndigoSoft
    val borderColor = if (highlighted) SumoColors.Indigo.copy(alpha = 0.34f) else SumoColors.Indigo.copy(alpha = 0.20f)
    Row(
        modifier = Modifier
            .heightIn(min = 26.dp)
            .clip(CircleShape)
            .background(bgColor)
            .border(SumoBorders.Thin, borderColor, CircleShape)
            .clickable(enabled = !isRefreshing, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (isRefreshing) {
            CircularProgressIndicator(
                modifier = Modifier.size(10.5.dp),
                strokeWidth = 1.6.dp,
                color = SumoColors.Indigo
            )
        } else {
            PullRefreshDownIconGlyph(
                color = SumoColors.Indigo,
                modifier = Modifier
                    .size(11.dp)
                    .graphicsLayer {
                        translationY = pullFraction().coerceIn(0f, 1.2f) * 2.2.dp.toPx()
                    }
            )
        }
        Text(
            text = when {
                isRefreshing -> "更新中..."
                shortHint -> "更新"
                else -> "引いて更新"
            },
            style = SumoTightTextStyle,
            fontSize = (10.5f * textDamp).sp,
            lineHeight = (12f * textDamp).sp,
            fontWeight = FontWeight.SemiBold,
            color = SumoColors.Indigo,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun TorikumiDivisionTab(
    label: String,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val fontScale = LocalDensity.current.fontScale
    val baseDivSp = if (label.length >= 4) 10.5f else 11.5f
    val divFontSp = (baseDivSp * denseFontDamp(fontScale, targetMaxScale = 1.12f, minFloor = 0.56f)).sp
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 32.dp)
            .clip(SumoShapes.Sm)
            .background(if (selected) SumoColors.Indigo else SumoColors.CardBg.copy(alpha = 0.88f))
            .border(
                width = if (selected) SumoBorders.Standard else 0.5.dp,
                color = if (selected) SumoColors.Gold.copy(alpha = 0.75f) else Color.Transparent,
                shape = SumoShapes.Sm
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = SumoTightTextStyle,
            fontSize = divFontSp,
            lineHeight = (divFontSp.value + 1.5f).sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
            color = if (selected) Color.White else SumoColors.Text,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun TorikumiDayCell(
    label: String,
    selected: Boolean,
    isPlayoff: Boolean,
    enabled: Boolean = true,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val activeBg = if (isPlayoff) SumoColors.CrimsonSoft else SumoColors.GoldSoft
    val activeBorder = if (isPlayoff) SumoColors.Crimson.copy(alpha = 0.7f) else SumoColors.Gold
    val activeText = if (isPlayoff) SumoColors.Crimson else SumoColors.AwardGold
    val bgColor = when {
        !enabled -> SumoColors.DisabledCellBg
        selected -> activeBg
        else -> SumoColors.CardBg.copy(alpha = 0.88f)
    }
    val textColor = when {
        !enabled -> SumoColors.MutedText.copy(alpha = 0.50f)
        selected -> activeText
        isPlayoff -> SumoColors.Crimson
        else -> SumoColors.Heading
    }
    val fontScale = LocalDensity.current.fontScale
    val baseDaySp = if (isPlayoff && label.length >= 3) 8.8f else if (isPlayoff) 9.5f else 11f
    val dayFontSp = (baseDaySp * denseFontDamp(fontScale, targetMaxScale = 1.12f, minFloor = 0.56f)).sp
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 32.dp)
            .clip(SumoShapes.Sm)
            .background(bgColor)
            .border(
                width = if (selected && enabled) SumoBorders.Standard else 0.5.dp,
                color = if (selected && enabled) activeBorder else Color.Transparent,
                shape = SumoShapes.Sm
            )
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 1.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = SumoTabularTextStyle,
            fontSize = dayFontSp,
            lineHeight = (dayFontSp.value + 1.5f).sp,
            letterSpacing = if (isPlayoff && label.length >= 3) (-0.5).sp else 0.sp,
            fontWeight = if (selected && enabled) FontWeight.ExtraBold else FontWeight.Medium,
            color = textColor,
            textAlign = TextAlign.Center
        )
    }
}

private fun adaptiveBoutShikonaSp(len: Int) = when {
    len >= 7 -> 10.5.sp
    len == 6 -> 11.5.sp
    len == 5 -> 12.5.sp
    len == 4 -> 13.8.sp
    else -> 15.sp
}

@Composable
fun TorikumiBoutRow(
    db: SumoDatabase,
    bout: TorikumiBout,
    h2h: H2HRecord? = null,
    cardWidthDp: Dp? = null,
    modifier: Modifier = Modifier,
    useOuterHorizontalPadding: Boolean = true,
    kimMapRev: Int = 1,
    onOpenRikishi: (Int) -> Unit,
    onOpenRikishiBasho: ((Int) -> Unit)? = null,
    onOpenOpponent: ((Int, Int) -> Unit)? = null
) {
    val nav = LocalSumoNavigator.current
    val eastWon = bout.winnerSide == "east"
    val westWon = bout.winnerSide == "west"
    val isFusenBout = bout.isFusensho || bout.kimariteName?.trim() == "不戦"
    val isKinboshi = remember(bout) {
        when {
            eastWon -> isKinboshiBout(bout.divisionCode, bout.isPlayoff, isFusenBout, bout.eastRank, bout.westRank, bout.kimariteName)
            westWon -> isKinboshiBout(bout.divisionCode, bout.isPlayoff, isFusenBout, bout.westRank, bout.eastRank, bout.kimariteName)
            else -> false
        }
    }
    val eastMark = when {
        eastWon -> if (isKinboshi) '★' else if (isFusenBout) '□' else '○'
        westWon -> if (isFusenBout) '■' else '●'
        isFusenBout -> '■'
        bout.winnerSide == "draw" -> '△'
        else -> '-'
    }
    val westMark = when {
        westWon -> if (isKinboshi) '★' else if (isFusenBout) '□' else '○'
        eastWon -> if (isFusenBout) '■' else '●'
        isFusenBout -> '■'
        bout.winnerSide == "draw" -> '△'
        else -> '-'
    }
    val eastName = remember(bout.eastShikona) { bout.eastShikona.substringBefore(" ") }
    val westName = remember(bout.westShikona) { bout.westShikona.substringBefore(" ") }
    val eastRec = remember(bout.eastRecordRaw) { cleanRecordRaw(bout.eastRecordRaw) }
    val westRec = remember(bout.westRecordRaw) { cleanRecordRaw(bout.westRecordRaw) }
    val hasAnyRecord = !eastRec.isNullOrBlank() || !westRec.isNullOrBlank()

    // Key on logical bout identity (not auto-increment bout.id which changes on DELETE+INSERT live sync)
    // so live undecided -> decided transitions animate smoothly while historical completed bouts pay zero coroutine overhead
    val wasUndecided = remember(
        bout.bashoId,
        bout.divisionCode,
        bout.day,
        bout.isPlayoff,
        bout.eastRikishiId,
        bout.westRikishiId
    ) { bout.winnerSide.isNullOrBlank() || bout.winnerSide == "none" }
    val eastTargetTint = if (eastWon) SumoColors.WinTint else Color.Transparent
    val westTargetTint = if (westWon) SumoColors.WinTint else Color.Transparent
    val eastTint = if (wasUndecided) {
        val anim by animateColorAsState(targetValue = eastTargetTint, animationSpec = tween(280), label = "eastWinTint")
        anim
    } else eastTargetTint
    val westTint = if (wasUndecided) {
        val anim by animateColorAsState(targetValue = westTargetTint, animationSpec = tween(280), label = "westWinTint")
        anim
    } else westTargetTint

    val layout = LocalSumoWindowLayout.current
    val outerPad = layout.horizontalPadding
    val effectiveCardW = cardWidthDp ?: (layout.contentWidthDp - outerPad * 2)
    val isNarrowCard = effectiveCardW < 380.dp
    val fontScale = LocalDensity.current.fontScale
    val denseScaleFactor = denseFontDamp(fontScale, targetMaxScale = 1.12f, minFloor = 0.56f)
    val centerSpineW = if (isNarrowCard) 74.dp else 80.dp
    val portraitW = if (isNarrowCard) 38.dp else 40.dp
    val portraitH = if (isNarrowCard) 47.5.dp else 50.dp

    // Draw the East/Center/West full-height background bands in drawBehind to eliminate IntrinsicSize.Min double-measure!
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (useOuterHorizontalPadding) Modifier.padding(horizontal = outerPad) else Modifier)
            .clip(TORIKUMI_SHAPE_12)
            .background(SumoColors.CardBg)
            .drawBehind {
                val centerW = centerSpineW.toPx()
                val sideW = ((size.width - centerW) / 2f).coerceAtLeast(0f)
                if (eastTint.alpha > 0f && sideW > 0f) {
                    drawRect(eastTint, Offset.Zero, Size(sideW, size.height))
                }
                drawRect(SumoColors.SurfaceSubtle, Offset(sideW, 0f), Size(centerW, size.height))
                if (westTint.alpha > 0f && sideW > 0f) {
                    drawRect(westTint, Offset(sideW + centerW, 0f), Size(sideW, size.height))
                }
            }
            .border(
                width = if (bout.isPlayoff) SumoBorders.Emphasis else SumoBorders.Thin,
                color = if (bout.isPlayoff) SumoColors.Gold else SumoColors.TableBorder,
                shape = TORIKUMI_SHAPE_12
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // East Side Half
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(enabled = bout.eastRikishiId > 0) { onOpenRikishi(bout.eastRikishiId) }
                .padding(start = 6.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            LocalSumoImage(
                db = db,
                localPath = bout.eastThumbPath,
                contentDescription = eastName,
                modifier = Modifier
                    .width(portraitW)
                    .height(portraitH)
                    .clip(TORIKUMI_SHAPE_8)
                    .border(
                        width = if (eastWon) SumoBorders.Emphasis else SumoBorders.Hairline,
                        color = if (eastWon) SumoColors.Gold else SumoColors.TableBorder,
                        shape = TORIKUMI_SHAPE_8
                    ),
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                placeholderText = eastName,
                maxDecodePx = 160
            )
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)
                ) {
                    if (eastMark != '-') {
                        ResultMarkGlyph(eastMark, size = if (eastMark == '★') 12.5.dp else 10.5.dp)
                    }
                    val eRank = remember(bout.eastRank) { (cleanSanyakuRankJp(bout.eastRank) ?: "").removePrefix("東").trim() }
                    val eRankSp = ((when {
                        eRank.length >= 7 -> 8.5f
                        eRank.length >= 5 -> 9f
                        else -> 10f
                    }) * denseScaleFactor).sp
                    Text(
                        text = eRank,
                        style = SumoTightTextStyle,
                        fontSize = eRankSp,
                        lineHeight = (eRankSp.value + 1.8f).sp,
                        color = SumoColors.MutedText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                val eNameSp = (adaptiveBoutShikonaSp(eastName.length).value * denseScaleFactor).sp
                Text(
                    text = eastName,
                    style = SumoTightTextStyle,
                    fontSize = eNameSp,
                    lineHeight = (eNameSp.value + 1.8f).sp,
                    fontWeight = if (eastWon) FontWeight.ExtraBold else FontWeight.SemiBold,
                    color = if (eastWon) SumoColors.Heading else SumoColors.Text,
                    textAlign = TextAlign.Center
                )
                if (hasAnyRecord) {
                    val recPad = if (onOpenRikishiBasho != null && bout.eastRikishiId > 0) 2.dp else 0.dp
                    if (!eastRec.isNullOrBlank()) {
                        val eRecSp = ((if (eastRec.length >= 8) 9.5f else 11f) * denseScaleFactor).sp
                        Text(
                            text = eastRec,
                            style = SumoTabularTextStyle,
                            fontSize = eRecSp,
                            lineHeight = (eRecSp.value + 1.8f).sp,
                            fontWeight = if (eastWon) FontWeight.Bold else FontWeight.Medium,
                            color = SumoColors.IndigoMid,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.let { m ->
                                if (onOpenRikishiBasho != null && bout.eastRikishiId > 0) {
                                    m.clip(TORIKUMI_SHAPE_7)
                                        .clickable { onOpenRikishiBasho(bout.eastRikishiId) }
                                        .padding(horizontal = 2.dp, vertical = 2.dp)
                                } else m
                            }
                        )
                    } else {
                        Text(
                            text = " ",
                            style = SumoTightTextStyle,
                            fontSize = (11f * denseScaleFactor).sp,
                            lineHeight = (11f * denseScaleFactor + 1.5f).sp,
                            color = Color.Transparent,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(vertical = recPad)
                        )
                    }
                }
            }
        }

        // Center Matchup Spine (Kimarite primary pill + H2H secondary pill)
        Column(
            modifier = Modifier
                .width(centerSpineW)
                .padding(horizontal = 4.dp, vertical = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)
        ) {
            val kim = bout.kimariteName?.trim()?.ifBlank { null }
            val isFusen = bout.isFusensho || kim == "不戦"
            val isDraw = bout.winnerSide == "draw"
            val hasEncyclopedia = remember(kim, isFusen, kimMapRev) {
                !isFusen && kim != null && db.peekKimariteIdxSync(kim) != null
            }
            val displayText = when {
                isFusen -> "不戦"
                kim != null -> kim
                isDraw -> "引分"
                else -> "—"
            }
            val kimBg = when {
                isFusen -> SumoColors.GoldSoft
                hasEncyclopedia -> SumoColors.Indigo
                kim != null || isDraw -> SumoColors.TrayBg
                else -> SumoColors.ChipBg
            }
            val kimFg = when {
                isFusen -> SumoColors.AwardGold
                hasEncyclopedia -> Color.White
                kim != null || isDraw -> SumoColors.Heading
                else -> SumoColors.MutedText
            }
            val kimFontSp = ((when {
                displayText.length >= 7 -> 8.5f
                displayText.length == 6 -> 9f
                displayText.length == 5 -> 9.8f
                else -> 11f
            }) * denseScaleFactor).sp
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(TORIKUMI_SHAPE_7)
                    .background(kimBg)
                    .let { m -> if (hasEncyclopedia) m.clickable { nav.openKimariteByName(kim!!) } else m }
                    .padding(horizontal = 3.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = displayText,
                    style = SumoTightTextStyle,
                    fontSize = kimFontSp,
                    lineHeight = (kimFontSp.value + 2f).sp,
                    letterSpacing = if (displayText.length >= 5) (-0.2).sp else 0.sp,
                    fontWeight = FontWeight.Bold,
                    color = kimFg,
                    textAlign = TextAlign.Center
                )
            }
            if (h2h != null && onOpenOpponent != null && bout.eastRikishiId > 0 && bout.westRikishiId > 0) {
                val isFirstMeeting = h2h.total <= 0
                val h2hSp = ((if (isFirstMeeting) 10.5f else 12.5f) * denseScaleFactor).sp
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(TORIKUMI_SHAPE_7)
                        .clickable { onOpenOpponent(bout.eastRikishiId, bout.westRikishiId) }
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isFirstMeeting) "初対戦" else "${h2h.winsFirst}-${h2h.winsSecond}",
                        style = SumoTabularTextStyle,
                        fontSize = h2hSp,
                        lineHeight = (h2hSp.value + 2f).sp,
                        fontWeight = if (isFirstMeeting) FontWeight.Bold else FontWeight.ExtraBold,
                        letterSpacing = if (isFirstMeeting) 0.sp else 0.3.sp,
                        color = if (isFirstMeeting) SumoColors.MutedText else SumoColors.Link,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        // West Side Half
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(enabled = bout.westRikishiId > 0) { onOpenRikishi(bout.westRikishiId) }
                .padding(start = 4.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)
                ) {
                    val wRank = remember(bout.westRank) { (cleanSanyakuRankJp(bout.westRank) ?: "").removePrefix("西").trim() }
                    val wRankSp = ((when {
                        wRank.length >= 7 -> 8.5f
                        wRank.length >= 5 -> 9f
                        else -> 10f
                    }) * denseScaleFactor).sp
                    Text(
                        text = wRank,
                        style = SumoTightTextStyle,
                        fontSize = wRankSp,
                        lineHeight = (wRankSp.value + 1.8f).sp,
                        color = SumoColors.MutedText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (westMark != '-') {
                        ResultMarkGlyph(westMark, size = if (westMark == '★') 12.5.dp else 10.5.dp)
                    }
                }
                val wNameSp = (adaptiveBoutShikonaSp(westName.length).value * denseScaleFactor).sp
                Text(
                    text = westName,
                    style = SumoTightTextStyle,
                    fontSize = wNameSp,
                    lineHeight = (wNameSp.value + 1.8f).sp,
                    fontWeight = if (westWon) FontWeight.ExtraBold else FontWeight.SemiBold,
                    color = if (westWon) SumoColors.Heading else SumoColors.Text,
                    textAlign = TextAlign.Center
                )
                if (hasAnyRecord) {
                    val recPad = if (onOpenRikishiBasho != null && bout.westRikishiId > 0) 2.dp else 0.dp
                    if (!westRec.isNullOrBlank()) {
                        val wRecSp = ((if (westRec.length >= 8) 9.5f else 11f) * denseScaleFactor).sp
                        Text(
                            text = westRec,
                            style = SumoTabularTextStyle,
                            fontSize = wRecSp,
                            lineHeight = (wRecSp.value + 1.8f).sp,
                            fontWeight = if (westWon) FontWeight.Bold else FontWeight.Medium,
                            color = SumoColors.IndigoMid,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.let { m ->
                                if (onOpenRikishiBasho != null && bout.westRikishiId > 0) {
                                    m.clip(TORIKUMI_SHAPE_7)
                                        .clickable { onOpenRikishiBasho(bout.westRikishiId) }
                                        .padding(horizontal = 2.dp, vertical = 2.dp)
                                } else m
                            }
                        )
                    } else {
                        Text(
                            text = " ",
                            style = SumoTightTextStyle,
                            fontSize = (11f * denseScaleFactor).sp,
                            lineHeight = (11f * denseScaleFactor + 1.5f).sp,
                            color = Color.Transparent,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(vertical = recPad)
                        )
                    }
                }
            }
            LocalSumoImage(
                db = db,
                localPath = bout.westThumbPath,
                contentDescription = westName,
                modifier = Modifier
                    .width(portraitW)
                    .height(portraitH)
                    .clip(TORIKUMI_SHAPE_8)
                    .border(
                        width = if (westWon) SumoBorders.Emphasis else SumoBorders.Hairline,
                        color = if (westWon) SumoColors.Gold else SumoColors.TableBorder,
                        shape = TORIKUMI_SHAPE_8
                    ),
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                placeholderText = westName,
                maxDecodePx = 160
            )
        }
    }
}
