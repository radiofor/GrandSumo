package com.grandsumo.app.ui.screens

import androidx.compose.animation.Crossfade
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.DivisionNames
import com.grandsumo.app.data.H2HRecord
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.TorikumiBout
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.PlayTriangleGlyph
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SegmentedTabGrid
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.TopBarActionButton
import com.grandsumo.app.ui.components.cleanRecordRaw
import com.grandsumo.app.ui.components.computeBashoDayIsoDate
import com.grandsumo.app.ui.components.formatIsoDateJp
import com.grandsumo.app.ui.components.isKinboshiBout
import com.grandsumo.app.ui.components.openExternalUrl
import com.grandsumo.app.ui.theme.AdaptiveGridRow
import com.grandsumo.app.ui.theme.HoshiStrip
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.theme.ResultMarkGlyph
import com.grandsumo.app.ui.theme.SumoColors

private val TORIKUMI_MODE_TABS = listOf(false to "取組一覧", true to "優勝争い")
private val TORIKUMI_SHAPE_13 = RoundedCornerShape(13.dp)
private val TORIKUMI_SHAPE_10 = RoundedCornerShape(10.dp)
private val TORIKUMI_SHAPE_8 = RoundedCornerShape(8.dp)
private val TORIKUMI_SHAPE_7 = RoundedCornerShape(7.dp)
private val TORIKUMI_WIN_TINT = Color(0xFFFFFBF0)
private val TORIKUMI_SPINE_BG = Color(0xFFF6F8FC)

