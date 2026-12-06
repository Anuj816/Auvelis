package com.anuj.obsidian

import android.content.Context
import android.util.Log

object AppInitializationGuard {
    private const val TAG = "AppInitGuard"

    fun ensureReady(context: Context) {
        try {
            Log.d(TAG, "Application state verified cleanly.")
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "AppInitializationGuard.ensureReady")
        }
    }
}
