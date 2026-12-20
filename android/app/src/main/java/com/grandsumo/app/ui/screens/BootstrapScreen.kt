package com.grandsumo.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.SyncEngine
import com.grandsumo.app.data.SyncProgress
import com.grandsumo.app.ui.theme.SumoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Clean zero-config launch splash. Automatically downloads & unpacks the base offline DB
 * from GitHub Release on first launch (or unpacks local assets if bundled), with retry support.
 */
private val SPLASH_BG_BRUSH = Brush.verticalGradient(listOf(SumoColors.Indigo, Color(0xFF0E172B)))

@Composable
fun LaunchSplashScreen(
    syncEngine: SyncEngine,
    onReady: () -> Boolean
) {
    var progress by remember { mutableStateOf(SyncProgress(true, "データを準備しています...", 0.05f)) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var retryTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(retryTick) {
        errorMsg = null
        progress = SyncProgress(true, "データを準備しています...", 0.05f)
        val res = syncEngine.initializeDatabase { p ->
            progress = p
        }
        res.onSuccess {
            val ready = withContext(Dispatchers.Main) { onReady() }
            if (!ready) {
                errorMsg = "データベースの検証に失敗しました。再試行してください。"
            }
        }.onFailure { err ->
            errorMsg = err.message ?: "初期化エラーが発生しました"
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SPLASH_BG_BRUSH),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp)
                .padding(horizontal = 40.dp)
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(92.dp)) {
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(
                        color = SumoColors.Gold,
                        radius = size.minDimension / 2f - 4.dp.toPx(),
                        center = Offset(size.width / 2f, size.height / 2f),
                        style = Stroke(width = 3.dp.toPx())
                    )
                    drawCircle(
                        color = SumoColors.Crimson,
                        radius = size.minDimension * 0.24f,
                        center = Offset(size.width / 2f, size.height / 2f)
                    )
                }
                Text("相撲", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }

            Text(
                text = "大相撲大鑑",
                color = Color.White,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 4.sp
            )
            Text(
                text = "番付・取組・力士全記録",
                color = SumoColors.Gold.copy(alpha = 0.88f),
                fontSize = 12.sp,
                letterSpacing = 2.sp
            )

            Spacer(Modifier.height(20.dp))

            val err = errorMsg
            if (err != null) {
                Text(
                    text = err,
                    color = Color(0xFFFFB4A8),
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                )
                Button(
                    onClick = { retryTick++ },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SumoColors.Gold,
                        contentColor = SumoColors.Indigo
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("再試行", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            } else {
                val frac = progress.fraction
                if (frac != null) {
                    LinearProgressIndicator(
                        progress = { frac.coerceIn(0f, 1f) },
                        color = SumoColors.Gold,
                        trackColor = Color.White.copy(alpha = 0.16f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                    )
                } else {
                    LinearProgressIndicator(
                        color = SumoColors.Gold,
                        trackColor = Color.White.copy(alpha = 0.16f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                    )
                }
                Text(
                    text = progress.message.ifBlank { "読み込み中..." },
                    color = Color.White.copy(alpha = 0.80f),
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "初回起動時のみデータベース（約70MB）を取得します",
                    color = Color.White.copy(alpha = 0.48f),
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
