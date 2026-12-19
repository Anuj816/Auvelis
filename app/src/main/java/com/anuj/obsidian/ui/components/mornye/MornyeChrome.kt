package com.anuj.obsidian.ui.components.mornye

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.material3.minimumInteractiveComponentSize
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.theme.MornyeMotion
import androidx.compose.runtime.Immutable

/** One destination in [MornyeTabBar]. */
@Immutable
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
            MornyeSelectionPill(
                slotWidth = maxWidth / items.size,
                selectedIndex = selectedIndex,
                modifier = Modifier.height(54.dp),
                color = tokens.accent.copy(alpha = 0.14f)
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

/**
 * One row inside [MornyeContextMenu], a drop-in for Material's
 * DropdownMenuItem with Mornye spacing (16/11), 12dp icon gap and the
 * Mornye text color instead of Material defaults.
 */
@Composable
fun MornyeContextMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true
) {
    val tokens = LocalMornyeTokens.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        leadingIcon?.invoke()
        Box(Modifier.weight(1f)) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalContentColor provides
                    if (enabled) tokens.textPrimary else tokens.textTertiary
            ) {
                text()
            }
        }
        trailingIcon?.invoke()
    }
}

/**
 * Mornye card: a glass container that is a drop-in for Material's Card.
 * Material's colors and elevation are accepted but not used; the shape,
 * modifier, border color and optional click are honored.
 */
@Composable
fun MornyeCard(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape? = null,
    colors: androidx.compose.material3.CardColors = androidx.compose.material3.CardDefaults.cardColors(),
    elevation: androidx.compose.material3.CardElevation = androidx.compose.material3.CardDefaults.cardElevation(),
    border: androidx.compose.foundation.BorderStroke? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val tokens = LocalMornyeTokens.current
    MornyeGlass(
        modifier = modifier,
        shape = shape ?: MornyeSquircleShape(tokens.radiusCard),
        outlineBrush = border?.brush,
        onClick = onClick
    ) {
        Column(content = content)
    }
}

/**
 * Mornye alert dialog: Material's dialog layout and semantics on the Mornye
 * glass container with a squircle sheet radius. Caller-supplied container
 * colors and shapes are accepted but replaced by the Mornye material.
 */
@Composable
fun MornyeAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: androidx.compose.ui.graphics.Shape? = null,
    containerColor: androidx.compose.ui.graphics.Color? = null,
    tonalElevation: androidx.compose.ui.unit.Dp = 0.dp,
    properties: androidx.compose.ui.window.DialogProperties = androidx.compose.ui.window.DialogProperties()
) {
    val tokens = LocalMornyeTokens.current
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        shape = MornyeSquircleShape(tokens.radiusSheet),
        containerColor = tokens.panelTint,
        tonalElevation = 0.dp,
        properties = properties
    )
}

/**
 * Mornye bottom sheet: Material's sheet behavior on the Mornye glass container
 * with a squircle top edge and the Mornye drag handle. Caller-supplied colors
 * and shapes win, so existing per-sheet styling is preserved.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun MornyeModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: androidx.compose.material3.SheetState =
        androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
    shape: androidx.compose.ui.graphics.Shape =
        androidx.compose.foundation.shape.RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    containerColor: Color = LocalMornyeTokens.current.panelTint,
    contentColor: Color = LocalMornyeTokens.current.textPrimary,
    dragHandle: (@Composable () -> Unit)? = { MornyeDragHandle() },
    scrimColor: Color = Color.Black.copy(alpha = 0.45f),
    content: @Composable ColumnScope.() -> Unit
) {
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        shape = shape,
        containerColor = containerColor,
        contentColor = contentColor,
        tonalElevation = 0.dp,
        scrimColor = scrimColor,
        dragHandle = dragHandle,
        content = content
    )
}

/**
 * Mornye text field: Material's OutlinedTextField behavior with the Mornye
 * glass container, accent focus border and Mornye text colors. Caller colors
 * are accepted but replaced; a caller shape is honored.
 */