@OptIn(ExperimentalMaterial3Api::class)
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
    onRefreshLive: (suspend () -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dataRevision = LocalDataRevision.current
    var isPullRefreshing by remember { mutableStateOf(false) }

    var allBashos by remember { mutableStateOf(db.peekBashosSince1958()) }
    var selectedBashoId by rememberSaveable(initialBashoId) { mutableStateOf(initialBashoId) }
    var selectedDay by rememberSaveable(initialBashoId, initialDay) { mutableIntStateOf(initialDay ?: 15) }
    var dayResolved by rememberSaveable(initialBashoId, initialDay) { mutableStateOf(initialDay != null) }
    var selectedDiv by rememberSaveable(initialBashoId, initialDiv) { mutableIntStateOf(initialDiv ?: 1) }
    var showRaceMode by rememberSaveable(initialBashoId) { mutableStateOf(false) }
    var lastScrolledKey by rememberSaveable(initialBashoId) { mutableStateOf("") }

    val initialEffDay = if (selectedDay == 16) 15 else selectedDay
    val initialPage = remember(selectedBashoId, selectedDay, selectedDiv, dayResolved, dataRevision) {
        if (selectedBashoId.isNotBlank() && dayResolved) {
            db.peekTorikumiPage(selectedBashoId, initialEffDay, selectedDiv, selectedDay == 16)
        } else null
    }
    val initialRace = remember(selectedBashoId, selectedDay, selectedDiv, dayResolved, dataRevision) {
        if (selectedBashoId.isNotBlank() && dayResolved) {
            db.peekYushoRace(selectedBashoId, initialEffDay, selectedDiv)
        } else null
    }

    var availableDays by remember(selectedBashoId, selectedDiv) {
        mutableStateOf(db.peekAvailableTorikumiDays(selectedBashoId, selectedDiv))
    }
    var hasPlayoffs by remember {
        mutableStateOf(
            availableDays?.contains(16)
                ?: initialPage?.hasPlayoffs
                ?: db.peekHasPlayoffs(selectedBashoId)
                ?: false
        )
    }
    var bouts by remember { mutableStateOf(initialPage?.bouts ?: emptyList()) }
    var boutsLoaded by remember { mutableStateOf(initialPage != null) }
    var h2hMap by remember { mutableStateOf(initialPage?.h2hMap ?: emptyMap()) }
    var yushoRace by remember { mutableStateOf(initialRace ?: emptyList()) }
    var raceLoaded by remember { mutableStateOf(initialRace != null) }
    var currentDayHasUndecided by remember {
        mutableStateOf(
            initialPage?.bouts?.let { list ->
                list.isEmpty() || list.any { it.winnerSide.isNullOrBlank() || it.winnerSide == "none" }
            } ?: false
        )
    }
    var showPicker by remember { mutableStateOf(false) }
    val matchListState = rememberLazyListState()
    val raceListState = rememberLazyListState()

    LaunchedEffect(dataRevision) {
        val loadedBashos = db.peekBashosSince1958().ifEmpty {
            db.getAllBashos()
            db.peekBashosSince1958()
        }
        if (allBashos !== loadedBashos) allBashos = loadedBashos
        if (selectedBashoId.isBlank()) {
            loadedBashos.firstOrNull()?.bashoId?.let { selectedBashoId = it }
        }
    }

    // Sequenced resolution of available days + playoffs + initial day per (basho, division)
    // so unavailable future days / missing playoffs render grey & disabled and never strand the user.
    val todayJstIso = remember(dataRevision) { LocalDate.now(ZoneId.of("Asia/Tokyo")).toString() }
    LaunchedEffect(selectedBashoId, selectedDiv, dataRevision) {
        if (selectedBashoId.isBlank()) return@LaunchedEffect
        val days = db.getAvailableTorikumiDays(selectedBashoId, selectedDiv)
        availableDays = days
        hasPlayoffs = (16 in days)
        if (!dayResolved) {
            val bashoObj = allBashos.firstOrNull { it.bashoId == selectedBashoId } ?: db.getBasho(selectedBashoId)
            val todayDay = (1..15).firstOrNull { d ->
                d in days && computeBashoDayIsoDate(bashoObj, d) == todayJstIso
            }
            selectedDay = todayDay ?: days.filter { it <= 15 }.maxOrNull() ?: db.getLatestDayWithBouts(selectedBashoId, selectedDiv)
            dayResolved = true
        } else if (days.isNotEmpty() && selectedDay !in days) {
            selectedDay = days.filter { it <= 15 }.maxOrNull() ?: days.max()
        }
    }

    LaunchedEffect(selectedBashoId, selectedDay, selectedDiv, showRaceMode, dayResolved, dataRevision) {
        if (selectedBashoId.isBlank() || !dayResolved) return@LaunchedEffect
        val keyNow = "${selectedBashoId}_${selectedDay}_${selectedDiv}_$showRaceMode"
        val isSamePageRefresh = lastScrolledKey == keyNow
        val effectiveDay = if (selectedDay == 16) 15 else selectedDay
        if (showRaceMode) {
            val cachedRace = db.peekYushoRace(selectedBashoId, effectiveDay, selectedDiv)
            if (cachedRace != null) {
                yushoRace = cachedRace
                raceLoaded = true
            } else {
                if (!isSamePageRefresh) raceLoaded = false
                yushoRace = db.getYushoRace(selectedBashoId, effectiveDay, selectedDiv)
                raceLoaded = true
            }
            currentDayHasUndecided = db.hasUndecidedTorikumiBouts(
                bashoId = selectedBashoId,
                divisionCode = selectedDiv,
                day = effectiveDay,
                playoffsOnly = (selectedDay == 16)
            )
            if (lastScrolledKey.isNotEmpty() && !isSamePageRefresh) {
                raceListState.scrollToItem(0)
            }
        } else {
            val cachedPage = db.peekTorikumiPage(selectedBashoId, effectiveDay, selectedDiv, selectedDay == 16)
            val page = if (cachedPage != null) {
                cachedPage
            } else {
                if (!isSamePageRefresh) boutsLoaded = false
                db.getTorikumiPage(
                    bashoId = selectedBashoId,
                    day = effectiveDay,
                    divisionCode = selectedDiv,
                    playoffsOnly = (selectedDay == 16)
                )
            }
            // Commit bouts + H2H atomically: zero 2-stage layout shift!
            bouts = page.bouts
            h2hMap = page.h2hMap
            boutsLoaded = true
            currentDayHasUndecided = page.bouts.isEmpty() ||
                page.bouts.any { it.winnerSide.isNullOrBlank() || it.winnerSide == "none" }
            if (lastScrolledKey.isNotEmpty() && !isSamePageRefresh) {
                matchListState.scrollToItem(0)
            }
        }
        lastScrolledKey = keyNow
    }

    val currentBasho = remember(allBashos, selectedBashoId) { allBashos.firstOrNull { it.bashoId == selectedBashoId } }
    val displayDateIso = remember(selectedDay, showRaceMode, bouts, currentBasho) {
        val fromBouts = if (!showRaceMode) {
            bouts.firstOrNull {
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
    val isWide = layout.contentWidthDp >= 780.dp
    val boutCols = layout.boutColumns

    Column(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
        SumoTopBar(
            title = "${currentBasho?.sumodbLabel ?: selectedBashoId} 取組",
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
                    .fillMaxSize()
                    .widthIn(max = if (isWide) 1180.dp else 780.dp)
            ) {
        if (isWide) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, top = 7.dp, bottom = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SegmentedTabGrid(
                    items = TORIKUMI_MODE_TABS,
                    selected = showRaceMode,
                    columnsPerRow = 2,
                    modifier = Modifier.weight(0.32f),
                    onSelect = { showRaceMode = it }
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
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 7.dp, bottom = 5.dp),
                onSelect = { showRaceMode = it }
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, bottom = 5.dp)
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
        fun isDayEnabled(d: Int): Boolean {
            val loaded = availableDays
            return if (loaded != null) {
                d in loaded
            } else {
                if (d == 16) hasPlayoffs else true
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, bottom = 4.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(SumoColors.TrayBg)
                .padding(3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (isWide) {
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

        // Pull-to-Refresh is strictly enabled ONLY on today's actual match day (JST) while bouts are still undecided.
        // Once all bouts on today's page have results, or when viewing tomorrow's preview matchups, pull-to-refresh is disabled.
        val allowPullRefresh = onRefreshLive != null &&
            !displayDateIso.isNullOrBlank() &&
            displayDateIso == todayJstIso &&
            currentDayHasUndecided
        val pullState = rememberPullToRefreshState()
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pullToRefresh(
                    isRefreshing = isPullRefreshing,
                    state = pullState,
                    enabled = allowPullRefresh,
                    onRefresh = {
                        if (!isPullRefreshing && onRefreshLive != null) {
                            isPullRefreshing = true
                            scope.launch {
                                try {
                                    onRefreshLive()
                                } finally {
                                    isPullRefreshing = false
                                }
                            }
                        }
                    }
                )
        ) {
        Crossfade(
            targetState = showRaceMode,
            animationSpec = tween(160),
            modifier = Modifier.fillMaxSize(),
            label = "torikumiMode"
        ) { raceMode ->
            if (raceMode) {
                val grouped = remember(yushoRace, selectedDiv) {
                    if (selectedDiv <= 2) {
                        yushoRace.groupBy { "${it.wins}勝" }
                    } else {
                        yushoRace.groupBy { "${it.wins}勝${it.losses}敗" }
                    }
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(state = raceListState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        item(key = "race_banner", contentType = "banner") {
                            SectionBanner("${DivisionNames.nameOf(selectedDiv)} 優勝争い", "${if (selectedDay == 16) 15 else selectedDay}日目終了時点")
                        }
                        if (raceLoaded && yushoRace.isEmpty()) {
                            item(key = "race_empty", contentType = "empty") {
                                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                                    Text("この段位の優勝争いデータはありません", fontSize = 13.sp, color = SumoColors.MutedText)
                                }
                            }
                        }
                        grouped.forEach { (groupLabel, list) ->
                            item(key = "hdr_$groupLabel", contentType = "group_hdr") {
                                Text(
                                    "$groupLabel（${list.size}名）",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.Indigo,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                                )
                            }
                            items(list, key = { "race_${it.rikishiId}" }, contentType = { "race_row" }) { item ->
                                val shortName = remember(item.shikona) { item.shikona.substringBefore(" ") }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp)
                                        .defaultMinSize(minHeight = 44.dp)
                                        .clip(TORIKUMI_SHAPE_10)
                                        .background(SumoColors.CardBg)
                                        .border(0.5.dp, SumoColors.TableBorder, TORIKUMI_SHAPE_10)
                                        .clickable { onOpenRikishi(item.rikishiId) }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        item.rankShortJp,
                                        fontSize = 11.sp,
                                        color = SumoColors.MutedText,
                                        modifier = Modifier.width(50.dp),
                                        softWrap = false
                                    )
                                    Text(
                                        shortName,
                                        fontSize = when {
                                            shortName.length >= 6 -> 10.5.sp
                                            shortName.length == 5 -> 11.5.sp
                                            else -> 12.5.sp
                                        },
                                        fontWeight = FontWeight.Bold,
                                        color = SumoColors.Heading,
                                        modifier = Modifier.width(86.dp),
                                        softWrap = false
                                    )
                                    Text(
                                        "${item.wins}-${item.losses}",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SumoColors.Indigo,
                                        modifier = Modifier
                                            .width(36.dp)
                                            .clickable { onOpenRikishiBasho(item.rikishiId, selectedBashoId) }
                                    )
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable { onOpenRikishiBasho(item.rikishiId, selectedBashoId) }
                                            .horizontalScroll(rememberScrollState())
                                    ) {
                                        HoshiStrip(
                                            item.hoshiUntilDay,
                                            glyphSize = if (layout.isTabletOrWide) 10.dp else 8.dp,
                                            gap = if (layout.isTabletOrWide) 2.dp else 1.dp
                                        )
                                    }
                                }
                            }
                        }
                        item(key = "race_tail", contentType = "spacer") { Spacer(Modifier.height(20.dp)) }
                    }
                    ScrollToTopFab(raceListState)
                }
            } else {
                val boutRows = remember(bouts, boutCols) { bouts.chunked(boutCols) }
                val openYoutube = remember(context) { { url: String -> openExternalUrl(context, url) } }
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(state = matchListState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        item(key = "bouts_banner", contentType = "banner") {
                            SectionBanner("${DivisionNames.nameOf(selectedDiv)} $dayTitleText", if (boutsLoaded) "${bouts.size}番" else "")
                        }
                        if (boutsLoaded && bouts.isEmpty()) {
                            item(key = "bouts_empty", contentType = "empty") {
                                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                                    Text("この日の取組データはありません", fontSize = 13.sp, color = SumoColors.MutedText)
                                }
                            }
                        }
                        items(
                            items = boutRows,
                            key = { row ->
                                val f = row.first()
                                "${f.bashoId}_${f.divisionCode}_${f.day}_${f.isPlayoff}_${f.boutOrder}"
                            },
                            contentType = { "bout_row_$boutCols" }
                        ) { rowItems ->
                            AdaptiveGridRow(
                                rowItems = rowItems,
                                columns = boutCols,
                                horizontalSpacing = 8.dp,
                                modifier = Modifier.padding(horizontal = 10.dp)
                            ) { b, itemMod ->
                                TorikumiBoutRow(
                                    db = db,
                                    bout = b,
                                    h2h = h2hMap[b.eastRikishiId to b.westRikishiId],
                                    modifier = itemMod,
                                    useOuterHorizontalPadding = false,
                                    onOpenRikishi = onOpenRikishi,
                                    onOpenRikishiBasho = { rid -> onOpenRikishiBasho(rid, b.bashoId) },
                                    onOpenOpponent = onOpenOpponent,
                                    onOpenYoutube = openYoutube
                                )
                            }
                        }
                        item(key = "bouts_tail", contentType = "spacer") { Spacer(Modifier.height(20.dp)) }
                    }
                    ScrollToTopFab(matchListState)
                }
            }
        }
        if (allowPullRefresh || isPullRefreshing) {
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
private fun TorikumiDivisionTab(
    label: String,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .height(32.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) SumoColors.Indigo else SumoColors.CardBg.copy(alpha = 0.88f))
            .border(
                width = if (selected) 1.dp else 0.5.dp,
                color = if (selected) SumoColors.Gold.copy(alpha = 0.75f) else Color.Transparent,
                shape = RoundedCornerShape(7.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = if (label.length >= 4) 10.5.sp else 11.5.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
            color = if (selected) Color.White else SumoColors.Text,
            maxLines = 1,
            softWrap = false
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
        !enabled -> Color(0xFFDFE5EE)
        selected -> activeBg
        else -> SumoColors.CardBg.copy(alpha = 0.88f)
    }
    val textColor = when {
        !enabled -> SumoColors.MutedText.copy(alpha = 0.50f)
        selected -> activeText
        isPlayoff -> SumoColors.Crimson
        else -> SumoColors.Heading
    }
    Box(
        modifier = modifier
            .height(32.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(bgColor)
            .border(
                width = if (selected && enabled) 1.dp else 0.5.dp,
                color = if (selected && enabled) activeBorder else Color.Transparent,
                shape = RoundedCornerShape(7.dp)
            )
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 1.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = if (isPlayoff) 9.5.sp else 11.sp,
            fontWeight = if (selected && enabled) FontWeight.ExtraBold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            softWrap = false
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
    modifier: Modifier = Modifier,
    useOuterHorizontalPadding: Boolean = true,
    onOpenRikishi: (Int) -> Unit,
    onOpenRikishiBasho: ((Int) -> Unit)? = null,
    onOpenOpponent: ((Int, Int) -> Unit)? = null,
    onOpenYoutube: (String) -> Unit
) {
    val nav = LocalSumoNavigator.current
    val eastWon = bout.winnerSide == "east"
    val westWon = bout.winnerSide == "west"
    val isKinboshi = remember(bout) {
        when {
            eastWon -> isKinboshiBout(bout.divisionCode, bout.isPlayoff, bout.isFusensho, bout.eastRank, bout.westRank)
            westWon -> isKinboshiBout(bout.divisionCode, bout.isPlayoff, bout.isFusensho, bout.westRank, bout.eastRank)
            else -> false
        }
    }
    val eastMark = when {
        eastWon -> if (isKinboshi) '★' else if (bout.isFusensho) '□' else '○'
        westWon -> if (bout.isFusensho) '■' else '●'
        bout.winnerSide == "draw" -> '△'
        else -> '-'
    }
    val westMark = when {
        westWon -> if (isKinboshi) '★' else if (bout.isFusensho) '□' else '○'
        eastWon -> if (bout.isFusensho) '■' else '●'
        bout.winnerSide == "draw" -> '△'
        else -> '-'
    }
    val eastName = remember(bout.eastShikona) { bout.eastShikona.substringBefore(" ") }
    val westName = remember(bout.westShikona) { bout.westShikona.substringBefore(" ") }
    val eastRec = remember(bout.eastRecordRaw) { cleanRecordRaw(bout.eastRecordRaw) }
    val westRec = remember(bout.westRecordRaw) { cleanRecordRaw(bout.westRecordRaw) }

    // Smoothly animate winner side tint so live score updates arrive gently without jarring snaps
    val eastTint by animateColorAsState(
        targetValue = if (eastWon) TORIKUMI_WIN_TINT else Color.Transparent,
        animationSpec = tween(280),
        label = "eastWinTint"
    )
    val westTint by animateColorAsState(
        targetValue = if (westWon) TORIKUMI_WIN_TINT else Color.Transparent,
        animationSpec = tween(280),
        label = "westWinTint"
    )

    // Draw the East/Center/West full-height background bands in drawBehind to eliminate IntrinsicSize.Min double-measure!
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (useOuterHorizontalPadding) Modifier.padding(horizontal = 10.dp) else Modifier)
            .clip(TORIKUMI_SHAPE_13)
            .background(SumoColors.CardBg)
            .drawBehind {
                val centerW = 80.dp.toPx()
                val sideW = ((size.width - centerW) / 2f).coerceAtLeast(0f)
                if (eastTint.alpha > 0f && sideW > 0f) {
                    drawRect(eastTint, Offset.Zero, Size(sideW, size.height))
                }
                drawRect(TORIKUMI_SPINE_BG, Offset(sideW, 0f), Size(centerW, size.height))
                if (westTint.alpha > 0f && sideW > 0f) {
                    drawRect(westTint, Offset(sideW + centerW, 0f), Size(sideW, size.height))
                }
            }
            .border(
                width = if (bout.isPlayoff) 1.4.dp else 0.8.dp,
                color = if (bout.isPlayoff) SumoColors.Gold else SumoColors.TableBorder,
                shape = TORIKUMI_SHAPE_13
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
                    .width(40.dp)
                    .height(50.dp)
                    .clip(TORIKUMI_SHAPE_8)
                    .border(
                        width = if (eastWon) 1.3.dp else 0.6.dp,
                        color = if (eastWon) SumoColors.Gold else SumoColors.TableBorder,
                        shape = TORIKUMI_SHAPE_8
                    ),
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                placeholderText = eastName
            )
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    ResultMarkGlyph(eastMark, size = if (eastMark == '★') 13.dp else 11.dp)
                    Text(
                        text = bout.eastRank ?: "",
                        fontSize = 10.sp,
                        color = SumoColors.MutedText,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Text(
                    text = eastName,
                    fontSize = adaptiveBoutShikonaSp(eastName.length),
                    fontWeight = if (eastWon) FontWeight.ExtraBold else FontWeight.SemiBold,
                    color = if (eastWon) SumoColors.Heading else SumoColors.Text,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false
                )
                if (!eastRec.isNullOrBlank()) {
                    Text(
                        text = eastRec,
                        fontSize = 11.sp,
                        fontWeight = if (eastWon) FontWeight.Bold else FontWeight.Medium,
                        color = SumoColors.IndigoMid,
                        modifier = Modifier.let { m ->
                            if (onOpenRikishiBasho != null && bout.eastRikishiId > 0) {
                                m.clickable { onOpenRikishiBasho(bout.eastRikishiId) }
                            } else m
                        }
                    )
                }
            }
        }

        // Center Matchup Spine (Kimarite primary pill + H2H secondary pill + optional video)
        Column(
            modifier = Modifier
                .width(80.dp)
                .padding(horizontal = 4.dp, vertical = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)
        ) {
            val kim = bout.kimariteName
            val hasKim = !kim.isNullOrBlank()
            val kimBg = when {
                hasKim -> SumoColors.Indigo
                bout.isFusensho -> SumoColors.GoldSoft
                else -> Color(0xFFE9EEF5)
            }
            val kimFg = when {
                hasKim -> Color.White
                bout.isFusensho -> SumoColors.AwardGold
                else -> SumoColors.MutedText
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(TORIKUMI_SHAPE_7)
                    .background(kimBg)
                    .let { m -> if (hasKim) m.clickable { nav.openKimariteByName(kim!!) } else m }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = kim ?: (if (bout.isFusensho) "不戦勝" else "—"),
                    fontSize = if ((kim?.length ?: 0) >= 6) 9.5.sp else 11.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = kimFg,
                    textAlign = TextAlign.Center,
                    maxLines = 2
                )
            }
            if (h2h != null && onOpenOpponent != null && bout.eastRikishiId > 0 && bout.westRikishiId > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(TORIKUMI_SHAPE_7)
                        .background(SumoColors.CardBg)
                        .border(0.8.dp, SumoColors.Indigo.copy(alpha = 0.24f), TORIKUMI_SHAPE_7)
                        .clickable { onOpenOpponent(bout.eastRikishiId, bout.westRikishiId) }
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (h2h.total > 0) "${h2h.winsFirst}-${h2h.winsSecond}" else "0-0",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.5.sp,
                        color = SumoColors.Link,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            if (!bout.youtubeUrl.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .clip(TORIKUMI_SHAPE_7)
                        .background(SumoColors.Crimson)
                        .clickable { onOpenYoutube(bout.youtubeUrl) }
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    PlayTriangleGlyph(color = Color.White, size = 8.5.dp)
                    Text("動画", fontSize = 9.5.sp, color = Color.White, fontWeight = FontWeight.Bold)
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
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = bout.westRank ?: "",
                        fontSize = 10.sp,
                        color = SumoColors.MutedText,
                        maxLines = 1,
                        softWrap = false
                    )
                    ResultMarkGlyph(westMark, size = if (westMark == '★') 13.dp else 11.dp)
                }
                Text(
                    text = westName,
                    fontSize = adaptiveBoutShikonaSp(westName.length),
                    fontWeight = if (westWon) FontWeight.ExtraBold else FontWeight.SemiBold,
                    color = if (westWon) SumoColors.Heading else SumoColors.Text,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false
                )
                if (!westRec.isNullOrBlank()) {
                    Text(
                        text = westRec,
                        fontSize = 11.sp,
                        fontWeight = if (westWon) FontWeight.Bold else FontWeight.Medium,
                        color = SumoColors.IndigoMid,
                        modifier = Modifier.let { m ->
                            if (onOpenRikishiBasho != null && bout.westRikishiId > 0) {
                                m.clickable { onOpenRikishiBasho(bout.westRikishiId) }
                            } else m
                        }
                    )
                }
            }
            LocalSumoImage(
                db = db,
                localPath = bout.westThumbPath,
                contentDescription = westName,
                modifier = Modifier
                    .width(40.dp)
                    .height(50.dp)
                    .clip(TORIKUMI_SHAPE_8)
                    .border(
                        width = if (westWon) 1.3.dp else 0.6.dp,
                        color = if (westWon) SumoColors.Gold else SumoColors.TableBorder,
                        shape = TORIKUMI_SHAPE_8
                    ),
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                placeholderText = westName
            )
        }
    }
}
