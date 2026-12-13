package com.anuj.obsidian.ui.visualizer

import android.opengl.GLES20
import android.util.Log

/**
 * Encapsulates the entire, isolated execution state of a single MilkDrop preset.
 * This ensures independent Q-variable progression, T-variables, private megabuffers,
 * and compiled GLES shader programs for each active preset during rendering transitions.
 */
class MilkdropPresetRuntime(
    val presetIR: MilkPresetIR,
    val meshGridX: Int = 32,
    val meshGridY: Int = 24
) {
    companion object {
        private const val TAG = "MilkdropPresetRuntime"
    }

    // Preallocated vertex texture coordinate array for GC-stability
    val texCoords = FloatArray((meshGridX + 1) * (meshGridY + 1) * 2)

    // Isolated Variable Pools & Registers (sized to the maximum slot count across all stages + headroom)
    private val maxPresetSlots = maxOf(
        256,
        presetIR.presetInitProgram?.totalSlots ?: 0,
        presetIR.perFrameProgram?.totalSlots ?: 0,
        presetIR.perVertexProgram?.totalSlots ?: 0
    ) + 64
    val presetPool = PresetVariablePool(maxPresetSlots)
    val vertexPool = VertexVariablePool(maxOf(maxPresetSlots, (presetIR.perVertexProgram?.totalSlots ?: 256) + 64))
    val wavePools = Array(4) { i ->
        val wave = presetIR.customWaves.getOrNull(i)
        val slots = maxOf(
            256,
            wave?.initProgram?.totalSlots ?: 0,
            wave?.perFrameProgram?.totalSlots ?: 0,
            wave?.perPointProgram?.totalSlots ?: 0
        ) + 64
        WaveVariablePool(slots)
    }
    val shapePools = Array(4) { i ->
        val shape = presetIR.customShapes.getOrNull(i)
        val slots = maxOf(
            256,
            shape?.initProgram?.totalSlots ?: 0,
            shape?.perFrameProgram?.totalSlots ?: 0
        ) + 64
        ShapeVariablePool(slots)
    }

    // Isolated Memory buffer (megabuf)
    val presetMemory = MilkdropPresetMemory()

    // Isolated General runtime variables (decay, zoom, rot, etc.)
    val runtimeState = MilkRuntimeState()

    // Q-variable slot mapping caches (specific to this preset's IR variable names)
    var qSlotIndices = IntArray(32) { -1 }
    var tSlotIndices = IntArray(8) { -1 }

    // Isolated Compiled Shader Programs
    var meshWarpProgram: Int = 0
    var compositeProgram: Int = 0

    // Isolated Frame count & Timing track
    var frameCount: Long = 0L
    var startTimeMs: Long = System.currentTimeMillis()

    // Private Ping-Pong Framebuffers so old and new presets do not corrupt each other's feedback loops
    val fboIds = IntArray(2)
    val fboTexIds = IntArray(2)
    var currentFboIndex = 0
    @Volatile
    var hasValidFramebuffers = false
        private set

    init {
        val activeSlotMap = presetIR.perFrameProgram?.nameToSlotMap
            ?: presetIR.presetInitProgram?.nameToSlotMap
            ?: presetIR.perVertexProgram?.nameToSlotMap

        qSlotIndices = IntArray(32) { q ->
            activeSlotMap?.get("q${q + 1}") ?: -1
        }
        tSlotIndices = IntArray(8) { t ->
            activeSlotMap?.get("t${t + 1}") ?: -1
        }

        // Initialize variables and state to defaults
        presetPool.reset()
        presetMemory.reset()
        runtimeState.resetToDefaults(presetIR.staticParams)

        // Run Preset Init equations ONCE to set initial variables, Q variables, etc.
        presetIR.presetInitProgram?.let { initProg ->
            runCatching {
                MilkdropExpressionCompiler.executeProgram(initProg, presetPool.registers, presetMemory)
            }.onFailure { e ->
                Log.w(TAG, "Preset init equation warning in '${presetIR.metadata.name}': ${e.message}")
            }
        }

        // Snapshot base Q variables from preset init
        presetPool.snapshotBaseQ(qSlotIndices)

        // Reset per-instance wave and shape pools and run their init programs safely
        for (i in 0 until 4) {
            val wPool = wavePools[i]
            wPool.reset()
            presetIR.customWaves.getOrNull(i)?.initProgram?.let { wInit ->
                runCatching {
                    MilkdropExpressionCompiler.executeProgram(wInit, wPool.registers, presetMemory)
                }
            }
            val sPool = shapePools[i]
            sPool.reset()
            presetIR.customShapes.getOrNull(i)?.initProgram?.let { sInit ->
                runCatching {
                    MilkdropExpressionCompiler.executeProgram(sInit, sPool.registers, presetMemory)
                }
            }
        }
    }

    /**
     * Initializes the private GLES ping-pong framebuffers for this runtime.
     */
    fun setupFramebuffers(width: Int, height: Int) {
        releaseFramebuffers()

        GLES20.glGenFramebuffers(2, fboIds, 0)
        GLES20.glGenTextures(2, fboTexIds, 0)

        var allComplete = true
        for (i in 0..1) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexIds[i])
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                width, height, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
            )
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[i])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, fboTexIds[i], 0
            )

            val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
            if (status != GLES20.GL_FRAMEBUFFER_COMPLETE || fboIds[i] == 0 || fboTexIds[i] == 0) {
                Log.e(TAG, "Private FBO $i creation failed with status $status")
                allComplete = false
            } else {
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            }
        }
        hasValidFramebuffers = allComplete
        if (!allComplete) {
            releaseFramebuffers()
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    fun clearFramebuffers() {
        for (i in 0..1) {
            if (fboIds[i] != 0) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[i])
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            }
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    /**
     * Compiles the custom shaders for this runtime, cascading gracefully through
     * High-Performance Preset Shader -> Standard Default Shader -> Ultra-Minimal Passthrough
     * so older hardware never crashes or renders a broken pipeline when high-performance shaders fail.
     */
    fun compileShaders() {
        releaseShaders()

        presetIR.warpShader?.let { ws ->
            if (ws.isValid && ws.glslSource.isNotEmpty()) {
                meshWarpProgram = MilkdropShaderCompiler.createProgram(
                    MilkdropShaderCompiler.VERTEX_SHADER_QUAD,
                    ws.glslSource
                )
            }
        }
        if (meshWarpProgram == 0) {
            meshWarpProgram = MilkdropShaderCompiler.createProgram(
                MilkdropShaderCompiler.VERTEX_SHADER_QUAD,
                MilkdropShaderCompiler.FRAGMENT_SHADER_WARP_DEFAULT
            )
        }
        if (meshWarpProgram == 0) {
            meshWarpProgram = MilkdropShaderCompiler.createProgram(
                MilkdropShaderCompiler.VERTEX_SHADER_QUAD,
                MilkdropShaderCompiler.FRAGMENT_SHADER_MINIMAL_PASSTHROUGH
            )
        }

        presetIR.compositeShader?.let { cs ->
            if (cs.isValid && cs.glslSource.isNotEmpty()) {
                compositeProgram = MilkdropShaderCompiler.createProgram(
                    MilkdropShaderCompiler.VERTEX_SHADER_QUAD,
                    cs.glslSource
                )
            }
        }
        if (compositeProgram == 0) {
            compositeProgram = MilkdropShaderCompiler.createProgram(
                MilkdropShaderCompiler.VERTEX_SHADER_QUAD,
                MilkdropShaderCompiler.FRAGMENT_SHADER_COMP_DEFAULT
            )
        }
        if (compositeProgram == 0) {
            compositeProgram = MilkdropShaderCompiler.createProgram(
                MilkdropShaderCompiler.VERTEX_SHADER_QUAD,
                MilkdropShaderCompiler.FRAGMENT_SHADER_MINIMAL_PASSTHROUGH
            )
        }
    }

    fun releaseFramebuffers() {
        hasValidFramebuffers = false
        if (fboIds[0] != 0 || fboIds[1] != 0) {
            GLES20.glDeleteFramebuffers(2, fboIds, 0)
            GLES20.glDeleteTextures(2, fboTexIds, 0)
            fboIds[0] = 0
            fboIds[1] = 0
            fboTexIds[0] = 0
            fboTexIds[1] = 0
        }
    }

    fun releaseShaders() {
        if (meshWarpProgram != 0) {
            GLES20.glDeleteProgram(meshWarpProgram)
            meshWarpProgram = 0
        }
        if (compositeProgram != 0) {
            GLES20.glDeleteProgram(compositeProgram)
            compositeProgram = 0
        }
    }

    fun release() {
        releaseFramebuffers()
        releaseShaders()
    }
}
