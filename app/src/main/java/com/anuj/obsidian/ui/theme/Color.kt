package com.anuj.obsidian.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.anuj.obsidian.data.model.AppSettings

val ObsidianBlack = Color(0xFF000000)
val ObsidianDarkSurface = Color(0xFF0A0A0D)
val ObsidianCardSurface = Color(0xFF121217)
val ObsidianElevatedSurface = Color(0xFF1A1A24)
val ObsidianBorder = Color(0xFF2A2A35)

val FlacLosslessCyan = Color(0xFF00E5FF)
val FlacHiResGold = Color(0xFFFFD54F)
val LosslessGreen = Color(0xFF00E676)
val ErrorRed = Color(0xFFFF5252)
val WarningAmber = Color(0xFFFFAB40)

val TextPrimary = Color(0xFFFFFFFF)
val TextSecondary = Color(0xFFB3B3B3)
val TextMuted = Color(0xFF737373)

val DarkBackground = ObsidianBlack
val DarkSurface = ObsidianDarkSurface
val DarkSurfaceCard = ObsidianCardSurface
val DarkSurfaceBorder = ObsidianBorder
val PitchBlack = Color(0xFF000000)

fun computeContrastOnColor(bg: Color): Color =
    if (bg.luminance() > 0.42f) Color(0xFF060709) else Color(0xFFF8FAFC)

@androidx.compose.runtime.Immutable
data class AppThemePalette(
    val id: String = "velvet",
    val name: String = "Studio Velvet",
    val description: String = "Neutral studio graphite with a crimson signal accent",
    val primary: Color = Color(0xFFE02B4A),
    val primaryLight: Color = Color(0xFFFF6B84),
    val primaryDark: Color = Color(0xFFB01430),
    val secondary: Color = Color(0xFFFF9EB0),
    val tertiary: Color = Color(0xFFFFD166),
    val goldAccent: Color = Color(0xFFE8B65A),
    val onPrimary: Color = Color(0xFFFFFFFF),
    val onSecondary: Color = Color(0xFF1A0509),
    val background: Color = Color(0xFF0A0B0E),
    val surface: Color = Color(0xFF101216),
    val surfaceCard: Color = Color(0xFF171A1F),
    val surfaceBorder: Color = Color(0xFF2C313A),
    val surfaceElevated: Color = Color(0xFF1F232A),
    val border: Color = Color(0xFF2C313A),
    val textPrimary: Color = Color(0xFFF7F8FA),
    val textSecondary: Color = Color(0xFFB4BAC4),
    val textMuted: Color = Color(0xFF848C9A)
)

// One shared studio surface ramp: every dark preset differs only by signal accent.
// Keeping the palette system small keeps contrast, elevation and glass tokens consistent app-wide.
private val StudioBackground = Color(0xFF0A0B0E)
private val StudioSurface = Color(0xFF101216)
private val StudioCard = Color(0xFF171A1F)
private val StudioElevated = Color(0xFF1F232A)
private val StudioBorder = Color(0xFF2C313A)
private val StudioTextPrimary = Color(0xFFF7F8FA)
private val StudioTextSecondary = Color(0xFFB4BAC4)
private val StudioTextMuted = Color(0xFF848C9A)

