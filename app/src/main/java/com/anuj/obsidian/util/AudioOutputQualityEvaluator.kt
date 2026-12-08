package com.anuj.obsidian.util

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import androidx.compose.runtime.Immutable
import com.anuj.obsidian.audio.usb.UsbDacHardwareStatus
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import java.util.Locale
import kotlin.math.roundToInt

@Immutable
data class AudioOutputState(
    val isBitPerfect: Boolean,
    val isUsbDac: Boolean,
    val isBluetooth: Boolean,
    val hardwareNativeSampleRate: Int,
    val sourceSampleRate: Int,
    val outputStatusLabel: String,
    val statusDetail: String
)

object AudioOutputQualityEvaluator {
    fun evaluate(
        context: Context,
        sourceSampleRateText: String,
        dacStatus: UsbDacHardwareStatus = UsbDacOutputManager.hardwareStatus.value
    ): AudioOutputState {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val nativeSampleRateStr = audioManager?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
        val nativeSampleRate = nativeSampleRateStr?.toIntOrNull()?.takeIf { it > 0 }
            ?: runCatching { AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC) }
                .getOrNull()?.takeIf { it > 0 }
            ?: 0

        var hasUsbDac = false
        var hasBluetooth = false

        if (audioManager != null) {
            val devices = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
                .getOrDefault(emptyArray())
            for (dev in devices) {
                when (dev.type) {
                    AudioDeviceInfo.TYPE_USB_DEVICE,
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_USB_ACCESSORY -> hasUsbDac = true
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> hasBluetooth = true
                    else -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            (dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET || dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
                        ) {
                            hasBluetooth = true
                        }
                    }
                }
            }
        }

        // Parse only verified source sample rate; return 0 when missing or invalid.
        val sourceRate = parseSampleRate(sourceSampleRateText)
        val isTrueBitPerfect = dacStatus.isBitPerfect && hasUsbDac
        val hasKnownRates = sourceRate > 0 && nativeSampleRate > 0
        val isNativeRateMatch = !hasUsbDac && !hasBluetooth && hasKnownRates && sourceRate == nativeSampleRate
        val isResampled = !hasUsbDac && !hasBluetooth && hasKnownRates && sourceRate != nativeSampleRate

        val label = when {
            isTrueBitPerfect -> "USB BIT-PERFECT"
            hasUsbDac -> "USB AUDIO"
            hasBluetooth -> "BT AUDIO"
            isNativeRateMatch -> "NATIVE RATE"
            isResampled -> "SRC RESAMPLED"
            nativeSampleRate > 0 -> "OS AUDIO"
            else -> "AUDIO ENGINE"
        }

        val detail = when {
            isTrueBitPerfect -> {
                val rate = if (sourceRate > 0) sourceRate else nativeSampleRate
                if (rate > 0) "Direct USB DAC pipeline active (${formatKhz(rate)})"
                else "Direct USB DAC hardware pipeline active"
            }
            hasUsbDac -> {
                if (nativeSampleRate > 0) "USB DAC active via OS mixer (${formatKhz(nativeSampleRate)})"
                else "USB DAC active via OS mixer"
            }
            hasBluetooth -> {
                if (nativeSampleRate > 0) "Bluetooth wireless audio (${formatKhz(nativeSampleRate)})"
                else "Bluetooth wireless audio"
            }
            isNativeRateMatch -> "Native ${formatKhz(nativeSampleRate)} OS mixer clock match"
            isResampled -> "${formatKhz(sourceRate)} → ${formatKhz(nativeSampleRate)}"
            nativeSampleRate > 0 -> "${formatKhz(nativeSampleRate)} system output"
            else -> "32-bit float audio engine"
        }

        return AudioOutputState(
            isBitPerfect = isTrueBitPerfect,
            isUsbDac = hasUsbDac,
            isBluetooth = hasBluetooth,
            hardwareNativeSampleRate = nativeSampleRate,
            sourceSampleRate = sourceRate,
            outputStatusLabel = label,
            statusDetail = detail
        )
    }

    /**
     * Builds a compact telemetry line strictly from detected/verified track metadata.
     * Unverified fields (blank format, blank sample rate, missing bitrate) are omitted rather than fabricated.
     */
    fun buildVerifiedAudioSpecLine(
        sampleRate: String,
        bitrateKbps: Int,
        fileSizeMb: Float,
        durationSeconds: Int,
        format: String,
        bitDepth: Int = 0,
        loudnessLufs: Float? = null,
        bpm: Float? = null,
        musicalKey: String? = null
    ): String {
        val parts = ArrayList<String>(6)

        val cleanSampleRate = sampleRate.trim()
        if (cleanSampleRate.isNotEmpty() && parseSampleRate(cleanSampleRate) > 0) {
            parts.add(cleanSampleRate.uppercase(Locale.US))
        }

        if (bitDepth > 0) {
            parts.add("${bitDepth}-BIT")
        }

        val verifiedKbps = when {
            bitrateKbps > 0 -> bitrateKbps
            fileSizeMb > 0f && durationSeconds > 0 -> {
                val bytes = (fileSizeMb * 1024f * 1024f).toLong()
                ((bytes * 8L) / durationSeconds / 1000L).toInt().takeIf { it in 16..20_000 }
            }
            else -> null
        }
        if (verifiedKbps != null && verifiedKbps > 0) {
            parts.add("$verifiedKbps KBPS")
        }

        val cleanFormat = format.trim()
        if (cleanFormat.isNotEmpty()) {
            val normalizedFormat = when {
                cleanFormat.equals("ALAC", ignoreCase = true) ||
                    cleanFormat.contains("APPLE", ignoreCase = true) -> "ALAC"
                else -> cleanFormat.uppercase(Locale.US)
            }
            parts.add(normalizedFormat)
        }

        loudnessLufs?.takeIf { it.isFinite() }?.let {
            parts.add(String.format(Locale.US, "%.1f LUFS", it))
        }
        bpm?.takeIf { it.isFinite() && it > 0f }?.let {
            parts.add("${it.roundToInt()} BPM")
        }
        musicalKey?.trim()?.takeIf { it.isNotEmpty() }?.let {
            parts.add(it)
        }

        return parts.joinToString(" · ")
    }

    internal fun parseSampleRate(text: String): Int {
        if (text.isBlank()) return 0
        val clean = text.lowercase(Locale.US).replace("khz", "").replace("hz", "").trim()
        val num = clean.toDoubleOrNull() ?: return 0
        if (!num.isFinite() || num <= 0.0) return 0
        val hz = if (num < 1000.0) (num * 1000.0).roundToInt() else num.roundToInt()
        return if (hz in 8000..768000) hz else 0
    }

    private fun formatKhz(hz: Int): String {
        val khz = hz / 1000.0
        return if (hz % 1000 == 0) {
            "${hz / 1000} kHz"
        } else {
            String.format(Locale.US, "%.1f kHz", khz)
        }
    }
}
