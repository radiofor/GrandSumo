package com.grandsumo.app.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.BootstrapProgress
import com.grandsumo.app.data.BootstrapStage
import com.grandsumo.app.data.SyncEngine
import com.grandsumo.app.ui.components.CheckIconGlyph
import com.grandsumo.app.ui.theme.SumoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Mandatory first-launch database setup screen with HTTP Range resumable download,
 * SHA-256 verification, SQLite integrity validation, and Pause/Resume support.
 * Prevents entering the main app until the full database is verified complete.
 */
private val SPLASH_BG_BRUSH = Brush.verticalGradient(listOf(SumoColors.Indigo, Color(0xFF0B1222)))
private val CARD_BG = Color(0xFF1A2947)
private val CARD_BORDER = Color(0xFF2E436E)
private val CARD_SHAPE = RoundedCornerShape(16.dp)
private val BUTTON_SHAPE = RoundedCornerShape(10.dp)
private val PILL_SHAPE = RoundedCornerShape(999.dp)

private fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

private fun formatMb(bytes: Long): String =
    String.format(Locale.US, "%.1f MB", bytes.coerceAtLeast(0L) / 1048576.0)

private fun formatSpeed(bps: Long): String = when {
    bps >= 1048576L -> String.format(Locale.US, "%.1f MB/s", bps / 1048576.0)
    bps >= 1024L -> String.format(Locale.US, "%.0f KB/s", bps / 1024.0)
    else -> ""
}

