package com.anuj.obsidian.ui.screens.settings

import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.material3.MaterialTheme
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.QueueReturnMode
import com.anuj.obsidian.ui.AppTab
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.player.ShuffleMode
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.util.formatFixed
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val QueueInactivityOptions = listOf(0 to "Off", 30 to "30m", 60 to "60m", 120 to "2h")
private val QueueSmartShuffleOptions = listOf(
    ShuffleMode.OFF to "Off",
    ShuffleMode.SMART_SHUFFLE to "Smart Shuffle",
    ShuffleMode.ALL to "Random",
    ShuffleMode.SMART_MIX to "Smart Mix",
    ShuffleMode.ENERGY_FLOW to "Energy Flow",
    ShuffleMode.GENRE_TRANSITIONS to "Genre Flow",
    ShuffleMode.DISCOVERY to "Discovery",
    ShuffleMode.RECENT_BIAS to "Familiar"
)
private val QueueSleepMinuteOptions = listOf(15, 30, 45, 60, 90)
private val QueueCardShape14 = ObsidianShapes.Dp14
private val QueueCardShape13 = ObsidianShapes.Dp13
private val QueueChipShape12 = ObsidianShapes.Dp12
private val QueueButtonShape11 = ObsidianShapes.Dp11
private val QueueButtonShape10 = ObsidianShapes.Dp10
private val QueueBadgeShape8 = ObsidianShapes.Dp8

/**
 * Dedicated Offline Playback, Smart Shuffle, Queue & Hardware Automation settings section.
 * Consolidates all offline playback continuity, smart/category shuffle modes, queue return rules,
 * inactivity auto-pause, sleep timer, and headset/Bluetooth actions in one clean audiophile view.
 */
