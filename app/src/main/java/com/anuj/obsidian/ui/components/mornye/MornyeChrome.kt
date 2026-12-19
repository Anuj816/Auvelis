package com.anuj.obsidian.ui.components.mornye

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.MornyeTypography

/** One destination in [MornyeTabBar]. */
data class MornyeTabItem(val label: String, val icon: ImageVector)

/**
 * Mornye's scope/filter chip: glass pill, accent fill when selected.
 * Ported from MornyeFilterChip (16x12 padding, 18dp icon).
 */
@Composable
fun MornyeFilterChip(
    label: String,
    selected: Boolean,
    onTap: (() -> Unit)?,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tonal: Boolean = true
) {
    val tokens = LocalMornyeTokens.current
    MornyeGlass(
        modifier = modifier,
        level = MornyeGlassLevel.Chrome,
        shape = CircleShape,
        tint = when {
            !tonal -> Color.Transparent
            selected -> tokens.accent.copy(alpha = 0.12f)
            else -> tokens.controlFill
        },
        onClick = onTap
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = label,
                style = MornyeTypography.rowTitle,
                color = if (selected) tokens.accent else tokens.textPrimary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1
            )
        }
    }
}

/**
 * Floating glass tab bar with a sliding selection pill.
 * Ported from MornyeTabBar: capsule radius 32, 54dp items, 25dp icons.
 */
@Composable
fun MornyeTabBar(
    items: List<MornyeTabItem>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalMornyeTokens.current
    MornyeGlass(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        level = MornyeGlassLevel.Navigation,
        shape = MornyeSquircleShape(32.dp)
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 5.dp)
        ) {
            val itemWidth = maxWidth / items.size
            val offset by animateDpAsState(
                targetValue = itemWidth * selectedIndex,
                animationSpec = spring(dampingRatio = 0.84f, stiffness = 360f),
                label = "mornyeTabSelection"
            )
            Box(
                Modifier
                    // Draw-phase translation: animating layout offset would re-place the
                    // selection pill and its siblings on every frame.
                    .graphicsLayer { translationX = offset.toPx() }
                    .width(itemWidth)
                    .height(54.dp)
                    .clip(CircleShape)
                    .background(tokens.accent.copy(alpha = 0.14f))
            )
            Row(Modifier.fillMaxWidth()) {
                items.forEachIndexed { index, item ->
                    val selected = index == selectedIndex
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                            .pressSpring(scaleDown = 0.94f)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { onSelected(index) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = null,
                            modifier = Modifier.size(25.dp),
                            tint = if (selected) tokens.accent else tokens.textPrimary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = item.label,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) tokens.accent else tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/**
 * Glass search field matching Mornye's search pill (height 52, sheet radius).
 */
@Composable
fun MornyeSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    hintText: String,
    modifier: Modifier = Modifier,
    onSearch: (() -> Unit)? = null
) {
    val tokens = LocalMornyeTokens.current
    MornyeGlass(
        modifier = modifier.height(52.dp),
        level = MornyeGlassLevel.Chrome,
        shape = CircleShape
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Search,
                contentDescription = null,
                tint = tokens.textSecondary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(12.dp))
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                textStyle = MornyeTypography.rowTitle.copy(color = tokens.textPrimary),
                cursorBrush = SolidColor(tokens.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() }),
                decorationBox = { innerTextField ->
                    if (value.isEmpty()) {
                        Text(
                            text = hintText,
                            style = MornyeTypography.rowSubtitle,
                            color = tokens.textSecondary,
                            maxLines = 1
                        )
                    }
                    innerTextField()
                }
            )
            if (value.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onValueChange("") },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Clear",
                        tint = tokens.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

/** Section title above a [MornyeSettingsGroup]. */
@Composable
fun MornyeSettingsHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        modifier = modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp),
        style = MornyeTypography.rowSubtitle,
        fontWeight = FontWeight.SemiBold,
        color = LocalMornyeTokens.current.textSecondary
    )
}

/** Grouped glass card holding [MornyeSettingsRow]s. */
@Composable
fun MornyeSettingsGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    MornyeGlass(
        modifier = modifier.fillMaxWidth(),
        level = MornyeGlassLevel.Panel,
        shape = MornyeSquircleShape(LocalMornyeTokens.current.radiusCard)
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

/**
 * Settings/list row: 16 horizontal, 10 vertical, 12 icon gap, 18dp chevron,
 * hairline divider indented under the text. Ported from Mornye's form rows.
 */
@Composable
fun MornyeSettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
    showChevron: Boolean = false,
    showDivider: Boolean = true,
    onClick: (() -> Unit)? = null
) {
    val tokens = LocalMornyeTokens.current
    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onClick != null) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onClick
                        )
                    } else Modifier
                )
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tokens.accent,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MornyeTypography.rowTitle,
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MornyeTypography.rowSubtitle,
                        color = tokens.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(12.dp))
                trailing()
            }
            if (showChevron) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.Default.KeyboardArrowRight,
                    contentDescription = null,
                    tint = tokens.textTertiary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        if (showDivider) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = if (icon != null) 52.dp else 16.dp)
                    .height(0.5.dp)
                    .background(tokens.metadataDivider)
            )
        }
    }
}

/**
 * Mornye floating context menu: the anchored popup behind three-dot buttons,
 * drawn as a rounded glass panel with a lit hairline rim and a soft shadow
 * instead of Material's flat surface.
 * Ported from Mornye's mornye_context_menu.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun MornyeContextMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: androidx.compose.ui.unit.DpOffset = androidx.compose.ui.unit.DpOffset(0.dp, 6.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val tokens = LocalMornyeTokens.current
    androidx.compose.material3.DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        offset = offset,
        shape = MornyeSquircleShape(16.dp),
        containerColor = tokens.panelTint.copy(alpha = 0.97f),
        tonalElevation = 0.dp,
        shadowElevation = 12.dp,
        border = androidx.compose.foundation.BorderStroke(
            0.5.dp,
            tokens.glassHairlineTop
        )
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides tokens.textPrimary
        ) {
            androidx.compose.material3.ProvideTextStyle(
                value = MornyeTypography.rowTitle.copy(fontSize = 15.sp)
            ) {
                content()
            }
        }
    }
}