@Composable
fun MornyeTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: androidx.compose.ui.text.TextStyle = androidx.compose.material3.LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    singleLine: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default,
    shape: androidx.compose.ui.graphics.Shape? = null,
    colors: androidx.compose.material3.TextFieldColors = androidx.compose.material3.OutlinedTextFieldDefaults.colors()
) {
    val tokens = LocalMornyeTokens.current
    androidx.compose.material3.OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle.copy(color = tokens.textPrimary),
        label = label,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        singleLine = singleLine,
        maxLines = maxLines,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        shape = shape ?: MornyeSquircleShape(tokens.radiusControl),
        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
            focusedTextColor = tokens.textPrimary,
            unfocusedTextColor = tokens.textPrimary,
            focusedBorderColor = tokens.accent,
            unfocusedBorderColor = tokens.glassHairlineTop,
            focusedContainerColor = tokens.glassSurfaceLow,
            unfocusedContainerColor = tokens.glassSurfaceLow,
            cursorColor = tokens.accent,
            focusedLabelColor = tokens.accent,
            unfocusedLabelColor = tokens.textSecondary,
            focusedPlaceholderColor = tokens.textTertiary,
            unfocusedPlaceholderColor = tokens.textTertiary,
            focusedLeadingIconColor = tokens.textSecondary,
            unfocusedLeadingIconColor = tokens.textSecondary,
            focusedTrailingIconColor = tokens.textSecondary,
            unfocusedTrailingIconColor = tokens.textSecondary
        )
    )
}

/**
 * Mornye slider: Material's drag/step behavior with the Mornye accent thumb
 * and track colors. Caller colors are accepted but replaced.
 */
@Composable
fun MornyeSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    colors: androidx.compose.material3.SliderColors = androidx.compose.material3.SliderDefaults.colors(),
    interactionSource: MutableInteractionSource? = null
) {
    val tokens = LocalMornyeTokens.current
    androidx.compose.material3.Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        colors = androidx.compose.material3.SliderDefaults.colors(
            thumbColor = tokens.accent,
            activeTrackColor = tokens.accent,
            inactiveTrackColor = tokens.glassSurfaceHigh,
            activeTickColor = Color.Transparent,
            inactiveTickColor = tokens.textTertiary,
            disabledThumbColor = tokens.textTertiary,
            disabledActiveTrackColor = tokens.textTertiary,
            disabledInactiveTrackColor = tokens.glassSurfaceMedium
        ),
        interactionSource = interactionSource ?: remember { MutableInteractionSource() }
    )
}

/**
 * Mornye outlined button: Material's button behavior on a glass pill with the
 * Mornye hairline rim. Caller colors are accepted but replaced; a caller
 * border keeps its color, and a caller shape is honored.
 */
@Composable
fun MornyeOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape? = null,
    colors: androidx.compose.material3.ButtonColors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(),
    border: androidx.compose.foundation.BorderStroke? = null,
    contentPadding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.material3.ButtonDefaults.ContentPadding,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    val tokens = LocalMornyeTokens.current
    androidx.compose.material3.OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = shape ?: MornyeSquircleShape(tokens.radiusControl),
        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
            contentColor = tokens.textPrimary
        ),
        border = border ?: androidx.compose.foundation.BorderStroke(0.5.dp, tokens.glassHairlineTop),
        contentPadding = contentPadding,
        content = content
    )
}

/**
 * Mornye filled tonal button: glass fill with Mornye text. Caller colors are
 * accepted but replaced; a caller shape and content padding are honored.
 */
@Composable
fun MornyeFilledTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape? = null,
    colors: androidx.compose.material3.ButtonColors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(),
    contentPadding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.material3.ButtonDefaults.ContentPadding,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    val tokens = LocalMornyeTokens.current
    androidx.compose.material3.FilledTonalButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = shape ?: MornyeSquircleShape(tokens.radiusControl),
        colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
            containerColor = tokens.glassSurfaceHigh,
            contentColor = tokens.textPrimary
        ),
        contentPadding = contentPadding,
        content = content
    )
}

/** Mornye text button: flat, no container, accent label color. */
@Composable
fun MornyeTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: androidx.compose.material3.ButtonColors = androidx.compose.material3.ButtonDefaults.textButtonColors(),
    contentPadding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.material3.ButtonDefaults.TextButtonContentPadding,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    val tokens = LocalMornyeTokens.current
    androidx.compose.material3.TextButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
            contentColor = tokens.accent
        ),
        contentPadding = contentPadding,
        content = content
    )
}

