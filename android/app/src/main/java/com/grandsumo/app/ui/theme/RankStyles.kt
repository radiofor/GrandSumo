package com.grandsumo.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.denseFontDamp

enum class SumoRankTier {
    YOKOZUNA,
    OZEKI,
    SEKIWAKE,
    KOMUSUBI,
    MAEGASHIRA,
    JURYO,
    MAKUSHITA,
    SANDANME,
    JONIDAN,
    JONOKUCHI,
    MAEZUMO,
    BANZUKEGAI
}

@Immutable
data class RankTierStyle(
    val tier: SumoRankTier,
    val cardBgTop: Color,
    val cardBgBottom: Color,
    val cardBorderColor: Color,
    val cardBorderWidth: Dp,
    val spineBgTop: Color,
    val spineBgBottom: Color,
    val spineBorderColor: Color,
    val spineTextColor: Color,
    val spineAccentColor: Color,
    val portraitBorderColor: Color,
    val portraitBorderWidth: Dp,
    val ornamentColor: Color,
    val ornamentSecondaryColor: Color,
    val rankLabelColor: Color
) {
    val cardBgBrush: Brush = Brush.verticalGradient(listOf(cardBgTop, cardBgBottom))
    val spineBgBrush: Brush = Brush.verticalGradient(listOf(spineBgTop, spineBgBottom))
}

fun resolveSumoRankTier(divisionCode: Int?, rankLabel: String): SumoRankTier {
    val raw = rankLabel.trim()
    val s = raw
        .removePrefix("張出")
        .removePrefix("東")
        .removePrefix("西")
        .removePrefix("張出")
        .trim()
    return when {
        s.contains("番付外") -> SumoRankTier.BANZUKEGAI
        s.contains("横") -> SumoRankTier.YOKOZUNA
        s.contains("大関") || (divisionCode == 1 && s.startsWith("大")) -> SumoRankTier.OZEKI
        s.contains("関脇") || s.startsWith("関") -> SumoRankTier.SEKIWAKE
        s.contains("小結") || s.startsWith("小") -> SumoRankTier.KOMUSUBI
        divisionCode == 7 || s.contains("相撲") -> SumoRankTier.MAEZUMO
        divisionCode == 1 || s.startsWith("前頭") || s.startsWith("前") -> SumoRankTier.MAEGASHIRA
        divisionCode == 2 || s.startsWith("十") -> SumoRankTier.JURYO
        divisionCode == 3 || s.startsWith("幕下") || s.startsWith("下") -> SumoRankTier.MAKUSHITA
        divisionCode == 4 || s.startsWith("三") -> SumoRankTier.SANDANME
        divisionCode == 5 || s.startsWith("序二") || s.startsWith("二") -> SumoRankTier.JONIDAN
        divisionCode == 6 || s.startsWith("序ノ") || s.startsWith("序の") || s.startsWith("序口") || s.startsWith("口") -> SumoRankTier.JONOKUCHI
        else -> SumoRankTier.BANZUKEGAI
    }
}

private val RANK_TIER_STYLE_CACHE: Map<SumoRankTier, RankTierStyle> by lazy {
    SumoRankTier.entries.associateWith { buildStyleForRankTier(it) }
}

fun styleForRankTier(tier: SumoRankTier): RankTierStyle =
    RANK_TIER_STYLE_CACHE[tier] ?: buildStyleForRankTier(tier)

