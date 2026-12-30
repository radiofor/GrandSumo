package com.grandsumo.app.ui.screens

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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.GrandSumoApp
import com.grandsumo.app.SyncFeedbackKind
import com.grandsumo.app.data.DbOverviewStats
import com.grandsumo.app.data.LastSyncCheckSummary
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.SyncHistoryEntry
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberScrollCaptureTarget
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SumoLoadingState
import com.grandsumo.app.ui.components.SumoTabularTextStyle
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.denseFontDamp
import com.grandsumo.app.ui.components.formatBashoIdJp
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalImageReloadTick
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.theme.SumoBorders
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.SumoShapes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val LIVE_SYNC_REGEX = Regex("^(\\d{6})_d(\\d+)\\s*\\(([^)]+)\\)$")
private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", Locale.JAPAN)

private fun formatEpochLocal(ms: Long): String {
    if (ms <= 0L) return "—"
    return runCatching {
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(LOCAL_TIME_FORMATTER)
    }.getOrDefault("—")
}

private fun formatIsoLocal(iso: String?): String? {
    val trimmed = iso?.trim().orEmpty()
    if (trimmed.isBlank()) return null
    return runCatching {
        Instant.parse(trimmed).atZone(ZoneId.systemDefault()).format(LOCAL_TIME_FORMATTER)
    }.getOrNull()
}

private fun formatBashoRangeText(earliest: String?, latest: String?): String {
    val a = earliest?.trim()?.takeIf { it.length == 6 }?.let(::formatBashoIdJp)
    val b = latest?.trim()?.takeIf { it.length == 6 }?.let(::formatBashoIdJp)
    return when {
        a != null && b != null -> "$a〜$b"
        b != null -> "〜$b"
        else -> ""
    }
}

private fun formatDayLabel(day: Int): String = when {
    day >= 16 -> "優勝決定戦"
    day == 15 -> "千秋楽（15日目）"
    day in 1..14 -> "${day}日目"
    else -> ""
}

private fun parseLiveSyncFallbackEntry(lastLiveSyncAt: String?): SyncHistoryEntry? {
    val raw = lastLiveSyncAt?.trim().orEmpty()
    val match = LIVE_SYNC_REGEX.matchEntire(raw) ?: return null
    val bashoId = match.groupValues[1]
    val day = match.groupValues[2].toIntOrNull() ?: 0
    val iso = match.groupValues[3]
    val ts = runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)
    val dayLabel = when {
        day >= 16 -> "優勝決定戦"
        day == 15 -> "千秋楽"
        day in 1..14 -> "${day}日目"
        else -> ""
    }
    val title = listOf(formatBashoIdJp(bashoId), dayLabel, "取組速報")
        .filter { it.isNotBlank() }
        .joinToString(" ")
    return SyncHistoryEntry(
        id = "live_meta:${bashoId}_d$day",
        timestampMs = ts,
        kind = "live",
        bashoId = bashoId,
        title = title,
        details = listOf("本場所取組結果を同期")
    )
}

private fun mergeUpdateHistoryAll(
    prefsHistory: List<SyncHistoryEntry>,
    stats: DbOverviewStats?
): List<SyncHistoryEntry> {
    val byId = LinkedHashMap<String, SyncHistoryEntry>(32)
    for (entry in prefsHistory) {
        byId[entry.id] = entry
    }
    val hasRealUpdateInPrefs = prefsHistory.any { it.kind !in NON_DATA_LOG_KINDS }
    val minRealPrefsTs = prefsHistory
        .filter { it.kind !in NON_DATA_LOG_KINDS && it.timestampMs > 0L }
        .minOfOrNull { it.timestampMs }
    val fbList = stats?.fallbackHistory.orEmpty()
    for (fb in fbList) {
        if (fb.id !in byId && (!hasRealUpdateInPrefs || minRealPrefsTs == null || fb.timestampMs >= minRealPrefsTs)) {
            byId[fb.id] = fb
        }
    }
    val liveFallback = parseLiveSyncFallbackEntry(stats?.lastLiveSyncAt)
    if (liveFallback != null) {
        val hasSimilarLive = byId.values.any {
            it.kind == "live" && it.bashoId == liveFallback.bashoId &&
                (liveFallback.timestampMs == 0L || kotlin.math.abs(it.timestampMs - liveFallback.timestampMs) < 120_000L)
        }
        if (!hasSimilarLive) {
            byId[liveFallback.id] = liveFallback
        }
    }
    return byId.values
        .sortedWith(compareByDescending<SyncHistoryEntry> { it.timestampMs }.thenByDescending { it.id })
}

