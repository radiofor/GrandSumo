package com.grandsumo.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.BanzukeRow
import com.grandsumo.app.data.H2HOpponentSummary
import com.grandsumo.app.data.KimariteCountStat
import com.grandsumo.app.data.MeasurementPoint
import com.grandsumo.app.data.QuestionnaireItem
import com.grandsumo.app.data.RelatedRikishiItem
import com.grandsumo.app.data.RikishiProfile
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.FullscreenLocalImageDialog
import com.grandsumo.app.ui.components.InfoKeyValueRow
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.RankDeltaBadge
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SegmentedTabGrid
import com.grandsumo.app.ui.components.SumoSearchField
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.cleanShikonaDisplay
import com.grandsumo.app.ui.components.extractBirthplaceFilterKey
import com.grandsumo.app.ui.components.formatBashoIdJp
import com.grandsumo.app.ui.components.formatBirthDateJp
import com.grandsumo.app.ui.components.formatBirthplace
import com.grandsumo.app.ui.components.formatHeyaName
import com.grandsumo.app.ui.components.parseJapaneseBashoId
import com.grandsumo.app.ui.components.sumoOpaqueCrossfade
import com.grandsumo.app.ui.theme.HoshiStrip
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.capture.LongCaptureController
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberLazyCaptureTarget
import com.grandsumo.app.ui.theme.SumoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.Collator
import java.util.Locale

