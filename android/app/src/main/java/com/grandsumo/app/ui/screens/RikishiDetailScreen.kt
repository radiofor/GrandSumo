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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt
import androidx.compose.ui.text.font.FontWeight
import com.grandsumo.app.ui.theme.LocalImageReloadTick
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.BanzukeRow
import com.grandsumo.app.data.DivisionNames
import com.grandsumo.app.data.H2HOpponentSummary
import com.grandsumo.app.data.KimariteCountStat
import com.grandsumo.app.data.MeasurementPoint
import com.grandsumo.app.data.QuestionnaireItem
import com.grandsumo.app.data.RelatedRikishiItem
import com.grandsumo.app.data.RikishiProfile
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.components.AwardChipColors
import com.grandsumo.app.ui.components.AwardMarksRow
import com.grandsumo.app.ui.components.AwardPalette
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.FullscreenLocalImageDialog
import com.grandsumo.app.ui.components.GroupedRowPosition
import com.grandsumo.app.ui.components.GroupedRowSurface
import com.grandsumo.app.ui.components.InfoKeyValueRow
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.RankDeltaBadge
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SegmentedTabGrid
import com.grandsumo.app.ui.components.SumoEmptyState
import com.grandsumo.app.ui.components.SumoLoadingState
import com.grandsumo.app.ui.components.SumoSearchField
import com.grandsumo.app.ui.components.SumoTabularTextStyle
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.cleanRecordRaw
import com.grandsumo.app.ui.components.cleanShikonaDisplay
import com.grandsumo.app.ui.components.denseFontDamp
import com.grandsumo.app.ui.components.extractBirthplaceFilterKey
import com.grandsumo.app.ui.components.formatArrowChainNoSplit
import com.grandsumo.app.ui.components.formatBashoIdJp
import com.grandsumo.app.ui.components.formatBirthDateJp
import com.grandsumo.app.ui.components.formatBirthplace
import com.grandsumo.app.ui.components.formatHeyaName
import com.grandsumo.app.ui.components.formatJunYushoSubLabel
import com.grandsumo.app.ui.components.formatRecordLineNoSplit
import com.grandsumo.app.ui.components.groupedRowPosition
import com.grandsumo.app.ui.components.normalizeCompactRankName
import com.grandsumo.app.ui.components.parseJapaneseBashoId
import com.grandsumo.app.ui.components.sumoOpaqueCrossfade
import com.grandsumo.app.ui.theme.AdaptiveGridRow
import com.grandsumo.app.ui.theme.HoshiStrip
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.capture.LongCaptureController
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberLazyCaptureTarget
import com.grandsumo.app.ui.theme.SumoBorders
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.SumoShapes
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
private val H2H_SORT_TABS = listOf(0 to "対戦数", 1 to "最近", 2 to "勝ち数", 3 to "名前順")
private val BANZUKE_GUIDE_FRACS = floatArrayOf(
    0.030f, 0.134f, 0.238f, 0.342f, 0.450f,
    0.555f, 0.655f, 0.758f, 0.860f, 0.955f
)
private val BANZUKE_GUIDE_LABELS = listOf(
    "横綱", "大関", "関脇", "小結", "前頭",
    "十両", "幕下", "三段目", "序二段", "序ノ口"
)

private data class RelatedRikishiGroup(
    val canonicalType: String,
    val badgeLabel: String,
    val heading: String,
    val items: List<RelatedRikishiItem>
)

private fun classifyRelatedType(relationType: String, sectionTitle: String): String = when {
    relationType == "same_heya" || relationType.contains("heya", ignoreCase = true) || sectionTitle.contains("部屋") -> "same_heya"
    relationType == "same_birth_year" || relationType.contains("year", ignoreCase = true) || sectionTitle.contains("年生") || sectionTitle.contains("生まれ") -> "same_birth_year"
    relationType == "same_shusshin" || relationType.contains("shusshin", ignoreCase = true) || sectionTitle.contains("出身") -> "same_shusshin"
    else -> "other"
}

private data class ShikonaStageStats(
    val stageNumber: Int,
    val shikona: String,
    val latestFullShikona: String,
    val startBashoId: String,
    val endBashoId: String,
    val bashoCount: Int,
    val wins: Int,
    val losses: Int,
    val absences: Int,
    val hasStats: Boolean,
    val highestRankLabel: String,
    val makuuchiYushoCount: Int,
    val lowerYushoCount: Int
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
 * Enriches a front-only profile shikona (e.g. "旭道山", "新道") with its official/SumoDB given name
 * (e.g. "旭道山 和泰", "新道 帝憲") whenever the final SumoDB history stage matches the same base shikona.
 */
private fun resolveFullProfileShikona(shikona: String?, shikonaHistorySumodb: String?): String {
    val base = cleanShikonaDisplay(shikona)
    if (base.isEmpty() || base.contains(' ') || base.contains('\u3000')) return base
    val sdbTrim = shikonaHistorySumodb?.replace("\uFEFF", "")?.trim()?.ifBlank { null } ?: return base
    val lastTok = sdbTrim.split("→").lastOrNull { it.isNotBlank() }?.trim() ?: return base
    val parts = lastTok.split(WHITESPACE_SPLIT_REGEX, limit = 2)
    if (parts.size < 2 || parts[1].isBlank()) return base
    val sdbKey = normalizeStageGlyphVariants(extractBaseShikonaForStage(parts[0]))
    val baseKey = normalizeStageGlyphVariants(extractBaseShikonaForStage(base))
    return if (sdbKey.isNotEmpty() && sdbKey == baseKey) "$base ${parts[1].trim()}" else base
}

/**
 * Builds the complete full-name (四股名 + 下の名前) 改名歴 display string (Plan B):
 *  - Always prefers `shikonaHistorySumodb` (full front + back names, capturing both ring-name
 *    and given-name renames) whenever it aligns with `official` or the wrestler's banzuke history,
 *  - Preserves any earlier Maezumo/official prefix omitted by SumoDB (e.g. 高橋 → 高橋山 徳夫 → …),
 *  - Rescues kana/kanji-variant same-length histories (e.g. 北はり磨 vs 北磻磨, つる林 vs 靍林),
 *  - Falls back to `currentFullShikona` when `sumodb` is absent or lacks a given name for the current stage,
 *  - Appends any newer `official` or live `banzuke` stages (with full front+back name when available).
 */
private fun chooseBestShikonaHistoryDisplay(
    official: String?,
    sumodb: String?,
    currentFullShikona: String?,
    stages: List<ShikonaStageStats>
): String? {
    val offTrim = official?.replace("\uFEFF", "")?.trim()?.ifBlank { null }
    val sdbTrim = sumodb?.replace("\uFEFF", "")?.trim()?.ifBlank { null }
    val latestBanzukeKey = stages.lastOrNull()?.shikona?.let(::normalizeStageGlyphVariants)
    val curFullClean = currentFullShikona?.let(::cleanShikonaDisplay)?.ifBlank { null }
    val curFullParts = curFullClean?.split(WHITESPACE_SPLIT_REGEX, limit = 2)
    val curFullBaseKey = curFullParts?.firstOrNull()?.let { normalizeStageGlyphVariants(extractBaseShikonaForStage(it)) }
    val curFullGiven = curFullParts?.getOrNull(1)?.trim()?.ifBlank { null }

    fun splitTokens(s: String): List<String> =
        s.split("→").map { it.trim() }.filter { it.isNotEmpty() }

    fun tokenBaseKey(tok: String): String =
        normalizeStageGlyphVariants(extractBaseShikonaForStage(tok))

    fun hasGivenName(tok: String): Boolean = tok.contains(' ') || tok.contains('　')

    fun extractGiven(tok: String): String? {
        val parts = tok.split(WHITESPACE_SPLIT_REGEX, limit = 2)
        return if (parts.size == 2) parts[1].trim().ifBlank { null } else null
    }

    fun enrichToken(tok: String, isLastToken: Boolean = false): String {
        if (hasGivenName(tok)) return tok
        val key = tokenBaseKey(tok)
        val matched = stages.lastOrNull { normalizeStageGlyphVariants(it.shikona) == key }
        if (matched != null && hasGivenName(matched.latestFullShikona)) return matched.latestFullShikona
        if (curFullGiven != null && curFullBaseKey != null && curFullBaseKey == key && (isLastToken || stages.size <= 1)) {
            return "$tok $curFullGiven"
        }
        return tok
    }

    fun enrichList(toks: List<String>): List<String> =
        toks.mapIndexed { idx, tok -> enrichToken(tok, isLastToken = idx == toks.lastIndex) }

    fun extractEarlyPrefix(offToks: List<String>, offKeys: List<String>, firstSdbKey: String, lastSdbKey: String): List<String> {
        val firstMatchIdx = offKeys.indexOfFirst { it == firstSdbKey }
        if (firstMatchIdx <= 0) return emptyList()
        val cand = offToks.subList(0, firstMatchIdx)
        // Guard against JSA circular quirks where the final name appears first in official history
        if (cand.any { tokenBaseKey(it) == lastSdbKey }) return emptyList()
        return cand.map { enrichToken(it, isLastToken = false) }
    }

    var chosen = when {
        offTrim != null && sdbTrim != null -> {
            val offToks = splitTokens(offTrim)
            val sdbToks = splitTokens(sdbTrim)
            val offKeys = offToks.map(::tokenBaseKey)
            val sdbKeys = sdbToks.map(::tokenBaseKey)
            val sdbLast = sdbKeys.lastOrNull()
            val sdbFirst = sdbKeys.firstOrNull()
            when {
                sdbLast != null && sdbFirst != null &&
                    ((offKeys.isNotEmpty() && sdbLast == offKeys.last()) ||
                        (latestBanzukeKey != null && sdbLast == latestBanzukeKey)) -> {
                    val prefix = extractEarlyPrefix(offToks, offKeys, sdbFirst, sdbLast)
                    enrichList(prefix + sdbToks).joinToString(" → ")
                }
                sdbLast != null && sdbFirst != null && sdbLast in offKeys -> {
                    val lastOffIdx = offKeys.indexOfLast { it == sdbLast }
                    val prefix = extractEarlyPrefix(
                        offToks.subList(0, lastOffIdx + 1),
                        offKeys.subList(0, lastOffIdx + 1),
                        sdbFirst,
                        sdbLast
                    )
                    val suffix = offToks.subList(lastOffIdx + 1, offToks.size)
                    enrichList(prefix + sdbToks + suffix).joinToString(" → ")
                }
                offToks.size == sdbToks.size -> {
                    offToks.mapIndexed { idx, tok ->
                        val enriched = enrichToken(tok, isLastToken = idx == offToks.lastIndex)
                        if (hasGivenName(enriched)) {
                            enriched
                        } else {
                            val sdbGiven = extractGiven(sdbToks[idx])
                            if (sdbGiven != null && sdbKeys[idx] == offKeys[idx]) "$tok $sdbGiven" else enriched
                        }
                    }.joinToString(" → ")
                }
                else -> enrichList(offToks).joinToString(" → ")
            }
        }
        sdbTrim != null -> enrichList(splitTokens(sdbTrim)).joinToString(" → ")
        offTrim != null -> enrichList(splitTokens(offTrim)).joinToString(" → ")
        stages.size >= 2 -> stages.mapIndexed { idx, st ->
            enrichToken(st.latestFullShikona, isLastToken = idx == stages.lastIndex)
        }.joinToString(" → ")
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
                    sb.append(" → ").append(enrichToken(stages[idx].latestFullShikona, isLastToken = idx == stages.lastIndex))
                }
                chosen = sb.toString()
            }
        }
    }
    return chosen
}

private val LEADING_RANK_PREFIX_FOR_DISPLAY_REGEX = Regex("^[東西張出]+")

private fun stripRankPrefixForHighest(raw: String): String =
    raw.trim().replace(LEADING_RANK_PREFIX_FOR_DISPLAY_REGEX, "").trim()

