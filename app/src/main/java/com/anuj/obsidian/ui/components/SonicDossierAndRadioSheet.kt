package com.anuj.obsidian.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.repository.ArtistAlbumDossier
import com.anuj.obsidian.data.repository.SonicRadioCandidate
import com.anuj.obsidian.data.repository.SonicSimilarityAndDossierEngine
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.util.formatFixed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeDragHandle
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

private val SonicStudioTabLabels = listOf("Offline Sonic Radio", "Artist & Album Dossier")
private val SonicCardShape = ObsidianShapes.Dp14
private val SonicTrackShape = ObsidianShapes.Dp12
private val SonicTabChipShape = ObsidianShapes.Dp10
private val SonicPercentBadgeShape = ObsidianShapes.Dp8

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SonicDossierAndRadioSheet(
    seedTrack: DownloadedTrack,
    allLibraryTracks: List<DownloadedTrack>,
    onStartSonicRadio: (List<DownloadedTrack>) -> Unit,
    onPlayTrack: (DownloadedTrack) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = ObsidianTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activeTab by remember { mutableIntStateOf(0) } // 0 = Sonic Radio, 1 = Artist & Album Dossier

    val useAsyncRadio = allLibraryTracks.size > 150
    val syncRadioCandidates = remember(seedTrack.id, allLibraryTracks, useAsyncRadio) {
        if (useAsyncRadio) {
            null
        } else {
            SonicSimilarityAndDossierEngine.generateSonicSimilarRadio(
                seedTrack = seedTrack,
                library = allLibraryTracks,
                maxTracks = 25
            )
        }
    }
    var asyncRadioCandidates by remember { mutableStateOf<List<SonicRadioCandidate>>(emptyList()) }
    LaunchedEffect(seedTrack.id, allLibraryTracks, useAsyncRadio) {
        if (useAsyncRadio) {
            asyncRadioCandidates = withContext(Dispatchers.Default) {
                SonicSimilarityAndDossierEngine.generateSonicSimilarRadio(
                    seedTrack = seedTrack,
                    library = allLibraryTracks,
                    maxTracks = 25
                )
            }
        }
    }
    val radioCandidates: List<SonicRadioCandidate> = syncRadioCandidates ?: asyncRadioCandidates

    var dossier by remember(seedTrack.id) { mutableStateOf<ArtistAlbumDossier?>(null) }

    LaunchedEffect(seedTrack.id, allLibraryTracks.size) {
        dossier = SonicSimilarityAndDossierEngine.buildOrFetchDossier(
            context = context,
            seedTrack = seedTrack,
            library = allLibraryTracks
        )
    }

    MornyeModalBottomSheet(shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            dragHandle = { MornyeDragHandle() },
            
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        contentColor = colors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("sonic_dossier_radio_sheet")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .graphicsLayer {
                                shape = CircleShape
                                clip = true
                            }
                            .background(colors.primary.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (activeTab == 0) Icons.Default.Radio else Icons.Default.Info,
                            contentDescription = "Sonic Radio and Dossier",
                            tint = colors.primary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Sonic Intelligence Studio",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "${seedTrack.title} • ${seedTrack.artist}",
                            fontSize = 12.sp,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                MornyeIconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_sonic_dossier_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close Sonic Intelligence Studio",
                        tint = colors.textMuted
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Mode switcher tabs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = SonicCardShape,
                        containerColor = colors.surfaceCard,
                        borderColor = colors.surfaceBorder
                    )
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SonicStudioTabLabels.forEachIndexed { idx, label ->
                    val selected = activeTab == idx
                    Surface(
                        color = if (selected) colors.primary else Color.Transparent,
                        shape = SonicTabChipShape,
                        modifier = Modifier
                            .weight(1f)
                            .clickable { activeTab = idx }
                            .testTag("sonic_tab_$idx")
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (selected) colors.background else colors.textSecondary,
                            modifier = Modifier.padding(vertical = 10.dp),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (activeTab == 0) {
                MornyeButton(
                    onClick = {
                        val radioQueue = listOf(seedTrack) + radioCandidates.map { it.track }
                        onStartSonicRadio(radioQueue)
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primary,
                        contentColor = colors.background
                    ),
                    shape = SonicCardShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("start_sonic_radio_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = "Launch Sonic Radio",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Start Acoustic Sonic Radio (${radioCandidates.size + 1} Tracks)",
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(
                        radioCandidates,
                        key = { index, item ->
                            if (item.track.id > 0L) "radio_${item.track.id}_$index" else "radio_${item.track.localFilePath.ifBlank { "${item.track.title}_${item.track.artist}" }}_$index"
                        },
                        contentType = { _, _ -> "sonic_radio_candidate" }
                    ) { index, candidate ->
                        Surface(
                            color = Color.Transparent,
                            shape = SonicTrackShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .obsidianMaterialSurface(
                                    shape = SonicTrackShape,
                                    containerColor = colors.surfaceCard,
                                    borderColor = colors.surfaceBorder
                                )
                                .clickable {
                                    onPlayTrack(candidate.track)
                                    onDismiss()
                                }
                                .testTag("sonic_radio_candidate_$index")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${index + 1}. ${candidate.track.title}",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${candidate.track.artist} • ${candidate.matchReasonBadge}",
                                        fontSize = 11.sp,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Surface(
                                    color = colors.primary.copy(alpha = 0.22f),
                                    shape = SonicPercentBadgeShape
                                ) {
                                    Text(
                                        text = "${candidate.similarityPercent}%",
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.primary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                val activeDossier = dossier
                if (activeDossier != null) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(380.dp),
                        contentPadding = PaddingValues(bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item(key = "dossier_bio_card", contentType = "dossier_bio_card") {
                            Surface(
                                color = Color.Transparent,
                                shape = SonicCardShape,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .obsidianMaterialSurface(
                                        shape = SonicCardShape,
                                        containerColor = colors.surfaceCard,
                                        borderColor = colors.primary.copy(alpha = 0.35f),
                                        elevated = true,
                                        accentTint = colors.primary,
                                        accentBlend = 0.08f
                                    )
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Text(
                                        text = activeDossier.artistName,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.textPrimary
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = activeDossier.biographySummary,
                                        fontSize = 13.sp,
                                        color = colors.textSecondary,
                                        lineHeight = 19.sp
                                    )
                                }
                            }
                        }

                        item(key = "dossier_telemetry_card", contentType = "dossier_telemetry_card") {
                            Surface(
                                color = Color.Transparent,
                                shape = SonicCardShape,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .obsidianMaterialSurface(
                                        shape = SonicCardShape,
                                        containerColor = colors.surfaceCard,
                                        borderColor = colors.surfaceBorder
                                    )
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Default.GraphicEq,
                                            contentDescription = "Acoustic Profile",
                                            tint = colors.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Album Acoustic Telemetry • ${activeDossier.albumName}",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.textPrimary
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(10.dp))
                                    val losslessPct = if (activeDossier.totalLibraryTracks > 0) {
                                        (activeDossier.losslessCount * 100) / activeDossier.totalLibraryTracks
                                    } else {
                                        100
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        DossierStatPill("DOMINANT KEY", activeDossier.dominantKey)
                                        DossierStatPill(
                                            "AVG BPM",
                                            if (activeDossier.averageBpm > 0) "${activeDossier.averageBpm}" else "120"
                                        )
                                        DossierStatPill(
                                            "AVG LUFS",
                                            "${formatFixed(activeDossier.averageLufs, 1)} dB"
                                        )
                                        DossierStatPill("LOSSLESS", "$losslessPct%")
                                    }
                                }
                            }
                        }

                        if (activeDossier.discographyYears.isNotEmpty()) {
                            item(key = "dossier_discography_card", contentType = "dossier_discography_card") {
                                Surface(
                                    color = Color.Transparent,
                                    shape = SonicCardShape,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .obsidianMaterialSurface(
                                            shape = SonicCardShape,
                                            containerColor = colors.surfaceCard,
                                            borderColor = colors.surfaceBorder
                                        )
                                ) {
                                    Column(modifier = Modifier.padding(14.dp)) {
                                        Text(
                                            text = "Local Discography (${activeDossier.totalLibraryTracks} Tracks)",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.textPrimary
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        activeDossier.discographyYears.forEach { (yr, alb) ->
                                            Text(
                                                text = "• [$yr] $alb",
                                                fontSize = 12.sp,
                                                color = colors.textSecondary,
                                                modifier = Modifier.padding(vertical = 2.dp)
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
}

@Composable
private fun DossierStatPill(label: String, value: String) {
    val colors = ObsidianTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = colors.textMuted
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = colors.primary
        )
    }
}
