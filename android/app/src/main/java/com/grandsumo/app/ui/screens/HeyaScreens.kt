package com.grandsumo.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.HeyaItem
import com.grandsumo.app.data.HeyaStaffItem
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.FullscreenLocalImageDialog
import com.grandsumo.app.ui.components.GroupedRowPosition
import com.grandsumo.app.ui.components.GroupedRowSurface
import com.grandsumo.app.ui.components.InfoKeyValueRow
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SegmentedTabGrid
import com.grandsumo.app.ui.components.SumoEmptyState
import com.grandsumo.app.ui.components.SumoLoadingState
import com.grandsumo.app.ui.components.SumoTabularTextStyle
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.TopBarActionButton
import com.grandsumo.app.ui.components.cleanShikonaDisplay
import com.grandsumo.app.ui.components.denseFontDamp
import com.grandsumo.app.ui.components.extractBirthplaceFilterKey
import com.grandsumo.app.ui.components.formatArrowChainNoSplit
import com.grandsumo.app.ui.components.formatBirthDateJp
import com.grandsumo.app.ui.components.formatBirthplace
import com.grandsumo.app.ui.components.formatRecordLineNoSplit
import com.grandsumo.app.ui.components.groupedRowPosition
import com.grandsumo.app.ui.components.normalizeCompactRankName
import com.grandsumo.app.ui.components.parseJapaneseBashoId
import com.grandsumo.app.ui.components.sumoOpaqueCrossfade
import com.grandsumo.app.ui.theme.AdaptiveGridRow
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalImageReloadTick
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberLazyCaptureTarget
import com.grandsumo.app.ui.theme.SumoBorders
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.SumoShapes

private val HEYA_SORT_MODES = listOf(
    0 to "五十音順",
    1 to "力士数順",
    2 to "関取数順",
    3 to "協会員順"
)

