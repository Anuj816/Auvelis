#include <jni.h>
#include <GLES3/gl3.h>
#include <EGL/egl.h>
#include <android/log.h>
#include <cstring>
#include <cmath>
#include <string>
#include <mutex>
#include <atomic>
#include <exception>
#include <algorithm>
#include <vector>

#include "projectM-4/projectM.h"

#define LOG_TAG "ObsidianProjectM"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static std::atomic<projectm_handle> pm_instance{nullptr};
static EGLContext g_owner_context = EGL_NO_CONTEXT;
static EGLSurface g_last_checked_surface = EGL_NO_SURFACE;
static int g_window_width = 128;
static int g_window_height = 128;
static int g_max_gl_dim = 0;
static float g_last_beat_sensitivity = 1.0f;
static int g_mesh_width = 32;
static int g_mesh_height = 24;
static double g_soft_cut_duration = 3.0;
static std::string g_last_preset_path;
static std::string g_last_preset_data;
static std::string g_last_preset_error;
// Reserved strictly for lifecycle and OpenGL operations (init, resize, render, loadPreset, destroy)
static std::mutex g_pm_mutex;
// Dedicated mutex for real-time PCM ingestion so audio threads never block on 60 FPS GPU draw calls
static std::mutex g_pcm_mutex;
static std::atomic<bool> last_preset_switch_failed{false};
static std::atomic<bool> g_pending_destroy{false};
static int g_consecutive_render_errors = 0;
static uint32_t g_render_frame_counter = 0;
// Static PCM ingestion scratch buffers exclusively guarded by g_pcm_mutex so the real-time
// ExoPlayer audio thread never allocates 16 KB on its stack per buffer callback.
static constexpr jsize kPcmChunkFloats = 2048;
static jfloat g_pcm_stack_samples[kPcmChunkFloats];
static jfloat g_pcm_stereo_downmix[kPcmChunkFloats];
// Guarded by g_pm_mutex. Re-applied whenever the projectM instance is recreated.
static std::vector<std::string> g_texture_paths;

static void apply_texture_paths_locked(projectm_handle inst) {
    if (!inst) return;
    std::vector<const char*> ptrs;
    ptrs.reserve(g_texture_paths.size());
    for (const auto& s : g_texture_paths) ptrs.push_back(s.c_str());
    try {
        // Forward even an empty list: that is how a removed texture folder gets cleared.
        projectm_set_texture_search_paths(inst, ptrs.empty() ? nullptr : ptrs.data(), ptrs.size());
    } catch (...) {
        LOGW("projectm_set_texture_search_paths threw");
    }
}

// Lightweight, zero-MRT, zero-blur, zero-3D-texture MilkDrop preset guaranteed to compile on legacy mobile GPUs
static const char* kHardwareFallbackPreset =
    "MILKDROP_PRESET_VERSION=201\n"
    "PSVERSION=2\n"
    "PSVERSION_WARP=2\n"
    "PSVERSION_COMP=2\n"
    "[preset00]\n"
    "fRating=5.000\n"
    "fGammaAdj=1.980\n"
    "fDecay=0.965\n"
    "fVideoEchoZoom=1.007\n"
    "fVideoEchoAlpha=0.500\n"
    "nVideoEchoOrientation=1\n"
    "nWaveMode=7\n"
    "bAdditiveWaves=1\n"
    "bWaveDots=0\n"
    "bWaveThick=1\n"
    "fWaveAlpha=0.850\n"
    "fWaveScale=1.150\n"
    "fWaveSmoothing=0.600\n"
    "fZoom=1.015\n"
    "fRot=0.010\n"
    "fWarpAmount=0.120\n"
    "per_frame_1=wave_r = 0.5 + 0.35*sin(time*1.1 + bass*0.4);\n"
    "per_frame_2=wave_g = 0.5 + 0.35*sin(time*0.8 + mid*0.4 + 2.1);\n"
    "per_frame_3=wave_b = 0.5 + 0.35*sin(time*1.4 + treb*0.4 + 4.2);\n"
    "per_frame_4=rot = 0.015*sin(time*0.45);\n"
    "per_frame_5=zoom = 1.01 + 0.02*min(bass_att, 1.5);\n";

static std::string sanitize_jni_utf8(const std::string& input, size_t max_len = 1024) {
    std::string out;
    out.reserve(std::min(input.size(), max_len));
    for (size_t i = 0; i < input.size() && out.size() < max_len; ++i) {
        const unsigned char c = static_cast<unsigned char>(input[i]);
        // Keep printable ASCII + safe whitespace; replace NUL/control/high bytes
        // to guarantee valid JNI Modified-UTF-8 (never aborts ART NewStringUTF).
        if (c == '\n' || c == '\r' || c == '\t') {
            out.push_back(' ');
        } else if (c >= 0x20 && c <= 0x7E) {
            out.push_back(static_cast<char>(c));
        } else {
            out.push_back('?');
        }
    }
    return out;
}

