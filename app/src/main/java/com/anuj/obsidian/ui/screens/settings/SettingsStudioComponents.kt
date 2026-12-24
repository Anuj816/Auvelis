package com.anuj.obsidian.ui.screens.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.LocalGlassIntensity
import com.anuj.obsidian.ui.theme.glassAlphaFor
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.pressScale
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.components.ObsidianSwitch
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager

private val StudioSectionBannerShape = ObsidianShapes.Dp22
private val StudioSectionIconShape = ObsidianShapes.Dp14
private val StudioHeaderBadgeShape = ObsidianShapes.Dp8
private val StudioCardShape = ObsidianShapes.Dp20
private val StudioCardIconShape = ObsidianShapes.Dp12
private val StudioToggleRowShape = ObsidianShapes.Dp14
private val StudioRowBadgeShape = ObsidianShapes.Dp6
private val StudioQuickTileShape = ObsidianShapes.Dp18

@Composable
fun SettingsGroupLabel(
    text: String,
    accentColor: Color = ObsidianTheme.colors.primary,
    modifier: Modifier = Modifier
) {
    Text(
        text = text.uppercase(),
        color = ObsidianTheme.colors.textSecondary,
        fontFamily = ObsidianTheme.bodyFont,
        fontSize = DesignTokens.Type.caption,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = 0.8.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp)
            .semantics(mergeDescendants = true) { heading() }
    )
}

@Composable
fun SettingsQuickTile(
    title: String,
    statusText: String,
    icon: ImageVector,
    active: Boolean,
    accentColor: Color = ObsidianTheme.colors.primary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String? = null
) {
    val colors = ObsidianTheme.colors
    val colorScheme = MaterialTheme.colorScheme
    val isReducedMotion = DevicePerformanceManager.currentBudget.isReducedMotion
    val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor

    val containerColor by animateColorAsState(
        targetValue = if (active) {
            lerp(colorScheme.surfaceContainerHigh.copy(alpha = glassAlphaFor(DesignTokens.Alpha.glassStrong, LocalGlassIntensity.current)), accentColor, 0.14f)
        } else {
            colorScheme.surfaceContainerHigh.copy(alpha = glassAlphaFor(DesignTokens.Alpha.glassStrong, LocalGlassIntensity.current))
        },
        animationSpec = colorSpec,
        label = "quick_tile_bg_$title"
    )
    val borderColor by animateColorAsState(
        targetValue = if (active) accentColor.copy(alpha = 0.30f) else colorScheme.outlineVariant.copy(alpha = 0.35f),
        animationSpec = colorSpec,
        label = "quick_tile_border_$title"
    )
    val iconTint by animateColorAsState(
        targetValue = if (active) accentColor else colors.textSecondary,
        animationSpec = colorSpec,
        label = "quick_tile_icon_$title"
    )
    val dotColor by animateColorAsState(
        targetValue = if (active) accentColor else colorScheme.outlineVariant.copy(alpha = 0.55f),
        animationSpec = colorSpec,
        label = "quick_tile_dot_$title"
    )

    Surface(
        shape = StudioQuickTileShape,
        color = containerColor,
        border = BorderStroke(0.75.dp, borderColor),
        modifier = modifier
            .defaultMinSize(minHeight = 82.dp)
            .pressSpring(scaleDown = 0.96f, shape = StudioQuickTileShape)
            .clip(StudioQuickTileShape)
            .semantics(mergeDescendants = true) {
                stateDescription = if (active) "On, $statusText" else "Off, $statusText"
            }
            .clickable(role = Role.Switch, onClick = onClick)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = ObsidianShapes.Dp11,
                    color = if (active) accentColor.copy(alpha = 0.16f) else colorScheme.surfaceContainerHigh.copy(alpha = glassAlphaFor(DesignTokens.Alpha.glassStrong, LocalGlassIntensity.current)),
                    border = BorderStroke(
                        0.75.dp,
                        if (active) accentColor.copy(alpha = 0.30f) else colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = iconTint,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = title,
                    color = colors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = DesignTokens.Type.body,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = statusText,
                    color = if (active) accentColor else colors.textSecondary,
                    fontFamily = ObsidianTheme.bodyFont,
                    fontSize = DesignTokens.Type.caption,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun SettingsStudioSectionHeader(
    overline: String,
    title: String,
    subtitle: String? = null,
    icon: ImageVector,
    badgeText: String? = null,
    accentColor: Color = ObsidianTheme.colors.primary,
    modifier: Modifier = Modifier
) {
    val colors = ObsidianTheme.colors
    val colorScheme = MaterialTheme.colorScheme

    Surface(
        shape = StudioSectionBannerShape,
        color = colorScheme.surfaceContainerHigh.copy(alpha = glassAlphaFor(DesignTokens.Alpha.glassStrong, LocalGlassIntensity.current)),
        border = BorderStroke(0.75.dp, colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = StudioSectionIconShape,
                color = accentColor.copy(alpha = 0.14f),
                border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.30f)),
                modifier = Modifier.size(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = overline.uppercase(),
                        color = colors.textSecondary,
                        fontFamily = ObsidianTheme.bodyFont,
                        fontSize = DesignTokens.Type.caption,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.8.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!badgeText.isNullOrBlank()) {
                        Surface(
                            shape = StudioHeaderBadgeShape,
                            color = accentColor.copy(alpha = 0.14f),
                            border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.30f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(5.dp)
                                        .clip(CircleShape)
                                        .background(accentColor)
                                )
                                Text(
                                    text = badgeText,
                                    color = accentColor,
                                    fontFamily = ObsidianTheme.bodyFont,
                                    fontSize = DesignTokens.Type.micro,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                Text(
                    text = title,
                    color = colors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.25).sp,
                    modifier = Modifier.semantics { heading() }
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        color = colors.textSecondary,
                        fontFamily = ObsidianTheme.bodyFont,
                        fontSize = DesignTokens.Type.caption,
                        lineHeight = 16.sp
                    )
                }
            }
        }
    }
}

