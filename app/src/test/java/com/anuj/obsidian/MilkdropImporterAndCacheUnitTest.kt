package com.anuj.obsidian

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.ui.visualizer.MilkdropFailedPresetStore
import com.anuj.obsidian.ui.visualizer.MilkdropFileStructure
import com.anuj.obsidian.ui.visualizer.MilkdropImporter
import com.anuj.obsidian.ui.visualizer.MilkdropPresetValidator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MilkdropImporterAndCacheUnitTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // Clean imported preset/texture/cache directories between tests
        MilkdropFileStructure.getInternalPresetsDirectory(context).deleteRecursively()
        MilkdropFileStructure.getImportedTexturesDirectory(context).deleteRecursively()
        File(context.cacheDir, "milkdrop_presets").deleteRecursively()
    }

    @Test
    fun safeDest_rejectsZipSlipAndAbsolutePaths() {
        val base = File(context.cacheDir, "safe_dest_root").apply { mkdirs() }

        assertNull("Parent traversal must be rejected", MilkdropImporter.safeDest(base, "../../evil.milk"))
        assertNull("Nested parent traversal must be rejected", MilkdropImporter.safeDest(base, "pack/../../evil.milk"))
        assertNull("Absolute Unix path must be rejected", MilkdropImporter.safeDest(base, "/etc/passwd"))
        assertNull("Windows drive traversal must be rejected", MilkdropImporter.safeDest(base, "C:\\evil.milk"))
        assertNull("Null byte must be rejected", MilkdropImporter.safeDest(base, "bad\u0000.milk"))
        assertNull("Blank path must be rejected", MilkdropImporter.safeDest(base, "   "))

        val valid = MilkdropImporter.safeDest(base, "Psychedelic/nested/cool_preset.milk")
        assertNotNull("Valid nested relative path should be accepted", valid)
        assertTrue(
            "Resolved file must remain inside base canonical directory",
            valid!!.canonicalPath.startsWith(base.canonicalPath + File.separator)
        )
    }

    @Test
    fun importZipStream_routesPresetsAndTextures_rejectsMilk2_filtersMacJunk_andSeparatesIgnoredFromUnchanged() = runTest {
        val zipBytes = buildZipBytes(
            mapOf(
                "pack/Psychedelic/nebula.milk" to "[preset00]\nfDecay=0.98\nzoom=1.01\n".toByteArray(),
                "pack/Psychedelic/ vortex.milk" to "[preset00]\nfDecay=0.97\nzoom=1.02\n".toByteArray(),
                "pack/double_mix.milk2" to "[milkdrop3]\ntitle=Double\n[presetA]\nfDecay=0.95\n[presetB]\nfDecay=0.95\n".toByteArray(),
                "pack/textures/star.png" to byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4),
                "pack/textures/noise.jpg" to byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()),
                "__MACOSX/pack/._nebula.milk" to "appledouble".toByteArray(),
                "__MACOSX/pack/textures/._star.png" to "appledouble-png".toByteArray(),
                "pack/._hidden_resource.milk" to "appledouble".toByteArray(),
                "pack/textures/._junk.png" to "appledouble".toByteArray(),
                "pack/.DS_Store" to "dsstore".toByteArray(),
                "pack/textures/Thumbs.db" to "thumbs".toByteArray(),
                "pack/README.txt" to "ignore me".toByteArray(),
                "../../evil.milk" to "[preset00]\nevil=1\n".toByteArray()
            )
        )

        val presetsDir = MilkdropFileStructure.getInternalPresetsDirectory(context)
        val texturesDir = MilkdropFileStructure.getImportedTexturesDirectory(context)

        val first = MilkdropImporter.importZipStream(
            presetsRoot = presetsDir,
            texturesRoot = texturesDir,
            inputStream = ByteArrayInputStream(zipBytes),
            onProgress = { _, _ -> }
        )

        assertEquals("Two .milk presets should be imported (.milk2 and macOS junk excluded)", 2, first.presets)
        assertEquals("Two real textures should be imported (macOS ._*.png and Thumbs.db excluded)", 2, first.textures)
        assertEquals("First import should have 0 unchanged files", 0, first.unchanged)
        assertEquals("9 entries (.milk2, 6 junk files, README.txt, ../../evil.milk) should be ignored", 9, first.ignored)
        assertEquals("skipped must equal ignored + unchanged", first.ignored + first.unchanged, first.skipped)
        assertTrue(
            "Importing a .milk2 must produce a clear unsupported notice",
            first.errors.any { it.contains(".milk2", ignoreCase = true) && it.contains("Unsupported", ignoreCase = true) }
        )
        assertTrue(
            "Unsafe zip-slip entry should record an error notice",
            first.errors.any { it.contains("unsafe", ignoreCase = true) && it.contains("evil.milk") }
        )

        assertTrue(File(presetsDir, "pack/Psychedelic/nebula.milk").exists())
        assertFalse(".milk2 must not be written into presets directory", File(presetsDir, "pack/double_mix.milk2").exists())
        assertFalse("__MACOSX entries must never be imported", File(presetsDir, "__MACOSX/pack/._nebula.milk").exists())
        assertFalse("._* resource forks must never be imported", File(presetsDir, "pack/._hidden_resource.milk").exists())
        assertFalse("._*.png resource forks must never be imported into textures", File(texturesDir, "pack/textures/._junk.png").exists())
        assertFalse("__MACOSX textures must never be imported", File(texturesDir, "__MACOSX/pack/textures/._star.png").exists())
        assertTrue(File(texturesDir, "pack/textures/star.png").exists())
        assertTrue(File(texturesDir, "pack/textures/noise.jpg").exists())
        assertFalse(File(presetsDir, "pack/README.txt").exists())

        // Second import of the exact same ZIP must report 4 unchanged and 9 ignored separately
        val second = MilkdropImporter.importZipStream(
            presetsRoot = presetsDir,
            texturesRoot = texturesDir,
            inputStream = ByteArrayInputStream(zipBytes),
            onProgress = { _, _ -> }
        )
        assertEquals("Re-importing identical presets must import 0 new presets", 0, second.presets)
        assertEquals("Re-importing identical textures must import 0 new textures", 0, second.textures)
        assertEquals("4 already-imported files must be counted as unchanged", 4, second.unchanged)
        assertEquals("9 non-importable/junk entries must be counted as ignored", 9, second.ignored)
        assertEquals(13, second.skipped)
    }

    @Test
    fun milk2Validation_returnsExplicitInvalidMessageAndNeverReachesSilentFallback() = runTest {
        val milk2File = File(context.cacheDir, "double_preset.milk2").apply {
            writeText("[milkdrop3]\ntitle=Dual Mix\n[presetA]\nfDecay=0.98\n[presetB]\nfDecay=0.95\n")
        }
        val resByPath = MilkdropPresetValidator.validateAndSanitize(
            context = context,
            path = milk2File.absolutePath,
            rawContent = null
        )
        assertTrue("Validator must reject .milk2 file path", resByPath is com.anuj.obsidian.ui.visualizer.PresetValidationResult.Invalid)
        val reason = (resByPath as com.anuj.obsidian.ui.visualizer.PresetValidationResult.Invalid).reason
        assertTrue("Rejection message must mention .milk2", reason.contains(".milk2", ignoreCase = true))

        val resByContent = MilkdropPresetValidator.validateAndSanitize(
            context = context,
            path = null,
            rawContent = "[milkdrop3]\ntitle=Dual Mix\n[presetA]\nfDecay=0.98\n[presetB]\nfDecay=0.95\n"
        )
        assertTrue("Validator must reject [milkdrop3] double-preset content", resByContent is com.anuj.obsidian.ui.visualizer.PresetValidationResult.Invalid)
    }

    @Test
    fun importZipStream_stopsCleanlyWhenUsableSpaceIsInsufficient() = runTest {
        val zipBytes = buildZipBytes(
            mapOf(
                "pack/first.milk" to "[preset00]\nfDecay=0.98\n".toByteArray(),
                "pack/second.milk" to "[preset00]\nfDecay=0.97\n".toByteArray()
            )
        )
        val presetsDir = MilkdropFileStructure.getInternalPresetsDirectory(context)
        val texturesDir = MilkdropFileStructure.getImportedTexturesDirectory(context)

        val result = MilkdropImporter.importZipStream(
            presetsRoot = presetsDir,
            texturesRoot = texturesDir,
            inputStream = ByteArrayInputStream(zipBytes),
            minFreeSpaceReserveBytes = 8L * 1024L * 1024L,
            usableSpaceOverrideBytes = 1024L, // Only 1 KB free (< 8 MB reserve)
            onProgress = { _, _ -> }
        )

        assertEquals("No presets should be written when disk space is below reserve", 0, result.presets)
        assertEquals(1, result.ignored)
        assertTrue(
            "Low disk space must produce a clear storage error message",
            result.errors.any { it.contains("Insufficient storage space", ignoreCase = true) }
        )
    }

    @Test
    fun importZipStream_enforcesSizeCapsAndDeletesPartialFiles() = runTest {
        val oversizedPreset = ByteArray(1024) { 'A'.code.toByte() }
        val smallPreset = "[preset00]\nfDecay=0.98\n".toByteArray()
        val zipBytes = buildZipBytes(
            mapOf(
                "too_big.milk" to oversizedPreset,
                "ok.milk" to smallPreset
            )
        )

        val presetsDir = MilkdropFileStructure.getInternalPresetsDirectory(context)
        val texturesDir = MilkdropFileStructure.getImportedTexturesDirectory(context)

        val result = MilkdropImporter.importZipStream(
            presetsRoot = presetsDir,
            texturesRoot = texturesDir,
            inputStream = ByteArrayInputStream(zipBytes),
            onProgress = { _, _ -> },
            maxPresetBytes = 256L,
            maxTextureBytes = 512L,
            maxTotalBytes = 4096L,
            maxEntries = 100
        )

        assertEquals("Only ok.milk should succeed", 1, result.presets)
        assertEquals("too_big.milk should be counted as ignored", 1, result.ignored)
        assertEquals("too_big.milk should be skipped", 1, result.skipped)
        assertTrue("Oversized entry must report error", result.errors.any { it.contains("too_big.milk") })

        assertFalse("Partial oversized file must be deleted", File(presetsDir, "too_big.milk").exists())
        assertTrue("Valid preset file should exist", File(presetsDir, "ok.milk").exists())
    }

    @Test
    fun nativeCachePresetFile_avoidsCollisionsBetweenSimilarAndNestedNames() {
        val body1 = "[preset00]\nzoom=1.01\n"
        val body2 = "[preset00]\nzoom=1.02\n"

        val spaceFile = MilkdropFileStructure.getNativeCachePresetFile(
            context = context,
            fileName = "a b.milk",
            text = body1,
            sourcePath = "/presets/a b.milk"
        )
        val underscoreFile = MilkdropFileStructure.getNativeCachePresetFile(
            context = context,
            fileName = "a_b.milk",
            text = body2,
            sourcePath = "/presets/a_b.milk"
        )
        assertNotEquals(
            "a b.milk and a_b.milk must never collide in cache",
            spaceFile.absolutePath,
            underscoreFile.absolutePath
        )

        val sub1 = MilkdropFileStructure.getNativeCachePresetFile(
            context = context,
            fileName = "x.milk",
            text = body1,
            sourcePath = "/presets/sub1/x.milk"
        )
        val sub2 = MilkdropFileStructure.getNativeCachePresetFile(
            context = context,
            fileName = "x.milk",
            text = body1,
            sourcePath = "/presets/sub2/x.milk"
        )
        assertNotEquals(
            "sub1/x.milk and sub2/x.milk must have distinct SHA-1 cache keys",
            sub1.absolutePath,
            sub2.absolutePath
        )
        assertEquals(body1, sub1.readText())
    }

    @Test
    fun readPresetTextWithFallback_handlesLatin1WithoutReplacementChar() {
        val latin1File = File(context.cacheDir, "latin1_preset.milk")
        // 'é' is 0xE9 in ISO-8859-1 (invalid lone byte in UTF-8)
        val rawBytes = "[preset00]\n// Author: Ren\u00E9\nfDecay=0.98\n".toByteArray(Charsets.ISO_8859_1)
        latin1File.writeBytes(rawBytes)

        val decoded = MilkdropPresetValidator.readPresetTextWithFallback(latin1File)
        assertNotNull(decoded)
        assertFalse("Decoded text must not contain U+FFFD replacement char", decoded!!.contains('\uFFFD'))
        assertTrue("Decoded text must preserve Latin-1 character", decoded.contains("René"))
    }

    @Test
    fun failedPresetStore_persistsAndClearsByPathAndLastModified() {
        val presetFile = File(context.cacheDir, "broken_shader.milk").apply {
            writeText("[preset00]\nshader_body=broken\n")
        }
        assertFalse(MilkdropFailedPresetStore.isFailed(context, presetFile))

        MilkdropFailedPresetStore.markFailed(context, presetFile.absolutePath, "GLSL compile error")
        assertTrue(MilkdropFailedPresetStore.isFailed(context, presetFile))
        assertEquals("GLSL compile error", MilkdropFailedPresetStore.getFailureMessage(context, presetFile))

        MilkdropFailedPresetStore.clearFailure(context, presetFile.absolutePath)
        assertFalse(MilkdropFailedPresetStore.isFailed(context, presetFile))
    }

    @Test
    fun safeSetTexturePaths_skipsIdenticalListWhenForceIsFalse_andReachesNativeWhenForceIsTrue() {
        val calls = mutableListOf<Pair<List<String>, Boolean>>()
        com.anuj.obsidian.ui.visualizer.ProjectMNative.resetSessionsForTesting()
        com.anuj.obsidian.ui.visualizer.ProjectMNative.isLoadedOverrideForTesting = true
        com.anuj.obsidian.ui.visualizer.ProjectMNative.nativeBridgeOverride =
            object : com.anuj.obsidian.ui.visualizer.ProjectMNative.NativeBridge {
                override fun nativeInit(width: Int, height: Int, presetPath: String?): Boolean = true
                override fun nativeResize(width: Int, height: Int) = Unit
                override fun nativeRender() = Unit
                override fun nativeAddPcmF32(samples: FloatArray, channels: Int) = Unit
                override fun nativeSetTextureSearchPaths(paths: Array<String>, force: Boolean) {
                    calls.add(paths.toList() to force)
                }
                override fun nativeLoadPreset(path: String, smooth: Boolean): Boolean = true
                override fun nativeLoadPresetDataSmooth(data: String, smooth: Boolean): Boolean = true
                override fun nativeSetBeatSensitivity(value: Float) = Unit
                override fun nativeSetMeshSize(width: Int, height: Int) = Unit
                override fun nativeSetSoftCutDuration(seconds: Double) = Unit
                override fun nativeGetLastPresetError(): String? = null
                override fun nativeDestroy() = Unit
            }

        try {
            val dirs = listOf("/data/textures/builtin", "/data/textures/imported")
            com.anuj.obsidian.ui.visualizer.ProjectMNative.safeSetTexturePaths(dirs, force = false)
            assertEquals("First call must reach native bridge", 1, calls.size)
            assertEquals(dirs to false, calls[0])

            // Second call with identical list and force = false must do nothing
            com.anuj.obsidian.ui.visualizer.ProjectMNative.safeSetTexturePaths(dirs, force = false)
            assertEquals("Second call with identical list and force=false must be skipped", 1, calls.size)

            // Third call with identical list and force = true must reach native bridge
            com.anuj.obsidian.ui.visualizer.ProjectMNative.safeSetTexturePaths(dirs, force = true)
            assertEquals("Call with identical list and force=true must reach native bridge", 2, calls.size)
            assertEquals(dirs to true, calls[1])
        } finally {
            com.anuj.obsidian.ui.visualizer.ProjectMNative.resetSessionsForTesting()
        }
    }

    @Test
    fun builtinTextureInstaller_updatesOnContentChange_removesStaleFiles_andRetriesPartialFailures() {
        val targetDir = File(context.cacheDir, "r4_builtin_textures").apply {
            deleteRecursively()
            mkdirs()
        }
        // Seed a stale file that is no longer in assets
        val staleFile = File(targetDir, "obsolete_old_texture.png").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }

        val texA1 = byteArrayOf(10, 20, 30, 40)
        val texB1 = byteArrayOf(50, 60, 70, 80, 90)
        var committedHash: String? = null

        fun makeEntry(name: String, bytes: ByteArray, failOpen: Boolean = false): com.anuj.obsidian.ui.visualizer.BuiltinTextureInstaller.AssetTextureEntry {
            val (size, sha1) = com.anuj.obsidian.ui.visualizer.BuiltinTextureInstaller.computeStreamSizeAndSha1 {
                ByteArrayInputStream(bytes)
            }!!
            return com.anuj.obsidian.ui.visualizer.BuiltinTextureInstaller.AssetTextureEntry(
                name = name,
                size = size,
                sha1Hex = sha1,
                openStream = {
                    if (failOpen) throw java.io.IOException("Simulated copy failure for $name")
                    ByteArrayInputStream(bytes)
                }
            )
        }

        // 1. Partial failure: texB fails to open -> marker must NOT be committed
        val partialChanged = com.anuj.obsidian.ui.visualizer.BuiltinTextureInstaller.syncEntriesToDirectory(
            entries = listOf(makeEntry("a.png", texA1), makeEntry("b.png", texB1, failOpen = true)),
            targetDir = targetDir,
            storedManifestHash = committedHash,
            onCommitManifestHash = { committedHash = it }
        )
        assertTrue("Disk changed when stale file was deleted and a.png copied", partialChanged)
        assertFalse("Stale file not in assets must be deleted", staleFile.exists())
        assertTrue("a.png should exist", File(targetDir, "a.png").exists())
        assertFalse("b.png failed and must not exist", File(targetDir, "b.png").exists())
        assertNull("Manifest marker must NOT be committed when any asset fails", committedHash)

        // 2. Retry succeeds for all files -> marker is now committed
        val retryChanged = com.anuj.obsidian.ui.visualizer.BuiltinTextureInstaller.syncEntriesToDirectory(
            entries = listOf(makeEntry("a.png", texA1), makeEntry("b.png", texB1)),
            targetDir = targetDir,
            storedManifestHash = committedHash,
            onCommitManifestHash = { committedHash = it }
        )
        assertTrue("Retry must copy missing b.png", retryChanged)
        assertTrue("b.png must now exist", File(targetDir, "b.png").exists())
        assertNotNull("Manifest marker must be committed once all files succeed", committedHash)
        val firstCommittedHash = committedHash

        // 3. Re-running with identical manifest and files on disk does zero work
        val noOpChanged = com.anuj.obsidian.ui.visualizer.BuiltinTextureInstaller.syncEntriesToDirectory(
            entries = listOf(makeEntry("a.png", texA1), makeEntry("b.png", texB1)),
            targetDir = targetDir,
            storedManifestHash = committedHash,
            onCommitManifestHash = { committedHash = it }
        )
        assertFalse("Unchanged assets must not trigger disk writes", noOpChanged)

        // 4. Editing a bundled texture (same versionCode, different bytes) updates the installed copy
        val texA2 = byteArrayOf(99, 88, 77, 66) // same 4-byte size, different content!
        val editChanged = com.anuj.obsidian.ui.visualizer.BuiltinTextureInstaller.syncEntriesToDirectory(
            entries = listOf(makeEntry("a.png", texA2), makeEntry("b.png", texB1)),
            targetDir = targetDir,
            storedManifestHash = committedHash,
            onCommitManifestHash = { committedHash = it }
        )
        assertTrue("Edited texture content must update installed copy even with same size and versionCode", editChanged)
        assertNotEquals("Manifest hash must update when texture content changes", firstCommittedHash, committedHash)
        assertTrue("Installed a.png must contain updated bytes", File(targetDir, "a.png").readBytes().contentEquals(texA2))
    }

    private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
