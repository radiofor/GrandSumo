package com.grandsumo.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.BanzukeRow
import com.grandsumo.app.data.DivisionNames
import com.grandsumo.app.data.RikishiBashoBoutRow
import com.grandsumo.app.data.RikishiKimariteBoutRow
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.TorikumiBout
import com.grandsumo.app.ui.components.AwardMarksRow
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.DropdownArrowGlyph
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.RankDeltaBadge
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SegmentedTabGrid
import com.grandsumo.app.ui.components.SumoEmptyState
import com.grandsumo.app.ui.components.SumoPickerDialog
import com.grandsumo.app.ui.components.SumoTabularTextStyle
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.TopBarActionButton
import com.grandsumo.app.ui.components.cleanRecordRaw
import com.grandsumo.app.ui.components.cleanShikonaDisplay
import com.grandsumo.app.ui.components.computeBashoDayIsoDate
import com.grandsumo.app.ui.components.denseFontDamp
import com.grandsumo.app.ui.components.formatBashoIdEraJp
import com.grandsumo.app.ui.components.formatBashoIdJp
import com.grandsumo.app.ui.components.formatHeyaName
import com.grandsumo.app.ui.components.formatIsoDateShortMd
import com.grandsumo.app.ui.components.isKinboshiBout
import com.grandsumo.app.ui.components.normalizeCompactRankName
import com.grandsumo.app.ui.components.sumoOpaqueCrossfade
import com.grandsumo.app.ui.theme.AdaptiveGridRow
import com.grandsumo.app.ui.theme.HoshiStrip
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.theme.ResultMarkGlyph
import com.grandsumo.app.ui.capture.LongCaptureController
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberLazyCaptureTarget
import com.grandsumo.app.ui.theme.SumoBorders
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.SumoShapes
import java.util.Locale

