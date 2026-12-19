package com.anuj.obsidian.ui.components.mornye

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.MornyeTypography

/** One row in a [MornyeActionSheet]; [destructive] rows render in red (e.g. Delete). */
data class MornyeSheetAction(
    val label: String,
    val icon: ImageVector,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit
)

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
    val isReducedMotion = isObsidianReducedMotion()
    // Sheet reveal: scrim and glass fade in while the sheet springs up from the bottom edge.
    val reveal = remember { Animatable(if (isReducedMotion) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!isReducedMotion && reveal.value < 1f) {
            reveal.animateTo(1f, animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f))
        }
    }
    // Own window: an inline sheet is drawn in composition order and gets buried under
    // screen content (e.g. the library list), so host it in a Dialog layer.
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .graphicsLayer { alpha = reveal.value }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(onClick = onDismiss)
            )
            MornyeGlassSurface(
                shape = RoundedCornerShape(topStart = tokens.radiusSheet, topEnd = tokens.radiusSheet),
                color = tokens.glassSurfaceHigh,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .graphicsLayer { translationY = (1f - reveal.value) * size.height }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MornyeSquircleArtwork(model = artworkModel, modifier = Modifier.size(48.dp), radius = 10.dp)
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
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(tokens.glassSurfaceMedium)
                            .padding(vertical = 6.dp)
                    ) {
                        actions.forEachIndexed { index, action ->
                            val tint = when {
                                action.destructive -> Color(0xFFFF5A52)
                                !action.enabled -> tokens.textTertiary
                                else -> tokens.textPrimary
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = action.enabled) { action.onClick() }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Icon(
                                    imageVector = action.icon,
                                    contentDescription = action.label,
                                    tint = tint,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = action.label,
                                    style = MornyeTypography.rowTitle.copy(color = tint, fontSize = 15.sp)
                                )
                            }
                            if (index < actions.lastIndex) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 50.dp, end = 16.dp)
                                        .height(0.5.dp)
                                        .background(tokens.dividerHairline)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
