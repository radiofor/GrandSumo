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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.SyncEngine
import com.grandsumo.app.data.SyncProgress
import com.grandsumo.app.ui.theme.SumoColors

/**
 * Clean zero-config launch splash. Automatically unpacks bundled offline DB (~1.5s)
 * and immediately enters the app with zero forms or technical jargon!
 */
@Composable
fun LaunchSplashScreen(
    syncEngine: SyncEngine,
    onReady: () -> Unit
) {
    var progress by remember { mutableStateOf(SyncProgress(true, "データを準備しています...", 0.1f)) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val res = syncEngine.unpackBundledDatabase { progress = it }
        res.onSuccess {
            onReady()
        }.onFailure { err ->
            errorMsg = err.message ?: "初期化エラー"
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(SumoColors.Indigo, Color(0xFF0E172B)))),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(horizontal = 40.dp)
        ) {
            // Minimal ceremonial gold dohyo emblem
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
                text = "GRAND SUMO ARCHIVE",
                color = SumoColors.Gold.copy(alpha = 0.85f),
                fontSize = 11.sp,
                letterSpacing = 3.sp
            )

            Spacer(Modifier.height(20.dp))

            if (errorMsg != null) {
                Text(errorMsg!!, color = Color(0xFFFF8A80), fontSize = 13.sp)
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
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 12.sp
                )
            }
        }
    }
}
