package com.anuj.obsidian

import android.app.Activity
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.anuj.obsidian.data.local.JaudiotaggerHelper
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.haptics.ObsidianHapticService
import com.anuj.obsidian.ui.player.ObsidianPlaybackService
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.PresetLoadEvent
import com.anuj.obsidian.ui.visualizer.ProjectMNative
import com.anuj.obsidian.ui.visualizer.RuntimeFrameWatchdog
import com.anuj.obsidian.util.AudioUriValidationResult
import com.anuj.obsidian.util.DeepLinkAction
import com.anuj.obsidian.util.DeepLinkHandler
import com.anuj.obsidian.util.ExternalIntentValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlin.math.abs
import com.anuj.obsidian.ui.components.mornye.MornyeAlertDialog
import com.anuj.obsidian.ui.components.mornye.MornyeTextButton

@Composable
internal fun ObsidianCrashRecoveryEffect(context: Context) {
    LaunchedEffect(Unit) {
        val activity = context as? ComponentActivity
        if (activity?.intent?.getBooleanExtra("recovered_from_crash", false) == true) {
            Toast.makeText(context, "Recovered from an unexpected error", Toast.LENGTH_LONG).show()
            activity.intent.removeExtra("recovered_from_crash")
        }
        while (!CrashLoopManager.markHealthyLaunch(
                context = context,
                elapsedSinceStartMs = ObsidianCrashLogger.startupElapsedMs(),
                criticalStartupCompleted = CrashLoopManager.isCriticalStartupCompleted
            )
        ) {
            val remainingMs = (CrashLoopManager.STARTUP_CRASH_WINDOW_MS - ObsidianCrashLogger.startupElapsedMs())
                .coerceAtLeast(1_000L)
            delay(remainingMs.coerceAtMost(5_000L))
        }
    }
}

@Composable
internal fun ObsidianLifecyclePerformanceEffect(
    lifecycleOwner: LifecycleOwner,
    viewModel: ObsidianViewModel,
    context: Context,
    visualizerPerformanceMode: String,
    visualizerFpsLimit: Int,
    visualizerMasterEnabled: Boolean
) {
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    DevicePerformanceManager.onForegroundChanged(true)
                    RuntimeFrameWatchdog.start()
                }
                Lifecycle.Event.ON_RESUME -> {
                    DevicePerformanceManager.onForegroundChanged(true)
                    viewModel.checkAndAutoLinkDefaultFolder(context)
                }
                Lifecycle.Event.ON_STOP -> {
                    viewModel.persistPlaybackContext(immediate = true)
                    DevicePerformanceManager.onForegroundChanged(false)
                    RuntimeFrameWatchdog.stop()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            RuntimeFrameWatchdog.stop()
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(
        visualizerPerformanceMode,
        visualizerFpsLimit,
        visualizerMasterEnabled
    ) {
        DevicePerformanceManager.applySettings(
            performanceMode = visualizerPerformanceMode,
            fpsLimit = visualizerFpsLimit,
            visualizerMasterEnabled = visualizerMasterEnabled,
            context = context
        )
    }
}

