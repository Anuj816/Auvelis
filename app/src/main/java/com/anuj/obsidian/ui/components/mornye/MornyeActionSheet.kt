package com.anuj.obsidian.ui.components.mornye

import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewParent
import android.view.Window
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.MornyeTypography
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.animation.MotionSpec

/** One row in a [MornyeActionSheet] or [MornyeActionMenu]; [destructive] rows render in red (e.g. Delete). */
@androidx.compose.runtime.Immutable
data class MornyeSheetAction(
    val label: String,
    val icon: ImageVector,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
    val testTag: String? = null,
    val group: String? = null
)

@Composable
private fun MornyeActionHeader(
    title: String,
    subtitle: String?,
    artworkModel: Any?,
    onDismiss: () -> Unit
) {
    val tokens = LocalMornyeTokens.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        MornyeSquircleArtwork(model = artworkModel, modifier = Modifier.size(44.dp), radius = 10.dp)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MornyeTypography.rowTitle.copy(color = tokens.textPrimary),
                maxLines = 1
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MornyeTypography.rowSubtitle.copy(color = tokens.textSecondary),
                    maxLines = 1
                )
            }
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("mornye_action_sheet_close")
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Close",
                tint = tokens.textSecondary
            )
        }
    }
}

@Composable
private fun MornyeActionRowItems(actions: List<MornyeSheetAction>) {
    val tokens = LocalMornyeTokens.current
    var lastGroup: String? = null
    actions.forEachIndexed { index, action ->
        val group = action.group
        if (group != null && group != lastGroup) {
            if (lastGroup != null) Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = group.uppercase(),
                color = tokens.textTertiary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 4.dp)
            )
            lastGroup = group
        }
        val tint = when {
            action.destructive -> Color(0xFFFF5A52)
            !action.enabled -> tokens.textTertiary
            else -> tokens.textPrimary
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clickable(enabled = action.enabled) { action.onClick() }
                .then(if (action.testTag != null) Modifier.testTag(action.testTag) else Modifier)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                imageVector = action.icon,
                contentDescription = action.label,
                tint = tint,
                modifier = Modifier.size(21.dp)
            )
            Text(
                text = action.label,
                style = MornyeTypography.rowTitle.copy(color = tint, fontSize = 16.sp)
            )
        }
        if (index < actions.lastIndex && actions[index + 1].group == group) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(0.5.dp)
                    .background(tokens.dividerHairline)
            )
        }
    }
}

/**
 * Mornye frosted action sheet (§6.7.1): dark glass sheet with a mini track/album
 * header card followed by grouped actions with 20dp icons and hairline dividers.
 */
@Composable
fun MornyeActionSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    artworkModel: Any? = null,
    actions: List<MornyeSheetAction>
) {
    if (!visible) return
    val tokens = LocalMornyeTokens.current
    // Own window: an inline sheet is drawn in composition order and gets buried under
    // screen content (e.g. the library list), so host it in a Dialog layer.
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(modifier = modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .testTag("mornye_action_sheet_scrim")
                    .clickable(onClick = onDismiss)
            )
            MornyeGlassSurface(
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                color = tokens.glassSurfaceHigh,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp)
                ) {
                    MornyeActionHeader(
                        title = title,
                        subtitle = subtitle,
                        artworkModel = artworkModel,
                        onDismiss = onDismiss
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(tokens.glassSurfaceMedium)
                            .heightIn(max = 380.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 6.dp)
                    ) {
                        MornyeActionRowItems(actions)
                    }
                }
            }
        }
    }
}

private val MornyeMenuShape = RoundedCornerShape(24.dp)

/** Dark glass fill: a white sheen fading into a deep translucent base over the artwork tint. */
private val MornyeMenuGlassFill = Brush.verticalGradient(
    0f to Color.White.copy(alpha = 0.10f),
    0.55f to Color.Black.copy(alpha = 0.16f),
    1f to Color.Black.copy(alpha = 0.35f)
)

/** Resolves the [Window] hosting this Compose [Dialog] content, if any. */
private fun View.dialogWindow(): Window? {
    (this as? DialogWindowProvider)?.let { return it.window }
    var parent: ViewParent? = this.parent
    while (parent != null) {
        if (parent is DialogWindowProvider) return parent.window
        parent = parent.parent
    }
    return null
}