private fun buildStyleForRankTier(tier: SumoRankTier): RankTierStyle = when (tier) {
    // 横綱: Imperial Kinpaku Gold & Deep Lacquer Ebony (most prestigious)
    SumoRankTier.YOKOZUNA -> RankTierStyle(
        tier = tier,
        cardBgTop = Color(0xFFFFFDF5),
        cardBgBottom = Color(0xFFFFF5D8),
        cardBorderColor = Color(0xFFC5962E),
        cardBorderWidth = 1.8.dp,
        spineBgTop = Color(0xFF1F170D),
        spineBgBottom = Color(0xFF3E2C12),
        spineBorderColor = Color(0xFFE0B857),
        spineTextColor = Color(0xFFFFE18A),
        spineAccentColor = Color(0xFFE0B857),
        portraitBorderColor = Color(0xFFC89B3C),
        portraitBorderWidth = 1.8.dp,
        ornamentColor = Color(0xFFC89B3C),
        ornamentSecondaryColor = Color(0xFFE6C675),
        rankLabelColor = Color(0xFF9C7214)
    )
    // 大関: Imperial Edo Purple & Antique Gold
    SumoRankTier.OZEKI -> RankTierStyle(
        tier = tier,
        cardBgTop = Color(0xFFFCFAFF),
        cardBgBottom = Color(0xFFF4ECFC),
        cardBorderColor = Color(0xFF6B3F91),
        cardBorderWidth = 1.4.dp,
        spineBgTop = Color(0xFF3A1D56),
        spineBgBottom = Color(0xFF5A3180),
        spineBorderColor = Color(0xFFD5B263),
        spineTextColor = Color(0xFFF6DC96),
        spineAccentColor = Color(0xFFD5B263),
        portraitBorderColor = Color(0xFF6B3F91),
        portraitBorderWidth = 1.4.dp,
        ornamentColor = Color(0xFF7B4DA3),
        ornamentSecondaryColor = Color(0xFFD4AF5A),
        rankLabelColor = Color(0xFF5D2F86)
    )
    // 関脇: Deep Vermilion / Akane Crimson
    SumoRankTier.SEKIWAKE -> RankTierStyle(
        tier = tier,
        cardBgTop = Color(0xFFFFFAFA),
        cardBgBottom = Color(0xFFFDF0F1),
        cardBorderColor = Color(0xFFA8323B),
        cardBorderWidth = 1.25.dp,
        spineBgTop = Color(0xFF7C1D26),
        spineBgBottom = Color(0xFFA62C37),
        spineBorderColor = Color(0xFFE2B47C),
        spineTextColor = Color(0xFFFFEBD2),
        spineAccentColor = Color(0xFFE2B47C),
        portraitBorderColor = Color(0xFFA8323B),
        portraitBorderWidth = 1.2.dp,
        ornamentColor = Color(0xFFB53B45),
        ornamentSecondaryColor = Color(0xFFDCA66B),
        rankLabelColor = Color(0xFF9E2530)
    )
    // 小結: Deep Kachi-iro / Gunjo Ultramarine
    SumoRankTier.KOMUSUBI -> RankTierStyle(
        tier = tier,
        cardBgTop = Color(0xFFF8FBFF),
        cardBgBottom = Color(0xFFEDF4FD),
        cardBorderColor = Color(0xFF285091),
        cardBorderWidth = 1.2.dp,
        spineBgTop = Color(0xFF173361),
        spineBgBottom = Color(0xFF275091),
        spineBorderColor = Color(0xFF8BB2E8),
        spineTextColor = Color(0xFFEBF3FF),
        spineAccentColor = Color(0xFF93B8EA),
        portraitBorderColor = Color(0xFF285091),
        portraitBorderWidth = 1.1.dp,
        ornamentColor = Color(0xFF2F5CA3),
        ornamentSecondaryColor = Color(0xFF8CB0E3),
        rankLabelColor = Color(0xFF1F4788)
    )
    // 前頭: Crisp Makuuchi Slate-Indigo on pure white
    SumoRankTier.MAEGASHIRA -> RankTierStyle(
        tier = tier,
        cardBgTop = Color(0xFFFFFFFF),
        cardBgBottom = Color(0xFFFAFBFD),
        cardBorderColor = Color(0xFFBCC9DF),
        cardBorderWidth = 0.95.dp,
        spineBgTop = Color(0xFF334B72),
        spineBgBottom = Color(0xFF476391),
        spineBorderColor = Color(0xFF6B85B0),
        spineTextColor = Color(0xFFFFFFFF),
        spineAccentColor = Color(0xFFA6BCE0),
        portraitBorderColor = Color(0xFFB5C4DC),
        portraitBorderWidth = 0.8.dp,
        ornamentColor = Color(0xFF7D95BA),
        ornamentSecondaryColor = Color(0xFFB8C8E0),
        rankLabelColor = Color(0xFF35507A)
    )
    // 十両: Tokiwa Evergreen (Sekitori prestige distinct from Makuuchi)
    SumoRankTier.JURYO -> RankTierStyle(
        tier = tier,
        cardBgTop = Color(0xFFFAFDFA),
        cardBgBottom = Color(0xFFF1F8F3),
        cardBorderColor = Color(0xFF4B846B),
        cardBorderWidth = 1.05.dp,
        spineBgTop = Color(0xFF235A43),
        spineBgBottom = Color(0xFF34765A),
        spineBorderColor = Color(0xFF7CB69B),
        spineTextColor = Color(0xFFECF9F2),
        spineAccentColor = Color(0xFFB8DEC9),
        portraitBorderColor = Color(0xFF538E73),
        portraitBorderWidth = 0.95.dp,
        ornamentColor = Color(0xFF4C876D),
        ornamentSecondaryColor = Color(0xFF9AC5B0),
        rankLabelColor = Color(0xFF256147)
    )
    // 幕下: Warm Kohaku Amber / Ochre
    SumoRankTier.MAKUSHITA -> RankTierStyle(
        tier = tier,
        cardBgTop = Color(0xFFFFFEFB),
        cardBgBottom = Color(0xFFFBF6EC),
        cardBorderColor = Color(0xFFC6995C),
        cardBorderWidth = 0.9.dp,
        spineBgTop = Color(0xFFF7EAD4),
        spineBgBottom = Color(0xFFEFDAB8),
        spineBorderColor = Color(0xFFC89B5E),
        spineTextColor = Color(0xFF6A4415),
        spineAccentColor = Color(0xFFC89B5E),
        portraitBorderColor = Color(0xFFD0A971),
        portraitBorderWidth = 0.8.dp,
        ornamentColor = Color(0xFFC49454),
        ornamentSecondaryColor = Color(0xFFE3C493),
        rankLabelColor = Color(0xFF7C511B)
    )
    // 三段目: Asagi Cool Teal
    SumoRankTier.SANDANME -> RankTierStyle(
        tier = tier,
        cardBgTop = Color(0xFFFAFDFF),
        cardBgBottom = Color(0xFFF1F8FA),
        cardBorderColor = Color(0xFF6BA0B3),
        cardBorderWidth = 0.85.dp,
        spineBgTop = Color(0xFFE5F2F6),
        spineBgBottom = Color(0xFFD4E9F0),
        spineBorderColor = Color(0xFF7BB0C3),
        spineTextColor = Color(0xFF1E5366),
        spineAccentColor = Color(0xFF7BB0C3),
        portraitBorderColor = Color(0xFF83B4C5),
        portraitBorderWidth = 0.75.dp,
        ornamentColor = Color(0xFF689FB2),
        ornamentSecondaryColor = Color(0xFFA7CDD9),
        rankLabelColor = Color(0xFF225C70)
    )
    // 序二段: Soft Fuji-nezu Wisteria
    SumoRankTier.JONIDAN -> RankTierStyle(
        tier = tier,
        cardBgTop = Color(0xFFFCFBFD),
        cardBgBottom = Color(0xFFF5F3FA),
        cardBorderColor = Color(0xFF978BB5),
        cardBorderWidth = 0.85.dp,
        spineBgTop = Color(0xFFF0EDF7),
        spineBgBottom = Color(0xFFE4DEF0),
        spineBorderColor = Color(0xFFA498C2),
        spineTextColor = Color(0xFF493D6B),
        spineAccentColor = Color(0xFFA498C2),
        portraitBorderColor = Color(0xFFA99EC5),
        portraitBorderWidth = 0.7.dp,
        ornamentColor = Color(0xFF9488B2),
        ornamentSecondaryColor = Color(0xFFC4BBD9),
        rankLabelColor = Color(0xFF534578)
    )
    // 序ノ口: Fresh Wakakusa Young Leaf Green
    SumoRankTier.JONOKUCHI -> RankTierStyle(
        tier = tier,
        cardBgTop = Color(0xFFFCFDF9),
        cardBgBottom = Color(0xFFF3F8EC),
        cardBorderColor = Color(0xFF87AC66),
        cardBorderWidth = 0.85.dp,
        spineBgTop = Color(0xFFECF4E2),
        spineBgBottom = Color(0xFFDFECCF),
        spineBorderColor = Color(0xFF93B872),
        spineTextColor = Color(0xFF395820),
        spineAccentColor = Color(0xFF93B872),
        portraitBorderColor = Color(0xFF99BC7A),
        portraitBorderWidth = 0.7.dp,
        ornamentColor = Color(0xFF81A85F),
        ornamentSecondaryColor = Color(0xFFB5CFA0),
        rankLabelColor = Color(0xFF406324)
    )
    // 前相撲: Serene Shiracha Warm Linen
    SumoRankTier.MAEZUMO -> RankTierStyle(
        tier = tier,
        cardBgTop = Color(0xFFFDFCFB),
        cardBgBottom = Color(0xFFF7F4EF),
        cardBorderColor = Color(0xFFBDB09F),
        cardBorderWidth = 0.8.dp,
        spineBgTop = Color(0xFFF3EFE8),
        spineBgBottom = Color(0xFFE9E2D7),
        spineBorderColor = Color(0xFFC5B8A7),
        spineTextColor = Color(0xFF5D5040),
        spineAccentColor = Color(0xFFC5B8A7),
        portraitBorderColor = Color(0xFFC8BCAE),
        portraitBorderWidth = 0.65.dp,
        ornamentColor = Color(0xFFB5A796),
        ornamentSecondaryColor = Color(0xFFD7CEC2),
        rankLabelColor = Color(0xFF635646)
    )
    // 番付外: Calm Gin-nezu Silver Slate
    SumoRankTier.BANZUKEGAI -> RankTierStyle(
        tier = tier,
        cardBgTop = Color(0xFFFBFCFD),
        cardBgBottom = Color(0xFFF3F5F8),
        cardBorderColor = Color(0xFFB8C1CE),
        cardBorderWidth = 0.8.dp,
        spineBgTop = Color(0xFFEDF0F5),
        spineBgBottom = Color(0xFFE1E6EE),
        spineBorderColor = Color(0xFFBDC6D4),
        spineTextColor = Color(0xFF475365),
        spineAccentColor = Color(0xFFBDC6D4),
        portraitBorderColor = Color(0xFFC1C9D6),
        portraitBorderWidth = 0.65.dp,
        ornamentColor = Color(0xFFAAB4C4),
        ornamentSecondaryColor = Color(0xFFD0D7E2),
        rankLabelColor = Color(0xFF525F73)
    )
}

