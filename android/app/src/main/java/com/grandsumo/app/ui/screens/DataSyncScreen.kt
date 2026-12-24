package com.grandsumo.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.formatBashoIdJp
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalImageReloadTick
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberScrollCaptureTarget
import com.grandsumo.app.ui.theme.SumoColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val LIVE_SYNC_REGEX = Regex("^(\\d{6})_d(\\d+)\\s*\\(([^)]+)\\)$")
private val PATCH_BASHO_REGEX = Regex("^(?:patch_)?(\\d{6})_")
private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", Locale.JAPAN)

private data class FormattedSyncInfo(
    val updatedAtText: String,
    val detailText: String
)

private fun formatReadablePatchDetail(patchId: String): String {
    val m = PATCH_BASHO_REGEX.find(patchId)
    return if (m != null) {
        "${formatBashoIdJp(m.groupValues[1])} クラウド更新"
    } else {
        "クラウド更新（$patchId）"
    }
}

private fun parseReadableSyncInfo(
    lastLiveSyncAt: String?,
    lastPatchId: String?,
    lastPatchUpdatedAt: String?
): FormattedSyncInfo {
    val rawLive = lastLiveSyncAt?.trim().orEmpty()
    val match = LIVE_SYNC_REGEX.matchEntire(rawLive)
    val liveInstant = match?.groupValues?.getOrNull(3)?.let { runCatching { Instant.parse(it) }.getOrNull() }
    val patchInstant = lastPatchUpdatedAt?.trim()?.ifBlank { null }?.let { runCatching { Instant.parse(it) }.getOrNull() }

    val patchIsNewer = !lastPatchId.isNullOrBlank() && (
        match == null ||
            (patchInstant != null && (liveInstant == null || patchInstant.isAfter(liveInstant)))
        )

    if (patchIsNewer && !lastPatchId.isNullOrBlank()) {
        val timeText = patchInstant?.atZone(ZoneId.systemDefault())?.format(LOCAL_TIME_FORMATTER) ?: "適用済み"
        return FormattedSyncInfo(
            updatedAtText = timeText,
            detailText = formatReadablePatchDetail(lastPatchId)
        )
    }
    if (match != null) {
        val bashoId = match.groupValues[1]
        val day = match.groupValues[2].toIntOrNull()
        val iso = match.groupValues[3]
        val timeText = liveInstant?.atZone(ZoneId.systemDefault())?.format(LOCAL_TIME_FORMATTER) ?: iso
        val dayLabel = when {
            day == 16 -> "優勝決定戦"
            day != null && day in 1..15 -> "${day}日目"
            else -> ""
        }
        val detail = listOf(formatBashoIdJp(bashoId), dayLabel).filter { it.isNotBlank() }.joinToString(" ")
        return FormattedSyncInfo(updatedAtText = timeText, detailText = detail)
    }
    return FormattedSyncInfo(updatedAtText = "未更新", detailText = "初期収録データ")
}

@Composable
fun DataSyncScreen(
    db: SumoDatabase,
    onBack: () -> Unit
) {
    val nav = LocalSumoNavigator.current
    val dataRevision = LocalDataRevision.current
    val imageReloadTick = LocalImageReloadTick.current

    var stats by remember { mutableStateOf(db.peekOverviewStats()) }

    LaunchedEffect(dataRevision, imageReloadTick) {
        stats = db.getOverviewStats()
    }

    val syncInfo = remember(stats?.lastLiveSyncAt, stats?.lastPatchId, stats?.lastPatchUpdatedAt) {
        parseReadableSyncInfo(stats?.lastLiveSyncAt, stats?.lastPatchId, stats?.lastPatchUpdatedAt)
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
        Column(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth()
                .padding(horizontal = layout.horizontalPadding, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val st = stats
            if (st == null) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = SumoColors.Indigo,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(28.dp)
                    )
                }
            } else {
                SectionBanner("収録件数", horizontalPadding = 2.dp, topPadding = 4.dp)
                if (layout.contentWidthDp >= 600.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SyncStatTile("収録場所", "${String.format(Locale.US, "%,d", st.totalBasho)} 場所", Modifier.weight(1f))
                        SyncStatTile("収録力士", "${String.format(Locale.US, "%,d", st.totalRikishi)} 名", Modifier.weight(1f))
                        SyncStatTile("番付記録", "${String.format(Locale.US, "%,d", st.totalBanzuke)} 件", Modifier.weight(1f))
                        SyncStatTile("取組記録", "${String.format(Locale.US, "%,d", st.totalTorikumi)} 番", Modifier.weight(1f))
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SyncStatTile("収録場所", "${String.format(Locale.US, "%,d", st.totalBasho)} 場所", Modifier.weight(1f))
                            SyncStatTile("収録力士", "${String.format(Locale.US, "%,d", st.totalRikishi)} 名", Modifier.weight(1f))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SyncStatTile("番付記録", "${String.format(Locale.US, "%,d", st.totalBanzuke)} 件", Modifier.weight(1f))
                            SyncStatTile("取組記録", "${String.format(Locale.US, "%,d", st.totalTorikumi)} 番", Modifier.weight(1f))
                        }
                    }
                }

                SectionBanner("更新・容量情報", horizontalPadding = 2.dp, topPadding = 6.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SumoColors.CardBg)
                        .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                ) {
                    AlignedDataRow(
                        label = "最新収録場所",
                        value = st.latestBashoId?.let { formatBashoIdJp(it) } ?: "—",
                        onClick = st.latestBashoId?.let { bid -> { nav.openBanzuke(bid) } }
                    )
                    HorizontalDivider(color = SumoColors.TableBorder, thickness = 0.6.dp)
                    AlignedDataRow("最終更新日時", syncInfo.updatedAtText)
                    HorizontalDivider(color = SumoColors.TableBorder, thickness = 0.6.dp)
                    AlignedDataRow("最終反映内容", syncInfo.detailText)
                    HorizontalDivider(color = SumoColors.TableBorder, thickness = 0.6.dp)
                    AlignedDataRow("データ容量", String.format(Locale.US, "%.2f MB", st.dbSizeMb))
                    HorizontalDivider(color = SumoColors.TableBorder, thickness = 0.6.dp)
                    AlignedDataRow("収録画像", "${String.format(Locale.US, "%,d", st.imageFileCount)} 枚")
                }
            }

            Spacer(Modifier.height(20.dp))
        }
        }
    }
}

@Composable
private fun AlignedDataRow(
    label: String,
    value: String,
    onClick: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            color = SumoColors.MutedText,
            modifier = Modifier.width(100.dp)
        )
        Text(
            text = value,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = if (onClick != null) FontWeight.Bold else FontWeight.Medium,
            color = if (onClick != null) SumoColors.Link else SumoColors.Heading,
            modifier = Modifier.weight(1f)
        )
        if (onClick != null) {
            Box(
                modifier = Modifier.height(18.dp),
                contentAlignment = Alignment.Center
            ) {
                ChevronGlyph(isLeft = false, color = SumoColors.Link, size = 10.dp)
            }
        }
    }
}

@Composable
private fun SyncStatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(SumoColors.CardBg)
            .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            label,
            style = SumoTightTextStyle,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            color = SumoColors.MutedText,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            value,
            style = SumoTightTextStyle,
            fontSize = 14.5.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.ExtraBold,
            color = SumoColors.Indigo,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}
