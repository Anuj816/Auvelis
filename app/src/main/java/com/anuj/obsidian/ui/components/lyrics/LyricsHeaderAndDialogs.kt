package com.anuj.obsidian.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import com.anuj.obsidian.data.remote.lyrics.LyricsConfidence
import com.anuj.obsidian.data.remote.lyrics.LyricsLanguageOption
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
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

/** Display name for a lyrics provider id (falls back to a capitalized id). */
internal fun lyricsProviderDisplayName(providerId: String): String {
    val known = mapOf(
        "lrclib" to "LRCLIB", "netease" to "NetEase", "kugou" to "KuGou",
        "qqmusic" to "QQ Music", "musixmatch" to "Musixmatch", "paxsenix" to "Apple Music",
        "betterlyrics" to "BetterLyrics", "simpmusic" to "SimpMusic", "karalyr" to "Karalyr",
        "unison" to "Unison", "jiosaavn" to "JioSaavn", "kuwo" to "Kuwo", "migu" to "Migu",
        "textyl" to "Textyl", "lyricsovh" to "Lyrics.ovh", "lyrist" to "Lyrist",
        "lololyrics" to "LoloLyrics", "gaana" to "Gaana", "chartlyrics" to "ChartLyrics",
        "genius" to "Genius", "lyricsplus" to "LyricsPlus", "lrcred" to "lrc.red",
        "lyricshub" to "LyricsHub", "ytmusic" to "YouTube Music", "yt_timedtext" to "YouTube Captions",
        "lrcmux" to "LRCMux", "amllttml" to "AMLL TTML DB",
        "saved" to "Saved lyrics", "existing_track" to "Saved lyrics"
    )
    known[providerId.lowercase()]?.let { return it }
    return providerId.replace('-', ' ').replace('_', ' ')
        .split(' ')
        .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
        .ifBlank { "Online" }
}

private val LYRICS_PREVIEW_PREFIX_REGEX = Regex("""^\[[^\]]*\]\s*""")
private val LYRICS_PREVIEW_METADATA_REGEX = Regex("""(?i)^\[(ti|ar|al|by|offset|length|re|ve|language):""")
private val LYRICS_PREVIEW_WORD_TAG_REGEX = Regex("""<[^>]*>""")
private val LYRICS_PREVIEW_VOCAL_TAG_REGEX = Regex("""(?i)^v[12]:\s*""")

/** First [maxLines] visible lyric lines with timestamps/word-tags stripped, for source previews. */
internal fun lyricsPreviewText(lyrics: String, maxLines: Int = 2): String {
    if (lyrics.isBlank() || maxLines <= 0) return ""
    val out = ArrayList<String>(maxLines)
    for (rawLine in lyrics.lineSequence()) {
        if (out.size >= maxLines) break
        val trimmedStart = rawLine.trimStart()
        if (LYRICS_PREVIEW_METADATA_REGEX.containsMatchIn(trimmedStart)) continue
        var line = trimmedStart
        while (true) {
            val match = LYRICS_PREVIEW_PREFIX_REGEX.find(line) ?: break
            line = line.substring(match.range.last + 1).trimStart()
        }
        line = LYRICS_PREVIEW_VOCAL_TAG_REGEX.replace(line, "")
        line = LYRICS_PREVIEW_WORD_TAG_REGEX.replace(line, " ")
            .replace(Regex("[ \t]+"), " ")
            .trim()
        if (line.isNotBlank()) out.add(line)
    }
    return out.joinToString("\n")
}