/**
 * Draws progressive traditional Japanese filigree (和柄花辺) inside the card bounds:
 *  - 横綱: Double-layered gold filigree corner brackets + inner gold hairline frame + centered gold diamond crests
 *  - 大関: Single-layered royal-purple & gold corner brackets + corner diamonds + top/bottom gold rules
 *  - 関脇: Crimson beveled corner brackets + crimson-gold center diamond dots
 *  - 小結: Indigo crisp corner L-brackets + silver-blue corner dots
 *  - 前頭: Minimal slate-blue corner ticks
 *  - 十両: Subtle Tokiwa evergreen vertical side sash bars + center micro-rules
 *  - 幕下〜序ノ口: Light progressive geometric accents
 */
@Composable
fun RankOrnamentOverlay(
    style: RankTierStyle,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    if (style.tier == SumoRankTier.MAEZUMO || style.tier == SumoRankTier.BANZUKEGAI) return
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val col = style.ornamentColor
            val col2 = style.ornamentSecondaryColor

            when (style.tier) {
                SumoRankTier.YOKOZUNA -> {
                    val inset = if (compact) 3.dp.toPx() else 4.dp.toPx()
                    val cr = if (compact) 8.dp.toPx() else 9.dp.toPx()
                    val innerCol = col2.copy(alpha = 0.70f)
                    val innerStroke = Stroke(width = 0.9.dp.toPx())
                    val arm = if (compact) 11.dp.toPx() else 14.dp.toPx()
                    val step = if (compact) 3.dp.toPx() else 3.2.dp.toPx()
                    val cInset = inset + 1.dp.toPx()
                    val mainW = 1.5.dp.toPx()
                    val dR = if (compact) 2.2.dp.toPx() else 2.8.dp.toPx()
                    val wing = if (compact) 10.dp.toPx() else 22.dp.toPx()
                    val wingStroke = 1.dp.toPx()
                    val wingCol = col2.copy(alpha = 0.85f)
                    val topDiamond = buildDiamondPath(w / 2f, inset, dR)
                    val botDiamond = buildDiamondPath(w / 2f, h - inset, dR)
                    val frameTopLeft = Offset(inset, inset)
                    val frameSize = Size((w - inset * 2f).coerceAtLeast(0f), (h - inset * 2f).coerceAtLeast(0f))
                    val frameCorner = CornerRadius(cr, cr)
                    onDrawBehind {
                        drawRoundRect(innerCol, frameTopLeft, frameSize, frameCorner, style = innerStroke)
                        drawSteppedCorner(cInset, cInset, 1f, 1f, arm, step, col, mainW)
                        drawSteppedCorner(w - cInset, cInset, -1f, 1f, arm, step, col, mainW)
                        drawSteppedCorner(cInset, h - cInset, 1f, -1f, arm, step, col, mainW)
                        drawSteppedCorner(w - cInset, h - cInset, -1f, -1f, arm, step, col, mainW)
                        drawDiamondCrestCached(w / 2f, inset, dR, wing, wingStroke, col, wingCol, topDiamond)
                        drawDiamondCrestCached(w / 2f, h - inset, dR, wing, wingStroke, col, wingCol, botDiamond)
                    }
                }

                SumoRankTier.OZEKI -> {
                    val inset = if (compact) 3.5.dp.toPx() else 4.dp.toPx()
                    val arm = if (compact) 9.dp.toPx() else 11.5.dp.toPx()
                    val mainW = 1.35.dp.toPx()
                    val dotOff = inset + 2.5.dp.toPx()
                    val r = 1.5.dp.toPx()
                    val dTL = buildDiamondPath(dotOff, dotOff, r)
                    val dTR = buildDiamondPath(w - dotOff, dotOff, r)
                    val dBL = buildDiamondPath(dotOff, h - dotOff, r)
                    val dBR = buildDiamondPath(w - dotOff, h - dotOff, r)
                    val bar = if (compact) 12.dp.toPx() else 24.dp.toPx()
                    val barCol = col2.copy(alpha = 0.85f)
                    val barW = 1.2.dp.toPx()
                    onDrawBehind {
                        drawLCorner(inset, inset, 1f, 1f, arm, col, mainW)
                        drawLCorner(w - inset, inset, -1f, 1f, arm, col, mainW)
                        drawLCorner(inset, h - inset, 1f, -1f, arm, col, mainW)
                        drawLCorner(w - inset, h - inset, -1f, -1f, arm, col, mainW)
                        drawPath(dTL, color = col2)
                        drawPath(dTR, color = col2)
                        drawPath(dBL, color = col2)
                        drawPath(dBR, color = col2)
                        drawLine(barCol, Offset(w / 2f - bar, inset), Offset(w / 2f + bar, inset), strokeWidth = barW, cap = StrokeCap.Round)
                        drawLine(barCol, Offset(w / 2f - bar, h - inset), Offset(w / 2f + bar, h - inset), strokeWidth = barW, cap = StrokeCap.Round)
                    }
                }

                SumoRankTier.SEKIWAKE -> {
                    val inset = if (compact) 3.5.dp.toPx() else 4.5.dp.toPx()
                    val arm = if (compact) 8.dp.toPx() else 11.dp.toPx()
                    val mainW = 1.25.dp.toPx()
                    val r = 2.dp.toPx()
                    val topD = buildDiamondPath(w / 2f, inset, r)
                    val botD = buildDiamondPath(w / 2f, h - inset, r)
                    onDrawBehind {
                        drawLCorner(inset, inset, 1f, 1f, arm, col, mainW)
                        drawLCorner(w - inset, inset, -1f, 1f, arm, col, mainW)
                        drawLCorner(inset, h - inset, 1f, -1f, arm, col, mainW)
                        drawLCorner(w - inset, h - inset, -1f, -1f, arm, col, mainW)
                        drawPath(topD, color = col2)
                        drawPath(botD, color = col2)
                    }
                }

                SumoRankTier.KOMUSUBI -> {
                    val inset = if (compact) 3.5.dp.toPx() else 4.5.dp.toPx()
                    val arm = if (compact) 7.dp.toPx() else 9.5.dp.toPx()
                    val mainW = 1.15.dp.toPx()
                    val cCol = col.copy(alpha = 0.78f)
                    val r = 1.4.dp.toPx()
                    onDrawBehind {
                        drawLCorner(inset, inset, 1f, 1f, arm, cCol, mainW)
                        drawLCorner(w - inset, inset, -1f, 1f, arm, cCol, mainW)
                        drawLCorner(inset, h - inset, 1f, -1f, arm, cCol, mainW)
                        drawLCorner(w - inset, h - inset, -1f, -1f, arm, cCol, mainW)
                        drawCircle(col2, radius = r, center = Offset(w / 2f, inset))
                        drawCircle(col2, radius = r, center = Offset(w / 2f, h - inset))
                    }
                }

                SumoRankTier.MAEGASHIRA -> {
                    val inset = 4.5.dp.toPx()
                    val arm = 6.dp.toPx()
                    val mainW = 0.9.dp.toPx()
                    val cCol = col.copy(alpha = 0.45f)
                    onDrawBehind {
                        drawLCorner(inset, inset, 1f, 1f, arm, cCol, mainW)
                        drawLCorner(w - inset, inset, -1f, 1f, arm, cCol, mainW)
                        drawLCorner(inset, h - inset, 1f, -1f, arm, cCol, mainW)
                        drawLCorner(w - inset, h - inset, -1f, -1f, arm, cCol, mainW)
                    }
                }

                SumoRankTier.JURYO -> {
                    val xOff = 3.dp.toPx()
                    val yPad = 14.dp.toPx()
                    val sideCol = col.copy(alpha = 0.55f)
                    val sideW = 1.6.dp.toPx()
                    val bar = 16.dp.toPx()
                    val barCol = col2.copy(alpha = 0.7f)
                    val barY = 3.dp.toPx()
                    val barW = 1.dp.toPx()
                    onDrawBehind {
                        if (h > yPad * 2f) {
                            drawLine(sideCol, Offset(xOff, yPad), Offset(xOff, h - yPad), strokeWidth = sideW, cap = StrokeCap.Round)
                            drawLine(sideCol, Offset(w - xOff, yPad), Offset(w - xOff, h - yPad), strokeWidth = sideW, cap = StrokeCap.Round)
                        }
                        drawLine(barCol, Offset(w / 2f - bar, barY), Offset(w / 2f + bar, barY), strokeWidth = barW, cap = StrokeCap.Round)
                    }
                }

                SumoRankTier.MAKUSHITA -> {
                    val y = 3.2.dp.toPx()
                    val r = 1.3.dp.toPx()
                    val off = 10.dp.toPx()
                    val cCol = col.copy(alpha = 0.65f)
                    onDrawBehind {
                        drawCircle(cCol, radius = r, center = Offset(w / 2f - off, y))
                        drawCircle(cCol, radius = r, center = Offset(w / 2f + off, y))
                    }
                }

                SumoRankTier.SANDANME -> {
                    val bar = 14.dp.toPx()
                    val yOff = 3.dp.toPx()
                    val cCol = col.copy(alpha = 0.45f)
                    val barW = 1.dp.toPx()
                    onDrawBehind {
                        drawLine(cCol, Offset(w / 2f - bar, yOff), Offset(w / 2f + bar, yOff), strokeWidth = barW, cap = StrokeCap.Round)
                        drawLine(cCol, Offset(w / 2f - bar, h - yOff), Offset(w / 2f + bar, h - yOff), strokeWidth = barW, cap = StrokeCap.Round)
                    }
                }

                SumoRankTier.JONIDAN -> {
                    val xOff = 3.5.dp.toPx()
                    val r = 1.4.dp.toPx()
                    val cCol = col.copy(alpha = 0.5f)
                    onDrawBehind {
                        drawCircle(cCol, radius = r, center = Offset(xOff, h / 2f))
                        drawCircle(cCol, radius = r, center = Offset(w - xOff, h / 2f))
                    }
                }

                SumoRankTier.JONOKUCHI -> {
                    val inset = 5.dp.toPx()
                    val r = 1.2.dp.toPx()
                    val cCol = col.copy(alpha = 0.55f)
                    onDrawBehind {
                        drawCircle(cCol, radius = r, center = Offset(inset, inset))
                        drawCircle(cCol, radius = r, center = Offset(w - inset, inset))
                        drawCircle(cCol, radius = r, center = Offset(inset, h - inset))
                        drawCircle(cCol, radius = r, center = Offset(w - inset, h - inset))
                    }
                }

                SumoRankTier.MAEZUMO, SumoRankTier.BANZUKEGAI -> onDrawBehind {}
            }
        }
    )
}

