package com.anuj.obsidian.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.dsp.DspSection
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme

/**
 * Live Studio Chain strip: every DSP stage in processor order, lit only when the
 * compiled snapshot will actually process it. Tapping a module jumps to its tab.
 */
@Composable
fun DspChainStrip(
    onSectionClick: (DspSection) -> Unit,
    modifier: Modifier = Modifier
) {
    val active by ObsidianDspEngine.activeDspSections.collectAsStateWithLifecycle()
    val colors = ObsidianTheme.colors
    LazyRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(vertical = 2.dp)
    ) {
        items(items = DspSection.entries, key = { "chain_${it.name}" }, contentType = { "dsp_chain_section" }) { section ->
            val isActive = section in active
            Surface(
                shape = ObsidianShapes.Dp10,
                color = if (isActive) colors.primary.copy(alpha = 0.16f)
                else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                border = BorderStroke(
                    0.75.dp,
                    if (isActive) colors.primary.copy(alpha = 0.30f)
                    else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                ),
                modifier = Modifier
                    .defaultMinSize(minHeight = 36.dp)
                    .pressSpring(scaleDown = 0.95f, shape = ObsidianShapes.Dp10)
                    .clickable { onSectionClick(section) }
                    .testTag("dsp_chain_${section.name.lowercase()}")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (isActive) colors.primary else colors.textMuted.copy(alpha = 0.45f))
                    )
                    Text(
                        text = section.label,
                        color = if (isActive) colors.primary else colors.textSecondary,
                        fontSize = DesignTokens.Type.caption,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