@Composable
internal fun ObsidianIntentHandlerEffect(
    incomingIntentFlow: StateFlow<Intent?>,
    viewModel: ObsidianViewModel,
    context: Context
) {
    LaunchedEffect(incomingIntentFlow) {
        incomingIntentFlow.collect { incoming ->
            if (incoming?.getBooleanExtra("obsidian_tile_resume", false) == true) {
                incoming.removeExtra("obsidian_tile_resume")
                (incomingIntentFlow as? MutableStateFlow)?.value = null
                withContext(Dispatchers.IO) {
                    val repo = ObsidianApplication.getRepositoryOrNull() ?: return@withContext
                    val snap = try {
                        repo.restorePlaybackSessionSnapshot()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Log.w("MainActivity", "Failed restoring playback snapshot for QS tile: ${e.message}")
                        null
                    }
                    if (snap?.currentTrack != null) {
                        withContext(Dispatchers.Main) {
                            val pm = ObsidianApplication.getPlayerManagerOrNull() ?: return@withContext
                            if (pm.getCurrentTrack() == null) {
                                pm.restoreSessionSnapshot(snap, autoPlay = true)
                            } else if (!pm.isPlaying()) {
                                pm.play()
                            }
                            viewModel.syncPlayerState()
                        }
                    }
                }
                return@collect
            }
            if (incoming?.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
                val query = incoming.getStringExtra(SearchManager.QUERY)?.trim().orEmpty()
                (incomingIntentFlow as? MutableStateFlow)?.value = null
                if (query.isNotBlank()) {
                    val localMatch = viewModel.tracks.value.firstOrNull { t ->
                        t.title.contains(query, ignoreCase = true) ||
                            t.artist.contains(query, ignoreCase = true) ||
                            t.album.contains(query, ignoreCase = true)
                    }
                    if (localMatch != null) {
                        viewModel.playTrack(localMatch)
                        viewModel.showFullPlayer(true)
                    } else {
                        viewModel.setGlobalSearchQuery(query)
                        viewModel.executeSearch()
                    }
                } else {
                    val firstTrack = viewModel.tracks.value.firstOrNull()
                    if (firstTrack != null) {
                        viewModel.playTrack(firstTrack)
                    }
                }
                return@collect
            }
            val dataUri = ExternalIntentValidator.extractAudioUri(incoming)
            if (dataUri != null) {
                val intentType = incoming?.type
                (incomingIntentFlow as? MutableStateFlow)?.value = null
                withContext(Dispatchers.IO) {
                    try {
                        val validation = ExternalIntentValidator.validate(context, dataUri, intentType)
                        if (validation is AudioUriValidationResult.Rejected) {
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, context.getString(validation.reasonResId), Toast.LENGTH_LONG).show()
                            }
                            return@withContext
                        }
                        val uriStr = dataUri.toString()
                        val stableExternalId = -(abs(uriStr.hashCode().toLong()).coerceAtLeast(1L))
                        val details = JaudiotaggerHelper.readDetailedMetadata(
                            context = context,
                            filePathOrUri = uriStr,
                            decodeArtworkBitmap = false,
                            extractArtworkBytes = false
                        )
                        val fileName = dataUri.lastPathSegment?.substringAfterLast('/') ?: "Custom Song"
                        val customTrack = DownloadedTrack(
                            id = stableExternalId,
                            title = details.title.ifBlank { fileName.substringBeforeLast('.') },
                            artist = details.artist.ifBlank { "Custom Local Audio" },
                            album = details.album.ifBlank { "Direct Playback" },
                            genre = details.genre.ifBlank { "External Audio" },
                            durationSeconds = details.durationSeconds.toInt().coerceAtLeast(1),
                            format = details.formatName.ifBlank { "AUDIO" },
                            bitrateKbps = details.bitrateKbps.coerceAtLeast(320),
                            sampleRate = details.sampleRateFormatted.ifBlank { "44.1 kHz" },
                            bitDepth = details.bitDepthFormatted.ifBlank { "16-bit" },
                            localFilePath = uriStr,
                            providerSource = "External Player Intent"
                        )
                        withContext(Dispatchers.Main) {
                            viewModel.playTrack(customTrack)
                            viewModel.showFullPlayer(true)
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        ObsidianCrashLogger.logException(e, "MainActivity.ObsidianApp - attempt")
                        Log.e("MainActivity", "Failed to play external song: ${e.message}")
                    }
                }
            }
            // Auvelis deep links: auvelis://track/<id>, auvelis://playlist/<id>, etc.
            val deepLinkAction = DeepLinkHandler.parseIntent(incoming)
            if (deepLinkAction != DeepLinkAction.Invalid) {
                (incomingIntentFlow as? MutableStateFlow)?.value = null
                withContext(Dispatchers.Main) {
                    DeepLinkHandler.execute(deepLinkAction, viewModel)
                }
                return@collect
            }
        }
    }
}

