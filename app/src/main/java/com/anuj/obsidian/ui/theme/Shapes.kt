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
    // One radius family app-wide: 2-6 fine detail, 10 chip, 14 control, 20 card, 28 sheet.
    // The historical names stay so every call site keeps compiling, but they now resolve
    // to the semantic scale instead of 20+ near-identical values.
    val Dp2 = RoundedCornerShape(2.dp)
    val Dp3 = RoundedCornerShape(3.dp)
    val Dp4 = RoundedCornerShape(4.dp)
    val Dp6 = RoundedCornerShape(6.dp)
    val Dp7 = RoundedCornerShape(6.dp)
    val Dp8 = RoundedCornerShape(10.dp)
    val Dp9 = RoundedCornerShape(10.dp)
    val Dp10 = RoundedCornerShape(10.dp)
    val Dp11 = RoundedCornerShape(10.dp)
    val Dp12 = RoundedCornerShape(10.dp)
    val Dp13 = RoundedCornerShape(14.dp)
    val Dp14 = RoundedCornerShape(14.dp)
    val Dp15 = RoundedCornerShape(14.dp)
    val Dp16 = RoundedCornerShape(14.dp)
    val Dp18 = RoundedCornerShape(20.dp)
    val Dp20 = RoundedCornerShape(20.dp)
    val Dp21 = RoundedCornerShape(20.dp)
    val Dp22 = RoundedCornerShape(20.dp)
    val Dp23 = RoundedCornerShape(20.dp)
    val Dp24 = RoundedCornerShape(20.dp)
    val Dp26 = RoundedCornerShape(28.dp)
    val Dp28 = RoundedCornerShape(28.dp)
    val SheetTop24 = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val SheetTop28 = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val Bottom22 = RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)
    val Bottom24 = RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)

    // Semantic Material 3 surface shape aliases
    val Tile: Shape = Dp14
    val CompactCard: Shape = Dp16
    val Card: Shape = Dp20
    val Container: Shape = Dp24
    val Dialog: Shape = Dp28
    val BottomSheet: Shape = SheetTop28
    val Pill: Shape = CircleShape
}
