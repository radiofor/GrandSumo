package com.grandsumo.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.BanzukePair
import com.grandsumo.app.data.BanzukeRow
import com.grandsumo.app.data.BashoEvents
import com.grandsumo.app.data.BashoItem
import com.grandsumo.app.data.DivisionNames
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.components.AwardMarkBadge
import com.grandsumo.app.ui.components.AwardMarksRow
import com.grandsumo.app.ui.components.BindTabReselectScrollToTop
import com.grandsumo.app.ui.components.CheckIconGlyph
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.DropdownArrowGlyph
import com.grandsumo.app.ui.components.HorizontalArrowGlyph
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.RankDeltaBadge
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.StatusDotGlyph
import com.grandsumo.app.ui.components.SumoEmptyState
import com.grandsumo.app.ui.components.SumoPickerDialog
import com.grandsumo.app.ui.components.SumoSearchField
import com.grandsumo.app.ui.components.SumoTabularTextStyle
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.TopBarActionButton
import com.grandsumo.app.ui.components.cleanRecordRaw
import com.grandsumo.app.ui.components.cleanShikonaDisplay
import com.grandsumo.app.ui.components.denseFontDamp
import com.grandsumo.app.ui.components.extractBirthplaceFilterKey
import com.grandsumo.app.ui.components.sumoOpaqueCrossfade
import com.grandsumo.app.ui.components.formatBirthDateJp
import com.grandsumo.app.ui.components.formatBirthplace
import com.grandsumo.app.ui.components.formatHeyaName
import com.grandsumo.app.ui.components.normalizeCompactRankName
import com.grandsumo.app.ui.theme.AdaptiveGridRow
import com.grandsumo.app.ui.theme.HoshiStrip
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalImageReloadTick
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.theme.RankOrnamentOverlay
import com.grandsumo.app.ui.theme.RankSpineBadge
import com.grandsumo.app.ui.theme.RankTierStyle
import com.grandsumo.app.ui.theme.YokozunaOzekiVerticalSeal
import com.grandsumo.app.ui.theme.ResultMarkGlyph
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberLazyCaptureTarget
import com.grandsumo.app.ui.theme.SumoBorders
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.SumoShapes
import com.grandsumo.app.ui.theme.resolveSumoRankTier
import com.grandsumo.app.ui.theme.styleForRankTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val BZ_VERTICAL_RANK_REGEX = Regex("^([^0-9]+)([0-9]+)$")
private val BZ_VENUE_CITY_REGEX = Regex("""[（(]([^）)]+)[）)]""")
private val BZ_SHAPE_12 = SumoShapes.Md
private val BZ_SHAPE_9 = RoundedCornerShape(9.dp)
private val BZ_SHAPE_8 = SumoShapes.Sm
private val BZ_SHAPE_5 = RoundedCornerShape(5.dp)
private val BZ_SHAPE_4 = SumoShapes.Xs

@Immutable
private data class BanzukeViewSnapshot(
    val key: String,
    val bashoId: String,
    val div: Int,
    val rows: List<BanzukeRow>,
    val events: BashoEvents?
)

