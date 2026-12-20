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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.DbOverviewStats
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.SyncEngine
import com.grandsumo.app.data.SyncProgress
import com.grandsumo.app.ui.components.InfoKeyValueRow
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.formatBashoIdJp
import com.grandsumo.app.ui.theme.SumoColors
import kotlinx.coroutines.launch

@Composable
fun DataSyncScreen(
    db: SumoDatabase,
    syncEngine: SyncEngine,
    onBack: () -> Unit,
    onDataUpdated: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var stats by remember { mutableStateOf<DbOverviewStats?>(null) }
    var urlInput by remember { mutableStateOf(syncEngine.baseUrl) }
    var autoCheck by remember { mutableStateOf(syncEngine.autoCheckOnLaunch) }
    var liveBashoInput by remember { mutableStateOf("") }
    var liveDayInput by remember { mutableStateOf("15") }
    var progress by remember { mutableStateOf(SyncProgress()) }
    var logMsg by remember { mutableStateOf<String?>(null) }
    var reloadTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(reloadTick) {
        val st = db.getOverviewStats()
        stats = st
        if (liveBashoInput.isBlank() && !st.latestBashoId.isNullOrBlank()) {
            liveBashoInput = st.latestBashoId
        }
    }

    val dbPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val res = syncEngine.importLocalDatabase(uri) { progress = it }
                progress = SyncProgress()
                res.onSuccess {
                    logMsg = it
                    reloadTick++
                    onDataUpdated()
                }.onFailure { logMsg = "エラー: ${it.message}" }
            }
        }
    }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val res = syncEngine.importLocalImagesZip(uri) { progress = it }
                progress = SyncProgress()
                res.onSuccess {
                    logMsg = it
                    reloadTick++
                    onDataUpdated()
                }.onFailure { logMsg = "エラー: ${it.message}" }
            }
        }
    }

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
                        .background(SumoColors.CardBg, RoundedCornerShape(8.dp))
                        .border(1.dp, SumoColors.Crimson, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(progress.message, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = SumoColors.Crimson)
                    val f = progress.fraction
                    if (f != null) LinearProgressIndicator(progress = { f.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            if (!logMsg.isNullOrBlank()) {
                Text(
                    logMsg!!,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (logMsg!!.contains("エラー") || logMsg!!.contains("失敗")) SumoColors.RankDown else SumoColors.RefreshGreen
                )
            }

            stats?.let { st ->
                SectionBanner("ローカルデータベース状況")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SyncStatTile("収録場所", "${"%,d".format(st.totalBasho)} 場所", Modifier.weight(1f))
                        SyncStatTile("収録力士", "${"%,d".format(st.totalRikishi)} 名", Modifier.weight(1f))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SyncStatTile("番付記録", "${"%,d".format(st.totalBanzuke)} 件", Modifier.weight(1f))
                        SyncStatTile("取組記録", "${"%,d".format(st.totalTorikumi)} 番", Modifier.weight(1f))
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                    ) {
                        InfoKeyValueRow("最新収録場所", st.latestBashoId?.let { "${formatBashoIdJp(it)}（$it）" })
                        InfoKeyValueRow("DBサイズ", String.format("%.2f MB", st.dbSizeMb))
                        InfoKeyValueRow("ローカル画像", "${"%,d".format(st.imageFileCount)} ファイル")
                        InfoKeyValueRow("最終クラウドパッチ", st.lastPatchId ?: "未適用（初期ベース）")
                        InfoKeyValueRow("最終リアルタイム同期", st.lastLiveSyncAt ?: "なし")
                    }
                }
            }

            // Layer A Controls
            SectionBanner("方式A：クラウド増分パッチ（起動時自動チェック）")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SumoColors.CardBg, RoundedCornerShape(8.dp))
                    .border(1.dp, SumoColors.TableBorder, RoundedCornerShape(8.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("アプリ起動時に増分パッチを自動確認", fontSize = 13.sp, color = SumoColors.Text)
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
                    label = { Text("配信ベースURL（manifest.json配置先）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        enabled = !progress.busy,
                        onClick = {
                            syncEngine.baseUrl = urlInput
                            scope.launch {
                                val res = syncEngine.checkAndApplyCloudPatches { progress = it }
                                progress = SyncProgress()
                                res.onSuccess {
                                    logMsg = it
                                    reloadTick++
                                    onDataUpdated()
                                }.onFailure { logMsg = "確認失敗: ${it.message}" }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = SumoColors.Crimson),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("今すぐ増分パッチ確認", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        enabled = !progress.busy && urlInput.isNotBlank(),
                        onClick = {
                            syncEngine.baseUrl = urlInput
                            scope.launch {
                                val res = syncEngine.downloadBasePackage(includeImages = false) { progress = it }
                                progress = SyncProgress()
                                res.onSuccess {
                                    logMsg = it
                                    reloadTick++
                                    onDataUpdated()
                                }.onFailure { logMsg = "取得失敗: ${it.message}" }
                            }
                        }
                    ) {
                        Text("全量再取得", fontSize = 12.sp)
                    }
                }
            }

            // Layer B Controls
            SectionBanner("方式B：開催中場所のリアルタイム取組同期")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SumoColors.CardBg, RoundedCornerShape(8.dp))
                    .border(1.dp, SumoColors.TableBorder, RoundedCornerShape(8.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "本場所の取組終了直後に SumoDB から指定日の全6段取組を直接取得し、ローカルDBへ即時反映します（優勝争いも自動再計算されます）。",
                    fontSize = 12.sp,
                    color = SumoColors.MutedText
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = liveBashoInput,
                        onValueChange = { liveBashoInput = it },
                        label = { Text("場所 (YYYYMM)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = liveDayInput,
                        onValueChange = { liveDayInput = it },
                        label = { Text("日目 (1-15 / 16=決)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Button(
                    enabled = !progress.busy && liveBashoInput.length == 6,
                    onClick = {
                        val dayInt = liveDayInput.toIntOrNull()?.coerceIn(1, 16) ?: 15
                        scope.launch {
                            val res = syncEngine.refreshDayLive(liveBashoInput, dayInt) { progress = it }
                            progress = SyncProgress()
                            res.onSuccess {
                                logMsg = it
                                reloadTick++
                                onDataUpdated()
                            }.onFailure { logMsg = "リアルタイム更新失敗: ${it.message}" }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SumoColors.RefreshGreen),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("指定日の最新取組を直接同期", fontWeight = FontWeight.Bold)
                }
            }

            SectionBanner("ローカル手動インポート")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    enabled = !progress.busy,
                    onClick = { dbPicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("DB取込 (.db/.gz)", fontSize = 12.sp)
                }
                OutlinedButton(
                    enabled = !progress.busy,
                    onClick = { zipPicker.launch(arrayOf("application/zip", "*/*")) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("画像ZIP取込", fontSize = 12.sp)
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
