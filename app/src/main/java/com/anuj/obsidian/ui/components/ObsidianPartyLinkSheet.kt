package com.anuj.obsidian.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WifiTethering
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.remote.partylink.ObsidianPartyLinkManager
import com.anuj.obsidian.data.remote.partylink.PartyLinkRole
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import kotlin.math.abs
import com.anuj.obsidian.ui.components.mornye.MornyeOutlinedButton
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeSurface
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObsidianPartyLinkSheet(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = ObsidianTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val role by ObsidianPartyLinkManager.role.collectAsStateWithLifecycle()
    val discoveredRooms by ObsidianPartyLinkManager.discoveredRooms.collectAsStateWithLifecycle()
    val activeRoom by ObsidianPartyLinkManager.activeRoom.collectAsStateWithLifecycle()
    val syncStatus by ObsidianPartyLinkManager.syncStatus.collectAsStateWithLifecycle()
    val driftMs by ObsidianPartyLinkManager.driftMs.collectAsStateWithLifecycle()
    val hostWebUrl by ObsidianPartyLinkManager.hostWebUrl.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        if (role == PartyLinkRole.OFF) {
            ObsidianPartyLinkManager.startDiscoveryAndGuestListener(context)
        }
    }

    MornyeModalBottomSheet(shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Groups,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(26.dp)
                    )
                    Column {
                        Text(
                            text = "AUVELIS PARTY LINK",
                            color = colors.primary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 1.1.sp
                        )
                        Text(
                            text = "Multi-Room Wi-Fi Sync Play",
                            color = colors.textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                MornyeIconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("party_link_close_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close Party Link",
                        tint = colors.textSecondary
                    )
                }
            }

            // Status & Phase Lock Banner
            Surface(
                shape = ObsidianShapes.Dp14,
                color = Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = ObsidianShapes.Dp14,
                        containerColor = colors.surfaceCard,
                        borderColor = if (role != PartyLinkRole.OFF) colors.primary.copy(alpha = 0.4f) else colors.surfaceBorder,
                        elevated = role != PartyLinkRole.OFF,
                        accentTint = if (role != PartyLinkRole.OFF) colors.primary else null,
                        accentBlend = 0.08f
                    )
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "ROLE: ${role.name}",
                            color = colors.primary,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                        if (role == PartyLinkRole.GUEST) {
                            Text(
                                text = "CLOCK DRIFT: ${if (driftMs >= 0) "+$driftMs" else "$driftMs"} ms",
                                color = if (abs(driftMs) < 35L) colors.primary else colors.secondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Text(
                        text = syncStatus,
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )

                    if (role == PartyLinkRole.HOST && hostWebUrl.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Deterministic Visual Matrix Code for LAN Host URL
                            MornyeSurface(
                                shape = ObsidianShapes.Dp10,
                                color = colors.surfaceElevated,
                                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.4f)),
                                modifier = Modifier.size(72.dp)
                            ) {
                                Canvas(modifier = Modifier.fillMaxSize().padding(8.dp)) {
                                    val grid = 9
                                    val cellW = size.width / grid
                                    val cellH = size.height / grid
                                    val hash = hostWebUrl.hashCode()
                                    for (r in 0 until grid) {
                                        for (c in 0 until grid) {
                                            val isCorner = (r < 2 && c < 2) || (r < 2 && c >= grid - 2) || (r >= grid - 2 && c < 2)
                                            val bit = ((hash ushr ((r * grid + c) % 31)) and 1) == 1
                                            if (isCorner || bit) {
                                                drawRect(
                                                    color = if (isCorner) colors.primary else colors.textPrimary,
                                                    topLeft = Offset(c * cellW, r * cellH),
                                                    size = Size(cellW * 0.85f, cellH * 0.85f)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                val tokenizedEndpoint = ObsidianPartyLinkManager.getActiveStreamEndpointUrl()
                                    .ifBlank { "$hostWebUrl/live-audio" }
                                Text(
                                    text = "Direct LAN Audio Endpoint (Session Token Protected)",
                                    color = colors.textSecondary,
                                    fontSize = 11.5.sp
                                )
                                Text(
                                    text = tokenizedEndpoint,
                                    color = colors.primary,
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2
                                )
                                Text(
                                    text = "Anyone on the same Wi-Fi/hotspot can discover and join while hosting is active.",
                                    color = colors.textMuted,
                                    fontSize = 10.5.sp
                                )
                                Spacer(Modifier.height(4.dp))
                                MornyeOutlinedButton(
                                    onClick = {
                                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cb?.setPrimaryClip(ClipData.newPlainText("Auvelis Party Link", tokenizedEndpoint))
                                        Toast.makeText(context, "Copied LAN stream URL", Toast.LENGTH_SHORT).show()
                                    },
                                    shape = ObsidianShapes.Dp8,
                                    modifier = Modifier.defaultMinSize(minHeight = 36.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Copy Stream Link", fontSize = 11.5.sp)
                                }
                            }
                        }
                    }
                }
            }

            // Host / Stop Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MornyeButton(
                    onClick = {
                        ObsidianPartyLinkManager.startHosting(context)
                        Toast.makeText(context, "Started Hosting Auvelis Party Link", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primary,
                        contentColor = colors.onPrimary
                    ),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("party_link_host_btn")
                ) {
                    Icon(Icons.Default.WifiTethering, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (role == PartyLinkRole.HOST) "Restart Host" else "Host LAN Party",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }

                if (role != PartyLinkRole.OFF) {
                    MornyeOutlinedButton(
                        onClick = {
                            ObsidianPartyLinkManager.stopPartyLink()
                            Toast.makeText(context, "Stopped Party Link", Toast.LENGTH_SHORT).show()
                        },
                        shape = ObsidianShapes.Dp12,
                        border = BorderStroke(1.dp, colors.secondary),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("party_link_stop_btn")
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null, tint = colors.secondary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Disconnect", color = colors.secondary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }

            // Discovered LAN Rooms List
            Text(
                text = "DISCOVERED WI-FI ROOMS (${discoveredRooms.size})",
                color = colors.textMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )

            if (discoveredRooms.isEmpty()) {
                Surface(
                    shape = ObsidianShapes.Dp12,
                    color = Color.Transparent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .obsidianMaterialSurface(
                            shape = ObsidianShapes.Dp12,
                            containerColor = colors.surfaceCard,
                            borderColor = colors.surfaceBorder
                        )
                ) {
                    Text(
                        text = "No other Auvelis Party Link hosts detected on this Wi-Fi network yet. Tap 'Host LAN Party' on one device and open this sheet on another device on the same Wi-Fi/hotspot.",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    itemsIndexed(
                        items = discoveredRooms,
                        key = { index, room -> "room_${room.hostId}_${room.hostIp}_$index" },
                        contentType = { _, _ -> "party_link_room" }
                    ) { _, room ->
                        val isJoined = activeRoom?.hostId == room.hostId && role == PartyLinkRole.GUEST
                        Surface(
                            shape = ObsidianShapes.Dp12,
                            color = Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .obsidianMaterialSurface(
                                    shape = ObsidianShapes.Dp12,
                                    containerColor = colors.surfaceCard,
                                    borderColor = if (isJoined) colors.primary else colors.surfaceBorder,
                                    elevated = isJoined,
                                    accentTint = if (isJoined) colors.primary else null,
                                    accentBlend = 0.14f
                                )
                                .clickable {
                                    ObsidianPartyLinkManager.joinRoom(context, room)
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${room.hostName} (${room.hostIp})",
                                        color = colors.textPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "♪ ${room.trackTitle} • ${room.trackArtist}",
                                        color = colors.primary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                MornyeButton(
                                    onClick = { ObsidianPartyLinkManager.joinRoom(context, room) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isJoined) colors.secondary else colors.primary,
                                        contentColor = colors.onPrimary
                                    ),
                                    shape = ObsidianShapes.Dp10,
                                    modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = if (isJoined) "Synced" else "Join Sync",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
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