private data class KindBadgeStyle(
    val label: String,
    val bg: Color,
    val fg: Color
)

private val NON_DATA_LOG_KINDS = setOf("up_to_date", "warning", "error")

private fun styleForUpdateKind(kind: String, title: String = ""): KindBadgeStyle = when (kind) {
    "live" -> KindBadgeStyle("成功・取組速報", SumoColors.SuccessSoft, SumoColors.Success)
    "banzuke" -> KindBadgeStyle("成功・新番付", SumoColors.GoldSoft, SumoColors.AwardGold)
    "awards" -> KindBadgeStyle("成功・優勝三賞", SumoColors.GoldSoft, SumoColors.AwardGold)
    "images" -> KindBadgeStyle("成功・画像補完", SumoColors.InfoSoft, SumoColors.Info)
    "base_db" -> KindBadgeStyle("成功・ベースDB", SumoColors.IndigoSoft, SumoColors.IndigoMid)
    "up_to_date" -> KindBadgeStyle("成功・更新なし", SumoColors.SuccessSoft, SumoColors.Success)
    "warning" -> KindBadgeStyle("通信一部失敗", SumoColors.WarningSoft, SumoColors.Warning)
    "error" -> {
        val isNetErr = title.isBlank() || title.contains("ネットワーク") || title.contains("通信")
        KindBadgeStyle(if (isNetErr) "通信失敗" else "更新失敗", SumoColors.CrimsonSoft, SumoColors.Crimson)
    }
    else -> KindBadgeStyle("成功・クラウド", SumoColors.IndigoSoft, SumoColors.IndigoMid)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DataSyncScreen(
    app: GrandSumoApp,
    db: SumoDatabase,
    onBack: () -> Unit,
    onOpenBanzuke: (String) -> Unit = {},
    onOpenTorikumi: (String, Int) -> Unit = { _, _ -> },
    onOpenHeyaList: () -> Unit = {},
    onOpenKimariteList: () -> Unit = {},
    onOpenRekidai: () -> Unit = {},
    onOpenYushoSansho: (Int) -> Unit = {}
) {
    val dataRevision = LocalDataRevision.current
    val imageReloadTick = LocalImageReloadTick.current
    val syncState by app.syncState.collectAsState()

    var stats by remember { mutableStateOf(db.peekOverviewStats()) }
    var prefsHistory by remember { mutableStateOf<List<SyncHistoryEntry>>(emptyList()) }
    var lastCheck by remember { mutableStateOf(LastSyncCheckSummary()) }
    var historyExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(dataRevision, imageReloadTick, syncState.lastSyncEpochMs, syncState.progress.busy) {
        val loadedStats = db.getOverviewStats()
        val (loadedHist, loadedCheck) = withContext(Dispatchers.IO) {
            app.syncEngine.getSyncHistory() to app.syncEngine.getLastCheckSummary()
        }
        stats = loadedStats
        prefsHistory = loadedHist
        lastCheck = loadedCheck
    }

    val mergedHistoryAll = remember(prefsHistory, stats) {
        mergeUpdateHistoryAll(prefsHistory, stats)
    }
    val mergedHistory = remember(mergedHistoryAll) {
        mergedHistoryAll.take(15)
    }
    // Highlight box always shows the latest REAL data update (searched across ALL merged history BEFORE .take(15))
    val latestUpdate = remember(mergedHistoryAll) {
        mergedHistoryAll.firstOrNull { it.kind !in NON_DATA_LOG_KINDS } ?: mergedHistoryAll.firstOrNull()
    }

    val layout = LocalSumoWindowLayout.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(title = "収録データ状況", onBack = onBack)

        val scrollState = rememberScrollState()
        val captureTarget = rememberScrollCaptureTarget(scrollState, "収録データ状況")
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .captureViewport(captureTarget)
                .verticalScroll(scrollState),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val syncFontScale = LocalDensity.current.fontScale
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .padding(horizontal = layout.horizontalPadding, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                val st = stats
                if (st == null) {
                    SumoLoadingState(message = "収録データを集計中…")
                } else {
                    // 1. Core Scale Tiles (tightly grouped with its SectionBanner)
                    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        SectionBanner("収録規模", horizontalPadding = 0.dp, topPadding = 2.dp, bottomPadding = 7.dp)
                        val bashoSub = formatBashoRangeText(st.earliestBashoId, st.latestBashoId).ifBlank { "江戸〜令和" }
                        val retiredCount = (st.totalRikishi - st.activeRikishiCount).coerceAtLeast(0)
                        val rikishiSub = "現役 ${String.format(Locale.US, "%,d", st.activeRikishiCount)}名・引退 ${String.format(Locale.US, "%,d", retiredCount)}名"
                        val banzukeSub = "幕内〜番付外 全段位"
                        val toriSub = formatBashoRangeText(st.earliestTorikumiBashoId, st.latestTorikumiBashoId).ifBlank { "昭和33年〜現在" }

                        if (layout.contentWidthDp >= 780.dp && syncFontScale < 1.35f) {
                            Row(
                                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SyncStatTile("収録場所", "${String.format(Locale.US, "%,d", st.totalBasho)} 場所", bashoSub, Modifier.weight(1f).fillMaxHeight())
                                SyncStatTile("収録力士", "${String.format(Locale.US, "%,d", st.totalRikishi)} 名", rikishiSub, Modifier.weight(1f).fillMaxHeight())
                                SyncStatTile("番付記録", "${String.format(Locale.US, "%,d", st.totalBanzuke)} 件", banzukeSub, Modifier.weight(1f).fillMaxHeight())
                                SyncStatTile("取組記録", "${String.format(Locale.US, "%,d", st.totalTorikumi)} 番", toriSub, Modifier.weight(1f).fillMaxHeight())
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    SyncStatTile("収録場所", "${String.format(Locale.US, "%,d", st.totalBasho)} 場所", bashoSub, Modifier.weight(1f).fillMaxHeight())
                                    SyncStatTile("収録力士", "${String.format(Locale.US, "%,d", st.totalRikishi)} 名", rikishiSub, Modifier.weight(1f).fillMaxHeight())
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    SyncStatTile("番付記録", "${String.format(Locale.US, "%,d", st.totalBanzuke)} 件", banzukeSub, Modifier.weight(1f).fillMaxHeight())
                                    SyncStatTile("取組記録", "${String.format(Locale.US, "%,d", st.totalTorikumi)} 番", toriSub, Modifier.weight(1f).fillMaxHeight())
                                }
                            }
                        }
                    }

                    // 2. Latest Update Status + Divider-Separated Update Content (flattened from 4-level nesting)
                    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        SectionBanner("最新の更新状況", horizontalPadding = 0.dp, topPadding = 0.dp, bottomPadding = 7.dp)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(SumoShapes.Md)
                                .background(SumoColors.CardBg)
                                .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
                        ) {
                            val isBusy = syncState.progress.busy
                            val checkedMs = maxOf(lastCheck.checkedAtMs, syncState.lastSyncEpochMs)
                            val resolvedHadChanges: Boolean = when {
                                lastCheck.checkedAtMs >= syncState.lastSyncEpochMs && lastCheck.checkedAtMs > 0L -> lastCheck.hadChanges
                                syncState.lastCheckHadChanges != null -> syncState.lastCheckHadChanges == true
                                else -> lastCheck.hadChanges
                            }
                            val activeKind = syncState.statusToast?.kind ?: syncState.lastOutcomeKind
                            val persistedErr = lastCheck.outcomeKind == "error" ||
                                (lastCheck.outcomeKind.isBlank() && (lastCheck.statusMessage.contains("更新失敗") || lastCheck.statusMessage.contains("エラー")))
                            val persistedWarn = lastCheck.outcomeKind == "warning" ||
                                (lastCheck.outcomeKind.isBlank() && lastCheck.statusMessage.contains("クラウド") && lastCheck.statusMessage.contains("失敗"))
                            val isErrorState = !isBusy && (activeKind == SyncFeedbackKind.ERROR || (!resolvedHadChanges && persistedErr && activeKind == null))
                            val isWarnState = !isBusy && !isErrorState && (activeKind == SyncFeedbackKind.WARNING || (!resolvedHadChanges && persistedWarn && activeKind == null))
                            val stackActionBelow = syncFontScale >= 1.45f && layout.contentWidthDp < 420.dp

                            val statusHeaderInfo: @Composable () -> Unit = {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "最終確認",
                                            style = SumoTightTextStyle,
                                            fontSize = 11.5.sp,
                                            lineHeight = 14.sp,
                                            color = SumoColors.MutedText,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                        val (statusText, statusBg, statusFg) = when {
                                            isBusy -> Triple(
                                                syncState.progress.message.ifBlank { "確認中..." },
                                                SumoColors.IndigoSoft,
                                                SumoColors.IndigoMid
                                            )
                                            isErrorState -> {
                                                val errHintSrc = (syncState.statusToast?.message ?: syncState.lastOutcomeMessage ?: lastCheck.statusMessage)
                                                val errHead = errHintSrc.substringBefore(':').substringBefore('：')
                                                val isNetErr = errHead.isBlank() || errHead.contains("ネットワーク") || errHead.contains("通信")
                                                Triple(
                                                    if (isNetErr) "更新失敗（通信）" else "更新失敗",
                                                    SumoColors.CrimsonSoft,
                                                    SumoColors.Crimson
                                                )
                                            }
                                            isWarnState -> Triple(
                                                "クラウド通信失敗",
                                                SumoColors.WarningSoft,
                                                SumoColors.Warning
                                            )
                                            checkedMs > 0L && resolvedHadChanges -> Triple(
                                                "更新成功・反映済",
                                                SumoColors.SuccessSoft,
                                                SumoColors.Success
                                            )
                                            checkedMs > 0L -> Triple(
                                                "確認成功・更新なし",
                                                SumoColors.SuccessSoft,
                                                SumoColors.Success
                                            )
                                            else -> Triple(
                                                "未確認",
                                                SumoColors.ChipBg,
                                                SumoColors.MutedText
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .clip(SumoShapes.Pill)
                                                .background(statusBg)
                                                .padding(horizontal = 8.dp, vertical = 2.5.dp)
                                        ) {
                                            Text(
                                                text = statusText,
                                                style = SumoTightTextStyle,
                                                fontSize = 10.5.sp,
                                                lineHeight = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = statusFg,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Text(
                                        text = if (checkedMs > 0L) formatEpochLocal(checkedMs) else "まだオンライン確認を行っていません",
                                        style = SumoTabularTextStyle,
                                        fontSize = 13.5.sp,
                                        lineHeight = 17.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SumoColors.Heading
                                    )
                                    val rawDetail = (syncState.statusToast?.message ?: syncState.lastOutcomeMessage ?: lastCheck.statusMessage).trim()
                                    val detailNote = when {
                                        isBusy -> null
                                        isErrorState || isWarnState -> rawDetail.ifBlank { "ネットワーク接続をご確認のうえ再試行してください" }
                                        checkedMs > 0L && resolvedHadChanges -> rawDetail.ifBlank { "最新データを反映しました" }
                                        checkedMs > 0L -> rawDetail.ifBlank { "最新データを確認済（更新内容なし）" }
                                        else -> null
                                    }
                                    if (detailNote != null) {
                                        Text(
                                            text = detailNote,
                                            style = SumoTightTextStyle,
                                            fontSize = 11.5.sp,
                                            lineHeight = 15.5.sp,
                                            color = when {
                                                isErrorState -> SumoColors.Crimson
                                                isWarnState -> SumoColors.Warning
                                                resolvedHadChanges -> SumoColors.Success
                                                else -> SumoColors.MutedText
                                            },
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            val actionBtn: @Composable () -> Unit = {
                                val actionBtnBg = when {
                                    isBusy -> SumoColors.TrayBg
                                    isErrorState -> SumoColors.Crimson
                                    isWarnState -> SumoColors.Warning
                                    else -> SumoColors.Indigo
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(SumoShapes.Pill)
                                        .background(actionBtnBg)
                                        .clickable(enabled = !isBusy) { app.startUnifiedRefresh() }
                                        .padding(horizontal = 13.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isBusy) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            CircularProgressIndicator(
                                                color = SumoColors.Indigo,
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Text(
                                                text = "確認中",
                                                style = SumoTightTextStyle,
                                                fontSize = 11.5.sp,
                                                lineHeight = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = SumoColors.Indigo,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    } else {
                                        Text(
                                            text = if (isErrorState || isWarnState) "再試行" else "今すぐ確認",
                                            style = SumoTightTextStyle,
                                            fontSize = 12.sp,
                                            lineHeight = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }

                            if (stackActionBelow) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    statusHeaderInfo()
                                    actionBtn()
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(modifier = Modifier.weight(1f)) { statusHeaderInfo() }
                                    actionBtn()
                                }
                            }

                            HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)

                            // Divider-separated footer: latest/previous update summary (clean single-layer surface)
                            val isCurrentUpdate = checkedMs > 0L && resolvedHadChanges
                            val sectionHeader = if (isCurrentUpdate) "今回の更新内容" else "前回の更新内容"
                            val latestClickable: (() -> Unit)? = latestUpdate?.bashoId?.let { bid ->
                                {
                                    if (latestUpdate.kind == "live") onOpenTorikumi(bid, 0)
                                    else onOpenBanzuke(bid)
                                }
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(SumoColors.SurfaceSubtle)
                                    .then(if (latestClickable != null) Modifier.clickable(onClick = latestClickable) else Modifier)
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                if (latestUpdate != null) {
                                    val badge = styleForUpdateKind(latestUpdate.kind, latestUpdate.title)
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = sectionHeader,
                                            style = SumoTightTextStyle,
                                            fontSize = 11.sp,
                                            lineHeight = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SumoColors.MutedText,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                        Box(
                                            modifier = Modifier
                                                .clip(SumoShapes.Xs)
                                                .background(badge.bg)
                                                .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                        ) {
                                            Text(
                                                text = badge.label,
                                                style = SumoTightTextStyle,
                                                fontSize = 10.sp,
                                                lineHeight = 12.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = badge.fg,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                        if (latestUpdate.timestampMs > 0L) {
                                            Text(
                                                text = formatEpochLocal(latestUpdate.timestampMs),
                                                style = SumoTabularTextStyle,
                                                fontSize = 10.5.sp,
                                                lineHeight = 13.sp,
                                                color = SumoColors.MutedText,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = latestUpdate.title,
                                            style = SumoTightTextStyle,
                                            fontSize = 13.5.sp,
                                            lineHeight = 17.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (latestClickable != null) SumoColors.Link else SumoColors.Heading,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (latestClickable != null) {
                                            ChevronGlyph(isLeft = false, color = SumoColors.Link, size = 10.5.dp)
                                        }
                                    }
                                    if (latestUpdate.details.isNotEmpty()) {
                                        Text(
                                            text = latestUpdate.details.joinToString(" · "),
                                            style = SumoTightTextStyle,
                                            fontSize = 12.sp,
                                            lineHeight = 17.sp,
                                            color = SumoColors.TextSecondary
                                        )
                                    }
                                } else {
                                    Text(
                                        text = "初期収録データ",
                                        style = SumoTightTextStyle,
                                        fontSize = 13.sp,
                                        lineHeight = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SumoColors.Heading
                                    )
                                    Text(
                                        text = formatIsoLocal(st.dbBuiltAt)?.let { "ベースデータ作成：$it" }
                                            ?: "初回構築時のベースデータを収録しています",
                                        style = SumoTabularTextStyle,
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp,
                                        color = SumoColors.MutedText
                                    )
                                }
                            }
                        }
                    }

                    // 3. Detailed Encyclopedia Breakdown & Storage
                    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        SectionBanner("収録内訳・ストレージ", horizontalPadding = 0.dp, topPadding = 0.dp, bottomPadding = 7.dp)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(SumoShapes.Md)
                                .background(SumoColors.CardBg)
                                .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
                        ) {
                            AlignedDataRow(
                                label = "最新収録番付",
                                value = st.latestBashoId?.let { formatBashoIdJp(it) } ?: "—",
                                onClick = st.latestBashoId?.let { bid -> { onOpenBanzuke(bid) } }
                            )
                            HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)
                            val latestToriText = if (!st.latestTorikumiBashoId.isNullOrBlank()) {
                                listOf(formatBashoIdJp(st.latestTorikumiBashoId), formatDayLabel(st.latestTorikumiDay))
                                    .filter { it.isNotBlank() }
                                    .joinToString(" ")
                            } else "—"
                            AlignedDataRow(
                                label = "最新取組結果",
                                value = latestToriText,
                                onClick = st.latestTorikumiBashoId?.let { bid ->
                                    { onOpenTorikumi(bid, st.latestTorikumiDay.coerceAtLeast(1)) }
                                }
                            )
                            HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)
                            AlignedDataRow(
                                label = "相撲部屋・協会員",
                                value = "${String.format(Locale.US, "%,d", st.totalHeya)} 部屋 ／ 協会員 ${String.format(Locale.US, "%,d", st.totalHeyaStaff)} 名",
                                onClick = onOpenHeyaList
                            )
                            HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)
                            AlignedDataRow(
                                label = "歴代横綱・大関",
                                value = "横綱 ${st.totalYokozuna} 代 ／ 大関 ${st.totalOzeki} 名（昭和以降）",
                                onClick = onOpenRekidai
                            )
                            HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)
                            AlignedDataRow(
                                label = "優勝・三賞記録",
                                value = "各段優勝 ${String.format(Locale.US, "%,d", st.totalYusho)} 件 ／ 三賞 ${String.format(Locale.US, "%,d", st.totalSansho)} 件",
                                onClick = { onOpenYushoSansho(0) }
                            )
                            HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)
                            AlignedDataRow(
                                label = "決まり手図鑑",
                                value = "${st.totalKimarite} 種（決まり手・非技）",
                                onClick = onOpenKimariteList
                            )
                            HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)
                            AlignedDataRow(
                                label = "体格・改名履歴",
                                value = "体格計測 ${String.format(Locale.US, "%,d", st.totalMeasurements)} 件 ／ 改名 ${String.format(Locale.US, "%,d", st.totalShikonaHistory)} 件"
                            )
                            HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)
                            val imgDetail = buildString {
                                append("${String.format(Locale.US, "%,d", st.imageFileCount)} 枚")
                                if (st.photoRikishiCount > 0 || st.tegataCount > 0) {
                                    append("（写真付力士 ${String.format(Locale.US, "%,d", st.photoRikishiCount)}名")
                                    if (st.tegataCount > 0) append("・手形 ${st.tegataCount}枚")
                                    append("）")
                                }
                            }
                            AlignedDataRow(label = "収録画像", value = imgDetail)
                            HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)
                            val storageText = if (st.imagesSizeMb > 0.05) {
                                String.format(
                                    Locale.US,
                                    "計 %.1f MB（DB %.1f MB ＋ 画像 %.1f MB）",
                                    st.dbSizeMb + st.imagesSizeMb,
                                    st.dbSizeMb,
                                    st.imagesSizeMb
                                )
                            } else {
                                String.format(Locale.US, "DB %.2f MB", st.dbSizeMb)
                            }
                            AlignedDataRow(label = "ストレージ容量", value = storageText)
                            HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)
                            AlignedDataRow(
                                label = "データ出典",
                                value = "日本相撲協会公式・SumoDB・Sumo API"
                            )
                        }
                    }

                    // 4. Full Update Log & History Timeline
                    if (mergedHistory.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                            SectionBanner(
                                title = "更新ログ・履歴",
                                trailing = if (st.appliedPatchCount > 0) "適用パッチ計 ${st.appliedPatchCount} 件" else null,
                                horizontalPadding = 0.dp,
                                topPadding = 0.dp,
                                bottomPadding = 7.dp
                            )
                            val visibleItems = if (historyExpanded) mergedHistory else mergedHistory.take(5)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(SumoShapes.Md)
                                    .background(SumoColors.CardBg)
                                    .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
                            ) {
                                visibleItems.forEachIndexed { idx, entry ->
                                    val rowClick: (() -> Unit)? = entry.bashoId?.let { bid ->
                                        {
                                            if (entry.kind == "live") onOpenTorikumi(bid, 0)
                                            else onOpenBanzuke(bid)
                                        }
                                    }
                                    UpdateHistoryRow(entry = entry, onClick = rowClick)
                                    if (idx < visibleItems.lastIndex || mergedHistory.size > 5) {
                                        HorizontalDivider(color = SumoColors.DividerSubtle, thickness = SumoBorders.Hairline)
                                    }
                                }
                                if (mergedHistory.size > 5) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { historyExpanded = !historyExpanded }
                                            .padding(vertical = 11.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = if (historyExpanded) "履歴を折りたたむ" else "更新ログをすべて表示（全${mergedHistory.size}件）",
                                            style = SumoTightTextStyle,
                                            fontSize = 12.sp,
                                            lineHeight = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SumoColors.Link
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpdateHistoryRow(
    entry: SyncHistoryEntry,
    onClick: (() -> Unit)?
) {
    val badge = styleForUpdateKind(entry.kind, entry.title)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .clip(SumoShapes.Xs)
                    .background(badge.bg)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = badge.label,
                    style = SumoTightTextStyle,
                    fontSize = 10.sp,
                    lineHeight = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = badge.fg,
                    maxLines = 1,
                    softWrap = false
                )
            }
            if (entry.timestampMs > 0L) {
                Text(
                    text = formatEpochLocal(entry.timestampMs),
                    style = SumoTabularTextStyle,
                    fontSize = 11.sp,
                    lineHeight = 13.5.sp,
                    color = SumoColors.MutedText,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = entry.title,
                style = SumoTightTextStyle,
                fontSize = 13.sp,
                lineHeight = 17.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (onClick != null) SumoColors.Link else SumoColors.Heading,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (onClick != null) {
                ChevronGlyph(isLeft = false, color = SumoColors.Link, size = 10.5.dp)
            }
        }
        if (entry.details.isNotEmpty()) {
            Text(
                text = entry.details.joinToString(" · "),
                style = SumoTightTextStyle,
                fontSize = 12.sp,
                lineHeight = 16.5.sp,
                color = SumoColors.TextSecondary
            )
        }
    }
}

