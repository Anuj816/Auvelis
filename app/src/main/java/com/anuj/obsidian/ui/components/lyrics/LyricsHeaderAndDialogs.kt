package com.anuj.obsidian.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.data.remote.lyrics.LyricsLanguageOption
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.components.mornye.MornyeSquircleArtwork
import com.anuj.obsidian.util.TrackQualityClassifier

@Composable
internal fun LyricsCustomSearchDialog(
    searchTitleInput: String,
    searchArtistInput: String,
    onTitleChange: (String) -> Unit,
    onArtistChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Search Online Lyrics",
                color = appColors.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Edit track info to search alternative lyrics online:",
                    color = appColors.textSecondary,
                    fontSize = 13.sp
                )
                OutlinedTextField(
                    value = searchTitleInput,
                    onValueChange = onTitleChange,
                    label = { Text("Track Title") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = appColors.primary,
                        focusedLabelColor = appColors.primary,
                        unfocusedTextColor = appColors.textPrimary,
                        focusedTextColor = appColors.textPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("lyrics_custom_title_input")
                )
                OutlinedTextField(
                    value = searchArtistInput,
                    onValueChange = onArtistChange,
                    label = { Text("Artist Name") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = appColors.primary,
                        focusedLabelColor = appColors.primary,
                        unfocusedTextColor = appColors.textPrimary,
                        focusedTextColor = appColors.textPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("lyrics_custom_artist_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = appColors.primary,
                    contentColor = appColors.onPrimary
                ),
                modifier = Modifier.testTag("lyrics_custom_search_confirm")
            ) {
                Text("Search", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = appColors.textSecondary)
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
    )
}

@Composable
internal fun LyricsHeaderBar(
    track: DownloadedTrack,
    hasLines: Boolean,
    onShareQuoteCard: () -> Unit,
    onDismiss: () -> Unit
) {
    if (LyricsSheetRecompositionProbes.enabled) {
        LyricsSheetRecompositionProbes.headerCount.incrementAndGet()
    }
    val qualityTier = remember(track.format, track.sampleRate, track.bitDepth, track.bitrateKbps) {
        TrackQualityClassifier.classify(track)
    }
    val isReducedMotion = isObsidianReducedMotion()
    val artProgress = remember(track.id) { Animatable(if (isReducedMotion) 1f else 0f) }
    LaunchedEffect(track.id, isReducedMotion) {
        if (isReducedMotion) {
            artProgress.snapTo(1f)
        } else {
            artProgress.snapTo(0f)
            artProgress.animateTo(1f, ObsidianMotion.Player.HeroSwitchSpring)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .graphicsLayer {
                        // Art settles in from the hero's scale as the lyrics stage takes over.
                        val progress = artProgress.value
                        val scale = 1f + (1f - progress) * 0.9f
                        scaleX = scale
                        scaleY = scale
                        alpha = progress
                    }
            ) {
                MornyeSquircleArtwork(
                    model = track,
                    modifier = Modifier.fillMaxSize(),
                    radius = 11.dp,
                    contentDescription = "Album artwork for ${track.title}",
                    decodeSizePx = 144
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title.ifBlank { "Untitled Track" },
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${track.artist} • ${qualityTier.label}",
                    color = Color.White.copy(alpha = 0.58f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (hasLines) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onShareQuoteCard)
                        .testTag("lyrics_share_card_btn")
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.10f))
                            .border(0.75.dp, Color.White.copy(alpha = DesignTokens.Alpha.hairline), CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Share Lyric Card",
                            tint = Color.White,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDismiss)
                    .testTag("lyrics_dismiss")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.12f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close Lyrics",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun LyricsSecondaryActionBar(
    isFetchingOnline: Boolean,
    onOpenCustomSearch: () -> Unit,
    onFetchOnline: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            onClick = onOpenCustomSearch,
            shape = ObsidianShapes.Dp18,
            color = Color.White.copy(alpha = 0.08f),
            border = BorderStroke(0.75.dp, Color.White.copy(alpha = DesignTokens.Alpha.hairline)),
            modifier = Modifier
                .defaultMinSize(minHeight = 36.dp)
                .testTag("lyrics_custom_search_dialog_btn")
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "Custom Lyrics Search",
                    tint = Color.White.copy(alpha = 0.88f),
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "Search",
                    color = Color.White.copy(alpha = 0.90f),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }

        SyncSpinButton(
            isFetchingOnline = isFetchingOnline,
            onClick = onFetchOnline
        )
    }
}