static void on_preset_switch_failed(const char* preset_filename, const char* message, void* /*user_data*/) {
    last_preset_switch_failed.store(true, std::memory_order_release);
    std::string prefix = preset_filename ? preset_filename : "(in-memory)";
    std::string detail = message ? message : "unknown preset parse/shader error";
    g_last_preset_error = sanitize_jni_utf8(prefix + ": " + detail);
    LOGW("ProjectM preset switch failed for '%s': %s", prefix.c_str(), detail.c_str());
}

static void clear_gl_errors() {
    int max_iters = 16;
    while (max_iters-- > 0 && glGetError() != GL_NO_ERROR) {}
}

static inline float sanitize_pcm_sample(float v) {
    return std::isfinite(v) ? std::clamp(v, -1.0f, 1.0f) : 0.0f;
}

static bool is_gles3_context_ready(EGLContext current_ctx) {
    EGLDisplay dpy = eglGetCurrentDisplay();
    if (dpy != EGL_NO_DISPLAY) {
        EGLint client_ver = 0;
        if (eglQueryContext(dpy, current_ctx, EGL_CONTEXT_CLIENT_VERSION, &client_ver) == EGL_TRUE && client_ver >= 1) {
            if (client_ver < 3) {
                LOGW("Active EGLContext is ES %d (< 3.0); projectM requires ES 3.0+. Delegating to fallback.", client_ver);
                return false;
            }
            return true;
        }
    }
    const char* gl_ver = reinterpret_cast<const char*>(glGetString(GL_VERSION));
    if (!gl_ver) {
        return false;
    }
    if (std::strstr(gl_ver, "OpenGL ES 3.") != nullptr || std::strstr(gl_ver, "OpenGL ES 4.") != nullptr) {
        return true;
    }
    LOGW("GL_VERSION '%s' is below OpenGL ES 3.0; projectM requires ES 3.0+. Delegating to fallback.", gl_ver);
    return false;
}

static void destroy_instance_locked(bool allow_cross_context_reclaim = false) {
    projectm_handle old_instance = nullptr;
    {
        std::lock_guard<std::mutex> pcm_lock(g_pcm_mutex);
        old_instance = pm_instance.exchange(nullptr, std::memory_order_acq_rel);
    }
    if (old_instance != nullptr) {
        EGLContext current_ctx = eglGetCurrentContext();
        EGLSurface current_surf = eglGetCurrentSurface(EGL_DRAW);
        if (current_ctx != EGL_NO_CONTEXT && current_surf != EGL_NO_SURFACE &&
            (g_owner_context == EGL_NO_CONTEXT || current_ctx == g_owner_context || allow_cross_context_reclaim)) {
            clear_gl_errors();
            try {
                projectm_destroy(old_instance);
            } catch (const std::exception& e) {
                LOGW("Exception while destroying previous projectM instance: %s", e.what());
            } catch (...) {
                LOGW("Unknown exception while destroying previous projectM instance");
            }
            clear_gl_errors();
        } else {
            LOGW("Skipping projectm_destroy outside owner EGLContext (owner=%p, current=%p) to avoid cross-context GL deletion",
                 g_owner_context, current_ctx);
        }
    }
    g_owner_context = EGL_NO_CONTEXT;
    g_last_checked_surface = EGL_NO_SURFACE;
    g_max_gl_dim = 0;
    g_last_preset_path.clear();
    g_last_preset_data.clear();
}

static int query_max_gl_dim_locked() {
    if (g_max_gl_dim >= 2048) {
        return g_max_gl_dim;
    }
    GLint max_tex = 4096;
    GLint max_vp[2] = {4096, 4096};
    glGetIntegerv(GL_MAX_TEXTURE_SIZE, &max_tex);
    glGetIntegerv(GL_MAX_VIEWPORT_DIMS, max_vp);
    clear_gl_errors();
    const int hw_max = std::min({static_cast<int>(max_tex), static_cast<int>(max_vp[0]), static_cast<int>(max_vp[1]), 4096});
    g_max_gl_dim = std::max(hw_max, 2048);
    return g_max_gl_dim;
}

static void resolve_surface_dimensions_locked(int requested_w, int requested_h, int& out_w, int& out_h) {
    int resolved_w = requested_w;
    int resolved_h = requested_h;
    EGLDisplay dpy = eglGetCurrentDisplay();
    EGLSurface surf = eglGetCurrentSurface(EGL_DRAW);
    if (dpy != EGL_NO_DISPLAY && surf != EGL_NO_SURFACE) {
        EGLint surf_w = 0;
        EGLint surf_h = 0;
        if (eglQuerySurface(dpy, surf, EGL_WIDTH, &surf_w) == EGL_TRUE &&
            eglQuerySurface(dpy, surf, EGL_HEIGHT, &surf_h) == EGL_TRUE &&
            surf_w >= 64 && surf_h >= 64) {
            resolved_w = static_cast<int>(surf_w);
            resolved_h = static_cast<int>(surf_h);
        }
    }
    const int max_dim = query_max_gl_dim_locked();
    out_w = std::clamp(resolved_w, 64, max_dim);
    out_h = std::clamp(resolved_h, 64, max_dim);
}

