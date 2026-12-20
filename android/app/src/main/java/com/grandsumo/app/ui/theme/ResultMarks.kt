package com.grandsumo.app.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val KINBOSHI_FILL = Color(0xFFF0BE3B)
private val KINBOSHI_STROKE = Color(0xFFA6740C)

private fun isHoshiMark(ch: Char): Boolean = when (ch) {
    '★', '○', '●', '□', '■', '休', '-', '—', '–', '△' -> true
    else -> false
}

private fun DrawScope.drawResultGlyphAt(
    mark: Char,
    cx: Float,
    cy: Float,
    dim: Float,
    color: Color
) {
    val stroke = (dim * 0.15f).coerceAtLeast(1.3.dp.toPx())
    val half = dim / 2f
    val centre = Offset(cx, cy)
    when (mark) {
        '★' -> {
            // Radiant 5-point Kinboshi golden star inset by half-stroke so tips never clip
            val starStroke = (stroke * 0.65f).coerceAtLeast(0.9.dp.toPx())
            val outerR = (dim * 0.50f - starStroke * 0.5f).coerceAtLeast(1f)
            val innerR = outerR * 0.44f
            val starPath = Path().apply {
                for (i in 0 until 10) {
                    val angle = -PI / 2.0 + i * PI / 5.0
                    val r = if (i % 2 == 0) outerR else innerR
                    val x = cx + (r * cos(angle)).toFloat()
                    val y = cy + (r * sin(angle)).toFloat()
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
            drawPath(starPath, color = KINBOSHI_FILL)
            drawPath(
                starPath,
                color = KINBOSHI_STROKE,
                style = Stroke(width = starStroke, join = StrokeJoin.Round)
            )
        }
        '○' -> drawCircle(
            color = color,
            radius = (dim - stroke) / 2f,
            center = centre,
            style = Stroke(stroke)
        )
        '●' -> drawCircle(
            color = color,
            radius = half,
            center = centre
        )
        '□' -> drawRect(
            color = color,
            topLeft = Offset(cx - half + stroke / 2f, cy - half + stroke / 2f),
            size = Size(dim - stroke, dim - stroke),
            style = Stroke(stroke)
        )
        '■' -> drawRect(
            color = color,
            topLeft = Offset(cx - half, cy - half),
            size = Size(dim, dim)
        )
        '△' -> {
            // Traditional draw / hikiwake equilateral triangle in dark ink
            val r = (dim - stroke) / 2f
            val tri = Path().apply {
                moveTo(cx, cy - r * 0.92f)
                lineTo(cx + r * 0.95f, cy + r * 0.78f)
                lineTo(cx - r * 0.95f, cy + r * 0.78f)
                close()
            }
            drawPath(tri, color = color, style = Stroke(width = stroke, join = StrokeJoin.Round))
        }
        else -> drawLine(
            color = SumoColors.MutedText.copy(alpha = 0.55f),
            start = Offset(cx - half + 1f, cy),
            end = Offset(cx + half - 1f, cy),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** Crisp vector-drawn sumo star glyph with classic dark-ink white stars and Kinboshi golden star. */
@Composable
fun ResultMarkGlyph(mark: Char, size: Dp = 10.dp, color: Color = SumoColors.Indigo) {
    Canvas(Modifier.size(size)) {
        drawResultGlyphAt(
            mark = mark,
            cx = this.size.width / 2f,
            cy = this.size.height / 2f,
            dim = this.size.minDimension,
            color = color
        )
    }
}

/**
 * Single-Canvas 15-day star strip (renders all days in 1 layout node instead of 30+ composables).
 */
@Composable
fun HoshiStrip(
    hoshiStr: String?,
    glyphSize: Dp = 9.dp,
    gap: Dp = 2.dp,
    color: Color = SumoColors.Indigo
) {
    val marks = remember(hoshiStr) {
        if (hoshiStr.isNullOrBlank()) emptyList()
        else hoshiStr.filter(::isHoshiMark).toList()
    }
    if (marks.isEmpty()) return
    val cellSize = glyphSize + 2.dp
    val totalWidth = cellSize * marks.size + gap * (marks.size - 1).coerceAtLeast(0)
    Canvas(
        modifier = Modifier
            .width(totalWidth)
            .height(cellSize)
    ) {
        val cellPx = cellSize.toPx()
        val glyphPx = glyphSize.toPx()
        val gapPx = gap.toPx()
        val cy = size.height / 2f
        marks.forEachIndexed { idx, ch ->
            val cx = idx * (cellPx + gapPx) + cellPx / 2f
            drawResultGlyphAt(ch, cx, cy, glyphPx, color)
        }
    }
}
