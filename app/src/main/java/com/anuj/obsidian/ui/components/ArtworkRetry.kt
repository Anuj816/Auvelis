package com.anuj.obsidian.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/**
 * Bounded retry state for artwork leaves: one transient load error must not
 * hide the art until the track changes. After [maxAttempts] the failure sticks.
 */
class ArtworkRetry {
    var failed by mutableStateOf(false)
        internal set
    var attempt by mutableIntStateOf(0)
        internal set

    fun markFailed() {
        failed = true
    }

    fun markLoaded() {
        failed = false
    }
}

@Composable
fun rememberArtworkRetry(key: Any?, maxAttempts: Int = 2): ArtworkRetry {
    val retry = remember(key) { ArtworkRetry() }
    LaunchedEffect(retry.failed, retry.attempt) {
        if (retry.failed && retry.attempt < maxAttempts) {
            delay(250)
            retry.attempt++
            retry.failed = false
        }
    }
    return retry
}