static bool create_or_recreate_instance_locked(int width, int height) {
    EGLContext current_ctx = eglGetCurrentContext();
    if (current_ctx == EGL_NO_CONTEXT) {
        LOGW("create_or_recreate_instance_locked called without an active EGLContext");
        return false;
    }

    EGLSurface current_surf = eglGetCurrentSurface(EGL_DRAW);
    if (current_surf == EGL_NO_SURFACE) {
        LOGW("create_or_recreate_instance_locked called without an active EGL_DRAW surface");
        return false;
    }

    if (pm_instance.load(std::memory_order_acquire) != nullptr) {
        if (g_owner_context != EGL_NO_CONTEXT && g_owner_context != current_ctx) {
            LOGW("Replacing projectM instance across EGLContext change (%p -> %p)",
                 g_owner_context, current_ctx);
        }
        destroy_instance_locked(true);
    }
    g_pending_destroy.store(false, std::memory_order_release);

    if (!is_gles3_context_ready(current_ctx)) {
        return false;
    }

    clear_gl_errors();

    projectm_handle new_instance = nullptr;
    try {
        new_instance = projectm_create();
    } catch (const std::exception& e) {
        LOGE("projectm_create threw exception: %s", e.what());
        return false;
    } catch (...) {
        LOGE("projectm_create threw unknown exception");
        return false;
    }

    if (!new_instance) {
        LOGE("projectm_create returned nullptr");
        return false;
    }

    g_owner_context = current_ctx;
    g_last_checked_surface = current_surf;
    resolve_surface_dimensions_locked(width, height, g_window_width, g_window_height);

    projectm_set_window_size(new_instance, static_cast<size_t>(g_window_width), static_cast<size_t>(g_window_height));
    projectm_set_fps(new_instance, 60);
    // 32x24 default mesh (825 vertices) balances warp fidelity and mobile GPU efficiency
    projectm_set_mesh_size(new_instance, static_cast<size_t>(std::max(16, g_mesh_width)), static_cast<size_t>(std::max(12, g_mesh_height)));
    projectm_set_aspect_correction(new_instance, true);
    projectm_set_hard_cut_enabled(new_instance, false);
    projectm_set_soft_cut_duration(new_instance, g_soft_cut_duration);
    projectm_set_beat_sensitivity(new_instance, g_last_beat_sensitivity);
    projectm_set_preset_locked(new_instance, true);
    projectm_set_preset_switch_failed_event_callback(new_instance, on_preset_switch_failed, nullptr);
    apply_texture_paths_locked(new_instance);

    g_last_preset_error.clear();
    last_preset_switch_failed.store(false, std::memory_order_release);
    g_consecutive_render_errors = 0;
    g_render_frame_counter = 0;

    glViewport(0, 0, g_window_width, g_window_height);
    clear_gl_errors();

    {
        std::lock_guard<std::mutex> pcm_lock(g_pcm_mutex);
        pm_instance.store(new_instance, std::memory_order_release);
    }

    LOGI("projectM initialized on EGLContext %p (%dx%d)", current_ctx, g_window_width, g_window_height);
    return true;
}

