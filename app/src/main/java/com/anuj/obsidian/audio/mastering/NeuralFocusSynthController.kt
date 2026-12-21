package com.anuj.obsidian.audio.mastering

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.anuj.obsidian.ObsidianCrashLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Real-time low-latency stereo PCM synthesizer that layers Binaural Beats (Gamma 40 Hz, Alpha 10 Hz,
 * Theta 6 Hz, Delta 2.5 Hz), Solfeggio harmonic overtones (174–528 Hz), and Pink/Brown/Velvet
 * acoustic noise underneath music playback or standalone focus sessions.
 */
object NeuralFocusSynthController {

    private const val SAMPLE_RATE = 44100
    private const val BUFFER_FRAMES = 2048

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("NeuralFocusSynthController")
    )
    private val stateLock = Any()
    private var sessionGeneration: Long = 0L
    private var synthJob: Job? = null
    @Volatile
    private var audioTrack: AudioTrack? = null

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _activePreset = MutableStateFlow(FocusFrequencyPreset.GAMMA_40_FOCUS)
    val activePreset: StateFlow<FocusFrequencyPreset> = _activePreset.asStateFlow()

    private val _masterLevel = MutableStateFlow(0.18f) // Subtle background overlay by default
    val masterLevel: StateFlow<Float> = _masterLevel.asStateFlow()

    private val _noiseBlend = MutableStateFlow(0.35f)
    val noiseBlend: StateFlow<Float> = _noiseBlend.asStateFlow()

    fun selectPreset(preset: FocusFrequencyPreset) {
        _activePreset.value = preset
    }

    fun setMasterLevel(level: Float) {
        if (!level.isFinite()) return
        _masterLevel.value = level.coerceIn(0.02f, 0.75f)
    }

    fun setNoiseBlend(blend: Float) {
        if (!blend.isFinite()) return
        _noiseBlend.value = blend.coerceIn(0f, 1f)
    }

    fun applyPreferredAudioDevice(device: android.media.AudioDeviceInfo?) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M) return
        val activeTrack = synchronized(stateLock) { audioTrack } ?: return
        runCatching { activeTrack.setPreferredDevice(device) }
    }

    private fun releaseTrackSafely(track: AudioTrack?) {
        if (track == null) return
        runCatching {
            if (track.state == AudioTrack.STATE_INITIALIZED &&
                track.playState == AudioTrack.PLAYSTATE_PLAYING
            ) {
                track.stop()
            }
        }
        runCatching { track.release() }
    }

    fun toggle() {
        val shouldStop = synchronized(stateLock) { _isRunning.value }
        if (shouldStop) stop() else start()
    }

    fun start() {
        runCatching { com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine.pauseAllDecks() }
        val myGeneration: Long
        val staleTrackToRelease: AudioTrack?
        synchronized(stateLock) {
            if (_isRunning.value && synthJob?.isActive == true) return
            sessionGeneration++
            myGeneration = sessionGeneration
            _isRunning.value = true
            synthJob?.cancel()
            staleTrackToRelease = audioTrack
            audioTrack = null
        }
        releaseTrackSafely(staleTrackToRelease)

        val job = scope.launch {
            var track: AudioTrack? = null
            try {
                val minBufBytes = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(BUFFER_FRAMES * 4)

                val builtTrack = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBufBytes * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                track = builtTrack
                if (builtTrack.state != AudioTrack.STATE_INITIALIZED) {
                    return@launch
                }

                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                    val preferredUsb = com.anuj.obsidian.audio.usb.UsbDacOutputManager.getPreferredUsbAudioDevice()
                    if (preferredUsb != null) {
                        runCatching { builtTrack.setPreferredDevice(preferredUsb) }
                    }
                }

                val isStillCurrent = synchronized(stateLock) {
                    if (sessionGeneration == myGeneration && _isRunning.value) {
                        audioTrack = builtTrack
                        true
                    } else {
                        false
                    }
                }
                if (!isStillCurrent) {
                    return@launch
                }

                builtTrack.play()

                val stereoBuffer = ShortArray(BUFFER_FRAMES * 2)
                var phaseLeft = 0.0
                var phaseRight = 0.0
                var phaseSolfeggio = 0.0
                var brownLast = 0.0
                var pinkB0 = 0.0
                var pinkB1 = 0.0
                var pinkB2 = 0.0
                var smoothedGain = 0.0
                var rngState = 0x9E3779B97F4A7C15UL.toLong()
                val invLongMax = 1.0 / Long.MAX_VALUE.toDouble()
                val twoPi = 2.0 * PI

                while (isActive && _isRunning.value && sessionGeneration == myGeneration) {
                    val preset = _activePreset.value
                    val targetGain = _masterLevel.value.toDouble()
                    val noiseMix = _noiseBlend.value.toDouble()
                    val toneMix = (1.0 - noiseMix * 0.45).coerceIn(0.25, 1.0)
                    val noiseModeCode = when (preset.noiseType) {
                        "BROWN" -> 1
                        "VELVET" -> 2
                        else -> 0
                    }

                    val stepL = twoPi * preset.carrierLeftHz / SAMPLE_RATE
                    val stepR = twoPi * (preset.carrierLeftHz + preset.binauralBeatHz) / SAMPLE_RATE
                    val stepSolf = twoPi * preset.solfeggioOverlayHz / SAMPLE_RATE

                    for (f in 0 until BUFFER_FRAMES) {
                        // Inline 64-bit XorShift PRNG in [-1.0, 1.0] with zero virtual dispatch
                        rngState = rngState xor (rngState shl 13)
                        rngState = rngState xor (rngState ushr 7)
                        rngState = rngState xor (rngState shl 17)
                        val rawWhite = rngState.toDouble() * invLongMax

                        // Click-free 1-pole exponential gain smoothing
                        smoothedGain += (targetGain - smoothedGain) * 0.0015

                        val noiseSample = when (noiseModeCode) {
                            1 -> {
                                brownLast = ((brownLast + 0.025 * rawWhite) / 1.025).coerceIn(-1.0, 1.0)
                                brownLast * 1.4
                            }
                            2 -> {
                                // ~4.5% sparse velvet impulse train
                                if ((rngState and 0x7FFL) < 92L) rawWhite * 0.65 else 0.0
                            }
                            else -> {
                                // Paul Kellet Pink Noise approximation
                                pinkB0 = 0.99765 * pinkB0 + rawWhite * 0.0990460
                                pinkB1 = 0.96300 * pinkB1 + rawWhite * 0.2965164
                                pinkB2 = 0.57000 * pinkB2 + rawWhite * 1.0526913
                                ((pinkB0 + pinkB1 + pinkB2 + rawWhite * 0.1848) * 0.12).coerceIn(-1.0, 1.0)
                            }
                        }

                        val solf = sin(phaseSolfeggio) * 0.18
                        val noiseContrib = noiseSample * noiseMix * 0.45
                        val leftVal = ((sin(phaseLeft) * 0.72 + solf) * toneMix + noiseContrib) * smoothedGain
                        val rightVal = ((sin(phaseRight) * 0.72 + solf) * toneMix + noiseContrib) * smoothedGain

                        stereoBuffer[f * 2] = (leftVal.coerceIn(-0.95, 0.95) * 32767.0).toInt().toShort()
                        stereoBuffer[f * 2 + 1] = (rightVal.coerceIn(-0.95, 0.95) * 32767.0).toInt().toShort()

                        phaseLeft += stepL
                        if (phaseLeft >= twoPi) phaseLeft -= twoPi
                        phaseRight += stepR
                        if (phaseRight >= twoPi) phaseRight -= twoPi
                        phaseSolfeggio += stepSolf
                        if (phaseSolfeggio >= twoPi) phaseSolfeggio -= twoPi
                    }

                    val written = builtTrack.write(stereoBuffer, 0, stereoBuffer.size)
                    if (written < 0) {
                        break
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                ObsidianCrashLogger.logException(e, "NeuralFocusSynthController.start")
            } finally {
                val trackToRelease = synchronized(stateLock) {
                    if (sessionGeneration == myGeneration) {
                        val active = audioTrack ?: track
                        audioTrack = null
                        _isRunning.value = false
                        active
                    } else {
                        track
                    }
                }
                releaseTrackSafely(trackToRelease)
            }
        }
        synchronized(stateLock) {
            if (sessionGeneration == myGeneration) {
                synthJob = job
            }
        }
    }

    fun stop() {
        val jobToCancel: Job?
        synchronized(stateLock) {
            sessionGeneration++
            _isRunning.value = false
            jobToCancel = synthJob
            synthJob = null
            // Don't release here: the synth thread may still be inside a blocking
            // AudioTrack.write(); the coroutine's finally releases the track once it returns.
            audioTrack = null
        }
        jobToCancel?.cancel()
    }
}
