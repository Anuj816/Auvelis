package com.anuj.obsidian.audio.recognition

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.compose.runtime.Immutable
import com.anuj.obsidian.data.model.SearchResultItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

@Immutable
data class RecognitionState(
    val isListening: Boolean = false,
    val audioLevel: Float = 0.0f,
    val spectrumBands: List<Float> = emptyList(),
    val statusText: String = "Tap to identify playing music",
    val matchedTrack: SearchResultItem? = null,
    val hasError: Boolean = false,
    val errorMessage: String = ""
)

object AudioFingerprintRecognizer {
    private const val SAMPLE_RATE = 44100
    private const val CAPTURE_SECONDS = 4
    private const val FFT_SIZE = 2048
    private const val SPECTRUM_BANDS = 32

    private val _recognitionState = MutableStateFlow(RecognitionState())
    val recognitionState: StateFlow<RecognitionState> = _recognitionState.asStateFlow()

    private val isRecording = AtomicBoolean(false)
    private val recordLock = Any()
    private var audioRecord: AudioRecord? = null

    private val hammingWindow = FloatArray(FFT_SIZE) { i ->
        (0.54f - 0.46f * cos(2.0 * Math.PI * i / (FFT_SIZE - 1))).toFloat()
    }

    suspend fun startListening(context: Context) = withContext(Dispatchers.IO) {
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.RECORD_AUDIO
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            _recognitionState.value = RecognitionState(
                isListening = false,
                hasError = true,
                statusText = "Permission Required",
                errorMessage = "Microphone permission is needed to recognize ambient songs."
            )
            return@withContext
        }

        if (!isRecording.compareAndSet(false, true)) return@withContext
        _recognitionState.value = RecognitionState(
            isListening = true,
            spectrumBands = List(SPECTRUM_BANDS) { 0f },
            statusText = "Listening to audio peaks in ambient room...",
            matchedTrack = null
        )

        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val audioFormat = AudioFormat.ENCODING_PCM_16BIT

