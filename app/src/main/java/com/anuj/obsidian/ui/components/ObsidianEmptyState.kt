package com.anuj.obsidian.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeSurface

/**
 * Tasteful empty state with refined surface depth and gentle entrance motion.
 */
@Composable
fun ObsidianEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    actionIcon: ImageVector? = null,
    onActionClick: (() -> Unit)? = null
) {
    val appColors = ObsidianTheme.colors
    val isReducedMotion = isObsidianReducedMotion()

    var isVisible by remember { mutableStateOf(isReducedMotion) }
    LaunchedEffect(isReducedMotion) {
        isVisible = true
    }

    val cardAlphaState = if (isReducedMotion) {
        remember { mutableFloatStateOf(1f) }
    } else {
        animateFloatAsState(
            targetValue = if (isVisible) 1f else 0f,
            animationSpec = MotionSpec.TweenStandard,
            label = "empty_state_card_alpha"
        )
    }
    val cardScaleState = if (isReducedMotion) {
        remember { mutableFloatStateOf(1f) }
    } else {
        animateFloatAsState(
            targetValue = if (isVisible) 1f else 0.94f,
            animationSpec = MotionSpec.SpringSmooth,
            label = "empty_state_card_scale"
        )
    }
    val floatOffsetState = if (isReducedMotion) {
        remember { mutableFloatStateOf(0f) }
    } else {
        animateFloatAsState(
            targetValue = if (isVisible) 0f else 18f,
            animationSpec = MotionSpec.SpringSmooth,
            label = "empty_state_float"
        )
    }
    val iconScaleState = if (isReducedMotion) {
        remember { mutableFloatStateOf(1f) }
    } else {
        animateFloatAsState(
            targetValue = if (isVisible) 1f else 0.6f,
            animationSpec = MotionSpec.SpringBouncy,
            label = "empty_state_scale"
        )
    }
    val glowAlphaState = if (isReducedMotion) {
        remember { mutableFloatStateOf(0.2f) }
    } else {
        animateFloatAsState(
            targetValue = if (isVisible) 0.2f else 0f,
            animationSpec = MotionSpec.TweenStandard,
            label = "empty_state_glow"
        )
    }
    val glowBrush = remember(appColors.primary) {
        Brush.radialGradient(
            listOf(
                appColors.primary.copy(alpha = 0.24f),
                Color.Transparent
            )
        )
    }
    val iconPlateBorder = remember(appColors.primary) {
        BorderStroke(1.dp, appColors.primary.copy(alpha = 0.34f))
    }

    Surface(
        shape = ObsidianShapes.Dp24,
        color = Color.Transparent,
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = cardAlphaState.value
                scaleX = cardScaleState.value
                scaleY = cardScaleState.value
            }
            .obsidianMaterialSurface(
                shape = ObsidianShapes.Dp24,
                containerColor = appColors.surfaceCard,
                elevated = true,
                accentTint = appColors.primary,
                accentBlend = 0.04f
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .graphicsLayer {
                        translationY = floatOffsetState.value
                        scaleX = iconScaleState.value
                        scaleY = iconScaleState.value
                    }
            ) {
                if (!isReducedMotion) {
                    Box(
                        modifier = Modifier
                            .size(92.dp)
                            .graphicsLayer {
                                alpha = glowAlphaState.value * 5f
                            }
                            .clip(CircleShape)
                            .background(glowBrush)
                    )
                }

                MornyeSurface(
                    shape = CircleShape,
                    color = appColors.primary.copy(alpha = 0.14f),
                    border = iconPlateBorder,
                    modifier = Modifier.size(66.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = title,
                color = appColors.textPrimary,
                fontFamily = ObsidianTheme.displayFont,
                fontSize = 17.5.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                letterSpacing = (-0.25).sp
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = subtitle,
                color = appColors.textSecondary,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 8.dp)
            )

            if (actionLabel != null && onActionClick != null) {
                Spacer(modifier = Modifier.height(20.dp))
                MornyeButton(
                    onClick = onActionClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.primary,
                        contentColor = appColors.onPrimary
                    ),
                    shape = ObsidianShapes.Dp14,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .pressSpring(
                            scaleDown = 0.94f,
                            shape = ObsidianShapes.Dp14
                        )
                ) {
                    if (actionIcon != null) {
                        Icon(
                            imageVector = actionIcon,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(7.dp))
                    }
                    Text(
                        text = actionLabel,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp
                    )
                }
            }
        }
    }
}