@Composable
fun LaunchSplashScreen(
    syncEngine: SyncEngine,
    onReady: () -> Boolean
) {
    val context = LocalContext.current
    val initialPartial = remember { syncEngine.peekPartialDbDownloadBytes() }

    var progress by remember {
        mutableStateOf(
            BootstrapProgress(
                stage = BootstrapStage.Checking,
                message = "最新のデータベース情報を確認中...",
                fraction = if (initialPartial.first > 0L && initialPartial.second > 0L) {
                    (initialPartial.first.toFloat() / initialPartial.second.toFloat()).coerceIn(0f, 0.99f)
                } else {
                    null
                },
                downloadedBytes = initialPartial.first,
                totalBytes = initialPartial.second,
                resumedFromBytes = initialPartial.first
            )
        )
    }
    var isPaused by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var runTick by remember { mutableIntStateOf(0) }

    val isActiveWork = !isPaused && errorMsg == null && progress.stage != BootstrapStage.Ready

    // Keep screen awake while actively downloading/extracting so the OS does not kill the socket mid-download
    DisposableEffect(context, isActiveWork) {
        val window = context.findActivity()?.window
        if (isActiveWork) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    LaunchedEffect(runTick, isPaused) {
        if (isPaused) {
            val (saved, total) = withContext(Dispatchers.IO) { syncEngine.peekPartialDbDownloadBytes() }
            val frac = if (total > 0L && saved > 0L) (saved.toFloat() / total.toFloat()).coerceIn(0f, 1f) else progress.fraction
            progress = progress.copy(
                stage = BootstrapStage.Paused,
                message = "ダウンロードを一時停止しました",
                fraction = frac,
                downloadedBytes = saved.coerceAtLeast(progress.downloadedBytes),
                totalBytes = total.coerceAtLeast(progress.totalBytes),
                speedBytesPerSec = 0L
            )
            return@LaunchedEffect
        }

        errorMsg = null
        try {
            val res = syncEngine.initializeDatabase { p ->
                progress = p
            }
            res.onSuccess {
                val ready = withContext(Dispatchers.Main) { onReady() }
                if (!ready) {
                    errorMsg = "データベースの完全性検証に失敗しました。再試行してください。"
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val (saved, total) = withContext(Dispatchers.IO) { syncEngine.peekPartialDbDownloadBytes() }
                progress = progress.copy(
                    downloadedBytes = saved,
                    totalBytes = total.coerceAtLeast(progress.totalBytes),
                    speedBytesPerSec = 0L
                )
                errorMsg = friendlyErrorMessage(err)
            }
        } catch (ce: CancellationException) {
            throw ce
        }
    }

    val targetFraction = progress.fraction?.coerceIn(0f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction ?: 0f,
        animationSpec = tween(durationMillis = 220),
        label = "bootstrap_progress"
    )

    val activeStepIndex = when (progress.stage) {
        BootstrapStage.Checking, BootstrapStage.Downloading, BootstrapStage.Paused -> 0
        BootstrapStage.Verifying -> 1
        BootstrapStage.Extracting, BootstrapStage.Validating -> 2
        BootstrapStage.Ready -> 3
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SPLASH_BG_BRUSH)
            .systemBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .padding(horizontal = 24.dp, vertical = 20.dp)
        ) {
            // Brand emblem & title
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(84.dp)) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawCircle(
                            color = SumoColors.Gold,
                            radius = size.minDimension / 2f - 4.dp.toPx(),
                            center = Offset(size.width / 2f, size.height / 2f),
                            style = Stroke(width = 3.dp.toPx())
                        )
                        drawCircle(
                            color = SumoColors.Crimson,
                            radius = size.minDimension * 0.25f,
                            center = Offset(size.width / 2f, size.height / 2f)
                        )
                    }
                    Text("相撲", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }

                Text(
                    text = "大相撲大鑑",
                    color = Color.White,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 4.sp
                )
                Text(
                    text = "初回データベース準備",
                    color = SumoColors.Gold.copy(alpha = 0.90f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.5.sp
                )
            }

            // Setup progress card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CARD_SHAPE)
                    .background(CARD_BG)
                    .border(1.dp, CARD_BORDER, CARD_SHAPE)
                    .padding(horizontal = 18.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 3-Step indicator row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StepBadge(index = 1, label = "取得", state = stepState(0, activeStepIndex))
                    StepConnector(completed = activeStepIndex > 0, modifier = Modifier.weight(1f))
                    StepBadge(index = 2, label = "検証", state = stepState(1, activeStepIndex))
                    StepConnector(completed = activeStepIndex > 1, modifier = Modifier.weight(1f))
                    StepBadge(index = 3, label = "展開", state = stepState(2, activeStepIndex))
                }

                // Current status title + percentage
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (errorMsg != null) "通信エラーにより中断しました" else progress.message,
                        color = if (errorMsg != null) Color(0xFFFFB4A8) else Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    if (targetFraction != null) {
                        Text(
                            text = "${(animatedFraction * 100f).toInt().coerceIn(0, 100)}%",
                            color = SumoColors.Gold,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }

                // Progress bar
                if (targetFraction != null) {
                    LinearProgressIndicator(
                        progress = { animatedFraction },
                        color = if (errorMsg != null) SumoColors.Crimson else SumoColors.Gold,
                        trackColor = Color.White.copy(alpha = 0.14f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )
                } else {
                    LinearProgressIndicator(
                        color = SumoColors.Gold,
                        trackColor = Color.White.copy(alpha = 0.14f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )
                }

                // Telemetry row (MB / Total MB + live speed)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val volumeText = when {
                        progress.totalBytes > 0L -> "${formatMb(progress.downloadedBytes)} / ${formatMb(progress.totalBytes)}"
                        progress.downloadedBytes > 0L -> formatMb(progress.downloadedBytes)
                        else -> "接続中..."
                    }
                    Text(
                        text = volumeText,
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    val speedText = if (isActiveWork && progress.stage == BootstrapStage.Downloading) {
                        formatSpeed(progress.speedBytesPerSec)
                    } else {
                        ""
                    }
                    if (speedText.isNotBlank()) {
                        Text(
                            text = speedText,
                            color = SumoColors.Gold.copy(alpha = 0.92f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                // Resumable badge (shown when resuming or holding saved progress)
                if (progress.resumedFromBytes > 0L && progress.stage == BootstrapStage.Downloading && errorMsg == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(SumoColors.Gold.copy(alpha = 0.14f))
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "レジューム対応：前回の続き（${formatMb(progress.resumedFromBytes)} 済）から再開中",
                            color = SumoColors.Gold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                // Error box OR Pause / Resume controls
                val err = errorMsg
                if (err != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(SumoColors.Crimson.copy(alpha = 0.16f))
                            .border(0.8.dp, SumoColors.Crimson.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = err,
                            color = Color(0xFFFFCFC8),
                            fontSize = 12.sp,
                            lineHeight = 18.sp
                        )
                        if (progress.downloadedBytes > 0L) {
                            Text(
                                text = "ダウンロード済み ${formatMb(progress.downloadedBytes)} は保持されています。再試行すると続きから再開します。",
                                color = SumoColors.Gold.copy(alpha = 0.92f),
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            )
                        }
                    }

                    Button(
                        onClick = {
                            isPaused = false
                            errorMsg = null
                            runTick++
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SumoColors.Gold,
                            contentColor = SumoColors.Indigo
                        ),
                        shape = BUTTON_SHAPE,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                    ) {
                        Text(
                            text = if (progress.downloadedBytes > 0L) "続きから再試行" else "再試行",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                    }
                } else if (isPaused) {
                    Button(
                        onClick = {
                            isPaused = false
                            runTick++
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SumoColors.Gold,
                            contentColor = SumoColors.Indigo
                        ),
                        shape = BUTTON_SHAPE,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                    ) {
                        Text(
                            text = if (progress.downloadedBytes > 0L) "続きからダウンロードを再開" else "ダウンロードを開始",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                    }
                } else if (progress.stage == BootstrapStage.Downloading) {
                    OutlinedButton(
                        onClick = { isPaused = true },
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White.copy(alpha = 0.88f)),
                        shape = BUTTON_SHAPE,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                    ) {
                        Text("一時停止（途中保存）", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                    }
                }
            }

            // Reassuring footer note
            Text(
                text = "全場所の番付・取組データベース（約72MB）の取得と整合性検証が完了すると自動的に開始します。\n通信が途切れても次回起動時に続きから再開されます。",
                color = Color.White.copy(alpha = 0.56f),
                fontSize = 11.sp,
                lineHeight = 17.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

private enum class StepState { Pending, Active, Done }

private fun stepState(stepIndex: Int, activeStepIndex: Int): StepState = when {
    activeStepIndex > stepIndex -> StepState.Done
    activeStepIndex == stepIndex -> StepState.Active
    else -> StepState.Pending
}

@Composable
private fun StepBadge(index: Int, label: String, state: StepState) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val circleBg = when (state) {
            StepState.Done -> SumoColors.Gold
            StepState.Active -> SumoColors.Gold.copy(alpha = 0.22f)
            StepState.Pending -> Color.White.copy(alpha = 0.08f)
        }
        val circleBorder = when (state) {
            StepState.Done, StepState.Active -> SumoColors.Gold
            StepState.Pending -> Color.White.copy(alpha = 0.24f)
        }
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(circleBg)
                .border(1.dp, circleBorder, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (state == StepState.Done) {
                CheckIconGlyph(color = SumoColors.Indigo, size = 12.dp)
            } else {
                Text(
                    text = index.toString(),
                    color = if (state == StepState.Active) SumoColors.Gold else Color.White.copy(alpha = 0.55f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Text(
            text = label,
            color = when (state) {
                StepState.Done -> SumoColors.Gold
                StepState.Active -> Color.White
                StepState.Pending -> Color.White.copy(alpha = 0.50f)
            },
            fontSize = 12.sp,
            fontWeight = if (state == StepState.Active) FontWeight.Bold else FontWeight.Medium
        )
    }
}

@Composable
private fun StepConnector(completed: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .padding(horizontal = 8.dp)
            .height(1.5.dp)
            .clip(PILL_SHAPE)
            .background(if (completed) SumoColors.Gold else Color.White.copy(alpha = 0.16f))
    )
}

private fun friendlyErrorMessage(err: Throwable): String {
    val raw = err.message.orEmpty()
    return when {
        err is java.net.UnknownHostException || raw.contains("Unable to resolve host", ignoreCase = true) ->
            "ネットワークに接続できません。Wi-Fiまたはモバイル通信を確認してください。"
        err is java.net.SocketTimeoutException || raw.contains("timed out", ignoreCase = true) ->
            "通信がタイムアウトしました。電波状況の良い場所で再試行してください。"
        raw.isNotBlank() -> raw
        else -> "データベースの初期化に失敗しました。再試行してください。"
    }
}
