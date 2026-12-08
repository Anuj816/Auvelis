package com.anuj.obsidian.ui.visualizer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.theme.ObsidianTheme

/**
 * Authoritative routing decision for OBSIDIAN_MILKDROP presets so labels and
 * rendering engines are 100% honest and consistent across the entire app.
 */
enum class MilkdropRenderEngine {
    PROJECTM_NATIVE,
    PROJECTM_UNAVAILABLE,
    BUILTIN_GPU_DEMO
}

private val PlaceholderCardShape = RoundedCornerShape(16.dp)
private val DemoBadgeShape = RoundedCornerShape(8.dp)

fun isFileBackedMilkPreset(parsedPreset: ParsedMilkdropPreset?): Boolean {
    if (parsedPreset == null) return false
    val hasReadableFile = parsedPreset.sourceFile != null
    val hasRawContent = !parsedPreset.rawMilkContent.isNullOrBlank()
    return hasReadableFile || hasRawContent
}

fun resolveMilkdropEngine(
    parsedPreset: ParsedMilkdropPreset?,
    isProjectMLoaded: Boolean = ProjectMNative.isLoaded
): MilkdropRenderEngine {
    val fileBacked = isFileBackedMilkPreset(parsedPreset)
    return when {
        fileBacked && isProjectMLoaded -> MilkdropRenderEngine.PROJECTM_NATIVE
        fileBacked && !isProjectMLoaded -> MilkdropRenderEngine.PROJECTM_UNAVAILABLE
        else -> MilkdropRenderEngine.BUILTIN_GPU_DEMO
    }
}

fun resolveEngineBadgeLabel(
    hasFileOrMilk: Boolean,
    isProjectMLoaded: Boolean = ProjectMNative.isLoaded
): String {
    return when {
        hasFileOrMilk && isProjectMLoaded -> "MilkDrop · projectM"
        hasFileOrMilk && !isProjectMLoaded -> "projectM unavailable"
        else -> "Built-in demo"
    }
}

@Composable
fun ProjectMUnavailablePlaceholder(
    presetName: String,
    modifier: Modifier = Modifier,
    detailMessage: String? = null
) {
    val appColors = ObsidianTheme.colors
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color(0xFF0A0A0E),
                        Color(0xFF12121A),
                        Color(0xFF08080C)
                    )
                )
            )
            .testTag("projectm_unavailable_placeholder"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = PlaceholderCardShape,
            color = Color.Black.copy(alpha = 0.56f),
            border = BorderStroke(1.dp, appColors.primary.copy(alpha = 0.28f)),
            modifier = Modifier.padding(horizontal = 24.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = "projectM unavailable",
                    tint = Color(0xFFFFB74D),
                    modifier = Modifier.size(26.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "projectM unavailable",
                    color = Color.White,
                    fontFamily = ObsidianTheme.displayFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = detailMessage ?: "Native projectM library is not loaded for \"$presetName\".",
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 11.5.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
fun BuiltinDemoEngineBadge(
    modifier: Modifier = Modifier
) {
    Surface(
        shape = DemoBadgeShape,
        color = Color.Black.copy(alpha = 0.44f),
        border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.16f)),
        modifier = modifier.testTag("builtin_demo_badge")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Built-in demo",
                color = Color.White.copy(alpha = 0.74f),
                fontFamily = ObsidianTheme.monoFont,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
