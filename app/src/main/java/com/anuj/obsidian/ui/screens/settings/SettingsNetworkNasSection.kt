package com.anuj.obsidian.ui.screens.settings

import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.MaterialTheme
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.remote.nas.NasServerConfig
import com.anuj.obsidian.data.remote.nas.NetworkMusicServerManager
import com.anuj.obsidian.data.remote.nas.ServerType
import com.anuj.obsidian.data.remote.nas.SubsonicClient
import com.anuj.obsidian.data.remote.nas.WebDavClient
import com.anuj.obsidian.ui.theme.ErrorRed
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.launch
import java.util.UUID

fun LazyListScope.settingsNetworkNasSection(
    viewModel: com.anuj.obsidian.ui.ObsidianViewModel? = null
) {
    item {
        NetworkNasContent(viewModel)
    }
}

@Composable
fun NetworkNasContent(viewModel: com.anuj.obsidian.ui.ObsidianViewModel? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = ObsidianTheme.colors
    val servers by NetworkMusicServerManager.servers.collectAsStateWithLifecycle()

    var showAddDialog by remember { mutableStateOf(false) }
    var serverName by remember { mutableStateOf("") }
    var serverUrl by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf(ServerType.SUBSONIC) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var isTesting by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SettingsStudioSectionHeader(
            overline = "SELF-HOSTED CLOUD STREAMING",
            title = "Network & NAS Audio",
            subtitle = "Stream lossless FLAC libraries directly from Subsonic, Navidrome & WebDAV",
            icon = Icons.Default.CloudQueue,
            badgeText = "${servers.size} SERVERS"
        )

        SettingsStudioCard(
            title = "Configured Music Servers",
            subtitle = "Direct bit-perfect streaming over LAN, Tailscale or HTTPS",
            icon = Icons.Default.Dns,
            trailingHeaderContent = {
                Button(
                    onClick = {
                        showAddDialog = !showAddDialog
                        testResult = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (showAddDialog) MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f) else colors.primary,
                        contentColor = if (showAddDialog) colors.textPrimary else colors.onPrimary
                    ),
                    shape = ObsidianShapes.Dp10,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = if (showAddDialog) Icons.Default.CloudQueue else Icons.Default.Add,
                        contentDescription = "Add",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (showAddDialog) "Cancel" else "Add Server", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        ) {
            if (showAddDialog) {
                Surface(
                    shape = ObsidianShapes.Dp14,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Add Remote Music Server",
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ServerType.entries.forEach { st ->
                                val isSel = selectedType == st
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clip(ObsidianShapes.Dp8)
                                        .clickable { selectedType = st },
                                    shape = ObsidianShapes.Dp8,
                                    color = if (isSel) colors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                    border = BorderStroke(
                                        0.75.dp,
                                        if (isSel) colors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                    )
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                                        Text(
                                            text = when (st) {
                                                ServerType.SUBSONIC -> "Subsonic"
                                                ServerType.WEBDAV -> "WebDAV"
                                                ServerType.DIRECT_HTTP -> "HTTP"
                                            },
                                            color = if (isSel) colors.primary else colors.textSecondary,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = serverName,
                            onValueChange = { serverName = it },
                            label = { Text("Display Name (e.g. Home Navidrome)", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                                focusedTextColor = colors.textPrimary,
                                unfocusedTextColor = colors.textPrimary
                            )
                        )

                        OutlinedTextField(
                            value = serverUrl,
                            onValueChange = { serverUrl = it },
                            label = { Text("Server URL (https://music.example.com:4533)", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                                focusedTextColor = colors.textPrimary,
                                unfocusedTextColor = colors.textPrimary
                            )
                        )

                        if (selectedType != ServerType.DIRECT_HTTP) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = username,
                                    onValueChange = { username = it },
                                    label = { Text("Username", fontSize = 11.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = colors.primary,
                                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                                        focusedTextColor = colors.textPrimary,
                                        unfocusedTextColor = colors.textPrimary
                                    )
                                )

                                OutlinedTextField(
                                    value = password,
                                    onValueChange = { password = it },
                                    label = { Text("Password", fontSize = 11.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = colors.primary,
                                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                                        focusedTextColor = colors.textPrimary,
                                        unfocusedTextColor = colors.textPrimary
                                    )
                                )
                            }
                        }

                        if (testResult != null) {
                            val ok = testResult?.contains("success", ignoreCase = true) == true ||
                                testResult?.contains("Connected", ignoreCase = true) == true ||
                                testResult?.contains("ready", ignoreCase = true) == true
                            Text(
                                text = testResult ?: "",
                                color = if (ok) colors.primary else ErrorRed,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    if (serverUrl.isBlank()) {
                                        testResult = "Please enter server URL"
                                        return@Button
                                    }
                                    isTesting = true
                                    testResult = "Testing connection..."
                                    scope.launch {
                                        try {
                                            when (selectedType) {
                                                ServerType.SUBSONIC -> {
                                                    val client = SubsonicClient(serverUrl, username, password)
                                                    val res = client.ping()
                                                    testResult = if (res.isSuccess) res.getOrNull() else "Failed: ${res.exceptionOrNull()?.message}"
                                                }
                                                ServerType.WEBDAV -> {
                                                    val client = WebDavClient(serverUrl, username, password)
                                                    val res = client.testConnection()
                                                    testResult = if (res.isSuccess) res.getOrNull() else "Failed: ${res.exceptionOrNull()?.message}"
                                                }
                                                ServerType.DIRECT_HTTP -> {
                                                    testResult = "HTTP endpoint ready"
                                                }
                                            }
                                        } catch (e: Exception) {
                                            testResult = "Error: ${e.message}"
                                        } finally {
                                            isTesting = false
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                    contentColor = colors.textPrimary
                                ),
                                shape = ObsidianShapes.Dp10,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text(if (isTesting) "Testing..." else "Test Connection", fontSize = 11.5.sp)
                            }

                            Button(
                                onClick = {
                                    if (serverUrl.isBlank()) {
                                        Toast.makeText(context, "Server URL cannot be empty", Toast.LENGTH_SHORT).show()
                                        return@Button
                                    }
                                    val name = serverName.ifBlank { "${selectedType.name} Server" }
                                    val config = NasServerConfig(
                                        id = UUID.randomUUID().toString(),
                                        name = name,
                                        serverType = selectedType,
                                        serverUrl = serverUrl,
                                        username = username,
                                        tokenOrPassword = password,
                                        isEnabled = true,
                                        lastConnectedTimeMs = System.currentTimeMillis()
                                    )
                                    NetworkMusicServerManager.saveServer(context, config)
                                    showAddDialog = false
                                    serverName = ""
                                    serverUrl = ""
                                    username = ""
                                    password = ""
                                    testResult = null
                                    Toast.makeText(context, "Added server: $name", Toast.LENGTH_SHORT).show()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.primary,
                                    contentColor = colors.onPrimary
                                ),
                                shape = ObsidianShapes.Dp10,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Save Server", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            if (servers.isEmpty()) {
                Surface(
                    shape = ObsidianShapes.Dp12,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No remote NAS or streaming servers configured. Add a Subsonic / Navidrome or WebDAV server to stream your remote library.",
                        color = colors.textSecondary,
                        fontSize = 11.5.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    servers.forEach { s ->
                        Surface(
                            shape = ObsidianShapes.Dp12,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Storage,
                                        contentDescription = "Server",
                                        tint = colors.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Column {
                                        Text(
                                            text = s.name,
                                            color = colors.textPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "${s.serverType.displayName} • ${s.serverUrl}",
                                            color = colors.textSecondary,
                                            fontSize = 11.5.sp
                                        )
                                    }
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                val res = NetworkMusicServerManager.syncServerCatalog(
                                                    context = context,
                                                    config = s,
                                                    trackDao = com.anuj.obsidian.ObsidianApplication.database.trackDao()
                                                )
                                                val msg = res.fold(
                                                    onSuccess = { count -> "Synced $count new track(s) from ${s.name}" },
                                                    onFailure = { err -> "Sync failed: ${err.message}" }
                                                )
                                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = colors.primary.copy(alpha = 0.16f),
                                            contentColor = colors.primary
                                        ),
                                        border = BorderStroke(0.75.dp, colors.primary.copy(alpha = 0.30f)),
                                        shape = ObsidianShapes.Dp8,
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    ) {
                                        Text("Sync", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }

                                    IconButton(
                                        onClick = { NetworkMusicServerManager.removeServer(context, s.id) },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "Delete ${s.name}",
                                            tint = ErrorRed,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            var showDlnaSheet by remember { mutableStateOf(false) }
            if (showDlnaSheet) {
                com.anuj.obsidian.ui.components.DlnaCastSheet(
                    currentTrack = com.anuj.obsidian.ObsidianApplication.playerManager.getCurrentTrack(),
                    onDismiss = { showDlnaSheet = false }
                )
            }

            Surface(
                shape = ObsidianShapes.Dp12,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            text = "DLNA / UPnP Network MediaRenderers",
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Discover LAN speakers & network streamers via SSDP multicast and stream bit-perfect audio",
                            color = colors.textSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                    Button(
                        onClick = { showDlnaSheet = true },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.primary,
                            contentColor = colors.onPrimary
                        ),
                        shape = ObsidianShapes.Dp10,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("settings_open_dlna_cast_btn")
                    ) {
                        Text("Open Cast", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (viewModel != null) {
                val relaySettings by viewModel.settings.collectAsStateWithLifecycle()
                var relayUrl by remember(relaySettings.ytRelayBaseUrl) {
                    mutableStateOf(relaySettings.ytRelayBaseUrl)
                }
                var relayToken by remember(relaySettings.ytRelayToken) {
                    mutableStateOf(relaySettings.ytRelayToken)
                }
                var odesliKey by remember(relaySettings.odesliApiKey) {
                    mutableStateOf(relaySettings.odesliApiKey)
                }
                SettingsStudioCard(
                    title = "YouTube Extraction Relay",
                    subtitle = "Self-hosted yt-relay runs YouTube search + extraction on your server; audio still streams direct from YouTube. Leave empty to stay fully on-device.",
                    icon = Icons.Default.CloudQueue
                ) {
                    OutlinedTextField(
                        value = relayUrl,
                        onValueChange = { relayUrl = it },
                        label = { Text("Relay URL (https://myserver:8765)", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("yt_relay_url"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary
                        )
                    )
                    OutlinedTextField(
                        value = relayToken,
                        onValueChange = { relayToken = it },
                        label = { Text("Relay Token", fontSize = 11.sp) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth().testTag("yt_relay_token"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary
                        )
                    )
                    Button(
                        onClick = {
                            viewModel.setYtRelaySettings(relayUrl, relayToken)
                            Toast.makeText(context, "YouTube relay saved", Toast.LENGTH_SHORT).show()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.primary,
                            contentColor = colors.onPrimary
                        ),
                        shape = ObsidianShapes.Dp10,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("yt_relay_save")
                    ) {
                        Text("Save Relay", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedTextField(
                        value = odesliKey,
                        onValueChange = { odesliKey = it },
                        label = { Text("Odesli API Key (optional — universal links)", fontSize = 11.sp) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth().testTag("odesli_api_key_field"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary
                        )
                    )
                    Button(
                        onClick = {
                            viewModel.setOdesliApiKey(odesliKey)
                            Toast.makeText(context, "Odesli key saved", Toast.LENGTH_SHORT).show()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.primary,
                            contentColor = colors.onPrimary
                        ),
                        shape = ObsidianShapes.Dp10,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("odesli_api_key_save")
                    ) {
                        Text("Save Odesli Key", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }
                    if (relaySettings.ytRelayBaseUrl.isNotBlank()) {
                        Text(
                            text = "Active — relay is tried before on-device extraction",
                            color = colors.textSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                }
            }
        }
    }
}
