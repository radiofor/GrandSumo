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
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.layout.Layout
import kotlin.math.roundToInt
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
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
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.cleanRecordRaw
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
import java.time.LocalDate
import java.time.Period
import java.time.ZoneId
import java.util.Locale

private val TOKUIWAZA_SPLIT_REGEX = Regex("[・、,/／\\s　]+")
private val WHITESPACE_SPLIT_REGEX = Regex("[\\s　]+")
private val DEATH_AGE_REGEX = Regex("[（(]\\s*(\\d+)\\s*歳\\s*[）)]")
private val JP_ERA_YMD_REGEX = Regex("(令和|平成|昭和|大正|明治)(元|\\d+)年(?:(\\d{1,2})月(?:(\\d{1,2})日)?)?")
private val ISO_DATE_REGEX = Regex("(\\d{4})-(\\d{1,2})-(\\d{1,2})")
private val H2H_SORT_TABS = listOf(0 to "対戦回数順", 1 to "最近対戦順", 2 to "勝ち数順", 3 to "名前順")
private val BANZUKE_GUIDE_FRACS = floatArrayOf(0.04f, 0.19f, 0.34f, 0.49f, 0.64f, 0.79f, 0.94f)
private val BANZUKE_GUIDE_LABELS = listOf("横綱", "三役", "幕内", "十両", "幕下", "三段目", "序ノ口")
private val WEIGHT_GUIDE_FRACS = floatArrayOf(0f, 0.5f, 1f)

private data class ShikonaStageStats(
    val stageNumber: Int,
    val shikona: String,
    val startBashoId: String,
    val endBashoId: String,
    val bashoCount: Int,
    val wins: Int,
    val losses: Int,
    val absences: Int,
    val hasStats: Boolean,
    val highestRankLabel: String,
    val yushoCount: Int
) {
    val recordSummary: String
        get() = if (!hasStats) "—" else buildString {
            append("${wins}勝${losses}敗")
            if (absences > 0) append("${absences}休")
        }
    val periodLabel: String
        get() {
            val countSuffix = if (bashoCount > 0) "（${bashoCount}場所）" else "（番付外）"
            return if (startBashoId == endBashoId) {
                "${formatBashoIdJp(startBashoId)}$countSuffix"
            } else {
                "${formatBashoIdJp(startBashoId)}〜${formatBashoIdJp(endBashoId)}$countSuffix"
            }
        }
}

private fun normalizeStageGlyphVariants(name: String): String =
    SumoDatabase.normalizeShikonaGlyphs(name)

private fun extractBaseShikonaForStage(raw: String): String =
    SumoDatabase.extractBaseShikona(cleanShikonaDisplay(raw))

private fun countDistinctBaseShikonaStages(history: String?): List<String> {
    if (history.isNullOrBlank()) return emptyList()
    val out = ArrayList<String>(4)
    var lastKey = ""
    for (part in history.split("→")) {
        val base = extractBaseShikonaForStage(part)
        if (base.isEmpty()) continue
        val key = normalizeStageGlyphVariants(base)
        if (key != lastKey) {
            out.add(key)
            lastKey = key
        }
    }
    return out
}

/**
 * Selects the most complete 改名歴 display string:
 *  - Prefers JSA official `shikonaHistory` when equally complete (concise format),
 *  - Upgrades to `shikonaHistorySumodb` when SumoDB captures strictly more base-shikona stages
 *    and ends on the same base shikona as either `official` or the wrestler's actual final banzuke stage,
 *    OR when `official` has no `"→"` while `sumodb` captures given-name renames (e.g. 豊昇龍 知勝 → 豊昇龍 智勝),
 *  - Synthesizes from `shikonaStages` if both DB strings are blank and >= 2 stages exist,
 *  - Safety-appends any newer banzuke stages not yet mirrored in DB history.
 */
private fun chooseBestShikonaHistoryDisplay(
    official: String?,
    sumodb: String?,
    stages: List<ShikonaStageStats>
): String? {
    val offTrim = official?.replace("\uFEFF", "")?.trim()?.ifBlank { null }
    val sdbTrim = sumodb?.replace("\uFEFF", "")?.trim()?.ifBlank { null }
    val latestBanzukeKey = stages.lastOrNull()?.shikona?.let(::normalizeStageGlyphVariants)
    var chosen = when {
        offTrim != null && sdbTrim != null -> {
            val offStages = countDistinctBaseShikonaStages(offTrim)
            val sdbStages = countDistinctBaseShikonaStages(sdbTrim)
            val sdbMatchesTail = sdbStages.isNotEmpty() && (
                (offStages.isNotEmpty() && sdbStages.last() == offStages.last()) ||
                    (latestBanzukeKey != null && sdbStages.last() == latestBanzukeKey)
                )
            val givenNameRenameOnly = !offTrim.contains("→") && sdbTrim.contains("→") &&
                offStages.isNotEmpty() && sdbStages.isNotEmpty() && sdbStages.last() == offStages.last()
            if ((sdbStages.size > offStages.size && sdbMatchesTail) || givenNameRenameOnly) {
                sdbTrim
            } else {
                offTrim
            }
        }
        offTrim != null -> offTrim
        sdbTrim != null -> sdbTrim
        stages.size >= 2 -> stages.joinToString(" → ") { it.shikona }
        else -> null
    }
    if (chosen != null && stages.size >= 2) {
        val chosenStages = countDistinctBaseShikonaStages(chosen)
        val chosenTail = chosenStages.lastOrNull()
        if (chosenTail != null) {
            val matchIdx = stages.indexOfLast { normalizeStageGlyphVariants(it.shikona) == chosenTail }
            if (matchIdx in 0 until stages.lastIndex) {
                val sb = StringBuilder(chosen)
                for (idx in (matchIdx + 1)..stages.lastIndex) {
                    sb.append(" → ").append(stages[idx].shikona)
                }
                chosen = sb.toString()
            }
        }
    }
    return chosen
}

