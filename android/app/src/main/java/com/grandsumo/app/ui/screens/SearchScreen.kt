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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import com.grandsumo.app.ui.components.BindTabReselectScrollToTop
import com.grandsumo.app.ui.components.CheckIconGlyph
import com.grandsumo.app.ui.components.CloseIconGlyph
import com.grandsumo.app.ui.components.DropdownArrowGlyph
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.StatusDotGlyph
import com.grandsumo.app.ui.components.SumoSearchField
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.cleanShikonaDisplay
import com.grandsumo.app.ui.components.extractBirthplaceFilterKey
import com.grandsumo.app.ui.components.formatBirthplace
import com.grandsumo.app.ui.components.formatHeyaName
import com.grandsumo.app.ui.components.normalizeCompactRankName
import com.grandsumo.app.ui.theme.AdaptiveGridRow
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.capture.LongCaptureController
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberLazyCaptureTarget
import com.grandsumo.app.ui.theme.LocalIsCapturing
import com.grandsumo.app.ui.theme.SumoColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import java.text.NumberFormat
import java.util.Locale

private enum class SearchFilterPickerType { HEYA, BIRTHPLACE, RANK, UNI }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    db: SumoDatabase,
    initialHeya: String? = null,
    initialBirthplace: String? = null,
    initialRankTier: String? = null,
    initialUniversity: String? = null,
    onBack: (() -> Unit)?,
    onOpenRikishi: (Int) -> Unit,
    onActiveFilterChanged: ((
        query: String,
        retiredFilter: Int,
        heya: String?,
        birthplace: String?,
        rankTier: String?,
        university: String?,
        sortMode: String
    ) -> Unit)? = null
) {
    val dataRevision = LocalDataRevision.current
    val normalizedInitHeya = remember(initialHeya) { initialHeya?.trim()?.removeSuffix("部屋")?.ifBlank { null } }

    var query by rememberSaveable(normalizedInitHeya, initialBirthplace, initialRankTier, initialUniversity) { mutableStateOf("") }
    var retiredFilter by rememberSaveable(normalizedInitHeya, initialBirthplace, initialRankTier, initialUniversity) { mutableIntStateOf(0) }
    var selectedHeya by rememberSaveable(normalizedInitHeya) { mutableStateOf(normalizedInitHeya) }
    var selectedBirthplace by rememberSaveable(initialBirthplace) { mutableStateOf(initialBirthplace) }
    var selectedRankTier by rememberSaveable(initialRankTier) { mutableStateOf(initialRankTier) }
    var selectedUni by rememberSaveable(initialUniversity) { mutableStateOf(initialUniversity) }
    var sortMode by rememberSaveable(normalizedInitHeya, initialBirthplace, initialRankTier, initialUniversity) { mutableStateOf("default") }

    var activePicker by remember { mutableStateOf<SearchFilterPickerType?>(null) }
    var sortExpanded by remember { mutableStateOf(false) }

    val pageSize = 80
    val initialPeek = remember {
        db.peekSearchRikishi(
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
    }

    var options by remember { mutableStateOf(db.peekSearchFilterOptions() ?: SearchFilterOptions(emptyList(), emptyList(), emptyList())) }
    var results by remember { mutableStateOf(initialPeek?.items ?: emptyList()) }
    var totalCount by remember { mutableIntStateOf(initialPeek?.totalCount ?: 0) }
    var hasLoaded by remember { mutableStateOf(initialPeek != null) }
    var isInitialLoading by remember { mutableStateOf(initialPeek == null) }
    var loadingMore by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(initialPeek != null && initialPeek.items.size < initialPeek.totalCount) }
    var searchGeneration by remember { mutableIntStateOf(0) }
    var lastLoadedSignature by rememberSaveable(normalizedInitHeya, initialBirthplace, initialRankTier, initialUniversity) {
        mutableStateOf(
            if (initialPeek != null) "$query|$retiredFilter|$selectedHeya|$selectedBirthplace|$selectedRankTier|$selectedUni|$sortMode" else ""
        )
    }
    var lastLoadedRev by remember { mutableIntStateOf(if (initialPeek != null) dataRevision else -1) }

    val listState = rememberLazyListState()
    BindTabReselectScrollToTop(listState)
    LaunchedEffect(query, retiredFilter, selectedHeya, selectedBirthplace, selectedRankTier, selectedUni, sortMode) {
        onActiveFilterChanged?.invoke(
            query,
            retiredFilter,
            selectedHeya,
            selectedBirthplace,
            selectedRankTier,
            selectedUni,
            sortMode
        )
    }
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

    LaunchedEffect(dataRevision) {
        val peekedOpts = db.peekSearchFilterOptions()
        if (peekedOpts != null) {
            options = peekedOpts
        } else {
            options = db.getSearchFilterOptions()
        }
    }

    // Instant in-memory search (<3ms once index is warm) with short debounce & monotonic generation guard
    LaunchedEffect(query, retiredFilter, selectedHeya, selectedBirthplace, selectedRankTier, selectedUni, sortMode, dataRevision) {
        val sig = "$query|$retiredFilter|$selectedHeya|$selectedBirthplace|$selectedRankTier|$selectedUni|$sortMode"
        if (hasLoaded && sig == lastLoadedSignature && lastLoadedRev == dataRevision && results.isNotEmpty()) {
            return@LaunchedEffect
        }
        val gen = ++searchGeneration
        // Only run synchronous peek when query is empty (avoids redundant main-thread scan on every keystroke!)
        if (query.isEmpty()) {
            val instant = db.peekSearchRikishi(
                query = "",
                retiredFilter = retiredFilter,
                heya = selectedHeya,
                birthplace = selectedBirthplace,
                highestRankTier = selectedRankTier,
                university = selectedUni,
                sortMode = sortMode,
                limit = pageSize,
                offset = 0
            )
            if (instant != null) {
                results = instant.items
                totalCount = instant.totalCount
                hasMore = instant.items.isNotEmpty() && instant.items.size < instant.totalCount
                hasLoaded = true
                isInitialLoading = false
                loadingMore = false
                if (lastLoadedSignature.isNotEmpty() && lastLoadedSignature != sig) {
                    listState.scrollToItem(0)
                }
                lastLoadedSignature = sig
                lastLoadedRev = dataRevision
                return@LaunchedEffect
            }
        }

        isInitialLoading = !hasLoaded
        loadingMore = false
        if (query.isNotEmpty()) {
            delay(if (db.isSearchIndexReady()) 40 else 120)
        }
        try {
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
            if (gen == searchGeneration) {
                results = page.items
                totalCount = page.totalCount
                hasMore = page.items.isNotEmpty() && page.items.size < page.totalCount
                hasLoaded = true
                if (lastLoadedSignature.isNotEmpty() && lastLoadedSignature != sig) {
                    listState.scrollToItem(0)
                }
                lastLoadedSignature = sig
                lastLoadedRev = dataRevision
            }
        } finally {
            if (gen == searchGeneration) {
                isInitialLoading = false
            }
        }
    }

    val layout = LocalSumoWindowLayout.current
    val gridCols = layout.listColumns
    val isWideFilterBar = layout.contentWidthDp >= 780.dp
    val isCapturing = LocalIsCapturing.current

    // Race-free infinite scroll: paused while LongCaptureEngine scrolls or while a new query debounce is pending
    LaunchedEffect(listState, gridCols, query, retiredFilter, selectedHeya, selectedBirthplace, selectedRankTier, selectedUni, sortMode, dataRevision, isCapturing) {
        if (isCapturing) return@LaunchedEffect
        val currentSig = "$query|$retiredFilter|$selectedHeya|$selectedBirthplace|$selectedRankTier|$selectedUni|$sortMode"
        snapshotFlow {
            val loaded = results.size
            val total = totalCount
            if (isInitialLoading || !hasMore || loaded == 0 || loaded >= total ||
                lastLoadedSignature != currentSig || lastLoadedRev != dataRevision
            ) {
                false
            } else {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                val rowCount = (loaded + gridCols - 1) / gridCols
                lastVisible >= (rowCount - 6).coerceAtLeast(0)
            }
        }
            .distinctUntilChanged()
            .filter { it }
            .collect {
                if (!isInitialLoading && !loadingMore && hasMore && results.size < totalCount &&
                    lastLoadedSignature == currentSig && lastLoadedRev == dataRevision
                ) {
                    val genAtStart = searchGeneration
                    loadingMore = true
                    try {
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
                        if (genAtStart == searchGeneration) {
                            if (next.items.isNotEmpty()) {
                                val existingIds = results.mapTo(HashSet(results.size)) { it.id }
                                val merged = results + next.items.filter { existingIds.add(it.id) }
                                results = merged
                                totalCount = next.totalCount
                                hasMore = merged.size < next.totalCount
                            } else {
                                hasMore = false
                            }
                        }
                    } finally {
                        loadingMore = false
                    }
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

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = if (gridCols > 1) 1160.dp else 780.dp)
                    .fillMaxSize()
            ) {
        val hPad = layout.horizontalPadding
        Column(
            modifier = Modifier.padding(start = hPad, end = hPad, top = 8.dp, bottom = 5.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SumoSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "四股名・かな・旧四股名・本名で検索",
                modifier = Modifier.fillMaxWidth()
            )

            val trayFontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            val trayBtnSp = if (trayFontScale > 1.12f) {
                (11.5f * (1.10f / trayFontScale).coerceIn(0.82f, 0.94f)).sp
            } else {
                11.5.sp
            }
            val tray1: @Composable (Modifier) -> Unit = { m ->
                Row(
                    modifier = m
                        .clip(RoundedCornerShape(10.dp))
                        .background(SumoColors.TrayBg)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(0 to "全時代", 1 to "現役", 2 to "引退").forEach { (code, lbl) ->
                        val sel = retiredFilter == code
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 32.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (sel) SumoColors.Indigo else SumoColors.CardBg.copy(alpha = 0.88f))
                                .border(
                                    width = if (sel) 1.dp else 0.5.dp,
                                    color = if (sel) SumoColors.Gold.copy(alpha = 0.75f) else Color.Transparent,
                                    shape = RoundedCornerShape(7.dp)
                                )
                                .clickable { retiredFilter = code }
                                .padding(horizontal = 2.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                lbl,
                                style = SumoTightTextStyle,
                                fontSize = trayBtnSp,
                                lineHeight = (trayBtnSp.value + 1.5f).sp,
                                fontWeight = if (sel) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = if (sel) Color.White else SumoColors.Text,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        val sortActive = sortMode != "default" || sortExpanded
                        SearchDropdownTrigger(
                            label = "並び順",
                            active = sortActive,
                            hasSelection = sortMode != "default",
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
                                                style = SumoTightTextStyle,
                                                fontSize = 13.sp,
                                                lineHeight = 16.sp,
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
            }

            val tray2: @Composable (Modifier) -> Unit = { m ->
                Row(
                    modifier = m
                        .clip(RoundedCornerShape(10.dp))
                        .background(SumoColors.TrayBg)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        SearchDropdownTrigger(
                            label = "部屋",
                            active = selectedHeya != null || activePicker == SearchFilterPickerType.HEYA,
                            hasSelection = selectedHeya != null,
                            expanded = activePicker == SearchFilterPickerType.HEYA,
                            onClick = { activePicker = SearchFilterPickerType.HEYA }
                        )
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        SearchDropdownTrigger(
                            label = "出身地",
                            active = selectedBirthplace != null || activePicker == SearchFilterPickerType.BIRTHPLACE,
                            hasSelection = selectedBirthplace != null,
                            expanded = activePicker == SearchFilterPickerType.BIRTHPLACE,
                            onClick = { activePicker = SearchFilterPickerType.BIRTHPLACE }
                        )
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        SearchDropdownTrigger(
                            label = "最高位",
                            active = selectedRankTier != null || activePicker == SearchFilterPickerType.RANK,
                            hasSelection = selectedRankTier != null,
                            expanded = activePicker == SearchFilterPickerType.RANK,
                            onClick = { activePicker = SearchFilterPickerType.RANK }
                        )
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        SearchDropdownTrigger(
                            label = "大学",
                            active = selectedUni != null || activePicker == SearchFilterPickerType.UNI,
                            hasSelection = selectedUni != null,
                            expanded = activePicker == SearchFilterPickerType.UNI,
                            onClick = { activePicker = SearchFilterPickerType.UNI }
                        )
                    }
                }
            }

            if (isWideFilterBar) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    tray1(Modifier.weight(1f))
                    tray2(Modifier.weight(1f))
                }
            } else {
                tray1(Modifier.fillMaxWidth())
                tray2(Modifier.fillMaxWidth())
            }

            // Full untruncated active filter chips (1-tap removal)
            val activeChips = buildList<Triple<String, Boolean, () -> Unit>> {
                if (sortMode != "default") {
                    val lbl = sortOptions.firstOrNull { it.first == sortMode }?.second ?: sortMode
                    add(Triple("並び: $lbl", true) { sortMode = "default" })
                }
                selectedHeya?.let { add(Triple("部屋: ${formatHeyaName(it, withSuffix = true) ?: it}", false) { selectedHeya = null }) }
                selectedBirthplace?.let { add(Triple("出身: $it", false) { selectedBirthplace = null }) }
                selectedRankTier?.let { add(Triple("最高位: $it", false) { selectedRankTier = null }) }
                selectedUni?.let { add(Triple("大学: $it", false) { selectedUni = null }) }
            }
            if (activeChips.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    activeChips.forEach { (txt, isGold, onRemove) ->
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (isGold) SumoColors.GoldSoft else SumoColors.IndigoSoft)
                                .border(
                                    0.7.dp,
                                    if (isGold) SumoColors.Gold else SumoColors.Indigo.copy(alpha = 0.35f),
                                    RoundedCornerShape(7.dp)
                                )
                                .clickable(onClick = onRemove)
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                txt,
                                style = SumoTightTextStyle,
                                fontSize = 11.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isGold) SumoColors.AwardGold else SumoColors.Indigo,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            CloseIconGlyph(
                                color = if (isGold) SumoColors.AwardGold else SumoColors.Indigo,
                                size = 9.dp
                            )
                        }
                    }
                }
            }

            // Compact count + 1-tap reset bar
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (!hasLoaded) "" else "該当 ${numberFmt.format(totalCount)}名",
                    style = SumoTightTextStyle,
                    fontSize = 11.5.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SumoColors.MutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (hasAnyFilter) {
                    Text(
                        "条件をリセット",
                        style = SumoTightTextStyle,
                        fontSize = 11.5.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = SumoColors.Crimson,
                        maxLines = 1,
                        softWrap = false,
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
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                }
            }
        }

        val resultRows = remember(results, gridCols) { results.chunked(gridCols) }
        val searchCaptureTarget = rememberLazyCaptureTarget(
            listState = listState,
            title = "力士検索",
            itemCount = totalCount,
            loadedCount = results.size,
            alwaysFull = false,
            largeListThreshold = 20,
            maxSelectableCount = 150,
            countUnit = "名",
            countPresets = LongCaptureController.DEFAULT_COUNT_PRESETS,
            defaultCount = 50,
            headerItemCount = 0,
            itemsPerRow = gridCols,
            ensureLoadedCount = { needed ->
                val targetCap = needed.coerceAtMost(totalCount)
                if (results.size < targetCap) {
                    val extraNeeded = (targetCap - results.size).coerceAtMost(240)
                    val extra = db.searchRikishi(
                        query = query,
                        retiredFilter = retiredFilter,
                        heya = selectedHeya,
                        birthplace = selectedBirthplace,
                        highestRankTier = selectedRankTier,
                        university = selectedUni,
                        sortMode = sortMode,
                        limit = extraNeeded,
                        offset = results.size
                    )
                    if (extra.items.isNotEmpty()) {
                        val existingIds = results.mapTo(HashSet(results.size + extra.items.size)) { it.id }
                        val merged = results + extra.items.filter { existingIds.add(it.id) }
                        results = merged
                        totalCount = extra.totalCount
                        hasMore = merged.size < extra.totalCount
                    }
                }
            }
        )
        Box(modifier = Modifier.weight(1f)) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().captureViewport(searchCaptureTarget), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!hasLoaded && isInitialLoading) {
                    item(key = "srch_loading", contentType = "loading") {
                        Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = SumoColors.Indigo)
                        }
                    }
                } else if (hasLoaded && !isInitialLoading && results.isEmpty()) {
                    item(key = "srch_empty", contentType = "empty") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(36.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("条件に一致する力士が見つかりません", fontSize = 13.sp, color = SumoColors.MutedText)
                            if (hasAnyFilter) {
                                Text(
                                    "条件をリセット",
                                    style = SumoTightTextStyle,
                                    fontSize = 12.sp,
                                    lineHeight = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.Crimson,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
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
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
                items(
                    items = resultRows,
                    key = { row -> row.first().id },
                    contentType = { "rikishi_row_$gridCols" }
                ) { rowItems ->
                    AdaptiveGridRow(
                        rowItems = rowItems,
                        columns = gridCols,
                        horizontalSpacing = 8.dp,
                        modifier = Modifier.padding(horizontal = hPad)
                    ) { r, itemMod ->
                        val stat = when (sortMode) {
                            "makuuchi_wins" -> r.makuuchiWins?.takeIf { it > 0 }?.let { "幕内${it}勝" }
                            "career_wins" -> r.careerWins?.takeIf { it > 0 }?.let { "通算${it}勝" }
                            "yusho" -> r.yushoMakuuchi?.takeIf { it > 0 }?.let { "優勝${it}回" }
                            else -> null
                        }
                        RikishiSummaryRow(
                            db = db,
                            r = r,
                            trailingStat = stat,
                            highlightStatAsGold = sortMode == "yusho",
                            suppressFallbackStat = sortMode != "default",
                            modifier = itemMod,
                            useOuterHorizontalPadding = false,
                            onClick = { onOpenRikishi(r.id) }
                        )
                    }
                }
                if (hasMore && results.size < totalCount) {
                    item(key = "load_more_footer", contentType = "footer") {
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
                item(key = "srch_tail", contentType = "spacer") { Spacer(Modifier.height(20.dp)) }
            }
            ScrollToTopFab(listState)
        }
            }
        }
    }

    when (activePicker) {
        SearchFilterPickerType.HEYA -> SearchFilterPickerDialog(
            title = "部屋で絞り込み",
            allLabel = "すべての部屋（${options.heyas.size}）",
            items = options.heyas,
            selected = selectedHeya,
            searchable = true,
            onSelect = { selectedHeya = it; activePicker = null },
            onDismiss = { activePicker = null }
        )
        SearchFilterPickerType.BIRTHPLACE -> SearchFilterPickerDialog(
            title = "出身地で絞り込み",
            allLabel = "すべての出身地（${options.birthplaces.size}）",
            items = options.birthplaces,
            selected = selectedBirthplace,
            searchable = true,
            onSelect = { selectedBirthplace = it; activePicker = null },
            onDismiss = { activePicker = null }
        )
        SearchFilterPickerType.RANK -> SearchFilterPickerDialog(
            title = "最高位で絞り込み",
            allLabel = "すべての最高位",
            items = rankTierOptions,
            selected = selectedRankTier,
            searchable = false,
            onSelect = { selectedRankTier = it; activePicker = null },
            onDismiss = { activePicker = null }
        )
        SearchFilterPickerType.UNI -> SearchFilterPickerDialog(
            title = "出身大学で絞り込み",
            allLabel = "すべての大学（${options.universities.size}）",
            items = options.universities,
            selected = selectedUni,
            searchable = true,
            onSelect = { selectedUni = it; activePicker = null },
            onDismiss = { activePicker = null }
        )
        null -> Unit
    }
}

