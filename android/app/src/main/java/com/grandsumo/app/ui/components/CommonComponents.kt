package com.grandsumo.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import com.grandsumo.app.ui.theme.LocalImageReloadTick
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.grandsumo.app.data.BashoItem
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.theme.LocalIsCapturing
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.theme.SumoBorders
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.SumoRadii
import com.grandsumo.app.ui.theme.SumoShapes
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private val ZERO_RESELECT_TICK: State<Int> = mutableIntStateOf(0)
val LocalNavigateHome = compositionLocalOf<(() -> Unit)?> { null }
val LocalTabReselectTick = compositionLocalOf<State<Int>> { ZERO_RESELECT_TICK }

/**
 * Smoothly scrolls a root tab's LazyColumn to the top when the user re-taps the already-active
 * bottom/rail tab at depth 1. Reads [LocalTabReselectTick]'s [State.value] strictly inside this
 * small composable so tab re-taps never recompose the entire root screen.
 */
@Composable
fun BindTabReselectScrollToTop(listState: LazyListState) {
    val tickState = LocalTabReselectTick.current
    val tick = tickState.value
    var handledTick by remember(tickState) { mutableIntStateOf(tick) }
    LaunchedEffect(tick) {
        if (tick > handledTick) {
            handledTick = tick
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                if (listState.firstVisibleItemIndex > 30) {
                    listState.scrollToItem(15)
                }
                listState.animateScrollToItem(0)
            }
        } else {
            handledTick = tick
        }
    }
}

@Composable
fun BindTabReselectScrollToTop(scrollState: ScrollState) {
    val tickState = LocalTabReselectTick.current
    val tick = tickState.value
    var handledTick by remember(tickState) { mutableIntStateOf(tick) }
    LaunchedEffect(tick) {
        if (tick > handledTick) {
            handledTick = tick
            if (scrollState.value > 0) {
                scrollState.animateScrollTo(0)
            }
        } else {
            handledTick = tick
        }
    }
}

/**
 * App-wide encyclopedia hyperlink router so any screen can seamlessly jump to any
 * Rikishi, Basho/Banzuke, Torikumi, Heya (with Search fallback for historical stables),
 * Kimarite detail, H2H, Rikishi-Basho, or pre-filtered Search (by heya / birthplace / university).
 */
data class SumoNavigator(
    val openBanzuke: (bashoId: String) -> Unit = {},
    val openRikishiBasho: (rikishiId: Int, bashoId: String?) -> Unit = { _, _ -> },
    val openOpponent: (rikishiId: Int, opponentId: Int) -> Unit = { _, _ -> },
    val openHeyaByName: (heyaName: String) -> Unit = {},
    val openKimariteByName: (kimariteName: String) -> Unit = {},
    val openSearchFiltered: (
        heya: String?,
        birthplace: String?,
        highestRankTier: String?,
        university: String?
    ) -> Unit = { _, _, _, _ -> }
)

val LocalSumoNavigator = compositionLocalOf { SumoNavigator() }

@Composable
fun HomeIconGlyph(color: Color, modifier: Modifier = Modifier.size(16.dp)) {
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val stroke = Stroke(width = (w * 0.13f).coerceAtLeast(1.6.dp.toPx()), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val roof = Path().apply {
                moveTo(w * 0.12f, h * 0.48f)
                lineTo(w * 0.50f, h * 0.14f)
                lineTo(w * 0.88f, h * 0.48f)
            }
            val walls = Path().apply {
                moveTo(w * 0.24f, h * 0.44f)
                lineTo(w * 0.24f, h * 0.86f)
                lineTo(w * 0.76f, h * 0.86f)
                lineTo(w * 0.76f, h * 0.44f)
            }
            onDrawBehind {
                drawPath(roof, color = color, style = stroke)
                drawPath(walls, color = color, style = stroke)
            }
        }
    )
}

/** Crisp minimalist camera/frame vector icon for the bottom-bar long-capture action button. */
@Composable
fun CaptureIconGlyph(color: Color, modifier: Modifier = Modifier.size(16.dp)) {
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val sw = (w * 0.12f).coerceAtLeast(1.5.dp.toPx())
            val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val body = Path().apply {
                moveTo(w * 0.12f, h * 0.30f)
                lineTo(w * 0.31f, h * 0.30f)
                lineTo(w * 0.38f, h * 0.18f)
                lineTo(w * 0.62f, h * 0.18f)
                lineTo(w * 0.69f, h * 0.30f)
                lineTo(w * 0.88f, h * 0.30f)
                lineTo(w * 0.88f, h * 0.82f)
                lineTo(w * 0.12f, h * 0.82f)
                close()
            }
            val lensCenter = androidx.compose.ui.geometry.Offset(w * 0.50f, h * 0.56f)
            val lensR = w * 0.17f
            onDrawBehind {
                drawPath(body, color = color, style = stroke)
                drawCircle(color = color, radius = lensR, center = lensCenter, style = stroke)
            }
        }
    )
}

/** Crisp two-column East/West Banzuke ranking sheet vector icon for navigation bar. */
@Composable
fun BanzukeIconGlyph(color: Color, modifier: Modifier = Modifier.size(16.dp)) {
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val sw = (w * 0.115f).coerceAtLeast(1.4.dp.toPx())
            val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val thinSw = (w * 0.085f).coerceAtLeast(1.1.dp.toPx())
            val cr = androidx.compose.ui.geometry.CornerRadius(w * 0.13f, w * 0.13f)
            val tl = androidx.compose.ui.geometry.Offset(w * 0.13f, h * 0.12f)
            val sz = androidx.compose.ui.geometry.Size(w * 0.74f, h * 0.76f)
            onDrawBehind {
                drawRoundRect(color = color, topLeft = tl, size = sz, cornerRadius = cr, style = stroke)
                // Center vertical spine separating East & West
                drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.50f, h * 0.27f), androidx.compose.ui.geometry.Offset(w * 0.50f, h * 0.75f), strokeWidth = thinSw, cap = StrokeCap.Round)
                // East & West rank rows (clear separation from center spine at 16dp)
                for (yFrac in floatArrayOf(0.34f, 0.52f, 0.70f)) {
                    drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.26f, h * yFrac), androidx.compose.ui.geometry.Offset(w * 0.38f, h * yFrac), strokeWidth = thinSw, cap = StrokeCap.Round)
                    drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.62f, h * yFrac), androidx.compose.ui.geometry.Offset(w * 0.74f, h * yFrac), strokeWidth = thinSw, cap = StrokeCap.Round)
                }
            }
        }
    )
}

/** Iconic Sumo Dohyo ring + twin Shikiri-sen starting lines vector icon for Torikumi tab. */
@Composable
fun TorikumiIconGlyph(color: Color, modifier: Modifier = Modifier.size(16.dp)) {
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val sw = (w * 0.12f).coerceAtLeast(1.45.dp.toPx())
            val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val center = androidx.compose.ui.geometry.Offset(w * 0.50f, h * 0.50f)
            val r = w * 0.38f
            val lineSw = (w * 0.125f).coerceAtLeast(1.5.dp.toPx())
            onDrawBehind {
                drawCircle(color = color, radius = r, center = center, style = stroke)
                // Twin Shikiri-sen (仕切り線) in center of Dohyo
                drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.39f, h * 0.34f), androidx.compose.ui.geometry.Offset(w * 0.39f, h * 0.66f), strokeWidth = lineSw, cap = StrokeCap.Round)
                drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.61f, h * 0.34f), androidx.compose.ui.geometry.Offset(w * 0.61f, h * 0.66f), strokeWidth = lineSw, cap = StrokeCap.Round)
            }
        }
    )
}

/** Crisp magnifying glass vector icon for Search tab. */
@Composable
fun SearchIconGlyph(color: Color, modifier: Modifier = Modifier.size(16.dp)) {
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val sw = (w * 0.125f).coerceAtLeast(1.5.dp.toPx())
            val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val lensCenter = androidx.compose.ui.geometry.Offset(w * 0.44f, h * 0.44f)
            val lensR = w * 0.28f
            onDrawBehind {
                drawCircle(color = color, radius = lensR, center = lensCenter, style = stroke)
                drawLine(
                    color = color,
                    start = androidx.compose.ui.geometry.Offset(w * 0.65f, h * 0.65f),
                    end = androidx.compose.ui.geometry.Offset(w * 0.86f, h * 0.86f),
                    strokeWidth = (sw * 1.1f),
                    cap = StrokeCap.Round
                )
            }
        }
    )
}

/** Clean 3-column ranking podium vector icon for 歴代記録. */
@Composable
fun RecordsIconGlyph(color: Color, modifier: Modifier = Modifier.size(22.dp)) {
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val sw = (w * 0.095f).coerceAtLeast(1.55.dp.toPx())
            val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val podium = Path().apply {
                // Left (2nd place)
                moveTo(w * 0.14f, h * 0.84f)
                lineTo(w * 0.14f, h * 0.46f)
                lineTo(w * 0.37f, h * 0.46f)
                // Center (1st place)
                lineTo(w * 0.37f, h * 0.20f)
                lineTo(w * 0.63f, h * 0.20f)
                lineTo(w * 0.63f, h * 0.58f)
                // Right (3rd place)
                lineTo(w * 0.86f, h * 0.58f)
                lineTo(w * 0.86f, h * 0.84f)
                close()
            }
            onDrawBehind {
                drawPath(podium, color = color.copy(alpha = 0.14f))
                drawPath(podium, color = color, style = stroke)
                // Subtle inner column dividers
                drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.37f, h * 0.46f), androidx.compose.ui.geometry.Offset(w * 0.37f, h * 0.84f), strokeWidth = sw * 0.85f)
                drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.63f, h * 0.58f), androidx.compose.ui.geometry.Offset(w * 0.63f, h * 0.84f), strokeWidth = sw * 0.85f)
            }
        }
    )
}

/** Emperor's Cup (天皇賜杯) trophy vector icon for 歴代優勝. */
@Composable
fun YushoCupIconGlyph(color: Color, modifier: Modifier = Modifier.size(22.dp)) {
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val sw = (w * 0.095f).coerceAtLeast(1.6.dp.toPx())
            val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val cup = Path().apply {
                moveTo(w * 0.28f, h * 0.16f)
                lineTo(w * 0.72f, h * 0.16f)
                lineTo(w * 0.69f, h * 0.44f)
                cubicTo(w * 0.67f, h * 0.60f, w * 0.58f, h * 0.64f, w * 0.50f, h * 0.64f)
                cubicTo(w * 0.42f, h * 0.64f, w * 0.33f, h * 0.60f, w * 0.31f, h * 0.44f)
                close()
            }
            val leftHandle = Path().apply {
                moveTo(w * 0.29f, h * 0.24f)
                cubicTo(w * 0.13f, h * 0.24f, w * 0.13f, h * 0.48f, w * 0.31f, h * 0.47f)
            }
            val rightHandle = Path().apply {
                moveTo(w * 0.71f, h * 0.24f)
                cubicTo(w * 0.87f, h * 0.24f, w * 0.87f, h * 0.48f, w * 0.69f, h * 0.47f)
            }
            val base = Path().apply {
                moveTo(w * 0.31f, h * 0.85f)
                lineTo(w * 0.69f, h * 0.85f)
            }
            onDrawBehind {
                drawPath(cup, color = color.copy(alpha = 0.14f))
                drawPath(cup, color = color, style = stroke)
                drawPath(leftHandle, color = color, style = stroke)
                drawPath(rightHandle, color = color, style = stroke)
                drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.50f, h * 0.64f), androidx.compose.ui.geometry.Offset(w * 0.50f, h * 0.84f), strokeWidth = sw, cap = StrokeCap.Round)
                drawPath(base, color = color, style = stroke)
            }
        }
    )
}

