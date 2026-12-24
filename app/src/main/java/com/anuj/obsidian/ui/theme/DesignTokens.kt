package com.anuj.obsidian.ui.theme

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Semantic design tokens - the single vocabulary screens should use.
 *
 * The app grew a dozen ad-hoc radii, half-step font sizes and many one-off glass
 * alphas. New and migrated code should take values from here instead of literals,
 * so the whole UI shares one scale. Migration happens screen by screen.
 */
internal object DesignTokens {

    /** Corner radii: four steps cover chips, controls, cards and sheets. */
    object Radius {
        val chip = 10.dp
        val control = 14.dp
        val card = 20.dp
        val sheet = 28.dp
    }

    /** Spacing in an 8dp rhythm (with 2/4dp for tight icon gaps). */
    object Spacing {
        val xxs = 2.dp
        val xs = 4.dp
        val sm = 8.dp
        val md = 12.dp
        val lg = 16.dp
        val xl = 20.dp
        val xxl = 24.dp
    }

    /** Type scale: five steps, no half sizes beyond the caption. */
    object Type {
        val display = 20.sp
        val headline = 15.sp
        val body = 13.sp
        val caption = 11.5.sp
        val micro = 10.sp
    }

    /**
     * Surface and text transparency levels.
     * Text levels are the contrast floor on dark glass - do not go lower.
     */
    object Alpha {
        /** Main glass card fill over the page. */
        const val glassStrong = 0.48f

        /** Secondary chip / badge glass. */
        const val glassSoft = 0.30f

        /** Hairline highlight used for 1dp glass borders. */
        const val hairline = 0.10f

        /** Secondary text on dark surfaces. */
        const val textSecondary = 0.66f

        /** Muted text; the lowest level allowed on glass. */
        const val textMuted = 0.48f
    }
}

/**
 * Runtime liquid-glass intensity from settings: 0f = glass off (surfaces opaque),
 * otherwise 0.25..1.0 scaling factor over token alphas. Provided at the app root.
 */
val LocalGlassIntensity = compositionLocalOf { 0.8f }

/** Maps a token alpha through the liquid-glass setting (off = opaque 1f). */
fun glassAlphaFor(baseAlpha: Float, intensity: Float): Float =
    if (intensity <= 0f) 1f else (baseAlpha * (0.6f + 0.4f * intensity)).coerceIn(0.05f, 1f)