@Composable
private fun SearchDropdownTrigger(
    label: String,
    active: Boolean,
    hasSelection: Boolean,
    expanded: Boolean,
    isGoldStyle: Boolean = false,
    onClick: () -> Unit
) {
    val activeBg = if (isGoldStyle) SumoColors.GoldSoft else SumoColors.IndigoSoft
    val activeBorder = if (isGoldStyle) SumoColors.Gold else SumoColors.Indigo.copy(alpha = 0.55f)
    val activeText = if (isGoldStyle) SumoColors.AwardGold else SumoColors.Indigo
    val fg = if (active) activeText else SumoColors.Heading

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 32.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (active) activeBg else SumoColors.CardBg.copy(alpha = 0.88f))
            .border(
                width = if (active) 1.dp else 0.5.dp,
                color = if (active) activeBorder else Color.Transparent,
                shape = RoundedCornerShape(7.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)
    ) {
        if (hasSelection) {
            StatusDotGlyph(filled = true, color = activeText, size = 6.dp)
        }
        val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        val trigFontSp = if (fontScale > 1.08f) {
            (11.5f * (1.06f / fontScale).coerceIn(0.80f, 0.94f)).sp
        } else {
            11.5.sp
        }
        Text(
            text = label,
            style = SumoTightTextStyle,
            fontSize = trigFontSp,
            lineHeight = (trigFontSp.value + 1.5f).sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        DropdownArrowGlyph(expanded = expanded, color = fg, size = 8.5.dp)
    }
}