private fun DrawScope.drawLCorner(
    x: Float,
    y: Float,
    dx: Float,
    dy: Float,
    arm: Float,
    color: Color,
    strokeWidth: Float
) {
    drawLine(color, Offset(x + dx * arm, y), Offset(x, y), strokeWidth = strokeWidth, cap = StrokeCap.Round)
    drawLine(color, Offset(x, y), Offset(x, y + dy * arm), strokeWidth = strokeWidth, cap = StrokeCap.Round)
}

private fun DrawScope.drawSteppedCorner(
    x: Float,
    y: Float,
    dx: Float,
    dy: Float,
    arm: Float,
    step: Float,
    color: Color,
    strokeWidth: Float
) {
    drawLine(color, Offset(x + dx * arm, y), Offset(x, y), strokeWidth = strokeWidth, cap = StrokeCap.Round)
    drawLine(color, Offset(x, y), Offset(x, y + dy * arm), strokeWidth = strokeWidth, cap = StrokeCap.Round)
    val innerColor = color.copy(alpha = 0.72f)
    val innerW = strokeWidth * 0.72f
    val ix = x + dx * step
    val iy = y + dy * step
    drawLine(innerColor, Offset(x + dx * (arm - step), iy), Offset(ix, iy), strokeWidth = innerW, cap = StrokeCap.Round)
    drawLine(innerColor, Offset(ix, iy), Offset(ix, y + dy * (arm - step)), strokeWidth = innerW, cap = StrokeCap.Round)
}

