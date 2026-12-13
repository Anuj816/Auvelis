package com.anuj.obsidian

import androidx.compose.ui.graphics.Color
import com.anuj.obsidian.ui.visualizer.MilkDropArchetype
import com.anuj.obsidian.ui.visualizer.MilkDropPresetSynthesizer
import com.anuj.obsidian.ui.visualizer.MilkDropShaderTemplate
import com.anuj.obsidian.ui.visualizer.MilkdropCompatibilityAnalyzer
import com.anuj.obsidian.ui.visualizer.MilkdropPresetParser
import com.anuj.obsidian.ui.visualizer.PresetCompatibilityLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class MilkDropPresetSynthesizerTest {

    @Test
    fun `synthesizes valid MilkDrop v2 presets for every archetype and shader template`() {
        for (archetype in MilkDropArchetype.entries) {
            for (template in MilkDropShaderTemplate.entries) {
                val base = MilkDropPresetSynthesizer.defaultParamsForArchetype(archetype)
                    .copy(shaderTemplate = template)
                val synthesized = MilkDropPresetSynthesizer.synthesizePreset(base)

                assertTrue(
                    "Preset for $archetype / $template must start with [preset00]",
                    synthesized.startsWith("[preset00]")
                )
                assertTrue(synthesized.contains("fRating=5.000000"))
                assertTrue(synthesized.contains("fDecay="))
                assertTrue(synthesized.contains("fGammaAdj="))
                assertTrue(synthesized.contains("fVideoEchoZoom="))
                assertTrue(synthesized.contains("per_frame_1="))
                assertTrue(synthesized.contains("per_pixel_1="))
                assertTrue(synthesized.contains("shapecode_0_enabled=1"))

                if (template != MilkDropShaderTemplate.NONE) {
                    assertTrue("Expected warp_1 shader for $template", synthesized.contains("warp_1=`shader_body"))
                    assertTrue("Expected comp_1 shader for $template", synthesized.contains("comp_1=`shader_body"))
                }

                val parsed = MilkdropPresetParser.parse(synthesized, "${archetype.name}_${template.name}")
                assertNotNull(parsed.perFrameProgram)
                assertNotNull(parsed.perVertexProgram)
                val compat = MilkdropCompatibilityAnalyzer.analyze(parsed)
                assertEquals(PresetCompatibilityLevel.SUPPORTED, compat.level)
            }
        }
    }

    @Test
    fun `uses Locale US decimal dots even under comma-decimal system locales`() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            val params = MilkDropPresetSynthesizer.defaultParamsForArchetype(
                MilkDropArchetype.NEBULA_VORTEX,
                primaryColor = Color(0.25f, 0.75f, 0.90f),
                secondaryColor = Color(0.95f, 0.15f, 0.55f),
                accentColor = Color(1.0f, 0.85f, 0.10f)
            ).copy(decay = 0.965f, gammaAdj = 1.92f)

            val preset = MilkDropPresetSynthesizer.synthesizePreset(params)
            assertFalse("Decimal comma detected under French locale", preset.contains("0,965"))
            assertFalse("Decimal comma detected under French locale", preset.contains("1,920000"))
            assertTrue(preset.contains("fDecay=0.965000"))
            assertTrue(preset.contains("fGammaAdj=1.920000"))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun `injectAlbumPalette respects syncAlbumPalette toggle`() {
        val albumPrimary = Color(0.1f, 0.9f, 0.4f)
        val albumSecondary = Color(0.8f, 0.2f, 0.6f)
        val albumAccent = Color(1.0f, 0.9f, 0.2f)

        val syncedBase = MilkDropPresetSynthesizer.defaultParamsForArchetype(MilkDropArchetype.ACID_TUNNEL)
            .copy(syncAlbumPalette = true)
        val synced = MilkDropPresetSynthesizer.injectAlbumPalette(
            syncedBase, albumPrimary, albumSecondary, albumAccent
        )
        assertEquals(albumPrimary, synced.primaryColor)
        assertEquals(albumSecondary, synced.secondaryColor)
        assertEquals(albumAccent, synced.accentColor)

        val lockedBase = syncedBase.copy(
            syncAlbumPalette = false,
            primaryColor = Color(0xFF112233),
            secondaryColor = Color(0xFF445566),
            accentColor = Color(0xFF778899)
        )
        val unchanged = MilkDropPresetSynthesizer.injectAlbumPalette(
            lockedBase, albumPrimary, albumSecondary, albumAccent
        )
        assertEquals(lockedBase.primaryColor, unchanged.primaryColor)
        assertEquals(lockedBase.secondaryColor, unchanged.secondaryColor)
    }
}
