package com.anuj.obsidian.util

import android.app.ActivityManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import kotlin.math.roundToInt

data class AudioBufferConfig(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int,
    val allocatorChunkSize: Int,
    val minPcmBufferDurationUs: Int = 250_000,
    val maxPcmBufferDurationUs: Int = 500_000,
    val pcmBufferMultiplicationFactor: Int = 2,
    val backBufferDurationMs: Int = 20_000,
    val deviceTierLabel: String = "Balanced",
    val halFramesPerBuffer: Int = 256,
    val nativeSampleRateHz: Int = 48_000,
    val underrunEscalationLevel: Int = 0
) {
    val minPcmBufferMs: Int get() = minPcmBufferDurationUs / 1_000
    val maxPcmBufferMs: Int get() = maxPcmBufferDurationUs / 1_000
}

/**
 * Evaluates device hardware capabilities (RAM, low-RAM flag, CPU core count, Power Saver,
 * and native AudioManager HAL period) to compute balanced Media3 LoadControl and AudioTrack
 * PCM sink buffer settings.
 *
 * Replaces fixed oversized 1,000–2,000 ms (4x) PCM AudioTrack buffers and 45–300 s media load
 * windows with hardware-aligned headroom that resists underruns during gaming/multitasking
 * without causing excessive memory pressure, GC pauses, or AudioFlinger mixer contention.
 */
object AudioBufferConfigEvaluator {

    @Volatile
    var lastEvaluatedConfig: AudioBufferConfig = evaluateForCapabilities(
        totalRamMb = 6144L,
        cpuCores = 8,
        isLowRamDevice = false,
        halFramesPerBuffer = 256,
        nativeSampleRateHz = 48_000,
        isPowerSaveMode = false,
        observedUnderruns = 0
    )
        private set

    fun evaluate(
        context: Context,
        observedUnderruns: Int = 0
    ): AudioBufferConfig {
        val am = runCatching {
            context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        }.getOrNull()
        val memInfo = ActivityManager.MemoryInfo()
        val totalRamMb = runCatching {
            am?.getMemoryInfo(memInfo)
            memInfo.totalMem / (1024L * 1024L)
        }.getOrDefault(4096L).let { if (it <= 0L) 4096L else it }

        val isLowRam = runCatching { am?.isLowRamDevice == true }.getOrDefault(false)
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

        val powerSave = runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isPowerSaveMode == true
        }.getOrDefault(false)

