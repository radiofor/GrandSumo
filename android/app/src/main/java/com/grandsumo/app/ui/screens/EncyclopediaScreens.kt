package com.grandsumo.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import com.grandsumo.app.data.RikishiRankTierEntry
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.TorikumiBout
import com.grandsumo.app.ui.components.BindTabReselectScrollToTop
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.FullscreenLocalImageDialog
import com.grandsumo.app.ui.components.InfoKeyValueRow
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SegmentedTabGrid
import com.grandsumo.app.ui.components.SumoSearchField
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.cleanRecordRaw
import com.grandsumo.app.ui.components.cleanShikonaDisplay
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
import com.grandsumo.app.ui.components.isKinboshiBout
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
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.SumoRankTier
import com.grandsumo.app.ui.theme.resolveSumoRankTier
import com.grandsumo.app.ui.theme.styleForRankTier
import java.text.Collator
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val REKIDAI_MODE_TABS = listOf(0 to "公式 横綱・大関図鑑", 1 to "最高位別 全歴代力士")
private val YUSHO_MAIN_TABS = listOf(0 to "歴代優勝", 1 to "歴代三賞")
private val KIMARITE_SORT_MODES = listOf(
    0 to "図鑑順",
    1 to "頻度順",
    2 to "希少順",
    3 to "五十音順"
)
private val JP_COLLATOR: Collator by lazy {
    Collator.getInstance(Locale.JAPANESE).apply { strength = Collator.SECONDARY }
}

