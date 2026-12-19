package com.anuj.obsidian.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Stop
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.nas.DlnaCastManager
import com.anuj.obsidian.data.remote.nas.DlnaRendererDevice
import com.anuj.obsidian.ui.theme.ErrorRed
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import kotlinx.coroutines.launch
import com.anuj.obsidian.ui.components.mornye.MornyeOutlinedButton
import com.anuj.obsidian.ui.components.mornye.MornyeCircularProgress
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeDragHandle
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DlnaCastSheet(
    currentTrack: DownloadedTrack?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colors = ObsidianTheme.colors

    val devices by DlnaCastManager.devices.collectAsStateWithLifecycle()
    val activeDevice by DlnaCastManager.activeDevice.collectAsStateWithLifecycle()
    val isDiscovering by DlnaCastManager.isDiscovering.collectAsStateWithLifecycle()
    val castStatus by DlnaCastManager.castStatus.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        if (devices.isEmpty() && !isDiscovering) {
            DlnaCastManager.discoverDevices(context)
        }
    }

    MornyeModalBottomSheet(dragHandle = { MornyeDragHandle() },
            
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        contentColor = colors.textPrimary,
        shape = ObsidianShapes.SheetTop28
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .testTag("dlna_cast_sheet")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(colors.primary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (activeDevice != null) Icons.Default.CastConnected else Icons.Default.Cast,
                            contentDescription = "DLNA Cast",
                            tint = colors.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "DLNA / UPnP Network Cast",
                            fontFamily = ObsidianTheme.displayFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Bit-perfect LAN streaming via AVTransport:1",
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = 10.sp,
                            color = colors.textSecondary
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    MornyeIconButton(
                        onClick = {
                            DlnaCastManager.discoverDevices(context)
                        },
                        enabled = !isDiscovering,
                        modifier = Modifier.testTag("dlna_scan_button")
                    ) {
                        if (isDiscovering) {
                            MornyeCircularProgress(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = colors.primary
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Rescan LAN Renderers",
                                tint = colors.textSecondary
                            )
                        }
                    }
                    MornyeIconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("dlna_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close DLNA Sheet",
                            tint = colors.textMuted
                        )
                    }
                }
            }

            if (castStatus.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    color = Color.Transparent,
                    shape = ObsidianShapes.Dp10,
                    modifier = Modifier
                        .fillMaxWidth()
                        .obsidianMaterialSurface(
                            shape = ObsidianShapes.Dp10,
                            containerColor = colors.surfaceCard
                        )
                ) {
                    Text(
                        text = castStatus,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 11.sp,
                        color = colors.primary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (activeDevice != null) {
                Surface(
                    color = Color.Transparent,
                    shape = ObsidianShapes.Dp14,
                    modifier = Modifier
                        .fillMaxWidth()
                        .obsidianMaterialSurface(
                            shape = ObsidianShapes.Dp14,
                            containerColor = colors.surfaceCard,
                            elevated = true,
                            accentTint = colors.primary,
                            accentBlend = 0.14f,
                            borderColor = colors.primary.copy(alpha = 0.48f)
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "ACTIVE RENDERER",
                                fontFamily = ObsidianTheme.monoFont,
                                fontWeight = FontWeight.Bold,
                                fontSize = 9.sp,
                                color = colors.primary
                            )
                            Text(
                                text = activeDevice?.friendlyName.orEmpty(),
                                fontFamily = ObsidianTheme.bodyFont,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        MornyeOutlinedButton(
                            onClick = {
                                scope.launch {
                                    DlnaCastManager.stopCast()
                                }
                            },
                            border = BorderStroke(1.dp, ErrorRed),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = ErrorRed
                            ),
                            modifier = Modifier.testTag("dlna_stop_cast_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Stop,
                                contentDescription = "Stop Casting",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Stop", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            if (devices.isEmpty()) {
                Surface(
                    color = Color.Transparent,
                    shape = ObsidianShapes.Dp14,
                    modifier = Modifier
                        .fillMaxWidth()
                        .obsidianMaterialSurface(
                            shape = ObsidianShapes.Dp14,
                            containerColor = colors.surfaceCard
                        )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Default.Speaker,
                            contentDescription = null,
                            tint = colors.textMuted,
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = if (isDiscovering) "Scanning local network via SSDP multicast..." else "No DLNA / UPnP MediaRenderers discovered",
                            fontFamily = ObsidianTheme.bodyFont,
                            fontWeight = FontWeight.Medium,
                            fontSize = 13.sp,
                            color = colors.textSecondary
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        MornyeButton(
                            onClick = {
                                DlnaCastManager.discoverDevices(context)
                            },
                            enabled = !isDiscovering,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.primary,
                                contentColor = colors.onPrimary
                            )
                        ) {
                            Text("Scan LAN Renderers", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    itemsIndexed(
                        items = devices,
                        key = { index, device -> "dlna_${device.usn}_$index" },
                        contentType = { _, _ -> "dlna_renderer" }
                    ) { _, renderer ->
                        DlnaRendererRow(
                            renderer = renderer,
                            isActive = activeDevice?.usn == renderer.usn,
                            canCastTrack = currentTrack != null,
                            onCast = {
                                val track = currentTrack ?: return@DlnaRendererRow
                                scope.launch {
                                    DlnaCastManager.castTrack(context, renderer, track)
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DlnaRendererRow(
    renderer: DlnaRendererDevice,
    isActive: Boolean,
    canCastTrack: Boolean,
    onCast: () -> Unit
) {
    val colors = ObsidianTheme.colors
    Surface(
        color = Color.Transparent,
        shape = ObsidianShapes.Dp14,
        modifier = Modifier
            .fillMaxWidth()
            .obsidianMaterialSurface(
                shape = ObsidianShapes.Dp14,
                containerColor = colors.surfaceCard,
                elevated = isActive,
                accentTint = if (isActive) colors.primary else null,
                accentBlend = if (isActive) 0.14f else 0f,
                borderColor = if (isActive) colors.primary.copy(alpha = 0.48f) else null
            )
            .clickable(enabled = canCastTrack) { onCast() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = if (isActive) Icons.Default.CastConnected else Icons.Default.Speaker,
                    contentDescription = null,
                    tint = if (isActive) colors.primary else colors.textSecondary,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = renderer.friendlyName,
                        fontFamily = ObsidianTheme.bodyFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${renderer.protocolLabel} • ${renderer.hostIp}",
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 10.sp,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            MornyeButton(
                onClick = onCast,
                enabled = canCastTrack,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isActive) colors.secondary else colors.primary,
                    contentColor = colors.onPrimary
                )
            ) {
                Text(
                    text = if (isActive) "Casting" else "Cast Track",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
