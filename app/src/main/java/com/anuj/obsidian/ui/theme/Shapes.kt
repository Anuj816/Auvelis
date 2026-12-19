package com.anuj.obsidian.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.anuj.obsidian.ui.components.mornye.MornyeSquircleShape

/**
 * Shared immutable [Shape] singletons for Obsidian UI components.
 *
 * Symmetric corners use Mornye's continuous-corner squircle so every screen,
 * card, control and dialog inherits the Mornye silhouette from one place.
 * Directional sheet corners stay circular arcs; pills stay circles.
 */
object ObsidianShapes {
    val Dp2: Shape = MornyeSquircleShape(2.dp)
    val Dp3: Shape = MornyeSquircleShape(3.dp)
    val Dp4: Shape = MornyeSquircleShape(4.dp)
    val Dp6: Shape = MornyeSquircleShape(6.dp)
    val Dp7: Shape = MornyeSquircleShape(7.dp)
    val Dp8: Shape = MornyeSquircleShape(8.dp)
    val Dp9: Shape = MornyeSquircleShape(9.dp)
    val Dp10: Shape = MornyeSquircleShape(10.dp)
    val Dp11: Shape = MornyeSquircleShape(11.dp)
    val Dp12: Shape = MornyeSquircleShape(12.dp)
    val Dp13: Shape = MornyeSquircleShape(13.dp)
    val Dp14: Shape = MornyeSquircleShape(14.dp)
    val Dp15: Shape = MornyeSquircleShape(15.dp)
    val Dp16: Shape = MornyeSquircleShape(16.dp)
    val Dp18: Shape = MornyeSquircleShape(18.dp)
    val Dp20: Shape = MornyeSquircleShape(20.dp)
    val Dp21: Shape = MornyeSquircleShape(21.dp)
    val Dp22: Shape = MornyeSquircleShape(22.dp)
    val Dp23: Shape = MornyeSquircleShape(23.dp)
    val Dp24: Shape = MornyeSquircleShape(24.dp)
    val Dp26: Shape = MornyeSquircleShape(26.dp)
    val Dp28: Shape = MornyeSquircleShape(28.dp)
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
