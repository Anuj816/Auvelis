package com.anuj.obsidian.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.audio.fingerprint.EnrichmentResultItem
import com.anuj.obsidian.audio.fingerprint.LibraryMetadataEnricher
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MetadataEnrichmentSheet(
    enricher: LibraryMetadataEnricher,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val appColors = ObsidianTheme.colors
    val progressState by enricher.progress.collectAsStateWithLifecycle()

    var tracksNeedingEnrichment by remember { mutableStateOf<List<DownloadedTrack>>(emptyList()) }
    var isLoadingList by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        isLoadingList = true
        tracksNeedingEnrichment = enricher.getTracksNeedingEnrichment()
        isLoadingList = false
    }

    ModalBottomSheet(
        onDismissRequest = {
            if (!progressState.isRunning) {
                onDismiss()
            }
        },
        containerColor = appColors.surface,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .width(42.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(appColors.textMuted.copy(alpha = 0.45f))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 36.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(appColors.primary.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "AUDIO FINGERPRINT ENRICHER",
                            color = appColors.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp
                        )
                        Text(
                            text = "AcoustID & MusicBrainz Studio Catalog",
                            color = appColors.textSecondary,
                            fontSize = 11.sp
                        )
                    }
                }

                IconButton(
                    onClick = {
                        if (progressState.isRunning) {
                            enricher.cancelEnrichment()
                        }
                        onDismiss()
                    },
                    modifier = Modifier.size(48.dp).testTag("close_enrichment_sheet")
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = appColors.textMuted, modifier = Modifier.size(20.dp))
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Progress Banner
            if (progressState.isRunning) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .obsidianMaterialSurface(
                            shape = RoundedCornerShape(14.dp),
                            containerColor = appColors.surfaceCard,
                            borderColor = appColors.primary.copy(alpha = 0.4f),
                            elevated = true,
                            accentTint = appColors.primary,
                            accentBlend = 0.08f
                        ),
                    shape = RoundedCornerShape(14.dp),
                    color = Color.Transparent
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "ANALYZING ACOUSTIC SPECTRUM...",
                                color = appColors.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            )
                            Text(
                                text = "${progressState.processedCount} / ${progressState.totalTracks}",
                                color = appColors.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        val progressFraction = if (progressState.totalTracks > 0) {
                            progressState.processedCount.toFloat() / progressState.totalTracks
                        } else 0f

                        LinearProgressIndicator(
                            progress = { progressFraction },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                            color = appColors.primary,
                            trackColor = appColors.surfaceElevated
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = progressState.currentStatusText,
                            color = appColors.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        Button(
                            onClick = { enricher.cancelEnrichment() },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.align(Alignment.End).height(36.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Stop Scan", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else if (progressState.isDone) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .obsidianMaterialSurface(
                            shape = RoundedCornerShape(14.dp),
                            containerColor = appColors.surfaceCard,
                            borderColor = appColors.goldAccent.copy(alpha = 0.4f),
                            elevated = true,
                            accentTint = appColors.goldAccent,
                            accentBlend = 0.08f
                        ),
                    shape = RoundedCornerShape(14.dp),
                    color = Color.Transparent
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = appColors.goldAccent,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Enrichment Complete",
                                color = appColors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${progressState.updatedCount} tracks identified and enriched with studio metadata and Hi-Res art.",
                                color = appColors.textSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            } else {
                // Intro card with stats
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .obsidianMaterialSurface(
                            shape = RoundedCornerShape(14.dp),
                            containerColor = appColors.surfaceCard,
                            borderColor = appColors.surfaceBorder
                        ),
                    shape = RoundedCornerShape(14.dp),
                    color = Color.Transparent
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${tracksNeedingEnrichment.size} Tracks Need Enrichment",
                                color = appColors.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Uses acoustic peak fingerprints to identify Unknown Artists, missing album art, release years, and synced lyrics.",
                                color = appColors.textSecondary,
                                fontSize = 12.sp,
                                lineHeight = 16.sp
                            )
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Button(
                            onClick = {
                                enricher.startBatchEnrichment(tracksNeedingEnrichment, autoApply = true)
                            },
                            enabled = tracksNeedingEnrichment.isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = appColors.primary,
                                contentColor = appColors.onPrimary
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("start_auto_enrichment_button")
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Enrich All", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Results / Track List
            val displayResults = progressState.enrichedResults
            if (displayResults.isNotEmpty()) {
                Text(
                    text = "IDENTIFIED TRACKS (${displayResults.size})",
                    color = appColors.textMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
                Spacer(modifier = Modifier.height(8.dp))

                LazyColumn(
                    modifier = Modifier.fillMaxWidth().height(320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(
                        displayResults,
                        key = { index, item ->
                            val tr = item.originalTrack
                            if (tr.id > 0L) "enrich_res_${tr.id}_$index" else "enrich_res_${tr.localFilePath.ifBlank { "${tr.title}_${tr.artist}" }}_$index"
                        }
                    ) { _, item ->
                        EnrichmentResultRow(item = item, onApply = {
                            coroutineScope.launch {
                                enricher.applyEnrichedMetadata(item.originalTrack, item.identifiedMetadata)
                            }
                        })
                    }
                }
            } else if (isLoadingList) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(180.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = appColors.primary, modifier = Modifier.size(32.dp))
                }
            } else if (tracksNeedingEnrichment.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(160.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "All library tracks are fully enriched!",
                            color = appColors.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Every song has complete metadata and album art.",
                            color = appColors.textSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
            } else {
                Text(
                    text = "TRACKS PENDING IDENTIFICATION (${tracksNeedingEnrichment.size})",
                    color = appColors.textMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
                Spacer(modifier = Modifier.height(8.dp))

                LazyColumn(
                    modifier = Modifier.fillMaxWidth().height(280.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(
                        tracksNeedingEnrichment,
                        key = { index, track ->
                            if (track.id > 0L) "enrich_pend_${track.id}_$index" else "enrich_pend_${track.localFilePath.ifBlank { "${track.title}_${track.artist}" }}_$index"
                        }
                    ) { _, track ->
                        PendingTrackRow(track = track, onIdentifySingle = {
                            enricher.startBatchEnrichment(listOf(track), autoApply = true)
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun EnrichmentResultRow(
    item: EnrichmentResultItem,
    onApply: () -> Unit
) {
    val meta = item.identifiedMetadata
    val orig = item.originalTrack
    val appColors = ObsidianTheme.colors

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .obsidianMaterialSurface(
                shape = RoundedCornerShape(12.dp),
                containerColor = appColors.surfaceCard,
                borderColor = if (item.isApplied) appColors.primary.copy(alpha = 0.4f) else appColors.surfaceBorder,
                elevated = item.isApplied,
                accentTint = if (item.isApplied) appColors.primary else null,
                accentBlend = 0.08f
            ),
        shape = RoundedCornerShape(12.dp),
        color = Color.Transparent
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Artwork
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(appColors.surfaceElevated),
                contentAlignment = Alignment.Center
            ) {
                if (meta.albumArtUrl.isNotBlank()) {
                    val context = LocalContext.current
                    val artRequest = remember(context, meta.albumArtUrl) {
                        ImageRequest.Builder(context)
                            .data(meta.albumArtUrl)
                            .memoryCacheKey("enrich_thumb_${meta.albumArtUrl}")
                            .size(128)
                            .precision(coil.size.Precision.INEXACT)
                            .allowRgb565(true)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = artRequest,
                        contentDescription = meta.album,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(Icons.Default.MusicNote, contentDescription = null, tint = appColors.textMuted)
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = meta.title.ifBlank { orig.title },
                    color = appColors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${meta.artist.ifBlank { orig.artist }} • ${meta.album.ifBlank { orig.album }}",
                    color = appColors.textSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (meta.serviceSource.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = meta.serviceSource,
                            color = appColors.primary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium
                        )
                        if (meta.releaseYear.isNotBlank()) {
                            Text(
                                text = " • ${meta.releaseYear}",
                                color = appColors.goldAccent,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            if (item.isApplied) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = "Applied",
                    tint = appColors.primary,
                    modifier = Modifier.size(22.dp)
                )
            } else if (item.errorMessage != null) {
                Text(
                    text = "No match",
                    color = appColors.textMuted,
                    fontSize = 11.sp
                )
            } else {
                Button(
                    onClick = onApply,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.primary,
                        contentColor = appColors.onPrimary
                    ),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text("Apply", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun PendingTrackRow(
    track: DownloadedTrack,
    onIdentifySingle: () -> Unit
) {
    val appColors = ObsidianTheme.colors

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .obsidianMaterialSurface(
                shape = RoundedCornerShape(10.dp),
                containerColor = appColors.surfaceCard,
                borderColor = appColors.surfaceBorder
            ),
        shape = RoundedCornerShape(10.dp),
        color = Color.Transparent
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(appColors.surfaceElevated),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.GraphicEq, contentDescription = null, tint = appColors.primary.copy(alpha = 0.7f), modifier = Modifier.size(20.dp))
            }

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = appColors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${track.artist} • ${track.format}",
                    color = appColors.textSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            OutlinedButton(
                onClick = onIdentifySingle,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, appColors.primary.copy(alpha = 0.6f)),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(34.dp)
            ) {
                Text("Identify", color = appColors.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
