package com.anuj.obsidian.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.anuj.obsidian.data.model.AppSettings

val LocalObsidianColors = staticCompositionLocalOf { AppThemePalette() }

// Material 3's Shapes slots require CornerBasedShape, while ObsidianShapes are Mornye
// squircles (plain Shape). Keep the same radii here with rounded corners; app components
// that want the squircle silhouette use ObsidianShapes directly.
val ObsidianMaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

object ObsidianTheme {
    val colors: AppThemePalette
        @Composable
        get() = LocalObsidianColors.current

    val displayFont: androidx.compose.ui.text.font.FontFamily
        get() = ObsidianDisplayFontFamily

    val bodyFont: androidx.compose.ui.text.font.FontFamily
        get() = ObsidianBodyFontFamily

    val monoFont: androidx.compose.ui.text.font.FontFamily
        get() = ObsidianMonoFontFamily
}

@Composable
fun MyApplicationTheme(
    settings: AppSettings = AppSettings(),
    content: @Composable () -> Unit
) {
    ObsidianTheme(settings = settings, content = content)
}

@Composable
fun ObsidianTheme(
    settings: AppSettings,
    content: @Composable () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val basePalette = remember(
        settings.themeMode,
        settings.themePreset,
        settings.customPrimaryColor,
        settings.customSecondaryColor,
        settings.customBackgroundColor
    ) {
        getActiveThemePalette(settings)
    }
    val isLightBg = basePalette.background.luminance() > 0.5f

    val dynamicScheme = if (settings.dynamicMaterialYouEnabled && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        if (isLightBg) {
            androidx.compose.material3.dynamicLightColorScheme(context)
        } else {
            androidx.compose.material3.dynamicDarkColorScheme(context)
        }
    } else null

    val palette = remember(basePalette, dynamicScheme, settings.themeMode) {
        if (dynamicScheme != null) {
            val isAmoled = settings.themeMode == "pitch_black" || settings.themeMode == "amoled"
            basePalette.copy(
                primary = dynamicScheme.primary,
                primaryLight = dynamicScheme.primaryContainer,
                primaryDark = dynamicScheme.inversePrimary,
                secondary = dynamicScheme.secondary,
                tertiary = dynamicScheme.tertiary,
                goldAccent = dynamicScheme.tertiary,
                onPrimary = dynamicScheme.onPrimary,
                onSecondary = dynamicScheme.onSecondary,
                background = if (isAmoled) PitchBlack else dynamicScheme.background,
                surface = if (isAmoled) Color(0xFF07080A) else dynamicScheme.surface,
                surfaceCard = dynamicScheme.surfaceContainer,
                surfaceElevated = dynamicScheme.surfaceContainerHigh,
                surfaceBorder = dynamicScheme.outlineVariant,
                border = dynamicScheme.outlineVariant,
                textPrimary = dynamicScheme.onSurface,
                textSecondary = dynamicScheme.onSurfaceVariant
            )
        } else {
            basePalette
        }
    }

    ObsidianTheme(
        palette = palette,
        overrideColorScheme = dynamicScheme,
        content = content
    )
}