@Composable
private fun SearchFilterPickerDialog(
    title: String,
    allLabel: String,
    items: List<String>,
    selected: String?,
    searchable: Boolean,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    val layout = LocalSumoWindowLayout.current
    val dialogMaxHeight = (layout.heightDp * 0.50f).coerceIn(140.dp, if (searchable) 380.dp else 340.dp)
    var filter by remember { mutableStateOf("") }
    val filtered = remember(items, filter) {
        val f = filter.trim()
        if (f.isEmpty()) items else items.filter { it.contains(f, ignoreCase = true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SumoColors.Page,
        title = { Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = SumoColors.Heading) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = dialogMaxHeight),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (searchable) {
                    SumoSearchField(
                        value = filter,
                        onValueChange = { filter = it },
                        placeholder = "絞り込み検索",
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (filter.isBlank()) {
                        item(key = "__all__") {
                            val isAll = selected == null
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isAll) SumoColors.IndigoSoft else SumoColors.CardBg)
                                    .border(0.7.dp, if (isAll) SumoColors.Indigo else SumoColors.TableBorder, RoundedCornerShape(8.dp))
                                    .clickable { onSelect(null) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (isAll) CheckIconGlyph(color = SumoColors.Indigo, size = 12.dp)
                                Text(
                                    allLabel,
                                    style = SumoTightTextStyle,
                                    fontSize = 13.sp,
                                    lineHeight = 16.sp,
                                    fontWeight = if (isAll) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isAll) SumoColors.Indigo else SumoColors.Heading
                                )
                            }
                        }
                    }
                    items(filtered, key = { it }) { opt ->
                        val isSel = opt == selected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSel) SumoColors.IndigoSoft else SumoColors.CardBg)
                                .border(0.7.dp, if (isSel) SumoColors.Indigo else SumoColors.TableBorder, RoundedCornerShape(8.dp))
                                .clickable { onSelect(opt) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isSel) CheckIconGlyph(color = SumoColors.Indigo, size = 12.dp)
                            Text(
                                opt,
                                style = SumoTightTextStyle,
                                fontSize = 13.sp,
                                lineHeight = 16.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSel) SumoColors.Indigo else SumoColors.Heading
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("閉じる", fontWeight = FontWeight.Bold, color = SumoColors.Indigo)
            }
        }
    )
}