        var record: AudioRecord? = null
        try {
            var activeSampleRate = SAMPLE_RATE
            for (candidateRate in intArrayOf(SAMPLE_RATE, 16000)) {
                val minBuf = runCatching {
                    AudioRecord.getMinBufferSize(candidateRate, channelConfig, audioFormat)
                }.getOrDefault(-1)
                if (minBuf <= 0) continue
                val bufferSize = minBuf.coerceAtLeast(FFT_SIZE * 2)
                var candidate: AudioRecord? = null
                try {
                    candidate = AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        candidateRate,
                        channelConfig,
                        audioFormat,
                        bufferSize
                    )
                    if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                        activeSampleRate = candidateRate
                        record = candidate
                        break
                    } else {
                        try { candidate.release() } catch (_: Exception) {}
                    }
                } catch (t: Throwable) {
                    android.util.Log.w("AudioFingerprintRecognizer", "AudioRecord init failed for rate $candidateRate: ${t.message}")
                    try { candidate?.release() } catch (_: Exception) {}
                }
            }

            if (record == null) {
                _recognitionState.value = RecognitionState(
                    isListening = false,
                    hasError = true,
                    statusText = "Microphone initialization failed",
                    errorMessage = "Microphone permission or hardware busy"
                )
                isRecording.set(false)
                return@withContext
            }

            synchronized(recordLock) {
                if (!isRecording.get()) {
                    try { record.release() } catch (_: Exception) {}
                    return@withContext
                }
                audioRecord = record
            }

            record.startRecording()
            val audioBuffer = ShortArray(FFT_SIZE)
            val maxSamples = activeSampleRate * CAPTURE_SECONDS
            val capturedSamples = ShortArray(maxSamples)
            var totalSamples = 0
            val startTime = System.currentTimeMillis()

            while (isRecording.get() &&
                totalSamples < maxSamples &&
                (System.currentTimeMillis() - startTime) < 4200L
            ) {
                val read = record.read(audioBuffer, 0, audioBuffer.size)
                if (read > 0) {
                    var sumSquares = 0.0
                    val copyCount = read.coerceAtMost(maxSamples - totalSamples)
                    if (copyCount > 0) {
                        System.arraycopy(audioBuffer, 0, capturedSamples, totalSamples, copyCount)
                        totalSamples += copyCount
                    }
                    for (i in 0 until read) {
                        val s = audioBuffer[i].toFloat()
                        sumSquares += (s * s)
                    }
                    val rms = sqrt(sumSquares / read).toFloat()
                    val normalizedLevel = (rms / 8000f).coerceIn(0.05f, 1.0f)
                    val bands = computeSpectrumBands(audioBuffer, read, SPECTRUM_BANDS, activeSampleRate)

                    _recognitionState.value = _recognitionState.value.copy(
                        audioLevel = normalizedLevel,
                        spectrumBands = bands
                    )
                } else if (read < 0) {
                    break
                }
            }

            releaseRecordLocked(record)
            val wasCancelled = !isRecording.getAndSet(false)
            if (wasCancelled && totalSamples < activeSampleRate) {
                return@withContext
            }

            _recognitionState.value = _recognitionState.value.copy(
                isListening = false,
                audioLevel = 0f,
                spectrumBands = List(SPECTRUM_BANDS) { 0f },
                statusText = "Analyzing acoustic spectrum against AcoustID & MusicBrainz catalog..."
            )

            val trimmedSamples = if (totalSamples == capturedSamples.size) {
                capturedSamples
            } else {
                capturedSamples.copyOf(totalSamples)
            }

            val durationSec = (trimmedSamples.size / activeSampleRate).coerceAtLeast(1)
            val identified = if (trimmedSamples.size >= activeSampleRate / 2) {
                com.anuj.obsidian.audio.fingerprint.AudioIdentificationService.identifyFromLiveMicSamples(
                    shortSamples = trimmedSamples,
                    sampleRate = activeSampleRate,
                    durationSeconds = durationSec
                )
            } else {
                null
            }

            val matchedItem: SearchResultItem? = if (identified != null && identified.title.isNotBlank()) {
                val safeArt = if (identified.albumArtUrl.startsWith("http://", ignoreCase = true)) {
                    "https://" + identified.albumArtUrl.substring(7)
                } else {
                    identified.albumArtUrl
                }
                SearchResultItem(
                    id = "fp_${System.currentTimeMillis()}",
                    title = identified.title,
                    artist = identified.artist,
                    album = identified.album,
                    coverUrl = safeArt,
                    provider = identified.serviceSource,
                    isrc = identified.isrc,
                    releaseYear = identified.releaseYear,
                    durationSeconds = 210,
                    bitDepth = "16-bit",
                    sampleRate = "44.1 kHz"
                )
            } else {
                null
            }

            if (matchedItem != null) {
                _recognitionState.value = RecognitionState(
                    isListening = false,
                    statusText = "Song Identified!",
                    matchedTrack = matchedItem
                )
            } else {
                _recognitionState.value = RecognitionState(
                    isListening = false,
                    statusText = "No AcoustID match found. Try holding closer to the speaker."
                )
            }
        } catch (e: CancellationException) {
            // Release only THIS session's record: a fast stop->start may already own a new one.
            releaseRecordLocked(record)
            synchronized(recordLock) { if (audioRecord == null) isRecording.set(false) }
            throw e
        } catch (_: SecurityException) {
            releaseRecordLocked(record)
            _recognitionState.value = RecognitionState(
                isListening = false,
                hasError = true,
                statusText = "Permission Required",
                errorMessage = "Microphone permission is needed to recognize ambient songs."
            )
            isRecording.set(false)
        } catch (e: Exception) {
            _recognitionState.value = RecognitionState(
                isListening = false,
                hasError = true,
                statusText = "Recognition Error",
                errorMessage = e.message ?: "Failed to process audio"
            )
        } finally {
            releaseRecordLocked(record)
            synchronized(recordLock) { if (audioRecord == null) isRecording.set(false) }
        }
    }

    fun stopListening() {
        isRecording.set(false)
        releaseRecordLocked(null)
        _recognitionState.value = RecognitionState(isListening = false)
    }

    private fun releaseRecordLocked(expected: AudioRecord?) {
        synchronized(recordLock) {
            val target = expected ?: audioRecord
            if (target != null) {
                try {
                    if (target.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        target.stop()
                    }
                } catch (_: Exception) {}
                try {
                    target.release()
                } catch (_: Exception) {}
                if (expected == null || audioRecord === expected) {
                    audioRecord = null
                }
            }
        }
    }

    /**
     * Computes normalized logarithmic frequency spectrum bands via 2048-point Radix-2 Cooley-Tukey FFT.
     */
    fun computeSpectrumBands(
        samples: ShortArray,
        count: Int = samples.size,
        bandCount: Int = SPECTRUM_BANDS,
        sampleRate: Int = SAMPLE_RATE
    ): List<Float> {
        if (count <= 0 || samples.isEmpty() || bandCount <= 0) {
            return List(bandCount.coerceAtLeast(0)) { 0f }
        }

        val real = FloatArray(FFT_SIZE)
        val imag = FloatArray(FFT_SIZE)
        val usable = count.coerceAtMost(FFT_SIZE).coerceAtMost(samples.size)
        for (i in 0 until usable) {
            real[i] = (samples[i] / 32768f) * hammingWindow[i]
        }

        fftRadix2(real, imag, FFT_SIZE)

        val safeSampleRate = sampleRate.coerceAtLeast(8000)
        val nyquist = safeSampleRate / 2f
        val halfN = FFT_SIZE / 2
        val minFreq = 45.0
        val maxFreq = 16000.0.coerceAtMost(nyquist.toDouble()).coerceAtLeast(minFreq + 10.0)
        val ratio = maxFreq / minFreq

        val bands = FloatArray(bandCount)
        var maxEnergy = 0f
        for (b in 0 until bandCount) {
            val fLow = minFreq * ratio.pow(b.toDouble() / bandCount)
            val fHigh = minFreq * ratio.pow((b + 1).toDouble() / bandCount)
            val startBin = ((fLow / nyquist) * halfN).toInt().coerceIn(1, halfN - 1)
            val endBin = ((fHigh / nyquist) * halfN).toInt().coerceIn(startBin + 1, halfN)

            var binPeak = 0f
            var binSum = 0f
            var binCount = 0
            for (bin in startBin until endBin) {
                val mag = sqrt(real[bin] * real[bin] + imag[bin] * imag[bin]) / (FFT_SIZE * 0.25f)
                if (mag > binPeak) binPeak = mag
                binSum += mag
                binCount++
            }
            val combined = if (binCount > 0) (binPeak * 0.7f + (binSum / binCount) * 0.3f) else 0f
            val db = 20f * log10(max(combined, 1e-5f))
            // Map roughly -65 dB .. 0 dB -> 0f .. 1f
            val normalized = ((db + 65f) / 65f).coerceIn(0f, 1f)
            bands[b] = normalized
            if (normalized > maxEnergy) maxEnergy = normalized
        }

        // If pure silence, collapse residual floor
        if (maxEnergy < 0.03f) {
            return List(bandCount) { 0f }
        }
        return bands.toList()
    }

    private fun fftRadix2(real: FloatArray, imag: FloatArray, n: Int) {
        var j = 0
        for (i in 0 until n - 1) {
            if (i < j) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
            var k = n shr 1
            while (k <= j) {
                j -= k
                k = k shr 1
            }
            j += k
        }

        var len = 2
        while (len <= n) {
            val half = len shr 1
            val angle = -2.0 * Math.PI / len
            val wStepR = cos(angle).toFloat()
            val wStepI = sin(angle).toFloat()

            var i = 0
            while (i < n) {
                var wR = 1.0f
                var wI = 0.0f
                for (m in 0 until half) {
                    val idxA = i + m
                    val idxB = idxA + half
                    val uR = real[idxA]
                    val uI = imag[idxA]
                    val vR = real[idxB] * wR - imag[idxB] * wI
                    val vI = real[idxB] * wI + imag[idxB] * wR

                    real[idxA] = uR + vR
                    imag[idxA] = uI + vI
                    real[idxB] = uR - vR
                    imag[idxB] = uI - vI

                    val nextWR = wR * wStepR - wI * wStepI
                    val nextWI = wR * wStepI + wI * wStepR
                    wR = nextWR
                    wI = nextWI
                }
                i += len
            }
            len = len shl 1
        }
    }
}

