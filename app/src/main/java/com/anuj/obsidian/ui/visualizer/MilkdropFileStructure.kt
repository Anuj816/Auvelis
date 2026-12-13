package com.anuj.obsidian.ui.visualizer

import android.content.Context
import android.os.Environment
import android.util.Log
import com.anuj.obsidian.util.formatHexBytes
import java.io.File

object MilkdropFileStructure {
    private const val TAG = "MilkdropFileStructure"
    private val SAFE_PRESET_FILENAME_REGEX = Regex("[^a-zA-Z0-9._-]")
    
    // Root directory for all MilkDrop content
    private const val MILKDROP_ROOT = "Auvelis/Milkdrop"
    
    // Subdirectories
    private const val PRESETS_DIR = "presets"
    private const val TEXTURES_DIR = "textures"
    private const val EQUATIONS_DIR = "equations"
    private const val SHAPES_DIR = "shapes"
    private const val CACHE_DIR = "cache"
    
    /**
     * Get the root MilkDrop directory
     * This uses app-specific external files directory to avoid MANAGE_EXTERNAL_STORAGE requirement
     */
    fun getRootDirectory(context: Context): File {
        return try {
            context.getExternalFilesDir("MilkdropPresets") ?: File(context.filesDir, "MilkdropPresets").apply {
                if (!exists()) mkdirs()
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Fallback to internal dir: ${e.message}")
            File(context.filesDir, "MilkdropPresets").apply {
                if (!exists()) mkdirs()
            }
        }
    }
    
    /**
     * Get internal storage presets directory (always accessible and never unmounted)
     */
    fun getInternalPresetsDirectory(context: Context): File {
        return File(File(context.filesDir, "MilkdropPresets"), PRESETS_DIR).apply {
            if (!exists()) {
                mkdirs()
            }
        }
    }

    /**
     * Get the native cache directory where .milk files are guaranteed to be readable by native projectM
     */
    fun getNativeCacheDirectory(context: Context): File {
        val dir = File(context.cacheDir, "milkdrop")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    private fun cacheKey(s: String): String =
        formatHexBytes(
            bytes = java.security.MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8)),
            maxChars = 16
        )

    /**
     * Writes preset text atomically to context.cacheDir/milkdrop/<sha1>.milk for native C++ file loading.
     * Collision-proof across names like "a b.milk" vs "a_b.milk" or same-named files in distinct subfolders.
     */
    fun getNativeCachePresetFile(
        context: Context,
        fileName: String,
        text: String,
        sourcePath: String? = null
    ): File {
        val cacheDir = getNativeCacheDirectory(context)
        val ext = if (fileName.lowercase().endsWith(".milk2")) ".milk2" else ".milk"
        val keySource = sourcePath?.takeIf { it.isNotBlank() } ?: text
        val finalName = "${cacheKey(keySource)}$ext"
        val file = File(cacheDir, finalName)
        val tmpFile = File(cacheDir, "$finalName.tmp")
        try {
            tmpFile.writeText(text, Charsets.UTF_8)
            if (!tmpFile.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
                tmpFile.delete()
            }
            Log.d(TAG, "Cached preset file for native projectM: ${file.absolutePath}")
        } catch (e: Throwable) {
            runCatching { tmpFile.delete() }
            Log.e(TAG, "Failed writing cache preset file: ${e.message}", e)
        }
        return file
    }

    /**
     * Get presets directory - users can drop .milk files here
     */
    fun getPresetsDirectory(context: Context): File {
        return File(getRootDirectory(context), PRESETS_DIR).apply {
            if (!exists()) {
                mkdirs()
                Log.d(TAG, "Created presets directory: $absolutePath")
            }
        }
    }

    /**
     * Get all possible directories where Milkdrop presets might be stored.
     * Checks internal storage, external files, and legacy paths.
     */
    fun getAllPresetDirectories(context: Context): List<File> {
        val dirs = LinkedHashSet<File>()
        
        // 1. Primary presets directory
        dirs.add(getPresetsDirectory(context))
        
        // 2. Guaranteed internal storage presets directory
        dirs.add(getInternalPresetsDirectory(context))
        dirs.add(File(context.filesDir, "Milkdrop/presets"))
        dirs.add(File(context.filesDir, "presets"))
        
        // 3. App external directories if available
        try {
            context.getExternalFilesDir(null)?.let { extRoot ->
                dirs.add(File(extRoot, "MilkdropPresets/presets"))
                dirs.add(File(extRoot, "Milkdrop/presets"))
                dirs.add(File(extRoot, "presets"))
            }
        } catch (e: Throwable) {
            Log.w(TAG, "External files dir lookup notice: ${e.message}")
        }

        return dirs.filter { it.exists() || it.mkdirs() }
    }
    
    /**
     * Get textures directory - place .png, .jpg, .bmp textures here
     */
    fun getTexturesDirectory(context: Context): File {
        return File(getRootDirectory(context), TEXTURES_DIR).apply {
            if (!exists()) {
                mkdirs()
                Log.d(TAG, "Created textures directory: $absolutePath")
            }
        }
    }

    /**
     * Internal imported textures directory (always readable by native projectM without SAF/external quirks)
     */
    fun getImportedTexturesDirectory(context: Context): File =
        File(File(context.filesDir, "MilkdropPresets"), TEXTURES_DIR).apply { mkdirs() }