private val TOKUIWAZA_SPLIT_REGEX = Regex("[・、,/／\\s　]+")
private val H2H_SORT_TABS = listOf(0 to "対戦回数順", 1 to "最近対戦順", 2 to "勝ち数順", 3 to "名前順")
private val BANZUKE_GUIDE_FRACS = floatArrayOf(0.04f, 0.25f, 0.54f, 0.72f, 0.90f)
private val WEIGHT_GUIDE_FRACS = floatArrayOf(0f, 0.5f, 1f)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RikishiDetailScreen(
    db: SumoDatabase,
    rikishiId: Int,
    onBack: () -> Unit,
    onOpenRikishi: (Int) -> Unit,
    onOpenBanzuke: (String) -> Unit,
    onOpenRikishiBasho: (Int, String?) -> Unit,
    onOpenOpponent: (Int, Int) -> Unit,
    onOpenKimariteBouts: (Int, String, Boolean) -> Unit,
    onOpenHeya: (Int) -> Unit
) {
    val dataRevision = LocalDataRevision.current
    val initialProfile = remember(rikishiId, dataRevision) { db.peekRikishiProfile(rikishiId) }
    val initialBanzuke = remember(rikishiId, dataRevision) { db.peekRikishiBanzukeHistory(rikishiId) }
    val initialH2H = remember(rikishiId, dataRevision) { db.peekRikishiH2HSummary(rikishiId) }
    val initialKimPair = remember(rikishiId, dataRevision) { db.peekRikishiKimariteStatsPair(rikishiId) }
    val initialMeasure = remember(rikishiId, dataRevision) { db.peekRikishiMeasurements(rikishiId) }

    var profile by remember(rikishiId) { mutableStateOf(initialProfile) }
    var profileLoaded by remember(rikishiId) { mutableStateOf(initialProfile != null) }
    var selectedTab by rememberSaveable(rikishiId) { mutableIntStateOf(0) }
    var displayedTab by remember(rikishiId) { mutableIntStateOf(selectedTab) }
    var banzukeHist by remember(rikishiId) { mutableStateOf(initialBanzuke ?: emptyList()) }
    var measurements by remember(rikishiId) { mutableStateOf(initialMeasure ?: emptyList()) }
    var h2hList by remember(rikishiId) { mutableStateOf(initialH2H ?: emptyList()) }
    var winKimarite by remember(rikishiId) { mutableStateOf(initialKimPair?.first ?: emptyList()) }
    var loseKimarite by remember(rikishiId) { mutableStateOf(initialKimPair?.second ?: emptyList()) }
    var questionnaire by remember(rikishiId) { mutableStateOf<List<QuestionnaireItem>>(emptyList()) }
    var related by remember(rikishiId) { mutableStateOf<List<RelatedRikishiItem>>(emptyList()) }
    var loadedTabRevs by remember(rikishiId) {
        mutableStateOf(
            buildMap {
                if (initialBanzuke != null) put(1, dataRevision)
                if (initialH2H != null) put(2, dataRevision)
                if (initialKimPair != null) put(3, dataRevision)
                if (initialMeasure != null) put(4, dataRevision)
            }
        )
    }
    val loadedTabs = loadedTabRevs.keys
    var fullscreenPhoto by remember(rikishiId) { mutableStateOf<Pair<String, String>?>(null) }

    LaunchedEffect(rikishiId, dataRevision) {
        val p = db.peekRikishiProfile(rikishiId) ?: db.getRikishiProfile(rikishiId)
        profile = p
        profileLoaded = true
        if (p?.nskId != null) {
            coroutineScope {
                val qDef = async { db.getRikishiQuestionnaire(p.nskId) }
                val rDef = async { db.getRikishiRelated(p.nskId) }
                questionnaire = qDef.await()
                related = rDef.await()
            }
        }
    }

    LaunchedEffect(rikishiId, selectedTab, dataRevision) {
        if (selectedTab != 0 && loadedTabRevs[selectedTab] != dataRevision) {
            when (selectedTab) {
                1 -> banzukeHist = db.getRikishiBanzukeHistory(rikishiId)
                2 -> h2hList = db.getRikishiH2HSummary(rikishiId)
                3 -> {
                    val pair = db.getRikishiKimariteStatsPair(rikishiId)
                    winKimarite = pair.first
                    loseKimarite = pair.second
                }
                4 -> measurements = db.getRikishiMeasurements(rikishiId)
            }
            loadedTabRevs = loadedTabRevs + (selectedTab to dataRevision)
        }
        // Only advance displayedTab AFTER data is loaded so incoming tab never flashes empty white
        displayedTab = selectedTab
    }

    val p = profile
    val nav = LocalSumoNavigator.current
    val tabs = remember { listOf("基本情報", "場所戦績", "対戦相手", "決まり手", "体格推移") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(
            title = p?.shikona?.let(::cleanShikonaDisplay) ?: if (profileLoaded) "力士詳細" else "",
            subtitle = p?.shikonaKana?.ifBlank { null },
            onBack = onBack
        )

        if (profileLoaded && p == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("力士データが見つかりません", fontSize = 13.sp, color = SumoColors.MutedText)
            }
            return
        }

        val layout = LocalSumoWindowLayout.current
        val useTwoPaneProfile = layout.contentWidthDp >= 780.dp

        AnimatedVisibility(
            visible = p != null,
            enter = fadeIn(tween(220)),
            modifier = Modifier.weight(1f)
        ) {
            val loadedProfile = p ?: return@AnimatedVisibility
            val mainPhoto = loadedProfile.photoLocalPath ?: loadedProfile.sumodbPhotoLocalPath ?: loadedProfile.thumbLocalPath
            val rankLine = if (!loadedProfile.isRetired && !loadedProfile.currentRank.isNullOrBlank()) {
                "現役：${loadedProfile.currentRank}"
            } else {
                "最高位：${loadedProfile.highestRank ?: loadedProfile.highestRankSumodb ?: "不明"}" + if (loadedProfile.isRetired) "（引退）" else ""
            }
            val heroHeya = formatHeyaName(loadedProfile.heyaName)
            val heroShusshin = formatBirthplace(loadedProfile.shusshin)
            val heroBpKey = extractBirthplaceFilterKey(heroShusshin)
            val heroStats = buildList {
                loadedProfile.careerWins?.let { add(Triple("通算", "${it}勝", false)) }
                loadedProfile.makuuchiWins?.let { if (it > 0) add(Triple("幕内", "${it}勝", false)) }
                loadedProfile.yushoMakuuchi?.let { if (it > 0) add(Triple("幕内優勝", "${it}回", true)) }
                loadedProfile.junYushoMakuuchi?.let { if (it > 0) add(Triple("準優勝", "${it}回", false)) }
            }

            val heroRankAndTegata: @Composable (Boolean) -> Unit = { centered ->
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(SumoColors.Gold)
                            .padding(horizontal = 9.dp, vertical = 3.5.dp)
                    ) {
                        Text(rankLine, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = SumoColors.Indigo)
                    }
                    if (!loadedProfile.tegataLocalPath.isNullOrBlank()) {
                        val isYoko = (loadedProfile.highestRank ?: loadedProfile.highestRankSumodb ?: "").contains("横綱")
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(SumoColors.Gold.copy(alpha = 0.16f))
                                .border(0.9.dp, SumoColors.Gold.copy(alpha = 0.65f), RoundedCornerShape(6.dp))
                                .clickable {
                                    fullscreenPhoto = loadedProfile.tegataLocalPath to "${loadedProfile.shikona} 手形"
                                }
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = if (isYoko) "横綱手形" else "手形",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.Gold
                            )
                        }
                    }
                }
            }

            val heroMetaChips: @Composable (Boolean) -> Unit = { centered ->
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    if (!heroHeya.isNullOrBlank() && !loadedProfile.heyaName.isNullOrBlank()) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(Color.White.copy(alpha = 0.13f))
                                .border(0.8.dp, SumoColors.Gold.copy(alpha = 0.45f), RoundedCornerShape(7.dp))
                                .clickable {
                                    if (loadedProfile.heyaId != null) onOpenHeya(loadedProfile.heyaId)
                                    else nav.openHeyaByName(loadedProfile.heyaName)
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                heroHeya,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SumoColors.Gold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            ChevronGlyph(color = SumoColors.Gold.copy(alpha = 0.85f), size = 10.dp)
                        }
                    }
                    if (!heroShusshin.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(Color.White.copy(alpha = 0.09f))
                                .border(0.6.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(7.dp))
                                .let { m ->
                                    if (heroBpKey != null) m.clickable { nav.openSearchFiltered(null, heroBpKey, null, null) } else m
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                heroShusshin,
                                fontSize = 11.5.sp,
                                color = Color.White.copy(alpha = 0.94f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (!loadedProfile.university.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(Color.White.copy(alpha = 0.09f))
                                .border(0.6.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(7.dp))
                                .clickable { nav.openSearchFiltered(null, null, null, loadedProfile.university) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                loadedProfile.university,
                                fontSize = 11.5.sp,
                                color = Color.White.copy(alpha = 0.94f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            val tabsArea: @Composable (Modifier) -> Unit = { areaModifier ->
                Column(modifier = areaModifier) {
                    SegmentedTabGrid(
                        items = tabs.mapIndexed { idx, label -> idx to label },
                        selected = selectedTab,
                        columnsPerRow = 5,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        onSelect = { selectedTab = it }
                    )

                    AnimatedContent(
                        targetState = displayedTab,
                        transitionSpec = { sumoOpaqueCrossfade(185) },
                        modifier = Modifier.weight(1f),
                        label = "rikishiTab"
                    ) { tabIdx ->
                        Box(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
                        when (tabIdx) {
                            0 -> ProfileBasicTab(db, loadedProfile, questionnaire, related, onOpenRikishi, onOpenBanzuke, onOpenHeya) { path, title ->
                                fullscreenPhoto = path to title
                            }
                            1 -> ProfileBanzukeTab(
                                rows = banzukeHist,
                                loaded = 1 in loadedTabs,
                                onOpenBanzuke = onOpenBanzuke,
                                onOpenBashoBouts = { bid -> onOpenRikishiBasho(rikishiId, bid) }
                            )
                            2 -> ProfileH2HTab(
                                db = db,
                                rikishiId = rikishiId,
                                list = h2hList,
                                loaded = 2 in loadedTabs,
                                onOpenRikishi = onOpenRikishi,
                                onOpenBanzuke = onOpenBanzuke
                            ) { opp ->
                                onOpenOpponent(rikishiId, opp.opponentId)
                            }
                            3 -> ProfileKimariteTab(
                                db = db,
                                wins = winKimarite,
                                losses = loseKimarite,
                                loaded = 3 in loadedTabs,
                                onSelectKimarite = { name, isWin -> onOpenKimariteBouts(rikishiId, name, isWin) }
                            )
                            4 -> ProfileMeasurementsTab(
                                points = measurements,
                                loaded = 4 in loadedTabs,
                                onOpenBanzuke = onOpenBanzuke
                            )
                        }
                        }
                    }
                }
            }

            if (useTwoPaneProfile) {
                // Tablet Landscape / Wide Master-Detail: docked Indigo Profile Sidebar + full-height Tab Pane
                val sideW = if (layout.contentWidthDp >= 980.dp) 296.dp else 248.dp
                val photoW = if (layout.contentWidthDp >= 980.dp) 116.dp else 92.dp
                val photoH = photoW * 1.25f
                Row(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .width(sideW)
                            .fillMaxHeight()
                            .background(SumoColors.Indigo)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        LocalSumoImage(
                            db = db,
                            localPath = mainPhoto,
                            contentDescription = loadedProfile.shikona,
                            modifier = Modifier
                                .width(photoW)
                                .height(photoH)
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.6.dp, SumoColors.Gold.copy(alpha = 0.78f), RoundedCornerShape(12.dp))
                                .let { m -> if (!mainPhoto.isNullOrBlank()) m.clickable { fullscreenPhoto = mainPhoto to loadedProfile.shikona } else m },
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                            placeholderText = loadedProfile.shikona,
                            maxDecodePx = 960
                        )
                        heroRankAndTegata(true)
                        heroMetaChips(true)
                        if (heroStats.isNotEmpty()) {
                            HeroStatsBar(stats = heroStats, maxColumns = 2)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        tabsArea(
                            Modifier
                                .fillMaxSize()
                                .widthIn(max = 880.dp)
                        )
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Sleek Deep-Indigo Hero Card (balanced portrait + meta row + full-width KPI strip)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SumoColors.Indigo),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 820.dp)
                                .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                LocalSumoImage(
                                    db = db,
                                    localPath = mainPhoto,
                                    contentDescription = loadedProfile.shikona,
                                    modifier = Modifier
                                        .width(if (layout.isTabletOrWide) 92.dp else 80.dp)
                                        .height(if (layout.isTabletOrWide) 115.dp else 100.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(1.5.dp, SumoColors.Gold.copy(alpha = 0.72f), RoundedCornerShape(10.dp))
                                        .let { m -> if (!mainPhoto.isNullOrBlank()) m.clickable { fullscreenPhoto = mainPhoto to loadedProfile.shikona } else m },
                                    contentScale = ContentScale.Crop,
                                    alignment = Alignment.TopCenter,
                                    placeholderText = loadedProfile.shikona,
                                    maxDecodePx = 640
                                )

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    heroRankAndTegata(false)
                                    heroMetaChips(false)
                                }
                            }

                            if (heroStats.isNotEmpty()) {
                                HeroStatsBar(stats = heroStats, maxColumns = 4)
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        tabsArea(
                            Modifier
                                .fillMaxSize()
                                .widthIn(max = 820.dp)
                        )
                    }
                }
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
private fun HeroStatsBar(
    stats: List<Triple<String, String, Boolean>>,
    maxColumns: Int
) {
    val rows = stats.chunked(maxColumns.coerceAtLeast(1))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .border(0.7.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
    ) {
        rows.forEachIndexed { rowIdx, rowItems ->
            if (rowIdx > 0) {
                HorizontalDivider(color = Color.White.copy(alpha = 0.12f), thickness = 0.6.dp)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                rowItems.forEachIndexed { idx, (label, value, highlightGold) ->
                    if (idx > 0) {
                        Box(
                            modifier = Modifier
                                .width(0.6.dp)
                                .height(24.dp)
                                .background(Color.White.copy(alpha = 0.15f))
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        Text(
                            text = label,
                            fontSize = 10.sp,
                            color = Color.White.copy(alpha = 0.66f),
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = value,
                            fontSize = 14.sp,
                            color = if (highlightGold) SumoColors.Gold else Color.White,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileBasicTab(
    db: SumoDatabase,
    p: RikishiProfile,
    questionnaire: List<QuestionnaireItem>,
    related: List<RelatedRikishiItem>,
    onOpenRikishi: (Int) -> Unit,
    onOpenBanzuke: (String) -> Unit,
    onOpenHeya: (Int) -> Unit,
    onOpenImage: (String, String) -> Unit
) {
    val nav = LocalSumoNavigator.current
    val listState = rememberLazyListState()
    val breakdowns = remember(p.sumodbCareerBreakdownJson) {
        val out = ArrayList<Pair<String, String>>()
        p.sumodbCareerBreakdownJson?.let { raw ->
            try {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optJSONObject(k)?.optString("raw", "") ?: ""
                    if (v.isNotBlank()) out.add(k to v)
                }
            } catch (_: Exception) {
            }
        }
        out
    }
    val deathDate = remember(p.sumodbExtraFieldsJson) {
        p.sumodbExtraFieldsJson?.let { raw ->
            try { JSONObject(raw).optString("没年月日", "").ifBlank { null } } catch (_: Exception) { null }
        }
    }
    val tokuiTokens = remember(p.tokuiwaza) {
        p.tokuiwaza?.trim()?.ifBlank { null }
            ?.split(TOKUIWAZA_SPLIT_REGEX)
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()
    }

    val captureTarget = rememberLazyCaptureTarget(
        listState = listState,
        title = "${p.shikona}_基本情報",
        alwaysFull = true
    )

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().captureViewport(captureTarget)) {
            item { SectionBanner("基本プロフィール") }
            item {
                InfoKeyValueRow("四股名", listOfNotNull(cleanShikonaDisplay(p.shikona), p.shikonaKana?.let { "（$it）" }).joinToString(" "))
                InfoKeyValueRow("本名", p.realName ?: p.realNameSumodb)
                if (!p.realNameSumodb.isNullOrBlank() && p.realNameSumodb != p.realName) {
                    InfoKeyValueRow("本名変遷", p.realNameSumodb)
                }
                val birthLabel = remember(p.birthDateRaw, p.birthDate) { formatBirthDateJp(p.birthDateRaw, p.birthDate) }
                InfoKeyValueRow("生年月日", birthLabel)
                InfoKeyValueRow("没年月日", deathDate)
                val formattedShusshin = remember(p.shusshin) { formatBirthplace(p.shusshin) }
                val bpKey = remember(formattedShusshin) { extractBirthplaceFilterKey(formattedShusshin) }
                InfoKeyValueRow(
                    "出身地",
                    formattedShusshin,
                    onClick = bpKey?.let { key -> { nav.openSearchFiltered(null, key, null, null) } }
                )
                InfoKeyValueRow(
                    "出身大学",
                    p.university,
                    onClick = p.university?.ifBlank { null }?.let { uni -> { nav.openSearchFiltered(null, null, null, uni) } }
                )
                InfoKeyValueRow(
                    "所属部屋",
                    remember(p.heyaName) { formatHeyaName(p.heyaName) },
                    onClick = when {
                        p.heyaId != null -> { { onOpenHeya(p.heyaId) } }
                        !p.heyaName.isNullOrBlank() -> { { nav.openHeyaByName(p.heyaName) } }
                        else -> null
                    }
                )
                InfoKeyValueRow("身長・体重", remember(p.heightCm, p.weightKg) {
                    buildString {
                        p.heightCm?.let { append(String.format(Locale.US, "%.1fcm", it)) }
                        if (p.heightCm != null && p.weightKg != null) append(" ／ ")
                        p.weightKg?.let { append(String.format(Locale.US, "%.1fkg", it)) }
                    }.ifBlank { null }
                })
                if (tokuiTokens.isNotEmpty()) {
                    var kimMapReady by remember { mutableStateOf(db.peekAllKimarite().isNotEmpty()) }
                    LaunchedEffect(kimMapReady) {
                        if (!kimMapReady) {
                            withContext(Dispatchers.IO) { db.resolveKimariteIdxSync("寄り切り") }
                            kimMapReady = true
                        }
                    }
                    val tokuiChips = remember(tokuiTokens, nav, kimMapReady) {
                        tokuiTokens.map { tok ->
                            val hasKim = db.peekKimariteIdxSync(tok) != null
                            Triple(tok, false, if (hasKim) ({ nav.openKimariteByName(tok) }) else null)
                        }
                    }
                    ProfileActionChipRow(label = "得意技", chips = tokuiChips)
                }
                InfoKeyValueRow("改名歴", p.shikonaHistory ?: p.shikonaHistorySumodb)
                InfoKeyValueRow("年寄名跡", p.toshiyoriHistory)
            }

            item(key = "sec_promo", contentType = "banner") { SectionBanner("昇進・番付履歴", "場所タップで番付へ") }
            item(key = "card_promo", contentType = "info_card") {
                val promoBids = remember(p.id, p.debutBasho, p.debutRaw, p.shinJuryoRaw, p.shinNyumakuRaw, p.shinSanyakuRaw, p.ozekiPromoRaw, p.yokozunaPromoRaw, p.intaiBasho, p.intaiRaw) {
                    listOf(
                        p.debutBasho?.ifBlank { null } ?: parseJapaneseBashoId(p.debutRaw),
                        parseJapaneseBashoId(p.shinJuryoRaw),
                        parseJapaneseBashoId(p.shinNyumakuRaw),
                        parseJapaneseBashoId(p.shinSanyakuRaw),
                        parseJapaneseBashoId(p.ozekiPromoRaw),
                        parseJapaneseBashoId(p.yokozunaPromoRaw),
                        p.intaiBasho?.ifBlank { null } ?: parseJapaneseBashoId(p.intaiRaw)
                    )
                }
                InfoKeyValueRow("最高位", p.highestRankSumodb ?: p.highestRank)
                InfoKeyValueRow("初土俵", p.debutRaw ?: p.debutBasho?.let(::formatBashoIdJp), onClick = promoBids[0]?.let { bid -> { onOpenBanzuke(bid) } })
                InfoKeyValueRow("新十両", p.shinJuryoRaw, onClick = promoBids[1]?.let { bid -> { onOpenBanzuke(bid) } })
                InfoKeyValueRow("新入幕", p.shinNyumakuRaw, onClick = promoBids[2]?.let { bid -> { onOpenBanzuke(bid) } })
                InfoKeyValueRow("新三役", p.shinSanyakuRaw, onClick = promoBids[3]?.let { bid -> { onOpenBanzuke(bid) } })
                InfoKeyValueRow("大関昇進", p.ozekiPromoRaw, onClick = promoBids[4]?.let { bid -> { onOpenBanzuke(bid) } })
                InfoKeyValueRow("横綱昇進", p.yokozunaPromoRaw, onClick = promoBids[5]?.let { bid -> { onOpenBanzuke(bid) } })
                InfoKeyValueRow("引退・最終", p.intaiRaw ?: p.intaiBasho?.let(::formatBashoIdJp), onClick = promoBids[6]?.let { bid -> { onOpenBanzuke(bid) } })
            }

            item { SectionBanner("生涯成績・各賞") }
            item {
                InfoKeyValueRow("生涯戦歴", p.careerRecordRaw)
                InfoKeyValueRow("幕内戦歴", p.makuuchiRecordRaw)
                val yushoChips = buildList<Triple<String, Boolean, (() -> Unit)?>> {
                    p.yushoMakuuchi?.let { if (it > 0) add(Triple("幕内優勝 ${it}回", true, null)) }
                    p.junYushoMakuuchi?.let { if (it > 0) add(Triple("幕内準優勝 ${it}回", false, null)) }
                    p.yushoJuryo?.let { if (it > 0) add(Triple("十両優勝 ${it}回", false, null)) }
                    p.yushoMakushita?.let { if (it > 0) add(Triple("幕下優勝 ${it}回", false, null)) }
                    p.yushoSandanme?.let { if (it > 0) add(Triple("三段目優勝 ${it}回", false, null)) }
                    p.yushoJonidan?.let { if (it > 0) add(Triple("序二段優勝 ${it}回", false, null)) }
                    p.yushoJonokuchi?.let { if (it > 0) add(Triple("序ノ口優勝 ${it}回", false, null)) }
                }
                if (yushoChips.isNotEmpty()) {
                    ProfileActionChipRow("優勝・準優勝", yushoChips)
                }
                val prizeChips = buildList<Triple<String, Boolean, (() -> Unit)?>> {
                    p.shukunCount?.let { if (it > 0) add(Triple("殊勲賞 ${it}回", false, null)) }
                    p.kantoCount?.let { if (it > 0) add(Triple("敢闘賞 ${it}回", false, null)) }
                    p.ginoCount?.let { if (it > 0) add(Triple("技能賞 ${it}回", false, null)) }
                    p.kinboshiCount?.let { if (it > 0) add(Triple("金星 ${it}個", true, null)) }
                }
                if (prizeChips.isNotEmpty()) {
                    ProfileActionChipRow("三賞・金星", prizeChips)
                }
            }

            if (breakdowns.isNotEmpty()) {
                item { SectionBanner("階級別戦歴") }
                itemsIndexed(breakdowns, key = { idx, pair -> "bd_${idx}_${pair.first}" }) { _, (k, v) ->
                    InfoKeyValueRow(k, v)
                }
            }

            if (!p.photoLocalPath.isNullOrBlank() && !p.sumodbPhotoLocalPath.isNullOrBlank()) {
                item { SectionBanner("歴史写真アーカイブ") }
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SumoColors.CardBg)
                            .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                            .padding(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        LocalSumoImage(
                            db = db,
                            localPath = p.sumodbPhotoLocalPath,
                            contentDescription = "歴史写真",
                            modifier = Modifier
                                .width(160.dp)
                                .height(200.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onOpenImage(p.sumodbPhotoLocalPath, "${p.shikona}（歴史写真）") },
                            contentScale = ContentScale.Fit,
                            maxDecodePx = 640
                        )
                    }
                }
            }

            if (questionnaire.isNotEmpty()) {
                item { SectionBanner("力士アンケート（協会公式）") }
                itemsIndexed(questionnaire, key = { idx, q -> "q_${q.sortOrder}_$idx" }) { _, q ->
                    InfoKeyValueRow(q.question, q.answer)
                }
            }

            if (related.isNotEmpty()) {
                item { SectionBanner("関連力士（同部屋・同郷・同年生）") }
                itemsIndexed(related, key = { idx, rel -> "rel_${rel.relationType}_${rel.targetNskId}_$idx" }) { _, rel ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SumoColors.CardBg)
                            .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                            .let { m -> if (rel.targetRikishiId != null) m.clickable { onOpenRikishi(rel.targetRikishiId) } else m }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${rel.sectionTitle}：${rel.targetRank ?: ""} ${rel.targetShikona}".trim(),
                            fontSize = 13.sp,
                            color = if (rel.targetRikishiId != null) SumoColors.Link else SumoColors.Heading,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        if (!rel.targetInfo.isNullOrBlank()) {
                            Text(rel.targetInfo, fontSize = 11.sp, color = SumoColors.MutedText)
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
        ScrollToTopFab(listState)
    }
}

/**
 * Maps a BanzukeRow to a normalized 0f (top = 横綱) .. 1f (bottom = 序ノ口/前相撲) vertical coordinate
 * with dedicated visual bands so career rank trajectories are immediately readable.
 */
private fun banzukeRowNormalizedY(r: BanzukeRow): Float {
    val tier = SumoDatabase.banzukeRankTier(r.divisionCode, r.rankValue, r.rankName)
    return when (tier) {
        1 -> 0.04f // 横綱（張出含む）
        2 -> 0.14f // 大関（張出含む）
        3 -> 0.22f // 関脇（張出含む）
        4 -> 0.28f // 小結（張出含む）
        5 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(1, r.rankValue, r.rankName)
            val mFrac = ((norm - 5001).coerceIn(0, 17)) / 17f
            0.34f + mFrac * 0.20f // 前頭 (0.34 .. 0.54)
        }
        6 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(2, r.rankValue, r.rankName)
            val jFrac = ((norm - 6001).coerceIn(0, 14)) / 14f
            0.58f + jFrac * 0.12f // 十両 (0.58 .. 0.70)
        }
        7 -> 0.77f // 幕下
        8 -> 0.84f // 三段目
        9 -> 0.90f // 序二段
        else -> 0.96f // 序ノ口・前相撲・番付外
    }
}

@Composable
private fun ProfileBanzukeTab(
    rows: List<BanzukeRow>,
    loaded: Boolean,
    onOpenBanzuke: (String) -> Unit,
    onOpenBashoBouts: (String) -> Unit
) {
    val listState = rememberLazyListState()
    val chronoRows = remember(rows) { rows.asReversed() }
    val captureTarget = rememberLazyCaptureTarget(
        listState = listState,
        title = "力士_場所戦績",
        itemCount = rows.size,
        alwaysFull = false,
        largeListThreshold = 30,
        maxSelectableCount = 150,
        countUnit = "場所",
        countPresets = LongCaptureController.RANKING_COUNT_PRESETS,
        defaultCount = 30,
        headerItemCount = if (chronoRows.size >= 2) 2 else 1,
        itemsPerRow = 1
    )

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().captureViewport(captureTarget), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            item {
                SectionBanner(
                    if (loaded) "全場所戦績・星取推移（全${rows.size}場所）" else "全場所戦績・星取推移",
                    "タップで取組一覧"
                )
            }
            if (!loaded) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = SumoColors.Indigo)
                    }
                }
            } else if (rows.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("番付・場所戦績の記録がありません", fontSize = 13.sp, color = SumoColors.MutedText)
                    }
                }
            } else {
                // Career Banzuke Trajectory Chart (番付推移グラフ)
                if (chronoRows.size >= 2) {
                    item(key = "banzuke_trajectory_chart") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("番付推移グラフ", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = SumoColors.Heading)
                                Text(
                                    "${formatBashoIdJp(chronoRows.first().bashoId)} 〜 ${formatBashoIdJp(chronoRows.last().bashoId)}",
                                    fontSize = 10.5.sp,
                                    color = SumoColors.MutedText
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().height(124.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.width(28.dp).height(124.dp),
                                    verticalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("横綱", fontSize = 8.5.sp, fontWeight = FontWeight.Bold, color = SumoColors.AwardGold)
                                    Text("三役", fontSize = 8.5.sp, color = SumoColors.Indigo)
                                    Text("幕内", fontSize = 8.5.sp, color = SumoColors.IndigoMid)
                                    Text("十両", fontSize = 8.5.sp, color = SumoColors.MutedText)
                                    Text("幕下", fontSize = 8.5.sp, color = SumoColors.MutedText)
                                }
                                Spacer(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(124.dp)
                                        .drawWithCache {
                                            val padY = 6.dp.toPx()
                                            val plotH = (size.height - padY * 2f).coerceAtLeast(1f)
                                            val stepX = size.width / (chronoRows.size - 1).coerceAtLeast(1)
                                            val path = Path()
                                            var minY = Float.MAX_VALUE
                                            var peakOffset = Offset.Zero
                                            chronoRows.forEachIndexed { idx, row ->
                                                val x = idx * stepX
                                                val y = padY + banzukeRowNormalizedY(row) * plotH
                                                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                                if (y < minY) {
                                                    minY = y
                                                    peakOffset = Offset(x, y)
                                                }
                                            }
                                            val lineStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                                            val thinW = 0.7.dp.toPx()
                                            val midW = 1.2.dp.toPx()
                                            val dotR = 3.5.dp.toPx()
                                            val goldGuide = SumoColors.Gold.copy(alpha = 0.45f)
                                            onDrawBehind {
                                                for (i in BANZUKE_GUIDE_FRACS.indices) {
                                                    val gy = padY + BANZUKE_GUIDE_FRACS[i] * plotH
                                                    drawLine(
                                                        color = if (i == 0) goldGuide else SumoColors.TableBorder,
                                                        start = Offset(0f, gy),
                                                        end = Offset(size.width, gy),
                                                        strokeWidth = if (i == 2) midW else thinW
                                                    )
                                                }
                                                drawPath(path = path, color = SumoColors.Indigo, style = lineStroke)
                                                drawCircle(color = SumoColors.Gold, radius = dotR, center = peakOffset)
                                            }
                                        }
                                )
                            }
                        }
                    }
                }

                itemsIndexed(rows, key = { idx, r -> "${r.bashoId}_${r.divisionCode}_${r.rankOrder}_$idx" }) { _, r ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp)
                            .heightIn(min = 56.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                when {
                                    r.isRetiredAtBasho -> SumoColors.Retired
                                    r.isDivisionDebut -> SumoColors.Debut
                                    else -> SumoColors.CardBg
                                }
                            )
                            .border(
                                if (r.isNewHighestRank) 1.dp else 0.5.dp,
                                if (r.isNewHighestRank) SumoColors.Crimson.copy(alpha = 0.65f) else SumoColors.TableBorder,
                                RoundedCornerShape(10.dp)
                            )
                            .clickable { onOpenBashoBouts(r.bashoId) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .width(74.dp)
                                    .clickable { onOpenBanzuke(r.bashoId) }
                            ) {
                                Text(formatBashoIdJp(r.bashoId), fontSize = 11.5.sp, color = SumoColors.Link, fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    RankDeltaBadge(
                                        movement = r.rankMovement,
                                        isDivisionDebut = r.isDivisionDebut,
                                        isRePromotion = r.isRePromotion
                                    )
                                    Text("番付", fontSize = 9.5.sp, color = SumoColors.MutedText)
                                }
                            }
                            Text(
                                text = r.fullRankName,
                                fontSize = 13.sp,
                                fontWeight = if (r.isNewHighestRank) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = if (r.isNewHighestRank) SumoColors.Crimson else SumoColors.Heading,
                                modifier = Modifier.weight(1f)
                            )
                            if (!r.recordRaw.isNullOrBlank()) {
                                val isKachi = (r.wins ?: 0) > (r.losses ?: 0)
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(if (isKachi) SumoColors.GoldSoft else SumoColors.ChipBg)
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = r.recordRaw,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isKachi) SumoColors.AwardGold else SumoColors.Indigo,
                                        softWrap = false
                                    )
                                }
                            }
                            ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 12.dp)
                        }
                        if (!r.hoshiStr.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(SumoColors.Page)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                HoshiStrip(r.hoshiStr, glyphSize = 9.dp, gap = 2.dp)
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

@Composable
private fun ProfileMeasurementsTab(
    points: List<MeasurementPoint>,
    loaded: Boolean,
    onOpenBanzuke: (String) -> Unit
) {
    val listState = rememberLazyListState()
    val captureTarget = rememberLazyCaptureTarget(
        listState = listState,
        title = "力士_体格推移",
        itemCount = points.size,
        alwaysFull = true
    )
    val validPoints = remember(points) { points.filter { it.heightCm != null || it.weightKg != null } }
    val reversedPoints = remember(validPoints) { validPoints.asReversed() }
    val weights = remember(validPoints) { validPoints.mapNotNull { p -> p.weightKg?.let { p.bashoId to it } } }
    val minW = remember(weights) { weights.minOfOrNull { it.second } ?: 0.0 }
    val maxW = remember(weights) { weights.maxOfOrNull { it.second } ?: 0.0 }
    val latestBmi = remember(validPoints) {
        val last = validPoints.lastOrNull { it.heightCm != null && it.weightKg != null && it.heightCm > 0 }
        if (last != null) {
            val hm = last.heightCm!! / 100.0
            last.weightKg!! / (hm * hm)
        } else null
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().captureViewport(captureTarget), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                SectionBanner(
                    if (loaded) "体格推移（全${validPoints.size}記録）" else "体格推移",
                    latestBmi?.let { String.format(Locale.US, "最新BMI %.1f", it) }
                )
            }
            if (!loaded) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = SumoColors.Indigo)
                    }
                }
            } else if (validPoints.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("体格計測の記録がありません", fontSize = 13.sp, color = SumoColors.MutedText)
                    }
                }
            } else {
                if (weights.size >= 2) {
                    item(key = "weight_chart") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                .padding(12.dp)
                        ) {
                            Text(
                                String.format(Locale.US, "体重推移グラフ（最小 %.1fkg 〜 最大 %.1fkg）", minW, maxW),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.Heading
                            )
                            Spacer(Modifier.height(8.dp))
                            Spacer(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(136.dp)
                                    .drawWithCache {
                                        val padY = 10.dp.toPx()
                                        val plotH = (size.height - padY * 2f).coerceAtLeast(1f)
                                        val span = maxW - minW
                                        val stepX = size.width / (weights.size - 1).coerceAtLeast(1)
                                        val path = Path()
                                        var peakPos = Offset.Zero
                                        var peakVal = Double.NEGATIVE_INFINITY
                                        weights.forEachIndexed { idx, (_, w) ->
                                            val x = idx * stepX
                                            val y = if (span <= 0.01) {
                                                size.height / 2f
                                            } else {
                                                padY + (1f - ((w - minW) / span).toFloat()) * plotH
                                            }
                                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                            if (w > peakVal) {
                                                peakVal = w
                                                peakPos = Offset(x, y)
                                            }
                                        }
                                        val gridW = 0.8.dp.toPx()
                                        val lineStroke = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                                        val dotR = 3.8.dp.toPx()
                                        onDrawBehind {
                                            for (frac in WEIGHT_GUIDE_FRACS) {
                                                val gy = padY + frac * plotH
                                                drawLine(SumoColors.TableBorder, Offset(0f, gy), Offset(size.width, gy), gridW)
                                            }
                                            drawPath(path = path, color = SumoColors.Indigo, style = lineStroke)
                                            drawCircle(color = SumoColors.Gold, radius = dotR, center = peakPos)
                                        }
                                    }
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(formatBashoIdJp(weights.first().first), fontSize = 10.sp, color = SumoColors.MutedText)
                                Text(formatBashoIdJp(weights.last().first), fontSize = 10.sp, color = SumoColors.MutedText)
                            }
                        }
                    }
                }
                itemsIndexed(reversedPoints, key = { idx, pt -> "ms_${pt.bashoId}_$idx" }) { _, pt ->
                    val measureText = buildString {
                        pt.heightCm?.let { append(String.format(Locale.US, "%.1f cm", it)) }
                        if (pt.heightCm != null && pt.weightKg != null) append("  ／  ")
                        pt.weightKg?.let { append(String.format(Locale.US, "%.1f kg", it)) }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SumoColors.CardBg)
                            .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                            .clickable { onOpenBanzuke(pt.bashoId) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(formatBashoIdJp(pt.bashoId), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = SumoColors.Link)
                        Text(measureText, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = SumoColors.Text)
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
        ScrollToTopFab(listState)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileH2HTab(
    db: SumoDatabase,
    rikishiId: Int,
    list: List<H2HOpponentSummary>,
    loaded: Boolean = true,
    onOpenRikishi: (Int) -> Unit,
    onOpenBanzuke: (String) -> Unit,
    onSelect: (H2HOpponentSummary) -> Unit
) {
    val nav = LocalSumoNavigator.current
    var query by rememberSaveable(rikishiId) { mutableStateOf("") }
    var sortMode by rememberSaveable(rikishiId) { mutableIntStateOf(0) } // 0=対戦回数順, 1=最近対戦順, 2=勝ち数順, 3=名前順

    val (winOpps, loseOpps, evenOpps) = remember(list) {
        var w = 0; var l = 0; var e = 0
        for (item in list) {
            when {
                item.wins > item.losses -> w++
                item.wins < item.losses -> l++
                else -> e++
            }
        }
        Triple(w, l, e)
    }

    // Debounced off-main-thread filtering & Japanese Collator sorting (zero typing/sort jank on 300+ opponents)
    var filtered by remember(list) { mutableStateOf(list) }
    LaunchedEffect(list, query, sortMode) {
        if (query.isNotBlank()) delay(100)
        val computed = withContext(Dispatchers.Default) {
            val q = query.trim()
            val qNoSuffix = q.removeSuffix("部屋")
            val base = if (q.isEmpty()) list else list.filter {
                it.opponentShikona.contains(q, ignoreCase = true) ||
                    (it.opponentKana?.contains(q, ignoreCase = true) == true) ||
                    (it.opponentHighestRank?.contains(q, ignoreCase = true) == true) ||
                    (qNoSuffix.isNotEmpty() && it.opponentHeyaName?.contains(qNoSuffix, ignoreCase = true) == true) ||
                    (formatHeyaName(it.opponentHeyaName)?.contains(q, ignoreCase = true) == true)
            }
            when (sortMode) {
                1 -> base.sortedByDescending { it.lastBashoId }
                2 -> base.sortedWith(compareByDescending<H2HOpponentSummary> { it.wins }.thenByDescending { it.totalBouts })
                3 -> {
                    val collator = Collator.getInstance(Locale.JAPAN)
                    base.sortedWith(
                        Comparator<H2HOpponentSummary> { a, b ->
                            val keyA = a.opponentKana?.takeIf { it.isNotBlank() } ?: a.opponentShikona
                            val keyB = b.opponentKana?.takeIf { it.isNotBlank() } ?: b.opponentShikona
                            val c = collator.compare(keyA, keyB)
                            if (c != 0) c else collator.compare(a.opponentShikona, b.opponentShikona)
                        }
                    )
                }
                else -> base
            }
        }
        filtered = computed
    }

    val listState = rememberLazyListState()
    val captureTarget = rememberLazyCaptureTarget(
        listState = listState,
        title = "力士_対戦相手",
        itemCount = filtered.size,
        alwaysFull = false,
        largeListThreshold = 30,
        maxSelectableCount = 150,
        countUnit = "名",
        countPresets = LongCaptureController.DEFAULT_COUNT_PRESETS,
        defaultCount = 50,
        headerItemCount = 1,
        itemsPerRow = 1
    )
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().captureViewport(captureTarget), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            item(key = "h2h_ctrl", contentType = "h2h_ctrl") {
                SectionBanner(
                    if (loaded) "対戦相手別成績（全${list.size}名）" else "対戦相手別成績",
                    if (loaded && list.isNotEmpty()) "勝越${winOpps}・負越${loseOpps}・五分${evenOpps}" else "タップで全取組表示"
                )
                SumoSearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "相手名・部屋で絞り込み",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                )
                SegmentedTabGrid(
                    items = H2H_SORT_TABS,
                    selected = sortMode,
                    columnsPerRow = 4,
                    useGoldActive = true,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    onSelect = { sortMode = it }
                )
            }
            if (!loaded) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = SumoColors.Indigo)
                    }
                }
            } else if (filtered.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(
                            if (list.isEmpty()) "1958年以降の対戦データがありません" else "該当する対戦相手が見つかりません",
                            color = SumoColors.MutedText
                        )
                    }
                }
            }
            items(filtered, key = { it.opponentId }) { item ->
                val oppShort = item.opponentShikona.substringBefore(" ")
                val leadBg = when {
                    item.wins > item.losses -> SumoColors.GoldSoft
                    item.wins < item.losses -> SumoColors.IndigoSoft
                    else -> SumoColors.Page
                }
                val leadCol = when {
                    item.wins > item.losses -> SumoColors.AwardGold
                    item.wins < item.losses -> SumoColors.Indigo
                    else -> SumoColors.MutedText
                }
                val decided = (item.wins + item.losses).coerceAtLeast(1)
                val winRatio = (item.wins.toFloat() / decided).coerceIn(0f, 1f)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .heightIn(min = 76.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(SumoColors.CardBg)
                        .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                        .clickable { onSelect(item) }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LocalSumoImage(
                        db = db,
                        localPath = item.opponentThumbPath,
                        contentDescription = item.opponentShikona,
                        modifier = Modifier
                            .width(44.dp)
                            .height(55.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .border(0.6.dp, SumoColors.TableBorder, RoundedCornerShape(8.dp))
                            .clickable { onOpenRikishi(item.opponentId) },
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopCenter,
                        placeholderText = oppShort
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            item.opponentShikona,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = SumoColors.Heading,
                            modifier = Modifier.clickable { onOpenRikishi(item.opponentId) }
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            item.opponentHighestRank?.ifBlank { null }?.let { hr ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xFFF2F4F7))
                                        .padding(horizontal = 5.dp, vertical = 1.5.dp)
                                ) {
                                    Text("最高位 $hr", fontSize = 10.5.sp, color = SumoColors.MutedText, fontWeight = FontWeight.Medium, softWrap = false)
                                }
                            }
                            formatHeyaName(item.opponentHeyaName, withSuffix = false)?.let { heyaLabel ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xFFF0F5FD))
                                        .clickable { nav.openHeyaByName(item.opponentHeyaName!!) }
                                        .padding(horizontal = 5.dp, vertical = 1.5.dp)
                                ) {
                                    Text(heyaLabel, fontSize = 10.5.sp, color = SumoColors.Link, fontWeight = FontWeight.Medium, softWrap = false)
                                }
                            }
                        }
                        if (item.lastBashoId.isNotBlank()) {
                            Text(
                                text = "最終対戦 ${formatBashoIdJp(item.lastBashoId)}",
                                fontSize = 11.sp,
                                color = SumoColors.Link,
                                modifier = Modifier.clickable { onOpenBanzuke(item.lastBashoId) }
                            )
                        }
                    }
                    Column(
                        modifier = Modifier
                            .widthIn(min = 76.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(leadBg)
                            .border(0.7.dp, SumoColors.TableBorder, RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            "${item.wins}勝${item.losses}敗",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = leadCol,
                            softWrap = false
                        )
                        // Visual win-ratio comparison bar
                        Box(
                            modifier = Modifier
                                .width(56.dp)
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(SumoColors.Indigo.copy(alpha = 0.25f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(winRatio)
                                    .height(4.dp)
                                    .background(SumoColors.Gold)
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("全${item.totalBouts}番", fontSize = 9.5.sp, color = SumoColors.MutedText, fontWeight = FontWeight.Medium)
                            ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 9.dp)
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
        ScrollToTopFab(listState)
    }
}

@Composable
private fun ProfileKimariteTab(
    db: SumoDatabase,
    wins: List<KimariteCountStat>,
    losses: List<KimariteCountStat>,
    loaded: Boolean,
    onSelectKimarite: (String, Boolean) -> Unit
) {
    val listState = rememberLazyListState()
    val captureTarget = rememberLazyCaptureTarget(
        listState = listState,
        title = "力士_決まり手",
        itemCount = wins.size + losses.size,
        alwaysFull = true
    )
    val maxWin = (wins.firstOrNull()?.count ?: 1).coerceAtLeast(1)
    val maxLose = (losses.firstOrNull()?.count ?: 1).coerceAtLeast(1)
    val totalWins = remember(wins) { wins.sumOf { it.count }.coerceAtLeast(1) }
    val totalLosses = remember(losses) { losses.sumOf { it.count }.coerceAtLeast(1) }
    var kimMapReady by remember { mutableStateOf(db.peekAllKimarite().isNotEmpty()) }
    LaunchedEffect(kimMapReady) {
        if (!kimMapReady) {
            withContext(Dispatchers.IO) { db.resolveKimariteIdxSync("寄り切り") }
            kimMapReady = true
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().captureViewport(captureTarget), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!loaded) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = SumoColors.Indigo)
                    }
                }
            } else if (wins.isEmpty() && losses.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("1958年以降の決まり手データがありません", fontSize = 13.sp, color = SumoColors.MutedText)
                    }
                }
            } else {
                item { SectionBanner("勝ち決まり手（全${wins.size}種・タップで全取組）", "1958年〜") }
                items(wins, key = { "w_${it.kimariteName}" }) { k ->
                    KimariteStatBarRow(
                        db = db,
                        kimMapReady = kimMapReady,
                        name = k.kimariteName,
                        count = k.count,
                        totalCount = totalWins,
                        maxCount = maxWin,
                        barColor = SumoColors.Gold
                    ) {
                        onSelectKimarite(k.kimariteName, true)
                    }
                }
                item { SectionBanner("負け決まり手（全${losses.size}種・タップで全取組）", "1958年〜") }
                items(losses, key = { "l_${it.kimariteName}" }) { k ->
                    KimariteStatBarRow(
                        db = db,
                        kimMapReady = kimMapReady,
                        name = k.kimariteName,
                        count = k.count,
                        totalCount = totalLosses,
                        maxCount = maxLose,
                        barColor = SumoColors.IndigoMid
                    ) {
                        onSelectKimarite(k.kimariteName, false)
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
        ScrollToTopFab(listState)
    }
}

@Composable
private fun KimariteStatBarRow(
    db: SumoDatabase,
    kimMapReady: Boolean,
    name: String,
    count: Int,
    totalCount: Int,
    maxCount: Int,
    barColor: Color,
    onClick: () -> Unit
) {
    val nav = LocalSumoNavigator.current
    val hasEncyclopedia = remember(name, kimMapReady) { db.peekKimariteIdxSync(name) != null }
    val pct = (count * 100.0 / totalCount)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(SumoColors.CardBg)
            .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            name,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = if (hasEncyclopedia) SumoColors.Link else SumoColors.Heading,
            modifier = Modifier
                .width(92.dp)
                .let { m -> if (hasEncyclopedia) m.clickable { nav.openKimariteByName(name) } else m }
        )
        Box(modifier = Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(SumoColors.Page)) {
            val frac = (count.toFloat() / maxCount).coerceIn(0.04f, 1f)
            Box(modifier = Modifier.fillMaxWidth(frac).height(10.dp).clip(RoundedCornerShape(5.dp)).background(barColor))
        }
        Column(
            modifier = Modifier.widthIn(min = 52.dp),
            horizontalAlignment = Alignment.End
        ) {
            Text(
                "${count}回",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = SumoColors.Heading,
                textAlign = TextAlign.End,
                softWrap = false
            )
            Text(
                String.format(Locale.US, "%.1f%%", pct),
                fontSize = 9.5.sp,
                color = SumoColors.MutedText,
                textAlign = TextAlign.End,
                softWrap = false
            )
        }
        ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 11.dp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileActionChipRow(label: String, chips: List<Triple<String, Boolean, (() -> Unit)?>>) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(SumoColors.CardBg)
            .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = SumoColors.MutedText,
            modifier = Modifier.width(96.dp).padding(top = 2.dp)
        )
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            chips.forEach { (txt, isGold, onClick) ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (isGold) SumoColors.GoldSoft else SumoColors.IndigoSoft)
                        .border(
                            0.6.dp,
                            if (isGold) SumoColors.Gold.copy(alpha = 0.65f) else SumoColors.TableBorder,
                            RoundedCornerShape(5.dp)
                        )
                        .let { m -> if (onClick != null) m.clickable(onClick = onClick) else m }
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = txt,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isGold) SumoColors.AwardGold else if (onClick != null) SumoColors.Link else SumoColors.Indigo,
                        softWrap = false
                    )
                }
            }
        }
    }
}
