package com.anuj.obsidian.ui.components.mornye

import androidx.compose.ui.graphics.vector.ImageVector

/** One row in an action menu; [destructive] rows render in red (e.g. Delete). */
@androidx.compose.runtime.Immutable
data class MornyeSheetAction(
    val label: String,
    val icon: ImageVector,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
    val testTag: String? = null,
    val group: String? = null
)
