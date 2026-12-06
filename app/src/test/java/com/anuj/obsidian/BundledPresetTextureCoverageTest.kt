package com.anuj.obsidian

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * R5 verification: ensures every `sampler_<name>` referenced across all bundled
 * `assets/milkdrop_presets` `.milk` files is satisfied either by projectM's built-in
 * textures (`TextureManager::Preload()` + `main` render target) or by a bundled
 * texture file in `assets/milkdrop_textures/`.
 *
 * Uses an empty allow-list (`ALLOW_LIST = emptySet()`) so zero missing texture gaps are hidden.
 */
class BundledPresetTextureCoverageTest {

    companion object {
        private val PROJECTM_BUILTIN_TEXTURES = setOf(
            "main",
            "idlem",
            "idleheadphones",
            "noise_lq_lite",
            "noise_lq",
            "noise_mq",
            "noise_hq",
            "noisevol_lq",
            "noisevol_hq"
        )

        private val HLSL_SAMPLER_KEYWORDS = setOf("state")

        private val SAMPLER_PREFIXES = listOf("fc_", "cf_", "fw_", "wf_", "pc_", "cp_", "pw_", "wp_")

        private val SAMPLER_REGEX = Regex("""\bsampler_([A-Za-z0-9_]+)\b""")
        private val RAND_TEXTURE_REGEX = Regex("""^rand\d{2}(?:_([a-z0-9_]+))?$""")

        private val ALLOW_LIST: Set<String> = emptySet()
    }

    private fun resolveAssetsDir(relativePath: String): File {
        val candidates = listOf(
            File("src/main/assets/$relativePath"),
            File("app/src/main/assets/$relativePath"),
            File("../app/src/main/assets/$relativePath")
        )
        return candidates.firstOrNull { it.exists() && it.isDirectory }
            ?: error("Could not locate assets/$relativePath from working directory ${File(".").canonicalPath}")
    }

    private fun stripSamplerPrefix(rawSamplerSuffix: String): String {
        val lower = rawSamplerSuffix.lowercase()
        if (lower.length > 3 && lower[2] == '_') {
            val prefix = lower.substring(0, 3)
            if (prefix in SAMPLER_PREFIXES) {
                return lower.substring(3)
            }
        }
        return lower
    }

    @Test
    fun bundledPresets_allSampledTexturesAreCoveredByBuiltinsOrBundledTextures() {
        val presetsDir = resolveAssetsDir("milkdrop_presets")
        val texturesDir = resolveAssetsDir("milkdrop_textures")

        val presetFiles = presetsDir.listFiles { f -> f.isFile && f.extension.equals("milk", ignoreCase = true) }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("Expected bundled .milk presets in ${presetsDir.absolutePath}", presetFiles.isNotEmpty())

        val bundledTextureStems = texturesDir.listFiles { f -> f.isFile && !f.name.startsWith(".") }
            ?.map { it.nameWithoutExtension.lowercase() }
            ?.toSet()
            .orEmpty()
        assertTrue("Expected bundled textures in ${texturesDir.absolutePath}", bundledTextureStems.isNotEmpty())

        val sampledByTexture = linkedMapOf<String, MutableSet<String>>()

        for (presetFile in presetFiles) {
            val content = presetFile.readBytes().toString(Charsets.ISO_8859_1)
            for (line in content.lineSequence()) {
                val uncommented = line.substringBefore("//")
                for (match in SAMPLER_REGEX.findAll(uncommented)) {
                    val rawName = match.groupValues[1]
                    val stripped = stripSamplerPrefix(rawName)
                    if (stripped in HLSL_SAMPLER_KEYWORDS) continue
                    sampledByTexture.getOrPut(stripped) { linkedSetOf() }.add(presetFile.name)
                }
            }
        }

        val missing = linkedMapOf<String, Set<String>>()
        for ((texName, referencingPresets) in sampledByTexture) {
            if (texName in PROJECTM_BUILTIN_TEXTURES) continue
            if (texName in bundledTextureStems) continue

            val randMatch = RAND_TEXTURE_REGEX.matchEntire(texName)
            if (randMatch != null) {
                val prefix = randMatch.groupValues[1]
                val satisfied = if (prefix.isEmpty()) {
                    bundledTextureStems.isNotEmpty()
                } else {
                    bundledTextureStems.any { it.startsWith(prefix) }
                }
                if (satisfied) continue
            }

            if (texName !in ALLOW_LIST) {
                missing[texName] = referencingPresets
            }
        }

        if (missing.isNotEmpty()) {
            val report = missing.entries.joinToString("\n") { (name, presets) ->
                "  - $name (${presets.size} presets: ${presets.take(5).joinToString(", ")})"
            }
            println("Missing bundled MilkDrop textures:\n$report")
        }

        assertTrue(
            "Bundled presets reference textures missing from assets/milkdrop_textures: ${missing.keys}",
            missing.isEmpty()
        )
    }
}
