package com.anuj.obsidian.ui.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.anuj.obsidian.data.model.OBSIDIAN_IMPULSE_RESPONSES
import com.anuj.obsidian.data.model.ObsidianDspState
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
        private const val INV_PCM24 = 1.0f / 8388608.0f
        private const val INV_PCM32 = 1.0f / 2147483648.0f
        private const val SURROUND_DELAY_SIZE = 8192
        private const val SURROUND_DELAY_MASK = SURROUND_DELAY_SIZE - 1
        private const val HS_DELAY_SIZE = 512
        private const val HS_DELAY_MASK = HS_DELAY_SIZE - 1
        private const val PROT_DELAY_SIZE = 256
        private const val PROT_DELAY_MASK = PROT_DELAY_SIZE - 1
        private const val REVERB_COMBS = 4
        private const val REVERB_ALLPASSES = 2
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

    private val _activeSections = MutableStateFlow<Set<DspSection>>(emptySet())
    /** Live compiled-chain sections (published on snapshot apply; read by DSP UI). */
    val activeSections: StateFlow<Set<DspSection>> = _activeSections.asStateFlow()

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
    private val delayBufferL = FloatArray(SURROUND_DELAY_SIZE)
    private val delayBufferR = FloatArray(SURROUND_DELAY_SIZE)
    private var delayIdx = 0

    // Playback Gain Control (AGC) and FET compressor state (audio-thread exclusive)
    private var agcEnv = 0.0f
    private var agcGain = 1.0f
    private var fetEnv = 0.0f

    // Analog-X, Spectrum Extension, HP Surround+, Dynamic X shelves, Protection, Speaker Optimization
    private val analogXToneFilter = ObsidianBiquadFilter()
    private val specExtHpf = ObsidianBiquadFilter()
    private val specExtBpf = ObsidianBiquadFilter()
    private val hsPlusLpfL = ObsidianBiquadFilter()
    private val hsPlusLpfR = ObsidianBiquadFilter()
    private val xBassShelf = ObsidianBiquadFilter()
    private val xClarityShelf = ObsidianBiquadFilter()
    private val protectionLpfL = ObsidianBiquadFilter()
    private val protectionLpfR = ObsidianBiquadFilter()
    private val speakerHpf = ObsidianBiquadFilter()
    private val speakerPresence = ObsidianBiquadFilter()
    private val speakerAir = ObsidianBiquadFilter()

    // Differential surround / Haas ring buffers
    private val diffBufferL = FloatArray(SURROUND_DELAY_SIZE)
    private val diffBufferR = FloatArray(SURROUND_DELAY_SIZE)
    private var diffIdx = 0
    private val hsDelayL = FloatArray(HS_DELAY_SIZE)
    private val hsDelayR = FloatArray(HS_DELAY_SIZE)
    private var hsDelayIdx = 0
    private val protDelayL = FloatArray(PROT_DELAY_SIZE)
    private val protDelayR = FloatArray(PROT_DELAY_SIZE)
    private var protDelayIdx = 0

    // Algorithmic reverb (4 parallel combs + 2 series allpasses per side)
    private var reverbCombL = Array(REVERB_COMBS) { FloatArray(8) }
    private var reverbCombR = Array(REVERB_COMBS) { FloatArray(8) }
    private val reverbCombIdxL = IntArray(REVERB_COMBS)
    private val reverbCombIdxR = IntArray(REVERB_COMBS)
    private val reverbFilterL = FloatArray(REVERB_COMBS)
    private val reverbFilterR = FloatArray(REVERB_COMBS)
    private var reverbAllpassL = Array(REVERB_ALLPASSES) { FloatArray(8) }
    private var reverbAllpassR = Array(REVERB_ALLPASSES) { FloatArray(8) }
    private val reverbAllpassIdxL = IntArray(REVERB_ALLPASSES)
    private val reverbAllpassIdxR = IntArray(REVERB_ALLPASSES)
    @Volatile private var reverbConfiguredRate = 0
    private var reverbReady = false

    // Master output gain / channel pan smoothing
    private var smoothedOutGainL = 1.0f
    private var smoothedOutGainR = 1.0f

    // Convolution Reverb Engine (lock-free kernel swap)
    val convolverEngine = ObsidianConvolutionEngine()

    // Tap buffer for native visualizer and audio analysis engine
    private val pcmTapBuffer = FloatArray(2048) // 1024 frames x stereo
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
        val initialSnapshot = ObsidianDspSnapshotCompiler.compile(
            state = latestRawState,
            bandCount = latestBandCount,
            srInt = configuredSampleRate,
            version = snapshotSeq.incrementAndGet()
        )
        prepareReverbBuffers(initialSnapshot)
        compiledSnapshotRef.set(initialSnapshot)
    }

    /** Off-audio-thread allocation of reverb delay lines sized for the active sample rate. */
    private fun prepareReverbBuffers(snap: CompiledDspSnapshot) {
        reverbCombL = Array(REVERB_COMBS) { c -> FloatArray(snap.reverbCombL[c]) }
        reverbCombR = Array(REVERB_COMBS) { c -> FloatArray(snap.reverbCombR[c]) }
        reverbAllpassL = Array(REVERB_ALLPASSES) { a -> FloatArray(snap.reverbAllpassL[a]) }
        reverbAllpassR = Array(REVERB_ALLPASSES) { a -> FloatArray(snap.reverbAllpassR[a]) }
        reverbCombIdxL.fill(0)
        reverbCombIdxR.fill(0)
        reverbAllpassIdxL.fill(0)
        reverbAllpassIdxR.fill(0)
        reverbFilterL.fill(0f)
        reverbFilterR.fill(0f)
        reverbConfiguredRate = snap.sampleRate
        reverbReady = true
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
        analogXToneFilter.applyCoeffs(snap.analogXToneCoeffs)
        specExtHpf.applyCoeffs(snap.specExtHpfCoeffs)
        specExtBpf.applyCoeffs(snap.specExtBpfCoeffs)
        hsPlusLpfL.applyCoeffs(snap.hsPlusLpfCoeffs)
        hsPlusLpfR.applyCoeffs(snap.hsPlusLpfCoeffs)
        xBassShelf.applyCoeffs(snap.xBassShelfCoeffs)
        xClarityShelf.applyCoeffs(snap.xClarityShelfCoeffs)
        protectionLpfL.applyCoeffs(snap.protectionLpfCoeffs)
        protectionLpfR.applyCoeffs(snap.protectionLpfCoeffs)
        speakerHpf.applyCoeffs(snap.speakerHpfCoeffs)
        speakerPresence.applyCoeffs(snap.speakerPresenceCoeffs)
        speakerAir.applyCoeffs(snap.speakerAirCoeffs)

        appliedSampleRate = snap.sampleRate
        appliedSnapshotVersion = snap.version
        _activeSections.value = snap.activeDspSections()
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_24BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_32BIT &&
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
        prepareReverbBuffers(compiled)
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
        analogXToneFilter.reset()
        specExtHpf.reset()
        specExtBpf.reset()
        hsPlusLpfL.reset()
        hsPlusLpfR.reset()
        xBassShelf.reset()
        xClarityShelf.reset()
        protectionLpfL.reset()
        protectionLpfR.reset()
        speakerHpf.reset()
        speakerPresence.reset()
        speakerAir.reset()
        delayBufferL.fill(0f)
        delayBufferR.fill(0f)
        delayIdx = 0
        diffBufferL.fill(0f)
        diffBufferR.fill(0f)
        diffIdx = 0
        hsDelayL.fill(0f)
        hsDelayR.fill(0f)
        hsDelayIdx = 0
        protDelayL.fill(0f)
        protDelayR.fill(0f)
        protDelayIdx = 0
        for (c in 0 until REVERB_COMBS) {
            reverbCombL[c].fill(0f)
            reverbCombR[c].fill(0f)
            reverbCombIdxL[c] = 0
            reverbCombIdxR[c] = 0
            reverbFilterL[c] = 0f
            reverbFilterR[c] = 0f
        }
        for (a in 0 until REVERB_ALLPASSES) {
            reverbAllpassL[a].fill(0f)
            reverbAllpassR[a].fill(0f)
            reverbAllpassIdxL[a] = 0
            reverbAllpassIdxR[a] = 0
        }
        agcEnv = 0f
        agcGain = 1f
        fetEnv = 0f
        smoothedOutGainL = 1f
        smoothedOutGainR = 1f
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
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_32BIT -> 4
            C.ENCODING_PCM_24BIT -> 3
            else -> 2
        }
        val bytesPerFrame = bytesPerSample * channelCount

        val remainingBytes = limit - position
        val frameCount = remainingBytes / bytesPerFrame
        if (frameCount <= 0) return

        val processableBytes = frameCount * bytesPerFrame
        val endOffset = position + processableBytes
        val outputBuffer = replaceOutputBuffer(processableBytes)
        outputBuffer.order(inputBuffer.order())

        val tapVisualizer = com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine.shouldProcessAudioPcm()
        val supportsDirectTap = encoding == C.ENCODING_PCM_16BIT || encoding == C.ENCODING_PCM_FLOAT
        val tapRawPcm = tapVisualizer && (
            com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer.hasActiveRawPcmConsumer || !supportsDirectTap
            )
        if (!snap.isMasterEnabled || snap.isEffectivelyNeutral) {
            handleNeutralBypass(
                inputBuffer = inputBuffer,
                outputBuffer = outputBuffer,
                limit = limit,
                endOffset = endOffset,
                frameCount = frameCount,
                bytesPerFrame = bytesPerFrame,
                encoding = encoding,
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
        decodeInputToBlocks(inputBuffer, position, frameCount, bytesPerFrame, encoding, isStereo, bufL, bufR)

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

        // 1c. Playback Gain Control (V4A-style AGC with smoothed envelope and output ceiling)
        if (snap.applyAgc) {
            val target = snap.agcTargetRms
            val maxG = snap.agcMaxGain
            val maxOut = snap.agcMaxOutput
            val atk = snap.agcAttackCoef
            val rel = snap.agcReleaseCoef
            var env = if (agcEnv.isFinite()) agcEnv.coerceIn(0f, 4f) else 0f
            var gain = if (agcGain.isFinite()) agcGain.coerceIn(1f, maxG) else 1f
            var i = 0
            if (isStereo) {
                while (i < frameCount) {
                    val sL = bufL[i]
                    val sR = bufR[i]
                    val peak = maxOf(abs(sL), abs(sR))
                    env += (peak - env) * if (peak > env) atk else rel
                    val desired = (target / (env + 0.0008f)).coerceIn(1f, maxG)
                    gain += (desired - gain) * 0.0025f
                    bufL[i] = (sL * gain).coerceIn(-maxOut, maxOut)
                    bufR[i] = (sR * gain).coerceIn(-maxOut, maxOut)
                    i++
                }
            } else {
                while (i < frameCount) {
                    val sL = bufL[i]
                    val peak = abs(sL)
                    env += (peak - env) * if (peak > env) atk else rel
                    val desired = (target / (env + 0.0008f)).coerceIn(1f, maxG)
                    gain += (desired - gain) * 0.0025f
                    bufL[i] = (sL * gain).coerceIn(-maxOut, maxOut)
                    i++
                }
            }
            agcEnv = env
            agcGain = gain
        }

        // 1d. FET Compressor (soft-knee, stereo-linked, precompiled transfer curve)
        if (snap.applyFet) {
            val lut = snap.fetLut
            val atk = snap.fetAttackCoef
            val rel = snap.fetReleaseCoef
            var env = if (fetEnv.isFinite()) fetEnv.coerceIn(0f, 1f) else 0f
            val lastIdx = DSP_FET_CURVE_STEPS - 1
            var i = 0
            if (isStereo) {
                while (i < frameCount) {
                    val sL = bufL[i]
                    val sR = bufR[i]
                    val level = maxOf(abs(sL), abs(sR)).coerceIn(0f, 1f)
                    env += (level - env) * if (level > env) atk else rel
                    if (!env.isFinite()) env = 0f
                    val pos = env.coerceIn(0f, 1f) * DSP_FET_CURVE_STEPS.toFloat()
                    var idx = pos.toInt()
                    if (idx < 0) idx = 0 else if (idx > lastIdx) idx = lastIdx
                    val frac = (pos - idx).coerceIn(0f, 1f)
                    val g = lut[idx] + (lut[idx + 1] - lut[idx]) * frac
                    bufL[i] = sL * g
                    bufR[i] = sR * g
                    i++
                }
            } else {
                while (i < frameCount) {
                    val sL = bufL[i]
                    val level = abs(sL).coerceIn(0f, 1f)
                    env += (level - env) * if (level > env) atk else rel
                    if (!env.isFinite()) env = 0f
                    val pos = env.coerceIn(0f, 1f) * DSP_FET_CURVE_STEPS.toFloat()
                    var idx = pos.toInt()
                    if (idx < 0) idx = 0 else if (idx > lastIdx) idx = lastIdx
                    val frac = (pos - idx).coerceIn(0f, 1f)
                    val g = lut[idx] + (lut[idx + 1] - lut[idx]) * frac
                    bufL[i] = sL * g
                    i++
                }
            }
            fetEnv = env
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

        // 2b. Analog-X Waveshaper (Warm Tube / FET Drive / Vintage Tape + tone shelf)
        if (snap.applyAnalogX) {
            val drive = snap.analogXDrive
            val wet = snap.analogXWet
            val dry = 1f - wet
            val bias = snap.analogXBias
            val biasTanh = snap.analogXBiasTanh
            val norm = snap.analogXNorm
            var i = 0
            if (isStereo) {
                while (i < frameCount) {
                    val sL = bufL[i]
                    val sR = bufR[i]
                    val shapedL = (fastTanh(sL * drive + bias) - biasTanh) * norm
                    val shapedR = (fastTanh(sR * drive + bias) - biasTanh) * norm
                    bufL[i] = sL * dry + shapedL * wet
                    bufR[i] = sR * dry + shapedR * wet
                    i++
                }
            } else {
                while (i < frameCount) {
                    val sL = bufL[i]
                    val shapedL = (fastTanh(sL * drive + bias) - biasTanh) * norm
                    bufL[i] = sL * dry + shapedL * wet
                    i++
                }
            }
            if (isStereo) {
                analogXToneFilter.processStereoBlock(bufL, bufR, frameCount)
            } else {
                analogXToneFilter.processMonoBlock(bufL, frameCount)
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

        // 4b. Spectrum Extension (V4A exciter: upper harmonic synthesis)
        if (snap.applySpectrumExt) {
            val sGain = snap.spectrumExtGain
            val hpf = specExtHpf
            val bpf = specExtBpf
            var i = 0
            while (i < frameCount) {
                val highL = hpf.processLeftActive(bufL[i])
                val harmL = highL - 0.30f * highL * highL * highL
                bufL[i] += bpf.processLeftActive(harmL) * sGain
                if (isStereo) {
                    val highR = hpf.processRightActive(bufR[i])
                    val harmR = highR - 0.30f * highR * highR * highR
                    bufR[i] += bpf.processRightActive(harmR) * sGain
                }
                i++
            }
        }

        // Mirror mono scratch into the right buffer for stereo-pair stages below
        if (!isStereo && snap.needStereoScratch) {
            System.arraycopy(bufL, 0, bufR, 0, frameCount)
        }

        // 5. Stereo Imager (energy-compensated Mid/Side width + mid image control)
        if (snap.applySurround && isStereo) {
            val widthScale = snap.widthScale
            val widthNorm = snap.widthNorm
            val midScale = snap.midImageScale
            var i = 0
            while (i < frameCount) {
                val sL = bufL[i]
                val sR = bufR[i]
                val mid = 0.5f * (sL + sR) * midScale
                val side = 0.5f * (sL - sR) * widthScale
                bufL[i] = (mid + side) * widthNorm
                bufR[i] = (mid - side) * widthNorm
                i++
            }
        }

        // 6. Field Surround Haas Crossfeed (true Haas delay up to 35 ms)
        if (snap.applyCrossfeed && isStereo) {
            val dBufL = delayBufferL
            val dBufR = delayBufferR
            val cfL = crossfeedLpfL
            val cfR = crossfeedLpfR
            val d = snap.haasDelaySamples
            var dIdx = delayIdx
            var i = 0
            while (i < frameCount) {
                val sL = bufL[i]
                val sR = bufR[i]
                dBufL[dIdx] = cfL.processLeftActive(sL)
                dBufR[dIdx] = cfR.processRightActive(sR)
                val readIdx = (dIdx - d) and SURROUND_DELAY_MASK
                bufL[i] = sL * 0.85f + dBufR[readIdx] * 0.15f
                bufR[i] = sR * 0.85f + dBufL[readIdx] * 0.15f
                dIdx = (dIdx + 1) and SURROUND_DELAY_MASK
                i++
            }
            delayIdx = dIdx
        }

        // 6b. Differential Surround (5-35 ms cross-channel rear reflection)
        if (snap.applyDiffSurround && isStereo) {
            val dBufL = diffBufferL
            val dBufR = diffBufferR
            val d = snap.diffSurroundDelay
            val level = snap.diffSurroundLevel
            var dIdx = diffIdx
            var i = 0
            while (i < frameCount) {
                val sL = bufL[i]
                val sR = bufR[i]
                dBufL[dIdx] = sL
                dBufR[dIdx] = sR
                val readIdx = (dIdx - d) and SURROUND_DELAY_MASK
                bufL[i] = sL + dBufR[readIdx] * level
                bufR[i] = sR + dBufL[readIdx] * level
                dIdx = (dIdx + 1) and SURROUND_DELAY_MASK
                i++
            }
            diffIdx = dIdx
        }

        // 6c. Headphone Surround+ (short cross-ear delay with lowpass)
        if (snap.applyHsPlus && isStereo) {
            val hBufL = hsDelayL
            val hBufR = hsDelayR
            val lpfL = hsPlusLpfL
            val lpfR = hsPlusLpfR
            val d = snap.hsPlusDelay
            val mix = snap.hsPlusMix
            var idx = hsDelayIdx
            var i = 0
            while (i < frameCount) {
                val sL = bufL[i]
                val sR = bufR[i]
                hBufL[idx] = sL
                hBufR[idx] = sR
                val readIdx = (idx - d) and HS_DELAY_MASK
                bufL[i] = sL + lpfL.processLeftActive(hBufR[readIdx]) * mix
                bufR[i] = sR + lpfR.processRightActive(hBufL[readIdx]) * mix
                idx = (idx + 1) and HS_DELAY_MASK
                i++
            }
            hsDelayIdx = idx
        }

        // 6d. Algorithmic Reverb (4 combs + 2 allpasses per channel)
        if (snap.applyReverb && reverbReady && reverbConfiguredRate == snap.sampleRate) {
            applyReverbBlock(bufL, bufR, frameCount, snap)
        }

        // 7. Convolution Reverb (unrolled register-pinned block execution)
        if (snap.convolverRequested && convolverEngine.syncIrSnapshotForBuffer()) {
            convolverEngine.processStereoBlock(bufL, bufR, frameCount, snap.convolverWetRatio)
        }

        // 7a. Dynamic System XBass / XClarity tone shelves (ahead of band leveling)
        if (snap.applyXBassShelf) {
            xBassShelf.processStereoBlock(bufL, bufR, frameCount)
        }
        if (snap.applyXClarityShelf) {
            xClarityShelf.processStereoBlock(bufL, bufR, frameCount)
        }

        // 7b. Dynamic System (3-band complementary leveling + dynamic bass protection)
        if (snap.applyDynSystem) {
            applyDynamicSystemBlock(bufL, bufR, frameCount, snap.applyBassProt, snap.bassDynThresh)
        }

        // 7c. Speaker Optimization (phone-speaker bass roll-off, presence and air)
        if (snap.applySpeakerOpt) {
            speakerHpf.processStereoBlock(bufL, bufR, frameCount)
            speakerPresence.processStereoBlock(bufL, bufR, frameCount)
            speakerAir.processStereoBlock(bufL, bufR, frameCount)
        }

        // 7d. Master Output Gain & Channel Pan (linear smoothed)
        val needsOutGain = snap.applyOutputGain || abs(smoothedOutGainL - 1f) > 0.0005f || abs(smoothedOutGainR - 1f) > 0.0005f
        if (!needsOutGain || !smoothedOutGainL.isFinite() || !smoothedOutGainR.isFinite()) {
            smoothedOutGainL = 1f
            smoothedOutGainR = 1f
        } else {
            val targetL = if (snap.applyOutputGain) snap.outputGainL else 1f
            val targetR = if (snap.applyOutputGain) snap.outputGainR else 1f
            if (abs(smoothedOutGainL - targetL) < 1e-5f && abs(smoothedOutGainR - targetR) < 1e-5f) {
                smoothedOutGainL = targetL
                smoothedOutGainR = targetR
                var i = 0
                while (i < frameCount) {
                    bufL[i] *= targetL
                    if (isStereo) bufR[i] *= targetR
                    i++
                }
            } else {
                var gL = smoothedOutGainL
                var gR = smoothedOutGainR
                var i = 0
                while (i < frameCount) {
                    gL += (targetL - gL) * 0.004f
                    gR += (targetR - gR) * 0.004f
                    bufL[i] *= gL
                    if (isStereo) bufR[i] *= gR
                    i++
                }
                smoothedOutGainL = gL
                smoothedOutGainR = gR
            }
        }

        // 7e. Auditory System Protection (Cure-style delayed crossfeed limiter-friendly stage)
        if (snap.applyProtection && isStereo) {
            val pBufL = protDelayL
            val pBufR = protDelayR
            val lpfL = protectionLpfL
            val lpfR = protectionLpfR
            val d = snap.protectionDelay
            val mix = snap.protectionMix
            val dryAmt = 1f - mix * 0.5f
            var idx = protDelayIdx
            var i = 0
            while (i < frameCount) {
                val sL = bufL[i]
                val sR = bufR[i]
                pBufL[idx] = sL
                pBufR[idx] = sR
                val readIdx = (idx - d) and PROT_DELAY_MASK
                bufL[i] = sL * dryAmt + lpfL.processLeftActive(pBufR[readIdx]) * mix
                bufR[i] = sR * dryAmt + lpfR.processRightActive(pBufL[readIdx]) * mix
                idx = (idx + 1) and PROT_DELAY_MASK
                i++
            }
            protDelayIdx = idx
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

        // 9. Optional Visualizer Tap (only trailing 1024 frames when a visualizer UI is mounted)
        if (tapVisualizer) {
            tapProcessedBlockForVisualizer(bufL, bufR, frameCount, isStereo, tapChannels, tapRawPcm)
        } else {
            pcmTapCount = 0
        }

        // 10. Encode processed blocks back to ExoPlayer output ByteBuffer
        encodeBlocksToOutput(inputBuffer, outputBuffer, position, frameCount, bytesPerFrame, encoding, isStereo, bufL, bufR)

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
        encoding: Int,
        tapVisualizer: Boolean,
        tapRawPcm: Boolean
    ) {
        if (tapVisualizer) {
            val tapChannels = if (channelCount >= 2) 2 else 1
            val maxTapFrames = 1024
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
                    isFloat = encoding == C.ENCODING_PCM_FLOAT
                )
            } else {
                if (frameCount >= maxTapFrames || pcmTapCount + tapFrames * tapChannels > pcmTapBuffer.size) {
                    pcmTapCount = 0
                }
                var tapOffset = tapStartOffset
                val tapBuf = pcmTapBuffer
                var tapCountLocal = pcmTapCount
                val littleEndian = inputBuffer.order() == java.nio.ByteOrder.LITTLE_ENDIAN
                val bytesPerSample = bytesPerFrame / channelCount.coerceAtLeast(1)
                while (tapOffset < endOffset && tapCountLocal + tapChannels <= tapBuf.size) {
                    val sL = readPcmSample(inputBuffer, tapOffset, encoding, littleEndian)
                    val sR = if (channelCount >= 2) {
                        readPcmSample(inputBuffer, tapOffset + bytesPerSample, encoding, littleEndian)
                    } else {
                        sL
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
        encoding: Int,
        isStereo: Boolean,
        bufL: FloatArray,
        bufR: FloatArray
    ) {
        val littleEndian = inputBuffer.order() == java.nio.ByteOrder.LITTLE_ENDIAN
        val bytesPerSample = bytesPerFrame / channelCount.coerceAtLeast(1)
        var srcOffset = startPos
        var i = 0
        if (isStereo) {
            while (i < frameCount) {
                bufL[i] = readPcmSample(inputBuffer, srcOffset, encoding, littleEndian)
                bufR[i] = readPcmSample(inputBuffer, srcOffset + bytesPerSample, encoding, littleEndian)
                srcOffset += bytesPerFrame
                i++
            }
        } else {
            while (i < frameCount) {
                bufL[i] = readPcmSample(inputBuffer, srcOffset, encoding, littleEndian)
                srcOffset += bytesPerFrame
                i++
            }
        }
    }

    private fun readPcmSample(buffer: ByteBuffer, offset: Int, enc: Int, littleEndian: Boolean): Float {
        return when (enc) {
            C.ENCODING_PCM_FLOAT -> buffer.getFloat(offset).let { if (it.isFinite()) it else 0f }
            C.ENCODING_PCM_16BIT -> buffer.getShort(offset) * INV_PCM16
            C.ENCODING_PCM_24BIT -> {
                val b0 = buffer.get(offset).toInt() and 0xFF
                val b1 = buffer.get(offset + 1).toInt() and 0xFF
                val b2 = buffer.get(offset + 2).toInt() and 0xFF
                val raw = if (littleEndian) {
                    b0 or (b1 shl 8) or (b2 shl 16)
                } else {
                    (b0 shl 16) or (b1 shl 8) or b2
                }
                ((raw shl 8) shr 8) * INV_PCM24
            }
            C.ENCODING_PCM_32BIT -> buffer.getInt(offset) * INV_PCM32
            else -> 0f
        }
    }

    private fun writePcmSample(buffer: ByteBuffer, value: Float, enc: Int, littleEndian: Boolean) {
        val v = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
        when (enc) {
            C.ENCODING_PCM_FLOAT -> buffer.putFloat(v)
            C.ENCODING_PCM_16BIT -> buffer.putShort((v * 32767f).toInt().coerceIn(-32768, 32767).toShort())
            C.ENCODING_PCM_24BIT -> {
                val s = (v * 8388607f).toInt().coerceIn(-8388608, 8388607)
                if (littleEndian) {
                    buffer.put((s and 0xFF).toByte())
                    buffer.put((s shr 8 and 0xFF).toByte())
                    buffer.put((s shr 16 and 0xFF).toByte())
                } else {
                    buffer.put((s shr 16 and 0xFF).toByte())
                    buffer.put((s shr 8 and 0xFF).toByte())
                    buffer.put((s and 0xFF).toByte())
                }
            }
            C.ENCODING_PCM_32BIT -> {
                val s = (v.toDouble() * 2147483647.0).toLong()
                    .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                buffer.putInt(s)
            }
            else -> buffer.putShort(0)
        }
    }

    /**
     * Freeverb-style algorithmic room: 4 parallel damped feedback combs followed by
     * 2 series allpass diffusers per channel. Zero allocations; all delay lines preallocated.
     */
    private fun applyReverbBlock(
        bufL: FloatArray,
        bufR: FloatArray,
        frameCount: Int,
        snap: CompiledDspSnapshot
    ) {
        val fb = snap.reverbFeedback
        val damp = snap.reverbDamp
        val dampInv = 1f - damp
        val wet1 = snap.reverbWet1
        val wet2 = snap.reverbWet2
        val dry = snap.reverbDry
        val combsL = reverbCombL
        val combsR = reverbCombR
        val apsL = reverbAllpassL
        val apsR = reverbAllpassR
        val combLenL = snap.reverbCombL
        val combLenR = snap.reverbCombR
        val apLenL = snap.reverbAllpassL
        val apLenR = snap.reverbAllpassR
        val combIdxL = reverbCombIdxL
        val combIdxR = reverbCombIdxR
        val apIdxL = reverbAllpassIdxL
        val apIdxR = reverbAllpassIdxR
        val filtL = reverbFilterL
        val filtR = reverbFilterR
        var i = 0
        while (i < frameCount) {
            val inL = bufL[i]
            val inR = bufR[i]
            if (!inL.isFinite() || !inR.isFinite()) {
                bufL[i] = 0f
                bufR[i] = 0f
                i++
                continue
            }
            val monoIn = (inL + inR) * 0.0075f
            var accL = 0f
            var accR = 0f
            var c = 0
            while (c < REVERB_COMBS) {
                val lenL = combLenL[c]
                val bufLc = combsL[c]
                var idxL = combIdxL[c]
                if (idxL >= lenL || idxL < 0) idxL = 0
                val outL = bufLc[idxL]
                filtL[c] = outL * dampInv + filtL[c] * damp
                bufLc[idxL] = monoIn + filtL[c] * fb
                idxL++
                if (idxL >= lenL) idxL = 0
                combIdxL[c] = idxL
                accL += outL

                val lenR = combLenR[c]
                val bufRc = combsR[c]
                var idxR = combIdxR[c]
                if (idxR >= lenR || idxR < 0) idxR = 0
                val outR = bufRc[idxR]
                filtR[c] = outR * dampInv + filtR[c] * damp
                bufRc[idxR] = monoIn + filtR[c] * fb
                idxR++
                if (idxR >= lenR) idxR = 0
                combIdxR[c] = idxR
                accR += outR
                c++
            }
            var a = 0
            while (a < REVERB_ALLPASSES) {
                val lenL = apLenL[a]
                val bufLa = apsL[a]
                var idxL = apIdxL[a]
                if (idxL >= lenL || idxL < 0) idxL = 0
                val bufOutL = bufLa[idxL]
                val outL = -accL + bufOutL
                bufLa[idxL] = accL + bufOutL * 0.5f
                idxL++
                if (idxL >= lenL) idxL = 0
                apIdxL[a] = idxL
                accL = outL

                val lenR = apLenR[a]
                val bufRa = apsR[a]
                var idxR = apIdxR[a]
                if (idxR >= lenR || idxR < 0) idxR = 0
                val bufOutR = bufRa[idxR]
                val outR = -accR + bufOutR
                bufRa[idxR] = accR + bufOutR * 0.5f
                idxR++
                if (idxR >= lenR) idxR = 0
                apIdxR[a] = idxR
                accR = outR
                a++
            }
            val outL = accL * wet1 + accR * wet2 + inL * dry
            val outR = accR * wet1 + accL * wet2 + inR * dry
            bufL[i] = if (outL.isFinite()) outL else 0f
            bufR[i] = if (outR.isFinite()) outR else 0f
            i++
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
        val maxTapFrames = 1024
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
        encoding: Int,
        isStereo: Boolean,
        bufL: FloatArray,
        bufR: FloatArray
    ) {
        val chCount = channelCount
        val littleEndian = inputBuffer.order() == java.nio.ByteOrder.LITTLE_ENDIAN
        val bytesPerSample = bytesPerFrame / chCount.coerceAtLeast(1)
        var i = 0
        if (chCount == 2) {
            while (i < frameCount) {
                writePcmSample(outputBuffer, bufL[i], encoding, littleEndian)
                writePcmSample(outputBuffer, bufR[i], encoding, littleEndian)
                i++
            }
        } else if (chCount == 1) {
            while (i < frameCount) {
                writePcmSample(outputBuffer, bufL[i], encoding, littleEndian)
                i++
            }
        } else {
            var srcOffset = startPos
            while (i < frameCount) {
                writePcmSample(outputBuffer, bufL[i], encoding, littleEndian)
                if (isStereo) writePcmSample(outputBuffer, bufR[i], encoding, littleEndian)
                for (c in 2 until chCount) {
                    var b = 0
                    val extraOffset = srcOffset + c * bytesPerSample
                    while (b < bytesPerSample) {
                        outputBuffer.put(inputBuffer.get(extraOffset + b))
                        b++
                    }
                }
                srcOffset += bytesPerFrame
                i++
            }
        }
    }
}
