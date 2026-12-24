package com.anuj.obsidian.ui.dsp

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.ParametricBand
import com.anuj.obsidian.data.model.ParametricFilterType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class AudioRouteCategory(val displayName: String) {
    SPEAKER("Phone Speaker"),
    WIRED_ANALOG("Wired Headphones / AUX"),
    BLUETOOTH_HD("Bluetooth Audio"),
    USB_DIRECT("USB-C DAC / Direct")
}

/**
 * Per-device DSP profile auto-switcher that detects output routing transitions
 * (Speaker, Wired 3.5mm, Bluetooth, USB DAC) and automatically loads/saves route-specific
 * Parametric + Graphic EQ + DDC + Convolver configurations.
 */
object DspDeviceProfileManager {
    private const val PREFS_NAME = "obsidian_device_dsp_profiles"
    private const val KEY_PREFIX = "route_"

    private val _currentRoute = MutableStateFlow(AudioRouteCategory.SPEAKER)
    val currentRoute: StateFlow<AudioRouteCategory> = _currentRoute.asStateFlow()

    @Volatile
    private var autoSwitchEnabled: Boolean = true
    private var deviceCallback: AudioDeviceCallback? = null
    @Volatile
    private var isMonitoringRegistered: Boolean = false

    fun setAutoSwitchEnabled(enabled: Boolean) {
        autoSwitchEnabled = enabled
    }

