package com.grandsumo.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Modern Japanese Editorial Neo-Sumo Palette ("勝色・白練・金箔"):
 * Crisp gallery off-white canvas, pure white elevated cards, ceremonial deep indigo headers,
 * refined Kinpaku gold & vermilion accents — completely distinct from traditional beige web tables.
 */
object SumoColors {
    val Page = Color(0xFFF3F5F9)
    val CardBg = Color(0xFFFFFFFF)
    val Indigo = Color(0xFF16233E)
    val IndigoMid = Color(0xFF243B6B)
    val IndigoSoft = Color(0xFFEAF0FB)
    val Gold = Color(0xFFC89B3C)
    val GoldSoft = Color(0xFFFDF6E4)
    val TableHeader = Color(0xFFECEFF6)
    val TableBorder = Color(0xFFE2E7F0)
    val Section = Color(0xFF16233E)
    val Crimson = Color(0xFFC93838)
    val CrimsonDark = Color(0xFF9E2525)
    val CrimsonSoft = Color(0xFFFCECEC)
    val Link = Color(0xFF1E3A8A)
    val Text = Color(0xFF1E293B)
    val Heading = Color(0xFF0F172A)
    val MutedText = Color(0xFF64748B)
    val Button = Color(0xFF243B6B)
    val RefreshGreen = Color(0xFF1E7E57)
    val StarStrip = Color(0xFFC89B3C)
    val Debut = Color(0xFFEEF4FF)
    val Retired = Color(0xFFF1F3F6)
    val NewHighBorder = Color(0xFFC93838)
    val RankUp = Color(0xFF1E7E57)
    val RankDown = Color(0xFFC93838)
    val AwardGold = Color(0xFFB7791F)
}

private val LightColors = lightColorScheme(
    primary = SumoColors.Indigo,
    secondary = SumoColors.Gold,
    tertiary = SumoColors.Crimson,
    background = SumoColors.Page,
    surface = SumoColors.CardBg,
    onPrimary = Color.White,
    onSecondary = SumoColors.Heading,
    onTertiary = Color.White,
    onBackground = SumoColors.Text,
    onSurface = SumoColors.Text
)

private val SumoTypography = Typography(
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 20.sp, color = SumoColors.Heading, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 16.sp, color = SumoColors.Heading),
    bodyMedium = TextStyle(fontSize = 14.sp, color = SumoColors.Text),
    bodySmall = TextStyle(fontSize = 12.sp, color = SumoColors.MutedText)
)

@Composable
fun GrandSumoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColors,
        typography = SumoTypography,
        content = content
    )
}