/**
 * Enables cross-window backdrop blur on Android 12+ so the popover reads as real glass;
 * older releases keep the translucent gradient fallback. Also drops the dialog dim and
 * parks the window at the bottom end, where the More-tools trigger lives.
 */
@Composable
private fun MenuBackdropBlur(radius: Dp = 24.dp) {
    val view = LocalView.current
    val radiusPx = with(LocalDensity.current) { radius.roundToPx() }
    DisposableEffect(view, radiusPx) {
        val window = view.dialogWindow()
        val canBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        window?.let {
            it.setDimAmount(0f)
            it.setGravity(Gravity.BOTTOM or Gravity.END)
            it.setBackgroundDrawableResource(android.R.color.transparent)
            if (canBlur) {
                it.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                it.setBackgroundBlurRadius(radiusPx)
            }
        }
        onDispose {
            if (window != null && canBlur) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            }
        }
    }
}

/**
 * Popover presentation of the Mornye action sheet: a frosted floating glass card
 * (real backdrop blur on Android 12+) dismissed by outside tap or back press.
 * Same rows, tags and hairline dividers as [MornyeActionSheet].
 */
@Composable
fun MornyeActionMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    artworkModel: Any? = null,
    actions: List<MornyeSheetAction>
) {
    if (!expanded) return
    val tokens = LocalMornyeTokens.current
    val isReducedMotion = LocalReducedMotion.current
    val enterProgress = remember { Animatable(if (isReducedMotion) 1f else 0f) }
    LaunchedEffect(isReducedMotion) {
        if (isReducedMotion) {
            enterProgress.snapTo(1f)
        } else {
            enterProgress.snapTo(0f)
            enterProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = MotionSpec.DurationStandard,
                    easing = MotionSpec.EasingEmphasized
                )
            )
        }
    }
    val liftPx = with(LocalDensity.current) { 12.dp.toPx() }
    val scaleOrigin = remember { TransformOrigin(pivotFractionX = 0.9f, pivotFractionY = 1f) }
    // Dark glass needs light text in every theme; the shared header and rows read these tokens.
    val menuTokens = remember(tokens) {
        tokens.copy(
            textPrimary = Color.White,
            textSecondary = Color.White.copy(alpha = 0.70f),
            textTertiary = Color.White.copy(alpha = 0.48f),
            dividerHairline = Color.White.copy(alpha = 0.10f)
        )
    }
    DropdownMenu(
        expanded = true,
        onDismissRequest = onDismiss,
        offset = DpOffset(x = 0.dp, y = 6.dp),
        shape = MornyeMenuShape,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        shadowElevation = 18.dp,
        modifier = modifier.widthIn(max = 340.dp)
    ) {
            CompositionLocalProvider(LocalMornyeTokens provides menuTokens) {
                // Enter-only tween: the host drops the menu from composition on dismiss,
                // so closing is the dialog window dismissal rather than an exit animation.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            val progress = enterProgress.value
                            alpha = progress
                            translationY = (1f - progress) * liftPx
                            val scale = 0.95f + 0.05f * progress
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = scaleOrigin
                        }
                        .drawWithCache {
                            val outline = MornyeMenuShape.createOutline(size, layoutDirection, this)
                            val edge = Brush.linearGradient(
                                colors = listOf(Color.White.copy(alpha = 0.16f), Color.Transparent),
                                start = Offset.Zero,
                                end = Offset(size.width, size.height)
                            )
                            val stroke = Stroke(width = 1.dp.toPx())
                            onDrawWithContent {
                                drawContent()
                                drawOutline(outline = outline, brush = edge, style = stroke)
                            }
                        }
                        .clip(MornyeMenuShape)
                ) {
                    if (artworkModel != null) {
                        MornyeSquircleArtwork(
                            model = artworkModel,
                            modifier = Modifier
                                .matchParentSize()
                                .graphicsLayer { alpha = 0.26f }
                                .blur(24.dp, BlurredEdgeTreatment.Unbounded),
                            radius = 24.dp
                        )
                    }
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(MornyeMenuGlassFill)
                    )
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            MornyeActionHeader(
                                title = title,
                                subtitle = subtitle,
                                artworkModel = artworkModel,
                                onDismiss = onDismiss
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .height(0.5.dp)
                                .background(menuTokens.dividerHairline)
                        )
                        // Bounded action list so the popover stays compact (~6 rows) and scrolls the rest.
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 300.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            MornyeActionRowItems(actions)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                }
            }
    }
}