private fun formatProfileHighestRankDisplay(p: RikishiProfile): String? {
    val sdb = p.highestRankSumodb?.trim()?.ifBlank { null }
    val off = p.highestRank?.trim()?.ifBlank { null }
    if (off != null && off.startsWith("第") && off.contains("横綱") && (sdb == null || sdb.contains("横綱"))) {
        return off
    }
    return sdb ?: off
}

private fun cleanPromoRawOrBasho(raw: String?, bashoId: String?): String? {
    val cleanRaw = raw?.trim()?.takeIf { it.isNotEmpty() && !it.contains("不明") }
    return cleanRaw ?: bashoId?.trim()?.ifBlank { null }?.let(::formatBashoIdJp)
}

private fun buildShikonaStages(rowsDesc: List<BanzukeRow>): List<ShikonaStageStats> {
    if (rowsDesc.isEmpty()) return emptyList()
    val chrono = rowsDesc.asReversed()
    data class Acc(
        var displayShikona: String,
        val normKey: String,
        val startBashoId: String,
        var endBashoId: String,
        var bashoCount: Int = 0,
        var wins: Int = 0,
        var losses: Int = 0,
        var absences: Int = 0,
        var hasStats: Boolean = false,
        var bestNorm: Int = Int.MAX_VALUE,
        var bestTier: Int = Int.MAX_VALUE,
        var bestRankLabel: String = "",
        var yushoCount: Int = 0
    )
    val stages = ArrayList<Acc>(4)
    for (row in chrono) {
        val base = extractBaseShikonaForStage(row.shikona)
        if (base.isEmpty()) continue
        val key = normalizeStageGlyphVariants(base)
        val cur = if (stages.isNotEmpty() && stages.last().normKey == key) {
            stages.last().also { it.endBashoId = row.bashoId }
        } else {
            Acc(displayShikona = base, normKey = key, startBashoId = row.bashoId, endBashoId = row.bashoId).also {
                stages.add(it)
            }
        }
        val isBanzukegai = row.divisionCode == 8 || row.rankName == "番付外" || row.rankValue >= 1200
        val isRankedOfficial = row.divisionCode in 1..6 && !isBanzukegai && !row.rankName.contains("前相")
        if (!isBanzukegai) {
            cur.bashoCount++
        }
        if (isRankedOfficial && (row.wins != null || row.losses != null || row.absences != null)) {
            cur.hasStats = true
            cur.wins += row.wins ?: 0
            cur.losses += row.losses ?: 0
            cur.absences += row.absences ?: 0
        }
        if (row.awardMarks?.contains("優") == true) cur.yushoCount++
        val tier = SumoDatabase.banzukeRankTier(row.divisionCode, row.rankValue, row.rankName)
        val norm = SumoDatabase.banzukeNormCareerRankValue(row.divisionCode, row.rankValue, row.rankName)
        val label = row.rankName.ifBlank { row.fullRankName.removePrefix("東").removePrefix("西") }
        if (tier < cur.bestTier || (tier == cur.bestTier && norm < cur.bestNorm)) {
            cur.bestTier = tier
            cur.bestNorm = norm
            cur.bestRankLabel = label
        }
    }
    return stages.mapIndexed { idx, a ->
        ShikonaStageStats(
            stageNumber = idx + 1,
            shikona = a.displayShikona,
            startBashoId = a.startBashoId,
            endBashoId = a.endBashoId,
            bashoCount = a.bashoCount,
            wins = a.wins,
            losses = a.losses,
            absences = a.absences,
            hasStats = a.hasStats,
            highestRankLabel = a.bestRankLabel,
            yushoCount = a.yushoCount
        )
    }
}

/**
 * Computes the top-right age badge for a Rikishi profile.
 * Returns Pair(label, isDeceased): e.g. ("66歳", false) for living, ("72歳没", true) or ("故人", true) for deceased.
 */