@Composable
fun ObsidianTheme(
    palette: AppThemePalette = AppThemePalette(),
    overrideColorScheme: androidx.compose.material3.ColorScheme? = null,
    content: @Composable () -> Unit
) {
    val effectivePalette = palette

    val colorScheme = remember(effectivePalette, overrideColorScheme) {
        if (overrideColorScheme != null) {
            overrideColorScheme.copy(
                primary = effectivePalette.primary,
                secondary = effectivePalette.secondary,
                background = effectivePalette.background,
                surface = effectivePalette.surface
            )
        } else {
            val isLightBg = effectivePalette.background.luminance() > 0.5f
            if (isLightBg) {
                val primaryContainer = lerp(effectivePalette.surfaceElevated, effectivePalette.primary, 0.16f)
                val secondaryContainer = lerp(effectivePalette.surfaceElevated, effectivePalette.secondary, 0.16f)
                val tertiaryContainer = lerp(effectivePalette.surfaceElevated, effectivePalette.tertiary, 0.16f)
                lightColorScheme(
                    primary = effectivePalette.primary,
                    onPrimary = effectivePalette.onPrimary,
                    primaryContainer = primaryContainer,
                    onPrimaryContainer = computeContrastOnColor(primaryContainer),
                    secondary = effectivePalette.secondary,
                    onSecondary = effectivePalette.onSecondary,
                    secondaryContainer = secondaryContainer,
                    onSecondaryContainer = computeContrastOnColor(secondaryContainer),
                    tertiary = effectivePalette.tertiary,
                    onTertiary = computeContrastOnColor(effectivePalette.tertiary),
                    tertiaryContainer = tertiaryContainer,
                    onTertiaryContainer = computeContrastOnColor(tertiaryContainer),
                    background = effectivePalette.background,
                    onBackground = effectivePalette.textPrimary,
                    surface = effectivePalette.surface,
                    onSurface = effectivePalette.textPrimary,
                    surfaceVariant = effectivePalette.surfaceCard,
                    onSurfaceVariant = effectivePalette.textSecondary,
                    surfaceContainerLowest = effectivePalette.background,
                    surfaceContainerLow = effectivePalette.surface,
                    surfaceContainer = effectivePalette.surfaceCard,
                    surfaceContainerHigh = effectivePalette.surfaceElevated,
                    surfaceContainerHighest = lerp(effectivePalette.surfaceElevated, Color.Black, 0.05f),
                    outline = effectivePalette.surfaceBorder,
                    outlineVariant = effectivePalette.border,
                    error = ErrorRed
                )
            } else {
                val primaryContainer = lerp(effectivePalette.surfaceElevated, effectivePalette.primary, 0.24f)
                val secondaryContainer = lerp(effectivePalette.surfaceElevated, effectivePalette.secondary, 0.22f)
                val tertiaryContainer = lerp(effectivePalette.surfaceElevated, effectivePalette.tertiary, 0.22f)
                val highestSurface = lerp(effectivePalette.surfaceElevated, Color.White, 0.06f)
                darkColorScheme(
                    primary = effectivePalette.primary,
                    onPrimary = effectivePalette.onPrimary,
                    primaryContainer = primaryContainer,
                    onPrimaryContainer = effectivePalette.textPrimary,
                    secondary = effectivePalette.secondary,
                    onSecondary = effectivePalette.onSecondary,
                    secondaryContainer = secondaryContainer,
                    onSecondaryContainer = effectivePalette.textPrimary,
                    tertiary = effectivePalette.tertiary,
                    onTertiary = computeContrastOnColor(effectivePalette.tertiary),
                    tertiaryContainer = tertiaryContainer,
                    onTertiaryContainer = effectivePalette.textPrimary,
                    background = effectivePalette.background,
                    onBackground = effectivePalette.textPrimary,
                    surface = effectivePalette.surface,
                    onSurface = effectivePalette.textPrimary,
                    surfaceVariant = effectivePalette.surfaceCard,
                    onSurfaceVariant = effectivePalette.textSecondary,
                    surfaceContainerLowest = effectivePalette.background,
                    surfaceContainerLow = effectivePalette.surface,
                    surfaceContainer = effectivePalette.surfaceCard,
                    surfaceContainerHigh = effectivePalette.surfaceElevated,
                    surfaceContainerHighest = highestSurface,
                    outline = effectivePalette.surfaceBorder,
                    outlineVariant = effectivePalette.border,
                    error = ErrorRed
                )
            }
        }
    }

    CompositionLocalProvider(
        LocalObsidianColors provides effectivePalette,
        LocalMornyeTokens provides remember(effectivePalette) { mornyeTokensFrom(effectivePalette) }
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = ObsidianMaterialShapes,
            content = content
        )
    }
}