/** Iconic Sumo Rikishi bust with Oicho-mage (大銀杏) topknot vector icon for 横綱・大関. */
@Composable
fun RekidaiRikishiIconGlyph(color: Color, modifier: Modifier = Modifier.size(22.dp)) {
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val sw = (w * 0.09f).coerceAtLeast(1.55.dp.toPx())
            val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val topknot = Path().apply {
                moveTo(w * 0.44f, h * 0.26f)
                cubicTo(w * 0.33f, h * 0.23f, w * 0.32f, h * 0.12f, w * 0.44f, h * 0.105f)
                quadraticTo(w * 0.50f, h * 0.095f, w * 0.56f, h * 0.105f)
                cubicTo(w * 0.68f, h * 0.12f, w * 0.67f, h * 0.23f, w * 0.56f, h * 0.26f)
                close()
            }
            val headCenter = androidx.compose.ui.geometry.Offset(w * 0.50f, h * 0.42f)
            val headR = w * 0.15f
            val shoulders = Path().apply {
                moveTo(w * 0.17f, h * 0.85f)
                cubicTo(w * 0.17f, h * 0.67f, w * 0.31f, h * 0.62f, w * 0.50f, h * 0.62f)
                cubicTo(w * 0.69f, h * 0.62f, w * 0.83f, h * 0.67f, w * 0.83f, h * 0.85f)
                close()
            }
            onDrawBehind {
                drawPath(topknot, color = color)
                drawCircle(color = color.copy(alpha = 0.14f), radius = headR, center = headCenter)
                drawCircle(color = color, radius = headR, center = headCenter, style = stroke)
                drawPath(shoulders, color = color.copy(alpha = 0.14f))
                drawPath(shoulders, color = color, style = stroke)
            }
        }
    )
}

/** Traditional Japanese gabled Sumo stable / dojo (相撲部屋) vector icon. */
@Composable
fun HeyaDojoIconGlyph(color: Color, modifier: Modifier = Modifier.size(22.dp)) {
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val sw = (w * 0.095f).coerceAtLeast(1.6.dp.toPx())
            val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            // Swept Japanese irimoya/kirizuma roof eaves
            val roof = Path().apply {
                moveTo(w * 0.10f, h * 0.44f)
                quadraticTo(w * 0.30f, h * 0.36f, w * 0.50f, h * 0.17f)
                quadraticTo(w * 0.70f, h * 0.36f, w * 0.90f, h * 0.44f)
            }
            val eaves = Path().apply {
                moveTo(w * 0.16f, h * 0.46f)
                lineTo(w * 0.84f, h * 0.46f)
            }
            val body = Path().apply {
                moveTo(w * 0.23f, h * 0.46f)
                lineTo(w * 0.23f, h * 0.84f)
                lineTo(w * 0.77f, h * 0.84f)
                lineTo(w * 0.77f, h * 0.46f)
            }
            val noren = Path().apply {
                moveTo(w * 0.41f, h * 0.84f)
                lineTo(w * 0.41f, h * 0.60f)
                lineTo(w * 0.59f, h * 0.60f)
                lineTo(w * 0.59f, h * 0.84f)
            }
            onDrawBehind {
                drawPath(body, color = color.copy(alpha = 0.12f))
                drawPath(roof, color = color, style = stroke)
                drawPath(eaves, color = color, style = stroke)
                drawPath(body, color = color, style = stroke)
                drawPath(noren, color = color, style = stroke)
                drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.14f, h * 0.84f), androidx.compose.ui.geometry.Offset(w * 0.86f, h * 0.84f), strokeWidth = sw, cap = StrokeCap.Round)
            }
        }
    )
}

/** Iconic Gyoji's Gunbai war fan (行司の軍配) vector icon for 決まり手. */
@Composable
fun KimariteGunbaiIconGlyph(color: Color, modifier: Modifier = Modifier.size(22.dp)) {
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val sw = (w * 0.095f).coerceAtLeast(1.6.dp.toPx())
            val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            // Classic gourd-shaped Sumo Gunbai fan blade
            val blade = Path().apply {
                moveTo(w * 0.50f, h * 0.12f)
                cubicTo(w * 0.76f, h * 0.12f, w * 0.84f, h * 0.30f, w * 0.72f, h * 0.43f)
                cubicTo(w * 0.82f, h * 0.54f, w * 0.74f, h * 0.69f, w * 0.50f, h * 0.69f)
                cubicTo(w * 0.26f, h * 0.69f, w * 0.18f, h * 0.54f, w * 0.28f, h * 0.43f)
                cubicTo(w * 0.16f, h * 0.30f, w * 0.24f, h * 0.12f, w * 0.50f, h * 0.12f)
                close()
            }
            onDrawBehind {
                drawPath(blade, color = color.copy(alpha = 0.14f))
                drawPath(blade, color = color, style = stroke)
                // Central vertical spine & handle
                drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.50f, h * 0.22f), androidx.compose.ui.geometry.Offset(w * 0.50f, h * 0.88f), strokeWidth = sw, cap = StrokeCap.Round)
                // Handle collar / tassel bar
                drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.41f, h * 0.79f), androidx.compose.ui.geometry.Offset(w * 0.59f, h * 0.79f), strokeWidth = sw * 0.9f, cap = StrokeCap.Round)
            }
        }
    )
}

/** Stacked 3-tier database cylinder vector icon for 収録データ. */
@Composable
fun ArchiveDbIconGlyph(color: Color, modifier: Modifier = Modifier.size(22.dp)) {
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val sw = (w * 0.095f).coerceAtLeast(1.6.dp.toPx())
            val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val topOvalTL = androidx.compose.ui.geometry.Offset(w * 0.18f, h * 0.14f)
            val topOvalSz = androidx.compose.ui.geometry.Size(w * 0.64f, h * 0.22f)
            val midArc = Path().apply {
                moveTo(w * 0.18f, h * 0.46f)
                cubicTo(w * 0.18f, h * 0.59f, w * 0.82f, h * 0.59f, w * 0.82f, h * 0.46f)
            }
            val botArc = Path().apply {
                moveTo(w * 0.18f, h * 0.74f)
                cubicTo(w * 0.18f, h * 0.87f, w * 0.82f, h * 0.87f, w * 0.82f, h * 0.74f)
            }
            onDrawBehind {
                drawOval(color = color.copy(alpha = 0.16f), topLeft = topOvalTL, size = topOvalSz)
                drawOval(color = color, topLeft = topOvalTL, size = topOvalSz, style = stroke)
                drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.18f, h * 0.25f), androidx.compose.ui.geometry.Offset(w * 0.18f, h * 0.74f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(color, androidx.compose.ui.geometry.Offset(w * 0.82f, h * 0.25f), androidx.compose.ui.geometry.Offset(w * 0.82f, h * 0.74f), strokeWidth = sw, cap = StrokeCap.Round)
                drawPath(midArc, color = color, style = stroke)
                drawPath(botArc, color = color, style = stroke)
            }
        }
    )
}

@Composable
private fun BottomTabGlyph(idx: Int, color: Color, modifier: Modifier = Modifier.size(16.dp)) {
    when (idx) {
        0 -> HomeIconGlyph(color = color, modifier = modifier)
        1 -> BanzukeIconGlyph(color = color, modifier = modifier)
        2 -> TorikumiIconGlyph(color = color, modifier = modifier)
        else -> SearchIconGlyph(color = color, modifier = modifier)
    }
}

/** Uniform vector triangle indicator (down when collapsed, up when expanded) — immune to Unicode font size drift. */
@Composable
fun DropdownArrowGlyph(
    expanded: Boolean = false,
    color: Color,
    size: Dp = 9.5.dp
) {
    Spacer(
        modifier = Modifier.size(size).drawWithCache {
            val w = this.size.width
            val h = this.size.height
            val path = Path().apply {
                if (expanded) {
                    moveTo(w * 0.50f, h * 0.22f)
                    lineTo(w * 0.88f, h * 0.78f)
                    lineTo(w * 0.12f, h * 0.78f)
                    close()
                } else {
                    moveTo(w * 0.12f, h * 0.24f)
                    lineTo(w * 0.88f, h * 0.24f)
                    lineTo(w * 0.50f, h * 0.80f)
                    close()
                }
            }
            onDrawBehind { drawPath(path, color = color) }
        }
    )
}