private fun computeRikishiAgeBadge(
    birthDate: String?,
    sumodbExtraFieldsJson: String?,
    isRetired: Boolean = false,
    nskId: Int? = null
): Pair<String, Boolean>? {
    val deathRaw = sumodbExtraFieldsJson?.let { raw ->
        try { JSONObject(raw).optString("没年月日", "").trim().ifBlank { null } } catch (_: Exception) { null }
    }
    val dob = birthDate?.trim()?.takeIf { it.length == 10 && it != "1899-01-01" }?.let {
        try { LocalDate.parse(it) } catch (_: Exception) { null }
    }
    if (deathRaw != null) {
        DEATH_AGE_REGEX.find(deathRaw)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { age ->
            if (age in 10..120) return "${age}歳没" to true
        }
        if (dob != null) {
            ISO_DATE_REGEX.find(deathRaw)?.let { m ->
                val y = m.groupValues[1].toIntOrNull()
                val mo = m.groupValues[2].toIntOrNull()
                val dy = m.groupValues[3].toIntOrNull()
                if (y != null && mo != null && dy != null) {
                    val dod = try { LocalDate.of(y, mo, dy) } catch (_: Exception) { null }
                    if (dod != null) {
                        val age = Period.between(dob, dod).years
                        if (age in 10..120) return "${age}歳没" to true
                    }
                }
            }
            JP_ERA_YMD_REGEX.find(deathRaw)?.let { m ->
                val era = m.groupValues[1]
                val num = if (m.groupValues[2] == "元") 1 else m.groupValues[2].toIntOrNull()
                val baseYear = when (era) {
                    "令和" -> 2018
                    "平成" -> 1988
                    "昭和" -> 1925
                    "大正" -> 1911
                    "明治" -> 1867
                    else -> null
                }
                if (num != null && baseYear != null) {
                    val deathYear = baseYear + num
                    val deathMo = m.groupValues.getOrNull(3)?.toIntOrNull()
                    val deathDay = m.groupValues.getOrNull(4)?.toIntOrNull()
                    val age = when {
                        deathMo != null && deathDay != null -> {
                            val dod = try { LocalDate.of(deathYear, deathMo, deathDay) } catch (_: Exception) { null }
                            dod?.let { Period.between(dob, it).years }
                        }
                        deathMo != null -> (deathYear - dob.year) - if (deathMo < dob.monthValue) 1 else 0
                        else -> deathYear - dob.year
                    }
                    if (age != null && age in 10..120) return "${age}歳没" to true
                }
            }
        }
        return "故人" to true
    }
    if (dob != null) {
        val todayJst = LocalDate.now(ZoneId.of("Asia/Tokyo"))
        val age = Period.between(dob, todayJst).years
        // Suppress unverified living-age badges for pre-war SumoDB-only retired wrestlers missing death records
        if (isRetired && nskId == null && age >= 85) return null
        if (age in 14..100) return "${age}歳" to false
    }
    return null
}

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
        coroutineScope {
            val bDef = async { db.peekRikishiBanzukeHistory(rikishiId) ?: db.getRikishiBanzukeHistory(rikishiId) }
            val qDef = if (p?.nskId != null) async { db.getRikishiQuestionnaire(p.nskId) } else null
            val rDef = if (p?.nskId != null) async { db.getRikishiRelated(p.nskId) } else null
            banzukeHist = bDef.await()
            loadedTabRevs = loadedTabRevs + (1 to dataRevision)
            if (qDef != null) questionnaire = qDef.await()
            if (rDef != null) related = rDef.await()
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
    val shikonaStages = remember(banzukeHist) { buildShikonaStages(banzukeHist) }
    val ageBadge = remember(p?.birthDate, p?.sumodbExtraFieldsJson, p?.isRetired, p?.nskId) {
        p?.let { computeRikishiAgeBadge(it.birthDate, it.sumodbExtraFieldsJson, it.isRetired, it.nskId) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(
            title = p?.shikona?.let(::cleanShikonaDisplay) ?: if (profileLoaded) "力士詳細" else "",
            subtitle = p?.shikonaKana?.let(::cleanShikonaDisplay)?.ifBlank { null },
            onBack = onBack,
            actions = {
                ageBadge?.let { (label, isDeceased) ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (isDeceased) Color.White.copy(alpha = 0.11f)
                                else SumoColors.Gold.copy(alpha = 0.18f)
                            )
                            .border(
                                0.8.dp,
                                if (isDeceased) Color.White.copy(alpha = 0.28f)
                                else SumoColors.Gold.copy(alpha = 0.65f),
                                RoundedCornerShape(8.dp)
                            )
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = SumoTightTextStyle,
                            fontSize = 11.5.sp,
                            lineHeight = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isDeceased) Color.White.copy(alpha = 0.88f) else SumoColors.Gold,
                            softWrap = false,
                            maxLines = 1
                        )
                    }
                }
            }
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
            val isProfileActive = !loadedProfile.isRetired && !loadedProfile.currentRank.isNullOrBlank()
            val rankLine = if (isProfileActive) {
                "現役：${loadedProfile.currentRank}"
            } else {
                "最高位：${formatProfileHighestRankDisplay(loadedProfile) ?: "不明"}（引退）"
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
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            rankLine,
                            style = SumoTightTextStyle,
                            fontSize = 11.5.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = SumoColors.Indigo
                        )
                    }
                    if (!loadedProfile.tegataLocalPath.isNullOrBlank()) {
                        val isYoko = (loadedProfile.highestRank ?: loadedProfile.highestRankSumodb ?: "").contains("横綱")
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(SumoColors.Gold.copy(alpha = 0.16f))
                                .border(0.9.dp, SumoColors.Gold.copy(alpha = 0.65f), RoundedCornerShape(6.dp))
                                .clickable {
                                    fullscreenPhoto = loadedProfile.tegataLocalPath to "${cleanShikonaDisplay(loadedProfile.shikona)} 手形"
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (isYoko) "横綱手形" else "手形",
                                style = SumoTightTextStyle,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.Gold,
                                maxLines = 1,
                                softWrap = false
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
                                .padding(horizontal = 8.dp, vertical = 4.5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                heroHeya,
                                style = SumoTightTextStyle,
                                fontSize = 11.5.sp,
                                lineHeight = 13.5.sp,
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
                                .padding(horizontal = 8.dp, vertical = 4.5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                heroShusshin,
                                style = SumoTightTextStyle,
                                fontSize = 11.5.sp,
                                lineHeight = 13.5.sp,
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
                                .padding(horizontal = 8.dp, vertical = 4.5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                loadedProfile.university,
                                style = SumoTightTextStyle,
                                fontSize = 11.5.sp,
                                lineHeight = 13.5.sp,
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
                            0 -> ProfileBasicTab(db, loadedProfile, shikonaStages, questionnaire, related, onOpenRikishi, onOpenBanzuke, onOpenHeya) { path, title ->
                                fullscreenPhoto = path to title
                            }
                            1 -> ProfileBanzukeTab(
                                rows = banzukeHist,
                                shikonaStages = shikonaStages,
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
                                .let { m -> if (!mainPhoto.isNullOrBlank()) m.clickable { fullscreenPhoto = mainPhoto to cleanShikonaDisplay(loadedProfile.shikona) } else m },
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                            placeholderText = cleanShikonaDisplay(loadedProfile.shikona),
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
                                .widthIn(max = 880.dp)
                                .fillMaxSize()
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
                                .widthIn(max = 820.dp)
                                .fillMaxWidth()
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
                                    contentDescription = cleanShikonaDisplay(loadedProfile.shikona),
                                    modifier = Modifier
                                        .width(if (layout.isTabletOrWide) 92.dp else 80.dp)
                                        .height(if (layout.isTabletOrWide) 115.dp else 100.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(1.5.dp, SumoColors.Gold.copy(alpha = 0.72f), RoundedCornerShape(10.dp))
                                        .let { m -> if (!mainPhoto.isNullOrBlank()) m.clickable { fullscreenPhoto = mainPhoto to cleanShikonaDisplay(loadedProfile.shikona) } else m },
                                    contentScale = ContentScale.Crop,
                                    alignment = Alignment.TopCenter,
                                    placeholderText = cleanShikonaDisplay(loadedProfile.shikona),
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
                                .widthIn(max = 820.dp)
                                .fillMaxSize()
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
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = label,
                            style = SumoTightTextStyle,
                            fontSize = 10.sp,
                            lineHeight = 12.sp,
                            color = Color.White.copy(alpha = 0.66f),
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            text = value,
                            style = SumoTightTextStyle,
                            fontSize = 14.sp,
                            lineHeight = 16.sp,
                            color = if (highlightGold) SumoColors.Gold else Color.White,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            softWrap = false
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
    shikonaStages: List<ShikonaStageStats>,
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
        title = "${cleanShikonaDisplay(p.shikona)}_基本情報",
        alwaysFull = true
    )

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().captureViewport(captureTarget)) {
            item { SectionBanner("基本プロフィール") }
            item {
                val cleanKana = remember(p.shikonaKana) { cleanShikonaDisplay(p.shikonaKana).ifBlank { null } }
                val cleanShikona = remember(p.shikona) { cleanShikonaDisplay(p.shikona).ifBlank { null } }
                InfoKeyValueRow("四股名", listOfNotNull(cleanShikona, cleanKana?.let { "（$it）" }).joinToString(" "))
                val (displayRealName, displayRealNameHistory) = remember(p.realName, p.realNameSumodb, p.shikona, p.shikonaKana) {
                    val offRn = p.realName?.trim()?.ifBlank { null }
                    val sdbRn = p.realNameSumodb?.trim()?.ifBlank { null }
                    val sdbHasTransition = sdbRn != null && sdbRn.contains("→")
                    val offNorm = offRn?.let { SumoDatabase.normalizeQueryToken(it) }
                    val shNorm = SumoDatabase.normalizeQueryToken(cleanShikonaDisplay(p.shikona))
                    val kanaNorm = SumoDatabase.normalizeQueryToken(cleanShikonaDisplay(p.shikonaKana))
                    val offIsPlaceholderShikona = offNorm != null && (offNorm == shNorm || (kanaNorm.isNotEmpty() && offNorm == kanaNorm))
                    val sdbTail = if (sdbHasTransition) sdbRn.substringAfterLast("→").trim() else sdbRn
                    val sdbTailMatchesOff = sdbHasTransition && offNorm != null &&
                        SumoDatabase.normalizeQueryToken(sdbTail.orEmpty()) == offNorm
                    val primary = when {
                        offRn == null -> sdbRn
                        offIsPlaceholderShikona && sdbRn != null && !sdbTailMatchesOff -> sdbTail ?: sdbRn
                        else -> offRn
                    }
                    val hist = if (sdbHasTransition && sdbRn != primary) sdbRn else null
                    primary to hist
                }
                InfoKeyValueRow("本名", displayRealName)
                if (displayRealNameHistory != null) {
                    InfoKeyValueRow("本名変遷", displayRealNameHistory)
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
                    val h = p.heightCm?.takeIf { it > 0.0 }
                    val w = p.weightKg?.takeIf { it > 0.0 }
                    buildString {
                        h?.let { append(String.format(Locale.US, "%.1fcm", it)) }
                        if (h != null && w != null) append(" ／ ")
                        w?.let { append(String.format(Locale.US, "%.1fkg", it)) }
                    }.ifBlank { null }
                })
                if (tokuiTokens.isNotEmpty()) {
                    val dataRevision = LocalDataRevision.current
                    val kimMapRev by db.kimariteCacheVersion.collectAsState()
                    LaunchedEffect(dataRevision, kimMapRev) {
                        if (db.peekKimariteIdxSync("寄り切り") == null) {
                            withContext(Dispatchers.IO) { db.resolveKimariteIdxSync("寄り切り") }
                        }
                    }
                    val tokuiChips = remember(tokuiTokens, nav, kimMapRev) {
                        tokuiTokens.map { tok ->
                            val hasKim = db.peekKimariteIdxSync(tok) != null
                            Triple(tok, false, if (hasKim) ({ nav.openKimariteByName(tok) }) else null)
                        }
                    }
                    ProfileActionChipRow(label = "得意技", chips = tokuiChips)
                }
                val displayShikonaHistory = remember(p.shikonaHistory, p.shikonaHistorySumodb, shikonaStages) {
                    chooseBestShikonaHistoryDisplay(p.shikonaHistory, p.shikonaHistorySumodb, shikonaStages)
                }
                InfoKeyValueRow("改名歴", displayShikonaHistory)
                InfoKeyValueRow("年寄名跡", p.toshiyoriHistory)
            }

            item(key = "sec_promo", contentType = "banner") { SectionBanner("昇進・番付履歴", "場所タップで番付へ") }
            item(key = "card_promo", contentType = "info_card") {
                val dataRevision = LocalDataRevision.current
                var bashoSetLoaded by remember(dataRevision) { mutableStateOf(db.peekAllBashos().isNotEmpty()) }
                LaunchedEffect(dataRevision) {
                    if (!bashoSetLoaded) {
                        db.getAllBashos()
                        bashoSetLoaded = true
                    }
                }
                fun validPromoBid(bid: String?): String? {
                    val b = bid?.trim()?.ifBlank { null } ?: return null
                    val exists = db.peekHasBasho(b)
                    return if (exists == false) null else b
                }
                val promoBids = remember(p.id, p.debutBasho, p.debutRaw, p.shinJuryoRaw, p.shinNyumakuRaw, p.shinSanyakuRaw, p.ozekiPromoRaw, p.yokozunaPromoRaw, p.intaiBasho, p.intaiRaw, bashoSetLoaded) {
                    listOf(
                        validPromoBid(p.debutBasho?.ifBlank { null } ?: parseJapaneseBashoId(p.debutRaw)),
                        validPromoBid(parseJapaneseBashoId(p.shinJuryoRaw)),
                        validPromoBid(parseJapaneseBashoId(p.shinNyumakuRaw)),
                        validPromoBid(parseJapaneseBashoId(p.shinSanyakuRaw)),
                        validPromoBid(parseJapaneseBashoId(p.ozekiPromoRaw)),
                        validPromoBid(parseJapaneseBashoId(p.yokozunaPromoRaw)),
                        validPromoBid(p.intaiBasho?.ifBlank { null } ?: parseJapaneseBashoId(p.intaiRaw))
                    )
                }
                InfoKeyValueRow("最高位", formatProfileHighestRankDisplay(p))
                InfoKeyValueRow("初土俵", cleanPromoRawOrBasho(p.debutRaw, p.debutBasho), onClick = promoBids[0]?.let { bid -> { onOpenBanzuke(bid) } })
                InfoKeyValueRow("新十両", p.shinJuryoRaw, onClick = promoBids[1]?.let { bid -> { onOpenBanzuke(bid) } })
                InfoKeyValueRow("新入幕", p.shinNyumakuRaw, onClick = promoBids[2]?.let { bid -> { onOpenBanzuke(bid) } })
                InfoKeyValueRow("新三役", p.shinSanyakuRaw, onClick = promoBids[3]?.let { bid -> { onOpenBanzuke(bid) } })
                InfoKeyValueRow("大関昇進", p.ozekiPromoRaw, onClick = promoBids[4]?.let { bid -> { onOpenBanzuke(bid) } })
                InfoKeyValueRow("横綱昇進", p.yokozunaPromoRaw, onClick = promoBids[5]?.let { bid -> { onOpenBanzuke(bid) } })
                val isBasicActive = !p.isRetired && !p.currentRank.isNullOrBlank()
                if (!isBasicActive) {
                    InfoKeyValueRow("引退・最終", cleanPromoRawOrBasho(p.intaiRaw, p.intaiBasho), onClick = promoBids[6]?.let { bid -> { onOpenBanzuke(bid) } })
                }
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

            if (shikonaStages.size >= 2) {
                item(key = "sec_shikona_stages") {
                    SectionBanner("改名歴・四股名別戦績", "全${shikonaStages.size}期・番付へ")
                }
                itemsIndexed(shikonaStages, key = { idx, st -> "stage_${idx}_${st.startBashoId}" }) { _, st ->
                    val isKachi = st.wins > st.losses
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.5.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SumoColors.CardBg)
                            .border(0.6.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                            .clickable { onOpenBanzuke(st.startBashoId) }
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(22.dp)
                                .height(22.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(SumoColors.IndigoSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${st.stageNumber}",
                                style = SumoTightTextStyle,
                                fontSize = 11.sp,
                                lineHeight = 12.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = SumoColors.Indigo,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(1.dp),
                                itemVerticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = st.shikona,
                                    style = SumoTightTextStyle,
                                    fontSize = 13.5.sp,
                                    lineHeight = 16.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = SumoColors.Heading,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (st.highestRankLabel.isNotBlank()) {
                                    Text(
                                        text = "最高 ${st.highestRankLabel}",
                                        style = SumoTightTextStyle,
                                        fontSize = 10.sp,
                                        lineHeight = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = SumoColors.IndigoMid,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Text(
                                text = st.periodLabel,
                                style = SumoTightTextStyle,
                                fontSize = 10.5.sp,
                                lineHeight = 13.5.sp,
                                color = SumoColors.MutedText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Column(
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(if (isKachi) SumoColors.GoldSoft else SumoColors.ChipBg)
                                    .padding(horizontal = 7.dp, vertical = 2.5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = st.recordSummary,
                                    style = SumoTightTextStyle,
                                    fontSize = 11.5.sp,
                                    lineHeight = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isKachi) SumoColors.AwardGold else SumoColors.Indigo,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            if (st.yushoCount > 0) {
                                Text(
                                    text = "優勝${st.yushoCount}回",
                                    style = SumoTightTextStyle,
                                    fontSize = 9.5.sp,
                                    lineHeight = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.AwardGold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 11.dp)
                    }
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
                                .clickable { onOpenImage(p.sumodbPhotoLocalPath, "${cleanShikonaDisplay(p.shikona)}（歴史写真）") },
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
                            style = SumoTightTextStyle,
                            fontSize = 13.sp,
                            lineHeight = 16.sp,
                            color = if (rel.targetRikishiId != null) SumoColors.Link else SumoColors.Heading,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        if (!rel.targetInfo.isNullOrBlank()) {
                            Text(
                                rel.targetInfo,
                                style = SumoTightTextStyle,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                color = SumoColors.MutedText,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        if (rel.targetRikishiId != null) {
                            ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 11.dp)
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
        2 -> 0.115f // 大関（張出含む）
        3 -> 0.17f // 関脇（張出含む）
        4 -> 0.21f // 小結（張出含む）
        5 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(1, r.rankValue, r.rankName)
            val frac = ((norm - 5001).coerceIn(0, 17)) / 17f
            0.26f + frac * 0.16f // 前頭 (0.26 .. 0.42, centered on 幕内 0.34)
        }
        6 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(2, r.rankValue, r.rankName)
            val frac = ((norm - 6001).coerceIn(0, 14)) / 14f
            0.45f + frac * 0.09f // 十両 (0.45 .. 0.54, centered on 十両 0.49)
        }
        7 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(3, r.rankValue, r.rankName)
            val frac = ((norm - 7001).coerceIn(0, 60)) / 60f
            0.58f + frac * 0.11f // 幕下 (0.58 .. 0.69, centered on 幕下 0.64)
        }
        8 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(4, r.rankValue, r.rankName)
            val frac = ((norm - 8001).coerceIn(0, 100)) / 100f
            0.73f + frac * 0.11f // 三段目 (0.73 .. 0.84, centered on 三段目 0.79)
        }
        9 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(5, r.rankValue, r.rankName)
            val frac = ((norm - 9001).coerceIn(0, 110)) / 110f
            0.86f + frac * 0.055f // 序二段 (0.86 .. 0.915)
        }
        10 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(6, r.rankValue, r.rankName)
            val frac = ((norm - 10001).coerceIn(0, 40)) / 40f
            0.935f + frac * 0.03f // 序ノ口 (0.935 .. 0.965, centered on 序ノ口 0.94)
        }
        else -> 0.99f // 前相撲・番付外
    }
}

@Composable
private fun ProfileBanzukeTab(
    rows: List<BanzukeRow>,
    shikonaStages: List<ShikonaStageStats>,
    loaded: Boolean,
    onOpenBanzuke: (String) -> Unit,
    onOpenBashoBouts: (String) -> Unit
) {
    val listState = rememberLazyListState()
    val chronoRows = remember(rows) { rows.asReversed() }
    val showStageHeaders = shikonaStages.size >= 2
    val stageByEndBasho = remember(shikonaStages) {
        if (shikonaStages.size >= 2) shikonaStages.associateBy { it.endBashoId } else emptyMap()
    }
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
                                .padding(horizontal = 12.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "番付推移グラフ",
                                    style = SumoTightTextStyle,
                                    fontSize = 12.sp,
                                    lineHeight = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.Heading,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Text(
                                    "${formatBashoIdJp(chronoRows.first().bashoId)} 〜 ${formatBashoIdJp(chronoRows.last().bashoId)}",
                                    style = SumoTightTextStyle,
                                    fontSize = 10.5.sp,
                                    lineHeight = 13.sp,
                                    color = SumoColors.MutedText,
                                    textAlign = TextAlign.End,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().height(152.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Layout(
                                    modifier = Modifier.widthIn(min = 34.dp).height(152.dp),
                                    content = {
                                        BANZUKE_GUIDE_LABELS.forEachIndexed { idx, label ->
                                            Text(
                                                text = label,
                                                style = SumoTightTextStyle,
                                                fontSize = 8.5.sp,
                                                lineHeight = 10.sp,
                                                fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.Normal,
                                                color = when (idx) {
                                                    0 -> SumoColors.AwardGold
                                                    1 -> SumoColors.Indigo
                                                    2 -> SumoColors.IndigoMid
                                                    else -> SumoColors.MutedText
                                                },
                                                softWrap = false,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                ) { measurables, constraints ->
                                    val h = constraints.maxHeight
                                    val padY = 8.dp.toPx()
                                    val plotH = (h - padY * 2f).coerceAtLeast(1f)
                                    val childConstraints = constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity, minHeight = 0)
                                    val placeables = measurables.map { it.measure(childConstraints) }
                                    val gapPx = 5.dp.roundToPx()
                                    val w = maxOf(
                                        constraints.minWidth,
                                        (placeables.maxOfOrNull { it.width } ?: 0) + gapPx
                                    ).coerceAtMost(constraints.maxWidth)
                                    layout(w, h) {
                                        placeables.forEachIndexed { idx, p ->
                                            val frac = BANZUKE_GUIDE_FRACS.getOrElse(idx) { 1f }
                                            val centerY = padY + frac * plotH
                                            val y = (centerY - p.height / 2f).roundToInt().coerceIn(0, (h - p.height).coerceAtLeast(0))
                                            val x = (w - gapPx - p.width).coerceAtLeast(0)
                                            p.placeRelative(x, y)
                                        }
                                    }
                                }
                                Spacer(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(152.dp)
                                        .drawWithCache {
                                            val padX = 4.dp.toPx()
                                            val padY = 8.dp.toPx()
                                            val plotW = (size.width - padX * 2f).coerceAtLeast(1f)
                                            val plotH = (size.height - padY * 2f).coerceAtLeast(1f)
                                            val stepX = plotW / (chronoRows.size - 1).coerceAtLeast(1)
                                            val path = Path()
                                            var minY = Float.MAX_VALUE
                                            var peakOffset = Offset.Zero
                                            chronoRows.forEachIndexed { idx, row ->
                                                val x = padX + idx * stepX
                                                val y = padY + banzukeRowNormalizedY(row) * plotH
                                                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                                if (y < minY) {
                                                    minY = y
                                                    peakOffset = Offset(x, y)
                                                }
                                            }
                                            val lineStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                                            val thinW = 0.7.dp.toPx()
                                            val midW = 1.1.dp.toPx()
                                            val dotR = 3.5.dp.toPx()
                                            val goldGuide = SumoColors.Gold.copy(alpha = 0.45f)
                                            onDrawBehind {
                                                for (i in BANZUKE_GUIDE_FRACS.indices) {
                                                    val gy = padY + BANZUKE_GUIDE_FRACS[i] * plotH
                                                    drawLine(
                                                        color = if (i == 0) goldGuide else SumoColors.TableBorder,
                                                        start = Offset(0f, gy),
                                                        end = Offset(size.width, gy),
                                                        strokeWidth = if (i == 2 || i == 3) midW else thinW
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

                itemsIndexed(rows, key = { idx, r -> "${r.bashoId}_${r.divisionCode}_${r.rankOrder}_$idx" }) { idx, r ->
                    val stageHeader = if (showStageHeaders) stageByEndBasho[r.bashoId] else null
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (stageHeader != null) {
                        val stageKachi = stageHeader.wins > stageHeader.losses
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 12.dp, top = if (idx == 0) 2.dp else 8.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(SumoColors.IndigoSoft)
                                .border(0.7.dp, SumoColors.Indigo.copy(alpha = 0.22f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "「${stageHeader.shikona}」期",
                                    style = SumoTightTextStyle,
                                    fontSize = 12.sp,
                                    lineHeight = 15.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = SumoColors.Indigo,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = stageHeader.recordSummary,
                                    style = SumoTightTextStyle,
                                    fontSize = 11.5.sp,
                                    lineHeight = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (stageKachi) SumoColors.AwardGold else SumoColors.Indigo,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            Text(
                                text = stageHeader.periodLabel,
                                style = SumoTightTextStyle,
                                fontSize = 10.5.sp,
                                lineHeight = 13.sp,
                                color = SumoColors.MutedText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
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
                                    .widthIn(min = 76.dp)
                                    .clickable { onOpenBanzuke(r.bashoId) },
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    formatBashoIdJp(r.bashoId),
                                    style = SumoTightTextStyle,
                                    fontSize = 11.5.sp,
                                    lineHeight = 14.sp,
                                    color = SumoColors.Link,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    RankDeltaBadge(
                                        movement = r.rankMovement,
                                        isDivisionDebut = r.isDivisionDebut,
                                        isRePromotion = r.isRePromotion
                                    )
                                    Text("番付", style = SumoTightTextStyle, fontSize = 9.5.sp, lineHeight = 11.sp, color = SumoColors.MutedText)
                                }
                            }
                            Text(
                                text = r.fullRankName,
                                style = SumoTightTextStyle,
                                fontSize = 13.sp,
                                lineHeight = 16.sp,
                                fontWeight = if (r.isNewHighestRank) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = if (r.isNewHighestRank) SumoColors.Crimson else SumoColors.Heading,
                                modifier = Modifier.weight(1f)
                            )
                            val cleanRec = remember(r.recordRaw) { cleanRecordRaw(r.recordRaw) }
                            if (!cleanRec.isNullOrBlank()) {
                                val isKachi = (r.wins ?: 0) > (r.losses ?: 0)
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(if (isKachi) SumoColors.GoldSoft else SumoColors.ChipBg)
                                        .padding(horizontal = 7.dp, vertical = 3.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = cleanRec,
                                        style = SumoTightTextStyle,
                                        fontSize = 11.5.sp,
                                        lineHeight = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isKachi) SumoColors.AwardGold else SumoColors.Indigo,
                                        maxLines = 1,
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
    val validPoints = remember(points) {
        points.filter { (it.heightCm ?: 0.0) > 0.0 || (it.weightKg ?: 0.0) > 0.0 }
    }
    val reversedPoints = remember(validPoints) { validPoints.asReversed() }
    val weights = remember(validPoints) {
        validPoints.mapNotNull { p -> p.weightKg?.takeIf { it > 0.0 }?.let { p.bashoId to it } }
    }
    val minW = remember(weights) { weights.minOfOrNull { it.second } ?: 0.0 }
    val maxW = remember(weights) { weights.maxOfOrNull { it.second } ?: 0.0 }
    val latestBmi = remember(validPoints) {
        val last = validPoints.lastOrNull { (it.heightCm ?: 0.0) > 0.0 && (it.weightKg ?: 0.0) > 0.0 }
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
                                style = SumoTightTextStyle,
                                fontSize = 12.sp,
                                lineHeight = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.Heading,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(8.dp))
                            val weightTicks = remember(minW, maxW) {
                                listOf(
                                    String.format(Locale.US, "%.0fkg", maxW),
                                    String.format(Locale.US, "%.0fkg", (minW + maxW) / 2.0),
                                    String.format(Locale.US, "%.0fkg", minW)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top
                            ) {
                                Layout(
                                    modifier = Modifier.widthIn(min = 34.dp).height(136.dp),
                                    content = {
                                        weightTicks.forEach { tick ->
                                            Text(
                                                text = tick,
                                                style = SumoTightTextStyle,
                                                fontSize = 8.5.sp,
                                                lineHeight = 10.sp,
                                                color = SumoColors.MutedText,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                ) { measurables, constraints ->
                                    val h = constraints.maxHeight
                                    val padY = 10.dp.toPx()
                                    val plotH = (h - padY * 2f).coerceAtLeast(1f)
                                    val childConstraints = constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity, minHeight = 0)
                                    val placeables = measurables.map { it.measure(childConstraints) }
                                    val gapPx = 5.dp.roundToPx()
                                    val w = maxOf(
                                        constraints.minWidth,
                                        (placeables.maxOfOrNull { it.width } ?: 0) + gapPx
                                    ).coerceAtMost(constraints.maxWidth)
                                    layout(w, h) {
                                        placeables.forEachIndexed { idx, p ->
                                            val frac = WEIGHT_GUIDE_FRACS.getOrElse(idx) { 1f }
                                            val centerY = padY + frac * plotH
                                            val y = (centerY - p.height / 2f).roundToInt().coerceIn(0, (h - p.height).coerceAtLeast(0))
                                            val x = (w - gapPx - p.width).coerceAtLeast(0)
                                            p.placeRelative(x, y)
                                        }
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Spacer(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(136.dp)
                                            .drawWithCache {
                                                val padX = 4.dp.toPx()
                                                val padY = 10.dp.toPx()
                                                val plotW = (size.width - padX * 2f).coerceAtLeast(1f)
                                                val plotH = (size.height - padY * 2f).coerceAtLeast(1f)
                                                val span = maxW - minW
                                                val stepX = plotW / (weights.size - 1).coerceAtLeast(1)
                                                val path = Path()
                                                var peakPos = Offset.Zero
                                                var peakVal = Double.NEGATIVE_INFINITY
                                                weights.forEachIndexed { idx, (_, w) ->
                                                    val x = padX + idx * stepX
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
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(formatBashoIdJp(weights.first().first), style = SumoTightTextStyle, fontSize = 10.sp, lineHeight = 12.sp, color = SumoColors.MutedText)
                                        Text(formatBashoIdJp(weights.last().first), style = SumoTightTextStyle, fontSize = 10.sp, lineHeight = 12.sp, color = SumoColors.MutedText)
                                    }
                                }
                            }
                        }
                    }
                }
                itemsIndexed(reversedPoints, key = { idx, pt -> "ms_${pt.bashoId}_$idx" }) { _, pt ->
                    val h = pt.heightCm?.takeIf { it > 0.0 }
                    val w = pt.weightKg?.takeIf { it > 0.0 }
                    val measureText = buildString {
                        h?.let { append(String.format(Locale.US, "%.1f cm", it)) }
                        if (h != null && w != null) append("  ／  ")
                        w?.let { append(String.format(Locale.US, "%.1f kg", it)) }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SumoColors.CardBg)
                            .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                            .clickable { onOpenBanzuke(pt.bashoId) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(formatBashoIdJp(pt.bashoId), style = SumoTightTextStyle, fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold, color = SumoColors.Link)
                        Text(
                            measureText,
                            style = SumoTightTextStyle,
                            fontSize = 13.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = SumoColors.Text,
                            textAlign = TextAlign.End,
                            modifier = Modifier.weight(1f)
                        )
                        ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 11.dp)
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

    // Debounced off-main-thread filtering & Japanese Collator sorting (zero stale or empty flash on return)
    var filtered by remember(rikishiId) {
        mutableStateOf(if (query.isBlank() && sortMode == 0) list else emptyList())
    }
    var filterReady by remember(rikishiId) {
        mutableStateOf(query.isBlank() && sortMode == 0)
    }
    var lastAppliedQuery by remember(rikishiId) { mutableStateOf(query) }
    LaunchedEffect(list, query, sortMode) {
        val isTyping = query != lastAppliedQuery && query.isNotBlank()
        lastAppliedQuery = query
        if (isTyping) delay(100)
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
        filterReady = true
    }

    val effectiveFiltered = if (query.isBlank() && sortMode == 0) list else filtered
    val effectiveReady = if (query.isBlank() && sortMode == 0) loaded else filterReady

    val listState = rememberLazyListState()
    val captureTarget = rememberLazyCaptureTarget(
        listState = listState,
        title = "力士_対戦相手",
        itemCount = effectiveFiltered.size,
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
            } else if (effectiveReady && effectiveFiltered.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(
                            if (list.isEmpty()) "1958年以降の対戦データがありません" else "該当する対戦相手が見つかりません",
                            color = SumoColors.MutedText
                        )
                    }
                }
            }
            items(effectiveFiltered, key = { it.opponentId }) { item ->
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
                            cleanShikonaDisplay(item.opponentShikona),
                            style = SumoTightTextStyle,
                            fontSize = 15.5.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = SumoColors.Heading,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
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
                                        .padding(horizontal = 5.dp, vertical = 2.5.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "最高位 $hr",
                                        style = SumoTightTextStyle,
                                        fontSize = 10.5.sp,
                                        lineHeight = 12.5.sp,
                                        color = SumoColors.MutedText,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            formatHeyaName(item.opponentHeyaName, withSuffix = false)?.let { heyaLabel ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xFFF0F5FD))
                                        .clickable { nav.openHeyaByName(item.opponentHeyaName!!) }
                                        .padding(horizontal = 5.dp, vertical = 2.5.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        heyaLabel,
                                        style = SumoTightTextStyle,
                                        fontSize = 10.5.sp,
                                        lineHeight = 12.5.sp,
                                        color = SumoColors.Link,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        if (item.lastBashoId.isNotBlank()) {
                            Text(
                                text = "最終対戦 ${formatBashoIdJp(item.lastBashoId)}",
                                style = SumoTightTextStyle,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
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
                            style = SumoTightTextStyle,
                            fontSize = 13.sp,
                            lineHeight = 15.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = leadCol,
                            maxLines = 1,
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
                            Text(
                                "全${item.totalBouts}番",
                                style = SumoTightTextStyle,
                                fontSize = 9.5.sp,
                                lineHeight = 11.sp,
                                color = SumoColors.MutedText,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false
                            )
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
    val dataRevision = LocalDataRevision.current
    val kimMapRev by db.kimariteCacheVersion.collectAsState()
    LaunchedEffect(dataRevision, kimMapRev) {
        if (db.peekKimariteIdxSync("寄り切り") == null) {
            withContext(Dispatchers.IO) { db.resolveKimariteIdxSync("寄り切り") }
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
                        kimMapRev = kimMapRev,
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
                        kimMapRev = kimMapRev,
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
    kimMapRev: Int,
    name: String,
    count: Int,
    totalCount: Int,
    maxCount: Int,
    barColor: Color,
    onClick: () -> Unit
) {
    val nav = LocalSumoNavigator.current
    val hasEncyclopedia = remember(name, kimMapRev) { db.peekKimariteIdxSync(name) != null }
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
        val kimNameSp = if (name.length >= 7) 11.5.sp else 13.sp
        Text(
            name,
            style = SumoTightTextStyle,
            fontSize = kimNameSp,
            lineHeight = (kimNameSp.value + 2.5f).sp,
            fontWeight = FontWeight.Bold,
            color = if (hasEncyclopedia) SumoColors.Link else SumoColors.Heading,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .width(96.dp)
                .let { m -> if (hasEncyclopedia) m.clickable { nav.openKimariteByName(name) } else m }
        )
        Box(modifier = Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(SumoColors.Page)) {
            val frac = (count.toFloat() / maxCount).coerceIn(0.04f, 1f)
            Box(modifier = Modifier.fillMaxWidth(frac).height(10.dp).clip(RoundedCornerShape(5.dp)).background(barColor))
        }
        Column(
            modifier = Modifier.widthIn(min = 52.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                "${count}回",
                style = SumoTightTextStyle,
                fontSize = 12.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Bold,
                color = SumoColors.Heading,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false
            )
            Text(
                String.format(Locale.US, "%.1f%%", pct),
                style = SumoTightTextStyle,
                fontSize = 9.5.sp,
                lineHeight = 11.sp,
                color = SumoColors.MutedText,
                textAlign = TextAlign.End,
                maxLines = 1,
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
            .padding(horizontal = 11.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = SumoTightTextStyle,
            fontSize = 12.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Medium,
            color = SumoColors.MutedText,
            modifier = Modifier.width(96.dp).padding(top = 3.dp)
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
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = txt,
                        style = SumoTightTextStyle,
                        fontSize = 11.5.sp,
                        lineHeight = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isGold) SumoColors.AwardGold else if (onClick != null) SumoColors.Link else SumoColors.Indigo,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