private fun buildDiamondPath(cx: Float, cy: Float, r: Float): Path = Path().apply {
    moveTo(cx, cy - r)
    lineTo(cx + r * 1.15f, cy)
    lineTo(cx, cy + r)
    lineTo(cx - r * 1.15f, cy)
    close()
}

private fun DrawScope.drawDiamondCrestCached(
    cx: Float,
    cy: Float,
    r: Float,
    wing: Float,
    strokeWidth: Float,
    primary: Color,
    secondary: Color,
    diamondPath: Path
) {
    drawLine(secondary, Offset(cx - wing, cy), Offset(cx - r * 2.1f, cy), strokeWidth = strokeWidth, cap = StrokeCap.Round)
    drawLine(secondary, Offset(cx + r * 2.1f, cy), Offset(cx + wing, cy), strokeWidth = strokeWidth, cap = StrokeCap.Round)
    drawPath(diamondPath, color = primary)
}

private val SpineBadgeShape = RoundedCornerShape(8.dp)
private val SpineSubLabelShape = RoundedCornerShape(2.5.dp)
private val VerticalSealShape = RoundedCornerShape(3.dp)
private val SpineSealBgDefault = Color(0xFFA8322B)
private val SpineSealTextDefault = Color(0xFFFCEFD9)
private val SpineSealBorderGold = Color(0xFFE0B857).copy(alpha = 0.55f)
private val SpineSealBgOnRed = Color(0xFFE5C484)
private val SpineSealTextOnRed = Color(0xFF5A1118)