/** Crisp bold vertical arrow vector (up/down) — used for rank movement badges & scroll-to-top FAB. */
@Composable
fun ArrowIconGlyph(
    up: Boolean,
    color: Color,
    size: Dp = 11.dp
) {
    Spacer(
        modifier = Modifier.size(size).drawWithCache {
            val w = this.size.width
            val h = this.size.height
            val stroke = Stroke(
                width = (w * 0.165f).coerceAtLeast(1.6.dp.toPx()),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
            val path = Path().apply {
                if (up) {
                    moveTo(w * 0.50f, h * 0.86f)
                    lineTo(w * 0.50f, h * 0.16f)
                    moveTo(w * 0.20f, h * 0.45f)
                    lineTo(w * 0.50f, h * 0.15f)
                    lineTo(w * 0.80f, h * 0.45f)
                } else {
                    moveTo(w * 0.50f, h * 0.14f)
                    lineTo(w * 0.50f, h * 0.84f)
                    moveTo(w * 0.20f, h * 0.55f)
                    lineTo(w * 0.50f, h * 0.85f)
                    lineTo(w * 0.80f, h * 0.55f)
                }
            }
            onDrawBehind { drawPath(path, color = color, style = stroke) }
        }
    )
}

/** Crisp horizontal chevron vector (left = back/prev, right = next/drilldown). */
@Composable
fun ChevronGlyph(
    isLeft: Boolean = false,
    color: Color,
    size: Dp = 11.dp
) {
    Spacer(
        modifier = Modifier.size(size).drawWithCache {
            val w = this.size.width
            val h = this.size.height
            val stroke = Stroke(
                width = (h * 0.165f).coerceAtLeast(1.5.dp.toPx()),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
            val path = Path().apply {
                if (isLeft) {
                    moveTo(w * 0.66f, h * 0.16f)
                    lineTo(w * 0.30f, h * 0.50f)
                    lineTo(w * 0.66f, h * 0.84f)
                } else {
                    moveTo(w * 0.34f, h * 0.16f)
                    lineTo(w * 0.70f, h * 0.50f)
                    lineTo(w * 0.34f, h * 0.84f)
                }
            }
            onDrawBehind { drawPath(path, color = color, style = stroke) }
        }
    )
}

/** Crisp vector checkmark for selected dropdown menu items. */
@Composable
fun CheckIconGlyph(
    color: Color,
    size: Dp = 12.dp
) {
    Spacer(
        modifier = Modifier.size(size).drawWithCache {
            val w = this.size.width
            val h = this.size.height
            val stroke = Stroke(
                width = (w * 0.16f).coerceAtLeast(1.6.dp.toPx()),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
            val path = Path().apply {
                moveTo(w * 0.16f, h * 0.52f)
                lineTo(w * 0.42f, h * 0.78f)
                lineTo(w * 0.86f, h * 0.24f)
            }
            onDrawBehind { drawPath(path, color = color, style = stroke) }
        }
    )
}

/** Crisp vector close (X) icon for clearing search inputs. */
@Composable
fun CloseIconGlyph(
    color: Color,
    size: Dp = 12.dp
) {
    Spacer(
        modifier = Modifier.size(size).drawWithCache {
            val w = this.size.width
            val h = this.size.height
            val stroke = Stroke(
                width = (w * 0.15f).coerceAtLeast(1.6.dp.toPx()),
                cap = StrokeCap.Round
            )
            val path = Path().apply {
                moveTo(w * 0.20f, h * 0.20f)
                lineTo(w * 0.80f, h * 0.80f)
                moveTo(w * 0.80f, h * 0.20f)
                lineTo(w * 0.20f, h * 0.80f)
            }
            onDrawBehind { drawPath(path, color = color, style = stroke) }
        }
    )
}

/** Uniform vector status dot (filled circle when ON, crisp ring when OFF). */
@Composable
fun StatusDotGlyph(
    filled: Boolean,
    color: Color,
    size: Dp = 8.dp
) {
    Spacer(
        modifier = Modifier.size(size).drawWithCache {
            val minDim = this.size.minDimension
            val strokePx = 1.4.dp.toPx()
            val ringStroke = Stroke(width = strokePx)
            val fillR = minDim * 0.46f
            val ringR = (minDim - strokePx) * 0.46f
            onDrawBehind {
                if (filled) {
                    drawCircle(color = color, radius = fillR)
                } else {
                    drawCircle(color = color, radius = ringR, style = ringStroke)
                }
            }
        }
    )
}

/** Crisp proportional horizontal arrow (e.g. oldShikona -> newShikona in Kaimei rows). */
@Composable
fun HorizontalArrowGlyph(
    color: Color = SumoColors.MutedText,
    size: Dp = 13.dp,
    modifier: Modifier = Modifier
) {
    Spacer(
        modifier = modifier.size(size).drawWithCache {
            val w = this.size.width
            val h = this.size.height
            val strokePx = (h * 0.13f).coerceAtLeast(1.3.dp.toPx())
            val headStroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val cy = h * 0.50f
            val startOff = androidx.compose.ui.geometry.Offset(w * 0.12f, cy)
            val endOff = androidx.compose.ui.geometry.Offset(w * 0.84f, cy)
            val head = Path().apply {
                moveTo(w * 0.56f, h * 0.22f)
                lineTo(w * 0.86f, cy)
                lineTo(w * 0.56f, h * 0.78f)
            }
            onDrawBehind {
                drawLine(color = color, start = startOff, end = endOff, strokeWidth = strokePx, cap = StrokeCap.Round)
                drawPath(path = head, color = color, style = headStroke)
            }
        }
    )
}

private val TopBarBrush = Brush.verticalGradient(listOf(SumoColors.Indigo, SumoColors.IndigoMid))

/**
 * Computes a consistent font-size dampening multiplier when Android system font scale exceeds
 * [targetMaxScale], preventing truncation or overflow inside fixed-slot chrome and compact cards
 * up to 2.0x system font scale.
 */
fun denseFontDamp(
    fontScale: Float,
    targetMaxScale: Float = 1.15f,
    minFloor: Float = 0.56f
): Float = if (fontScale > targetMaxScale) {
    (targetMaxScale / fontScale).coerceIn(minFloor, 1f)
} else {
    1f
}

@Composable
fun SumoTopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    flatIndigo: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val navigateHome = LocalNavigateHome.current
    val layout = LocalSumoWindowLayout.current
    val vPad = if (layout.isShortHeight) 8.dp else 12.dp
    val hPad = layout.horizontalPadding
    val topBarFontScale = LocalDensity.current.fontScale
    val topBarMaxScale = if (layout.contentWidthDp < 380.dp) 1.12f else 1.25f
    val topBarDamp = denseFontDamp(topBarFontScale, targetMaxScale = topBarMaxScale, minFloor = 0.56f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (flatIndigo) Modifier.background(SumoColors.Indigo)
                else Modifier.background(TopBarBrush)
            )
            .statusBarsPadding()
            .then(
                if (!layout.useNavigationRail) {
                    Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                } else {
                    Modifier
                }
            )
            .padding(horizontal = hPad, vertical = vPad)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onBack != null) {
                Row(
                    modifier = Modifier
                        .heightIn(min = if (layout.isShortHeight) 32.dp else 34.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                        .clickable(onClick = onBack)
                        .padding(start = 8.dp, end = 11.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    ChevronGlyph(isLeft = true, color = Color.White, size = 11.dp)
                    Text(
                        "戻る",
                        style = SumoTightTextStyle,
                        color = Color.White,
                        fontSize = (13f * topBarDamp).sp,
                        lineHeight = (14f * topBarDamp).sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                if (navigateHome != null) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(if (layout.isShortHeight) 32.dp else 34.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.14f))
                            .clickable(onClick = navigateHome),
                        contentAlignment = Alignment.Center
                    ) {
                        HomeIconGlyph(color = SumoColors.Gold, modifier = Modifier.size(17.dp))
                    }
                }
                Spacer(Modifier.width(8.dp))
            }
            val baseTitleSp = when {
                layout.isTabletOrWide -> if (onBack != null) 17.5f else 18.5f
                onBack != null -> when {
                    title.length >= 12 -> 13f
                    title.length >= 10 -> 14f
                    title.length >= 7 -> 15.5f
                    else -> 17.5f
                }
                else -> when {
                    title.length >= 12 -> 14.5f
                    title.length >= 10 -> 16f
                    else -> 18.5f
                }
            }
            val titleDamp = if (onBack != null && layout.contentWidthDp < 380.dp) {
                denseFontDamp(topBarFontScale, targetMaxScale = 1.08f, minFloor = 0.54f)
            } else {
                topBarDamp
            }
            val titleFontSp = (baseTitleSp * titleDamp).sp
            Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                Text(
                    text = title,
                    style = SumoTightTextStyle,
                    color = Color.White,
                    fontSize = titleFontSp,
                    lineHeight = (titleFontSp.value + 3f).sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = actions
            )
        }
        if (!subtitle.isNullOrBlank()) {
            val subDamp = denseFontDamp(topBarFontScale, targetMaxScale = 1.35f, minFloor = 0.65f)
            Text(
                text = subtitle,
                style = SumoTightTextStyle,
                color = SumoColors.GoldSubtleText,
                fontSize = (11.5f * subDamp).sp,
                lineHeight = (15f * subDamp).sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            )
        }
    }
}

@Composable
fun TopBarActionButton(
    label: String,
    bgColor: Color = Color.White.copy(alpha = 0.16f),
    onClick: () -> Unit
) {
    val layout = LocalSumoWindowLayout.current
    val fontScale = LocalDensity.current.fontScale
    val maxScale = if (layout.contentWidthDp < 380.dp) 1.12f else 1.25f
    val damp = denseFontDamp(fontScale, targetMaxScale = maxScale, minFloor = 0.56f)
    Box(
        modifier = Modifier
            .heightIn(min = if (layout.isShortHeight) 32.dp else 34.dp)
            .clip(SumoShapes.Pill)
            .background(bgColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            style = SumoTightTextStyle,
            color = Color.White,
            fontSize = (12f * damp).sp,
            lineHeight = (14f * damp).sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false
        )
    }
}

/** Compact pull-down arrow icon with subtle tray bar for pull-to-refresh hints. */
@Composable
fun PullRefreshDownIconGlyph(
    color: Color,
    modifier: Modifier = Modifier.size(12.dp)
) {
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val sw = (w * 0.135f).coerceAtLeast(1.35.dp.toPx())
            val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val arrowHead = Path().apply {
                moveTo(w * 0.25f, h * 0.44f)
                lineTo(w * 0.50f, h * 0.69f)
                lineTo(w * 0.75f, h * 0.44f)
            }
            onDrawBehind {
                drawLine(
                    color = color,
                    start = androidx.compose.ui.geometry.Offset(w * 0.50f, h * 0.14f),
                    end = androidx.compose.ui.geometry.Offset(w * 0.50f, h * 0.66f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
                drawPath(arrowHead, color = color, style = stroke)
                drawLine(
                    color = color.copy(alpha = 0.72f),
                    start = androidx.compose.ui.geometry.Offset(w * 0.24f, h * 0.87f),
                    end = androidx.compose.ui.geometry.Offset(w * 0.76f, h * 0.87f),
                    strokeWidth = (sw * 0.90f),
                    cap = StrokeCap.Round
                )
            }
        }
    )
}

@Composable
fun SectionBanner(
    title: String,
    trailing: String? = null,
    horizontalPadding: Dp = LocalSumoWindowLayout.current.horizontalPadding,
    topPadding: Dp = 14.dp,
    bottomPadding: Dp = 6.dp,
    subtitle: String? = null,
    centerContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null
) {
    val fontScale = LocalDensity.current.fontScale
    val textDamp = if (centerContent != null || trailingContent != null) {
        denseFontDamp(fontScale, targetMaxScale = 1.18f, minFloor = 0.62f)
    } else {
        denseFontDamp(fontScale, targetMaxScale = 1.35f, minFloor = 0.68f)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = horizontalPadding, end = horizontalPadding, top = topPadding, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(if (centerContent != null) 6.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = if (centerContent == null) Modifier.weight(1f) else Modifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(3.5.dp)
                        .height(15.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(SumoColors.Gold)
                )
                Text(
                    title,
                    style = SumoTightTextStyle,
                    color = SumoColors.Heading,
                    fontSize = (14f * textDamp).sp,
                    lineHeight = (17f * textDamp).sp,
                    fontWeight = FontWeight.Bold
                )
            }
            if (centerContent != null) {
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    centerContent()
                }
            }
            if (trailingContent != null) {
                trailingContent()
            } else if (!trailing.isNullOrBlank()) {
                Text(
                    trailing,
                    style = SumoTabularTextStyle,
                    color = SumoColors.MutedText,
                    fontSize = (11f * textDamp).sp,
                    lineHeight = (14f * textDamp).sp,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        if (!subtitle.isNullOrBlank()) {
            val subDamp = denseFontDamp(fontScale, targetMaxScale = 1.35f, minFloor = 0.68f)
            Text(
                text = subtitle,
                style = SumoTightTextStyle,
                color = SumoColors.MutedText,
                fontSize = (11f * subDamp).sp,
                lineHeight = (14.5f * subDamp).sp,
                modifier = Modifier.padding(start = 10.5.dp)
            )
        }
    }
}

/** Shared sleek single-line search input with leading search icon and vector clear button. */
@Composable
fun SumoSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    val shape = SumoShapes.Md
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = SumoTightTextStyle.copy(
            color = SumoColors.Heading,
            fontSize = 13.5.sp,
            lineHeight = 18.sp
        ),
        cursorBrush = SolidColor(SumoColors.Indigo),
        modifier = modifier.onFocusChanged { focused = it.isFocused },
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp)
                    .clip(shape)
                    .background(SumoColors.CardBg)
                    .border(
                        width = if (focused) SumoBorders.Emphasis else SumoBorders.Thin,
                        color = if (focused) SumoColors.Indigo else SumoColors.TableBorder,
                        shape = shape
                    )
                    .padding(start = 11.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SearchIconGlyph(
                    color = if (focused) SumoColors.Indigo else SumoColors.MutedText,
                    modifier = Modifier.size(15.dp)
                )
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (value.isEmpty()) {
                        val phDamp = denseFontDamp(LocalDensity.current.fontScale, targetMaxScale = 1.25f, minFloor = 0.65f)
                        Text(
                            text = placeholder,
                            style = SumoTightTextStyle,
                            fontSize = (13f * phDamp).sp,
                            lineHeight = (17.5f * phDamp).sp,
                            color = SumoColors.MutedText
                        )
                    }
                    innerTextField()
                }
                if (value.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable { onValueChange("") },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(SumoColors.TrayBg),
                            contentAlignment = Alignment.Center
                        ) {
                            CloseIconGlyph(color = SumoColors.MutedText, size = 10.5.dp)
                        }
                    }
                }
            }
        }
    )
}

/**
 * Uniform full-width segmented tab grid (1 or more rows inside a soft recessed tray).
 * Keeps every button at a crisp 32dp height with zero horizontal scrolling and zero ellipsis.
 */
