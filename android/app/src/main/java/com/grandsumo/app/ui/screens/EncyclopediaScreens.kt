package com.grandsumo.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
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
import com.grandsumo.app.data.AllTimeSanshoRow
import com.grandsumo.app.data.AllTimeYushoRow
import com.grandsumo.app.data.DivisionNames
import com.grandsumo.app.data.KimariteItem
import com.grandsumo.app.ui.theme.LocalImageReloadTick
import com.grandsumo.app.data.KimariteLeaderItem
import com.grandsumo.app.data.KimariteRareItem
import com.grandsumo.app.data.MakuuchiRunnerUp
import com.grandsumo.app.data.RekidaiItem
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.TorikumiBout
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.FullscreenLocalImageDialog
import com.grandsumo.app.ui.components.GroupedRowPosition
import com.grandsumo.app.ui.components.GroupedRowSurface
import com.grandsumo.app.ui.components.HeroMetricBlock
import com.grandsumo.app.ui.components.InfoKeyValueRow
import com.grandsumo.app.ui.components.LeaderboardRankBadge
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SegmentedTabGrid
import com.grandsumo.app.ui.components.SumoEmptyState
import com.grandsumo.app.ui.components.SumoLoadingState
import com.grandsumo.app.ui.components.SumoSearchField
import com.grandsumo.app.ui.components.SumoTabularTextStyle
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.TopBarActionButton
import com.grandsumo.app.ui.components.cleanRecordRaw
import com.grandsumo.app.ui.components.cleanShikonaDisplay
import com.grandsumo.app.ui.components.denseFontDamp
import com.grandsumo.app.ui.components.extractBirthplaceFilterKey
import com.grandsumo.app.ui.components.formatArrowChainNoSplit
import com.grandsumo.app.ui.components.sumoOpaqueCrossfade
import com.grandsumo.app.ui.components.formatBashoIdJp
import com.grandsumo.app.ui.components.formatBirthDateJp
import com.grandsumo.app.ui.components.formatBirthplace
import com.grandsumo.app.ui.components.formatHeyaName
import com.grandsumo.app.ui.components.formatJunYushoSubLabel
import com.grandsumo.app.ui.components.formatRecordLineNoSplit
import com.grandsumo.app.ui.components.formatSanshoSubLabel
import com.grandsumo.app.ui.components.groupedRowPosition
import com.grandsumo.app.ui.components.isKinboshiBout
import com.grandsumo.app.ui.components.normalizeCompactRankName
import com.grandsumo.app.ui.components.parseJapaneseBashoId
import com.grandsumo.app.ui.components.parseKanjiOrArabicInt
import com.grandsumo.app.ui.theme.AdaptiveGridRow
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.theme.ResultMarkGlyph
import com.grandsumo.app.ui.capture.LongCaptureController
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberLazyCaptureTarget
import com.grandsumo.app.ui.theme.SumoBorders
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.SumoRankTier
import com.grandsumo.app.ui.theme.SumoShapes
import com.grandsumo.app.ui.theme.resolveSumoRankTier
import com.grandsumo.app.ui.theme.styleForRankTier
import java.text.Collator
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val YUSHO_MAIN_TABS = listOf(0 to "歴代優勝", 1 to "歴代三賞")
private val YUSHO_BADGE_SHAPE = RoundedCornerShape(6.dp)
private val KIMARITE_SORT_MODES = listOf(
    0 to "図鑑順",
    1 to "頻度順",
    2 to "希少順",
    3 to "五十音順"
)
private val JP_COLLATOR: Collator by lazy {
    Collator.getInstance(Locale.JAPANESE).apply { strength = Collator.SECONDARY }
}