private val SUMMARY_SHAPE_12 = RoundedCornerShape(12.dp)
private val SUMMARY_SHAPE_8 = RoundedCornerShape(8.dp)
private val SUMMARY_SHAPE_5 = RoundedCornerShape(5.dp)
private val SUMMARY_SHAPE_4 = RoundedCornerShape(4.dp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RikishiSummaryRow(
    db: SumoDatabase,
    r: RikishiSummary,
    trailingStat: String? = null,
    trailingSubStat: String? = null,
    highlightStatAsGold: Boolean = !trailingStat.isNullOrBlank(),
    suppressFallbackStat: Boolean = false,
    hideRankChip: Boolean = false,
    modifier: Modifier = Modifier,
    useOuterHorizontalPadding: Boolean = true,
    onClick: () -> Unit
) {
    val nav = LocalSumoNavigator.current
    val statText = when {
        !trailingStat.isNullOrBlank() -> trailingStat
        !suppressFallbackStat && r.makuuchiWins != null && r.makuuchiWins > 0 -> "幕内${r.makuuchiWins}勝"
        else -> null
    }
    val useGoldPill = !trailingStat.isNullOrBlank() && highlightStatAsGold
    val isActive = !r.isRetired && !r.currentRank.isNullOrBlank()
    val rankLabel = remember(isActive, r.currentRank, r.highestRank, hideRankChip) {
        if (hideRankChip && !isActive) null
        else if (isActive) "現役 ${r.currentRank}"
        else normalizeCompactRankName(r.highestRank)?.let { "最高位 $it" }
    }
    val heyaDisplay = remember(r.heyaName) { formatHeyaName(r.heyaName, withSuffix = false, compact = true) }
    val bpDisplay = remember(r.shusshin) { formatBirthplace(r.shusshin, compact = true) }
    val bpKey = remember(bpDisplay) { extractBirthplaceFilterKey(bpDisplay) }
    val uniDisplay = r.university?.ifBlank { null }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (useOuterHorizontalPadding) Modifier.padding(horizontal = 12.dp) else Modifier)
            .defaultMinSize(minHeight = 76.dp)
            .clip(SUMMARY_SHAPE_12)
            .background(SumoColors.CardBg)
            .border(0.9.dp, SumoColors.TableBorder, SUMMARY_SHAPE_12)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val cleanName = remember(r.shikona) { cleanShikonaDisplay(r.shikona) }
        LocalSumoImage(
            db = db,
            localPath = r.thumbLocalPath ?: r.photoLocalPath ?: r.sumodbPhotoLocalPath,
            contentDescription = cleanName,
            modifier = Modifier
                .width(48.dp)
                .height(60.dp)
                .clip(SUMMARY_SHAPE_8)
                .border(0.6.dp, SumoColors.TableBorder, SUMMARY_SHAPE_8),
            alignment = Alignment.TopCenter,
            placeholderText = cleanName,
            maxDecodePx = 160
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Row 1: Single-line Shikona + Key stat pill (furigana stays in RikishiDetailScreen to avoid list clutter)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = cleanName,
                    style = SumoTightTextStyle,
                    fontSize = 15.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = SumoColors.Heading,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (!statText.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(SUMMARY_SHAPE_5)
                            .background(if (useGoldPill) SumoColors.GoldSoft else SumoColors.IndigoSoft)
                            .border(
                                0.6.dp,
                                if (useGoldPill) SumoColors.Gold.copy(alpha = 0.6f) else SumoColors.TableBorder,
                                SUMMARY_SHAPE_5
                            )
                            .padding(horizontal = 6.dp, vertical = 2.5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = statText,
                            style = SumoTightTextStyle,
                            fontSize = 11.sp,
                            lineHeight = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (useGoldPill) SumoColors.AwardGold else SumoColors.Indigo,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            // Row 2: Sumo Status chips (left) + optional sub-stat anchored right under the Row-1 stat pill
            val hasRow2Chips = !rankLabel.isNullOrBlank() || (!heyaDisplay.isNullOrBlank() && !r.heyaName.isNullOrBlank()) || !uniDisplay.isNullOrBlank()
            if (hasRow2Chips || !trailingSubStat.isNullOrBlank()) {
                val subFontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
                val subStatSp = if (subFontScale > 1.15f) {
                    (10f * (1.12f / subFontScale).coerceIn(0.82f, 0.94f)).sp
                } else {
                    10.sp
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    FlowRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if (!rankLabel.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(SUMMARY_SHAPE_4)
                                    .background(if (isActive) SumoColors.ChipBg else Color(0xFFF2F4F7))
                                    .padding(horizontal = 5.dp, vertical = 2.5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = rankLabel,
                                    style = SumoTightTextStyle,
                                    fontSize = 10.5.sp,
                                    lineHeight = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isActive) SumoColors.Indigo else SumoColors.MutedText,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (!heyaDisplay.isNullOrBlank() && !r.heyaName.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(SUMMARY_SHAPE_4)
                                    .background(Color(0xFFF0F5FD))
                                    .clickable { nav.openHeyaByName(r.heyaName) }
                                    .padding(horizontal = 5.dp, vertical = 2.5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = heyaDisplay,
                                    style = SumoTightTextStyle,
                                    fontSize = 10.5.sp,
                                    lineHeight = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = SumoColors.Link,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (!uniDisplay.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(SUMMARY_SHAPE_4)
                                    .background(Color(0xFFF8F5EE))
                                    .clickable { nav.openSearchFiltered(null, null, null, uniDisplay) }
                                    .padding(horizontal = 5.dp, vertical = 2.5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = uniDisplay,
                                    style = SumoTightTextStyle,
                                    fontSize = 10.5.sp,
                                    lineHeight = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = SumoColors.Link,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    if (!trailingSubStat.isNullOrBlank()) {
                        Text(
                            text = trailingSubStat,
                            style = SumoTightTextStyle,
                            fontSize = subStatSp,
                            lineHeight = (subStatSp.value + 2f).sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SumoColors.MutedText,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            }

            // Row 3: Full-width official birthplace
            if (!bpDisplay.isNullOrBlank()) {
                Text(
                    text = bpDisplay,
                    style = SumoTightTextStyle,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    color = if (bpKey != null) SumoColors.Link else SumoColors.MutedText,
                    fontWeight = if (bpKey != null) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (bpKey != null) {
                        Modifier.clickable { nav.openSearchFiltered(null, bpKey, null, null) }
                    } else Modifier
                )
            }
        }
    }
}