    /**
     * Internal directory where bundled asset textures are unpacked once per app update.
     */
    fun getBuiltinTexturesDirectory(context: Context): File =
        File(context.filesDir, "milkdrop_textures_builtin").apply { mkdirs() }

    /**
     * Ordered texture search paths passed to projectm_set_texture_search_paths.
     * Order matters: user-imported textures win over bundled ones.
     */
    fun getTextureSearchPaths(context: Context): List<String> = listOf(
        getImportedTexturesDirectory(context),
        getTexturesDirectory(context),
        getBuiltinTexturesDirectory(context)
    ).filter { it.isDirectory }.map { it.absolutePath }.distinct()
    
    /**
     * Get equations directory - place .equation files here
     */
    fun getEquationsDirectory(context: Context): File {
        return File(getRootDirectory(context), EQUATIONS_DIR).apply {
            if (!exists()) {
                mkdirs()
                Log.d(TAG, "Created equations directory: $absolutePath")
            }
        }
    }
    
    /**
     * Get shapes directory - place custom shape files here
     */
    fun getShapesDirectory(context: Context): File {
        return File(getRootDirectory(context), SHAPES_DIR).apply {
            if (!exists()) {
                mkdirs()
                Log.d(TAG, "Created shapes directory: $absolutePath")
            }
        }
    }
    
    /**
     * Get cache directory for processed presets
     */
    fun getCacheDirectory(context: Context): File {
        return File(getRootDirectory(context), CACHE_DIR).apply {
            if (!exists()) {
                mkdirs()
            }
        }
    }
    
    /**
     * Initialize all directories and create README files
     */
    fun initializeDirectoryStructure(context: Context) {
        try {
            val root = getRootDirectory(context)
            val presets = getPresetsDirectory(context)
            val textures = getTexturesDirectory(context)
            val equations = getEquationsDirectory(context)
            val shapes = getShapesDirectory(context)
            
            createReadmeFile(presets, "PRESETS_README.txt", getPresetsReadmeContent())
            createReadmeFile(textures, "TEXTURES_README.txt", getTexturesReadmeContent())
            createReadmeFile(equations, "EQUATIONS_README.txt", getEquationsReadmeContent())
            createReadmeFile(shapes, "SHAPES_README.txt", getShapesReadmeContent())
            
            Log.d(TAG, "Initialized MilkDrop directory structure at: ${root.absolutePath}")
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to initialize directory structure: ${e.message}")
        }
    }
    
    private fun createReadmeFile(directory: File, fileName: String, content: String) {
        try {
            val readmeFile = File(directory, fileName)
            if (!readmeFile.exists()) {
                readmeFile.writeText(content)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to create README: ${e.message}")
        }
    }
    
    private fun getPresetsReadmeContent(): String {
        return """
            AUVELIS MILKDROP PRESETS
            =======================
            
            STEP-BY-STEP SETUP:
            
            1. FIND THIS FOLDER:
               - Open your file manager
               - Navigate to: Music/Auvelis/Milkdrop/presets
               - If you can't find it, open Auvelis and try the visualizer once
               
            2. GET PRESET FILES:
               - Download .milk preset files from:
                 https://milkdrop.projectm.sourceforge.net/
                 https://www.milkdrop.nl/ (community presets)
               - Or search: "MilkDrop preset pack download"
               
            3. COPY PRESETS HERE:
               - Drag & drop .milk files into this folder
               - Can be in subfolders (e.g., presets/Psychedelic/)
               - No special naming required
               
            4. ADD TEXTURES (IF NEEDED):
               - Some presets need texture files (.png, .jpg)
               - Copy those to: ../textures/
               - The preset will find them automatically
               
            5. LOAD IN AUVELIS:
               - Open Auvelis app
               - Go to Visualizer settings
               - Tap "Custom" tab
               - Tap "Refresh Presets" button
               - Select your preset and enjoy!
               
            TROUBLESHOOTING:
            
            ❌ "No presets found"
               → Check folder path shown in "Show Paths"
               → Verify .milk files are actually in the presets folder
               → Try "Refresh" button
               → Restart the app
               
            ❌ Presets don't show up
               → Check file permissions
               → Make sure files have .milk extension (not .txt!)
               → Files may have load errors - check "Show Paths"
               
            ❌ Presets crash the app
               → Some complex presets may not be fully supported
               → The app will use a fallback rendering
               → Remove problematic preset files
               
            ✓ TIPS:
               - Start with 10-20 presets to test
               - Complex expressions may render with fallback
               - Textures must be in ../textures/ folder
               - File names with special chars might cause issues
               - Organize into subfolders for easier management
        """.trimIndent()
    }
    
    private fun getTexturesReadmeContent(): String {
        return """
            AUVELIS MILKDROP TEXTURES
            ==========================
            
            This folder contains texture files used by presets (.png, .jpg, .bmp, .webp).
        """.trimIndent()
    }
    
    private fun getEquationsReadmeContent(): String {
        return """
            AUVELIS MILKDROP EQUATIONS
            ==========================
            
            This folder contains custom equation files (.equation).
        """.trimIndent()
    }
    
    private fun getShapesReadmeContent(): String {
        return """
            AUVELIS MILKDROP SHAPES
            =======================
            
            This folder contains custom shape definitions.
        """.trimIndent()
    }
}
