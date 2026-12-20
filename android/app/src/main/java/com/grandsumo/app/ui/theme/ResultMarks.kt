package com.grandsumo.app.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Crisp vector-drawn sumo star glyphs with refined modern contrast. */
@Composable
fun ResultMarkGlyph(mark: Char, size: Dp = 10.dp, color: Color = SumoColors.Indigo) {
    Canvas(Modifier.size(size)) {
        val stroke = (this.size.minDimension * 0.15f).coerceAtLeast(1.3.dp.toPx())
        val centre = Offset(this.size.width / 2f, this.size.height / 2f)
        when (mark) {
            '★' -> {
                // Radiant 5-point Kinboshi golden star with subtle antique-gold outline
                val outerR = this.size.minDimension * 0.50f
                val innerR = outerR * 0.44f
                val starPath = Path().apply {
                    for (i in 0 until 10) {
                        val angle = -PI / 2.0 + i * PI / 5.0
                        val r = if (i % 2 == 0) outerR else innerR
                        val x = centre.x + (r * cos(angle)).toFloat()
                        val y = centre.y + (r * sin(angle)).toFloat()
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                    close()
                }
                drawPath(starPath, color = Color(0xFFF0BE3B))
                drawPath(
                    starPath,
                    color = Color(0xFFA6740C),
                    style = Stroke(width = (stroke * 0.65f).coerceAtLeast(0.9.dp.toPx()), join = StrokeJoin.Round)
                )
            }
            '○' -> drawCircle(color, radius = (this.size.minDimension - stroke) / 2f, center = centre, style = Stroke(stroke))
            '●' -> drawCircle(color, radius = this.size.minDimension / 2f, center = centre)
            '□' -> drawRect(color, topLeft = Offset(stroke / 2f, stroke / 2f), size = Size(this.size.width - stroke, this.size.height - stroke), style = Stroke(stroke))
            '■' -> drawRect(color)
            '△' -> drawCircle(SumoColors.Gold, radius = (this.size.minDimension - stroke) / 2f, center = centre, style = Stroke(stroke))
            else -> drawLine(SumoColors.MutedText.copy(alpha = 0.55f), Offset(1f, centre.y), Offset(this.size.width - 1f, centre.y), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

@Composable
fun HoshiStrip(
    hoshiStr: String?,
    glyphSize: Dp = 9.dp,
    gap: Dp = 2.dp
) {
    if (hoshiStr.isNullOrBlank()) return
    Row(
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.CenterVertically
    ) {
        hoshiStr.forEach { ch ->
            if (ch in setOf('★', '○', '●', '□', '■', '休', '-', '—', '△')) {
                Box(Modifier.size(glyphSize + 2.dp), contentAlignment = Alignment.Center) {
                    ResultMarkGlyph(ch, glyphSize)
                }
            }
        }
    }
}
