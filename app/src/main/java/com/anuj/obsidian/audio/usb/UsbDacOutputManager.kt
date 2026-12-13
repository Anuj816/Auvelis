package com.anuj.obsidian.audio.usb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import com.anuj.obsidian.audio.dac.UsbDacManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

enum class DacClassification(val label: String) {
    USB_DIRECT("USB Direct DAC"),
    BLUETOOTH_HD("Bluetooth Hi-Res Audio"),
    WIRED_ANALOG("Wired Analog Headset"),
    SPEAKER("Internal Speaker")
}

@Immutable
data class UsbDacHardwareStatus(
    val isBitPerfect: Boolean = false,
    val hardwareSampleRate: Int = 48000,
    val hardwareEncoding: Int = AudioFormat.ENCODING_PCM_16BIT,
    val dacName: String = "Internal Audio Output",
    val isUsbDacConnected: Boolean = false,
    val isOffloadSupported: Boolean = false,
    val classification: DacClassification = DacClassification.SPEAKER
)

@Immutable
data class UsbDacInfo(
    val isConnected: Boolean = false,
    val deviceName: String = "",
    val dacName: String = "",
    val isBitPerfect: Boolean = false,
    val hardwareSampleRate: Int = 48000,
    val hardwareEncoding: Int = AudioFormat.ENCODING_PCM_16BIT,
    val sampleRates: List<Int> = emptyList(),
    val maxSampleRate: Int = 44100,
    val channelCounts: List<Int> = listOf(2),
    val encodings: List<String> = emptyList(),
    val rawEncodings: List<Int> = emptyList(),
    val isBitPerfectSupported: Boolean = false,
    val isDirectExclusiveActive: Boolean = false,
    val isDoPSupported: Boolean = false,
    val isOffloadSupported: Boolean = false,
    val currentStreamSampleRate: String = "44.1 kHz",
    val currentStreamBitDepth: String = "16-bit",
    val hardwareRoutingStatus: String = "Direct Hardware Output",
    val classification: DacClassification = DacClassification.SPEAKER,
    val outputFramesPerBuffer: Int = 256,
    val estimatedLatencyMs: Float = 5.3f,
    val mixerBehaviorLabel: String = "System AudioFlinger Mixer",
    val isApi34BitPerfectMixerActive: Boolean = false,
    val actualSinkSampleRateHz: Int = 0,
    val actualSinkEncoding: Int = 0,
    val actualSinkChannelCount: Int = 2,
    val offloadActiveBySink: Boolean = false,
    val tunnelingActiveBySink: Boolean = false,
    val audioUnderrunCount: Int = 0
)

object UsbDacOutputManager {
    private const val TAG = "UsbDacOutputManager"

    private val _dacInfo = MutableStateFlow(UsbDacInfo())
    val dacInfo: StateFlow<UsbDacInfo> = _dacInfo.asStateFlow()

    private val _hardwareStatus = MutableStateFlow(UsbDacHardwareStatus())
    val hardwareStatus: StateFlow<UsbDacHardwareStatus> = _hardwareStatus.asStateFlow()

    private val _preferredUsbAudioDevice = MutableStateFlow<AudioDeviceInfo?>(null)
    val preferredUsbAudioDevice: StateFlow<AudioDeviceInfo?> = _preferredUsbAudioDevice.asStateFlow()

    fun getPreferredUsbAudioDevice(): AudioDeviceInfo? =
        if (bitPerfectPreferenceEnabled) activeUsbDevice else null

    private var audioManager: AudioManager? = null
    private var appContext: Context? = null

    @Volatile private var isCallbackRegistered = false
    @Volatile private var isReceiverRegistered = false
    @Volatile private var isMixerListenerRegistered = false
    @Volatile private var activeUsbDevice: AudioDeviceInfo? = null
    @Volatile private var bitPerfectPreferenceEnabled: Boolean = true
    @Volatile private var api34BitPerfectMixerActive: Boolean = false
    @Volatile private var api34MixerLabel: String = "System AudioFlinger Mixer"

