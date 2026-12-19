package com.anuj.obsidian.ui.components.mornye

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.MornyeMotion
import com.anuj.obsidian.ui.theme.MornyeTypography
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.TransformOrigin

/**
 * iOS continuous-corner ("squircle") shape: each corner is a superellipse
 * quarter instead of a circular arc, matching Mornye's MornyeSquircleBorder.
 */
@Immutable
class MornyeSquircleShape(private val radius: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = with(density) { radius.toPx() }.coerceAtMost(minOf(size.width, size.height) / 2f)
        if (r <= 0f || size.width <= 0f || size.height <= 0f) return Outline.Rectangle(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
        val key = Triple(size.width, size.height, r)
        squircleOutlineCache[key]?.let { return it }
        val path = Path()
        val steps = 10
        // Superellipse quadrant |u|^4 + |v|^4 = 1 sampled through
        // u = cos(t)^0.5, v = sin(t)^0.5 (n = 4).
        fun corner(cx: Float, cy: Float, sx: Float, sy: Float, tStart: Double, tEnd: Double) {
            for (i in 1..steps) {
                val t = tStart + (tEnd - tStart) * i / steps
                val u = cos(t).toFloat().pow(0.5f)
                val v = sin(t).toFloat().pow(0.5f)
                path.lineTo(cx + sx * r * u, cy + sy * r * v)
            }
        }
        val quarter = Math.PI / 2.0
        path.moveTo(r, 0f)
        path.lineTo(size.width - r, 0f)
        corner(size.width - r, r, 1f, -1f, quarter, 0.0)
        path.lineTo(size.width, size.height - r)
        corner(size.width - r, size.height - r, 1f, 1f, 0.0, quarter)
        path.lineTo(r, size.height)
        corner(r, size.height - r, -1f, 1f, quarter, 0.0)
        path.lineTo(0f, r)
        corner(r, r, -1f, -1f, 0.0, quarter)
        path.close()
        // Cache the Outline itself: outline creation runs on every draw/clip pass, so
        // returning a fresh Path copy here would allocate per frame.
        val outline = Outline.Generic(path)
        if (squircleOutlineCache.size >= 64) squircleOutlineCache.remove(squircleOutlineCache.keys.first())
        squircleOutlineCache[key] = outline
        return outline
    }

    override fun equals(other: Any?): Boolean = other is MornyeSquircleShape && other.radius == radius
    override fun hashCode(): Int = radius.hashCode()

    private companion object {
        val squircleOutlineCache = LinkedHashMap<Triple<Float, Float, Float>, Outline>(16, 0.75f, true)
    }
}

/**
 * Glass depth levels, mirroring Mornye's chrome / navigation / panel materials:
 * bars are thin, floating panels are denser, sheets are the densest.
 */
enum class MornyeGlassLevel { Chrome, Navigation, Panel, Sheet, Toolbar }

/** Resolved glass recipe for one surface (Mornye's tint alpha + lens blur). */
@Immutable
data class MornyeGlassMaterial(
    val blurSigma: Float,
    val tintAlpha: Float,
    val saturation: Float,
    val bodyShade: Float,
    val outlined: Boolean
)

object MornyeGlassMaterials {
    /** Mornye's blur ladder: clear lens 2, moving 3, tinted lens 6, frosted 16. */
    val BlurSigmas = floatArrayOf(2f, 3f, 6f, 16f)

    fun forLevel(
        level: MornyeGlassLevel,
        dark: Boolean,
        clarity: Float = 0.75f,
        strongTint: Boolean = false
    ): MornyeGlassMaterial {
        val sigma = when {
            clarity >= 0.9f -> 2f
            clarity >= 0.6f -> 6f
            else -> 16f
        }
        val tintAlpha = when (level) {
            MornyeGlassLevel.Chrome, MornyeGlassLevel.Toolbar -> if (dark) 0.60f else 0.70f
            MornyeGlassLevel.Navigation -> if (dark) 0.36f else 0.49f
            MornyeGlassLevel.Panel, MornyeGlassLevel.Sheet -> if (strongTint) 0.80f else 0.60f
        }
        return MornyeGlassMaterial(
            blurSigma = sigma,
            tintAlpha = tintAlpha,
            saturation = 1.6f,
            bodyShade = 0.12f,
            outlined = true
        )
    }
}

