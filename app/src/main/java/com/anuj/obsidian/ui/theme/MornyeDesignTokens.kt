package com.anuj.obsidian.ui.theme

import androidx.compose.animation.core.spring
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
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
    val accent: Color = Color(0xFF64D2FF),
    val panelTint: Color = Color(0xFF1C1C1E),
    // Glass system, ported from Mornye's theme (clarity 0.75 is its default).
    val glassClarity: Float = 0.75f,
    val glassOutlines: Boolean = true,
    val chromeOpacity: Float = 0.60f,
    val navigationOpacity: Float = 0.36f,
    val controlFill: Color = Color.White.copy(alpha = 0.10f),
    val metadataDivider: Color = Color.White.copy(alpha = 0.14f),
    // Mornye's radius scale (lib/theme/app_tokens.dart AppTokens.standard):
    // badge, thumbnail, cover, control, card, sheet, mini cover.
    val radiusBadge: Dp = 6.dp,
    val radiusThumb: Dp = 8.dp,
    val radiusCover: Dp = 12.dp,
    val radiusControl: Dp = 16.dp,
    val radiusCard: Dp = 20.dp,
    val radiusSheet: Dp = 28.dp,
    val coverMini: Dp = 44.dp,
    // Mornye's spacing scale and the 48dp minimum touch target.
    val gapXs: Dp = 4.dp,
    val gapSm: Dp = 8.dp,
    val gapMd: Dp = 12.dp,
    val gapLg: Dp = 16.dp,
    val gapXl: Dp = 24.dp,
    val minTouchTarget: Dp = 48.dp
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
        accent = palette.primary,
        panelTint = palette.surfaceElevated,
        glassClarity = 0.75f,
        glassOutlines = true,
        chromeOpacity = if (isLight) 0.70f else 0.60f,
        navigationOpacity = if (isLight) 0.49f else 0.36f,
        controlFill = tint.copy(alpha = if (isLight) 0.07f else 0.10f),
        metadataDivider = tint.copy(alpha = if (isLight) 0.17f else 0.14f)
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
        stiffness = 360f
    )
    val ArtworkPlayScaleSpring = spring<Float>(
        dampingRatio = 0.76f,
        stiffness = 280f
    )
    val ButtonTapSpring = spring<Float>(
        dampingRatio = 0.70f,
        stiffness = 500f
    )
    val ButtonTapDamping = 0.70f
    val ButtonTapStiffness = 500f
    val pressScale = 0.93f
    val artworkPausedScale = 0.85f
    val artworkPlayingScale = 1.0f
    val miniPlayerHeight = 60.dp
    val bottomNavContentHeight = 56.dp
    // Mornye's motion ladder: fast 180, medium 220, slow 380.
    const val fastMs = 180
    const val mediumMs = 220
    const val slowMs = 380
}
