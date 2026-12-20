package com.anuj.obsidian.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * Shared immutable [RoundedCornerShape] and [Shape] singletons for Obsidian UI components.
 * Eliminates per-recomposition shape and CornerSize object allocations across hot lists,
 * home discovery carousels, sheets, and settings surfaces.
 */
object ObsidianShapes {
    val Dp2 = RoundedCornerShape(2.dp)
    val Dp3 = RoundedCornerShape(3.dp)
    val Dp4 = RoundedCornerShape(4.dp)
    val Dp6 = RoundedCornerShape(6.dp)
    val Dp7 = RoundedCornerShape(7.dp)
    val Dp8 = RoundedCornerShape(8.dp)
    val Dp9 = RoundedCornerShape(9.dp)
    val Dp10 = RoundedCornerShape(10.dp)
    val Dp11 = RoundedCornerShape(11.dp)
    val Dp12 = RoundedCornerShape(12.dp)
    val Dp13 = RoundedCornerShape(13.dp)
    val Dp14 = RoundedCornerShape(14.dp)
    val Dp15 = RoundedCornerShape(15.dp)
    val Dp16 = RoundedCornerShape(16.dp)
    val Dp18 = RoundedCornerShape(18.dp)
    val Dp20 = RoundedCornerShape(20.dp)
    val Dp21 = RoundedCornerShape(21.dp)
    val Dp22 = RoundedCornerShape(22.dp)
    val Dp23 = RoundedCornerShape(23.dp)
    val Dp24 = RoundedCornerShape(24.dp)
    val Dp26 = RoundedCornerShape(26.dp)
    val Dp28 = RoundedCornerShape(28.dp)
    val SheetTop24 = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    val SheetTop28 = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val Bottom22 = RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp)
    val Bottom24 = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)

    // Semantic Material 3 surface shape aliases
    val Tile: Shape = Dp14
    val CompactCard: Shape = Dp16
    val Card: Shape = Dp20
    val Container: Shape = Dp24
    val Dialog: Shape = Dp28
    val BottomSheet: Shape = SheetTop28
    val Pill: Shape = CircleShape
}