@Composable
fun RikishiBashoScreen(
    db: SumoDatabase,
    rikishiId: Int,
    initialBashoId: String?,
    onBack: () -> Unit,
    onOpenRikishi: (Int) -> Unit,
    onOpenBanzuke: (String) -> Unit,
    onOpenTorikumi: (String, Int, Int) -> Unit,
    onOpenRikishiBasho: (Int, String) -> Unit,
    onOpenOpponent: (Int, Int) -> Unit,
    onOpenKimariteBouts: (Int, String, Boolean) -> Unit,
    onActiveBashoChanged: ((String) -> Unit)? = null
) {
    val nav = LocalSumoNavigator.current
    val dataRevision = LocalDataRevision.current
    var profile by remember(rikishiId) { mutableStateOf(db.peekRikishiProfile(rikishiId)) }
    var banzukeHist by remember(rikishiId) { mutableStateOf<List<BanzukeRow>>(emptyList()) }
    var histLoaded by remember(rikishiId) { mutableStateOf(false) }
    var selectedBashoId by rememberSaveable(rikishiId, initialBashoId) { mutableStateOf(initialBashoId ?: "") }
    var displayedBashoId by remember(rikishiId) { mutableStateOf("") }
    var bashoInfo by remember(selectedBashoId) {
        mutableStateOf(db.peekAllBashos().firstOrNull { it.bashoId == selectedBashoId })
    }
    var boutsCache by remember(rikishiId) { mutableStateOf<Map<String, List<RikishiBashoBoutRow>>>(emptyMap()) }
    var boutsRevCache by remember(rikishiId) { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var showBashoPicker by remember { mutableStateOf(false) }

    LaunchedEffect(selectedBashoId) {
        if (selectedBashoId.isNotBlank()) {
            onActiveBashoChanged?.invoke(selectedBashoId)
        }
    }

    LaunchedEffect(rikishiId, dataRevision) {
        profile = db.getRikishiProfile(rikishiId)
        val hist = db.getRikishiBanzukeHistory(rikishiId)
        banzukeHist = hist
        histLoaded = true
        if (selectedBashoId.isBlank() && hist.isNotEmpty()) {
            selectedBashoId = hist.first().bashoId
        }
    }

    LaunchedEffect(rikishiId, selectedBashoId, dataRevision) {
        if (selectedBashoId.isNotBlank()) {
            bashoInfo = db.getBasho(selectedBashoId)
            if (boutsRevCache[selectedBashoId] != dataRevision) {
                val loaded = db.getRikishiBashoBouts(rikishiId, selectedBashoId)
                boutsCache = boutsCache + (selectedBashoId to loaded)
                boutsRevCache = boutsRevCache + (selectedBashoId to dataRevision)
            }
            // Commit displayedBashoId AFTER bouts are cached so 先場所/翌場所 never flashes empty white
            displayedBashoId = selectedBashoId
        }
    }

    val curIdx = remember(banzukeHist, selectedBashoId) { banzukeHist.indexOfFirst { it.bashoId == selectedBashoId } }
    val curBanzuke = remember(banzukeHist, curIdx) { banzukeHist.getOrNull(curIdx) }
    val displayName = remember(profile?.shikona, curBanzuke?.shikona) {
        val raw = profile?.shikona?.ifBlank { null } ?: curBanzuke?.shikona?.ifBlank { null }
        raw?.let { cleanShikonaDisplay(it).substringBefore(" ").substringBefore("\u3000") } ?: "力士"
    }

    val curBashoSynced = bashoInfo?.takeIf { it.bashoId == selectedBashoId }

    Column(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
        SumoTopBar(
            title = "$displayName 戦績",
            subtitle = curBashoSynced?.dateRangeJp?.ifBlank { null },
            onBack = onBack,
            actions = {
                if (selectedBashoId.isNotBlank()) {
                    TopBarActionButton("番付") { onOpenBanzuke(selectedBashoId) }
                }
                TopBarActionButton("力士") { onOpenRikishi(rikishiId) }
            }
        )

        val layout = LocalSumoWindowLayout.current
        val screenHPad = layout.horizontalPadding
        val boutCols = layout.boutColumns
        val stepperDamp = denseFontDamp(LocalDensity.current.fontScale, targetMaxScale = 1.16f, minFloor = 0.60f)

        // Basho Stepper across this wrestler's career bashos
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(SumoColors.CardBg),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = if (boutCols > 1) 1140.dp else 880.dp)
                    .fillMaxWidth()
                    .padding(horizontal = (screenHPad - 2.dp).coerceAtLeast(8.dp), vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val canPrev = curIdx >= 0 && curIdx + 1 < banzukeHist.size
                val prevCol = if (canPrev) SumoColors.Indigo else SumoColors.MutedText.copy(alpha = 0.4f)
                Row(
                    modifier = Modifier
                        .heightIn(min = 34.dp)
                        .clip(SumoShapes.Sm)
                        .clickable(enabled = canPrev) {
                            banzukeHist.getOrNull(curIdx + 1)?.let { selectedBashoId = it.bashoId }
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    ChevronGlyph(isLeft = true, color = prevCol, size = 11.dp)
                    Text("先場所", style = SumoTightTextStyle, fontSize = (12f * stepperDamp).sp, lineHeight = (14f * stepperDamp).sp, color = prevCol, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 32.dp)
                            .clip(SumoShapes.Pill)
                            .background(SumoColors.IndigoSoft)
                            .clickable(enabled = banzukeHist.isNotEmpty()) { showBashoPicker = true }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            bashoInfo?.sumodbLabel ?: if (selectedBashoId.isNotBlank()) formatBashoIdJp(selectedBashoId) else "—",
                            style = SumoTightTextStyle,
                            fontSize = (13f * stepperDamp).sp,
                            lineHeight = (15f * stepperDamp).sp,
                            fontWeight = FontWeight.Bold,
                            color = SumoColors.Indigo,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        DropdownArrowGlyph(expanded = showBashoPicker, color = SumoColors.Indigo, size = 9.5.dp)
                    }
                }
                val canNext = curIdx > 0
                val nextCol = if (canNext) SumoColors.Indigo else SumoColors.MutedText.copy(alpha = 0.4f)
                Row(
                    modifier = Modifier
                        .heightIn(min = 34.dp)
                        .clip(SumoShapes.Sm)
                        .clickable(enabled = canNext) {
                            banzukeHist.getOrNull(curIdx - 1)?.let { selectedBashoId = it.bashoId }
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text("翌場所", style = SumoTightTextStyle, fontSize = (12f * stepperDamp).sp, lineHeight = (14f * stepperDamp).sp, color = nextCol, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    ChevronGlyph(isLeft = false, color = nextCol, size = 11.dp)
                }
            }
            HorizontalDivider(thickness = SumoBorders.Hairline, color = SumoColors.TableBorder)
        }

        if (histLoaded && selectedBashoId.isBlank()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                SumoEmptyState(message = "出場場所の記録がありません")
            }
            return
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        AnimatedContent(
            targetState = displayedBashoId,
            transitionSpec = { sumoOpaqueCrossfade(185) },
            modifier = Modifier.widthIn(max = if (boutCols > 1) 1140.dp else 880.dp).fillMaxSize(),
            label = "rikishiBasho"
        ) { activeBid ->
            if (activeBid.isBlank()) {
                Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page))
            } else {
            val pageBouts = boutsCache[activeBid].orEmpty()
            val pageBoutsLoaded = activeBid in boutsCache
            val pageBanzuke = remember(banzukeHist, activeBid) { banzukeHist.firstOrNull { it.bashoId == activeBid } }
            val pageBasho = remember(activeBid, bashoInfo) {
                bashoInfo?.takeIf { it.bashoId == activeBid } ?: db.peekAllBashos().firstOrNull { it.bashoId == activeBid }
            }
            val pageListState = rememberLazyListState()
            val boutRows = remember(pageBouts, boutCols) { pageBouts.chunked(boutCols) }
            val rawFontScale = LocalDensity.current.fontScale
            val heroDamp = denseFontDamp(rawFontScale, targetMaxScale = 1.15f, minFloor = 0.58f)
            val boutContainerMax = if (boutCols > 1) 1140.dp else 880.dp
            val boutContainerW = layout.contentWidthDp.coerceAtMost(boutContainerMax)
            val boutCardWidthDp = if (boutCols > 1) {
                (boutContainerW - screenHPad * 2 - 8.dp * (boutCols - 1)) / boutCols
            } else {
                boutContainerW - screenHPad * 2
            }
            val bm = remember(boutCardWidthDp, rawFontScale) {
                computeBashoBoutCardMetrics(boutCardWidthDp, rawFontScale)
            }
            val bashoCaptureTarget = rememberLazyCaptureTarget(
                listState = pageListState,
                title = "${profile?.shikona ?: "力士"}_${activeBid}",
                itemCount = pageBouts.size,
                alwaysFull = true,
                itemsPerRow = boutCols
            )
        Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
        LazyColumn(
            state = pageListState,
            modifier = Modifier.fillMaxSize().captureViewport(bashoCaptureTarget),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Summary Hero Card for this Basho
            item {
                val computedWins = remember(pageBouts) { pageBouts.count { !it.isPlayoff && it.didWin == true } }
                val computedLosses = remember(pageBouts) { pageBouts.count { !it.isPlayoff && (it.didWin == false || it.myResultMark == '■') } }
                val computedDecided = remember(pageBouts) {
                    pageBouts.count { !it.isPlayoff && (it.didWin != null || it.myResultMark in "○●□■★☆△") }
                }
                val banzukeDecided = remember(pageBanzuke) {
                    val hoshiDec = pageBanzuke?.hoshiStr?.count { it in "○●□■★☆△" } ?: 0
                    val wlDec = (pageBanzuke?.wins ?: 0) + (pageBanzuke?.losses ?: 0)
                    maxOf(hoshiDec, wlDec)
                }
                val preferBoutStats = pageBoutsLoaded && computedDecided > banzukeDecided
                val kinboshiDays = remember(pageBouts, pageBanzuke) {
                    pageBouts.filter { b ->
                        val isFusen = b.isFusensho || b.kimariteName?.trim() == "不戦"
                        b.didWin == true && isKinboshiBout(
                            b.divisionCode, b.isPlayoff, isFusen,
                            b.myRank ?: pageBanzuke?.fullRankName, b.opponentRank,
                            b.kimariteName
                        )
                    }.map { it.day }.toSet()
                }
                val rawHoshi = remember(pageBanzuke, pageBouts, preferBoutStats) {
                    val existing = pageBanzuke?.hoshiStr?.ifBlank { null }
                    if (existing != null && !preferBoutStats) {
                        existing
                    } else {
                        buildString {
                            val byDay = pageBouts.filter { !it.isPlayoff }.associateBy { it.day }
                            val maxD = (byDay.keys.maxOrNull() ?: 0).coerceAtMost(15)
                            for (d in 1..maxD) append(byDay[d]?.myResultMark ?: '-')
                        }.ifBlank { existing.orEmpty() }
                    }
                }
                val hoshi = remember(rawHoshi, kinboshiDays) {
                    SumoDatabase.applyKinboshiToHoshiStr(rawHoshi, kinboshiDays)
                }
                val rawHeya = pageBanzuke?.heyaNameAtBasho ?: profile?.heyaName
                val heyaText = formatHeyaName(rawHeya)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = screenHPad, vertical = 8.dp)
                        .clip(SumoShapes.Lg)
                        .background(SumoColors.Indigo)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LocalSumoImage(
                            db = db,
                            localPath = profile?.thumbLocalPath ?: profile?.photoLocalPath ?: profile?.sumodbPhotoLocalPath,
                            contentDescription = displayName,
                            modifier = Modifier
                                .width(52.dp)
                                .height(65.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .border(1.4.dp, SumoColors.Gold.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                                .clickable { onOpenRikishi(rikishiId) },
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                            placeholderText = displayName
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    pageBanzuke?.fullRankName ?: pageBouts.firstOrNull()?.myRank ?: "",
                                    style = SumoTightTextStyle,
                                    fontSize = (12.5f * heroDamp).sp,
                                    lineHeight = (14.5f * heroDamp).sp,
                                    color = SumoColors.Gold,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                RankDeltaBadge(
                                    movement = pageBanzuke?.rankMovement,
                                    isDivisionDebut = pageBanzuke?.isDivisionDebut == true,
                                    isRePromotion = pageBanzuke?.isRePromotion == true
                                )
                            }
                            val headerName = remember(pageBanzuke?.shikona, displayName) {
                                cleanShikonaDisplay(pageBanzuke?.shikona ?: displayName)
                            }
                            val headerNameSp = when {
                                headerName.length >= 10 -> 15.5f
                                headerName.length >= 7 -> 17.5f
                                else -> 20f
                            } * heroDamp
                            Text(
                                headerName,
                                style = SumoTightTextStyle,
                                fontSize = headerNameSp.sp,
                                lineHeight = (headerNameSp + 2f).sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable { onOpenRikishi(rikishiId) }
                            )
                            if (!heyaText.isNullOrBlank() && !rawHeya.isNullOrBlank()) {
                                Text(
                                    heyaText,
                                    style = SumoTightTextStyle,
                                    fontSize = (11.5f * heroDamp).sp,
                                    lineHeight = (14f * heroDamp).sp,
                                    color = SumoColors.GoldSubtleText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clickable { nav.openHeyaByName(rawHeya) }
                                )
                            }
                        }
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val recText = if (preferBoutStats) {
                                val abs = pageBanzuke?.absences ?: 0
                                if (abs > 0) "${computedWins}勝${computedLosses}敗${abs}休" else "${computedWins}勝${computedLosses}敗"
                            } else {
                                cleanRecordRaw(pageBanzuke?.recordRaw)?.ifBlank { null }
                                    ?: if (pageBoutsLoaded && pageBouts.isNotEmpty()) "${computedWins}勝${computedLosses}敗" else "—"
                            }
                            val recTextSp = when {
                                recText.length >= 10 -> 12f
                                recText.length >= 7 -> 15f
                                else -> 19f
                            } * heroDamp
                            Text(
                                recText,
                                style = SumoTabularTextStyle,
                                fontSize = recTextSp.sp,
                                lineHeight = (recTextSp + 2f).sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = SumoColors.Gold,
                                maxLines = 1,
                                softWrap = false
                            )
                            pageBanzuke?.awardMarks?.ifBlank { null }?.let { marks ->
                                AwardMarksRow(awardMarks = marks, compact = true)
                            }
                        }
                    }

                    if (hoshi.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(SumoShapes.Sm)
                                .background(Color.White.copy(alpha = 0.95f))
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                                .horizontalScroll(rememberScrollState()),
                            contentAlignment = Alignment.Center
                        ) {
                            HoshiStrip(hoshi, glyphSize = 10.5.dp, gap = 3.5.dp)
                        }
                    }
                }
            }

            item {
                SectionBanner("日別取組一覧", if (pageBoutsLoaded) "${pageBouts.size}番" else "")
            }

            if (pageBoutsLoaded && pageBouts.isEmpty()) {
                item {
                    val emptyText = when {
                        activeBid < "195801" -> "1958年より前の日別取組データは未収録です"
                        pageBanzuke?.recordRaw.isNullOrBlank() && pageBanzuke?.hoshiStr.isNullOrBlank() ->
                            "この場所の取組はまだ発表されていません"
                        else -> "この場所の取組記録はありません（全休・前相撲等）"
                    }
                    SumoEmptyState(message = emptyText)
                }
            }

            items(boutRows, key = { row -> row.first().id }, contentType = { "rb_bout_$boutCols" }) { rowItems ->
                AdaptiveGridRow(
                    rowItems = rowItems,
                    columns = boutCols,
                    horizontalSpacing = 8.dp,
                    modifier = Modifier.padding(horizontal = screenHPad)
                ) { b, itemMod ->
                val dayLabel = if (b.isPlayoff) "決定戦" else "${b.day}日目"
                val shortMd = remember(b.boutDate, pageBasho, b.isPlayoff, b.day) {
                    formatIsoDateShortMd(
                        b.boutDate?.ifBlank { null }
                            ?: computeBashoDayIsoDate(pageBasho, if (b.isPlayoff) 16 else b.day)
                    )
                }
                val oppName = remember(b.opponentShikona) {
                    cleanShikonaDisplay(b.opponentShikona).substringBefore(" ").substringBefore("\u3000")
                }
                val cleanOppRec = remember(b.opponentRecordRaw) { cleanRecordRaw(b.opponentRecordRaw) }
                val won = b.didWin == true
                val isKinboshi = remember(b, pageBanzuke) {
                    val isFusen = b.isFusensho || b.kimariteName?.trim() == "不戦"
                    won && isKinboshiBout(
                        b.divisionCode, b.isPlayoff, isFusen,
                        b.myRank ?: pageBanzuke?.fullRankName, b.opponentRank,
                        b.kimariteName
                    )
                }
                val displayMark = if (isKinboshi) '★' else b.myResultMark
                val accentColor = when {
                    b.isPlayoff -> SumoColors.Gold
                    won -> SumoColors.GoldBorder
                    else -> SumoColors.BorderStrong
                }
                val oppRankText = b.opponentRank?.trim().orEmpty()
                val kimTrim = b.kimariteName?.trim()?.ifBlank { null }
                val isFusen = b.isFusensho || kimTrim == "不戦"
                val kimLabel = when {
                    isFusen -> if (won) "不戦勝" else "不戦敗"
                    kimTrim != null -> kimTrim
                    b.myResultMark == '△' -> "引分"
                    else -> null
                }
                val damp = bm.textDamp
                val innerBlockShape = remember { RoundedCornerShape(7.dp) }
                // Paint the 3.5dp left accent bar in drawBehind to eliminate IntrinsicSize.Min double-measure!
                Row(
                    modifier = itemMod
                        .clip(SumoShapes.Md)
                        .background(if (won) SumoColors.WinTintSoft else SumoColors.CardBg)
                        .drawBehind {
                            drawRect(accentColor, Offset.Zero, Size(3.5.dp.toPx(), size.height))
                        }
                        .border(
                            width = if (b.isPlayoff) SumoBorders.Emphasis else SumoBorders.Thin,
                            color = if (b.isPlayoff) SumoColors.Gold else SumoColors.TableBorder,
                            shape = SumoShapes.Md
                        )
                        .padding(start = 7.5.dp, end = 6.5.dp, top = 7.5.dp, bottom = 7.5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(bm.gap)
                ) {
                        // Day + Date -> Torikumi
                        Column(
                            modifier = Modifier
                                .width(bm.dayW)
                                .clip(innerBlockShape)
                                .background(if (b.isPlayoff) SumoColors.GoldSoft else SumoColors.InfoSoft)
                                .border(
                                    0.7.dp,
                                    if (b.isPlayoff) SumoColors.GoldBorder else SumoColors.InfoBorder,
                                    innerBlockShape
                                )
                                .clickable {
                                    onOpenTorikumi(b.bashoId, if (b.isPlayoff) 16 else b.day, b.divisionCode)
                                }
                                .padding(horizontal = 2.dp, vertical = 5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                dayLabel,
                                style = SumoTightTextStyle,
                                fontSize = (bm.daySp * damp).sp,
                                lineHeight = ((bm.daySp + 2f) * damp).sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (b.isPlayoff) SumoColors.AwardGold else SumoColors.Indigo,
                                maxLines = 1,
                                softWrap = false
                            )
                            if (!shortMd.isNullOrBlank()) {
                                Text(
                                    shortMd,
                                    style = SumoTabularTextStyle,
                                    fontSize = (8.6f * damp).sp,
                                    lineHeight = (10.2f * damp).sp,
                                    color = if (b.isPlayoff) SumoColors.AwardGold else SumoColors.TextSecondary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        // Result Mark (pure glyph, ★ for Kinboshi)
                        Box(Modifier.width(bm.markW), contentAlignment = Alignment.Center) {
                            ResultMarkGlyph(displayMark, size = if (isKinboshi) 13.5.dp else 12.dp)
                        }

                        // Exact 4:5 Opponent Portrait with TopCenter framing
                        LocalSumoImage(
                            db = db,
                            localPath = b.opponentThumbPath,
                            contentDescription = oppName,
                            modifier = Modifier
                                .width(bm.avatarW)
                                .height(bm.avatarH)
                                .clip(innerBlockShape)
                                .border(0.7.dp, SumoColors.BorderStrong, innerBlockShape)
                                .clickable(enabled = b.opponentId > 0) { onOpenRikishi(b.opponentId) },
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                            placeholderText = oppName
                        )

                        // Block 1: Opponent Rank + Shikona (zero ellipsis, wraps only for 7+ char lower-division ranks)
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable(enabled = b.opponentId > 0) { onOpenRikishi(b.opponentId) },
                            horizontalAlignment = Alignment.Start,
                            verticalArrangement = Arrangement.spacedBy(3.5.dp)
                        ) {
                            if (oppRankText.isNotEmpty()) {
                                val rankSp = when {
                                    oppRankText.length >= 7 -> bm.rankSp7
                                    oppRankText.length == 6 -> bm.rankSp6
                                    oppRankText.length == 5 -> bm.rankSp5
                                    else -> bm.rankSp4
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(SumoShapes.Xs)
                                        .background(SumoColors.IndigoSoft)
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    Text(
                                        oppRankText,
                                        style = SumoTightTextStyle,
                                        fontSize = (rankSp * damp).sp,
                                        lineHeight = ((rankSp + 2f) * damp).sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SumoColors.Link,
                                        maxLines = 2
                                    )
                                }
                            }
                            val nameSp = when {
                                oppName.length >= 6 -> bm.nameSp6
                                oppName.length == 5 -> bm.nameSp5
                                else -> bm.nameSp4
                            }
                            Text(
                                text = oppName,
                                style = SumoTightTextStyle,
                                fontSize = (nameSp * damp).sp,
                                lineHeight = ((nameSp + 2.2f) * damp).sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = SumoColors.Heading,
                                maxLines = 2
                            )
                        }

                        // Block 2: Opponent Basho Record Card (vivid jade-celadon tint, "相手" label, fixed width for straight columns)
                        if (!cleanOppRec.isNullOrBlank()) {
                            val oppRecSp = when {
                                cleanOppRec.length >= 7 -> bm.oppRecSp7
                                cleanOppRec.length == 6 -> bm.oppRecSp6
                                else -> bm.oppRecSp5
                            }
                            Column(
                                modifier = Modifier
                                    .width(bm.oppW)
                                    .clip(innerBlockShape)
                                    .background(SumoColors.JadeSoft)
                                    .border(SumoBorders.Thin, SumoColors.JadeBorder, innerBlockShape)
                                    .clickable(enabled = b.opponentId > 0) {
                                        onOpenRikishiBasho(b.opponentId, b.bashoId)
                                    }
                                    .padding(horizontal = 2.dp, vertical = 5.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    "相手",
                                    style = SumoTightTextStyle,
                                    fontSize = (8.5f * damp).sp,
                                    lineHeight = (10.2f * damp).sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SumoColors.JadeText.copy(alpha = 0.85f),
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Text(
                                    cleanOppRec,
                                    style = SumoTabularTextStyle,
                                    fontSize = (oppRecSp * damp).sp,
                                    lineHeight = ((oppRecSp + 2f) * damp).sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = SumoColors.JadeText,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .width(bm.oppW)
                                    .clip(innerBlockShape)
                                    .background(SumoColors.SurfaceMuted)
                                    .padding(horizontal = 2.dp, vertical = 5.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    "相手",
                                    style = SumoTightTextStyle,
                                    fontSize = (8.5f * damp).sp,
                                    lineHeight = (10.2f * damp).sp,
                                    color = SumoColors.MutedText,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Text(
                                    "—",
                                    style = SumoTabularTextStyle,
                                    fontSize = (bm.oppRecSp5 * damp).sp,
                                    lineHeight = ((bm.oppRecSp5 + 2f) * damp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.MutedText,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        // Block 3: Kimarite Pill (deep indigo win / soft crimson loss / amber fusen; zero ellipsis)
                        if (kimLabel != null) {
                            val kimBg = when {
                                isFusen -> SumoColors.WarningSoft
                                b.myResultMark == '△' -> SumoColors.ChipBg
                                won -> SumoColors.Indigo
                                else -> SumoColors.CrimsonSoft
                            }
                            val kimBorder = when {
                                isFusen -> SumoColors.WarningBorder
                                b.myResultMark == '△' -> SumoColors.BorderStrong
                                won -> SumoColors.Indigo
                                else -> SumoColors.CrimsonBorder
                            }
                            val kimFg = when {
                                isFusen -> SumoColors.Warning
                                b.myResultMark == '△' -> SumoColors.IndigoMid
                                won -> Color.White
                                else -> SumoColors.Crimson
                            }
                            val kimSp = when {
                                kimLabel.length >= 7 -> bm.kimSp7
                                kimLabel.length == 6 -> bm.kimSp6
                                kimLabel.length == 5 -> bm.kimSp5
                                else -> bm.kimSp4
                            }
                            val kimClickable = !isFusen && kimTrim != null && b.didWin != null
                            Box(
                                modifier = Modifier
                                    .width(bm.kimW)
                                    .clip(innerBlockShape)
                                    .background(kimBg)
                                    .border(0.7.dp, kimBorder, innerBlockShape)
                                    .let { mod ->
                                        if (kimClickable) {
                                            mod.clickable {
                                                b.didWin?.let { onOpenKimariteBouts(rikishiId, kimTrim!!, it) }
                                            }
                                        } else mod
                                    }
                                    .padding(horizontal = 1.5.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    kimLabel,
                                    style = SumoTightTextStyle,
                                    fontSize = (kimSp * damp).sp,
                                    lineHeight = ((kimSp + 2f) * damp).sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = kimFg,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .width(bm.kimW)
                                    .clip(innerBlockShape)
                                    .background(SumoColors.SurfaceMuted)
                                    .padding(horizontal = 2.5.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "—",
                                    style = SumoTightTextStyle,
                                    fontSize = (10f * damp).sp,
                                    lineHeight = (12f * damp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.MutedText,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        // Block 4: H2H Stat Card ("対戦" label, vivid amber / vivid blue / slate, fixed width for straight columns)
                        if (b.opponentId > 0) {
                            val h2hBg = when {
                                b.h2hWins > b.h2hLosses -> SumoColors.GoldSoft
                                b.h2hWins < b.h2hLosses -> SumoColors.InfoSoft
                                else -> SumoColors.TrayBg
                            }
                            val h2hBorder = when {
                                b.h2hWins > b.h2hLosses -> SumoColors.GoldBorder
                                b.h2hWins < b.h2hLosses -> SumoColors.InfoBorder
                                else -> SumoColors.BorderStrong
                            }
                            val h2hLabelColor = when {
                                b.h2hWins > b.h2hLosses -> SumoColors.AwardGold
                                b.h2hWins < b.h2hLosses -> SumoColors.Info
                                else -> SumoColors.TextSecondary
                            }
                            val h2hColor = when {
                                b.h2hWins > b.h2hLosses -> SumoColors.AwardGold
                                b.h2hWins < b.h2hLosses -> SumoColors.Link
                                else -> SumoColors.IndigoMid
                            }
                            val h2hStr = "${b.h2hWins}-${b.h2hLosses}"
                            val h2hSp = if (h2hStr.length >= 5) bm.h2hSpLong else bm.h2hSp
                            Column(
                                modifier = Modifier
                                    .width(bm.h2hW)
                                    .clip(innerBlockShape)
                                    .background(h2hBg)
                                    .border(SumoBorders.Thin, h2hBorder, innerBlockShape)
                                    .clickable { onOpenOpponent(rikishiId, b.opponentId) }
                                    .padding(horizontal = 2.dp, vertical = 5.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    "対戦",
                                    style = SumoTightTextStyle,
                                    fontSize = (8.5f * damp).sp,
                                    lineHeight = (10.2f * damp).sp,
                                    color = h2hLabelColor,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Text(
                                    h2hStr,
                                    style = SumoTabularTextStyle,
                                    fontSize = (h2hSp * damp).sp,
                                    lineHeight = ((h2hSp + 1.8f) * damp).sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = h2hColor,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        } else {
                            Spacer(Modifier.width(bm.h2hW))
                        }
                }
                }
            }
            item(key = "rb_tail", contentType = "spacer") { Spacer(Modifier.height(24.dp)) }
        }
        ScrollToTopFab(pageListState)
        }
        }
        }
        }
    }

    if (showBashoPicker) {
        val pickerLayout = LocalSumoWindowLayout.current
        val pickerMaxHeight = (pickerLayout.heightDp * 0.50f).coerceIn(140.dp, 420.dp)
        val pickerInitIdx = remember(banzukeHist, selectedBashoId) {
            banzukeHist.indexOfFirst { it.bashoId == selectedBashoId }.coerceAtLeast(0)
        }
        val pickerState = rememberLazyListState(initialFirstVisibleItemIndex = pickerInitIdx)
        val pickerDamp = denseFontDamp(LocalDensity.current.fontScale, targetMaxScale = 1.25f, minFloor = 0.62f)
        SumoPickerDialog(
            title = "${displayName} 出場場所（全${banzukeHist.size}場所）",
            onDismiss = { showBashoPicker = false }
        ) {
            LazyColumn(state = pickerState, modifier = Modifier.heightIn(max = pickerMaxHeight), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                itemsIndexed(banzukeHist, key = { idx, row -> "${row.bashoId}_${row.divisionCode}_${row.rankOrder}_$idx" }) { _, row ->
                    val isCur = row.bashoId == selectedBashoId
                    val rec = cleanRecordRaw(row.recordRaw)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .clip(SumoShapes.Sm)
                            .background(if (isCur) SumoColors.IndigoSoft else SumoColors.CardBg)
                            .border(
                                width = if (isCur) SumoBorders.Standard else SumoBorders.Hairline,
                                color = if (isCur) SumoColors.Indigo else SumoColors.TableBorder,
                                shape = SumoShapes.Sm
                            )
                            .clickable {
                                selectedBashoId = row.bashoId
                                showBashoPicker = false
                            }
                            .padding(horizontal = 11.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                "${formatBashoIdEraJp(row.bashoId)}（${row.bashoId.take(4)}）",
                                style = SumoTabularTextStyle,
                                fontSize = (13f * pickerDamp).sp,
                                lineHeight = (16f * pickerDamp).sp,
                                fontWeight = if (isCur) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = if (isCur) SumoColors.Indigo else SumoColors.Heading,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                row.fullRankName,
                                style = SumoTightTextStyle,
                                fontSize = (11f * pickerDamp).sp,
                                lineHeight = (14f * pickerDamp).sp,
                                color = SumoColors.MutedText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!row.awardMarks.isNullOrBlank()) {
                            AwardMarksRow(awardMarks = row.awardMarks, compact = true)
                        }
                        if (!rec.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isCur) SumoColors.Indigo else SumoColors.ChipBg)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    rec,
                                    style = SumoTabularTextStyle,
                                    fontSize = (11.5f * pickerDamp).sp,
                                    lineHeight = (14f * pickerDamp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isCur) Color.White else SumoColors.IndigoMid,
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
}

/**
 * SumoDB `Rikishi_opp.aspx` equivalent:
 * Dedicated Head-to-Head screen comparing Wrestler A vs Wrestler B with division breakdown,
 * win ratio bar, recent streak strip, and full chronological bout list.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RikishiOpponentScreen(
    db: SumoDatabase,
    rikishiId: Int,
    opponentId: Int,
    onBack: () -> Unit,
    onOpenRikishi: (Int) -> Unit,
    onOpenTorikumi: (String, Int, Int) -> Unit
) {
    val nav = LocalSumoNavigator.current
    val dataRevision = LocalDataRevision.current
    var profileA by remember(rikishiId) { mutableStateOf(db.peekRikishiProfile(rikishiId)) }
    var profileB by remember(opponentId) { mutableStateOf(db.peekRikishiProfile(opponentId)) }
    var bouts by remember(rikishiId, opponentId) { mutableStateOf<List<TorikumiBout>>(emptyList()) }
    var boutsLoaded by remember(rikishiId, opponentId) { mutableStateOf(false) }
    var filterDiv by rememberSaveable(rikishiId, opponentId) { mutableStateOf<Int?>(null) }
    var oldestFirst by rememberSaveable(rikishiId, opponentId) { mutableStateOf(false) }
    val kimMapRev by db.kimariteCacheVersion.collectAsState()
    val listState = rememberLazyListState()

    LaunchedEffect(dataRevision, kimMapRev) {
        if (db.peekKimariteIdxSync("寄り切り") == null) {
            withContext(Dispatchers.IO) { db.resolveKimariteIdxSync("寄り切り") }
        }
    }

    LaunchedEffect(rikishiId, opponentId, dataRevision) {
        profileA = db.getRikishiProfile(rikishiId)
        profileB = db.getRikishiProfile(opponentId)
        bouts = db.getRikishiH2HBouts(rikishiId, opponentId)
        boutsLoaded = true
    }

    val nameA = remember(profileA?.shikona, bouts, rikishiId) {
        val raw = profileA?.shikona?.ifBlank { null }
            ?: bouts.firstOrNull()?.let { if (it.eastRikishiId == rikishiId) it.eastShikona else it.westShikona }
        raw?.let { cleanShikonaDisplay(it).substringBefore(" ").substringBefore("\u3000") } ?: "力士A"
    }
    val nameB = remember(profileB?.shikona, bouts, opponentId) {
        val raw = profileB?.shikona?.ifBlank { null }
            ?: bouts.firstOrNull()?.let { if (it.eastRikishiId == opponentId) it.eastShikona else it.westShikona }
        raw?.let { cleanShikonaDisplay(it).substringBefore(" ").substringBefore("\u3000") } ?: "力士B"
    }

    val winsA = remember(bouts, rikishiId) { bouts.count { it.winnerRikishiId == rikishiId } }
    val winsB = remember(bouts, opponentId) { bouts.count { it.winnerRikishiId == opponentId } }
    val decidedBouts = remember(bouts) {
        bouts.filter { it.winnerRikishiId != null || it.winnerSide == "draw" || it.isFusensho || it.kimariteName?.trim() == "不戦" }
    }
    val decidedCount = decidedBouts.size
    val playoffBouts = remember(bouts) { bouts.filter { it.isPlayoff } }
    val distinctDivs = remember(bouts) { bouts.map { it.divisionCode }.distinct().sorted() }
    val summaryNotes = remember(decidedBouts, rikishiId, opponentId) {
        val decidedDivs = decidedBouts.map { it.divisionCode }.distinct().sorted()
        val decidedPlayoffs = decidedBouts.filter { it.isPlayoff }
        val decidedFusen = decidedBouts.filter { it.isFusensho || it.kimariteName?.trim() == "不戦" }
        buildList {
            if (decidedDivs.size > 1 || decidedPlayoffs.isNotEmpty() || decidedFusen.isNotEmpty()) {
                decidedDivs.forEach { dc ->
                    val sub = decidedBouts.filter { it.divisionCode == dc }
                    val w1 = sub.count { it.winnerRikishiId == rikishiId }
                    val w2 = sub.count { it.winnerRikishiId == opponentId }
                    add("${DivisionNames.nameOf(dc)} $w1-$w2")
                }
            }
            if (decidedPlayoffs.isNotEmpty()) {
                val pw1 = decidedPlayoffs.count { it.winnerRikishiId == rikishiId }
                val pw2 = decidedPlayoffs.count { it.winnerRikishiId == opponentId }
                add("決定戦 $pw1-$pw2")
            }
            if (decidedFusen.isNotEmpty()) {
                add("不戦 ${decidedFusen.size}")
            }
        }
    }
    val displayed = remember(bouts, filterDiv, oldestFirst) {
        val base = when (filterDiv) {
            null -> bouts
            -1 -> bouts.filter { it.isPlayoff }
            else -> bouts.filter { it.divisionCode == filterDiv }
        }
        if (oldestFirst) base.reversed() else base
    }

    val layout = LocalSumoWindowLayout.current
    val screenHPad = layout.horizontalPadding
    val boutCols = layout.boutColumns
    val h2hRows = remember(displayed, boutCols) { displayed.chunked(boutCols) }
    val oppFontScale = LocalDensity.current.fontScale
    val oppDamp = denseFontDamp(oppFontScale, targetMaxScale = 1.15f, minFloor = 0.56f)
    val oppCenterW = (92f * oppFontScale.coerceIn(1f, 1.16f)).dp
    val filterItems = remember(bouts, distinctDivs, playoffBouts) {
        buildList<Pair<Int?, String>> {
            add(null to "すべて(${bouts.size})")
            if (distinctDivs.size > 1) {
                distinctDivs.forEach { dc ->
                    val cnt = bouts.count { it.divisionCode == dc }
                    add(dc to "${DivisionNames.nameOf(dc)}($cnt)")
                }
            }
            if (playoffBouts.isNotEmpty()) {
                add(-1 to "決定戦(${playoffBouts.size})")
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
        SumoTopBar(
            title = "対戦成績（$nameA 対 $nameB）",
            subtitle = if (boutsLoaded) "通算 ${winsA}勝 ${winsB}敗（全${decidedCount}番）" else null,
            onBack = onBack,
            allowTwoLineTitle = true
        )

        val h2hCaptureTarget = rememberLazyCaptureTarget(
            listState = listState,
            title = "対戦_${nameA}対${nameB}",
            itemCount = displayed.size,
            alwaysFull = true,
            itemsPerRow = boutCols
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(modifier = Modifier.widthIn(max = if (boutCols > 1) 1140.dp else 880.dp).fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().captureViewport(h2hCaptureTarget),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // H2H Hero Card (symmetric tie styling, exact 4:5 TopCenter portraits)
            item {
                val tot = (winsA + winsB).coerceAtLeast(1)
                val fracA = (winsA.toFloat() / tot).coerceIn(0f, 1f)
                val pctA = if (winsA + winsB > 0) String.format(Locale.US, "%.1f%%", fracA * 100f) else "—"
                val pctB = if (winsA + winsB > 0) String.format(Locale.US, "%.1f%%", (1f - fracA) * 100f) else "—"
                val aLeads = winsA > winsB
                val bLeads = winsB > winsA
                val portraitShape = remember { RoundedCornerShape(10.dp) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = screenHPad, vertical = 8.dp)
                        .clip(SumoShapes.Lg)
                        .background(SumoColors.Indigo)
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        // Wrestler A
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onOpenRikishi(rikishiId) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            LocalSumoImage(
                                db = db,
                                localPath = profileA?.thumbLocalPath ?: profileA?.photoLocalPath ?: profileA?.sumodbPhotoLocalPath,
                                contentDescription = nameA,
                                modifier = Modifier
                                    .width(64.dp)
                                    .height(80.dp)
                                    .clip(portraitShape)
                                    .border(
                                        width = if (aLeads) 2.dp else 1.2.dp,
                                        color = if (aLeads) SumoColors.Gold else Color.White.copy(alpha = 0.45f),
                                        shape = portraitShape
                                    ),
                                contentScale = ContentScale.Crop,
                                alignment = Alignment.TopCenter,
                                placeholderText = nameA
                            )
                            Text(
                                nameA,
                                style = SumoTightTextStyle,
                                fontSize = ((if (nameA.length >= 6) 13.5f else 16f) * oppDamp).sp,
                                lineHeight = (18f * oppDamp).sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            val subA = listOfNotNull(
                                normalizeCompactRankName(profileA?.highestRankSumodb) ?: normalizeCompactRankName(profileA?.highestRank),
                                formatHeyaName(profileA?.heyaName, withSuffix = false, compact = true)
                            ).joinToString("・")
                            if (subA.isNotBlank()) {
                                Text(
                                    subA,
                                    style = SumoTightTextStyle,
                                    fontSize = (10f * oppDamp).sp,
                                    lineHeight = (13f * oppDamp).sp,
                                    color = Color.White.copy(alpha = 0.78f),
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        // Score Display (symmetric tie styling, vertically centered against the 80dp portraits)
                        val scoreSp = (if (winsA >= 10 || winsB >= 10) 27f else 32f) * oppDamp
                        Column(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 80.dp)
                                .padding(horizontal = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(
                                    "$winsA",
                                    style = SumoTabularTextStyle,
                                    fontSize = scoreSp.sp,
                                    lineHeight = scoreSp.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (aLeads) SumoColors.Gold else Color.White,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Text(
                                    "-",
                                    style = SumoTabularTextStyle,
                                    fontSize = (20f * oppDamp).sp,
                                    lineHeight = (20f * oppDamp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White.copy(alpha = 0.55f),
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Text(
                                    "$winsB",
                                    style = SumoTabularTextStyle,
                                    fontSize = scoreSp.sp,
                                    lineHeight = scoreSp.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (bLeads) SumoColors.Gold else Color.White,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            Text(
                                "全${decidedCount}番",
                                style = SumoTabularTextStyle,
                                fontSize = (11.5f * oppDamp).sp,
                                lineHeight = (13.5f * oppDamp).sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White.copy(alpha = 0.85f),
                                maxLines = 1,
                                softWrap = false
                            )
                            Text(
                                "$pctA・$pctB",
                                style = SumoTabularTextStyle,
                                fontSize = (10f * oppDamp).sp,
                                lineHeight = (12f * oppDamp).sp,
                                color = SumoColors.GoldSubtleText,
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        // Wrestler B
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onOpenRikishi(opponentId) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            LocalSumoImage(
                                db = db,
                                localPath = profileB?.thumbLocalPath ?: profileB?.photoLocalPath ?: profileB?.sumodbPhotoLocalPath,
                                contentDescription = nameB,
                                modifier = Modifier
                                    .width(64.dp)
                                    .height(80.dp)
                                    .clip(portraitShape)
                                    .border(
                                        width = if (bLeads) 2.dp else 1.2.dp,
                                        color = if (bLeads) SumoColors.Gold else Color.White.copy(alpha = 0.45f),
                                        shape = portraitShape
                                    ),
                                contentScale = ContentScale.Crop,
                                alignment = Alignment.TopCenter,
                                placeholderText = nameB
                            )
                            Text(
                                nameB,
                                style = SumoTightTextStyle,
                                fontSize = ((if (nameB.length >= 6) 13.5f else 16f) * oppDamp).sp,
                                lineHeight = (18f * oppDamp).sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            val subB = listOfNotNull(
                                normalizeCompactRankName(profileB?.highestRankSumodb) ?: normalizeCompactRankName(profileB?.highestRank),
                                formatHeyaName(profileB?.heyaName, withSuffix = false, compact = true)
                            ).joinToString("・")
                            if (subB.isNotBlank()) {
                                Text(
                                    subB,
                                    style = SumoTightTextStyle,
                                    fontSize = (10f * oppDamp).sp,
                                    lineHeight = (13f * oppDamp).sp,
                                    color = Color.White.copy(alpha = 0.78f),
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Visual Split Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(SumoShapes.Xs)
                            .background(Color.White.copy(alpha = 0.22f))
                    ) {
                        if (fracA > 0f) {
                            Box(Modifier.fillMaxWidth(fracA).height(8.dp).background(SumoColors.Gold))
                        }
                    }

                    if (summaryNotes.isNotEmpty()) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            summaryNotes.forEach { note ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(Color.White.copy(alpha = 0.15f))
                                        .padding(horizontal = 9.dp, vertical = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        note,
                                        style = SumoTabularTextStyle,
                                        fontSize = (11f * oppDamp).sp,
                                        lineHeight = (13f * oppDamp).sp,
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Division / Playoff Filter Tray (only when multiple buckets exist; sort toggle lives in SectionBanner)
            if (filterItems.size > 1) {
                item {
                    val filterCols = when (filterItems.size) {
                        5, 6 -> 3
                        else -> filterItems.size.coerceAtMost(4)
                    }
                    SegmentedTabGrid(
                        items = filterItems,
                        selected = filterDiv,
                        columnsPerRow = filterCols,
                        modifier = Modifier.padding(horizontal = screenHPad, vertical = 2.dp),
                        onSelect = { filterDiv = it }
                    )
                }
            }

            if (boutsLoaded && displayed.isEmpty()) {
                item {
                    SumoEmptyState(message = "1958年以降の対戦記録はありません")
                }
            } else if (displayed.isNotEmpty()) {
                item {
                    SectionBanner(
                        title = "対戦一覧",
                        subtitle = "${displayed.size}番",
                        topPadding = 6.dp,
                        trailingContent = {
                            if (displayed.size > 1) {
                                Row(
                                    modifier = Modifier
                                        .heightIn(min = 30.dp)
                                        .clip(SumoShapes.Pill)
                                        .background(SumoColors.CardBg)
                                        .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Pill)
                                        .clickable { oldestFirst = !oldestFirst }
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        text = if (oldestFirst) "↑ 古い順" else "↓ 新しい順",
                                        style = SumoTightTextStyle,
                                        fontSize = (11f * oppDamp).sp,
                                        lineHeight = (13f * oppDamp).sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SumoColors.Indigo,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    )
                }
            }

            items(h2hRows, key = { row -> row.first().id }) { rowItems ->
                AdaptiveGridRow(
                    rowItems = rowItems,
                    columns = boutCols,
                    horizontalSpacing = 8.dp,
                    modifier = Modifier.padding(horizontal = screenHPad)
                ) { b, itemMod ->
                val aIsEast = b.eastRikishiId == rikishiId
                val aRank = if (aIsEast) b.eastRank else b.westRank
                val aName = cleanShikonaDisplay(if (aIsEast) b.eastShikona else b.westShikona).substringBefore(" ").substringBefore("\u3000")
                val bRank = if (aIsEast) b.westRank else b.eastRank
                val bName = cleanShikonaDisplay(if (aIsEast) b.westShikona else b.eastShikona).substringBefore(" ").substringBefore("\u3000")
                val aWon = b.winnerRikishiId == rikishiId
                val bWon = b.winnerRikishiId == opponentId
                val isFusenBout = b.isFusensho || b.kimariteName?.trim() == "不戦"
                val isKinboshi = when {
                    aWon -> isKinboshiBout(b.divisionCode, b.isPlayoff, isFusenBout, aRank, bRank, b.kimariteName)
                    bWon -> isKinboshiBout(b.divisionCode, b.isPlayoff, isFusenBout, bRank, aRank, b.kimariteName)
                    else -> false
                }
                val markA = when {
                    aWon -> if (isKinboshi) '★' else if (isFusenBout) '□' else '○'
                    bWon -> if (isFusenBout) '■' else '●'
                    isFusenBout -> '■'
                    b.winnerSide == "draw" -> '△'
                    else -> '-'
                }
                val markB = when {
                    bWon -> if (isKinboshi) '★' else if (isFusenBout) '□' else '○'
                    aWon -> if (isFusenBout) '■' else '●'
                    isFusenBout -> '■'
                    b.winnerSide == "draw" -> '△'
                    else -> '-'
                }

                Column(
                    modifier = itemMod
                        .clip(SumoShapes.Md)
                        .background(SumoColors.CardBg)
                        .border(
                            width = if (b.isPlayoff) SumoBorders.Emphasis else SumoBorders.Thin,
                            color = if (b.isPlayoff) SumoColors.Gold else SumoColors.TableBorder,
                            shape = SumoShapes.Md
                        )
                ) {
                    // Tinted Header Strip: Japanese era basho + day + date -> Torikumi, borderless division -> Banzuke link
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (b.isPlayoff) SumoColors.GoldSoft else SumoColors.SurfaceSubtle)
                            .padding(horizontal = 11.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val md = formatIsoDateShortMd(b.boutDate)
                        Text(
                            buildString {
                                append(formatBashoIdEraJp(b.bashoId))
                                append("  ")
                                append(if (b.isPlayoff) "優勝決定戦" else "${b.day}日目")
                                if (!md.isNullOrBlank()) append("（$md）")
                            },
                            style = SumoTabularTextStyle,
                            fontSize = (11.5f * oppDamp).sp,
                            lineHeight = (14f * oppDamp).sp,
                            fontWeight = FontWeight.Bold,
                            color = if (b.isPlayoff) SumoColors.AwardGold else SumoColors.Link,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    onOpenTorikumi(b.bashoId, if (b.isPlayoff) 16 else b.day, b.divisionCode)
                                }
                        )
                        Row(
                            modifier = Modifier
                                .clip(SumoShapes.Xs)
                                .clickable { nav.openBanzuke(b.bashoId) }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                if (filterDiv != null && filterDiv!! >= 0) "番付" else "${DivisionNames.nameOf(b.divisionCode)} · 番付",
                                style = SumoTightTextStyle,
                                fontSize = (10.5f * oppDamp).sp,
                                lineHeight = (12.5f * oppDamp).sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SumoColors.Link,
                                maxLines = 1,
                                softWrap = false
                            )
                            ChevronGlyph(isLeft = false, color = SumoColors.Link, size = 9.dp)
                        }
                    }
                    HorizontalDivider(thickness = SumoBorders.Hairline, color = SumoColors.DividerSubtle)

                    // Unified Matchup Body (drawBehind bands eliminate IntrinsicSize.Min double-measure!)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (boutCols > 1) Modifier.weight(1f) else Modifier)
                            .drawBehind {
                                val centerW = oppCenterW.toPx()
                                val sideW = ((size.width - centerW) / 2f).coerceAtLeast(0f)
                                if (aWon && sideW > 0f) {
                                    drawRect(SumoColors.WinTint, Offset.Zero, Size(sideW, size.height))
                                }
                                drawRect(SumoColors.SurfaceSubtle, Offset(sideW, 0f), Size(centerW, size.height))
                                if (bWon && sideW > 0f) {
                                    drawRect(SumoColors.WinTint, Offset(sideW + centerW, 0f), Size(sideW, size.height))
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { nav.openRikishiBasho(rikishiId, b.bashoId) }
                                .padding(horizontal = 6.dp, vertical = 9.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)
                            ) {
                                ResultMarkGlyph(markA, size = if (markA == '★') 13.5.dp else 11.dp)
                                Text(
                                    aRank ?: "",
                                    style = SumoTightTextStyle,
                                    fontSize = (10f * oppDamp).sp,
                                    lineHeight = (12.5f * oppDamp).sp,
                                    color = SumoColors.MutedText,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                            }
                            Text(
                                aName,
                                style = SumoTightTextStyle,
                                fontSize = ((if (aName.length >= 6) 12.5f else if (aName.length == 5) 13.8f else 15f) * oppDamp).sp,
                                lineHeight = (17f * oppDamp).sp,
                                fontWeight = if (aWon) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = if (aWon) SumoColors.Heading else SumoColors.Text,
                                textAlign = TextAlign.Center,
                                maxLines = 2
                            )
                        }

                        val kim = b.kimariteName?.trim()?.ifBlank { null }
                        val isFusen = b.isFusensho || kim == "不戦"
                        val isDraw = b.winnerSide == "draw"
                        val hasEncyclopedia = remember(kim, isFusen, kimMapRev) {
                            !isFusen && kim != null && db.peekKimariteIdxSync(kim) != null
                        }
                        val dispText = when {
                            isFusen -> "不戦"
                            kim != null -> kim
                            isDraw -> "引分"
                            else -> "—"
                        }
                        val kimPillShape = remember { RoundedCornerShape(7.dp) }
                        Box(
                            modifier = Modifier
                                .width(oppCenterW)
                                .padding(horizontal = 5.dp, vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(kimPillShape)
                                    .background(
                                        when {
                                            isFusen -> SumoColors.WarningSoft
                                            hasEncyclopedia -> SumoColors.IndigoSoft
                                            kim != null || isDraw -> SumoColors.TrayBg
                                            else -> SumoColors.SurfaceMuted
                                        }
                                    )
                                    .then(
                                        when {
                                            isFusen -> Modifier.border(SumoBorders.Hairline, SumoColors.WarningBorder, kimPillShape)
                                            hasEncyclopedia -> Modifier.border(SumoBorders.Hairline, SumoColors.Indigo.copy(alpha = 0.22f), kimPillShape)
                                            else -> Modifier
                                        }
                                    )
                                    .let { m -> if (hasEncyclopedia) m.clickable { nav.openKimariteByName(kim!!) } else m }
                                    .padding(horizontal = 4.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    dispText,
                                    style = SumoTightTextStyle,
                                    fontSize = ((if (dispText.length >= 6) 9.5f else 11f) * oppDamp).sp,
                                    lineHeight = (13.2f * oppDamp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = when {
                                        isFusen -> SumoColors.Warning
                                        hasEncyclopedia -> SumoColors.Link
                                        kim != null || isDraw -> SumoColors.Heading
                                        else -> SumoColors.MutedText
                                    },
                                    textAlign = TextAlign.Center,
                                    maxLines = 2
                                )
                            }
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { nav.openRikishiBasho(opponentId, b.bashoId) }
                                .padding(horizontal = 6.dp, vertical = 9.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)
                            ) {
                                Text(
                                    bRank ?: "",
                                    style = SumoTightTextStyle,
                                    fontSize = (10f * oppDamp).sp,
                                    lineHeight = (12.5f * oppDamp).sp,
                                    color = SumoColors.MutedText,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                ResultMarkGlyph(markB, size = if (markB == '★') 13.5.dp else 11.dp)
                            }
                            Text(
                                bName,
                                style = SumoTightTextStyle,
                                fontSize = ((if (bName.length >= 6) 12.5f else if (bName.length == 5) 13.8f else 15f) * oppDamp).sp,
                                lineHeight = (17f * oppDamp).sp,
                                fontWeight = if (bWon) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = if (bWon) SumoColors.Heading else SumoColors.Text,
                                textAlign = TextAlign.Center,
                                maxLines = 2
                            )
                        }
                    }
                }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
        ScrollToTopFab(listState)
        }
        }
    }
}

/**
 * All bouts won or lost by a specific kimarite for a given wrestler.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RikishiKimariteBoutsScreen(
    db: SumoDatabase,
    rikishiId: Int,
    kimariteName: String,
    initialAsWinner: Boolean,
    onBack: () -> Unit,
    onOpenRikishi: (Int) -> Unit,
    onOpenTorikumi: (String, Int, Int) -> Unit,
    onOpenOpponent: (Int, Int) -> Unit,
    onActiveWinnerModeChanged: ((Boolean) -> Unit)? = null
) {
    val nav = LocalSumoNavigator.current
    val dataRevision = LocalDataRevision.current
    var profile by remember(rikishiId) { mutableStateOf(db.peekRikishiProfile(rikishiId)) }
    var asWinner by rememberSaveable(rikishiId, kimariteName, initialAsWinner) { mutableStateOf(initialAsWinner) }
    var winBouts by remember(rikishiId, kimariteName) { mutableStateOf<List<RikishiKimariteBoutRow>>(emptyList()) }
    var loseBouts by remember(rikishiId, kimariteName) { mutableStateOf<List<RikishiKimariteBoutRow>>(emptyList()) }
    var loadedModeRevs by remember(rikishiId, kimariteName) { mutableStateOf<Map<Boolean, Int>>(emptyMap()) }
    var displayedAsWinner by remember(rikishiId, kimariteName) { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(asWinner) {
        onActiveWinnerModeChanged?.invoke(asWinner)
    }

    LaunchedEffect(rikishiId, dataRevision) { profile = db.getRikishiProfile(rikishiId) }
    LaunchedEffect(rikishiId, kimariteName, asWinner, dataRevision) {
        if (loadedModeRevs[asWinner] != dataRevision) {
            val loaded = db.getRikishiBoutsByKimarite(rikishiId, kimariteName, asWinner)
            if (asWinner) winBouts = loaded else loseBouts = loaded
            loadedModeRevs = loadedModeRevs + (asWinner to dataRevision)
        }
        displayedAsWinner = asWinner
    }

    var hasKimEncyclopedia by remember(kimariteName) {
        mutableStateOf(db.peekKimariteIdxSync(kimariteName) != null)
    }
    LaunchedEffect(kimariteName, dataRevision) {
        hasKimEncyclopedia = withContext(Dispatchers.IO) { db.resolveKimariteIdxSync(kimariteName) != null }
    }

    val name = remember(profile?.shikona) {
        profile?.shikona?.ifBlank { null }?.let { cleanShikonaDisplay(it).substringBefore(" ").substringBefore("\u3000") } ?: "力士"
    }
    val layout = LocalSumoWindowLayout.current
    val screenHPad = layout.horizontalPadding
    val boutCols = layout.boutColumns
    val kimDamp = denseFontDamp(LocalDensity.current.fontScale, targetMaxScale = 1.16f, minFloor = 0.58f)

    Column(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
        SumoTopBar(
            title = kimariteName,
            subtitle = "$name・決まり手別取組",
            onBack = onBack,
            allowTwoLineTitle = true,
            actions = {
                if (hasKimEncyclopedia) {
                    TopBarActionButton("図鑑") { nav.openKimariteByName(kimariteName) }
                }
                TopBarActionButton("力士") { onOpenRikishi(rikishiId) }
            }
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(modifier = Modifier.widthIn(max = if (boutCols > 1) 1140.dp else 880.dp).fillMaxSize()) {
        SegmentedTabGrid(
            items = listOf(true to "勝ち取組", false to "負け取組"),
            selected = asWinner,
            columnsPerRow = 2,
            modifier = Modifier.padding(horizontal = screenHPad, vertical = 7.dp),
            onSelect = { asWinner = it }
        )

        AnimatedContent(
            targetState = displayedAsWinner,
            transitionSpec = { sumoOpaqueCrossfade(185) },
            modifier = Modifier.weight(1f),
            label = "kimariteWinLose"
        ) { activeAsWinner ->
            if (activeAsWinner == null) {
                Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page))
            } else {
            val pageBouts = if (activeAsWinner) winBouts else loseBouts
            val pageLoaded = activeAsWinner in loadedModeRevs
            val pageListState = rememberLazyListState()
            val kimBoutRows = remember(pageBouts, boutCols) { pageBouts.chunked(boutCols) }
            val kimBoutsCaptureTarget = rememberLazyCaptureTarget(
                listState = pageListState,
                title = "${kimariteName}_${if (activeAsWinner) "勝ち" else "負け"}",
                itemCount = pageBouts.size,
                alwaysFull = false,
                largeListThreshold = 30,
                maxSelectableCount = 150,
                countUnit = "番",
                countPresets = LongCaptureController.DEFAULT_COUNT_PRESETS,
                defaultCount = 50,
                headerItemCount = 1,
                itemsPerRow = boutCols
            )
        Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
        LazyColumn(
            state = pageListState,
            modifier = Modifier.fillMaxSize().captureViewport(kimBoutsCaptureTarget),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item {
                SectionBanner(
                    "${kimariteName}での${if (activeAsWinner) "勝ち" else "負け"}取組",
                    if (pageLoaded) "${pageBouts.size}番" else ""
                )
            }
            if (pageLoaded && pageBouts.isEmpty()) {
                item {
                    SumoEmptyState(message = "該当する取組データがありません")
                }
            }
            items(kimBoutRows, key = { row -> row.first().id }) { rowItems ->
                AdaptiveGridRow(
                    rowItems = rowItems,
                    columns = boutCols,
                    horizontalSpacing = 8.dp,
                    modifier = Modifier.padding(horizontal = screenHPad)
                ) { b, itemMod ->
                val oppName = cleanShikonaDisplay(b.opponentShikona).substringBefore(" ").substringBefore("\u3000")
                val md = formatIsoDateShortMd(b.boutDate)
                val isKinboshi = activeAsWinner && isKinboshiBout(
                    b.divisionCode, b.isPlayoff, b.myResultMark == '□',
                    b.myRank, b.opponentRank,
                    kimariteName
                )
                val displayMark = if (isKinboshi) '★' else b.myResultMark
                val highlightCard = b.isPlayoff || isKinboshi
                Column(
                    modifier = itemMod
                        .clip(SumoShapes.Md)
                        .background(if (highlightCard) SumoColors.WinTintSoft else SumoColors.CardBg)
                        .border(
                            width = if (b.isPlayoff) SumoBorders.Emphasis else SumoBorders.Thin,
                            color = if (b.isPlayoff) SumoColors.Gold else SumoColors.TableBorder,
                            shape = SumoShapes.Md
                        )
                ) {
                    // Header Strip matching RikishiOpponentScreen
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (b.isPlayoff) SumoColors.GoldSoft else SumoColors.SurfaceSubtle)
                            .padding(horizontal = 11.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            buildString {
                                append(formatBashoIdEraJp(b.bashoId))
                                append("  ")
                                append(if (b.isPlayoff) "優勝決定戦" else "${b.day}日目")
                                if (!md.isNullOrBlank()) append("（$md）")
                            },
                            style = SumoTabularTextStyle,
                            fontSize = (11.5f * kimDamp).sp,
                            lineHeight = (14f * kimDamp).sp,
                            fontWeight = FontWeight.Bold,
                            color = if (b.isPlayoff) SumoColors.AwardGold else SumoColors.Link,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    onOpenTorikumi(b.bashoId, if (b.isPlayoff) 16 else b.day, b.divisionCode)
                                }
                        )
                        Row(
                            modifier = Modifier
                                .clip(SumoShapes.Xs)
                                .clickable { nav.openBanzuke(b.bashoId) }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                "${DivisionNames.nameOf(b.divisionCode)} · 番付",
                                style = SumoTightTextStyle,
                                fontSize = (10.5f * kimDamp).sp,
                                lineHeight = (12.5f * kimDamp).sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SumoColors.Link,
                                maxLines = 1,
                                softWrap = false
                            )
                            ChevronGlyph(isLeft = false, color = SumoColors.Link, size = 9.dp)
                        }
                    }
                    HorizontalDivider(thickness = SumoBorders.Hairline, color = SumoColors.DividerSubtle)

                    // Main Bout Row with Exact 4:5 TopCenter Opponent Portrait
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Box(Modifier.width(16.dp), contentAlignment = Alignment.Center) {
                            ResultMarkGlyph(displayMark, size = if (isKinboshi) 15.dp else 13.dp)
                        }
                        LocalSumoImage(
                            db = db,
                            localPath = b.opponentThumbPath,
                            contentDescription = oppName,
                            modifier = Modifier
                                .width(40.dp)
                                .height(50.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .border(SumoBorders.Hairline, SumoColors.TableBorder, RoundedCornerShape(7.dp))
                                .clickable(enabled = b.opponentId > 0) { onOpenRikishi(b.opponentId) },
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                            placeholderText = oppName
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                itemVerticalAlignment = Alignment.CenterVertically
                            ) {
                                if (!b.opponentRank.isNullOrBlank()) {
                                    Text(
                                        b.opponentRank,
                                        style = SumoTightTextStyle,
                                        fontSize = (10.5f * kimDamp).sp,
                                        lineHeight = (13f * kimDamp).sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SumoColors.IndigoMid,
                                        maxLines = 2
                                    )
                                }
                                Text(
                                    text = oppName,
                                    style = SumoTightTextStyle,
                                    fontSize = ((if (oppName.length >= 6) 13.5f else 15f) * kimDamp).sp,
                                    lineHeight = (17.5f * kimDamp).sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = SumoColors.Heading,
                                    maxLines = 2,
                                    modifier = Modifier.clickable(enabled = b.opponentId > 0) {
                                        onOpenRikishi(b.opponentId)
                                    }
                                )
                            }
                            val myShort = cleanShikonaDisplay(b.myShikona).substringBefore(" ").substringBefore("\u3000")
                            val myContextLabel = buildString {
                                if (!b.myRank.isNullOrBlank()) {
                                    append("当時：").append(b.myRank)
                                    if (myShort.isNotBlank() && myShort != name) {
                                        append(" ").append(myShort)
                                    }
                                } else if (myShort.isNotBlank() && myShort != name) {
                                    append("当時：").append(myShort)
                                } else {
                                    append("場所戦績")
                                }
                            }
                            Text(
                                myContextLabel,
                                style = SumoTightTextStyle,
                                fontSize = (11f * kimDamp).sp,
                                lineHeight = (14f * kimDamp).sp,
                                color = SumoColors.Link,
                                maxLines = 2,
                                modifier = Modifier.clickable { nav.openRikishiBasho(rikishiId, b.bashoId) }
                            )
                        }
                        if (b.opponentId > 0) {
                            Row(
                                modifier = Modifier
                                    .heightIn(min = 34.dp)
                                    .clip(SumoShapes.Sm)
                                    .clickable { onOpenOpponent(rikishiId, b.opponentId) }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    "対戦",
                                    style = SumoTightTextStyle,
                                    fontSize = (11.5f * kimDamp).sp,
                                    lineHeight = (13.5f * kimDamp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.Link,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                ChevronGlyph(isLeft = false, color = SumoColors.Link, size = 10.dp)
                            }
                        }
                    }
                }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
        ScrollToTopFab(pageListState)
        }
        }
        }
        }
        }
    }
}

@Immutable
private data class BashoBoutCardMetrics(
    val gap: Dp,
    val dayW: Dp,
    val daySp: Float,
    val markW: Dp,
    val avatarW: Dp,
    val avatarH: Dp,
    val rankSp4: Float,
    val rankSp5: Float,
    val rankSp6: Float,
    val rankSp7: Float,
    val nameSp4: Float,
    val nameSp5: Float,
    val nameSp6: Float,
    val oppW: Dp,
    val oppRecSp5: Float,
    val oppRecSp6: Float,
    val oppRecSp7: Float,
    val kimW: Dp,
    val kimSp4: Float,
    val kimSp5: Float,
    val kimSp6: Float,
    val kimSp7: Float,
    val h2hW: Dp,
    val h2hSp: Float,
    val h2hSpLong: Float,
    val textDamp: Float
)

private fun bashoLerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private fun computeBashoBoutCardMetrics(
    cardWidthDp: Dp,
    rawFontScale: Float
): BashoBoutCardMetrics {
    val maxScale = when {
        cardWidthDp < 350.dp -> 1.05f
        cardWidthDp < 380.dp -> 1.08f
        cardWidthDp < 420.dp -> 1.12f
        else -> 1.16f
    }
    val scale = rawFontScale.coerceIn(1f, maxScale)
    val damp = if (rawFontScale > maxScale) (maxScale / rawFontScale).coerceIn(0.45f, 1f) else 1f
    val effectiveW = cardWidthDp.value / scale
    val t = ((effectiveW - 336f) / (416f - 336f)).coerceIn(0f, 1f)
    val extraGap = ((effectiveW - 416f) / 160f).coerceIn(0f, 1f) * 3f
    val avatarWidthVal = bashoLerp(32f, 36f, t)
    return BashoBoutCardMetrics(
        gap = (bashoLerp(3.5f, 5.5f, t) + extraGap).dp,
        dayW = (bashoLerp(38f, 42f, t) * scale).dp,
        daySp = bashoLerp(9.5f, 10.5f, t),
        markW = bashoLerp(13.5f, 14.5f, t).dp,
        avatarW = avatarWidthVal.dp,
        avatarH = (avatarWidthVal * 1.25f).dp,
        rankSp4 = bashoLerp(9.0f, 9.8f, t),
        rankSp5 = bashoLerp(8.6f, 9.5f, t),
        rankSp6 = bashoLerp(8.2f, 9.2f, t),
        rankSp7 = bashoLerp(7.8f, 8.8f, t),
        nameSp4 = bashoLerp(13.0f, 14.5f, t),
        nameSp5 = bashoLerp(11.6f, 13.4f, t),
        nameSp6 = bashoLerp(10.5f, 12.0f, t),
        oppW = (bashoLerp(47f, 54f, t) * scale).dp,
        oppRecSp5 = bashoLerp(9.4f, 10.4f, t),
        oppRecSp6 = bashoLerp(8.2f, 9.2f, t),
        oppRecSp7 = bashoLerp(7.6f, 8.6f, t),
        kimW = (bashoLerp(55f, 64f, t) * scale).dp,
        kimSp4 = bashoLerp(9.6f, 10.6f, t),
        kimSp5 = bashoLerp(8.8f, 9.8f, t),
        kimSp6 = bashoLerp(7.6f, 8.6f, t),
        kimSp7 = bashoLerp(7.4f, 8.4f, t),
        h2hW = (bashoLerp(42f, 48f, t) * scale).dp,
        h2hSp = bashoLerp(10.8f, 12.0f, t),
        h2hSpLong = bashoLerp(9.6f, 10.8f, t),
        textDamp = damp
    )
}
