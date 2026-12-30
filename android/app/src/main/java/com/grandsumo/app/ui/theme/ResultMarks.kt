package com.grandsumo.app.ui.theme

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val KINBOSHI_FILL = Color(0xFFF0BE3B)
private val KINBOSHI_STROKE = Color(0xFFA6740C)
private val DASH_MUTED = Color(0xFF5D6A82).copy(alpha = 0.55f)

// Precomputed 10-vertex unit star coordinates (zero trig in draw phase)
private val STAR_UNIT_X = FloatArray(10) { i ->
    val r = if (i % 2 == 0) 1f else 0.44f
    (r * cos(-PI / 2.0 + i * PI / 5.0)).toFloat()
}
private val STAR_UNIT_Y = FloatArray(10) { i ->
    val r = if (i % 2 == 0) 1f else 0.44f
    (r * sin(-PI / 2.0 + i * PI / 5.0)).toFloat()
}

private fun isHoshiMark(ch: Char): Boolean = when (ch) {
    '★', '☆', '○', '●', '□', '■', '休', '-', '—', '–', '△', '?' -> true
    else -> false
}

private class CachedGlyphGeom(
    val dim: Float,
    val half: Float,
    val strokePx: Float,
    val strokeStyle: Stroke,
    val starStrokeStyle: Stroke,
    val triStrokeStyle: Stroke,
    val circleRingRadius: Float,
    val boxSize: Size,
    val boxOffset: Float,
    val starPath: Path,
    val triPath: Path
)

private fun buildGlyphGeom(dim: Float, minStrokePx: Float, minStarStrokePx: Float): CachedGlyphGeom {
    val strokePx = (dim * 0.15f).coerceAtLeast(minStrokePx)
    val starStrokePx = (strokePx * 0.65f).coerceAtLeast(minStarStrokePx)
    val outerR = (dim * 0.56f - starStrokePx * 0.5f).coerceAtLeast(1f)
    val starPath = Path().apply {
        for (i in 0 until 10) {
            val x = outerR * STAR_UNIT_X[i]
            val y = outerR * STAR_UNIT_Y[i]
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
    val triR = (dim - strokePx) / 2f
    val triPath = Path().apply {
        moveTo(0f, -triR * 0.92f)
        lineTo(triR * 0.95f, triR * 0.78f)
        lineTo(-triR * 0.95f, triR * 0.78f)
        close()
    }
    return CachedGlyphGeom(
        dim = dim,
        half = dim / 2f,
        strokePx = strokePx,
        strokeStyle = Stroke(strokePx),
        starStrokeStyle = Stroke(width = starStrokePx, join = StrokeJoin.Round),
        triStrokeStyle = Stroke(width = strokePx, join = StrokeJoin.Round),
        circleRingRadius = (dim - strokePx) / 2f,
        boxSize = Size(dim - strokePx, dim - strokePx),
        boxOffset = -dim / 2f + strokePx / 2f,
        starPath = starPath,
        triPath = triPath
    )
}

private fun DrawScope.drawCachedGlyphAt(
    mark: Char,
    cx: Float,
    cy: Float,
    geom: CachedGlyphGeom,
    color: Color
) {
    val centre = Offset(cx, cy)
    when (mark) {
        '★', '☆' -> translate(cx, cy) {
            drawPath(geom.starPath, color = KINBOSHI_FILL)
            drawPath(geom.starPath, color = KINBOSHI_STROKE, style = geom.starStrokeStyle)
        }
        '○' -> drawCircle(
            color = color,
            radius = geom.circleRingRadius,
            center = centre,
            style = geom.strokeStyle
        )
        '●' -> drawCircle(
            color = color,
            radius = geom.half,
            center = centre
        )
        '□' -> drawRect(
            color = color,
            topLeft = Offset(cx + geom.boxOffset, cy + geom.boxOffset),
            size = geom.boxSize,
            style = geom.strokeStyle
        )
        '■' -> drawRect(
            color = color,
            topLeft = Offset(cx - geom.half, cy - geom.half),
            size = Size(geom.dim, geom.dim)
        )
        '△' -> translate(cx, cy) {
            drawPath(geom.triPath, color = color, style = geom.triStrokeStyle)
        }
        else -> drawLine(
            color = DASH_MUTED,
            start = Offset(cx - geom.half + 1f, cy),
            end = Offset(cx + geom.half - 1f, cy),
            strokeWidth = geom.strokePx,
            cap = StrokeCap.Round
        )
    }
}

/** Crisp vector-drawn sumo star glyph with zero per-frame Path/Stroke allocations. */
@Composable
fun ResultMarkGlyph(mark: Char, size: Dp = 10.dp, color: Color = SumoColors.Indigo) {
    Spacer(
        Modifier.size(size).drawWithCache {
            val geom = buildGlyphGeom(
                dim = this.size.minDimension,
                minStrokePx = 1.3.dp.toPx(),
                minStarStrokePx = 0.9.dp.toPx()
            )
            val cx = this.size.width / 2f
            val cy = this.size.height / 2f
            onDrawBehind {
                drawCachedGlyphAt(mark, cx, cy, geom, color)
            }
        }
    )
}

/**
 * Single-node 15-day star strip with cached Path/Stroke geometry (zero allocations during 120Hz scroll).
 */
@Composable
fun HoshiStrip(
    hoshiStr: String?,
    glyphSize: Dp = 9.dp,
    gap: Dp = 2.dp,
    color: Color = SumoColors.Indigo,
    fillWidth: Boolean = false,
    minSlots: Int = 0
) {
    val marks = remember(hoshiStr) {
        if (hoshiStr.isNullOrBlank()) ""
        else buildString(hoshiStr.length) {
            for (ch in hoshiStr) if (isHoshiMark(ch)) append(ch)
        }
    }
    if (marks.isEmpty()) return
    val cellSize = glyphSize * 1.15f
    val totalWidth = cellSize * marks.length + gap * (marks.length - 1).coerceAtLeast(0)
    Spacer(
        modifier = (if (fillWidth) Modifier.fillMaxWidth() else Modifier.width(totalWidth))
            .height(cellSize)
            .drawWithCache {
                val desiredCellPx = cellSize.toPx()
                val desiredGlyphPx = glyphSize.toPx()
                val slotCount = if (fillWidth) maxOf(marks.length, minSlots).coerceAtLeast(1) else marks.length
                val (cellPx, glyphPx, step) = if (fillWidth && slotCount > 1) {
                    val maxCell = (size.width / slotCount).coerceAtLeast(1f)
                    val actualCell = minOf(desiredCellPx, maxCell)
                    val actualGlyph = desiredGlyphPx * (actualCell / desiredCellPx).coerceIn(0.4f, 1f)
                    val actualStep = ((size.width - actualCell) / (slotCount - 1)).coerceAtLeast(actualCell)
                    Triple(actualCell, actualGlyph, actualStep)
                } else {
                    Triple(desiredCellPx, desiredGlyphPx, desiredCellPx + gap.toPx())
                }
                val cy = size.height / 2f
                val halfCell = cellPx / 2f
                val geom = buildGlyphGeom(
                    dim = glyphPx,
                    minStrokePx = 1.3.dp.toPx(),
                    minStarStrokePx = 0.9.dp.toPx()
                )
                onDrawBehind {
                    for (idx in 0 until marks.length) {
                        drawCachedGlyphAt(marks[idx], idx * step + halfCell, cy, geom, color)
                    }
                }
            }
    )
}
