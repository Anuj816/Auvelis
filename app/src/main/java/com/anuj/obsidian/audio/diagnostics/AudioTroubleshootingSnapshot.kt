package com.anuj.obsidian.audio.diagnostics

import androidx.compose.runtime.Immutable
import com.anuj.obsidian.audio.usb.DacClassification
import com.anuj.obsidian.audio.usb.UsbDacInfo
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DspState
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.util.BluetoothAudioInfo
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Immutable
data class ActiveAudioEffect(
    val name: String,
    val detail: String,
    val category: String
)

@Immutable
data class AudioTroubleshootingSnapshot(
    val outputRouteName: String,
    val outputRouteType: String,
    val pipelineMode: String,
    val sourceSampleRateLabel: String,
    val outputSampleRateLabel: String,
    val resamplingNote: String,
    val estimatedLatencyMs: Float,
    val underrunCount: Int,
    val activeEffects: List<ActiveAudioEffect>,
    val isStandardPlayback: Boolean
)

/**
 * Pure diagnostic evaluator that aggregates active output route, sample rate,
 * and every enabled DSP / playback modifier into a single troubleshooting snapshot.
 */
fun buildAudioTroubleshootingSnapshot(
    dacInfo: UsbDacInfo,
    btInfo: BluetoothAudioInfo,
    obsidianDsp: ObsidianDspState,
    dspState: DspState,
    settings: AppSettings,
    playbackSpeed: Float = 1.0f,
    playbackPitch: Float = 1.0f,
    currentTrackSampleRate: String = "",
    currentTrackBitDepth: String = ""
): AudioTroubleshootingSnapshot {
    val routeName = when {
        dacInfo.classification == DacClassification.USB_DIRECT && dacInfo.deviceName.isNotBlank() ->
            dacInfo.deviceName
        btInfo.isConnected && !btInfo.deviceName.isNullOrBlank() ->
            btInfo.deviceName
        dacInfo.deviceName.isNotBlank() ->
            dacInfo.deviceName
        else ->
            "Internal Speaker"
    }

    val routeType = when {
        dacInfo.classification == DacClassification.USB_DIRECT -> "USB Direct DAC"
        btInfo.isConnected -> {
            val codec = btInfo.displayCodec
            if (codec != null) "Bluetooth ($codec)" else "Bluetooth Audio"
        }
        else -> dacInfo.classification.label
    }

    val pipelineMode = when {
        dacInfo.isApi34BitPerfectMixerActive -> "Direct Bit-Perfect (API 34+)"
        dacInfo.isBitPerfect || dspState.isBitPerfectDac -> "Bit-Perfect USB Override"
        settings.dualDeckAAudioLowLatency -> "AAudio Low-Latency"
        dacInfo.offloadActiveBySink -> "Hardware Audio Offload"
        else -> dacInfo.mixerBehaviorLabel.ifBlank { "Standard System Mixer" }
    }

    val sourceRateText = currentTrackSampleRate.ifBlank { dacInfo.currentStreamSampleRate }.ifBlank { "44.1 kHz" }
    val sourceDepthText = currentTrackBitDepth.ifBlank { dacInfo.currentStreamBitDepth }.ifBlank { "16-bit" }
    val sourceSampleRateLabel = "$sourceRateText · $sourceDepthText"

    val resolvedOutputHz = when {
        dacInfo.actualSinkSampleRateHz > 0 -> dacInfo.actualSinkSampleRateHz
        dacInfo.hardwareSampleRate > 0 -> dacInfo.hardwareSampleRate
        else -> 48000
    }
    val outputRateFormatted = if (resolvedOutputHz % 1000 == 0) {
        "${resolvedOutputHz / 1000} kHz"
    } else {
        val tenths = kotlin.math.round(resolvedOutputHz / 100.0).toLong()
        "${tenths / 10L}.${tenths % 10L} kHz"
    }
    val outputSampleRateLabel = when {
        btInfo.isConnected && !btInfo.sampleRate.isNullOrBlank() -> {
            val bits = btInfo.bitsPerSample?.let { " · $it" }.orEmpty()
            "${btInfo.sampleRate}$bits"
        }
        else -> outputRateFormatted
    }

    val sourceHzApprox = parseRateHz(sourceRateText)
    val resamplingNote = when {
        sourceHzApprox > 0 && sourceHzApprox == resolvedOutputHz -> "Native sample rate match"
        dacInfo.isApi34BitPerfectMixerActive || dacInfo.isBitPerfect -> "Direct hardware rate lock"
        sourceHzApprox > 0 && resolvedOutputHz > 0 && sourceHzApprox != resolvedOutputHz ->
            "Resampled ($sourceRateText → $outputRateFormatted)"
        else -> "Standard system routing"
    }

    val effects = buildList {
        if (obsidianDsp.isMasterEnabled) {
            if (obsidianDsp.isEqEnabled && obsidianDsp.eqGains.any { abs(it) > 0.05f }) {
                add(ActiveAudioEffect("Graphic EQ", "${obsidianDsp.eqBandMode}-band active", "DSP"))
            }
            if (obsidianDsp.isParametricEqEnabled && obsidianDsp.parametricBands.any { it.enabled && abs(it.gainDb) > 0.05f }) {
                val label = obsidianDsp.parametricProfileName.ifBlank { "${obsidianDsp.parametricBands.count { it.enabled }} bands" }
                add(ActiveAudioEffect("Parametric EQ", label, "DSP"))
            }
            if (obsidianDsp.isBassEnabled && obsidianDsp.bassGainDb > 0.05f) {
                add(ActiveAudioEffect("Dynamic Bass", "${obsidianDsp.bassMode} (+${formatDiagOneDecimal(obsidianDsp.bassGainDb)} dB)", "DSP"))
            }
            if (obsidianDsp.isClarityEnabled && obsidianDsp.clarityGainDb > 0.05f) {
                add(ActiveAudioEffect("Clarity", "${obsidianDsp.clarityMode} (+${formatDiagOneDecimal(obsidianDsp.clarityGainDb)} dB)", "DSP"))
            }
            if (obsidianDsp.isFieldSurroundEnabled && abs(obsidianDsp.surroundWidthPercent - 100f) > 1f) {
                add(ActiveAudioEffect("Field Surround", "${obsidianDsp.surroundWidthPercent.toInt()}% width", "Spatial"))
            }
            if (obsidianDsp.isTubeEnabled) {
                add(ActiveAudioEffect("Tube Warmth", "${obsidianDsp.tubeType} (${obsidianDsp.tubeDrivePercent.toInt()}%)", "DSP"))
            }
            if (obsidianDsp.isConvolverEnabled) {
                val irLabel = obsidianDsp.customImpulseFileName.ifBlank { obsidianDsp.selectedImpulseId }
                add(ActiveAudioEffect("Convolver", "$irLabel (${obsidianDsp.convolverWetPercent.toInt()}% wet)", "DSP"))
            }
            if (obsidianDsp.isDdcEnabled && obsidianDsp.selectedDdcId != "ddc_flat_studio") {
                add(ActiveAudioEffect("Headphone DDC", obsidianDsp.selectedDdcId, "DSP"))
            }
            if (obsidianDsp.isDynamicSystemEnabled) {
                add(ActiveAudioEffect("Dynamic Limiter", "${formatDiagOneDecimal(obsidianDsp.limiterThresholdDb)} dB ceiling", "Dynamics"))
            }
            if (abs(obsidianDsp.preampGainDb) > 0.05f) {
                add(ActiveAudioEffect("Preamp Gain", "${formatDiagSignedOneDecimal(obsidianDsp.preampGainDb)} dB", "Gain"))
            }
        }

        if (dspState.isBitPerfectDac) {
            add(ActiveAudioEffect("Bit-Perfect USB Mode", "Direct USB DAC override", "Output"))
        }
        if (settings.dualDeckAutoMixEnabled) {
            add(ActiveAudioEffect("Dual-Deck AutoMix", "${settings.dualDeckAutoMixDurationSec.toInt()}s blend", "Engine"))
        }
        if (settings.dualDeckAAudioLowLatency) {
            add(ActiveAudioEffect("AAudio Low-Latency", "Direct low-buffer path", "Engine"))
        }
        if (settings.crossfadeDurationSec > 0.05f) {
            add(ActiveAudioEffect("Crossfade", "${formatDiagOneDecimal(settings.crossfadeDurationSec)}s", "Playback"))
        }
        if (settings.skipSilenceEnabled) {
            add(ActiveAudioEffect("Skip Silence", "Auto-trims quiet gaps", "Playback"))
        }
        if (settings.volumeNormalizationEnabled || (settings.dualDeckReplayGainMode.isNotBlank() && !settings.dualDeckReplayGainMode.equals("OFF", ignoreCase = true))) {
            add(ActiveAudioEffect("Loudness / ReplayGain", settings.dualDeckReplayGainMode.ifBlank { "Normalized" }, "Gain"))
        }
        if (abs(playbackSpeed - 1.0f) > 0.01f) {
            add(ActiveAudioEffect("Playback Speed", formatDiagFactor2x(playbackSpeed), "Playback"))
        }
        if (abs(playbackPitch - 1.0f) > 0.01f) {
            add(ActiveAudioEffect("Pitch Shift", formatDiagFactor2x(playbackPitch), "Playback"))
        }
    }

    val isStandard = !obsidianDsp.isMasterEnabled &&
        !dspState.isBitPerfectDac &&
        !settings.dualDeckAutoMixEnabled &&
        !settings.dualDeckAAudioLowLatency &&
        settings.crossfadeDurationSec <= 0.05f &&
        !settings.skipSilenceEnabled &&
        !settings.volumeNormalizationEnabled &&
        (settings.dualDeckReplayGainMode.isBlank() || settings.dualDeckReplayGainMode.equals("OFF", ignoreCase = true)) &&
        abs(playbackSpeed - 1.0f) <= 0.01f &&
        abs(playbackPitch - 1.0f) <= 0.01f &&
        effects.isEmpty()

    return AudioTroubleshootingSnapshot(
        outputRouteName = routeName,
        outputRouteType = routeType,
        pipelineMode = pipelineMode,
        sourceSampleRateLabel = sourceSampleRateLabel,
        outputSampleRateLabel = outputSampleRateLabel,
        resamplingNote = resamplingNote,
        estimatedLatencyMs = dacInfo.estimatedLatencyMs,
        underrunCount = dacInfo.audioUnderrunCount,
        activeEffects = effects,
        isStandardPlayback = isStandard
    )
}