@Composable
internal fun LyricsSyncOffsetBar(
    trackLyricOffsetMs: Long,
    onAdjustMinus50: () -> Unit,
    onResetOffset: () -> Unit,
    onAdjustPlus50: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "SYNC OFFSET · ${if (trackLyricOffsetMs >= 0) "+$trackLyricOffsetMs" else "$trackLyricOffsetMs"} ms",
            color = if (trackLyricOffsetMs == 0L) Color.White.copy(alpha = 0.50f) else appColors.primary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Surface(
                shape = ObsidianShapes.Dp14,
                color = Color.White.copy(alpha = 0.09f),
                border = BorderStroke(0.75.dp, Color.White.copy(alpha = DesignTokens.Alpha.hairline)),
                modifier = Modifier
                    .clickable(onClick = onAdjustMinus50)
                    .testTag("lyrics_offset_minus_50")
            ) {
                Text(
                    text = "-50ms",
                    color = Color.White.copy(alpha = 0.90f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
                )
            }
            if (trackLyricOffsetMs != 0L) {
                Surface(
                    shape = ObsidianShapes.Dp14,
                    color = appColors.primary.copy(alpha = 0.14f),
                    border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
                    modifier = Modifier
                        .clickable(onClick = onResetOffset)
                        .testTag("lyrics_offset_reset")
                ) {
                    Text(
                        text = "Reset",
                        color = appColors.primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
                    )
                }
            }
            Surface(
                shape = ObsidianShapes.Dp14,
                color = Color.White.copy(alpha = 0.09f),
                border = BorderStroke(0.75.dp, Color.White.copy(alpha = DesignTokens.Alpha.hairline)),
                modifier = Modifier
                    .clickable(onClick = onAdjustPlus50)
                    .testTag("lyrics_offset_plus_50")
            ) {
                Text(
                    text = "+50ms",
                    color = Color.White.copy(alpha = 0.90f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
                )
            }
        }
    }
}

