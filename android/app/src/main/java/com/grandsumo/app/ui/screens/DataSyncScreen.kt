package com.grandsumo.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.GrandSumoApp
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.components.InfoKeyValueRow
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.formatBashoIdJp
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalImageReloadTick
import com.grandsumo.app.ui.theme.SumoColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val LIVE_SYNC_REGEX = Regex("^(\\d{6})_d(\\d+)\\s*\\(([^)]+)\\)$")
private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", Locale.JAPAN)

private data class FormattedSyncInfo(
    val updatedAtText: String,
    val detailText: String
)

private fun parseReadableSyncInfo(lastLiveSyncAt: String?, lastPatchId: String?): FormattedSyncInfo {
    val rawLive = lastLiveSyncAt?.trim().orEmpty()
    val match = LIVE_SYNC_REGEX.matchEntire(rawLive)
    if (match != null) {
        val bashoId = match.groupValues[1]
        val day = match.groupValues[2].toIntOrNull()
        val iso = match.groupValues[3]
        val timeText = runCatching {
            Instant.parse(iso).atZone(ZoneId.systemDefault()).format(LOCAL_TIME_FORMATTER)
        }.getOrElse { iso }
        val dayLabel = when {
            day == 16 -> "優勝決定戦"
            day != null && day in 1..15 -> "${day}日目"
            else -> ""
        }
        val detail = listOf(formatBashoIdJp(bashoId), dayLabel).filter { it.isNotBlank() }.joinToString(" ")
        return FormattedSyncInfo(updatedAtText = timeText, detailText = detail)
    }
    if (!lastPatchId.isNullOrBlank()) {
        return FormattedSyncInfo(updatedAtText = "適用済み", detailText = lastPatchId)
    }
    return FormattedSyncInfo(updatedAtText = "未更新", detailText = "初期収録データ")
}

@Composable
fun DataSyncScreen(
    app: GrandSumoApp,
    db: SumoDatabase,
    onBack: () -> Unit
) {
    val nav = LocalSumoNavigator.current
    val dataRevision = LocalDataRevision.current
    val imageReloadTick = LocalImageReloadTick.current
    val syncState by app.syncState.collectAsState()
    val progress = syncState.progress

    var stats by remember { mutableStateOf(db.peekOverviewStats()) }

    LaunchedEffect(dataRevision, imageReloadTick) {
        stats = db.getOverviewStats(forceRefresh = true)
    }

    val syncInfo = remember(stats?.lastLiveSyncAt, stats?.lastPatchId) {
        parseReadableSyncInfo(stats?.lastLiveSyncAt, stats?.lastPatchId)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(title = "データ更新・収録状況", onBack = onBack)

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SectionBanner("最新データ取得")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SumoColors.CardBg)
                    .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "番付・取組・力士データを最新状態に更新します。",
                    fontSize = 13.sp,
                    color = SumoColors.MutedText
                )

                if (progress.busy) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(SumoColors.IndigoSoft)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            progress.message.ifBlank { "最新データを確認中..." },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = SumoColors.Indigo
                        )
                        val f = progress.fraction
                        if (f != null) {
                            LinearProgressIndicator(
                                progress = { f.coerceIn(0f, 1f) },
                                color = SumoColors.Indigo,
                                trackColor = SumoColors.CardBg,
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(
                                color = SumoColors.Indigo,
                                trackColor = SumoColors.CardBg,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                val bannerMsg = syncState.bannerMessage
                if (!bannerMsg.isNullOrBlank()) {
                    val isErr = syncState.bannerError
                    val jumpTarget = syncState.latestJumpTarget
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isErr) SumoColors.CrimsonSoft else SumoColors.RankUpSoft)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = bannerMsg,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isErr) SumoColors.RankDown else SumoColors.RefreshGreen,
                            modifier = Modifier.weight(1f)
                        )
                        if (!isErr && jumpTarget != null) {
                            Text(
                                text = "取組を見る",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.Indigo,
                                modifier = Modifier
                                    .padding(start = 8.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(SumoColors.CardBg)
                                    .border(0.8.dp, SumoColors.Indigo.copy(alpha = 0.25f), RoundedCornerShape(6.dp))
                                    .clickable {
                                        app.dismissBanner()
                                        nav.openTorikumi(jumpTarget.first, 1, jumpTarget.second)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                Button(
                    enabled = !progress.busy,
                    onClick = { app.startUnifiedRefresh() },
                    colors = ButtonDefaults.buttonColors(containerColor = SumoColors.Indigo),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 46.dp)
                ) {
                    Text(
                        text = if (progress.busy) "更新中..." else "最新データを取得",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }

            stats?.let { st ->
                SectionBanner("収録データ状況")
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
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        InfoKeyValueRow(
                            key = "最新収録場所",
                            value = st.latestBashoId?.let { formatBashoIdJp(it) },
                            onClick = st.latestBashoId?.let { bid -> { nav.openBanzuke(bid) } }
                        )
                        InfoKeyValueRow("最終更新日時", syncInfo.updatedAtText)
                        InfoKeyValueRow("最終反映内容", syncInfo.detailText)
                        InfoKeyValueRow("データ容量", String.format(Locale.US, "%.2f MB", st.dbSizeMb))
                        InfoKeyValueRow("収録画像", "${String.format(Locale.US, "%,d", st.imageFileCount)} 枚")
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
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
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(label, fontSize = 11.sp, color = SumoColors.MutedText)
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = SumoColors.Indigo)
    }
}