fun LazyListScope.settingsPlaybackQueueSection(
    settings: AppSettings,
    sleepTimerMinutes: Int?,
    viewModel: ObsidianViewModel
) {
    item(key = "settings_playback_queue_root") {
        val colors = ObsidianTheme.colors
        val context = LocalContext.current
        val queueCounts by remember(viewModel) {
            viewModel.playerState
                .map { Triple(it.queueEntries.size, it.upcomingEntries.size, it.autoplayMode) }
                .distinctUntilChanged()
        }.collectAsStateWithLifecycle(
            initialValue = viewModel.playerState.value.let {
                Triple(it.queueEntries.size, it.upcomingEntries.size, it.autoplayMode)
            }
        )
        val (explicitQueueCount, upcomingCount, activeAutoplayMode) = queueCounts

        val curSmartShuffle = remember(settings.smartShuffleMode) {
            ShuffleMode.entries.firstOrNull {
                it.name.equals(settings.smartShuffleMode, ignoreCase = true)
            } ?: ShuffleMode.OFF
        }
        val curAdvancedShuffle = remember(settings.advancedShuffleMode) {
            try {
                AdvancedShuffleMode.valueOf(settings.advancedShuffleMode)
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "SettingsPlaybackQueueSection.curAdvancedShuffle")
                AdvancedShuffleMode.SHUFFLE_OFF
            }
        }
        val curQueueReturn = remember(settings.queueReturnMode) {
            try {
                QueueReturnMode.valueOf(settings.queueReturnMode)
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "SettingsPlaybackQueueSection.curQueueReturn")
                QueueReturnMode.RETURN_TO_PREVIOUS
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SettingsStudioSectionHeader(
                overline = "OFFLINE PLAYBACK, SHUFFLE & QUEUE",
                title = "Playback, Shuffle & Queue",
                subtitle = "Offline engine continuity, Smart Mix & Category Shuffle, Queue return rules, Headset & Sleep Timer",
                icon = Icons.Default.Shuffle,
                badgeText = if (settings.offlineMode) "OFFLINE ENGINE" else curAdvancedShuffle.shortName.uppercase()
            )


            // 0. Player Controls Customization Card
            SettingsStudioCard(
                title = "Player Controls",
                subtitle = "Show, hide, reorder and resize player buttons — layout stays stable, hidden areas stay clear",
                icon = Icons.Default.Tune,
                accentColor = colors.secondary,
                trailingHeaderContent = {
                    Surface(
                        shape = androidx.compose.foundation.shape.CircleShape,
                        color = colors.primary.copy(alpha = 0.16f),
                        border = BorderStroke(0.75.dp, colors.primary.copy(alpha = 0.40f)),
                        modifier = Modifier.testTag("player_controls_wip_tag")
                    ) {
                        Text(
                            text = "WORK IN PROGRESS",
                            color = colors.primary,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                }
            ) {
                val playerPrefs = settings.playerControlPrefs
                // Slider drags drive local state only; persistence lands on
                // release — per-tick prefs writes + flow emits made dragging laggy.
                var pendingArtworkScale by remember(playerPrefs.artworkScale) { mutableFloatStateOf(playerPrefs.artworkScale) }
                var pendingLyricsTextScale by remember(playerPrefs.lyricsTextScale) { mutableFloatStateOf(playerPrefs.lyricsTextScale) }
                var pendingTransportScale by remember(playerPrefs.transportScale) { mutableFloatStateOf(playerPrefs.transportScale) }
                var pendingSeekbarScale by remember(playerPrefs.seekbarScale) { mutableFloatStateOf(playerPrefs.seekbarScale) }
                var pendingControlScale by remember(playerPrefs.controlScale) { mutableFloatStateOf(playerPrefs.controlScale) }
                Text(
                    text = "VISIBILITY",
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
                SettingsStudioToggleRow(
                    title = "Lyric Ticker",
                    description = "Live synced line under the artwork (reserved space stays clear when hidden)",
                    checked = playerPrefs.showLyricTicker,
                    onCheckedChange = { viewModel.updatePlayerControlPrefs { p -> p.copy(showLyricTicker = it) } },
                    switchTestTag = "switch_player_lyric_ticker"
                )
                SettingsStudioToggleRow(
                    title = "Audio Spec Pill",
                    description = "Format / sample-rate pill in the transport row",
                    checked = playerPrefs.showAudioSpecPill,
                    onCheckedChange = { viewModel.updatePlayerControlPrefs { p -> p.copy(showAudioSpecPill = it) } },
                    switchTestTag = "switch_player_audio_spec"
                )
                SettingsStudioToggleRow(
                    title = "Tools Strip (Landscape)",
                    description = "Quick tool buttons beside the landscape player",
                    checked = playerPrefs.showToolsStrip,
                    onCheckedChange = { viewModel.updatePlayerControlPrefs { p -> p.copy(showToolsStrip = it) } },
                    switchTestTag = "switch_player_tools_strip"
                )
                SettingsStudioToggleRow(
                    title = "Volume Row",
                    description = "Volume slider row under the transport controls",
                    checked = playerPrefs.showVolumeRow,
                    onCheckedChange = { viewModel.updatePlayerControlPrefs { p -> p.copy(showVolumeRow = it) } },
                    switchTestTag = "switch_player_volume_row"
                )
                SettingsStudioToggleRow(
                    title = "Output Footer",
                    description = "Output/DAC status footer at the very bottom of the player",
                    checked = playerPrefs.showOutputFooter,
                    onCheckedChange = { viewModel.updatePlayerControlPrefs { p -> p.copy(showOutputFooter = it) } },
                    switchTestTag = "switch_player_output_footer"
                )
                SettingsStudioToggleRow(
                    title = "Favorite Button",
                    description = "Heart button beside the track title (also in the ⋮ menu)",
                    checked = playerPrefs.showFavoriteButton,
                    onCheckedChange = { viewModel.updatePlayerControlPrefs { p -> p.copy(showFavoriteButton = it) } },
                    switchTestTag = "switch_player_favorite_button"
                )
                SettingsStudioToggleRow(
                    title = "Glass Menu Backdrop Blur",
                    description = "Blurred artwork behind the player ⋮ glass menu",
                    checked = playerPrefs.glassMenuBlur,
                    onCheckedChange = { viewModel.updatePlayerControlPrefs { p -> p.copy(glassMenuBlur = it) } },
                    switchTestTag = "switch_player_glass_menu_blur"
                )
                SettingsStudioToggleRow(
                    title = "Drag Controls Anywhere (Free Placement)",
                    description = "Drag any control \u2014 seekbar, transport, capsule, volume, footer, title row, lyric preview \u2014 to any position in portrait or landscape. Positions persist; turn off to lock the layout.",
                    checked = playerPrefs.editLayoutMode,
                    onCheckedChange = { viewModel.updatePlayerControlPrefs { p -> p.copy(editLayoutMode = it) } },
                    switchTestTag = "switch_player_edit_layout"
                )
                Surface(
                    shape = QueueCardShape13,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 76.dp, minHeight = 36.dp)
                        .clickable {
                            viewModel.updatePlayerControlPrefs { p ->
                                p.copy(
                                    seekbarOffsetX = 0f, seekbarOffsetY = 0f,
                                    transportOffsetX = 0f, transportOffsetY = 0f,
                                    capsuleOffsetX = 0f, capsuleOffsetY = 0f,
                                    volumeOffsetX = 0f, volumeOffsetY = 0f,
                                    footerOffsetX = 0f, footerOffsetY = 0f,
                                    metadataOffsetX = 0f, metadataOffsetY = 0f,
                                    tickerOffsetX = 0f, tickerOffsetY = 0f
                                )
                            }
                        }
                        .testTag("player_placement_reset")
                ) {
                    Text(
                        text = "Reset Placement",
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "ACTION CAPSULE ORDER",
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
                val capsuleLabels = mapOf("lyrics" to "Lyrics button", "dsp" to "DSP button", "queue" to "Queue button")
                playerPrefs.capsuleOrder.forEachIndexed { idx, id ->
                    key(id) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = capsuleLabels[id] ?: id,
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                val order = playerPrefs.capsuleOrder.toMutableList()
                                val target = idx - 1
                                if (target >= 0) {
                                    val item = order.removeAt(idx)
                                    order.add(target, item)
                                    viewModel.updatePlayerControlPrefs { p -> p.copy(capsuleOrder = order) }
                                }
                            },
                            enabled = idx > 0,
                            modifier = Modifier.testTag("player_capsule_up_$id")
                        ) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move up", tint = colors.textSecondary)
                        }
                        IconButton(
                            onClick = {
                                val order = playerPrefs.capsuleOrder.toMutableList()
                                val target = idx + 1
                                if (target < order.size) {
                                    val item = order.removeAt(idx)
                                    order.add(target, item)
                                    viewModel.updatePlayerControlPrefs { p -> p.copy(capsuleOrder = order) }
                                }
                            },
                            enabled = idx < playerPrefs.capsuleOrder.lastIndex,
                            modifier = Modifier.testTag("player_capsule_down_$id")
                        ) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move down", tint = colors.textSecondary)
                        }
                    }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "CAPSULE BUTTON SIZE",
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (sizeOption in listOf("compact", "standard", "large", "xlarge")) {
                        val selected = playerPrefs.capsuleButtonSize == sizeOption
                        Surface(
                            shape = QueueCardShape13,
                            color = if (selected) colors.primary.copy(alpha = 0.16f)
                            else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                            border = BorderStroke(
                                0.75.dp,
                                if (selected) colors.primary.copy(alpha = 0.30f)
                                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            ),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 76.dp, minHeight = 36.dp)
                                .clickable { viewModel.updatePlayerControlPrefs { p -> p.copy(capsuleButtonSize = sizeOption) } }
                                .testTag("player_capsule_size_$sizeOption")
                        ) {
                            Text(
                                text = sizeOption.replaceFirstChar { it.uppercase() },
                                color = if (selected) colors.primary else colors.textSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                fun pct(v: Float) = (v * 100).toInt()
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "SIZES \u2014 SHRINK OR GROW ANYTHING",
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
                Text(
                    text = "SIZES",
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.padding(top = 10.dp)
                )
                Text(
                    text = "Every player element scales live and stays usable at any size \u2014 hidden rows keep their reserved space so nothing jumps.",
                    color = colors.textSecondary,
                    fontSize = 11.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Artwork",
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${pct(pendingArtworkScale)}%",
                        color = colors.primary,
                        fontSize = 13.sp,
                        fontFamily = ObsidianTheme.monoFont,
                        fontWeight = FontWeight.Bold
                    )
                }
                Slider(
                    value = pendingArtworkScale,
                    onValueChange = { v -> pendingArtworkScale = v },
                    onValueChangeFinished = { viewModel.updatePlayerControlPrefs { p -> p.copy(artworkScale = pendingArtworkScale) } },
                    valueRange = 0.6f..1.4f,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.primary,
                        activeTrackColor = colors.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier.testTag("slider_player_artwork_scale")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Lyrics Text",
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${pct(pendingLyricsTextScale)}%",
                        color = colors.primary,
                        fontSize = 13.sp,
                        fontFamily = ObsidianTheme.monoFont,
                        fontWeight = FontWeight.Bold
                    )
                }
                Slider(
                    value = pendingLyricsTextScale,
                    onValueChange = { v -> pendingLyricsTextScale = v },
                    onValueChangeFinished = { viewModel.updatePlayerControlPrefs { p -> p.copy(lyricsTextScale = pendingLyricsTextScale) } },
                    valueRange = 0.7f..1.6f,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.primary,
                        activeTrackColor = colors.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier.testTag("slider_player_lyrics_scale")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Transport Buttons",
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${pct(pendingTransportScale)}%",
                        color = colors.primary,
                        fontSize = 13.sp,
                        fontFamily = ObsidianTheme.monoFont,
                        fontWeight = FontWeight.Bold
                    )
                }
                Slider(
                    value = pendingTransportScale,
                    onValueChange = { v -> pendingTransportScale = v },
                    onValueChangeFinished = { viewModel.updatePlayerControlPrefs { p -> p.copy(transportScale = pendingTransportScale) } },
                    valueRange = 0.7f..1.5f,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.primary,
                        activeTrackColor = colors.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier.testTag("slider_player_transport_scale")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Seekbar",
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${pct(pendingSeekbarScale)}%",
                        color = colors.primary,
                        fontSize = 13.sp,
                        fontFamily = ObsidianTheme.monoFont,
                        fontWeight = FontWeight.Bold
                    )
                }
                Slider(
                    value = pendingSeekbarScale,
                    onValueChange = { v -> pendingSeekbarScale = v },
                    onValueChangeFinished = { viewModel.updatePlayerControlPrefs { p -> p.copy(seekbarScale = pendingSeekbarScale) } },
                    valueRange = 0.6f..1.8f,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.primary,
                        activeTrackColor = colors.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier.testTag("slider_player_seekbar_scale")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Icon Buttons \u2014 Favorite / More / Queue",
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${pct(pendingControlScale)}%",
                        color = colors.primary,
                        fontSize = 13.sp,
                        fontFamily = ObsidianTheme.monoFont,
                        fontWeight = FontWeight.Bold
                    )
                }
                Slider(
                    value = pendingControlScale,
                    onValueChange = { v -> pendingControlScale = v },
                    onValueChangeFinished = { viewModel.updatePlayerControlPrefs { p -> p.copy(controlScale = pendingControlScale) } },
                    valueRange = 0.75f..1.4f,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.primary,
                        activeTrackColor = colors.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier.testTag("slider_player_control_scale")
                )
                Surface(
                    shape = QueueCardShape13,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 76.dp, minHeight = 36.dp)
                        .clickable {
                            viewModel.updatePlayerControlPrefs { p ->
                                p.copy(artworkScale = 1f, lyricsTextScale = 1f, transportScale = 1f, seekbarScale = 1f, controlScale = 1f)
                            }
                        }
                        .testTag("player_sizes_reset")
                ) {
                    Text(
                        text = "Reset Sizes",
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "BOTTOM CONTROLS ORDER (PORTRAIT PLAYER)",
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
                val bottomLabels = mapOf("seekbar" to "Seekbar", "transport" to "Transport buttons", "capsule" to "Capsule \u2014 Lyrics / DSP / Queue", "volume" to "Volume row", "footer" to "Output footer")
                playerPrefs.bottomChromeOrder.forEachIndexed { idx, id ->
                    key(id) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = bottomLabels[id] ?: id,
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                val order = playerPrefs.bottomChromeOrder.toMutableList()
                                val target = idx - 1
                                if (target >= 0) {
                                    val item = order.removeAt(idx)
                                    order.add(target, item)
                                    viewModel.updatePlayerControlPrefs { pp -> pp.copy(bottomChromeOrder = order) }
                                }
                            },
                            enabled = idx > 0,
                            modifier = Modifier.testTag("player_bottom_up_$id")
                        ) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move up", tint = colors.textSecondary)
                        }
                        IconButton(
                            onClick = {
                                val order = playerPrefs.bottomChromeOrder.toMutableList()
                                val target = idx + 1
                                if (target < order.size) {
                                    val item = order.removeAt(idx)
                                    order.add(target, item)
                                    viewModel.updatePlayerControlPrefs { pp -> pp.copy(bottomChromeOrder = order) }
                                }
                            },
                            enabled = idx < playerPrefs.bottomChromeOrder.lastIndex,
                            modifier = Modifier.testTag("player_bottom_down_$id")
                        ) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move down", tint = colors.textSecondary)
                        }
                    }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "TITLE ROW + LYRIC PREVIEW PLACEMENT",
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
                Text(
                    text = "Above Artwork docks the row at the top of the player; Below Artwork keeps it under the cover. The lyric preview is the karaoke ticker only \u2014 the opened lyrics view never changes.",
                    color = colors.textSecondary,
                    fontSize = 11.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (zoneOption in listOf("above", "below")) {
                        val selected = playerPrefs.metadataZone == zoneOption
                        Surface(
                            shape = QueueCardShape13,
                            color = if (selected) colors.primary.copy(alpha = 0.16f)
                            else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                            border = BorderStroke(
                                0.75.dp,
                                if (selected) colors.primary.copy(alpha = 0.30f)
                                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            ),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 76.dp, minHeight = 36.dp)
                                .clickable { viewModel.updatePlayerControlPrefs { pp -> pp.copy(metadataZone = zoneOption) } }
                                .testTag("player_metadata_zone_$zoneOption")
                        ) {
                            Text(
                                text = if (zoneOption == "above") "Title Row Above" else "Title Row Below",
                                color = if (selected) colors.primary else colors.textSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (zoneOption in listOf("above", "below")) {
                        val selected = playerPrefs.tickerZone == zoneOption
                        Surface(
                            shape = QueueCardShape13,
                            color = if (selected) colors.primary.copy(alpha = 0.16f)
                            else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                            border = BorderStroke(
                                0.75.dp,
                                if (selected) colors.primary.copy(alpha = 0.30f)
                                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            ),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 76.dp, minHeight = 36.dp)
                                .clickable { viewModel.updatePlayerControlPrefs { pp -> pp.copy(tickerZone = zoneOption) } }
                                .testTag("player_ticker_zone_$zoneOption")
                        ) {
                            Text(
                                text = if (zoneOption == "above") "Lyric Preview Above" else "Lyric Preview Below",
                                color = if (selected) colors.primary else colors.textSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                Text(
                    text = "TITLE ROW ACTIONS ORDER",
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
                val metadataLabels = mapOf("favorite" to "Favorite button", "more" to "More tools (⋮) button")
                playerPrefs.metadataOrder.forEachIndexed { idx, id ->
                    key(id) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = metadataLabels[id] ?: id,
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                val order = playerPrefs.metadataOrder.toMutableList()
                                val target = idx - 1
                                if (target >= 0) {
                                    val item = order.removeAt(idx)
                                    order.add(target, item)
                                    viewModel.updatePlayerControlPrefs { p -> p.copy(metadataOrder = order) }
                                }
                            },
                            enabled = idx > 0,
                            modifier = Modifier.testTag("player_meta_up_$id")
                        ) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move up", tint = colors.textSecondary)
                        }
                        IconButton(
                            onClick = {
                                val order = playerPrefs.metadataOrder.toMutableList()
                                val target = idx + 1
                                if (target < order.size) {
                                    val item = order.removeAt(idx)
                                    order.add(target, item)
                                    viewModel.updatePlayerControlPrefs { p -> p.copy(metadataOrder = order) }
                                }
                            },
                            enabled = idx < playerPrefs.metadataOrder.lastIndex,
                            modifier = Modifier.testTag("player_meta_down_$id")
                        ) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move down", tint = colors.textSecondary)
                        }
                    }
                    }
                }
            }

            // 1. Offline Playback & Continuity Card
            SettingsStudioCard(
                title = "Offline Playback & Continuity",
                subtitle = "Local-first playback engine, gapless buffering, crossfade & ReplayGain leveling",
                icon = Icons.Default.OfflinePin,
                accentColor = colors.primary
            ) {
                SettingsStudioToggleRow(
                    title = "Strict Offline Mode",
                    description = "Play exclusively from local storage and Room offline library with zero network requests",
                    checked = settings.offlineMode,
                    onCheckedChange = { viewModel.setOfflineMode(it) },
                    badge = if (settings.offlineMode) "OFFLINE ONLY" else "HYBRID",
                    badgeHighlight = settings.offlineMode,
                    switchTestTag = "switch_offline_mode"
                )

                SettingsStudioToggleRow(
                    title = "Auto-Resume on App Launch",
                    description = "Automatically resume last playback position when opening Auvelis (Off by default)",
                    checked = settings.autoplayOnLaunch,
                    onCheckedChange = { viewModel.setAutoplayOnLaunch(it) },
                    switchTestTag = "switch_autoplay_launch"
                )

                SettingsStudioToggleRow(
                    title = "Seamless Gapless Playback",
                    description = "Sample-accurate 0ms track transitions for continuous live albums, or smooth crossfade above 0s",
                    checked = settings.gaplessPlayback,
                    onCheckedChange = { viewModel.setGaplessPlayback(it) },
                    badge = if (settings.crossfadeDurationSec <= 0f) "0ms GAPLESS" else "${formatFixed(settings.crossfadeDurationSec, 1)}s FADE",
                    switchTestTag = "switch_gapless"
                )

                if (settings.gaplessPlayback) {
                    Surface(
                        shape = QueueCardShape14,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Transition Crossfade",
                                    color = colors.textSecondary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = if (settings.crossfadeDurationSec <= 0f) {
                                        "0.0s (Sample-Accurate Gapless)"
                                    } else {
                                        "${formatFixed(settings.crossfadeDurationSec, 1)}s"
                                    },
                                    color = if (settings.crossfadeDurationSec <= 0f) colors.primary else colors.goldAccent,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Slider(
                                value = settings.crossfadeDurationSec.coerceIn(0f, 12f),
                                onValueChange = { viewModel.setCrossfadeDuration(it) },
                                valueRange = 0f..12f,
                                steps = 23,
                                colors = SliderDefaults.colors(
                                    thumbColor = colors.primary,
                                    activeTrackColor = colors.primary,
                                    inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier.testTag("crossfade_duration_slider")
                            )
                        }
                    }
                }

                SettingsStudioToggleRow(
                    title = "Volume Normalization (ReplayGain)",
                    description = "Maintain consistent perceived loudness across albums, compilations & local FLAC/MP3 tracks",
                    checked = settings.volumeNormalizationEnabled,
                    onCheckedChange = { viewModel.setVolumeNormalizationEnabled(it) },
                    switchTestTag = "switch_replay_gain"
                )

                SettingsStudioToggleRow(
                    title = "Skip Silence",
                    description = "Automatically trim silent gaps inside tracks & podcasts using native PCM silence detection",
                    checked = settings.skipSilenceEnabled,
                    onCheckedChange = { viewModel.setSkipSilenceEnabled(it) },
                    badge = if (settings.skipSilenceEnabled) "ACTIVE" else "OFF",
                    badgeHighlight = settings.skipSilenceEnabled,
                    switchTestTag = "switch_skip_silence"
                )

                // End-of-List Autoplay / Repeat Policy
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Repeat,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "END-OF-LIST PLAYBACK POLICY",
                            color = colors.primary,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AutoplayMode.entries.forEach { mode ->
                            val isSel = activeAutoplayMode == mode
                            Surface(
                                shape = ObsidianShapes.Dp12,
                                color = if (isSel) colors.primary else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                border = BorderStroke(0.75.dp, if (isSel) colors.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(ObsidianShapes.Dp12)
                                    .clickable { viewModel.setAutoplayMode(mode) }
                                    .testTag("settings_autoplay_${mode.name.lowercase()}")
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = mode.title,
                                        color = if (isSel) computeContrastOnColor(colors.primary) else colors.textPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                // Inactivity Auto-Pause Guard
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Timer,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "INACTIVITY AUTO-PAUSE TIMEOUT",
                            color = colors.primary,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QueueInactivityOptions.forEach { (mins, label) ->
                            val isSel = settings.inactivityTimeoutMinutes == mins
                            Surface(
                                shape = QueueChipShape12,
                                color = if (isSel) colors.primary else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                border = BorderStroke(0.75.dp, if (isSel) colors.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(QueueChipShape12)
                                    .clickable { viewModel.setInactivityTimeoutMinutes(mins) }
                                    .testTag("settings_inactivity_$mins")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = label,
                                        color = if (isSel) computeContrastOnColor(colors.primary) else colors.textPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. Smart Mix & Category Shuffle Engine Card
            SettingsStudioCard(
                title = "Shuffle Engine & Smart Mix",
                subtitle = "Zero-repeat shuffle bag, artist separation, energy/genre flow & category traversal",
                icon = Icons.Default.Shuffle,
                accentColor = colors.secondary,
                trailingHeaderContent = {
                    OutlinedButton(
                        onClick = {
                            viewModel.reshuffle()
                            Toast.makeText(context, "Active list reshuffled", Toast.LENGTH_SHORT).show()
                        },
                        shape = ObsidianShapes.Dp10,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("settings_reshuffle_now_btn")
                    ) {
                        Text("Reshuffle", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "SMART MIX ALGORITHM",
                        color = colors.primary,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QueueSmartShuffleOptions.forEach { (algo, label) ->
                            val isSel = curSmartShuffle == algo
                            Surface(
                                shape = QueueChipShape12,
                                color = if (isSel) colors.primary else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                border = BorderStroke(0.75.dp, if (isSel) colors.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(QueueChipShape12)
                                    .clickable { viewModel.setSmartShuffleMode(algo) }
                                    .testTag("settings_smart_shuffle_${algo.name.lowercase()}")
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = label,
                                        color = if (isSel) computeContrastOnColor(colors.primary) else colors.textPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = "CATEGORY SHUFFLE SCOPE",
                        color = colors.primary,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdvancedShuffleMode.entries.forEach { mode ->
                            val isSelected = curAdvancedShuffle == mode
                            Surface(
                                shape = QueueCardShape13,
                                color = if (isSelected) colors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                border = BorderStroke(
                                    0.75.dp,
                                    if (isSelected) colors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 54.dp)
                                    .clip(QueueCardShape13)
                                    .clickable { viewModel.setAdvancedShuffleMode(mode) }
                                    .testTag("settings_adv_shuffle_${mode.name.lowercase()}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = mode.title,
                                            color = if (isSelected) colors.primary else colors.textPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold
                                        )
                                        Text(
                                            text = mode.description,
                                            color = colors.textSecondary,
                                            fontSize = 11.5.sp
                                        )
                                    }
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = colors.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. Explicit Queue Engine & Return Policy Card
            SettingsStudioCard(
                title = "Queue Engine & Completion Behavior",
                subtitle = "FIFO priority queue, undoable edits & seamless return to albums or folders",
                icon = Icons.AutoMirrored.Filled.QueueMusic,
                accentColor = colors.primary,
                trailingHeaderContent = {
                    Surface(
                        shape = ObsidianShapes.Dp8,
                        color = colors.primary.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "$explicitQueueCount QUEUED",
                            color = colors.primary,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            ) {
                // Live Queue Control Strip
                Surface(
                    shape = ObsidianShapes.Dp14,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Explicit Queue: $explicitQueueCount  ·  Up Next: $upcomingCount",
                                color = colors.textPrimary,
                                fontFamily = ObsidianTheme.monoFont,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { viewModel.setTab(AppTab.QUEUE) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.primary,
                                    contentColor = computeContrastOnColor(colors.primary)
                                ),
                                shape = ObsidianShapes.Dp11,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("settings_open_queue_btn")
                            ) {
                                Icon(Icons.Default.PlayCircleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Open Queue", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = {
                                    viewModel.shuffleExplicitQueue()
                                    Toast.makeText(context, "Explicit queue shuffled", Toast.LENGTH_SHORT).show()
                                },
                                enabled = explicitQueueCount > 1,
                                shape = ObsidianShapes.Dp11,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("settings_shuffle_queue_btn")
                            ) {
                                Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Shuffle", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = {
                                    viewModel.clearQueue()
                                    Toast.makeText(context, "Queue cleared", Toast.LENGTH_SHORT).show()
                                },
                                enabled = explicitQueueCount > 0,
                                shape = ObsidianShapes.Dp11,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("settings_clear_queue_btn")
                            ) {
                                Icon(Icons.Default.ClearAll, contentDescription = "Clear queue", modifier = Modifier.size(16.dp))
                            }
                        }
                        if (explicitQueueCount > 1) {
                            OutlinedButton(
                                onClick = {
                                    val removed = viewModel.removeDuplicateQueueTracks()
                                    val msg = if (removed > 0) "Removed $removed duplicate track${if (removed == 1) "" else "s"}" else "No duplicate tracks in queue"
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                },
                                shape = ObsidianShapes.Dp11,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("settings_dedup_queue_btn")
                            ) {
                                Text("Remove Duplicate Queue Tracks", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                Text(
                    text = "WHEN QUEUE FINISHES",
                    color = colors.primary,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    QueueReturnMode.entries.forEach { qMode ->
                        val isSelected = curQueueReturn == qMode
                        Surface(
                            shape = ObsidianShapes.Dp13,
                            color = if (isSelected) colors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                            border = BorderStroke(
                                0.75.dp,
                                if (isSelected) colors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 54.dp)
                                .clip(ObsidianShapes.Dp13)
                                .clickable { viewModel.setQueueReturnMode(qMode) }
                                .testTag("settings_queue_return_${qMode.name.lowercase()}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = qMode.title,
                                        color = if (isSelected) colors.primary else colors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold
                                    )
                                    Text(
                                        text = qMode.description,
                                        color = colors.textSecondary,
                                        fontSize = 11.5.sp
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = colors.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4. Headset & Bluetooth Auto-Actions Card
            SettingsStudioCard(
                title = "Headset & Bluetooth Triggers",
                subtitle = "Automatic playback resume on connect & smooth fade-out on unplug",
                icon = Icons.Default.Headphones
            ) {
                SettingsStudioToggleRow(
                    title = "Auto-Resume on Connect",
                    description = "Automatically resume playback when wired headphones or Bluetooth audio connects",
                    checked = settings.headsetAutoresume,
                    onCheckedChange = {
                        viewModel.setHeadsetActions(
                            autoresume = it,
                            fadeOut = settings.headsetFadeOutOnDisconnect,
                            fadeOutDurSec = settings.headsetFadeOutDurationSec
                        )
                    }
                )

                SettingsStudioToggleRow(
                    title = "Fade-Out on Disconnect",
                    description = "Smoothly fade volume down when headphones unplug or Bluetooth drops",
                    checked = settings.headsetFadeOutOnDisconnect,
                    onCheckedChange = {
                        viewModel.setHeadsetActions(
                            autoresume = settings.headsetAutoresume,
                            fadeOut = it,
                            fadeOutDurSec = settings.headsetFadeOutDurationSec
                        )
                    },
                    badge = if (settings.headsetFadeOutOnDisconnect) "ON" else "OFF"
                )

                if (settings.headsetFadeOutOnDisconnect) {
                    Surface(
                        shape = ObsidianShapes.Dp14,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Fade-Out Duration",
                                    color = colors.textSecondary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "${formatFixed(settings.headsetFadeOutDurationSec, 1)}s",
                                    color = colors.primary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Slider(
                                value = settings.headsetFadeOutDurationSec.let {
                                    if (it.isFinite()) it.coerceIn(0.5f, 5.0f) else 1.5f
                                },
                                onValueChange = {
                                    viewModel.setHeadsetActions(
                                        autoresume = settings.headsetAutoresume,
                                        fadeOut = true,
                                        fadeOutDurSec = it
                                    )
                                },
                                valueRange = 0.5f..5.0f,
                                steps = 8,
                                colors = SliderDefaults.colors(
                                    thumbColor = colors.primary,
                                    activeTrackColor = colors.primary,
                                    inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                )
                            )
                        }
                    }
                }
            }

            // 5. Audiophile Sleep Timer Card
            val isSleepActive = (sleepTimerMinutes ?: 0) > 0
            SettingsStudioCard(
                title = "Audiophile Sleep Timer",
                subtitle = if (isSleepActive) {
                    "Active: Stops playback in ${sleepTimerMinutes ?: 0} min with exponential fade-out"
                } else {
                    "Smooth exponential fade-out before pausing playback"
                },
                icon = Icons.Default.Bedtime,
                accentColor = if (isSleepActive) colors.goldAccent else colors.primary,
                trailingHeaderContent = if (isSleepActive) {
                    {
                        Button(
                            onClick = { viewModel.cancelSleepTimer() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                contentColor = colors.textPrimary
                            ),
                            shape = ObsidianShapes.Dp10,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Cancel", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                } else null
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QueueSleepMinuteOptions.forEach { mins ->
                        val isSel = sleepTimerMinutes == mins
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(QueueChipShape12)
                                .clickable { viewModel.startSleepTimer(mins) },
                            shape = QueueChipShape12,
                            color = if (isSel) colors.primary else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                            border = BorderStroke(
                                0.75.dp,
                                if (isSel) colors.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            )
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "${mins}m",
                                    color = if (isSel) computeContrastOnColor(colors.primary) else colors.textPrimary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            // 6. Discovery & Personalisation Reset Card
            var showResetPersonalizationDialog by remember { mutableStateOf(false) }
            SettingsStudioCard(
                title = "Discovery & Personalisation",
                subtitle = "On-device taste learning for Discover for You, Daily Mixes, Song Radio & Hidden Gems",
                icon = Icons.Default.Refresh,
                accentColor = colors.secondary
            ) {
                Text(
                    text = "Personalisation stays strictly local on your device. Resetting clears learned taste weights, exploration tuning, and \"Not interested\" filters without deleting your downloaded music or listening history.",
                    color = colors.textSecondary,
                    fontSize = 11.5.sp
                )
                OutlinedButton(
                    onClick = { showResetPersonalizationDialog = true },
                    shape = ObsidianShapes.Dp12,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("settings_reset_personalization_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Reset Personalisation",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (showResetPersonalizationDialog) {
                AlertDialog(
                    onDismissRequest = { showResetPersonalizationDialog = false },
                    title = { Text("Reset Personalisation?") },
                    text = {
                        Text(
                            "This clears learned recommendation taste bias, adaptive exploration balance, and \"Not interested\" filters. Your downloaded music library, playlists, and listening history will NOT be deleted."
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                showResetPersonalizationDialog = false
                                viewModel.resetPersonalization()
                            },
                            modifier = Modifier.testTag("settings_reset_personalization_confirm_btn")
                        ) {
                            Text("Reset")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showResetPersonalizationDialog = false }) {
                            Text("Cancel")
                        }
                    }
                )
            }
        }
    }
}