/** Provider/language picker for online lyrics results (winner first). */
@Composable
internal fun LyricsLanguageOptionsBar(
    options: List<LyricsLanguageOption>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    val appColors = ObsidianTheme.colors
    val labelCounts = remember(options) { options.groupingBy { it.languageLabel }.eachCount() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(top = 8.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        options.forEachIndexed { index, option ->
            val selected = index == selectedIndex
            val duplicateLabel = (labelCounts[option.languageLabel] ?: 0) > 1
            val chipLabel = if (duplicateLabel && option.providerId.isNotBlank()) {
                "${option.languageLabel} · ${option.providerId.replaceFirstChar { it.uppercase() }}"
            } else {
                option.languageLabel
            }
            Surface(
                onClick = { onSelect(index) },
                shape = ObsidianShapes.Dp18,
                color = if (selected) appColors.primary else Color.White.copy(alpha = 0.09f),
                border = BorderStroke(
                    width = 0.75.dp,
                    color = if (selected) appColors.primaryLight.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.15f)
                ),
                modifier = Modifier.testTag("lyrics_language_option_$index")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (option.isSynced) {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = null,
                            tint = if (selected) appColors.onPrimary else Color.White.copy(alpha = 0.75f),
                            modifier = Modifier.size(12.dp)
                        )
                    }
                    Text(
                        text = chipLabel,
                        color = if (selected) appColors.onPrimary else Color.White.copy(alpha = 0.85f),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
internal fun LyricsLanguageToggleBar(
    hasAnyRomanization: Boolean,
    hasAnyTranslation: Boolean,
    showRomanized: Boolean,
    showTranslation: Boolean,
    onToggleRomanized: () -> Unit,
    onToggleTranslation: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (hasAnyRomanization) {
            Surface(
                onClick = onToggleRomanized,
                shape = ObsidianShapes.Dp18,
                color = if (showRomanized) appColors.primary else Color.White.copy(alpha = 0.09f),
                border = BorderStroke(
                    width = 0.75.dp,
                    color = if (showRomanized) appColors.primaryLight.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.15f)
                ),
                modifier = Modifier.testTag("lyrics_romanized_toggle")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Translate,
                        contentDescription = null,
                        tint = if (showRomanized) appColors.onPrimary else Color.White.copy(alpha = 0.75f),
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Romanized",
                        color = if (showRomanized) appColors.onPrimary else Color.White.copy(alpha = 0.85f),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
        if (hasAnyTranslation) {
            Surface(
                onClick = onToggleTranslation,
                shape = ObsidianShapes.Dp18,
                color = if (showTranslation) appColors.secondary else Color.White.copy(alpha = 0.09f),
                border = BorderStroke(
                    width = 0.75.dp,
                    color = if (showTranslation) appColors.secondary.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.15f)
                ),
                modifier = Modifier.testTag("lyrics_translation_toggle")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Language,
                        contentDescription = null,
                        tint = if (showTranslation) appColors.onSecondary else Color.White.copy(alpha = 0.75f),
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Translation",
                        color = if (showTranslation) appColors.onSecondary else Color.White.copy(alpha = 0.85f),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
internal fun LyricsEmptyState(
    isFetchingOnline: Boolean,
    statusHint: String? = null,
    onFetchOnlineLyrics: () -> Unit,
    onOpenCustomSearch: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(24.dp)
        ) {
            Icon(
                imageVector = Icons.Default.FormatQuote,
                contentDescription = null,
                tint = appColors.textMuted,
                modifier = Modifier.size(48.dp)
            )
            Text(
                text = if (!statusHint.isNullOrBlank() && !isFetchingOnline) {
                    "Lyrics not available"
                } else {
                    "No lyrics loaded yet."
                },
                color = appColors.textSecondary,
                textAlign = TextAlign.Center,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = if (!statusHint.isNullOrBlank() && !isFetchingOnline) {
                    statusHint
                } else {
                    "Search online for verified time-synced LRC or plain lyrics."
                },
                color = appColors.textMuted,
                textAlign = TextAlign.Center,
                fontSize = 11.5.sp,
                lineHeight = 18.sp
            )

            Spacer(modifier = Modifier.height(6.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ElevatedButton(
                    onClick = onFetchOnlineLyrics,
                    enabled = !isFetchingOnline,
                    colors = ButtonDefaults.elevatedButtonColors(
                        containerColor = appColors.primary,
                        contentColor = appColors.onPrimary
                    ),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier.testTag("fetch_online_lyrics_btn")
                ) {
                    if (isFetchingOnline) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = appColors.onPrimary,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Searching...", fontWeight = FontWeight.Bold)
                    } else {
                        Icon(
                            imageVector = Icons.Default.Language,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Quick Search", fontWeight = FontWeight.Bold)
                    }
                }

                OutlinedButton(
                    onClick = onOpenCustomSearch,
                    shape = ObsidianShapes.Dp12,
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = appColors.primary.copy(alpha = 0.16f),
                        contentColor = appColors.primary
                    ),
                    border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
                    modifier = Modifier.testTag("custom_search_empty_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Custom Search", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
internal fun LyricsFooterBar(
    isAutoScrollEnabled: Boolean,
    isUserScrollingManual: Boolean,
    onToggleAutoScroll: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
        shape = ObsidianShapes.Dp10,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleAutoScroll)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (isAutoScrollEnabled) "Auto-Scroll: ON (Tap line or word to seek)" else "Auto-Scroll: OFF (Manual Mode)",
                color = if (isAutoScrollEnabled) appColors.textMuted else appColors.secondary,
                fontSize = 11.5.sp
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = if (isAutoScrollEnabled) Icons.Default.Sync else Icons.Default.Close,
                    contentDescription = "Toggle Auto-Scroll",
                    tint = if (isAutoScrollEnabled) appColors.primary else appColors.secondary,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = if (isUserScrollingManual && isAutoScrollEnabled) "Paused" else if (isAutoScrollEnabled) "Synced" else "Manual",
                    color = if (isUserScrollingManual || !isAutoScrollEnabled) appColors.secondary else appColors.primary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
internal fun LyricsResumeSyncFab(
    visible: Boolean,
    enableShadowElevation: Boolean,
    onResumeSync: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val isReducedLyricsMotion = com.anuj.obsidian.ui.animation.isObsidianReducedMotion()
    AnimatedVisibility(
        visible = visible,
        enter = if (isReducedLyricsMotion) {
            com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeIn
        } else {
            fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeEnterSpring) +
                slideInVertically(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { it / 2 }
        },
        exit = if (isReducedLyricsMotion) {
            com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeOut
        } else {
            fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeExitSpring) +
                slideOutVertically(com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { it / 2 }
        },
        modifier = modifier
    ) {
        Surface(
            onClick = onResumeSync,
            shape = CircleShape,
            color = appColors.primary,
            shadowElevation = if (enableShadowElevation) 8.dp else 0.dp,
            modifier = Modifier.testTag("resume_lyrics_sync_btn")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Sync,
                    contentDescription = null,
                    tint = appColors.onPrimary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Sync to Playhead",
                    color = appColors.onPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