@Composable
fun BanzukeScreen(
    db: SumoDatabase,
    initialBashoId: String,
    onBack: (() -> Unit)?,
    onOpenRikishi: (Int) -> Unit,
    onOpenRikishiBasho: (Int, String) -> Unit,
    onOpenTorikumi: (String) -> Unit,
    onActiveStateChanged: ((bashoId: String, div: Int, hasFilter: Boolean) -> Unit)? = null
) {
    val dataRevision = LocalDataRevision.current
    var allBashos by remember { mutableStateOf(db.peekAllBashos()) }
    var selectedBashoId by rememberSaveable(initialBashoId) { mutableStateOf(initialBashoId) }
    var selectedDiv by rememberSaveable(initialBashoId) { mutableIntStateOf(1) }
    var showHoshi by rememberSaveable { mutableStateOf(false) }
    var showLegend by rememberSaveable { mutableStateOf(false) }
    var filterHeya by rememberSaveable(initialBashoId) { mutableStateOf<String?>(null) }
    var filterPref by rememberSaveable(initialBashoId) { mutableStateOf<String?>(null) }
    var heyaMenuExpanded by remember { mutableStateOf(false) }
    var prefMenuExpanded by remember { mutableStateOf(false) }
    val initialCachedRows = remember {
        if (selectedBashoId.isNotBlank() && selectedDiv <= 8) db.peekBanzuke(selectedBashoId, selectedDiv) else null
    }
    var rows by remember { mutableStateOf(initialCachedRows ?: emptyList()) }
    val initialCachedEvents = remember {
        if (selectedBashoId.isNotBlank()) db.peekBashoEvents(selectedBashoId) else null
    }
    var events by remember { mutableStateOf(initialCachedEvents) }
    val initSnap = remember {
        when {
            selectedDiv <= 8 && initialCachedRows != null -> BanzukeViewSnapshot(
                key = "${selectedBashoId}_$selectedDiv",
                bashoId = selectedBashoId,
                div = selectedDiv,
                rows = initialCachedRows,
                events = initialCachedEvents
            )
            selectedDiv > 8 && initialCachedEvents != null -> BanzukeViewSnapshot(
                key = "${selectedBashoId}_$selectedDiv",
                bashoId = selectedBashoId,
                div = selectedDiv,
                rows = emptyList(),
                events = initialCachedEvents
            )
            else -> null
        }
    }
    var snapshotsByKey by remember {
        mutableStateOf<Map<String, BanzukeViewSnapshot>>(if (initSnap != null) mapOf(initSnap.key to initSnap) else emptyMap())
    }
    var activePageKey by remember { mutableStateOf(initSnap?.key) }
    var showPicker by remember { mutableStateOf(false) }

    LaunchedEffect(dataRevision) {
        val loadedBashos = db.getAllBashos()
        if (allBashos !== loadedBashos) allBashos = loadedBashos
        if (selectedBashoId.isBlank()) {
            loadedBashos.firstOrNull()?.bashoId?.let { selectedBashoId = it }
        }
    }
    LaunchedEffect(selectedBashoId, selectedDiv, dataRevision) {
        if (selectedBashoId.isBlank()) return@LaunchedEffect
        val keyNow = "${selectedBashoId}_$selectedDiv"
        val nextSnap = if (selectedDiv <= 8) {
            val loaded = db.peekBanzuke(selectedBashoId, selectedDiv) ?: db.getBanzuke(selectedBashoId, selectedDiv)
            rows = loaded
            // Clear stale filters if they don't exist in the newly selected basho/division
            if (filterHeya != null && loaded.none { it.heyaNameAtBasho == filterHeya }) {
                filterHeya = null
            }
            if (filterPref != null && loaded.none { formatBirthplace(it.prefName) == filterPref }) {
                filterPref = null
            }
            BanzukeViewSnapshot(
                key = keyNow,
                bashoId = selectedBashoId,
                div = selectedDiv,
                rows = loaded,
                events = events
            )
        } else {
            val ev = db.peekBashoEvents(selectedBashoId) ?: db.getBashoEvents(selectedBashoId)
            events = ev
            BanzukeViewSnapshot(
                key = keyNow,
                bashoId = selectedBashoId,
                div = selectedDiv,
                rows = emptyList(),
                events = ev
            )
        }
        val keepPrev = activePageKey?.takeIf { it != keyNow }
        snapshotsByKey = buildMap(2) {
            if (keepPrev != null) snapshotsByKey[keepPrev]?.let { put(keepPrev, it) }
            put(keyNow, nextSnap)
        }
        activePageKey = keyNow
    }
    LaunchedEffect(selectedBashoId, selectedDiv, filterHeya, filterPref, showHoshi, showLegend) {
        if (selectedBashoId.isNotBlank()) {
            val hasExtra = filterHeya != null || filterPref != null || showHoshi || showLegend
            onActiveStateChanged?.invoke(selectedBashoId, selectedDiv, hasExtra)
        }
    }
    LaunchedEffect(selectedBashoId, dataRevision) {
        if (selectedBashoId.isBlank()) return@LaunchedEffect
        val ev = db.peekBashoEvents(selectedBashoId) ?: db.getBashoEvents(selectedBashoId)
        events = ev
    }

    val currentBasho = remember(allBashos, selectedBashoId) { allBashos.firstOrNull { it.bashoId == selectedBashoId } }
    val curIdx = remember(allBashos, selectedBashoId) { allBashos.indexOfFirst { it.bashoId == selectedBashoId } }

    val availableHeyas = remember(rows) {
        rows.mapNotNull { r ->
            r.heyaNameAtBasho?.takeIf { formatHeyaName(it, withSuffix = false) != null }
        }.distinct().sorted()
    }
    val availablePrefs = remember(rows) { rows.mapNotNull { formatBirthplace(it.prefName) }.distinct().sorted() }

    val layout = LocalSumoWindowLayout.current
    Column(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
        SumoTopBar(
            title = currentBasho?.nameJp ?: selectedBashoId,
            subtitle = listOfNotNull(currentBasho?.venueJp, currentBasho?.dateRangeJp).joinToString(" ／ "),
            onBack = onBack,
            actions = {
                if (selectedBashoId >= "195801") {
                    TopBarActionButton(if (onBack != null) "取組へ" else "この場所の取組") { onOpenTorikumi(selectedBashoId) }
                }
            }
        )

        // Sleek Basho Stepper (full-bleed surface, inner centered up to 980dp on tablets)
        val bzFontScale = LocalDensity.current.fontScale
        val stepperDamp = denseFontDamp(bzFontScale, targetMaxScale = 1.20f, minFloor = 0.58f)
        val screenHPad = if (layout.contentWidthDp < 380.dp) 10.dp else layout.horizontalPadding
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(SumoColors.CardBg),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = 980.dp)
                    .fillMaxWidth()
                    .padding(horizontal = screenHPad, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val canPrev = curIdx >= 0 && curIdx + 1 < allBashos.size
                val prevColor = if (canPrev) SumoColors.Indigo else SumoColors.MutedText.copy(alpha = 0.4f)
                Row(
                    modifier = Modifier
                        .heightIn(min = 34.dp)
                        .clip(SumoShapes.Sm)
                        .clickable(enabled = canPrev) {
                            allBashos.getOrNull(curIdx + 1)?.let { selectedBashoId = it.bashoId }
                        }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    ChevronGlyph(isLeft = true, color = prevColor, size = 11.dp)
                    Text(
                        "先場所",
                        style = SumoTightTextStyle,
                        fontSize = (12f * stepperDamp).sp,
                        lineHeight = (14f * stepperDamp).sp,
                        color = prevColor,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 32.dp)
                            .clip(SumoShapes.Pill)
                            .background(SumoColors.IndigoSoft)
                            .clickable { showPicker = true }
                            .padding(horizontal = 13.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            currentBasho?.sumodbLabel ?: selectedBashoId,
                            style = SumoTabularTextStyle,
                            fontSize = (13f * stepperDamp).sp,
                            lineHeight = (15.5f * stepperDamp).sp,
                            fontWeight = FontWeight.Bold,
                            color = SumoColors.Indigo,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        DropdownArrowGlyph(expanded = showPicker, color = SumoColors.Indigo, size = 9.5.dp)
                    }
                }
                val canNext = curIdx > 0
                val nextColor = if (canNext) SumoColors.Indigo else SumoColors.MutedText.copy(alpha = 0.4f)
                Row(
                    modifier = Modifier
                        .heightIn(min = 34.dp)
                        .clip(SumoShapes.Sm)
                        .clickable(enabled = canNext) {
                            allBashos.getOrNull(curIdx - 1)?.let { selectedBashoId = it.bashoId }
                        }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        "翌場所",
                        style = SumoTightTextStyle,
                        fontSize = (12f * stepperDamp).sp,
                        lineHeight = (14f * stepperDamp).sp,
                        color = nextColor,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                    ChevronGlyph(isLeft = false, color = nextColor, size = 11.dp)
                }
            }
            HorizontalDivider(thickness = SumoBorders.Hairline, color = SumoColors.TableBorder)
        }

        // Centered responsive body (max 980dp on Redmi K Pad & large tablets so East/West cards keep majestic proportions)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 980.dp)
                    .fillMaxSize()
            ) {
        // Division & Event Grid (1 row of 11 on wide landscape tablets >= 880dp at normal scale; 2 rows otherwise)
        val row1Divs = remember { DivisionNames.ALL.take(6) }
        val row2Tabs = remember {
            listOf(
                7 to "前相撲",
                8 to "番付外",
                101 to "改名",
                102 to "新弟子",
                103 to "引退"
            )
        }
        val singleRowDivs = layout.contentWidthDp >= 880.dp && bzFontScale <= 1.25f
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = screenHPad, end = screenHPad, top = 7.dp, bottom = 5.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(SumoColors.TrayBg)
                .padding(3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (singleRowDivs) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    (row1Divs + row2Tabs).forEach { (code, label) ->
                        BanzukeDivisionTab(
                            label = label,
                            selected = selectedDiv == code,
                            modifier = Modifier.weight(1f),
                            onClick = { selectedDiv = code }
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    row1Divs.forEach { (code, name) ->
                        BanzukeDivisionTab(
                            label = name,
                            selected = selectedDiv == code,
                            modifier = Modifier.weight(1f),
                            onClick = { selectedDiv = code }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    row2Tabs.forEach { (code, label) ->
                        BanzukeDivisionTab(
                            label = label,
                            selected = selectedDiv == code,
                            modifier = Modifier.weight(1f),
                            onClick = { selectedDiv = code }
                        )
                    }
                }
            }
        }

        // Distinct Full-Width Utility Bar (星取 / 部屋 / 出身 / 凡例 on div 1..6; 部屋 / 出身 only on 前相撲・番付外)
        if (selectedDiv <= 8) {
            val showBanzukeExtras = selectedDiv <= 6
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = screenHPad, end = screenHPad, bottom = 5.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(SumoColors.TrayBg)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (showBanzukeExtras) {
                    BanzukeToolButton(
                        label = "星取",
                        active = showHoshi,
                        activeBg = SumoColors.GoldSoft,
                        activeBorder = SumoColors.Gold,
                        activeText = SumoColors.AwardGold,
                        leadingDotFilled = showHoshi,
                        modifier = Modifier.weight(1f),
                        onClick = { showHoshi = !showHoshi }
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    BanzukeToolButton(
                        label = filterHeya?.removeSuffix("部屋") ?: "部屋",
                        active = filterHeya != null || heyaMenuExpanded,
                        activeBg = SumoColors.IndigoSoft,
                        activeBorder = SumoColors.Indigo.copy(alpha = 0.55f),
                        activeText = SumoColors.Indigo,
                        leadingDotFilled = if (filterHeya != null) true else null,
                        trailingArrowExpanded = heyaMenuExpanded,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { heyaMenuExpanded = true }
                    )
                    BanzukeFilterDropdown(
                        expanded = heyaMenuExpanded,
                        onDismiss = { heyaMenuExpanded = false },
                        allLabel = "すべての部屋（${availableHeyas.size}）",
                        options = availableHeyas,
                        selected = filterHeya,
                        onSelect = { filterHeya = it; heyaMenuExpanded = false }
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    BanzukeToolButton(
                        label = filterPref ?: "出身",
                        active = filterPref != null || prefMenuExpanded,
                        activeBg = SumoColors.IndigoSoft,
                        activeBorder = SumoColors.Indigo.copy(alpha = 0.55f),
                        activeText = SumoColors.Indigo,
                        leadingDotFilled = if (filterPref != null) true else null,
                        trailingArrowExpanded = prefMenuExpanded,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { prefMenuExpanded = true }
                    )
                    BanzukeFilterDropdown(
                        expanded = prefMenuExpanded,
                        onDismiss = { prefMenuExpanded = false },
                        allLabel = "すべての出身（${availablePrefs.size}）",
                        options = availablePrefs,
                        selected = filterPref,
                        onSelect = { filterPref = it; prefMenuExpanded = false }
                    )
                }
                if (showBanzukeExtras) {
                    BanzukeToolButton(
                        label = "凡例",
                        active = showLegend,
                        activeBg = SumoColors.GoldSoft,
                        activeBorder = SumoColors.Gold,
                        activeText = SumoColors.AwardGold,
                        trailingArrowExpanded = showLegend,
                        modifier = Modifier.weight(1f),
                        onClick = { showLegend = !showLegend }
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = showLegend && selectedDiv <= 6,
            enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(170, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = screenHPad, vertical = 4.dp)
                    .clip(SumoShapes.Md)
                    .background(SumoColors.CardBg)
                    .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("使用符号の説明", style = SumoTightTextStyle, fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold, color = SumoColors.Heading)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        RankDeltaBadge(movement = null, isDivisionDebut = true)
                        Text("新昇進", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        RankDeltaBadge(movement = null, isNewHighestRank = true)
                        Text("最高位更新", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        RankDeltaBadge(movement = null, isRePromotion = true)
                        Text("再昇進", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        RankDeltaBadge(movement = "up")
                        Text("上昇", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        RankDeltaBadge(movement = "down")
                        Text("下降", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        RankDeltaBadge(movement = null, isRetiredAtBasho = true)
                        Text("引退", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText)
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf('優' to "優勝", '同' to "優勝同点", '準' to "準優勝", '殊' to "殊勲賞", '敢' to "敢闘賞", '技' to "技能賞").forEach { (badge, desc) ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            AwardMarkBadge(mark = badge, size = 16.dp, fontSize = 9.5.sp)
                            Text(desc, style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText)
                        }
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    listOf('○' to "白星", '●' to "黒星", '□' to "不戦勝", '■' to "不戦敗").forEach { (ch, lbl) ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            ResultMarkGlyph(ch, size = 10.dp)
                            Text(lbl, style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.MutedText)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        ResultMarkGlyph('★', size = 11.5.dp)
                        Text("金星（前頭が本割で横綱に勝利）", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 13.sp, color = SumoColors.AwardGold, fontWeight = FontWeight.SemiBold)
                    }
                }
                Text("※ 四股名タップで力士詳細・成績タップで本場所日別取組を表示", style = SumoTightTextStyle, fontSize = 11.sp, lineHeight = 14.sp, color = SumoColors.Link)
            }
        }

        AnimatedContent(
            targetState = activePageKey,
            transitionSpec = { sumoOpaqueCrossfade(185) },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            label = "banzukeContent"
        ) { pageKey ->
        val snap = pageKey?.let { snapshotsByKey[it] }
        if (snap == null) {
            Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page))
        } else {
            val snapDiv = snap.div
            val snapBashoId = snap.bashoId
            val snapEvents = snap.events
            val snapFilteredRows = remember(snap.rows, filterHeya, filterPref) {
                if (filterHeya == null && filterPref == null) snap.rows
                else snap.rows.filter { r ->
                    (filterHeya == null || r.heyaNameAtBasho == filterHeya) &&
                        (filterPref == null || formatBirthplace(r.prefName) == filterPref)
                }
            }
            val snapPairedRows = remember(snap.rows, snapFilteredRows, snapDiv) {
                if (snapDiv >= 7) emptyList()
                else pairBanzukeRows(allDivRows = snap.rows, displayRows = snapFilteredRows, divCode = snapDiv)
            }
            val openRikishiBashoForSnap: (Int) -> Unit = remember(snapBashoId, onOpenRikishiBasho) {
                { rid -> onOpenRikishiBasho(rid, snapBashoId) }
            }
            val pageListState = rememberLazyListState()
            BindTabReselectScrollToTop(pageListState)
            val capTitle = when (snapDiv) {
                101 -> "改名_${snapBashoId}"
                102 -> "新弟子_${snapBashoId}"
                103 -> "引退_${snapBashoId}"
                else -> "番付_${snapBashoId}_${DivisionNames.nameOf(snapDiv)}"
            }
            val capItemCount = when (snapDiv) {
                101 -> snapEvents?.kaimei?.size ?: 0
                102 -> snapEvents?.shindeshi?.size ?: 0
                103 -> snapEvents?.intai?.size ?: 0
                else -> snapFilteredRows.size
            }
            val simpleCols = layout.listColumns
            val simpleRows = remember(snapFilteredRows, snapDiv, simpleCols) {
                if (snapDiv in 7..8) snapFilteredRows.chunked(simpleCols) else emptyList()
            }
            val kaimeiRows = remember(snapEvents, snapDiv, simpleCols) {
                if (snapDiv == 101) snapEvents?.kaimei.orEmpty().chunked(simpleCols) else emptyList()
            }
            val shindeshiRows = remember(snapEvents, snapDiv, simpleCols) {
                if (snapDiv == 102) snapEvents?.shindeshi.orEmpty().chunked(simpleCols) else emptyList()
            }
            val intaiRows = remember(snapEvents, snapDiv, simpleCols) {
                if (snapDiv == 103) snapEvents?.intai.orEmpty().chunked(simpleCols) else emptyList()
            }
            val captureTarget = rememberLazyCaptureTarget(
                listState = pageListState,
                title = capTitle,
                itemCount = capItemCount,
                alwaysFull = true,
                countUnit = "名",
                headerItemCount = 1,
                itemsPerRow = if (snapDiv <= 6) 2 else layout.listColumns
            )
        Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
        LazyColumn(
            state = pageListState,
            modifier = Modifier.fillMaxSize().captureViewport(captureTarget),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (snapDiv <= 6) {
                item(key = "bz_hdr", contentType = "bz_header") {
                    val hasFilter = filterHeya != null || filterPref != null
                    val hdrSpineW = if (layout.contentWidthDp < 380.dp) 32.dp else 36.dp
                    val hdrDamp = denseFontDamp(bzFontScale, targetMaxScale = 1.12f, minFloor = 0.56f)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = screenHPad, vertical = 3.dp)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            "東方",
                            style = SumoTightTextStyle,
                            fontSize = (11f * hdrDamp).sp,
                            lineHeight = (13f * hdrDamp).sp,
                            fontWeight = FontWeight.Bold,
                            color = SumoColors.MutedText,
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Center
                        )
                        Box(
                            modifier = Modifier.widthIn(min = hdrSpineW),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${snapFilteredRows.size}名",
                                style = SumoTabularTextStyle,
                                fontSize = (10f * hdrDamp).sp,
                                lineHeight = (12f * hdrDamp).sp,
                                fontWeight = FontWeight.Bold,
                                color = if (hasFilter) SumoColors.Indigo else SumoColors.MutedText,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Text(
                            "西方",
                            style = SumoTightTextStyle,
                            fontSize = (11f * hdrDamp).sp,
                            lineHeight = (13f * hdrDamp).sp,
                            fontWeight = FontWeight.Bold,
                            color = SumoColors.MutedText,
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Center
                        )
                    }
                }
                if (snapPairedRows.isEmpty()) {
                    item(key = "bz_empty", contentType = "empty") {
                        SumoEmptyState(
                            message = if (filterHeya != null || filterPref != null) "絞り込み条件に該当する力士はいません" else "この階級の番付データはありません",
                            actionLabel = if (filterHeya != null || filterPref != null) "絞り込みを解除" else null,
                            onAction = if (filterHeya != null || filterPref != null) {
                                { filterHeya = null; filterPref = null }
                            } else null
                        )
                    }
                }
                items(
                    items = snapPairedRows,
                    key = { "${snapBashoId}_${snapDiv}_${it.rankOrder}_${it.east?.rikishiId ?: 0}_${it.west?.rikishiId ?: 0}" },
                    contentType = { "bz_pair" }
                ) { pair ->
                    ModernBanzukeCard(
                        db = db,
                        pair = pair,
                        showHoshi = showHoshi,
                        horizontalOuterPadding = screenHPad,
                        onOpenRikishi = onOpenRikishi,
                        onOpenRikishiBasho = openRikishiBashoForSnap
                    )
                }
            } else if (snapDiv in 7..8) {
                item(key = "div78_hdr", contentType = "section_banner") { SectionBanner(DivisionNames.nameOf(snapDiv), "${snapFilteredRows.size}名", horizontalPadding = screenHPad) }
                if (snapFilteredRows.isEmpty()) {
                    item(key = "div78_empty", contentType = "empty") { EmptyBanzukeNotice("この階級の該当力士はありません") }
                }
                items(
                    items = simpleRows,
                    key = { row -> "${snapBashoId}_${snapDiv}_${row.first().rikishiId}" },
                    contentType = { "bz_simple_$simpleCols" }
                ) { rowItems ->
                    AdaptiveGridRow(
                        rowItems = rowItems,
                        columns = simpleCols,
                        horizontalSpacing = 8.dp,
                        modifier = Modifier.padding(horizontal = screenHPad)
                    ) { r, itemMod ->
                        Row(
                            modifier = itemMod
                                .heightIn(min = 70.dp)
                                .clip(BZ_SHAPE_12)
                                .background(SumoColors.CardBg)
                                .border(SumoBorders.Thin, SumoColors.TableBorder, BZ_SHAPE_12)
                                .clickable { onOpenRikishi(r.rikishiId) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val cleanRowName = remember(r.shikona) { cleanShikonaDisplay(r.shikona) }
                            LocalSumoImage(
                                db = db,
                                localPath = r.thumbLocalPath,
                                contentDescription = cleanRowName,
                                modifier = Modifier
                                    .width(40.dp)
                                    .height(50.dp)
                                    .clip(BZ_SHAPE_8)
                                    .border(SumoBorders.Hairline, SumoColors.TableBorder, BZ_SHAPE_8),
                                contentScale = ContentScale.Crop,
                                alignment = Alignment.TopCenter,
                                placeholderText = cleanRowName
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = cleanRowName,
                                        style = SumoTightTextStyle,
                                        fontSize = 15.sp,
                                        lineHeight = 18.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SumoColors.Heading,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    RankDeltaBadge(
                                        movement = null,
                                        isRetiredAtBasho = r.isRetiredAtBasho
                                    )
                                }
                                ClickableMetaLine(
                                    heyaName = r.heyaNameAtBasho,
                                    shusshin = formatBirthplace(r.shusshin) ?: formatBirthplace(r.prefName),
                                    extraParts = emptyList()
                                )
                            }
                            val cleanDivRec = remember(r.recordRaw) { cleanRecordRaw(r.recordRaw) }
                            if (!cleanDivRec.isNullOrBlank()) {
                                val divRecDamp = denseFontDamp(bzFontScale, targetMaxScale = 1.18f, minFloor = 0.60f)
                                Text(
                                    cleanDivRec,
                                    style = SumoTabularTextStyle,
                                    fontSize = (13f * divRecDamp).sp,
                                    lineHeight = (16f * divRecDamp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.Link,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier
                                        .clip(BZ_SHAPE_5)
                                        .clickable { onOpenRikishiBasho(r.rikishiId, snapBashoId) }
                                        .padding(horizontal = 6.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            } else if (snapDiv == 101) {
                val list = snapEvents?.kaimei.orEmpty()
                val kaimeiOldNameColW = run {
                    val maxUnits = list.maxOfOrNull { k ->
                        val s = cleanShikonaDisplay(k.oldShikona ?: "").ifBlank { k.oldShikona ?: "" }
                        s.sumOf { ch -> if (ch.code < 128) 6 else 10 }
                    } ?: 30
                    val effScale = (bzFontScale * denseFontDamp(bzFontScale, targetMaxScale = 1.18f, minFloor = 0.60f)).coerceAtLeast(1f)
                    val maxDp = if (simpleCols > 1) 82f else 98f
                    ((maxUnits * 1.38f + 4f).coerceIn(48f, maxDp) * effScale).dp
                }
                item(key = "km_hdr", contentType = "section_banner") { SectionBanner("改名力士一覧", "${list.size}名", horizontalPadding = screenHPad) }
                if (list.isEmpty()) {
                    item(key = "km_empty", contentType = "empty") { EmptyBanzukeNotice("この場所の改名力士データはありません") }
                }
                itemsIndexed(
                    items = kaimeiRows,
                    key = { idx, row -> "km_${snapBashoId}_${row.first().rikishiId ?: "n"}_${row.first().newShikona}_$idx" },
                    contentType = { _, _ -> "event_card_$simpleCols" }
                ) { _, rowItems ->
                    AdaptiveGridRow(
                        rowItems = rowItems,
                        columns = simpleCols,
                        horizontalSpacing = 8.dp,
                        modifier = Modifier.padding(horizontal = screenHPad)
                    ) { k, itemMod ->
                        val highestLabel = remember(k.highestRank, k.rankJp) {
                            val hr = normalizeCompactRankName(k.highestRank)
                            val cur = k.rankJp?.removePrefix("東")?.removePrefix("西")?.trim()
                            if (hr != null && hr != cur) "最高位 $hr" else null
                        }
                        EventCardRow(
                            db = db,
                            thumbPath = k.thumbLocalPath,
                            rankLabel = k.rankJp,
                            hasRankColumn = true,
                            primary = k.newShikona,
                            oldShikona = k.oldShikona,
                            oldNameColWidth = kaimeiOldNameColW,
                            heyaName = k.heyaName,
                            shusshin = k.shusshin,
                            secondaryMeta = highestLabel,
                            compactCard = simpleCols > 1,
                            modifier = itemMod,
                            useOuterHorizontalPadding = false,
                            onClick = k.rikishiId?.let { rid -> { onOpenRikishi(rid) } }
                        )
                    }
                }
            } else if (snapDiv == 102) {
                val list = snapEvents?.shindeshi.orEmpty()
                item(key = "sd_hdr", contentType = "section_banner") { SectionBanner("新弟子一覧", "${list.size}名", horizontalPadding = screenHPad) }
                if (list.isEmpty()) {
                    item(key = "sd_empty", contentType = "empty") { EmptyBanzukeNotice("この場所の新弟子データはありません") }
                }
                itemsIndexed(
                    items = shindeshiRows,
                    key = { idx, row -> "sd_${snapBashoId}_${row.first().rikishiId ?: "n"}_${row.first().shikona}_$idx" },
                    contentType = { _, _ -> "event_card_$simpleCols" }
                ) { _, rowItems ->
                    AdaptiveGridRow(
                        rowItems = rowItems,
                        columns = simpleCols,
                        horizontalSpacing = 8.dp,
                        modifier = Modifier.padding(horizontal = screenHPad)
                    ) { s, itemMod ->
                        val birthLabel = remember(s.birthDateRaw) { formatBirthDateJp(s.birthDateRaw, null) }
                        val highestLabel = remember(s.highestRank) {
                            normalizeCompactRankName(s.highestRank)
                                ?.takeIf { !it.contains("前相撲") && !it.contains("番付外") }
                                ?.let { "最高位 $it" }
                        }
                        EventCardRow(
                            db = db,
                            thumbPath = s.thumbLocalPath,
                            rankLabel = null,
                            primary = s.shikona,
                            heyaName = s.heyaName,
                            shusshin = s.shusshin,
                            primaryMetaRight = birthLabel,
                            secondaryMeta = highestLabel,
                            compactCard = simpleCols > 1,
                            modifier = itemMod,
                            useOuterHorizontalPadding = false,
                            onClick = s.rikishiId?.let { rid -> { onOpenRikishi(rid) } }
                        )
                    }
                }
            } else if (snapDiv == 103) {
                val list = snapEvents?.intai.orEmpty()
                item(key = "it_hdr", contentType = "section_banner") { SectionBanner("引退力士一覧", "${list.size}名", horizontalPadding = screenHPad) }
                if (list.isEmpty()) {
                    item(key = "it_empty", contentType = "empty") { EmptyBanzukeNotice("この場所の引退力士データはありません") }
                }
                itemsIndexed(
                    items = intaiRows,
                    key = { idx, row -> "it_${snapBashoId}_${row.first().rikishiId ?: "n"}_${row.first().shikona}_$idx" },
                    contentType = { _, _ -> "event_card_$simpleCols" }
                ) { _, rowItems ->
                    AdaptiveGridRow(
                        rowItems = rowItems,
                        columns = simpleCols,
                        horizontalSpacing = 8.dp,
                        modifier = Modifier.padding(horizontal = screenHPad)
                    ) { itRow, itemMod ->
                        val highestLabel = remember(itRow.highestRank, itRow.rankJp) {
                            val hr = normalizeCompactRankName(itRow.highestRank)
                            val cur = itRow.rankJp?.removePrefix("東")?.removePrefix("西")?.trim()
                            if (hr != null && hr != cur) "最高位 $hr" else null
                        }
                        val careerStat = remember(itRow.careerWins, itRow.careerLosses) {
                            if (itRow.careerWins != null && itRow.careerLosses != null) {
                                "${itRow.careerWins}勝${itRow.careerLosses}敗"
                            } else null
                        }
                        EventCardRow(
                            db = db,
                            thumbPath = itRow.thumbLocalPath,
                            rankLabel = itRow.rankJp,
                            hasRankColumn = true,
                            primary = itRow.shikona,
                            heyaName = itRow.heyaName,
                            shusshin = itRow.shusshin,
                            secondaryMeta = highestLabel,
                            trailingStat = careerStat,
                            compactCard = simpleCols > 1,
                            modifier = itemMod,
                            useOuterHorizontalPadding = false,
                            onClick = itRow.rikishiId?.let { rid -> { onOpenRikishi(rid) } }
                        )
                    }
                }
            }
            item(key = "bz_tail", contentType = "spacer") { Spacer(Modifier.height(20.dp)) }
        }
        ScrollToTopFab(pageListState)
        }
        }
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
private fun BanzukeDivisionTab(
    label: String,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val fontScale = LocalDensity.current.fontScale
    val fontSp = (11.5f * denseFontDamp(fontScale, targetMaxScale = 1.12f, minFloor = 0.56f)).sp
    Box(
        modifier = modifier
            .heightIn(min = 32.dp)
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
            fontSize = fontSp,
            lineHeight = (fontSp.value + 1.5f).sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
            color = if (selected) Color.White else SumoColors.Text,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun BanzukeToolButton(
    label: String,
    active: Boolean,
    activeBg: Color,
    activeBorder: Color,
    activeText: Color,
    modifier: Modifier,
    leadingDotFilled: Boolean? = null,
    trailingArrowExpanded: Boolean? = null,
    onClick: () -> Unit
) {
    val contentColor = if (active) activeText else SumoColors.Heading
    val fontScale = LocalDensity.current.fontScale
    val baseFontSp = when {
        label.length >= 5 -> 9.5f
        label.length == 4 -> 10.5f
        else -> 11.5f
    }
    val fontSp = (baseFontSp * denseFontDamp(fontScale, targetMaxScale = 1.12f, minFloor = 0.56f)).sp
    Row(
        modifier = modifier
            .heightIn(min = 32.dp)
            .clip(SumoShapes.Sm)
            .background(if (active) activeBg else SumoColors.CardBg.copy(alpha = 0.88f))
            .border(
                width = if (active) SumoBorders.Standard else 0.5.dp,
                color = if (active) activeBorder else Color.Transparent,
                shape = SumoShapes.Sm
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)
    ) {
        if (leadingDotFilled != null) {
            StatusDotGlyph(filled = leadingDotFilled, color = contentColor, size = 7.dp)
        }
        Text(
            text = label,
            style = SumoTightTextStyle,
            fontSize = fontSp,
            lineHeight = (fontSp.value + 1.5f).sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            color = contentColor,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (trailingArrowExpanded != null) {
            DropdownArrowGlyph(expanded = trailingArrowExpanded, color = contentColor, size = 9.dp)
        }
    }
}

@Composable
private fun BanzukeFilterDropdown(
    expanded: Boolean,
    onDismiss: () -> Unit,
    allLabel: String,
    options: List<String>,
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
                        style = SumoTightTextStyle,
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = if (selected == null) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected == null) SumoColors.Indigo else SumoColors.Heading
                    )
                }
            },
            onClick = { onSelect(null) },
            modifier = Modifier.background(if (selected == null) SumoColors.IndigoSoft else Color.Transparent)
        )
        HorizontalDivider(color = SumoColors.TableBorder, thickness = SumoBorders.Hairline)
        options.forEach { opt ->
            val isSel = opt == selected
            DropdownMenuItem(
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (isSel) CheckIconGlyph(color = SumoColors.Indigo, size = 12.dp)
                        Text(
                            text = opt,
                            style = SumoTightTextStyle,
                            fontSize = 13.sp,
                            lineHeight = 16.sp,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSel) SumoColors.Indigo else SumoColors.Heading
                        )
                    }
                },
                onClick = { onSelect(opt) },
                modifier = Modifier.background(if (isSel) SumoColors.IndigoSoft else Color.Transparent)
            )
        }
    }
}

@Composable
private fun EmptyBanzukeNotice(message: String) {
    SumoEmptyState(message = message)
}

@Composable
private fun ClickableMetaLine(
    heyaName: String?,
    shusshin: String?,
    extraParts: List<String>
) {
    val nav = LocalSumoNavigator.current
    val fontScale = LocalDensity.current.fontScale
    val damp = denseFontDamp(fontScale, targetMaxScale = 1.15f, minFloor = 0.56f)
    val heyaDisplay = formatHeyaName(heyaName, withSuffix = false, compact = true)
    val bpDisplay = formatBirthplace(shusshin, compact = true)
    val bpKey = extractBirthplaceFilterKey(bpDisplay)
    val hasHeya = !heyaDisplay.isNullOrBlank() && !heyaName.isNullOrBlank()
    val hasBp = !bpDisplay.isNullOrBlank()
    val cleanExtras = extraParts.filter { it.isNotBlank() }
    if (!hasHeya && !hasBp && cleanExtras.isEmpty()) return

    val lineH = (14.5f * damp).sp
    val heyaColW = (58f * (fontScale * damp).coerceIn(1f, 1.15f)).dp

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (hasHeya || hasBp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (hasHeya) {
                    Text(
                        text = heyaDisplay!!,
                        style = SumoTightTextStyle,
                        fontSize = (11.2f * damp).sp,
                        lineHeight = lineH,
                        color = SumoColors.Link,
                        fontWeight = FontWeight.Medium,
                        modifier = (if (hasBp) Modifier.width(heyaColW) else Modifier.weight(1f))
                            .clickable { nav.openHeyaByName(heyaName!!) }
                    )
                } else if (hasBp) {
                    Spacer(Modifier.width(heyaColW))
                }
                if (hasBp) {
                    Text(
                        text = bpDisplay!!,
                        style = SumoTightTextStyle,
                        fontSize = (11.2f * damp).sp,
                        lineHeight = lineH,
                        color = if (bpKey != null) SumoColors.Link else SumoColors.TextSecondary,
                        fontWeight = if (bpKey != null) FontWeight.Medium else FontWeight.Normal,
                        modifier = Modifier
                            .weight(1f)
                            .let { m -> if (bpKey != null) m.clickable { nav.openSearchFiltered(null, bpKey, null, null) } else m }
                    )
                }
            }
        }
        if (cleanExtras.isNotEmpty()) {
            Text(
                text = cleanExtras.joinToString(" · "),
                style = SumoTabularTextStyle,
                fontSize = (10.8f * damp).sp,
                lineHeight = lineH,
                color = SumoColors.MutedText
            )
        }
    }
}

@Composable
private fun EventCardRow(
    db: SumoDatabase,
    thumbPath: String?,
    rankLabel: String?,
    hasRankColumn: Boolean = false,
    primary: String,
    oldShikona: String? = null,
    oldNameColWidth: Dp = 76.dp,
    heyaName: String?,
    shusshin: String?,
    primaryMetaRight: String? = null,
    secondaryMeta: String? = null,
    trailingStat: String? = null,
    compactCard: Boolean = false,
    modifier: Modifier = Modifier,
    useOuterHorizontalPadding: Boolean = true,
    onClick: (() -> Unit)?
) {
    val nav = LocalSumoNavigator.current
    val cleanPrimary = remember(primary) { cleanShikonaDisplay(primary).ifBlank { primary } }
    val cleanOld = remember(oldShikona) { oldShikona?.let(::cleanShikonaDisplay)?.ifBlank { null } }
    val heyaDisplay = remember(heyaName) { formatHeyaName(heyaName, withSuffix = false, compact = true) }
    val bpDisplay = remember(shusshin) { formatBirthplace(shusshin, compact = true) }
    val bpKey = remember(bpDisplay) { extractBirthplaceFilterKey(bpDisplay) }
    val hasRank = !rankLabel.isNullOrBlank()
    val hasHeya = !heyaDisplay.isNullOrBlank() && !heyaName.isNullOrBlank()
    val hasBp = !bpDisplay.isNullOrBlank()
    val hasPrimaryMetaRight = !primaryMetaRight.isNullOrBlank()
    val hasSecondaryMeta = !secondaryMeta.isNullOrBlank()

    val evHPad = LocalSumoWindowLayout.current.horizontalPadding
    val fontScale = LocalDensity.current.fontScale
    val evDamp = denseFontDamp(fontScale, targetMaxScale = 1.15f, minFloor = 0.56f)
    val evNameDamp = denseFontDamp(fontScale, targetMaxScale = 1.18f, minFloor = 0.60f)
    val effScale = (fontScale * evDamp).coerceIn(1f, 1.15f)
    // Unified 2-column rail matching SearchScreen / HeyaDetailScreen:
    //   With rank (改名 / 引退): Line 2 = [Rank (col1W)] | [Heya], Line 3 = [Birthplace (col1W)] | [HighestRank]
    //   Without rank (新弟子):    Line 2 = [Heya (col1W)] | [BirthDate], Line 3 = [Birthplace (col1W)] | [HighestRank]
    val col1W = ((if (compactCard) 104f else 112f) * effScale).dp
    val metaLineH = (14.5f * evDamp).sp

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (useOuterHorizontalPadding) Modifier.padding(horizontal = evHPad) else Modifier)
            .heightIn(min = 72.dp)
            .clip(BZ_SHAPE_12)
            .background(SumoColors.CardBg)
            .border(SumoBorders.Thin, SumoColors.TableBorder, BZ_SHAPE_12)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LocalSumoImage(
            db = db,
            localPath = thumbPath,
            contentDescription = cleanPrimary,
            modifier = Modifier
                .width(40.dp)
                .height(50.dp)
                .clip(BZ_SHAPE_8)
                .border(SumoBorders.Hairline, SumoColors.TableBorder, BZ_SHAPE_8),
            contentScale = ContentScale.Crop,
            alignment = Alignment.TopCenter,
            placeholderText = cleanPrimary
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.5.dp)) {
            // Line 1: Strictly aligned Name (or OldShikona -> NewShikona) + right-aligned career stat
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (cleanOld != null) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = cleanOld,
                            style = SumoTightTextStyle,
                            fontSize = (13.5f * evNameDamp).sp,
                            lineHeight = (16.5f * evNameDamp).sp,
                            fontWeight = FontWeight.Medium,
                            color = SumoColors.MutedText,
                            modifier = Modifier.width(oldNameColWidth)
                        )
                        HorizontalArrowGlyph(color = SumoColors.MutedText, size = 11.5.dp)
                        Text(
                            text = cleanPrimary,
                            style = SumoTightTextStyle,
                            fontSize = (14.5f * evNameDamp).sp,
                            lineHeight = (17.5f * evNameDamp).sp,
                            fontWeight = FontWeight.Bold,
                            color = if (onClick != null) SumoColors.Link else SumoColors.Heading,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    Text(
                        text = cleanPrimary,
                        style = SumoTightTextStyle,
                        fontSize = (14.5f * evNameDamp).sp,
                        lineHeight = (17.5f * evNameDamp).sp,
                        fontWeight = FontWeight.Bold,
                        color = if (onClick != null) SumoColors.Link else SumoColors.Heading,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (!trailingStat.isNullOrBlank()) {
                    Text(
                        text = trailingStat,
                        style = SumoTabularTextStyle,
                        fontSize = (11.5f * evNameDamp).sp,
                        lineHeight = (14f * evNameDamp).sp,
                        fontWeight = FontWeight.Bold,
                        color = SumoColors.Indigo,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            // Line 2: Strictly aligned [Rank | Heya] (改名/引退) or [Heya | BirthDate] (新弟子)
            val useRankRow = hasRankColumn || hasRank
            val showLine2 = if (useRankRow) (hasRank || hasHeya) else (hasHeya || hasPrimaryMetaRight)
            if (showLine2) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (useRankRow) {
                        if (hasRank) {
                            Box(
                                modifier = if (hasHeya) Modifier.width(col1W) else Modifier.weight(1f),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                val rankStyle = remember(rankLabel) {
                                    styleForRankTier(resolveSumoRankTier(null, rankLabel!!))
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(BZ_SHAPE_4)
                                        .background(rankStyle.cardBgTop)
                                        .border(0.6.dp, rankStyle.cardBorderColor.copy(alpha = 0.45f), BZ_SHAPE_4)
                                        .padding(horizontal = 5.dp, vertical = 1.5.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = rankLabel!!,
                                        style = SumoTightTextStyle,
                                        fontSize = (10.2f * evDamp).sp,
                                        lineHeight = (12.8f * evDamp).sp,
                                        fontWeight = FontWeight.Bold,
                                        color = rankStyle.rankLabelColor
                                    )
                                }
                            }
                        } else {
                            Spacer(Modifier.width(col1W))
                        }
                        if (hasHeya) {
                            Text(
                                text = heyaDisplay!!,
                                style = SumoTightTextStyle,
                                fontSize = (11.2f * evDamp).sp,
                                lineHeight = metaLineH,
                                color = SumoColors.Link,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { nav.openHeyaByName(heyaName!!) }
                            )
                        }
                    } else {
                        if (hasHeya) {
                            Text(
                                text = heyaDisplay!!,
                                style = SumoTightTextStyle,
                                fontSize = (11.2f * evDamp).sp,
                                lineHeight = metaLineH,
                                color = SumoColors.Link,
                                fontWeight = FontWeight.Medium,
                                modifier = (if (hasPrimaryMetaRight) Modifier.width(col1W) else Modifier.weight(1f))
                                    .clickable { nav.openHeyaByName(heyaName!!) }
                            )
                        } else if (hasPrimaryMetaRight) {
                            Spacer(Modifier.width(col1W))
                        }
                        if (hasPrimaryMetaRight) {
                            Text(
                                text = primaryMetaRight!!,
                                style = SumoTabularTextStyle,
                                fontSize = (11f * evDamp).sp,
                                lineHeight = metaLineH,
                                color = SumoColors.MutedText,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Line 3: Strictly aligned [Birthplace | HighestRank]
            if (hasBp || hasSecondaryMeta) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (hasBp) {
                        Text(
                            text = bpDisplay!!,
                            style = SumoTightTextStyle,
                            fontSize = (11f * evDamp).sp,
                            lineHeight = metaLineH,
                            color = if (bpKey != null) SumoColors.Link else SumoColors.MutedText,
                            fontWeight = if (bpKey != null) FontWeight.Medium else FontWeight.Normal,
                            modifier = (if (hasSecondaryMeta) Modifier.width(col1W) else Modifier.weight(1f))
                                .let { m -> if (bpKey != null) m.clickable { nav.openSearchFiltered(null, bpKey, null, null) } else m }
                        )
                    } else {
                        Spacer(Modifier.width(col1W))
                    }
                    if (hasSecondaryMeta) {
                        Text(
                            text = secondaryMeta!!,
                            style = SumoTightTextStyle,
                            fontSize = (11f * evDamp).sp,
                            lineHeight = metaLineH,
                            color = SumoColors.TextSecondary,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
        if (onClick != null) {
            ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 11.dp)
        } else {
            Spacer(Modifier.width(11.dp))
        }
    }
}

private fun pairBanzukeRows(
    allDivRows: List<BanzukeRow>,
    displayRows: List<BanzukeRow>,
    divCode: Int
): List<BanzukePair> {
    if (displayRows.isEmpty()) return emptyList()
    val cutoffs = if (divCode == 1 && allDivRows.any { it.rankName.startsWith("張出") }) {
        SumoDatabase.computeHaridashiCutoffsFromRows(allDivRows)
    } else null
    // Primary (first-row) rankValue for all Sanyaku tiers (1:横綱, 2:大関, 3:関脇, 4:小結) from the full
    // unfiltered division, so additional Sanyaku rows (3rd+ wrestlers) are marked 張出 even when filtered.
    val minSanyakuRv = IntArray(5) { Int.MAX_VALUE }
    val yokoOzekiIds = if (divCode == 1 && allDivRows.isNotEmpty()) {
        for (r in allDivRows) {
            if (r.rankName.startsWith("張出")) continue
            val tier = SumoDatabase.resolveEffectiveRankTier(1, r.rankValue, r.rankName, cutoffs)
            if (tier in 1..4 && r.rankValue < minSanyakuRv[tier]) {
                minSanyakuRv[tier] = r.rankValue
            }
        }
        SumoDatabase.resolveYokozunaOzekiIdsFromRows(allDivRows, cutoffs)
    } else emptySet()

    data class GroupKey(
        val sortKey: Int,
        val normRankName: String,
        val rankValue: Int,
        val effectiveTier: Int,
        val isHaridashi: Boolean
    ) : Comparable<GroupKey> {
        override fun compareTo(other: GroupKey): Int {
            val c1 = sortKey.compareTo(other.sortKey)
            if (c1 != 0) return c1
            val c2 = rankValue.compareTo(other.rankValue)
            if (c2 != 0) return c2
            return normRankName.compareTo(other.normRankName)
        }
    }

    val grouped = LinkedHashMap<GroupKey, MutableList<BanzukeRow>>()
    for (r in displayRows) {
        val isHaridashi = r.rankName.startsWith("張出")
        val gk = if (divCode == 1) {
            val tier = SumoDatabase.resolveEffectiveRankTier(1, r.rankValue, r.rankName, cutoffs)
            val sortKey = when {
                tier in 1..4 -> {
                    val line = if (isHaridashi && r.rankValue in 501..599) r.rankValue - 500 else r.rankValue % 100
                    tier * 10000 + (if (isHaridashi) 500 else 0) + line
                }
                tier == 5 -> {
                    val maime = if (isHaridashi && r.rankValue in 501..599) {
                        val l = r.rankValue - 500
                        val km = cutoffs?.kmMax
                        if (km != null && l > km) l - km else l
                    } else {
                        (r.rankValue - 500).coerceAtLeast(1)
                    }
                    50000 + maime * 2 + (if (isHaridashi) 1 else 0)
                }
                else -> 120000 + r.rankOrder
            }
            val normName = if (r.rankName == "横綱大関") "横綱" else r.rankName
            GroupKey(sortKey, normName, r.rankValue, tier, isHaridashi)
        } else {
            val normRv = SumoDatabase.banzukeNormCareerRankValue(divCode, r.rankValue, r.rankName)
            val isSpecial = isHaridashi || r.rankName.contains("付出")
            val sortKey = normRv * 10 + (if (isSpecial) 1 else 0)
            GroupKey(sortKey, r.rankName, r.rankValue, divCode + 4, isHaridashi)
        }
        grouped.getOrPut(gk) { ArrayList(2) }.add(r)
    }

    val out = ArrayList<BanzukePair>(grouped.size)
    var seq = 0
    for ((gk, list) in grouped.entries.sortedBy { it.key }) {
        val easts = list.filter { it.side == "east" }
        val wests = list.filter { it.side == "west" }
        val others = list.filter { it.side != "east" && it.side != "west" }
        val isExtraSanyaku = divCode == 1 && !gk.isHaridashi && gk.effectiveTier in 1..4 &&
            minSanyakuRv[gk.effectiveTier] != Int.MAX_VALUE &&
            gk.rankValue > minSanyakuRv[gk.effectiveTier] &&
            (gk.effectiveTier != 1 || list.none { it.rankName == "横綱大関" || it.rikishiId in yokoOzekiIds })
        val baseLabel = if (gk.isHaridashi || isExtraSanyaku) {
            when {
                divCode == 1 && gk.effectiveTier == 1 -> "張出横綱"
                divCode == 1 && gk.effectiveTier == 2 -> "張出大関"
                divCode == 1 && gk.effectiveTier == 3 -> "張出関脇"
                divCode == 1 && gk.effectiveTier == 4 -> "張出小結"
                divCode == 1 -> "張出前頭"
                divCode == 2 -> "張出十両"
                divCode == 3 -> "張出幕下"
                divCode == 4 -> "張出三段"
                divCode == 5 -> "張出序二"
                divCode == 6 -> "張出序口"
                else -> "張出"
            }
        } else {
            val sample = easts.firstOrNull() ?: wests.firstOrNull() ?: others.firstOrNull()
            val rawLbl = sample?.rankShortJp?.ifBlank { null } ?: sample?.rankName?.ifBlank { null } ?: "${seq + 1}"
            // Yokozuna-Ozeki is shown as a dedicated vertical seal beside the spine on the holding side(s),
            // keeping the center spine clean and uniform as "横綱".
            if (rawLbl == "横綱大関") "横綱" else rawLbl
        }
        val pairCount = maxOf(easts.size, wests.size)
        for (i in 0 until pairCount) {
            val eRow = easts.getOrNull(i)
            val wRow = wests.getOrNull(i)
            val rowLabel = if (!gk.isHaridashi && divCode == 1 && i > 0 &&
                gk.effectiveTier in 1..4 &&
                (gk.effectiveTier != 1 || list.none { it.rankName == "横綱大関" || it.rikishiId in yokoOzekiIds })
            ) {
                when (gk.effectiveTier) {
                    1 -> "張出横綱"
                    2 -> "張出大関"
                    3 -> "張出関脇"
                    else -> "張出小結"
                }
            } else {
                baseLabel
            }
            out.add(
                BanzukePair(
                    rankOrder = seq++,
                    rankLabel = rowLabel,
                    east = eRow,
                    west = wRow,
                    eastIsYokozunaOzeki = eRow != null && eRow.rikishiId in yokoOzekiIds,
                    westIsYokozunaOzeki = wRow != null && wRow.rikishiId in yokoOzekiIds
                )
            )
        }
        for (o in others) {
            out.add(
                BanzukePair(
                    rankOrder = seq++,
                    rankLabel = baseLabel,
                    east = o,
                    west = null,
                    eastIsYokozunaOzeki = o.rikishiId in yokoOzekiIds
                )
            )
        }
    }
    return out
}

private fun splitRankSpineLabels(rankLabel: String): Pair<String, String?> {
    val clean = rankLabel.trim()
    if (clean.startsWith("張出") && clean.length > 2) {
        val base = clean.removePrefix("張出")
        return formatVerticalRankBadge(base) to "張出"
    }
    if (clean.contains("付出") && clean != "付出") {
        val main = when {
            clean.contains("幕下十枚目") -> "下\n10"
            clean.contains("幕下十五枚目") -> "下\n15"
            clean.startsWith("幕下") -> "幕\n下"
            clean.contains("三段目九十枚目") -> "三\n90"
            clean.contains("三段目百枚目") -> "三\n100"
            clean.startsWith("三段目") -> "三\n段"
            else -> formatVerticalRankBadge(clean.removeSuffix("格付出").removeSuffix("付出"))
        }
        return main to "付出"
    }
    return formatVerticalRankBadge(clean) to null
}

private fun formatVerticalRankBadge(rankLabel: String): String {
    val clean = rankLabel.trim()
    if (clean == "横綱大関") {
        return "横綱\n大関"
    }
    if (clean == "番付外") {
        return "番付\n外"
    }
    val m = BZ_VERTICAL_RANK_REGEX.find(clean)
    if (m != null) {
        return "${m.groupValues[1]}\n${m.groupValues[2]}"
    }
    return if (clean.length == 2) "${clean[0]}\n${clean[1]}" else clean
}

@Composable
private fun ModernBanzukeCard(
    db: SumoDatabase,
    pair: BanzukePair,
    showHoshi: Boolean,
    horizontalOuterPadding: Dp = 10.dp,
    onOpenRikishi: (Int) -> Unit,
    onOpenRikishiBasho: (Int) -> Unit
) {
    val divCode = pair.east?.divisionCode ?: pair.west?.divisionCode
    val rankStyle = remember(divCode, pair.rankLabel) {
        styleForRankTier(resolveSumoRankTier(divCode, pair.rankLabel))
    }
    val (verticalRank, spineSubLabel) = remember(pair.rankLabel) { splitRankSpineLabels(pair.rankLabel) }
    val hasAnyRecord = remember(pair) {
        !pair.east?.recordRaw.isNullOrBlank() || !pair.west?.recordRaw.isNullOrBlank() ||
            !pair.east?.awardMarks.isNullOrBlank() || !pair.west?.awardMarks.isNullOrBlank()
    }
    val hasAnyHoshi = remember(pair, showHoshi) {
        showHoshi && (!pair.east?.hoshiStr.isNullOrBlank() || !pair.west?.hoshiStr.isNullOrBlank())
    }
    val layout = LocalSumoWindowLayout.current
    val isNarrowPhone = layout.contentWidthDp < 380.dp
    val cardFontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceIn(1f, 1.16f)
    val spineWidth = if (isNarrowPhone) 32.dp else 36.dp
    val spineHeight = ((if (hasAnyRecord) 82f else 74f) * cardFontScale).dp
    val reloadTick = LocalImageReloadTick.current
    val eastInitPhoto = remember(pair.east?.thumbLocalPath, reloadTick) {
        db.hasImageSync(pair.east?.thumbLocalPath)
    }
    var eastHasPhoto by remember(pair.east?.thumbLocalPath, reloadTick) { mutableStateOf(eastInitPhoto) }
    val eastPath = pair.east?.thumbLocalPath
    if (!eastPath.isNullOrBlank() && !db.isImageFileCached(eastPath)) {
        LaunchedEffect(eastPath, reloadTick) {
            eastHasPhoto = withContext(Dispatchers.IO) { db.resolveImageFile(eastPath) != null }
        }
    }
    val westInitPhoto = remember(pair.west?.thumbLocalPath, reloadTick) {
        db.hasImageSync(pair.west?.thumbLocalPath)
    }
    var westHasPhoto by remember(pair.west?.thumbLocalPath, reloadTick) { mutableStateOf(westInitPhoto) }
    val westPath = pair.west?.thumbLocalPath
    if (!westPath.isNullOrBlank() && !db.isImageFileCached(westPath)) {
        LaunchedEffect(westPath, reloadTick) {
            westHasPhoto = withContext(Dispatchers.IO) { db.resolveImageFile(westPath) != null }
        }
    }
    val reservePortraitSlot = eastHasPhoto || westHasPhoto

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalOuterPadding)
            .clip(BZ_SHAPE_12)
            .background(rankStyle.cardBgBrush)
            .border(rankStyle.cardBorderWidth, rankStyle.cardBorderColor, BZ_SHAPE_12)
    ) {
        RankOrnamentOverlay(
            style = rankStyle,
            modifier = Modifier.matchParentSize()
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp, horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ModernBanzukeSideSlot(
                    db = db,
                    r = pair.east,
                    rankStyle = rankStyle,
                    modifier = Modifier.weight(1f),
                    isEast = true,
                    isNarrowPhone = isNarrowPhone,
                    hasPhoto = eastHasPhoto,
                    reservePortraitSlot = reservePortraitSlot,
                    hasAnyRecord = hasAnyRecord,
                    mainRowMinHeight = spineHeight,
                    isYokozunaOzeki = pair.eastIsYokozunaOzeki,
                    onOpenRikishi = onOpenRikishi,
                    onOpenRikishiBasho = onOpenRikishiBasho
                )

                RankSpineBadge(
                    style = rankStyle,
                    verticalRank = verticalRank,
                    subLabel = spineSubLabel,
                    height = spineHeight,
                    width = spineWidth
                )

                ModernBanzukeSideSlot(
                    db = db,
                    r = pair.west,
                    rankStyle = rankStyle,
                    modifier = Modifier.weight(1f),
                    isEast = false,
                    isNarrowPhone = isNarrowPhone,
                    hasPhoto = westHasPhoto,
                    reservePortraitSlot = reservePortraitSlot,
                    hasAnyRecord = hasAnyRecord,
                    mainRowMinHeight = spineHeight,
                    isYokozunaOzeki = pair.westIsYokozunaOzeki,
                    onOpenRikishi = onOpenRikishi,
                    onOpenRikishiBasho = onOpenRikishiBasho
                )
            }

            if (hasAnyHoshi) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val east = pair.east
                    val west = pair.west
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(12.dp)
                            .let { m -> if (east != null && !east.hoshiStr.isNullOrBlank()) m.clickable { onOpenRikishiBasho(east.rikishiId) } else m }
                            .horizontalScroll(rememberScrollState()),
                        contentAlignment = Alignment.Center
                    ) {
                        if (east != null && !east.hoshiStr.isNullOrBlank()) {
                            HoshiStrip(east.hoshiStr, glyphSize = 6.5.dp, gap = 0.6.dp)
                        }
                    }
                    Spacer(Modifier.width(spineWidth))
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(12.dp)
                            .let { m -> if (west != null && !west.hoshiStr.isNullOrBlank()) m.clickable { onOpenRikishiBasho(west.rikishiId) } else m }
                            .horizontalScroll(rememberScrollState()),
                        contentAlignment = Alignment.Center
                    ) {
                        if (west != null && !west.hoshiStr.isNullOrBlank()) {
                            HoshiStrip(west.hoshiStr, glyphSize = 6.5.dp, gap = 0.6.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModernBanzukeSideSlot(
    db: SumoDatabase,
    r: BanzukeRow?,
    rankStyle: RankTierStyle,
    modifier: Modifier,
    isEast: Boolean,
    isNarrowPhone: Boolean,
    hasPhoto: Boolean,
    reservePortraitSlot: Boolean,
    hasAnyRecord: Boolean,
    mainRowMinHeight: Dp,
    isYokozunaOzeki: Boolean = false,
    onOpenRikishi: (Int) -> Unit,
    onOpenRikishiBasho: (Int) -> Unit
) {
    if (r == null) {
        Box(modifier.heightIn(min = mainRowMinHeight + 6.dp))
        return
    }
    val fontScale = LocalDensity.current.fontScale
    val denseScaleFactor = denseFontDamp(fontScale, targetMaxScale = 1.15f, minFloor = 0.56f)
    val portraitW = if (isNarrowPhone) 44.dp else 52.dp
    val portraitH = if (isNarrowPhone) 55.dp else 65.dp
    val nav = LocalSumoNavigator.current
    val heyaLabel = remember(r.heyaNameAtBasho) { formatHeyaName(r.heyaNameAtBasho, withSuffix = false) }
    val birthplaceLabel = remember(r.shusshin, r.prefName) {
        formatBirthplace(r.shusshin, compact = true) ?: formatBirthplace(r.prefName, compact = true)
    }
    val birthplaceKey = remember(birthplaceLabel) { extractBirthplaceFilterKey(birthplaceLabel) }
    val showPortrait = hasPhoto || reservePortraitSlot

    Row(
        modifier = modifier
            .clip(BZ_SHAPE_9)
            .heightIn(min = mainRowMinHeight + 6.dp)
            .padding(horizontal = 3.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
            // East: exact 4:5 portrait on outer LEFT edge with TopCenter framing
            if (isEast && showPortrait) {
                LocalSumoImage(
                    db = db,
                    localPath = if (hasPhoto) r.thumbLocalPath else null,
                    contentDescription = r.shikona,
                    modifier = Modifier
                        .width(portraitW)
                        .height(portraitH)
                        .clip(BZ_SHAPE_8)
                        .border(rankStyle.portraitBorderWidth, rankStyle.portraitBorderColor, BZ_SHAPE_8)
                        .clickable { onOpenRikishi(r.rikishiId) },
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    placeholderText = r.shikona.substringBefore(" "),
                    maxDecodePx = 180
                )
            }

            // West: vertical Yokozuna-Ozeki seal hugs the RIGHT side of the center spine
            if (!isEast && isYokozunaOzeki) {
                YokozunaOzekiVerticalSeal()
            }

            // Fixed-height text slots so East and West names, records, heyas, and birthplaces align on exact baselines
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (hasAnyRecord) 2.dp else 3.dp)
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 20.dp)
                        .clip(BZ_SHAPE_5)
                        .clickable { onOpenRikishi(r.rikishiId) },
                    horizontalArrangement = Arrangement.spacedBy(2.5.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val shortName = remember(r.shikona) { r.shikona.substringBefore(" ") }
                    val baseNameSp = when {
                        shortName.length >= 6 -> 10.5f
                        shortName.length == 5 -> 12f
                        shortName.length == 4 -> 13.5f
                        else -> 15f
                    }
                    val nameFontSize = (baseNameSp * denseScaleFactor).sp
                    Text(
                        text = shortName,
                        style = SumoTightTextStyle,
                        fontSize = nameFontSize,
                        lineHeight = (nameFontSize.value + 1.5f).sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = SumoColors.Heading,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    RankDeltaBadge(
                        movement = r.rankMovement,
                        isDivisionDebut = r.isDivisionDebut,
                        isNewHighestRank = r.isNewHighestRank,
                        isRePromotion = r.isRePromotion,
                        isRetiredAtBasho = r.isRetiredAtBasho
                    )
                }

                if (hasAnyRecord) {
                    val baseRec = remember(r.recordRaw) { cleanRecordRaw(r.recordRaw) ?: "" }
                    val awardLen = remember(r.awardMarks) { r.awardMarks?.count { !it.isWhitespace() } ?: 0 }
                    val displayRec = remember(baseRec, awardLen, r.wins, r.losses, r.absences) {
                        if (awardLen >= 3 && r.wins != null && r.losses != null && (r.absences ?: 0) == 0) {
                            "${r.wins}-${r.losses}"
                        } else baseRec
                    }
                    FlowRow(
                        modifier = Modifier
                            .heightIn(min = 18.dp)
                            .let { m ->
                                if (displayRec.isNotBlank() || awardLen > 0) {
                                    m.clip(BZ_SHAPE_5).clickable { onOpenRikishiBasho(r.rikishiId) }
                                } else m
                            },
                        horizontalArrangement = Arrangement.spacedBy(if (awardLen >= 3) 2.dp else 2.5.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        if (displayRec.isNotBlank()) {
                            val isKachikoshi = (r.wins ?: 0) > (r.losses ?: 0)
                            val baseRecSp = when {
                                displayRec.length >= 7 && awardLen >= 1 -> 9f
                                displayRec.length >= 9 || awardLen >= 3 -> 9.5f
                                displayRec.length >= 6 || awardLen >= 2 -> 10f
                                awardLen == 1 -> 11f
                                else -> 12.5f
                            }
                            val recFontSize = (baseRecSp * denseScaleFactor).sp
                            Text(
                                displayRec,
                                style = SumoTabularTextStyle,
                                fontSize = recFontSize,
                                lineHeight = (recFontSize.value + 1.5f).sp,
                                fontWeight = if (isKachikoshi) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = if (isKachikoshi) SumoColors.Indigo else SumoColors.MutedText,
                                textAlign = TextAlign.Center
                            )
                        }
                        if (awardLen > 0) {
                            AwardMarksRow(awardMarks = r.awardMarks, compact = true)
                        }
                    }
                }

                Box(
                    modifier = Modifier.heightIn(min = 15.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (!heyaLabel.isNullOrBlank()) {
                        val heyaFont = ((if (heyaLabel.length >= 7) 9.5f else 10.5f) * denseScaleFactor).sp
                        Text(
                            text = heyaLabel,
                            style = SumoTightTextStyle,
                            fontSize = heyaFont,
                            lineHeight = (heyaFont.value + 1.8f).sp,
                            fontWeight = FontWeight.Medium,
                            color = SumoColors.Link,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .clip(BZ_SHAPE_4)
                                .clickable { r.heyaNameAtBasho?.let { nav.openHeyaByName(it) } }
                        )
                    }
                }

                Box(
                    modifier = Modifier.heightIn(min = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (!birthplaceLabel.isNullOrBlank()) {
                        val bpBase = when {
                            birthplaceLabel.length >= 11 -> 8.5f
                            else -> 9f
                        }
                        val bpFont = (bpBase * denseScaleFactor).sp
                        Text(
                            text = birthplaceLabel,
                            style = SumoTightTextStyle,
                            fontSize = bpFont,
                            lineHeight = (bpFont.value + 1.8f).sp,
                            color = SumoColors.MutedText,
                            textAlign = TextAlign.Center,
                            modifier = if (birthplaceKey != null) {
                                Modifier
                                    .clip(BZ_SHAPE_4)
                                    .clickable { nav.openSearchFiltered(null, birthplaceKey, null, null) }
                            } else Modifier
                        )
                    }
                }
            }

            // East: vertical Yokozuna-Ozeki seal hugs the LEFT side of the center spine
            if (isEast && isYokozunaOzeki) {
                YokozunaOzekiVerticalSeal()
            }

            // West: exact 4:5 portrait on outer RIGHT edge with TopCenter framing
            if (!isEast && showPortrait) {
                LocalSumoImage(
                    db = db,
                    localPath = if (hasPhoto) r.thumbLocalPath else null,
                    contentDescription = r.shikona,
                    modifier = Modifier
                        .width(portraitW)
                        .height(portraitH)
                        .clip(BZ_SHAPE_8)
                        .border(rankStyle.portraitBorderWidth, rankStyle.portraitBorderColor, BZ_SHAPE_8)
                        .clickable { onOpenRikishi(r.rikishiId) },
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    placeholderText = r.shikona.substringBefore(" "),
                    maxDecodePx = 180
                )
            }
    }
}

@Composable
fun BashoPickerDialog(
    allBashos: List<BashoItem>,
    currentBashoId: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var filter by remember { mutableStateOf("") }
    val filtered = remember(allBashos, filter) {
        val f = filter.trim()
        if (f.isEmpty()) allBashos else allBashos.filter {
            it.bashoId.contains(f) || it.nameJp.contains(f) || (it.sumodbLabel?.contains(f) == true) ||
                (it.venueJp?.contains(f) == true)
        }
    }
    val layout = LocalSumoWindowLayout.current
    val pickerMaxHeight = (layout.heightDp * 0.50f).coerceIn(140.dp, 420.dp)
    val initialIdx = remember(allBashos, currentBashoId) {
        allBashos.indexOfFirst { it.bashoId == currentBashoId }.coerceAtLeast(0)
    }
    val pickerListState = rememberLazyListState(initialFirstVisibleItemIndex = initialIdx)
    SumoPickerDialog(
        title = "場所を選択（全${allBashos.size}場所）",
        onDismiss = onDismiss
    ) {
        Column(modifier = Modifier.heightIn(max = pickerMaxHeight)) {
            SumoSearchField(
                value = filter,
                onValueChange = { filter = it },
                placeholder = "例: 2026 / 令和 / 平成 / 昭和",
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            val pickerDamp = denseFontDamp(LocalDensity.current.fontScale, targetMaxScale = 1.25f, minFloor = 0.62f)
            LazyColumn(state = pickerListState, modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                items(filtered, key = { it.bashoId }) { b ->
                    val isCur = b.bashoId == currentBashoId
                    val city = remember(b.venueJp) {
                        val raw = b.venueJp?.trim().orEmpty()
                        BZ_VENUE_CITY_REGEX.find(raw)?.groupValues?.getOrNull(1)
                            ?: raw.ifBlank { null }
                    }
                    val subMeta = remember(b.nameJp, b.year, b.month, city) {
                        val ym = "${b.year}年${b.month}月"
                        val includeYm = !b.nameJp.contains(ym)
                        listOfNotNull(if (includeYm) ym else null, city).joinToString(" · ")
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isCur) SumoColors.IndigoSoft else SumoColors.CardBg)
                            .border(
                                width = if (isCur) SumoBorders.Standard else SumoBorders.Thin,
                                color = if (isCur) SumoColors.Indigo else SumoColors.TableBorder,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable { onSelect(b.bashoId) }
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = b.nameJp,
                                style = SumoTabularTextStyle,
                                fontSize = (13.5f * pickerDamp).sp,
                                lineHeight = (16.5f * pickerDamp).sp,
                                fontWeight = if (isCur) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = if (isCur) SumoColors.Indigo else SumoColors.Heading
                            )
                            if (subMeta.isNotBlank()) {
                                Text(
                                    text = subMeta,
                                    style = SumoTabularTextStyle,
                                    fontSize = (11f * pickerDamp).sp,
                                    lineHeight = (14f * pickerDamp).sp,
                                    color = SumoColors.MutedText
                                )
                            }
                        }
                        if (!b.sumodbLabel.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isCur) SumoColors.Indigo else SumoColors.ChipBg)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = b.sumodbLabel,
                                    style = SumoTabularTextStyle,
                                    fontSize = (11f * pickerDamp).sp,
                                    lineHeight = (13f * pickerDamp).sp,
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