@Composable
internal fun ObsidianServiceActionBridgeEffect(
    viewModel: ObsidianViewModel,
    context: Context
) {
    DisposableEffect(viewModel, context) {
        val act = context as? Activity
        val startupHandler = Handler(Looper.getMainLooper())
        val pendingAction = act?.intent?.getStringExtra("startup_action")
        if (!pendingAction.isNullOrBlank()) {
            startupHandler.postDelayed({
                ObsidianPlaybackService.actionCallback?.invoke(pendingAction)
            }, 300)
            act.intent?.removeExtra("startup_action")
        }

        ObsidianPlaybackService.actionCallback = { action ->
            when {
                action == ObsidianPlaybackService.ACTION_SHUFFLE -> viewModel.toggleShuffle()
                action == ObsidianPlaybackService.ACTION_REPEAT -> viewModel.cycleAutoplayMode()
                action == ObsidianPlaybackService.ACTION_STOP -> {
                    viewModel.stopPlayback()
                    (context as? Activity)?.finishAndRemoveTask()
                }
                action == ObsidianPlaybackService.ACTION_FAST_FORWARD -> {
                    val currentPos = viewModel.currentPositionSeconds.value
                    ObsidianHapticService.onSeekCommit()
                    viewModel.seekTo(currentPos + 10f, isScrubbing = false)
                }
                action == ObsidianPlaybackService.ACTION_REWIND -> {
                    val currentPos = viewModel.currentPositionSeconds.value
                    ObsidianHapticService.onSeekCommit()
                    viewModel.seekTo((currentPos - 10f).coerceAtLeast(0f), isScrubbing = false)
                }
                action.startsWith(ObsidianPlaybackService.ACTION_SEEK_TO) -> {
                    val posMs = action.substringAfter(":").toLongOrNull() ?: 0L
                    ObsidianHapticService.onSeekCommit()
                    viewModel.seekTo(posMs / 1000f, isScrubbing = false)
                }
            }
        }

        onDispose {
            startupHandler.removeCallbacksAndMessages(null)
            ObsidianPlaybackService.actionCallback = null
        }
    }
}

@Composable
internal fun ObsidianPresetCompatibilityAlertHost(
    modifier: Modifier = Modifier
) {
    val presetSnackbarHostState = remember { SnackbarHostState() }
    var presetFailureDetail by remember { mutableStateOf<PresetLoadEvent?>(null) }

    LaunchedEffect(Unit) {
        ProjectMNative.presetEvents.collect { event ->
            if (!event.ok) {
                val action = presetSnackbarHostState.showSnackbar(
                    message = "${event.name} isn't compatible with this device, showing a safe preset instead",
                    actionLabel = "Details",
                    duration = SnackbarDuration.Long
                )
                if (action == SnackbarResult.ActionPerformed) {
                    presetFailureDetail = event
                }
            }
        }
    }

    SnackbarHost(
        hostState = presetSnackbarHostState,
        modifier = modifier
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 92.dp)
    )
    val failureDetailEvent = presetFailureDetail
    if (failureDetailEvent != null) {
        MornyeAlertDialog(
            onDismissRequest = { presetFailureDetail = null },
            title = { Text("Preset Compatibility Details") },
            text = {
                Text(
                    text = buildString {
                        append("Preset: ${failureDetailEvent.name}\n\n")
                        append(failureDetailEvent.message.orEmpty().ifBlank { "Shader or preset compilation failed on this GPU." })
                    }
                )
            },
            confirmButton = {
                MornyeTextButton(onClick = { presetFailureDetail = null }) {
                    Text("OK")
                }
            }
        )
    }
}
