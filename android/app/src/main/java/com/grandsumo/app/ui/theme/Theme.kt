package com.grandsumo.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * Modern Japanese Editorial Neo-Sumo Palette ("勝色・白練・金箔"):
 * Crisp gallery off-white canvas, pure white elevated cards, ceremonial deep indigo headers,
 * refined Kinpaku gold & muted slate accents.
 */
object SumoColors {
    val Page = Color(0xFFF3F5F9)
    val CardBg = Color(0xFFFFFFFF)
    val TrayBg = Color(0xFFE6EBF3)
    val ChipBg = Color(0xFFEEF2F8)
    val Indigo = Color(0xFF16233E)
    val IndigoMid = Color(0xFF243B6B)
    val IndigoSoft = Color(0xFFEAF0FB)
    val Gold = Color(0xFFC89B3C)
    val GoldSoft = Color(0xFFFDF6E4)
    val TableHeader = Color(0xFFECEFF6)
    val TableBorder = Color(0xFFE2E7F0)
    val Crimson = Color(0xFFC93838)
    val CrimsonSoft = Color(0xFFFCECEC)
    val Link = Color(0xFF1E3A8A)
    val Text = Color(0xFF1E293B)
    val Heading = Color(0xFF0F172A)
    val MutedText = Color(0xFF64748B)
    val RefreshGreen = Color(0xFF1E7E57)
    val Debut = Color(0xFFDFF4E7)
    val Retired = Color(0xFFE3E6EC)
    val RankUp = Color(0xFF1E7E57)
    val RankUpSoft = Color(0xFFE5F6ED)
    val RankDown = Color(0xFFC93838)
    val AwardGold = Color(0xFF8E5B12)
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
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 20.sp, color = SumoColors.Heading, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 16.sp, color = SumoColors.Heading, letterSpacing = 0.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = TextUnit.Unspecified, letterSpacing = 0.sp, color = SumoColors.Text),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = TextUnit.Unspecified, letterSpacing = 0.sp, color = SumoColors.Text),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = TextUnit.Unspecified, letterSpacing = 0.sp, color = SumoColors.MutedText)
)

@Composable
fun GrandSumoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColors,
        typography = SumoTypography,
        content = content
    )
}