private val SAMPLE_RATE_NUM_REGEX = Regex("""(\d+(?:\.\d+)?)""")

private fun formatDiagOneDecimal(value: Float): String {
    val tenths = (value * 10f).roundToInt()
    val sign = if (tenths < 0) "-" else ""
    val absT = abs(tenths)
    return "$sign${absT / 10}.${absT % 10}"
}

private fun formatDiagSignedOneDecimal(value: Float): String {
    val tenths = (value * 10f).roundToInt()
    val sign = if (tenths < 0 || (tenths == 0 && value < 0f)) "-" else "+"
    val absT = abs(tenths)
    return "$sign${absT / 10}.${absT % 10}"
}

private fun formatDiagFactor2x(value: Float): String {
    val hundredths = (value * 100f).roundToInt()
    val sign = if (hundredths < 0) "-" else ""
    val absH = abs(hundredths)
    val frac = absH % 100
    return if (frac < 10) "$sign${absH / 100}.0${frac}x" else "$sign${absH / 100}.${frac}x"
}

private fun parseRateHz(raw: String): Int {
    val cleaned = raw.lowercase(Locale.US).replace(",", "").trim()
    val num = SAMPLE_RATE_NUM_REGEX.find(cleaned)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: return 0
    return if (cleaned.contains("khz") || num < 1000.0) (num * 1000.0).toInt() else num.toInt()
}