    @Volatile private var currentPlaybackSampleRateHz: Int = 44100
    @Volatile private var currentPlaybackEncoding: Int = AudioFormat.ENCODING_PCM_16BIT
    @Volatile private var currentSampleRateLabel: String = "44.1 kHz"
    @Volatile private var currentBitDepthLabel: String = "16-bit"

    @Volatile private var sinkSampleRateHz: Int = 0
    @Volatile private var sinkEncoding: Int = 0
    @Volatile private var sinkChannelCount: Int = 2
    @Volatile private var sinkOffloadActive: Boolean = false
    @Volatile private var sinkTunnelingActive: Boolean = false
    private val underrunCount = AtomicInteger(0)
    private val hardwareLock = Any()

    @Volatile private var lastAppliedMixerDeviceId: Int = -1
    @Volatile private var lastAppliedMixerRate: Int = 0
    @Volatile private var lastAppliedMixerEncoding: Int = 0

    private val mediaAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }

    private var mixerListenerAny: Any? = null

    private val usbDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshHardwareCapabilities()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            val removedUsb = removedDevices?.any { isUsbAudioSink(it) } == true
            if (removedUsb) {
                synchronized(hardwareLock) {
                    clearApi34PreferredMixerAttributesLocked()
                    activeUsbDevice = null
                    _preferredUsbAudioDevice.value = null
                }
            }
            refreshHardwareCapabilities()
        }
    }

    private val hardwareIntentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED,
                Intent.ACTION_HEADSET_PLUG -> {
                    if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                        synchronized(hardwareLock) {
                            clearApi34PreferredMixerAttributesLocked()
                            activeUsbDevice = null
                            _preferredUsbAudioDevice.value = null
                        }
                    }
                    refreshHardwareCapabilities()
                }
            }
        }
    }

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager = am

        if (!isCallbackRegistered) {
            try {
                am.registerAudioDeviceCallback(usbDeviceCallback, Handler(Looper.getMainLooper()))
                isCallbackRegistered = true
            } catch (e: Exception) {
                Log.w(TAG, "Failed to register AudioDeviceCallback: ${e.message}")
            }
        }

        if (!isReceiverRegistered) {
            try {
                val filter = IntentFilter().apply {
                    addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                    addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                    addAction(Intent.ACTION_HEADSET_PLUG)
                }
                ContextCompat.registerReceiver(
                    appCtx,
                    hardwareIntentReceiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
                )
                isReceiverRegistered = true
            } catch (e: Exception) {
                Log.w(TAG, "Failed to register hardware receiver: ${e.message}")
            }
        }

        if (Build.VERSION.SDK_INT >= 34 && !isMixerListenerRegistered) {
            registerApi34MixerListener(appCtx, am)
        }

        UsbDacManager.init(appCtx)
        refreshHardwareCapabilities()
    }

    fun release() = synchronized(hardwareLock) {
        val am = audioManager
        val ctx = appContext
        clearApi34PreferredMixerAttributesLocked()
        if (isCallbackRegistered && am != null) {
            try {
                am.unregisterAudioDeviceCallback(usbDeviceCallback)
            } catch (e: Exception) {
                Log.w(TAG, "Failed unregistering AudioDeviceCallback: ${e.message}")
            }
            isCallbackRegistered = false
        }
        if (isReceiverRegistered && ctx != null) {
            try {
                ctx.unregisterReceiver(hardwareIntentReceiver)
            } catch (e: Exception) {
                Log.w(TAG, "Failed unregistering hardware receiver: ${e.message}")
            }
            isReceiverRegistered = false
        }
        if (Build.VERSION.SDK_INT >= 34 && isMixerListenerRegistered && am != null) {
            unregisterApi34MixerListener(am)
        }
    }

    fun setBitPerfectPreference(enabled: Boolean) {
        bitPerfectPreferenceEnabled = enabled
        val usb = activeUsbDevice
        val am = audioManager
        if (!enabled) {
            clearApi34PreferredMixerAttributesLocked()
        } else if (Build.VERSION.SDK_INT >= 34 && usb != null && am != null) {
            applyApi34BitPerfectMixer(
                am = am,
                usbDevice = usb,
                targetSampleRateHz = currentPlaybackSampleRateHz,
                targetEncoding = currentPlaybackEncoding
            )
        }
        val targetPreferred = if (bitPerfectPreferenceEnabled) activeUsbDevice else null
        if (_preferredUsbAudioDevice.value?.id != targetPreferred?.id) {
            _preferredUsbAudioDevice.value = targetPreferred
        }
        refreshHardwareCapabilities()
    }

    fun recordAudioSinkStats(
        sampleRateHz: Int,
        encoding: Int,
        channelCount: Int,
        isOffload: Boolean,
        isTunneling: Boolean
    ) {
        val nextRate = if (sampleRateHz > 0) sampleRateHz else sinkSampleRateHz
        val nextEncoding = if (encoding != 0) encoding else sinkEncoding
        val nextChannels = if (channelCount > 0) channelCount else sinkChannelCount
        if (nextRate == sinkSampleRateHz &&
            nextEncoding == sinkEncoding &&
            nextChannels == sinkChannelCount &&
            isOffload == sinkOffloadActive &&
            isTunneling == sinkTunnelingActive
        ) {
            return
        }
        sinkSampleRateHz = nextRate
        sinkEncoding = nextEncoding
        sinkChannelCount = nextChannels
        sinkOffloadActive = isOffload
        sinkTunnelingActive = isTunneling
        refreshHardwareCapabilities()
    }

    fun recordAudioUnderrun() {
        val count = underrunCount.incrementAndGet()
        _dacInfo.value = _dacInfo.value.copy(audioUnderrunCount = count)
    }

    private fun isUsbAudioSink(device: AudioDeviceInfo): Boolean {
        if (!device.isSink) return false
        return device.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && device.type == AudioDeviceInfo.TYPE_USB_HEADSET) ||
            device.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
    }

    private fun isBluetoothSink(device: AudioDeviceInfo): Boolean {
        if (!device.isSink) return false
        return device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET || device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
    }

    private fun isWiredAnalogSink(device: AudioDeviceInfo): Boolean {
        if (!device.isSink) return false
        return device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            device.type == AudioDeviceInfo.TYPE_LINE_ANALOG
    }

    fun onPlaybackFormatChanged(
        sampleRateHz: Int,
        pcmEncoding: Int,
        sampleRateLabel: String,
        bitDepthLabel: String
    ) {
        val nextRate = if (sampleRateHz > 0) sampleRateHz else currentPlaybackSampleRateHz
        val nextEncoding = if (pcmEncoding != 0) pcmEncoding else currentPlaybackEncoding
        val nextRateLabel = if (sampleRateLabel.isNotBlank()) sampleRateLabel else currentSampleRateLabel
        val nextDepthLabel = if (bitDepthLabel.isNotBlank()) bitDepthLabel else currentBitDepthLabel

        val formatChanged = nextRate != currentPlaybackSampleRateHz ||
            nextEncoding != currentPlaybackEncoding ||
            nextRateLabel != currentSampleRateLabel ||
            nextDepthLabel != currentBitDepthLabel

        currentPlaybackSampleRateHz = nextRate
        currentPlaybackEncoding = nextEncoding
        currentSampleRateLabel = nextRateLabel
        currentBitDepthLabel = nextDepthLabel

        if (!formatChanged) {
            return
        }

        val usb = activeUsbDevice
        val am = audioManager
        if (Build.VERSION.SDK_INT >= 34 && bitPerfectPreferenceEnabled && usb != null && am != null) {
            applyApi34BitPerfectMixer(am, usb, currentPlaybackSampleRateHz, currentPlaybackEncoding)
        }
        refreshHardwareCapabilities()
    }

    fun updateDacStatus(
        context: Context,
        activeSampleRate: String = currentSampleRateLabel,
        activeBitDepth: String = currentBitDepthLabel
    ) {
        if (appContext == null) {
            init(context)
        }
        currentSampleRateLabel = activeSampleRate
        currentBitDepthLabel = activeBitDepth
        val parsedHz = parseSampleRateHz(activeSampleRate)
        if (parsedHz > 0) {
            currentPlaybackSampleRateHz = parsedHz
        }
        currentPlaybackEncoding = parseEncodingFromBitDepth(activeBitDepth)
        refreshHardwareCapabilities()
    }

    fun refreshHardwareCapabilities() = synchronized(hardwareLock) {
        try {
            val am = audioManager ?: appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@synchronized
            val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val usbDevice = devices.firstOrNull { isUsbAudioSink(it) }
            val btDevice = devices.firstOrNull { isBluetoothSink(it) }
            val wiredDevice = devices.firstOrNull { isWiredAnalogSink(it) }
            activeUsbDevice = usbDevice
            val targetPreferred = if (bitPerfectPreferenceEnabled) usbDevice else null
            if (_preferredUsbAudioDevice.value?.id != targetPreferred?.id) {
                _preferredUsbAudioDevice.value = targetPreferred
            }

            val framesPerBuffer = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)
                ?.toIntOrNull()?.coerceAtLeast(64) ?: 256
            val nativeOutputRate = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
                ?.toIntOrNull()?.coerceAtLeast(8000) ?: 48000

            val classification = when {
                usbDevice != null -> DacClassification.USB_DIRECT
                btDevice != null -> DacClassification.BLUETOOTH_HD
                wiredDevice != null -> DacClassification.WIRED_ANALOG
                else -> DacClassification.SPEAKER
            }

            if (usbDevice != null) {
                val rawRates = usbDevice.sampleRates.toList().sorted()
                val maxRate = rawRates.maxOrNull() ?: 0
                val channels = usbDevice.channelCounts.toList().ifEmpty { listOf(2) }
                val rawEncodings = usbDevice.encodings.toList()
                val encodingNames = rawEncodings.map { getEncodingName(it) }.distinct()

                val name = resolveUsbDacDisplayName(usbDevice)

                val matchedHardwareRate = when {
                    rawRates.contains(currentPlaybackSampleRateHz) -> currentPlaybackSampleRateHz
                    maxRate > 0 -> maxRate
                    else -> nativeOutputRate
                }
                val matchedHardwareEncoding = when {
                    rawEncodings.contains(currentPlaybackEncoding) -> currentPlaybackEncoding
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && rawEncodings.contains(AudioFormat.ENCODING_PCM_24BIT_PACKED) -> AudioFormat.ENCODING_PCM_24BIT_PACKED
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && rawEncodings.contains(AudioFormat.ENCODING_PCM_32BIT) -> AudioFormat.ENCODING_PCM_32BIT
                    rawEncodings.contains(AudioFormat.ENCODING_PCM_FLOAT) -> AudioFormat.ENCODING_PCM_FLOAT
                    rawEncodings.isNotEmpty() -> rawEncodings.first()
                    else -> AudioFormat.ENCODING_PCM_16BIT
                }

                val offloadSupported = queryPlaybackOffloadSupport(
                    sampleRate = matchedHardwareRate,
                    encoding = matchedHardwareEncoding
                )

                if (Build.VERSION.SDK_INT >= 34 && bitPerfectPreferenceEnabled && !api34BitPerfectMixerActive) {
                    applyApi34BitPerfectMixer(am, usbDevice, matchedHardwareRate, matchedHardwareEncoding)
                }

                val isBitPerfectMatch = bitPerfectPreferenceEnabled && (api34BitPerfectMixerActive || sinkOffloadActive)
                val isDop = rawRates.any { it >= 176400 }
                val latencyMs = ((framesPerBuffer.toFloat() / matchedHardwareRate.coerceAtLeast(44100)) * 1000f * 10f).roundToInt() / 10f

                _hardwareStatus.value = UsbDacHardwareStatus(
                    isBitPerfect = isBitPerfectMatch,
                    hardwareSampleRate = matchedHardwareRate,
                    hardwareEncoding = matchedHardwareEncoding,
                    dacName = name,
                    isUsbDacConnected = true,
                    isOffloadSupported = offloadSupported,
                    classification = classification
                )

                _dacInfo.value = UsbDacInfo(
                    isConnected = true,
                    deviceName = name,
                    dacName = name,
                    isBitPerfect = isBitPerfectMatch,
                    hardwareSampleRate = matchedHardwareRate,
                    hardwareEncoding = matchedHardwareEncoding,
                    sampleRates = rawRates,
                    maxSampleRate = maxRate,
                    channelCounts = channels,
                    encodings = encodingNames,
                    rawEncodings = rawEncodings,
                    isBitPerfectSupported = Build.VERSION.SDK_INT >= 34 || offloadSupported,
                    isDirectExclusiveActive = isBitPerfectMatch,
                    isDoPSupported = isDop,
                    isOffloadSupported = offloadSupported,
                    currentStreamSampleRate = currentSampleRateLabel,
                    currentStreamBitDepth = currentBitDepthLabel,
                    hardwareRoutingStatus = when {
                        api34BitPerfectMixerActive -> "Android 14+ Bit-Perfect Mixer Active (${matchedHardwareRate / 1000.0} kHz)"
                        sinkOffloadActive -> "Direct Hardware Offload Bit-Perfect (${matchedHardwareRate / 1000.0} kHz)"
                        bitPerfectPreferenceEnabled && maxRate > 0 -> "Direct USB 32-Bit Float Sink (${maxRate / 1000.0} kHz Max)"
                        maxRate > 0 -> "USB Audio Output · OS Mixer (${maxRate / 1000.0} kHz Max)"
                        else -> "USB Audio Output · OS Mixer (${matchedHardwareRate / 1000.0} kHz)"
                    },
                    classification = classification,
                    outputFramesPerBuffer = framesPerBuffer,
                    estimatedLatencyMs = latencyMs,
                    mixerBehaviorLabel = when {
                        api34BitPerfectMixerActive -> "MIXER_BEHAVIOR_BIT_PERFECT"
                        bitPerfectPreferenceEnabled && Build.VERSION.SDK_INT < 34 -> "DIRECT_USB_FLOAT32_SINK (API ${Build.VERSION.SDK_INT})"
                        else -> api34MixerLabel
                    },
                    isApi34BitPerfectMixerActive = api34BitPerfectMixerActive,
                    actualSinkSampleRateHz = if (sinkSampleRateHz > 0) sinkSampleRateHz else matchedHardwareRate,
                    actualSinkEncoding = if (sinkEncoding != 0) sinkEncoding else matchedHardwareEncoding,
                    actualSinkChannelCount = sinkChannelCount,
                    offloadActiveBySink = sinkOffloadActive,
                    tunnelingActiveBySink = sinkTunnelingActive,
                    audioUnderrunCount = underrunCount.get()
                )

                UsbDacManager.updateActiveStreamFormat(
                    sampleRate = matchedHardwareRate,
                    bitDepth = getBitDepthInt(matchedHardwareEncoding),
                    isBitPerfect = isBitPerfectMatch
                )
            } else {
                val activeOutputDevice = btDevice ?: wiredDevice
                val outputName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && activeOutputDevice != null) {
                    activeOutputDevice.productName?.toString()?.takeIf { it.isNotBlank() } ?: classification.label
                } else {
                    classification.label
                }
                val isNativeRateMatch = currentPlaybackSampleRateHz > 0 && currentPlaybackSampleRateHz == nativeOutputRate
                val latencyMs = ((framesPerBuffer.toFloat() / nativeOutputRate.coerceAtLeast(44100)) * 1000f * 10f).roundToInt() / 10f
                val offloadSupported = if (classification == DacClassification.BLUETOOTH_HD) {
                    false
                } else {
                    queryPlaybackOffloadSupport(
                        sampleRate = currentPlaybackSampleRateHz,
                        encoding = currentPlaybackEncoding
                    )
                }

                _hardwareStatus.value = UsbDacHardwareStatus(
                    isBitPerfect = false,
                    hardwareSampleRate = nativeOutputRate,
                    hardwareEncoding = currentPlaybackEncoding,
                    dacName = outputName,
                    isUsbDacConnected = false,
                    isOffloadSupported = offloadSupported,
                    classification = classification
                )

                _dacInfo.value = UsbDacInfo(
                    isConnected = false,
                    deviceName = outputName,
                    dacName = outputName,
                    isBitPerfect = false,
                    hardwareSampleRate = nativeOutputRate,
                    hardwareEncoding = currentPlaybackEncoding,
                    sampleRates = listOf(nativeOutputRate),
                    maxSampleRate = nativeOutputRate,
                    channelCounts = listOf(2),
                    encodings = listOf("PCM 16-Bit", "PCM 32-Bit Float"),
                    rawEncodings = listOf(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_FLOAT),
                    isBitPerfectSupported = false,
                    isDirectExclusiveActive = false,
                    isDoPSupported = false,
                    isOffloadSupported = offloadSupported,
                    currentStreamSampleRate = currentSampleRateLabel,
                    currentStreamBitDepth = currentBitDepthLabel,
                    hardwareRoutingStatus = if (isNativeRateMatch) {
                        "Native Clock Match · OS Mixer (${nativeOutputRate / 1000.0} kHz)"
                    } else {
                        "System AudioFlinger Mix (${nativeOutputRate / 1000.0} kHz)"
                    },
                    classification = classification,
                    outputFramesPerBuffer = framesPerBuffer,
                    estimatedLatencyMs = latencyMs,
                    mixerBehaviorLabel = "OS Mixer ($framesPerBuffer frames)",
                    isApi34BitPerfectMixerActive = false,
                    actualSinkSampleRateHz = if (sinkSampleRateHz > 0) sinkSampleRateHz else nativeOutputRate,
                    actualSinkEncoding = if (sinkEncoding != 0) sinkEncoding else currentPlaybackEncoding,
                    actualSinkChannelCount = sinkChannelCount,
                    offloadActiveBySink = sinkOffloadActive,
                    tunnelingActiveBySink = sinkTunnelingActive,
                    audioUnderrunCount = underrunCount.get()
                )

                UsbDacManager.updateActiveStreamFormat(
                    sampleRate = currentPlaybackSampleRateHz,
                    bitDepth = getBitDepthInt(currentPlaybackEncoding),
                    isBitPerfect = false
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error refreshing USB DAC capabilities: ${e.message}")
        }
    }

    private fun resolveUsbDacDisplayName(usbDevice: AudioDeviceInfo): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val apiName = usbDevice.productName?.toString()?.trim()
            if (!apiName.isNullOrBlank()) return apiName
        }
        // Fallback for API 24-27 or OEMs that omit AudioDeviceInfo.productName: inspect USB Audio Class descriptor
        val ctx = appContext
        if (ctx != null) {
            try {
                val usbMgr = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager
                val audioUsb = usbMgr?.deviceList?.values?.firstOrNull { dev ->
                    dev.deviceClass == UsbConstants.USB_CLASS_AUDIO ||
                        (0 until dev.interfaceCount).any { idx ->
                            dev.getInterface(idx).interfaceClass == UsbConstants.USB_CLASS_AUDIO
                        }
                }
                if (audioUsb != null) {
                    val product = audioUsb.productName?.trim().orEmpty()
                    val mfr = audioUsb.manufacturerName?.trim().orEmpty()
                    if (product.isNotBlank()) {
                        return if (mfr.isNotBlank() && !product.contains(mfr, ignoreCase = true)) {
                            "$mfr $product"
                        } else {
                            product
                        }
                    }
                    if (mfr.isNotBlank()) return "$mfr USB DAC"
                }
            } catch (_: Exception) {
                // Ignore restricted USB manager access on locked-down OEMs
            }
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) "External USB DAC" else "USB Audio DAC"
    }

    @RequiresApi(34)
    private fun registerApi34MixerListener(context: Context, am: AudioManager) {
        try {
            val listener = AudioManager.OnPreferredMixerAttributesChangedListener { _, device, attributes ->
                val isBitPerfect = attributes?.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
                api34BitPerfectMixerActive = isBitPerfect
                api34MixerLabel = when {
                    isBitPerfect -> "MIXER_BEHAVIOR_BIT_PERFECT (${device.productName ?: "USB DAC"})"
                    attributes != null -> "Default Mixer (${device.productName ?: "Output"})"
                    else -> "System AudioFlinger Mixer"
                }
                refreshHardwareCapabilities()
            }
            am.addOnPreferredMixerAttributesChangedListener(context.mainExecutor, listener)
            mixerListenerAny = listener
            isMixerListenerRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "API 34 mixer listener registration skipped: ${e.message}")
        }
    }

    @RequiresApi(34)
    private fun unregisterApi34MixerListener(am: AudioManager) {
        try {
            val listener = mixerListenerAny as? AudioManager.OnPreferredMixerAttributesChangedListener
            if (listener != null) {
                am.removeOnPreferredMixerAttributesChangedListener(listener)
            }
        } catch (e: Exception) {
            Log.w(TAG, "API 34 mixer listener unregister note: ${e.message}")
        } finally {
            mixerListenerAny = null
            isMixerListenerRegistered = false
        }
    }

    @RequiresApi(34)
    private fun applyApi34BitPerfectMixer(
        am: AudioManager,
        usbDevice: AudioDeviceInfo,
        targetSampleRateHz: Int,
        targetEncoding: Int
    ) {
        if (api34BitPerfectMixerActive &&
            lastAppliedMixerDeviceId == usbDevice.id &&
            lastAppliedMixerRate == targetSampleRateHz &&
            lastAppliedMixerEncoding == targetEncoding
        ) {
            return
        }
        try {
            val supported = am.getSupportedMixerAttributes(usbDevice)
            val exactMatch = supported.firstOrNull { attr ->
                attr.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                    attr.format.sampleRate == targetSampleRateHz &&
                    attr.format.encoding == targetEncoding
            } ?: supported.firstOrNull { attr ->
                attr.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                    attr.format.sampleRate == targetSampleRateHz
            } ?: supported.firstOrNull { attr ->
                attr.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
            }

            if (exactMatch != null) {
                val applied = am.setPreferredMixerAttributes(mediaAttributes, usbDevice, exactMatch)
                api34BitPerfectMixerActive = applied
                if (applied) {
                    lastAppliedMixerDeviceId = usbDevice.id
                    lastAppliedMixerRate = targetSampleRateHz
                    lastAppliedMixerEncoding = targetEncoding
                    api34MixerLabel = "MIXER_BEHAVIOR_BIT_PERFECT (${exactMatch.format.sampleRate} Hz)"
                } else {
                    lastAppliedMixerDeviceId = -1
                    api34MixerLabel = "System AudioFlinger Mixer"
                }
            } else {
                api34BitPerfectMixerActive = false
                lastAppliedMixerDeviceId = -1
                api34MixerLabel = "USB Direct (Mixer Bit-Perfect Unsupported)"
            }
        } catch (e: Exception) {
            Log.w(TAG, "applyApi34BitPerfectMixer skipped: ${e.message}")
        }
    }

    private fun clearApi34PreferredMixerAttributesLocked() {
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                val am = audioManager
                val usb = activeUsbDevice
                if (am != null && usb != null) {
                    am.clearPreferredMixerAttributes(mediaAttributes, usb)
                }
            } catch (e: Exception) {
                Log.w(TAG, "clearPreferredMixerAttributes note: ${e.message}")
            }
        }
        api34BitPerfectMixerActive = false
        lastAppliedMixerDeviceId = -1
        lastAppliedMixerRate = 0
        lastAppliedMixerEncoding = 0
        api34MixerLabel = "System AudioFlinger Mixer"
    }

    fun configureBitPerfectAudioTrackBuilder(
        builder: AudioTrack.Builder,
        sampleRate: Int = currentPlaybackSampleRateHz,
        encoding: Int = currentPlaybackEncoding,
        channelMask: Int = AudioFormat.CHANNEL_OUT_STEREO
    ): AudioTrack.Builder {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                queryPlaybackOffloadSupport(sampleRate, encoding, channelMask)
            ) {
                builder.setOffloadedPlayback(true)
            }
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack offload configuration fallback: ${e.message}")
        }
        return builder
    }

    fun applyDirectRouting(audioTrack: AudioTrack?) {
        if (audioTrack == null) return
        val usbTarget = getPreferredUsbAudioDevice()
        try {
            audioTrack.setPreferredDevice(usbTarget)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to route AudioTrack to USB DAC: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun queryPlaybackOffloadSupport(
        sampleRate: Int,
        encoding: Int,
        channelMask: Int = AudioFormat.CHANNEL_OUT_STEREO
    ): Boolean {
        return try {
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRate.coerceAtLeast(44100))
                .setEncoding(encoding)
                .setChannelMask(channelMask)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val support = AudioManager.getPlaybackOffloadSupport(format, mediaAttributes)
                support != AudioManager.PLAYBACK_OFFLOAD_NOT_SUPPORTED
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                AudioManager.isOffloadedPlaybackSupported(format, mediaAttributes)
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun parseSampleRateHz(sampleRateStr: String): Int {
        val clean = sampleRateStr.lowercase().replace("khz", "").replace("hz", "").trim()
        val num = clean.toDoubleOrNull() ?: return 44100
        return if (sampleRateStr.contains("khz", ignoreCase = true) || num < 1000.0) {
            (num * 1000.0).toInt()
        } else {
            num.toInt()
        }
    }

    private fun parseEncodingFromBitDepth(bitDepthStr: String): Int {
        return when {
            bitDepthStr.contains("32", ignoreCase = true) && bitDepthStr.contains("float", ignoreCase = true) ->
                AudioFormat.ENCODING_PCM_FLOAT
            bitDepthStr.contains("32", ignoreCase = true) ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) AudioFormat.ENCODING_PCM_32BIT else AudioFormat.ENCODING_PCM_FLOAT
            bitDepthStr.contains("24", ignoreCase = true) ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) AudioFormat.ENCODING_PCM_24BIT_PACKED else AudioFormat.ENCODING_PCM_FLOAT
            else -> AudioFormat.ENCODING_PCM_16BIT
        }
    }

    private fun getBitDepthInt(encoding: Int): Int {
        return when (encoding) {
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
            AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 32
            else -> 16
        }
    }

    fun getEncodingName(encoding: Int): String {
        return when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> "PCM 16-Bit"
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM 24-Bit"
            AudioFormat.ENCODING_PCM_32BIT -> "PCM 32-Bit"
            AudioFormat.ENCODING_PCM_FLOAT -> "PCM 32-Bit Float"
            AudioFormat.ENCODING_DSD -> "Direct Stream Digital (DSD)"
            else -> "PCM Standard"
        }
    }
}
