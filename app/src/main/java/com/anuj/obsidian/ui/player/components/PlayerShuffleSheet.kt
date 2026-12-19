package com.anuj.obsidian.ui.player.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.ui.components.icon
import com.anuj.obsidian.ui.player.ShuffleMode
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.ui.components.mornye.MornyeDragHandle
import com.anuj.obsidian.ui.components.mornye.MornyeSurface
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

private data class SmartShuffleUiMeta(
    val mode: ShuffleMode,
    val title: String,
    val subtitle: String,
    val icon: ImageVector
)

private val SMART_SHUFFLE_META = listOf(
    SmartShuffleUiMeta(ShuffleMode.OFF, "Off (Sequential)", "Follow library and queue order strictly", Icons.AutoMirrored.Filled.QueueMusic),
    SmartShuffleUiMeta(ShuffleMode.SMART_SHUFFLE, "Smart Shuffle", "Priority-queue artist spacing avoids repeating artists in a short window", Icons.Default.AutoAwesome),
    SmartShuffleUiMeta(ShuffleMode.ALL, "Pure Random", "Even random distribution across all tracks", Icons.Default.Shuffle),
    SmartShuffleUiMeta(ShuffleMode.SMART_MIX, "Smart Mix", "Blend albums, artists and fresh tracks together", Icons.Default.AutoAwesome),
    SmartShuffleUiMeta(ShuffleMode.ENERGY_FLOW, "Energy Flow", "Smooth pacing & artist transitions without jarring jumps", Icons.Default.Waves),
    SmartShuffleUiMeta(ShuffleMode.GENRE_TRANSITIONS, "Genre Clusters", "Group coherent genres and transition naturally", Icons.Default.GraphicEq),
    SmartShuffleUiMeta(ShuffleMode.DISCOVERY, "Discovery First", "Prioritize unplayed gems & deep library cuts", Icons.Default.Explore),
    SmartShuffleUiMeta(ShuffleMode.RECENT_BIAS, "Familiar Favorites", "Surface recently enjoyed tracks first", Icons.Default.History)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerShuffleSheet(
    shuffleMode: AdvancedShuffleMode,
    dynamicPrimaryColor: Color,
    onSelectShuffleMode: (AdvancedShuffleMode) -> Unit,
    onDismiss: () -> Unit,
    smartShuffleMode: ShuffleMode = ShuffleMode.OFF,
    onSelectSmartShuffleMode: ((ShuffleMode) -> Unit)? = null
) {
    val appColors = ObsidianTheme.colors
    val onAccent = computeContrastOnColor(dynamicPrimaryColor)

    MornyeModalBottomSheet(shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            dragHandle = { MornyeDragHandle() },
            
        onDismissRequest = onDismiss,
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        contentColor = appColors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Smart Shuffle & Queue Mix",
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                color = appColors.textPrimary,
                modifier = Modifier.padding(vertical = 4.dp)
            )

            if (onSelectSmartShuffleMode != null) {
                Text(
                    text = "SMART MIX ALGORITHM",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = dynamicPrimaryColor,
                    modifier = Modifier.padding(top = 4.dp)
                )

                SMART_SHUFFLE_META.forEach { meta ->
                    val isSelected = smartShuffleMode == meta.mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .clip(ObsidianShapes.Dp14)
                            .obsidianMaterialSurface(
                                shape = ObsidianShapes.Dp14,
                                containerColor = appColors.surfaceCard,
                                elevated = isSelected,
                                accentTint = if (isSelected) dynamicPrimaryColor else null,
                                accentBlend = if (isSelected) 0.16f else 0f,
                                borderColor = if (isSelected) dynamicPrimaryColor.copy(alpha = 0.52f) else null
                            )
                            .clickable {
                                onSelectSmartShuffleMode(meta.mode)
                                onDismiss()
                            }
                            .testTag("smart_shuffle_option_${meta.mode.name.lowercase()}")
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        MornyeSurface(
                            shape = ObsidianShapes.Dp10,
                            color = if (isSelected) dynamicPrimaryColor else appColors.surfaceElevated,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = meta.icon,
                                    contentDescription = meta.title,
                                    tint = if (isSelected) onAccent else appColors.textSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = meta.title,
                                fontSize = 14.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                color = if (isSelected) dynamicPrimaryColor else appColors.textPrimary
                            )
                            Text(
                                text = meta.subtitle,
                                fontSize = 11.5.sp,
                                color = appColors.textSecondary
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Selected",
                                tint = dynamicPrimaryColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
            }

            Text(
                text = "CATEGORY SCOPE",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                color = appColors.textSecondary,
                modifier = Modifier.padding(top = 2.dp)
            )

            AdvancedShuffleMode.entries.forEach { mode ->
                val isSelected = shuffleMode == mode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                        .clip(ObsidianShapes.Dp14)
                        .obsidianMaterialSurface(
                            shape = ObsidianShapes.Dp14,
                            containerColor = appColors.surfaceCard,
                            elevated = isSelected,
                            accentTint = if (isSelected) dynamicPrimaryColor else null,
                            accentBlend = if (isSelected) 0.14f else 0f,
                            borderColor = if (isSelected) dynamicPrimaryColor.copy(alpha = 0.48f) else null
                        )
                        .clickable {
                            onSelectShuffleMode(mode)
                            onDismiss()
                        }
                        .testTag("advanced_shuffle_option_${mode.name.lowercase()}")
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = mode.icon(),
                        contentDescription = mode.title,
                        tint = if (isSelected) dynamicPrimaryColor else appColors.textPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = mode.title,
                            fontSize = 14.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) dynamicPrimaryColor else appColors.textPrimary
                        )
                        Text(
                            text = mode.description,
                            fontSize = 11.5.sp,
                            color = appColors.textSecondary
                        )
                    }
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Selected",
                            tint = dynamicPrimaryColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

