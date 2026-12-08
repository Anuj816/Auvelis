package com.anuj.obsidian.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.ui.theme.obsidianOutlineBorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DjStudioScreen(
    viewModel: ObsidianViewModel,
    onExit: () -> Unit
) {
    BackHandler { onExit() }

    val mixerState by ObsidianDjDeckEngine.mixerState.collectAsStateWithLifecycle()
    val allTracks by viewModel.tracks.collectAsStateWithLifecycle()
    val haptic = LocalHapticFeedback.current
    val colors = ObsidianTheme.colors

    var trackSelectorDeck by remember { mutableStateOf<String?>(null) }
    var trackSearchQuery by remember { mutableStateOf("") }

    val isSearchActive = trackSearchQuery.isNotBlank()
    val useAsyncTrackFilter = isSearchActive && allTracks.size > 150
    val syncFilteredTracks = remember(allTracks, trackSearchQuery, isSearchActive, useAsyncTrackFilter) {
        if (!isSearchActive) {
            allTracks
        } else if (useAsyncTrackFilter) {
            null
        } else {
            val q = trackSearchQuery.trim()
            allTracks.filter {
                it.title.contains(q, ignoreCase = true) ||
                    it.artist.contains(q, ignoreCase = true) ||
                    it.album.contains(q, ignoreCase = true)
            }
        }
    }
    var asyncFilteredTracks by remember { mutableStateOf(allTracks) }
    LaunchedEffect(allTracks, trackSearchQuery, useAsyncTrackFilter) {
        if (useAsyncTrackFilter) {
            val q = trackSearchQuery.trim()
            asyncFilteredTracks = withContext(Dispatchers.Default) {
                allTracks.filter {
                    it.title.contains(q, ignoreCase = true) ||
                        it.artist.contains(q, ignoreCase = true) ||
                        it.album.contains(q, ignoreCase = true)
                }
            }
        }
    }
    val filteredPickerTracks = syncFilteredTracks ?: asyncFilteredTracks

    LaunchedEffect(allTracks) {
        val firstTrack = allTracks.firstOrNull()
        if (firstTrack != null) {
            if (mixerState.deckA.track == null) {
                ObsidianDjDeckEngine.loadTrackToDeck("DECK_A", firstTrack)
            }
            if (mixerState.deckB.track == null && allTracks.size > 1) {
                ObsidianDjDeckEngine.loadTrackToDeck("DECK_B", allTracks[1])
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            ObsidianDjDeckEngine.pauseAllDecks()
        }
    }

    val deckAColor = colors.primary
    val deckBColor = if (colors.secondary != colors.primary) colors.secondary else Color(0xFFFF6E6E)
    val studioBgBrush = remember(colors.background, colors.surface) {
        Brush.verticalGradient(listOf(colors.background, colors.surface, colors.background))
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(studioBgBrush)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val isWideLayout = maxWidth >= 600.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top Studio Console Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onExit,
                    modifier = Modifier
                        .size(48.dp)
                        .obsidianMaterialSurface(CircleShape, elevated = true)
                        .testTag("dj_studio_back")
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Exit DJ Studio",
                        tint = colors.textPrimary
                    )
                }

                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, deckAColor.copy(alpha = 0.35f)),
                    tonalElevation = 2.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Tune,
                            contentDescription = null,
                            tint = deckAColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "PRO DJ STUDIO",
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 1.2.sp
                        )
                    }
                }

                Button(
                    onClick = {
                        haptic.safePerform(HapticFeedbackType.LongPress)
                        ObsidianDjDeckEngine.syncBpm()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (mixerState.isSyncActive) deckAColor else colors.surfaceElevated
                    ),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("dj_studio_sync_bpm")
                ) {
                    val syncFg = if (mixerState.isSyncActive) contrastOn(deckAColor) else deckAColor
                    Text("SYNC BPM", color = syncFg, fontWeight = FontWeight.Black, fontSize = 11.sp)
                }
            }

            if (isWideLayout) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        DjDeckCard(
                            deck = mixerState.deckA,
                            deckColor = deckAColor,
                            onSelectTrack = {
                                trackSearchQuery = ""
                                trackSelectorDeck = "DECK_A"
                            },
                            onTogglePlay = { ObsidianDjDeckEngine.togglePlayPause("DECK_A") },
                            onCue = { ObsidianDjDeckEngine.cueDeck("DECK_A") },
                            onRetry = { ObsidianDjDeckEngine.retryDeckLoad("DECK_A") },
                            onScratchDelta = { deltaMs -> ObsidianDjDeckEngine.scratchDeck("DECK_A", deltaMs) },
                            onSeekFraction = { frac -> ObsidianDjDeckEngine.seekToFraction("DECK_A", frac) },
                            onPitchChange = { ObsidianDjDeckEngine.setPitchPercent("DECK_A", it) },
                            onResetPitch = { ObsidianDjDeckEngine.resetPitch("DECK_A") },
                            onTogglePitchRange = { ObsidianDjDeckEngine.togglePitchRange("DECK_A") },
                            onToggleKeyLock = { ObsidianDjDeckEngine.toggleKeyLock("DECK_A") },
                            onTriggerCue = { ObsidianDjDeckEngine.triggerHotCue("DECK_A", it) },
                            onClearCue = { ObsidianDjDeckEngine.clearHotCue("DECK_A", it) },
                            onToggleLoop = { ObsidianDjDeckEngine.toggleLoop("DECK_A", it) },
                            onToggleKill = { ObsidianDjDeckEngine.toggleEqKill("DECK_A", it) },
                            onBandGainChange = { band, gain -> ObsidianDjDeckEngine.setBandGain("DECK_A", band, gain) },
                            onResetEq = { ObsidianDjDeckEngine.resetDeckEq("DECK_A") },
                            onVolumeChange = { ObsidianDjDeckEngine.setDeckVolume("DECK_A", it) },
                            onTrimChange = { ObsidianDjDeckEngine.setDeckTrim("DECK_A", it) }
                        )
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        DjDeckCard(
                            deck = mixerState.deckB,
                            deckColor = deckBColor,
                            onSelectTrack = {
                                trackSearchQuery = ""
                                trackSelectorDeck = "DECK_B"
                            },
                            onTogglePlay = { ObsidianDjDeckEngine.togglePlayPause("DECK_B") },
                            onCue = { ObsidianDjDeckEngine.cueDeck("DECK_B") },
                            onRetry = { ObsidianDjDeckEngine.retryDeckLoad("DECK_B") },
                            onScratchDelta = { deltaMs -> ObsidianDjDeckEngine.scratchDeck("DECK_B", deltaMs) },
                            onSeekFraction = { frac -> ObsidianDjDeckEngine.seekToFraction("DECK_B", frac) },
                            onPitchChange = { ObsidianDjDeckEngine.setPitchPercent("DECK_B", it) },
                            onResetPitch = { ObsidianDjDeckEngine.resetPitch("DECK_B") },
                            onTogglePitchRange = { ObsidianDjDeckEngine.togglePitchRange("DECK_B") },
                            onToggleKeyLock = { ObsidianDjDeckEngine.toggleKeyLock("DECK_B") },
                            onTriggerCue = { ObsidianDjDeckEngine.triggerHotCue("DECK_B", it) },
                            onClearCue = { ObsidianDjDeckEngine.clearHotCue("DECK_B", it) },
                            onToggleLoop = { ObsidianDjDeckEngine.toggleLoop("DECK_B", it) },
                            onToggleKill = { ObsidianDjDeckEngine.toggleEqKill("DECK_B", it) },
                            onBandGainChange = { band, gain -> ObsidianDjDeckEngine.setBandGain("DECK_B", band, gain) },
                            onResetEq = { ObsidianDjDeckEngine.resetDeckEq("DECK_B") },
                            onVolumeChange = { ObsidianDjDeckEngine.setDeckVolume("DECK_B", it) },
                            onTrimChange = { ObsidianDjDeckEngine.setDeckTrim("DECK_B", it) }
                        )
                    }
                }
                MixerConsoleCard(mixerState = mixerState, deckAColor = deckAColor, deckBColor = deckBColor)
            } else {
                // Full-width responsive phone layout: Deck A -> Master Mixer -> Deck B
                DjDeckCard(
                    deck = mixerState.deckA,
                    deckColor = deckAColor,
                    onSelectTrack = {
                        trackSearchQuery = ""
                        trackSelectorDeck = "DECK_A"
                    },
                    onTogglePlay = { ObsidianDjDeckEngine.togglePlayPause("DECK_A") },
                    onCue = { ObsidianDjDeckEngine.cueDeck("DECK_A") },
                    onRetry = { ObsidianDjDeckEngine.retryDeckLoad("DECK_A") },
                    onScratchDelta = { deltaMs -> ObsidianDjDeckEngine.scratchDeck("DECK_A", deltaMs) },
                    onSeekFraction = { frac -> ObsidianDjDeckEngine.seekToFraction("DECK_A", frac) },
                    onPitchChange = { ObsidianDjDeckEngine.setPitchPercent("DECK_A", it) },
                    onResetPitch = { ObsidianDjDeckEngine.resetPitch("DECK_A") },
                    onTogglePitchRange = { ObsidianDjDeckEngine.togglePitchRange("DECK_A") },
                    onToggleKeyLock = { ObsidianDjDeckEngine.toggleKeyLock("DECK_A") },
                    onTriggerCue = { ObsidianDjDeckEngine.triggerHotCue("DECK_A", it) },
                    onClearCue = { ObsidianDjDeckEngine.clearHotCue("DECK_A", it) },
                    onToggleLoop = { ObsidianDjDeckEngine.toggleLoop("DECK_A", it) },
                    onToggleKill = { ObsidianDjDeckEngine.toggleEqKill("DECK_A", it) },
                    onBandGainChange = { band, gain -> ObsidianDjDeckEngine.setBandGain("DECK_A", band, gain) },
                    onResetEq = { ObsidianDjDeckEngine.resetDeckEq("DECK_A") },
                    onVolumeChange = { ObsidianDjDeckEngine.setDeckVolume("DECK_A", it) },
                    onTrimChange = { ObsidianDjDeckEngine.setDeckTrim("DECK_A", it) }
                )

                MixerConsoleCard(mixerState = mixerState, deckAColor = deckAColor, deckBColor = deckBColor)

                DjDeckCard(
                    deck = mixerState.deckB,
                    deckColor = deckBColor,
                    onSelectTrack = {
                        trackSearchQuery = ""
                        trackSelectorDeck = "DECK_B"
                    },
                    onTogglePlay = { ObsidianDjDeckEngine.togglePlayPause("DECK_B") },
                    onCue = { ObsidianDjDeckEngine.cueDeck("DECK_B") },
                    onRetry = { ObsidianDjDeckEngine.retryDeckLoad("DECK_B") },
                    onScratchDelta = { deltaMs -> ObsidianDjDeckEngine.scratchDeck("DECK_B", deltaMs) },
                    onSeekFraction = { frac -> ObsidianDjDeckEngine.seekToFraction("DECK_B", frac) },
                    onPitchChange = { ObsidianDjDeckEngine.setPitchPercent("DECK_B", it) },
                    onResetPitch = { ObsidianDjDeckEngine.resetPitch("DECK_B") },
                    onTogglePitchRange = { ObsidianDjDeckEngine.togglePitchRange("DECK_B") },
                    onToggleKeyLock = { ObsidianDjDeckEngine.toggleKeyLock("DECK_B") },
                    onTriggerCue = { ObsidianDjDeckEngine.triggerHotCue("DECK_B", it) },
                    onClearCue = { ObsidianDjDeckEngine.clearHotCue("DECK_B", it) },
                    onToggleLoop = { ObsidianDjDeckEngine.toggleLoop("DECK_B", it) },
                    onToggleKill = { ObsidianDjDeckEngine.toggleEqKill("DECK_B", it) },
                    onBandGainChange = { band, gain -> ObsidianDjDeckEngine.setBandGain("DECK_B", band, gain) },
                    onResetEq = { ObsidianDjDeckEngine.resetDeckEq("DECK_B") },
                    onVolumeChange = { ObsidianDjDeckEngine.setDeckVolume("DECK_B", it) },
                    onTrimChange = { ObsidianDjDeckEngine.setDeckTrim("DECK_B", it) }
                )
            }

            Spacer(modifier = Modifier.height(36.dp))
        }

        // Track Picker Modal Sheet
        trackSelectorDeck?.let { targetDeck ->
            val targetAccent = if (targetDeck == "DECK_A") deckAColor else deckBColor
            ModalBottomSheet(
                onDismissRequest = { trackSelectorDeck = null },
                containerColor = colors.surface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 24.dp)
                ) {
                    Text(
                        text = "LOAD TRACK TO ${targetDeck.replace("_", " ")}",
                        color = targetAccent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = trackSearchQuery,
                        onValueChange = { trackSearchQuery = it },
                        placeholder = { Text("Search tracks, artists, albums...", color = colors.textMuted) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = colors.textSecondary) },
                        trailingIcon = {
                            if (trackSearchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { trackSearchQuery = "" },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear search", tint = colors.textSecondary)
                                }
                            }
                        },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = targetAccent,
                            unfocusedBorderColor = colors.surfaceBorder,
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dj_track_picker_search")
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    if (filteredPickerTracks.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No matching tracks available",
                                color = colors.textSecondary,
                                fontSize = 13.sp
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(
                                items = filteredPickerTracks,
                                key = { index, track ->
                                    if (track.id > 0L) "dj_pick_${track.id}_$index" else "dj_pick_${track.localFilePath.ifBlank { "${track.title}_${track.artist}" }}_$index"
                                },
                                contentType = { _, _ -> "dj_picker_track" }
                            ) { _, track ->
                                Surface(
                                    onClick = {
                                        ObsidianDjDeckEngine.loadTrackToDeck(targetDeck, track)
                                        trackSelectorDeck = null
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = obsidianOutlineBorder(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 52.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                            Text(
                                                text = track.title,
                                                color = colors.textPrimary,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 14.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = track.artist,
                                                color = colors.textSecondary,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            text = track.format.ifBlank { "FLAC" },
                                            color = targetAccent,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Black
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
