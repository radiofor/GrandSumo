package com.grandsumo.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Modern Japanese Editorial Neo-Sumo Palette ("勝色・白練・金箔"):
 * Crisp gallery off-white canvas, pure white elevated cards, ceremonial deep indigo headers,
 * refined Kinpaku gold & muted slate accents.
 */
object SumoColors {
    // Base surfaces & chrome
    val Page = Color(0xFFF3F5F9)
    val CardBg = Color(0xFFFFFFFF)
    val SurfaceSubtle = Color(0xFFF6F8FC)     // recessed spine / alt row / header strip
    val SurfaceMuted = Color(0xFFF1F5F9)      // neutral stat well / inactive chip
    val TrayBg = Color(0xFFE6EBF3)
    val ChipBg = Color(0xFFEEF2F8)
    val DisabledCellBg = Color(0xFFDFE5EE)
    val TableHeader = Color(0xFFECEFF6)
    val TableBorder = Color(0xFFE2E7F0)
    val DividerSubtle = Color(0xFFEEF2F7)     // inset hairline inside grouped lists
    val BorderStrong = Color(0xFFCBD5E1)      // neutral strong border / inactive control

    // Brand Indigo & Hero dark surfaces
    val Indigo = Color(0xFF16233E)
    val IndigoMid = Color(0xFF243B6B)
    val IndigoSoft = Color(0xFFEAF0FB)
    val HeroGradientEnd = Color(0xFF1F335C)
    val HeroCardBg = Color(0xFF283A61)

    // Kinpaku Gold & Medal accents
    val Gold = Color(0xFFC89B3C)
    val GoldSoft = Color(0xFFFDF6E4)
    val GoldBorder = Color(0xFFDFBA62)
    val GoldSubtleBorder = Color(0xFFECCF8E)
    val GoldSubtleText = Color(0xFFE9C872)    // WCAG AA legible gold subtitle on Indigo
    val AwardGold = Color(0xFF8E5B12)
    val Silver = Color(0xFF52637A)
    val SilverSoft = Color(0xFFEDF1F7)
    val Bronze = Color(0xFF9A5B25)
    val BronzeSoft = Color(0xFFFBF1E6)

    // Semantic Win / Info / Success / Warning / Crimson
    val WinTint = Color(0xFFFFFBF0)           // winner highlight tint (Torikumi / H2H / Playoff)
    val WinTintSoft = Color(0xFFFFFDF8)       // gentle win card background (RikishiBasho)
    val Crimson = Color(0xFFC93838)
    val CrimsonSoft = Color(0xFFFCECEC)
    val CrimsonBorder = Color(0xFFF3C2C2)
    val Info = Color(0xFF1E40AF)
    val InfoSoft = Color(0xFFEBF2FE)
    val InfoBorder = Color(0xFFC9D7F0)
    val Link = Color(0xFF1E3A8A)
    val RefreshGreen = Color(0xFF1E7E57)
    val Success = RefreshGreen
    val SuccessSoft = Color(0xFFE5F6ED)
    val SuccessBorder = Color(0xFFB2DFCF)
    val JadeSoft = Color(0xFFEBF7F2)          // opponent-record accent (RikishiBasho)
    val JadeBorder = Color(0xFFA9D9C6)
    val JadeText = Color(0xFF145C46)
    val Warning = Color(0xFFB7791F)
    val WarningSoft = Color(0xFFFFF4E5)
    val WarningBorder = Color(0xFFE5C158)
    val Purple = Color(0xFF6B46C1)            // kimarite / tokoyama semantic accent
    val PurpleSoft = Color(0xFFEDEAF8)
    val PurpleText = Color(0xFF4A357A)

    // Dark-header & splash feedback tokens
    val DarkSuccessBg = Color(0xFF235C42)
    val DarkErrorText = Color(0xFFFFB4A8)
    val DarkErrorBody = Color(0xFFFFCFC8)
    val DarkWarningText = Color(0xFFFFD68A)
    val SplashBg = Color(0xFF0B1222)
    val SplashSurface = Color(0xFF1A2947)
    val SplashBorder = Color(0xFF2E436E)

    // Text hierarchy
    val Heading = Color(0xFF0F172A)
    val Text = Color(0xFF1E293B)
    val TextSecondary = Color(0xFF475569)
    val MutedText = Color(0xFF64748B)

    // Legacy / domain aliases
    val Debut = Color(0xFFDFF4E7)
    val Retired = Color(0xFFE3E6EC)
    val RankUp = Color(0xFF1E7E57)
    val RankUpSoft = SuccessSoft
    val RankDown = Color(0xFFC93838)
}

object SumoRadii {
    val Xs = 4.dp      // micro award/status badges
    val Sm = 8.dp      // chips, segmented cells, thumbnails, inner wells
    val Md = 12.dp     // standard cards, grouped list containers, search field
    val Lg = 16.dp     // dialogs, hero panels
    val Pill = 999.dp  // capsules
}

object SumoShapes {
    val Xs = RoundedCornerShape(SumoRadii.Xs)
    val Sm = RoundedCornerShape(SumoRadii.Sm)
    val Md = RoundedCornerShape(SumoRadii.Md)
    val Lg = RoundedCornerShape(SumoRadii.Lg)
    val Pill = RoundedCornerShape(SumoRadii.Pill)

    // Pre-allocated grouped list shapes (zero allocation during 120Hz LazyColumn scroll)
    val GroupedSingle = Md
    val GroupedFirst = RoundedCornerShape(topStart = SumoRadii.Md, topEnd = SumoRadii.Md)
    val GroupedMiddle = RectangleShape
    val GroupedLast = RoundedCornerShape(bottomStart = SumoRadii.Md, bottomEnd = SumoRadii.Md)
}

object SumoBorders {
    val Hairline = 0.6.dp
    val Thin = 0.8.dp
    val Standard = 1.dp
    val Emphasis = 1.3.dp
}

private val LightColors = lightColorScheme(
    primary = SumoColors.Indigo,
    onPrimary = Color.White,
    primaryContainer = SumoColors.IndigoSoft,
    onPrimaryContainer = SumoColors.Indigo,
    secondary = SumoColors.Gold,
    onSecondary = SumoColors.Heading,
    secondaryContainer = SumoColors.GoldSoft,
    onSecondaryContainer = SumoColors.AwardGold,
    tertiary = SumoColors.IndigoMid,
    onTertiary = Color.White,
    background = SumoColors.Page,
    onBackground = SumoColors.Text,
    surface = SumoColors.CardBg,
    onSurface = SumoColors.Text,
    surfaceVariant = SumoColors.TrayBg,
    onSurfaceVariant = SumoColors.MutedText,
    outline = SumoColors.TableBorder,
    outlineVariant = SumoColors.TableHeader,
    error = SumoColors.Crimson,
    onError = Color.White
)

private val SumoTypography = Typography(
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 26.sp, color = SumoColors.Heading, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 22.sp, color = SumoColors.Heading, letterSpacing = 0.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = 0.sp, color = SumoColors.Text),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp, color = SumoColors.Text),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp, color = SumoColors.MutedText)
)

@Composable
fun GrandSumoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColors,
        typography = SumoTypography,
        content = content
    )
}