/**
 * Mornye filter chip: Material's chip behavior with the Mornye glass fill,
 * accent selection and hairline rim. Caller colors are accepted but replaced.
 */
@Composable
fun MornyeGlassFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    shape: androidx.compose.ui.graphics.Shape? = null,
    colors: androidx.compose.material3.SelectableChipColors = androidx.compose.material3.FilterChipDefaults.filterChipColors(),
    border: androidx.compose.foundation.BorderStroke? = null
) {
    val tokens = LocalMornyeTokens.current
    androidx.compose.material3.FilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = modifier,
        leadingIcon = leadingIcon,
        shape = shape ?: CircleShape,
        colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
            containerColor = tokens.glassSurfaceMedium,
            labelColor = tokens.textPrimary,
            iconColor = tokens.textSecondary,
            selectedContainerColor = tokens.accent.copy(alpha = 0.14f),
            selectedLabelColor = tokens.accent,
            selectedLeadingIconColor = tokens.accent
        ),
        border = border ?: androidx.compose.foundation.BorderStroke(0.5.dp, tokens.glassHairlineTop)
    )
}

/** Circular progress with the Mornye accent as its default color. */
@Composable
fun MornyeCircularProgress(
    modifier: Modifier = Modifier,
    color: Color = LocalMornyeTokens.current.accent,
    strokeWidth: androidx.compose.ui.unit.Dp = 3.dp,
    trackColor: Color = Color.Transparent,
    strokeCap: androidx.compose.ui.graphics.StrokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
    progress: (() -> Float)? = null
) {
    if (progress == null) {
        androidx.compose.material3.CircularProgressIndicator(
            modifier = modifier,
            color = color,
            strokeWidth = strokeWidth,
            trackColor = trackColor,
            strokeCap = strokeCap
        )
    } else {
        androidx.compose.material3.CircularProgressIndicator(
            progress = progress,
            modifier = modifier,
            color = color,
            strokeWidth = strokeWidth,
            trackColor = trackColor,
            strokeCap = strokeCap
        )
    }
}

/** Linear progress with the Mornye accent as its default color. */
@Composable
fun MornyeLinearProgress(
    modifier: Modifier = Modifier,
    color: Color = LocalMornyeTokens.current.accent,
    trackColor: Color = LocalMornyeTokens.current.glassSurfaceMedium,
    progress: (() -> Float)? = null
) {
    if (progress == null) {
        androidx.compose.material3.LinearProgressIndicator(
            modifier = modifier,
            color = color,
            trackColor = trackColor
        )
    } else {
        androidx.compose.material3.LinearProgressIndicator(
            progress = progress,
            modifier = modifier,
            color = color,
            trackColor = trackColor
        )
    }
}

/**
 * Mornye icon button: the same 48dp touch target as Material's, with the
 * Mornye press spring instead of a ripple and no container. Content color
 * still comes from the surrounding LocalContentColor.
 */
@Composable
fun MornyeIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val reduced = isObsidianReducedMotion()
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) MornyeMotion.pressScale else 1f,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = MornyeMotion.ButtonTapDamping,
            stiffness = MornyeMotion.ButtonTapStiffness
        ),
        label = "mornyeIconPress"
    )
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = androidx.compose.ui.semantics.Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/**
 * Mornye button: Material's button API on the Mornye glass container. The
 * caller's container color becomes the glass tint and its content color is
 * kept, so contrast is preserved while the rim and shape become Mornye's.
 */
@Composable
fun MornyeButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape? = null,
    colors: androidx.compose.material3.ButtonColors = androidx.compose.material3.ButtonDefaults.buttonColors(),
    elevation: androidx.compose.material3.ButtonElevation? = null,
    border: androidx.compose.foundation.BorderStroke? = null,
    contentPadding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.material3.ButtonDefaults.ContentPadding,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    val tokens = LocalMornyeTokens.current
    MornyeGlass(
        modifier = modifier.minimumInteractiveComponentSize(),
        shape = shape ?: MornyeSquircleShape(tokens.radiusControl),
        tint = if (enabled) tokens.accent.copy(alpha = 0.16f) else tokens.glassSurfaceMedium,
        outlineBrush = border?.brush,
        onClick = onClick,
        enabled = enabled,
        role = androidx.compose.ui.semantics.Role.Button
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides tokens.textPrimary
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(contentPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                content = content
            )
        }
    }
}

