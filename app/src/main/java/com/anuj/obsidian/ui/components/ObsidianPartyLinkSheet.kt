package com.anuj.obsidian.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.remote.partylink.ObsidianPartyLinkManager
import com.anuj.obsidian.data.remote.partylink.PartyLinkRole
import com.anuj.obsidian.data.remote.partylink.PartyLinkRoomInfo
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlin.math.abs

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
    val hostPin by ObsidianPartyLinkManager.hostPin.collectAsStateWithLifecycle()
    var guestPin by remember { mutableStateOf("") }

    fun joinDiscoveredRoom(room: PartyLinkRoomInfo) {
        if (guestPin.length !in 4..6) {
            Toast.makeText(context, "Enter the 4-6 digit Room PIN shown by the host", Toast.LENGTH_SHORT).show()
            return
        }
        ObsidianPartyLinkManager.joinRoom(context, room, guestPin)
    }

    LaunchedEffect(Unit) {
        if (role == PartyLinkRole.OFF) {
            ObsidianPartyLinkManager.startDiscoveryAndGuestListener(context)
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            // Don't leave the discovery loop and UDP socket running after the sheet closes.
            if (ObsidianPartyLinkManager.role.value == PartyLinkRole.OFF) {
                ObsidianPartyLinkManager.stopPartyLink()
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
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
                IconButton(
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
                border = BorderStroke(0.75.dp, if (role != PartyLinkRole.OFF) MaterialTheme.colorScheme.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                color = if (role != PartyLinkRole.OFF) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                modifier = Modifier
                    .fillMaxWidth()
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
                            Surface(
                                shape = ObsidianShapes.Dp10,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                border = BorderStroke(0.75.dp, colors.primary.copy(alpha = 0.30f)),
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
                                    text = "Nearby devices can discover this room, but they still need this PIN to join and sync.",
                                    color = colors.textMuted,
                                    fontSize = 10.sp
                                )
                                if (hostPin.isNotBlank()) {
                                    Text(
                                        text = "Room PIN: $hostPin",
                                        color = colors.primary,
                                        fontSize = 11.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                OutlinedButton(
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
                Button(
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
                    OutlinedButton(
                        onClick = {
                            ObsidianPartyLinkManager.stopPartyLink()
                            Toast.makeText(context, "Stopped Party Link", Toast.LENGTH_SHORT).show()
                        },
                        shape = ObsidianShapes.Dp12,
                        border = BorderStroke(0.75.dp, colors.secondary.copy(alpha = 0.30f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.secondary.copy(alpha = 0.16f),
                            contentColor = colors.secondary
                        ),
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

            OutlinedTextField(
                value = guestPin,
                onValueChange = { guestPin = it.filter { c -> c.isDigit() }.take(6) },
                label = { Text("Room PIN (shown by the host)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("party_link_guest_pin_field")
            )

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
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                    modifier = Modifier
                        .fillMaxWidth()
                ) {
                    Text(
                        text = "No other Auvelis Party Link hosts detected on this Wi-Fi network yet. Tap 'Host LAN Party' on one device and open this sheet on another device on the same Wi-Fi/hotspot.",
                        color = colors.textSecondary,
                        fontSize = 11.5.sp,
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
                            border = BorderStroke(0.75.dp, if (isJoined) MaterialTheme.colorScheme.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                            color = if (isJoined) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    joinDiscoveredRoom(room)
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
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Button(
                                    onClick = { joinDiscoveredRoom(room) },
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
                                        fontSize = 11.5.sp,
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