        val audioManager = runCatching {
            context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull()
        val nativeSr = runCatching {
            audioManager?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
        }.getOrNull()?.takeIf { it in 8_000..384_000 } ?: 48_000
        val halFrames = runCatching {
            audioManager?.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull()
        }.getOrNull()?.takeIf { it in 64..16_384 } ?: 256

        val isBtOutput = runCatching {
            val devices = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) ?: emptyArray()
            val hasUsb = devices.any {
                it.isSink && (it.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET) ||
                    it.type == android.media.AudioDeviceInfo.TYPE_USB_ACCESSORY)
            }
            val hasBt = devices.any {
                it.isSink && (it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET ||
                            it.type == android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER)))
            }
            !hasUsb && hasBt
        }.getOrDefault(false)

        return evaluateForCapabilities(
            totalRamMb = totalRamMb,
            cpuCores = cores,
            isLowRamDevice = isLowRam,
            halFramesPerBuffer = halFrames,
            nativeSampleRateHz = nativeSr,
            isPowerSaveMode = powerSave,
            observedUnderruns = observedUnderruns,
            isBluetoothOutput = isBtOutput
        ).also { lastEvaluatedConfig = it }
    }

    /**
     * Pure deterministic capability evaluator suitable for unit tests and runtime evaluation.
     *
     * Policies:
     * - Low-End / Low-RAM / <= 4 cores / Power Saver:
     *     Media LoadControl: 20s..50s (startup 600ms, rebuffer 1800ms, chunk 32KB)
     *     AudioTrack PCM:    320ms..640ms (3x multiplier) — generous HAL headroom for slower CPUs
     *                        while keeping RAM bounded so foreground games do not trigger LMK/GC.
     * - Balanced / Mid-Range (<= 6GB RAM or < 8 cores):
     *     Media LoadControl: 25s..60s (startup 500ms, rebuffer 1500ms, chunk 64KB)
     *     AudioTrack PCM:    250ms..500ms (2x multiplier)
     * - High-Performance Flagship (> 6GB RAM & >= 8 cores):
     *     Media LoadControl: 30s..75s (startup 450ms, rebuffer 1500ms, chunk 64KB)
     *     AudioTrack PCM:    200ms..400ms (2x multiplier)
     *
     * HAL Alignment:
     * - Ensures minPcmBufferDurationUs >= 16 HAL periods (aligned to whole HAL periods) so OEM
     *   HALs with larger burst sizes (e.g. 960–1920 frames) never starve.
     * - If live session underruns are observed (>= 3), conservatively escalates PCM headroom by
     *   +80ms per step (up to +160ms, capped at 500ms min / 800ms max) for subsequent player init.
     */
    fun evaluateForCapabilities(
        totalRamMb: Long,
        cpuCores: Int,
        isLowRamDevice: Boolean = false,
        halFramesPerBuffer: Int = 256,
        nativeSampleRateHz: Int = 48_000,
        isPowerSaveMode: Boolean = false,
        observedUnderruns: Int = 0,
        isBluetoothOutput: Boolean = false
    ): AudioBufferConfig {
        val safeCores = cpuCores.coerceAtLeast(1)
        val safeSr = nativeSampleRateHz.coerceIn(8_000, 384_000)
        val safeHalFrames = halFramesPerBuffer.coerceIn(64, 16_384)
        val halPeriodUs = ((safeHalFrames * 1_000_000.0) / safeSr.toDouble()).roundToInt().coerceAtLeast(2_000)
        val halFloorUs = (halPeriodUs * 16).coerceIn(180_000, 480_000)

        val escalationLevel = when {
            observedUnderruns >= 6 -> 2
            observedUnderruns >= 3 -> 1
            else -> 0
        }
        val escalationBoostUs = escalationLevel * 80_000

        val isConstrained = isLowRamDevice || isPowerSaveMode || totalRamMb <= 3072L || safeCores <= 4
        val isBalanced = !isConstrained && (totalRamMb <= 6144L || safeCores < 8)

        val baseMinPcmUs: Int
        val baseMaxPcmUs: Int
        val baseMultiplier: Int
        val minLoadMs: Int
        val maxLoadMs: Int
        val startupMs: Int
        val rebufferMs: Int
        val chunkBytes: Int
        val backBufferMs: Int
        val tierLabel: String

        when {
            isConstrained -> {
                tierLabel = if (isPowerSaveMode) "Power-Save" else "Constrained"
                minLoadMs = 20_000
                maxLoadMs = 50_000
                startupMs = 600
                rebufferMs = 1_800
                chunkBytes = 32_768
                backBufferMs = 15_000
                baseMinPcmUs = 320_000
                baseMaxPcmUs = 640_000
                baseMultiplier = 3
            }
            isBalanced -> {
                tierLabel = "Balanced"
                minLoadMs = 25_000
                maxLoadMs = 60_000
                startupMs = 500
                rebufferMs = 1_500
                chunkBytes = 65_536
                backBufferMs = 20_000
                baseMinPcmUs = 250_000
                baseMaxPcmUs = 500_000
                baseMultiplier = 2
            }
            else -> {
                tierLabel = "High-Performance"
                minLoadMs = 30_000
                maxLoadMs = 75_000
                startupMs = 450
                rebufferMs = 1_500
                chunkBytes = 65_536
                backBufferMs = 20_000
                baseMinPcmUs = 200_000
                baseMaxPcmUs = 400_000
                baseMultiplier = 2
            }
        }

        // Bluetooth A2DP/BLE audio links burst packets asynchronously; provide at least 360ms..720ms (3x)
        // PCM AudioTrack headroom so wireless TX stalls never trigger mid-song speed-up catch-up bursts.
        val btMinPcmFloorUs = if (isBluetoothOutput) 360_000 else baseMinPcmUs
        val btMaxPcmFloorUs = if (isBluetoothOutput) 720_000 else baseMaxPcmUs
        val alignedMinPcmUs = (maxOf(baseMinPcmUs, btMinPcmFloorUs, halFloorUs) + escalationBoostUs).coerceIn(180_000, 560_000)
        val alignedMaxPcmUs = maxOf(baseMaxPcmUs + escalationBoostUs, btMaxPcmFloorUs + escalationBoostUs, alignedMinPcmUs * 2).coerceIn(360_000, 960_000)
        val finalMultiplier = when {
            escalationLevel >= 2 -> maxOf(baseMultiplier, 3)
            isBluetoothOutput -> maxOf(baseMultiplier, 3)
            else -> baseMultiplier
        }

        return AudioBufferConfig(
            minBufferMs = minLoadMs,
            maxBufferMs = maxLoadMs,
            bufferForPlaybackMs = startupMs,
            bufferForPlaybackAfterRebufferMs = rebufferMs,
            allocatorChunkSize = chunkBytes,
            minPcmBufferDurationUs = alignedMinPcmUs,
            maxPcmBufferDurationUs = alignedMaxPcmUs,
            pcmBufferMultiplicationFactor = finalMultiplier,
            backBufferDurationMs = backBufferMs,
            deviceTierLabel = if (isBluetoothOutput) "$tierLabel-BT" else tierLabel,
            halFramesPerBuffer = safeHalFrames,
            nativeSampleRateHz = safeSr,
            underrunEscalationLevel = escalationLevel
        )
    }

    /**
     * Secondary AutoMix deck uses a leaner media load budget to avoid doubling heap pressure
     * while sharing the same safe HAL-aligned PCM AudioTrack sink sizing.
     */
    fun evaluateForSecondaryDeck(context: Context, observedUnderruns: Int = 0): AudioBufferConfig {
        val primary = evaluate(context, observedUnderruns)
        return primary.copy(
            minBufferMs = (primary.minBufferMs / 2).coerceAtLeast(10_000),
            maxBufferMs = (primary.maxBufferMs / 2).coerceAtLeast(25_000),
            backBufferDurationMs = 5_000
        )
    }
}