    fun startMonitoring(context: Context, initialAutoSwitch: Boolean) {
        autoSwitchEnabled = initialAutoSwitch
        val appCtx = context.applicationContext
        if (isMonitoringRegistered) {
            refreshRoute(appCtx)
            return
        }
        isMonitoringRegistered = true
        val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return

        val initialRoute = detectActiveRoute(audioManager)
        _currentRoute.value = initialRoute
        loadProfileIfPresent(appCtx, initialRoute)?.let { saved ->
            ObsidianDspEngine.updateDspState(saved)
        }

        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                handleRouteChange(appCtx, audioManager)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                handleRouteChange(appCtx, audioManager)
            }
        }
        deviceCallback = callback
        runCatching {
            audioManager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        }.onFailure {
            ObsidianCrashLogger.logException(it, "DspDeviceProfileManager.registerAudioDeviceCallback")
        }
    }

    fun refreshRoute(context: Context) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        handleRouteChange(context.applicationContext, audioManager)
    }

    fun saveCurrentProfileForActiveRoute(context: Context, state: ObsidianDspState = ObsidianDspEngine.dspState.value) {
        saveProfileForRoute(context.applicationContext, _currentRoute.value, state)
    }

    fun saveProfileForRoute(context: Context, route: AudioRouteCategory, state: ObsidianDspState) {
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString("$KEY_PREFIX${route.name}", encodeState(state)).apply()
        }.onFailure {
            ObsidianCrashLogger.logException(it, "DspDeviceProfileManager.saveProfileForRoute")
        }
    }

    fun loadProfileIfPresent(context: Context, route: AudioRouteCategory): ObsidianDspState? {
        return runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString("$KEY_PREFIX${route.name}", null) ?: return null
            decodeState(raw)
        }.getOrNull()
    }

    private fun handleRouteChange(context: Context, audioManager: AudioManager) {
        val previous = _currentRoute.value
        val next = detectActiveRoute(audioManager)
        if (next == previous) return

        // Persist outgoing route settings first
        saveProfileForRoute(context, previous, ObsidianDspEngine.dspState.value)
        _currentRoute.value = next

        if (autoSwitchEnabled) {
            val targetState = loadProfileIfPresent(context, next)
            if (targetState != null) {
                ObsidianDspEngine.updateDspState(targetState)
            }
        }
    }

    fun detectActiveRoute(audioManager: AudioManager): AudioRouteCategory {
        val outputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
            .getOrDefault(emptyArray())
        var hasUsb = false
        var hasBt = false
        var hasWired = false

        for (dev in outputs) {
            when (dev.type) {
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_ACCESSORY,
                AudioDeviceInfo.TYPE_USB_HEADSET -> hasUsb = true
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST -> hasBt = true
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_LINE_ANALOG -> hasWired = true
            }
        }

        // Priority mirrors Android AudioPolicyManager routing precedence
        return when {
            hasUsb -> AudioRouteCategory.USB_DIRECT
            hasWired -> AudioRouteCategory.WIRED_ANALOG
            hasBt -> AudioRouteCategory.BLUETOOTH_HD
            else -> AudioRouteCategory.SPEAKER
        }
    }

    internal fun encodeState(state: ObsidianDspState): String {
        return JSONObject().apply {
            put("isMasterEnabled", state.isMasterEnabled)
            put("isDdcEnabled", state.isDdcEnabled)
            put("selectedDdcId", state.selectedDdcId)
            put("isBassEnabled", state.isBassEnabled)
            put("bassMode", state.bassMode)
            put("bassFrequencyHz", state.bassFrequencyHz)
            put("bassGainDb", state.bassGainDb.toDouble())
            put("isClarityEnabled", state.isClarityEnabled)
            put("clarityMode", state.clarityMode)
            put("clarityGainDb", state.clarityGainDb.toDouble())
            put("isTubeEnabled", state.isTubeEnabled)
            put("tubeType", state.tubeType)
            put("tubeDrivePercent", state.tubeDrivePercent.toDouble())
            put("isConvolverEnabled", state.isConvolverEnabled)
            put("selectedImpulseId", state.selectedImpulseId)
            put("convolverWetPercent", state.convolverWetPercent.toDouble())
            put("customImpulseFilePath", state.customImpulseFilePath)
            put("customImpulseFileName", state.customImpulseFileName)
            put("isFieldSurroundEnabled", state.isFieldSurroundEnabled)
            put("haasDelayMs", state.haasDelayMs.toDouble())
            put("surroundWidthPercent", state.surroundWidthPercent.toDouble())
            put("isDynamicSystemEnabled", state.isDynamicSystemEnabled)
            put("limiterThresholdDb", state.limiterThresholdDb.toDouble())
            put("dynamicBassProtection", state.dynamicBassProtection)
            put("isEqEnabled", state.isEqEnabled)
            put("eqBandMode", state.eqBandMode)
            put("eqGains", JSONArray(state.eqGains.map { it.toDouble() }))
            put("preampGainDb", state.preampGainDb.toDouble())
            put("isParametricEqEnabled", state.isParametricEqEnabled)
            put("parametricProfileName", state.parametricProfileName)
            put("parametricBands", JSONArray().apply {
                state.parametricBands.forEach { b ->
                    put(
                        JSONObject().apply {
                            put("freqHz", b.freqHz.toDouble())
                            put("gainDb", b.gainDb.toDouble())
                            put("q", b.q.toDouble())
                            put("type", b.type.name)
                            put("enabled", b.enabled)
                        }
                    )
                }
            })
            put("isPlaybackGainEnabled", state.isPlaybackGainEnabled)
            put("playbackGainStrength", state.playbackGainStrength)
            put("playbackGainMaxMult", state.playbackGainMaxMult.toDouble())
            put("playbackGainMaxOutputDb", state.playbackGainMaxOutputDb.toDouble())
            put("isFetCompressorEnabled", state.isFetCompressorEnabled)
            put("fetThresholdDb", state.fetThresholdDb.toDouble())
            put("fetRatio", state.fetRatio.toDouble())
            put("fetKneeDb", state.fetKneeDb.toDouble())
            put("fetAttackMs", state.fetAttackMs.toDouble())
            put("fetReleaseMs", state.fetReleaseMs.toDouble())
            put("fetGainDb", state.fetGainDb.toDouble())
            put("fetAutoGain", state.fetAutoGain)
            put("isSpectrumExtensionEnabled", state.isSpectrumExtensionEnabled)
            put("spectrumExtensionPercent", state.spectrumExtensionPercent.toDouble())
            put("fieldSurroundMode", state.fieldSurroundMode)
            put("fieldMidImagePercent", state.fieldMidImagePercent.toDouble())
            put("isDifferentialSurroundEnabled", state.isDifferentialSurroundEnabled)
            put("differentialSurroundDelayMs", state.differentialSurroundDelayMs.toDouble())
            put("differentialSurroundLevelPercent", state.differentialSurroundLevelPercent.toDouble())
            put("isHeadphoneSurroundPlusEnabled", state.isHeadphoneSurroundPlusEnabled)
            put("headphoneSurroundPlusLevel", state.headphoneSurroundPlusLevel)
            put("isReverbEnabled", state.isReverbEnabled)
            put("reverbRoomSizePercent", state.reverbRoomSizePercent.toDouble())
            put("reverbSoundFieldPercent", state.reverbSoundFieldPercent.toDouble())
            put("reverbDampingPercent", state.reverbDampingPercent.toDouble())
            put("reverbWetPercent", state.reverbWetPercent.toDouble())
            put("reverbDryPercent", state.reverbDryPercent.toDouble())
            put("dynamicSystemXBassPercent", state.dynamicSystemXBassPercent.toDouble())
            put("dynamicSystemXClarityPercent", state.dynamicSystemXClarityPercent.toDouble())
            put("isAnalogXEnabled", state.isAnalogXEnabled)
            put("analogXMode", state.analogXMode)
            put("analogXLevelPercent", state.analogXLevelPercent.toDouble())
            put("analogXTonePercent", state.analogXTonePercent.toDouble())
            put("isAuditoryProtectionEnabled", state.isAuditoryProtectionEnabled)
            put("auditoryProtectionLevel", state.auditoryProtectionLevel)
            put("isSpeakerOptimizationEnabled", state.isSpeakerOptimizationEnabled)
            put("outputGainDb", state.outputGainDb.toDouble())
            put("channelPan", state.channelPan.toDouble())
        }.toString()
    }

    internal fun decodeState(raw: String): ObsidianDspState {
        val obj = JSONObject(raw)
        val eqArr = obj.optJSONArray("eqGains")
        val gains = buildList {
            if (eqArr != null) {
                for (i in 0 until eqArr.length()) {
                    add(eqArr.optDouble(i, 0.0).toFloat())
                }
            }
        }.ifEmpty { listOf(2f, 1.5f, 0.5f, 0f, 0f, 0.5f, 1f, 2f, 3f, 3.5f) }

        val paramArr = obj.optJSONArray("parametricBands")
        val paramBands = buildList {
            if (paramArr != null) {
                for (i in 0 until paramArr.length()) {
                    val p = paramArr.optJSONObject(i) ?: continue
                    val typeName = p.optString("type", ParametricFilterType.PEAKING.name)
                    val type = ParametricFilterType.entries.firstOrNull { it.name == typeName } ?: ParametricFilterType.PEAKING
                    add(
                        ParametricBand(
                            freqHz = p.optDouble("freqHz", 1000.0).toFloat(),
                            gainDb = p.optDouble("gainDb", 0.0).toFloat(),
                            q = p.optDouble("q", 1.4).toFloat(),
                            type = type,
                            enabled = p.optBoolean("enabled", true)
                        )
                    )
                }
            }
        }

        return ObsidianDspState(
            isMasterEnabled = obj.optBoolean("isMasterEnabled", true),
            isDdcEnabled = obj.optBoolean("isDdcEnabled", true),
            selectedDdcId = obj.optString("selectedDdcId", "ddc_flat_studio"),
            isBassEnabled = obj.optBoolean("isBassEnabled", true),
            bassMode = obj.optString("bassMode", "Natural Bass"),
            bassFrequencyHz = obj.optInt("bassFrequencyHz", 60),
            bassGainDb = obj.optDouble("bassGainDb", 6.0).toFloat(),
            isClarityEnabled = obj.optBoolean("isClarityEnabled", true),
            clarityMode = obj.optString("clarityMode", "Natural"),
            clarityGainDb = obj.optDouble("clarityGainDb", 4.5).toFloat(),
            isTubeEnabled = obj.optBoolean("isTubeEnabled", false),
            tubeType = obj.optString("tubeType", "6SN7 Triode Master"),
            tubeDrivePercent = obj.optDouble("tubeDrivePercent", 40.0).toFloat(),
            isConvolverEnabled = obj.optBoolean("isConvolverEnabled", false),
            selectedImpulseId = obj.optString("selectedImpulseId", "ir_abbey_studio"),
            convolverWetPercent = obj.optDouble("convolverWetPercent", 25.0).toFloat(),
            customImpulseFilePath = obj.optString("customImpulseFilePath", ""),
            customImpulseFileName = obj.optString("customImpulseFileName", ""),
            isFieldSurroundEnabled = obj.optBoolean("isFieldSurroundEnabled", true),
            haasDelayMs = obj.optDouble("haasDelayMs", 14.0).toFloat(),
            surroundWidthPercent = obj.optDouble("surroundWidthPercent", 120.0).toFloat(),
            isDynamicSystemEnabled = obj.optBoolean("isDynamicSystemEnabled", true),
            limiterThresholdDb = obj.optDouble("limiterThresholdDb", -0.5).toFloat(),
            dynamicBassProtection = obj.optBoolean("dynamicBassProtection", true),
            isEqEnabled = obj.optBoolean("isEqEnabled", true),
            eqBandMode = obj.optInt("eqBandMode", 10),
            eqGains = gains,
            preampGainDb = obj.optDouble("preampGainDb", 0.0).toFloat(),
            isParametricEqEnabled = obj.optBoolean("isParametricEqEnabled", false),
            parametricProfileName = obj.optString("parametricProfileName", ""),
            parametricBands = paramBands,
            isPlaybackGainEnabled = obj.optBoolean("isPlaybackGainEnabled", false),
            playbackGainStrength = obj.optString("playbackGainStrength", "Moderate"),
            playbackGainMaxMult = obj.optDouble("playbackGainMaxMult", 4.0).toFloat(),
            playbackGainMaxOutputDb = obj.optDouble("playbackGainMaxOutputDb", -1.0).toFloat(),
            isFetCompressorEnabled = obj.optBoolean("isFetCompressorEnabled", false),
            fetThresholdDb = obj.optDouble("fetThresholdDb", -18.0).toFloat(),
            fetRatio = obj.optDouble("fetRatio", 4.0).toFloat(),
            fetKneeDb = obj.optDouble("fetKneeDb", 6.0).toFloat(),
            fetAttackMs = obj.optDouble("fetAttackMs", 12.0).toFloat(),
            fetReleaseMs = obj.optDouble("fetReleaseMs", 180.0).toFloat(),
            fetGainDb = obj.optDouble("fetGainDb", 0.0).toFloat(),
            fetAutoGain = obj.optBoolean("fetAutoGain", true),
            isSpectrumExtensionEnabled = obj.optBoolean("isSpectrumExtensionEnabled", false),
            spectrumExtensionPercent = obj.optDouble("spectrumExtensionPercent", 50.0).toFloat(),
            fieldSurroundMode = obj.optString("fieldSurroundMode", "Normal"),
            fieldMidImagePercent = obj.optDouble("fieldMidImagePercent", 50.0).toFloat(),
            isDifferentialSurroundEnabled = obj.optBoolean("isDifferentialSurroundEnabled", false),
            differentialSurroundDelayMs = obj.optDouble("differentialSurroundDelayMs", 18.0).toFloat(),
            differentialSurroundLevelPercent = obj.optDouble("differentialSurroundLevelPercent", 50.0).toFloat(),
            isHeadphoneSurroundPlusEnabled = obj.optBoolean("isHeadphoneSurroundPlusEnabled", false),
            headphoneSurroundPlusLevel = obj.optInt("headphoneSurroundPlusLevel", 2),
            isReverbEnabled = obj.optBoolean("isReverbEnabled", false),
            reverbRoomSizePercent = obj.optDouble("reverbRoomSizePercent", 45.0).toFloat(),
            reverbSoundFieldPercent = obj.optDouble("reverbSoundFieldPercent", 50.0).toFloat(),
            reverbDampingPercent = obj.optDouble("reverbDampingPercent", 35.0).toFloat(),
            reverbWetPercent = obj.optDouble("reverbWetPercent", 18.0).toFloat(),
            reverbDryPercent = obj.optDouble("reverbDryPercent", 85.0).toFloat(),
            dynamicSystemXBassPercent = obj.optDouble("dynamicSystemXBassPercent", 0.0).toFloat(),
            dynamicSystemXClarityPercent = obj.optDouble("dynamicSystemXClarityPercent", 0.0).toFloat(),
            isAnalogXEnabled = obj.optBoolean("isAnalogXEnabled", false),
            analogXMode = obj.optString("analogXMode", "Warm Tube"),
            analogXLevelPercent = obj.optDouble("analogXLevelPercent", 40.0).toFloat(),
            analogXTonePercent = obj.optDouble("analogXTonePercent", 0.0).toFloat(),
            isAuditoryProtectionEnabled = obj.optBoolean("isAuditoryProtectionEnabled", false),
            auditoryProtectionLevel = obj.optString("auditoryProtectionLevel", "Moderate"),
            isSpeakerOptimizationEnabled = obj.optBoolean("isSpeakerOptimizationEnabled", false),
            outputGainDb = obj.optDouble("outputGainDb", 0.0).toFloat(),
            channelPan = obj.optDouble("channelPan", 0.0).toFloat()
        )
    }
}