extern "C"
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* /*vm*/, void* /*reserved*/) {
    // Do NOT install custom SIGSEGV/SIGABRT POSIX signal handlers here.
    // Android's ART runtime uses SIGSEGV for implicit null checks and stack overflow checks;
    // overriding sigaction without libsigchain corrupts ART fault handling and crashes the app.
    LOGI("Obsidian projectM JNI loaded safely.");
    return JNI_VERSION_1_6;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_anuj_obsidian_ui_visualizer_ProjectMNative_nativeInit(JNIEnv *env, jobject /*thiz*/, jint width, jint height, jstring presetPath) {
    std::lock_guard<std::mutex> lock(g_pm_mutex);

    if (!create_or_recreate_instance_locked(width, height)) {
        return JNI_FALSE;
    }

    projectm_handle instance = pm_instance.load(std::memory_order_acquire);
    if (presetPath != nullptr && instance != nullptr) {
        const char *c_preset = env->GetStringUTFChars(presetPath, nullptr);
        if (c_preset) {
            const size_t path_len = strlen(c_preset);
            if (path_len > 0 && path_len <= 4096) {
                g_last_preset_error.clear();
                last_preset_switch_failed.store(false, std::memory_order_release);
                try {
                    projectm_load_preset_file(instance, c_preset, false);
                    if (!last_preset_switch_failed.load(std::memory_order_acquire)) {
                        g_last_preset_path = c_preset;
                        g_last_preset_data.clear();
                    }
                } catch (const std::exception& e) {
                    last_preset_switch_failed.store(true, std::memory_order_release);
                    g_last_preset_error = e.what();
                    LOGW("nativeInit preset load exception: %s", e.what());
                } catch (...) {
                    last_preset_switch_failed.store(true, std::memory_order_release);
                    g_last_preset_error = "unknown preset load exception";
                    LOGW("nativeInit preset load unknown exception");
                }
            }
            env->ReleaseStringUTFChars(presetPath, c_preset);
        }
    }

    if (last_preset_switch_failed.load(std::memory_order_acquire) && instance != nullptr) {
        // Fallback to lightweight hardware-safe preset on older GPUs instead of failing initialization
        LOGW("Initial preset failed on this GPU; loading hardware-safe fallback preset.");
        last_preset_switch_failed.store(false, std::memory_order_release);
        try {
            projectm_load_preset_data(instance, kHardwareFallbackPreset, false);
            if (!last_preset_switch_failed.load(std::memory_order_acquire)) {
                g_last_preset_data = kHardwareFallbackPreset;
                g_last_preset_path.clear();
                return JNI_TRUE;
            }
        } catch (...) {
            last_preset_switch_failed.store(true, std::memory_order_release);
        }
        destroy_instance_locked();
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C"
JNIEXPORT void JNICALL
Java_com_anuj_obsidian_ui_visualizer_ProjectMNative_nativeResize(JNIEnv* /*env*/, jobject /*thiz*/, jint width, jint height) {
    std::lock_guard<std::mutex> lock(g_pm_mutex);
    if (width <= 0 || height <= 0) return;

    EGLContext current_ctx = eglGetCurrentContext();
    EGLSurface current_surf = eglGetCurrentSurface(EGL_DRAW);
    if (current_ctx == EGL_NO_CONTEXT || current_surf == EGL_NO_SURFACE) {
        g_window_width = std::clamp(static_cast<int>(width), 64, 4096);
        g_window_height = std::clamp(static_cast<int>(height), 64, 4096);
        return;
    }

    resolve_surface_dimensions_locked(width, height, g_window_width, g_window_height);
    g_last_checked_surface = current_surf;
    g_render_frame_counter = 0;

    if (g_pending_destroy.load(std::memory_order_acquire)) {
        if (g_owner_context == EGL_NO_CONTEXT || current_ctx == g_owner_context) {
            g_pending_destroy.store(false, std::memory_order_release);
            destroy_instance_locked();
        }
        return;
    }

    projectm_handle instance = pm_instance.load(std::memory_order_acquire);
    if (!instance || g_owner_context != current_ctx) {
        const std::string saved_data = g_last_preset_data;
        const std::string saved_path = g_last_preset_path;
        if (!create_or_recreate_instance_locked(g_window_width, g_window_height)) {
            return;
        }
        instance = pm_instance.load(std::memory_order_acquire);
        if (!instance) return;
        if (!saved_data.empty()) {
            try {
                last_preset_switch_failed.store(false, std::memory_order_release);
                projectm_load_preset_data(instance, saved_data.c_str(), false);
                if (!last_preset_switch_failed.load(std::memory_order_acquire)) {
                    g_last_preset_data = saved_data;
                    g_last_preset_path.clear();
                }
            } catch (...) {}
        } else if (!saved_path.empty()) {
            try {
                last_preset_switch_failed.store(false, std::memory_order_release);
                projectm_load_preset_file(instance, saved_path.c_str(), false);
                if (!last_preset_switch_failed.load(std::memory_order_acquire)) {
                    g_last_preset_path = saved_path;
                    g_last_preset_data.clear();
                }
            } catch (...) {}
        }
        return;
    }

    try {
        projectm_set_window_size(instance, static_cast<size_t>(g_window_width), static_cast<size_t>(g_window_height));
        glViewport(0, 0, g_window_width, g_window_height);
    } catch (const std::exception& e) {
        LOGW("nativeResize exception: %s", e.what());
    } catch (...) {
        LOGW("nativeResize unknown exception");
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_com_anuj_obsidian_ui_visualizer_ProjectMNative_nativeRender(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_pm_mutex);

    EGLContext current_ctx = eglGetCurrentContext();
    EGLSurface current_surf = eglGetCurrentSurface(EGL_DRAW);
    if (current_ctx == EGL_NO_CONTEXT || current_surf == EGL_NO_SURFACE) {
        return;
    }

    if (g_pending_destroy.exchange(false, std::memory_order_acq_rel)) {
        destroy_instance_locked();
        return;
    }

    projectm_handle instance = pm_instance.load(std::memory_order_acquire);
    if (instance && g_owner_context != current_ctx) {
        LOGI("EGLContext changed (%p -> %p); recreating projectM instance", g_owner_context, current_ctx);
        const std::string saved_data = g_last_preset_data;
        const std::string saved_path = g_last_preset_path;
        if (create_or_recreate_instance_locked(g_window_width, g_window_height)) {
            instance = pm_instance.load(std::memory_order_acquire);
            if (instance) {
                if (!saved_data.empty()) {
                    try {
                        last_preset_switch_failed.store(false, std::memory_order_release);
                        projectm_load_preset_data(instance, saved_data.c_str(), false);
                        if (!last_preset_switch_failed.load(std::memory_order_acquire)) {
                            g_last_preset_data = saved_data;
                            g_last_preset_path.clear();
                        }
                    } catch (...) {}
                } else if (!saved_path.empty()) {
                    try {
                        last_preset_switch_failed.store(false, std::memory_order_release);
                        projectm_load_preset_file(instance, saved_path.c_str(), false);
                        if (!last_preset_switch_failed.load(std::memory_order_acquire)) {
                            g_last_preset_path = saved_path;
                            g_last_preset_data.clear();
                        }
                    } catch (...) {}
                }
            }
        } else {
            instance = nullptr;
        }
    }

    if (!instance) {
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);
        return;
    }

    try {
        // Keep viewport locked to the full physical EGL surface so tall screens (e.g. 1080x2412,
        // 1440x3200) never leave an unrendered black band behind the status bar or top header.
        // Only query EGL surface bounds when surface changes, during the initial 4 settle frames,
        // or every 30 frames (~0.5s) instead of invoking eglQuerySurface 120 times per second.
        const uint32_t frame_idx = g_render_frame_counter++;
        if (current_surf != g_last_checked_surface || frame_idx < 4u || (frame_idx % 30u) == 0u) {
            g_last_checked_surface = current_surf;
            EGLDisplay dpy = eglGetCurrentDisplay();
            if (dpy != EGL_NO_DISPLAY) {
                EGLint surf_w = 0;
                EGLint surf_h = 0;
                if (eglQuerySurface(dpy, current_surf, EGL_WIDTH, &surf_w) == EGL_TRUE &&
                    eglQuerySurface(dpy, current_surf, EGL_HEIGHT, &surf_h) == EGL_TRUE &&
                    surf_w >= 64 && surf_h >= 64) {
                    const int max_dim = query_max_gl_dim_locked();
                    const int clamped_w = std::clamp(static_cast<int>(surf_w), 64, max_dim);
                    const int clamped_h = std::clamp(static_cast<int>(surf_h), 64, max_dim);
                    if (clamped_w != g_window_width || clamped_h != g_window_height) {
                        g_window_width = clamped_w;
                        g_window_height = clamped_h;
                        projectm_set_window_size(instance, static_cast<size_t>(g_window_width), static_cast<size_t>(g_window_height));
                    }
                }
            }
        }
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_CULL_FACE);
        glViewport(0, 0, g_window_width, g_window_height);
        projectm_opengl_render_frame(instance);

        // Poll glGetError() immediately for the first 4 frames after init/preset switch and every
        // 30 frames (~0.5s) thereafter to avoid forcing synchronous CPU-GPU pipeline stalls at 60 FPS.
        if (frame_idx < 4u || (frame_idx % 30u) == 0u) {
            bool saw_oom = false;
            for (int err_i = 0; err_i < 16; ++err_i) {
                GLenum err = glGetError();
                if (err == GL_NO_ERROR) break;
                if (err == GL_OUT_OF_MEMORY) {
                    saw_oom = true;
                }
            }
            if (saw_oom) {
                if (++g_consecutive_render_errors >= 2) {
                    LOGW("GL_OUT_OF_MEMORY detected during nativeRender; stepping down mesh to 16x12 and loading fallback preset");
                    g_consecutive_render_errors = 0;
                    g_render_frame_counter = 0;
                    projectm_set_mesh_size(instance, 16, 12);
                    projectm_load_preset_data(instance, kHardwareFallbackPreset, false);
                }
            } else {
                g_consecutive_render_errors = 0;
            }
        }
    } catch (const std::exception& e) {
        LOGE("nativeRender exception: %s", e.what());
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);
        try {
            projectm_set_mesh_size(instance, 16, 12);
            projectm_load_preset_data(instance, kHardwareFallbackPreset, false);
        } catch (...) {}
    } catch (...) {
        LOGE("nativeRender unknown exception");
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);
        try {
            projectm_set_mesh_size(instance, 16, 12);
            projectm_load_preset_data(instance, kHardwareFallbackPreset, false);
        } catch (...) {}
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_com_anuj_obsidian_ui_visualizer_ProjectMNative_nativeAddPcmF32(JNIEnv *env, jobject /*thiz*/, jfloatArray samples, jint channels) {
    if (!samples || channels <= 0 || channels > 32) return;

    jsize len = env->GetArrayLength(samples);
    if (len <= 0) return;

    if (g_pending_destroy.load(std::memory_order_acquire)) return;

    // Never block the real-time audio thread waiting for visualizer teardown/recreation.
    std::unique_lock<std::mutex> lock(g_pcm_mutex, std::try_to_lock);
    if (!lock.owns_lock()) return;
    projectm_handle instance = pm_instance.load(std::memory_order_acquire);
    if (!instance) return;

    // Ensure chunk size is an exact multiple of the input channel count so frames are never split across chunks
    const jsize aligned_chunk_floats = std::max<jsize>(channels, (kPcmChunkFloats / channels) * channels);

    jfloat* const stack_samples = g_pcm_stack_samples;
    jfloat* const stereo_downmix = g_pcm_stereo_downmix;

    const projectm_channels target_channels = (channels == 1) ? PROJECTM_MONO : PROJECTM_STEREO;

    jsize offset = 0;
    while (offset < len) {
        if (g_pending_destroy.load(std::memory_order_acquire)) break;
        const jsize remaining = len - offset;
        const jsize chunk = std::min(remaining, aligned_chunk_floats);
        const uint32_t frame_count = static_cast<uint32_t>(chunk / channels);
        if (frame_count == 0) break;

        const jsize floats_to_copy = static_cast<jsize>(frame_count) * channels;
        env->GetFloatArrayRegion(samples, offset, floats_to_copy, stack_samples);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return;
        }

        for (jsize i = 0; i < floats_to_copy; ++i) {
            stack_samples[i] = sanitize_pcm_sample(stack_samples[i]);
        }

        const float* pcm_ptr = stack_samples;
        if (channels > 2) {
            // Downmix multi-channel (>2 channels, e.g. 5.1 / 7.1) interleaved frames into stereo L/R pairs
            for (uint32_t f = 0; f < frame_count; ++f) {
                const jsize base = static_cast<jsize>(f) * channels;
                float left_acc = 0.0f;
                float right_acc = 0.0f;
                int left_cnt = 0;
                int right_cnt = 0;
                for (jint ch = 0; ch < channels; ++ch) {
                    if ((ch & 1) == 0) {
                        left_acc += stack_samples[base + ch];
                        ++left_cnt;
                    } else {
                        right_acc += stack_samples[base + ch];
                        ++right_cnt;
                    }
                }
                stereo_downmix[f * 2] = (left_cnt > 0) ? sanitize_pcm_sample(left_acc / static_cast<float>(left_cnt)) : 0.0f;
                stereo_downmix[f * 2 + 1] = (right_cnt > 0) ? sanitize_pcm_sample(right_acc / static_cast<float>(right_cnt)) : stereo_downmix[f * 2];
            }
            pcm_ptr = stereo_downmix;
        }

        try {
            projectm_pcm_add_float(
                instance,
                pcm_ptr,
                frame_count,
                target_channels
            );
        } catch (const std::exception& e) {
            LOGW("nativeAddPcmF32 exception: %s", e.what());
            break;
        } catch (...) {
            LOGW("nativeAddPcmF32 unknown exception");
            break;
        }

        offset += floats_to_copy;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_com_anuj_obsidian_ui_visualizer_ProjectMNative_nativeSetTextureSearchPaths(
        JNIEnv* env, jobject /*thiz*/, jobjectArray paths, jboolean force) {
    constexpr jsize kMaxTexturePaths = 64;
    constexpr size_t kMaxPathLen = 4096;
    std::vector<std::string> next;
    if (paths != nullptr) {
        const jsize raw_n = env->GetArrayLength(paths);
        const jsize n = std::min(raw_n, kMaxTexturePaths);
        for (jsize i = 0; i < n; ++i) {
            jobject elem = env->GetObjectArrayElement(paths, i);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                break;
            }
            if (!elem) continue;
            auto js = static_cast<jstring>(elem);
            const char* c = env->GetStringUTFChars(js, nullptr);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                env->DeleteLocalRef(js);
                break;
            }
            if (c) {
                const size_t len = strlen(c);
                if (len > 0 && len <= kMaxPathLen) {
                    next.emplace_back(c, len);
                }
                env->ReleaseStringUTFChars(js, c);
            }
            env->DeleteLocalRef(js);
        }
    }
    std::lock_guard<std::mutex> lock(g_pm_mutex);
    const bool changed = (next != g_texture_paths);
    if (!changed && force != JNI_TRUE) return;
    g_texture_paths = std::move(next);
    projectm_handle inst = pm_instance.load(std::memory_order_acquire);
    if (inst && !g_pending_destroy.load(std::memory_order_acquire) &&
        eglGetCurrentContext() != EGL_NO_CONTEXT &&
        eglGetCurrentSurface(EGL_DRAW) != EGL_NO_SURFACE &&
        g_owner_context == eglGetCurrentContext()) {
        apply_texture_paths_locked(inst);
    }
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_anuj_obsidian_ui_visualizer_ProjectMNative_nativeLoadPreset(JNIEnv *env, jobject /*thiz*/, jstring path, jboolean smooth) {
    std::lock_guard<std::mutex> lock(g_pm_mutex);
    if (g_pending_destroy.load(std::memory_order_acquire)) {
        return JNI_FALSE;
    }
    projectm_handle instance = pm_instance.load(std::memory_order_acquire);
    if (!instance || !path) {
        LOGW("nativeLoadPreset: pm_instance or path is null");
        return JNI_FALSE;
    }

    EGLContext current_ctx = eglGetCurrentContext();
    EGLSurface current_surf = eglGetCurrentSurface(EGL_DRAW);
    if (current_ctx == EGL_NO_CONTEXT || current_surf == EGL_NO_SURFACE) {
        LOGW("nativeLoadPreset called without active EGLContext/EGL_DRAW surface");
        return JNI_FALSE;
    }

    if (g_owner_context != current_ctx) {
        if (!create_or_recreate_instance_locked(g_window_width, g_window_height)) {
            return JNI_FALSE;
        }
        instance = pm_instance.load(std::memory_order_acquire);
        if (!instance) return JNI_FALSE;
    }

    const char *c_path = env->GetStringUTFChars(path, nullptr);
    if (!c_path) return JNI_FALSE;
    const size_t path_len = strlen(c_path);
    if (path_len == 0 || path_len > 4096) {
        LOGW("nativeLoadPreset rejected invalid path length: %zu", path_len);
        env->ReleaseStringUTFChars(path, c_path);
        return JNI_FALSE;
    }

    const bool smoothCut = (smooth == JNI_TRUE);
    jboolean result = JNI_FALSE;
    try {
        LOGI("nativeLoadPreset loading file: %s (smooth=%d)", c_path, smoothCut ? 1 : 0);
        g_last_preset_error.clear();
        last_preset_switch_failed.store(false, std::memory_order_release);
        projectm_set_preset_locked(instance, true);
        projectm_load_preset_file(instance, c_path, smoothCut);
        result = last_preset_switch_failed.load(std::memory_order_acquire) ? JNI_FALSE : JNI_TRUE;
        if (result == JNI_TRUE) {
            g_last_preset_path = c_path;
            g_last_preset_data.clear();
            g_render_frame_counter = 0;
        } else {
            LOGW("Preset file failed compile; loading hardware-safe fallback preset cleanly");
            last_preset_switch_failed.store(false, std::memory_order_release);
            projectm_load_preset_data(instance, kHardwareFallbackPreset, false);
        }
    } catch (const std::exception& e) {
        last_preset_switch_failed.store(true, std::memory_order_release);
        g_last_preset_error = e.what();
        LOGE("nativeLoadPreset exception: %s", e.what());
        result = JNI_FALSE;
    } catch (...) {
        last_preset_switch_failed.store(true, std::memory_order_release);
        g_last_preset_error = "unknown exception";
        LOGE("nativeLoadPreset unknown exception");
        result = JNI_FALSE;
    }

    env->ReleaseStringUTFChars(path, c_path);
    return result;
}

static jboolean load_preset_data_internal(JNIEnv *env, jstring data, bool smooth) {
    std::lock_guard<std::mutex> lock(g_pm_mutex);
    if (g_pending_destroy.load(std::memory_order_acquire)) {
        return JNI_FALSE;
    }
    projectm_handle instance = pm_instance.load(std::memory_order_acquire);
    if (!instance || !data) {
        LOGW("nativeLoadPresetData: pm_instance or data is null");
        return JNI_FALSE;
    }

    EGLContext current_ctx = eglGetCurrentContext();
    EGLSurface current_surf = eglGetCurrentSurface(EGL_DRAW);
    if (current_ctx == EGL_NO_CONTEXT || current_surf == EGL_NO_SURFACE) {
        LOGW("nativeLoadPresetData called without active EGLContext/EGL_DRAW surface");
        return JNI_FALSE;
    }

    if (g_owner_context != current_ctx) {
        if (!create_or_recreate_instance_locked(g_window_width, g_window_height)) {
            return JNI_FALSE;
        }
        instance = pm_instance.load(std::memory_order_acquire);
        if (!instance) return JNI_FALSE;
    }

    const char *c_data = env->GetStringUTFChars(data, nullptr);
    if (!c_data) return JNI_FALSE;

    const size_t data_len = strlen(c_data);
    if (data_len == 0 || data_len > (5u * 1024u * 1024u)) {
        LOGW("nativeLoadPresetData rejected invalid preset size: %zu bytes", data_len);
        env->ReleaseStringUTFChars(data, c_data);
        return JNI_FALSE;
    }

    jboolean result = JNI_FALSE;
    try {
        LOGI("nativeLoadPresetData loading %zu bytes (smooth=%d)", data_len, smooth ? 1 : 0);
        g_last_preset_error.clear();
        last_preset_switch_failed.store(false, std::memory_order_release);
        projectm_set_preset_locked(instance, true);
        projectm_load_preset_data(instance, c_data, smooth);
        result = last_preset_switch_failed.load(std::memory_order_acquire) ? JNI_FALSE : JNI_TRUE;
        if (result == JNI_TRUE) {
            g_last_preset_data = c_data;
            g_last_preset_path.clear();
            g_render_frame_counter = 0;
        } else {
            LOGW("Preset data failed compile; loading hardware-safe fallback preset cleanly");
            last_preset_switch_failed.store(false, std::memory_order_release);
            projectm_load_preset_data(instance, kHardwareFallbackPreset, false);
        }
    } catch (const std::exception& e) {
        last_preset_switch_failed.store(true, std::memory_order_release);
        g_last_preset_error = e.what();
        LOGE("nativeLoadPresetData exception: %s", e.what());
        result = JNI_FALSE;
    } catch (...) {
        last_preset_switch_failed.store(true, std::memory_order_release);
        g_last_preset_error = "unknown exception";
        LOGE("nativeLoadPresetData unknown exception");
        result = JNI_FALSE;
    }

    env->ReleaseStringUTFChars(data, c_data);
    return result;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_anuj_obsidian_ui_visualizer_ProjectMNative_nativeLoadPresetData(JNIEnv *env, jobject /*thiz*/, jstring data) {
    return load_preset_data_internal(env, data, false);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_anuj_obsidian_ui_visualizer_ProjectMNative_nativeLoadPresetDataSmooth(JNIEnv *env, jobject /*thiz*/, jstring data, jboolean smooth) {
    return load_preset_data_internal(env, data, smooth == JNI_TRUE);
}

extern "C"
JNIEXPORT void JNICALL
Java_com_anuj_obsidian_ui_visualizer_ProjectMNative_nativeSetBeatSensitivity(JNIEnv* /*env*/, jobject /*thiz*/, jfloat value) {
    std::lock_guard<std::mutex> lock(g_pm_mutex);
    const float safe_value = std::isfinite(value) ? std::clamp(value, 0.1f, 5.0f) : 1.0f;
    g_last_beat_sensitivity = safe_value;
    if (g_pending_destroy.load(std::memory_order_acquire)) return;
    projectm_handle instance = pm_instance.load(std::memory_order_acquire);
    if (!instance) return;
    try {
        projectm_set_beat_sensitivity(instance, g_last_beat_sensitivity);
    } catch (...) {}
}

extern "C"
JNIEXPORT void JNICALL
Java_com_anuj_obsidian_ui_visualizer_ProjectMNative_nativeSetMeshSize(JNIEnv* /*env*/, jobject /*thiz*/, jint width, jint height) {
    std::lock_guard<std::mutex> lock(g_pm_mutex);
    g_mesh_width = std::clamp(static_cast<int>(width), 16, 64);
    g_mesh_height = std::clamp(static_cast<int>(height), 12, 48);
    if (g_pending_destroy.load(std::memory_order_acquire)) return;
    projectm_handle instance = pm_instance.load(std::memory_order_acquire);
    if (!instance) return;
    try {
        projectm_set_mesh_size(instance, static_cast<size_t>(g_mesh_width), static_cast<size_t>(g_mesh_height));
    } catch (...) {}
}

extern "C"
JNIEXPORT void JNICALL
Java_com_anuj_obsidian_ui_visualizer_ProjectMNative_nativeSetSoftCutDuration(JNIEnv* /*env*/, jobject /*thiz*/, jdouble seconds) {
    std::lock_guard<std::mutex> lock(g_pm_mutex);
    const double safe_seconds = std::isfinite(seconds) ? std::clamp(seconds, 0.0, 15.0) : 2.5;
    g_soft_cut_duration = safe_seconds;
    if (g_pending_destroy.load(std::memory_order_acquire)) return;
    projectm_handle instance = pm_instance.load(std::memory_order_acquire);
    if (!instance) return;
    try {
        projectm_set_soft_cut_duration(instance, g_soft_cut_duration);
    } catch (...) {}
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_anuj_obsidian_ui_visualizer_ProjectMNative_nativeGetLastPresetError(JNIEnv *env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_pm_mutex);
    if (g_last_preset_error.empty()) {
        return nullptr;
    }
    const std::string safe_err = sanitize_jni_utf8(g_last_preset_error);
    return safe_err.empty() ? nullptr : env->NewStringUTF(safe_err.c_str());
}

extern "C"
JNIEXPORT void JNICALL
Java_com_anuj_obsidian_ui_visualizer_ProjectMNative_nativeDestroy(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_pm_mutex);
    if (pm_instance.load(std::memory_order_acquire) == nullptr) {
        g_pending_destroy.store(false, std::memory_order_release);
        g_owner_context = EGL_NO_CONTEXT;
        g_last_preset_path.clear();
        g_last_preset_data.clear();
        g_last_preset_error.clear();
        last_preset_switch_failed.store(false, std::memory_order_release);
        return;
    }
    EGLContext current_ctx = eglGetCurrentContext();
    EGLSurface current_surf = eglGetCurrentSurface(EGL_DRAW);
    if (current_ctx == EGL_NO_CONTEXT || current_surf == EGL_NO_SURFACE ||
        (g_owner_context != EGL_NO_CONTEXT && current_ctx != g_owner_context)) {
        LOGW("nativeDestroy called outside owner EGLContext; deferring teardown safely");
        g_pending_destroy.store(true, std::memory_order_release);
        g_last_preset_path.clear();
        g_last_preset_data.clear();
        g_last_preset_error.clear();
        last_preset_switch_failed.store(false, std::memory_order_release);
        return;
    }
    g_pending_destroy.store(false, std::memory_order_release);
    destroy_instance_locked();
    g_last_preset_path.clear();
    g_last_preset_data.clear();
    g_last_preset_error.clear();
    last_preset_switch_failed.store(false, std::memory_order_release);
}