/**
 * Optional backdrop for real blur: provide the content drawn behind the glass
 * (artwork gradient, animated canvas, wallpaper) and glass surfaces sampling it
 * blur it on Android 12+. Without a provider the surfaces fall back to a
 * layered translucent fill, which is what older devices get anyway.
 */
val LocalMornyeGlassBackdrop = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }

/** Nesting depth of glass surfaces; nested glass must never blur an already-blurred backdrop. */
private val LocalMornyeGlassDepth = staticCompositionLocalOf { 0 }

/** Per-level blur ceiling in sigma units; full-screen chrome never needs a sheet-grade lens. */
private fun blurSigmaCap(level: MornyeGlassLevel): Float = when (level) {
    MornyeGlassLevel.Chrome, MornyeGlassLevel.Navigation -> 2f
    MornyeGlassLevel.Panel -> 3f
    MornyeGlassLevel.Sheet, MornyeGlassLevel.Toolbar -> 6f
}

@Composable
fun ProvideMornyeGlassBackdrop(backdrop: @Composable () -> Unit, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalMornyeGlassBackdrop provides backdrop, content = content)
}

/**
 * Mornye liquid-glass surface, ported from MornyeGlass / MornyeMotionGlass.
 *
 * Fill follows the shader's compositing: tint alpha over the backdrop, then a
 * saturation mix and a luma-squared body shade. The rim is a top-lit hairline
 * with a bottom falloff, plus a diagonal specular sheen.
 *
 * shortcut: the backdrop is blurred with Modifier.blur (API 31+) instead of
 * Mornye's fragment shader; saturation/shade are applied to the tint only.
 * Upgrade to an AGSL/RenderEffect shader when Compose exposes backdrop input.
 */
@Composable
fun MornyeGlass(
    modifier: Modifier = Modifier,
    level: MornyeGlassLevel = MornyeGlassLevel.Panel,
    shape: Shape = MornyeSquircleShape(LocalMornyeTokens.current.radiusCard),
    clarity: Float = LocalMornyeTokens.current.glassClarity,
    tint: Color? = null,
    strongTint: Boolean = false,
    blurEnabled: Boolean = true,
    outlineColor: Color? = null,
    outlineBrush: androidx.compose.ui.graphics.Brush? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    role: androidx.compose.ui.semantics.Role? = null,
    propagateMinConstraints: Boolean = false,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit
) {
    val tokens = LocalMornyeTokens.current
    val dark = tokens.textPrimary.luminance() > 0.5f
    val material = remember(level, dark, clarity, strongTint) {
        MornyeGlassMaterials.forLevel(level, dark, clarity, strongTint)
    }
    val backdrop = LocalMornyeGlassBackdrop.current
    val glassDepth = LocalMornyeGlassDepth.current
    val density = LocalDensity.current
    val reducedMotion = isObsidianReducedMotion()
    val budget = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget
    // Real blur is a RenderEffect per surface: skip it on potato-tier hardware, in
    // disabled performance mode, under reduced motion, or when nested inside glass.
    val activeBackdrop = backdrop.takeIf {
        blurEnabled &&
            !reducedMotion &&
            glassDepth == 0 &&
            budget.tier != com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.POTATO &&
            budget.effectivePerformanceMode != "disabled"
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && !reducedMotion) MornyeMotion.pressScale else 1f,
        animationSpec = spring(dampingRatio = MornyeMotion.ButtonTapDamping, stiffness = MornyeMotion.ButtonTapStiffness),
        label = "mornyeGlassPress"
    )

    val tintSource = tint ?: tokens.panelTint
    val body = remember(tintSource, material.saturation, material.bodyShade) {
        glassBody(tintSource, material.saturation, material.bodyShade)
    }
    // Chrome/navigation opacity is theme-tunable through tokens; panels and sheets keep
    // the material recipe (which already accounts for strong tint).
    val tintAlpha = when (level) {
        MornyeGlassLevel.Chrome, MornyeGlassLevel.Toolbar -> tokens.chromeOpacity
        MornyeGlassLevel.Navigation -> tokens.navigationOpacity
        MornyeGlassLevel.Panel, MornyeGlassLevel.Sheet -> material.tintAlpha
    }
    val fill = body.copy(alpha = tintAlpha)
    val rim = remember(tokens.glassHairlineTop, tokens.glassHairlineBottom, outlineColor, outlineBrush) {
        outlineBrush
            ?: outlineColor?.let { Brush.verticalGradient(listOf(it, it)) }
            ?: Brush.verticalGradient(listOf(tokens.glassHairlineTop, tokens.glassHairlineBottom))
    }
    val blurRadius = with(density) { (material.blurSigma.coerceAtMost(blurSigmaCap(level)) * 1.5f).dp }

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        enabled = enabled,
                        role = role,
                        onClick = onClick
                    )
                } else Modifier
            ),
        contentAlignment = contentAlignment,
        propagateMinConstraints = propagateMinConstraints
    ) {
        if (activeBackdrop != null) {
            Box(
                Modifier
                    .matchParentSize()
                    .blur(blurRadius, edgeTreatment = BlurredEdgeTreatment.Unbounded)
            ) {
                activeBackdrop()
            }
        }
        // Tint body, specular sheen and rim share one layer instead of three.
        // The sheen is stronger in the light theme where the tint is dark.
        val sheen = if (dark) 0.10f else 0.16f
        Box(
            Modifier
                .matchParentSize()
                .background(fill)
                .drawBehind {
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(Color.White.copy(alpha = sheen), Color.Transparent),
                            start = Offset.Zero,
                            end = Offset(size.width, size.height)
                        )
                    )
                }
                .then(if (material.outlined && tokens.glassOutlines) Modifier.border(0.5.dp, rim, shape) else Modifier)
        )
        CompositionLocalProvider(LocalMornyeGlassDepth provides glassDepth + 1) {
            content()
        }
    }
}

