package com.anuj.obsidian.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.data.local.DetailedCodecInfo
import com.anuj.obsidian.data.local.JaudiotaggerHelper
import com.anuj.obsidian.data.local.ModernAudioTagger
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.Locale

@Composable
fun TagInspectorDialog(
    track: DownloadedTrack?,
    onDismiss: () -> Unit,
    onSaveTags: (Long, String, String, String, String, String, Int, String) -> Unit
) {
    if (track == null) return

    val context = LocalContext.current
    val appColors = ObsidianTheme.colors
    val coroutineScope = rememberCoroutineScope()
    var title by remember(track.id) { mutableStateOf(track.title) }
    var artist by remember(track.id) { mutableStateOf(track.artist) }
    var album by remember(track.id) { mutableStateOf(track.album) }
    var genre by remember(track.id) { mutableStateOf(track.genre) }
    var releaseDate by remember(track.id) { mutableStateOf(track.releaseDate) }
    var trackNumberStr by remember(track.id) { mutableStateOf(track.trackNumber.toString()) }
    var lyricsText by remember(track.id) { mutableStateOf(track.lyrics) }

    var codecDetails by remember(track.id) { mutableStateOf<DetailedCodecInfo?>(null) }
    var isLoadingDetails by remember(track.id) { mutableStateOf(true) }
    var isEmbeddingArt by remember(track.id) { mutableStateOf(false) }
    var artSuccessMessage by remember(track.id) { mutableStateOf("") }
    var isFingerprinting by remember(track.id) { mutableStateOf(false) }
    var fingerprintSuccessMsg by remember(track.id) { mutableStateOf("") }

    val photoPickerLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            isEmbeddingArt = true
            coroutineScope.launch {
                try {
                    val bytes = withContext(Dispatchers.IO) {
                        val input = context.contentResolver.openInputStream(uri)
                        input?.use { stream ->
                            val byteBuffer = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(16384)
                            var read: Int
                            var totalRead = 0
                            while (stream.read(buffer).also { read = it } != -1) {
                                byteBuffer.write(buffer, 0, read)
                                totalRead += read
                                if (totalRead > 12 * 1024 * 1024) {
                                    throw java.io.IOException("Selected file exceeds 12MB limit")
                                }
                            }
                            byteBuffer.toByteArray()
                        }
                    }
                    if (bytes != null && bytes.isNotEmpty()) {
                        val mimeType = context.contentResolver.getType(uri) ?: "image/jpeg"
                        val success = withContext(Dispatchers.IO) {
                            ModernAudioTagger.embedArtworkBytes(
                                context = context,
                                filePathOrUri = track.localFilePath,
                                artworkBytes = bytes,
                                mimeType = mimeType
                            )
                        }
                        if (success) {
                            val refreshed = withContext(Dispatchers.IO) {
                                JaudiotaggerHelper.readDetailedMetadata(context, track.localFilePath, decodeArtworkBitmap = true)
                            }
                            codecDetails = refreshed
                            artSuccessMessage = "Hi-Res Cover Embedded! (${bytes.size / 1024} KB)"
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    com.anuj.obsidian.ObsidianCrashLogger.logException(e, "TagInspectorDialog.photoPickerLauncher")
                    android.util.Log.e("TagInspector", "Failed to embed image: ${e.message}")
                } finally {
                    isEmbeddingArt = false
                }
            }
        }
    }

    var isSavingTags by remember(track.id) { mutableStateOf(false) }
    var saveFeedbackMessage by remember(track.id) { mutableStateOf<String?>(null) }
    var saveIsError by remember(track.id) { mutableStateOf(false) }
    var showCopyButton by remember(track.id) { mutableStateOf(false) }

    LaunchedEffect(track) {
        withContext(Dispatchers.IO) {
            val details = JaudiotaggerHelper.readDetailedMetadata(context, track.localFilePath, decodeArtworkBitmap = true)
            withContext(Dispatchers.Main) {
                codecDetails = details
                if (details.title.isNotBlank()) title = details.title
                if (details.artist.isNotBlank()) artist = details.artist
                if (details.album.isNotBlank()) album = details.album
                if (details.genre.isNotBlank()) genre = details.genre
                if (details.year.isNotBlank()) releaseDate = details.year
                if (details.trackNumber.isNotBlank()) trackNumberStr = details.trackNumber
                isLoadingDetails = false
            }
        }
    }

    val details = codecDetails ?: DetailedCodecInfo()
    val formatLabel = tagPick(details.formatName, track.format).ifBlank { "Lossless" }
    val bitDepthLabel = tagPick(details.bitDepthFormatted, track.bitDepth)
    val sampleRateLabel = tagPick(details.sampleRateFormatted, track.sampleRate)
    val bitrateValue = details.bitrateKbps.takeIf { it > 0 } ?: track.bitrateKbps
    val isLossless = details.isLossless || track.format.uppercase() in setOf("FLAC", "ALAC", "WAV", "AIFF", "APE")
    val hasEmbeddedArt = details.artworkBitmap != null
    val canShowRemoteArt = !hasEmbeddedArt && hasRealArtwork(track)

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = ObsidianShapes.Dp20,
            color = Color.Transparent,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
                .obsidianMaterialSurface(
                    shape = ObsidianShapes.Dp20,
                    containerColor = appColors.surface,
                    borderColor = appColors.surfaceBorder,
                    elevated = true
                )
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "SONG INFO",
                            color = appColors.goldAccent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.4.sp
                        )
                        Text(
                            text = "Track Metadata & Audio Inspector",
                            color = appColors.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("tag_inspector_close")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = appColors.textSecondary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Hero Artwork + Title/Artist + Spec Pills
                Surface(
                    shape = ObsidianShapes.Dp16,
                    color = Color.Transparent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .obsidianMaterialSurface(
                            shape = ObsidianShapes.Dp16,
                            containerColor = appColors.surfaceCard,
                            borderColor = appColors.primary.copy(alpha = 0.26f),
                            accentTint = appColors.primary,
                            accentBlend = 0.08f
                        )
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = ObsidianShapes.Dp12,
                            color = appColors.surfaceElevated,
                            border = BorderStroke(1.dp, appColors.surfaceBorder),
                            modifier = Modifier
                                .size(88.dp)
                                .testTag("tag_info_hero_art")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                val heroBitmap = details.artworkBitmap
                                if (heroBitmap != null) {
                                    Image(
                                        bitmap = heroBitmap.asImageBitmap(),
                                        contentDescription = "Embedded Artwork",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else if (canShowRemoteArt) {
                                    AsyncImage(
                                        model = remember(track.id, track.albumArtUrl, track.localFilePath) {
                                            ImageRequest.Builder(context)
                                                .data(track)
                                                .memoryCacheKey("tag_info_art_${track.id}_${track.albumArtUrl.hashCode()}")
                                                .size(240)
                                                .precision(coil.size.Precision.INEXACT)
                                                .crossfade(false)
                                                .build()
                                        },
                                        contentDescription = "Album Artwork",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(
                                            imageVector = Icons.Default.Album,
                                            contentDescription = null,
                                            tint = appColors.textMuted,
                                            modifier = Modifier.size(28.dp)
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text("No Cover", color = appColors.textMuted, fontSize = 9.sp)
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title.ifBlank { track.title.ifBlank { "Unknown Title" } },
                                color = appColors.textPrimary,
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.2).sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = artist.ifBlank { track.artist.ifBlank { "Unknown Artist" } },
                                color = appColors.textSecondary,
                                fontFamily = ObsidianTheme.bodyFont,
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(1.dp))
                            Text(
                                text = album.ifBlank { track.album.ifBlank { "Unknown Album" } },
                                color = appColors.textMuted,
                                fontFamily = ObsidianTheme.bodyFont,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )

                            Spacer(modifier = Modifier.height(7.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isLossless) {
                                    TagMetaPill(
                                        text = "LOSSLESS",
                                        contentColor = appColors.goldAccent,
                                        containerColor = appColors.goldAccent.copy(alpha = 0.14f),
                                        modifier = Modifier.testTag("tag_info_lossless_pill")
                                    )
                                }
                                if (track.isVirtualCueTrack) {
                                    TagMetaPill(
                                        text = "CUE",
                                        contentColor = appColors.secondary,
                                        containerColor = appColors.secondary.copy(alpha = 0.14f)
                                    )
                                }
                                if (track.isFavorite) {
                                    TagMetaPill(
                                        text = "FAVORITE",
                                        contentColor = appColors.primary,
                                        containerColor = appColors.primary.copy(alpha = 0.14f)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(5.dp))
                            Text(
                                text = "$formatLabel · $bitDepthLabel / $sampleRateLabel · $bitrateValue kbps",
                                color = appColors.textSecondary,
                                fontFamily = ObsidianTheme.bodyFont,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // TRACK METADATA
                TagInfoSection(
                    title = "TRACK METADATA",
                    icon = Icons.Default.Info,
                    accent = appColors.primary,
                    testTag = "tag_info_section_track"
                ) {
                    TagInfoRow("Track ID", track.id.toString(), mono = true)
                    TagInfoRow("Title", details.title.ifBlank { track.title })
                    TagInfoRow("Artist", details.artist.ifBlank { track.artist })
                    TagInfoRow("Album", details.album.ifBlank { track.album })
                    TagInfoRow("Genre", details.genre.ifBlank { track.genre })
                    TagInfoRow("Release Date", details.year.ifBlank { track.releaseDate })
                    TagInfoRow("Track #", details.trackNumber.ifBlank { track.trackNumber.toString() })
                    TagInfoRow("Disc #", track.discNumber.toString())
                    TagInfoRow("Duration", "${tagFmtDuration(track.durationSeconds)} (${track.durationSeconds}s)")
                    TagInfoRow("BPM", tagFmtBpm(track.bpm))
                    TagInfoRow("Musical Key", track.musicalKey.ifBlank { "—" })
                    TagInfoRow("ISRC", track.isrc.ifBlank { "—" }, mono = true)
                    TagInfoRow("Composer", details.composer.ifBlank { "—" })
                    TagInfoRow("Favorite", if (track.isFavorite) "Yes" else "No")
                    TagInfoRow("Provider", track.providerSource.ifBlank { "Local" })
                    TagInfoRow("Date Added", tagFmtTimestamp(track.dateAddedTimestamp))
                    TagInfoRow("Tags Loaded", if (track.tagsLoaded) "Yes" else "No")
                    TagInfoRow(
                        "Lyrics",
                        if (lyricsText.isBlank()) "Not embedded" else "${lyricsText.length} characters embedded"
                    )
                    TagInfoRow("Artwork URL", track.albumArtUrl.ifBlank { "—" }, mono = true)
                }

                Spacer(modifier = Modifier.height(10.dp))

                // AUDIO & CODEC
                TagInfoSection(
                    title = "AUDIO & CODEC",
                    icon = Icons.Default.HighQuality,
                    accent = appColors.goldAccent,
                    testTag = "tag_info_section_codec"
                ) {
                    if (isLoadingDetails) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(bottom = 6.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                color = appColors.goldAccent,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Reading JAudioTagger bitstream headers...", color = appColors.textMuted, fontSize = 11.sp)
                        }
                    }
                    TagInfoRow("Format", formatLabel, mono = true)
                    TagInfoRow("Encoding", details.audioEncoding.ifBlank { "—" })
                    TagInfoRow("Bit Depth", bitDepthLabel, mono = true)
                    TagInfoRow("Sample Rate", sampleRateLabel, mono = true)
                    TagInfoRow("Bitrate", if (bitrateValue > 0) "$bitrateValue kbps" else "—", mono = true)
                    TagInfoRow("Channels", details.channelMode.ifBlank { "2.0 Stereo" })
                    TagInfoRow("Lossless", if (isLossless) "Yes" else "No")
                    TagInfoRow("Bits / Sample", details.bitsPerSample.takeIf { it > 0 }?.toString() ?: "—", mono = true)
                    TagInfoRow("Codec Duration", details.durationSeconds.takeIf { it > 0 }?.let { "${tagFmtDuration(it)} (${it}s)" } ?: "—")
                    TagInfoRow("FLAC MD5", details.flacMd5Signature.ifBlank { "—" }, mono = true)
                    TagInfoRow("Vendor", details.vendorString.ifBlank { "—" }, mono = true)
                    TagInfoRow("Encoder", details.encoder.ifBlank { "—" })
                    TagInfoRow("Comment", details.comment.ifBlank { "—" })
                }

                Spacer(modifier = Modifier.height(10.dp))

                // LOUDNESS & DYNAMICS
                TagInfoSection(
                    title = "LOUDNESS & DYNAMICS",
                    icon = Icons.Default.Speed,
                    accent = appColors.secondary,
                    testTag = "tag_info_section_loudness"
                ) {
                    TagInfoRow("Integrated LUFS", tagFmtNumber(track.loudnessLufs, "LUFS", decimals = 1), mono = true)
                    TagInfoRow("True Peak", tagFmtNumber(track.truePeakDb, "dBTP", decimals = 2), mono = true)
                    TagInfoRow("BPM", tagFmtBpm(track.bpm), mono = true)
                    TagInfoRow("Musical Key", track.musicalKey.ifBlank { "—" })
                    TagInfoRow("ReplayGain Track", tagFmtSigned(details.replayGainTrackGain, "dB"), mono = true)
                    TagInfoRow("ReplayGain Album", tagFmtSigned(details.replayGainAlbumGain, "dB"), mono = true)
                    TagInfoRow("RG Track Peak", tagFmtNumber(details.replayGainTrackPeak, decimals = 4, signed = false), mono = true)
                    TagInfoRow("RG Album Peak", tagFmtNumber(details.replayGainAlbumPeak, decimals = 4, signed = false), mono = true)
                    TagInfoRow("R128 Track Gain", tagFmtSigned(details.r128TrackGain, "dB"), mono = true)
                    TagInfoRow("R128 Album Gain", tagFmtSigned(details.r128AlbumGain, "dB"), mono = true)
                }

                Spacer(modifier = Modifier.height(10.dp))

                // FILE & CUE SOURCE
                TagInfoSection(
                    title = "FILE & CUE SOURCE",
                    icon = Icons.Default.Folder,
                    accent = appColors.textSecondary,
                    testTag = "tag_info_section_source"
                ) {
                    TagInfoRow("File Path", track.localFilePath.ifBlank { "—" }, mono = true)
                    TagInfoRow("File Size", tagFmtMb(track.fileSizeMb))
                    TagInfoRow("Provider", track.providerSource.ifBlank { "Local" })
                    TagInfoRow("Virtual Cue", if (track.isVirtualCueTrack) "Yes" else "No")
                    TagInfoRow(
                        "Cue Start",
                        if (track.cueStartOffsetMs > 0L) "${track.cueStartOffsetMs} ms (${tagFmtDuration((track.cueStartOffsetMs / 1000L).toInt())})" else "0 ms",
                        mono = true
                    )
                    TagInfoRow(
                        "Cue Duration",
                        if (track.cueDurationMs > 0L) "${track.cueDurationMs} ms (${tagFmtDuration((track.cueDurationMs / 1000L).toInt())})" else "0 ms",
                        mono = true
                    )
                    TagInfoRow("Cue Sheet", track.cueSheetPath.ifBlank { "—" }, mono = true)
                    TagInfoRow("Date Added", tagFmtTimestamp(track.dateAddedTimestamp))
                    TagInfoRow("Track ID", track.id.toString(), mono = true)
                }

                Spacer(modifier = Modifier.height(10.dp))

                // ARTWORK
                TagInfoSection(
                    title = "ARTWORK",
                    icon = Icons.Default.Palette,
                    accent = appColors.secondary,
                    testTag = "tag_info_section_artwork"
                ) {
                    if (artSuccessMessage.isNotBlank()) {
                        Surface(
                            color = appColors.primary.copy(alpha = 0.15f),
                            shape = ObsidianShapes.Dp8,
                            border = BorderStroke(1.dp, appColors.primary.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp)
                        ) {
                            Text(
                                text = artSuccessMessage,
                                color = appColors.primary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(ObsidianShapes.Dp10)
                                .background(appColors.surface)
                                .padding(0.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            val artBitmap = details.artworkBitmap
                            if (artBitmap != null) {
                                Image(
                                    bitmap = artBitmap.asImageBitmap(),
                                    contentDescription = "Embedded Artwork",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else if (canShowRemoteArt) {
                                AsyncImage(
                                    model = remember(track.id, track.albumArtUrl, track.localFilePath) {
                                        ImageRequest.Builder(context)
                                            .data(track)
                                            .memoryCacheKey("tag_info_art_${track.id}_${track.albumArtUrl.hashCode()}")
                                            .size(200)
                                            .precision(coil.size.Precision.INEXACT)
                                            .crossfade(false)
                                            .build()
                                    },
                                    contentDescription = "Album Artwork",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Album,
                                    contentDescription = null,
                                    tint = appColors.textMuted,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            TagInfoRow(
                                "Dimensions",
                                details.artworkDimensions.ifBlank { "—" },
                                mono = true
                            )
                            TagInfoRow(
                                "MIME Type",
                                details.artworkMimeType.ifBlank { "—" },
                                mono = true
                            )
                            TagInfoRow(
                                "Embedded Size",
                                tagFmtBytes(details.artworkSizeBytes),
                                mono = true
                            )
                            TagInfoRow(
                                "Raw Bytes",
                                details.rawArtworkBytes?.size?.let { tagFmtBytes(it.toLong()) } ?: tagFmtBytes(details.artworkSizeBytes),
                                mono = true
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    TextButton(
                        onClick = {
                            photoPickerLauncher.launch(
                                androidx.activity.result.PickVisualMediaRequest(
                                    androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        },
                        enabled = !isEmbeddingArt,
                        modifier = Modifier.testTag("tag_embed_art_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Album,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isEmbeddingArt) "Embedding..." else "Embed / Replace Art",
                            color = appColors.primary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // ACOUSTIC FINGERPRINT
                Surface(
                    shape = ObsidianShapes.Dp14,
                    color = Color.Transparent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .obsidianMaterialSurface(
                            shape = ObsidianShapes.Dp14,
                            containerColor = appColors.surfaceCard,
                            borderColor = appColors.primary.copy(alpha = 0.4f),
                            accentTint = appColors.primary,
                            accentBlend = 0.12f
                        )
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = null,
                                    tint = appColors.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = "ACOUSTIC FINGERPRINT",
                                        color = appColors.primary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp
                                    )
                                    Text(
                                        text = "AcoustID & MusicBrainz Spectrum",
                                        color = appColors.textSecondary,
                                        fontSize = 10.5.sp
                                    )
                                }
                            }

                            Button(
                                onClick = {
                                    isFingerprinting = true
                                    fingerprintSuccessMsg = ""
                                    coroutineScope.launch {
                                        try {
                                            val identified = withContext(Dispatchers.IO) {
                                                com.anuj.obsidian.audio.fingerprint.AudioIdentificationService.identifyTrackFromFile(
                                                    context = context,
                                                    filePathOrUri = track.localFilePath,
                                                    hintTitle = title,
                                                    hintArtist = artist,
                                                    durationSecHint = track.durationSeconds
                                                )
                                            }
                                            if (identified != null) {
                                                if (identified.title.isNotBlank()) title = identified.title
                                                if (identified.artist.isNotBlank()) artist = identified.artist
                                                if (identified.album.isNotBlank()) album = identified.album
                                                if (identified.genre.isNotBlank() && identified.genre != "Audio") genre = identified.genre
                                                if (identified.releaseYear.isNotBlank()) releaseDate = identified.releaseYear
                                                if (identified.trackNumber > 0) trackNumberStr = identified.trackNumber.toString()
                                                if (identified.lyrics.isNotBlank()) lyricsText = identified.lyrics

                                                if (identified.albumArtUrl.isNotBlank()) {
                                                    // Auto embed high res artwork
                                                    val refreshedDetails = withContext(Dispatchers.IO) {
                                                        try {
                                                            val req = okhttp3.Request.Builder().url(identified.albumArtUrl).build()
                                                            val bytes = com.anuj.obsidian.data.remote.MusicApiService.client.newCall(req).execute().use { resp ->
                                                                if (resp.isSuccessful) resp.body?.bytes() else null
                                                            }
                                                            if (bytes != null && bytes.isNotEmpty()) {
                                                                ModernAudioTagger.embedArtworkBytes(
                                                                    context = context,
                                                                    filePathOrUri = track.localFilePath,
                                                                    artworkBytes = bytes,
                                                                    mimeType = "image/jpeg"
                                                                )
                                                                JaudiotaggerHelper.readDetailedMetadata(context, track.localFilePath, decodeArtworkBitmap = true)
                                                            } else null
                                                        } catch (e: Exception) {
                                                            if (e is kotlinx.coroutines.CancellationException) throw e
                                                            null
                                                        }
                                                    }
                                                    if (refreshedDetails != null) {
                                                        codecDetails = refreshedDetails
                                                    }
                                                }

                                                fingerprintSuccessMsg = "Matched: ${identified.title} by ${identified.artist} (${identified.serviceSource})"
                                            } else {
                                                fingerprintSuccessMsg = "No exact acoustic fingerprint found online"
                                            }
                                        } catch (e: Exception) {
                                            fingerprintSuccessMsg = "Identification error: ${e.message}"
                                        } finally {
                                            isFingerprinting = false
                                        }
                                    }
                                },
                                enabled = !isFingerprinting,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = appColors.primary,
                                    contentColor = appColors.onPrimary
                                ),
                                shape = ObsidianShapes.Dp8,
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                modifier = Modifier
                                    .height(30.dp)
                                    .testTag("fingerprint_identify_btn")
                            ) {
                                if (isFingerprinting) {
                                    CircularProgressIndicator(
                                        color = appColors.onPrimary,
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Scanning...", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                } else {
                                    Text("Auto-Identify", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        if (fingerprintSuccessMsg.isNotBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = fingerprintSuccessMsg,
                                color = if (fingerprintSuccessMsg.startsWith("Matched")) appColors.goldAccent else Color(0xFFEF9A9A),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // EDITABLE VORBIS COMMENT FIELDS
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = null,
                        tint = appColors.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "EDIT TAGS",
                        color = appColors.primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))

                TagTextField(label = "Title", value = title, onValueChange = { title = it }, testTag = "tag_input_title")
                Spacer(modifier = Modifier.height(8.dp))
                TagTextField(label = "Artist", value = artist, onValueChange = { artist = it }, testTag = "tag_input_artist")
                Spacer(modifier = Modifier.height(8.dp))
                TagTextField(label = "Album", value = album, onValueChange = { album = it }, testTag = "tag_input_album")
                Spacer(modifier = Modifier.height(8.dp))

                Row(modifier = Modifier.fillMaxWidth()) {
                    TagTextField(
                        label = "Genre",
                        value = genre,
                        onValueChange = { genre = it },
                        modifier = Modifier.weight(1f),
                        testTag = "tag_input_genre"
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    TagTextField(
                        label = "Track #",
                        value = trackNumberStr,
                        onValueChange = { trackNumberStr = it },
                        modifier = Modifier.weight(0.6f),
                        testTag = "tag_input_track_num"
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                TagTextField(label = "Release Year / Date", value = releaseDate, onValueChange = { releaseDate = it }, testTag = "tag_input_year")

                Spacer(modifier = Modifier.height(8.dp))
                TagTextField(
                    label = "Lyrics / Embedded LRC",
                    value = lyricsText,
                    onValueChange = { lyricsText = it },
                    singleLine = false,
                    maxLines = 4,
                    testTag = "tag_input_lyrics"
                )

                // Feedback Banner
                val isReducedMotion = DevicePerformanceManager.currentBudget.isReducedMotion
                AnimatedVisibility(
                    visible = saveFeedbackMessage != null,
                    enter = if (isReducedMotion) {
                        fadeIn(tween(110))
                    } else {
                        fadeIn(ObsidianMotion.PlayerFadeEnterSpring) +
                            expandVertically(animationSpec = MotionSpec.SpringExpandIntSize)
                    },
                    exit = if (isReducedMotion) {
                        fadeOut(tween(90))
                    } else {
                        fadeOut(ObsidianMotion.PlayerFadeExitSpring) +
                            shrinkVertically(animationSpec = MotionSpec.SpringExpandIntSize)
                    }
                ) {
                    saveFeedbackMessage?.let { msg ->
                        Surface(
                            shape = ObsidianShapes.Dp8,
                            color = if (saveIsError) Color(0xFF3E1E1E) else Color(0xFF1E3E26),
                            border = BorderStroke(1.dp, if (saveIsError) Color(0xFFFF5252) else Color(0xFF4CAF50)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp, bottom = 12.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (saveIsError) Icons.Default.Warning else Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = if (saveIsError) Color(0xFFFF5252) else Color(0xFF4CAF50),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = msg,
                                    color = appColors.textPrimary,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Action Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("tag_inspector_cancel")
                    ) {
                        Text("Close", color = appColors.textSecondary)
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    if (showCopyButton) {
                        Button(
                            onClick = {
                                val trackNum = trackNumberStr.toIntOrNull() ?: 1
                                isSavingTags = true
                                saveFeedbackMessage = "Creating new tagged audio file..."
                                saveIsError = false
                                coroutineScope.launch {
                                    val newPath = withContext(Dispatchers.IO) {
                                        ModernAudioTagger.createTaggedCopy(
                                            context = context,
                                            sourceFilePath = track.localFilePath,
                                            title = title,
                                            artist = artist,
                                            album = album,
                                            genre = genre,
                                            year = releaseDate,
                                            lyrics = lyricsText,
                                            artworkUrl = track.albumArtUrl,
                                            trackNumber = trackNum
                                        )
                                    }
                                    isSavingTags = false
                                    if (newPath != null) {
                                        saveFeedbackMessage = "New tagged audio saved to Music folder!"
                                        saveIsError = false
                                        showCopyButton = false
                                        onSaveTags(track.id, title, artist, album, genre, releaseDate, trackNum, lyricsText)
                                    } else {
                                        saveFeedbackMessage = "Failed to create tagged audio copy."
                                        saveIsError = true
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = appColors.secondary,
                                contentColor = appColors.onSecondary
                            ),
                            enabled = !isSavingTags,
                            modifier = Modifier.testTag("tag_inspector_save_copy")
                        ) {
                            Text("Save Tagged Copy", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                    }

                    Button(
                        onClick = {
                            val trackNum = trackNumberStr.toIntOrNull() ?: 1
                            isSavingTags = true
                            saveFeedbackMessage = "Writing Vorbis / ID3 tags & verifying..."
                            saveIsError = false
                            coroutineScope.launch {
                                val success = withContext(Dispatchers.IO) {
                                    ModernAudioTagger.embedAllTags(
                                        context = context,
                                        sourceFilePath = track.localFilePath,
                                        title = title,
                                        artist = artist,
                                        album = album,
                                        genre = genre,
                                        year = releaseDate,
                                        lyrics = lyricsText,
                                        artworkUrl = track.albumArtUrl,
                                        trackNumber = trackNum
                                    )
                                }
                                isSavingTags = false
                                if (success) {
                                    saveFeedbackMessage = "Tags verified & written directly into file!"
                                    saveIsError = false
                                    showCopyButton = false
                                    val refreshed = withContext(Dispatchers.IO) {
                                        JaudiotaggerHelper.readDetailedMetadata(context, track.localFilePath, decodeArtworkBitmap = true)
                                    }
                                    codecDetails = refreshed
                                    onSaveTags(track.id, title, artist, album, genre, releaseDate, trackNum, lyricsText)
                                } else {
                                    saveFeedbackMessage = "Direct overwrite blocked by Android storage permissions. Tap 'Save Tagged Copy' to export a tagged version."
                                    saveIsError = true
                                    showCopyButton = true
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = appColors.primary,
                            contentColor = appColors.onPrimary
                        ),
                        enabled = !isSavingTags,
                        modifier = Modifier.testTag("tag_inspector_save")
                    ) {
                        if (isSavingTags) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                color = appColors.onPrimary,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Saving...", fontWeight = FontWeight.Bold)
                        } else {
                            Icon(imageVector = Icons.Default.Save, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Save Tags", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TagInfoSection(
    title: String,
    icon: ImageVector,
    accent: Color,
    testTag: String,
    content: @Composable ColumnScope.() -> Unit
) {
    val appColors = ObsidianTheme.colors
    Surface(
        shape = ObsidianShapes.Dp14,
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
            .obsidianMaterialSurface(
                shape = ObsidianShapes.Dp14,
                containerColor = appColors.surfaceCard,
                borderColor = appColors.surfaceBorder
            )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .background(accent.copy(alpha = 0.14f), ObsidianShapes.Dp7),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(14.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = title,
                    color = accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(appColors.surfaceBorder.copy(alpha = 0.65f))
            )
            Spacer(modifier = Modifier.height(7.dp))
            content()
        }
    }
}

@Composable
private fun TagInfoRow(
    label: String,
    value: String,
    mono: Boolean = false
) {
    val appColors = ObsidianTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = appColors.textMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(112.dp)
        )
        Text(
            text = value.ifBlank { "—" },
            color = appColors.textPrimary,
            fontSize = 11.5.sp,
            fontFamily = if (mono) FontFamily.Monospace else ObsidianTheme.bodyFont,
            fontWeight = FontWeight.Medium,
            lineHeight = 15.sp,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun TagMetaPill(
    text: String,
    contentColor: Color,
    containerColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = containerColor,
        modifier = modifier
    ) {
        Text(
            text = text,
            color = contentColor,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

private fun tagPick(primary: String, fallback: String): String {
    val p = primary.trim()
    if (p.isNotEmpty() && !p.equals("UNKNOWN", ignoreCase = true)) return p
    val f = fallback.trim()
    return f.ifEmpty { "—" }
}

private fun tagFmtDuration(totalSec: Int): String {
    val s = totalSec.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
    } else {
        String.format(Locale.US, "%d:%02d", m, sec)
    }
}

private fun tagFmtBpm(v: Float?): String {
    if (v == null || !v.isFinite() || v <= 0f) return "—"
    return String.format(Locale.US, "%.1f BPM", v)
}

private fun tagFmtNumber(v: Float?, unit: String = "", decimals: Int = 2, signed: Boolean = true): String {
    if (v == null || !v.isFinite()) return "—"
    val pattern = if (signed) "%+.${decimals.coerceIn(0, 6)}f" else "%.${decimals.coerceIn(0, 6)}f"
    val num = String.format(Locale.US, pattern, v)
    return if (unit.isBlank()) num else "$num $unit"
}

private fun tagFmtSigned(v: Float?, unit: String = ""): String = tagFmtNumber(v, unit, decimals = 2, signed = true)

private fun tagFmtTimestamp(ts: Long): String {
    if (ts <= 0L) return "—"
    return try {
        java.text.SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.getDefault()).format(Date(ts))
    } catch (_: Throwable) {
        ts.toString()
    }
}

private fun tagFmtBytes(bytes: Long): String {
    if (bytes <= 0L) return "—"
    return when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}

private fun tagFmtMb(mb: Float): String {
    if (!mb.isFinite() || mb <= 0f) return "—"
    return String.format(Locale.US, "%.2f MB", mb)
}

@Composable
private fun TagTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    maxLines: Int = 1,
    testTag: String = ""
) {
    val appColors = ObsidianTheme.colors
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = 11.5.sp) },
        singleLine = singleLine,
        maxLines = maxLines,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = appColors.primary,
            unfocusedBorderColor = appColors.surfaceBorder,
            focusedTextColor = appColors.textPrimary,
            unfocusedTextColor = appColors.textPrimary,
            focusedLabelColor = appColors.primary,
            unfocusedLabelColor = appColors.textSecondary,
            focusedContainerColor = appColors.surfaceCard,
            unfocusedContainerColor = appColors.surfaceCard
        ),
        shape = ObsidianShapes.Dp8,
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag)
    )
}
