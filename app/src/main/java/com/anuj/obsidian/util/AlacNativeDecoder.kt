package com.anuj.obsidian.util

import android.util.Log
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Packet-level ALAC decoder contract implemented by both:
 * 1. [NativeAlacPacketDecoder] — JNI bridge to the compiled Apple Open Source ALAC Reference
 *    Decoder (`libobsidian_alac.so`, Apache License 2.0) on Android devices.
 * 2. [AppleAlacReferenceDecoder] — exact Apache-2.0 Kotlin port of the same hardened Apple
 *    ALAC Reference Decoder used as a runtime fallback and in host JVM unit tests.
 */
interface AlacPacketDecoder : Closeable {
    val decoderName: String
    val sampleRate: Int
    val numChannels: Int
    val sourceBitDepth: Int
    val outputBitDepth: Int
    val bytesPerSample: Int
    val maxFrameLength: Int

    /**
     * Decodes a single ALAC access unit (packet) into interleaved little-endian signed PCM
     * ordered in standard WAVE/SMPTE channel order.
     *
     * @return decoded frame count (`> 0`), or negative error code on invalid/corrupt input.
     */
    fun decodePacket(
        packetData: ByteArray,
        packetLength: Int,
        outPcm: ByteArray,
        maxFrames: Int = maxFrameLength
    ): Int
}

/**
 * JNI loader and factory for the Apple Open Source ALAC Reference Decoder (`libobsidian_alac.so`).
 */
object AlacNativeDecoder {
    private const val TAG = "AlacNativeDecoder"

    private val loadAttempted = AtomicBoolean(false)

    @Volatile
    private var nativeLoaded: Boolean = false

    @Volatile
    private var nativeLoadFailure: String? = null

    fun isNativeAvailable(): Boolean {
        ensureLoaded()
        return nativeLoaded
    }

    fun getNativeLoadFailureReason(): String? {
        ensureLoaded()
        return nativeLoadFailure
    }

    private fun ensureLoaded() {
        if (loadAttempted.compareAndSet(false, true)) {
            try {
                System.loadLibrary("obsidian_alac")
                nativeLoaded = true
                nativeLoadFailure = null
            } catch (t: UnsatisfiedLinkError) {
                nativeLoaded = false
                nativeLoadFailure = t.message ?: "UnsatisfiedLinkError loading obsidian_alac"
                runCatching { Log.w(TAG, "Native ALAC library unavailable, will use Kotlin reference decoder: ${t.message}") }
            } catch (t: SecurityException) {
                nativeLoaded = false
                nativeLoadFailure = t.message ?: "SecurityException loading obsidian_alac"
                runCatching { Log.w(TAG, "Native ALAC library load blocked: ${t.message}") }
            }
        }
    }

    /**
     * Opens a verified Apple ALAC decoder for [config] and raw [magicCookie].
     * Prefers the native C/C++ implementation when available, transparently falling back
     * to the bit-identical Kotlin Apple ALAC reference implementation.
     */
    fun open(
        config: AlacSpecificConfig,
        magicCookie: ByteArray,
        preferNative: Boolean = true
    ): AlacPacketDecoder? {
        if (preferNative && isNativeAvailable()) {
            val handle = try {
                nativeCreate(magicCookie)
            } catch (t: UnsatisfiedLinkError) {
                nativeLoaded = false
                nativeLoadFailure = t.message
                0L
            }
            if (handle != 0L) {
                return NativeAlacPacketDecoder(handle, config)
            }
        }
        return AppleAlacReferenceDecoder.create(magicCookie)
    }

    @JvmStatic
    internal external fun nativeCreate(magicCookie: ByteArray): Long

    @JvmStatic
    internal external fun nativeDecodePacket(
        handle: Long,
        packetData: ByteArray,
        packetLength: Int,
        outPcm: ByteArray,
        maxFrames: Int
    ): Int

    @JvmStatic
    internal external fun nativeDestroy(handle: Long)
}

private class NativeAlacPacketDecoder(
    private var handle: Long,
    config: AlacSpecificConfig
) : AlacPacketDecoder {
    override val decoderName: String = "native-apple-alac"
    override val sampleRate: Int = config.sampleRate
    override val numChannels: Int = config.numChannels
    override val sourceBitDepth: Int = config.bitDepth
    override val outputBitDepth: Int = config.outputPcmBitDepth
    override val bytesPerSample: Int = config.outputBytesPerSample
    override val maxFrameLength: Int = config.frameLength

    private val closed = AtomicBoolean(false)

    override fun decodePacket(
        packetData: ByteArray,
        packetLength: Int,
        outPcm: ByteArray,
        maxFrames: Int
    ): Int {
        if (closed.get() || handle == 0L) return -1
        return AlacNativeDecoder.nativeDecodePacket(
            handle = handle,
            packetData = packetData,
            packetLength = packetLength,
            outPcm = outPcm,
            maxFrames = maxFrames
        )
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            val h = handle
            handle = 0L
            if (h != 0L) {
                runCatching { AlacNativeDecoder.nativeDestroy(h) }
            }
        }
    }
}