@OptIn(ExperimentalLayoutApi::class)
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
        SumoSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = "技名・かなで検索",
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )

        val catOptions = remember(categories) {
            listOf(-1 to "すべて") + categories.map { (code, name) ->
                code to name.replace("（反則）", "")
            }
        }
        SegmentedTabGrid(
            items = catOptions,
            selected = selectedCat,
            columnsPerRow = if (layout.contentWidthDp >= 780.dp) catOptions.size.coerceAtMost(8) else 4,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
            onSelect = { selectedCat = it }
        )

        // Compact 4-way sort bar (図鑑順 / 頻度順 / 希少順 / 五十音順)
        SegmentedTabGrid(
            items = KIMARITE_SORT_MODES,
            selected = sortMode,
            columnsPerRow = 4,
            useGoldActive = true,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 4.dp),
            onSelect = { sortMode = it }
        )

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
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (hasLoaded && snapFiltered.isEmpty()) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
                            Text("該当する決まり手が見つかりません", fontSize = 13.sp, color = SumoColors.MutedText)
                        }
                    }
                }
                itemsIndexed(kimRows, key = { rowIdx, row -> "krow_${rowIdx}_${row.first().sekitorikunIdx}" }) { _, rowItems ->
                    AdaptiveGridRow(
                        rowItems = rowItems,
                        columns = kimCols,
                        horizontalSpacing = 8.dp,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    ) { k, itemMod ->
                        Row(
                            modifier = itemMod
                                .defaultMinSize(minHeight = 74.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                .clickable { onOpenKimariteDetail(k.sekitorikunIdx) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LocalSumoImage(
                                db = db,
                                localPath = k.thumbLocalPath ?: k.illustActionLocalPath,
                                contentDescription = k.name,
                                modifier = Modifier
                                    .size(54.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(8.dp)),
                                contentScale = ContentScale.Crop,
                                placeholderText = k.name,
                                maxDecodePx = 160,
                                animateGif = false
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FlowRow(
                                        modifier = Modifier.weight(1f).padding(end = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(1.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(k.name, style = SumoTightTextStyle, fontSize = 15.sp, lineHeight = 17.sp, fontWeight = FontWeight.ExtraBold, color = SumoColors.Heading)
                                        Text(k.kana, style = SumoTightTextStyle, fontSize = 10.5.sp, lineHeight = 13.sp, color = SumoColors.MutedText)
                                    }
                                    k.rankPosition?.let { pos ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(5.dp))
                                                .background(if (pos <= 10) SumoColors.GoldSoft else SumoColors.IndigoSoft)
                                                .padding(horizontal = 6.dp, vertical = 2.5.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "出現${pos}位",
                                                style = SumoTightTextStyle,
                                                fontSize = 10.5.sp,
                                                lineHeight = 12.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (pos <= 10) SumoColors.AwardGold else SumoColors.Indigo,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (activeCat == -1) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(Color(0xFFEEF2F8))
                                                .padding(horizontal = 5.dp, vertical = 2.5.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                k.categoryJp.replace("（反則）", ""),
                                                style = SumoTightTextStyle,
                                                fontSize = 10.5.sp,
                                                lineHeight = 12.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = SumoColors.Indigo,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                    val rateText = when {
                                        (activeSort == 2 || (k.officialRatioPct ?: 1.0) <= 0.0) && k.officialCount != null && k.officialRatioPct != null ->
                                            "公式 ${String.format(Locale.US, "%,d", k.officialCount)}回（${k.officialRatioPct}%）"
                                        k.officialRatioPct != null -> "出現率 ${k.officialRatioPct}%"
                                        k.officialCount != null -> "公式 ${String.format(Locale.US, "%,d", k.officialCount)}回"
                                        else -> null
                                    }
                                    if (rateText != null) {
                                        Text(
                                            rateText,
                                            style = SumoTightTextStyle,
                                            fontSize = 11.sp,
                                            lineHeight = 13.sp,
                                            color = SumoColors.MutedText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 12.dp)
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
@OptIn(ExperimentalLayoutApi::class)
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
                    Text("決まり手データが見つかりません", fontSize = 13.sp, color = SumoColors.MutedText)
                } else {
                    CircularProgressIndicator(color = SumoColors.Indigo)
                }
            }
            return
        }

        val kimDetailCaptureTarget = rememberLazyCaptureTarget(
            listState = listState,
            title = "決まり手_${k.name}",
            itemCount = recentBouts.size,
            alwaysFull = true
        )
        val kimReloadTick = LocalImageReloadTick.current
        val hasKimPhoto = remember(k.photoLocalPath, kimReloadTick) {
            !k.photoLocalPath.isNullOrBlank() && (db.hasImageSync(k.photoLocalPath) || !db.isImageFileCached(k.photoLocalPath))
        }
        val hasKimIllust = remember(k.illustActionLocalPath, kimReloadTick) {
            !k.illustActionLocalPath.isNullOrBlank() && (db.hasImageSync(k.illustActionLocalPath) || !db.isImageFileCached(k.illustActionLocalPath))
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(modifier = Modifier.widthIn(max = 920.dp).fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().captureViewport(kimDetailCaptureTarget),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Visual showcase (photo + animated GIF, both fullscreen tappable when present on disk!)
                if (hasKimPhoto || hasKimIllust) {
                    item {
                        val bothMedia = hasKimPhoto && hasKimIllust
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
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
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(SumoColors.CardBg)
                                        .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                        .clickable { fullscreenPhoto = k.photoLocalPath!! to "${k.name}（写真）" }
                                        .padding(8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    LocalSumoImage(
                                        db = db,
                                        localPath = k.photoLocalPath,
                                        contentDescription = k.name,
                                        modifier = Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(8.dp)),
                                        contentScale = ContentScale.Fit,
                                        maxDecodePx = 800
                                    )
                                    Text(
                                        "公式写真（拡大）",
                                        style = SumoTightTextStyle,
                                        fontSize = 10.sp,
                                        lineHeight = 13.sp,
                                        color = SumoColors.MutedText,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 5.dp)
                                    )
                                }
                            }
                            if (hasKimIllust) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(SumoColors.CardBg)
                                        .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                        .clickable { fullscreenPhoto = k.illustActionLocalPath!! to "${k.name}（関取くん図解）" }
                                        .padding(8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    LocalSumoImage(
                                        db = db,
                                        localPath = k.illustActionLocalPath,
                                        contentDescription = "関取くん図解",
                                        modifier = Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(8.dp)),
                                        contentScale = ContentScale.Fit,
                                        maxDecodePx = 800
                                    )
                                    Text(
                                        "図解アニメ（拡大）",
                                        style = SumoTightTextStyle,
                                        fontSize = 10.sp,
                                        lineHeight = 13.sp,
                                        color = SumoColors.MutedText,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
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
                                .padding(horizontal = 12.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.Indigo)
                                .padding(vertical = 11.dp, horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            KimariteStatBadge("出現順位", k.rankPosition?.let { "${it}位" } ?: "—", Modifier.weight(1f))
                            Box(Modifier.width(0.6.dp).height(26.dp).background(Color.White.copy(alpha = 0.16f)))
                            KimariteStatBadge("公式回数", k.officialCount?.let { "${String.format(Locale.US, "%,d", it)}回" } ?: "—", Modifier.weight(1f))
                            Box(Modifier.width(0.6.dp).height(26.dp).background(Color.White.copy(alpha = 0.16f)))
                            KimariteStatBadge("出現割合", k.officialRatioPct?.let { "${it}%" } ?: "—", Modifier.weight(1f))
                        }
                    }
                }

                if (!k.descriptionJp.isNullOrBlank()) {
                    item {
                        SectionBanner("解説")
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                .padding(14.dp)
                        ) {
                            Text(k.descriptionJp, fontSize = 14.sp, lineHeight = 22.sp, color = SumoColors.Heading)
                        }
                    }
                }

                if (leaders.isNotEmpty()) {
                    item { SectionBanner("${k.name}の多い力士（公式集計）", "${leaders.size}名") }
                    itemsIndexed(leaders, key = { idx, ld -> "ld_${ld.sortOrder}_${ld.shikona}_$idx" }) { _, ld ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .defaultMinSize(minHeight = 68.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(SumoColors.CardBg)
                                .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                                .let { m -> if (ld.rikishiId != null) m.clickable { onOpenRikishi(ld.rikishiId) } else m }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LocalSumoImage(
                                db = db,
                                localPath = ld.thumbLocalPath,
                                contentDescription = ld.shikona,
                                modifier = Modifier
                                    .width(40.dp)
                                    .height(50.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(7.dp)),
                                contentScale = ContentScale.Crop,
                                alignment = Alignment.TopCenter,
                                placeholderText = ld.shikona
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    FlowRow(
                                        modifier = Modifier.weight(1f),
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "${ld.sortOrder}. ${ld.shikona}",
                                            style = SumoTightTextStyle,
                                            fontSize = 14.sp,
                                            lineHeight = 17.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (ld.rikishiId != null) SumoColors.Link else SumoColors.Heading,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (!ld.rankLabel.isNullOrBlank()) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(SumoColors.ChipBg)
                                                    .padding(horizontal = 4.5.dp, vertical = 1.5.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    ld.rankLabel,
                                                    style = SumoTightTextStyle,
                                                    fontSize = 10.sp,
                                                    lineHeight = 12.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = SumoColors.MutedText,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(SumoColors.IndigoSoft)
                                            .padding(horizontal = 6.dp, vertical = 2.5.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            "${ld.winCount}回",
                                            style = SumoTightTextStyle,
                                            fontSize = 12.sp,
                                            lineHeight = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SumoColors.Indigo,
                                            maxLines = 1,
                                            softWrap = false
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
                            if (ld.rikishiId != null) {
                                ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 11.dp)
                            }
                        }
                    }
                }

                if (rares.isNotEmpty()) {
                    item { SectionBanner("${k.name}で勝った力士（珍手記録）", "${rares.size}件") }
                    itemsIndexed(rares, key = { idx, rw -> "rw_${rw.boutDateRaw}_${rw.shikonaAtBout}_$idx" }) { _, rw ->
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
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .defaultMinSize(minHeight = 46.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(SumoColors.CardBg)
                                .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                rw.boutDateRaw,
                                style = SumoTightTextStyle,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = if (rw.bashoId != null && rw.day != null) SumoColors.Link else SumoColors.MutedText,
                                modifier = Modifier
                                    .widthIn(min = 124.dp, max = 176.dp)
                                    .let { m ->
                                        if (rw.bashoId != null && rw.day != null) m.clickable { onOpenTorikumi(rw.bashoId, rw.day, inferredDiv) } else m
                                    }
                            )
                            Text(
                                "${rw.rankAtBout ?: ""} ${rw.shikonaAtBout}".trim(),
                                style = SumoTightTextStyle,
                                fontSize = 13.sp,
                                lineHeight = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (rw.rikishiId != null) SumoColors.Link else SumoColors.Heading,
                                modifier = Modifier
                                    .weight(1f)
                                    .let { m -> if (rw.rikishiId != null) m.clickable { onOpenRikishi(rw.rikishiId) } else m }
                            )
                        }
                    }
                }

                if (recentBouts.isNotEmpty()) {
                    item { SectionBanner("最近の幕内・十両取組例", "${recentBouts.size}番") }
                    items(recentBouts, key = { it.id }) { b ->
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
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .defaultMinSize(minHeight = 52.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(SumoColors.CardBg)
                                .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .widthIn(min = 86.dp)
                                    .clickable {
                                        onOpenTorikumi(b.bashoId, if (b.isPlayoff) 16 else b.day, b.divisionCode)
                                    },
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    formatBashoIdJp(b.bashoId),
                                    style = SumoTightTextStyle,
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
                                    lineHeight = 12.sp,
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
                                    winnerName.substringBefore(" "),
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
                                    loserName.substringBefore(" "),
                                    style = SumoTightTextStyle,
                                    fontSize = 13.5.sp,
                                    lineHeight = 16.sp,
                                    color = if (loserId > 0) SumoColors.Link else SumoColors.Text,
                                    modifier = Modifier.clickable(enabled = loserId > 0) { onOpenRikishi(loserId) }
                                )
                            }
                            if (winnerId > 0 && loserId > 0) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(SumoColors.IndigoSoft)
                                        .clickable { nav.openOpponent(winnerId, loserId) }
                                        .padding(horizontal = 7.dp, vertical = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "対戦",
                                        style = SumoTightTextStyle,
                                        fontSize = 10.sp,
                                        lineHeight = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SumoColors.Indigo,
                                        maxLines = 1,
                                        softWrap = false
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

    fullscreenPhoto?.let { (path, title) ->
        FullscreenLocalImageDialog(db = db, localPath = path, title = title) {
            fullscreenPhoto = null
        }
    }
}

@Composable
private fun KimariteStatBadge(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            label,
            style = SumoTightTextStyle,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            color = Color.White.copy(alpha = 0.72f),
            maxLines = 1,
            softWrap = false
        )
        Text(
            value,
            style = SumoTightTextStyle,
            fontSize = 16.sp,
            lineHeight = 18.sp,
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
    var mainMode by rememberSaveable { mutableIntStateOf(0) }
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

    val rankTiers = remember {
        listOf(
            1 to "横綱", 2 to "大関", 3 to "関脇", 4 to "小結", 5 to "前頭",
            6 to "十両", 7 to "幕下", 8 to "三段目", 9 to "序二段", 10 to "序ノ口"
        )
    }
    var selectedTier by rememberSaveable { mutableIntStateOf(1) }
    var tierQuery by rememberSaveable { mutableStateOf("") }
    var debouncedTierQuery by remember { mutableStateOf(tierQuery) }
    val initialTierList = remember {
        if (tierQuery.isNotBlank()) null else db.peekRikishiByHighestRankTier(selectedTier)
    }
    var tierByKey by remember {
        mutableStateOf<Map<Int, List<RikishiRankTierEntry>>>(if (initialTierList != null) mapOf(selectedTier to initialTierList) else emptyMap())
    }
    var activeTierKey by remember { mutableStateOf(if (initialTierList != null) selectedTier else null) }
    val nav = LocalSumoNavigator.current

    LaunchedEffect(tierQuery) {
        if (tierQuery.isEmpty()) debouncedTierQuery = ""
        else {
            delay(120)
            debouncedTierQuery = tierQuery
        }
    }
    LaunchedEffect(roleType, dataRevision) {
        val loaded = db.peekRekidaiList(roleType) ?: db.getRekidaiList(roleType)
        officialByRole = officialByRole + (roleType to loaded)
        activeOfficialRole = roleType
        if (roleType == "yokozuna") yokozunaCount = loaded.size
        else if (roleType == "ozeki") ozekiCount = loaded.size
    }
    // Quietly pre-warm 歴代大関 + lower-division tiers 7..10 in background as soon as RekidaiScreen opens
    // (Tiers 1..6 横綱..十両 are already served in <1ms from in-memory RikishiSearchIndex!)
    LaunchedEffect(dataRevision) {
        val oz = db.peekRekidaiList("ozeki") ?: runCatching { db.getRekidaiList("ozeki") }.getOrNull()
        if (oz != null) ozekiCount = oz.size
        if (db.peekRikishiByHighestRankTier(7) == null) {
            runCatching { db.getRikishiByHighestRankTier(7) }
        }
    }
    // Single-pass load + filter (eliminates 2-hop LaunchedEffect bounce so tier switches render immediately)
    LaunchedEffect(mainMode, selectedTier, debouncedTierQuery, dataRevision) {
        if (mainMode != 1) return@LaunchedEffect
        val loaded = db.peekRikishiByHighestRankTier(selectedTier)
            ?: db.getRikishiByHighestRankTier(selectedTier)
        val q = debouncedTierQuery.trim()
        val filtered = if (q.isEmpty()) {
            loaded
        } else {
            withContext(Dispatchers.Default) {
                val qNoSuffix = q.removeSuffix("部屋")
                loaded.filter {
                    it.summary.shikona.contains(q, ignoreCase = true) ||
                        (it.summary.shikonaKana?.contains(q, ignoreCase = true) == true) ||
                        (qNoSuffix.isNotEmpty() && it.summary.heyaName?.contains(qNoSuffix, ignoreCase = true) == true) ||
                        (it.summary.shusshin?.contains(q, ignoreCase = true) == true)
                }
            }
        }
        val keepPrev = activeTierKey?.takeIf { it != selectedTier }
        tierByKey = buildMap(2) {
            if (keepPrev != null) tierByKey[keepPrev]?.let { put(keepPrev, it) }
            put(selectedTier, filtered)
        }
        activeTierKey = selectedTier
    }

    val layout = LocalSumoWindowLayout.current
    val rekCols = layout.listColumns
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(
            title = "歴代力士・横綱大関",
            onBack = onBack
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(modifier = Modifier.widthIn(max = 1140.dp).fillMaxSize()) {
        SegmentedTabGrid(
            items = REKIDAI_MODE_TABS,
            selected = mainMode,
            columnsPerRow = 2,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 7.dp, bottom = 4.dp),
            onSelect = { mainMode = it }
        )

        AnimatedContent(
            targetState = mainMode,
            transitionSpec = { sumoOpaqueCrossfade(185) },
            modifier = Modifier.weight(1f),
            label = "rekidaiMainMode"
        ) { activeMainMode ->
        if (activeMainMode == 0) {
            Column(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
            val yokoLabel = if (yokozunaCount > 0) "歴代横綱（${yokozunaCount}代）" else "歴代横綱"
            val ozekiLabel = if (ozekiCount > 0) "歴代大関（${ozekiCount}名）" else "歴代大関（昭和以降）"
            SegmentedTabGrid(
                items = listOf("yokozuna" to yokoLabel, "ozeki" to ozekiLabel),
                selected = roleType,
                columnsPerRow = 2,
                useGoldActive = true,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 5.dp),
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
                LazyColumn(state = pageListState, modifier = Modifier.fillMaxSize().captureViewport(officialCaptureTarget), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(
                        items = officialRows,
                        key = { row -> row.first().profileId },
                        contentType = { "official_row_$rekCols" }
                    ) { rowItems ->
                        AdaptiveGridRow(
                            rowItems = rowItems,
                            columns = rekCols,
                            horizontalSpacing = 8.dp,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        ) { item, itemMod ->
                        val style = if (item.roleType == "yokozuna") yokoStyle else ozekiStyle
                        val compactTenure = remember(item.tenureRaw) { formatCompactTenureJp(item.tenureRaw) }

                        Row(
                            modifier = itemMod
                                .defaultMinSize(minHeight = 82.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, style.cardBorderColor.copy(alpha = 0.65f), RoundedCornerShape(11.dp))
                                .clickable { selected = item }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LocalSumoImage(
                                db = db,
                                localPath = item.thumbLocalPath ?: item.photoLocalPath,
                                contentDescription = item.shikona,
                                modifier = Modifier
                                    .width(48.dp)
                                    .height(60.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .border(1.dp, style.portraitBorderColor, RoundedCornerShape(7.dp)),
                                contentScale = ContentScale.Crop,
                                alignment = Alignment.TopCenter,
                                placeholderText = item.shikona
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                // Row 1: Rank/Generation badge + Shikona on left, Yusho pill on top-right
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f).padding(end = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (!item.generationLabel.isNullOrBlank()) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(style.spineBgTop)
                                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = item.generationLabel,
                                                    style = SumoTightTextStyle,
                                                    fontSize = 10.sp,
                                                    lineHeight = 12.sp,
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
                                            fontSize = 15.sp,
                                            lineHeight = 17.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SumoColors.Heading,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                    }
                                    val yusho = item.yushoMakuuchi ?: 0
                                    if (yusho > 0) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(5.dp))
                                                .background(SumoColors.GoldSoft)
                                                .border(0.6.dp, SumoColors.Gold.copy(alpha = 0.7f), RoundedCornerShape(5.dp))
                                                .padding(horizontal = 6.dp, vertical = 2.5.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "優勝${yusho}回",
                                                style = SumoTightTextStyle,
                                                fontSize = 11.sp,
                                                lineHeight = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = SumoColors.AwardGold,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                                // Row 2: Stable + Birthplace
                                EncyclopediaClickableMeta(
                                    heyaName = item.heyaName,
                                    shusshin = item.shusshin,
                                    extra = null,
                                    withHeyaSuffix = false
                                )
                                // Row 3: Dedicated Tenure line (omit if unavailable)
                                if (!compactTenure.isNullOrBlank()) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(3.dp))
                                                .background(SumoColors.ChipBg)
                                                .padding(horizontal = 4.dp, vertical = 1.5.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "在位",
                                                style = SumoTightTextStyle,
                                                fontSize = 10.sp,
                                                lineHeight = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = SumoColors.MutedText,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                        Text(
                                            text = compactTenure,
                                            style = SumoTightTextStyle,
                                            fontSize = 11.sp,
                                            color = SumoColors.MutedText,
                                            lineHeight = 14.sp,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
                                        )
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
        } else {
            Column(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
            SegmentedTabGrid(
                items = rankTiers,
                selected = selectedTier,
                columnsPerRow = if (layout.contentWidthDp >= 780.dp) 10 else 5,
                useGoldActive = true,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
                onSelect = { selectedTier = it }
            )
            SumoSearchField(
                value = tierQuery,
                onValueChange = { tierQuery = it },
                placeholder = "四股名・部屋・出身地で絞り込み",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
            )
            AnimatedContent(
                targetState = activeTierKey,
                transitionSpec = { sumoOpaqueCrossfade(185) },
                modifier = Modifier.weight(1f),
                label = "rekidaiTier"
            ) { activeTier ->
                val snapList = activeTier?.let { tierByKey[it] }
                if (activeTier == null || snapList == null) {
                    Box(Modifier.fillMaxSize().background(SumoColors.Page))
                } else {
                val tierLabel = rankTiers.firstOrNull { it.first == activeTier }?.second ?: ""
                val tierRows = remember(snapList, rekCols) { snapList.chunked(rekCols) }
                val pageListState = rememberLazyListState()
                val tierCaptureTarget = rememberLazyCaptureTarget(
                    listState = pageListState,
                    title = "歴代力士_$tierLabel",
                    itemCount = snapList.size,
                    alwaysFull = false,
                    largeListThreshold = 20,
                    maxSelectableCount = 150,
                    countUnit = "名",
                    countPresets = LongCaptureController.DEFAULT_COUNT_PRESETS,
                    defaultCount = 50,
                    headerItemCount = 1,
                    itemsPerRow = rekCols
                )
                Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
                    LazyColumn(state = pageListState, modifier = Modifier.fillMaxSize().captureViewport(tierCaptureTarget), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        item { SectionBanner("最高位「$tierLabel」歴代力士", "${snapList.size}名") }
                        if (snapList.isEmpty()) {
                            item {
                                Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
                                    Text("該当する力士が見つかりません", fontSize = 13.sp, color = SumoColors.MutedText)
                                }
                            }
                        }
                        items(
                            items = tierRows,
                            key = { row -> row.first().summary.id },
                            contentType = { "tier_row_$rekCols" }
                        ) { rowItems ->
                            AdaptiveGridRow(
                                rowItems = rowItems,
                                columns = rekCols,
                                horizontalSpacing = 8.dp,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            ) { entry, itemMod ->
                                val r = entry.summary
                                val stat = buildString {
                                    r.makuuchiWins?.let { if (it > 0) append("幕内${it}勝") }
                                    if (isEmpty()) r.careerWins?.let { if (it > 0) append("通算${it}勝") }
                                }.ifBlank { null }
                                RikishiSummaryRow(
                                    db = db,
                                    r = r,
                                    trailingStat = stat,
                                    highlightStatAsGold = false,
                                    suppressFallbackStat = true,
                                    hideRankChip = activeTier <= 4,
                                    modifier = itemMod,
                                    useOuterHorizontalPadding = false
                                ) { onOpenRikishi(r.id) }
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
        }
    }

    val sel = selected
    if (sel != null) {
        AlertDialog(
            onDismissRequest = { selected = null },
            containerColor = SumoColors.Page,
            title = {
                Text(
                    "${sel.generationLabel ?: ""} ${sel.shikona}".trim(),
                    fontWeight = FontWeight.Bold,
                    color = SumoColors.Heading
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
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
                                .clip(RoundedCornerShape(8.dp))
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(8.dp))
                                .clickable { fullscreenPhoto = sel.photoLocalPath!! to sel.shikona },
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                            maxDecodePx = 640
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    InfoKeyValueRow("かな", sel.shikonaKana, outerHorizontalPadding = 0.dp, keyWidth = 68.dp)
                    InfoKeyValueRow(
                        "本名",
                        remember(sel.realName) { formatArrowChainNoSplit(sel.realName) },
                        outerHorizontalPadding = 0.dp,
                        keyWidth = 68.dp,
                        collapsibleMaxLines = 2
                    )
                    InfoKeyValueRow(
                        "部屋",
                        remember(sel.heyaName) { formatArrowChainNoSplit(formatHeyaName(sel.heyaName)) },
                        onClick = sel.heyaName?.ifBlank { null }?.let { h ->
                            {
                                selected = null
                                nav.openHeyaByName(h)
                            }
                        },
                        outerHorizontalPadding = 0.dp,
                        keyWidth = 68.dp,
                        collapsibleMaxLines = 2
                    )
                    val formattedTenureLines = remember(sel.tenureRaw) {
                        sel.tenureRaw?.trim()?.ifBlank { null }
                            ?.split(TENURE_SPACE_REGEX)
                            ?.filter { it.isNotBlank() }
                            ?.joinToString("\n")
                    }
                    InfoKeyValueRow(
                        "在位",
                        formattedTenureLines,
                        outerHorizontalPadding = 0.dp,
                        keyWidth = 68.dp,
                        collapsibleMaxLines = 3
                    )
                    val selBp = formatBirthplace(sel.shusshin)
                    val selBpKey = extractBirthplaceFilterKey(selBp)
                    InfoKeyValueRow(
                        "出身地",
                        remember(selBp) { formatArrowChainNoSplit(selBp) },
                        onClick = selBpKey?.let { key ->
                            {
                                selected = null
                                nav.openSearchFiltered(null, key, null, null)
                            }
                        },
                        outerHorizontalPadding = 0.dp,
                        keyWidth = 68.dp,
                        collapsibleMaxLines = 2
                    )
                    InfoKeyValueRow("生年月日", formatBirthDateJp(sel.birthDateRaw, null), outerHorizontalPadding = 0.dp, keyWidth = 68.dp)
                    val hw = listOfNotNull(
                        sel.heightCm?.takeIf { it > 0 }?.let { String.format(Locale.US, "%.1fcm", it) },
                        sel.weightKg?.takeIf { it > 0 }?.let { String.format(Locale.US, "%.1fkg", it) }
                    ).joinToString(" ／ ").ifBlank { null }
                    InfoKeyValueRow("身長・体重", hw, outerHorizontalPadding = 0.dp, keyWidth = 68.dp)
                    InfoKeyValueRow("得意技", sel.tokuiwaza, outerHorizontalPadding = 0.dp, keyWidth = 68.dp)
                    InfoKeyValueRow("幕内優勝", sel.yushoMakuuchi?.takeIf { it > 0 }?.let { "${it}回" }, outerHorizontalPadding = 0.dp, keyWidth = 68.dp)
                    InfoKeyValueRow("生涯戦歴", remember(sel.careerRecordRaw) { formatRecordLineNoSplit(sel.careerRecordRaw) }, outerHorizontalPadding = 0.dp, keyWidth = 68.dp)
                    InfoKeyValueRow(
                        "幕内戦歴",
                        remember(sel.makuuchiRecordRaw) { formatRecordLineNoSplit(sel.makuuchiRecordRaw) },
                        outerHorizontalPadding = 0.dp,
                        keyWidth = 68.dp,
                        collapsibleMaxLines = 3
                    )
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
                    InfoKeyValueRow(
                        "初土俵",
                        sel.debutRaw,
                        onClick = debutBid?.let { bid ->
                            {
                                selected = null
                                nav.openBanzuke(bid)
                            }
                        },
                        outerHorizontalPadding = 0.dp,
                        keyWidth = 68.dp
                    )
                    InfoKeyValueRow(
                        "引退",
                        sel.intaiRaw,
                        onClick = intaiBid?.let { bid ->
                            {
                                selected = null
                                nav.openBanzuke(bid)
                            }
                        },
                        outerHorizontalPadding = 0.dp,
                        keyWidth = 68.dp
                    )
                }
            },
            confirmButton = {
                Row {
                    if (sel.linkedRikishiId != null) {
                        TextButton(onClick = {
                            val rid = sel.linkedRikishiId
                            selected = null
                            onOpenRikishi(rid)
                        }) { Text("力士情報へ", fontWeight = FontWeight.Bold, color = SumoColors.Link) }
                    }
                    TextButton(onClick = { selected = null }) { Text("閉じる", fontWeight = FontWeight.Bold, color = SumoColors.Indigo) }
                }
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
        val yushoCols = yushoLayout.listColumns
        // 6-column dense cards (全段優勝 & 歴代三賞) need >= 364dp per card so wait until 760dp before 2-column split
        val denseCols = if (yushoLayout.contentWidthDp >= 760.dp) 2 else 1
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(modifier = Modifier.widthIn(max = if (yushoCols > 1) 1140.dp else 980.dp).fillMaxSize()) {
        SumoSearchField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = "力士名・場所名で絞り込み",
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )

        SegmentedTabGrid(
            items = YUSHO_MAIN_TABS,
            selected = tab,
            columnsPerRow = 2,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
            onSelect = { tab = it }
        )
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
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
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
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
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
                Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page))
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
            val rawFontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            val divBadgeScale = rawFontScale.coerceIn(1f, 1.18f)
            val textDamp = if (rawFontScale > 1.18f) (1.18f / rawFontScale).coerceIn(0.84f, 1f) else 1f
            // Compute actual per-card width for 6-column dense tables (全段優勝 & 歴代三賞)
            val denseContainerMax = if (yushoCols > 1) 1140.dp else 980.dp
            val denseContainerW = yushoLayout.contentWidthDp.coerceAtMost(denseContainerMax)
            val denseCardWidthDp = if (denseCols > 1) {
                (denseContainerW - 24.dp - 8.dp * (denseCols - 1)) / denseCols
            } else {
                denseContainerW - 24.dp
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
                            "各段優勝一覧（全${snapGroupedYusho.size}場所）",
                            "成績タップで取組"
                        )
                    }
                    if (snapGroupedYusho.isEmpty()) {
                        item {
                            Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
                                Text("該当する優勝記録が見つかりません", fontSize = 13.sp, color = SumoColors.MutedText)
                            }
                        }
                    }
                    items(groupedYushoRows, key = { row -> row.first().key }) { rowItems ->
                        AdaptiveGridRow(
                            rowItems = rowItems,
                            columns = denseCols,
                            horizontalSpacing = 8.dp,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        ) { entry, itemMod ->
                        val (bashoId, rows) = entry
                        val label = rows.firstOrNull()?.bashoLabel ?: formatBashoIdJp(bashoId)
                        Column(
                            modifier = itemMod
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenBanzuke(bashoId) },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(label, style = SumoTightTextStyle, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, color = SumoColors.Indigo)
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("番付", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText)
                                    ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 10.dp)
                                }
                            }
                            val cardHasPlayoff = remember(rows) { rows.any { it.hasPlayoff } }
                            rows.forEach { y ->
                                val divBg = when (y.divisionCode) {
                                    1 -> SumoColors.GoldSoft
                                    2 -> SumoColors.IndigoSoft
                                    else -> Color(0xFFF2F4F7)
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
                                            .clip(RoundedCornerShape(4.dp))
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
                                        style = SumoTightTextStyle,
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
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(Color(0xFFF0F5FD))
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
                            "${DivisionNames.nameOf(activeDiv)} 歴代優勝（${snapSingleYusho.size}件）",
                            "成績タップで取組"
                        )
                    }
                    if (snapSingleYusho.isEmpty()) {
                        item {
                            Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
                                Text("該当する優勝記録が見つかりません", fontSize = 13.sp, color = SumoColors.MutedText)
                            }
                        }
                    } else {
                    itemsIndexed(singleYushoRows, key = { idx, row -> val y = row.first(); "sy_${y.bashoId}_${y.divisionCode}_${y.rikishiId ?: y.shikona}_$idx" }) { _, rowItems ->
                        AdaptiveGridRow(
                            rowItems = rowItems,
                            columns = yushoCols,
                            horizontalSpacing = 8.dp,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        ) { y, itemMod ->
                        val isZensho = remember(y.recordRaw) {
                            !y.recordRaw.isNullOrBlank() && ZENSHO_YUSHO_REGEX.matches(y.recordRaw.trim())
                        }
                        val runnerUps = if (activeDiv == 1) snap.makuuchiRunnerUps[y.bashoId].orEmpty() else emptyList()
                        Column(
                            modifier = itemMod
                                .defaultMinSize(minHeight = 76.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(
                                    width = if (isZensho) 0.9.dp else 0.8.dp,
                                    color = if (isZensho) SumoColors.Gold.copy(alpha = 0.55f) else SumoColors.TableBorder,
                                    shape = RoundedCornerShape(12.dp)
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
                                    .width(46.dp)
                                    .height(58.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(
                                        width = if (isZensho) 1.dp else 0.5.dp,
                                        color = if (isZensho) SumoColors.Gold.copy(alpha = 0.80f) else SumoColors.TableBorder,
                                        shape = RoundedCornerShape(8.dp)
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
                                // Line 1: Fixed-width Basho pill + aligned Rank
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .widthIn(min = (72f * divBadgeScale).dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(SumoColors.IndigoSoft)
                                            .clickable { onOpenBanzuke(y.bashoId) }
                                            .padding(horizontal = 4.dp, vertical = 2.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = y.bashoLabel,
                                            style = SumoTightTextStyle,
                                            fontSize = (10.8f * textDamp).sp,
                                            lineHeight = (13f * textDamp).sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SumoColors.Indigo,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                    if (!y.rankJp.isNullOrBlank()) {
                                        val sRankSp = if (y.rankJp.length >= 5) 9.5f else 11f
                                        Text(
                                            text = y.rankJp,
                                            style = SumoTightTextStyle,
                                            fontSize = (sRankSp * textDamp).sp,
                                            lineHeight = ((sRankSp + 2f) * textDamp).sp,
                                            fontWeight = FontWeight.Medium,
                                            color = SumoColors.MutedText,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                                // Line 2: Aligned Shikona + fixed right-aligned Count column
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .let { m -> if (y.rikishiId != null) m.clickable { onOpenRikishi(y.rikishiId) } else m },
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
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
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (activeDiv <= 2 || !y.countNote.isNullOrBlank()) {
                                        Text(
                                            text = y.countNote.orEmpty(),
                                            style = SumoTightTextStyle,
                                            fontSize = (11f * textDamp).sp,
                                            lineHeight = (13.5f * textDamp).sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = SumoColors.AwardGold,
                                            textAlign = TextAlign.End,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.width((42f * divBadgeScale).dp)
                                        )
                                    }
                                }
                                // Line 3: Uniform-width Clickable Stable pill + Clickable Birthplace
                                EncyclopediaClickableMeta(
                                    heyaName = y.heyaName,
                                    shusshin = y.shusshin,
                                    extra = null,
                                    withHeyaSuffix = false,
                                    heyaFixedWidth = (54f * divBadgeScale).dp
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
                                Spacer(Modifier.width((90f * divBadgeScale).dp))
                            }
                        }
                        if (runnerUps.isNotEmpty()) {
                            val isDo = runnerUps.any { it.isPlayoffTie }
                            HorizontalDivider(color = SumoColors.TableBorder.copy(alpha = 0.7f), thickness = 0.5.dp)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width((44f * divBadgeScale).dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(if (isDo) SumoColors.CrimsonSoft else SumoColors.IndigoSoft)
                                        .border(
                                            0.5.dp,
                                            if (isDo) SumoColors.Crimson.copy(alpha = 0.45f) else SumoColors.Indigo.copy(alpha = 0.28f),
                                            RoundedCornerShape(4.dp)
                                        )
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (isDo) "同点" else "準優勝",
                                        style = SumoTightTextStyle,
                                        fontSize = 9.5.sp,
                                        lineHeight = 11.sp,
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
                                        val ruName = remember(ru.shikona) { cleanShikonaDisplay(ru.shikona).substringBefore(" ") }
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
                                            style = SumoTightTextStyle,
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
                            if (isUnfilteredSansho) {
                                "三賞力士一覧（全${snapGroupedSansho.size}場所・1947年〜）"
                            } else {
                                "三賞力士一覧（${snapGroupedSansho.size}場所）"
                            },
                            "成績タップで取組"
                        )
                    }
                    if (snapGroupedSansho.isEmpty()) {
                        item {
                            Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
                                Text("該当する三賞記録が見つかりません", fontSize = 13.sp, color = SumoColors.MutedText)
                            }
                        }
                    }
                    items(groupedSanshoRows, key = { row -> row.first().key }) { rowItems ->
                        AdaptiveGridRow(
                            rowItems = rowItems,
                            columns = denseCols,
                            horizontalSpacing = 8.dp,
                            modifier = Modifier.padding(horizontal = 12.dp)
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
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenBanzuke(bashoId) },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(label, style = SumoTightTextStyle, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, color = SumoColors.Indigo)
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("番付", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText)
                                    ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 10.dp)
                                }
                            }
                            awardGroups.forEachIndexed { idx, (awardLabel, accent, groupRows) ->
                                if (idx > 0) {
                                    HorizontalDivider(
                                        color = SumoColors.TableBorder.copy(alpha = 0.65f),
                                        thickness = 0.6.dp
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
    val damp = if (rawFontScale > maxScale) (maxScale / rawFontScale).coerceIn(0.68f, 1f) else 1f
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
    val radius = if (compact) 4.dp else 6.dp
    val shape = RoundedCornerShape(radius)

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
                        .border(0.6.dp, SumoColors.Crimson.copy(alpha = 0.50f), shape)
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
                        .border(if (isZensho) 0.9.dp else 0.6.dp, recBorder, shape)
                        .padding(horizontal = if (compact) 3.dp else 6.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = recordRaw,
                        style = SumoTightTextStyle,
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
                    .border(if (isZensho) 0.9.dp else 0.6.dp, recBorder, shape)
                    .let { m -> if (onClick != null) m.clickable(onClick = onClick) else m }
                    .padding(horizontal = if (compact) 3.dp else 6.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = recordRaw,
                    style = SumoTightTextStyle,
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EncyclopediaClickableMeta(
    heyaName: String?,
    shusshin: String?,
    extra: String?,
    withHeyaSuffix: Boolean,
    heyaFixedWidth: androidx.compose.ui.unit.Dp? = null
) {
    val nav = LocalSumoNavigator.current
    val heyaDisplay = formatHeyaName(heyaName, withSuffix = withHeyaSuffix, compact = true)
    val bpDisplay = formatBirthplace(shusshin, compact = true)
    val bpKey = extractBirthplaceFilterKey(bpDisplay)
    val parts = buildList<Pair<String, (() -> Unit)?>> {
        if (!heyaDisplay.isNullOrBlank() && !heyaName.isNullOrBlank()) {
            add(heyaDisplay to { nav.openHeyaByName(heyaName) })
        }
        if (!bpDisplay.isNullOrBlank()) {
            add(bpDisplay to bpKey?.let { key -> { nav.openSearchFiltered(null, key, null, null) } })
        }
        if (!extra.isNullOrBlank()) add(extra to null)
    }
    if (parts.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        if (heyaFixedWidth != null && heyaDisplay.isNullOrBlank()) {
            Spacer(Modifier.width(heyaFixedWidth))
        }
        parts.forEachIndexed { idx, (txt, action) ->
            val isPill = idx == 0 && !heyaDisplay.isNullOrBlank()
            if (isPill) {
                Box(
                    modifier = Modifier
                        .let { m -> if (heyaFixedWidth != null) m.width(heyaFixedWidth) else m }
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xFFF0F5FD))
                        .let { m -> if (action != null) m.clickable(onClick = action) else m }
                        .padding(horizontal = if (heyaFixedWidth != null) 3.dp else 5.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = txt,
                        style = SumoTightTextStyle,
                        fontSize = 10.5.sp,
                        lineHeight = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (action != null) SumoColors.Link else SumoColors.MutedText,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Text(
                    text = txt,
                    style = SumoTightTextStyle,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    color = if (action != null) SumoColors.Link else SumoColors.MutedText,
                    modifier = Modifier
                        .padding(vertical = 1.dp)
                        .let { m -> if (action != null) m.clickable(onClick = action) else m }
                )
            }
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
    if (finalStints.size >= 2) {
        return finalStints.joinToString("\u2060・") { joinCharsNoBreak(it) }
    }
    // Single-stint row: keep start/end dates atomic and allow break cleanly AFTER "～" if ever needed
    val single = finalStints[0]
    val tildeIdx = single.indexOf('～')
    return if (tildeIdx > 0) {
        val left = joinCharsNoBreak(single.substring(0, tildeIdx))
        val right = joinCharsNoBreak(single.substring(tildeIdx + 1))
        if (right.isEmpty()) "$left\u2060～" else "$left\u2060～$right"
    } else {
        single
    }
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
                .clip(RoundedCornerShape(5.dp))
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
                        style = SumoTightTextStyle,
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
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0xFFF0F5FD))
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
    onBack: (() -> Unit)?,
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
    val recCols = layout.listColumns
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
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 7.dp, bottom = 6.dp),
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
                Box(Modifier.fillMaxSize().background(SumoColors.Page))
            } else {
                val activeAsc = snapEntry.first
                val snapPage = snapEntry.second
                val snapItems = snapPage.items
                val snapTotal = snapPage.totalCount
                val pageListState = rememberLazyListState()
                val listScope = rememberCoroutineScope()
                val isCapturing = com.grandsumo.app.ui.theme.LocalIsCapturing.current
                BindTabReselectScrollToTop(pageListState)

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
                LazyColumn(state = pageListState, modifier = Modifier.fillMaxSize().captureViewport(recCaptureTarget), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item(key = "rec_banner_$activeMode", contentType = "rec_banner") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(3.5.dp)
                                            .height(14.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(SumoColors.Gold)
                                    )
                                    Text(
                                        text = "${modeTitle}ランキング",
                                        style = SumoTightTextStyle,
                                        color = SumoColors.Heading,
                                        fontSize = 14.5.sp,
                                        lineHeight = 17.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = modeSubtitle,
                                    style = SumoTightTextStyle,
                                    color = SumoColors.MutedText,
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 10.5.dp)
                                )
                            }
                            if (snapTotal > 1) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(if (activeAsc) SumoColors.Indigo else SumoColors.CardBg)
                                        .border(
                                            width = 0.8.dp,
                                            color = if (activeAsc) SumoColors.Indigo else SumoColors.TableBorder,
                                            shape = RoundedCornerShape(999.dp)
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
                        }
                    }
                    if (rankedRows.isEmpty()) {
                        item(key = "rec_empty_$activeMode") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 44.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("該当する記録がありません", fontSize = 13.sp, color = SumoColors.MutedText)
                            }
                        }
                    }
                    items(
                        items = rankedRows,
                        key = { row -> "${activeMode}_${dirKey}_${row.first().entry.summary.id}" },
                        contentType = { "rec_row_$recCols" }
                    ) { rowItems ->
                        AdaptiveGridRow(
                            rowItems = rowItems,
                            columns = recCols,
                            horizontalSpacing = 8.dp,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        ) { rankedItem, itemMod ->
                            val rank = rankedItem.rank
                            val entry = rankedItem.entry
                            val r = entry.summary
                            val stat = when (activeMode) {
                                "makuuchi" -> "${rank}位 ${r.makuuchiWins ?: 0}勝"
                                "makuuchi_win_rate" -> "${rank}位 ${String.format(Locale.US, "%.2f%%", entry.makuuchiWinRate ?: 0.0)}"
                                "career_win_rate" -> "${rank}位 ${String.format(Locale.US, "%.2f%%", entry.careerWinRate ?: 0.0)}"
                                "yusho" -> "${rank}位 ${r.yushoMakuuchi ?: 0}回"
                                "jun_yusho" -> "${rank}位 ${entry.junYushoMakuuchi ?: 0}回"
                                "sansho" -> "${rank}位 ${entry.sanshoTotal ?: 0}回"
                                "kinboshi" -> "${rank}位 ${entry.kinboshiCount ?: 0}個"
                                "makuuchi_bouts", "makuuchi_basho" -> {
                                    val bouts = (r.makuuchiWins ?: 0) + (entry.makuuchiLosses ?: 0)
                                    "${rank}位 ${String.format(Locale.US, "%,d", bouts)}回"
                                }
                                "career_bouts", "career_basho" -> {
                                    val bouts = (r.careerWins ?: 0) + (entry.careerLosses ?: 0)
                                    "${rank}位 ${String.format(Locale.US, "%,d", bouts)}回"
                                }
                                "makuuchi_consecutive_bouts" -> "${rank}位 ${String.format(Locale.US, "%,d", entry.maxMakuuchiConsecutiveBouts ?: 0)}回"
                                "consecutive_bouts" -> "${rank}位 ${String.format(Locale.US, "%,d", entry.maxConsecutiveBouts ?: 0)}回"
                                else -> "${rank}位 ${r.careerWins ?: 0}勝"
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
                            RikishiSummaryRow(
                                db = db,
                                r = r,
                                trailingStat = stat,
                                trailingSubStat = subStat,
                                highlightStatAsGold = true,
                                suppressFallbackStat = true,
                                modifier = itemMod,
                                useOuterHorizontalPadding = false
                            ) { onOpenRikishi(r.id) }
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
                                    .padding(top = 8.dp, bottom = 20.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "全 ${String.format(Locale.US, "%,d", snapTotal)} 名を表示済",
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