val PRESET_THEMES: List<AppThemePalette> = listOf(
    AppThemePalette(
        id = "velvet",
        name = "Studio Velvet",
        description = "Neutral studio black with a crimson signal accent",
        primary = Color(0xFFE02B4A),
        primaryLight = Color(0xFFFF6B84),
        primaryDark = Color(0xFFB01430),
        secondary = Color(0xFFFF9EB0),
        tertiary = Color(0xFFFFD166),
        goldAccent = Color(0xFFE8B65A),
        onPrimary = Color(0xFFFFFFFF),
        onSecondary = Color(0xFF1A0509),
        background = StudioBackground,
        surface = StudioSurface,
        surfaceCard = StudioCard,
        surfaceElevated = StudioElevated,
        surfaceBorder = StudioBorder,
        border = StudioBorder,
        textPrimary = StudioTextPrimary,
        textSecondary = StudioTextSecondary,
        textMuted = StudioTextMuted
    ),
    AppThemePalette(
        id = "auvelis",
        name = "Auvelis Signature",
        description = "Brushed champagne and silver over neutral studio black",
        primary = Color(0xFFD8C29B),
        primaryLight = Color(0xFFEDDDBE),
        primaryDark = Color(0xFFA98F66),
        secondary = Color(0xFFC9CDD4),
        tertiary = Color(0xFF9298A2),
        goldAccent = Color(0xFFD8C29B),
        onPrimary = Color(0xFF0A0B0E),
        onSecondary = Color(0xFF0A0B0E),
        background = StudioBackground,
        surface = StudioSurface,
        surfaceCard = StudioCard,
        surfaceElevated = StudioElevated,
        surfaceBorder = StudioBorder,
        border = StudioBorder,
        textPrimary = StudioTextPrimary,
        textSecondary = StudioTextSecondary,
        textMuted = StudioTextMuted
    ),
    AppThemePalette(
        id = "monochrome",
        name = "Titanium Stealth",
        description = "Platinum hairlines over neutral studio black",
        primary = Color(0xFFECEEF2),
        primaryLight = Color(0xFFFFFFFF),
        primaryDark = Color(0xFFA6ADB8),
        secondary = Color(0xFFC6CBD3),
        tertiary = Color(0xFF8E96A2),
        goldAccent = Color(0xFFECEEF2),
        onPrimary = Color(0xFF0B0C0F),
        onSecondary = Color(0xFF0B0C0F),
        background = StudioBackground,
        surface = StudioSurface,
        surfaceCard = StudioCard,
        surfaceElevated = StudioElevated,
        surfaceBorder = StudioBorder,
        border = StudioBorder,
        textPrimary = StudioTextPrimary,
        textSecondary = StudioTextSecondary,
        textMuted = StudioTextMuted
    ),
    AppThemePalette(
        id = "daylight",
        name = "Pearl Daylight",
        description = "Clean alabaster surfaces with sapphire ink",
        primary = Color(0xFF2559E6),
        primaryLight = Color(0xFF7DA2FF),
        primaryDark = Color(0xFF1E46C0),
        secondary = Color(0xFF6C93FF),
        tertiary = Color(0xFF9BB4FF),
        goldAccent = Color(0xFFE8B65A),
        onPrimary = Color(0xFFFFFFFF),
        onSecondary = Color(0xFFFFFFFF),
        background = Color(0xFFF1F3F7),
        surface = Color(0xFFF6F8FB),
        surfaceCard = Color(0xFFFBFCFE),
        surfaceElevated = Color(0xFFFFFFFF),
        surfaceBorder = Color(0xFFD8DEE8),
        border = Color(0xFFD8DEE8),
        textPrimary = Color(0xFF10141B),
        textSecondary = Color(0xFF49515E),
        textMuted = Color(0xFF5C6677)
    )
)

private val PRESET_THEMES_BY_ID: Map<String, AppThemePalette> =
    PRESET_THEMES.associateBy { it.id }

private val PITCH_BLACK_PRESETS_BY_ID: Map<String, AppThemePalette> =
    PRESET_THEMES.associate { base ->
        val tintedSurface = lerp(Color(0xFF07080A), base.primary, 0.04f)
        val tintedCard = lerp(Color(0xFF0D0E12), base.primary, 0.07f)
        val tintedElevated = lerp(Color(0xFF15171D), base.primary, 0.10f)
        val tintedBorder = lerp(Color(0xFF20232C), base.primary, 0.20f)
        val needsDarkModeText = base.background.luminance() > 0.5f
        base.id to base.copy(
            background = PitchBlack,
            surface = tintedSurface,
            surfaceCard = tintedCard,
            surfaceElevated = tintedElevated,
            surfaceBorder = tintedBorder,
            border = tintedBorder,
            textPrimary = if (needsDarkModeText) TextPrimary else base.textPrimary,
            textSecondary = if (needsDarkModeText) TextSecondary else base.textSecondary,
            textMuted = if (needsDarkModeText) TextMuted else base.textMuted
        )
    }

