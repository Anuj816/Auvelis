package com.anuj.obsidian.ui.visualizer

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

/**
 * Persists custom MilkDrop presets that failed native projectM compilation/loading,
 * keyed by "<canonicalPath>|<lastModified>" so modified files automatically retry
 * while unchanged broken presets show a warning badge and are skipped by shuffle/auto-cycle.
 */
object MilkdropFailedPresetStore {
    private const val PREFS_NAME = "obsidian_milkdrop_failed_presets"

    private val _failedKeysFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    val failedKeysFlow: StateFlow<Map<String, String>> = _failedKeysFlow.asStateFlow()

    @Volatile
    private var loadedFromPrefs = false

    fun keyFor(path: String, lastModified: Long): String = "$path|$lastModified"

    fun keyForFile(file: File?): String? {
        if (file == null) return null
        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        return keyFor(canonical, file.lastModified())
    }

    private fun ensureLoaded(context: Context) {
        if (loadedFromPrefs) return
        synchronized(this) {
            if (loadedFromPrefs) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val map = buildMap {
                for ((k, v) in prefs.all) {
                    if (v is String) put(k, v)
                }
            }
            _failedKeysFlow.value = map
            loadedFromPrefs = true
        }
    }

    fun markFailed(context: Context, path: String?, errorMessage: String) {
        if (path.isNullOrBlank()) return
        ensureLoaded(context)
        val file = File(path)
        val key = keyForFile(file) ?: return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(key, errorMessage).apply()
        _failedKeysFlow.update { it + (key to errorMessage) }
    }

    fun clearFailure(context: Context, path: String?) {
        if (path.isNullOrBlank()) return
        ensureLoaded(context)
        val file = File(path)
        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        val prefix = "$canonical|"
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val current = _failedKeysFlow.value
        val keysToRemove = current.keys.filter { it.startsWith(prefix) }
        if (keysToRemove.isEmpty()) return
        val editor = prefs.edit()
        keysToRemove.forEach { editor.remove(it) }
        editor.apply()
        _failedKeysFlow.update { it - keysToRemove.toSet() }
    }

    fun isFailed(context: Context, file: File?): Boolean {
        if (file == null) return false
        ensureLoaded(context)
        val key = keyForFile(file) ?: return false
        return _failedKeysFlow.value.containsKey(key)
    }

    fun isFailedInMemory(file: File?): Boolean {
        if (file == null) return false
        val key = keyForFile(file) ?: return false
        return _failedKeysFlow.value.containsKey(key)
    }

    fun getFailureMessage(context: Context, file: File?): String? {
        if (file == null) return null
        ensureLoaded(context)
        val key = keyForFile(file) ?: return null
        return _failedKeysFlow.value[key]
    }
}
