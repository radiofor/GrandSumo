package com.grandsumo.app.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.BashoItem
import com.grandsumo.app.data.DivisionNames
import com.grandsumo.app.data.H2HRecord
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.SyncEngine
import com.grandsumo.app.data.SyncProgress
import com.grandsumo.app.data.TorikumiBout
import com.grandsumo.app.data.YushoRaceEntry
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
import com.grandsumo.app.ui.theme.HoshiStrip
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.ResultMarkGlyph
import com.grandsumo.app.ui.theme.SumoColors
import kotlinx.coroutines.launch

@Composable
fun TorikumiScreen(
    db: SumoDatabase,
    syncEngine: SyncEngine,
    initialBashoId: String,
    initialDay: Int? = null,
    initialDiv: Int? = null,
    onBack: (() -> Unit)?,
    onOpenRikishi: (Int) -> Unit,
    onOpenRikishiBasho: (Int, String) -> Unit,
    onOpenOpponent: (Int, Int) -> Unit,
    onOpenBanzuke: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var allBashos by remember { mutableStateOf(db.peekAllBashos().filter { it.bashoId >= "195801" }) }
    var selectedBashoId by remember(initialBashoId) { mutableStateOf(initialBashoId) }
    var selectedDay by remember(initialBashoId, initialDay) { mutableIntStateOf(initialDay ?: 15) }
    var selectedDiv by remember(initialBashoId, initialDiv) { mutableIntStateOf(initialDiv ?: 1) }
    var showRaceMode by remember { mutableStateOf(false) }
    var hasPlayoffs by remember { mutableStateOf(false) }
    var bouts by remember { mutableStateOf<List<TorikumiBout>>(emptyList()) }
    var boutsLoaded by remember { mutableStateOf(false) }
    var h2hMap by remember { mutableStateOf<Map<Pair<Int, Int>, H2HRecord>>(emptyMap()) }
    var yushoRace by remember { mutableStateOf<List<YushoRaceEntry>>(emptyList()) }
    var showPicker by remember { mutableStateOf(false) }
    var liveProgress by remember { mutableStateOf(SyncProgress()) }
    var liveNotice by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val matchListState = rememberLazyListState()
    val raceListState = rememberLazyListState()

    LaunchedEffect(Unit) { if (allBashos.isEmpty()) allBashos = db.getAllBashos().filter { it.bashoId >= "195801" } }
    LaunchedEffect(selectedBashoId, refreshTick) {
        hasPlayoffs = db.hasPlayoffs(selectedBashoId)
        if (initialDay == null && selectedBashoId == initialBashoId && refreshTick == 0) {
            selectedDay = db.getLatestDayWithBouts(selectedBashoId, selectedDiv)
        }
    }
    LaunchedEffect(selectedBashoId, selectedDay, selectedDiv, showRaceMode, refreshTick) {
        if (showRaceMode) {
            yushoRace = db.getYushoRace(selectedBashoId, if (selectedDay == 16) 15 else selectedDay, selectedDiv)
        } else {
            val loaded = db.getTorikumi(
                bashoId = selectedBashoId,
                day = if (selectedDay == 16) 15 else selectedDay,
                divisionCode = selectedDiv,
                playoffsOnly = (selectedDay == 16)
            )
            h2hMap = db.getBatchH2H(loaded.map { it.eastRikishiId to it.westRikishiId })
            bouts = loaded
            boutsLoaded = true
        }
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
    val topSubtitle = buildString {
        append(dayTitleText)
        formatIsoDateJp(displayDateIso)?.let { append("（$it）") }
    }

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

        if (liveProgress.busy) {
            LinearProgressIndicator(color = SumoColors.Gold, modifier = Modifier.fillMaxWidth())
        }
        if (!liveNotice.isNullOrBlank()) {
            Text(
                liveNotice!!,
                fontSize = 11.sp,
                color = SumoColors.RefreshGreen,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFE7F5EE))
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }

        // Symmetric 50/50 Segmented Toggle: 取組一覧 | 優勝争い (uniform recessed tray)
        SegmentedTabGrid(
            items = listOf(false to "取組一覧", true to "優勝争い"),
            selected = showRaceMode,
            columnsPerRow = 2,
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 7.dp, bottom = 5.dp),
            onSelect = { showRaceMode = it }
        )

        // Division Row: 6 equal-width cells grouped in a matching recessed tray (no horizontal scroll)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, bottom = 5.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFFE6EBF3))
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

        // Day Grid: 2 full-width equal-width rows (Row 1: 1日〜8日 / Row 2: 9日〜15日 [+ 決定戦])
        val dayRow1 = remember { (1..8).toList() }
        val dayRow2 = remember(hasPlayoffs) {
            buildList {
                for (d in 9..15) add(d to "${d}日")
                if (hasPlayoffs) add(16 to "決定戦")
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, bottom = 4.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFFE6EBF3))
                .padding(3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                dayRow1.forEach { d ->
                    TorikumiDayCell(
                        label = "${d}日",
                        selected = selectedDay == d,
                        isPlayoff = false,
                        modifier = Modifier.weight(1f),
                        onClick = { selectedDay = d }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                dayRow2.forEach { (d, lbl) ->
                    TorikumiDayCell(
                        label = lbl,
                        selected = selectedDay == d,
                        isPlayoff = d == 16,
                        modifier = Modifier.weight(1f),
                        onClick = { selectedDay = d }
                    )
                }
            }
        }

        Crossfade(
            targetState = showRaceMode,
            animationSpec = tween(160),
            modifier = Modifier.weight(1f),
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
                item {
                    SectionBanner("${DivisionNames.nameOf(selectedDiv)} 優勝争い", "${if (selectedDay == 16) 15 else selectedDay}日目終了時点")
                }
                grouped.forEach { (groupLabel, list) ->
                    item(key = "hdr_$groupLabel") {
                        Text(
                            "$groupLabel（${list.size}名）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = SumoColors.Indigo,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                        )
                    }
                    items(list, key = { "race_${it.rikishiId}" }) { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(SumoColors.CardBg)
                                .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                                .clickable { onOpenRikishi(item.rikishiId) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(item.rankShortJp, fontSize = 11.sp, color = SumoColors.MutedText, modifier = Modifier.width(54.dp), softWrap = false)
                            Text(
                                item.shikona.substringBefore(" "),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.Heading,
                                modifier = Modifier.width(92.dp),
                                softWrap = false
                            )
                            Text(
                                "${item.wins}-${item.losses}",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.Indigo,
                                modifier = Modifier
                                    .width(38.dp)
                                    .clickable { onOpenRikishiBasho(item.rikishiId, selectedBashoId) }
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onOpenRikishiBasho(item.rikishiId, selectedBashoId) }
                                    .horizontalScroll(rememberScrollState())
                            ) {
                                HoshiStrip(item.hoshiUntilDay, glyphSize = 8.dp, gap = 1.dp)
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(20.dp)) }
            }
            ScrollToTopFab(raceListState)
            }
        } else {
            Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(state = matchListState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    SectionBanner("${DivisionNames.nameOf(selectedDiv)} $dayTitleText", if (boutsLoaded) "${bouts.size}番" else "")
                }
                if (boutsLoaded && bouts.isEmpty()) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                            Text("この日の取組データはありません", fontSize = 13.sp, color = SumoColors.MutedText)
                        }
                    }
                }
                items(bouts, key = { it.id }) { b ->
                    TorikumiBoutRow(
                        db = db,
                        bout = b,
                        h2h = h2hMap[b.eastRikishiId to b.westRikishiId],
                        onOpenRikishi = onOpenRikishi,
                        onOpenRikishiBasho = { rid -> onOpenRikishiBasho(rid, b.bashoId) },
                        onOpenOpponent = { eId, wId -> onOpenOpponent(eId, wId) },
                        onOpenYoutube = { openExternalUrl(context, it) }
                    )
                }
                item { Spacer(Modifier.height(20.dp)) }
            }
            ScrollToTopFab(matchListState)
            }
        }
        }
    }

    if (showPicker) {
        BashoPickerDialog(
            allBashos = allBashos,
            currentBashoId = selectedBashoId,
            onSelect = { selectedBashoId = it; showPicker = false },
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
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
            color = if (selected) Color.White else SumoColors.Text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TorikumiDayCell(
    label: String,
    selected: Boolean,
    isPlayoff: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val activeBg = if (isPlayoff) SumoColors.CrimsonSoft else SumoColors.GoldSoft
    val activeBorder = if (isPlayoff) SumoColors.Crimson.copy(alpha = 0.7f) else SumoColors.Gold
    val activeText = if (isPlayoff) SumoColors.Crimson else SumoColors.AwardGold
    Box(
        modifier = modifier
            .height(32.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) activeBg else SumoColors.CardBg.copy(alpha = 0.88f))
            .border(
                width = if (selected) 1.dp else 0.5.dp,
                color = if (selected) activeBorder else Color.Transparent,
                shape = RoundedCornerShape(7.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 1.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = if (isPlayoff) 10.sp else 11.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium,
            color = if (selected) activeText else if (isPlayoff) SumoColors.Crimson else SumoColors.Heading,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun TorikumiBoutRow(
    db: SumoDatabase,
    bout: TorikumiBout,
    h2h: H2HRecord? = null,
    onOpenRikishi: (Int) -> Unit,
    onOpenRikishiBasho: ((Int) -> Unit)? = null,
    onOpenOpponent: ((Int, Int) -> Unit)? = null,
    onOpenYoutube: (String) -> Unit
) {
    val nav = LocalSumoNavigator.current
    val eastWon = bout.winnerSide == "east"
    val westWon = bout.winnerSide == "west"
    val isKinboshi = when {
        eastWon -> isKinboshiBout(bout.divisionCode, bout.isPlayoff, bout.isFusensho, bout.eastRank, bout.westRank)
        westWon -> isKinboshiBout(bout.divisionCode, bout.isPlayoff, bout.isFusensho, bout.westRank, bout.eastRank)
        else -> false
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
    val eastName = bout.eastShikona.substringBefore(" ")
    val westName = bout.westShikona.substringBefore(" ")
    val eastRec = cleanRecordRaw(bout.eastRecordRaw)
    val westRec = cleanRecordRaw(bout.westRecordRaw)
    val winTint = Color(0xFFFFFBF0)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(SumoColors.CardBg)
            .border(
                width = if (bout.isPlayoff) 1.4.dp else 0.8.dp,
                color = if (bout.isPlayoff) SumoColors.Gold else SumoColors.TableBorder,
                shape = RoundedCornerShape(13.dp)
            )
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // East Side Half
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(if (eastWon) winTint else SumoColors.CardBg)
                .clickable { onOpenRikishi(bout.eastRikishiId) }
                .padding(start = 7.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LocalSumoImage(
                db = db,
                localPath = bout.eastThumbPath,
                contentDescription = eastName,
                modifier = Modifier
                    .width(42.dp)
                    .height(56.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .border(
                        width = if (eastWon) 1.3.dp else 0.6.dp,
                        color = if (eastWon) SumoColors.Gold else SumoColors.TableBorder,
                        shape = RoundedCornerShape(8.dp)
                    ),
                contentScale = ContentScale.Crop,
                placeholderText = eastName
            )
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = bout.eastRank ?: "",
                    fontSize = 10.5.sp,
                    color = SumoColors.MutedText,
                    maxLines = 1
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ResultMarkGlyph(eastMark, size = if (eastMark == '★') 14.dp else 12.dp)
                    Text(
                        text = eastName,
                        fontSize = if (eastName.length >= 5) 14.sp else 15.5.sp,
                        fontWeight = if (eastWon) FontWeight.ExtraBold else FontWeight.SemiBold,
                        color = if (eastWon) SumoColors.Heading else SumoColors.Text,
                        maxLines = 1
                    )
                }
                if (!eastRec.isNullOrBlank()) {
                    Text(
                        text = eastRec,
                        fontSize = 11.5.sp,
                        fontWeight = if (eastWon) FontWeight.Bold else FontWeight.Medium,
                        color = SumoColors.IndigoMid,
                        modifier = Modifier.let { m ->
                            if (onOpenRikishiBasho != null) m.clickable { onOpenRikishiBasho(bout.eastRikishiId) } else m
                        }
                    )
                }
            }
        }

        // Center Matchup Spine (Kimarite primary pill + H2H secondary pill + optional video)
        Column(
            modifier = Modifier
                .width(86.dp)
                .fillMaxHeight()
                .background(Color(0xFFF6F8FC))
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
                    .clip(RoundedCornerShape(7.dp))
                    .background(kimBg)
                    .let { m -> if (hasKim) m.clickable { nav.openKimariteByName(kim!!) } else m }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = kim ?: (if (bout.isFusensho) "不戦勝" else "—"),
                    fontSize = if ((kim?.length ?: 0) >= 6) 10.sp else 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = kimFg,
                    textAlign = TextAlign.Center,
                    maxLines = 1
                )
            }
            if (h2h != null && onOpenOpponent != null && bout.eastRikishiId > 0 && bout.westRikishiId > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(SumoColors.CardBg)
                        .border(0.8.dp, SumoColors.Indigo.copy(alpha = 0.24f), RoundedCornerShape(7.dp))
                        .clickable { onOpenOpponent(bout.eastRikishiId, bout.westRikishiId) }
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (h2h.total > 0) "対戦 ${h2h.winsFirst}-${h2h.winsSecond}" else "対戦 0-0",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = SumoColors.Link,
                        maxLines = 1
                    )
                }
            }
            if (!bout.youtubeUrl.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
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
                .fillMaxHeight()
                .background(if (westWon) winTint else SumoColors.CardBg)
                .clickable { onOpenRikishi(bout.westRikishiId) }
                .padding(start = 4.dp, end = 7.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = bout.westRank ?: "",
                    fontSize = 10.5.sp,
                    color = SumoColors.MutedText,
                    maxLines = 1
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = westName,
                        fontSize = if (westName.length >= 5) 14.sp else 15.5.sp,
                        fontWeight = if (westWon) FontWeight.ExtraBold else FontWeight.SemiBold,
                        color = if (westWon) SumoColors.Heading else SumoColors.Text,
                        maxLines = 1
                    )
                    ResultMarkGlyph(westMark, size = if (westMark == '★') 14.dp else 12.dp)
                }
                if (!westRec.isNullOrBlank()) {
                    Text(
                        text = westRec,
                        fontSize = 11.5.sp,
                        fontWeight = if (westWon) FontWeight.Bold else FontWeight.Medium,
                        color = SumoColors.IndigoMid,
                        modifier = Modifier.let { m ->
                            if (onOpenRikishiBasho != null) m.clickable { onOpenRikishiBasho(bout.westRikishiId) } else m
                        }
                    )
                }
            }
            LocalSumoImage(
                db = db,
                localPath = bout.westThumbPath,
                contentDescription = westName,
                modifier = Modifier
                    .width(42.dp)
                    .height(56.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .border(
                        width = if (westWon) 1.3.dp else 0.6.dp,
                        color = if (westWon) SumoColors.Gold else SumoColors.TableBorder,
                        shape = RoundedCornerShape(8.dp)
                    ),
                contentScale = ContentScale.Crop,
                placeholderText = westName
            )
        }
    }
}