/** Petite vertical vermilion seal ("横綱大関") placed beside the center Yokozuna spine on the holding side. */
@Composable
fun YokozunaOzekiVerticalSeal(
    modifier: Modifier = Modifier
) {
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    val scaleFactor = denseFontDamp(fontScale, targetMaxScale = 1.10f, minFloor = 0.52f)
    Box(
        modifier = modifier
            .clip(VerticalSealShape)
            .background(SpineSealBgDefault)
            .border(width = 0.6.dp, color = SpineSealBorderGold, shape = VerticalSealShape)
            .padding(horizontal = 2.6.dp, vertical = 2.8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "横\n綱\n大\n関",
            style = SumoTightTextStyle,
            fontSize = (6.8f * scaleFactor).sp,
            lineHeight = (7.6f * scaleFactor).sp,
            fontWeight = FontWeight.ExtraBold,
            color = SpineSealTextDefault,
            textAlign = TextAlign.Center,
            maxLines = 4,
            softWrap = false
        )
    }
}

/** Distinct vertical center spine badge in Banzuke cards with tier-specific Japanese ornamental styling. */
@Composable
fun RankSpineBadge(
    style: RankTierStyle,
    verticalRank: String,
    modifier: Modifier = Modifier,
    height: Dp = 76.dp,
    width: Dp = 36.dp,
    subLabel: String? = null
) {
    val shape = SpineBadgeShape
    val maxLineLen = remember(verticalRank) {
        var max = 1
        var cur = 0
        for (ch in verticalRank) {
            if (ch == '\n') {
                if (cur > max) max = cur
                cur = 0
            } else {
                cur++
            }
        }
        if (cur > max) max = cur
        max
    }
    val hasWide3CjkLine = remember(verticalRank) {
        verticalRank.split('\n').any { line -> line.length >= 3 && line.any { ch -> ch >= '\u3000' } }
    }
    val hasWideCjkLine = remember(verticalRank) {
        verticalRank.split('\n').any { line -> line.length >= 2 && line.any { ch -> ch >= '\u3000' } }
    }
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    val scaleFactor = denseFontDamp(fontScale, targetMaxScale = 1.10f, minFloor = 0.52f)
    val isCompactSpine = width < 36.dp
    val baseFontSp = when {
        hasWide3CjkLine -> if (isCompactSpine) 8.4f else 9.2f
        maxLineLen >= 3 -> if (isCompactSpine) 9.0f else 9.5f
        hasWideCjkLine -> if (isCompactSpine) 9.6f else 10.5f
        style.tier == SumoRankTier.YOKOZUNA -> 13f
        style.tier == SumoRankTier.OZEKI -> 12.5f
        else -> 12f
    }
    val badgeFontSize = (baseFontSp * scaleFactor).sp
    val badgeLineHeight = when {
        hasWide3CjkLine || maxLineLen >= 3 -> ((baseFontSp + 2.2f) * scaleFactor).sp
        hasWideCjkLine -> ((baseFontSp + 2.5f) * scaleFactor).sp
        subLabel != null -> ((baseFontSp + 0.5f) * scaleFactor).sp
        else -> (14.5f * scaleFactor).sp
    }
    Box(
        modifier = modifier
            .width(width)
            .height(height)
            .clip(shape)
            .background(style.spineBgBrush)
            .border(
                width = if (style.tier == SumoRankTier.YOKOZUNA) 1.4.dp else 0.9.dp,
                color = style.spineBorderColor,
                shape = shape
            ),
        contentAlignment = Alignment.Center
    ) {
        // Subtle ornamental framing inside Sanyaku & Juryo spines (cached via drawWithCache — zero per-draw allocations!)
        if (style.tier == SumoRankTier.YOKOZUNA || style.tier == SumoRankTier.OZEKI || style.tier == SumoRankTier.SEKIWAKE || style.tier == SumoRankTier.KOMUSUBI || style.tier == SumoRankTier.JURYO) {
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val w = size.width
                        val h = size.height
                        when (style.tier) {
                            SumoRankTier.YOKOZUNA -> {
                                val ins = 2.6.dp.toPx()
                                val frameCol = style.spineAccentColor.copy(alpha = 0.55f)
                                val frameTL = Offset(ins, ins)
                                val frameSz = Size((w - ins * 2f).coerceAtLeast(0f), (h - ins * 2f).coerceAtLeast(0f))
                                val frameCr = CornerRadius(5.dp.toPx(), 5.dp.toPx())
                                val frameStroke = Stroke(width = 0.75.dp.toPx())
                                val dY = 9.dp.toPx()
                                val dR = 2.3.dp.toPx()
                                val topD = buildDiamondPath(w / 2f, dY, dR)
                                val botD = buildDiamondPath(w / 2f, h - dY, dR)
                                onDrawBehind {
                                    drawRoundRect(frameCol, frameTL, frameSz, frameCr, style = frameStroke)
                                    drawPath(topD, color = style.spineAccentColor)
                                    drawPath(botD, color = style.spineAccentColor)
                                }
                            }
                            SumoRankTier.OZEKI -> {
                                val col = style.spineAccentColor.copy(alpha = 0.85f)
                                val yOff = 8.dp.toPx()
                                val sw = 1.2.dp.toPx()
                                onDrawBehind {
                                    drawLine(col, Offset(w * 0.24f, yOff), Offset(w * 0.76f, yOff), strokeWidth = sw, cap = StrokeCap.Round)
                                    drawLine(col, Offset(w * 0.24f, h - yOff), Offset(w * 0.76f, h - yOff), strokeWidth = sw, cap = StrokeCap.Round)
                                }
                            }
                            SumoRankTier.SEKIWAKE -> {
                                val dY = 8.5.dp.toPx()
                                val dR = 1.8.dp.toPx()
                                val topD = buildDiamondPath(w / 2f, dY, dR)
                                val botD = buildDiamondPath(w / 2f, h - dY, dR)
                                onDrawBehind {
                                    drawPath(topD, color = style.spineAccentColor)
                                    drawPath(botD, color = style.spineAccentColor)
                                }
                            }
                            SumoRankTier.KOMUSUBI -> {
                                val col = style.spineAccentColor.copy(alpha = 0.85f)
                                val yOff = 8.5.dp.toPx()
                                val r = 1.6.dp.toPx()
                                onDrawBehind {
                                    drawCircle(col, radius = r, center = Offset(w / 2f, yOff))
                                    drawCircle(col, radius = r, center = Offset(w / 2f, h - yOff))
                                }
                            }
                            SumoRankTier.JURYO -> {
                                val col = style.spineAccentColor.copy(alpha = 0.65f)
                                val yOff = 7.dp.toPx()
                                val sw = 1.dp.toPx()
                                onDrawBehind {
                                    drawLine(col, Offset(w * 0.28f, yOff), Offset(w * 0.72f, yOff), strokeWidth = sw, cap = StrokeCap.Round)
                                    drawLine(col, Offset(w * 0.28f, h - yOff), Offset(w * 0.72f, h - yOff), strokeWidth = sw, cap = StrokeCap.Round)
                                }
                            }
                            else -> onDrawBehind {}
                        }
                    }
            )
        }
        if (subLabel.isNullOrBlank()) {
            Text(
                text = verticalRank,
                style = SumoTightTextStyle,
                fontSize = badgeFontSize,
                lineHeight = badgeLineHeight,
                fontWeight = FontWeight.ExtraBold,
                color = style.spineTextColor,
                textAlign = TextAlign.Center,
                maxLines = 3,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 1.dp)
            )
        } else {
            val sealBg = if (style.tier == SumoRankTier.SEKIWAKE) SpineSealBgOnRed else SpineSealBgDefault
            val sealFg = if (style.tier == SumoRankTier.SEKIWAKE) SpineSealTextOnRed else SpineSealTextDefault
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier.padding(horizontal = 1.dp)
            ) {
                Text(
                    text = verticalRank,
                    style = SumoTightTextStyle,
                    fontSize = badgeFontSize,
                    lineHeight = badgeLineHeight,
                    fontWeight = FontWeight.ExtraBold,
                    color = style.spineTextColor,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    softWrap = false
                )
                Box(
                    modifier = Modifier
                        .clip(SpineSubLabelShape)
                        .background(sealBg)
                        .padding(horizontal = 2.8.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = subLabel,
                        style = SumoTightTextStyle,
                        fontSize = (6.8f * scaleFactor).sp,
                        lineHeight = (7.6f * scaleFactor).sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = sealFg,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