/**
 * Mornye surface: drop-in for Material's Surface. The caller's color becomes
 * the glass tint, its border the rim color and its content color is kept, so
 * nothing loses contrast. Minimum constraints propagate like Surface's.
 */
@Composable
fun MornyeSurface(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = androidx.compose.ui.graphics.RectangleShape,
    color: Color = LocalMornyeTokens.current.panelTint,
    contentColor: Color = androidx.compose.material3.LocalContentColor.current,
    tonalElevation: androidx.compose.ui.unit.Dp = 0.dp,
    shadowElevation: androidx.compose.ui.unit.Dp = 0.dp,
    border: androidx.compose.foundation.BorderStroke? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    MornyeGlass(
        modifier = modifier,
        shape = shape,
        tint = color,
        outlineBrush = border?.brush,
        onClick = onClick,
        enabled = enabled,
        role = if (onClick != null) androidx.compose.ui.semantics.Role.Button else null,
        propagateMinConstraints = true
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides contentColor
        ) {
            content()
        }
    }
}

/** Mornye bottom-sheet grabber: a short glass hairline centered above the sheet. */
@Composable
fun MornyeDragHandle(modifier: Modifier = Modifier) {
    val tokens = LocalMornyeTokens.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .width(36.dp)
                .height(5.dp)
                .clip(CircleShape)
                .background(tokens.glassHairlineTop)
        )
    }
}

/** Mornye hairline divider. */
@Composable
fun MornyeHorizontalDivider(
    modifier: Modifier = Modifier,
    thickness: androidx.compose.ui.unit.Dp = 0.5.dp,
    color: Color = LocalMornyeTokens.current.metadataDivider
) {
    androidx.compose.material3.HorizontalDivider(
        modifier = modifier,
        thickness = thickness,
        color = color
    )
}

/** Mornye elevated button: glass pill with the caller's colors as tint. */
@Composable
fun MornyeElevatedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape? = null,
    colors: androidx.compose.material3.ButtonColors = androidx.compose.material3.ButtonDefaults.elevatedButtonColors(),
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    val tokens = LocalMornyeTokens.current
    MornyeGlass(
        modifier = modifier.minimumInteractiveComponentSize(),
        shape = shape ?: MornyeSquircleShape(tokens.radiusControl),
        tint = if (enabled) tokens.accent.copy(alpha = 0.16f) else tokens.glassSurfaceMedium,
        onClick = onClick,
        enabled = enabled,
        role = androidx.compose.ui.semantics.Role.Button
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides tokens.textPrimary
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                content = content
            )
        }
    }
}

/** Mornye top app bar: Mornye glass chrome with Mornye content colors. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun MornyeTopAppBar(
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    colors: androidx.compose.material3.TopAppBarColors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(),
    scrollBehavior: androidx.compose.material3.TopAppBarScrollBehavior? = null
) {
    val tokens = LocalMornyeTokens.current
    androidx.compose.material3.TopAppBar(
        title = title,
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
            containerColor = tokens.panelTint,
            titleContentColor = tokens.textPrimary,
            navigationIconContentColor = tokens.textPrimary,
            actionIconContentColor = tokens.textPrimary
        ),
        scrollBehavior = scrollBehavior
    )
}

/** Mornye tab row: glass container with Mornye content colors. */
@Composable
fun MornyeTabRow(
    selectedTabIndex: Int,
    modifier: Modifier = Modifier,
    containerColor: Color = LocalMornyeTokens.current.panelTint,
    contentColor: Color = LocalMornyeTokens.current.accent,
    indicator: @Composable (tabPositions: List<androidx.compose.material3.TabPosition>) -> Unit = {},
    tabs: @Composable () -> Unit
) {
    androidx.compose.material3.TabRow(
        selectedTabIndex = selectedTabIndex,
        modifier = modifier,
        containerColor = containerColor,
        contentColor = contentColor,
        indicator = indicator,
        tabs = tabs
    )
}

/** Mornye tab: Mornye selected/unselected content colors. */
@Composable
fun MornyeTab(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    text: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null
) {
    val tokens = LocalMornyeTokens.current
    androidx.compose.material3.Tab(
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        text = text,
        icon = icon,
        selectedContentColor = tokens.textPrimary,
        unselectedContentColor = tokens.textSecondary
    )
}
