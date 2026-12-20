package com.grandsumo.app.ui.screens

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.RikishiSummary
import com.grandsumo.app.data.SearchFilterOptions
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.components.CheckIconGlyph
import com.grandsumo.app.ui.components.CloseIconGlyph
import com.grandsumo.app.ui.components.DropdownArrowGlyph
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.extractBirthplaceFilterKey
import com.grandsumo.app.ui.components.formatBirthplace
import com.grandsumo.app.ui.components.formatHeyaName
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.SumoColors
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import java.text.NumberFormat
import java.util.Locale

@Composable
fun SearchScreen(
    db: SumoDatabase,
    initialHeya: String? = null,
    initialBirthplace: String? = null,
    initialRankTier: String? = null,
    initialUniversity: String? = null,
    onBack: (() -> Unit)?,
    onOpenRikishi: (Int) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var retiredFilter by remember { mutableIntStateOf(0) } // 0=全時代, 1=現役, 2=引退
    var selectedHeya by remember(initialHeya) { mutableStateOf(initialHeya) }
    var selectedBirthplace by remember(initialBirthplace) { mutableStateOf(initialBirthplace) }
    var selectedRankTier by remember(initialRankTier) { mutableStateOf(initialRankTier) }
    var selectedUni by remember(initialUniversity) { mutableStateOf(initialUniversity) }
    var sortMode by remember { mutableStateOf("default") }

    var heyaExpanded by remember { mutableStateOf(false) }
    var birthplaceExpanded by remember { mutableStateOf(false) }
    var rankExpanded by remember { mutableStateOf(false) }
    var uniExpanded by remember { mutableStateOf(false) }
    var sortExpanded by remember { mutableStateOf(false) }

    var options by remember { mutableStateOf(SearchFilterOptions(emptyList(), emptyList(), emptyList())) }
    var results by remember { mutableStateOf<List<RikishiSummary>>(emptyList()) }
    var totalCount by remember { mutableIntStateOf(0) }
    var hasLoaded by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val pageSize = 80
    val numberFmt = remember { NumberFormat.getNumberInstance(Locale.US) }

    val rankTierOptions = remember {
        listOf("横綱", "大関", "関脇", "小結", "前頭", "十両", "幕下", "三段目", "序二段", "序ノ口")
    }
    val sortOptions = remember {
        listOf(
            "default" to "標準",
            "makuuchi_wins" to "幕内勝利順",
            "career_wins" to "通算勝利順",
            "yusho" to "優勝回数順"
        )
    }

    LaunchedEffect(Unit) { options = db.getSearchFilterOptions() }
    LaunchedEffect(query, retiredFilter, selectedHeya, selectedBirthplace, selectedRankTier, selectedUni, sortMode) {
        loadingMore = false
        val page = db.searchRikishi(
            query = query,
            retiredFilter = retiredFilter,
            heya = selectedHeya,
            birthplace = selectedBirthplace,
            highestRankTier = selectedRankTier,
            university = selectedUni,
            sortMode = sortMode,
            limit = pageSize,
            offset = 0
        )
        results = page.items
        totalCount = page.totalCount
        hasLoaded = true
        listState.scrollToItem(0)
    }

    // Seamless infinite scroll: automatically load next 80 wrestlers as user scrolls near bottom
    LaunchedEffect(listState, query, retiredFilter, selectedHeya, selectedBirthplace, selectedRankTier, selectedUni, sortMode) {
        snapshotFlow {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible to results.size
        }
            .distinctUntilChanged()
            .filter { (lastVisible, loaded) -> loaded > 0 && loaded < totalCount && lastVisible >= loaded - 12 }
            .collect {
                if (!loadingMore && results.size < totalCount) {
                    loadingMore = true
                    val next = db.searchRikishi(
                        query = query,
                        retiredFilter = retiredFilter,
                        heya = selectedHeya,
                        birthplace = selectedBirthplace,
                        highestRankTier = selectedRankTier,
                        university = selectedUni,
                        sortMode = sortMode,
                        limit = pageSize,
                        offset = results.size
                    )
                    if (next.items.isNotEmpty()) {
                        val existingIds = results.mapTo(HashSet(results.size)) { it.id }
                        results = results + next.items.filter { existingIds.add(it.id) }
                    }
                    totalCount = next.totalCount
                    loadingMore = false
                }
            }
    }

    val hasAnyFilter = query.isNotBlank() || retiredFilter != 0 || selectedHeya != null ||
        selectedBirthplace != null || selectedRankTier != null || selectedUni != null || sortMode != "default"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(title = "力士検索", onBack = onBack)

        Column(
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 5.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("例：大の里 / 白鵬 / hakuho / 秋田市 / 日大", fontSize = 13.sp) },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { query = "" }
                                .padding(8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CloseIconGlyph(color = SumoColors.MutedText, size = 13.dp)
                        }
                    }
                } else null,
                modifier = Modifier.fillMaxWidth()
            )

            // Tray 1: Status (全時代 / 現役 / 引退) + Sort dropdown (4 equal buttons)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFFE6EBF3))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(0 to "全時代", 1 to "現役", 2 to "引退").forEach { (code, lbl) ->
                    val sel = retiredFilter == code
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(32.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (sel) SumoColors.Indigo else SumoColors.CardBg.copy(alpha = 0.88f))
                            .border(
                                width = if (sel) 1.dp else 0.5.dp,
                                color = if (sel) SumoColors.Gold.copy(alpha = 0.75f) else Color.Transparent,
                                shape = RoundedCornerShape(7.dp)
                            )
                            .clickable { retiredFilter = code },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            lbl,
                            fontSize = 11.5.sp,
                            fontWeight = if (sel) FontWeight.ExtraBold else FontWeight.SemiBold,
                            color = if (sel) Color.White else SumoColors.Text
                        )
                    }
                }
                Box(modifier = Modifier.weight(1f)) {
                    val sortLbl = sortOptions.firstOrNull { it.first == sortMode }?.second ?: "標準"
                    val sortActive = sortMode != "default" || sortExpanded
                    SearchDropdownTrigger(
                        label = if (sortMode == "default") "並び順" else sortLbl,
                        active = sortActive,
                        isGoldStyle = true,
                        expanded = sortExpanded,
                        onClick = { sortExpanded = true }
                    )
                    DropdownMenu(
                        expanded = sortExpanded,
                        onDismissRequest = { sortExpanded = false },
                        containerColor = SumoColors.CardBg
                    ) {
                        sortOptions.forEach { (key, lbl) ->
                            val sel = key == sortMode
                            DropdownMenuItem(
                                text = {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (sel) CheckIconGlyph(color = SumoColors.AwardGold, size = 12.dp)
                                        Text(
                                            text = lbl,
                                            fontSize = 13.sp,
                                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                            color = if (sel) SumoColors.AwardGold else SumoColors.Heading
                                        )
                                    }
                                },
                                onClick = { sortMode = key; sortExpanded = false },
                                modifier = Modifier.background(if (sel) SumoColors.GoldSoft else Color.Transparent)
                            )
                        }
                    }
                }
            }

            // Tray 2: 4 equal-width filter dropdowns (部屋 / 出身 / 最高位 / 大学)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFFE6EBF3))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    SearchDropdownTrigger(
                        label = selectedHeya ?: "部屋",
                        active = selectedHeya != null || heyaExpanded,
                        expanded = heyaExpanded,
                        onClick = { heyaExpanded = true }
                    )
                    SearchFilterMenu(
                        expanded = heyaExpanded,
                        onDismiss = { heyaExpanded = false },
                        allLabel = "すべての部屋（${options.heyas.size}）",
                        items = options.heyas,
                        selected = selectedHeya,
                        onSelect = { selectedHeya = it; heyaExpanded = false }
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    SearchDropdownTrigger(
                        label = selectedBirthplace ?: "出身地",
                        active = selectedBirthplace != null || birthplaceExpanded,
                        expanded = birthplaceExpanded,
                        onClick = { birthplaceExpanded = true }
                    )
                    SearchFilterMenu(
                        expanded = birthplaceExpanded,
                        onDismiss = { birthplaceExpanded = false },
                        allLabel = "すべての出身地（${options.birthplaces.size}）",
                        items = options.birthplaces,
                        selected = selectedBirthplace,
                        onSelect = { selectedBirthplace = it; birthplaceExpanded = false }
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    SearchDropdownTrigger(
                        label = selectedRankTier ?: "最高位",
                        active = selectedRankTier != null || rankExpanded,
                        expanded = rankExpanded,
                        onClick = { rankExpanded = true }
                    )
                    SearchFilterMenu(
                        expanded = rankExpanded,
                        onDismiss = { rankExpanded = false },
                        allLabel = "すべての最高位",
                        items = rankTierOptions,
                        selected = selectedRankTier,
                        onSelect = { selectedRankTier = it; rankExpanded = false }
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    SearchDropdownTrigger(
                        label = selectedUni ?: "大学",
                        active = selectedUni != null || uniExpanded,
                        expanded = uniExpanded,
                        onClick = { uniExpanded = true }
                    )
                    SearchFilterMenu(
                        expanded = uniExpanded,
                        onDismiss = { uniExpanded = false },
                        allLabel = "すべての大学（${options.universities.size}）",
                        items = options.universities,
                        selected = selectedUni,
                        onSelect = { selectedUni = it; uniExpanded = false }
                    )
                }
            }

            // Compact count + 1-tap reset bar
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (results.size < totalCount) {
                        "該当 ${numberFmt.format(totalCount)}名（${numberFmt.format(results.size)}名表示中）"
                    } else {
                        "該当 ${numberFmt.format(totalCount)}名"
                    },
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SumoColors.MutedText
                )
                if (hasAnyFilter) {
                    Text(
                        "条件をリセット",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = SumoColors.Crimson,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(SumoColors.CrimsonSoft)
                            .clickable {
                                query = ""
                                retiredFilter = 0
                                selectedHeya = null
                                selectedBirthplace = null
                                selectedRankTier = null
                                selectedUni = null
                                sortMode = "default"
                            }
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (hasLoaded && results.isEmpty()) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
                            Text("条件に一致する力士が見つかりません", fontSize = 13.sp, color = SumoColors.MutedText)
                        }
                    }
                }
                items(results, key = { it.id }) { r ->
                    val stat = when (sortMode) {
                        "career_wins" -> r.careerWins?.takeIf { it > 0 }?.let { "通算${it}勝" }
                        "yusho" -> r.yushoMakuuchi?.takeIf { it > 0 }?.let { "優勝${it}回" }
                        else -> null
                    }
                    RikishiSummaryRow(db = db, r = r, trailingStat = stat, onClick = { onOpenRikishi(r.id) })
                }
                if (results.size < totalCount) {
                    item(key = "load_more_footer") {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                if (loadingMore) "読み込み中..." else "スクロールで続きを表示（残り ${numberFmt.format(totalCount - results.size)}名）",
                                fontSize = 12.sp,
                                color = SumoColors.MutedText
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(20.dp)) }
            }
            ScrollToTopFab(listState)
        }
    }
}

