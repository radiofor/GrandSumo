package com.grandsumo.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.GrandSumoApp
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.SyncEngine
import com.grandsumo.app.ui.components.InfoKeyValueRow
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.formatBashoIdJp
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalImageReloadTick
import com.grandsumo.app.ui.theme.SumoColors
import java.util.Locale

private val VALID_BASHO_INPUT_REGEX = Regex("^\\d{4}(0[1-9]|1[0-2])$")

@Composable
fun DataSyncScreen(
    app: GrandSumoApp,
    db: SumoDatabase,
    syncEngine: SyncEngine,
    onBack: () -> Unit
) {
    val nav = LocalSumoNavigator.current
    val dataRevision = LocalDataRevision.current
    val imageReloadTick = LocalImageReloadTick.current
    val syncState by app.syncState.collectAsState()
    val progress = syncState.progress

    var stats by remember { mutableStateOf(db.peekOverviewStats()) }
    var urlInput by remember { mutableStateOf(syncEngine.baseUrl) }
    var autoCheck by remember { mutableStateOf(syncEngine.autoCheckOnLaunch) }
    var liveBashoInput by remember { mutableStateOf(stats?.latestBashoId ?: "") }
    var liveDayInput by remember { mutableStateOf("15") }

    LaunchedEffect(dataRevision, imageReloadTick) {
        val st = db.getOverviewStats(forceRefresh = true)
        stats = st
        if (liveBashoInput.isBlank() && !st.latestBashoId.isNullOrBlank()) {
            liveBashoInput = st.latestBashoId
        }
    }

    val dbPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null && !progress.busy) {
            app.startLocalDbImport(uri)
        }
    }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null && !progress.busy) {
            app.startLocalImagesImport(uri)
        }
    }

    val isBashoValid = VALID_BASHO_INPUT_REGEX.matches(liveBashoInput.trim())
    val dayInt = liveDayInput.trim().toIntOrNull()
    val isDayValid = dayInt != null && dayInt in 1..16

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(title = "データ同期・更新管理", onBack = onBack)

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (progress.busy) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SumoColors.IndigoSoft)
                        .border(1.dp, SumoColors.Indigo.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        progress.message.ifBlank { "同期処理を実行中..." },
                        fontSize = 13.sp,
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
            if (!syncState.bannerMessage.isNullOrBlank()) {
                val isErr = syncState.bannerError
                Text(
                    text = syncState.bannerMessage!!,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isErr) SumoColors.RankDown else SumoColors.RefreshGreen,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isErr) SumoColors.CrimsonSoft else SumoColors.RankUpSoft)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }

            stats?.let { st ->
                SectionBanner("ローカルデータベース状況")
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
                            value = st.latestBashoId?.let { "${formatBashoIdJp(it)}（$it）" },
                            onClick = st.latestBashoId?.let { bid -> { nav.openBanzuke(bid) } }
                        )
                        InfoKeyValueRow("データ容量", String.format(Locale.US, "%.2f MB", st.dbSizeMb))
                        InfoKeyValueRow("ローカル画像", "${String.format(Locale.US, "%,d", st.imageFileCount)} ファイル")
                        InfoKeyValueRow("最終増分パッチ", st.lastPatchId ?: "未適用（初期データ）")
                        InfoKeyValueRow("最終取組同期", st.lastLiveSyncAt ?: "なし")
                    }
                }
            }

            // Layer A Controls
            SectionBanner("方式A：クラウド増分パッチ（起動時自動確認）")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SumoColors.CardBg, RoundedCornerShape(10.dp))
                    .border(1.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "アプリ起動時に増分パッチを自動確認",
                        fontSize = 13.sp,
                        color = SumoColors.Text,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    )
                    Switch(
                        checked = autoCheck,
                        onCheckedChange = {
                            autoCheck = it
                            syncEngine.autoCheckOnLaunch = it
                        }
                    )
                }
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("配信ベースURL（自動更新用）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        enabled = !progress.busy,
                        onClick = {
                            syncEngine.baseUrl = urlInput
                            app.startCloudPatchCheck(silentIfNoChange = false)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = SumoColors.Indigo),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 42.dp)
                    ) {
                        Text("今すぐ増分パッチ確認", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                    }
                    OutlinedButton(
                        enabled = !progress.busy && urlInput.isNotBlank(),
                        onClick = {
                            syncEngine.baseUrl = urlInput
                            app.startBaseDownload(includeImages = false)
                        },
                        modifier = Modifier
                            .weight(0.75f)
                            .heightIn(min = 42.dp)
                    ) {
                        Text("全量再取得", fontSize = 12.sp, maxLines = 1)
                    }
                }
            }

            // Layer B Controls
            SectionBanner("方式B：指定場所・日別の即時取組同期")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SumoColors.CardBg, RoundedCornerShape(10.dp))
                    .border(1.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "本場所の取組終了直後に指定日の全6段取組を取得し、ローカルへ即時反映します（優勝争いも自動再計算されます）。",
                    fontSize = 12.sp,
                    color = SumoColors.MutedText
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = liveBashoInput,
                        onValueChange = { s -> liveBashoInput = s.filter { it.isDigit() }.take(6) },
                        label = { Text("場所（例: 202611）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        isError = liveBashoInput.isNotEmpty() && !isBashoValid,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = liveDayInput,
                        onValueChange = { s -> liveDayInput = s.filter { it.isDigit() }.take(2) },
                        label = { Text("日目（1〜15・16=決）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        isError = liveDayInput.isNotEmpty() && !isDayValid,
                        modifier = Modifier.weight(1f)
                    )
                }
                Button(
                    enabled = !progress.busy && isBashoValid && isDayValid,
                    onClick = {
                        app.startDayLiveRefresh(liveBashoInput.trim(), dayInt ?: 15)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SumoColors.RefreshGreen),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 42.dp)
                ) {
                    Text("指定日の最新取組を同期", fontWeight = FontWeight.Bold, color = Color.White)
                }
            }

            SectionBanner("ローカル手動取込")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    enabled = !progress.busy,
                    onClick = { dbPicker.launch(arrayOf("*/*")) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 42.dp)
                ) {
                    Text("データベース取込", fontSize = 12.sp, maxLines = 1)
                }
                OutlinedButton(
                    enabled = !progress.busy,
                    onClick = { zipPicker.launch(arrayOf("application/zip", "*/*")) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 42.dp)
                ) {
                    Text("画像パック取込", fontSize = 12.sp, maxLines = 1)
                }
            }
            Spacer(Modifier.height(24.dp))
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
