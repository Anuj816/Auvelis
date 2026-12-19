package com.anuj.obsidian.ui.components.mornye

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.MornyeTypography
import androidx.compose.runtime.Immutable

/**
 * Mornye library track row: 56dp artwork, two-line text, trailing slot and a
 * hairline divider indented under the text. Selection mode overlays a check.
 * Ported from Mornye's TrackCard.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MornyeTrackCard(
    title: String,
    artworkModel: Any?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    durationLabel: String? = null,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    showDivider: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val tokens = LocalMornyeTokens.current
    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { onClick?.invoke() },
                    onLongClick = onLongClick
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                MornyeSquircleArtwork(
                    model = artworkModel,
                    radius = tokens.radiusThumb,
                    modifier = Modifier.size(56.dp)
                )
                if (selectionMode) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .align(Alignment.BottomEnd)
                            .clip(CircleShape)
                            .background(if (selected) tokens.accent else tokens.glassSurfaceHigh),
                        contentAlignment = Alignment.Center
                    ) {
                        if (selected) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = "Selected",
                                tint = tokens.canvasBase,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MornyeTypography.rowTitle,
                        color = if (isCurrent) tokens.accent else tokens.textPrimary,
                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isPlaying) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            Icons.Default.GraphicEq,
                            contentDescription = "Playing",
                            tint = tokens.accent,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MornyeTypography.rowSubtitle,
                        color = tokens.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (durationLabel != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = durationLabel,
                    style = MornyeTypography.tabularDuration,
                    color = tokens.textTertiary
                )
            }
            if (trailing != null) {
                Spacer(Modifier.width(4.dp))
                trailing()
            }
        }
        if (showDivider) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 84.dp)
                    .height(0.5.dp)
                    .background(tokens.metadataDivider)
            )
        }
    }
}

/** One action in [MornyeSelectionBottomBar]. */
@Immutable
data class MornyeSelectionAction(
    val icon: ImageVector,
    val label: String,
    val enabled: Boolean = true,
    val onClick: () -> Unit
)

/**
 * Mornye selection bottom bar: glass bar with the selection count, a close
 * button and the actions available for the selected items.
 * Ported from Mornye's selection_bottom_bar.
 */
@Composable
fun MornyeSelectionBottomBar(
    count: Int,
    actions: List<MornyeSelectionAction>,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    titleSuffix: String = "selected"
) {
    val tokens = LocalMornyeTokens.current
    MornyeGlass(
        modifier = modifier.fillMaxWidth(),
        level = MornyeGlassLevel.Navigation,
        shape = MornyeSquircleShape(32.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            SelectionIconButton(Icons.Default.Close, "Close selection", onClick = onClose)
            Text(
                text = "$count $titleSuffix",
                style = MornyeTypography.rowTitle,
                color = tokens.textPrimary,
                maxLines = 1,
                modifier = Modifier.padding(start = 4.dp)
            )
            Spacer(Modifier.weight(1f))
            actions.forEach { action ->
                SelectionIconButton(
                    icon = action.icon,
                    label = action.label,
                    enabled = action.enabled,
                    onClick = action.onClick
                )
            }
        }
    }
}

@Composable
private fun SelectionIconButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val tokens = LocalMornyeTokens.current
    Box(
        modifier = Modifier
            .size(40.dp)
            .pressSpring(scaleDown = 0.9f, shape = CircleShape)
            .clip(CircleShape)
            .semantics { role = Role.Button }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) tokens.textPrimary else tokens.textTertiary,
            modifier = Modifier.size(22.dp)
        )
    }
}
