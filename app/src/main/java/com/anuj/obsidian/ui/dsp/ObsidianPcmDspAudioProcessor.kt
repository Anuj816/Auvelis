package com.anuj.obsidian.ui.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.anuj.obsidian.data.model.OBSIDIAN_IMPULSE_RESPONSES
import com.anuj.obsidian.data.model.ObsidianDspState
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Obsidian In-App PCM AudioProcessor inserted into ExoPlayer's DefaultAudioSink pipeline.
 *
 * Real-Time Hot-Path Guarantees:
 * - Zero locks (`synchronized`) inside `queueInput()`.
 * - Zero filter coefficient math (`sin/cos/pow/ln`) inside `queueInput()` — all biquad coefficients
 *   and scalar DSP gains are precompiled off the audio thread via [ObsidianDspSnapshotCompiler] into
 *   an immutable [CompiledDspSnapshot] and atomically swapped via [AtomicReference].
 * - Block-based register-pinned EQ & Convolution execution using pre-allocated scratch buffers
 *   (zero heap allocations per buffer, zero per-sample branch mispredictions across inactive stages).
 * - Zero coroutine launches or disk I/O inside `queueInput()`.
 * - True bit-exact bypass when master DSP is disabled or all modules are neutral, while preserving
 *   visualizer PCM tapping ONLY when an active foreground visualizer consumer requests it.
 */
@UnstableApi
class ObsidianPcmDspAudioProcessor : BaseAudioProcessor() {

    companion object {
        private const val INV_PCM16 = 1.0f / 32768.0f
        private const val DELAY_BUFFER_MASK = 63
        // Pre-sized on the (non-real-time) configure path so queueInput never allocates on the audio thread.
        private const val INITIAL_RT_BLOCK_FRAMES = 8192
    }

    private fun fastTanh(x: Float): Float {
        if (x <= -3.0f) return -1.0f
        if (x >= 3.0f) return 1.0f
        val x2 = x * x
        return x * (27.0f + x2) / (27.0f + 9.0f * x2)
    }

    private fun fastPow055(r: Float): Float {
        val s = sqrt(r)
        return s * (0.90f + 0.10f * r)
    }

    private fun fastPow035(r: Float): Float {
        val s = sqrt(r)
        val q = sqrt(s)
        return q * (0.85f + 0.15f * s)
    }

    private fun fastPow040(r: Float): Float {
        val s = sqrt(r)
        val q = sqrt(s)
        return q * (0.75f + 0.25f * s)
    }