private fun formatProfileHighestRankDisplay(p: RikishiProfile): String? {
    val sdb = p.highestRankSumodb?.trim()?.ifBlank { null }
        ?.let(::stripRankPrefixForHighest)
        ?.let(::normalizeCompactRankName)
    val off = p.highestRank?.trim()?.ifBlank { null }
    if (off != null && off.startsWith("第") && off.contains("横綱") && (sdb == null || sdb.contains("横綱"))) {
        return off
    }
    return sdb ?: off?.let(::stripRankPrefixForHighest)?.let(::normalizeCompactRankName)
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
        var latestFullShikona: String,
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
        var makuuchiYushoCount: Int = 0,
        var lowerYushoCount: Int = 0
    )
    val stages = ArrayList<Acc>(4)
    for (row in chrono) {
        val full = cleanShikonaDisplay(row.shikona)
        val base = extractBaseShikonaForStage(row.shikona)
        if (base.isEmpty()) continue
        val key = normalizeStageGlyphVariants(base)
        val fullHasSpace = full.contains(' ') || full.contains('　')
        val cur = if (stages.isNotEmpty() && stages.last().normKey == key) {
            stages.last().also {
                it.endBashoId = row.bashoId
                if (full.isNotEmpty() && (fullHasSpace || (!it.latestFullShikona.contains(' ') && !it.latestFullShikona.contains('　')))) {
                    it.latestFullShikona = full
                }
            }
        } else {
            Acc(
                displayShikona = base,
                latestFullShikona = full.ifEmpty { base },
                normKey = key,
                startBashoId = row.bashoId,
                endBashoId = row.bashoId
            ).also {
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
        if (row.awardMarks?.contains("優") == true) {
            if (row.divisionCode == 1) cur.makuuchiYushoCount++ else cur.lowerYushoCount++
        }
        val tier = SumoDatabase.banzukeRankTier(row.divisionCode, row.rankValue, row.rankName)
        val norm = SumoDatabase.banzukeNormCareerRankValue(row.divisionCode, row.rankValue, row.rankName)
        val rawLabel = row.rankName.ifBlank { row.fullRankName }
        val label = stripRankPrefixForHighest(rawLabel).ifBlank {
            when (tier) {
                1 -> "横綱"
                2 -> "大関"
                3 -> "関脇"
                4 -> "小結"
                5 -> "前頭"
                6 -> "十両"
                7 -> "幕下"
                8 -> "三段目"
                9 -> "序二段"
                10 -> "序ノ口"
                else -> rawLabel.trim()
            }
        }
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
            latestFullShikona = a.latestFullShikona,
            startBashoId = a.startBashoId,
            endBashoId = a.endBashoId,
            bashoCount = a.bashoCount,
            wins = a.wins,
            losses = a.losses,
            absences = a.absences,
            hasStats = a.hasStats,
            highestRankLabel = a.bestRankLabel,
            makuuchiYushoCount = a.makuuchiYushoCount,
            lowerYushoCount = a.lowerYushoCount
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
    val initialProfile = remember(rikishiId) { db.peekRikishiProfile(rikishiId) }
    val initialBanzuke = remember(rikishiId) { db.peekRikishiBanzukeHistory(rikishiId) }
    val initialH2H = remember(rikishiId) { db.peekRikishiH2HSummary(rikishiId) }
    val initialKimPair = remember(rikishiId) { db.peekRikishiKimariteStatsPair(rikishiId) }
    val initialMeasure = remember(rikishiId) { db.peekRikishiMeasurements(rikishiId) }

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
        if (selectedTab >= 2 && loadedTabRevs[selectedTab] != dataRevision) {
            when (selectedTab) {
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
    val tabs = remember { listOf("基本情報", "場所戦績", "対戦相手", "決まり手", "体格推移") }
    val shikonaStages = remember(banzukeHist) { buildShikonaStages(banzukeHist) }
    val ageBadge = remember(p?.birthDate, p?.sumodbExtraFieldsJson, p?.isRetired, p?.nskId) {
        p?.let { computeRikishiAgeBadge(it.birthDate, it.sumodbExtraFieldsJson, it.isRetired, it.nskId) }
    }

    val fullProfileShikona = remember(p?.shikona, p?.shikonaHistorySumodb) {
        p?.let { resolveFullProfileShikona(it.shikona, it.shikonaHistorySumodb).ifBlank { null } }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(
            title = fullProfileShikona ?: if (profileLoaded) "力士詳細" else "",
            onBack = onBack,
            flatIndigo = true
        )

        if (profileLoaded && p == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                SumoEmptyState(message = "力士データが見つかりません")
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
            val imageReloadTick = LocalImageReloadTick.current
            val mainPhoto = remember(
                loadedProfile.photoLocalPath,
                loadedProfile.sumodbPhotoLocalPath,
                loadedProfile.thumbLocalPath,
                imageReloadTick
            ) {
                val candidates = listOfNotNull(
                    loadedProfile.photoLocalPath?.takeIf { it.isNotBlank() },
                    loadedProfile.sumodbPhotoLocalPath?.takeIf { it.isNotBlank() },
                    loadedProfile.thumbLocalPath?.takeIf { it.isNotBlank() }
                )
                candidates.firstOrNull { db.hasImageSync(it) }
                    ?: candidates.firstOrNull { !db.isImageFileCached(it) }
            }
            val mainPhotoExists = remember(mainPhoto, imageReloadTick) {
                !mainPhoto.isNullOrBlank() && (db.hasImageSync(mainPhoto) || !db.isImageFileCached(mainPhoto))
            }
            val isProfileActive = !loadedProfile.isRetired && !loadedProfile.currentRank.isNullOrBlank()
            val rankLine = if (isProfileActive) {
                "現役：${loadedProfile.currentRank}"
            } else {
                "最高位：${formatProfileHighestRankDisplay(loadedProfile) ?: "不明"}（引退）"
            }
            val heroStats = remember(loadedProfile) {
                buildList {
                    loadedProfile.careerWins?.let { add(Triple("通算", "${it}勝", false)) }
                    loadedProfile.makuuchiWins?.let { if (it > 0) add(Triple("幕内", "${it}勝", false)) }
                    loadedProfile.yushoMakuuchi?.let { if (it > 0) add(Triple("幕内優勝", "${it}回", true)) }
                    loadedProfile.junYushoMakuuchi?.let { if (it > 0) add(Triple("準優勝", "${it}回", false)) }
                    val cWr = loadedProfile.careerWinRate
                    val mBouts = (loadedProfile.makuuchiWins ?: 0) + (loadedProfile.makuuchiLosses ?: 0)
                    val mWr = if (mBouts > 0) loadedProfile.makuuchiWinRate else null
                    if (size == 1 && cWr != null) {
                        add(Triple("通算勝率", String.format(Locale.US, "%.1f%%", cWr), false))
                    } else if (size == 2) {
                        if (cWr != null) add(Triple("通算勝率", String.format(Locale.US, "%.1f%%", cWr), false))
                        if (mWr != null) add(Triple("幕内勝率", String.format(Locale.US, "%.1f%%", mWr), false))
                    } else if (size == 3) {
                        val wr = mWr ?: cWr
                        val wrLabel = if (mWr != null) "幕内勝率" else "通算勝率"
                        if (wr != null) add(Triple(wrLabel, String.format(Locale.US, "%.1f%%", wr), false))
                    }
                }
            }

            val heroFontScale = LocalDensity.current.fontScale
            val heroBadgeDamp = denseFontDamp(heroFontScale, targetMaxScale = 1.18f, minFloor = 0.58f)
            val heroAgeBadge: @Composable (Modifier) -> Unit = { badgeMod ->
                ageBadge?.let { (label, isDeceased) ->
                    Box(
                        modifier = badgeMod
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (isDeceased) Color.White.copy(alpha = 0.15f)
                                else SumoColors.Gold.copy(alpha = 0.22f)
                            )
                            .border(
                                0.9.dp,
                                if (isDeceased) Color.White.copy(alpha = 0.38f)
                                else SumoColors.Gold.copy(alpha = 0.82f),
                                RoundedCornerShape(6.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = SumoTabularTextStyle,
                            fontSize = (11.5f * heroBadgeDamp).sp,
                            lineHeight = (14f * heroBadgeDamp).sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isDeceased) Color.White.copy(alpha = 0.94f) else SumoColors.Gold,
                            softWrap = false,
                            maxLines = 1
                        )
                    }
                }
            }

            val heroRankBadge: @Composable () -> Unit = {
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
                        fontSize = (11.5f * heroBadgeDamp).sp,
                        lineHeight = (14f * heroBadgeDamp).sp,
                        fontWeight = FontWeight.Bold,
                        color = SumoColors.Indigo
                    )
                }
            }

            val tabsArea: @Composable (Modifier) -> Unit = { areaModifier ->
                val paneLayout = LocalSumoWindowLayout.current
                Column(modifier = areaModifier) {
                    SegmentedTabGrid(
                        items = tabs.mapIndexed { idx, label -> idx to label },
                        selected = selectedTab,
                        columnsPerRow = 5,
                        modifier = Modifier.padding(horizontal = paneLayout.horizontalPadding, vertical = 6.dp),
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
                            0 -> ProfileBasicTab(
                                db = db,
                                p = loadedProfile,
                                mainPhotoPath = mainPhoto,
                                banzukeHist = banzukeHist,
                                shikonaStages = shikonaStages,
                                questionnaire = questionnaire,
                                related = related,
                                onOpenRikishi = onOpenRikishi,
                                onOpenBanzuke = onOpenBanzuke,
                                onOpenBashoBouts = { bid -> onOpenRikishiBasho(rikishiId, bid) },
                                onOpenHeya = onOpenHeya
                            ) { path, title ->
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
                // Tablet Landscape / Wide Master-Detail: docked Indigo Profile Sidebar + pane-width-scoped Tab Pane
                val sideW = if (layout.contentWidthDp >= 980.dp) 296.dp else 248.dp
                val rightPaneWidthDp = (layout.contentWidthDp - sideW).coerceAtLeast(320.dp)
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
                                .clip(SumoShapes.Md)
                                .border(1.5.dp, SumoColors.Gold.copy(alpha = 0.78f), SumoShapes.Md)
                                .let { m -> if (mainPhotoExists && !mainPhoto.isNullOrBlank()) m.clickable { fullscreenPhoto = mainPhoto to (fullProfileShikona ?: cleanShikonaDisplay(loadedProfile.shikona)) } else m },
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                            placeholderText = cleanShikonaDisplay(loadedProfile.shikona),
                            maxDecodePx = 960
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                            itemVerticalAlignment = Alignment.CenterVertically
                        ) {
                            heroRankBadge()
                            heroAgeBadge(Modifier)
                        }
                        if (heroStats.isNotEmpty()) {
                            HeroStatsBar(stats = heroStats, maxColumns = 2)
                        }
                        // Show quick summary in sidebar on tabs 1-4 (avoid duplicating Tab 0 right beside it)
                        if (displayedTab != 0) {
                            val sideQuickItems = remember(loadedProfile) {
                                buildList<Pair<String, String>> {
                                    formatHeyaName(loadedProfile.heyaName, withSuffix = false)?.let { add("所属部屋" to it) }
                                    formatBirthplace(loadedProfile.shusshin)?.let { add("出身地" to it) }
                                    val hVal = loadedProfile.heightCm?.takeIf { it > 0 }
                                    val wVal = loadedProfile.weightKg?.takeIf { it > 0 }
                                    if (hVal != null || wVal != null) {
                                        val bodyStr = listOfNotNull(
                                            hVal?.let { String.format(Locale.US, "%.1fcm", it) },
                                            wVal?.let { String.format(Locale.US, "%.1fkg", it) }
                                        ).joinToString(" ／ ")
                                        add("体格" to bodyStr)
                                    }
                                    loadedProfile.tokuiwaza?.trim()?.ifBlank { null }?.let { add("得意技" to it) }
                                    cleanPromoRawOrBasho(loadedProfile.debutRaw, loadedProfile.debutBasho)?.let { add("初土俵" to it) }
                                }
                            }
                            if (sideQuickItems.isNotEmpty()) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color.White.copy(alpha = 0.07f))
                                        .border(0.7.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 11.dp, vertical = 9.dp),
                                    verticalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Text(
                                        "プロフィール要約",
                                        style = SumoTightTextStyle,
                                        fontSize = 10.sp,
                                        lineHeight = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SumoColors.GoldSubtleText
                                    )
                                    sideQuickItems.forEachIndexed { idx, (k, v) ->
                                        if (idx > 0) {
                                            HorizontalDivider(color = Color.White.copy(alpha = 0.10f), thickness = 0.5.dp)
                                        }
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                k,
                                                style = SumoTightTextStyle,
                                                fontSize = 9.5.sp,
                                                lineHeight = 11.sp,
                                                color = Color.White.copy(alpha = 0.62f),
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                            Text(
                                                v,
                                                style = SumoTightTextStyle,
                                                fontSize = 12.sp,
                                                lineHeight = 15.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = Color.White
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // Provide right-pane-scoped SumoWindowLayout (railConsumed=true prevents double rail subtraction)
                    val paneScopedLayout = remember(layout, rightPaneWidthDp) {
                        layout.copy(widthDp = rightPaneWidthDp.coerceAtMost(880.dp), railConsumed = true)
                    }
                    CompositionLocalProvider(LocalSumoWindowLayout provides paneScopedLayout) {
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
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Sleek Compact Deep-Indigo Hero Card (heightIn instead of IntrinsicSize.Min prevents vertical clipping at 2.0x)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SumoColors.Indigo),
                        contentAlignment = Alignment.Center
                    ) {
                        val portraitW = if (layout.isTabletOrWide) 92.dp else 80.dp
                        val portraitH = if (layout.isTabletOrWide) 115.dp else 100.dp
                        Row(
                            modifier = Modifier
                                .widthIn(max = 820.dp)
                                .fillMaxWidth()
                                .padding(start = layout.horizontalPadding, end = layout.horizontalPadding, top = 6.dp, bottom = 11.dp)
                                .heightIn(min = portraitH),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LocalSumoImage(
                                db = db,
                                localPath = mainPhoto,
                                contentDescription = cleanShikonaDisplay(loadedProfile.shikona),
                                modifier = Modifier
                                    .width(portraitW)
                                    .height(portraitH)
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(1.5.dp, SumoColors.Gold.copy(alpha = 0.72f), RoundedCornerShape(10.dp))
                                    .let { m -> if (mainPhotoExists && !mainPhoto.isNullOrBlank()) m.clickable { fullscreenPhoto = mainPhoto to (fullProfileShikona ?: cleanShikonaDisplay(loadedProfile.shikona)) } else m },
                                contentScale = ContentScale.Crop,
                                alignment = Alignment.TopCenter,
                                placeholderText = cleanShikonaDisplay(loadedProfile.shikona),
                                maxDecodePx = 640
                            )

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = portraitH),
                                verticalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterVertically)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                        heroRankBadge()
                                    }
                                    heroAgeBadge(Modifier)
                                }
                                if (heroStats.isNotEmpty()) {
                                    HeroStatsBar(
                                        stats = heroStats,
                                        maxColumns = 2,
                                        compact = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                } else {
                                    val fallbackFacts = remember(loadedProfile) {
                                        listOfNotNull(
                                            formatHeyaName(loadedProfile.heyaName, withSuffix = true),
                                            formatBirthplace(loadedProfile.shusshin, compact = true),
                                            cleanPromoRawOrBasho(loadedProfile.debutRaw, loadedProfile.debutBasho)?.let { "初土俵 $it" }
                                        )
                                    }
                                    if (fallbackFacts.isNotEmpty()) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(9.dp))
                                                .background(Color.White.copy(alpha = 0.08f))
                                                .border(0.7.dp, Color.White.copy(alpha = 0.15f), RoundedCornerShape(9.dp))
                                                .padding(horizontal = 10.dp, vertical = 7.dp),
                                            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
                                        ) {
                                            fallbackFacts.take(2).forEachIndexed { idx, line ->
                                                Text(
                                                    text = line,
                                                    style = SumoTightTextStyle,
                                                    fontSize = if (idx == 0) 12.sp else 11.sp,
                                                    lineHeight = 14.5.sp,
                                                    fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (idx == 0) Color.White else Color.White.copy(alpha = 0.78f)
                                                )
                                            }
                                        }
                                    }
                                }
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
    maxColumns: Int,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val fontScale = LocalDensity.current.fontScale
    val statsDamp = denseFontDamp(fontScale, targetMaxScale = 1.12f, minFloor = 0.56f)
    val effectiveCols = if (compact && stats.size == 3) 3 else maxColumns.coerceAtLeast(1)
    val rows = stats.chunked(effectiveCols)
    val isSingleRowCompact = compact && rows.size == 1
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(if (compact) 9.dp else 10.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .border(0.7.dp, Color.White.copy(alpha = 0.15f), RoundedCornerShape(if (compact) 9.dp else 10.dp)),
        verticalArrangement = Arrangement.Center
    ) {
        rows.forEachIndexed { rowIdx, rowItems ->
            if (rowIdx > 0) {
                HorizontalDivider(color = Color.White.copy(alpha = 0.12f), thickness = 0.6.dp)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = when {
                        isSingleRowCompact -> 10.dp
                        compact -> 6.dp
                        else -> 7.dp
                    }),
                verticalAlignment = Alignment.CenterVertically
            ) {
                rowItems.forEachIndexed { idx, (label, value, highlightGold) ->
                    if (idx > 0) {
                        Box(
                            modifier = Modifier
                                .width(0.6.dp)
                                .height(if (compact && rows.size > 1) 18.dp else 24.dp)
                                .background(Color.White.copy(alpha = 0.15f))
                        )
                    }
                    if (compact && rows.size > 1) {
                        if (rowItems.size == 1) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = label,
                                    style = SumoTightTextStyle,
                                    fontSize = (10f * statsDamp).sp,
                                    lineHeight = (12f * statsDamp).sp,
                                    color = Color.White.copy(alpha = 0.68f),
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Text(
                                    text = value,
                                    style = SumoTabularTextStyle,
                                    fontSize = (13f * statsDamp).sp,
                                    lineHeight = (15f * statsDamp).sp,
                                    color = if (highlightGold) SumoColors.Gold else Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        } else {
                            val tightPair = fontScale > 1.08f || (label.length >= 4 && value.length >= 4)
                            val compactLabelSp = ((if (tightPair) 9f else 10f) * statsDamp).sp
                            val compactValueSp = ((if (tightPair) 11.5f else 13f) * statsDamp).sp
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = if (tightPair) 5.dp else 7.dp),
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = label,
                                    style = SumoTightTextStyle,
                                    fontSize = compactLabelSp,
                                    lineHeight = (compactLabelSp.value + 2f).sp,
                                    color = Color.White.copy(alpha = 0.68f),
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = value,
                                    style = SumoTabularTextStyle,
                                    fontSize = compactValueSp,
                                    lineHeight = (compactValueSp.value + 2f).sp,
                                    color = if (highlightGold) SumoColors.Gold else Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = label,
                                style = SumoTightTextStyle,
                                fontSize = (10f * statsDamp).sp,
                                lineHeight = (12f * statsDamp).sp,
                                color = Color.White.copy(alpha = 0.66f),
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false
                            )
                            Text(
                                text = value,
                                style = SumoTabularTextStyle,
                                fontSize = (14f * statsDamp).sp,
                                lineHeight = (16f * statsDamp).sp,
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
}

@Composable
private fun ProfileGalleryImageCard(
    db: SumoDatabase,
    localPath: String,
    caption: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(SumoColors.CardBg)
            .border(0.6.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        LocalSumoImage(
            db = db,
            localPath = localPath,
            contentDescription = caption,
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp)
                .clip(RoundedCornerShape(8.dp)),
            contentScale = ContentScale.Fit,
            maxDecodePx = 640
        )
        Text(
            text = caption,
            style = SumoTightTextStyle,
            fontSize = 11.5.sp,
            lineHeight = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = SumoColors.MutedText,
            textAlign = TextAlign.Center
        )
    }
}

private data class ProfileActionChip(
    val label: String,
    val colors: AwardChipColors,
    val onClick: (() -> Unit)? = null
)

private data class AwardDetailDialogState(
    val title: String,
    val expectedCount: Int,
    val rows: List<BanzukeRow>,
    val isKinboshi: Boolean = false
)

private data class CareerBreakdownEntry(
    val rankLabel: String,
    val recordText: String?,
    val appearances: Int?,
    val basho: Int?,
    val yusho: Int,
    val junYusho: Int,
    val shukun: Int,
    val kanto: Int,
    val gino: Int,
    val kinboshi: Int
)

private class RikishiAwardBuckets(
    val yushoByDiv: Map<Int, List<BanzukeRow>>,
    val playoffTieByDiv: Map<Int, List<BanzukeRow>>,
    val makuuchiDo: List<BanzukeRow>,
    val makuuchiJunOnly: List<BanzukeRow>,
    val makuuchiRunnerUps: List<BanzukeRow>,
    val shukun: List<BanzukeRow>,
    val kanto: List<BanzukeRow>,
    val gino: List<BanzukeRow>,
    val kinboshi: List<BanzukeRow>
)

@Composable
private fun ProfileBasicTab(
    db: SumoDatabase,
    p: RikishiProfile,
    mainPhotoPath: String?,
    banzukeHist: List<BanzukeRow>,
    shikonaStages: List<ShikonaStageStats>,
    questionnaire: List<QuestionnaireItem>,
    related: List<RelatedRikishiItem>,
    onOpenRikishi: (Int) -> Unit,
    onOpenBanzuke: (String) -> Unit,
    onOpenBashoBouts: (String) -> Unit,
    onOpenHeya: (Int) -> Unit,
    onOpenImage: (String, String) -> Unit
) {
    val nav = LocalSumoNavigator.current
    val listState = rememberLazyListState()
    var awardDialog by remember(p.id) { mutableStateOf<AwardDetailDialogState?>(null) }
    val awardBuckets = remember(banzukeHist) {
        val yushoByDiv = HashMap<Int, ArrayList<BanzukeRow>>(6)
        val doByDiv = HashMap<Int, ArrayList<BanzukeRow>>(6)
        val makuuchiJun = ArrayList<BanzukeRow>()
        val makuuchiRunnerUp = ArrayList<BanzukeRow>()
        val shukun = ArrayList<BanzukeRow>()
        val kanto = ArrayList<BanzukeRow>()
        val gino = ArrayList<BanzukeRow>()
        val kinboshi = ArrayList<BanzukeRow>()
        for (row in banzukeHist) {
            val m = row.awardMarks
            if (!m.isNullOrEmpty()) {
                if ('優' in m && row.divisionCode in 1..6 && (row.wins == null || row.losses == null || row.wins > row.losses)) {
                    yushoByDiv.getOrPut(row.divisionCode) { ArrayList() }.add(row)
                }
                if ('同' in m && row.divisionCode in 1..6) {
                    doByDiv.getOrPut(row.divisionCode) { ArrayList() }.add(row)
                    if (row.divisionCode == 1) makuuchiRunnerUp.add(row)
                } else if ('準' in m && row.divisionCode == 1) {
                    makuuchiJun.add(row)
                    makuuchiRunnerUp.add(row)
                }
                if ('殊' in m) shukun.add(row)
                if ('敢' in m) kanto.add(row)
                if ('技' in m) gino.add(row)
            }
            if (row.divisionCode == 1 && row.hoshiStr?.contains('★') == true) {
                kinboshi.add(row)
            }
        }
        RikishiAwardBuckets(
            yushoByDiv = yushoByDiv,
            playoffTieByDiv = doByDiv,
            makuuchiDo = doByDiv[1].orEmpty(),
            makuuchiJunOnly = makuuchiJun,
            makuuchiRunnerUps = makuuchiRunnerUp,
            shukun = shukun,
            kanto = kanto,
            gino = gino,
            kinboshi = kinboshi
        )
    }
    val (yushoWinChips, junYushoChips) = remember(p, awardBuckets) {
        val wins = buildList<ProfileActionChip> {
            // 1) All 優勝 first (幕内 → 十両 → 幕下 → 三段目 → 序二段 → 序ノ口)
            val divYushoPairs = listOf(
                1 to p.yushoMakuuchi,
                2 to p.yushoJuryo,
                3 to p.yushoMakushita,
                4 to p.yushoSandanme,
                5 to p.yushoJonidan,
                6 to p.yushoJonokuchi
            )
            for ((div, cnt) in divYushoPairs) {
                val rows = awardBuckets.yushoByDiv[div].orEmpty()
                val c = maxOf(cnt ?: 0, if (div == 1) rows.size else 0)
                if (c <= 0) continue
                val divName = DivisionNames.nameOf(div)
                add(
                    ProfileActionChip(
                        label = "${divName}優勝 ${c}回",
                        colors = AwardPalette.divisionYusho(div),
                        onClick = if (rows.isNotEmpty()) {
                            {
                                awardDialog = AwardDetailDialogState(
                                    title = "${divName}優勝（全${c}回）",
                                    expectedCount = c,
                                    rows = rows
                                )
                            }
                        } else null
                    )
                )
            }
        }
        val runnerUps = buildList<ProfileActionChip> {
            // 2) Then 幕内準優勝 (distinguishing 同点 vs 次点) & 十両以下準優勝（同点）
            val junTotal = maxOf(p.junYushoMakuuchi ?: 0, awardBuckets.makuuchiRunnerUps.size)
            if (junTotal > 0) {
                val doCnt = awardBuckets.makuuchiDo.size
                val junCnt = awardBuckets.makuuchiJunOnly.size
                val sub = if (doCnt + junCnt == junTotal) formatJunYushoSubLabel(doCnt, junCnt) else null
                val chipLabel = if (sub != null) "幕内準優勝 ${junTotal}回（$sub）" else "幕内準優勝 ${junTotal}回"
                val rows = awardBuckets.makuuchiRunnerUps
                add(
                    ProfileActionChip(
                        label = chipLabel,
                        colors = AwardPalette.divisionJunYusho(1),
                        onClick = if (rows.isNotEmpty()) {
                            {
                                awardDialog = AwardDetailDialogState(
                                    title = chipLabel,
                                    expectedCount = junTotal,
                                    rows = rows
                                )
                            }
                        } else null
                    )
                )
            }
            for (div in 2..6) {
                val rows = awardBuckets.playoffTieByDiv[div].orEmpty()
                if (rows.isNotEmpty()) {
                    val divName = DivisionNames.nameOf(div)
                    val sub = formatJunYushoSubLabel(rows.size, 0)
                    val chipLabel = if (sub != null) "${divName}準優勝 ${rows.size}回（$sub）" else "${divName}準優勝 ${rows.size}回"
                    add(
                        ProfileActionChip(
                            label = chipLabel,
                            colors = AwardPalette.divisionJunYusho(div),
                            onClick = {
                                awardDialog = AwardDetailDialogState(
                                    title = chipLabel,
                                    expectedCount = rows.size,
                                    rows = rows
                                )
                            }
                        )
                    )
                }
            }
        }
        wins to runnerUps
    }
    val prizeChips = remember(p, awardBuckets) {
        buildList<ProfileActionChip> {
            val shukunCnt = maxOf(p.shukunCount ?: 0, awardBuckets.shukun.size)
            if (shukunCnt > 0) {
                add(
                    ProfileActionChip(
                        label = "殊勲賞 ${shukunCnt}回",
                        colors = AwardPalette.SHUKUN,
                        onClick = if (awardBuckets.shukun.isNotEmpty()) {
                            {
                                awardDialog = AwardDetailDialogState(
                                    title = "殊勲賞（全${shukunCnt}回）",
                                    expectedCount = shukunCnt,
                                    rows = awardBuckets.shukun
                                )
                            }
                        } else null
                    )
                )
            }
            val kantoCnt = maxOf(p.kantoCount ?: 0, awardBuckets.kanto.size)
            if (kantoCnt > 0) {
                add(
                    ProfileActionChip(
                        label = "敢闘賞 ${kantoCnt}回",
                        colors = AwardPalette.KANTO,
                        onClick = if (awardBuckets.kanto.isNotEmpty()) {
                            {
                                awardDialog = AwardDetailDialogState(
                                    title = "敢闘賞（全${kantoCnt}回）",
                                    expectedCount = kantoCnt,
                                    rows = awardBuckets.kanto
                                )
                            }
                        } else null
                    )
                )
            }
            val ginoCnt = maxOf(p.ginoCount ?: 0, awardBuckets.gino.size)
            if (ginoCnt > 0) {
                add(
                    ProfileActionChip(
                        label = "技能賞 ${ginoCnt}回",
                        colors = AwardPalette.GINO,
                        onClick = if (awardBuckets.gino.isNotEmpty()) {
                            {
                                awardDialog = AwardDetailDialogState(
                                    title = "技能賞（全${ginoCnt}回）",
                                    expectedCount = ginoCnt,
                                    rows = awardBuckets.gino
                                )
                            }
                        } else null
                    )
                )
            }
            val kbRecorded = awardBuckets.kinboshi.sumOf { row -> row.hoshiStr?.count { it == '★' } ?: 0 }
            val kbCnt = maxOf(p.kinboshiCount ?: 0, kbRecorded)
            if (kbCnt > 0) {
                add(
                    ProfileActionChip(
                        label = "金星 ${kbCnt}個",
                        colors = AwardPalette.KINBOSHI,
                        onClick = if (awardBuckets.kinboshi.isNotEmpty()) {
                            {
                                awardDialog = AwardDetailDialogState(
                                    title = "金星獲得場所（全${kbCnt}個）",
                                    expectedCount = kbCnt,
                                    rows = awardBuckets.kinboshi,
                                    isKinboshi = true
                                )
                            }
                        } else null
                    )
                )
            }
        }
    }
    val hasClickableAward = yushoWinChips.any { it.onClick != null } ||
        junYushoChips.any { it.onClick != null } ||
        prizeChips.any { it.onClick != null }
    val breakdowns = remember(p.sumodbCareerBreakdownJson) {
        val out = ArrayList<CareerBreakdownEntry>()
        p.sumodbCareerBreakdownJson?.let { raw ->
            try {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    // 生涯戦歴 and 幕内戦歴 are already rendered directly above in 生涯成績・各賞 with fresh live totals
                    if (k == "生涯戦歴" || k == "幕内戦歴") continue
                    val sub = obj.optJSONObject(k) ?: continue
                    val rawStr = sub.optString("raw", "")
                    if (rawStr.isBlank()) continue
                    val shortKey = k.removeSuffix("戦歴").ifBlank { k }
                    val w = if (sub.has("wins") && !sub.isNull("wins")) sub.optInt("wins") else null
                    val l = if (sub.has("losses") && !sub.isNull("losses")) sub.optInt("losses") else null
                    val abs = sub.optInt("absences", 0)
                    val dr = sub.optInt("draws", 0)
                    val az = sub.optInt("azukari", 0)
                    val nc = sub.optInt("no_contest", 0)
                    val recText = if (w != null && l != null) {
                        buildString {
                            append("${w}勝${l}敗")
                            if (abs > 0) append("${abs}休")
                            if (dr > 0) append("${dr}分")
                            if (az > 0) append("${az}預")
                            if (nc > 0) append("${nc}無")
                        }
                    } else null
                    val app = if (sub.has("appearances") && !sub.isNull("appearances")) sub.optInt("appearances") else null
                    val basho = if (sub.has("basho") && !sub.isNull("basho")) sub.optInt("basho") else null
                    out.add(
                        CareerBreakdownEntry(
                            rankLabel = shortKey,
                            recordText = recText,
                            appearances = app,
                            basho = basho,
                            yusho = sub.optInt("yusho", 0),
                            junYusho = sub.optInt("jun_yusho", 0),
                            shukun = sub.optInt("shukun", 0),
                            kanto = sub.optInt("kanto", 0),
                            gino = sub.optInt("gino", 0),
                            kinboshi = sub.optInt("kinboshi", 0)
                        )
                    )
                }
            } catch (_: Exception) {
            }
        }
        out
    }
    val bdHasAnyAward = remember(breakdowns) {
        breakdowns.any { it.yusho > 0 || it.junYusho > 0 || it.shukun > 0 || it.kanto > 0 || it.gino > 0 || it.kinboshi > 0 }
    }
    val bdMaxRecUnits = remember(breakdowns) {
        breakdowns.maxOfOrNull { entry ->
            entry.recordText?.sumOf { if (it.isDigit()) 62 else 108 } ?: 0
        } ?: 0
    }
    val deathDate = remember(p.sumodbExtraFieldsJson) {
        p.sumodbExtraFieldsJson?.let { raw ->
            try { JSONObject(raw).optString("没年月日", "").ifBlank { null } } catch (_: Exception) { null }
        }
    }
    val galleryReloadTick = LocalImageReloadTick.current
    val sumodbPath = p.sumodbPhotoLocalPath?.takeIf { it.isNotBlank() }
    val tegataPath = p.tegataLocalPath?.takeIf { it.isNotBlank() }
    val hasExtraHistPhoto = remember(sumodbPath, mainPhotoPath, galleryReloadTick) {
        sumodbPath != null && sumodbPath != mainPhotoPath && (db.hasImageSync(sumodbPath) || !db.isImageFileCached(sumodbPath))
    }
    val hasTegata = remember(tegataPath, galleryReloadTick) {
        tegataPath != null && (db.hasImageSync(tegataPath) || !db.isImageFileCached(tegataPath))
    }
    val tokuiTokens = remember(p.tokuiwaza) {
        p.tokuiwaza?.trim()?.ifBlank { null }
            ?.split(TOKUIWAZA_SPLIT_REGEX)
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()
    }

    val displayFullShikona = remember(p.shikona, p.shikonaHistorySumodb) {
        resolveFullProfileShikona(p.shikona, p.shikonaHistorySumodb)
    }
    val basicLayout = LocalSumoWindowLayout.current
    val basicHPad = basicLayout.horizontalPadding
    val relatedCols = if (basicLayout.contentWidthDp >= 620.dp) 2 else 1
    val basicFontScale = LocalDensity.current.fontScale
    val stageDamp = denseFontDamp(basicFontScale, targetMaxScale = 1.22f, minFloor = 0.60f)
    val relatedGroups = remember(related, p.heyaName) {
        if (related.isEmpty()) emptyList()
        else {
            val orderMap = mapOf("same_heya" to 0, "same_shusshin" to 1, "same_birth_year" to 2, "other" to 3)
            related
                .groupBy { classifyRelatedType(it.relationType, it.sectionTitle) }
                .entries
                .sortedBy { orderMap[it.key] ?: 9 }
                .map { (typeKey, groupItems) ->
                    val rawTitle = groupItems.firstOrNull()?.sectionTitle?.trim().orEmpty()
                    val cleanTitle = rawTitle.removeSuffix("の他の力士").trim()
                    when (typeKey) {
                        "same_heya" -> {
                            val heyaDisp = formatHeyaName(p.heyaName, withSuffix = true)
                            RelatedRikishiGroup(
                                canonicalType = typeKey,
                                badgeLabel = "同部屋",
                                heading = if (!heyaDisp.isNullOrBlank()) "${heyaDisp}の主な力士" else rawTitle.ifBlank { "同じ部屋の主な力士" },
                                items = groupItems
                            )
                        }
                        "same_shusshin" -> RelatedRikishiGroup(
                            canonicalType = typeKey,
                            badgeLabel = "同郷",
                            heading = cleanTitle.ifBlank { "同じ出身の力士" },
                            items = groupItems
                        )
                        "same_birth_year" -> RelatedRikishiGroup(
                            canonicalType = typeKey,
                            badgeLabel = "同年生",
                            heading = cleanTitle.ifBlank { "同じ年生まれの力士" },
                            items = groupItems
                        )
                        else -> RelatedRikishiGroup(
                            canonicalType = typeKey,
                            badgeLabel = "関連",
                            heading = cleanTitle.ifBlank { "その他の関連力士" },
                            items = groupItems
                        )
                    }
                }
        }
    }
    val relatedGroupRows = remember(relatedGroups, relatedCols) {
        relatedGroups.map { g -> g to g.items.chunked(relatedCols) }
    }

    val captureTarget = rememberLazyCaptureTarget(
        listState = listState,
        title = "${displayFullShikona}_基本情報",
        alwaysFull = true
    )

    val nonBlankAnswers = remember(questionnaire) { questionnaire.filter { it.answer.isNotBlank() } }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().captureViewport(captureTarget)) {
            item { SectionBanner("基本プロフィール", horizontalPadding = basicHPad) }
            item {
                val cleanKana = remember(p.shikonaKana) { cleanShikonaDisplay(p.shikonaKana).ifBlank { null } }
                val cleanShikona = displayFullShikona.ifBlank { null }
                val mergedRealName = remember(p.realName, p.realNameSumodb, p.shikona, p.shikonaKana) {
                    val offRn = p.realName?.trim()?.ifBlank { null }
                    val sdbRn = p.realNameSumodb?.trim()?.ifBlank { null }
                    val sdbHasTransition = sdbRn != null && sdbRn.contains("→")
                    val offNorm = offRn?.let { SumoDatabase.normalizeQueryToken(it) }
                    val shNorm = SumoDatabase.normalizeQueryToken(cleanShikonaDisplay(p.shikona))
                    val kanaNorm = SumoDatabase.normalizeQueryToken(cleanShikonaDisplay(p.shikonaKana))
                    val offIsPlaceholderShikona = offNorm != null && (offNorm == shNorm || (kanaNorm.isNotEmpty() && offNorm == kanaNorm))
                    when {
                        sdbHasTransition -> sdbRn
                        offRn == null -> sdbRn
                        offIsPlaceholderShikona && sdbRn != null -> sdbRn
                        else -> offRn
                    }
                }
                val birthLabel = remember(p.birthDateRaw, p.birthDate) { formatBirthDateJp(p.birthDateRaw, p.birthDate) }
                val formattedShusshin = remember(p.shusshin) { formatBirthplace(p.shusshin) }
                val bpKey = remember(formattedShusshin) { extractBirthplaceFilterKey(formattedShusshin) }
                val hwText = remember(p.heightCm, p.weightKg) {
                    val h = p.heightCm?.takeIf { it > 0.0 }
                    val w = p.weightKg?.takeIf { it > 0.0 }
                    buildString {
                        h?.let { append(String.format(Locale.US, "%.1fcm", it)) }
                        if (h != null && w != null) append(" ／ ")
                        w?.let { append(String.format(Locale.US, "%.1fkg", it)) }
                    }.ifBlank { null }
                }
                val dataRevision = LocalDataRevision.current
                val kimMapRev by db.kimariteCacheVersion.collectAsState()
                if (tokuiTokens.isNotEmpty()) {
                    LaunchedEffect(dataRevision, kimMapRev) {
                        if (db.peekKimariteIdxSync("寄り切り") == null) {
                            withContext(Dispatchers.IO) { db.resolveKimariteIdxSync("寄り切り") }
                        }
                    }
                }
                val tokuiChips = remember(tokuiTokens, nav, kimMapRev) {
                    tokuiTokens.map { tok ->
                        val hasKim = db.peekKimariteIdxSync(tok) != null
                        ProfileActionChip(
                            label = tok,
                            colors = if (hasKim) AwardPalette.TOKUI_LINK else AwardPalette.TOKUI_NEUTRAL,
                            onClick = if (hasKim) ({ nav.openKimariteByName(tok) }) else null
                        )
                    }
                }
                val displayShikonaHistory = remember(p.shikonaHistory, p.shikonaHistorySumodb, displayFullShikona, shikonaStages) {
                    formatArrowChainNoSplit(chooseBestShikonaHistoryDisplay(p.shikonaHistory, p.shikonaHistorySumodb, displayFullShikona, shikonaStages))
                }
                val displayToshiyoriHistory = remember(p.toshiyoriHistory) {
                    formatArrowChainNoSplit(p.toshiyoriHistory)
                }

                // Render all Basic Profile entries as ONE cohesive grouped inset surface
                val basicRows = buildList<@Composable (GroupedRowPosition) -> Unit> {
                    val shikonaVal = listOfNotNull(cleanShikona, cleanKana?.let { "（$it）" }).joinToString(" ").ifBlank { null }
                    if (shikonaVal != null) add { pos -> InfoKeyValueRow("四股名", shikonaVal, outerHorizontalPadding = basicHPad, position = pos) }
                    formatArrowChainNoSplit(mergedRealName)?.takeIf { it.isNotBlank() }?.let { rn ->
                        add { pos -> InfoKeyValueRow("本名", rn, outerHorizontalPadding = basicHPad, position = pos) }
                    }
                    birthLabel?.takeIf { it.isNotBlank() }?.let { b ->
                        add { pos -> InfoKeyValueRow("生年月日", b, outerHorizontalPadding = basicHPad, position = pos) }
                    }
                    deathDate?.takeIf { it.isNotBlank() }?.let { d ->
                        add { pos -> InfoKeyValueRow("没年月日", d, outerHorizontalPadding = basicHPad, position = pos) }
                    }
                    formatArrowChainNoSplit(formattedShusshin)?.takeIf { it.isNotBlank() }?.let { bp ->
                        add { pos ->
                            InfoKeyValueRow(
                                "出身地",
                                bp,
                                onClick = bpKey?.let { key -> { nav.openSearchFiltered(null, key, null, null) } },
                                outerHorizontalPadding = basicHPad,
                                position = pos
                            )
                        }
                    }
                    p.university?.takeIf { it.isNotBlank() }?.let { uni ->
                        add { pos ->
                            InfoKeyValueRow(
                                "出身大学",
                                uni,
                                onClick = { nav.openSearchFiltered(null, null, null, uni) },
                                outerHorizontalPadding = basicHPad,
                                position = pos
                            )
                        }
                    }
                    formatArrowChainNoSplit(formatHeyaName(p.heyaName, withSuffix = false))?.takeIf { it.isNotBlank() }?.let { hDisp ->
                        add { pos ->
                            InfoKeyValueRow(
                                "所属部屋",
                                hDisp,
                                onClick = when {
                                    p.heyaId != null -> { { onOpenHeya(p.heyaId) } }
                                    !p.heyaName.isNullOrBlank() -> { { nav.openHeyaByName(p.heyaName) } }
                                    else -> null
                                },
                                outerHorizontalPadding = basicHPad,
                                position = pos
                            )
                        }
                    }
                    hwText?.let { hw ->
                        add { pos -> InfoKeyValueRow("身長・体重", hw, outerHorizontalPadding = basicHPad, position = pos) }
                    }
                    if (tokuiChips.isNotEmpty()) {
                        add { pos ->
                            ProfileActionChipRow(
                                label = "得意技",
                                chips = tokuiChips,
                                columns = 3,
                                outerHorizontalPadding = basicHPad,
                                position = pos
                            )
                        }
                    }
                    displayShikonaHistory?.takeIf { it.isNotBlank() }?.let { sh ->
                        add { pos -> InfoKeyValueRow("改名歴", sh, outerHorizontalPadding = basicHPad, position = pos) }
                    }
                    displayToshiyoriHistory?.takeIf { it.isNotBlank() }?.let { th ->
                        add { pos -> InfoKeyValueRow("年寄名跡", th, outerHorizontalPadding = basicHPad, position = pos) }
                    }
                }
                basicRows.forEachIndexed { idx, row ->
                    row(groupedRowPosition(idx, basicRows.size))
                }
            }

            item(key = "sec_promo", contentType = "banner") { SectionBanner("昇進・番付履歴", "場所タップで番付へ", horizontalPadding = basicHPad) }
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
                val isBasicActive = !p.isRetired && !p.currentRank.isNullOrBlank()
                val promoEntries = buildList<Triple<String, String, (() -> Unit)?>> {
                    formatProfileHighestRankDisplay(p)?.takeIf { it.isNotBlank() }?.let { add(Triple("最高位", it, null)) }
                    cleanPromoRawOrBasho(p.debutRaw, p.debutBasho)?.takeIf { it.isNotBlank() }?.let { add(Triple("初土俵", it, promoBids[0]?.let { bid -> { onOpenBanzuke(bid) } })) }
                    p.shinJuryoRaw?.takeIf { it.isNotBlank() }?.let { add(Triple("新十両", it, promoBids[1]?.let { bid -> { onOpenBanzuke(bid) } })) }
                    p.shinNyumakuRaw?.takeIf { it.isNotBlank() }?.let { add(Triple("新入幕", it, promoBids[2]?.let { bid -> { onOpenBanzuke(bid) } })) }
                    p.shinSanyakuRaw?.takeIf { it.isNotBlank() }?.let { add(Triple("新三役", it, promoBids[3]?.let { bid -> { onOpenBanzuke(bid) } })) }
                    p.ozekiPromoRaw?.takeIf { it.isNotBlank() }?.let { add(Triple("大関昇進", it, promoBids[4]?.let { bid -> { onOpenBanzuke(bid) } })) }
                    p.yokozunaPromoRaw?.takeIf { it.isNotBlank() }?.let { add(Triple("横綱昇進", it, promoBids[5]?.let { bid -> { onOpenBanzuke(bid) } })) }
                    if (!isBasicActive) {
                        cleanPromoRawOrBasho(p.intaiRaw, p.intaiBasho)?.takeIf { it.isNotBlank() }?.let { add(Triple("引退・最終", it, promoBids[6]?.let { bid -> { onOpenBanzuke(bid) } })) }
                    }
                }
                promoEntries.forEachIndexed { idx, (k, v, click) ->
                    InfoKeyValueRow(
                        key = k,
                        value = v,
                        onClick = click,
                        outerHorizontalPadding = basicHPad,
                        position = groupedRowPosition(idx, promoEntries.size)
                    )
                }
            }

            item { SectionBanner("生涯成績", if (hasClickableAward) "タップで詳細" else null, horizontalPadding = basicHPad) }
            item {
                val careerRec = remember(p.careerRecordRaw) { formatRecordLineNoSplit(p.careerRecordRaw) }
                val makuRec = remember(p.makuuchiRecordRaw) { formatRecordLineNoSplit(p.makuuchiRecordRaw) }
                val winRateSummary = remember(p.careerWinRate, p.makuuchiWinRate, p.makuuchiWins, p.makuuchiLosses) {
                    val parts = ArrayList<String>(2)
                    p.careerWinRate?.let { parts.add("通算 ${String.format(Locale.US, "%.1f%%", it)}") }
                    if (((p.makuuchiWins ?: 0) + (p.makuuchiLosses ?: 0)) > 0) {
                        p.makuuchiWinRate?.let { parts.add("幕内 ${String.format(Locale.US, "%.1f%%", it)}") }
                    }
                    parts.joinToString(" ／ ").ifBlank { null }
                }
                val streakSummary = remember(p.maxConsecutiveBouts, p.maxMakuuchiConsecutiveBouts) {
                    val allStreak = p.maxConsecutiveBouts?.takeIf { it > 0 }
                    val makuStreak = p.maxMakuuchiConsecutiveBouts?.takeIf { it > 0 }
                    val parts = ArrayList<String>(2)
                    allStreak?.let { parts.add("通算 ${String.format(Locale.US, "%,d", it)}回") }
                    makuStreak?.let { parts.add("幕内 ${String.format(Locale.US, "%,d", it)}回") }
                    parts.joinToString(" ／ ").ifBlank { null }
                }
                val careerRows = buildList<@Composable (GroupedRowPosition) -> Unit> {
                    careerRec?.takeIf { it.isNotBlank() }?.let { add { pos -> InfoKeyValueRow("生涯戦歴", it, outerHorizontalPadding = basicHPad, position = pos) } }
                    makuRec?.takeIf { it.isNotBlank() }?.let { add { pos -> InfoKeyValueRow("幕内戦歴", it, outerHorizontalPadding = basicHPad, position = pos) } }
                    winRateSummary?.let { add { pos -> InfoKeyValueRow("勝率", it, outerHorizontalPadding = basicHPad, position = pos) } }
                    streakSummary?.let { add { pos -> InfoKeyValueRow("連続出場", it, outerHorizontalPadding = basicHPad, position = pos) } }
                    if (yushoWinChips.isNotEmpty() || junYushoChips.isNotEmpty()) {
                        add { pos ->
                            ProfileActionChipRow(
                                label = "優勝・準優勝",
                                chips = yushoWinChips,
                                secondaryChips = junYushoChips,
                                columns = 1,
                                outerHorizontalPadding = basicHPad,
                                position = pos
                            )
                        }
                    } else {
                        add { pos -> InfoKeyValueRow("優勝・準優勝", "なし", outerHorizontalPadding = basicHPad, position = pos) }
                    }
                    if (prizeChips.isNotEmpty()) {
                        add { pos ->
                            ProfileActionChipRow(
                                label = "三賞・金星",
                                chips = prizeChips,
                                columns = 2,
                                outerHorizontalPadding = basicHPad,
                                position = pos
                            )
                        }
                    } else {
                        add { pos -> InfoKeyValueRow("三賞・金星", "なし", outerHorizontalPadding = basicHPad, position = pos) }
                    }
                }
                careerRows.forEachIndexed { idx, row ->
                    row(groupedRowPosition(idx, careerRows.size))
                }
            }

            if (shikonaStages.size >= 2) {
                val stageNameColW = run {
                    val maxUnits = shikonaStages.maxOfOrNull { st ->
                        st.shikona.sumOf { ch -> if (ch.code < 128) 6 else 10 }
                    } ?: 36
                    val effScale = (basicFontScale * stageDamp).coerceIn(1f, 1.18f)
                    ((maxUnits * 1.42f + 4f).coerceIn(54f, 96f) * effScale).dp
                }
                item(key = "sec_shikona_stages") {
                    SectionBanner("四股名別戦績", "全${shikonaStages.size}期・番付へ", horizontalPadding = basicHPad)
                }
                itemsIndexed(shikonaStages, key = { idx, st -> "stage_${idx}_${st.startBashoId}" }) { idx, st ->
                    val isKachi = st.wins > st.losses
                    val stackStageRightBelow = basicFontScale >= 1.35f && basicLayout.contentWidthDp < 380.dp
                    val yushoText = when {
                        st.makuuchiYushoCount > 0 && st.lowerYushoCount > 0 ->
                            "幕内優勝${st.makuuchiYushoCount}・他${st.lowerYushoCount}回"
                        st.makuuchiYushoCount > 0 ->
                            "幕内優勝${st.makuuchiYushoCount}回"
                        st.lowerYushoCount > 0 ->
                            "各段優勝${st.lowerYushoCount}回"
                        else -> null
                    }
                    GroupedRowSurface(
                        position = groupedRowPosition(idx, shikonaStages.size),
                        horizontalOuterPadding = basicHPad,
                        onClick = { onOpenBanzuke(st.startBashoId) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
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
                                    style = SumoTabularTextStyle,
                                    fontSize = (11f * stageDamp).sp,
                                    lineHeight = (12f * stageDamp).sp,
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
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = st.shikona,
                                        style = SumoTightTextStyle,
                                        fontSize = (13.5f * stageDamp).sp,
                                        lineHeight = (16.5f * stageDamp).sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = SumoColors.Heading,
                                        modifier = if (st.highestRankLabel.isNotBlank()) Modifier.width(stageNameColW) else Modifier.weight(1f)
                                    )
                                    if (st.highestRankLabel.isNotBlank()) {
                                        Text(
                                            text = "最高 ${st.highestRankLabel}",
                                            style = SumoTightTextStyle,
                                            fontSize = (10.5f * stageDamp).sp,
                                            lineHeight = (13f * stageDamp).sp,
                                            fontWeight = FontWeight.Medium,
                                            color = SumoColors.IndigoMid,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                                Text(
                                    text = st.periodLabel,
                                    style = SumoTabularTextStyle,
                                    fontSize = (10.5f * stageDamp).sp,
                                    lineHeight = (14f * stageDamp).sp,
                                    color = SumoColors.MutedText
                                )
                                if (stackStageRightBelow) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = st.recordSummary,
                                            style = SumoTabularTextStyle,
                                            fontSize = (12f * stageDamp).sp,
                                            lineHeight = (14.5f * stageDamp).sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = if (isKachi) SumoColors.AwardGold else SumoColors.Indigo
                                        )
                                        if (yushoText != null) {
                                            Text(
                                                text = yushoText,
                                                style = SumoTabularTextStyle,
                                                fontSize = (10f * stageDamp).sp,
                                                lineHeight = (12.5f * stageDamp).sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (st.makuuchiYushoCount > 0) SumoColors.AwardGold else SumoColors.Indigo
                                            )
                                        }
                                    }
                                }
                            }
                            if (!stackStageRightBelow) {
                                Column(
                                    horizontalAlignment = Alignment.End,
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = st.recordSummary,
                                        style = SumoTabularTextStyle,
                                        fontSize = (12f * stageDamp).sp,
                                        lineHeight = (14.5f * stageDamp).sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = if (isKachi) SumoColors.AwardGold else SumoColors.Indigo,
                                        textAlign = TextAlign.End
                                    )
                                    if (yushoText != null) {
                                        Text(
                                            text = yushoText,
                                            style = SumoTabularTextStyle,
                                            fontSize = (9.5f * stageDamp).sp,
                                            lineHeight = (12f * stageDamp).sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (st.makuuchiYushoCount > 0) SumoColors.AwardGold else SumoColors.Indigo,
                                            textAlign = TextAlign.End
                                        )
                                    }
                                }
                            }
                            ChevronGlyph(isLeft = false, color = SumoColors.MutedText.copy(alpha = 0.65f), size = 10.5.dp)
                        }
                    }
                }
            }

            if (breakdowns.isNotEmpty()) {
                val bdColScale = basicFontScale.coerceIn(1f, 1.16f)
                val bdDamp = denseFontDamp(basicFontScale, targetMaxScale = 1.16f, minFloor = 0.58f)
                val bdRankColW = (42f * bdColScale).dp
                val bdMetaColW = (50f * bdColScale).dp
                val bdRecBaseW = ((bdMaxRecUnits / 100f) * 11.5f + 8f).coerceIn(64f, 118f)
                val bdRecColW = (bdRecBaseW * bdColScale).dp
                item { SectionBanner("階級別戦歴", horizontalPadding = basicHPad) }
                item(key = "bd_header") {
                    GroupedRowSurface(
                        position = GroupedRowPosition.First,
                        horizontalOuterPadding = basicHPad,
                        backgroundColor = SumoColors.SurfaceSubtle,
                        dividerColor = SumoColors.TableBorder,
                        dividerStartPadding = 0.dp,
                        dividerEndPadding = 0.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = "階級",
                                style = SumoTightTextStyle,
                                fontSize = (10.5f * bdDamp).sp,
                                lineHeight = (13f * bdDamp).sp,
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.MutedText,
                                modifier = Modifier.width(bdRankColW)
                            )
                            Text(
                                text = "戦績",
                                style = SumoTightTextStyle,
                                fontSize = (10.5f * bdDamp).sp,
                                lineHeight = (13f * bdDamp).sp,
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.MutedText,
                                modifier = if (bdHasAnyAward) Modifier.width(bdRecColW) else Modifier.weight(1f)
                            )
                            if (bdHasAnyAward) {
                                Text(
                                    text = "特記",
                                    style = SumoTightTextStyle,
                                    fontSize = (10.5f * bdDamp).sp,
                                    lineHeight = (13f * bdDamp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.MutedText,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Text(
                                text = "場所/出",
                                style = SumoTightTextStyle,
                                fontSize = (10.5f * bdDamp).sp,
                                lineHeight = (13f * bdDamp).sp,
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.MutedText,
                                textAlign = TextAlign.End,
                                modifier = Modifier.width(bdMetaColW)
                            )
                        }
                    }
                }
                itemsIndexed(breakdowns, key = { idx, entry -> "bd_${idx}_${entry.rankLabel}" }) { idx, entry ->
                    val bdDivCode = when (entry.rankLabel) {
                        "横綱", "大関", "関脇", "小結", "前頭" -> 1
                        "十両" -> 2
                        "幕下" -> 3
                        "三段目" -> 4
                        "序二段" -> 5
                        "序ノ口" -> 6
                        else -> 0
                    }
                    val awards = remember(entry, bdDivCode) {
                        buildList<Pair<String, AwardChipColors>> {
                            if (entry.yusho > 0) add("優${entry.yusho}" to AwardPalette.divisionYusho(bdDivCode))
                            if (entry.junYusho > 0) add("準${entry.junYusho}" to AwardPalette.divisionJunYusho(bdDivCode))
                            if (entry.shukun > 0) add("殊${entry.shukun}" to AwardPalette.SHUKUN)
                            if (entry.kanto > 0) add("敢${entry.kanto}" to AwardPalette.KANTO)
                            if (entry.gino > 0) add("技${entry.gino}" to AwardPalette.GINO)
                            if (entry.kinboshi > 0) add("金${entry.kinboshi}" to AwardPalette.KINBOSHI)
                        }
                    }
                    val rankColor = when (entry.rankLabel) {
                        "横綱" -> SumoColors.AwardGold
                        "大関", "関脇", "小結" -> SumoColors.IndigoMid
                        "前相撲", "番付外", "新序", "協会外" -> SumoColors.MutedText
                        else -> SumoColors.Heading
                    }
                    val recDisplay = remember(entry.recordText) {
                        entry.recordText?.let(::formatRecordLineNoSplit)
                    }
                    GroupedRowSurface(
                        position = if (idx == breakdowns.lastIndex) GroupedRowPosition.Last else GroupedRowPosition.Middle,
                        horizontalOuterPadding = basicHPad,
                        dividerStartPadding = 10.dp,
                        dividerEndPadding = 10.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = entry.rankLabel,
                                style = SumoTightTextStyle,
                                fontSize = (11.5f * bdDamp).sp,
                                lineHeight = (14.5f * bdDamp).sp,
                                fontWeight = FontWeight.Bold,
                                color = rankColor,
                                modifier = Modifier.width(bdRankColW)
                            )
                            Text(
                                text = recDisplay ?: "—",
                                style = SumoTabularTextStyle,
                                fontSize = (11.5f * bdDamp).sp,
                                lineHeight = (14.5f * bdDamp).sp,
                                fontWeight = if (recDisplay != null) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (recDisplay != null) SumoColors.Heading else SumoColors.MutedText.copy(alpha = 0.55f),
                                modifier = if (bdHasAnyAward) Modifier.width(bdRecColW) else Modifier.weight(1f)
                            )
                            if (bdHasAnyAward) {
                                FlowRow(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(3.5.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically
                                ) {
                                    awards.forEach { (txt, pal) ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(pal.bg)
                                                .let { m -> if (pal.border != null) m.border(0.7.dp, pal.border, RoundedCornerShape(4.dp)) else m }
                                                .padding(horizontal = 4.5.dp, vertical = 1.5.dp)
                                        ) {
                                            Text(
                                                text = txt,
                                                style = SumoTabularTextStyle,
                                                fontSize = (10f * bdDamp).sp,
                                                lineHeight = (12f * bdDamp).sp,
                                                fontWeight = FontWeight.Bold,
                                                color = pal.fg
                                            )
                                        }
                                    }
                                }
                            }
                            Column(
                                modifier = Modifier.width(bdMetaColW),
                                horizontalAlignment = Alignment.End,
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                Text(
                                    text = entry.basho?.let { "${it}場所" } ?: "—",
                                    style = SumoTabularTextStyle,
                                    fontSize = (11f * bdDamp).sp,
                                    lineHeight = (13.5f * bdDamp).sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SumoColors.TextSecondary,
                                    textAlign = TextAlign.End
                                )
                                if (entry.appearances != null) {
                                    Text(
                                        text = "${entry.appearances}出",
                                        style = SumoTabularTextStyle,
                                        fontSize = (9.5f * bdDamp).sp,
                                        lineHeight = (11.5f * bdDamp).sp,
                                        fontWeight = FontWeight.Normal,
                                        color = SumoColors.MutedText,
                                        textAlign = TextAlign.End
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (hasExtraHistPhoto || hasTegata) {
                val galleryTitle = when {
                    hasExtraHistPhoto && hasTegata -> "写真・手形アーカイブ"
                    hasTegata -> "手形"
                    else -> "歴史写真アーカイブ"
                }
                item { SectionBanner(galleryTitle, "タップで拡大", horizontalPadding = basicHPad) }
                item {
                    val cleanName = displayFullShikona.ifBlank { cleanShikonaDisplay(p.shikona) }
                    if (hasExtraHistPhoto && hasTegata) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = basicHPad),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ProfileGalleryImageCard(
                                db = db,
                                localPath = sumodbPath!!,
                                caption = "歴史写真",
                                modifier = Modifier.weight(1f)
                            ) {
                                onOpenImage(sumodbPath, "${cleanName}（歴史写真）")
                            }
                            ProfileGalleryImageCard(
                                db = db,
                                localPath = tegataPath!!,
                                caption = "手形",
                                modifier = Modifier.weight(1f)
                            ) {
                                onOpenImage(tegataPath, "${cleanName} 手形")
                            }
                        }
                    } else {
                        val imgPath = if (hasTegata) tegataPath!! else sumodbPath!!
                        val caption = if (hasTegata) "手形" else "歴史写真"
                        val title = if (hasTegata) "${cleanName} 手形" else "${cleanName}（歴史写真）"
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = basicHPad),
                            contentAlignment = Alignment.Center
                        ) {
                            ProfileGalleryImageCard(
                                db = db,
                                localPath = imgPath,
                                caption = caption,
                                modifier = Modifier
                                    .widthIn(max = 320.dp)
                                    .fillMaxWidth()
                            ) {
                                onOpenImage(imgPath, title)
                            }
                        }
                    }
                }
            }

            if (nonBlankAnswers.isNotEmpty()) {
                item { SectionBanner("力士アンケート（協会公式）", horizontalPadding = basicHPad) }
                itemsIndexed(nonBlankAnswers, key = { idx, q -> "q_${q.sortOrder}_$idx" }) { idx, q ->
                    GroupedRowSurface(
                        position = groupedRowPosition(idx, nonBlankAnswers.size),
                        horizontalOuterPadding = basicHPad
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = q.question,
                                style = SumoTightTextStyle,
                                fontSize = 11.5.sp,
                                lineHeight = 15.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = SumoColors.MutedText
                            )
                            Text(
                                text = q.answer,
                                style = SumoTightTextStyle,
                                fontSize = 13.sp,
                                lineHeight = 18.5.sp,
                                fontWeight = FontWeight.Normal,
                                color = SumoColors.Heading
                            )
                        }
                    }
                }
            }

            if (relatedGroupRows.isNotEmpty()) {
                item(key = "rel_main_hdr") {
                    val distinctCount = remember(related) { related.mapTo(HashSet(related.size)) { it.targetNskId }.size }
                    val trailingText = if (relatedGroups.size > 1) {
                        "${relatedGroups.size}区分・${distinctCount}名"
                    } else {
                        "${distinctCount}名"
                    }
                    SectionBanner("関連力士", trailingText, horizontalPadding = basicHPad)
                }
                relatedGroupRows.forEachIndexed { groupIdx, (group, chunkedRows) ->
                    val (badgeBg, badgeFg) = when (group.canonicalType) {
                        "same_heya" -> SumoColors.IndigoSoft to SumoColors.Indigo
                        "same_shusshin" -> SumoColors.GoldSoft to SumoColors.AwardGold
                        "same_birth_year" -> SumoColors.SurfaceSubtle to SumoColors.IndigoMid
                        else -> SumoColors.ChipBg to SumoColors.MutedText
                    }
                    item(key = "rel_grp_${group.canonicalType}_$groupIdx") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = basicHPad,
                                    end = basicHPad,
                                    top = if (groupIdx == 0) 2.dp else 11.dp,
                                    bottom = 4.dp
                                ),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(SumoShapes.Xs)
                                    .background(badgeBg)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = group.badgeLabel,
                                    style = SumoTightTextStyle,
                                    fontSize = 10.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = badgeFg,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            Text(
                                text = group.heading,
                                style = SumoTightTextStyle,
                                fontSize = 12.sp,
                                lineHeight = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.Heading,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${group.items.size}名",
                                style = SumoTabularTextStyle,
                                fontSize = 11.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SumoColors.MutedText,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    itemsIndexed(
                        items = chunkedRows,
                        key = { rIdx, row -> "rel_${group.canonicalType}_${row.first().targetNskId}_$rIdx" }
                    ) { rIdx, rowItems ->
                        val renderRelItem: @Composable (RelatedRikishiItem, GroupedRowPosition, Dp, Modifier) -> Unit =
                            { rel, pos, outerPad, itemMod ->
                                val relDetail = remember(group.canonicalType, rel.targetInfo, rel.targetBirthplace) {
                                    val rawInfo = rel.targetInfo?.trim()?.ifBlank { null }
                                    when (group.canonicalType) {
                                        "same_heya" -> formatBirthplace(rel.targetBirthplace, compact = true)
                                            ?: formatHeyaName(rawInfo, withSuffix = true)
                                            ?: rawInfo
                                        "same_shusshin" -> formatBirthplace(rawInfo, compact = true) ?: rawInfo
                                        else -> rawInfo
                                    }
                                }
                                GroupedRowSurface(
                                    position = pos,
                                    horizontalOuterPadding = outerPad,
                                    dividerStartPadding = 58.dp,
                                    dividerEndPadding = 12.dp,
                                    modifier = itemMod,
                                    onClick = rel.targetRikishiId?.let { rid -> { onOpenRikishi(rid) } }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        LocalSumoImage(
                                            db = db,
                                            localPath = rel.targetThumbPath,
                                            contentDescription = rel.targetShikona,
                                            modifier = Modifier
                                                .width(38.dp)
                                                .height(47.5.dp)
                                                .clip(SumoShapes.Sm)
                                                .border(SumoBorders.Hairline, SumoColors.TableBorder, SumoShapes.Sm),
                                            contentScale = ContentScale.Crop,
                                            alignment = Alignment.TopCenter,
                                            placeholderText = rel.targetShikona,
                                            maxDecodePx = 140
                                        )
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(3.5.dp)
                                        ) {
                                            Text(
                                                text = rel.targetShikona,
                                                style = SumoTightTextStyle,
                                                fontSize = (14f * stageDamp).sp,
                                                lineHeight = (17f * stageDamp).sp,
                                                color = if (rel.targetRikishiId != null) SumoColors.Link else SumoColors.Heading,
                                                fontWeight = FontWeight.Bold
                                            )
                                            if (!rel.targetRank.isNullOrBlank() || !relDetail.isNullOrBlank()) {
                                                val relLineH = (14f * stageDamp).sp
                                                val rankColW = (100f * (basicFontScale * stageDamp).coerceIn(1f, 1.18f)).dp
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    if (!rel.targetRank.isNullOrBlank()) {
                                                        Text(
                                                            text = rel.targetRank,
                                                            style = SumoTightTextStyle,
                                                            fontSize = (10.8f * stageDamp).sp,
                                                            lineHeight = relLineH,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = SumoColors.IndigoMid,
                                                            modifier = if (!relDetail.isNullOrBlank()) Modifier.width(rankColW) else Modifier.weight(1f)
                                                        )
                                                    } else {
                                                        Spacer(Modifier.width(rankColW))
                                                    }
                                                    if (!relDetail.isNullOrBlank()) {
                                                        Text(
                                                            text = relDetail,
                                                            style = SumoTabularTextStyle,
                                                            fontSize = (10.8f * stageDamp).sp,
                                                            lineHeight = relLineH,
                                                            color = SumoColors.MutedText,
                                                            modifier = Modifier.weight(1f)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (rel.targetRikishiId != null) {
                                            ChevronGlyph(isLeft = false, color = SumoColors.MutedText.copy(alpha = 0.65f), size = 10.5.dp)
                                        }
                                    }
                                }
                            }
                        if (relatedCols == 1) {
                            renderRelItem(rowItems[0], groupedRowPosition(rIdx, chunkedRows.size), basicHPad, Modifier)
                        } else {
                            AdaptiveGridRow(
                                rowItems = rowItems,
                                columns = relatedCols,
                                horizontalSpacing = 8.dp,
                                modifier = Modifier.padding(horizontal = basicHPad, vertical = 2.5.dp)
                            ) { rel, itemMod ->
                                renderRelItem(rel, GroupedRowPosition.Single, 0.dp, itemMod)
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
        ScrollToTopFab(listState)
    }

    awardDialog?.let { dlg ->
        AwardBashoDetailDialog(
            state = dlg,
            onOpenBanzuke = { bid ->
                awardDialog = null
                onOpenBanzuke(bid)
            },
            onOpenBashoBouts = { bid ->
                awardDialog = null
                onOpenBashoBouts(bid)
            },
            onDismiss = { awardDialog = null }
        )
    }
}

@Composable
private fun AwardBashoDetailDialog(
    state: AwardDetailDialogState,
    onOpenBanzuke: (String) -> Unit,
    onOpenBashoBouts: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val layout = LocalSumoWindowLayout.current
    val dlgFontScale = LocalDensity.current.fontScale
    val dlgDamp = denseFontDamp(dlgFontScale, targetMaxScale = 1.25f, minFloor = 0.64f)
    val maxListH = (layout.heightDp * 0.50f).coerceIn(140.dp, 380.dp)
    val allPre1958 = remember(state.rows) { state.rows.isNotEmpty() && state.rows.all { it.bashoId < "195801" } }
    val dlgBashoColW = remember(state.rows, dlgFontScale, dlgDamp) {
        val maxUnits = state.rows.maxOfOrNull { row ->
            formatBashoIdJp(row.bashoId).sumOf { ch -> if (ch.code < 128) 6 else 10 }
        } ?: 56
        val effScale = (dlgFontScale * dlgDamp).coerceAtLeast(1f)
        ((maxUnits * 1.22f + 4f).coerceIn(62f, 92f) * effScale).dp
    }
    val recordedTotal = remember(state) {
        if (state.isKinboshi) {
            state.rows.sumOf { row -> row.hoshiStr?.count { it == '★' } ?: 0 }
        } else {
            state.rows.size
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SumoColors.Page,
        shape = SumoShapes.Lg,
        title = {
            Text(
                text = state.title,
                style = SumoTightTextStyle,
                fontSize = 15.5.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Bold,
                color = SumoColors.Heading
            )
        },
        text = {
            Column(
                modifier = Modifier.heightIn(max = maxListH),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = if (allPre1958) "タップで該当場所の番付へ移動" else "場所タップで番付、成績タップで取組一覧へ移動",
                    style = SumoTightTextStyle,
                    fontSize = 10.5.sp,
                    lineHeight = 13.5.sp,
                    color = SumoColors.MutedText
                )
                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    itemsIndexed(state.rows, key = { idx, r -> "awd_${r.bashoId}_${r.divisionCode}_$idx" }) { _, row ->
                        val cleanRec = remember(row.recordRaw) { cleanRecordRaw(row.recordRaw) }
                        val kinCount = remember(row.hoshiStr) { row.hoshiStr?.count { it == '★' } ?: 0 }
                        val hasBouts = row.bashoId >= "195801"
                        val hasBadgeLine = (state.isKinboshi && kinCount > 0) || !row.awardMarks.isNullOrBlank()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(SumoColors.CardBg)
                                .border(SumoBorders.Thin, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                                .clickable { if (hasBouts) onOpenBashoBouts(row.bashoId) else onOpenBanzuke(row.bashoId) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = formatBashoIdJp(row.bashoId),
                                    style = SumoTabularTextStyle,
                                    fontSize = (11.5f * dlgDamp).sp,
                                    lineHeight = (14f * dlgDamp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.Link,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier
                                        .width(dlgBashoColW)
                                        .clickable { onOpenBanzuke(row.bashoId) }
                                )
                                Text(
                                    text = row.fullRankName,
                                    style = SumoTightTextStyle,
                                    fontSize = (12f * dlgDamp).sp,
                                    lineHeight = (15f * dlgDamp).sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SumoColors.Heading,
                                    modifier = Modifier.weight(1f)
                                )
                                if (!cleanRec.isNullOrBlank()) {
                                    val isKachi = (row.wins ?: 0) > (row.losses ?: 0)
                                    Box(
                                        modifier = Modifier
                                            .clip(SumoShapes.Xs)
                                            .background(if (isKachi) SumoColors.GoldSoft else SumoColors.ChipBg)
                                            .padding(horizontal = 6.dp, vertical = 2.5.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = cleanRec,
                                            style = SumoTabularTextStyle,
                                            fontSize = (11f * dlgDamp).sp,
                                            lineHeight = (13f * dlgDamp).sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isKachi) SumoColors.AwardGold else SumoColors.Indigo,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                            if (hasBadgeLine) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    if (state.isKinboshi && kinCount > 0) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(SumoColors.GoldSoft)
                                                .border(0.6.dp, SumoColors.Gold, RoundedCornerShape(4.dp))
                                                .padding(horizontal = 5.dp, vertical = 2.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = if (kinCount > 1) "★×$kinCount" else "★ 金星",
                                                style = SumoTightTextStyle,
                                                fontSize = 10.sp,
                                                lineHeight = 11.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = SumoColors.AwardGold,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                    if (!row.awardMarks.isNullOrBlank()) {
                                        AwardMarksRow(awardMarks = row.awardMarks, compact = true)
                                    }
                                }
                            }
                        }
                    }
                }
                if (state.expectedCount > recordedTotal) {
                    Text(
                        text = "※ 取組・番付収録分（${recordedTotal}件／全${state.expectedCount}件）を表示",
                        style = SumoTightTextStyle,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        color = SumoColors.MutedText
                    )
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

/**
 * Maps a BanzukeRow to a normalized 0f (top = 横綱) .. 1f (bottom = 序ノ口/前相撲) vertical coordinate
 * with dedicated visual bands so career rank trajectories are immediately readable.
 */
private fun banzukeRowNormalizedY(r: BanzukeRow): Float {
    val tier = SumoDatabase.banzukeRankTier(r.divisionCode, r.rankValue, r.rankName)
    return when (tier) {
        1 -> 0.030f // 横綱（張出含む）
        2 -> 0.134f // 大関（張出含む）
        3 -> 0.238f // 関脇（張出含む）
        4 -> 0.342f // 小結（張出含む）
        5 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(1, r.rankValue, r.rankName)
            val frac = ((norm - 5001).coerceIn(0, 17)) / 17f
            0.405f + frac * 0.090f // 前頭 (0.405 .. 0.495, centered on 0.450)
        }
        6 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(2, r.rankValue, r.rankName)
            val frac = ((norm - 6001).coerceIn(0, 14)) / 14f
            0.518f + frac * 0.074f // 十両 (0.518 .. 0.592, centered on 0.555)
        }
        7 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(3, r.rankValue, r.rankName)
            val frac = ((norm - 7001).coerceIn(0, 60)) / 60f
            0.618f + frac * 0.074f // 幕下 (0.618 .. 0.692, centered on 0.655)
        }
        8 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(4, r.rankValue, r.rankName)
            val frac = ((norm - 8001).coerceIn(0, 100)) / 100f
            0.720f + frac * 0.075f // 三段目 (0.720 .. 0.795, centered on 0.758)
        }
        9 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(5, r.rankValue, r.rankName)
            val frac = ((norm - 9001).coerceIn(0, 110)) / 110f
            0.822f + frac * 0.074f // 序二段 (0.822 .. 0.896, centered on 0.860)
        }
        10 -> {
            val norm = SumoDatabase.banzukeNormCareerRankValue(6, r.rankValue, r.rankName)
            val frac = ((norm - 10001).coerceIn(0, 40)) / 40f
            0.928f + frac * 0.048f // 序ノ口 (0.928 .. 0.976, centered on 0.955)
        }
        else -> 0.995f // 前相撲・番付外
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
    val banzukeHPad = LocalSumoWindowLayout.current.horizontalPadding
    val chartDamp = denseFontDamp(LocalDensity.current.fontScale, targetMaxScale = 1.25f, minFloor = 0.60f)
    val chronoRows = remember(rows) { rows.asReversed() }
    val showStageHeaders = shikonaStages.size >= 2
    val stageByEndBasho = remember(shikonaStages) {
        if (shikonaStages.size >= 2) shikonaStages.associateBy { it.endBashoId } else emptyMap()
    }
    val rowFontScale = LocalDensity.current.fontScale
    val rowDamp = denseFontDamp(rowFontScale, targetMaxScale = 1.18f, minFloor = 0.62f)
    val rowEffScale = rowDamp * rowFontScale
    val maxBashoUnits = remember(rows) {
        rows.maxOfOrNull { r ->
            var u = 0f
            for (ch in formatBashoIdJp(r.bashoId)) {
                u += if (ch.isDigit()) 0.62f else 1.0f
            }
            u
        }?.coerceAtLeast(3.8f) ?: 4.8f
    }
    val bashoColW = (maxBashoUnits * 11.8f * rowEffScale + 3f).dp
    val maxStatusBadgeCount = remember(rows) {
        rows.maxOfOrNull { r ->
            val hasPrimary = r.isDivisionDebut || r.isNewHighestRank || r.isRePromotion ||
                r.rankMovement == "up" || r.rankMovement == "down"
            (if (hasPrimary) 1 else 0) + (if (r.isRetiredAtBasho) 1 else 0)
        } ?: 0
    }
    val badgeColW = when (maxStatusBadgeCount) {
        2 -> 36.dp
        1 -> 18.dp
        else -> 0.dp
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
                    "タップで取組一覧",
                    horizontalPadding = banzukeHPad
                )
            }
            if (!loaded) {
                item {
                    SumoLoadingState()
                }
            } else if (rows.isEmpty()) {
                item {
                    SumoEmptyState(message = "番付・場所戦績の記録がありません")
                }
            } else {
                // Career Banzuke Trajectory Chart (番付推移グラフ)
                if (chronoRows.size >= 2) {
                    item(key = "banzuke_trajectory_chart") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = banzukeHPad)
                                .clip(SumoShapes.Md)
                                .background(SumoColors.CardBg)
                                .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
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
                                    fontSize = (12f * chartDamp).sp,
                                    lineHeight = (15f * chartDamp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.Heading,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Text(
                                    "${formatBashoIdJp(chronoRows.first().bashoId)} 〜 ${formatBashoIdJp(chronoRows.last().bashoId)}",
                                    style = SumoTabularTextStyle,
                                    fontSize = (10.5f * chartDamp).sp,
                                    lineHeight = (13f * chartDamp).sp,
                                    color = SumoColors.MutedText,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top
                            ) {
                                Layout(
                                    modifier = Modifier.widthIn(min = 36.dp).height(188.dp),
                                    content = {
                                        BANZUKE_GUIDE_LABELS.forEachIndexed { idx, label ->
                                            Text(
                                                text = label,
                                                style = SumoTightTextStyle,
                                                fontSize = (8.5f * chartDamp).sp,
                                                lineHeight = (10f * chartDamp).sp,
                                                fontWeight = when (idx) {
                                                    0 -> FontWeight.Bold
                                                    1, 2, 3 -> FontWeight.Medium
                                                    else -> FontWeight.Normal
                                                },
                                                color = when (idx) {
                                                    0 -> SumoColors.AwardGold
                                                    1, 2, 3 -> SumoColors.Indigo
                                                    4, 5 -> SumoColors.IndigoMid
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
                                Column(modifier = Modifier.weight(1f)) {
                                    Spacer(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(188.dp)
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
                                                            strokeWidth = if (i == 4 || i == 5) midW else thinW
                                                        )
                                                    }
                                                    drawPath(path = path, color = SumoColors.Indigo, style = lineStroke)
                                                    drawCircle(color = SumoColors.Gold, radius = dotR, center = peakOffset)
                                                }
                                            }
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            formatBashoIdJp(chronoRows.first().bashoId),
                                            style = SumoTabularTextStyle,
                                            fontSize = (10f * chartDamp).sp,
                                            lineHeight = (12f * chartDamp).sp,
                                            color = SumoColors.MutedText
                                        )
                                        Text(
                                            formatBashoIdJp(chronoRows.last().bashoId),
                                            style = SumoTabularTextStyle,
                                            fontSize = (10f * chartDamp).sp,
                                            lineHeight = (12f * chartDamp).sp,
                                            color = SumoColors.MutedText
                                        )
                                    }
                                }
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
                                .padding(start = banzukeHPad, end = banzukeHPad, top = if (idx == 0) 2.dp else 8.dp)
                                .clip(SumoShapes.Sm)
                                .background(SumoColors.IndigoSoft)
                                .border(SumoBorders.Thin, SumoColors.Indigo.copy(alpha = 0.22f), SumoShapes.Sm)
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
                                    fontSize = (12f * chartDamp).sp,
                                    lineHeight = (15f * chartDamp).sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = SumoColors.Indigo,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = stageHeader.recordSummary,
                                    style = SumoTabularTextStyle,
                                    fontSize = (11.5f * chartDamp).sp,
                                    lineHeight = (14f * chartDamp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (stageKachi) SumoColors.AwardGold else SumoColors.Indigo,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            Text(
                                text = stageHeader.periodLabel,
                                style = SumoTabularTextStyle,
                                fontSize = (10.5f * chartDamp).sp,
                                lineHeight = (13.5f * chartDamp).sp,
                                color = SumoColors.MutedText
                            )
                        }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = banzukeHPad)
                            .heightIn(min = 56.dp)
                            .clip(SumoShapes.Md)
                            .background(SumoColors.CardBg)
                            .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
                            .clickable { onOpenBashoBouts(r.bashoId) }
                            .padding(horizontal = 11.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(bashoColW)
                                    .clickable { onOpenBanzuke(r.bashoId) },
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    formatBashoIdJp(r.bashoId),
                                    style = SumoTabularTextStyle,
                                    fontSize = (11.5f * rowDamp).sp,
                                    lineHeight = (14f * rowDamp).sp,
                                    color = SumoColors.Link,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            if (badgeColW > 0.dp) {
                                Box(
                                    modifier = Modifier.width(badgeColW),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    RankDeltaBadge(
                                        movement = r.rankMovement,
                                        isDivisionDebut = r.isDivisionDebut,
                                        isNewHighestRank = r.isNewHighestRank,
                                        isRePromotion = r.isRePromotion,
                                        isRetiredAtBasho = r.isRetiredAtBasho
                                    )
                                }
                            }
                            Text(
                                text = r.fullRankName,
                                style = SumoTightTextStyle,
                                fontSize = (13f * rowDamp).sp,
                                lineHeight = (16f * rowDamp).sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SumoColors.Heading,
                                modifier = Modifier.weight(1f)
                            )
                            if (!r.awardMarks.isNullOrBlank()) {
                                AwardMarksRow(awardMarks = r.awardMarks, compact = true)
                            }
                            val cleanRec = remember(r.recordRaw) { cleanRecordRaw(r.recordRaw) }
                            if (!cleanRec.isNullOrBlank()) {
                                val isKachi = (r.wins ?: 0) > (r.losses ?: 0)
                                Text(
                                    text = cleanRec,
                                    style = SumoTabularTextStyle,
                                    fontSize = (12.5f * rowDamp).sp,
                                    lineHeight = (15f * rowDamp).sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (isKachi) SumoColors.AwardGold else SumoColors.Indigo,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            ChevronGlyph(isLeft = false, color = SumoColors.MutedText.copy(alpha = 0.65f), size = 10.5.dp)
                        }
                        if (!r.hoshiStr.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(SumoColors.SurfaceSubtle)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                HoshiStrip(
                                    hoshiStr = r.hoshiStr,
                                    glyphSize = 11.dp,
                                    fillWidth = true,
                                    minSlots = if (r.bashoId >= "194905") 15 else 0
                                )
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
    val msLayout = LocalSumoWindowLayout.current
    val msHPad = msLayout.horizontalPadding
    val msCols = if (msLayout.contentWidthDp >= 640.dp) 2 else 1
    val msDamp = denseFontDamp(
        LocalDensity.current.fontScale,
        targetMaxScale = if (msCols > 1) 1.12f else 1.22f,
        minFloor = if (msCols > 1) 0.56f else 0.62f
    )
    val validPoints = remember(points) {
        points.filter { (it.heightCm ?: 0.0) > 0.0 || (it.weightKg ?: 0.0) > 0.0 }
    }
    val reversedPoints = remember(validPoints) { validPoints.asReversed() }
    val msRows = remember(reversedPoints, msCols) {
        reversedPoints.mapIndexed { idx, pt ->
            val prevW = reversedPoints.getOrNull(idx + 1)?.weightKg?.takeIf { it > 0.0 }
            Triple(idx, pt, prevW)
        }.chunked(msCols)
    }
    val captureTarget = rememberLazyCaptureTarget(
        listState = listState,
        title = "力士_体格推移",
        itemCount = validPoints.size,
        alwaysFull = true,
        itemsPerRow = msCols
    )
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
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().captureViewport(captureTarget),
            verticalArrangement = Arrangement.spacedBy(if (msCols > 1) 6.dp else 0.dp)
        ) {
            item {
                SectionBanner(
                    if (loaded) "体格推移（全${validPoints.size}記録）" else "体格推移",
                    latestBmi?.let { String.format(Locale.US, "最新BMI %.1f", it) }
                )
            }
            if (!loaded) {
                item {
                    SumoLoadingState()
                }
            } else if (validPoints.isEmpty()) {
                item {
                    SumoEmptyState(message = "体格計測の記録がありません")
                }
            } else {
                if (weights.size >= 2) {
                    item(key = "weight_chart") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = msHPad, end = msHPad, bottom = 8.dp)
                                .clip(SumoShapes.Md)
                                .background(SumoColors.CardBg)
                                .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
                                .padding(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "体重推移グラフ",
                                    style = SumoTightTextStyle,
                                    fontSize = (12f * msDamp).sp,
                                    lineHeight = (15f * msDamp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SumoColors.Heading,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Text(
                                    String.format(Locale.US, "%.1fkg 〜 %.1fkg", minW, maxW),
                                    style = SumoTabularTextStyle,
                                    fontSize = (10.5f * msDamp).sp,
                                    lineHeight = (13f * msDamp).sp,
                                    color = SumoColors.MutedText,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            val weightTickPairs = remember(minW, maxW) {
                                val span = maxW - minW
                                when {
                                    span <= 0.01 -> listOf(0.5f to String.format(Locale.US, "%.1fkg", maxW))
                                    span < 2.0 -> listOf(
                                        0f to String.format(Locale.US, "%.1fkg", maxW),
                                        0.5f to String.format(Locale.US, "%.1fkg", (minW + maxW) / 2.0),
                                        1f to String.format(Locale.US, "%.1fkg", minW)
                                    )
                                    else -> listOf(
                                        0f to String.format(Locale.US, "%.0fkg", maxW),
                                        0.5f to String.format(Locale.US, "%.0fkg", (minW + maxW) / 2.0),
                                        1f to String.format(Locale.US, "%.0fkg", minW)
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top
                            ) {
                                Layout(
                                    modifier = Modifier.widthIn(min = 34.dp).height(136.dp),
                                    content = {
                                        weightTickPairs.forEach { (_, tick) ->
                                            Text(
                                                text = tick,
                                                style = SumoTabularTextStyle,
                                                fontSize = (8.5f * msDamp).sp,
                                                lineHeight = (10f * msDamp).sp,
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
                                            val frac = weightTickPairs.getOrNull(idx)?.first ?: 1f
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
                                                    for ((frac, _) in weightTickPairs) {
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
                                        Text(formatBashoIdJp(weights.first().first), style = SumoTabularTextStyle, fontSize = (10f * msDamp).sp, lineHeight = (12f * msDamp).sp, color = SumoColors.MutedText)
                                        Text(formatBashoIdJp(weights.last().first), style = SumoTabularTextStyle, fontSize = (10f * msDamp).sp, lineHeight = (12f * msDamp).sp, color = SumoColors.MutedText)
                                    }
                                }
                            }
                        }
                    }
                }
                itemsIndexed(msRows, key = { rIdx, row -> "ms_${row.first().second.bashoId}_$rIdx" }) { rIdx, rowItems ->
                    val renderMsItem: @Composable (Triple<Int, MeasurementPoint, Double?>, GroupedRowPosition, Dp, Modifier) -> Unit =
                        { (_, pt, prevW), pos, outerPad, itemMod ->
                            val h = pt.heightCm?.takeIf { it > 0.0 }
                            val w = pt.weightKg?.takeIf { it > 0.0 }
                            val bmi = if (h != null && w != null) w / ((h / 100.0) * (h / 100.0)) else null
                            val deltaW = if (w != null && prevW != null) w - prevW else null
                            val measureText = buildString {
                                h?.let { append(String.format(Locale.US, "%.1f\u00A0cm", it)) }
                                if (h != null && w != null) append(" · ")
                                w?.let { append(String.format(Locale.US, "%.1f\u00A0kg", it)) }
                            }
                            val deltaText = deltaW?.takeIf { kotlin.math.abs(it) >= 0.05 }?.let {
                                String.format(Locale.US, "%+.1fkg", it)
                            }
                            GroupedRowSurface(
                                position = pos,
                                horizontalOuterPadding = outerPad,
                                modifier = itemMod,
                                onClick = { onOpenBanzuke(pt.bashoId) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            formatBashoIdJp(pt.bashoId),
                                            style = SumoTabularTextStyle,
                                            fontSize = (12.5f * msDamp).sp,
                                            lineHeight = (15.5f * msDamp).sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = SumoColors.Link,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                        if (bmi != null) {
                                            Text(
                                                String.format(Locale.US, "BMI %.1f", bmi),
                                                style = SumoTabularTextStyle,
                                                fontSize = (10.5f * msDamp).sp,
                                                lineHeight = (13f * msDamp).sp,
                                                color = SumoColors.MutedText,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        horizontalAlignment = Alignment.End,
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            measureText,
                                            style = SumoTabularTextStyle,
                                            fontSize = (13f * msDamp).sp,
                                            lineHeight = (16f * msDamp).sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SumoColors.Heading,
                                            textAlign = TextAlign.End
                                        )
                                        if (deltaText != null) {
                                            Text(
                                                deltaText,
                                                style = SumoTabularTextStyle,
                                                fontSize = (10.5f * msDamp).sp,
                                                lineHeight = (13f * msDamp).sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if ((deltaW ?: 0.0) > 0) SumoColors.AwardGold else SumoColors.RefreshGreen,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                    ChevronGlyph(isLeft = false, color = SumoColors.MutedText.copy(alpha = 0.65f), size = 10.5.dp)
                                }
                            }
                        }
                    if (msCols == 1) {
                        renderMsItem(rowItems[0], groupedRowPosition(rIdx, msRows.size), msHPad, Modifier)
                    } else {
                        AdaptiveGridRow(
                            rowItems = rowItems,
                            columns = msCols,
                            horizontalSpacing = 8.dp,
                            modifier = Modifier.padding(horizontal = msHPad)
                        ) { itemTriple, itemMod ->
                            renderMsItem(itemTriple, GroupedRowPosition.Single, 0.dp, itemMod)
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

    val h2hLayout = LocalSumoWindowLayout.current
    val h2hHPad = h2hLayout.horizontalPadding
    val h2hCols = if (h2hLayout.contentWidthDp >= 740.dp) 2 else 1
    val h2hFontScale = LocalDensity.current.fontScale
    val h2hDamp = denseFontDamp(h2hFontScale, targetMaxScale = 1.18f, minFloor = 0.58f)
    val h2hRows = remember(effectiveFiltered, h2hCols) { effectiveFiltered.chunked(h2hCols) }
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
        itemsPerRow = h2hCols
    )
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().captureViewport(captureTarget),
            verticalArrangement = Arrangement.spacedBy(if (h2hCols == 1) 0.dp else 8.dp)
        ) {
            item(key = "h2h_ctrl", contentType = "h2h_ctrl") {
                SectionBanner(
                    when {
                        !loaded -> "対戦相手"
                        query.isNotBlank() -> "対戦相手（${effectiveFiltered.size} / ${list.size}名）"
                        else -> "対戦相手（全${list.size}名）"
                    },
                    if (loaded && list.isNotEmpty()) "勝越${winOpps}・負越${loseOpps}・五分${evenOpps}" else "タップで全取組表示",
                    horizontalPadding = h2hHPad
                )
                SumoSearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "相手名・部屋で絞り込み",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = h2hHPad, vertical = 4.dp)
                )
                SegmentedTabGrid(
                    items = H2H_SORT_TABS,
                    selected = sortMode,
                    columnsPerRow = 4,
                    useGoldActive = true,
                    modifier = Modifier.padding(start = h2hHPad, end = h2hHPad, top = 2.dp, bottom = 8.dp),
                    onSelect = { sortMode = it }
                )
            }
            if (!loaded) {
                item { SumoLoadingState() }
            } else if (effectiveReady && effectiveFiltered.isEmpty()) {
                item {
                    SumoEmptyState(
                        message = if (list.isEmpty()) "1958年以降の対戦データがありません" else "該当する対戦相手が見つかりません"
                    )
                }
            }
            itemsIndexed(h2hRows, key = { _, row -> row.first().opponentId }) { rIdx, rowItems ->
                val renderH2H: @Composable (H2HOpponentSummary, GroupedRowPosition, Dp, Modifier) -> Unit =
                    { item, pos, outerPad, itemMod ->
                        val oppShort = cleanShikonaDisplay(item.opponentShikona).substringBefore(" ").substringBefore("\u3000")
                        val leadBg = when {
                            item.wins > item.losses -> SumoColors.GoldSoft
                            item.wins < item.losses -> SumoColors.IndigoSoft
                            else -> SumoColors.SurfaceMuted
                        }
                        val leadCol = when {
                            item.wins > item.losses -> SumoColors.AwardGold
                            item.wins < item.losses -> SumoColors.Indigo
                            else -> SumoColors.TextSecondary
                        }
                        val decided = (item.wins + item.losses).coerceAtLeast(1)
                        val winRatio = (item.wins.toFloat() / decided).coerceIn(0f, 1f)
                        val otherBouts = (item.totalBouts - item.wins - item.losses).coerceAtLeast(0)
                        val hr = remember(item.opponentHighestRank) { normalizeCompactRankName(item.opponentHighestRank) }
                        val heyaLabel = remember(item.opponentHeyaName) { formatHeyaName(item.opponentHeyaName, withSuffix = false, compact = true) }

                        GroupedRowSurface(
                            position = pos,
                            horizontalOuterPadding = outerPad,
                            dividerStartPadding = 66.dp,
                            dividerEndPadding = 12.dp,
                            modifier = itemMod,
                            onClick = { onSelect(item) }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 72.dp)
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                LocalSumoImage(
                                    db = db,
                                    localPath = item.opponentThumbPath,
                                    contentDescription = item.opponentShikona,
                                    modifier = Modifier
                                        .width(42.dp)
                                        .height(52.5.dp)
                                        .clip(SumoShapes.Sm)
                                        .border(SumoBorders.Hairline, SumoColors.TableBorder, SumoShapes.Sm)
                                        .clickable { onOpenRikishi(item.opponentId) },
                                    contentScale = ContentScale.Crop,
                                    alignment = Alignment.TopCenter,
                                    placeholderText = oppShort
                                )
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.5.dp)) {
                                    Text(
                                        cleanShikonaDisplay(item.opponentShikona),
                                        style = SumoTightTextStyle,
                                        fontSize = (15f * h2hDamp).sp,
                                        lineHeight = (18f * h2hDamp).sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = SumoColors.Heading,
                                        modifier = Modifier.clickable { onOpenRikishi(item.opponentId) }
                                    )
                                    if (hr != null || heyaLabel != null) {
                                        val h2hRankW = (86f * (h2hFontScale * h2hDamp).coerceIn(1f, 1.15f)).dp
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            if (hr != null) {
                                                Text(
                                                    "最高位 $hr",
                                                    style = SumoTightTextStyle,
                                                    fontSize = (10.5f * h2hDamp).sp,
                                                    lineHeight = (14f * h2hDamp).sp,
                                                    color = SumoColors.TextSecondary,
                                                    fontWeight = FontWeight.Medium,
                                                    modifier = if (heyaLabel != null) Modifier.width(h2hRankW) else Modifier.weight(1f)
                                                )
                                            } else {
                                                Spacer(Modifier.width(h2hRankW))
                                            }
                                            if (heyaLabel != null) {
                                                Text(
                                                    heyaLabel,
                                                    style = SumoTightTextStyle,
                                                    fontSize = (10.5f * h2hDamp).sp,
                                                    lineHeight = (14f * h2hDamp).sp,
                                                    color = SumoColors.Link,
                                                    fontWeight = FontWeight.Medium,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .clickable { nav.openHeyaByName(item.opponentHeyaName!!) }
                                                )
                                            }
                                        }
                                    }
                                    if (item.lastBashoId.isNotBlank()) {
                                        Text(
                                            text = "最終対戦 ${formatBashoIdJp(item.lastBashoId)}",
                                            style = SumoTabularTextStyle,
                                            fontSize = (10.5f * h2hDamp).sp,
                                            lineHeight = (13.5f * h2hDamp).sp,
                                            color = SumoColors.MutedText,
                                            modifier = Modifier.clickable { onOpenBanzuke(item.lastBashoId) }
                                        )
                                    }
                                }
                                Column(
                                    modifier = Modifier
                                        .widthIn(min = 74.dp)
                                        .clip(SumoShapes.Sm)
                                        .background(leadBg)
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    val recSp = ((if (otherBouts > 0) 11.5f else 13f) * h2hDamp).sp
                                    Text(
                                        if (otherBouts > 0) "${item.wins}勝${item.losses}敗${otherBouts}分" else "${item.wins}勝${item.losses}敗",
                                        style = SumoTabularTextStyle,
                                        fontSize = recSp,
                                        lineHeight = (recSp.value + 2f).sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = leadCol,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                    Box(
                                        modifier = Modifier
                                            .width(if (otherBouts > 0 || item.wins >= 10 || item.losses >= 10) 62.dp else 54.dp)
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(SumoColors.Indigo.copy(alpha = 0.22f))
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(winRatio)
                                                .height(4.dp)
                                                .background(SumoColors.Gold)
                                        )
                                    }
                                    Text(
                                        "全${item.totalBouts}番",
                                        style = SumoTabularTextStyle,
                                        fontSize = (9.5f * h2hDamp).sp,
                                        lineHeight = (11.5f * h2hDamp).sp,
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
                if (h2hCols == 1) {
                    renderH2H(rowItems[0], groupedRowPosition(rIdx, h2hRows.size), h2hHPad, Modifier)
                } else {
                    AdaptiveGridRow(
                        rowItems = rowItems,
                        columns = h2hCols,
                        horizontalSpacing = 8.dp,
                        modifier = Modifier.padding(horizontal = h2hHPad)
                    ) { item, itemMod ->
                        renderH2H(item, GroupedRowPosition.Single, 0.dp, itemMod)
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
    loaded: Boolean,
    onSelectKimarite: (String, Boolean) -> Unit
) {
    val kimLayout = LocalSumoWindowLayout.current
    val kimHPad = kimLayout.horizontalPadding
    val kimCols = if (kimLayout.contentWidthDp >= 640.dp) 2 else 1
    val winRows = remember(wins, kimCols) { wins.chunked(kimCols) }
    val loseRows = remember(losses, kimCols) { losses.chunked(kimCols) }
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

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().captureViewport(captureTarget),
            verticalArrangement = Arrangement.spacedBy(if (kimCols == 1) 0.dp else 6.dp)
        ) {
            if (!loaded) {
                item { SumoLoadingState() }
            } else if (wins.isEmpty() && losses.isEmpty()) {
                item { SumoEmptyState(message = "1958年以降の決まり手データがありません") }
            } else {
                if (wins.isNotEmpty()) {
                    item { SectionBanner("勝ち決まり手", "${wins.size}種・${totalWins}勝（1958年〜）", horizontalPadding = kimHPad) }
                    itemsIndexed(winRows, key = { _, row -> "w_${row.first().kimariteName}" }) { rIdx, rowItems ->
                        if (kimCols == 1) {
                            val k = rowItems[0]
                            KimariteStatBarRow(
                                name = k.kimariteName,
                                count = k.count,
                                totalCount = totalWins,
                                maxCount = maxWin,
                                barColor = SumoColors.Gold,
                                position = groupedRowPosition(rIdx, winRows.size),
                                outerHorizontalPadding = kimHPad
                            ) {
                                onSelectKimarite(k.kimariteName, true)
                            }
                        } else {
                            AdaptiveGridRow(
                                rowItems = rowItems,
                                columns = kimCols,
                                horizontalSpacing = 8.dp,
                                modifier = Modifier.padding(horizontal = kimHPad)
                            ) { k, itemMod ->
                                KimariteStatBarRow(
                                    name = k.kimariteName,
                                    count = k.count,
                                    totalCount = totalWins,
                                    maxCount = maxWin,
                                    barColor = SumoColors.Gold,
                                    position = GroupedRowPosition.Single,
                                    outerHorizontalPadding = 0.dp,
                                    modifier = itemMod
                                ) {
                                    onSelectKimarite(k.kimariteName, true)
                                }
                            }
                        }
                    }
                }
                if (losses.isNotEmpty()) {
                    item { SectionBanner("負け決まり手", "${losses.size}種・${totalLosses}敗（1958年〜）", horizontalPadding = kimHPad) }
                    itemsIndexed(loseRows, key = { _, row -> "l_${row.first().kimariteName}" }) { rIdx, rowItems ->
                        if (kimCols == 1) {
                            val k = rowItems[0]
                            KimariteStatBarRow(
                                name = k.kimariteName,
                                count = k.count,
                                totalCount = totalLosses,
                                maxCount = maxLose,
                                barColor = SumoColors.IndigoMid,
                                position = groupedRowPosition(rIdx, loseRows.size),
                                outerHorizontalPadding = kimHPad
                            ) {
                                onSelectKimarite(k.kimariteName, false)
                            }
                        } else {
                            AdaptiveGridRow(
                                rowItems = rowItems,
                                columns = kimCols,
                                horizontalSpacing = 8.dp,
                                modifier = Modifier.padding(horizontal = kimHPad)
                            ) { k, itemMod ->
                                KimariteStatBarRow(
                                    name = k.kimariteName,
                                    count = k.count,
                                    totalCount = totalLosses,
                                    maxCount = maxLose,
                                    barColor = SumoColors.IndigoMid,
                                    position = GroupedRowPosition.Single,
                                    outerHorizontalPadding = 0.dp,
                                    modifier = itemMod
                                ) {
                                    onSelectKimarite(k.kimariteName, false)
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
private fun KimariteStatBarRow(
    name: String,
    count: Int,
    totalCount: Int,
    maxCount: Int,
    barColor: Color,
    position: GroupedRowPosition = GroupedRowPosition.Single,
    outerHorizontalPadding: Dp = 12.dp,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val pct = (count * 100.0 / totalCount)
    val fontScale = LocalDensity.current.fontScale
    val damp = denseFontDamp(fontScale, targetMaxScale = 1.18f, minFloor = 0.58f)
    val nameColWidth = (100f * fontScale.coerceIn(1f, 1.18f)).dp
    GroupedRowSurface(
        position = position,
        horizontalOuterPadding = outerHorizontalPadding,
        modifier = modifier,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val kimBaseSp = if (name.length >= 6) 11.5f else 13f
            val kimNameSp = (kimBaseSp * damp).sp
            Text(
                name,
                style = SumoTightTextStyle,
                fontSize = kimNameSp,
                lineHeight = (kimNameSp.value + 2.5f).sp,
                fontWeight = FontWeight.Bold,
                color = SumoColors.Heading,
                modifier = Modifier.width(nameColWidth)
            )
            Box(modifier = Modifier.weight(1f).height(9.dp).clip(RoundedCornerShape(4.5.dp)).background(SumoColors.Page)) {
                val frac = (count.toFloat() / maxCount).coerceIn(0.04f, 1f)
                Box(modifier = Modifier.fillMaxWidth(frac).height(9.dp).clip(RoundedCornerShape(4.5.dp)).background(barColor))
            }
            Column(
                modifier = Modifier.widthIn(min = 50.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    "${count}回",
                    style = SumoTabularTextStyle,
                    fontSize = (12f * damp).sp,
                    lineHeight = (14f * damp).sp,
                    fontWeight = FontWeight.Bold,
                    color = SumoColors.Heading,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    String.format(Locale.US, "%.1f%%", pct),
                    style = SumoTabularTextStyle,
                    fontSize = (9.5f * damp).sp,
                    lineHeight = (11.5f * damp).sp,
                    color = SumoColors.MutedText,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false
                )
            }
            ChevronGlyph(isLeft = false, color = SumoColors.MutedText.copy(alpha = 0.65f), size = 10.5.dp)
        }
    }
}

@Composable
private fun ProfileActionChipRow(
    label: String,
    chips: List<ProfileActionChip>,
    columns: Int = 1,
    secondaryChips: List<ProfileActionChip> = emptyList(),
    outerHorizontalPadding: Dp = LocalSumoWindowLayout.current.horizontalPadding,
    position: GroupedRowPosition = GroupedRowPosition.Single
) {
    val fontScale = LocalDensity.current.fontScale
    val keyDamp = denseFontDamp(fontScale, targetMaxScale = 1.25f, minFloor = 0.68f)
    val chipDamp = denseFontDamp(fontScale, targetMaxScale = 1.22f, minFloor = 0.66f)
    val chipFontSp = (11.5f * chipDamp).sp
    val scaledLabelWidth = (86f * fontScale.coerceIn(1f, 1.18f)).dp
    val outerVertPad = if (position == GroupedRowPosition.Single) 2.dp else 0.dp
    val cols = columns.coerceAtLeast(1)
    val groups = listOf(chips, secondaryChips).filter { it.isNotEmpty() }

    GroupedRowSurface(
        position = position,
        horizontalOuterPadding = outerHorizontalPadding,
        modifier = Modifier.padding(vertical = outerVertPad)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top
        ) {
            Text(
                text = label,
                style = SumoTightTextStyle,
                fontSize = (12f * keyDamp).sp,
                lineHeight = (17.5f * keyDamp).sp,
                fontWeight = FontWeight.Medium,
                color = SumoColors.MutedText,
                modifier = Modifier
                    .width(scaledLabelWidth)
                    .padding(top = 4.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                groups.forEachIndexed { groupIdx, group ->
                    if (groupIdx > 0) {
                        HorizontalDivider(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            thickness = 1.dp,
                            color = SumoColors.TableBorder
                        )
                    }
                    if (cols == 1) {
                        group.forEach { chip ->
                            ProfileActionChipItem(
                                chip = chip,
                                chipFontSp = chipFontSp,
                                columns = 1,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    } else {
                        val colGap = if (cols >= 3) 4.dp else 6.dp
                        group.chunked(cols).forEach { rowChips ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(IntrinsicSize.Max),
                                horizontalArrangement = Arrangement.spacedBy(colGap),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                rowChips.forEach { chip ->
                                    ProfileActionChipItem(
                                        chip = chip,
                                        chipFontSp = chipFontSp,
                                        columns = cols,
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                    )
                                }
                                repeat(cols - rowChips.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileActionChipItem(
    chip: ProfileActionChip,
    chipFontSp: TextUnit,
    columns: Int,
    modifier: Modifier = Modifier
) {
    val pal = chip.colors
    val hPad = when {
        columns <= 1 -> 10.dp
        columns == 2 -> 8.dp
        else -> 4.5.dp
    }
    val innerGap = if (columns >= 3) 2.dp else 4.dp
    val chevronSize = if (columns >= 3) 7.5.dp else 8.5.dp
    val chipShape = RoundedCornerShape(6.dp)
    Row(
        modifier = modifier
            .clip(chipShape)
            .background(pal.bg)
            .let { m -> if (pal.border != null) m.border(0.8.dp, pal.border, chipShape) else m }
            .let { m -> if (chip.onClick != null) m.clickable(onClick = chip.onClick) else m }
            .padding(horizontal = hPad, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(innerGap)
    ) {
        Text(
            text = chip.label,
            style = SumoTabularTextStyle,
            fontSize = chipFontSp,
            lineHeight = (chipFontSp.value + 2.5f).sp,
            fontWeight = FontWeight.Bold,
            color = pal.fg,
            modifier = Modifier.weight(1f)
        )
        if (chip.onClick != null) {
            ChevronGlyph(isLeft = false, color = pal.fg.copy(alpha = 0.72f), size = chevronSize)
        }
    }
}