/** Shader-equivalent body color: saturation mix around luma, then luma-squared shade. */
private fun glassBody(tint: Color, saturation: Float, bodyShade: Float): Color {
    val luma = 0.2126f * tint.red + 0.7152f * tint.green + 0.0722f * tint.blue
    val sat = Color(
        red = (luma + (tint.red - luma) * saturation).coerceIn(0f, 1f),
        green = (luma + (tint.green - luma) * saturation).coerceIn(0f, 1f),
        blue = (luma + (tint.blue - luma) * saturation).coerceIn(0f, 1f),
        alpha = tint.alpha
    )
    val l2 = 0.2126f * sat.red + 0.7152f * sat.green + 0.0722f * sat.blue
    val shade = (1f - bodyShade * l2 * l2).coerceIn(0f, 1f)
    return Color(sat.red * shade, sat.green * shade, sat.blue * shade, sat.alpha)
}

/** Mornye segmented control: glass pill with a sliding selection pill. */
@Composable
fun MornyeSegmentedControl(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val tokens = LocalMornyeTokens.current
    val height = if (compact) 36.dp else 52.dp
    MornyeGlass(
        modifier = modifier.height(height),
        level = MornyeGlassLevel.Navigation,
        shape = CircleShape
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(4.dp)) {
            MornyeSelectionPill(
                slotWidth = maxWidth / labels.size,
                selectedIndex = selectedIndex,
                modifier = Modifier.fillMaxHeight(),
                color = tokens.controlFill
            )
            Row(Modifier.fillMaxSize()) {
                labels.forEachIndexed { index, label ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { onSelected(index) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = tokens.textPrimary,
                            style = MornyeTypography.rowTitle.copy(
                                fontWeight = if (index == selectedIndex) androidx.compose.ui.text.font.FontWeight.SemiBold
                                else androidx.compose.ui.text.font.FontWeight.Normal
                            ),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

/**
 * Mornye's liquid selection pill: springs between slots and stretches along
 * the motion direction from its own velocity, read only in the draw phase so
 * scrolling never recomposes. Ported from MornyeSelectionPill.
 */
@Composable
fun MornyeSelectionPill(
    slotWidth: Dp,
    selectedIndex: Int,
    color: Color,
    modifier: Modifier = Modifier
) {
    val offset = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(selectedIndex) {
        offset.animateTo(
            targetValue = selectedIndex.toFloat(),
            animationSpec = spring(dampingRatio = 0.78f, stiffness = 380f)
        )
    }
    Box(
        modifier = modifier
            .width(slotWidth)
            .offset {
                androidx.compose.ui.unit.IntOffset(
                    (offset.value * slotWidth.toPx()).toInt(), 0
                )
            }
            .graphicsLayer {
                val stretch = (offset.velocity / 18f).coerceIn(-0.28f, 0.28f)
                scaleX = 1f + kotlin.math.abs(stretch)
                transformOrigin = TransformOrigin(if (stretch >= 0f) 0f else 1f, 0.5f)
            }
            .clip(CircleShape)
            .background(color)
    )
}
