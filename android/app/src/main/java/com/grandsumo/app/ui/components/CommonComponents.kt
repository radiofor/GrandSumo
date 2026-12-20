package com.grandsumo.app.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.grandsumo.app.data.BashoItem
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.SumoColors
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

val LocalNavigateHome = compositionLocalOf<(() -> Unit)?> { null }

/**
 * App-wide encyclopedia hyperlink router so any screen can seamlessly jump to any
 * Rikishi, Basho/Banzuke, Torikumi, Heya (with Search fallback for historical stables),
 * Kimarite detail, H2H, Rikishi-Basho, or pre-filtered Search (by heya / birthplace / university).
 */
data class SumoNavigator(
    val openHome: () -> Unit = {},
    val openBanzuke: (bashoId: String) -> Unit = {},
    val openTorikumi: (bashoId: String, day: Int?, div: Int?) -> Unit = { _, _, _ -> },
    val openRikishi: (rikishiId: Int) -> Unit = {},
    val openRikishiBasho: (rikishiId: Int, bashoId: String?) -> Unit = { _, _ -> },
    val openOpponent: (rikishiId: Int, opponentId: Int) -> Unit = { _, _ -> },
    val openKimariteBouts: (rikishiId: Int, kimariteName: String, asWinner: Boolean) -> Unit = { _, _, _ -> },
    val openHeya: (heyaId: Int) -> Unit = {},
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
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = (w * 0.13f).coerceAtLeast(1.6.dp.toPx()), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val roof = Path().apply {
            moveTo(w * 0.12f, h * 0.48f)
            lineTo(w * 0.50f, h * 0.14f)
            lineTo(w * 0.88f, h * 0.48f)
        }
        drawPath(roof, color = color, style = stroke)
        val walls = Path().apply {
            moveTo(w * 0.24f, h * 0.44f)
            lineTo(w * 0.24f, h * 0.86f)
            lineTo(w * 0.76f, h * 0.86f)
            lineTo(w * 0.76f, h * 0.44f)
        }
        drawPath(walls, color = color, style = stroke)
    }
}

/** Uniform vector triangle indicator (down when collapsed, up when expanded) — immune to Unicode font size drift. */
@Composable
fun DropdownArrowGlyph(
    expanded: Boolean = false,
    color: Color,
    size: Dp = 9.5.dp
) {
    Canvas(modifier = Modifier.size(size)) {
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
        drawPath(path, color = color)
    }
}

/** Crisp bold vertical arrow vector (up/down) — used for rank movement badges & scroll-to-top FAB. */
@Composable
fun ArrowIconGlyph(
    up: Boolean,
    color: Color,
    size: Dp = 11.dp
) {
    Canvas(modifier = Modifier.size(size)) {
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
        drawPath(path, color = color, style = stroke)
    }
}

/** Crisp horizontal chevron vector (left = back/prev, right = next/drilldown). */
@Composable
fun ChevronGlyph(
    isLeft: Boolean = false,
    color: Color,
    size: Dp = 11.dp
) {
    Canvas(modifier = Modifier.size(size)) {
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
        drawPath(path, color = color, style = stroke)
    }
}

/** Crisp filled right-pointing play triangle (immune to emoji substitution). */
@Composable
fun PlayTriangleGlyph(
    color: Color = Color.White,
    size: Dp = 8.5.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = Path().apply {
            moveTo(w * 0.20f, h * 0.12f)
            lineTo(w * 0.88f, h * 0.50f)
            lineTo(w * 0.20f, h * 0.88f)
            close()
        }
        drawPath(path, color = color)
    }
}

/** Crisp vector checkmark for selected dropdown menu items. */
@Composable
fun CheckIconGlyph(
    color: Color,
    size: Dp = 12.dp
) {
    Canvas(modifier = Modifier.size(size)) {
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
        drawPath(path, color = color, style = stroke)
    }
}

/** Crisp vector close (X) icon for clearing search inputs. */
@Composable
fun CloseIconGlyph(
    color: Color,
    size: Dp = 12.dp
) {
    Canvas(modifier = Modifier.size(size)) {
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
        drawPath(path, color = color, style = stroke)
    }
}