@Composable
fun KimariteListScreen(
    db: SumoDatabase,
    onBack: () -> Unit,
    onOpenKimariteDetail: (Int) -> Unit
) {
    val dataRevision = LocalDataRevision.current
    val initialAll = remember { db.peekAllKimarite() }
    var all by remember { mutableStateOf(initialAll) }
    var hasLoaded by remember { mutableStateOf(initialAll.isNotEmpty()) }
    var selectedCat by rememberSaveable { mutableIntStateOf(-1) }
    var sortMode by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(dataRevision) {
        all = db.getAllKimarite()
        hasLoaded = true
    }

    val categories = remember(all) { all.map { it.categoryCode to it.categoryJp }.distinct().sortedBy { it.first } }

    val layout = LocalSumoWindowLayout.current
    val hPad = layout.horizontalPadding
    val kimCols = layout.compactGridColumns
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(
            title = "決まり手図鑑",
            subtitle = if (all.isNotEmpty()) "公式全${all.size}種" else null,
            onBack = onBack
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(modifier = Modifier.widthIn(max = 1160.dp).fillMaxSize()) {
        val catOptions = remember(categories) {
            listOf(-1 to "すべて") + categories.map { (code, name) ->
                code to name.replace("（反則）", "")
            }
        }
        if (layout.contentWidthDp >= 780.dp || (layout.isShortHeight && layout.contentWidthDp >= 600.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = hPad, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SumoSearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "技名・かなで検索",
                    modifier = Modifier.weight(0.42f)
                )
                SegmentedTabGrid(
                    items = KIMARITE_SORT_MODES,
                    selected = sortMode,
                    columnsPerRow = 4,
                    useGoldActive = true,
                    modifier = Modifier.weight(0.58f),
                    onSelect = { sortMode = it }
                )
            }
            SegmentedTabGrid(
                items = catOptions,
                selected = selectedCat,
                columnsPerRow = catOptions.size.coerceAtMost(8),
                modifier = Modifier.padding(start = hPad, end = hPad, bottom = 5.dp),
                onSelect = { selectedCat = it }
            )
        } else {
            SumoSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "技名・かなで検索",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = hPad, vertical = 6.dp)
            )
            SegmentedTabGrid(
                items = catOptions,
                selected = selectedCat,
                columnsPerRow = 4,
                modifier = Modifier.padding(horizontal = hPad, vertical = 2.dp),
                onSelect = { selectedCat = it }
            )
            SegmentedTabGrid(
                items = KIMARITE_SORT_MODES,
                selected = sortMode,
                columnsPerRow = 4,
                useGoldActive = true,
                modifier = Modifier.padding(start = hPad, end = hPad, top = 2.dp, bottom = 4.dp),
                onSelect = { sortMode = it }
            )
        }

        AnimatedContent(
            targetState = selectedCat to sortMode,
            transitionSpec = { sumoOpaqueCrossfade(180) },
            modifier = Modifier.weight(1f),
            label = "kimariteCat"
        ) { (activeCat, activeSort) ->
            val snapFiltered = remember(all, activeCat, activeSort, query) {
                val q = query.trim()
                val base = all.filter { k ->
                    (activeCat == -1 || k.categoryCode == activeCat) &&
                        (q.isEmpty() || k.name.contains(q, ignoreCase = true) || k.kana.contains(q, ignoreCase = true) || (k.romaji?.contains(q, ignoreCase = true) == true))
                }
                when (activeSort) {
                    1 -> base.sortedWith(
                        compareBy<KimariteItem>(
                            { it.rankPosition == null },
                            { it.rankPosition ?: Int.MAX_VALUE },
                            { -(it.officialCount ?: -1) },
                            { it.sekitorikunIdx }
                        )
                    )
                    2 -> base.sortedWith(
                        compareBy<KimariteItem>(
                            { it.rankPosition == null },
                            { -(it.rankPosition ?: Int.MIN_VALUE) },
                            { it.officialCount ?: Int.MAX_VALUE },
                            { it.sekitorikunIdx }
                        )
                    )
                    3 -> base.sortedWith { a, b ->
                        val cmp = synchronized(JP_COLLATOR) {
                            JP_COLLATOR.compare(a.kana.ifBlank { a.name }, b.kana.ifBlank { b.name })
                        }
                        if (cmp != 0) cmp else a.sekitorikunIdx.compareTo(b.sekitorikunIdx)
                    }
                    else -> base
                }
            }
            val pageListState = rememberLazyListState()
            val kimCaptureTarget = rememberLazyCaptureTarget(
                listState = pageListState,
                title = "決まり手一覧",
                itemCount = snapFiltered.size,
                alwaysFull = true,
                headerItemCount = 0,
                itemsPerRow = kimCols
            )
            val kimRows = remember(snapFiltered, kimCols) { snapFiltered.chunked(kimCols) }
            Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
            LazyColumn(
                state = pageListState,
                modifier = Modifier.fillMaxSize().padding(top = 4.dp).captureViewport(kimCaptureTarget),
                verticalArrangement = Arrangement.spacedBy(if (kimCols == 1) 0.dp else 8.dp)
            ) {
                if (!hasLoaded && snapFiltered.isEmpty()) {
                    item {
                        SumoLoadingState(message = "決まり手を読み込み中…")
                    }
                } else if (hasLoaded && snapFiltered.isEmpty()) {
                    item {
                        SumoEmptyState(message = "該当する決まり手が見つかりません")
                    }
                }
                itemsIndexed(kimRows, key = { rowIdx, row -> "krow_${rowIdx}_${row.first().sekitorikunIdx}" }) { rowIdx, rowItems ->
                    val renderKimRow: @Composable (KimariteItem, GroupedRowPosition, Dp, Modifier) -> Unit =
                        { k, pos, outerPad, itemMod ->
                            val rateText = when {
                                (activeSort == 2 || (k.officialRatioPct ?: 1.0) <= 0.0) && k.officialCount != null && k.officialRatioPct != null ->
                                    "公式 ${String.format(Locale.US, "%,d", k.officialCount)}回（${k.officialRatioPct}%）"
                                k.officialRatioPct != null -> "出現率 ${k.officialRatioPct}%"
                                k.officialCount != null -> "公式 ${String.format(Locale.US, "%,d", k.officialCount)}回"
                                else -> null
                            }
                            val catLabel = if (activeCat == -1) k.categoryJp.replace("（反則）", "") else null
                            val metaLine = remember(catLabel, rateText) {
                                listOfNotNull(catLabel, rateText).joinToString(" · ")
                            }
                            GroupedRowSurface(
                                position = pos,
                                horizontalOuterPadding = outerPad,
                                dividerStartPadding = 74.dp,
                                dividerEndPadding = 12.dp,
                                modifier = itemMod,
                                onClick = { onOpenKimariteDetail(k.sekitorikunIdx) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 68.dp)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    LocalSumoImage(
                                        db = db,
                                        localPath = k.thumbLocalPath ?: k.illustActionLocalPath,
                                        contentDescription = k.name,
                                        modifier = Modifier
                                            .size(52.dp)
                                            .clip(SumoShapes.Sm)
                                            .border(SumoBorders.Hairline, SumoColors.TableBorder, SumoShapes.Sm),
                                        contentScale = ContentScale.Crop,
                                        placeholderText = k.name,
                                        maxDecodePx = 160,
                                        animateGif = false
                                    )
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.5.dp)) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(1.dp),
                                            itemVerticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(k.name, style = SumoTightTextStyle, fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.ExtraBold, color = SumoColors.Heading)
                                            Text(k.kana, style = SumoTightTextStyle, fontSize = 10.5.sp, lineHeight = 13.5.sp, color = SumoColors.MutedText)
                                        }
                                        if (metaLine.isNotBlank()) {
                                            Text(
                                                text = metaLine,
                                                style = SumoTabularTextStyle,
                                                fontSize = 11.sp,
                                                lineHeight = 14.5.sp,
                                                color = SumoColors.TextSecondary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    k.rankPosition?.let { posRank ->
                                        HeroMetricBlock(
                                            value = "$posRank",
                                            unit = "位",
                                            topLabel = "出現",
                                            valueColor = if (posRank <= 10) SumoColors.AwardGold else SumoColors.Indigo,
                                            valueFontSize = 15f
                                        )
                                    }
                                    ChevronGlyph(isLeft = false, color = SumoColors.MutedText.copy(alpha = 0.65f), size = 10.5.dp)
                                }
                            }
                        }
                    if (kimCols == 1) {
                        renderKimRow(rowItems[0], groupedRowPosition(rowIdx, kimRows.size), hPad, Modifier)
                    } else {
                        AdaptiveGridRow(
                            rowItems = rowItems,
                            columns = kimCols,
                            horizontalSpacing = 8.dp,
                            modifier = Modifier.padding(horizontal = hPad)
                        ) { k, itemMod ->
                            renderKimRow(k, GroupedRowPosition.Single, 0.dp, itemMod)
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

/** Dedicated full-page Kimarite Detail Screen (SumoDB KimariteDetailScreen parity + recent offline bouts!). */
@Composable
fun KimariteDetailScreen(
    db: SumoDatabase,
    sekitorikunIdx: Int,
    onBack: () -> Unit,
    onOpenRikishi: (Int) -> Unit,
    onOpenTorikumi: (String, Int, Int) -> Unit
) {
    val dataRevision = LocalDataRevision.current
    val initialKim = remember(sekitorikunIdx) {
        db.peekAllKimarite().firstOrNull { it.sekitorikunIdx == sekitorikunIdx }
    }
    var kim by remember(sekitorikunIdx) { mutableStateOf(initialKim) }
    var hasLoaded by remember(sekitorikunIdx) { mutableStateOf(initialKim != null) }
    var leaders by remember(sekitorikunIdx) { mutableStateOf<List<KimariteLeaderItem>>(emptyList()) }
    var rares by remember(sekitorikunIdx) { mutableStateOf<List<KimariteRareItem>>(emptyList()) }
    var recentBouts by remember(sekitorikunIdx) { mutableStateOf<List<TorikumiBout>>(emptyList()) }
    var fullscreenPhoto by remember { mutableStateOf<Pair<String, String>?>(null) }
    val listState = rememberLazyListState()
    val nav = LocalSumoNavigator.current

    LaunchedEffect(sekitorikunIdx, dataRevision) {
        val found = db.getAllKimarite().firstOrNull { it.sekitorikunIdx == sekitorikunIdx }
        kim = found
        hasLoaded = true
        if (found != null) {
            if (found.detailId != null) {
                val (l, r) = db.getKimariteExtras(found.detailId)
                leaders = l
                rares = r
            }
            recentBouts = db.getRecentBoutsByKimarite(found.name, 25)
        }
    }

    val k = kim
    val layout = LocalSumoWindowLayout.current
    val hPad = layout.horizontalPadding
    val detailCols = if (layout.contentWidthDp >= 720.dp) 2 else 1
    val detailFontScale = LocalDensity.current.fontScale
    val detailContainerW = layout.contentWidthDp.coerceAtMost(980.dp)
    val detailCardW = if (detailCols > 1) {
        (detailContainerW - hPad * 2 - 8.dp * (detailCols - 1)) / detailCols
    } else {
        detailContainerW - hPad * 2
    }
    val stackBoutHeader = detailFontScale >= 1.45f && detailCardW < 420.dp

    Column(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
        SumoTopBar(
            title = k?.name ?: "決まり手詳細",
            subtitle = k?.let { "${it.kana} ／ ${it.categoryJp}" },
            onBack = onBack,
            allowTwoLineTitle = true
        )
        if (k == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (hasLoaded) {
                    SumoEmptyState(message = "決まり手データが見つかりません")
                } else {
                    SumoLoadingState()
                }
            }
            return
        }

        val kimDetailCaptureTarget = rememberLazyCaptureTarget(
            listState = listState,
            title = "決まり手_${k.name}",
            itemCount = leaders.size + rares.size + recentBouts.size,
            alwaysFull = true,
            itemsPerRow = detailCols
        )
        val kimReloadTick = LocalImageReloadTick.current
        val hasKimPhoto = remember(k.photoLocalPath, kimReloadTick) {
            !k.photoLocalPath.isNullOrBlank() && (db.hasImageSync(k.photoLocalPath) || !db.isImageFileCached(k.photoLocalPath))
        }
        val hasKimIllust = remember(k.illustActionLocalPath, kimReloadTick) {
            !k.illustActionLocalPath.isNullOrBlank() && (db.hasImageSync(k.illustActionLocalPath) || !db.isImageFileCached(k.illustActionLocalPath))
        }
        val leaderRows = remember(leaders, detailCols) { leaders.chunked(detailCols) }
        val rareRows = remember(rares, detailCols) { rares.chunked(detailCols) }
        val boutRows = remember(recentBouts, detailCols) { recentBouts.chunked(detailCols) }

        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(modifier = Modifier.widthIn(max = 980.dp).fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().captureViewport(kimDetailCaptureTarget),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                // Visual showcase (photo + animated GIF, both fullscreen tappable when present on disk!)
                if (hasKimPhoto || hasKimIllust) {
                    item {
                        val bothMedia = hasKimPhoto && hasKimIllust
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = hPad, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = if (bothMedia) Modifier.fillMaxWidth() else Modifier.widthIn(max = 360.dp).fillMaxWidth()
                        ) {
                            if (hasKimPhoto) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(SumoShapes.Md)
                                        .background(SumoColors.CardBg)
                                        .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
                                        .clickable { fullscreenPhoto = k.photoLocalPath!! to "${k.name}（写真）" }
                                        .padding(8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    LocalSumoImage(
                                        db = db,
                                        localPath = k.photoLocalPath,
                                        contentDescription = k.name,
                                        modifier = Modifier.fillMaxWidth().height(150.dp).clip(SumoShapes.Sm),
                                        contentScale = ContentScale.Fit,
                                        maxDecodePx = 800
                                    )
                                    Text(
                                        "公式写真（拡大）",
                                        style = SumoTightTextStyle,
                                        fontSize = 10.5.sp,
                                        lineHeight = 13.5.sp,
                                        color = SumoColors.MutedText,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 5.dp)
                                    )
                                }
                            }
                            if (hasKimIllust) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(SumoShapes.Md)
                                        .background(SumoColors.CardBg)
                                        .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
                                        .clickable { fullscreenPhoto = k.illustActionLocalPath!! to "${k.name}（関取くん図解）" }
                                        .padding(8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    LocalSumoImage(
                                        db = db,
                                        localPath = k.illustActionLocalPath,
                                        contentDescription = "関取くん図解",
                                        modifier = Modifier.fillMaxWidth().height(150.dp).clip(SumoShapes.Sm),
                                        contentScale = ContentScale.Fit,
                                        maxDecodePx = 800
                                    )
                                    Text(
                                        "図解アニメ（拡大）",
                                        style = SumoTightTextStyle,
                                        fontSize = 10.5.sp,
                                        lineHeight = 13.5.sp,
                                        color = SumoColors.MutedText,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 5.dp)
                                    )
                                }
                            }
                        }
                        }
                    }
                }

                // Official ranking stats strip
                if (k.rankPosition != null || k.officialCount != null || k.officialRatioPct != null) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = hPad, vertical = 4.dp)
                                .clip(SumoShapes.Md)
                                .background(SumoColors.Indigo)
                                .padding(vertical = 11.dp, horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            KimariteStatBadge("出現順位", k.rankPosition?.let { "${it}位" } ?: "—", Modifier.weight(1f))
                            Box(Modifier.width(SumoBorders.Hairline).height(26.dp).background(Color.White.copy(alpha = 0.16f)))
                            KimariteStatBadge("公式回数", k.officialCount?.let { "${String.format(Locale.US, "%,d", it)}回" } ?: "—", Modifier.weight(1f))
                            Box(Modifier.width(SumoBorders.Hairline).height(26.dp).background(Color.White.copy(alpha = 0.16f)))
                            KimariteStatBadge("出現割合", k.officialRatioPct?.let { "${it}%" } ?: "—", Modifier.weight(1f))
                        }
                    }
                }

                if (!k.descriptionJp.isNullOrBlank()) {
                    item {
                        SectionBanner("解説", horizontalPadding = hPad)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = hPad)
                                .clip(SumoShapes.Md)
                                .background(SumoColors.CardBg)
                                .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
                                .padding(14.dp)
                        ) {
                            Text(k.descriptionJp, fontSize = 14.sp, lineHeight = 22.sp, color = SumoColors.Heading)
                        }
                    }
                }

                if (leaders.isNotEmpty()) {
                    item { SectionBanner("${k.name}の多い力士（公式集計）", "${leaders.size}名", horizontalPadding = hPad) }
                    itemsIndexed(leaderRows, key = { idx, row -> "ld_${row.first().sortOrder}_${row.first().shikona}_$idx" }) { rowIdx, rowItems ->
                        val renderLeader: @Composable (KimariteLeaderItem, GroupedRowPosition, Dp, Modifier) -> Unit =
                            { ld, pos, outerPad, itemMod ->
                                GroupedRowSurface(
                                    position = pos,
                                    horizontalOuterPadding = outerPad,
                                    dividerStartPadding = 92.dp,
                                    dividerEndPadding = 12.dp,
                                    modifier = itemMod,
                                    onClick = ld.rikishiId?.let { rid -> { onOpenRikishi(rid) } }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 64.dp)
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        LeaderboardRankBadge(rank = ld.sortOrder, width = 30.dp)
                                        LocalSumoImage(
                                            db = db,
                                            localPath = ld.thumbLocalPath,
                                            contentDescription = ld.shikona,
                                            modifier = Modifier
                                                .width(40.dp)
                                                .height(50.dp)
                                                .clip(SumoShapes.Sm)
                                                .border(SumoBorders.Hairline, SumoColors.TableBorder, SumoShapes.Sm),
                                            contentScale = ContentScale.Crop,
                                            alignment = Alignment.TopCenter,
                                            placeholderText = ld.shikona
                                        )
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                                itemVerticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    ld.shikona,
                                                    style = SumoTightTextStyle,
                                                    fontSize = 14.5.sp,
                                                    lineHeight = 17.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (ld.rikishiId != null) SumoColors.Link else SumoColors.Heading,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (!ld.rankLabel.isNullOrBlank()) {
                                                    Text(
                                                        ld.rankLabel,
                                                        style = SumoTightTextStyle,
                                                        fontSize = 10.5.sp,
                                                        lineHeight = 13.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        color = SumoColors.MutedText,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            EncyclopediaClickableMeta(
                                                heyaName = ld.heyaName,
                                                shusshin = ld.shusshin,
                                                extra = ld.intaiNote,
                                                withHeyaSuffix = false
                                            )
                                        }
                                        HeroMetricBlock(
                                            value = "${ld.winCount}",
                                            unit = "回",
                                            valueColor = if (ld.sortOrder in 1..3) SumoColors.AwardGold else SumoColors.Indigo,
                                            valueFontSize = 16.5f
                                        )
                                        if (ld.rikishiId != null) {
                                            ChevronGlyph(isLeft = false, color = SumoColors.MutedText.copy(alpha = 0.65f), size = 10.5.dp)
                                        }
                                    }
                                }
                            }
                        if (detailCols == 1) {
                            renderLeader(rowItems[0], groupedRowPosition(rowIdx, leaderRows.size), hPad, Modifier)
                        } else {
                            AdaptiveGridRow(
                                rowItems = rowItems,
                                columns = detailCols,
                                horizontalSpacing = 8.dp,
                                modifier = Modifier.padding(horizontal = hPad, vertical = 3.dp)
                            ) { ld, itemMod ->
                                renderLeader(ld, GroupedRowPosition.Single, 0.dp, itemMod)
                            }
                        }
                    }
                }

                if (rares.isNotEmpty()) {
                    item { SectionBanner("${k.name}で勝った力士（珍手記録）", "${rares.size}件", horizontalPadding = hPad) }
                    itemsIndexed(rareRows, key = { idx, row -> "rw_${row.first().boutDateRaw}_${row.first().shikonaAtBout}_$idx" }) { rowIdx, rowItems ->
                        val renderRare: @Composable (KimariteRareItem, GroupedRowPosition, Dp, Modifier) -> Unit =
                            { rw, pos, outerPad, itemMod ->
                                val inferredDiv = remember(rw.rankAtBout) {
                                    when (resolveSumoRankTier(null, rw.rankAtBout ?: "")) {
                                        SumoRankTier.JURYO -> 2
                                        SumoRankTier.MAKUSHITA -> 3
                                        SumoRankTier.SANDANME -> 4
                                        SumoRankTier.JONIDAN -> 5
                                        SumoRankTier.JONOKUCHI -> 6
                                        else -> 1
                                    }
                                }
                                GroupedRowSurface(
                                    position = pos,
                                    horizontalOuterPadding = outerPad,
                                    modifier = itemMod
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 44.dp)
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            rw.boutDateRaw,
                                            style = SumoTabularTextStyle,
                                            fontSize = 11.5.sp,
                                            lineHeight = 15.sp,
                                            color = if (rw.bashoId != null && rw.day != null) SumoColors.Link else SumoColors.MutedText,
                                            modifier = Modifier
                                                .widthIn(min = 118.dp, max = 170.dp)
                                                .let { m ->
                                                    if (rw.bashoId != null && rw.day != null) m.clickable { onOpenTorikumi(rw.bashoId, rw.day, inferredDiv) } else m
                                                }
                                        )
                                        Text(
                                            "${rw.rankAtBout ?: ""} ${rw.shikonaAtBout}".trim(),
                                            style = SumoTightTextStyle,
                                            fontSize = 13.sp,
                                            lineHeight = 16.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (rw.rikishiId != null) SumoColors.Link else SumoColors.Heading,
                                            modifier = Modifier
                                                .weight(1f)
                                                .let { m -> if (rw.rikishiId != null) m.clickable { onOpenRikishi(rw.rikishiId) } else m }
                                        )
                                    }
                                }
                            }
                        if (detailCols == 1) {
                            renderRare(rowItems[0], groupedRowPosition(rowIdx, rareRows.size), hPad, Modifier)
                        } else {
                            AdaptiveGridRow(
                                rowItems = rowItems,
                                columns = detailCols,
                                horizontalSpacing = 8.dp,
                                modifier = Modifier.padding(horizontal = hPad, vertical = 3.dp)
                            ) { rw, itemMod ->
                                renderRare(rw, GroupedRowPosition.Single, 0.dp, itemMod)
                            }
                        }
                    }
                }

                if (recentBouts.isNotEmpty()) {
                    item { SectionBanner("最近の幕内・十両取組例", "${recentBouts.size}番", horizontalPadding = hPad) }
                    itemsIndexed(boutRows, key = { _, row -> row.first().id }) { rowIdx, rowItems ->
                        val renderRecentBout: @Composable (TorikumiBout, GroupedRowPosition, Dp, Modifier) -> Unit =
                            { b, pos, outerPad, itemMod ->
                                val isEastWin = b.winnerSide == "east"
                                val isWestWin = b.winnerSide == "west"
                                val winnerName = if (isWestWin) b.westShikona else b.eastShikona
                                val loserName = if (isWestWin) b.eastShikona else b.westShikona
                                val winnerId = if (isWestWin) b.westRikishiId else b.eastRikishiId
                                val loserId = if (isWestWin) b.eastRikishiId else b.westRikishiId
                                val winnerRank = if (isWestWin) b.westRank else b.eastRank
                                val loserRank = if (isWestWin) b.eastRank else b.westRank
                                val hasResult = isEastWin || isWestWin
                                val isKinboshi = hasResult && isKinboshiBout(b.divisionCode, b.isPlayoff, b.isFusensho, winnerRank, loserRank, b.kimariteName)
                                val winGlyph = when {
                                    !hasResult -> '-'
                                    isKinboshi -> '★'
                                    b.isFusensho -> '□'
                                    else -> '○'
                                }
                                val loseGlyph = when {
                                    !hasResult -> '-'
                                    b.isFusensho -> '■'
                                    else -> '●'
                                }
                                val h2hLink: @Composable () -> Unit = {
                                    if (winnerId > 0 && loserId > 0) {
                                        Row(
                                            modifier = Modifier
                                                .clip(SumoShapes.Xs)
                                                .clickable { nav.openOpponent(winnerId, loserId) }
                                                .padding(horizontal = 4.dp, vertical = 3.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                "対戦",
                                                style = SumoTightTextStyle,
                                                fontSize = 11.sp,
                                                lineHeight = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = SumoColors.Link,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                            ChevronGlyph(isLeft = false, color = SumoColors.Link, size = 9.dp)
                                        }
                                    }
                                }
                                GroupedRowSurface(
                                    position = pos,
                                    horizontalOuterPadding = outerPad,
                                    modifier = itemMod
                                ) {
                                    if (stackBoutHeader) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 9.dp),
                                            verticalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    "${formatBashoIdJp(b.bashoId)} · ${DivisionNames.nameOf(b.divisionCode)} ${if (b.isPlayoff) "決定戦" else "${b.day}日目"}",
                                                    style = SumoTabularTextStyle,
                                                    fontSize = 11.sp,
                                                    lineHeight = 14.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = SumoColors.Link,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .clickable {
                                                            onOpenTorikumi(b.bashoId, if (b.isPlayoff) 16 else b.day, b.divisionCode)
                                                        }
                                                )
                                                h2hLink()
                                            }
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                                itemVerticalAlignment = Alignment.CenterVertically
                                            ) {
                                                ResultMarkGlyph(winGlyph, size = if (winGlyph == '★') 12.5.dp else 11.dp)
                                                Text(
                                                    winnerName.substringBefore(" ").substringBefore("\u3000"),
                                                    style = SumoTightTextStyle,
                                                    fontSize = 13.5.sp,
                                                    lineHeight = 16.5.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = if (winnerId > 0) SumoColors.Link else SumoColors.Heading,
                                                    modifier = Modifier.clickable(enabled = winnerId > 0) { onOpenRikishi(winnerId) }
                                                )
                                                Text("対", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText)
                                                ResultMarkGlyph(loseGlyph, size = 11.dp)
                                                Text(
                                                    loserName.substringBefore(" ").substringBefore("\u3000"),
                                                    style = SumoTightTextStyle,
                                                    fontSize = 13.5.sp,
                                                    lineHeight = 16.5.sp,
                                                    color = if (loserId > 0) SumoColors.Link else SumoColors.Text,
                                                    modifier = Modifier.clickable(enabled = loserId > 0) { onOpenRikishi(loserId) }
                                                )
                                            }
                                        }
                                    } else {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 52.dp)
                                                .padding(horizontal = 12.dp, vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .widthIn(min = 84.dp)
                                                    .clickable {
                                                        onOpenTorikumi(b.bashoId, if (b.isPlayoff) 16 else b.day, b.divisionCode)
                                                    },
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Text(
                                                    formatBashoIdJp(b.bashoId),
                                                    style = SumoTabularTextStyle,
                                                    fontSize = 11.sp,
                                                    lineHeight = 13.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = SumoColors.Link,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                                Text(
                                                    "${DivisionNames.nameOf(b.divisionCode)} ${if (b.isPlayoff) "決定戦" else "${b.day}日目"}",
                                                    style = SumoTightTextStyle,
                                                    fontSize = 10.sp,
                                                    lineHeight = 12.5.sp,
                                                    color = SumoColors.MutedText,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            }
                                            FlowRow(
                                                modifier = Modifier.weight(1f),
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                                itemVerticalAlignment = Alignment.CenterVertically
                                            ) {
                                                ResultMarkGlyph(winGlyph, size = if (winGlyph == '★') 12.5.dp else 11.dp)
                                                Text(
                                                    winnerName.substringBefore(" ").substringBefore("\u3000"),
                                                    style = SumoTightTextStyle,
                                                    fontSize = 13.5.sp,
                                                    lineHeight = 16.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = if (winnerId > 0) SumoColors.Link else SumoColors.Heading,
                                                    modifier = Modifier.clickable(enabled = winnerId > 0) { onOpenRikishi(winnerId) }
                                                )
                                                Text("対", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText)
                                                ResultMarkGlyph(loseGlyph, size = 11.dp)
                                                Text(
                                                    loserName.substringBefore(" ").substringBefore("\u3000"),
                                                    style = SumoTightTextStyle,
                                                    fontSize = 13.5.sp,
                                                    lineHeight = 16.sp,
                                                    color = if (loserId > 0) SumoColors.Link else SumoColors.Text,
                                                    modifier = Modifier.clickable(enabled = loserId > 0) { onOpenRikishi(loserId) }
                                                )
                                            }
                                            h2hLink()
                                        }
                                    }
                                }
                            }
                        if (detailCols == 1) {
                            renderRecentBout(rowItems[0], groupedRowPosition(rowIdx, boutRows.size), hPad, Modifier)
                        } else {
                            AdaptiveGridRow(
                                rowItems = rowItems,
                                columns = detailCols,
                                horizontalSpacing = 8.dp,
                                modifier = Modifier.padding(horizontal = hPad, vertical = 3.dp)
                            ) { b, itemMod ->
                                renderRecentBout(b, GroupedRowPosition.Single, 0.dp, itemMod)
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

    fullscreenPhoto?.let { (path, title) ->
        FullscreenLocalImageDialog(db = db, localPath = path, title = title) {
            fullscreenPhoto = null
        }
    }
}

@Composable
private fun KimariteStatBadge(label: String, value: String, modifier: Modifier = Modifier) {
    val fontScale = LocalDensity.current.fontScale
    val damp = denseFontDamp(fontScale, targetMaxScale = 1.15f, minFloor = 0.56f)
    val valSp = (16f * damp).sp
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            label,
            style = SumoTightTextStyle,
            fontSize = (10f * damp).sp,
            lineHeight = (12.5f * damp).sp,
            color = Color.White.copy(alpha = 0.74f),
            maxLines = 1,
            softWrap = false
        )
        Text(
            value,
            style = SumoTabularTextStyle,
            fontSize = valSp,
            lineHeight = (valSp.value + 2f).sp,
            fontWeight = FontWeight.Bold,
            color = SumoColors.Gold,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
fun RekidaiScreen(
    db: SumoDatabase,
    onBack: () -> Unit,
    onOpenRikishi: (Int) -> Unit
) {
    val dataRevision = LocalDataRevision.current
    var roleType by rememberSaveable { mutableStateOf("yokozuna") }
    val initialOfficial = remember { db.peekRekidaiList(roleType) }
    var officialByRole by remember {
        mutableStateOf<Map<String, List<RekidaiItem>>>(if (initialOfficial != null) mapOf(roleType to initialOfficial) else emptyMap())
    }
    var activeOfficialRole by remember { mutableStateOf(if (initialOfficial != null) roleType else null) }
    var yokozunaCount by remember {
        mutableIntStateOf(db.peekRekidaiList("yokozuna")?.size ?: 0)
    }
    var ozekiCount by remember {
        mutableIntStateOf(db.peekRekidaiList("ozeki")?.size ?: 0)
    }
    var selected by remember { mutableStateOf<RekidaiItem?>(null) }
    var fullscreenPhoto by remember { mutableStateOf<Pair<String, String>?>(null) }
    val nav = LocalSumoNavigator.current

    LaunchedEffect(roleType, dataRevision) {
        val loaded = db.peekRekidaiList(roleType) ?: db.getRekidaiList(roleType)
        officialByRole = officialByRole + (roleType to loaded)
        activeOfficialRole = roleType
        if (roleType == "yokozuna") yokozunaCount = loaded.size
        else if (roleType == "ozeki") ozekiCount = loaded.size
    }
    // Quietly pre-warm 歴代大関 in background so switching tabs is instant
    LaunchedEffect(dataRevision) {
        val oz = db.peekRekidaiList("ozeki") ?: runCatching { db.getRekidaiList("ozeki") }.getOrNull()
        if (oz != null) ozekiCount = oz.size
    }

    val layout = LocalSumoWindowLayout.current
    val rekHPad = layout.horizontalPadding
    val rekCols = layout.listColumns
    val fontScale = LocalDensity.current.fontScale
    val rekDamp = denseFontDamp(fontScale, targetMaxScale = 1.18f, minFloor = 0.60f)
    val rekContainerW = layout.contentWidthDp.coerceAtMost(1140.dp)
    val rekCardW = if (rekCols > 1) {
        (rekContainerW - rekHPad * 2 - 8.dp * (rekCols - 1)) / rekCols
    } else {
        rekContainerW - rekHPad * 2
    }
    val compact = rekCardW < 355.dp
    val stackYushoBelow = rekCardW < 320.dp ||
        (fontScale >= 1.25f && rekCardW < 365.dp) ||
        (fontScale >= 1.55f && rekCardW < 440.dp)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(
            title = "横綱・大関図鑑",
            onBack = onBack,
            actions = {
                TopBarActionButton("全段位検索") {
                    nav.openSearchFiltered(null, null, null, null)
                }
            }
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(modifier = Modifier.widthIn(max = 1140.dp).fillMaxSize()) {
            val yokoLabel = if (yokozunaCount > 0) "歴代横綱（${yokozunaCount}代）" else "歴代横綱"
            val ozekiLabel = if (ozekiCount > 0) "歴代大関（${ozekiCount}名）" else "歴代大関（昭和以降）"
            SegmentedTabGrid(
                items = listOf("yokozuna" to yokoLabel, "ozeki" to ozekiLabel),
                selected = roleType,
                columnsPerRow = 2,
                useGoldActive = true,
                modifier = Modifier.padding(start = rekHPad, end = rekHPad, top = 7.dp, bottom = 6.dp),
                onSelect = { roleType = it }
            )
            val yokoStyle = remember { styleForRankTier(SumoRankTier.YOKOZUNA) }
            val ozekiStyle = remember { styleForRankTier(SumoRankTier.OZEKI) }
            AnimatedContent(
                targetState = activeOfficialRole,
                transitionSpec = { sumoOpaqueCrossfade(185) },
                modifier = Modifier.weight(1f),
                label = "rekidaiRole"
            ) { activeRole ->
            val snapItems = activeRole?.let { officialByRole[it] } ?: emptyList()
            val officialRows = remember(snapItems, rekCols) { snapItems.chunked(rekCols) }
            val pageListState = rememberLazyListState()
            val officialCaptureTarget = rememberLazyCaptureTarget(
                listState = pageListState,
                title = if (activeRole == "ozeki") "歴代大関" else "歴代横綱",
                itemCount = snapItems.size,
                alwaysFull = false,
                largeListThreshold = 20,
                maxSelectableCount = 150,
                countUnit = "名",
                countPresets = LongCaptureController.RANKING_COUNT_PRESETS,
                defaultCount = 30,
                headerItemCount = 0,
                itemsPerRow = rekCols
            )
            Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
                LazyColumn(
                    state = pageListState,
                    modifier = Modifier.fillMaxSize().captureViewport(officialCaptureTarget),
                    verticalArrangement = Arrangement.spacedBy(if (rekCols == 1) 0.dp else 8.dp)
                ) {
                    if (activeRole == null) {
                        item {
                            SumoLoadingState(message = "横綱・大関図鑑を読み込み中…")
                        }
                    } else if (snapItems.isEmpty()) {
                        item {
                            SumoEmptyState(message = "データが見つかりません")
                        }
                    }
                    itemsIndexed(
                        items = officialRows,
                        key = { _, row -> row.first().profileId },
                        contentType = { _, _ -> "official_row_$rekCols" }
                    ) { rowIdx, rowItems ->
                        val renderRekidai: @Composable (RekidaiItem, GroupedRowPosition, Dp, Modifier) -> Unit =
                            { item, pos, outerPad, itemMod ->
                                val style = if (item.roleType == "yokozuna") yokoStyle else ozekiStyle
                                val compactTenure = remember(item.tenureRaw) { formatCompactTenureJp(item.tenureRaw) }
                                val yusho = item.yushoMakuuchi ?: 0

                                GroupedRowSurface(
                                    position = pos,
                                    horizontalOuterPadding = outerPad,
                                    dividerStartPadding = 68.dp,
                                    dividerEndPadding = 12.dp,
                                    accentBarColor = style.portraitBorderColor,
                                    modifier = itemMod,
                                    onClick = { selected = item }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 76.dp)
                                            .padding(start = 12.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        LocalSumoImage(
                                            db = db,
                                            localPath = item.thumbLocalPath ?: item.photoLocalPath,
                                            contentDescription = item.shikona,
                                            modifier = Modifier
                                                .width(44.dp)
                                                .height(55.dp)
                                                .clip(SumoShapes.Sm)
                                                .border(SumoBorders.Thin, style.portraitBorderColor, SumoShapes.Sm),
                                            contentScale = ContentScale.Crop,
                                            alignment = Alignment.TopCenter,
                                            placeholderText = item.shikona
                                        )
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(3.5.dp)
                                        ) {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                if (!item.generationLabel.isNullOrBlank()) {
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(SumoShapes.Xs)
                                                            .background(style.spineBgTop)
                                                            .padding(horizontal = 5.dp, vertical = 2.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Text(
                                                            text = item.generationLabel,
                                                            style = SumoTabularTextStyle,
                                                            fontSize = (9.5f * rekDamp).sp,
                                                            lineHeight = (11.5f * rekDamp).sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = style.spineTextColor,
                                                            maxLines = 1,
                                                            softWrap = false
                                                        )
                                                    }
                                                }
                                                Text(
                                                    text = item.shikona,
                                                    style = SumoTightTextStyle,
                                                    fontSize = if (compact) 14.5.sp else 15.sp,
                                                    lineHeight = 18.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = SumoColors.Heading,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                            }
                                            EncyclopediaClickableMeta(
                                                heyaName = item.heyaName,
                                                shusshin = item.shusshin,
                                                extra = null,
                                                withHeyaSuffix = false
                                            )
                                            if (!compactTenure.isNullOrBlank()) {
                                                Text(
                                                    text = "在位：$compactTenure",
                                                    style = SumoTabularTextStyle,
                                                    fontSize = 11.sp,
                                                    color = SumoColors.MutedText,
                                                    lineHeight = 14.5.sp,
                                                    maxLines = 3,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (stackYushoBelow && yusho > 0) {
                                                Text(
                                                    text = "幕内優勝 ${yusho}回",
                                                    style = SumoTabularTextStyle,
                                                    fontSize = (11.5f * rekDamp).sp,
                                                    lineHeight = (14f * rekDamp).sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = SumoColors.AwardGold,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            }
                                        }
                                        if (!stackYushoBelow && yusho > 0) {
                                            HeroMetricBlock(
                                                value = "$yusho",
                                                unit = "回",
                                                topLabel = "優勝",
                                                valueColor = SumoColors.AwardGold,
                                                valueFontSize = 16.5f
                                            )
                                        }
                                    }
                                }
                            }
                        if (rekCols == 1) {
                            renderRekidai(rowItems[0], groupedRowPosition(rowIdx, officialRows.size), rekHPad, Modifier)
                        } else {
                            AdaptiveGridRow(
                                rowItems = rowItems,
                                columns = rekCols,
                                horizontalSpacing = 8.dp,
                                modifier = Modifier.padding(horizontal = rekHPad)
                            ) { item, itemMod ->
                                renderRekidai(item, GroupedRowPosition.Single, 0.dp, itemMod)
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

    val sel = selected
    if (sel != null) {
        AlertDialog(
            onDismissRequest = { selected = null },
            containerColor = SumoColors.Page,
            shape = SumoShapes.Lg,
            title = {
                Text(
                    "${sel.generationLabel ?: ""} ${sel.shikona}".trim(),
                    style = SumoTightTextStyle,
                    fontSize = 16.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = SumoColors.Heading
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    val dlgReloadTick = LocalImageReloadTick.current
                    val hasDialogPhoto = remember(sel.photoLocalPath, dlgReloadTick) {
                        !sel.photoLocalPath.isNullOrBlank() && (db.hasImageSync(sel.photoLocalPath) || !db.isImageFileCached(sel.photoLocalPath))
                    }
                    if (hasDialogPhoto) {
                        LocalSumoImage(
                            db = db,
                            localPath = sel.photoLocalPath,
                            contentDescription = sel.shikona,
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .width(120.dp)
                                .height(150.dp)
                                .clip(SumoShapes.Sm)
                                .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Sm)
                                .clickable { fullscreenPhoto = sel.photoLocalPath!! to sel.shikona },
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                            maxDecodePx = 640
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    val formattedTenureLines = remember(sel.tenureRaw) {
                        sel.tenureRaw?.trim()?.ifBlank { null }
                            ?.split(TENURE_SPACE_REGEX)
                            ?.filter { it.isNotBlank() }
                            ?.joinToString("\n")
                    }
                    val selBp = formatBirthplace(sel.shusshin)
                    val selBpKey = extractBirthplaceFilterKey(selBp)
                    val hw = listOfNotNull(
                        sel.heightCm?.takeIf { it > 0 }?.let { String.format(Locale.US, "%.1fcm", it) },
                        sel.weightKg?.takeIf { it > 0 }?.let { String.format(Locale.US, "%.1fkg", it) }
                    ).joinToString(" ／ ").ifBlank { null }
                    var bashoReady by remember(sel.profileId) { mutableStateOf(db.peekAllBashos().isNotEmpty()) }
                    LaunchedEffect(sel.profileId) {
                        if (!bashoReady) {
                            db.getAllBashos()
                            bashoReady = true
                        }
                    }
                    val debutBid = remember(sel.debutRaw, bashoReady) {
                        parseJapaneseBashoId(sel.debutRaw)?.takeIf { db.peekHasBasho(it) != false }
                    }
                    val intaiBid = remember(sel.intaiRaw, bashoReady) {
                        parseJapaneseBashoId(sel.intaiRaw)?.takeIf { db.peekHasBasho(it) != false }
                    }
                    data class RekidaiDlgField(
                        val key: String,
                        val value: String,
                        val onClick: (() -> Unit)? = null,
                        val collapsibleMaxLines: Int? = null
                    )
                    val dlgFields = buildList {
                        sel.shikonaKana?.takeIf { it.isNotBlank() }?.let { add(RekidaiDlgField("かな", it)) }
                        formatArrowChainNoSplit(sel.realName)?.takeIf { it.isNotBlank() }?.let { add(RekidaiDlgField("本名", it, collapsibleMaxLines = 2)) }
                        formatArrowChainNoSplit(formatHeyaName(sel.heyaName))?.takeIf { it.isNotBlank() }?.let { hVal ->
                            add(
                                RekidaiDlgField(
                                    key = "部屋",
                                    value = hVal,
                                    onClick = sel.heyaName?.ifBlank { null }?.let { h ->
                                        {
                                            selected = null
                                            nav.openHeyaByName(h)
                                        }
                                    },
                                    collapsibleMaxLines = 2
                                )
                            )
                        }
                        formattedTenureLines?.takeIf { it.isNotBlank() }?.let { add(RekidaiDlgField("在位", it, collapsibleMaxLines = 3)) }
                        formatArrowChainNoSplit(selBp)?.takeIf { it.isNotBlank() }?.let { bpVal ->
                            add(
                                RekidaiDlgField(
                                    key = "出身地",
                                    value = bpVal,
                                    onClick = selBpKey?.let { key ->
                                        {
                                            selected = null
                                            nav.openSearchFiltered(null, key, null, null)
                                        }
                                    },
                                    collapsibleMaxLines = 2
                                )
                            )
                        }
                        formatBirthDateJp(sel.birthDateRaw, null)?.takeIf { it.isNotBlank() }?.let { add(RekidaiDlgField("生年月日", it)) }
                        hw?.let { add(RekidaiDlgField("身長・体重", it)) }
                        sel.tokuiwaza?.takeIf { it.isNotBlank() }?.let { add(RekidaiDlgField("得意技", it)) }
                        sel.yushoMakuuchi?.takeIf { it > 0 }?.let { add(RekidaiDlgField("幕内優勝", "${it}回")) }
                        formatRecordLineNoSplit(sel.careerRecordRaw)?.takeIf { it.isNotBlank() }?.let { add(RekidaiDlgField("生涯戦歴", it)) }
                        formatRecordLineNoSplit(sel.makuuchiRecordRaw)?.takeIf { it.isNotBlank() }?.let { add(RekidaiDlgField("幕内戦歴", it, collapsibleMaxLines = 3)) }
                        sel.debutRaw?.takeIf { it.isNotBlank() }?.let { dVal ->
                            add(
                                RekidaiDlgField(
                                    key = "初土俵",
                                    value = dVal,
                                    onClick = debutBid?.let { bid ->
                                        {
                                            selected = null
                                            nav.openBanzuke(bid)
                                        }
                                    }
                                )
                            )
                        }
                        sel.intaiRaw?.takeIf { it.isNotBlank() }?.let { iVal ->
                            add(
                                RekidaiDlgField(
                                    key = "引退",
                                    value = iVal,
                                    onClick = intaiBid?.let { bid ->
                                        {
                                            selected = null
                                            nav.openBanzuke(bid)
                                        }
                                    }
                                )
                            )
                        }
                    }
                    dlgFields.forEachIndexed { idx, f ->
                        InfoKeyValueRow(
                            key = f.key,
                            value = f.value,
                            onClick = f.onClick,
                            outerHorizontalPadding = 0.dp,
                            keyWidth = 74.dp,
                            collapsibleMaxLines = f.collapsibleMaxLines,
                            position = groupedRowPosition(idx, dlgFields.size)
                        )
                    }
                }
            },
            dismissButton = if (sel.linkedRikishiId != null) {
                {
                    TextButton(onClick = {
                        val rid = sel.linkedRikishiId
                        selected = null
                        onOpenRikishi(rid)
                    }) { Text("力士情報へ", fontWeight = FontWeight.Bold, color = SumoColors.Link) }
                }
            } else null,
            confirmButton = {
                TextButton(onClick = { selected = null }) { Text("閉じる", fontWeight = FontWeight.Bold, color = SumoColors.Indigo) }
            }
        )
    }

    fullscreenPhoto?.let { (path, title) ->
        FullscreenLocalImageDialog(db = db, localPath = path, title = title) {
            fullscreenPhoto = null
        }
    }
}

@Immutable
private data class YushoSanshoViewSnapshot(
    val key: String,
    val tab: Int,
    val divCode: Int,
    val groupedYusho: List<Map.Entry<String, List<AllTimeYushoRow>>> = emptyList(),
    val singleYusho: List<AllTimeYushoRow> = emptyList(),
    val groupedSansho: List<Map.Entry<String, List<AllTimeSanshoRow>>> = emptyList(),
    val makuuchiRunnerUps: Map<String, List<MakuuchiRunnerUp>> = emptyMap()
)

@Composable
fun YushoSanshoScreen(
    db: SumoDatabase,
    initialTab: Int = 0,
    onBack: (() -> Unit)?,
    onOpenRikishi: (Int) -> Unit,
    onOpenRikishiBasho: (Int, String) -> Unit,
    onOpenBanzuke: (String) -> Unit
) {
    val dataRevision = LocalDataRevision.current
    var tab by rememberSaveable(initialTab) { mutableIntStateOf(initialTab) } // 0=優勝, 1=三賞
    var divCode by rememberSaveable(initialTab) { mutableIntStateOf(0) } // 0=全段一覧, 1..6=単段
    var sanshoFilter by rememberSaveable(initialTab) { mutableStateOf("すべて") }
    var searchQuery by rememberSaveable(initialTab) { mutableStateOf("") }
    var debouncedQuery by remember { mutableStateOf(searchQuery) }

    val initialSnapshot = remember {
        if (searchQuery.isNotBlank()) {
            null
        } else when {
            tab == 0 && divCode == 0 -> db.peekAllTimeYushoAllDivisionsGrouped()?.let { grouped ->
                YushoSanshoViewSnapshot(
                    key = "0_0",
                    tab = 0,
                    divCode = 0,
                    groupedYusho = grouped
                )
            }
            tab == 0 && divCode > 0 -> db.peekAllTimeYusho(divCode)?.let { list ->
                val ru = if (divCode == 1) db.peekMakuuchiRunnerUpsByBasho() ?: return@let null else emptyMap()
                YushoSanshoViewSnapshot(
                    key = "0_$divCode",
                    tab = 0,
                    divCode = divCode,
                    singleYusho = list,
                    makuuchiRunnerUps = ru
                )
            }
            sanshoFilter == "すべて" -> db.peekAllTimeSanshoGrouped()?.let { grouped ->
                YushoSanshoViewSnapshot(
                    key = "1_すべて",
                    tab = 1,
                    divCode = 0,
                    groupedSansho = grouped
                )
            }
            else -> null
        }
    }
    var snapshotsByKey by remember {
        mutableStateOf<Map<String, YushoSanshoViewSnapshot>>(if (initialSnapshot != null) mapOf(initialSnapshot.key to initialSnapshot) else emptyMap())
    }
    var activePageKey by remember { mutableStateOf(initialSnapshot?.key) }
    var lastLoadedSig by remember {
        mutableStateOf(
            if (initialSnapshot != null) "$tab|$divCode|$sanshoFilter||$dataRevision" else ""
        )
    }

    LaunchedEffect(searchQuery) {
        if (searchQuery.isEmpty()) debouncedQuery = ""
        else {
            delay(120)
            debouncedQuery = searchQuery
        }
    }

    // Load + filter off-main and update snapshotsByKey in-place; skip redundant Frame-1 work when pre-grouped initialSnapshot already matches!
    LaunchedEffect(tab, divCode, sanshoFilter, debouncedQuery, dataRevision) {
        val q = debouncedQuery.trim()
        val sig = "$tab|$divCode|$sanshoFilter|$q|$dataRevision"
        if (sig == lastLoadedSig && activePageKey != null && snapshotsByKey[activePageKey] != null) {
            return@LaunchedEffect
        }
        val nextSnap = if (tab == 0 && divCode == 0) {
            val grouped = if (q.isEmpty()) {
                db.peekAllTimeYushoAllDivisionsGrouped() ?: db.getAllTimeYushoAllDivisionsGrouped()
            } else {
                val raw = db.peekAllTimeYushoAllDivisions() ?: db.getAllTimeYushoAllDivisions()
                withContext(Dispatchers.Default) {
                    raw.filter {
                        it.shikona.contains(q, ignoreCase = true) || it.bashoLabel.contains(q, ignoreCase = true) || it.bashoId.contains(q)
                    }.groupBy { it.bashoId }.entries.toList()
                }
            }
            YushoSanshoViewSnapshot(
                key = "0_0",
                tab = 0,
                divCode = 0,
                groupedYusho = grouped
            )
        } else if (tab == 0) {
            val raw = db.peekAllTimeYusho(divCode) ?: db.getAllTimeYusho(divCode)
            val ruMap = if (divCode == 1) {
                db.peekMakuuchiRunnerUpsByBasho() ?: db.getMakuuchiRunnerUpsByBasho()
            } else emptyMap()
            val filtered = if (q.isEmpty()) {
                raw
            } else {
                withContext(Dispatchers.Default) {
                    raw.filter {
                        it.shikona.contains(q, ignoreCase = true) ||
                            it.bashoLabel.contains(q, ignoreCase = true) ||
                            it.bashoId.contains(q) ||
                            (divCode == 1 && ruMap[it.bashoId]?.any { ru -> ru.shikona.contains(q, ignoreCase = true) } == true)
                    }
                }
            }
            YushoSanshoViewSnapshot(
                key = "0_$divCode",
                tab = 0,
                divCode = divCode,
                singleYusho = filtered,
                makuuchiRunnerUps = ruMap
            )
        } else {
            val grouped = if (q.isEmpty() && sanshoFilter == "すべて") {
                db.peekAllTimeSanshoGrouped() ?: db.getAllTimeSanshoGrouped()
            } else {
                val raw = db.peekAllTimeSansho() ?: db.getAllTimeSansho()
                withContext(Dispatchers.Default) {
                    raw.filter { s ->
                        (sanshoFilter == "すべて" || s.awardName.contains(sanshoFilter)) &&
                            (q.isEmpty() || s.shikona.contains(q, ignoreCase = true) || s.bashoLabel.contains(q, ignoreCase = true) || s.bashoId.contains(q))
                    }.groupBy { it.bashoId }.entries.toList()
                }
            }
            YushoSanshoViewSnapshot(
                key = "1_$sanshoFilter",
                tab = 1,
                divCode = 0,
                groupedSansho = grouped
            )
        }
        val keepPrev = activePageKey?.takeIf { it != nextSnap.key }
        snapshotsByKey = buildMap(2) {
            if (keepPrev != null) snapshotsByKey[keepPrev]?.let { put(keepPrev, it) }
            put(nextSnap.key, nextSnap)
        }
        activePageKey = nextSnap.key
        lastLoadedSig = sig
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(title = "歴代優勝・三賞一覧", onBack = onBack)

        val yushoLayout = LocalSumoWindowLayout.current
        val yushoHPad = yushoLayout.horizontalPadding
        // Single-div Yusho cards need >= 340dp per card to avoid squeezing shikona/record -> split 2-col at >= 720dp
        val yushoCols = if (yushoLayout.contentWidthDp >= 720.dp) 2 else 1
        // 6-column dense cards (全段優勝 & 歴代三賞) need >= 364dp per card so wait until 760dp before 2-column split
        val denseCols = if (yushoLayout.contentWidthDp >= 760.dp) 2 else 1
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(modifier = Modifier.widthIn(max = if (yushoCols > 1) 1140.dp else 980.dp).fillMaxSize()) {
        if (yushoLayout.contentWidthDp >= 780.dp || (yushoLayout.isShortHeight && yushoLayout.contentWidthDp >= 600.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = yushoHPad, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SumoSearchField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = "力士名・場所名で絞り込み",
                    modifier = Modifier.weight(0.55f)
                )
                SegmentedTabGrid(
                    items = YUSHO_MAIN_TABS,
                    selected = tab,
                    columnsPerRow = 2,
                    modifier = Modifier.weight(0.45f),
                    onSelect = { tab = it }
                )
            }
        } else {
            SumoSearchField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = "力士名・場所名で絞り込み",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = yushoHPad, vertical = 6.dp)
            )
            SegmentedTabGrid(
                items = YUSHO_MAIN_TABS,
                selected = tab,
                columnsPerRow = 2,
                modifier = Modifier.padding(start = yushoHPad, end = yushoHPad, bottom = 4.dp),
                onSelect = { tab = it }
            )
        }
        if (tab == 0) {
            val compactDivTabs = yushoLayout.contentWidthDp < 440.dp
            val yushoDivTabs = remember(compactDivTabs) {
                if (compactDivTabs) {
                    listOf(0 to "全段", 1 to "幕内", 2 to "十両", 3 to "幕下", 4 to "三段", 5 to "序二", 6 to "序口")
                } else {
                    listOf(0 to "全段") + DivisionNames.TORIKUMI_DIVS
                }
            }
            SegmentedTabGrid(
                items = yushoDivTabs,
                selected = divCode,
                columnsPerRow = 7,
                useGoldActive = true,
                modifier = Modifier.padding(start = yushoHPad, end = yushoHPad, bottom = 4.dp),
                onSelect = { divCode = it }
            )
        } else {
            val sanshoTabs = remember {
                listOf("すべて" to "すべて", "殊勲" to "殊勲賞", "敢闘" to "敢闘賞", "技能" to "技能賞")
            }
            SegmentedTabGrid(
                items = sanshoTabs,
                selected = sanshoFilter,
                columnsPerRow = 4,
                useGoldActive = true,
                modifier = Modifier.padding(start = yushoHPad, end = yushoHPad, bottom = 4.dp),
                onSelect = { sanshoFilter = it }
            )
        }

        AnimatedContent(
            targetState = activePageKey,
            transitionSpec = { sumoOpaqueCrossfade(185) },
            modifier = Modifier.weight(1f),
            label = "yushoSanshoContent"
        ) { pageKey ->
            val snap = pageKey?.let { snapshotsByKey[it] }
            if (snap == null) {
                Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page), contentAlignment = Alignment.Center) {
                    SumoLoadingState(message = "優勝・三賞データを読み込み中…")
                }
            } else {
            val activeTab = snap.tab
            val activeDiv = snap.divCode
            val snapGroupedYusho = snap.groupedYusho
            val snapSingleYusho = snap.singleYusho
            val snapGroupedSansho = snap.groupedSansho
            val pageListState = rememberLazyListState()
            val yushoCount = when {
                activeTab == 0 && activeDiv == 0 -> snapGroupedYusho.size
                activeTab == 0 -> snapSingleYusho.size
                else -> snapGroupedSansho.size
            }
            val isSingleDivYusho = activeTab == 0 && activeDiv > 0
            val activeCols = if (isSingleDivYusho) yushoCols else denseCols
            val yushoCaptureTarget = rememberLazyCaptureTarget(
                listState = pageListState,
                title = if (activeTab == 0) {
                    if (activeDiv == 0) "歴代優勝_全段" else "歴代優勝_${DivisionNames.nameOf(activeDiv)}"
                } else {
                    "歴代三賞"
                },
                itemCount = yushoCount,
                alwaysFull = false,
                largeListThreshold = if (isSingleDivYusho) 20 else 15,
                maxSelectableCount = if (isSingleDivYusho) 150 else 60,
                countUnit = if (isSingleDivYusho) "件" else "場所",
                countPresets = if (isSingleDivYusho) LongCaptureController.DEFAULT_COUNT_PRESETS else LongCaptureController.TALL_CARD_COUNT_PRESETS,
                defaultCount = if (isSingleDivYusho) 50 else 20,
                headerItemCount = 1,
                itemsPerRow = activeCols
            )
            val rawFontScale = LocalDensity.current.fontScale
            val divBadgeScale = rawFontScale.coerceIn(1f, 1.18f)
            val textDamp = denseFontDamp(rawFontScale, targetMaxScale = 1.18f, minFloor = 0.62f)
            // Compute actual per-card width for 6-column dense tables (全段優勝 & 歴代三賞)
            val denseContainerMax = if (yushoCols > 1) 1140.dp else 980.dp
            val denseContainerW = yushoLayout.contentWidthDp.coerceAtMost(denseContainerMax)
            val denseCardWidthDp = if (denseCols > 1) {
                (denseContainerW - yushoHPad * 2 - 8.dp * (denseCols - 1)) / denseCols
            } else {
                denseContainerW - yushoHPad * 2
            }
            val denseMetrics = remember(denseCardWidthDp, rawFontScale) {
                computeDenseTableMetrics(denseCardWidthDp, rawFontScale)
            }
            val nav = LocalSumoNavigator.current
            val groupedYushoRows = remember(snapGroupedYusho, denseCols) { snapGroupedYusho.chunked(denseCols) }
            val singleYushoRows = remember(snapSingleYusho, yushoCols) { snapSingleYusho.chunked(yushoCols) }
            val groupedSanshoRows = remember(snapGroupedSansho, denseCols) { snapGroupedSansho.chunked(denseCols) }
            Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
            LazyColumn(
                state = pageListState,
                modifier = Modifier.fillMaxSize().padding(top = 4.dp).captureViewport(yushoCaptureTarget),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (activeTab == 0 && activeDiv == 0) {
                    item {
                        SectionBanner(
                            title = "各段優勝一覧（全${snapGroupedYusho.size}場所）",
                            trailing = "成績タップで取組",
                            horizontalPadding = yushoHPad
                        )
                    }
                    if (snapGroupedYusho.isEmpty()) {
                        item { SumoEmptyState(message = "該当する優勝記録が見つかりません") }
                    }
                    items(groupedYushoRows, key = { row -> row.first().key }) { rowItems ->
                        AdaptiveGridRow(
                            rowItems = rowItems,
                            columns = denseCols,
                            horizontalSpacing = 8.dp,
                            modifier = Modifier.padding(horizontal = yushoHPad)
                        ) { entry, itemMod ->
                        val (bashoId, rows) = entry
                        val label = rows.firstOrNull()?.bashoLabel ?: formatBashoIdJp(bashoId)
                        Column(
                            modifier = itemMod
                                .clip(SumoShapes.Md)
                                .background(SumoColors.CardBg)
                                .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenBanzuke(bashoId) },
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    label,
                                    style = SumoTabularTextStyle,
                                    fontSize = 13.sp,
                                    lineHeight = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.Indigo,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("番付", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText, maxLines = 1, softWrap = false)
                                    ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 10.dp)
                                }
                            }
                            HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)
                            val cardHasPlayoff = remember(rows) { rows.any { it.hasPlayoff } }
                            rows.forEach { y ->
                                val divBg = when (y.divisionCode) {
                                    1 -> SumoColors.GoldSoft
                                    2 -> SumoColors.IndigoSoft
                                    else -> SumoColors.ChipBg
                                }
                                val divFg = when (y.divisionCode) {
                                    1 -> SumoColors.AwardGold
                                    2 -> SumoColors.Indigo
                                    else -> SumoColors.MutedText
                                }
                                val rankText = y.rankJp.orEmpty()
                                val rankBaseSp = when {
                                    rankText.length >= 5 -> denseMetrics.rankSp5
                                    rankText.length == 4 -> denseMetrics.rankSp4
                                    else -> denseMetrics.rankSp3
                                }
                                val heyaLabel = formatHeyaName(y.heyaName, withSuffix = false, compact = true)
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 1.5.dp),
                                    horizontalArrangement = Arrangement.spacedBy(denseMetrics.colGap),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // Col 1: Division badge (adaptive fixed width)
                                    Box(
                                        modifier = Modifier
                                            .width(denseMetrics.divW)
                                            .clip(SumoShapes.Xs)
                                            .background(divBg)
                                            .padding(horizontal = 2.dp, vertical = 2.5.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            y.divisionName,
                                            style = SumoTightTextStyle,
                                            fontSize = (denseMetrics.divSp * denseMetrics.textDamp).sp,
                                            lineHeight = ((denseMetrics.divSp + 2f) * denseMetrics.textDamp).sp,
                                            fontWeight = if (y.divisionCode <= 2) FontWeight.Bold else FontWeight.Medium,
                                            color = divFg,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                    // Col 2: Rank (adaptive fixed width, scaled sp for 5-char ranks like 東張出横綱)
                                    Text(
                                        text = rankText,
                                        style = SumoTightTextStyle,
                                        fontSize = (rankBaseSp * denseMetrics.textDamp).sp,
                                        lineHeight = ((rankBaseSp + 3f) * denseMetrics.textDamp).sp,
                                        fontWeight = FontWeight.Medium,
                                        color = SumoColors.MutedText,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.width(denseMetrics.rankW)
                                    )
                                    // Col 3: Shikona (flexible primary column)
                                    Text(
                                        text = y.shikona,
                                        style = SumoTightTextStyle,
                                        fontSize = (denseMetrics.nameSpYusho * denseMetrics.textDamp).sp,
                                        lineHeight = ((denseMetrics.nameSpYusho + 3.3f) * denseMetrics.textDamp).sp,
                                        fontWeight = if (y.divisionCode == 1) FontWeight.Bold else FontWeight.SemiBold,
                                        color = if (y.rikishiId != null) SumoColors.Link else SumoColors.Heading,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .weight(1f)
                                            .let { m -> if (y.rikishiId != null) m.clickable { onOpenRikishi(y.rikishiId) } else m }
                                    )
                                    // Col 4: Title count (centered fixed column so short counts sit visually balanced)
                                    Text(
                                        text = y.countNote.orEmpty(),
                                        style = SumoTabularTextStyle,
                                        fontSize = (denseMetrics.countSp * denseMetrics.textDamp).sp,
                                        lineHeight = ((denseMetrics.countSp + 2.7f) * denseMetrics.textDamp).sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (y.divisionCode == 1) SumoColors.AwardGold else SumoColors.MutedText,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.width(denseMetrics.countW)
                                    )
                                    // Col 5: Heya badge (adaptive fixed width)
                                    if (!heyaLabel.isNullOrBlank() && !y.heyaName.isNullOrBlank()) {
                                        Box(
                                            modifier = Modifier
                                                .width(denseMetrics.heyaW)
                                                .clip(SumoShapes.Xs)
                                                .background(SumoColors.IndigoSoft)
                                                .clickable { nav.openHeyaByName(y.heyaName) }
                                                .padding(horizontal = 2.dp, vertical = 2.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = heyaLabel,
                                                style = SumoTightTextStyle,
                                                fontSize = (denseMetrics.heyaSp * denseMetrics.textDamp).sp,
                                                lineHeight = ((denseMetrics.heyaSp + 2f) * denseMetrics.textDamp).sp,
                                                fontWeight = FontWeight.Medium,
                                                color = SumoColors.Link,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                softWrap = false
                                            )
                                        }
                                    } else {
                                        Spacer(Modifier.width(denseMetrics.heyaW))
                                    }
                                    // Col 6: Playoff tag slot (reserved uniformly per basho card when any div had playoff) + Record pill
                                    if (!y.recordRaw.isNullOrBlank()) {
                                        YushoRecordBadge(
                                            recordRaw = y.recordRaw,
                                            hasPlayoff = y.hasPlayoff,
                                            compact = true,
                                            reservePlayoffSlot = cardHasPlayoff,
                                            denseMetrics = denseMetrics,
                                            onClick = y.rikishiId?.let { rid -> { onOpenRikishiBasho(rid, y.bashoId) } }
                                        )
                                    } else {
                                        val emptyRecW = if (cardHasPlayoff) {
                                            denseMetrics.playoffW + denseMetrics.playoffGap + denseMetrics.recMinW
                                        } else {
                                            denseMetrics.recMinW
                                        }
                                        Spacer(Modifier.width(emptyRecW))
                                    }
                                }
                            }
                        }
                        }
                    }
                } else if (activeTab == 0) {
                    item {
                        SectionBanner(
                            title = "${DivisionNames.nameOf(activeDiv)} 歴代優勝（${snapSingleYusho.size}件）",
                            trailing = "成績タップで取組",
                            horizontalPadding = yushoHPad
                        )
                    }
                    if (snapSingleYusho.isEmpty()) {
                        item { SumoEmptyState(message = "該当する優勝記録が見つかりません") }
                    } else {
                    itemsIndexed(singleYushoRows, key = { idx, row -> val y = row.first(); "sy_${y.bashoId}_${y.divisionCode}_${y.rikishiId ?: y.shikona}_$idx" }) { _, rowItems ->
                        AdaptiveGridRow(
                            rowItems = rowItems,
                            columns = yushoCols,
                            horizontalSpacing = 8.dp,
                            modifier = Modifier.padding(horizontal = yushoHPad)
                        ) { y, itemMod ->
                        val isZensho = remember(y.recordRaw) {
                            !y.recordRaw.isNullOrBlank() && ZENSHO_YUSHO_REGEX.matches(y.recordRaw.trim())
                        }
                        val runnerUps = if (activeDiv == 1) snap.makuuchiRunnerUps[y.bashoId].orEmpty() else emptyList()
                        Column(
                            modifier = itemMod
                                .defaultMinSize(minHeight = 76.dp)
                                .clip(SumoShapes.Md)
                                .background(SumoColors.CardBg)
                                .border(
                                    width = if (isZensho) SumoBorders.Standard else SumoBorders.Thin,
                                    color = if (isZensho) SumoColors.GoldBorder else SumoColors.TableBorder,
                                    shape = SumoShapes.Md
                                )
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LocalSumoImage(
                                db = db,
                                localPath = y.thumbLocalPath,
                                contentDescription = y.shikona,
                                modifier = Modifier
                                    .width(44.dp)
                                    .height(55.dp)
                                    .clip(SumoShapes.Sm)
                                    .border(
                                        width = if (isZensho) SumoBorders.Standard else SumoBorders.Hairline,
                                        color = if (isZensho) SumoColors.Gold else SumoColors.TableBorder,
                                        shape = SumoShapes.Sm
                                    )
                                    .let { m -> if (y.rikishiId != null) m.clickable { onOpenRikishi(y.rikishiId) } else m },
                                contentScale = ContentScale.Crop,
                                alignment = Alignment.TopCenter,
                                placeholderText = y.shikona
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                // Line 1: Clean typography Basho link · Rank (no boxed basho pill)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = y.bashoLabel,
                                        style = SumoTabularTextStyle,
                                        fontSize = (11f * textDamp).sp,
                                        lineHeight = (13.5f * textDamp).sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SumoColors.Indigo,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.clickable { onOpenBanzuke(y.bashoId) }
                                    )
                                    if (!y.rankJp.isNullOrBlank()) {
                                        Text("·", style = SumoTightTextStyle, fontSize = 11.sp, color = SumoColors.BorderStrong)
                                        val sRankSp = if (y.rankJp.length >= 5) 10f else 11f
                                        Text(
                                            text = y.rankJp,
                                            style = SumoTightTextStyle,
                                            fontSize = (sRankSp * textDamp).sp,
                                            lineHeight = ((sRankSp + 2.5f) * textDamp).sp,
                                            fontWeight = FontWeight.Medium,
                                            color = SumoColors.MutedText,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                                // Line 2: Shikona + right count note
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .let { m -> if (y.rikishiId != null) m.clickable { onOpenRikishi(y.rikishiId) } else m },
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = y.shikona,
                                        style = SumoTightTextStyle,
                                        fontSize = (15f * textDamp).sp,
                                        lineHeight = (18f * textDamp).sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (y.rikishiId != null) SumoColors.Link else SumoColors.Heading,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (!y.countNote.isNullOrBlank()) {
                                        Text(
                                            text = y.countNote,
                                            style = SumoTabularTextStyle,
                                            fontSize = (11f * textDamp).sp,
                                            lineHeight = (13.5f * textDamp).sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = SumoColors.AwardGold,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                                // Line 3: Borderless Clickable Stable · Birthplace
                                EncyclopediaClickableMeta(
                                    heyaName = y.heyaName,
                                    shusshin = y.shusshin,
                                    extra = null,
                                    withHeyaSuffix = false
                                )
                            }
                            if (!y.recordRaw.isNullOrBlank()) {
                                YushoRecordBadge(
                                    recordRaw = y.recordRaw,
                                    hasPlayoff = y.hasPlayoff,
                                    compact = false,
                                    reservePlayoffSlot = true,
                                    scale = divBadgeScale,
                                    textDamp = textDamp,
                                    onClick = y.rikishiId?.let { rid -> { onOpenRikishiBasho(rid, y.bashoId) } }
                                )
                            } else {
                                Spacer(Modifier.width((84f * divBadgeScale).dp))
                            }
                        }
                        if (runnerUps.isNotEmpty()) {
                            val isDo = runnerUps.any { it.isPlayoffTie }
                            HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width((44f * divBadgeScale).dp)
                                        .clip(SumoShapes.Xs)
                                        .background(if (isDo) SumoColors.CrimsonSoft else SumoColors.IndigoSoft)
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (isDo) "同点" else "準優勝",
                                        style = SumoTightTextStyle,
                                        fontSize = (9.5f * textDamp).sp,
                                        lineHeight = (11f * textDamp).sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = if (isDo) SumoColors.Crimson else SumoColors.Indigo,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                FlowRow(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically
                                ) {
                                    runnerUps.forEach { ru ->
                                        val ruName = remember(ru.shikona) {
                                            cleanShikonaDisplay(ru.shikona).substringBefore(" ").substringBefore("\u3000")
                                        }
                                        val ruRec = remember(ru.recordRaw, ru.wins, ru.losses) {
                                            cleanRecordRaw(ru.recordRaw)
                                                ?: if (ru.wins != null && ru.losses != null) "${ru.wins}勝${ru.losses}敗" else null
                                        }
                                        val label = buildString {
                                            if (ru.rankShortJp.isNotBlank()) append(ru.rankShortJp).append('\u00A0')
                                            append(ruName)
                                            if (!ruRec.isNullOrBlank()) append("（").append(ruRec).append("）")
                                        }
                                        Text(
                                            text = label,
                                            style = SumoTabularTextStyle,
                                            fontSize = 11.sp,
                                            lineHeight = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = SumoColors.Link,
                                            modifier = Modifier.clickable { onOpenRikishi(ru.rikishiId) }
                                        )
                                    }
                                }
                            }
                        }
                        }
                        }
                    }
                    }
                } else {
                    // 三賞 grouped cleanly per basho showing 殊勲 / 敢闘 / 技能
                    item {
                        val isUnfilteredSansho = debouncedQuery.isBlank() && sanshoFilter == "すべて"
                        SectionBanner(
                            title = "三賞力士一覧",
                            subtitle = if (isUnfilteredSansho) "全${snapGroupedSansho.size}場所・1947年〜" else "${snapGroupedSansho.size}場所",
                            trailing = "成績タップで取組",
                            horizontalPadding = yushoHPad
                        )
                    }
                    if (snapGroupedSansho.isEmpty()) {
                        item { SumoEmptyState(message = "該当する三賞記録が見つかりません") }
                    }
                    items(groupedSanshoRows, key = { row -> row.first().key }) { rowItems ->
                        AdaptiveGridRow(
                            rowItems = rowItems,
                            columns = denseCols,
                            horizontalSpacing = 8.dp,
                            modifier = Modifier.padding(horizontal = yushoHPad)
                        ) { entry, itemMod ->
                        val (bashoId, rows) = entry
                        val label = rows.firstOrNull()?.bashoLabel ?: formatBashoIdJp(bashoId)
                        val awardGroups = remember(rows) {
                            buildList(3) {
                                val shukun = rows.filter { it.awardName.contains("殊勲") }
                                val kanto = rows.filter { it.awardName.contains("敢闘") }
                                val gino = rows.filter { it.awardName.contains("技能") }
                                if (shukun.isNotEmpty()) add(Triple("殊勲賞", SumoColors.Crimson, shukun))
                                if (kanto.isNotEmpty()) add(Triple("敢闘賞", SumoColors.Indigo, kanto))
                                if (gino.isNotEmpty()) add(Triple("技能賞", SumoColors.AwardGold, gino))
                            }
                        }
                        Column(
                            modifier = itemMod
                                .clip(SumoShapes.Md)
                                .background(SumoColors.CardBg)
                                .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenBanzuke(bashoId) },
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    label,
                                    style = SumoTabularTextStyle,
                                    fontSize = 13.sp,
                                    lineHeight = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.Indigo,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("番付", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText, maxLines = 1, softWrap = false)
                                    ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 10.dp)
                                }
                            }
                            HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)
                            awardGroups.forEachIndexed { idx, (awardLabel, accent, groupRows) ->
                                if (idx > 0) {
                                    HorizontalDivider(
                                        color = SumoColors.DividerSubtle,
                                        thickness = SumoBorders.Hairline
                                    )
                                }
                                SanshoGroupRow(
                                    awardLabel = awardLabel,
                                    accent = accent,
                                    items = groupRows,
                                    metrics = denseMetrics,
                                    onOpenRikishi = onOpenRikishi,
                                    onOpenRikishiBasho = onOpenRikishiBasho
                                )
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

private val ZENSHO_YUSHO_REGEX = Regex("^(\\d+勝0敗|\\d+-0)$")

@Immutable
private data class DenseTableMetrics(
    val colGap: androidx.compose.ui.unit.Dp,
    val sanshoGap: androidx.compose.ui.unit.Dp,
    val divW: androidx.compose.ui.unit.Dp,
    val divSp: Float,
    val sanshoW: androidx.compose.ui.unit.Dp,
    val sanshoSp: Float,
    val rankW: androidx.compose.ui.unit.Dp,
    val rankSp3: Float,
    val rankSp4: Float,
    val rankSp5: Float,
    val nameSpYusho: Float,
    val nameSpSansho: Float,
    val countW: androidx.compose.ui.unit.Dp,
    val countSp: Float,
    val heyaW: androidx.compose.ui.unit.Dp,
    val heyaSp: Float,
    val playoffW: androidx.compose.ui.unit.Dp,
    val playoffGap: androidx.compose.ui.unit.Dp,
    val playoffSp: Float,
    val recMinW: androidx.compose.ui.unit.Dp,
    val recSp5: Float,
    val recSp6: Float,
    val recSp8: Float,
    val textDamp: Float
)

private fun lerpFloat(a: Float, b: Float, t: Float): Float = a + (b - a) * t

/**
 * Smoothly distributes available card width across every column and inter-column gap for the
 * 6-column dense lists (全段優勝 & 歴代三賞), keeping all columns vertically aligned while avoiding
 * cramped right-side badges or an oversized gap between short shikona names and count/heya columns.
 */
private fun computeDenseTableMetrics(
    cardWidthDp: androidx.compose.ui.unit.Dp,
    rawFontScale: Float
): DenseTableMetrics {
    val maxScale = when {
        cardWidthDp < 350.dp -> 1.06f
        cardWidthDp < 380.dp -> 1.08f
        cardWidthDp < 420.dp -> 1.12f
        else -> 1.16f
    }
    val scale = rawFontScale.coerceIn(1f, maxScale)
    val dampFloor = if (rawFontScale > 1.6f) 0.55f else 0.68f
    val damp = if (rawFontScale > maxScale) (maxScale / rawFontScale).coerceIn(dampFloor, 1f) else 1f
    // Use font-adjusted effective card width so large system font sizes automatically reclaim gap width for shikona
    val effectiveW = cardWidthDp.value / scale
    val t = ((effectiveW - 336f) / (420f - 336f)).coerceIn(0f, 1f)
    val extraGap = ((effectiveW - 420f) / 160f).coerceIn(0f, 1f) * 3f
    return DenseTableMetrics(
        colGap = (lerpFloat(3.5f, 7.5f, t) + extraGap).dp,
        sanshoGap = (lerpFloat(5.0f, 7.5f, t) + extraGap).dp,
        divW = (lerpFloat(36f, 42f, t) * scale).dp,
        divSp = lerpFloat(9.5f, 10.4f, t),
        sanshoW = (lerpFloat(46f, 52f, t) * scale).dp,
        sanshoSp = lerpFloat(9.8f, 10.5f, t),
        rankW = (lerpFloat(44f, 52f, t) * scale).dp,
        rankSp3 = lerpFloat(10.2f, 11.2f, t),
        rankSp4 = lerpFloat(9.8f, 10.6f, t),
        rankSp5 = lerpFloat(8.4f, 9.4f, t),
        nameSpYusho = lerpFloat(12.2f, 13.2f, t),
        nameSpSansho = lerpFloat(12.5f, 13.5f, t),
        countW = (lerpFloat(34f, 40f, t) * scale).dp,
        countSp = lerpFloat(9.8f, 10.6f, t),
        heyaW = (lerpFloat(45f, 56f, t) * scale).dp,
        heyaSp = lerpFloat(9.6f, 10.6f, t),
        playoffW = (lerpFloat(15f, 18f, t) * scale).dp,
        playoffGap = lerpFloat(2.5f, 3.5f, t).dp,
        playoffSp = lerpFloat(9.2f, 10.0f, t),
        recMinW = (lerpFloat(50f, 58f, t) * scale).dp,
        recSp5 = lerpFloat(10.2f, 11.0f, t),
        recSp6 = lerpFloat(8.8f, 9.6f, t),
        recSp8 = lerpFloat(8.0f, 8.6f, t),
        textDamp = damp
    )
}

/**
 * Unified Yusho record badge with authentic Sumo prestige hierarchy:
 *  - 全勝優勝 (undefeated 0-loss, e.g. 15勝0敗 / 7勝0敗): Gold foil badge (highest prestige)
 *  - 一般優勝 (outright or playoff record): Authoritative Indigo badge
 *  - 優勝決定戦 (hasPlayoff): Compact Crimson「決」tag placed to the LEFT of the fixed-min-width
 *    record pill so every record box stays flush right-aligned down the list.
 */
@Composable
private fun YushoRecordBadge(
    recordRaw: String,
    hasPlayoff: Boolean,
    compact: Boolean,
    reservePlayoffSlot: Boolean = false,
    scale: Float = 1f,
    textDamp: Float = 1f,
    denseMetrics: DenseTableMetrics? = null,
    onClick: (() -> Unit)?
) {
    val isZensho = remember(recordRaw) { ZENSHO_YUSHO_REGEX.matches(recordRaw.trim()) }
    val recBg = if (isZensho) SumoColors.GoldSoft else SumoColors.IndigoSoft
    val recBorder = if (isZensho) SumoColors.Gold.copy(alpha = 0.85f) else SumoColors.Indigo.copy(alpha = 0.22f)
    val recFg = if (isZensho) SumoColors.AwardGold else SumoColors.Indigo
    val shape = if (compact) SumoShapes.Xs else YUSHO_BADGE_SHAPE

    val effDamp = if (compact && denseMetrics != null) denseMetrics.textDamp else textDamp
    val badgeHeight = if (compact) 21.5.dp else 26.dp
    val playoffWidth = if (compact && denseMetrics != null) denseMetrics.playoffW else ((if (compact) 15f else 20f) * scale).dp
    val playoffSpacing = if (compact && denseMetrics != null) denseMetrics.playoffGap else (if (compact) 2.5.dp else 4.dp)
    val playoffSp = if (compact && denseMetrics != null) denseMetrics.playoffSp else (if (compact) 9.2f else 10.5f)
    val recMinWidth = if (compact && denseMetrics != null) denseMetrics.recMinW else ((if (compact) 50f else 66f) * scale).dp
    val recBaseSp = if (compact) {
        if (denseMetrics != null) {
            when {
                recordRaw.length >= 8 -> denseMetrics.recSp8
                recordRaw.length >= 6 -> denseMetrics.recSp6
                else -> denseMetrics.recSp5
            }
        } else {
            when {
                recordRaw.length >= 8 -> 8.0f
                recordRaw.length >= 6 -> 8.8f
                else -> 10.2f
            }
        }
    } else {
        when {
            recordRaw.length >= 8 -> 9.5f
            recordRaw.length >= 6 -> 10.5f
            else -> 11.8f
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(playoffSpacing)
    ) {
        if (hasPlayoff) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(playoffSpacing),
                modifier = Modifier.let { m -> if (onClick != null) m.clickable(onClick = onClick) else m }
            ) {
                Box(
                    modifier = Modifier
                        .width(playoffWidth)
                        .defaultMinSize(minHeight = badgeHeight)
                        .clip(shape)
                        .background(SumoColors.CrimsonSoft)
                        .border(SumoBorders.Hairline, SumoColors.Crimson.copy(alpha = 0.50f), shape)
                        .padding(vertical = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "決",
                        style = SumoTightTextStyle,
                        fontSize = (playoffSp * effDamp).sp,
                        lineHeight = ((playoffSp + 1.6f) * effDamp).sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = SumoColors.Crimson,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Box(
                    modifier = Modifier
                        .widthIn(min = recMinWidth)
                        .defaultMinSize(minHeight = badgeHeight)
                        .clip(shape)
                        .background(recBg)
                        .border(if (isZensho) SumoBorders.Thin else SumoBorders.Hairline, recBorder, shape)
                        .padding(horizontal = if (compact) 3.dp else 6.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = recordRaw,
                        style = SumoTabularTextStyle,
                        fontSize = (recBaseSp * effDamp).sp,
                        lineHeight = ((recBaseSp + 2f) * effDamp).sp,
                        fontWeight = if (isZensho) FontWeight.ExtraBold else FontWeight.Bold,
                        color = recFg,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        } else {
            if (reservePlayoffSlot) {
                Spacer(Modifier.width(playoffWidth))
            }
            Box(
                modifier = Modifier
                    .widthIn(min = recMinWidth)
                    .defaultMinSize(minHeight = badgeHeight)
                    .clip(shape)
                    .background(recBg)
                    .border(if (isZensho) SumoBorders.Thin else SumoBorders.Hairline, recBorder, shape)
                    .let { m -> if (onClick != null) m.clickable(onClick = onClick) else m }
                    .padding(horizontal = if (compact) 3.dp else 6.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = recordRaw,
                    style = SumoTabularTextStyle,
                    fontSize = (recBaseSp * effDamp).sp,
                    lineHeight = ((recBaseSp + 2f) * effDamp).sp,
                    fontWeight = if (isZensho) FontWeight.ExtraBold else FontWeight.Bold,
                    color = recFg,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun EncyclopediaClickableMeta(
    heyaName: String?,
    shusshin: String?,
    extra: String?,
    withHeyaSuffix: Boolean
) {
    val nav = LocalSumoNavigator.current
    val fontScale = LocalDensity.current.fontScale
    val damp = denseFontDamp(fontScale, targetMaxScale = 1.15f, minFloor = 0.56f)
    val heyaDisplay = formatHeyaName(heyaName, withSuffix = withHeyaSuffix, compact = true)
    val bpDisplay = formatBirthplace(shusshin, compact = true)
    val bpKey = extractBirthplaceFilterKey(bpDisplay)
    val hasHeya = !heyaDisplay.isNullOrBlank() && !heyaName.isNullOrBlank()
    val hasBp = !bpDisplay.isNullOrBlank()
    val hasExtra = !extra.isNullOrBlank()
    if (!hasHeya && !hasBp && !hasExtra) return

    val lineH = (14.5f * damp).sp
    val heyaColW = ((if (withHeyaSuffix) 72f else 50f) * (fontScale * damp).coerceIn(1f, 1.15f)).dp

    // Uniform single-line aligned columns (fixed Heya column -> ruler-straight Birthplace column; extra on dedicated line)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (hasHeya || hasBp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (hasHeya) {
                    val heyaSp = (if (heyaDisplay!!.length >= 5) 10f else 11f) * damp
                    Text(
                        text = heyaDisplay,
                        style = SumoTightTextStyle,
                        fontSize = heyaSp.sp,
                        lineHeight = lineH,
                        fontWeight = FontWeight.SemiBold,
                        color = SumoColors.Link,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = (if (hasBp) Modifier.width(heyaColW) else Modifier.weight(1f))
                            .padding(vertical = 0.5.dp)
                            .clickable { nav.openHeyaByName(heyaName!!) }
                    )
                }
                if (hasBp) {
                    val bpSp = (if (bpDisplay!!.length >= 12) 10f else 11f) * damp
                    Text(
                        text = bpDisplay,
                        style = SumoTightTextStyle,
                        fontSize = bpSp.sp,
                        lineHeight = lineH,
                        fontWeight = FontWeight.Normal,
                        color = if (bpKey != null) SumoColors.Link else SumoColors.MutedText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 0.5.dp)
                            .let { m -> if (bpKey != null) m.clickable { nav.openSearchFiltered(null, bpKey, null, null) } else m }
                    )
                }
            }
        }
        if (hasExtra) {
            Text(
                text = extra!!,
                style = SumoTightTextStyle,
                fontSize = (10.5f * damp).sp,
                lineHeight = lineH,
                color = SumoColors.MutedText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private val KANJI_ERA_DATE_REGEX = Regex(
    "(令和|平成|昭和|大正|明治|慶応|元治|文久|万延|安政|嘉永|弘化|天保|文政|文化|享和|寛政|天明|安永|明和|宝暦|享保)(元|[一二三四五六七八九十]+|\\d{1,2})年([一二三四五六七八九十]+|\\d{1,2})月(?:場所)?"
)
private val ERA_REPEATED_REGEX = Regex("(令和|平成|昭和|大正|明治)(\\d+|元)年")
private val TENURE_SPACE_REGEX = Regex("\\s+")

private fun joinCharsNoBreak(s: String): String {
    if (s.length <= 1) return s
    return buildString(s.length * 2 - 1) {
        for (i in s.indices) {
            if (i > 0) append('\u2060')
            append(s[i])
        }
    }
}

/**
 * Normalizes verbose JSA kanji tenure strings like
 * "令和八年一月場所～令和八年五月場所 令和八年九月場所～"
 * into concise Yokozuna-style era notation "令和8年1月～8年5月・8年9月～" with Word Joiners
 * so multi-stint cards wrap cleanly ONLY after "・" (never mid-date).
 */
private fun formatCompactTenureJp(raw: String?): String? {
    val clean = raw?.trim()?.ifBlank { null } ?: return null
    val normalized = KANJI_ERA_DATE_REGEX.replace(clean) { m ->
        val era = m.groupValues[1]
        val yRaw = m.groupValues[2]
        val mRaw = m.groupValues[3]
        val yStr = if (yRaw == "元") "元" else (parseKanjiOrArabicInt(yRaw)?.toString() ?: yRaw)
        val mStr = parseKanjiOrArabicInt(mRaw)?.toString() ?: mRaw
        "${era}${yStr}年${mStr}月"
    }.replace("場所", "")
    val rawStints = normalized.split(TENURE_SPACE_REGEX).filter { it.isNotBlank() }
    if (rawStints.isEmpty()) return null
    val compactStr = if (rawStints.size < 2 && rawStints[0].length <= 24) {
        rawStints[0]
    } else {
        var lastEra: String? = null
        ERA_REPEATED_REGEX.replace(rawStints.joinToString("・")) { m ->
            val era = m.groupValues[1]
            val y = m.groupValues[2]
            if (era == lastEra) {
                "${y}年"
            } else {
                lastEra = era
                "${era}${y}年"
            }
        }
    }
    val finalStints = compactStr.split('・').filter { it.isNotBlank() }
    fun formatStintBreakAfterTilde(stint: String): String {
        val tildeIdx = stint.indexOf('～')
        return if (tildeIdx > 0) {
            val left = joinCharsNoBreak(stint.substring(0, tildeIdx))
            val right = joinCharsNoBreak(stint.substring(tildeIdx + 1))
            if (right.isEmpty()) "$left\u2060～" else "$left\u2060～$right"
        } else {
            joinCharsNoBreak(stint)
        }
    }
    return finalStints.joinToString("\u2060・") { formatStintBreakAfterTilde(it) }
}

@Composable
private fun SanshoGroupRow(
    awardLabel: String,
    accent: Color,
    items: List<AllTimeSanshoRow>,
    metrics: DenseTableMetrics,
    onOpenRikishi: (Int) -> Unit,
    onOpenRikishiBasho: (Int, String) -> Unit
) {
    val nav = LocalSumoNavigator.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Max),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(metrics.sanshoGap)
    ) {
        Box(
            modifier = Modifier
                .width(metrics.sanshoW)
                .fillMaxHeight()
                .clip(SumoShapes.Xs)
                .background(accent.copy(alpha = 0.12f))
                .drawBehind {
                    drawRect(
                        color = accent.copy(alpha = 0.78f),
                        size = Size(2.5.dp.toPx(), size.height)
                    )
                }
                .padding(start = 4.dp, end = 2.5.dp, top = 4.dp, bottom = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                awardLabel,
                style = SumoTightTextStyle,
                fontSize = (metrics.sanshoSp * metrics.textDamp).sp,
                lineHeight = ((metrics.sanshoSp + 2f) * metrics.textDamp).sp,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
                softWrap = false
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items.forEach { s ->
                val heyaLabel = formatHeyaName(s.heyaName, withSuffix = false, compact = true)
                val recText = cleanRecordRaw(s.recordRaw)
                val rankText = s.rankJp.orEmpty()
                val rankBaseSp = when {
                    rankText.length >= 5 -> metrics.rankSp5
                    rankText.length == 4 -> metrics.rankSp4
                    else -> metrics.rankSp3
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(metrics.colGap)
                ) {
                    // Col 1: Rank (adaptive fixed width, scaled sp for 5-char ranks like 東張出関脇)
                    Text(
                        text = rankText,
                        style = SumoTightTextStyle,
                        fontSize = (rankBaseSp * metrics.textDamp).sp,
                        lineHeight = ((rankBaseSp + 3f) * metrics.textDamp).sp,
                        fontWeight = FontWeight.Medium,
                        color = SumoColors.MutedText,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(metrics.rankW)
                    )
                    // Col 2: Shikona (flexible primary column)
                    Text(
                        text = s.shikona,
                        style = SumoTightTextStyle,
                        fontSize = (metrics.nameSpSansho * metrics.textDamp).sp,
                        lineHeight = ((metrics.nameSpSansho + 3f) * metrics.textDamp).sp,
                        fontWeight = FontWeight.Bold,
                        color = if (s.rikishiId != null) SumoColors.Link else SumoColors.Heading,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .let { m -> if (s.rikishiId != null) m.clickable { onOpenRikishi(s.rikishiId) } else m }
                    )
                    // Col 3: Award count (centered fixed column)
                    Text(
                        text = s.countNote.orEmpty(),
                        style = SumoTabularTextStyle,
                        fontSize = (metrics.countSp * metrics.textDamp).sp,
                        lineHeight = ((metrics.countSp + 2.7f) * metrics.textDamp).sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SumoColors.MutedText,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(metrics.countW)
                    )
                    // Col 4: Heya badge (adaptive fixed width)
                    if (!heyaLabel.isNullOrBlank() && !s.heyaName.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .width(metrics.heyaW)
                                .clip(SumoShapes.Xs)
                                .background(SumoColors.IndigoSoft)
                                .clickable { nav.openHeyaByName(s.heyaName) }
                                .padding(horizontal = 2.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = heyaLabel,
                                style = SumoTightTextStyle,
                                fontSize = (metrics.heyaSp * metrics.textDamp).sp,
                                lineHeight = ((metrics.heyaSp + 2f) * metrics.textDamp).sp,
                                fontWeight = FontWeight.Medium,
                                color = SumoColors.Link,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                softWrap = false
                            )
                        }
                    } else {
                        Spacer(Modifier.width(metrics.heyaW))
                    }
                    // Col 5: Record pill (tappable to open rikishi bouts in that basho)
                    if (!recText.isNullOrBlank()) {
                        YushoRecordBadge(
                            recordRaw = recText,
                            hasPlayoff = false,
                            compact = true,
                            reservePlayoffSlot = false,
                            denseMetrics = metrics,
                            onClick = s.rikishiId?.let { rid -> { onOpenRikishiBasho(rid, s.bashoId) } }
                        )
                    } else {
                        Spacer(Modifier.width(metrics.recMinW))
                    }
                }
            }
        }
    }
}

@Composable
fun RecordsScreen(
    db: SumoDatabase,
    onBack: () -> Unit,
    onOpenRikishi: (Int) -> Unit
) {
    val dataRevision = LocalDataRevision.current
    val modes = remember {
        listOf(
            "makuuchi" to "幕内勝利",
            "career" to "通算勝利",
            "makuuchi_win_rate" to "幕内勝率",
            "career_win_rate" to "通算勝率",
            "yusho" to "幕内優勝",
            "jun_yusho" to "幕内準優勝",
            "sansho" to "三賞合計",
            "kinboshi" to "金星獲得",
            "makuuchi_bouts" to "幕内出場",
            "career_bouts" to "通算出場",
            "makuuchi_consecutive_bouts" to "幕内連続",
            "consecutive_bouts" to "通算連続"
        )
    }
    val pageSize = 80
    var rawMode by rememberSaveable { mutableStateOf("makuuchi") }
    var ascending by rememberSaveable { mutableStateOf(false) }
    val mode = when (rawMode) {
        "makuuchi_basho" -> "makuuchi_bouts"
        "career_basho" -> "career_bouts"
        else -> rawMode
    }
    val initialPeek = remember { db.peekRecordsPage(mode, ascending, pageSize, 0) }
    var pagesByMode by remember {
        mutableStateOf<Map<String, Pair<Boolean, com.grandsumo.app.data.RecordsLeaderboardPage>>>(
            if (initialPeek != null) mapOf(mode to (ascending to initialPeek)) else emptyMap()
        )
    }
    var activeModeKey by remember { mutableStateOf(if (initialPeek != null) mode else null) }
    var loadedRevision by remember { mutableIntStateOf(dataRevision) }
    var loadGen by remember { mutableIntStateOf(0) }
    var isLoadingMore by remember { mutableStateOf(false) }

    fun applyPageImmediate(targetMode: String, targetAsc: Boolean, page: com.grandsumo.app.data.RecordsLeaderboardPage) {
        val keepPrev = activeModeKey?.takeIf { it != targetMode }
        pagesByMode = buildMap(2) {
            if (keepPrev != null) pagesByMode[keepPrev]?.let { put(keepPrev, it) }
            put(targetMode, targetAsc to page)
        }
        activeModeKey = targetMode
        loadedRevision = dataRevision
    }

    LaunchedEffect(mode, ascending, dataRevision) {
        val cur = pagesByMode[mode]
        if (loadedRevision == dataRevision && activeModeKey == mode && cur != null && cur.first == ascending) {
            return@LaunchedEffect
        }
        val gen = ++loadGen
        isLoadingMore = false
        val instant = db.peekRecordsPage(mode, ascending, pageSize, 0)
        if (instant != null) {
            applyPageImmediate(mode, ascending, instant)
            return@LaunchedEffect
        }
        val loaded = db.getRecordsPage(mode, ascending, pageSize, 0)
        if (gen == loadGen) {
            applyPageImmediate(mode, ascending, loaded)
        }
    }

    val layout = LocalSumoWindowLayout.current
    val recHPad = layout.horizontalPadding
    val recCols = layout.listColumns
    val recContainerW = layout.contentWidthDp.coerceAtMost(1140.dp)
    val recCardWidthDp = if (recCols > 1) {
        (recContainerW - recHPad * 2 - 8.dp * (recCols - 1)) / recCols
    } else {
        recContainerW - recHPad * 2
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(title = "歴代通算記録ランキング", onBack = onBack)
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(modifier = Modifier.widthIn(max = 1140.dp).fillMaxSize()) {
        SegmentedTabGrid(
            items = modes,
            selected = mode,
            columnsPerRow = if (layout.contentWidthDp >= 720.dp) 6 else 4,
            modifier = Modifier.padding(start = recHPad, end = recHPad, top = 7.dp, bottom = 6.dp),
            onSelect = { nextMode ->
                if (rawMode != nextMode) {
                    rawMode = nextMode
                    ascending = false
                    loadGen++
                    isLoadingMore = false
                    db.peekRecordsPage(nextMode, false, pageSize, 0)?.let { instant ->
                        applyPageImmediate(nextMode, false, instant)
                    }
                }
            }
        )
        AnimatedContent(
            targetState = activeModeKey,
            transitionSpec = { sumoOpaqueCrossfade(160) },
            modifier = Modifier.weight(1f),
            label = "recordsMode"
        ) { activeMode ->
            val snapEntry = activeMode?.let { pagesByMode[it] }
            if (activeMode == null || snapEntry == null) {
                Box(Modifier.fillMaxSize().background(SumoColors.Page), contentAlignment = Alignment.Center) {
                    SumoLoadingState(message = "記録ランキングを読み込み中…")
                }
            } else {
                val activeAsc = snapEntry.first
                val snapPage = snapEntry.second
                val snapItems = snapPage.items
                val snapTotal = snapPage.totalCount
                val pageListState = rememberLazyListState()
                val listScope = rememberCoroutineScope()
                val isCapturing = com.grandsumo.app.ui.theme.LocalIsCapturing.current

                // Race-free infinite scroll driven by snapshotFlow (keeps isLoadingMore out of effect restart keys
                // and pauses while LongCaptureEngine scrolls)
                LaunchedEffect(pageListState, activeMode, activeAsc, recCols, dataRevision, isCapturing) {
                    if (isCapturing) return@LaunchedEffect
                    snapshotFlow {
                        val cur = pagesByMode[activeMode]
                        if (activeMode != mode || cur == null || cur.first != activeAsc ||
                            cur.second.items.size >= cur.second.totalCount
                        ) {
                            false
                        } else {
                            val lastVisible = pageListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                            val rowCount = (cur.second.items.size + recCols - 1) / recCols
                            rowCount > 0 && lastVisible >= (rowCount - 6).coerceAtLeast(0)
                        }
                    }
                        .distinctUntilChanged()
                        .filter { it }
                        .collect {
                            val curBefore = pagesByMode[activeMode] ?: return@collect
                            if (activeMode != mode || curBefore.first != activeAsc ||
                                isLoadingMore || curBefore.second.items.size >= curBefore.second.totalCount
                            ) {
                                return@collect
                            }
                            val genAtStart = loadGen
                            isLoadingMore = true
                            try {
                                val next = db.getRecordsPage(activeMode, activeAsc, pageSize, curBefore.second.items.size)
                                val latest = pagesByMode[activeMode]
                                if (genAtStart == loadGen && activeMode == mode && latest != null && latest.first == activeAsc) {
                                    if (next.items.isNotEmpty()) {
                                        val seenIds = latest.second.items.mapTo(HashSet(latest.second.items.size + next.items.size)) { it.entry.summary.id }
                                        val merged = ArrayList<com.grandsumo.app.data.RankedRecordItem>(latest.second.items.size + next.items.size)
                                        merged.addAll(latest.second.items)
                                        for (it in next.items) {
                                            if (seenIds.add(it.entry.summary.id)) merged.add(it)
                                        }
                                        pagesByMode = pagesByMode + (activeMode to (activeAsc to com.grandsumo.app.data.RecordsLeaderboardPage(merged, next.totalCount)))
                                    } else {
                                        pagesByMode = pagesByMode + (activeMode to (activeAsc to com.grandsumo.app.data.RecordsLeaderboardPage(latest.second.items, latest.second.items.size)))
                                    }
                                }
                            } finally {
                                if (genAtStart == loadGen) isLoadingMore = false
                            }
                        }
                }

                val modeTitle = modes.firstOrNull { it.first == activeMode }?.second ?: "記録"
                val countLabel = "全${String.format(Locale.US, "%,d", snapTotal)}名"
                val modeSubtitle = when (activeMode) {
                    "makuuchi" -> "${countLabel}・幕内白星あり全員"
                    "career" -> "${countLabel}・通算白星あり全員"
                    "makuuchi_win_rate" -> "${countLabel}・幕内200番以上対象"
                    "career_win_rate" -> "${countLabel}・通算200番以上対象"
                    "yusho" -> "${countLabel}・幕内優勝経験者全員"
                    "jun_yusho" -> "${countLabel}・同点/次点合計"
                    "sansho" -> "${countLabel}・殊勲/敢闘/技能獲得者全員"
                    "kinboshi" -> "${countLabel}・平幕の横綱撃破経験者全員"
                    "makuuchi_bouts", "makuuchi_basho" -> "${countLabel}・幕内出場あり全員"
                    "career_bouts", "career_basho" -> "${countLabel}・通算出場あり全員"
                    "makuuchi_consecutive_bouts" -> "${countLabel}・幕内2回以上連続出場（休場なし）"
                    "consecutive_bouts" -> "${countLabel}・通算2回以上連続出場（休場なし）"
                    else -> countLabel
                }
                val recCaptureTarget = rememberLazyCaptureTarget(
                    listState = pageListState,
                    title = "通算記録_${modeTitle}${if (activeAsc) "_昇順" else ""}",
                    itemCount = snapTotal,
                    loadedCount = snapItems.size,
                    alwaysFull = false,
                    largeListThreshold = 20,
                    maxSelectableCount = snapTotal.coerceIn(30, 150),
                    countUnit = "名",
                    countPresets = LongCaptureController.RANKING_COUNT_PRESETS,
                    defaultCount = 30,
                    headerItemCount = 1,
                    itemsPerRow = recCols,
                    ensureLoadedCount = { needed ->
                        val cur = pagesByMode[activeMode]
                        if (cur != null && cur.first == activeAsc) {
                            val targetCap = needed.coerceAtMost(cur.second.totalCount)
                            if (cur.second.items.size < targetCap) {
                                val extraNeeded = (targetCap - cur.second.items.size).coerceAtMost(240)
                                val extra = db.getRecordsPage(activeMode, activeAsc, extraNeeded, cur.second.items.size)
                                val latest = pagesByMode[activeMode]
                                if (latest != null && latest.first == activeAsc && extra.items.isNotEmpty()) {
                                    val seenIds = latest.second.items.mapTo(HashSet(latest.second.items.size + extra.items.size)) { it.entry.summary.id }
                                    val merged = ArrayList<com.grandsumo.app.data.RankedRecordItem>(latest.second.items.size + extra.items.size)
                                    merged.addAll(latest.second.items)
                                    for (it in extra.items) {
                                        if (seenIds.add(it.entry.summary.id)) merged.add(it)
                                    }
                                    pagesByMode = pagesByMode + (activeMode to (activeAsc to com.grandsumo.app.data.RecordsLeaderboardPage(merged, extra.totalCount)))
                                }
                            }
                        }
                    }
                )
                val rankedRows = remember(snapItems, recCols) {
                    snapItems.chunked(recCols)
                }
                val dirKey = if (activeAsc) "a" else "d"
                Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
                LazyColumn(
                    state = pageListState,
                    modifier = Modifier.fillMaxSize().captureViewport(recCaptureTarget),
                    verticalArrangement = Arrangement.spacedBy(if (recCols == 1) 0.dp else 8.dp)
                ) {
                    item(key = "rec_banner_$activeMode", contentType = "rec_banner") {
                        SectionBanner(
                            title = "${modeTitle}ランキング",
                            subtitle = modeSubtitle,
                            horizontalPadding = recHPad,
                            topPadding = 10.dp,
                            bottomPadding = 7.dp,
                            trailingContent = if (snapTotal > 1) {
                                {
                                    Row(
                                        modifier = Modifier
                                            .clip(SumoShapes.Pill)
                                            .background(if (activeAsc) SumoColors.Indigo else SumoColors.CardBg)
                                            .border(
                                                width = SumoBorders.Thin,
                                                color = if (activeAsc) SumoColors.Indigo else SumoColors.TableBorder,
                                                shape = SumoShapes.Pill
                                            )
                                            .clickable {
                                                if (activeMode != mode) return@clickable
                                                val nextAsc = !activeAsc
                                                ascending = nextAsc
                                                loadGen++
                                                isLoadingMore = false
                                                db.peekRecordsPage(activeMode, nextAsc, pageSize, 0)?.let { instant ->
                                                    applyPageImmediate(activeMode, nextAsc, instant)
                                                }
                                                if (pageListState.firstVisibleItemIndex > 0 || pageListState.firstVisibleItemScrollOffset > 0) {
                                                    listScope.launch { pageListState.scrollToItem(0) }
                                                }
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        com.grandsumo.app.ui.components.ArrowIconGlyph(
                                            up = activeAsc,
                                            color = if (activeAsc) SumoColors.Gold else SumoColors.Indigo,
                                            size = 10.dp
                                        )
                                        Text(
                                            text = if (activeAsc) "昇順" else "降順",
                                            style = SumoTightTextStyle,
                                            fontSize = 11.5.sp,
                                            lineHeight = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (activeAsc) Color.White else SumoColors.Indigo,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            } else null
                        )
                    }
                    if (rankedRows.isEmpty()) {
                        item(key = "rec_empty_$activeMode") {
                            SumoEmptyState(message = "該当する記録がありません")
                        }
                    }
                    itemsIndexed(
                        items = rankedRows,
                        key = { _, row -> "${activeMode}_${dirKey}_${row.first().entry.summary.id}" },
                        contentType = { _, _ -> "rec_row_$recCols" }
                    ) { rowIdx, rowItems ->
                        val renderLeaderboardItem: @Composable (com.grandsumo.app.data.RankedRecordItem, GroupedRowPosition, Dp, Modifier) -> Unit =
                            { rankedItem, pos, outerPad, itemMod ->
                                val rank = rankedItem.rank
                                val entry = rankedItem.entry
                                val r = entry.summary
                                val (metricNum, metricUnit) = when (activeMode) {
                                    "makuuchi" -> String.format(Locale.US, "%,d", r.makuuchiWins ?: 0) to "勝"
                                    "makuuchi_win_rate" -> String.format(Locale.US, "%.2f", entry.makuuchiWinRate ?: 0.0) to "%"
                                    "career_win_rate" -> String.format(Locale.US, "%.2f", entry.careerWinRate ?: 0.0) to "%"
                                    "yusho" -> "${r.yushoMakuuchi ?: 0}" to "回"
                                    "jun_yusho" -> "${entry.junYushoMakuuchi ?: 0}" to "回"
                                    "sansho" -> "${entry.sanshoTotal ?: 0}" to "回"
                                    "kinboshi" -> "${entry.kinboshiCount ?: 0}" to "個"
                                    "makuuchi_bouts", "makuuchi_basho" -> {
                                        val bouts = (r.makuuchiWins ?: 0) + (entry.makuuchiLosses ?: 0)
                                        String.format(Locale.US, "%,d", bouts) to "回"
                                    }
                                    "career_bouts", "career_basho" -> {
                                        val bouts = (r.careerWins ?: 0) + (entry.careerLosses ?: 0)
                                        String.format(Locale.US, "%,d", bouts) to "回"
                                    }
                                    "makuuchi_consecutive_bouts" -> String.format(Locale.US, "%,d", entry.maxMakuuchiConsecutiveBouts ?: 0) to "回"
                                    "consecutive_bouts" -> String.format(Locale.US, "%,d", entry.maxConsecutiveBouts ?: 0) to "回"
                                    else -> String.format(Locale.US, "%,d", r.careerWins ?: 0) to "勝"
                                }
                                val subStat = when (activeMode) {
                                    "makuuchi_win_rate" -> "${r.makuuchiWins ?: 0}勝${entry.makuuchiLosses ?: 0}敗"
                                    "career_win_rate" -> "${r.careerWins ?: 0}勝${entry.careerLosses ?: 0}敗"
                                    "jun_yusho" -> formatJunYushoSubLabel(entry.junYushoDoCount, entry.junYushoJunCount)
                                    "sansho" -> formatSanshoSubLabel(entry.shukunCount, entry.kantoCount, entry.ginoCount)
                                    "makuuchi_bouts", "makuuchi_basho" -> entry.makuuchiBashoCount?.takeIf { it > 0 }?.let { "${it}場所" }
                                    "career_bouts", "career_basho" -> entry.careerBashoCount?.takeIf { it > 0 }?.let { "${it}場所" }
                                    else -> null
                                }
                                RecordsLeaderboardRow(
                                    db = db,
                                    rank = rank,
                                    r = r,
                                    metricValue = metricNum,
                                    metricUnit = metricUnit,
                                    subStat = subStat,
                                    cardWidthDp = recCardWidthDp,
                                    position = pos,
                                    outerHorizontalPadding = outerPad,
                                    modifier = itemMod,
                                    onClick = { onOpenRikishi(r.id) }
                                )
                            }
                        if (recCols == 1) {
                            renderLeaderboardItem(rowItems[0], groupedRowPosition(rowIdx, rankedRows.size), recHPad, Modifier)
                        } else {
                            AdaptiveGridRow(
                                rowItems = rowItems,
                                columns = recCols,
                                horizontalSpacing = 8.dp,
                                modifier = Modifier.padding(horizontal = recHPad)
                            ) { rankedItem, itemMod ->
                                renderLeaderboardItem(rankedItem, GroupedRowPosition.Single, 0.dp, itemMod)
                            }
                        }
                    }
                    if (snapItems.size < snapTotal) {
                        item(key = "rec_more_${activeMode}_$dirKey") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 14.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "読み込み中…（${String.format(Locale.US, "%,d", snapItems.size)} / ${String.format(Locale.US, "%,d", snapTotal)}名）",
                                    style = SumoTabularTextStyle,
                                    fontSize = 11.5.sp,
                                    color = SumoColors.MutedText
                                )
                            }
                        }
                    } else if (snapTotal > 0) {
                        item(key = "rec_end_${activeMode}_$dirKey") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 10.dp, bottom = 22.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "全 ${String.format(Locale.US, "%,d", snapTotal)} 名を表示済",
                                    style = SumoTabularTextStyle,
                                    fontSize = 11.sp,
                                    color = SumoColors.MutedText
                                )
                            }
                        }
                    } else {
                        item { Spacer(Modifier.height(20.dp)) }
                    }
                }
                ScrollToTopFab(pageListState)
                }
            }
        }
        }
        }
    }
}

/**
 * Dedicated editorial leaderboard row for RecordsScreen:
 * Left Rank Spine (`LeaderboardRankBadge`) · Compact 4:5 Portrait · Clean Shikona & aligned
 * Rank | Heya / Birthplace metadata · Borderless Right Tabular Hero Metric (`HeroMetricBlock`).
 */
@Composable
private fun RecordsLeaderboardRow(
    db: SumoDatabase,
    rank: Int,
    r: com.grandsumo.app.data.RikishiSummary,
    metricValue: String,
    metricUnit: String,
    subStat: String?,
    cardWidthDp: Dp,
    position: GroupedRowPosition,
    outerHorizontalPadding: Dp,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val nav = LocalSumoNavigator.current
    val fontScale = LocalDensity.current.fontScale
    val compact = cardWidthDp < 355.dp
    val metricDamp = denseFontDamp(fontScale, targetMaxScale = 1.15f, minFloor = 0.56f)
    val stackMetricBelow = cardWidthDp < 315.dp ||
        (fontScale >= 1.15f && cardWidthDp < 350.dp) ||
        (fontScale >= 1.35f && cardWidthDp < 395.dp) ||
        (fontScale >= 1.48f && cardWidthDp < 420.dp)
    val isActive = !r.isRetired && !r.currentRank.isNullOrBlank()
    val cleanName = remember(r.shikona) { cleanShikonaDisplay(r.shikona) }
    val rankLabel = remember(isActive, r.currentRank, r.highestRank) {
        if (isActive) r.currentRank?.trim()?.ifBlank { null }
        else normalizeCompactRankName(r.highestRank)
    }
    val heyaDisplay = remember(r.heyaName) { formatHeyaName(r.heyaName, withSuffix = false, compact = true) }
    val hasHeya = !heyaDisplay.isNullOrBlank() && !r.heyaName.isNullOrBlank()
    val bpDisplay = remember(r.shusshin) { formatBirthplace(r.shusshin, compact = true) }
    val bpKey = remember(bpDisplay) { extractBirthplaceFilterKey(bpDisplay) }
    val baseMetaSp = if (compact) 10.5f else 11f
    val metaLineH = (14f * metricDamp).sp
    val metricAccent = when (rank) {
        1 -> SumoColors.AwardGold
        2 -> SumoColors.Silver
        3 -> SumoColors.Bronze
        else -> SumoColors.Indigo
    }
    val rankSpineWidth = if (rank >= 1000) 36.dp else 32.dp

    GroupedRowSurface(
        position = position,
        horizontalOuterPadding = outerHorizontalPadding,
        dividerStartPadding = 94.dp,
        dividerEndPadding = 12.dp,
        accentBarColor = when (rank) {
            1 -> SumoColors.Gold
            2 -> SumoColors.BorderStrong
            3 -> SumoColors.Bronze.copy(alpha = 0.65f)
            else -> null
        },
        modifier = modifier,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 68.dp)
                .padding(start = 11.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LeaderboardRankBadge(rank = rank, width = rankSpineWidth)
            LocalSumoImage(
                db = db,
                localPath = r.thumbLocalPath ?: r.photoLocalPath ?: r.sumodbPhotoLocalPath,
                contentDescription = cleanName,
                modifier = Modifier
                    .width(40.dp)
                    .height(50.dp)
                    .clip(SumoShapes.Sm)
                    .border(SumoBorders.Hairline, SumoColors.TableBorder, SumoShapes.Sm),
                alignment = Alignment.TopCenter,
                placeholderText = cleanName,
                maxDecodePx = 160
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = cleanName,
                        style = SumoTightTextStyle,
                        fontSize = ((if (compact) 14f else 15f) * denseFontDamp(fontScale, 1.25f, 0.65f)).sp,
                        lineHeight = (18f * denseFontDamp(fontScale, 1.25f, 0.65f)).sp,
                        fontWeight = FontWeight.Bold,
                        color = SumoColors.Heading,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isActive) {
                        Box(
                            modifier = Modifier
                                .clip(SumoShapes.Xs)
                                .background(SumoColors.Indigo)
                                .padding(horizontal = 4.5.dp, vertical = 1.5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "現役",
                                style = SumoTightTextStyle,
                                fontSize = (9f * metricDamp).sp,
                                lineHeight = (10.5f * metricDamp).sp,
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.Gold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                // Uniform single-line aligned columns: fixed-width Rank | Heya (0dp drift across all 12 record modes)
                if (!rankLabel.isNullOrBlank() || hasHeya) {
                    val effMetaScale = (fontScale * metricDamp).coerceIn(1f, 1.15f)
                    val rankColW = ((if (compact && !stackMetricBelow) 72f else 84f) * effMetaScale).dp
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!rankLabel.isNullOrBlank()) {
                            val rSp = when {
                                rankLabel.length >= 9 -> (baseMetaSp - 1.1f)
                                rankLabel.length >= 7 -> (baseMetaSp - 0.6f)
                                else -> baseMetaSp
                            } * metricDamp
                            Text(
                                text = rankLabel,
                                style = SumoTightTextStyle,
                                fontSize = rSp.sp,
                                lineHeight = metaLineH,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isActive) SumoColors.Indigo else SumoColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = if (hasHeya) Modifier.width(rankColW) else Modifier.weight(1f)
                            )
                        } else {
                            Spacer(Modifier.width(rankColW))
                        }
                        if (hasHeya) {
                            Text(
                                text = heyaDisplay!!,
                                style = SumoTightTextStyle,
                                fontSize = (baseMetaSp * metricDamp).sp,
                                lineHeight = metaLineH,
                                fontWeight = FontWeight.Medium,
                                color = SumoColors.Link,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { nav.openHeyaByName(r.heyaName!!) }
                            )
                        }
                    }
                }
                // Dedicated single-line Birthplace (uniform row height, never wraps unevenly)
                if (!bpDisplay.isNullOrBlank()) {
                    Text(
                        text = bpDisplay,
                        style = SumoTightTextStyle,
                        fontSize = ((baseMetaSp - 0.3f) * metricDamp).sp,
                        lineHeight = metaLineH,
                        color = SumoColors.MutedText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (bpKey != null) {
                            Modifier.clickable { nav.openSearchFiltered(null, bpKey, null, null) }
                        } else Modifier
                    )
                }
                if (stackMetricBelow) {
                    val inlineMetric = buildString {
                        append(metricValue).append(metricUnit)
                        if (!subStat.isNullOrBlank()) append(" · ").append(subStat)
                    }
                    Text(
                        text = inlineMetric,
                        style = SumoTabularTextStyle,
                        fontSize = (12.5f * metricDamp).sp,
                        lineHeight = (15f * metricDamp).sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = metricAccent,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (!stackMetricBelow) {
                HeroMetricBlock(
                    value = metricValue,
                    unit = metricUnit,
                    subLabel = subStat,
                    valueColor = metricAccent,
                    valueFontSize = when {
                        metricValue.length >= 6 -> 15.5f
                        compact -> 16.5f
                        else -> 18f
                    },
                    modifier = Modifier.widthIn(min = if (compact) 58.dp else 66.dp)
                )
            }
        }
    }
}
