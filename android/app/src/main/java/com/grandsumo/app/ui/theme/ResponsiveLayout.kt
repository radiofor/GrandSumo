package com.grandsumo.app.ui.theme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class SumoWidthClass {
    /** < 600dp: standard phones (Xiaomi 14 portrait ~392dp), compact 360dp phones, floating mini windows. */
    Compact,
    /** 600..839dp: 8.8" tablets in portrait (Redmi K Pad ~700-752dp), unfolded foldables, tablet 1:1 split. */
    Medium,
    /** >= 840dp: 8.8"-13" tablets in landscape (Redmi K Pad ~1150dp), large tablets, wide landscape phones. */
    Expanded
}

@Immutable
data class SumoWindowLayout(
    val widthDp: Dp = 400.dp,
    val heightDp: Dp = 860.dp,
    /** Set to true when a child pane creates a pane-scoped layout after the outer rail was already subtracted. */
    val railConsumed: Boolean = false
) {
    val widthClass: SumoWidthClass
        get() = when {
            widthDp >= 840.dp -> SumoWidthClass.Expanded
            widthDp >= 600.dp -> SumoWidthClass.Medium
            else -> SumoWidthClass.Compact
        }

    val isTabletOrWide: Boolean get() = widthClass != SumoWidthClass.Compact
    val isShortHeight: Boolean get() = heightDp < 540.dp

    /**
     * Switch from bottom navigation bar to left vertical navigation rail on landscape tablets
     * (Redmi K Pad landscape, 11"-13" tablets) and landscape phones (Xiaomi 14 landscape) to
     * preserve vertical reading space. Keep bottom bar on portrait phones & portrait 8.8" tablets.
     */
    val useNavigationRail: Boolean
        get() = !railConsumed && (widthDp >= 840.dp || (widthDp >= 600.dp && heightDp < 540.dp))

    /** Available width of the main screen area excluding the left navigation rail if active. */
    val contentWidthDp: Dp
        get() = if (useNavigationRail) (widthDp - if (isShortHeight) 68.dp else 76.dp).coerceAtLeast(320.dp) else widthDp

    val horizontalPadding: Dp
        get() = when {
            contentWidthDp >= 960.dp -> 20.dp
            contentWidthDp >= 600.dp -> 16.dp
            else -> 12.dp
        }

    /** Multi-column count for medium-density cards (Rikishi summary, Rekidai, Yusho, Torikumi bouts). */
    val listColumns: Int
        get() = if (contentWidthDp >= 620.dp) 2 else 1

    /** Multi-column count for compact cards (Heya list, Kimarite list, compact tiles). */
    val compactGridColumns: Int
        get() = when {
            contentWidthDp >= 1040.dp -> 3
            contentWidthDp >= 640.dp -> 2
            else -> 1
        }

    /** Multi-column count for wide bout cards (Torikumi / RikishiBasho / H2H bouts). */
    val boutColumns: Int
        get() = if (contentWidthDp >= 780.dp) 2 else 1
}

val LocalSumoWindowLayout = compositionLocalOf { SumoWindowLayout() }

/**
 * Renders a 1..N column equal-height row inside a LazyColumn so lists effortlessly adapt
 * from 1 column on phones to 2 or 3 uniform-height columns on Redmi K Pad and larger tablets.
 */
@Composable
fun <T> AdaptiveGridRow(
    rowItems: List<T>,
    columns: Int,
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    itemContent: @Composable (T, Modifier) -> Unit
) {
    if (columns <= 1 && rowItems.size == 1) {
        Box(modifier = modifier.fillMaxWidth()) {
            itemContent(rowItems[0], Modifier.fillMaxWidth())
        }
        return
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Max),
        horizontalArrangement = Arrangement.spacedBy(horizontalSpacing)
    ) {
        for (i in 0 until columns) {
            if (i < rowItems.size) {
                itemContent(
                    rowItems[i],
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
        }
    }
}