/** Uniform vector status dot (filled circle when ON, crisp ring when OFF). */
@Composable
fun StatusDotGlyph(
    filled: Boolean,
    color: Color,
    size: Dp = 8.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        if (filled) {
            drawCircle(color = color, radius = this.size.minDimension * 0.46f)
        } else {
            val stroke = 1.4.dp.toPx()
            drawCircle(
                color = color,
                radius = (this.size.minDimension - stroke) * 0.46f,
                style = Stroke(width = stroke)
            )
        }
    }
}

@Composable
fun SumoTopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val navigateHome = LocalNavigateHome.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(listOf(SumoColors.Indigo, SumoColors.IndigoMid))
            )
            .statusBarsPadding()
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onBack != null) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                        .clickable(onClick = onBack)
                        .padding(start = 8.dp, end = 11.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    ChevronGlyph(isLeft = true, color = Color.White, size = 11.dp)
                    Text("戻る", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                if (navigateHome != null) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.14f))
                            .clickable(onClick = navigateHome),
                        contentAlignment = Alignment.Center
                    ) {
                        HomeIconGlyph(color = SumoColors.Gold, modifier = Modifier.size(17.dp))
                    }
                }
                Spacer(Modifier.width(10.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 18.5.sp,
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
            Text(
                text = subtitle,
                color = SumoColors.Gold.copy(alpha = 0.95f),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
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
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(bgColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SectionBanner(title: String, trailing: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Box(
                modifier = Modifier
                    .width(3.5.dp)
                    .height(15.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(SumoColors.Gold)
            )
            Text(title, color = SumoColors.Heading, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        if (!trailing.isNullOrBlank()) {
            Text(trailing, color = SumoColors.MutedText, fontSize = 11.sp)
        }
    }
}

@Composable
fun FilterChipPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bg = if (selected) SumoColors.Indigo else SumoColors.CardBg
    val fg = if (selected) Color.White else SumoColors.Text
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(bg)
            .border(1.dp, if (selected) SumoColors.Indigo else SumoColors.TableBorder, RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 6.dp)
    ) {
        Text(label, color = fg, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
    }
}

/**
 * Uniform full-width segmented tab grid (1 or more rows inside a soft recessed tray).
 * Keeps every button at a crisp 32dp height with zero horizontal scrolling.
 */
@Composable
fun <T> SegmentedTabGrid(
    items: List<Pair<T, String>>,
    selected: T,
    columnsPerRow: Int,
    modifier: Modifier = Modifier,
    useGoldActive: Boolean = false,
    onSelect: (T) -> Unit
) {
    val rows = remember(items, columnsPerRow) { items.chunked(columnsPerRow.coerceAtLeast(1)) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFFE6EBF3))
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        rows.forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(32.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(bg)
                            .border(if (isSel) 1.dp else 0.5.dp, borderCol, RoundedCornerShape(7.dp))
                            .clickable { onSelect(key) }
                            .padding(horizontal = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            fontSize = if (columnsPerRow >= 7) 11.sp else 11.5.sp,
                            fontWeight = if (isSel) FontWeight.ExtraBold else FontWeight.SemiBold,
                            color = fg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun InfoKeyValueRow(key: String, value: String?, onClick: (() -> Unit)? = null) {
    if (value.isNullOrBlank()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(SumoColors.CardBg)
            .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = key,
            color = SumoColors.MutedText,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(96.dp)
        )
        Text(
            text = value,
            color = if (onClick != null) SumoColors.Link else SumoColors.Heading,
            fontSize = 13.sp,
            fontWeight = if (onClick != null) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
fun RankDeltaBadge(movement: String?, delta: Int?) {
    if (movement.isNullOrBlank()) return
    // Crisp proportional vector badge (immune to tiny CJK font arrow rendering).
    when (movement) {
        "up" -> Box(
            modifier = Modifier
                .size(18.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(Color(0xFFE5F6ED)),
            contentAlignment = Alignment.Center
        ) {
            ArrowIconGlyph(up = true, color = SumoColors.RankUp, size = 12.dp)
        }
        "down" -> Box(
            modifier = Modifier
                .size(18.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(SumoColors.CrimsonSoft),
            contentAlignment = Alignment.Center
        ) {
            ArrowIconGlyph(up = false, color = SumoColors.RankDown, size = 12.dp)
        }
        "debut" -> Box(
            modifier = Modifier
                .size(18.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(SumoColors.IndigoSoft),
            contentAlignment = Alignment.Center
        ) {
            Text("新", color = SumoColors.Link, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
        }
    }
}

/** Persistent sleek 5-tab bottom navigation bar for 1-tap switching across the entire app. */
@Composable
fun GrandSumoBottomBar(
    activeTab: Int,
    onSelectTab: (Int) -> Unit
) {
    val tabs = listOf(
        0 to ("ホーム" to "館"),
        1 to ("番付" to "番"),
        2 to ("取組" to "組"),
        3 to ("検索" to "探"),
        4 to ("記録" to "記")
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SumoColors.CardBg)
            .border(0.5.dp, SumoColors.TableBorder)
            .navigationBarsPadding()
            .padding(vertical = 6.dp, horizontal = 6.dp),
        horizontalArrangement = Arrangement.SpaceAround,
        verticalAlignment = Alignment.CenterVertically
    ) {
        tabs.forEach { (idx, pair) ->
            val (label, glyph) = pair
            val selected = activeTab == idx
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) SumoColors.IndigoSoft else Color.Transparent)
                    .clickable { onSelectTab(idx) }
                    .padding(vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (selected) SumoColors.Indigo else Color.Transparent)
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (idx == 0) {
                        HomeIconGlyph(
                            color = if (selected) SumoColors.Gold else SumoColors.MutedText,
                            modifier = Modifier.size(17.dp)
                        )
                    } else {
                        Text(
                            text = glyph,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (selected) SumoColors.Gold else SumoColors.MutedText
                        )
                    }
                }
                Text(
                    text = label,
                    fontSize = 10.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) SumoColors.Indigo else SumoColors.MutedText
                )
            }
        }
    }
}

fun openExternalUrl(context: Context, url: String) {
    try {
        val full = if (url.startsWith("http")) url else "https://www.sumo.or.jp$url"
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(full)))
    } catch (_: Exception) {
    }
}

fun formatBashoIdJp(bashoId: String): String {
    if (bashoId.length != 6) return bashoId
    val y = bashoId.take(4).toIntOrNull() ?: return bashoId
    val m = bashoId.drop(4).toIntOrNull() ?: return bashoId
    return "${y}年${m}月"
}

/** Formats a 6-digit bashoId ("202611") into Japanese era month ("令和8年11月"). */
fun formatBashoIdEraJp(bashoId: String): String {
    if (bashoId.length != 6) return bashoId
    val y = bashoId.take(4).toIntOrNull() ?: return bashoId
    val m = bashoId.drop(4).toIntOrNull() ?: return bashoId
    val eraPrefix = when {
        y > 2019 || (y == 2019 && m >= 5) -> "令和${if (y == 2019) "元" else (y - 2018)}年"
        y > 1989 || (y == 1989 && m >= 1) -> "平成${if (y == 1989) "元" else (y - 1988)}年"
        y > 1926 -> "昭和${y - 1925}年"
        y > 1912 || (y == 1912 && m >= 8) -> "大正${if (y == 1912) "元" else (y - 1911)}年"
        y >= 1868 -> "明治${if (y == 1868) "元" else (y - 1867)}年"
        else -> "${y}年"
    }
    return "${eraPrefix}${m}月"
}

/** Parses record strings like "13勝2敗", "(1勝0敗)", or "8-7" -> 1 (winning), -1 (losing), 0 (even), null. */
fun parseRecordWinTrend(raw: String?): Int? {
    val s = raw?.trim()?.ifBlank { null } ?: return null
    val m = Regex("""(\d+)\s*[勝\-]\s*(\d+)""").find(s) ?: return null
    val w = m.groupValues[1].toIntOrNull() ?: return null
    val l = m.groupValues[2].toIntOrNull() ?: return null
    return when {
        w > l -> 1
        w < l -> -1
        else -> 0
    }
}

/** Strips outer parentheses from bout record strings like "(2勝1敗)" -> "2勝1敗". */
fun cleanRecordRaw(raw: String?): String? {
    val s = raw?.trim()?.removePrefix("(")?.removeSuffix(")")?.removePrefix("（")?.removeSuffix("）")?.trim()
    return s?.ifBlank { null }
}

/**
 * Official JSA Kinboshi (金星) check:
 * Makuuchi regulation bout (not playoff, not fusensho) where a Maegashira defeats a Yokozuna.
 */
fun isKinboshiBout(
    divisionCode: Int,
    isPlayoff: Boolean,
    isFusensho: Boolean,
    winnerRank: String?,
    loserRank: String?
): Boolean {
    if (divisionCode != 1 || isPlayoff || isFusensho) return false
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

/** Converts an ISO date ("2026-11-22") to unified Japanese era format ("令和8年11月22日"). */
fun formatIsoDateJp(iso: String?): String? {
    val s = iso?.trim()?.ifBlank { null } ?: return null
    val d = runCatching { LocalDate.parse(s) }.getOrNull() ?: return s
    val y = d.year
    val m = d.monthValue
    val day = d.dayOfMonth
    val eraPrefix = when {
        !d.isBefore(LocalDate.of(2019, 5, 1)) -> "令和${if (y == 2019) "元" else (y - 2018)}年"
        !d.isBefore(LocalDate.of(1989, 1, 8)) -> "平成${if (y == 1989) "元" else (y - 1988)}年"
        !d.isBefore(LocalDate.of(1926, 12, 25)) -> "昭和${if (y == 1926) "元" else (y - 1925)}年"
        !d.isBefore(LocalDate.of(1912, 7, 30)) -> "大正${if (y == 1912) "元" else (y - 1911)}年"
        !d.isBefore(LocalDate.of(1868, 1, 25)) -> "明治${if (y == 1868) "元" else (y - 1867)}年"
        else -> "${y}年"
    }
    return "${eraPrefix}${m}月${day}日"
}

/** Formats an ISO date ("2026-11-22") into compact month/day ("11/22"). */
fun formatIsoDateShortMd(iso: String?): String? {
    val s = iso?.trim()?.ifBlank { null } ?: return null
    val d = runCatching { LocalDate.parse(s) }.getOrNull() ?: return null
    return "${d.monthValue}/${d.dayOfMonth}"
}

/**
 * Formats wrestler birth date uniformly in Japanese era style, ignoring malformed historical
 * raw strings (e.g. rank tokens like "下37" or broken age strings without a year).
 */
fun formatBirthDateJp(raw: String?, iso: String?): String? {
    val cleanRaw = raw?.trim()?.ifBlank { null }
    if (cleanRaw != null && cleanRaw.contains('年')) return cleanRaw
    return formatIsoDateJp(iso)
}

/** Returns the full official birthplace string (municipality-level from sumo.or.jp when available). */
fun formatBirthplace(raw: String?): String? = raw?.trim()?.ifBlank { null }

/**
 * Extracts Prefecture / Country prefix from a detailed birthplace string for Search filtering
 * (e.g. "石川県河北郡津幡町" -> "石川県", "モンゴル・ウランバートル" -> "モンゴル", "米国ハワイ・オアフ島" -> "米国").
 */
fun extractBirthplaceFilterKey(raw: String?): String? {
    val s = raw?.trim()?.ifBlank { null } ?: return null
    if (s == "-" || s[0].isDigit()) return null
    val key = when {
        s.startsWith("北海道") -> "北海道"
        s.startsWith("東京都") -> "東京都"
        s.startsWith("京都府") -> "京都府"
        s.startsWith("大阪府") -> "大阪府"
        s.indexOf('県') in 1..4 -> s.substring(0, s.indexOf('県') + 1)
        s.startsWith("米国") -> "米国"
        else -> s.substringBefore('・').substringBefore('（').substringBefore('(').substringBefore(' ').trim()
    }
    return key.ifBlank { null }
}

private fun parseKanjiOrArabicInt(s: String): Int? {
    s.toIntOrNull()?.let { return it }
    if (s == "元") return 1
    val digitMap = mapOf(
        '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5,
        '六' to 6, '七' to 7, '八' to 8, '九' to 9
    )
    if (s == "十") return 10
    val tenIdx = s.indexOf('十')
    if (tenIdx >= 0) {
        val tens = if (tenIdx == 0) 1 else (digitMap[s[0]] ?: return null)
        val ones = if (tenIdx == s.lastIndex) 0 else (digitMap[s[tenIdx + 1]] ?: return null)
        return tens * 10 + ones
    }
    return if (s.length == 1) digitMap[s[0]] else null
}

/**
 * Parses Japanese era or numeric basho text (e.g. "令和七年三月場所", "昭和六十三年三月場所",
 * "平成25年一月", "2023.05", "2023年5月", "202305") into a 6-digit bashoId ("202305").
 */
fun parseJapaneseBashoId(raw: String?): String? {
    val s = raw?.trim()?.ifBlank { null } ?: return null
    Regex("""\b((?:17|18|19|20)\d{2})(0[1-9]|1[0-2])\b""").find(s)?.let { m ->
        return m.groupValues[1] + m.groupValues[2]
    }
    Regex("""((?:17|18|19|20)\d{2})[./年\-](\d{1,2})""").find(s)?.let { m ->
        val y = m.groupValues[1].toIntOrNull() ?: return null
        val mo = m.groupValues[2].toIntOrNull() ?: return null
        if (y in 1757..2035 && mo in 1..12) return "%04d%02d".format(y, mo)
    }
    val eraMatch = Regex("""(令和|平成|昭和|大正|明治)(元|[一二三四五六七八九十]+|\d{1,2})年\s*([一二三四五六七八九十]+|\d{1,2})月""").find(s)
    if (eraMatch != null) {
        val era = eraMatch.groupValues[1]
        val eraYear = parseKanjiOrArabicInt(eraMatch.groupValues[2]) ?: return null
        val baseYear = when (era) {
            "令和" -> 2018
            "平成" -> 1988
            "昭和" -> 1925
            "大正" -> 1911
            "明治" -> 1867
            else -> return null
        }
        val mo = parseKanjiOrArabicInt(eraMatch.groupValues[3]) ?: return null
        val y = baseYear + eraYear
        if (y in 1757..2035 && mo in 1..12) return "%04d%02d".format(y, mo)
    }
    return null
}

fun formatHeyaName(raw: String?, withSuffix: Boolean = true): String? {
    val clean = raw?.trim()?.removeSuffix("部屋")?.ifBlank { null } ?: return null
    return if (withSuffix) "${clean}部屋" else clean
}

/** Auto-appearing scroll-to-top floating button (matching SumoDB UX in GrandSumo's Indigo/Gold palette). */
@Composable
fun BoxScope.ScrollToTopFab(listState: LazyListState) {
    var visible by remember(listState) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(listState) {
        snapshotFlow {
            Triple(
                listState.isScrollInProgress,
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset
            )
        }.collectLatest { (scrolling, firstIdx, firstOffset) ->
            if (scrolling) {
                visible = firstIdx > 1 || firstOffset > 240
            } else if (visible) {
                delay(1800)
                if (!listState.isScrollInProgress) visible = false
            }
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(16.dp)
    ) {
        SmallFloatingActionButton(
            onClick = {
                visible = false
                scope.launch { listState.animateScrollToItem(0) }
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
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .clickable(onClick = onDismiss)
        ) {
            LocalSumoImage(
                db = db,
                localPath = localPath,
                contentDescription = title,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 56.dp),
                contentScale = ContentScale.Fit
            )
            if (!title.isNullOrBlank()) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(16.dp)
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(14.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.18f))
                    .clickable(onClick = onDismiss)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("閉じる", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