/** Button that opens the lyrics-source selection sheet (shown when 2+ results exist). */
@Composable
internal fun LyricsSourceSwitchButton(
    currentOption: LyricsLanguageOption?,
    optionsCount: Int,
    onClick: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    val label = currentOption?.let {
        "${it.languageLabel} · ${lyricsProviderDisplayName(it.providerId)}"
    } ?: "Auto"
    Surface(
        onClick = onClick,
        shape = ObsidianShapes.Dp18,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
        border = BorderStroke(
            width = 0.75.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lyrics_source_switch_btn")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Language,
                contentDescription = null,
                tint = appColors.primary,
                modifier = Modifier.size(17.dp)
            )
            Text(
                text = "Lyrics: $label",
                color = appColors.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (optionsCount == 1) "1 source" else "$optionsCount sources",
                color = appColors.textMuted,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun LyricsTypeToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    Surface(
        onClick = onClick,
        shape = ObsidianShapes.Dp16,
        color = if (checked) {
            appColors.primary.copy(alpha = 0.16f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f)
        },
        border = BorderStroke(
            width = 0.75.dp,
            color = if (checked) {
                appColors.primary.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.40f)
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = appColors.textPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Text(
                    text = subtitle,
                    color = appColors.textMuted,
                    fontSize = 11.5.sp,
                    maxLines = 1
                )
            }
            if (checked) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "On",
                    tint = appColors.primary,
                    modifier = Modifier.size(18.dp)
                )
            } else {
                Text(
                    text = "Off",
                    color = appColors.textMuted,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

/** Per-row picker state: a reply updates only its own row (Mornye-style). */
private class LyricsPickerRowState(
    val key: String,
    val providerId: String,
    initialOption: LyricsLanguageOption?,
    /** Index into the frozen snapshot options, or -1 for saved/fetched rows. */
    val snapshotIndex: Int
) {
    var option by mutableStateOf(initialOption)
    var loading by mutableStateOf(initialOption == null)
}

private val LYRICS_WORD_TIMING_REGEX = Regex("""<\d+:\d+(?:[.:]\d+)?>""")

/**
 * Mornye-style lyrics source picker:
 * - Frozen snapshot: the sheet never sees live flow mutations, so rows cannot
 *   jump, reorder, or change under the user's finger while it is open.
 * - Pre-allocated rows: every configured provider gets a row up front; rows
 *   already answered by discovery fill instantly, the rest show a spinner and
 *   fetch on demand (concurrency 4), updating only their own row.
 * - Row growth is animated ([animateContentSize]) and missing providers stay
 *   listed, dimmed, instead of the list reformatting around them.
 * - Picking settles (check mark) before the sheet closes, and replacing the
 *   song's saved lyrics asks first; declining keeps the list open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricsSourceSelectionSheet(
    track: DownloadedTrack,
    options: List<LyricsLanguageOption>,
    selectedIndex: Int,
    savedOption: LyricsLanguageOption?,
    onDismiss: () -> Unit,
    onSelectOption: (LyricsLanguageOption) -> Unit,
    showRomanized: Boolean = true,
    showTranslation: Boolean = true,
    hasAnyRomanization: Boolean = false,
    hasAnyTranslation: Boolean = false,
    onToggleRomanized: () -> Unit = {},
    onToggleTranslation: () -> Unit = {},
    showWordHighlight: Boolean = true,
    hasWordHighlight: Boolean = false,
    onToggleWordHighlight: () -> Unit = {},
    isFetchingOnline: Boolean = false,
    onFetchOnlineLyrics: () -> Unit = {},
    onOpenCustomSearch: () -> Unit = {},
    syncOffsetMs: Long? = null,
    onOffsetMinus50: () -> Unit = {},
    onOffsetReset: () -> Unit = {},
    onOffsetPlus50: () -> Unit = {}
) {
    val appColors = ObsidianTheme.colors
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val trackInput = remember(track.id, track.title, track.artist) {
        com.anuj.obsidian.data.remote.lyrics.LyricsTrackInput(
            title = track.title,
            artist = track.artist,
            album = track.album,
            durationSeconds = track.durationSeconds,
            isrc = track.isrc
        )
    }

    // Rows are built once per open from the frozen snapshot. Keys never depend
    // on lyrics content, so a row keeps its identity (and scroll place) for
    // the whole life of the sheet.
    val rows = remember(options, savedOption) {
        val built = ArrayList<LyricsPickerRowState>(options.size + 24)
        if (savedOption != null) {
            built.add(LyricsPickerRowState("saved", savedOption.providerId, savedOption, -1))
        }
        val perProviderCount = HashMap<String, Int>()
        options.forEachIndexed { index, option ->
            val occurrence = perProviderCount.getOrDefault(option.providerId, 0)
            perProviderCount[option.providerId] = occurrence + 1
            built.add(
                LyricsPickerRowState(
                    key = "opt_${option.providerId}_$occurrence",
                    providerId = option.providerId,
                    initialOption = option,
                    snapshotIndex = index
                )
            )
        }
        val represented = options.mapTo(HashSet()) { it.providerId }
        val pickerIds = runCatching {
            com.anuj.obsidian.data.remote.MusicApiService.lyricsPickerProviderIds(trackInput)
        }.getOrDefault(emptyList())
        for (providerId in pickerIds) {
            if (providerId in represented) continue
            built.add(LyricsPickerRowState("prov_$providerId", providerId, null, -1))
        }
        built
    }

    // On-demand fetch for rows discovery did not answer. Concurrency-capped
    // workers (Mornye uses 4) so opening the sheet never floods every provider
    // at once; each completion touches only its own row state.
    LaunchedEffect(rows) {
        val pending = rows.filter { it.option == null }
        if (pending.isEmpty()) return@LaunchedEffect
        val semaphore = kotlinx.coroutines.sync.Semaphore(4)
        pending.forEach { row ->
            launch {
                semaphore.withPermit {
                    val fetched = runCatching {
                        com.anuj.obsidian.data.remote.MusicApiService.discoverLyricsFromProvider(
                            trackInput, row.providerId
                        )
                    }.getOrNull()
                    row.option = fetched
                    row.loading = false
                }
            }
        }
    }

    var settlingKey by remember { mutableStateOf<String?>(null) }
    var pendingConfirmRow by remember { mutableStateOf<LyricsPickerRowState?>(null) }

    fun isCurrentRow(row: LyricsPickerRowState): Boolean {
        if (row.snapshotIndex >= 0) return row.snapshotIndex == selectedIndex
        // Saved row is current when there is no selected snapshot option.
        return row.key == "saved" && options.getOrNull(selectedIndex) == null
    }

    fun settlePick(row: LyricsPickerRowState) {
        val option = row.option ?: return
        if (settlingKey != null) return
        settlingKey = row.key
        scope.launch {
            kotlinx.coroutines.delay(320L)
            onSelectOption(option)
            onDismiss()
        }
    }

    fun requestPick(row: LyricsPickerRowState) {
        val option = row.option ?: return
        if (settlingKey != null) return
        val currentIsSaved = rows.firstOrNull { isCurrentRow(it) }
            ?.let { it.providerId == "saved" || it.providerId == "existing_track" } == true
        val pickedIsCurrent = isCurrentRow(row)
        if (currentIsSaved && !pickedIsCurrent) {
            pendingConfirmRow = row
        } else {
            settlePick(row)
        }
    }

    pendingConfirmRow?.let { pendingRow ->
        AlertDialog(
            onDismissRequest = { pendingConfirmRow = null },
            title = {
                Text(
                    text = "Replace the lyrics?",
                    color = appColors.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
            },
            text = {
                Text(
                    text = "This replaces the lyrics saved with the song, including your own edits.",
                    color = appColors.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingConfirmRow = null
                        settlePick(pendingRow)
                    },
                    modifier = Modifier.testTag("lyrics_replace_confirm_btn")
                ) {
                    Text(text = "Replace", color = appColors.primary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingConfirmRow = null },
                    modifier = Modifier.testTag("lyrics_replace_cancel_btn")
                ) {
                    Text(text = "Cancel", color = appColors.textMuted)
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    }

    val hasTypeRows = hasAnyRomanization || hasAnyTranslation || hasWordHighlight

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Black,
        dragHandle = null
    ) {
        // One scrollable list including header and Type rows: fixed height cap
        // means the sheet never changes height as results land or type
        // availability flips, which was a visible jump source.
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "header") {
                Column(modifier = Modifier.padding(top = 20.dp)) {
                    Text(
                        text = "Choose lyrics source",
                        color = appColors.textPrimary,
                        fontFamily = ObsidianTheme.displayFont,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Providers return different languages and recordings. The preview shows each one's opening lines.",
                        color = appColors.textMuted,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp
                    )
                }
            }
            if (options.isNotEmpty() || savedOption != null) {
                item(key = "source_label") {
                    Text(
                        text = "LYRICS SOURCE",
                        color = appColors.textMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
            itemsIndexed(
                items = rows,
                key = { _, row -> row.key }
            ) { rowIndex, row ->
                LyricsPickerRow(
                    row = row,
                    isCurrent = isCurrentRow(row),
                    isSettling = settlingKey == row.key,
                    enabled = row.option != null && settlingKey == null,
                    onClick = { requestPick(row) },
                    modifier = Modifier.testTag("lyrics_source_option_$rowIndex")
                )
            }
            if (hasTypeRows) {
                item(key = "type_label") {
                    Text(
                        text = "TYPE",
                        color = appColors.textMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                if (hasAnyRomanization) {
                    item(key = "type_romanized") {
                        LyricsTypeToggleRow(
                            title = "Romanized",
                            subtitle = "Transliteration in Latin script",
                            checked = showRomanized,
                            testTag = "lyrics_romanized_toggle",
                            onClick = onToggleRomanized
                        )
                    }
                }
                if (hasAnyTranslation) {
                    item(key = "type_translation") {
                        LyricsTypeToggleRow(
                            title = "Translation",
                            subtitle = "Translated line under the original",
                            checked = showTranslation,
                            testTag = "lyrics_translation_toggle",
                            onClick = onToggleTranslation
                        )
                    }
                }
                if (hasWordHighlight) {
                    item(key = "type_word") {
                        LyricsTypeToggleRow(
                            title = "Word-by-word highlight",
                            subtitle = "Sweep highlight follows the singing word",
                            checked = showWordHighlight,
                            testTag = "lyrics_word_highlight_toggle",
                            onClick = onToggleWordHighlight
                        )
                    }
                }
            }
            item(key = "tools_label") {
                Text(
                    text = "TOOLS",
                    color = appColors.textMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            item(key = "tools_bar") {
                Column {
                    LyricsSecondaryActionBar(
                        isFetchingOnline = isFetchingOnline,
                        onOpenCustomSearch = onOpenCustomSearch,
                        onFetchOnline = onFetchOnlineLyrics
                    )
                    syncOffsetMs?.let { offsetMs ->
                        LyricsSyncOffsetBar(
                            trackLyricOffsetMs = offsetMs,
                            onAdjustMinus50 = onOffsetMinus50,
                            onResetOffset = onOffsetReset,
                            onAdjustPlus50 = onOffsetPlus50
                        )
                    }
                }
            }
            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }
}

@Composable
private fun LyricsPickerRow(
    row: LyricsPickerRowState,
    isCurrent: Boolean,
    isSettling: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val option = row.option
    val usable = option != null
    val selected = isCurrent || isSettling
    val preview = remember(option?.lyrics) {
        option?.let { lyricsPreviewText(it.lyrics) }.orEmpty()
    }
    val kindLabel = remember(option?.lyrics) {
        when {
            option == null -> null
            !option.isSynced -> "Plain"
            LYRICS_WORD_TIMING_REGEX.containsMatchIn(option.lyrics) -> "Word-synced"
            else -> "Synced"
        }
    }
    val shape = ObsidianShapes.Dp16
    val cardModifier = modifier
        .fillMaxWidth()
        .animateContentSize(
            animationSpec = androidx.compose.animation.core.tween(durationMillis = 220)
        )
        .graphicsLayer { alpha = if (!row.loading && !usable) 0.5f else 1f }
    val cardColor = if (selected) {
        appColors.primary.copy(alpha = 0.16f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f)
    }
    val cardBorder = BorderStroke(
        width = 0.75.dp,
        color = if (selected) {
            appColors.primary.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.40f)
        }
    )
    val content: @Composable () -> Unit = {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Text(
                    text = lyricsProviderDisplayName(row.providerId),
                    color = appColors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                if (option != null) {
                    Text(
                        text = option.languageLabel,
                        color = appColors.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                    if (option.confidence == LyricsConfidence.NONE) {
                        Text(
                            text = "Unverified",
                            color = MaterialTheme.colorScheme.tertiary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                    if (option.isSynced) {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                when {
                    row.loading -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = appColors.primary
                        )
                    }
                    selected -> {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Current",
                            tint = appColors.primary,
                            modifier = Modifier.size(17.dp)
                        )
                        Text(
                            text = "Current",
                            color = appColors.primary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = when {
                    row.loading -> "Searching ${lyricsProviderDisplayName(row.providerId)}…"
                    !usable -> kindLabel ?: "Not found"
                    preview.isBlank() -> "No preview available"
                    kindLabel != null -> "$kindLabel · $preview"
                    else -> preview
                },
                color = appColors.textSecondary,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
    if (usable && enabled) {
        Surface(
            onClick = onClick,
            shape = shape,
            color = cardColor,
            border = cardBorder,
            modifier = cardModifier
        ) { content() }
    } else {
        Surface(
            shape = shape,
            color = cardColor,
            border = cardBorder,
            modifier = cardModifier
        ) { content() }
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
