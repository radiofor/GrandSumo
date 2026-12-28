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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.HeyaItem
import com.grandsumo.app.data.HeyaStaffItem
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.FullscreenLocalImageDialog
import com.grandsumo.app.ui.components.InfoKeyValueRow
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SegmentedTabGrid
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.TopBarActionButton
import com.grandsumo.app.ui.components.cleanShikonaDisplay
import com.grandsumo.app.ui.components.extractBirthplaceFilterKey
import com.grandsumo.app.ui.components.formatArrowChainNoSplit
import com.grandsumo.app.ui.components.formatBirthDateJp
import com.grandsumo.app.ui.components.formatBirthplace
import com.grandsumo.app.ui.components.formatRecordLineNoSplit
import com.grandsumo.app.ui.components.parseJapaneseBashoId
import com.grandsumo.app.ui.components.sumoOpaqueCrossfade
import com.grandsumo.app.ui.theme.AdaptiveGridRow
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalImageReloadTick
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberLazyCaptureTarget
import com.grandsumo.app.ui.theme.SumoColors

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
    val cols = layout.compactGridColumns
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
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 7.dp, bottom = 6.dp),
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
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (hasLoaded && sortedList.isEmpty()) {
                                item(key = "heya_empty", contentType = "empty") {
                                    Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
                                        Text("部屋データがありません", fontSize = 13.sp, color = SumoColors.MutedText)
                                    }
                                }
                            }
                            items(
                                items = heyaRows,
                                key = { row -> row.first().heyaId },
                                contentType = { "heya_row_$cols" }
                            ) { rowItems ->
                                AdaptiveGridRow(
                                    rowItems = rowItems,
                                    columns = cols,
                                    horizontalSpacing = 8.dp,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                ) { h, itemMod ->
                                    val location = h.address?.ifBlank { null } ?: h.areaGroup?.ifBlank { null }
                                    Row(
                                        modifier = itemMod
                                            .defaultMinSize(minHeight = 64.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(SumoColors.CardBg)
                                            .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                            .clickable { onOpenHeya(h.heyaId) }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    h.name,
                                                    style = SumoTightTextStyle,
                                                    fontSize = 15.5.sp,
                                                    lineHeight = 18.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = SumoColors.Heading,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (h.sekitoriCount > 0) {
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(5.dp))
                                                            .background(SumoColors.GoldSoft)
                                                            .border(0.6.dp, SumoColors.Gold.copy(alpha = 0.7f), RoundedCornerShape(5.dp))
                                                            .padding(horizontal = 5.dp, vertical = 2.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Text(
                                                            "関取${h.sekitoriCount}",
                                                            style = SumoTightTextStyle,
                                                            fontSize = 10.sp,
                                                            lineHeight = 12.sp,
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
                                                    fontSize = 11.sp,
                                                    lineHeight = 14.5.sp,
                                                    color = SumoColors.MutedText,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Column(
                                            modifier = Modifier
                                                .widthIn(min = 78.dp)
                                                .clip(RoundedCornerShape(7.dp))
                                                .background(SumoColors.IndigoSoft)
                                                .padding(horizontal = 8.dp, vertical = 5.dp),
                                            horizontalAlignment = Alignment.End,
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            val staffSortActive = activeSort == 3
                                            Text(
                                                "力士 ${h.activeRikishiCount}名",
                                                style = SumoTightTextStyle,
                                                fontSize = if (staffSortActive) 10.sp else 11.sp,
                                                lineHeight = if (staffSortActive) 12.sp else 13.sp,
                                                color = if (staffSortActive) SumoColors.MutedText else SumoColors.Indigo,
                                                fontWeight = if (staffSortActive) FontWeight.Medium else FontWeight.Bold,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                            Text(
                                                "協会員 ${h.staffCount}名",
                                                style = SumoTightTextStyle,
                                                fontSize = if (staffSortActive) 11.sp else 10.sp,
                                                lineHeight = if (staffSortActive) 13.sp else 12.sp,
                                                color = if (staffSortActive) SumoColors.Indigo else SumoColors.MutedText,
                                                fontWeight = if (staffSortActive) FontWeight.Bold else FontWeight.Normal,
                                                maxLines = 1,
                                                softWrap = false
                                            )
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

@OptIn(ExperimentalLayoutApi::class)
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
        val detailCols = detailLayout.listColumns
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
                if (hasLoaded && heya == null) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
                            Text("部屋データが見つかりません", fontSize = 13.sp, color = SumoColors.MutedText)
                        }
                    }
                }
                heya?.let { h ->
                    item {
                        SectionBanner("部屋情報")
                        val fullAddress = remember(h.postalCode, h.address) {
                            val pc = h.postalCode?.trim()?.ifBlank { null }?.let {
                                if (it.startsWith("〒")) it else "〒$it"
                            }
                            val addr = h.address?.trim()?.ifBlank { null }
                            listOfNotNull(pc, addr).joinToString(" ").ifBlank { null }
                        }
                        InfoKeyValueRow("所在地", fullAddress)
                        InfoKeyValueRow("エリア", h.areaGroup)
                    }
                }

                if (staff.isNotEmpty()) {
                    item { SectionBanner("部屋スタッフ", "${staff.size}名") }
                    items(staffRows, key = { row -> "st_${row.first().id}" }) { rowItems ->
                        AdaptiveGridRow(
                            rowItems = rowItems,
                            columns = detailCols,
                            horizontalSpacing = 8.dp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp)
                        ) { s, itemMod ->
                        val isOyakata = s.role == "shisho" || s.role == "toshiyori"
                        Row(
                            modifier = itemMod
                                .defaultMinSize(minHeight = 68.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                .clickable { selectedStaff = s }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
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
                                    .clip(RoundedCornerShape(7.dp))
                                    .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(7.dp)),
                                alignment = Alignment.TopCenter,
                                placeholderText = s.roleJp
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(if (isOyakata) SumoColors.Indigo else SumoColors.ChipBg)
                                            .padding(horizontal = 5.dp, vertical = 2.5.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = s.roleJp,
                                            style = SumoTightTextStyle,
                                            fontSize = 10.sp,
                                            lineHeight = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isOyakata) SumoColors.Gold else SumoColors.Indigo,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                    Text(
                                        s.name,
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
                                if (!s.titleGrade.isNullOrBlank() || !s.formerShikona.isNullOrBlank()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        s.titleGrade?.ifBlank { null }?.let { g ->
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(Color(0xFFF2F4F7))
                                                    .padding(horizontal = 5.dp, vertical = 2.5.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(g, style = SumoTightTextStyle, fontSize = 10.5.sp, lineHeight = 12.5.sp, color = SumoColors.MutedText, maxLines = 1, softWrap = false)
                                            }
                                        }
                                        s.formerShikona?.ifBlank { null }?.let { fs ->
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(SumoColors.GoldSoft)
                                                    .padding(horizontal = 5.dp, vertical = 2.5.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text("元$fs", style = SumoTightTextStyle, fontSize = 10.5.sp, lineHeight = 12.5.sp, fontWeight = FontWeight.SemiBold, color = SumoColors.AwardGold, maxLines = 1, softWrap = false)
                                            }
                                        }
                                    }
                                }
                            }
                            ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 11.dp)
                        }
                        }
                    }
                }

                if (roster.isNotEmpty()) {
                    item { SectionBanner("所属現役力士", "${roster.size}名") }
                    items(rosterRows, key = { row -> "rk_${row.first().nskId}" }) { rowItems ->
                        AdaptiveGridRow(
                            rowItems = rowItems,
                            columns = detailCols,
                            horizontalSpacing = 8.dp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp)
                        ) { r, itemMod ->
                        val cleanName = remember(r.shikona) { cleanShikonaDisplay(r.shikona).ifBlank { r.shikona } }
                        val showDivBadge = r.division.isNotBlank() && !r.rankName.contains(r.division)
                        Row(
                            modifier = itemMod
                                .defaultMinSize(minHeight = 68.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                .let { m -> if (r.rikishiId != null) m.clickable { onOpenRikishi(r.rikishiId) } else m }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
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
                                    .clip(RoundedCornerShape(7.dp))
                                    .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(7.dp)),
                                alignment = Alignment.TopCenter,
                                placeholderText = cleanName
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    cleanName,
                                    style = SumoTightTextStyle,
                                    fontSize = 15.sp,
                                    lineHeight = 17.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = SumoColors.Heading,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (showDivBadge) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(SumoColors.ChipBg)
                                                .padding(horizontal = 5.dp, vertical = 2.5.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(r.division, style = SumoTightTextStyle, fontSize = 10.5.sp, lineHeight = 12.5.sp, fontWeight = FontWeight.SemiBold, color = SumoColors.Indigo, maxLines = 1, softWrap = false)
                                        }
                                    }
                                    Text(
                                        r.rankName,
                                        style = SumoTightTextStyle,
                                        fontSize = 11.5.sp,
                                        lineHeight = 14.sp,
                                        color = SumoColors.MutedText,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (r.rikishiId != null) {
                                ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 11.dp)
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

    val st = selectedStaff
    if (st != null) {
        AlertDialog(
            onDismissRequest = { selectedStaff = null },
            containerColor = SumoColors.Page,
            title = { Text("${st.roleJp} ${st.name}", fontWeight = FontWeight.Bold, color = SumoColors.Heading) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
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
                                .clip(RoundedCornerShape(8.dp))
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(8.dp))
                                .clickable { fullscreenPhoto = st.photoLocalPath!! to "${st.roleJp} ${st.name}" },
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    InfoKeyValueRow("かな", st.nameKana, outerHorizontalPadding = 0.dp, keyWidth = 68.dp)
                    InfoKeyValueRow("階級・職務", st.titleGrade, outerHorizontalPadding = 0.dp, keyWidth = 68.dp)
                    InfoKeyValueRow("本名", st.realName, outerHorizontalPadding = 0.dp, keyWidth = 68.dp)
                    InfoKeyValueRow("生年月日", formatBirthDateJp(st.birthDateRaw, null), outerHorizontalPadding = 0.dp, keyWidth = 68.dp)
                    val stBp = formatBirthplace(st.shusshin)
                    val stBpKey = extractBirthplaceFilterKey(stBp)
                    InfoKeyValueRow(
                        "出身地",
                        formatArrowChainNoSplit(stBp),
                        onClick = stBpKey?.let { key ->
                            {
                                selectedStaff = null
                                nav.openSearchFiltered(null, key, null, null)
                            }
                        },
                        outerHorizontalPadding = 0.dp,
                        keyWidth = 68.dp,
                        collapsibleMaxLines = 2
                    )
                    val cleanDebut = st.debutRaw?.trim()?.ifBlank { null }
                    val cleanHired = st.hiredDateRaw?.trim()?.ifBlank { null }
                    val debutOrHire = cleanDebut ?: cleanHired
                    // Only link genuine rikishi debut bashos that actually exist in the local basho table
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
                    InfoKeyValueRow(
                        if (cleanDebut != null) "初土俵" else "採用",
                        debutOrHire,
                        onClick = debutBashoId?.let { bid ->
                            {
                                selectedStaff = null
                                nav.openBanzuke(bid)
                            }
                        },
                        outerHorizontalPadding = 0.dp,
                        keyWidth = 68.dp
                    )
                    InfoKeyValueRow(
                        "元四股名",
                        st.formerShikona,
                        onClick = st.linkedRikishiId?.let { rid ->
                            {
                                selectedStaff = null
                                onOpenRikishi(rid)
                            }
                        },
                        outerHorizontalPadding = 0.dp,
                        keyWidth = 68.dp
                    )
                    InfoKeyValueRow("元最高位", st.formerHighestRank, outerHorizontalPadding = 0.dp, keyWidth = 68.dp)
                    InfoKeyValueRow(
                        "生涯戦歴",
                        remember(st.careerRecordRaw) { formatRecordLineNoSplit(st.careerRecordRaw) },
                        outerHorizontalPadding = 0.dp,
                        keyWidth = 68.dp
                    )
                    val staffHistFormatted = remember(st.nameHistory) { formatArrowChainNoSplit(st.nameHistory) }
                    val staffHistCount = remember(st.nameHistory) {
                        st.nameHistory?.split('→')?.count { it.isNotBlank() } ?: 0
                    }
                    InfoKeyValueRow(
                        "名跡履歴",
                        staffHistFormatted,
                        outerHorizontalPadding = 0.dp,
                        keyWidth = 68.dp,
                        collapsibleMaxLines = 2,
                        expandCountLabel = if (staffHistCount >= 3) "全${staffHistCount}件" else null
                    )
                }
            },
            confirmButton = {
                Row {
                    if (st.linkedRikishiId != null) {
                        TextButton(onClick = {
                            val rid = st.linkedRikishiId
                            selectedStaff = null
                            onOpenRikishi(rid)
                        }) { Text("力士情報へ", fontWeight = FontWeight.Bold, color = SumoColors.Link) }
                    }
                    TextButton(onClick = { selectedStaff = null }) { Text("閉じる", fontWeight = FontWeight.Bold, color = SumoColors.Indigo) }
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