fun getActiveThemePalette(settings: AppSettings): AppThemePalette {
    val isPitchBlack = settings.themeMode == "pitch_black"
    if (settings.themePreset != "custom") {
        val id = settings.themePreset
        return if (isPitchBlack) {
            PITCH_BLACK_PRESETS_BY_ID[id] ?: PITCH_BLACK_PRESETS_BY_ID.getValue(PRESET_THEMES.first().id)
        } else {
            PRESET_THEMES_BY_ID[id] ?: PRESET_THEMES.first()
        }
    }

    val p = Color(settings.customPrimaryColor)
    val s = Color(settings.customSecondaryColor)
    val rawBg = Color(settings.customBackgroundColor)
    val isLightCustomBg = rawBg.luminance() > 0.5f

    val bg = if (isPitchBlack) PitchBlack else rawBg
    val surfaceColor = if (isPitchBlack) {
        lerp(Color(0xFF07080A), p, 0.05f)
    } else if (isLightCustomBg) {
        lerp(rawBg, Color(0xFFE2E8F0), 0.25f)
    } else {
        lerp(rawBg, Color.White, 0.05f).let { lerp(it, p, 0.06f) }
    }
    val cardColor = if (isPitchBlack) {
        lerp(Color(0xFF0E1014), p, 0.08f)
    } else if (isLightCustomBg) {
        lerp(rawBg, Color(0xFFCBD5E1), 0.35f)
    } else {
        lerp(rawBg, Color.White, 0.10f).let { lerp(it, p, 0.10f) }
    }
    val elevatedColor = if (isPitchBlack) {
        lerp(Color(0xFF161920), p, 0.12f)
    } else if (isLightCustomBg) {
        lerp(rawBg, Color(0xFF94A3B8), 0.35f)
    } else {
        lerp(rawBg, Color.White, 0.16f).let { lerp(it, p, 0.14f) }
    }
    val borderColor = if (isLightCustomBg) {
        lerp(Color(0xFF64748B), p, 0.25f)
    } else {
        lerp(Color(0xFF282C38), p, 0.28f)
    }

    val txtPrimary = if (isLightCustomBg && !isPitchBlack) Color(0xFF0F172A) else Color(0xFFF5F7FA)
    val txtSecondary = if (isLightCustomBg && !isPitchBlack) Color(0xFF334155) else lerp(Color(0xFFA6B0C3), p, 0.14f)
    val txtMuted = if (isLightCustomBg && !isPitchBlack) Color(0xFF64748B) else lerp(Color(0xFF6B7280), p, 0.12f)

    val primaryLightResolved = if (p.luminance() < 0.25f) {
        lerp(p, Color.White, 0.48f)
    } else {
        lerp(p, Color.White, 0.28f)
    }

    return AppThemePalette(
        id = "custom",
        name = "Custom Palette",
        description = "User customized RGB theme",
        primary = p,
        primaryLight = primaryLightResolved,
        primaryDark = lerp(p, Color.Black, 0.28f),
        secondary = s,
        tertiary = lerp(p, s, 0.5f),
        goldAccent = s,
        onPrimary = computeContrastOnColor(p),
        onSecondary = computeContrastOnColor(s),
        background = bg,
        surface = surfaceColor,
        surfaceCard = cardColor,
        surfaceElevated = elevatedColor,
        surfaceBorder = borderColor,
        border = borderColor,
        textPrimary = txtPrimary,
        textSecondary = txtSecondary,
        textMuted = txtMuted
    )
}
