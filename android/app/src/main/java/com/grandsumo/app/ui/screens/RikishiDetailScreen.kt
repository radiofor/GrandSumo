package com.grandsumo.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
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
import com.grandsumo.app.ui.components.CloseIconGlyph
import com.grandsumo.app.ui.components.FullscreenLocalImageDialog
import com.grandsumo.app.ui.components.InfoKeyValueRow
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.RankDeltaBadge
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SegmentedTabGrid
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.extractBirthplaceFilterKey
import com.grandsumo.app.ui.components.formatBashoIdJp
import com.grandsumo.app.ui.components.formatBirthDateJp
import com.grandsumo.app.ui.components.formatHeyaName
import com.grandsumo.app.ui.components.parseJapaneseBashoId
import com.grandsumo.app.ui.theme.HoshiStrip
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.SumoColors
import org.json.JSONObject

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
    var profile by remember(rikishiId) { mutableStateOf<RikishiProfile?>(null) }
    var selectedTab by remember(rikishiId) { mutableIntStateOf(0) }
    var banzukeHist by remember(rikishiId) { mutableStateOf<List<BanzukeRow>>(emptyList()) }
    var measurements by remember(rikishiId) { mutableStateOf<List<MeasurementPoint>>(emptyList()) }
    var h2hList by remember(rikishiId) { mutableStateOf<List<H2HOpponentSummary>>(emptyList()) }
    var winKimarite by remember(rikishiId) { mutableStateOf<List<KimariteCountStat>>(emptyList()) }
    var loseKimarite by remember(rikishiId) { mutableStateOf<List<KimariteCountStat>>(emptyList()) }
    var questionnaire by remember(rikishiId) { mutableStateOf<List<QuestionnaireItem>>(emptyList()) }
    var related by remember(rikishiId) { mutableStateOf<List<RelatedRikishiItem>>(emptyList()) }
    var loadedTabs by remember(rikishiId) { mutableStateOf<Set<Int>>(emptySet()) }
    var fullscreenPhoto by remember(rikishiId) { mutableStateOf<Pair<String, String>?>(null) }

    LaunchedEffect(rikishiId) {
        val p = db.getRikishiProfile(rikishiId)
        profile = p
        if (p?.nskId != null) {
            questionnaire = db.getRikishiQuestionnaire(p.nskId)
            related = db.getRikishiRelated(p.nskId)
        }
    }

    LaunchedEffect(rikishiId, selectedTab) {
        if (selectedTab !in loadedTabs) {
            when (selectedTab) {
                1 -> banzukeHist = db.getRikishiBanzukeHistory(rikishiId)
                2 -> h2hList = db.getRikishiH2HSummary(rikishiId)
                3 -> {
                    winKimarite = db.getRikishiKimariteStats(rikishiId, true)
                    loseKimarite = db.getRikishiKimariteStats(rikishiId, false)
                }
                4 -> measurements = db.getRikishiMeasurements(rikishiId)
            }
            loadedTabs = loadedTabs + selectedTab
        }
    }

    val p = profile
    val nav = LocalSumoNavigator.current
    val tabs = listOf("基本情報", "場所戦績", "対戦相手", "決まり手", "体格推移")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(
            title = p?.shikona ?: "",
            subtitle = listOfNotNull(p?.shikonaKana, p?.shikonaEn).joinToString(" ／ "),
            onBack = onBack
        )

        AnimatedVisibility(
            visible = p != null,
            enter = fadeIn(tween(170)),
            modifier = Modifier.weight(1f)
        ) {
            val loadedProfile = p ?: return@AnimatedVisibility
            Column(modifier = Modifier.fillMaxSize()) {
                // Sleek Deep-Indigo Hero Card
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SumoColors.Indigo)
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp, top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val mainPhoto = loadedProfile.photoLocalPath ?: loadedProfile.sumodbPhotoLocalPath ?: loadedProfile.thumbLocalPath
                    LocalSumoImage(
                        db = db,
                        localPath = mainPhoto,
                        contentDescription = loadedProfile.shikona,
                        modifier = Modifier
                            .width(78.dp)
                            .height(108.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.5.dp, SumoColors.Gold.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                            .let { m -> if (!mainPhoto.isNullOrBlank()) m.clickable { fullscreenPhoto = mainPhoto to loadedProfile.shikona } else m },
                        contentScale = ContentScale.Crop,
                        placeholderText = loadedProfile.shikona
                    )

                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val rankLine = if (!loadedProfile.isRetired && !loadedProfile.currentRank.isNullOrBlank()) {
                            "現役：${loadedProfile.currentRank}"
                        } else {
                            "最高位：${loadedProfile.highestRank ?: loadedProfile.highestRankSumodb ?: "不明"}" + if (loadedProfile.isRetired) "（引退）" else ""
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(SumoColors.Gold)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(rankLine, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = SumoColors.Indigo)
                        }
                        val heroHeya = formatHeyaName(loadedProfile.heyaName)
                        val heroBpKey = extractBirthplaceFilterKey(loadedProfile.shusshin)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (!heroHeya.isNullOrBlank() && !loadedProfile.heyaName.isNullOrBlank()) {
                                Text(
                                    text = heroHeya,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SumoColors.Gold.copy(alpha = 0.95f),
                                    modifier = Modifier.clickable { nav.openHeyaByName(loadedProfile.heyaName) }
                                )
                            }
                            if (!heroHeya.isNullOrBlank() && !loadedProfile.shusshin.isNullOrBlank()) {
                                Text("／", fontSize = 11.sp, color = Color.White.copy(alpha = 0.6f))
                            }
                            if (!loadedProfile.shusshin.isNullOrBlank()) {
                                Text(
                                    text = loadedProfile.shusshin,
                                    fontSize = 12.sp,
                                    color = Color.White.copy(alpha = 0.92f),
                                    modifier = if (heroBpKey != null) {
                                        Modifier.clickable { nav.openSearchFiltered(null, heroBpKey, null, null) }
                                    } else Modifier
                                )
                            }
                        }
                        if (!loadedProfile.university.isNullOrBlank()) {
                            Text(
                                "出身大学：${loadedProfile.university}",
                                fontSize = 12.sp,
                                color = SumoColors.Gold.copy(alpha = 0.95f),
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.clickable { nav.openSearchFiltered(null, null, null, loadedProfile.university) }
                            )
                        }
                        val statsLine = buildList {
                            loadedProfile.careerWins?.let { add("通算${it}勝") }
                            loadedProfile.makuuchiWins?.let { if (it > 0) add("幕内${it}勝") }
                            loadedProfile.yushoMakuuchi?.let { if (it > 0) add("優勝${it}回") }
                            loadedProfile.junYushoMakuuchi?.let { if (it > 0) add("準優勝${it}回") }
                        }.joinToString(" ・ ")
                        if (statsLine.isNotEmpty()) {
                            Text(statsLine, fontSize = 11.sp, color = Color.White.copy(alpha = 0.78f), fontWeight = FontWeight.SemiBold)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (loadedProfile.heyaId != null) {
                                SmallTagButton("部屋詳細", Color.White.copy(alpha = 0.18f)) { onOpenHeya(loadedProfile.heyaId) }
                            } else if (!loadedProfile.heyaName.isNullOrBlank()) {
                                SmallTagButton("同部屋力士", Color.White.copy(alpha = 0.18f)) { nav.openHeyaByName(loadedProfile.heyaName) }
                            }
                            if (!loadedProfile.tegataLocalPath.isNullOrBlank()) {
                                SmallTagButton("横綱手形", SumoColors.Crimson) {
                                    fullscreenPhoto = loadedProfile.tegataLocalPath to "${loadedProfile.shikona} 手形"
                                }
                            }
                        }
                    }
                }

                // 5-Tab Bar (full-width single row, zero horizontal scroll)
                SegmentedTabGrid(
                    items = tabs.mapIndexed { idx, label -> idx to label },
                    selected = selectedTab,
                    columnsPerRow = 5,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    onSelect = { selectedTab = it }
                )

                Crossfade(
                    targetState = selectedTab,
                    animationSpec = tween(150),
                    modifier = Modifier.weight(1f),
                    label = "rikishiTab"
                ) { tabIdx ->
                    when (tabIdx) {
                        0 -> ProfileBasicTab(db, loadedProfile, questionnaire, related, onOpenRikishi, onOpenBanzuke, onOpenHeya) { path, title ->
                            fullscreenPhoto = path to title
                        }
                        1 -> ProfileBanzukeTab(
                            rows = banzukeHist,
                            onOpenBanzuke = onOpenBanzuke,
                            onOpenBashoBouts = { bid -> onOpenRikishiBasho(rikishiId, bid) }
                        )
                        2 -> ProfileH2HTab(
                            db = db,
                            list = h2hList,
                            loaded = 2 in loadedTabs,
                            onOpenRikishi = onOpenRikishi,
                            onOpenBanzuke = onOpenBanzuke
                        ) { opp ->
                            onOpenOpponent(rikishiId, opp.opponentId)
                        }
                        3 -> ProfileKimariteTab(
                            wins = winKimarite,
                            losses = loseKimarite,
                            onSelectKimarite = { name, isWin -> onOpenKimariteBouts(rikishiId, name, isWin) }
                        )
                        4 -> ProfileMeasurementsTab(measurements, onOpenBanzuke = onOpenBanzuke)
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
private fun SmallTagButton(label: String, bg: Color = SumoColors.Button, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(label, fontSize = 10.sp, color = Color.White, fontWeight = FontWeight.Bold)
    }
}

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

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item { SectionBanner("プロフィール（三源統合）") }
        item {
            InfoKeyValueRow("四股名", listOfNotNull(p.shikona, p.shikonaKana?.let { "（$it）" }).joinToString(" "))
            InfoKeyValueRow("英語表記", p.shikonaEn)
            InfoKeyValueRow("本名", p.realName ?: p.realNameSumodb)
            if (!p.realNameSumodb.isNullOrBlank() && p.realNameSumodb != p.realName) {
                InfoKeyValueRow("本名変遷", p.realNameSumodb)
            }
            InfoKeyValueRow("生年月日", formatBirthDateJp(p.birthDateRaw, p.birthDate))
            InfoKeyValueRow("没年月日", deathDate)
            val bpKey = extractBirthplaceFilterKey(p.shusshin)
            InfoKeyValueRow(
                "出身地",
                listOfNotNull(p.shusshin, p.shusshinEn?.let { "($it)" }).joinToString(" "),
                onClick = bpKey?.let { key -> { nav.openSearchFiltered(null, key, null, null) } }
            )
            InfoKeyValueRow(
                "出身大学",
                p.university,
                onClick = p.university?.ifBlank { null }?.let { uni -> { nav.openSearchFiltered(null, null, null, uni) } }
            )
            InfoKeyValueRow(
                "所属部屋",
                listOfNotNull(formatHeyaName(p.heyaName), p.heyaEn?.let { "($it)" }).joinToString(" "),
                onClick = when {
                    p.heyaId != null -> { { onOpenHeya(p.heyaId) } }
                    !p.heyaName.isNullOrBlank() -> { { nav.openHeyaByName(p.heyaName) } }
                    else -> null
                }
            )
            InfoKeyValueRow("身長・体重", buildString {
                p.heightCm?.let { append("${it}cm ") }
                p.weightKg?.let { append("${it}kg") }
            }.trim().ifBlank { null })
            InfoKeyValueRow("得意技", p.tokuiwaza)
            InfoKeyValueRow("改名歴", p.shikonaHistory ?: p.shikonaHistorySumodb)
            InfoKeyValueRow("年寄名跡", p.toshiyoriHistory)
        }

        item { SectionBanner("昇進・番付履歴", "場所タップで番付へ") }
        item {
            InfoKeyValueRow("最高位", p.highestRankSumodb ?: p.highestRank)
            val debutBid = p.debutBasho?.ifBlank { null } ?: parseJapaneseBashoId(p.debutRaw)
            InfoKeyValueRow("初土俵", p.debutRaw ?: p.debutBasho?.let(::formatBashoIdJp), onClick = debutBid?.let { bid -> { onOpenBanzuke(bid) } })
            InfoKeyValueRow("新十両", p.shinJuryoRaw, onClick = parseJapaneseBashoId(p.shinJuryoRaw)?.let { bid -> { onOpenBanzuke(bid) } })
            InfoKeyValueRow("新入幕", p.shinNyumakuRaw, onClick = parseJapaneseBashoId(p.shinNyumakuRaw)?.let { bid -> { onOpenBanzuke(bid) } })
            InfoKeyValueRow("新三役", p.shinSanyakuRaw, onClick = parseJapaneseBashoId(p.shinSanyakuRaw)?.let { bid -> { onOpenBanzuke(bid) } })
            InfoKeyValueRow("大関昇進", p.ozekiPromoRaw, onClick = parseJapaneseBashoId(p.ozekiPromoRaw)?.let { bid -> { onOpenBanzuke(bid) } })
            InfoKeyValueRow("横綱昇進", p.yokozunaPromoRaw, onClick = parseJapaneseBashoId(p.yokozunaPromoRaw)?.let { bid -> { onOpenBanzuke(bid) } })
            val intaiBid = p.intaiBasho?.ifBlank { null } ?: parseJapaneseBashoId(p.intaiRaw)
            InfoKeyValueRow("引退・最終", p.intaiRaw ?: p.intaiBasho?.let(::formatBashoIdJp), onClick = intaiBid?.let { bid -> { onOpenBanzuke(bid) } })
        }

        item { SectionBanner("生涯成績・各賞") }
        item {
            InfoKeyValueRow("生涯戦歴", p.careerRecordRaw)
            InfoKeyValueRow("幕内戦歴", p.makuuchiRecordRaw)
            val yushoChips = buildList<Pair<String, Boolean>> {
                p.yushoMakuuchi?.let { if (it > 0) add("幕内優勝 ${it}回" to true) }
                p.junYushoMakuuchi?.let { if (it > 0) add("幕内準優勝 ${it}回" to false) }
                p.yushoJuryo?.let { if (it > 0) add("十両優勝 ${it}回" to false) }
                p.yushoMakushita?.let { if (it > 0) add("幕下優勝 ${it}回" to false) }
                p.yushoSandanme?.let { if (it > 0) add("三段目優勝 ${it}回" to false) }
                p.yushoJonidan?.let { if (it > 0) add("序二段優勝 ${it}回" to false) }
                p.yushoJonokuchi?.let { if (it > 0) add("序ノ口優勝 ${it}回" to false) }
            }
            if (yushoChips.isNotEmpty()) {
                ProfileChipKeyValueRow("優勝・準優勝", yushoChips)
            }
            val prizeChips = buildList<Pair<String, Boolean>> {
                p.shukunCount?.let { if (it > 0) add("殊勲賞 ${it}回" to false) }
                p.kantoCount?.let { if (it > 0) add("敢闘賞 ${it}回" to false) }
                p.ginoCount?.let { if (it > 0) add("技能賞 ${it}回" to false) }
                p.kinboshiCount?.let { if (it > 0) add("金星 ${it}個" to true) }
            }
            if (prizeChips.isNotEmpty()) {
                ProfileChipKeyValueRow("三賞・金星", prizeChips)
            }
        }

        if (breakdowns.isNotEmpty()) {
            item { SectionBanner("段位別戦歴（SumoDB詳細）") }
            items(breakdowns) { (k, v) -> InfoKeyValueRow(k, v) }
        }

        // Optional dual portrait showcase if wrestler has BOTH official & SumoDB photos
        if (!p.photoLocalPath.isNullOrBlank() && !p.sumodbPhotoLocalPath.isNullOrBlank()) {
            item { SectionBanner("歴史写真アーカイブ（SumoDB）") }
            item {
                Box(Modifier.fillMaxWidth().background(SumoColors.CardBg).padding(12.dp), contentAlignment = Alignment.Center) {
                    LocalSumoImage(
                        db = db,
                        localPath = p.sumodbPhotoLocalPath,
                        contentDescription = "SumoDB写真",
                        modifier = Modifier
                            .width(160.dp)
                            .height(200.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onOpenImage(p.sumodbPhotoLocalPath, "${p.shikona}（歴史写真）") },
                        contentScale = ContentScale.Fit
                    )
                }
            }
        }

        if (questionnaire.isNotEmpty()) {
            item { SectionBanner("力士アンケート（協会公式）") }
            items(questionnaire) { q -> InfoKeyValueRow(q.question, q.answer) }
        }

        if (related.isNotEmpty()) {
            item { SectionBanner("関連力士（同部屋・同郷・同年生）") }
            items(related) { rel ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SumoColors.CardBg)
                        .border(0.5.dp, SumoColors.TableBorder)
                        .let { m -> if (rel.targetRikishiId != null) m.clickable { onOpenRikishi(rel.targetRikishiId) } else m }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("${rel.sectionTitle}：${rel.targetRank ?: ""} ${rel.targetShikona}", fontSize = 13.sp, color = SumoColors.Link, fontWeight = FontWeight.Medium)
                    Text(rel.targetInfo ?: "", fontSize = 11.sp, color = SumoColors.MutedText)
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun ProfileBanzukeTab(
    rows: List<BanzukeRow>,
    onOpenBanzuke: (String) -> Unit,
    onOpenBashoBouts: (String) -> Unit
) {
    val listState = rememberLazyListState()
    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        item { SectionBanner("全場所戦績・星取推移（全${rows.size}場所）", "タップで取組一覧") }
        items(rows, key = { it.bashoId }) { r ->
            Row(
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
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .width(74.dp)
                        .clickable { onOpenBanzuke(r.bashoId) }
                ) {
                    Text(formatBashoIdJp(r.bashoId), fontSize = 11.sp, color = SumoColors.Link, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RankDeltaBadge(r.rankMovement, r.rankDelta)
                        Text("番付", fontSize = 9.sp, color = SumoColors.MutedText)
                    }
                }
                Column(modifier = Modifier.width(86.dp)) {
                    Text(
                        text = r.fullRankName,
                        fontSize = 12.sp,
                        fontWeight = if (r.isNewHighestRank) FontWeight.Bold else FontWeight.Medium,
                        color = if (r.isNewHighestRank) SumoColors.Crimson else SumoColors.Heading
                    )
                    Text(
                        r.recordRaw ?: "",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SumoColors.Link
                    )
                }
                Box(modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    HoshiStrip(r.hoshiStr, glyphSize = 8.dp, gap = 1.dp)
                }
                Spacer(Modifier.width(4.dp))
                ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 12.dp)
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
    ScrollToTopFab(listState)
    }
}

@Composable
private fun ProfileMeasurementsTab(points: List<MeasurementPoint>, onOpenBanzuke: (String) -> Unit) {
    val weights = remember(points) { points.mapNotNull { p -> p.weightKg?.let { p.bashoId to it } } }
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item { SectionBanner("体格推移（全${points.size}記録）") }
        if (weights.size >= 2) {
            item {
                val minW = weights.minOf { it.second }
                val maxW = weights.maxOf { it.second }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SumoColors.CardBg)
                        .border(0.5.dp, SumoColors.TableBorder)
                        .padding(12.dp)
                ) {
                    Text(
                        String.format("体重推移グラフ（最小 %.1fkg 〜 最大 %.1fkg）", minW, maxW),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = SumoColors.Heading
                    )
                    Spacer(Modifier.height(8.dp))
                    Canvas(modifier = Modifier.fillMaxWidth().height(140.dp)) {
                        val span = (maxW - minW).coerceAtLeast(1.0)
                        val stepX = size.width / (weights.size - 1).coerceAtLeast(1)
                        val path = Path()
                        weights.forEachIndexed { idx, (_, w) ->
                            val x = idx * stepX
                            val y = size.height - ((w - minW) / span).toFloat() * (size.height - 16f) - 8f
                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawLine(SumoColors.TableBorder, Offset(0f, size.height - 8f), Offset(size.width, size.height - 8f), 1.dp.toPx())
                        drawPath(path, SumoColors.Crimson, style = Stroke(width = 2.5.dp.toPx()))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(formatBashoIdJp(weights.first().first), fontSize = 10.sp, color = SumoColors.MutedText)
                        Text(formatBashoIdJp(weights.last().first), fontSize = 10.sp, color = SumoColors.MutedText)
                    }
                }
            }
        }
        items(points.reversed()) { pt ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SumoColors.CardBg)
                    .border(0.5.dp, SumoColors.TableBorder)
                    .clickable { onOpenBanzuke(pt.bashoId) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(formatBashoIdJp(pt.bashoId), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = SumoColors.Link)
                Text(
                    buildString {
                        pt.heightCm?.let { append(String.format("%.1f cm  ", it)) }
                        pt.weightKg?.let { append(String.format("%.1f kg", it)) }
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = SumoColors.Text
                )
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileH2HTab(
    db: SumoDatabase,
    list: List<H2HOpponentSummary>,
    loaded: Boolean = true,
    onOpenRikishi: (Int) -> Unit,
    onOpenBanzuke: (String) -> Unit,
    onSelect: (H2HOpponentSummary) -> Unit
) {
    val nav = LocalSumoNavigator.current
    var query by remember { mutableStateOf("") }
    var sortMode by remember { mutableIntStateOf(0) } // 0=対戦数順, 1=最新順, 2=勝ち数順

    val filtered = remember(list, query, sortMode) {
        val q = query.trim()
        val base = if (q.isEmpty()) list else list.filter {
            it.opponentShikona.contains(q, ignoreCase = true) ||
                (it.opponentHighestRank?.contains(q, ignoreCase = true) == true) ||
                (it.opponentHeyaName?.contains(q, ignoreCase = true) == true)
        }
        when (sortMode) {
            1 -> base.sortedByDescending { it.lastBashoId }
            2 -> base.sortedWith(compareByDescending<H2HOpponentSummary> { it.wins }.thenByDescending { it.totalBouts })
            else -> base
        }
    }

    val listState = rememberLazyListState()
    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        item {
            SectionBanner("対戦相手別成績（全${list.size}名）", "タップで全取組表示")
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("相手四股名・部屋で絞り込み（例: 豊昇龍 / 伊勢ヶ濱）", fontSize = 12.sp) },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { query = "" }
                                .padding(8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CloseIconGlyph(color = SumoColors.MutedText, size = 12.dp)
                        }
                    }
                } else null,
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            )
            SegmentedTabGrid(
                items = listOf(0 to "対戦数順", 1 to "最新対戦順", 2 to "勝ち数順"),
                selected = sortMode,
                columnsPerRow = 3,
                useGoldActive = true,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                onSelect = { sortMode = it }
            )
        }
        if (loaded && filtered.isEmpty()) {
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
                item.wins > item.losses -> Color(0xFFFFF8E8)
                item.wins < item.losses -> SumoColors.IndigoSoft
                else -> SumoColors.Page
            }
            val leadCol = when {
                item.wins > item.losses -> SumoColors.Heading
                item.wins < item.losses -> SumoColors.Indigo
                else -> SumoColors.MutedText
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .heightIn(min = 74.dp)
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
                        .width(42.dp)
                        .height(54.dp)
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
                        item.opponentHeyaName?.ifBlank { null }?.let { h ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xFFF0F5FD))
                                    .clickable { nav.openHeyaByName(h) }
                                    .padding(horizontal = 5.dp, vertical = 1.5.dp)
                            ) {
                                Text(formatHeyaName(h) ?: h, fontSize = 10.5.sp, color = SumoColors.Link, fontWeight = FontWeight.Medium, softWrap = false)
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
                        .clip(RoundedCornerShape(8.dp))
                        .background(leadBg)
                        .border(0.7.dp, SumoColors.TableBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    Text(
                        "${item.wins}勝${item.losses}敗",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = leadCol
                    )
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
    wins: List<KimariteCountStat>,
    losses: List<KimariteCountStat>,
    onSelectKimarite: (String, Boolean) -> Unit
) {
    val maxWin = (wins.firstOrNull()?.count ?: 1).coerceAtLeast(1)
    val maxLose = (losses.firstOrNull()?.count ?: 1).coerceAtLeast(1)
    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item { SectionBanner("勝ち決まり手（全${wins.size}種・タップで全取組）", "1958年〜") }
        items(wins) { k ->
            KimariteStatBarRow(k.kimariteName, k.count, maxWin, SumoColors.Crimson) {
                onSelectKimarite(k.kimariteName, true)
            }
        }
        item { SectionBanner("負け決まり手（全${losses.size}種・タップで全取組）", "1958年〜") }
        items(losses) { k ->
            KimariteStatBarRow(k.kimariteName, k.count, maxLose, SumoColors.Indigo) {
                onSelectKimarite(k.kimariteName, false)
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun KimariteStatBarRow(
    name: String,
    count: Int,
    maxCount: Int,
    barColor: Color,
    onClick: () -> Unit
) {
    val nav = LocalSumoNavigator.current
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
            color = SumoColors.Link,
            modifier = Modifier
                .width(96.dp)
                .clickable { nav.openKimariteByName(name) }
        )
        Box(modifier = Modifier.weight(1f).height(12.dp).background(SumoColors.Page, RoundedCornerShape(4.dp))) {
            val frac = (count.toFloat() / maxCount).coerceIn(0.04f, 1f)
            Box(modifier = Modifier.fillMaxWidth(frac).height(12.dp).background(barColor, RoundedCornerShape(4.dp)))
        }
        Text("${count}回", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = SumoColors.Text, modifier = Modifier.width(46.dp))
        ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 11.dp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileChipKeyValueRow(label: String, chips: List<Pair<String, Boolean>>) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SumoColors.CardBg)
            .border(0.5.dp, SumoColors.TableBorder)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = SumoColors.MutedText,
            modifier = Modifier.width(96.dp).padding(top = 2.dp)
        )
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            chips.forEach { (txt, isGold) ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (isGold) SumoColors.GoldSoft else SumoColors.IndigoSoft)
                        .border(
                            0.6.dp,
                            if (isGold) SumoColors.Gold.copy(alpha = 0.65f) else SumoColors.TableBorder,
                            RoundedCornerShape(5.dp)
                        )
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = txt,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isGold) SumoColors.AwardGold else SumoColors.Indigo,
                        softWrap = false
                    )
                }
            }
        }
    }
}
