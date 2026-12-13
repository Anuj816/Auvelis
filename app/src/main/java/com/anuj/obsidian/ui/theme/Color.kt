package com.anuj.obsidian.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.anuj.obsidian.data.model.AppSettings

val ObsidianBlack = Color(0xFF0A0A0D)
val ObsidianDarkSurface = Color(0xFF121318)
val ObsidianCardSurface = Color(0xFF1A1C23)
val ObsidianElevatedSurface = Color(0xFF232630)
val ObsidianBorder = Color(0xFF2B2E3B)

val FlacLosslessCyan = Color(0xFF00E5FF)
val FlacHiResGold = Color(0xFFFFD54F)
val LosslessGreen = Color(0xFF00E676)
val ErrorRed = Color(0xFFFF5252)
val WarningAmber = Color(0xFFFFAB40)

val TextPrimary = Color(0xFFF5F7FA)
val TextSecondary = Color(0xFFA6B0C3)
val TextMuted = Color(0xFF697386)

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
    val description: String = "Pure AMOLED black & crimson-rose studio surfaces",
    val primary: Color = Color(0xFFFA243C),
    val primaryLight: Color = Color(0xFFFF5C77),
    val primaryDark: Color = Color(0xFFD70015),
    val secondary: Color = Color(0xFF64D2FF),
    val tertiary: Color = Color(0xFFBF5AF2),
    val goldAccent: Color = Color(0xFFFFD60A),
    val onPrimary: Color = Color(0xFFFFFFFF),
    val onSecondary: Color = Color(0xFF041016),
    val background: Color = Color(0xFF000000),
    val surface: Color = Color(0xFF0A0A0D),
    val surfaceCard: Color = Color(0xFF141519),
    val surfaceBorder: Color = Color(0xFF26272E),
    val surfaceElevated: Color = Color(0xFF1A1B20),
    val border: Color = Color(0xFF26272E),
    val textPrimary: Color = Color(0xFFFFFFFF),
    val textSecondary: Color = Color(0xFF9EA4B0),
    val textMuted: Color = Color(0xFF686E7A)
)

