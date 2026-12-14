package com.anuj.obsidian.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Mornye (Apple Music-inspired) design tokens, layered over the existing
 * [AppThemePalette] presets. Presets (Studio Velvet, Auvelis Signature,
 * Emerald Studio, Material You) stay untouched; these tokens only describe
 * how surfaces resolve to translucent glass on top of the active palette.
 */
data class MornyeDesignTokens(
    val canvasBase: Color = Color(0xFF000000),
    val glassSurfaceLow: Color = Color.White.copy(alpha = 0.05f),
    val glassSurfaceMedium: Color = Color.White.copy(alpha = 0.09f),
    val glassSurfaceHigh: Color = Color.White.copy(alpha = 0.15f),
    val glassHairlineTop: Color = Color.White.copy(alpha = 0.22f),
    val glassHairlineBottom: Color = Color.White.copy(alpha = 0.06f),
    val textPrimary: Color = Color.White,
    val textSecondary: Color = Color.White.copy(alpha = 0.68f),
    val textTertiary: Color = Color.White.copy(alpha = 0.42f),
    val dividerHairline: Color = Color.White.copy(alpha = 0.08f),
    val accent: Color = Color(0xFF64D2FF)
)

val LocalMornyeTokens = staticCompositionLocalOf { MornyeDesignTokens() }

/** Derives Mornye glass tokens from the active palette (light palettes get black-tinted glass). */
fun mornyeTokensFrom(palette: AppThemePalette): MornyeDesignTokens {
    val isLight = palette.background.luminance() > 0.5f
    val tint = if (isLight) Color.Black else Color.White
    return MornyeDesignTokens(
        canvasBase = palette.background,
        glassSurfaceLow = tint.copy(alpha = 0.05f),
        glassSurfaceMedium = tint.copy(alpha = 0.09f),
        glassSurfaceHigh = tint.copy(alpha = 0.15f),
        glassHairlineTop = tint.copy(alpha = 0.22f),
        glassHairlineBottom = tint.copy(alpha = 0.06f),
        textPrimary = palette.textPrimary,
        textSecondary = palette.textSecondary,
        textTertiary = palette.textMuted,
        dividerHairline = tint.copy(alpha = 0.08f),
        accent = palette.primary
    )
}

/** Apple Music-style typographic hierarchy (tabular numerals for badges/durations). */
object MornyeTypography {
    val largeScreenTitle = TextStyle(
        fontFamily = ObsidianDisplayFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 34.sp,
        lineHeight = 40.sp,
        letterSpacing = (-0.6).sp
    )
    val collapsedBarTitle = TextStyle(
        fontFamily = ObsidianBodyFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        letterSpacing = (-0.2).sp
    )
    val playerTrackTitle = TextStyle(
        fontFamily = ObsidianDisplayFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        letterSpacing = (-0.3).sp
    )
    val playerArtistTitle = TextStyle(
        fontFamily = ObsidianBodyFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 17.sp,
        letterSpacing = (-0.1).sp
    )
    val sectionHeader = TextStyle(
        fontFamily = ObsidianDisplayFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        letterSpacing = (-0.3).sp
    )
    val rowTitle = TextStyle(
        fontFamily = ObsidianBodyFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp
    )
    val rowSubtitle = TextStyle(
        fontFamily = ObsidianBodyFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp
    )
    val tabularBadge = TextStyle(
        fontFamily = ObsidianBodyFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        letterSpacing = 0.6.sp,
        fontFeatureSettings = "tnum"
    )
    val tabularDuration = TextStyle(
        fontFamily = ObsidianBodyFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        fontFeatureSettings = "tnum"
    )
}

/** Tactile spring physics specs replacing tween transitions. */
object MornyeMotion {
    val SheetExpandSpring = spring<Float>(
        dampingRatio = 0.84f,
        stiffness = 360f,
        visibilityThreshold = Spring.DefaultVisibilityThreshold
    )
    val ArtworkPlayScaleSpring = spring<Float>(
        dampingRatio = 0.76f,
        stiffness = 280f,
        visibilityThreshold = Spring.DefaultVisibilityThreshold
    )
    val ButtonTapSpring = spring<Float>(
        dampingRatio = 0.70f,
        stiffness = 500f,
        visibilityThreshold = Spring.DefaultVisibilityThreshold
    )
    val ButtonTapDamping = 0.70f
    val ButtonTapStiffness = 500f
    val pressScale = 0.93f
    val artworkPausedScale = 0.85f
    val artworkPlayingScale = 1.0f
    val miniPlayerHeight = 60.dp
    val bottomNavContentHeight = 56.dp
}
