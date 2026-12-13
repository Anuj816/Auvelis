package com.anuj.obsidian.ui.visualizer

import android.opengl.GLES20
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.Random
import kotlin.math.max

internal data class MilkdropGpuMeshBuffers(
    val vertexPosBuffer: FloatBuffer,
    val vertexTexCoordBuffer: FloatBuffer,
    val meshIndexBuffer: ShortBuffer
)

internal data class MilkdropQuadBuffers(
    val quadPosBuffer: FloatBuffer,
    val quadTexCoordBuffer: FloatBuffer
)

internal data class MilkdropSharedShaders(
    val defaultMeshWarpProgram: Int,
    val defaultCompositeProgram: Int,
    val blurProgram: Int,
    val blendProgram: Int,
    val shapeWaveProgram: Int,
    val blurDisabledByLegacyHardware: Boolean
)

/**
 * OpenGL ES geometry buffer allocation, noise texture setup, blur FBO setup/teardown,
 * shared shader compilation, and register-to-state sync utilities extracted from [MilkdropGpuRenderer].
 */
internal object MilkdropGpuSetupAndSyncHelper {
    private const val TAG = "MilkdropGpuRenderer"
    private const val FLOAT_SIZE = 4
    private const val SHORT_SIZE = 2

    fun setupMeshBuffers(meshGridX: Int, meshGridY: Int): MilkdropGpuMeshBuffers {
        val numVertices = (meshGridX + 1) * (meshGridY + 1)
        val numIndices = meshGridX * meshGridY * 6
        val positions = FloatArray(numVertices * 2)
        val texCoords = FloatArray(numVertices * 2)
        val indices = ShortArray(numIndices)

        var vIdx = 0
        for (y in 0..meshGridY) {
            val v = y.toFloat() / meshGridY.toFloat()
            val posY = 1.0f - v * 2.0f

            for (x in 0..meshGridX) {
                val u = x.toFloat() / meshGridX.toFloat()
                val posX = u * 2.0f - 1.0f

                positions[vIdx * 2] = posX
                positions[vIdx * 2 + 1] = posY

                texCoords[vIdx * 2] = u
                texCoords[vIdx * 2 + 1] = v
                vIdx++
            }
        }

        var iIdx = 0
        val rowStride = meshGridX + 1
        for (y in 0 until meshGridY) {
            for (x in 0 until meshGridX) {
                val topLeft = (y * rowStride + x).toShort()
                val topRight = (y * rowStride + x + 1).toShort()
                val bottomLeft = ((y + 1) * rowStride + x).toShort()
                val bottomRight = ((y + 1) * rowStride + x + 1).toShort()

                indices[iIdx++] = topLeft
                indices[iIdx++] = bottomLeft
                indices[iIdx++] = topRight

                indices[iIdx++] = topRight
                indices[iIdx++] = bottomLeft
                indices[iIdx++] = bottomRight
            }
        }

        val vertexPosBuffer = ByteBuffer.allocateDirect(positions.size * FLOAT_SIZE)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(positions)
                position(0)
            }