val PRESET_THEMES: List<AppThemePalette> = listOf(
    AppThemePalette(
        id = "velvet",
        name = "Studio Velvet",
        description = "Pure AMOLED black & crimson-rose studio surfaces",
        primary = Color(0xFFFA243C),
        primaryLight = Color(0xFFFF5C77),
        primaryDark = Color(0xFFD70015),
        secondary = Color(0xFF64D2FF),
        tertiary = Color(0xFFBF5AF2),
        goldAccent = Color(0xFFFFD60A),
        onPrimary = Color(0xFFFFFFFF),
        onSecondary = Color(0xFF041016),
        background = Color(0xFF000000),
        surface = Color(0xFF0A0A0D),
        surfaceCard = Color(0xFF141519),
        surfaceElevated = Color(0xFF1A1B20),
        surfaceBorder = Color(0xFF26272E),
        border = Color(0xFF26272E),
        textPrimary = Color(0xFFFFFFFF),
        textSecondary = Color(0xFF9EA4B0),
        textMuted = Color(0xFF686E7A)
    ),
    AppThemePalette(
        id = "auvelis",
        name = "Auvelis Signature",
        description = "Obsidian black, brushed silver & subtle champagne",
        primary = Color(0xFFD6BE96),
        primaryLight = Color(0xFFEAD9BA),
        primaryDark = Color(0xFFA88F68),
        secondary = Color(0xFFC8CDD4),
        tertiary = Color(0xFF9EA6B2),
        goldAccent = Color(0xFFD6BE96),
        onPrimary = Color(0xFF0A0B0E),
        onSecondary = Color(0xFF0A0B0E),
        background = Color(0xFF080B10),
        surface = Color(0xFF0E1118),
        surfaceCard = Color(0xFF141820),
        surfaceElevated = Color(0xFF1B202B),
        surfaceBorder = Color(0xFF252A35),
        border = Color(0xFF252A35),
        textPrimary = Color(0xFFF3F5F8),
        textSecondary = Color(0xFFB0B7C3),
        textMuted = Color(0xFF707887)
    ),
    AppThemePalette(
        id = "emerald",
        name = "Emerald Studio",
        description = "Refined studio emerald & deep carbon surfaces",
        primary = Color(0xFF1FD685),
        primaryLight = Color(0xFF6EE7B7),
        primaryDark = Color(0xFF0EA965),
        secondary = Color(0xFF38BDF8),
        tertiary = Color(0xFF2DD4BF),
        goldAccent = Color(0xFF38BDF8),
        onPrimary = Color(0xFF04110B),
        onSecondary = Color(0xFF041016),
        background = Color(0xFF080B0C),
        surface = Color(0xFF0F1417),
        surfaceCard = Color(0xFF151C20),
        surfaceElevated = Color(0xFF1D262B),
        surfaceBorder = Color(0xFF28353B),
        border = Color(0xFF28353B),
        textPrimary = Color(0xFFF4F8F9),
        textSecondary = Color(0xFF9EB1BA),
        textMuted = Color(0xFF6B7F88)
    ),
    AppThemePalette(
        id = "cyan",
        name = "Studio Sapphire",
        description = "Luminous ice-cyan & sleek midnight slate",
        primary = Color(0xFF29D3F8),
        primaryLight = Color(0xFF7DD3FC),
        primaryDark = Color(0xFF0284C7),
        secondary = Color(0xFF34D399),
        tertiary = Color(0xFF60A5FA),
        goldAccent = Color(0xFF38BDF8),
        onPrimary = Color(0xFF041017),
        onSecondary = Color(0xFF04110B),
        background = Color(0xFF070B11),
        surface = Color(0xFF0E141F),
        surfaceCard = Color(0xFF141D2C),
        surfaceElevated = Color(0xFF1C283C),
        surfaceBorder = Color(0xFF2A3B54),
        border = Color(0xFF2A3B54),
        textPrimary = Color(0xFFF4F8FC),
        textSecondary = Color(0xFF9DB2C7),
        textMuted = Color(0xFF687E95)
    ),
    AppThemePalette(
        id = "crimson",
        name = "Ruby Rose",
        description = "Lush ruby-coral & warm dark velvet studio",
        primary = Color(0xFFFA2D55),
        primaryLight = Color(0xFFFF7590),
        primaryDark = Color(0xFFD61F45),
        secondary = Color(0xFFFF9F43),
        tertiary = Color(0xFFFB7185),
        goldAccent = Color(0xFFFF9F43),
        onPrimary = Color(0xFFFFFFFF),
        onSecondary = Color(0xFF140B03),
        background = Color(0xFF0C090B),
        surface = Color(0xFF151013),
        surfaceCard = Color(0xFF1E171B),
        surfaceElevated = Color(0xFF292025),
        surfaceBorder = Color(0xFF3D2F36),
        border = Color(0xFF3D2F36),
        textPrimary = Color(0xFFFAF5F6),
        textSecondary = Color(0xFFC2ABB2),
        textMuted = Color(0xFF876F77)
    ),
    AppThemePalette(
        id = "violet",
        name = "Midnight Iris",
        description = "Velvet lavender & refined obsidian indigo",
        primary = Color(0xFFA78BFA),
        primaryLight = Color(0xFFC4B5FD),
        primaryDark = Color(0xFF7C3AED),
        secondary = Color(0xFF38BDF8),
        tertiary = Color(0xFFE879F9),
        goldAccent = Color(0xFFE879F9),
        onPrimary = Color(0xFF0C0716),
        onSecondary = Color(0xFF041016),
        background = Color(0xFF0A0912),
        surface = Color(0xFF121020),
        surfaceCard = Color(0xFF1A172D),
        surfaceElevated = Color(0xFF231F3C),
        surfaceBorder = Color(0xFF342E54),
        border = Color(0xFF342E54),
        textPrimary = Color(0xFFF6F4FC),
        textSecondary = Color(0xFFB3ABD0),
        textMuted = Color(0xFF787096)
    ),
    AppThemePalette(
        id = "ocean",
        name = "Nordic Cobalt",
        description = "Crisp ocean blue & deep graphite tonal surfaces",
        primary = Color(0xFF3B82F6),
        primaryLight = Color(0xFF93C5FD),
        primaryDark = Color(0xFF2563EB),
        secondary = Color(0xFF38BDF8),
        tertiary = Color(0xFF818CF8),
        goldAccent = Color(0xFF38BDF8),
        onPrimary = Color(0xFFFFFFFF),
        onSecondary = Color(0xFF041016),
        background = Color(0xFF070A11),
        surface = Color(0xFF0E131F),
        surfaceCard = Color(0xFF151C2D),
        surfaceElevated = Color(0xFF1E273E),
        surfaceBorder = Color(0xFF2D3A58),
        border = Color(0xFF2D3A58),
        textPrimary = Color(0xFFF4F7FC),
        textSecondary = Color(0xFF9FB0CA),
        textMuted = Color(0xFF6A7C99)
    ),
    AppThemePalette(
        id = "amber",
        name = "Champagne Gold",
        description = "Brushed tube gold & dark espresso console",
        primary = Color(0xFFF5B942),
        primaryLight = Color(0xFFFDE08D),
        primaryDark = Color(0xFFD98B1C),
        secondary = Color(0xFFFB923C),
        tertiary = Color(0xFFFCD34D),
        goldAccent = Color(0xFFF5B942),
        onPrimary = Color(0xFF120C03),
        onSecondary = Color(0xFF140903),
        background = Color(0xFF0B0A08),
        surface = Color(0xFF14120F),
        surfaceCard = Color(0xFF1D1A15),
        surfaceElevated = Color(0xFF27231C),
        surfaceBorder = Color(0xFF3B3429),
        border = Color(0xFF3B3429),
        textPrimary = Color(0xFFFAF6EE),
        textSecondary = Color(0xFFC2B59E),
        textMuted = Color(0xFF867A66)
    ),
    AppThemePalette(
        id = "monochrome",
        name = "Titanium Stealth",
        description = "Crisp architectural platinum & carbon graphite",
        primary = Color(0xFFF8FAFC),
        primaryLight = Color(0xFFE2E8F0),
        primaryDark = Color(0xFF94A3B8),
        secondary = Color(0xFFCBD5E1),
        tertiary = Color(0xFF94A3B8),
        goldAccent = Color(0xFFF8FAFC),
        onPrimary = Color(0xFF070709),
        onSecondary = Color(0xFF070709),
        background = Color(0xFF08080A),
        surface = Color(0xFF111114),
        surfaceCard = Color(0xFF18181D),
        surfaceElevated = Color(0xFF222229),
        surfaceBorder = Color(0xFF32323C),
        border = Color(0xFF32323C),
        textPrimary = Color(0xFFFAFAFC),
        textSecondary = Color(0xFFA3A3B0),
        textMuted = Color(0xFF71717E)
    ),
    AppThemePalette(
        id = "daylight",
        name = "Pearl Daylight",
        description = "Clean alabaster surfaces & crisp sapphire ink",
        primary = Color(0xFF2563EB),
        primaryLight = Color(0xFF60A5FA),
        primaryDark = Color(0xFF1D4ED8),
        secondary = Color(0xFF0EA5E9),
        tertiary = Color(0xFF6366F1),
        goldAccent = Color(0xFF0EA5E9),
        onPrimary = Color(0xFFFFFFFF),
        onSecondary = Color(0xFFFFFFFF),
        background = Color(0xFFEEF2F7),
        surface = Color(0xFFF4F7FB),
        surfaceCard = Color(0xFFFAFBFD),
        surfaceElevated = Color(0xFFFFFFFF),
        surfaceBorder = Color(0xFFD3DFEC),
        border = Color(0xFFD3DFEC),
        textPrimary = Color(0xFF0F172A),
        textSecondary = Color(0xFF475569),
        textMuted = Color(0xFF64748B)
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