@Composable
fun SettingsStudioCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    icon: ImageVector? = null,
    accentColor: Color = ObsidianTheme.colors.primary,
    trailingHeaderContent: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = ObsidianTheme.colors
    val colorScheme = MaterialTheme.colorScheme

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = colorScheme.surfaceContainerHigh.copy(alpha = glassAlphaFor(DesignTokens.Alpha.glassStrong, LocalGlassIntensity.current))
        ),
        border = BorderStroke(0.75.dp, colorScheme.outlineVariant.copy(alpha = 0.35f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        shape = StudioCardShape
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (title != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (icon != null) {
                            Surface(
                                shape = StudioCardIconShape,
                                color = accentColor.copy(alpha = 0.14f),
                                border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.30f)),
                                modifier = Modifier.size(38.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = accentColor,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = title,
                                color = colors.textPrimary,
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = DesignTokens.Type.headline,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.2).sp,
                                modifier = Modifier.semantics { heading() }
                            )
                            if (!subtitle.isNullOrBlank()) {
                                Text(
                                    text = subtitle,
                                    color = colors.textSecondary,
                                    fontFamily = ObsidianTheme.bodyFont,
                                    fontSize = DesignTokens.Type.caption,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                    }
                    if (trailingHeaderContent != null) {
                        Spacer(modifier = Modifier.width(8.dp))
                        trailingHeaderContent()
                    }
                }
                HorizontalDivider(
                    thickness = 0.75.dp,
                    color = colorScheme.outlineVariant.copy(alpha = 0.35f)
                )
            }
            content()
        }
    }
}

@Composable
fun SettingsStudioToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    badge: String? = null,
    badgeHighlight: Boolean = false,
    switchTestTag: String? = null,
    modifier: Modifier = Modifier
) {
    val colors = ObsidianTheme.colors
    val colorScheme = MaterialTheme.colorScheme
    val isReducedMotion = DevicePerformanceManager.currentBudget.isReducedMotion
    val rowBgColor by animateColorAsState(
        targetValue = if (checked) {
            lerp(colorScheme.surfaceContainerHigh.copy(alpha = glassAlphaFor(DesignTokens.Alpha.glassStrong, LocalGlassIntensity.current)), colors.primary, 0.14f)
        } else {
            Color.Transparent
        },
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringColor,
        label = "studio_toggle_row_bg"
    )
    val rowBorderColor by animateColorAsState(
        targetValue = if (checked) colors.primary.copy(alpha = 0.30f) else colorScheme.outlineVariant.copy(alpha = 0.35f),
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringColor,
        label = "studio_toggle_row_border"
    )
    Surface(
        shape = StudioToggleRowShape,
        color = rowBgColor,
        border = BorderStroke(0.75.dp, rowBorderColor),
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .semantics(mergeDescendants = true) {
                stateDescription = if (checked) "On" else "Off"
            }
            .pressScale(
                scaleDown = 0.985f,
                shape = StudioToggleRowShape,
                onClick = { onCheckedChange(!checked) }
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xxs)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        fontFamily = ObsidianTheme.bodyFont,
                        fontSize = DesignTokens.Type.headline,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.15).sp,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!badge.isNullOrBlank()) {
                        val badgeFg = remember(colors.primary) { computeContrastOnColor(colors.primary) }
                        val badgeSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
                        val badgeBgColor by animateColorAsState(
                            targetValue = if (badgeHighlight || checked) colors.primary else colorScheme.surfaceContainerHigh.copy(alpha = glassAlphaFor(DesignTokens.Alpha.glassStrong, LocalGlassIntensity.current)),
                            animationSpec = badgeSpec,
                            label = "studio_toggle_badge_bg"
                        )
                        val badgeTextColor by animateColorAsState(
                            targetValue = if (badgeHighlight || checked) badgeFg else colors.textSecondary,
                            animationSpec = badgeSpec,
                            label = "studio_toggle_badge_fg"
                        )
                        Surface(
                            shape = StudioRowBadgeShape,
                            color = badgeBgColor
                        ) {
                            Text(
                                text = badge,
                                color = badgeTextColor,
                                fontFamily = ObsidianTheme.bodyFont,
                                fontSize = DesignTokens.Type.micro,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(
                    text = description,
                    color = colors.textSecondary,
                    fontSize = DesignTokens.Type.caption,
                    lineHeight = 16.sp
                )
            }

            ObsidianSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                activeColor = colors.primary,
                modifier = (if (switchTestTag != null) Modifier.testTag(switchTestTag) else Modifier)
                    .semantics { contentDescription = title }
            )
        }
    }
}