@Composable
fun <T> SegmentedTabGrid(
    items: List<Pair<T, String>>,
    selected: T,
    columnsPerRow: Int,
    modifier: Modifier = Modifier,
    useGoldActive: Boolean = false,
    balanceLastRow: Boolean = false,
    onSelect: (T) -> Unit
) {
    val cols = columnsPerRow.coerceAtLeast(1)
    val rows = remember(items, cols) { items.chunked(cols) }
    val fontScale = LocalDensity.current.fontScale
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(SumoColors.TrayBg)
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        rows.forEach { rowItems ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                rowItems.forEach { (key, label) ->
                    val isSel = key == selected
                    val bg = when {
                        !isSel -> SumoColors.CardBg.copy(alpha = 0.88f)
                        useGoldActive -> SumoColors.GoldSoft
                        else -> SumoColors.Indigo
                    }
                    val borderCol = when {
                        !isSel -> Color.Transparent
                        useGoldActive -> SumoColors.Gold
                        else -> SumoColors.Gold.copy(alpha = 0.75f)
                    }
                    val fg = when {
                        !isSel -> SumoColors.Text
                        useGoldActive -> SumoColors.AwardGold
                        else -> Color.White
                    }
                    val baseFontSp = when {
                        cols >= 7 && label.length >= 3 -> 10.sp
                        cols >= 6 && label.length >= 4 -> 10.5.sp
                        cols >= 5 && label.length >= 5 -> 10.5.sp
                        else -> 11.5.sp
                    }
                    val tabDamp = denseFontDamp(
                        fontScale = fontScale,
                        targetMaxScale = if (cols >= 4) 1.10f else 1.22f,
                        minFloor = if (cols >= 5 || label.length >= 5) 0.56f else 0.62f
                    )
                    val fontSp = (baseFontSp.value * tabDamp).sp
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .heightIn(min = 32.dp)
                            .clip(SumoShapes.Sm)
                            .background(bg)
                            .border(if (isSel) SumoBorders.Standard else 0.5.dp, borderCol, SumoShapes.Sm)
                            .clickable { onSelect(key) }
                            .padding(horizontal = 2.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = SumoTightTextStyle,
                            fontSize = fontSp,
                            lineHeight = (fontSp.value + 1.5f).sp,
                            fontWeight = if (isSel) FontWeight.ExtraBold else FontWeight.SemiBold,
                            color = fg,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                if (balanceLastRow && rowItems.size < cols) {
                    repeat(cols - rowItems.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** Position of an item inside a grouped inset list container (O(1) LazyColumn & LongCapture safe). */
enum class GroupedRowPosition { Single, First, Middle, Last }

fun groupedRowPosition(index: Int, count: Int): GroupedRowPosition = when {
    count <= 1 -> GroupedRowPosition.Single
    index <= 0 -> GroupedRowPosition.First
    index >= count - 1 -> GroupedRowPosition.Last
    else -> GroupedRowPosition.Middle
}

/**
 * Virtualized grouped inset row surface.
 *
 * Each row stays an independent `LazyColumn` item (preserving O(1) memory and LongCaptureEngine
 * per-item cropping), while drawing seamless top/middle/bottom rounded borders with zero double
 * borders and a crisp 0.6dp inset bottom hairline divider between adjacent rows.
 */
@Composable
fun GroupedRowSurface(
    position: GroupedRowPosition,
    modifier: Modifier = Modifier,
    horizontalOuterPadding: Dp = LocalSumoWindowLayout.current.horizontalPadding,
    backgroundColor: Color = SumoColors.CardBg,
    borderColor: Color = SumoColors.TableBorder,
    borderWidth: Dp = SumoBorders.Thin,
    dividerColor: Color = SumoColors.DividerSubtle,
    dividerStartPadding: Dp = 14.dp,
    dividerEndPadding: Dp = 14.dp,
    accentBarColor: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = when (position) {
        GroupedRowPosition.Single -> SumoShapes.GroupedSingle
        GroupedRowPosition.First -> SumoShapes.GroupedFirst
        GroupedRowPosition.Middle -> SumoShapes.GroupedMiddle
        GroupedRowPosition.Last -> SumoShapes.GroupedLast
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalOuterPadding)
            .clip(shape)
            .background(backgroundColor)
            .drawWithCache {
                val w = size.width
                val h = size.height
                val r = minOf(SumoRadii.Md.toPx(), w * 0.5f, h)
                val bw = borderWidth.toPx()
                val halfB = bw * 0.5f
                val divW = SumoBorders.Hairline.toPx()
                val divStart = dividerStartPadding.toPx()
                val divEnd = (w - dividerEndPadding.toPx()).coerceAtLeast(divStart)
                val accentW = 3.dp.toPx()
                val stroke = Stroke(width = bw)
                val edgePath = when (position) {
                    GroupedRowPosition.First -> Path().apply {
                        moveTo(halfB, h)
                        lineTo(halfB, r)
                        arcTo(Rect(halfB, halfB, r * 2f - halfB, r * 2f - halfB), 180f, 90f, false)
                        lineTo(w - r, halfB)
                        arcTo(Rect(w - r * 2f + halfB, halfB, w - halfB, r * 2f - halfB), 270f, 90f, false)
                        lineTo(w - halfB, h)
                    }
                    GroupedRowPosition.Last -> Path().apply {
                        moveTo(halfB, 0f)
                        lineTo(halfB, h - r)
                        arcTo(Rect(halfB, h - r * 2f + halfB, r * 2f - halfB, h - halfB), 180f, -90f, false)
                        lineTo(w - r, h - halfB)
                        arcTo(Rect(w - r * 2f + halfB, h - r * 2f + halfB, w - halfB, h - halfB), 90f, -90f, false)
                        lineTo(w - halfB, 0f)
                    }
                    else -> null
                }
                onDrawWithContent {
                    drawContent()
                    if (accentBarColor != null) {
                        val insetY = minOf(12.dp.toPx(), h * 0.22f)
                        val barH = (h - insetY * 2f).coerceAtLeast(0f)
                        if (barH > 0f) {
                            drawRoundRect(
                                color = accentBarColor,
                                topLeft = Offset(3.5.dp.toPx(), insetY),
                                size = Size(accentW, barH),
                                cornerRadius = CornerRadius(accentW * 0.5f)
                            )
                        }
                    }
                    when (position) {
                        GroupedRowPosition.Single -> {
                            drawRoundRect(
                                color = borderColor,
                                topLeft = Offset(halfB, halfB),
                                size = Size((w - bw).coerceAtLeast(0f), (h - bw).coerceAtLeast(0f)),
                                cornerRadius = CornerRadius((r - halfB).coerceAtLeast(0f)),
                                style = stroke
                            )
                        }
                        GroupedRowPosition.First -> {
                            edgePath?.let { drawPath(it, color = borderColor, style = stroke) }
                            drawLine(
                                color = dividerColor,
                                start = Offset(divStart, h - divW * 0.5f),
                                end = Offset(divEnd, h - divW * 0.5f),
                                strokeWidth = divW
                            )
                        }
                        GroupedRowPosition.Middle -> {
                            drawLine(borderColor, Offset(halfB, 0f), Offset(halfB, h), strokeWidth = bw)
                            drawLine(borderColor, Offset(w - halfB, 0f), Offset(w - halfB, h), strokeWidth = bw)
                            drawLine(
                                color = dividerColor,
                                start = Offset(divStart, h - divW * 0.5f),
                                end = Offset(divEnd, h - divW * 0.5f),
                                strokeWidth = divW
                            )
                        }
                        GroupedRowPosition.Last -> {
                            edgePath?.let { drawPath(it, color = borderColor, style = stroke) }
                        }
                    }
                }
            }
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
        content = content
    )
}

/**
 * Editorial left rank spine badge for leaderboards (RecordsScreen, KimariteDetailScreen leaders).
 * Ranks 1–3 carry refined Gold / Silver / Bronze accents; rank 4+ stays clean & borderless.
 */
@Composable
fun LeaderboardRankBadge(
    rank: Int,
    modifier: Modifier = Modifier,
    width: Dp = 32.dp
) {
    val fontScale = LocalDensity.current.fontScale
    val damp = denseFontDamp(fontScale, targetMaxScale = 1.18f, minFloor = 0.60f)
    val digits = rank.toString()
    val baseSp = when {
        digits.length >= 4 -> 11f
        digits.length == 3 -> 12.5f
        rank in 1..3 -> 15f
        else -> 13.5f
    }
    val textSp = (baseSp * damp).sp
    when (rank) {
        1, 2, 3 -> {
            val bg = when (rank) {
                1 -> SumoColors.GoldSoft
                2 -> SumoColors.SilverSoft
                else -> SumoColors.BronzeSoft
            }
            val border = when (rank) {
                1 -> SumoColors.GoldBorder
                2 -> SumoColors.BorderStrong
                else -> SumoColors.Bronze.copy(alpha = 0.35f)
            }
            val fg = when (rank) {
                1 -> SumoColors.AwardGold
                2 -> SumoColors.Silver
                else -> SumoColors.Bronze
            }
            Box(
                modifier = modifier
                    .widthIn(min = width)
                    .heightIn(min = 28.dp)
                    .clip(SumoShapes.Sm)
                    .background(bg)
                    .border(SumoBorders.Thin, border, SumoShapes.Sm)
                    .padding(horizontal = 3.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = digits,
                    style = SumoTabularTextStyle,
                    fontSize = textSp,
                    lineHeight = (textSp.value + 1f).sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = fg,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        else -> {
            Box(
                modifier = modifier.widthIn(min = width),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = digits,
                    style = SumoTabularTextStyle,
                    fontSize = textSp,
                    lineHeight = (textSp.value + 1f).sp,
                    fontWeight = FontWeight.Bold,
                    color = SumoColors.MutedText,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

/** Borderless right-aligned tabular hero metric (e.g. "1,093 勝" + muted sub-caption). */
@Composable
fun HeroMetricBlock(
    value: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    topLabel: String? = null,
    subLabel: String? = null,
    valueColor: Color = SumoColors.Heading,
    alignment: Alignment.Horizontal = Alignment.End,
    valueFontSize: Float = 17.5f,
    maxScale: Float = 1.22f
) {
    val fontScale = LocalDensity.current.fontScale
    val damp = denseFontDamp(fontScale, targetMaxScale = maxScale, minFloor = 0.58f)
    val valSp = (valueFontSize * damp).sp
    val unitSp = (10.5f * damp).sp
    val captionSp = (10f * damp).sp
    Column(
        modifier = modifier,
        horizontalAlignment = alignment,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (!topLabel.isNullOrBlank()) {
            Text(
                text = topLabel,
                style = SumoTightTextStyle,
                fontSize = captionSp,
                lineHeight = (captionSp.value + 2f).sp,
                fontWeight = FontWeight.Medium,
                color = SumoColors.MutedText,
                maxLines = 1,
                softWrap = false
            )
        }
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(1.5.dp)
        ) {
            Text(
                text = value,
                style = SumoTabularTextStyle,
                fontSize = valSp,
                lineHeight = (valSp.value + 1.5f).sp,
                fontWeight = FontWeight.ExtraBold,
                color = valueColor,
                maxLines = 1,
                softWrap = false
            )
            if (!unit.isNullOrBlank()) {
                Text(
                    text = unit,
                    style = SumoTightTextStyle,
                    fontSize = unitSp,
                    lineHeight = (unitSp.value + 2f).sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SumoColors.TextSecondary,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(bottom = 1.dp)
                )
            }
        }
        if (!subLabel.isNullOrBlank()) {
            Text(
                text = subLabel,
                style = SumoTabularTextStyle,
                fontSize = captionSp,
                lineHeight = (captionSp.value + 2f).sp,
                fontWeight = FontWeight.Medium,
                color = SumoColors.MutedText,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
fun SumoLoadingState(
    message: String? = null,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = if (compact) 24.dp else 44.dp, horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        CircularProgressIndicator(
            color = SumoColors.Indigo,
            strokeWidth = 2.4.dp,
            modifier = Modifier.size(if (compact) 24.dp else 30.dp)
        )
        if (!message.isNullOrBlank()) {
            Text(
                text = message,
                style = SumoTightTextStyle,
                color = SumoColors.MutedText,
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
fun SumoEmptyState(
    message: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 36.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = message,
            style = SumoTightTextStyle,
            color = SumoColors.TextSecondary,
            fontSize = 13.5.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        if (!hint.isNullOrBlank()) {
            Text(
                text = hint,
                style = SumoTightTextStyle,
                color = SumoColors.MutedText,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center
            )
        }
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Box(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .clip(SumoShapes.Pill)
                    .background(SumoColors.IndigoSoft)
                    .border(SumoBorders.Thin, SumoColors.InfoBorder, SumoShapes.Pill)
                    .clickable(onClick = onAction)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = actionLabel,
                    style = SumoTightTextStyle,
                    color = SumoColors.Link,
                    fontSize = 12.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
fun SumoPickerDialog(
    title: String,
    onDismiss: () -> Unit,
    confirmLabel: String = "閉じる",
    content: @Composable ColumnScope.() -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SumoColors.Page,
        shape = SumoShapes.Lg,
        title = {
            Text(
                text = title,
                style = SumoTightTextStyle,
                fontSize = 16.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Bold,
                color = SumoColors.Heading
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    confirmLabel,
                    style = SumoTightTextStyle,
                    fontWeight = FontWeight.Bold,
                    color = SumoColors.Indigo
                )
            }
        }
    )
}

@Composable
fun InfoKeyValueRow(
    key: String,
    value: String?,
    onClick: (() -> Unit)? = null,
    outerHorizontalPadding: Dp = LocalSumoWindowLayout.current.horizontalPadding,
    keyWidth: Dp = 86.dp,
    position: GroupedRowPosition = GroupedRowPosition.Single
) {
    if (value.isNullOrBlank()) return
    val fontScale = LocalDensity.current.fontScale
    val keyDamp = denseFontDamp(fontScale, targetMaxScale = 1.25f, minFloor = 0.68f)
    val scaledKeyWidth = (keyWidth.value * fontScale.coerceIn(1f, 1.18f)).dp
    val outerVertPad = if (position == GroupedRowPosition.Single) 2.dp else 0.dp

    GroupedRowSurface(
        position = position,
        horizontalOuterPadding = outerHorizontalPadding,
        modifier = Modifier.padding(vertical = outerVertPad),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top
        ) {
            Text(
                text = key,
                style = SumoTightTextStyle,
                color = SumoColors.MutedText,
                fontSize = (12f * keyDamp).sp,
                lineHeight = (17.5f * keyDamp).sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .width(scaledKeyWidth)
                    .padding(top = 1.dp)
            )
            Text(
                text = value,
                style = SumoTightTextStyle,
                color = if (onClick != null) SumoColors.Link else SumoColors.Heading,
                fontSize = 13.sp,
                lineHeight = 18.5.sp,
                fontWeight = if (onClick != null) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.weight(1f)
            )
            if (onClick != null) {
                Box(
                    modifier = Modifier.height(18.5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 10.5.dp)
                }
            }
        }
    }
}

/**
 * Optical-center single-line text style without Android CJK top/bottom font padding or
 * Material 3's default 24sp top-heavy leading / +0.5sp tracking, so text aligns dead-center beside badges/icons.
 */
val SumoTightTextStyle = TextStyle(
    letterSpacing = 0.sp,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.Both
    )
)

/** Tabular-numeral (`tnum`) tight text style so ranks, records, percentages & counts align ruler-straight. */
val SumoTabularTextStyle = SumoTightTextStyle.copy(
    fontFeatureSettings = "tnum"
)

private val BadgeNewHighestBg = Color(0xFF6B3F91)
private val BadgeRetiredBg = Color(0xFF64748B)
private val DeltaBadgeShape = RoundedCornerShape(4.5.dp)

@Composable
fun RankDeltaBadge(
    movement: String?,
    isDivisionDebut: Boolean = false,
    isNewHighestRank: Boolean = false,
    isRePromotion: Boolean = false,
    isRetiredAtBasho: Boolean = false
) {
    val hasPrimary = isDivisionDebut || isNewHighestRank || isRePromotion ||
        movement == "up" || movement == "down"
    if (!hasPrimary && !isRetiredAtBasho) return
    // Crisp proportional 17dp badges: dampened text prevents glyph clipping inside fixed 17dp box at 1.5x-2.0x
    val badgeDamp = denseFontDamp(LocalDensity.current.fontScale, targetMaxScale = 1.05f, minFloor = 0.50f)
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when {
            isDivisionDebut -> Box(
                modifier = Modifier
                    .size(17.dp)
                    .clip(DeltaBadgeShape)
                    .background(SumoColors.Crimson),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "新",
                    style = SumoTightTextStyle,
                    color = Color.White,
                    fontSize = (10f * badgeDamp).sp,
                    lineHeight = (10f * badgeDamp).sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
            isNewHighestRank -> Box(
                modifier = Modifier
                    .size(17.dp)
                    .clip(DeltaBadgeShape)
                    .background(BadgeNewHighestBg),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "高",
                    style = SumoTightTextStyle,
                    color = Color.White,
                    fontSize = (10f * badgeDamp).sp,
                    lineHeight = (10f * badgeDamp).sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
            isRePromotion -> Box(
                modifier = Modifier
                    .size(17.dp)
                    .clip(DeltaBadgeShape)
                    .background(SumoColors.IndigoMid),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "再",
                    style = SumoTightTextStyle,
                    color = Color.White,
                    fontSize = (10f * badgeDamp).sp,
                    lineHeight = (10f * badgeDamp).sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
            movement == "up" -> Box(
                modifier = Modifier
                    .size(17.dp)
                    .clip(DeltaBadgeShape)
                    .background(SumoColors.RankUpSoft),
                contentAlignment = Alignment.Center
            ) {
                ArrowIconGlyph(up = true, color = SumoColors.RankUp, size = 11.5.dp)
            }
            movement == "down" -> Box(
                modifier = Modifier
                    .size(17.dp)
                    .clip(DeltaBadgeShape)
                    .background(SumoColors.CrimsonSoft),
                contentAlignment = Alignment.Center
            ) {
                ArrowIconGlyph(up = false, color = SumoColors.RankDown, size = 11.5.dp)
            }
        }
        if (isRetiredAtBasho) {
            Box(
                modifier = Modifier
                    .size(17.dp)
                    .clip(DeltaBadgeShape)
                    .background(BadgeRetiredBg),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "退",
                    style = SumoTightTextStyle,
                    color = Color.White,
                    fontSize = (10f * badgeDamp).sp,
                    lineHeight = (10f * badgeDamp).sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

private val BottomBarTabs = listOf(
    0 to "ホーム",
    1 to "番付",
    2 to "取組",
    3 to "検索"
)

/** Persistent sleek 4-tab bottom navigation bar + right-edge long-capture action button. */
@Composable
fun GrandSumoBottomBar(
    activeTab: Int,
    isCapturing: Boolean = false,
    onSelectTab: (Int) -> Unit,
    onCapture: () -> Unit = {}
) {
    val navFontScale = LocalDensity.current.fontScale
    val navDamp = denseFontDamp(navFontScale, targetMaxScale = 1.15f, minFloor = 0.56f)
    val tabFontSp = (10f * navDamp).sp
    val capFontSp = (9.5f * navDamp).sp
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SumoColors.CardBg)
            .navigationBarsPadding()
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        HorizontalDivider(thickness = SumoBorders.Hairline, color = SumoColors.TableBorder)
        Row(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .padding(vertical = 5.dp, horizontal = 6.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            BottomBarTabs.forEach { (idx, label) ->
                val selected = activeTab == idx
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(SumoShapes.Sm)
                        .clickable { onSelectTab(idx) }
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .height(26.dp)
                            .widthIn(min = 42.dp)
                            .clip(CircleShape)
                            .background(if (selected) SumoColors.Indigo else Color.Transparent)
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        BottomTabGlyph(
                            idx = idx,
                            color = if (selected) SumoColors.Gold else SumoColors.MutedText,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Text(
                        text = label,
                        style = SumoTightTextStyle,
                        fontSize = tabFontSp,
                        lineHeight = (tabFontSp.value + 1.5f).sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) SumoColors.Indigo else SumoColors.MutedText,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            // Hairline separator between navigation tabs and the screenshot action
            Box(
                modifier = Modifier
                    .padding(horizontal = 3.dp)
                    .width(SumoBorders.Thin)
                    .height(26.dp)
                    .background(SumoColors.TableBorder)
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .alpha(if (isCapturing) 0.45f else 1f)
                    .clip(SumoShapes.Sm)
                    .clickable(enabled = !isCapturing, onClick = onCapture)
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Box(
                    modifier = Modifier
                        .height(26.dp)
                        .widthIn(min = 42.dp)
                        .clip(CircleShape)
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CaptureIconGlyph(
                        color = SumoColors.Indigo,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Text(
                    text = "スクショ",
                    style = SumoTightTextStyle,
                    fontSize = capFontSp,
                    lineHeight = (capFontSp.value + 1.5f).sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SumoColors.Indigo,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

/**
 * Vertical left navigation rail for landscape tablets (Redmi K Pad landscape, 11"-13" tablets)
 * and landscape phones (Xiaomi 14 horizontal) so full vertical height stays dedicated to content.
 */
@Composable
fun GrandSumoNavigationRail(
    activeTab: Int,
    isCapturing: Boolean = false,
    onSelectTab: (Int) -> Unit,
    onCapture: () -> Unit = {}
) {
    val layout = LocalSumoWindowLayout.current
    val compactRail = layout.isShortHeight
    val railScrollState = rememberScrollState()
    val railFontScale = LocalDensity.current.fontScale
    val railDamp = denseFontDamp(railFontScale, targetMaxScale = 1.15f, minFloor = 0.55f)
    val railTabSp = (10f * railDamp).sp
    val railCapSp = (9.5f * railDamp).sp
    val pillH = if (compactRail) 24.dp else 26.dp
    Row(
        modifier = Modifier
            .fillMaxHeight()
            .background(SumoColors.Indigo)
            .statusBarsPadding()
            .background(SumoColors.CardBg)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Start))
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Start))
    ) {
        Column(
            modifier = Modifier
                .width(if (compactRail) 68.dp else 76.dp)
                .fillMaxHeight()
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                .let { if (compactRail) it.verticalScroll(railScrollState) else it }
                .padding(horizontal = 6.dp, vertical = if (compactRail) 6.dp else 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = if (compactRail) Arrangement.spacedBy(3.dp, Alignment.CenterVertically) else Arrangement.spacedBy(8.dp)
        ) {
            if (!compactRail) {
                Box(
                    modifier = Modifier
                        .padding(top = 4.dp, bottom = 10.dp)
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SumoColors.Indigo)
                        .border(SumoBorders.Standard, SumoColors.Gold.copy(alpha = 0.7f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "大",
                        style = SumoTightTextStyle,
                        color = SumoColors.Gold,
                        fontSize = (16f * railDamp).sp,
                        lineHeight = (16f * railDamp).sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            BottomBarTabs.forEach { (idx, label) ->
                val selected = activeTab == idx
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(SumoShapes.Sm)
                        .clickable { onSelectTab(idx) }
                        .padding(vertical = if (compactRail) 4.dp else 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .height(pillH)
                            .widthIn(min = 40.dp)
                            .clip(CircleShape)
                            .background(if (selected) SumoColors.Indigo else Color.Transparent)
                            .padding(horizontal = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        BottomTabGlyph(
                            idx = idx,
                            color = if (selected) SumoColors.Gold else SumoColors.MutedText,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Text(
                        text = label,
                        style = SumoTightTextStyle,
                        fontSize = railTabSp,
                        lineHeight = (railTabSp.value + 1.5f).sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) SumoColors.Indigo else SumoColors.MutedText,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            if (!compactRail) {
                Spacer(modifier = Modifier.weight(1f))
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp)
                    .height(SumoBorders.Thin)
                    .background(SumoColors.TableBorder)
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (isCapturing) 0.45f else 1f)
                    .clip(SumoShapes.Sm)
                    .clickable(enabled = !isCapturing, onClick = onCapture)
                    .padding(vertical = if (compactRail) 4.dp else 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .height(pillH)
                        .widthIn(min = 40.dp)
                        .clip(CircleShape)
                        .padding(horizontal = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CaptureIconGlyph(
                        color = SumoColors.Indigo,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Text(
                    text = "スクショ",
                    style = SumoTightTextStyle,
                    fontSize = railCapSp,
                    lineHeight = (railCapSp.value + 1.5f).sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SumoColors.Indigo,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        Box(
            modifier = Modifier
                .width(SumoBorders.Thin)
                .fillMaxHeight()
                .background(SumoColors.TableBorder)
        )
    }
}

fun formatBashoIdJp(bashoId: String): String {
    if (bashoId.length != 6) return bashoId
    val y = bashoId.take(4).toIntOrNull() ?: return bashoId
    val m = bashoId.drop(4).toIntOrNull() ?: return bashoId
    if (m !in 1..12) return bashoId
    return "${y}年${m}月"
}

/** Formats a 6-digit bashoId ("202611") into Japanese era month ("令和8年11月"). */
fun formatBashoIdEraJp(bashoId: String): String {
    if (bashoId.length != 6) return bashoId
    val y = bashoId.take(4).toIntOrNull() ?: return bashoId
    val m = bashoId.drop(4).toIntOrNull() ?: return bashoId
    if (m !in 1..12) return bashoId
    val eraPrefix = when {
        y > 2019 || (y == 2019 && m >= 5) -> "令和${if (y == 2019) "元" else (y - 2018)}年"
        y > 1989 || (y == 1989 && m >= 1) -> "平成${if (y == 1989) "元" else (y - 1988)}年"
        y > 1926 || (y == 1926 && m == 12) -> "昭和${if (y == 1926) "元" else (y - 1925)}年"
        y > 1912 || (y == 1912 && m >= 8) -> "大正${if (y == 1912) "元" else (y - 1911)}年"
        y > 1868 || (y == 1868 && m >= 9) -> "明治${if (y == 1868) "元" else (y - 1867)}年"
        y > 1865 || (y == 1865 && m >= 5) -> "慶応${if (y == 1865) "元" else (y - 1864)}年"
        else -> "${y}年"
    }
    return "${eraPrefix}${m}月"
}

private val RECORD_EMBEDDED_AWARD_REGEX = Regex("\\s*[優同準技殊敢]+\\s*")
private val RECORD_RETIRED_PREFIX_REGEX = Regex("\\s*(?:【引退】|\\[引退])\\s*")

/**
 * Strips matching outer parentheses (e.g. "(2勝1敗)" -> "2勝1敗"), removes redundant
 * retirement prefix tags (e.g. "【引退】 3勝4敗" -> "3勝4敗", already indicated by gray card bg),
 * and removes legacy embedded award marks (e.g. "14勝1敗 優技殊敢" -> "14勝1敗").
 */
fun cleanRecordRaw(raw: String?): String? {
    var s = raw?.trim()?.ifBlank { null } ?: return null
    s = s.replace(RECORD_RETIRED_PREFIX_REGEX, " ").trim()
    if (s.isEmpty()) return null
    while (s.length >= 2) {
        val open = s.first()
        val close = s.last()
        val isPair = (open == '(' && close == ')') || (open == '（' && close == '）')
        if (!isPair) break
        var depth = 0
        var wrapsWhole = true
        for (i in 0 until s.length - 1) {
            val ch = s[i]
            if (ch == open) {
                depth++
            } else if (ch == close) {
                depth--
                if (depth == 0) {
                    wrapsWhole = false
                    break
                }
            }
        }
        if (!wrapsWhole) break
        s = s.substring(1, s.length - 1).trim()
    }
    s = s.replace(RECORD_EMBEDDED_AWARD_REGEX, " ").trim()
    return s.ifBlank { null }
}

/**
 * Official JSA Kinboshi (金星) check:
 * Makuuchi regulation bout (not playoff, not fusensho, not hansoku foul) where a Maegashira defeats a Yokozuna.
 */
fun isKinboshiBout(
    divisionCode: Int,
    isPlayoff: Boolean,
    isFusensho: Boolean,
    winnerRank: String?,
    loserRank: String?,
    kimariteName: String? = null
): Boolean {
    if (divisionCode != 1 || isPlayoff || isFusensho) return false
    if (kimariteName?.trim() == "反則") return false
    val w = winnerRank?.trim().orEmpty()
    val l = loserRank?.trim().orEmpty()
    val loserIsYokozuna = l.contains("横")
    val winnerIsMaegashira = w.contains("前") && !w.contains("相撲") && !w.contains("横") && !w.contains("大") && !w.contains("関") && !w.contains("小")
    return loserIsYokozuna && winnerIsMaegashira
}

/**
 * Computes the ISO date ("YYYY-MM-DD") for a basho day (1..15) or playoff (16 = senshuraku/endDate)
 * directly from the basho's official start_date / end_date.
 */
fun computeBashoDayIsoDate(basho: BashoItem?, day: Int): String? {
    if (basho == null) return null
    val start = basho.startDate?.trim()?.ifBlank { null }
    val end = basho.endDate?.trim()?.ifBlank { null }
    if (day == 16) {
        if (end != null) return end
        if (start != null) return runCatching { LocalDate.parse(start).plusDays(14).toString() }.getOrNull()
        return null
    }
    if (day in 1..15 && start != null) {
        return runCatching { LocalDate.parse(start).plusDays((day - 1).toLong()).toString() }.getOrNull()
    }
    return null
}

private val ERA_REIWA = LocalDate.of(2019, 5, 1)
private val ERA_HEISEI = LocalDate.of(1989, 1, 8)
private val ERA_SHOWA = LocalDate.of(1926, 12, 25)
private val ERA_TAISHO = LocalDate.of(1912, 7, 30)
private val ERA_MEIJI = LocalDate.of(1868, 1, 25)

private fun isIsoDateLike(s: String): Boolean =
    s.length == 10 && s[4] == '-' && s[7] == '-' &&
        s[0] in '0'..'9' && s[1] in '0'..'9' && s[2] in '0'..'9' && s[3] in '0'..'9' &&
        s[5] in '0'..'9' && s[6] in '0'..'9' && s[8] in '0'..'9' && s[9] in '0'..'9'

/** Converts an ISO date ("2026-11-22") to unified Japanese era format ("令和8年11月22日"). */
fun formatIsoDateJp(iso: String?): String? {
    val s = iso?.trim()?.ifBlank { null } ?: return null
    if (!isIsoDateLike(s)) return s
    val d = runCatching { LocalDate.parse(s) }.getOrNull() ?: return s
    val y = d.year
    val m = d.monthValue
    val day = d.dayOfMonth
    val eraPrefix = when {
        !d.isBefore(ERA_REIWA) -> "令和${if (y == 2019) "元" else (y - 2018)}年"
        !d.isBefore(ERA_HEISEI) -> "平成${if (y == 1989) "元" else (y - 1988)}年"
        !d.isBefore(ERA_SHOWA) -> "昭和${if (y == 1926) "元" else (y - 1925)}年"
        !d.isBefore(ERA_TAISHO) -> "大正${if (y == 1912) "元" else (y - 1911)}年"
        !d.isBefore(ERA_MEIJI) -> "明治${if (y == 1868) "元" else (y - 1867)}年"
        else -> "${y}年"
    }
    return "${eraPrefix}${m}月${day}日"
}

/** Zero-exception fast ISO ("2026-11-22") -> compact month/day ("11/22") formatter. */
fun formatIsoDateShortMd(iso: String?): String? {
    val s = iso?.trim()?.ifBlank { null } ?: return null
    if (isIsoDateLike(s)) {
        val m = (s[5] - '0') * 10 + (s[6] - '0')
        val day = (s[8] - '0') * 10 + (s[9] - '0')
        if (m in 1..12 && day in 1..31) return "$m/$day"
    }
    val d = runCatching { LocalDate.parse(s) }.getOrNull() ?: return null
    return "${d.monthValue}/${d.dayOfMonth}"
}

private val TRAILING_SCRAPED_AGE_REGEX = Regex("""[（(]\s*\d+\s*歳\s*[）)]\s*$""")

/**
 * Formats wrestler/staff birth date uniformly in Japanese era style, preferring valid ISO dates,
 * stripping stale scraped static age suffixes (e.g. "（54歳）"), and ignoring malformed raw strings.
 */
fun formatBirthDateJp(raw: String?, iso: String?): String? {
    val cleanIso = iso?.trim()?.ifBlank { null }
    if (cleanIso == "1899-01-01") return null
    if (cleanIso != null && isIsoDateLike(cleanIso) && runCatching { LocalDate.parse(cleanIso) }.isSuccess) {
        return formatIsoDateJp(cleanIso)
    }
    val cleanRaw = raw?.trim()?.replace(TRAILING_SCRAPED_AGE_REGEX, "")?.trim()?.ifBlank { null } ?: return null
    if (cleanRaw == "明治32年1月1日" || cleanRaw == "1899-01-01") return null
    if (isIsoDateLike(cleanRaw) && runCatching { LocalDate.parse(cleanRaw) }.isSuccess) {
        return formatIsoDateJp(cleanRaw)
    }
    if (cleanRaw.contains('年') && cleanRaw.any { it.isDigit() || it in "元一二三四五六七八九十" }) {
        return cleanRaw
    }
    return null
}

private val DASH_PLACEHOLDER_REGEX = Regex("""^[-—–－\s]+$""")
private val TRAILING_DASH_PLACEHOLDER_REGEX = Regex("""\s+[-—–－]{3,}$""")

/** Removes BOM and trailing dash placeholders (e.g. "国の富士 -----------") from historical shikona/kana strings. */
fun cleanShikonaDisplay(raw: String?): String {
    val s = raw?.replace("\uFEFF", "")?.trim() ?: return ""
    if (s.isEmpty() || DASH_PLACEHOLDER_REGEX.matches(s)) return ""
    return s.replace(TRAILING_DASH_PLACEHOLDER_REGEX, "").trim()
}

private val INVALID_BIRTHPLACE_TOKENS = setOf("-", "—", "–", "－", "不明", "?", "？", "なし")

/**
 * Returns the full official birthplace string (municipality-level from sumo.or.jp when available).
 * Filters out dash/unknown placeholders and shifted numeric basho dates (e.g. "1958.01", "1764.03"),
 * and optionally simplifies "A → B" transfers to "B" in compact cards.
 */
fun formatBirthplace(raw: String?, compact: Boolean = false): String? {
    val s = raw?.replace("\uFEFF", "")?.trim()?.ifBlank { null } ?: return null
    if (DASH_PLACEHOLDER_REGEX.matches(s) || s in INVALID_BIRTHPLACE_TOKENS || s[0].isDigit()) return null
    if (compact && s.contains("→")) {
        val latest = s.substringAfterLast("→").trim()
        if (latest.isNotEmpty() && !DASH_PLACEHOLDER_REGEX.matches(latest) && latest !in INVALID_BIRTHPLACE_TOKENS && !latest[0].isDigit()) {
            return latest
        }
    }
    return s
}

/**
 * Extracts Prefecture / Country prefix from a detailed birthplace string for Search filtering.
 */
fun extractBirthplaceFilterKey(raw: String?): String? {
    val cleaned = raw?.trim()?.ifBlank { null } ?: return null
    if (DASH_PLACEHOLDER_REGEX.matches(cleaned)) return null
    val s = if (cleaned.contains("→")) cleaned.substringAfterLast("→").trim() else cleaned
    if (s.isEmpty() || s in INVALID_BIRTHPLACE_TOKENS || s[0].isDigit()) return null
    val key = when {
        s.startsWith("北海道") -> "北海道"
        s.startsWith("東京都") -> "東京都"
        s.startsWith("京都府") -> "京都府"
        s.startsWith("大阪府") -> "大阪府"
        s.indexOf('県') in 1..4 -> s.substring(0, s.indexOf('県') + 1)
        s.startsWith("米国") -> "米国"
        else -> s.substringBefore('・').substringBefore('（').substringBefore('(').substringBefore(' ').trim()
    }
    return key.takeIf { it.isNotBlank() && it !in INVALID_BIRTHPLACE_TOKENS }
}

private val KANJI_DIGIT_MAP = mapOf(
    '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5,
    '六' to 6, '七' to 7, '八' to 8, '九' to 9
)

private val BASHO_6_REGEX = Regex("""\b((?:17|18|19|20)\d{2})(0[1-9]|1[0-2])\b""")
private val BASHO_NUM_YM_REGEX = Regex("""((?:17|18|19|20)\d{2})[./年\-](\d{1,2})""")
private val BASHO_ERA_REGEX = Regex(
    """(令和|平成|昭和|大正|明治|慶応|元治|文久|万延|安政|嘉永|弘化|天保|文政|文化|享和|寛政|天明|安永|明和|宝暦)(元|[一二三四五六七八九十]+|\d{1,2})年\s*([一二三四五六七八九十]+|\d{1,2})月"""
)

private fun normalizeFullWidthDigits(s: String): String {
    val sb = StringBuilder(s.length)
    for (ch in s) {
        sb.append(if (ch in '０'..'９') ('0' + (ch - '０')) else ch)
    }
    return sb.toString()
}

fun parseKanjiOrArabicInt(raw: String): Int? {
    val s = normalizeFullWidthDigits(raw.trim())
    s.toIntOrNull()?.let { return it }
    if (s == "元") return 1
    if (s == "十") return 10
    val tenIdx = s.indexOf('十')
    if (tenIdx >= 0) {
        if (tenIdx > 1 || s.length - tenIdx - 1 > 1) return null
        val tens = if (tenIdx == 0) 1 else (KANJI_DIGIT_MAP[s[0]] ?: return null)
        val ones = if (tenIdx == s.lastIndex) 0 else (KANJI_DIGIT_MAP[s[tenIdx + 1]] ?: return null)
        return tens * 10 + ones
    }
    return if (s.length == 1) KANJI_DIGIT_MAP[s[0]] else null
}

/**
 * Parses Japanese era or numeric basho text (e.g. "令和七年三月場所", "昭和六十三年三月場所",
 * "平成25年一月", "2023.05", "2023年5月", "202305") into a 6-digit bashoId ("202305").
 */
fun parseJapaneseBashoId(raw: String?): String? {
    val s = raw?.trim()?.ifBlank { null }?.let(::normalizeFullWidthDigits) ?: return null
    if (s.contains("大阪")) return null
    BASHO_6_REGEX.find(s)?.let { m ->
        return m.groupValues[1] + m.groupValues[2]
    }
    BASHO_NUM_YM_REGEX.find(s)?.let { m ->
        val y = m.groupValues[1].toIntOrNull() ?: return null
        val mo = m.groupValues[2].toIntOrNull() ?: return null
        if (y in 1757..2035 && mo in 1..12) return String.format(Locale.US, "%04d%02d", y, mo)
    }
    val eraMatch = BASHO_ERA_REGEX.find(s)
    if (eraMatch != null) {
        val era = eraMatch.groupValues[1]
        val eraYear = parseKanjiOrArabicInt(eraMatch.groupValues[2]) ?: return null
        val baseYear = when (era) {
            "令和" -> 2018
            "平成" -> 1988
            "昭和" -> 1925
            "大正" -> 1911
            "明治" -> 1867
            "慶応" -> 1864
            "元治" -> 1863
            "文久" -> 1860
            "万延" -> 1859
            "安政" -> 1853
            "嘉永" -> 1847
            "弘化" -> 1843
            "天保" -> 1829
            "文政" -> 1817
            "文化" -> 1803
            "享和" -> 1800
            "寛政" -> 1788
            "天明" -> 1780
            "安永" -> 1771
            "明和" -> 1763
            "宝暦" -> 1750
            else -> return null
        }
        val mo = parseKanjiOrArabicInt(eraMatch.groupValues[3]) ?: return null
        val y = baseYear + eraYear
        if (y in 1757..2035 && mo in 1..12) return String.format(Locale.US, "%04d%02d", y, mo)
    }
    return null
}

private val INLINE_SPACE_RUN_REGEX = Regex("[ \\t　]+")

/**
 * Formats arrow-separated history strings (e.g. 改名歴, 年寄名跡, 本名変遷, 部屋変遷) so:
 *  - Bare "A→B" arrows are normalized with clean spacing,
 *  - Spaces inside a single name ("照ノ富士 春雄") become non-breaking spaces (\u00A0) so a full name
 *    never splits across two lines,
 *  - "\u00A0→ " keeps the arrow glued to the preceding name so line breaks only occur AFTER "→".
 */
fun formatArrowChainNoSplit(raw: String?): String? {
    val s = raw?.replace("\uFEFF", "")?.trim()?.ifBlank { null } ?: return null
    if ('→' !in s) return s
    val parts = s.split('→').mapNotNull { seg ->
        val trimmed = seg.trim()
        if (trimmed.isEmpty()) null else trimmed.replace(INLINE_SPACE_RUN_REGEX, "\u00A0")
    }
    return if (parts.isEmpty()) null else parts.joinToString("\u00A0→ ")
}

private val RECORD_PAREN_GROUP_REGEX = Regex("[（(][^）)]+[）)]")
private val RECORD_STAT_UNIT_REGEX = Regex("\\d+(?:勝|敗|休|痛分|分|預|無|出)")
private val RECORD_SLASH_REGEX = Regex("\\s*([／/])\\s*")

private fun joinWithWordJoiner(token: String): String {
    if (token.length <= 1) return token
    return buildString(token.length * 2 - 1) {
        for (i in token.indices) {
            if (i > 0) append('\u2060')
            append(token[i])
        }
    }
}

/**
 * Prevents ugly mid-token CJK line breaks inside career/makuuchi record lines:
 *  - Keeps parenthesized basho counts atomic (e.g. "(103場所)" / "（140場所）"),
 *  - Keeps numeric W/L/A/출 stat units atomic (e.g. "1282出", "155休"),
 *  - Glues "／" / "/" to the preceding char so breaks occur cleanly AFTER the slash,
 *  - Keeps short comma-separated award tokens atomic (e.g. "22準優勝", "3殊勲賞") and breaks AFTER "、".
 */
fun formatRecordLineNoSplit(raw: String?): String? {
    val s = raw?.trim()?.ifBlank { null } ?: return null
    val segments = s.split('、')
    return buildString(s.length + 48) {
        segments.forEachIndexed { idx, seg ->
            val t = seg.trim()
            if (idx > 0 && t.length in 2..8) {
                append(joinWithWordJoiner(t))
            } else {
                var protected = RECORD_PAREN_GROUP_REGEX.replace(t) { m -> joinWithWordJoiner(m.value) }
                protected = RECORD_STAT_UNIT_REGEX.replace(protected) { m -> joinWithWordJoiner(m.value) }
                protected = RECORD_SLASH_REGEX.replace(protected) { m ->
                    val sl = m.groupValues[1]
                    if (sl == "/") "\u2060/ " else "\u2060／\u200B"
                }
                append(protected)
            }
            if (idx < segments.lastIndex) {
                append('\u2060')
                append('、')
            }
        }
    }
}

private val RANK_TRAILING_PAREN_REGEX = Regex("""[（(][^）)]+[）)]\s*$""")

/**
 * Strips parenthesized promotion dates (e.g. "横綱（令和7年5月）" -> "横綱") and normalizes
 * "張出横綱" -> "横綱" for compact badges/chips where promotion dates cause wrapping or double-parens.
 */
fun normalizeCompactRankName(raw: String?): String? {
    val s = raw?.trim()?.ifBlank { null } ?: return null
    val cleaned = s.replace(RANK_TRAILING_PAREN_REGEX, "").trim()
    return when {
        cleaned.isBlank() -> null
        cleaned == "張出横綱" -> "横綱"
        else -> cleaned
    }
}

fun formatHeyaName(raw: String?, withSuffix: Boolean = true, compact: Boolean = false): String? {
    val s = raw?.trim()?.ifBlank { null } ?: return null
    if (DASH_PLACEHOLDER_REGEX.matches(s)) return null
    if (s.contains("→")) {
        if (!compact) {
            return if (withSuffix) s
            else s.split("→").joinToString(" → ") { it.trim().removeSuffix("部屋") }
        }
        val latest = s.substringAfterLast("→").trim().removeSuffix("部屋").ifBlank { null } ?: return s
        return if (withSuffix) "${latest}部屋" else latest
    }
    val clean = s.removeSuffix("部屋").ifBlank { null } ?: return null
    return if (withSuffix) "${clean}部屋" else clean
}

/** Auto-appearing scroll-to-top floating button (suppresses flicker during programmatic scroll). */
@Composable
fun BoxScope.ScrollToTopFab(listState: LazyListState) {
    var visible by remember(listState) { mutableStateOf(false) }
    var scrollingToTop by remember(listState) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(listState) {
        // Emit only when coarse (scrolling, pastThreshold) state changes — eliminates 120Hz per-pixel coroutine churn!
        snapshotFlow {
            val scrolling = listState.isScrollInProgress
            val past = listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 240
            (if (scrolling) 2 else 0) or (if (past) 1 else 0)
        }.collectLatest { bits ->
            val scrolling = (bits and 2) != 0
            val past = (bits and 1) != 0
            if (scrollingToTop) {
                visible = false
                if (!scrolling || !past) scrollingToTop = false
            } else if (scrolling) {
                visible = past
            } else if (visible) {
                delay(1800)
                if (!listState.isScrollInProgress) visible = false
            }
        }
    }

    val isCapturing = LocalIsCapturing.current
    AnimatedVisibility(
        visible = visible && !isCapturing,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(16.dp)
    ) {
        SmallFloatingActionButton(
            onClick = {
                scrollingToTop = true
                visible = false
                scope.launch {
                    if (listState.firstVisibleItemIndex > 18) {
                        listState.scrollToItem(12)
                    }
                    listState.animateScrollToItem(0)
                    scrollingToTop = false
                }
            },
            containerColor = SumoColors.Indigo,
            contentColor = SumoColors.Gold,
            shape = CircleShape,
            modifier = Modifier
                .size(44.dp)
                .border(1.2.dp, SumoColors.Gold.copy(alpha = 0.8f), CircleShape)
        ) {
            ArrowIconGlyph(up = true, color = SumoColors.Gold, size = 18.dp)
        }
    }
}

/** Fullscreen lightbox for portraits, tegata, heya staff photos, and animated kimarite GIFs. */
@Composable
fun FullscreenLocalImageDialog(
    db: SumoDatabase,
    localPath: String,
    title: String? = null,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .clickable(onClick = onDismiss)
        ) {
            val reloadTick = LocalImageReloadTick.current
            val imagePresent = remember(localPath, reloadTick) {
                db.hasImageSync(localPath) || !db.isImageFileCached(localPath)
            }
            if (imagePresent) {
                LocalSumoImage(
                    db = db,
                    localPath = localPath,
                    contentDescription = title,
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                        .padding(horizontal = 12.dp, vertical = 56.dp),
                    contentScale = ContentScale.Fit,
                    maxDecodePx = 2048,
                    placeholderBackground = Color.Transparent
                )
            } else {
                Text(
                    text = "画像が見つかりませんでした",
                    style = SumoTightTextStyle,
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 13.5.sp,
                    modifier = Modifier.align(Alignment.Center)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.68f), Color.Transparent)
                        )
                    )
                    .statusBarsPadding()
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = title.orEmpty(),
                    style = SumoTightTextStyle,
                    color = Color.White,
                    fontSize = 15.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "閉じる",
                        style = SumoTightTextStyle,
                        color = Color.White,
                        fontSize = 12.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

/**
 * Zero-washout over-blend crossfade for page/tab transitions.
 *
 * Unlike symmetric `fadeIn togetherWith fadeOut` (which drops combined opacity to 50-75%
 * mid-transition and bleeds bright page background through dark headers & cards, causing a
 * "white flash"), this keeps the outgoing layer 100% opaque underneath while the incoming
 * layer fades smoothly from 0 -> 1 on top (`targetContentZIndex = 1f`).
 * Pair with an opaque `.background(SumoColors.Page)` on the content root inside AnimatedContent.
 */
fun sumoOpaqueCrossfade(durationMs: Int = 185): ContentTransform {
    val safeDur = durationMs.coerceAtLeast(80)
    return fadeIn(
        animationSpec = tween(durationMillis = safeDur, easing = FastOutSlowInEasing)
    ).togetherWith(
        fadeOut(
            animationSpec = tween(
                durationMillis = 30,
                delayMillis = (safeDur - 15).coerceAtLeast(0),
                easing = LinearEasing
            )
        )
    ).apply {
        targetContentZIndex = 1f
    }
}

private val AWARD_MARK_SHAPE = RoundedCornerShape(3.5.dp)

data class AwardMarkStyle(
    val bg: Color,
    val border: Color,
    val text: Color
)

@Immutable
data class AwardChipColors(
    val bg: Color,
    val fg: Color,
    val border: Color? = null
)

/**
 * Unified Japanese Neo-Sumo ("和色") Award Palette shared across Profile chips,
 * Career Breakdown pills, Yusho/Sansho tables, and single-char banzuke award badges:
 *  - 優勝 (6 divisions): matches the 6-division RankStyles colors (solid soft fills)
 *  - 準優勝: Makuuchi = Silver-Slate (金冠/銀亜), lower divisions = white fill + matching division border
 *  - 三賞・金星: 4 fully distinct hues — 殊勲 (Crimson), 敢闘 (Ruri Blue), 技能 (Shobu Purple), 金星 (Kinpaku Gold)
 */
object AwardPalette {
    val YUSHO_MAKUUCHI = AwardChipColors(bg = Color(0xFFFFF4CC), fg = Color(0xFF8A5800), border = Color(0xFFE0B43C))
    val YUSHO_JURYO = AwardChipColors(bg = Color(0xFFF6E7DC), fg = Color(0xFF7E3A18), border = Color(0xFFD2936B))
    val YUSHO_MAKUSHITA = AwardChipColors(bg = Color(0xFFE6F3F8), fg = Color(0xFF1C5368), border = Color(0xFF8EC0D2))
    val YUSHO_SANDANME = AwardChipColors(bg = Color(0xFFF0ECF8), fg = Color(0xFF4D3E76), border = Color(0xFFBCB0D8))
    val YUSHO_JONIDAN = AwardChipColors(bg = Color(0xFFEEF6E4), fg = Color(0xFF3E6123), border = Color(0xFFA9C888))
    val YUSHO_JONOKUCHI = AwardChipColors(bg = Color(0xFFF4EFE8), fg = Color(0xFF5D4F3F), border = Color(0xFFC5B8A8))

    val JUN_MAKUUCHI = AwardChipColors(bg = Color(0xFFEFF3F8), fg = Color(0xFF364B6B), border = Color(0xFFA8B8CE))
    val JUN_JURYO = AwardChipColors(bg = Color(0xFFFFFFFF), fg = Color(0xFF7E3A18), border = Color(0xFFCC8C64))
    val JUN_MAKUSHITA = AwardChipColors(bg = Color(0xFFFFFFFF), fg = Color(0xFF1C5368), border = Color(0xFF82B7CA))
    val JUN_SANDANME = AwardChipColors(bg = Color(0xFFFFFFFF), fg = Color(0xFF4D3E76), border = Color(0xFFB0A2CE))
    val JUN_JONIDAN = AwardChipColors(bg = Color(0xFFFFFFFF), fg = Color(0xFF3E6123), border = Color(0xFF9EC07C))
    val JUN_JONOKUCHI = AwardChipColors(bg = Color(0xFFFFFFFF), fg = Color(0xFF5D4F3F), border = Color(0xFFBBAEA0))

    val SHUKUN = AwardChipColors(bg = Color(0xFFFCECEC), fg = Color(0xFFB82E2E), border = Color(0xFFF0BDBD))
    val KANTO = AwardChipColors(bg = Color(0xFFE9F0FC), fg = Color(0xFF1E408A), border = Color(0xFFB6CBF2))
    val GINO = AwardChipColors(bg = Color(0xFFF1ECFA), fg = Color(0xFF5B3899), border = Color(0xFFCBBBE8))
    val KINBOSHI = YUSHO_MAKUUCHI

    val TOKUI_LINK = AwardChipColors(bg = SumoColors.IndigoSoft, fg = SumoColors.Link, border = null)
    val TOKUI_NEUTRAL = AwardChipColors(bg = SumoColors.ChipBg, fg = SumoColors.Heading, border = null)

    fun divisionYusho(divisionCode: Int): AwardChipColors = when (divisionCode) {
        1 -> YUSHO_MAKUUCHI
        2 -> YUSHO_JURYO
        3 -> YUSHO_MAKUSHITA
        4 -> YUSHO_SANDANME
        5 -> YUSHO_JONIDAN
        6 -> YUSHO_JONOKUCHI
        else -> TOKUI_NEUTRAL
    }

    fun divisionJunYusho(divisionCode: Int): AwardChipColors = when (divisionCode) {
        1 -> JUN_MAKUUCHI
        2 -> JUN_JURYO
        3 -> JUN_MAKUSHITA
        4 -> JUN_SANDANME
        5 -> JUN_JONIDAN
        6 -> JUN_JONOKUCHI
        else -> JUN_MAKUUCHI
    }
}

/**
 * Distinct Neo-Sumo styling for single-character banzuke award marks:
 *  - 優 (優勝): Kinpaku Gold fill + Deep Indigo bold text
 *  - 同 (優勝同点 / 決定戦敗退): Silver-Slate fill + strong silver border
 *  - 準 (準優勝 / 次点): Light Silver fill + muted silver border & text
 *  - 殊 (殊勲賞): Akane Crimson
 *  - 敢 (敢闘賞): Ruri Blue
 *  - 技 (技能賞): Shobu Purple
 */
fun styleForAwardMark(ch: Char): AwardMarkStyle = when (ch) {
    '優' -> AwardMarkStyle(
        bg = SumoColors.Gold,
        border = SumoColors.AwardGold.copy(alpha = 0.45f),
        text = SumoColors.Indigo
    )
    '同' -> AwardMarkStyle(
        bg = Color(0xFFEFF3F8),
        border = Color(0xFF8DA1BC),
        text = Color(0xFF364B6B)
    )
    '準' -> AwardMarkStyle(
        bg = Color(0xFFF6F8FC),
        border = Color(0xFFB8C4D4),
        text = Color(0xFF52637A)
    )
    '殊' -> AwardMarkStyle(
        bg = Color(0xFFFCECEC),
        border = Color(0xFFE5A5A5),
        text = Color(0xFFB82E2E)
    )
    '敢' -> AwardMarkStyle(
        bg = Color(0xFFE9F0FC),
        border = Color(0xFF9EBCEB),
        text = Color(0xFF1E408A)
    )
    '技' -> AwardMarkStyle(
        bg = Color(0xFFF1ECFA),
        border = Color(0xFFBBA6E0),
        text = Color(0xFF5B3899)
    )
    else -> AwardMarkStyle(
        bg = SumoColors.GoldSoft,
        border = SumoColors.Gold.copy(alpha = 0.72f),
        text = SumoColors.AwardGold
    )
}

/** Concise breakdown string distinguishing 優勝同点 (同) from 次点準優勝 (次). */
fun formatJunYushoSubLabel(doCount: Int, junCount: Int): String? = when {
    doCount > 0 && junCount > 0 -> "同${doCount}・次${junCount}"
    doCount > 0 -> "同${doCount}"
    junCount > 0 -> "次${junCount}"
    else -> null
}

/** Concise breakdown string for 三賞合計 (殊勲・敢闘・技能), omitting 0-counts. */
fun formatSanshoSubLabel(shukun: Int, kanto: Int, gino: Int): String? {
    val parts = buildList(3) {
        if (shukun > 0) add("殊$shukun")
        if (kanto > 0) add("敢$kanto")
        if (gino > 0) add("技$gino")
    }
    return if (parts.isEmpty()) null else parts.joinToString("・")
}

private fun canonicalAwardOrder(ch: Char): Int = when (ch) {
    '優' -> 0
    '同' -> 1
    '準' -> 2
    '殊' -> 3
    '敢' -> 4
    '技' -> 5
    else -> 6
}

/** Canonicalizes single-char award marks into standard JSA order: 優/同/準 → 殊 → 敢 → 技. */
fun canonicalizeAwardMarks(awardMarks: String?): List<Char> {
    if (awardMarks.isNullOrBlank()) return emptyList()
    return awardMarks
        .filter { !it.isWhitespace() }
        .toList()
        .distinct()
        .sortedBy { canonicalAwardOrder(it) }
}

@Composable
fun AwardMarkBadge(
    mark: Char,
    size: Dp = 16.dp,
    fontSize: TextUnit = 9.sp,
    modifier: Modifier = Modifier
) {
    val st = styleForAwardMark(mark)
    val badgeDamp = denseFontDamp(LocalDensity.current.fontScale, targetMaxScale = 1.05f, minFloor = 0.50f)
    val effFontSp = (fontSize.value * badgeDamp).sp
    Box(
        modifier = modifier
            .size(size)
            .clip(AWARD_MARK_SHAPE)
            .background(st.bg)
            .border(SumoBorders.Hairline, st.border, AWARD_MARK_SHAPE),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = mark.toString(),
            style = SumoTightTextStyle,
            fontSize = effFontSp,
            lineHeight = effFontSp,
            fontWeight = FontWeight.ExtraBold,
            color = st.text,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
fun AwardMarksRow(
    awardMarks: String?,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val marks = remember(awardMarks) { canonicalizeAwardMarks(awardMarks) }
    if (marks.isEmpty()) return
    val badgeSize = when {
        compact && marks.size >= 4 -> 12.5.dp
        compact && marks.size == 3 -> 13.5.dp
        compact -> 15.dp
        else -> 16.dp
    }
    val fontSize = when {
        compact && marks.size >= 4 -> 7.5.sp
        compact && marks.size == 3 -> 8.sp
        compact -> 8.5.sp
        else -> 9.sp
    }
    val gap = when {
        compact && marks.size >= 3 -> 1.dp
        else -> 2.dp
    }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.CenterVertically
    ) {
        marks.forEach { ch ->
            AwardMarkBadge(mark = ch, size = badgeSize, fontSize = fontSize)
        }
    }
}
