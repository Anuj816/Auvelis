package com.anuj.obsidian.ui.components.mornye

import android.os.Build
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.MornyeTypography
import com.anuj.obsidian.ui.animation.LocalReducedMotion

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

/**
 * Blurs only the content behind the popup's own window (API 31+). Applied from inside the
 * popup content so LocalView is the popup root, never the player surface.
 */
@Composable
private fun PopupWindowBlurBehind(radiusDp: Int) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    PopupWindowBlurBehindApi31(radiusDp)
}

@RequiresApi(Build.VERSION_CODES.S)
@Composable
private fun PopupWindowBlurBehindApi31(radiusDp: Int) {
    val view = LocalView.current
    DisposableEffect(view) {
        val windowView = view.rootView
        val params = windowView.layoutParams as? WindowManager.LayoutParams
        val windowManager = view.context.getSystemService(WindowManager::class.java)
        var applied = false
        if (params != null && windowManager != null) {
            val radiusPx = (radiusDp * view.resources.displayMetrics.density).toInt()
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            params.blurBehindRadius = radiusPx
            applied = runCatching { windowManager.updateViewLayout(windowView, params) }.isSuccess
        }
        onDispose {
            if (applied && params != null && windowManager != null) {
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                params.blurBehindRadius = 0
                runCatching { windowManager.updateViewLayout(windowView, params) }
            }
        }
    }
}

/**
 * Popover presentation of the Mornye action sheet: a frosted floating card anchored to
 * the parent layout's bottom edge (place it inside the trigger's Box), dismissed by
 * outside tap or back press. Same rows, tags and hairline dividers as [MornyeActionSheet].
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
    val tokens = LocalMornyeTokens.current
    val isReducedMotion = LocalReducedMotion.current
    val enterProgress = androidx.compose.runtime.remember {
        Animatable(if (isReducedMotion) 1f else 0f)
    }
    LaunchedEffect(expanded, isReducedMotion) {
        if (!expanded) {
            enterProgress.snapTo(if (isReducedMotion) 1f else 0f)
        } else if (isReducedMotion) {
            enterProgress.snapTo(1f)
        } else {
            enterProgress.snapTo(0f)
            enterProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.78f, stiffness = 300f)
            )
        }
    }
    // API 31+ blurs the player behind the popup, so the card can stay translucent.
    val containerAlpha = if (Build.VERSION.SDK_INT >= 31) 0.58f else 0.94f
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = modifier
            .width(300.dp)
            .graphicsLayer {
                val progress = enterProgress.value
                alpha = progress
                translationY = (1f - progress) * 14.dp.toPx()
                val scale = 0.94f + 0.06f * progress
                scaleX = scale
                scaleY = scale
            },
        offset = DpOffset(x = 0.dp, y = 6.dp),
        shape = RoundedCornerShape(30.dp),
        containerColor = tokens.canvasBase.copy(alpha = containerAlpha),
        tonalElevation = 0.dp,
        shadowElevation = 18.dp,
        border = BorderStroke(0.5.dp, tokens.glassHairlineTop.copy(alpha = 0.16f))
    ) {
        PopupWindowBlurBehind(radiusDp = 26)
        Box(modifier = Modifier.fillMaxWidth()) {
            if (artworkModel != null) {
                MornyeSquircleArtwork(
                    model = artworkModel,
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer { alpha = 0.32f }
                        .blur(26.dp, BlurredEdgeTreatment.Unbounded),
                    radius = 30.dp
                )
            }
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
                        .background(tokens.dividerHairline)
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    MornyeActionRowItems(actions)
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}