    // Off-audio-thread compilation lock (NEVER acquired inside queueInput!)
    private val compileLock = Any()
    private val snapshotSeq = AtomicLong(0L)
    private val convolverIoScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("ObsidianPcmDspAudioProcessor")
    )

    @Volatile
    private var latestRawState: ObsidianDspState = ObsidianDspState()
    @Volatile
    private var latestBandCount: Int = 10
    @Volatile
    private var configuredSampleRate: Int = 44100

    private val compiledSnapshotRef = AtomicReference<CompiledDspSnapshot>()

    // Audio-thread-exclusive state (zero synchronization required)
    private var appliedSnapshotVersion: Long = -1L
    private var appliedSampleRate: Int = 0
    private var sampleRate = 44100
    private var channelCount = 2
    private var encoding = C.ENCODING_PCM_16BIT
    private var smoothedPreamp: Float = 1.0f
    private var activeEqCount = 0
    private val activeEqIndices = IntArray(31)
    private var activeParametricCount = 0

    // Pre-allocated block scratch buffers (owned exclusively by audio thread; zero per-buffer allocations)
    private var blockL = FloatArray(2048)
    private var blockR = FloatArray(2048)

    // Impulse response background load state (off audio thread only)
    private val pendingIrLoadKey = AtomicReference("")
    private val irRequestSeq = AtomicLong(0L)
    private val irLoadMutex = Any()
    @Volatile private var loadedCustomIrPath: String = ""
    @Volatile private var loadedImpulseId: String = ""

    // Audio-thread-exclusive biquad filter banks
    private val eqFilters = Array(31) { ObsidianBiquadFilter() }
    private val parametricFilters = Array(24) { ObsidianBiquadFilter() }
    private val compLowLpf = ObsidianBiquadFilter()
    private val compMidBpf = ObsidianBiquadFilter()
    private val compHighHpf = ObsidianBiquadFilter()
    private var envLow = 0.0f
    private var envMid = 0.0f
    private var envHigh = 0.0f
    private var dynGainLowState = 1.0f
    private var dynGainMidState = 1.0f
    private var dynGainHighState = 1.0f
    private var dynGainLowStepState = 0.0f
    private var dynGainMidStepState = 0.0f
    private var dynGainHighStepState = 0.0f
    private var dynBlockCountdownState = 0
    private val bassLpf = ObsidianBiquadFilter()
    private val bassHpfHarmonics = ObsidianBiquadFilter()
    private val exciterHpf = ObsidianBiquadFilter()
    private val exciterBpf = ObsidianBiquadFilter()
    private val crossfeedLpfL = ObsidianBiquadFilter()
    private val crossfeedLpfR = ObsidianBiquadFilter()
    private val delayBufferL = FloatArray(64)
    private val delayBufferR = FloatArray(64)
    private var delayIdx = 0

    // Convolution Reverb Engine (lock-free kernel swap)
    val convolverEngine = ObsidianConvolutionEngine()

    // Tap buffer for native visualizer and audio analysis engine
    private val pcmTapBuffer = FloatArray(1024)
    private var pcmTapCount = 0

    // Single-writer volatile telemetry (zero CAS/AtomicLong lock-prefix stalls on audio thread)
    @Volatile private var metricProcessedBuffers: Long = 0L
    @Volatile private var metricLastExecUs: Long = 0L
    @Volatile private var metricMaxExecUs: Long = 0L
    @Volatile private var metricTotalExecUs: Long = 0L
    @Volatile private var metricLastBudgetUs: Long = 0L
    @Volatile private var metricBudgetOverruns: Long = 0L
    @Volatile private var metricLastNeutralBypass: Boolean = true
    @Volatile private var pendingTelemetryReset: Boolean = false

    init {
        compiledSnapshotRef.set(
            ObsidianDspSnapshotCompiler.compile(
                state = latestRawState,
                bandCount = latestBandCount,
                srInt = configuredSampleRate,
                version = snapshotSeq.incrementAndGet()
            )
        )
    }

    fun getRealtimeTelemetry(): DspRealtimeTelemetry {
        val count = metricProcessedBuffers
        val avg = if (count > 0L) metricTotalExecUs / count else 0L
        return DspRealtimeTelemetry(
            processedBuffers = count,
            lastExecUs = metricLastExecUs,
            maxExecUs = metricMaxExecUs,
            avgExecUs = avg,
            lastBudgetUs = metricLastBudgetUs,
            budgetOverrunCount = metricBudgetOverruns,
            isNeutralBypass = metricLastNeutralBypass
        )
    }

    fun resetRealtimeTelemetry() {
        pendingTelemetryReset = true
        metricProcessedBuffers = 0L
        metricLastExecUs = 0L
        metricMaxExecUs = 0L
        metricTotalExecUs = 0L
        metricLastBudgetUs = 0L
        metricBudgetOverruns = 0L
    }

    fun updateState(newState: ObsidianDspState) {
        updateStateAndBands(newState, latestBandCount)
    }

    fun setEqBandCount(bands: Int) {
        val normalized = ObsidianDspSnapshotCompiler.normalizeBandCount(bands)
        if (latestBandCount == normalized) return
        updateStateAndBands(latestRawState, normalized)
    }

    /**
     * Atomically updates both DSP state and EQ band count in a single off-audio-thread
     * snapshot compilation pass, avoiding redundant coefficient recomputations.
     */
    fun updateStateAndBands(newState: ObsidianDspState, bands: Int) {
        val normalizedBands = ObsidianDspSnapshotCompiler.normalizeBandCount(bands)
        val sr: Int
        val snapshot: CompiledDspSnapshot
        synchronized(compileLock) {
            latestRawState = newState
            latestBandCount = normalizedBands
            sr = configuredSampleRate
            snapshot = ObsidianDspSnapshotCompiler.compile(
                state = newState,
                bandCount = normalizedBands,
                srInt = sr,
                version = snapshotSeq.incrementAndGet()
            )
            compiledSnapshotRef.set(snapshot)
        }
        scheduleImpulseLoadIfNeeded(newState, sr)
    }

    /**
     * Schedules impulse response loading/synthesis exclusively on background IO threads,
     * NEVER invoked from the real-time `queueInput()` audio loop.
     */
    private fun scheduleImpulseLoadIfNeeded(state: ObsidianDspState, sr: Int) {
        if (!state.isMasterEnabled || !state.isConvolverEnabled || state.convolverWetPercent <= 0.1f) {
            return
        }
        val customPath = state.customImpulseFilePath.trim()
        val targetIrId = state.selectedImpulseId.ifBlank { "default_studio" }
        val safeRate = sr.coerceAtLeast(8000)
        val requestKey = if (customPath.isNotBlank()) {
            "file:$customPath:$safeRate"
        } else {
            "preset:$targetIrId:$safeRate"
        }
        val alreadyLoaded = if (customPath.isNotBlank()) {
            loadedCustomIrPath == customPath && convolverEngine.isLoaded
        } else {
            loadedImpulseId == targetIrId && loadedCustomIrPath.isEmpty() && convolverEngine.isLoaded
        }
        if (!alreadyLoaded && pendingIrLoadKey.get() != requestKey) {
            pendingIrLoadKey.set(requestKey)
            val mySeq = irRequestSeq.incrementAndGet()
            convolverIoScope.launch {
                synchronized(irLoadMutex) {
                    if (irRequestSeq.get() != mySeq) {
                        return@synchronized
                    }
                    runCatching {
                        if (customPath.isNotBlank()) {
                            val loaded = convolverEngine.loadImpulseFromFile(customPath)
                            if (loaded) {
                                loadedCustomIrPath = customPath
                                loadedImpulseId = ""
                            } else {
                                val irProfile = OBSIDIAN_IMPULSE_RESPONSES.find { it.id == targetIrId }
                                convolverEngine.generateSyntheticImpulse(
                                    decayTimeMs = irProfile?.roomDecayMs ?: 800,
                                    sampleRate = safeRate
                                )
                                loadedImpulseId = targetIrId
                                loadedCustomIrPath = ""
                            }
                        } else {
                            val irProfile = OBSIDIAN_IMPULSE_RESPONSES.find { it.id == targetIrId }
                            convolverEngine.generateSyntheticImpulse(
                                decayTimeMs = irProfile?.roomDecayMs ?: 800,
                                sampleRate = safeRate
                            )
                            loadedImpulseId = targetIrId
                            loadedCustomIrPath = ""
                        }
                    }
                }
                pendingIrLoadKey.compareAndSet(requestKey, "")
            }
        }
    }

    /**
     * Copies precompiled coefficients into audio-thread filter instances in O(N_active) with zero locks,
     * zero trig/math, and zero allocations. Preserves biquad delay lines for click-free transitions.
     */
    private fun applySnapshotOnAudioThread(snap: CompiledDspSnapshot) {
        activeEqCount = snap.activeEqCount
        for (i in 0 until snap.activeEqCount) {
            val bandIdx = snap.activeEqIndices[i]
            activeEqIndices[i] = bandIdx
            eqFilters[bandIdx].applyCoeffs(snap.eqCoeffs[bandIdx])
        }
        activeParametricCount = snap.activeParametricCount
        for (p in 0 until snap.activeParametricCount) {
            parametricFilters[p].applyCoeffs(snap.parametricCoeffs[p])
        }
        compLowLpf.applyCoeffs(snap.compLowCoeffs)
        compMidBpf.applyCoeffs(snap.compMidCoeffs)
        compHighHpf.applyCoeffs(snap.compHighCoeffs)
        bassLpf.applyCoeffs(snap.bassLpfCoeffs)
        bassHpfHarmonics.applyCoeffs(snap.bassHpfHarmonicsCoeffs)
        exciterHpf.applyCoeffs(snap.exciterHpfCoeffs)
        exciterBpf.applyCoeffs(snap.exciterBpfCoeffs)
        crossfeedLpfL.applyCoeffs(snap.crossfeedLpfCoeffs)
        crossfeedLpfR.applyCoeffs(snap.crossfeedLpfCoeffs)

        appliedSampleRate = snap.sampleRate
        appliedSnapshotVersion = snap.version
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }

        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding

        val stateSnapshot: ObsidianDspState
        val compiled: CompiledDspSnapshot
        synchronized(compileLock) {
            configuredSampleRate = sampleRate
            stateSnapshot = latestRawState
            compiled = ObsidianDspSnapshotCompiler.compile(
                state = stateSnapshot,
                bandCount = latestBandCount,
                srInt = sampleRate,
                version = snapshotSeq.incrementAndGet()
            )
            compiledSnapshotRef.set(compiled)
        }
        scheduleImpulseLoadIfNeeded(stateSnapshot, sampleRate)
        applySnapshotOnAudioThread(compiled)
        resetFilterState(compiled.preampScale)
        ensureBlockCapacity(INITIAL_RT_BLOCK_FRAMES)

        return inputAudioFormat
    }

    @Deprecated("Deprecated in BaseAudioProcessor")
    override fun onFlush() {
        val snap = compiledSnapshotRef.get()
        resetFilterState(snap?.preampScale ?: 1.0f)
    }

    override fun onReset() {
        convolverIoScope.coroutineContext.cancelChildren()
        pendingIrLoadKey.set("")
        resetFilterState(1.0f)
    }

    private fun resetFilterState(initialPreampScale: Float = 1.0f) {
        for (f in eqFilters) f.reset()
        for (f in parametricFilters) f.reset()
        compLowLpf.reset()
        compMidBpf.reset()
        compHighHpf.reset()
        envLow = 0.0f; envMid = 0.0f; envHigh = 0.0f
        dynGainLowState = 1.0f; dynGainMidState = 1.0f; dynGainHighState = 1.0f
        dynGainLowStepState = 0.0f; dynGainMidStepState = 0.0f; dynGainHighStepState = 0.0f
        dynBlockCountdownState = 0
        bassLpf.reset()
        bassHpfHarmonics.reset()
        exciterHpf.reset()
        exciterBpf.reset()
        crossfeedLpfL.reset()
        crossfeedLpfR.reset()
        delayBufferL.fill(0f)
        delayBufferR.fill(0f)
        delayIdx = 0
        convolverEngine.reset()
        pcmTapCount = 0
        smoothedPreamp = if (initialPreampScale.isFinite() && initialPreampScale > 0f) initialPreampScale else 1.0f
    }

    private fun ensureBlockCapacity(frameCount: Int) {
        if (blockL.size < frameCount) {
            val nextSize = maxOf(frameCount, blockL.size * 2)
            blockL = FloatArray(nextSize)
            blockR = FloatArray(nextSize)
        }
    }

    private fun recordBufferMetrics(startNs: Long, frameCount: Int, isNeutral: Boolean) {
        val execUs = ((System.nanoTime() - startNs) / 1000L).coerceAtLeast(0L)
        val sr = sampleRate.coerceAtLeast(8000)
        val budgetUs = ((frameCount.toLong() * 1_000_000L) / sr.toLong()).coerceAtLeast(100L)
        if (pendingTelemetryReset) {
            pendingTelemetryReset = false
            metricProcessedBuffers = 1L
            metricLastExecUs = execUs
            metricTotalExecUs = execUs
            metricMaxExecUs = execUs
            metricLastBudgetUs = budgetUs
            metricBudgetOverruns = if (execUs > budgetUs) 1L else 0L
            metricLastNeutralBypass = isNeutral
            return
        }
        metricProcessedBuffers = metricProcessedBuffers + 1L
        metricLastExecUs = execUs
        metricTotalExecUs = metricTotalExecUs + execUs
        metricLastBudgetUs = budgetUs
        metricLastNeutralBypass = isNeutral
        if (execUs > metricMaxExecUs) {
            metricMaxExecUs = execUs
        }
        if (execUs > budgetUs) {
            metricBudgetOverruns = metricBudgetOverruns + 1L
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining() || channelCount <= 0) return

        val startNs = System.nanoTime()
        // 100% LOCK-FREE snapshot acquisition on real-time ExoPlayer audio thread
        val snap = compiledSnapshotRef.get() ?: return
        if (snap.version != appliedSnapshotVersion) {
            applySnapshotOnAudioThread(snap)
        }

        val position = inputBuffer.position()
        val limit = inputBuffer.limit()
        val isFloat = (encoding == C.ENCODING_PCM_FLOAT)
        val bytesPerSample = if (isFloat) 4 else 2
        val bytesPerFrame = bytesPerSample * channelCount

        val remainingBytes = limit - position
        val frameCount = remainingBytes / bytesPerFrame
        if (frameCount <= 0) return

        val processableBytes = frameCount * bytesPerFrame
        val endOffset = position + processableBytes
        val outputBuffer = replaceOutputBuffer(processableBytes)

        val tapVisualizer = com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine.shouldProcessAudioPcm()
        val tapRawPcm = tapVisualizer && com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer.hasActiveRawPcmConsumer
        if (!snap.isMasterEnabled || snap.isEffectivelyNeutral) {
            handleNeutralBypass(
                inputBuffer = inputBuffer,
                outputBuffer = outputBuffer,
                limit = limit,
                endOffset = endOffset,
                frameCount = frameCount,
                bytesPerFrame = bytesPerFrame,
                isFloat = isFloat,
                tapVisualizer = tapVisualizer,
                tapRawPcm = tapRawPcm
            )
            recordBufferMetrics(startNs, frameCount, isNeutral = true)
            return
        }

        val isStereo = channelCount >= 2
        val tapChannels = if (isStereo) 2 else 1
        ensureBlockCapacity(frameCount)
        val bufL = blockL
        val bufR = blockR

        // 0. Decode input PCM into contiguous cache-friendly L/R float blocks
        decodeInputToBlocks(inputBuffer, position, frameCount, bytesPerFrame, isFloat, isStereo, bufL, bufR)

        // 0b. Preamp Gain (1-pole click-free smoothing; fast-pathed to branchless multiply when settled)
        val applyPreamp = snap.applyPreamp
        val preampScale = snap.preampScale
        val needsPreampStage = applyPreamp || abs(smoothedPreamp - 1.0f) > 0.0005f
        if (!needsPreampStage || !smoothedPreamp.isFinite()) {
            smoothedPreamp = 1.0f
        } else if (abs(smoothedPreamp - preampScale) < 1e-5f) {
            smoothedPreamp = preampScale
            if (isStereo) {
                var i = 0
                while (i < frameCount) {
                    bufL[i] *= preampScale
                    bufR[i] *= preampScale
                    i++
                }
            } else {
                var i = 0
                while (i < frameCount) {
                    bufL[i] *= preampScale
                    i++
                }
            }
        } else {
            var curPreamp = smoothedPreamp
            if (isStereo) {
                var i = 0
                while (i < frameCount) {
                    curPreamp += (preampScale - curPreamp) * 0.004f
                    bufL[i] *= curPreamp
                    bufR[i] *= curPreamp
                    i++
                }
            } else {
                var i = 0
                while (i < frameCount) {
                    curPreamp += (preampScale - curPreamp) * 0.004f
                    bufL[i] *= curPreamp
                    i++
                }
            }
            smoothedPreamp = curPreamp
        }

        // 1. Multi-band Graphic Equalizer + Obsidian-DDC (register-pinned block execution)
        val eqCountLocal = activeEqCount
        if (eqCountLocal > 0) {
            val eqFiltersLocal = eqFilters
            val activeEqIndicesLocal = activeEqIndices
            var idx = 0
            if (isStereo) {
                while (idx < eqCountLocal) {
                    eqFiltersLocal[activeEqIndicesLocal[idx]].processStereoBlock(bufL, bufR, frameCount)
                    idx++
                }
            } else {
                while (idx < eqCountLocal) {
                    eqFiltersLocal[activeEqIndicesLocal[idx]].processMonoBlock(bufL, frameCount)
                    idx++
                }
            }
        }

        // 1b. Parametric EQ & AutoEQ IIR Filters (register-pinned block execution)
        val paramCountLocal = activeParametricCount
        if (paramCountLocal > 0) {
            val paramFiltersLocal = parametricFilters
            var pIdx = 0
            if (isStereo) {
                while (pIdx < paramCountLocal) {
                    paramFiltersLocal[pIdx].processStereoBlock(bufL, bufR, frameCount)
                    pIdx++
                }
            } else {
                while (pIdx < paramCountLocal) {
                    paramFiltersLocal[pIdx].processMonoBlock(bufL, frameCount)
                    pIdx++
                }
            }
        }

        // 2. Tube Saturation
        if (snap.applyTube) {
            val drive = snap.tubeDriveMult
            val dry = snap.tubeDry
            val wetNorm = snap.tubeWetNorm
            var i = 0
            while (i < frameCount) {
                val sL = bufL[i]
                bufL[i] = sL * dry + fastTanh(sL * drive) * wetNorm
                if (isStereo) {
                    val sR = bufR[i]
                    bufR[i] = sR * dry + fastTanh(sR * drive) * wetNorm
                }
                i++
            }
        }

        // 3. Psychoacoustic Harmonic Bass
        if (snap.applyBass) {
            val bGain = snap.bassGain
            val lpf = bassLpf
            val hpf = bassHpfHarmonics
            var i = 0
            while (i < frameCount) {
                val lowL = lpf.processLeftActive(bufL[i])
                val harm2L = lowL * abs(lowL) * 1.6f
                bufL[i] += hpf.processLeftActive(harm2L) * bGain
                if (isStereo) {
                    val lowR = lpf.processRightActive(bufR[i])
                    val harm2R = lowR * abs(lowR) * 1.6f
                    bufR[i] += hpf.processRightActive(harm2R) * bGain
                }
                i++
            }
        }

        // 4. Upper Harmonic Exciter / Clarity
        if (snap.applyClarity) {
            val eGain = snap.exciterGain
            val hpf = exciterHpf
            val bpf = exciterBpf
            var i = 0
            while (i < frameCount) {
                val highL = hpf.processLeftActive(bufL[i])
                val harmL = highL - 0.25f * highL * highL * highL
                bufL[i] += bpf.processLeftActive(harmL) * eGain
                if (isStereo) {
                    val highR = hpf.processRightActive(bufR[i])
                    val harmR = highR - 0.25f * highR * highR * highR
                    bufR[i] += bpf.processRightActive(harmR) * eGain
                }
                i++
            }
        }

        // 5. Stereo Imager (energy-compensated Mid/Side width control)
        if (snap.applySurround && isStereo) {
            val widthScale = snap.widthScale
            val widthNorm = snap.widthNorm
            var i = 0
            while (i < frameCount) {
                val sL = bufL[i]
                val sR = bufR[i]
                val mid = 0.5f * (sL + sR)
                val side = 0.5f * (sL - sR) * widthScale
                bufL[i] = (mid + side) * widthNorm
                bufR[i] = (mid - side) * widthNorm
                i++
            }
        }

        // 6. Bauer Crossfeed
        if (snap.applyCrossfeed && isStereo) {
            val dBufL = delayBufferL
            val dBufR = delayBufferR
            val cfL = crossfeedLpfL
            val cfR = crossfeedLpfR
            var dIdx = delayIdx
            var i = 0
            while (i < frameCount) {
                val sL = bufL[i]
                val sR = bufR[i]
                dBufL[dIdx] = cfL.processLeftActive(sL)
                dBufR[dIdx] = cfR.processRightActive(sR)
                val readIdx = (dIdx - 14) and DELAY_BUFFER_MASK
                bufL[i] = sL * 0.85f + dBufR[readIdx] * 0.15f
                bufR[i] = sR * 0.85f + dBufL[readIdx] * 0.15f
                dIdx = (dIdx + 1) and DELAY_BUFFER_MASK
                i++
            }
            delayIdx = dIdx
        }

        // Mirror processed mono buffer into right scratch only if convolver or dynamic system needs it
        if (!isStereo && (snap.convolverRequested || snap.applyDynSystem)) {
            System.arraycopy(bufL, 0, bufR, 0, frameCount)
        }

        // 7. Convolution Reverb (unrolled register-pinned block execution)
        if (snap.convolverRequested && convolverEngine.syncIrSnapshotForBuffer()) {
            convolverEngine.processStereoBlock(bufL, bufR, frameCount, snap.convolverWetRatio)
        }

        // 7b. Dynamic System (3-band complementary leveling + dynamic bass protection)
        if (snap.applyDynSystem) {
            applyDynamicSystemBlock(bufL, bufR, frameCount, snap.applyBassProt, snap.bassDynThresh)
        }

        // 8. Continuous C1-Smooth Soft-Knee Peak Limiter
        applySoftKneeLimiterBlock(
            bufL = bufL,
            bufR = bufR,
            frameCount = frameCount,
            isStereo = isStereo,
            limiterCeil = snap.limiterCeil,
            limiterKneeStart = snap.limiterKneeStart,
            limiterKneeSpan = snap.limiterKneeSpan,
            invLimiterKnee = snap.invLimiterKnee
        )

        // 9. Optional Visualizer Tap (only trailing 256 frames when a visualizer UI is mounted)
        if (tapVisualizer) {
            tapProcessedBlockForVisualizer(bufL, bufR, frameCount, isStereo, tapChannels, tapRawPcm)
        } else {
            pcmTapCount = 0
        }

        // 10. Encode processed blocks back to ExoPlayer output ByteBuffer
        encodeBlocksToOutput(inputBuffer, outputBuffer, position, frameCount, bytesPerFrame, isFloat, isStereo, bufL, bufR)

        inputBuffer.position(endOffset)
        outputBuffer.flip()
        recordBufferMetrics(startNs, frameCount, isNeutral = false)
    }

    private fun handleNeutralBypass(
        inputBuffer: ByteBuffer,
        outputBuffer: ByteBuffer,
        limit: Int,
        endOffset: Int,
        frameCount: Int,
        bytesPerFrame: Int,
        isFloat: Boolean,
        tapVisualizer: Boolean,
        tapRawPcm: Boolean
    ) {
        if (tapVisualizer) {
            val tapChannels = if (channelCount >= 2) 2 else 1
            val maxTapFrames = 256
            val tapFrames = minOf(frameCount, maxTapFrames)
            val tapStartOffset = endOffset - tapFrames * bytesPerFrame

            if (!tapRawPcm) {
                // Single-pass direct ByteBuffer -> analysis ring ingestion (zero staging copy)
                pcmTapCount = 0
                com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine.feedDirectByteBufferPcm(
                    buffer = inputBuffer,
                    startOffset = tapStartOffset,
                    frameCount = tapFrames,
                    bytesPerFrame = bytesPerFrame,
                    channelCount = channelCount,
                    isFloat = isFloat
                )
            } else {
                if (frameCount >= maxTapFrames || pcmTapCount + tapFrames * tapChannels > pcmTapBuffer.size) {
                    pcmTapCount = 0
                }
                var tapOffset = tapStartOffset
                val tapBuf = pcmTapBuffer
                var tapCountLocal = pcmTapCount
                while (tapOffset < endOffset && tapCountLocal + tapChannels <= tapBuf.size) {
                    val sL: Float
                    val sR: Float
                    if (isFloat) {
                        sL = inputBuffer.getFloat(tapOffset)
                        sR = if (channelCount >= 2) inputBuffer.getFloat(tapOffset + 4) else sL
                    } else {
                        sL = inputBuffer.getShort(tapOffset) * INV_PCM16
                        sR = if (channelCount >= 2) inputBuffer.getShort(tapOffset + 2) * INV_PCM16 else sL
                    }
                    tapBuf[tapCountLocal++] = sL
                    if (channelCount >= 2) {
                        tapBuf[tapCountLocal++] = sR
                    }
                    tapOffset += bytesPerFrame
                }
                pcmTapCount = tapCountLocal

                if (pcmTapCount >= 256) {
                    com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer.publishFloatPcm(tapBuf, pcmTapCount, tapChannels)
                    com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine.feedPcmSamples(tapBuf, pcmTapCount, tapChannels)
                    pcmTapCount = 0
                }
            }
        } else {
            pcmTapCount = 0
        }

        // TRUE BIT-EXACT BYPASS: copy input bytes untouched
        inputBuffer.limit(endOffset)
        outputBuffer.put(inputBuffer)
        inputBuffer.limit(limit)
        inputBuffer.position(endOffset)
        outputBuffer.flip()
    }

    private fun decodeInputToBlocks(
        inputBuffer: ByteBuffer,
        startPos: Int,
        frameCount: Int,
        bytesPerFrame: Int,
        isFloat: Boolean,
        isStereo: Boolean,
        bufL: FloatArray,
        bufR: FloatArray
    ) {
        var srcOffset = startPos
        var i = 0
        if (isFloat) {
            if (isStereo) {
                while (i < frameCount) {
                    val fL = inputBuffer.getFloat(srcOffset)
                    val fR = inputBuffer.getFloat(srcOffset + 4)
                    bufL[i] = if (fL.isFinite()) fL else 0.0f
                    bufR[i] = if (fR.isFinite()) fR else 0.0f
                    srcOffset += bytesPerFrame
                    i++
                }
            } else {
                while (i < frameCount) {
                    val fL = inputBuffer.getFloat(srcOffset)
                    bufL[i] = if (fL.isFinite()) fL else 0.0f
                    srcOffset += bytesPerFrame
                    i++
                }
            }
        } else {
            if (isStereo) {
                while (i < frameCount) {
                    bufL[i] = inputBuffer.getShort(srcOffset) * INV_PCM16
                    bufR[i] = inputBuffer.getShort(srcOffset + 2) * INV_PCM16
                    srcOffset += bytesPerFrame
                    i++
                }
            } else {
                while (i < frameCount) {
                    bufL[i] = inputBuffer.getShort(srcOffset) * INV_PCM16
                    srcOffset += bytesPerFrame
                    i++
                }
            }
        }
    }

    private fun applyDynamicSystemBlock(
        bufL: FloatArray,
        bufR: FloatArray,
        frameCount: Int,
        applyBassProt: Boolean,
        bassDynThresh: Float
    ) {
        val dynLowLpf = compLowLpf
        val dynHighHpf = compHighHpf
        var envLowLocal = envLow
        var envMidLocal = envMid
        var envHighLocal = envHigh
        var dynGainLow = dynGainLowState
        var dynGainMid = dynGainMidState
        var dynGainHigh = dynGainHighState
        var dynGainLowStep = dynGainLowStepState
        var dynGainMidStep = dynGainMidStepState
        var dynGainHighStep = dynGainHighStepState
        var dynBlockCountdown = dynBlockCountdownState

        var i = 0
        while (i < frameCount) {
            val sL = bufL[i]
            val sR = bufR[i]
            val lowL = dynLowLpf.processLeftActive(sL)
            val lowR = dynLowLpf.processRightActive(sR)
            val highL = dynHighHpf.processLeftActive(sL)
            val highR = dynHighHpf.processRightActive(sR)
            val midL = sL - lowL - highL
            val midR = sR - lowR - highR

            val peakLow = maxOf(abs(lowL), abs(lowR))
            val peakMid = maxOf(abs(midL), abs(midR))
            val peakHigh = maxOf(abs(highL), abs(highR))

            envLowLocal += (peakLow - envLowLocal) * if (peakLow > envLowLocal) 0.01f else 0.0006f
            envMidLocal += (peakMid - envMidLocal) * if (peakMid > envMidLocal) 0.008f else 0.0005f
            envHighLocal += (peakHigh - envHighLocal) * if (peakHigh > envHighLocal) 0.012f else 0.0007f

            if (dynBlockCountdown <= 0) {
                val targetLow = if (applyBassProt && envLowLocal > bassDynThresh) {
                    fastPow055((bassDynThresh / envLowLocal).coerceIn(0.05f, 1.0f)).coerceIn(0.45f, 1.0f)
                } else 1.0f
                val targetMid = if (envMidLocal > 0.65f) {
                    fastPow035((0.65f / envMidLocal).coerceIn(0.05f, 1.0f)).coerceIn(0.65f, 1.0f)
                } else 1.0f
                val targetHigh = if (envHighLocal > 0.55f) {
                    fastPow040((0.55f / envHighLocal).coerceIn(0.05f, 1.0f)).coerceIn(0.60f, 1.0f)
                } else 1.0f
                dynGainLowStep = (targetLow - dynGainLow) * (1f / 32f)
                dynGainMidStep = (targetMid - dynGainMid) * (1f / 32f)
                dynGainHighStep = (targetHigh - dynGainHigh) * (1f / 32f)
                dynBlockCountdown = 32
            }
            dynGainLow += dynGainLowStep
            dynGainMid += dynGainMidStep
            dynGainHigh += dynGainHighStep
            dynBlockCountdown--

            bufL[i] = lowL * dynGainLow + midL * dynGainMid + highL * dynGainHigh
            bufR[i] = lowR * dynGainLow + midR * dynGainMid + highR * dynGainHigh
            i++
        }

        envLow = envLowLocal
        envMid = envMidLocal
        envHigh = envHighLocal
        dynGainLowState = dynGainLow
        dynGainMidState = dynGainMid
        dynGainHighState = dynGainHigh
        dynGainLowStepState = dynGainLowStep
        dynGainMidStepState = dynGainMidStep
        dynGainHighStepState = dynGainHighStep
        dynBlockCountdownState = dynBlockCountdown
    }

    private fun applySoftKneeLimiterBlock(
        bufL: FloatArray,
        bufR: FloatArray,
        frameCount: Int,
        isStereo: Boolean,
        limiterCeil: Float,
        limiterKneeStart: Float,
        limiterKneeSpan: Float,
        invLimiterKnee: Float
    ) {
        var i = 0
        if (isStereo) {
            while (i < frameCount) {
                var sL = bufL[i]
                var sR = bufR[i]
                if (!sL.isFinite()) sL = 0.0f
                if (!sR.isFinite()) sR = 0.0f
                val absL = abs(sL)
                if (absL > limiterKneeStart) {
                    val compressed = limiterKneeStart + limiterKneeSpan * fastTanh((absL - limiterKneeStart) * invLimiterKnee)
                    sL = if (sL >= 0f) compressed else -compressed
                }
                val absR = abs(sR)
                if (absR > limiterKneeStart) {
                    val compressed = limiterKneeStart + limiterKneeSpan * fastTanh((absR - limiterKneeStart) * invLimiterKnee)
                    sR = if (sR >= 0f) compressed else -compressed
                }
                bufL[i] = sL.coerceIn(-limiterCeil, limiterCeil)
                bufR[i] = sR.coerceIn(-limiterCeil, limiterCeil)
                i++
            }
        } else {
            while (i < frameCount) {
                var sL = bufL[i]
                if (!sL.isFinite()) sL = 0.0f
                val absL = abs(sL)
                if (absL > limiterKneeStart) {
                    val compressed = limiterKneeStart + limiterKneeSpan * fastTanh((absL - limiterKneeStart) * invLimiterKnee)
                    sL = if (sL >= 0f) compressed else -compressed
                }
                bufL[i] = sL.coerceIn(-limiterCeil, limiterCeil)
                i++
            }
        }
    }

    private fun tapProcessedBlockForVisualizer(
        bufL: FloatArray,
        bufR: FloatArray,
        frameCount: Int,
        isStereo: Boolean,
        tapChannels: Int,
        tapRawPcm: Boolean
    ) {
        if (frameCount <= 0) return
        val maxTapFrames = 256
        val tapFrames = minOf(frameCount, maxTapFrames)
        val startIdx = frameCount - tapFrames
        val rightPlanar = if (isStereo && tapChannels >= 2) bufR else null

        // Direct planar handoff from DSP block arrays: zero intermediate interleaved staging copy
        if (tapRawPcm) {
            com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer.publishPlanarFloatPcm(
                left = bufL,
                right = rightPlanar,
                offset = startIdx,
                frameCount = tapFrames
            )
        }
        com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine.feedPlanarPcmSamples(
            left = bufL,
            right = rightPlanar,
            offset = startIdx,
            frameCount = tapFrames
        )
        pcmTapCount = 0
    }

    private fun encodeBlocksToOutput(
        inputBuffer: ByteBuffer,
        outputBuffer: ByteBuffer,
        startPos: Int,
        frameCount: Int,
        bytesPerFrame: Int,
        isFloat: Boolean,
        isStereo: Boolean,
        bufL: FloatArray,
        bufR: FloatArray
    ) {
        val chCount = channelCount
        var i = 0
        if (isFloat) {
            if (chCount == 2) {
                while (i < frameCount) {
                    outputBuffer.putFloat(bufL[i])
                    outputBuffer.putFloat(bufR[i])
                    i++
                }
            } else if (chCount == 1) {
                while (i < frameCount) {
                    outputBuffer.putFloat(bufL[i])
                    i++
                }
            } else {
                var srcOffset = startPos
                while (i < frameCount) {
                    outputBuffer.putFloat(bufL[i])
                    if (isStereo) outputBuffer.putFloat(bufR[i])
                    for (c in 2 until chCount) {
                        outputBuffer.putFloat(inputBuffer.getFloat(srcOffset + c * 4))
                    }
                    srcOffset += bytesPerFrame
                    i++
                }
            }
        } else {
            if (chCount == 2) {
                while (i < frameCount) {
                    outputBuffer.putShort((bufL[i] * 32767.0f).toInt().coerceIn(-32768, 32767).toShort())
                    outputBuffer.putShort((bufR[i] * 32767.0f).toInt().coerceIn(-32768, 32767).toShort())
                    i++
                }
            } else if (chCount == 1) {
                while (i < frameCount) {
                    outputBuffer.putShort((bufL[i] * 32767.0f).toInt().coerceIn(-32768, 32767).toShort())
                    i++
                }
            } else {
                var srcOffset = startPos
                while (i < frameCount) {
                    outputBuffer.putShort((bufL[i] * 32767.0f).toInt().coerceIn(-32768, 32767).toShort())
                    if (isStereo) {
                        outputBuffer.putShort((bufR[i] * 32767.0f).toInt().coerceIn(-32768, 32767).toShort())
                    }
                    for (c in 2 until chCount) {
                        outputBuffer.putShort(inputBuffer.getShort(srcOffset + c * 2))
                    }
                    srcOffset += bytesPerFrame
                    i++
                }
            }
        }
    }
}
