package com.anuj.obsidian.ui.visualizer

import android.app.ActivityManager
import android.content.Context
import android.opengl.EGL14
import android.opengl.GLSurfaceView
import android.util.Log
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import javax.microedition.khronos.egl.EGLDisplay

fun selectGlesVersionFromReq(reqGlEsVersion: Int): Int =
    if (reqGlEsVersion >= 0x00030000) 3 else 2

fun buildPreferredGlesVersions(preferredVersion: Int): IntArray =
    if (preferredVersion >= 3) intArrayOf(3, 2) else intArrayOf(2)

/**
 * Queries supported OpenGL ES major version (2 or 3) safely across emulators, legacy GPUs,
 * and modern flagship chipsets.
 */
fun detectSupportedGlesVersion(context: Context): Int {
    val am = runCatching {
        context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    }.getOrNull()
    val reqVersion = runCatching { am?.deviceConfigurationInfo?.reqGlEsVersion ?: 0 }.getOrDefault(0)
    return selectGlesVersionFromReq(reqVersion)
}

/**
 * Defensive EGLConfigChooser that cascades through compatible RGBA8888, RGB565, and any
 * hardware-renderable config instead of throwing "No config chosen" inside GLThread.
 */
class ResilientEglConfigChooser(
    private val tag: String = "ResilientEglConfig"
) : GLSurfaceView.EGLConfigChooser {

    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        val candidateSpecs = buildResilientEglAttributeSpecs()

        val numConfig = IntArray(1)
        for (spec in candidateSpecs) {
            if (egl.eglChooseConfig(display, spec, null, 0, numConfig) && numConfig[0] > 0) {
                val count = numConfig[0].coerceAtMost(32)
                val configs = arrayOfNulls<EGLConfig>(count)
                if (egl.eglChooseConfig(display, spec, configs, count, numConfig)) {
                    val picked = pickBestConfig(egl, display, configs, count)
                    if (picked != null) {
                        runCatching { egl.eglGetError() }
                        return picked
                    }
                }
            }
        }

        // Last resort: enumerate all configs and select the first valid window-capable config
        if (egl.eglGetConfigs(display, null, 0, numConfig) && numConfig[0] > 0) {
            val count = numConfig[0].coerceAtMost(64)
            val allConfigs = arrayOfNulls<EGLConfig>(count)
            if (egl.eglGetConfigs(display, allConfigs, count, numConfig)) {
                val picked = pickBestConfig(egl, display, allConfigs, count)
                    ?: allConfigs.firstOrNull { it != null }
                if (picked != null) {
                    runCatching { egl.eglGetError() }
                    Log.w(tag, "Selected fallback enumerated EGLConfig for legacy GPU compatibility")
                    return picked
                }
            }
        }

        throw IllegalStateException("No valid EGLConfig available on device")
    }

    private fun pickBestConfig(
        egl: EGL10,
        display: EGLDisplay,
        configs: Array<EGLConfig?>,
        count: Int
    ): EGLConfig? {
        val value = IntArray(1)
        var bestFallback: EGLConfig? = null
        for (i in 0 until count) {
            val cfg = configs[i] ?: continue
            val surfaceType = if (egl.eglGetConfigAttrib(display, cfg, EGL10.EGL_SURFACE_TYPE, value)) value[0] else 0
            if ((surfaceType and EGL10.EGL_WINDOW_BIT) == 0) continue

            if (bestFallback == null) bestFallback = cfg
            val r = if (egl.eglGetConfigAttrib(display, cfg, EGL10.EGL_RED_SIZE, value)) value[0] else 0
            val g = if (egl.eglGetConfigAttrib(display, cfg, EGL10.EGL_GREEN_SIZE, value)) value[0] else 0
            val b = if (egl.eglGetConfigAttrib(display, cfg, EGL10.EGL_BLUE_SIZE, value)) value[0] else 0
            val a = if (egl.eglGetConfigAttrib(display, cfg, EGL10.EGL_ALPHA_SIZE, value)) value[0] else 0
            if (r == 8 && g == 8 && b == 8 && a == 8) {
                return cfg
            }
        }
        return bestFallback
    }

    companion object {
        private const val EGL_OPENGL_ES2_BIT = 4

        fun buildResilientEglAttributeSpecs(): List<IntArray> = listOf(
            // Preferred RGBA8888 with OpenGL ES 2+ renderable bit, zero depth/stencil for fullscreen shaders
            intArrayOf(
                EGL10.EGL_RED_SIZE, 8,
                EGL10.EGL_GREEN_SIZE, 8,
                EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_ALPHA_SIZE, 8,
                EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL10.EGL_NONE
            ),
            // RGBA8888 with 16-bit depth for GPUs requiring a depth attachment
            intArrayOf(
                EGL10.EGL_RED_SIZE, 8,
                EGL10.EGL_GREEN_SIZE, 8,
                EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_ALPHA_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, 16,
                EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL10.EGL_NONE
            ),
            // Low-RAM / legacy RGB565 ES2 fallback
            intArrayOf(
                EGL10.EGL_RED_SIZE, 5,
                EGL10.EGL_GREEN_SIZE, 6,
                EGL10.EGL_BLUE_SIZE, 5,
                EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL10.EGL_NONE
            ),
            // Minimal surface spec (let driver pick best default)
            intArrayOf(
                EGL10.EGL_SURFACE_TYPE, EGL10.EGL_WINDOW_BIT,
                EGL10.EGL_NONE
            )
        )
    }
}