@Composable
private fun SearchDropdownTrigger(
    label: String,
    active: Boolean,
    expanded: Boolean,
    isGoldStyle: Boolean = false,
    onClick: () -> Unit
) {
    val activeBg = if (isGoldStyle) SumoColors.GoldSoft else SumoColors.CrimsonSoft
    val activeBorder = if (isGoldStyle) SumoColors.Gold else SumoColors.Crimson.copy(alpha = 0.65f)
    val activeText = if (isGoldStyle) SumoColors.AwardGold else SumoColors.Crimson
    val fg = if (active) activeText else SumoColors.Heading

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (active) activeBg else SumoColors.CardBg.copy(alpha = 0.88f))
            .border(
                width = if (active) 1.dp else 0.5.dp,
                color = if (active) activeBorder else Color.Transparent,
                shape = RoundedCornerShape(7.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        DropdownArrowGlyph(expanded = expanded, color = fg, size = 9.dp)
    }
}

@Composable
private fun SearchFilterMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    allLabel: String,
    items: List<String>,
    selected: String?,
    onSelect: (String?) -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = SumoColors.CardBg,
        modifier = Modifier.heightIn(max = 340.dp)
    ) {
        DropdownMenuItem(
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (selected == null) CheckIconGlyph(color = SumoColors.Indigo, size = 12.dp)
                    Text(
                        text = allLabel,
                        fontSize = 13.sp,
                        fontWeight = if (selected == null) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected == null) SumoColors.Indigo else SumoColors.Heading
                    )
                }
            },
            onClick = { onSelect(null) },
            modifier = Modifier.background(if (selected == null) SumoColors.IndigoSoft else Color.Transparent)
        )
        HorizontalDivider(color = SumoColors.TableBorder, thickness = 0.6.dp)
        items.forEach { opt ->
            val sel = opt == selected
            DropdownMenuItem(
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (sel) CheckIconGlyph(color = SumoColors.Crimson, size = 12.dp)
                        Text(
                            text = opt,
                            fontSize = 13.sp,
                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                            color = if (sel) SumoColors.Crimson else SumoColors.Heading
                        )
                    }
                },
                onClick = { onSelect(opt) },
                modifier = Modifier.background(if (sel) SumoColors.CrimsonSoft else Color.Transparent)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RikishiSummaryRow(db: SumoDatabase, r: RikishiSummary, trailingStat: String? = null, onClick: () -> Unit) {
    val nav = LocalSumoNavigator.current
    val statText = when {
        !trailingStat.isNullOrBlank() -> trailingStat
        r.makuuchiWins != null && r.makuuchiWins > 0 -> "幕内${r.makuuchiWins}勝"
        else -> null
    }
    val isActive = !r.isRetired && !r.currentRank.isNullOrBlank()
    val rankLabel = if (isActive) "現役 ${r.currentRank}" else r.highestRank?.let { "最高位 $it" }
    val heyaDisplay = formatHeyaName(r.heyaName, withSuffix = false)
    val bpDisplay = formatBirthplace(r.shusshin)
    val bpKey = extractBirthplaceFilterKey(bpDisplay)
    val uniDisplay = r.university?.ifBlank { null }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .defaultMinSize(minHeight = 76.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(SumoColors.CardBg)
            .border(0.9.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LocalSumoImage(
            db = db,
            localPath = r.thumbLocalPath ?: r.photoLocalPath ?: r.sumodbPhotoLocalPath,
            contentDescription = r.shikona,
            modifier = Modifier
                .width(46.dp)
                .height(58.dp)
                .clip(RoundedCornerShape(8.dp))
                .border(0.6.dp, SumoColors.TableBorder, RoundedCornerShape(8.dp)),
            alignment = Alignment.TopCenter,
            placeholderText = r.shikona
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Row 1: Identity (Shikona + Kana) + Key stat pill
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
                    Text(r.shikona, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = SumoColors.Heading)
                    if (!r.shikonaKana.isNullOrBlank()) {
                        Text(r.shikonaKana, fontSize = 10.5.sp, color = SumoColors.MutedText)
                    }
                }
                if (!statText.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (!trailingStat.isNullOrBlank()) SumoColors.GoldSoft else SumoColors.IndigoSoft)
                            .border(
                                0.6.dp,
                                if (!trailingStat.isNullOrBlank()) SumoColors.Gold.copy(alpha = 0.6f) else SumoColors.TableBorder,
                                RoundedCornerShape(5.dp)
                            )
                            .padding(horizontal = 6.dp, vertical = 1.5.dp)
                    ) {
                        Text(
                            text = statText,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (!trailingStat.isNullOrBlank()) SumoColors.AwardGold else SumoColors.Indigo,
                            softWrap = false
                        )
                    }
                }
            }

            // Row 2: Sumo Status chips (Rank + Stable + optional University — no slash soup)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                if (!rankLabel.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (isActive) Color(0xFFEEF2F8) else Color(0xFFF2F4F7))
                            .padding(horizontal = 5.dp, vertical = 1.5.dp)
                    ) {
                        Text(
                            text = rankLabel,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isActive) SumoColors.Indigo else SumoColors.MutedText,
                            softWrap = false
                        )
                    }
                }
                if (!heyaDisplay.isNullOrBlank() && !r.heyaName.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFFF0F5FD))
                            .clickable { nav.openHeyaByName(r.heyaName) }
                            .padding(horizontal = 5.dp, vertical = 1.5.dp)
                    ) {
                        Text(
                            text = heyaDisplay,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = SumoColors.Link,
                            softWrap = false
                        )
                    }
                }
                if (!uniDisplay.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFFF8F5EE))
                            .clickable { nav.openSearchFiltered(null, null, null, uniDisplay) }
                            .padding(horizontal = 5.dp, vertical = 1.5.dp)
                    ) {
                        Text(
                            text = uniDisplay,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = SumoColors.Link,
                            softWrap = false
                        )
                    }
                }
            }

            // Row 3: Full-width official birthplace (dedicated row so long town/foreign names never collide)
            if (!bpDisplay.isNullOrBlank()) {
                Text(
                    text = bpDisplay,
                    fontSize = 11.sp,
                    color = if (bpKey != null) SumoColors.Link else SumoColors.MutedText,
                    modifier = if (bpKey != null) {
                        Modifier.clickable { nav.openSearchFiltered(null, bpKey, null, null) }
                    } else Modifier
                )
            }
        }
    }
}