@Composable
private fun AlignedDataRow(
    label: String,
    value: String,
    onClick: (() -> Unit)? = null
) {
    val fontScale = LocalDensity.current.fontScale
    val stackVertical = fontScale >= 1.45f
    if (stackVertical) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = label,
                style = SumoTightTextStyle,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Medium,
                color = SumoColors.MutedText
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = value,
                    style = SumoTabularTextStyle,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = if (onClick != null) FontWeight.Bold else FontWeight.Medium,
                    color = if (onClick != null) SumoColors.Link else SumoColors.Heading,
                    modifier = Modifier.weight(1f)
                )
                if (onClick != null) {
                    ChevronGlyph(isLeft = false, color = SumoColors.Link, size = 10.5.dp)
                }
            }
        }
        return
    }

    val labelWidth = (98f * fontScale.coerceIn(1f, 1.18f)).dp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = SumoTightTextStyle,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            color = SumoColors.MutedText,
            modifier = Modifier.width(labelWidth)
        )
        Text(
            text = value,
            style = SumoTabularTextStyle,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = if (onClick != null) FontWeight.Bold else FontWeight.Medium,
            color = if (onClick != null) SumoColors.Link else SumoColors.Heading,
            modifier = Modifier.weight(1f)
        )
        if (onClick != null) {
            Box(
                modifier = Modifier.height((18f * fontScale).dp),
                contentAlignment = Alignment.Center
            ) {
                ChevronGlyph(isLeft = false, color = SumoColors.Link, size = 10.5.dp)
            }
        }
    }
}

@Composable
private fun SyncStatTile(
    label: String,
    value: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    val tileFontScale = LocalDensity.current.fontScale
    val damp = denseFontDamp(tileFontScale, targetMaxScale = 1.12f, minFloor = 0.58f)
    val subDamp = denseFontDamp(tileFontScale, targetMaxScale = 1.35f, minFloor = 0.72f)
    val valueSp = (16f * damp).sp
    Column(
        modifier = modifier
            .clip(SumoShapes.Md)
            .background(SumoColors.CardBg)
            .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            label,
            style = SumoTightTextStyle,
            fontSize = 11.sp,
            lineHeight = 13.5.sp,
            color = SumoColors.MutedText,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            value,
            style = SumoTabularTextStyle,
            fontSize = valueSp,
            lineHeight = (valueSp.value + 3f).sp,
            fontWeight = FontWeight.ExtraBold,
            color = SumoColors.Indigo,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        if (subtitle.isNotBlank()) {
            Text(
                subtitle,
                style = SumoTightTextStyle,
                fontSize = (10.5f * subDamp).sp,
                lineHeight = (13.5f * subDamp).sp,
                color = SumoColors.MutedText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
