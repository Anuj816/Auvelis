package com.anuj.obsidian.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import java.util.Locale

object OemBatteryOptimizationHelper {

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (_: Throwable) {
            true
        }
    }

    fun getOemBackgroundGuidance(): String {
        val mfg = Build.MANUFACTURER.orEmpty().lowercase(Locale.ROOT)
        return when {
            mfg.contains("vivo") || mfg.contains("iqoo") ->
                "OriginOS / FuntouchOS: Set Battery Usage to 'Unrestricted' & enable 'High Background Power Consumption' for zero screen-off audio crackle."
            mfg.contains("xiaomi") || mfg.contains("redmi") || mfg.contains("poco") ->
                "HyperOS / MIUI: Set Battery Saver to 'No restrictions' to prevent background DSP & AudioTrack throttling."
            mfg.contains("oppo") || mfg.contains("realme") || mfg.contains("oneplus") ->
                "ColorOS / OxygenOS: Enable 'Allow background activity' under Battery Usage for uninterrupted lossless playback."
            mfg.contains("samsung") ->
                "One UI: Set App Battery Usage to 'Unrestricted' so Doze never throttles high-bitrate FLAC decoding."
            else ->
                "Set Battery Usage to 'Unrestricted' to prevent Android Doze from throttling background audio threads."
        }
    }

    fun openBatteryOptimizationSettings(context: Context): Boolean {
        val candidates = listOf(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return true
            } catch (_: Throwable) {
                // Try next fallback intent
            }
        }
        return false
    }
}