@Composable
fun HeyaListScreen(
    db: SumoDatabase,
    onBack: () -> Unit,
    onOpenHeya: (Int) -> Unit
) {
    val dataRevision = LocalDataRevision.current
    val initialList = remember { db.peekAllHeya() }
    var list by remember { mutableStateOf(initialList) }
    var hasLoaded by remember { mutableStateOf(initialList.isNotEmpty()) }
    var sortMode by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(dataRevision) {
        list = db.getAllHeya()
        hasLoaded = true
    }

    val layout = LocalSumoWindowLayout.current
    val hPad = layout.horizontalPadding
    val cols = layout.compactGridColumns
    val listFontScale = LocalDensity.current.fontScale
    val metricDamp = denseFontDamp(listFontScale, targetMaxScale = 1.20f, minFloor = 0.62f)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(
            title = "相撲部屋一覧",
            subtitle = if (hasLoaded) "日本相撲協会 全${list.size}部屋" else null,
            onBack = onBack
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(modifier = Modifier.widthIn(max = 1160.dp).fillMaxSize()) {
                // Compact 4-way sort bar (五十音順 / 力士数順 / 関取数順 / 協会員順)
                SegmentedTabGrid(
                    items = HEYA_SORT_MODES,
                    selected = sortMode,
                    columnsPerRow = 4,
                    useGoldActive = true,
                    modifier = Modifier.padding(start = hPad, end = hPad, top = 7.dp, bottom = 6.dp),
                    onSelect = { sortMode = it }
                )

                AnimatedContent(
                    targetState = sortMode,
                    transitionSpec = { sumoOpaqueCrossfade(180) },
                    modifier = Modifier.weight(1f),
                    label = "heyaSort"
                ) { activeSort ->
                    val sortedList = remember(list, activeSort) {
                        when (activeSort) {
                            1 -> list.sortedWith(
                                compareByDescending<HeyaItem> { it.activeRikishiCount }
                                    .thenByDescending { it.sekitoriCount }
                                    .thenBy { it.heyaId }
                            )
                            2 -> list.sortedWith(
                                compareByDescending<HeyaItem> { it.sekitoriCount }
                                    .thenByDescending { it.activeRikishiCount }
                                    .thenBy { it.heyaId }
                            )
                            3 -> list.sortedWith(
                                compareByDescending<HeyaItem> { it.staffCount }
                                    .thenByDescending { it.activeRikishiCount }
                                    .thenBy { it.heyaId }
                            )
                            else -> list
                        }
                    }
                    val pageListState = rememberLazyListState()
                    val heyaRows = remember(sortedList, cols) { sortedList.chunked(cols) }
                    val heyaListCaptureTarget = rememberLazyCaptureTarget(
                        listState = pageListState,
                        title = "相撲部屋一覧",
                        itemCount = sortedList.size,
                        alwaysFull = true,
                        headerItemCount = 0,
                        itemsPerRow = cols
                    )
                    Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
                        LazyColumn(
                            state = pageListState,
                            modifier = Modifier.fillMaxSize().captureViewport(heyaListCaptureTarget),
                            verticalArrangement = Arrangement.spacedBy(if (cols == 1) 0.dp else 8.dp)
                        ) {
                            if (!hasLoaded && sortedList.isEmpty()) {
                                item(key = "heya_loading", contentType = "loading") {
                                    SumoLoadingState(message = "部屋データを読み込み中…")
                                }
                            } else if (hasLoaded && sortedList.isEmpty()) {
                                item(key = "heya_empty", contentType = "empty") {
                                    SumoEmptyState(message = "部屋データがありません")
                                }
                            }
                            itemsIndexed(
                                items = heyaRows,
                                key = { _, row -> row.first().heyaId },
                                contentType = { _, _ -> "heya_row_$cols" }
                            ) { rowIdx, rowItems ->
                                val renderHeyaItem: @Composable (HeyaItem, GroupedRowPosition, androidx.compose.ui.unit.Dp, Modifier) -> Unit =
                                    { h, pos, outerPad, itemMod ->
                                        val location = h.address?.ifBlank { null } ?: h.areaGroup?.ifBlank { null }
                                        val staffSortActive = activeSort == 3
                                        GroupedRowSurface(
                                            position = pos,
                                            horizontalOuterPadding = outerPad,
                                            modifier = itemMod,
                                            onClick = { onOpenHeya(h.heyaId) }
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .defaultMinSize(minHeight = 62.dp)
                                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.5.dp)) {
                                                    Row(
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Text(
                                                            h.name,
                                                            style = SumoTightTextStyle,
                                                            fontSize = 15.sp,
                                                            lineHeight = 18.5.sp,
                                                            fontWeight = FontWeight.ExtraBold,
                                                            color = SumoColors.Heading,
                                                            maxLines = 2,
                                                            overflow = TextOverflow.Ellipsis,
                                                            modifier = Modifier.weight(1f, fill = false)
                                                        )
                                                        if (h.sekitoriCount > 0) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .clip(SumoShapes.Xs)
                                                                    .background(SumoColors.GoldSoft)
                                                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                                                                contentAlignment = Alignment.Center
                                                            ) {
                                                                Text(
                                                                    "関取${h.sekitoriCount}",
                                                                    style = SumoTabularTextStyle,
                                                                    fontSize = (10f * metricDamp).sp,
                                                                    lineHeight = (12f * metricDamp).sp,
                                                                    fontWeight = FontWeight.Bold,
                                                                    color = SumoColors.AwardGold,
                                                                    maxLines = 1,
                                                                    softWrap = false
                                                                )
                                                            }
                                                        }
                                                    }
                                                    if (location != null) {
                                                        Text(
                                                            location,
                                                            style = SumoTightTextStyle,
                                                            fontSize = 11.sp,
                                                            lineHeight = 14.5.sp,
                                                            color = SumoColors.MutedText,
                                                            maxLines = 2,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                }
                                                Column(
                                                    horizontalAlignment = Alignment.End,
                                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                                ) {
                                                    val topSp = (13f * metricDamp).sp
                                                    val subSp = (10.5f * metricDamp).sp
                                                    Text(
                                                        if (staffSortActive) "協会員 ${h.staffCount}名" else "力士 ${h.activeRikishiCount}名",
                                                        style = SumoTabularTextStyle,
                                                        fontSize = topSp,
                                                        lineHeight = (topSp.value + 2f).sp,
                                                        color = SumoColors.Indigo,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                    Text(
                                                        if (staffSortActive) "力士 ${h.activeRikishiCount}名" else "協会員 ${h.staffCount}名",
                                                        style = SumoTabularTextStyle,
                                                        fontSize = subSp,
                                                        lineHeight = (subSp.value + 2f).sp,
                                                        color = SumoColors.MutedText,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                }
                                                ChevronGlyph(isLeft = false, color = SumoColors.MutedText.copy(alpha = 0.65f), size = 10.5.dp)
                                            }
                                        }
                                    }
                                if (cols == 1) {
                                    renderHeyaItem(rowItems[0], groupedRowPosition(rowIdx, heyaRows.size), hPad, Modifier)
                                } else {
                                    AdaptiveGridRow(
                                        rowItems = rowItems,
                                        columns = cols,
                                        horizontalSpacing = 8.dp,
                                        modifier = Modifier.padding(horizontal = hPad)
                                    ) { h, itemMod ->
                                        renderHeyaItem(h, GroupedRowPosition.Single, 0.dp, itemMod)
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

@Composable
fun HeyaDetailScreen(
    db: SumoDatabase,
    heyaId: Int,
    onBack: () -> Unit,
    onOpenRikishi: (Int) -> Unit
) {
    val dataRevision = LocalDataRevision.current
    val initialDetail = remember(heyaId) { db.peekHeyaDetail(heyaId) }
    val initialMeta = remember(heyaId, initialDetail) {
        initialDetail?.first ?: db.peekAllHeya().firstOrNull { it.heyaId == heyaId }
    }
    var heya by remember(heyaId) { mutableStateOf(initialMeta) }
    var staff by remember(heyaId) { mutableStateOf(initialDetail?.second ?: emptyList()) }
    var roster by remember(heyaId) { mutableStateOf(initialDetail?.third ?: emptyList()) }
    var hasLoaded by remember(heyaId) { mutableStateOf(initialDetail != null) }
    var selectedStaff by remember { mutableStateOf<HeyaStaffItem?>(null) }
    var fullscreenPhoto by remember { mutableStateOf<Pair<String, String>?>(null) }
    val listState = rememberLazyListState()
    val nav = LocalSumoNavigator.current

    LaunchedEffect(heyaId, dataRevision) {
        val detail = db.peekHeyaDetail(heyaId) ?: db.getHeyaDetail(heyaId)
        heya = detail.first
        staff = detail.second
        roster = detail.third
        hasLoaded = true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(
            title = heya?.name ?: "部屋詳細",
            onBack = onBack,
            actions = {
                val filterKey = heya?.shortName?.ifBlank { null } ?: heya?.name?.ifBlank { null }
                filterKey?.let { sn ->
                    TopBarActionButton("歴代力士") {
                        nav.openSearchFiltered(sn.removeSuffix("部屋"), null, null, null)
                    }
                }
            }
        )
        val detailLayout = LocalSumoWindowLayout.current
        val detailHPad = detailLayout.horizontalPadding
        val detailCols = detailLayout.listColumns
        val detailFontScale = LocalDensity.current.fontScale
        val detailDamp = denseFontDamp(detailFontScale, targetMaxScale = 1.18f, minFloor = 0.60f)
        val detailContainerW = detailLayout.contentWidthDp.coerceAtMost(if (detailCols > 1) 1140.dp else 900.dp)
        val detailCardW = if (detailCols > 1) {
            (detailContainerW - detailHPad * 2 - 8.dp * (detailCols - 1)) / detailCols
        } else {
            detailContainerW - detailHPad * 2
        }
        val detailCompact = detailCardW < 355.dp
        val detailNameDamp = denseFontDamp(detailFontScale, targetMaxScale = 1.25f, minFloor = 0.65f)
        val detailStackRightBelow = detailCardW < 315.dp ||
            (detailFontScale >= 1.15f && detailCardW < 350.dp) ||
            (detailFontScale >= 1.38f && detailCardW < 395.dp) ||
            (detailFontScale >= 1.60f && detailCardW < 440.dp)
        val staffRows = remember(staff, detailCols) { staff.chunked(detailCols) }
        val rosterRows = remember(roster, detailCols) { roster.chunked(detailCols) }
        val heyaDetailCaptureTarget = rememberLazyCaptureTarget(
            listState = listState,
            title = heya?.name ?: "部屋詳細",
            itemCount = roster.size + staff.size,
            alwaysFull = true,
            itemsPerRow = detailCols
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(modifier = Modifier.widthIn(max = if (detailCols > 1) 1140.dp else 900.dp).fillMaxSize()) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().captureViewport(heyaDetailCaptureTarget)) {
                if (!hasLoaded && heya == null) {
                    item {
                        SumoLoadingState(message = "部屋詳細を読み込み中…")
                    }
                } else if (hasLoaded && heya == null) {
                    item {
                        SumoEmptyState(message = "部屋データが見つかりません")
                    }
                }
                heya?.let { h ->
                    item {
                        SectionBanner("部屋情報", horizontalPadding = detailHPad)
                        val fullAddress = remember(h.postalCode, h.address) {
                            val pc = h.postalCode?.trim()?.ifBlank { null }?.let {
                                if (it.startsWith("〒")) it else "〒$it"
                            }
                            val addr = h.address?.trim()?.ifBlank { null }
                            listOfNotNull(pc, addr).joinToString(" ").ifBlank { null }
                        }
                        val infoEntries = listOfNotNull(
                            fullAddress?.let { "所在地" to it },
                            h.areaGroup?.takeIf { it.isNotBlank() }?.let { "エリア" to it }
                        )
                        infoEntries.forEachIndexed { idx, (k, v) ->
                            InfoKeyValueRow(
                                key = k,
                                value = v,
                                outerHorizontalPadding = detailHPad,
                                position = groupedRowPosition(idx, infoEntries.size)
                            )
                        }
                    }
                }

                if (staff.isNotEmpty()) {
                    item { SectionBanner("部屋スタッフ", "${staff.size}名", horizontalPadding = detailHPad) }
                    itemsIndexed(staffRows, key = { _, row -> "st_${row.first().id}" }) { rowIdx, rowItems ->
                        val renderStaff: @Composable (HeyaStaffItem, GroupedRowPosition, androidx.compose.ui.unit.Dp, Modifier) -> Unit =
                            { s, pos, outerPad, itemMod ->
                                val roleColors = remember(s.role) { styleForStaffRole(s.role) }
                                val formerShikonaClean = remember(s.formerShikona) { s.formerShikona?.trim()?.ifBlank { null } }
                                val formerRankClean = remember(s.formerHighestRank) { normalizeCompactRankName(s.formerHighestRank) }
                                val gradeClean = remember(s.titleGrade) { s.titleGrade?.trim()?.ifBlank { null } }
                                val bpDisplay = remember(s.shusshin) { formatBirthplace(s.shusshin, compact = true) }

                                val rightTop: String?
                                val rightMain: String?
                                val rightAccent: Color
                                val showGradeInMeta: Boolean
                                if (formerShikonaClean != null) {
                                    rightTop = if (!formerRankClean.isNullOrBlank()) "元 $formerRankClean" else "元力士"
                                    rightMain = formerShikonaClean
                                    rightAccent = SumoColors.AwardGold
                                    showGradeInMeta = gradeClean != null
                                } else if (gradeClean != null) {
                                    rightTop = "階級"
                                    rightMain = gradeClean
                                    rightAccent = roleColors.accent
                                    showGradeInMeta = false
                                } else {
                                    rightTop = null
                                    rightMain = null
                                    rightAccent = SumoColors.Heading
                                    showGradeInMeta = false
                                }

                                val metaLine = remember(showGradeInMeta, gradeClean, bpDisplay) {
                                    listOfNotNull(
                                        if (showGradeInMeta) gradeClean else null,
                                        bpDisplay
                                    ).joinToString(" · ")
                                }

                                GroupedRowSurface(
                                    position = pos,
                                    horizontalOuterPadding = outerPad,
                                    dividerStartPadding = 64.dp,
                                    dividerEndPadding = 12.dp,
                                    accentBarColor = roleColors.accent,
                                    modifier = itemMod,
                                    onClick = { selectedStaff = s }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 66.dp)
                                            .padding(start = 12.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        LocalSumoImage(
                                            db = db,
                                            localPath = s.photoLocalPath,
                                            contentDescription = s.name,
                                            modifier = Modifier
                                                .width(40.dp)
                                                .height(50.dp)
                                                .clip(SumoShapes.Sm)
                                                .border(SumoBorders.Hairline, SumoColors.TableBorder, SumoShapes.Sm),
                                            alignment = Alignment.TopCenter,
                                            placeholderText = s.roleJp
                                        )
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.5.dp)) {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .widthIn(min = (34f * (detailFontScale * detailDamp).coerceIn(1f, 1.18f)).dp)
                                                        .clip(SumoShapes.Xs)
                                                        .background(roleColors.pillBg)
                                                        .padding(horizontal = 5.dp, vertical = 2.dp),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        text = s.roleJp,
                                                        style = SumoTightTextStyle,
                                                        fontSize = (9.5f * detailDamp).sp,
                                                        lineHeight = (11.5f * detailDamp).sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = roleColors.pillFg,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                }
                                                Text(
                                                    text = s.name,
                                                    style = SumoTightTextStyle,
                                                    fontSize = ((if (detailCompact) 14f else 14.5f) * detailNameDamp).sp,
                                                    lineHeight = (17.5f * detailNameDamp).sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = SumoColors.Heading,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                            }
                                            if (metaLine.isNotBlank()) {
                                                Text(
                                                    text = metaLine,
                                                    style = SumoTightTextStyle,
                                                    fontSize = (11f * detailDamp).sp,
                                                    lineHeight = (14.5f * detailDamp).sp,
                                                    color = SumoColors.MutedText,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (detailStackRightBelow && rightMain != null) {
                                                Text(
                                                    text = listOfNotNull(rightTop, rightMain).joinToString(" "),
                                                    style = SumoTightTextStyle,
                                                    fontSize = (11f * detailDamp).sp,
                                                    lineHeight = (13.5f * detailDamp).sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = rightAccent,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        if (!detailStackRightBelow && rightMain != null) {
                                            Column(
                                                horizontalAlignment = Alignment.End,
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                if (!rightTop.isNullOrBlank()) {
                                                    Text(
                                                        text = rightTop,
                                                        style = SumoTightTextStyle,
                                                        fontSize = (9.5f * detailDamp).sp,
                                                        lineHeight = (11.5f * detailDamp).sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = SumoColors.MutedText,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                }
                                                Text(
                                                    text = rightMain,
                                                    style = SumoTightTextStyle,
                                                    fontSize = ((if (detailCompact) 11.5f else 12.5f) * detailDamp).sp,
                                                    lineHeight = (14.5f * detailDamp).sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = rightAccent,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            }
                                        }
                                        ChevronGlyph(isLeft = false, color = SumoColors.MutedText.copy(alpha = 0.65f), size = 10.5.dp)
                                    }
                                }
                            }
                        if (detailCols == 1) {
                            renderStaff(rowItems[0], groupedRowPosition(rowIdx, staffRows.size), detailHPad, Modifier)
                        } else {
                            AdaptiveGridRow(
                                rowItems = rowItems,
                                columns = detailCols,
                                horizontalSpacing = 8.dp,
                                modifier = Modifier.padding(horizontal = detailHPad, vertical = 3.dp)
                            ) { s, itemMod ->
                                renderStaff(s, GroupedRowPosition.Single, 0.dp, itemMod)
                            }
                        }
                    }
                }

                if (roster.isNotEmpty()) {
                    item { SectionBanner("所属現役力士", "${roster.size}名", horizontalPadding = detailHPad) }
                    itemsIndexed(rosterRows, key = { _, row -> "rk_${row.first().nskId}" }) { rowIdx, rowItems ->
                        val renderRoster: @Composable (com.grandsumo.app.data.HeyaRosterItem, GroupedRowPosition, androidx.compose.ui.unit.Dp, Modifier) -> Unit =
                            { r, pos, outerPad, itemMod ->
                                val cleanName = remember(r.shikona) { cleanShikonaDisplay(r.shikona).ifBlank { r.shikona } }
                                val bpDisplay = remember(r.shusshin) { formatBirthplace(r.shusshin, compact = true) }
                                val uniDisplay = r.university?.trim()?.ifBlank { null }
                                val divStyle = remember(r.division) { styleForDivisionPill(r.division) }

                                val mw = r.makuuchiWins ?: 0
                                val cw = r.careerWins ?: 0
                                val cl = r.careerLosses
                                val yu = r.yushoMakuuchi ?: 0

                                val rightPrimary: String
                                val rightSecondary: String?
                                val rightPrimaryColor: Color
                                when {
                                    yu > 0 && mw > 0 -> {
                                        rightPrimary = "幕内 ${java.lang.String.format(java.util.Locale.US, "%,d", mw)}勝"
                                        rightSecondary = "優勝 ${yu}回"
                                        rightPrimaryColor = SumoColors.AwardGold
                                    }
                                    mw > 0 -> {
                                        rightPrimary = "幕内 ${java.lang.String.format(java.util.Locale.US, "%,d", mw)}勝"
                                        rightSecondary = if (cw > mw) "通算 ${java.lang.String.format(java.util.Locale.US, "%,d", cw)}勝" else null
                                        rightPrimaryColor = SumoColors.Indigo
                                    }
                                    cw > 0 || (cl ?: 0) > 0 -> {
                                        rightPrimary = if (cl != null) "${cw}勝${cl}敗" else "${java.lang.String.format(java.util.Locale.US, "%,d", cw)}勝"
                                        rightSecondary = "通算"
                                        rightPrimaryColor = SumoColors.Indigo
                                    }
                                    else -> {
                                        rightPrimary = r.division.ifBlank { "現役" }
                                        rightSecondary = null
                                        rightPrimaryColor = SumoColors.MutedText
                                    }
                                }

                                GroupedRowSurface(
                                    position = pos,
                                    horizontalOuterPadding = outerPad,
                                    dividerStartPadding = 64.dp,
                                    dividerEndPadding = 12.dp,
                                    accentBarColor = divStyle.accent,
                                    modifier = itemMod,
                                    onClick = r.rikishiId?.let { rid -> { onOpenRikishi(rid) } }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 66.dp)
                                            .padding(start = 12.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        LocalSumoImage(
                                            db = db,
                                            localPath = r.thumbLocalPath,
                                            contentDescription = cleanName,
                                            modifier = Modifier
                                                .width(40.dp)
                                                .height(50.dp)
                                                .clip(SumoShapes.Sm)
                                                .border(SumoBorders.Hairline, SumoColors.TableBorder, SumoShapes.Sm),
                                            alignment = Alignment.TopCenter,
                                            placeholderText = cleanName
                                        )
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.5.dp)) {
                                            Text(
                                                text = cleanName,
                                                style = SumoTightTextStyle,
                                                fontSize = ((if (detailCompact) 14f else 15f) * detailNameDamp).sp,
                                                lineHeight = (18f * detailNameDamp).sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = SumoColors.Heading,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .clip(SumoShapes.Xs)
                                                        .background(divStyle.bg)
                                                        .padding(horizontal = 5.dp, vertical = 2.dp),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        text = r.rankName.ifBlank { r.division },
                                                        style = SumoTightTextStyle,
                                                        fontSize = (10f * detailDamp).sp,
                                                        lineHeight = (12f * detailDamp).sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = divStyle.fg,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            if (!bpDisplay.isNullOrBlank() || !uniDisplay.isNullOrBlank()) {
                                                if (!uniDisplay.isNullOrBlank()) {
                                                    val effMetaScale = (detailFontScale * detailDamp).coerceIn(1f, 1.15f)
                                                    val bpColW = ((if (detailCompact && !detailStackRightBelow) 90f else 102f) * effMetaScale).dp
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        if (!bpDisplay.isNullOrBlank()) {
                                                            val bpSp = (if (bpDisplay.length >= 11) 9.8f else 10.6f) * detailDamp
                                                            Text(
                                                                text = bpDisplay,
                                                                style = SumoTightTextStyle,
                                                                fontSize = bpSp.sp,
                                                                lineHeight = (14f * detailDamp).sp,
                                                                color = SumoColors.MutedText,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                                modifier = Modifier.width(bpColW)
                                                            )
                                                        } else {
                                                            Spacer(Modifier.width(bpColW))
                                                        }
                                                        val uniSp = (if (uniDisplay.length >= 6) 9.8f else 10.6f) * detailDamp
                                                        Text(
                                                            text = uniDisplay,
                                                            style = SumoTightTextStyle,
                                                            fontSize = uniSp.sp,
                                                            lineHeight = (14f * detailDamp).sp,
                                                            fontWeight = FontWeight.Medium,
                                                            color = SumoColors.AwardGold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                            modifier = Modifier.weight(1f)
                                                        )
                                                    }
                                                } else {
                                                    Text(
                                                        text = bpDisplay!!,
                                                        style = SumoTightTextStyle,
                                                        fontSize = (10.8f * detailDamp).sp,
                                                        lineHeight = (14f * detailDamp).sp,
                                                        color = SumoColors.MutedText,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            if (detailStackRightBelow) {
                                                Text(
                                                    text = listOfNotNull(rightPrimary, rightSecondary).joinToString(" · "),
                                                    style = SumoTabularTextStyle,
                                                    fontSize = (11f * detailDamp).sp,
                                                    lineHeight = (13.5f * detailDamp).sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = rightPrimaryColor,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        if (!detailStackRightBelow) {
                                            Column(
                                                horizontalAlignment = Alignment.End,
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Text(
                                                    text = rightPrimary,
                                                    style = SumoTabularTextStyle,
                                                    fontSize = ((if (detailCompact) 11.5f else 12.5f) * detailDamp).sp,
                                                    lineHeight = (14.5f * detailDamp).sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = rightPrimaryColor,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                                if (!rightSecondary.isNullOrBlank()) {
                                                    Text(
                                                        text = rightSecondary,
                                                        style = SumoTabularTextStyle,
                                                        fontSize = (10f * detailDamp).sp,
                                                        lineHeight = (12f * detailDamp).sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = if (yu > 0) SumoColors.AwardGold else SumoColors.MutedText,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                }
                                            }
                                        }
                                        if (r.rikishiId != null) {
                                            ChevronGlyph(isLeft = false, color = SumoColors.MutedText.copy(alpha = 0.65f), size = 10.5.dp)
                                        } else {
                                            Spacer(Modifier.width(10.5.dp))
                                        }
                                    }
                                }
                            }
                        if (detailCols == 1) {
                            renderRoster(rowItems[0], groupedRowPosition(rowIdx, rosterRows.size), detailHPad, Modifier)
                        } else {
                            AdaptiveGridRow(
                                rowItems = rowItems,
                                columns = detailCols,
                                horizontalSpacing = 8.dp,
                                modifier = Modifier.padding(horizontal = detailHPad, vertical = 3.dp)
                            ) { r, itemMod ->
                                renderRoster(r, GroupedRowPosition.Single, 0.dp, itemMod)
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

    val st = selectedStaff
    if (st != null) {
        AlertDialog(
            onDismissRequest = { selectedStaff = null },
            containerColor = SumoColors.Page,
            shape = SumoShapes.Lg,
            title = {
                Text(
                    "${st.roleJp} ${st.name}",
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
                    val stReloadTick = LocalImageReloadTick.current
                    val hasStaffPhoto = remember(st.photoLocalPath, stReloadTick) {
                        !st.photoLocalPath.isNullOrBlank() && (db.hasImageSync(st.photoLocalPath) || !db.isImageFileCached(st.photoLocalPath))
                    }
                    if (hasStaffPhoto) {
                        LocalSumoImage(
                            db = db,
                            localPath = st.photoLocalPath,
                            contentDescription = st.name,
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .width(120.dp)
                                .height(150.dp)
                                .clip(SumoShapes.Sm)
                                .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Sm)
                                .clickable { fullscreenPhoto = st.photoLocalPath!! to "${st.roleJp} ${st.name}" },
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    val stBp = formatBirthplace(st.shusshin)
                    val stBpKey = extractBirthplaceFilterKey(stBp)
                    val cleanDebut = st.debutRaw?.trim()?.ifBlank { null }
                    val cleanHired = st.hiredDateRaw?.trim()?.ifBlank { null }
                    val debutOrHire = cleanDebut ?: cleanHired
                    var bashoReady by remember(st.id) { mutableStateOf(db.peekAllBashos().isNotEmpty()) }
                    LaunchedEffect(st.id) {
                        if (!bashoReady) {
                            db.getAllBashos()
                            bashoReady = true
                        }
                    }
                    val debutBashoId = remember(cleanDebut, bashoReady) {
                        if (cleanDebut != null) {
                            parseJapaneseBashoId(cleanDebut)?.takeIf { db.peekHasBasho(it) != false }
                        } else null
                    }
                    val careerRecFormatted = remember(st.careerRecordRaw) { formatRecordLineNoSplit(st.careerRecordRaw) }
                    val staffHistFormatted = remember(st.nameHistory) { formatArrowChainNoSplit(st.nameHistory) }
                    val staffHistCount = remember(st.nameHistory) {
                        st.nameHistory?.split('→')?.count { it.isNotBlank() } ?: 0
                    }

                    data class StaffField(
                        val key: String,
                        val value: String,
                        val onClick: (() -> Unit)? = null,
                        val collapsibleMaxLines: Int? = null,
                        val expandLabel: String? = null
                    )
                    val fields = buildList {
                        st.nameKana?.takeIf { it.isNotBlank() }?.let { add(StaffField("かな", it)) }
                        st.titleGrade?.takeIf { it.isNotBlank() }?.let { add(StaffField("階級・職務", it)) }
                        st.realName?.takeIf { it.isNotBlank() }?.let { add(StaffField("本名", it)) }
                        formatBirthDateJp(st.birthDateRaw, null)?.takeIf { it.isNotBlank() }?.let { add(StaffField("生年月日", it)) }
                        formatArrowChainNoSplit(stBp)?.takeIf { it.isNotBlank() }?.let { bpVal ->
                            add(
                                StaffField(
                                    key = "出身地",
                                    value = bpVal,
                                    onClick = stBpKey?.let { key ->
                                        {
                                            selectedStaff = null
                                            nav.openSearchFiltered(null, key, null, null)
                                        }
                                    },
                                    collapsibleMaxLines = 2
                                )
                            )
                        }
                        debutOrHire?.let { dVal ->
                            add(
                                StaffField(
                                    key = if (cleanDebut != null) "初土俵" else "採用",
                                    value = dVal,
                                    onClick = debutBashoId?.let { bid ->
                                        {
                                            selectedStaff = null
                                            nav.openBanzuke(bid)
                                        }
                                    }
                                )
                            )
                        }
                        st.formerShikona?.takeIf { it.isNotBlank() }?.let { fName ->
                            add(
                                StaffField(
                                    key = "元四股名",
                                    value = fName,
                                    onClick = st.linkedRikishiId?.let { rid ->
                                        {
                                            selectedStaff = null
                                            onOpenRikishi(rid)
                                        }
                                    }
                                )
                            )
                        }
                        st.formerHighestRank?.takeIf { it.isNotBlank() }?.let { add(StaffField("元最高位", it)) }
                        careerRecFormatted?.takeIf { it.isNotBlank() }?.let { add(StaffField("生涯戦歴", it)) }
                        staffHistFormatted?.takeIf { it.isNotBlank() }?.let { histVal ->
                            add(
                                StaffField(
                                    key = "名跡履歴",
                                    value = histVal,
                                    collapsibleMaxLines = 2,
                                    expandLabel = if (staffHistCount >= 3) "全${staffHistCount}件" else null
                                )
                            )
                        }
                    }
                    fields.forEachIndexed { idx, f ->
                        InfoKeyValueRow(
                            key = f.key,
                            value = f.value,
                            onClick = f.onClick,
                            outerHorizontalPadding = 0.dp,
                            keyWidth = 74.dp,
                            collapsibleMaxLines = f.collapsibleMaxLines,
                            expandCountLabel = f.expandLabel,
                            position = groupedRowPosition(idx, fields.size)
                        )
                    }
                }
            },
            dismissButton = if (st.linkedRikishiId != null) {
                {
                    TextButton(onClick = {
                        val rid = st.linkedRikishiId
                        selectedStaff = null
                        onOpenRikishi(rid)
                    }) { Text("力士情報へ", fontWeight = FontWeight.Bold, color = SumoColors.Link) }
                }
            } else null,
            confirmButton = {
                TextButton(onClick = { selectedStaff = null }) { Text("閉じる", fontWeight = FontWeight.Bold, color = SumoColors.Indigo) }
            }
        )
    }

    fullscreenPhoto?.let { (path, title) ->
        FullscreenLocalImageDialog(db = db, localPath = path, title = title) {
            fullscreenPhoto = null
        }
    }
}

private data class StaffRoleColors(
    val pillBg: Color,
    val pillFg: Color,
    val accent: Color
)

private fun styleForStaffRole(role: String): StaffRoleColors = when (role) {
    "shisho" -> StaffRoleColors(
        pillBg = SumoColors.Indigo,
        pillFg = SumoColors.Gold,
        accent = SumoColors.Gold
    )
    "toshiyori" -> StaffRoleColors(
        pillBg = SumoColors.IndigoMid,
        pillFg = Color.White,
        accent = SumoColors.IndigoMid
    )
    "gyoji" -> StaffRoleColors(
        pillBg = SumoColors.JadeSoft,
        pillFg = SumoColors.JadeText,
        accent = SumoColors.RefreshGreen
    )
    "yobidashi" -> StaffRoleColors(
        pillBg = SumoColors.InfoSoft,
        pillFg = SumoColors.Info,
        accent = SumoColors.Info
    )
    "tokoyama" -> StaffRoleColors(
        pillBg = SumoColors.PurpleSoft,
        pillFg = SumoColors.PurpleText,
        accent = SumoColors.Purple
    )
    else -> StaffRoleColors(
        pillBg = SumoColors.ChipBg,
        pillFg = SumoColors.Indigo,
        accent = SumoColors.BorderStrong
    )
}

private data class DivisionPillColors(
    val bg: Color,
    val fg: Color,
    val accent: Color
)

private fun styleForDivisionPill(division: String): DivisionPillColors = when {
    division.contains("幕内") -> DivisionPillColors(SumoColors.GoldSoft, SumoColors.AwardGold, SumoColors.Gold)
    division.contains("十両") -> DivisionPillColors(SumoColors.IndigoSoft, SumoColors.IndigoMid, SumoColors.IndigoMid)
    division.contains("幕下") -> DivisionPillColors(SumoColors.JadeSoft, SumoColors.JadeText, SumoColors.RefreshGreen)
    division.contains("三段") -> DivisionPillColors(SumoColors.SilverSoft, SumoColors.Silver, SumoColors.Silver)
    else -> DivisionPillColors(SumoColors.ChipBg, SumoColors.TextSecondary, SumoColors.BorderStrong)
}
