package com.anuj.obsidian.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf

/**
 * Whether shared surfaces render with the Mornye glass treatment. Defaults to
 * true for the whole app; the library turns it off to keep its current look.
 */
val LocalMornyeSurfacesEnabled = compositionLocalOf { true }

@Composable
fun MornyeSurfaceScope(enabled: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalMornyeSurfacesEnabled provides enabled, content = content)
}