/**
 * Resilient EGLContextFactory that tries the requested GLES major version (3 -> 2) cleanly,
 * clears stale EGL error flags before each attempt, and invokes [onContextCreationFailed]
 * when drivers fail to allocate a context.
 */
class ResilientEglContextFactory(
    private val preferredVersion: Int = 3,
    private val tag: String = "ResilientEglContext",
    private val onContextCreationFailed: (() -> Unit)? = null
) : GLSurfaceView.EGLContextFactory {

    override fun createContext(egl: EGL10, display: EGLDisplay, eglConfig: EGLConfig): EGLContext {
        val versionsToTry = buildPreferredGlesVersions(preferredVersion)
        for (ver in versionsToTry) {
            runCatching { egl.eglGetError() } // Drain any prior EGL errors
            val attribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, ver, EGL10.EGL_NONE)
            val ctx = runCatching {
                egl.eglCreateContext(display, eglConfig, EGL10.EGL_NO_CONTEXT, attribs)
            }.getOrNull()
            if (ctx != null && ctx != EGL10.EGL_NO_CONTEXT) {
                runCatching { egl.eglGetError() }
                return ctx
            }
            val err = runCatching { egl.eglGetError() }.getOrDefault(EGL10.EGL_SUCCESS)
            Log.w(tag, "EGL ES$ver context creation returned NO_CONTEXT (err=0x${Integer.toHexString(err)}); retrying fallback")
        }

        // Final fallback: default unversioned attribute list
        runCatching { egl.eglGetError() }
        val fallbackCtx = runCatching {
            egl.eglCreateContext(display, eglConfig, EGL10.EGL_NO_CONTEXT, intArrayOf(EGL10.EGL_NONE))
        }.getOrNull()
        if (fallbackCtx != null && fallbackCtx != EGL10.EGL_NO_CONTEXT) {
            runCatching { egl.eglGetError() }
            return fallbackCtx
        }

        Log.e(tag, "All GLES context creation attempts failed; triggering fallback renderer")
        onContextCreationFailed?.invoke()
        return EGL10.EGL_NO_CONTEXT
    }

    override fun destroyContext(egl: EGL10, display: EGLDisplay, context: EGLContext) {
        if (context == EGL10.EGL_NO_CONTEXT) return
        runCatching {
            if (!egl.eglDestroyContext(display, context)) {
                Log.w(tag, "eglDestroyContext failed: 0x${Integer.toHexString(egl.eglGetError())}")
            }
        }
    }
}

/**
 * Defensive EGLWindowSurfaceFactory that catches native window / surface races during rapid
 * composition or orientation transitions instead of crashing the GLThread.
 */
class ResilientEglWindowSurfaceFactory(
    private val tag: String = "ResilientEglSurface",
    private val onSurfaceCreationFailed: (() -> Unit)? = null
) : GLSurfaceView.EGLWindowSurfaceFactory {

    override fun createWindowSurface(
        egl: EGL10,
        display: EGLDisplay,
        config: EGLConfig,
        nativeWindow: Any?
    ): javax.microedition.khronos.egl.EGLSurface {
        if (nativeWindow == null) {
            onSurfaceCreationFailed?.invoke()
            return EGL10.EGL_NO_SURFACE
        }
        runCatching { egl.eglGetError() }
        val surface = try {
            egl.eglCreateWindowSurface(display, config, nativeWindow, null)
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is LinkageError) throw t
            Log.w(tag, "eglCreateWindowSurface exception: ${t.message}")
            null
        }
        if (surface != null && surface != EGL10.EGL_NO_SURFACE) {
            runCatching { egl.eglGetError() }
            return surface
        }
        Log.w(tag, "eglCreateWindowSurface returned EGL_NO_SURFACE; triggering fallback")
        onSurfaceCreationFailed?.invoke()
        return EGL10.EGL_NO_SURFACE
    }

    override fun destroySurface(
        egl: EGL10,
        display: EGLDisplay,
        surface: javax.microedition.khronos.egl.EGLSurface?
    ) {
        if (surface == null || surface == EGL10.EGL_NO_SURFACE) return
        runCatching {
            egl.eglDestroySurface(display, surface)
        }
    }
}