        val vertexTexCoordBuffer = ByteBuffer.allocateDirect(texCoords.size * FLOAT_SIZE)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(texCoords)
                position(0)
            }

        val meshIndexBuffer = ByteBuffer.allocateDirect(indices.size * SHORT_SIZE)
            .order(ByteOrder.nativeOrder()).asShortBuffer().apply {
                put(indices)
                position(0)
            }

        return MilkdropGpuMeshBuffers(vertexPosBuffer, vertexTexCoordBuffer, meshIndexBuffer)
    }

    fun setupQuadBuffers(): MilkdropQuadBuffers {
        val quadPositions = floatArrayOf(
            -1.0f, -1.0f,
             1.0f, -1.0f,
            -1.0f,  1.0f,
             1.0f,  1.0f
        )
        val quadTexCoords = floatArrayOf(
            0.0f, 0.0f,
            1.0f, 0.0f,
            0.0f, 1.0f,
            1.0f, 1.0f
        )

        val quadPosBuffer = ByteBuffer.allocateDirect(quadPositions.size * FLOAT_SIZE)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(quadPositions)
                position(0)
            }

        val quadTexCoordBuffer = ByteBuffer.allocateDirect(quadTexCoords.size * FLOAT_SIZE)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(quadTexCoords)
                position(0)
            }

        return MilkdropQuadBuffers(quadPosBuffer, quadTexCoordBuffer)
    }

    fun allocateFloatBuffer(floatsCount: Int): FloatBuffer =
        ByteBuffer.allocateDirect(floatsCount * FLOAT_SIZE)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()

    fun setupSharedFramebuffers(
        blurFboIds: IntArray,
        blurTexIds: IntArray,
        fboWidth: Int,
        fboHeight: Int
    ): Boolean {
        GLES20.glGenFramebuffers(3, blurFboIds, 0)
        GLES20.glGenTextures(3, blurTexIds, 0)

        var allComplete = true
        for (b in 0..2) {
            val scale = 1 shl (b + 1)
            val bw = max(fboWidth / scale, 16)
            val bh = max(fboHeight / scale, 16)

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, blurFboIds[b])
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blurTexIds[b])
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                bw, bh, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
            )
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, blurTexIds[b], 0
            )
            val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
            if (status != GLES20.GL_FRAMEBUFFER_COMPLETE || blurFboIds[b] == 0 || blurTexIds[b] == 0) {
                Log.w(TAG, "Shared blur FBO $b incomplete (status=$status); disabling blur passes")
                allComplete = false
                break
            }
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        }

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (!allComplete) {
            releaseSharedFramebuffers(blurFboIds, blurTexIds)
        }
        return allComplete
    }

    fun releaseSharedFramebuffers(blurFboIds: IntArray, blurTexIds: IntArray) {
        if (blurFboIds[0] != 0) {
            GLES20.glDeleteFramebuffers(3, blurFboIds, 0)
            GLES20.glDeleteTextures(3, blurTexIds, 0)
            blurFboIds[0] = 0
            blurFboIds[1] = 0
            blurFboIds[2] = 0
            blurTexIds[0] = 0
            blurTexIds[1] = 0
            blurTexIds[2] = 0
        }
    }

    fun setupShaders(): MilkdropSharedShaders {
        var defaultMeshWarpProgram = MilkdropShaderCompiler.createProgram(
            MilkdropShaderCompiler.VERTEX_SHADER_QUAD,
            MilkdropShaderCompiler.FRAGMENT_SHADER_WARP_DEFAULT
        )
        if (defaultMeshWarpProgram == 0) {
            defaultMeshWarpProgram = MilkdropShaderCompiler.createProgram(
                MilkdropShaderCompiler.VERTEX_SHADER_QUAD,
                MilkdropShaderCompiler.FRAGMENT_SHADER_MINIMAL_PASSTHROUGH
            )
        }

        var defaultCompositeProgram = MilkdropShaderCompiler.createProgram(
            MilkdropShaderCompiler.VERTEX_SHADER_QUAD,
            MilkdropShaderCompiler.FRAGMENT_SHADER_COMP_DEFAULT
        )
        if (defaultCompositeProgram == 0) {
            defaultCompositeProgram = MilkdropShaderCompiler.createProgram(
                MilkdropShaderCompiler.VERTEX_SHADER_QUAD,
                MilkdropShaderCompiler.FRAGMENT_SHADER_MINIMAL_PASSTHROUGH
            )
        }

        val blurProgram = MilkdropShaderCompiler.createProgram(
            MilkdropShaderCompiler.VERTEX_SHADER_QUAD,
            MilkdropShaderCompiler.FRAGMENT_SHADER_BLUR
        )
        val blurDisabled = (blurProgram == 0)

        val blendProgram = MilkdropShaderCompiler.createProgram(
            MilkdropShaderCompiler.VERTEX_SHADER_QUAD,
            MilkdropShaderCompiler.FRAGMENT_SHADER_BLEND
        )

        val shapeWaveVs = """
            attribute vec4 aPosition;
            uniform mat4 uMatrix;
            void main() {
                gl_Position = aPosition;
            }
        """
        val shapeWaveFs = """
            precision mediump float;
            uniform vec4 uColor;
            void main() {
                gl_FragColor = uColor;
            }
        """
        val shapeWaveProgram = MilkdropShaderCompiler.createProgram(shapeWaveVs, shapeWaveFs)

        return MilkdropSharedShaders(
            defaultMeshWarpProgram = defaultMeshWarpProgram,
            defaultCompositeProgram = defaultCompositeProgram,
            blurProgram = blurProgram,
            blendProgram = blendProgram,
            shapeWaveProgram = shapeWaveProgram,
            blurDisabledByLegacyHardware = blurDisabled
        )
    }

    fun setupNoiseTexture(): Int {
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        val texId = textures[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)

        val size = 128
        val noiseData = ByteBuffer.allocateDirect(size * size * 4)
        val rng = Random(0x4D494C4B)
        for (i in 0 until size * size) {
            val n = rng.nextInt(256).toByte()
            noiseData.put(n)
            noiseData.put(n)
            noiseData.put(n)
            noiseData.put(255.toByte())
        }
        noiseData.position(0)

        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
            size, size, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, noiseData
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT)
        return texId
    }

    fun resolvePresetSlot(runtime: MilkdropPresetRuntime, name: String): Int {
        val ir = runtime.presetIR
        return ir.perFrameProgram?.nameToSlotMap?.get(name)
            ?: ir.presetInitProgram?.nameToSlotMap?.get(name)
            ?: ir.perVertexProgram?.nameToSlotMap?.get(name)
            ?: -1
    }

    fun setVariableForRuntime(runtime: MilkdropPresetRuntime, registers: FloatArray, name: String, value: Float) {
        val slot = resolvePresetSlot(runtime, name)
        if (slot >= 0 && slot < registers.size) registers[slot] = if (value.isFinite()) value else 0f
    }

    fun getVariableForRuntime(runtime: MilkdropPresetRuntime, registers: FloatArray, name: String, defaultVal: Float): Float {
        val slot = resolvePresetSlot(runtime, name)
        val v = if (slot >= 0 && slot < registers.size) registers[slot] else defaultVal
        return if (v.isFinite()) v else defaultVal
    }

    fun syncStateFromRegistersForRuntime(runtime: MilkdropPresetRuntime, registers: FloatArray) {
        val runtimeState = runtime.runtimeState
        runtimeState.zoom = getVariableForRuntime(runtime, registers, "zoom", runtimeState.zoom).coerceIn(0.1f, 10f)
        runtimeState.zoomExp = getVariableForRuntime(runtime, registers, "zoomexp", runtimeState.zoomExp).coerceIn(0.01f, 100f)
        runtimeState.rot = getVariableForRuntime(runtime, registers, "rot", runtimeState.rot).coerceIn(-6.283185f, 6.283185f)
        runtimeState.warp = getVariableForRuntime(runtime, registers, "warp", runtimeState.warp).coerceIn(0f, 10f)
        runtimeState.warpAnimSpeed = getVariableForRuntime(runtime, registers, "warpanimspeed", runtimeState.warpAnimSpeed).coerceIn(0.01f, 20f)
        runtimeState.warpScale = getVariableForRuntime(runtime, registers, "warpscale", runtimeState.warpScale).coerceIn(0.01f, 20f)
        runtimeState.cx = getVariableForRuntime(runtime, registers, "cx", runtimeState.cx).coerceIn(-1f, 2f)
        runtimeState.cy = getVariableForRuntime(runtime, registers, "cy", runtimeState.cy).coerceIn(-1f, 2f)
        runtimeState.dx = getVariableForRuntime(runtime, registers, "dx", runtimeState.dx).coerceIn(-2f, 2f)
        runtimeState.dy = getVariableForRuntime(runtime, registers, "dy", runtimeState.dy).coerceIn(-2f, 2f)
        runtimeState.sx = getVariableForRuntime(runtime, registers, "sx", runtimeState.sx).coerceIn(0.1f, 10f)
        runtimeState.sy = getVariableForRuntime(runtime, registers, "sy", runtimeState.sy).coerceIn(0.1f, 10f)
        runtimeState.decay = getVariableForRuntime(runtime, registers, "decay", runtimeState.decay).coerceIn(0.5f, 1.0f)
    }
}
