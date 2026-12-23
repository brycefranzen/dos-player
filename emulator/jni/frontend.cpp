/*
 * DOS Emulator - native frontend for the DOSBox Pure libretro core.
 *
 * Copyright (C) 2026 DOS Player contributors
 * SPDX-License-Identifier: GPL-2.0-or-later
 *
 * The core is linked statically and driven directly through the libretro API:
 *  - emulation thread: retro_run() loop, paced by the audio clock (or a timer if audio fails)
 *  - render thread:    copies the newest frame into the SurfaceView's ANativeWindow
 *                      (the compositor scales it to the screen, so no GPU work in-app)
 *  - AAudio callback:  pulls samples out of a lock-free ring buffer
 * Java talks to it through the static natives of com.dosemulator.Emu.
 */
#include <jni.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <aaudio/AAudio.h>
#include <zlib.h>
#include <time.h>
#include <unistd.h>
#include <stdio.h>
#include <atomic>
#include <condition_variable>
#include <cstdarg>
#include <cstring>
#include <deque>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <vector>
#include "libretro.h"

#define TAG "DosEmu"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static const char STATE_MAGIC[8] = {'D', 'O', 'S', 'E', 'M', 'U', '1', 0};

// ------------------------------------------------------------------ JNI plumbing
static JavaVM* g_vm;
static jclass g_emuClass;
static jmethodID g_onMessage, g_onVideo, g_onStateDone, g_onExit;

static JNIEnv* env_for_thread() {
    JNIEnv* env = nullptr;
    if (g_vm->GetEnv((void**)&env, JNI_VERSION_1_6) == JNI_OK) return env;
    g_vm->AttachCurrentThread(&env, nullptr);
    return env;
}

static void java_message(const char* msg, int level) {
    JNIEnv* env = env_for_thread();
    jstring s = env->NewStringUTF(msg);
    env->CallStaticVoidMethod(g_emuClass, g_onMessage, s, level);
    env->DeleteLocalRef(s);
}

// ------------------------------------------------------------------ shared state
static std::thread g_emuThread, g_renderThread;
static std::atomic<bool> g_quit{false}, g_paused{false}, g_running{false};
static std::mutex g_pauseMtx;
static std::condition_variable g_pauseCv;

// core options: Java -> pending (any thread), applied on the emulation thread
static std::map<std::string, std::string> g_options;
static std::vector<std::pair<std::string, std::string>> g_pendingOptions;
static std::mutex g_optMtx;
static bool g_optionsDirty;

// commands for the emulation thread
enum { CMD_SAVE = 1, CMD_LOAD = 2 };
struct Command { int op; int slot; std::string path; };
static std::deque<Command> g_cmds;
static std::mutex g_cmdMtx;

// input: events queued by Java, drained on the emulation thread in input_poll
struct InputEvent { int type; int a; int b; int c; };
enum { EV_KEY, EV_MOUSE_MOVE, EV_MOUSE_BUTTON, EV_POINTER, EV_RELEASE_ALL };
static std::vector<InputEvent> g_inputQueue;
static std::mutex g_inputMtx;
static retro_keyboard_event_t g_keyboardCb;
static bool g_keyDown[RETROK_LAST];
static int g_mouseDx, g_mouseDy, g_mouseButtons;
static int g_pointerX, g_pointerY, g_pointerPressed;

// timing / av info (emulation thread)
static double g_fps = 70.0, g_sampleRate = 48000.0, g_aspect = 4.0 / 3.0;
static unsigned g_reportedW, g_reportedH;
static double g_reportedAspect;
static std::string g_systemDir, g_saveDir, g_lastCoreMessage;
static std::atomic<bool> g_shutdownRequested{false};

// ------------------------------------------------------------------ video
static std::mutex g_vidMtx;              // guards g_vidBuf/W/H/New
static std::condition_variable g_vidCv;
static std::vector<uint32_t> g_vidBuf;   // newest frame from the core (XRGB8888)
static unsigned g_vidW, g_vidH;
static bool g_vidNew, g_renderQuit;
static std::vector<uint32_t> g_emuFrame; // emulation thread's copy (for thumbnails)
static unsigned g_emuW, g_emuH;
static unsigned g_framesDrawn;

static std::mutex g_winMtx;              // guards g_window (held while drawing)
static ANativeWindow* g_window;
static bool g_windowDirty;               // new window: redraw the last frame
static unsigned g_windowGen;             // bumped on every surface change (pointers can be reused)
static std::atomic<int> g_scale{2};      // 1 = smooth, 2 = sharp (nearest 2x prescale)

static void render_loop() {
    std::vector<uint32_t> frame;
    unsigned w = 0, h = 0, geomW = 0, geomH = 0, geomGen = ~0u;
    for (;;) {
        {
            std::unique_lock<std::mutex> lk(g_vidMtx);
            g_vidCv.wait(lk, [] { return g_vidNew || g_windowDirty || g_renderQuit; });
            if (g_renderQuit) return;
            if (g_vidNew) {
                frame.swap(g_vidBuf);
                w = g_vidW; h = g_vidH;
                g_vidNew = false;
            }
            g_windowDirty = false;
        }
        if (!w || !h || frame.size() < (size_t)w * h) continue;
        std::lock_guard<std::mutex> wl(g_winMtx);
        if (!g_window) continue;
        const int s = g_scale.load();
        if (geomGen != g_windowGen || geomW != w * s || geomH != h * s) {
            ANativeWindow_setBuffersGeometry(g_window, w * s, h * s, WINDOW_FORMAT_RGBX_8888);
            geomGen = g_windowGen; geomW = w * s; geomH = h * s;
        }
        ANativeWindow_Buffer b;
        if (ANativeWindow_lock(g_window, &b, nullptr) != 0) continue;
        if ((unsigned)b.width >= w * s && (unsigned)b.height >= h * s) {
            uint32_t* dst = (uint32_t*)b.bits;
            const uint32_t* src = frame.data();
            for (unsigned y = 0; y < h; y++, src += w) {
                uint32_t* row = dst + (size_t)y * s * b.stride;
                if (s == 1) {
                    for (unsigned x = 0; x < w; x++) {
                        uint32_t p = src[x]; // 0x00RRGGBB -> bytes R,G,B,X
                        row[x] = 0xFF000000u | ((p & 0xFFu) << 16) | (p & 0xFF00u) | ((p >> 16) & 0xFFu);
                    }
                } else {
                    for (unsigned x = 0; x < w; x++) {
                        uint32_t p = src[x];
                        p = 0xFF000000u | ((p & 0xFFu) << 16) | (p & 0xFF00u) | ((p >> 16) & 0xFFu);
                        for (int k = 0; k < s; k++) row[x * s + k] = p;
                    }
                    for (int k = 1; k < s; k++) memcpy(row + (size_t)k * b.stride, row, (size_t)w * s * 4);
                }
            }
        }
        ANativeWindow_unlockAndPost(g_window);
    }
}

static void RETRO_CALLCONV video_cb(const void* data, unsigned w, unsigned h, size_t pitch) {
    if (!data || data == RETRO_HW_FRAME_BUFFER_VALID || !w || !h) return;
    const uint8_t* src = (const uint8_t*)data;
    // DOS screens are often static: skip unchanged frames (no copy, no post, no compositing)
    if (w == g_emuW && h == g_emuH && g_emuFrame.size() == (size_t)w * h) {
        bool same = true;
        for (unsigned y = 0; same && y < h; y++) same = !memcmp(&g_emuFrame[(size_t)y * w], src + y * pitch, w * 4);
        if (same) return;
    }
    g_emuFrame.resize((size_t)w * h);
    if (pitch == w * 4) memcpy(g_emuFrame.data(), src, (size_t)w * h * 4);
    else for (unsigned y = 0; y < h; y++) memcpy(&g_emuFrame[(size_t)y * w], src + y * pitch, w * 4);
    g_emuW = w; g_emuH = h;
    g_framesDrawn++;
    {
        std::lock_guard<std::mutex> lk(g_vidMtx);
        g_vidBuf.resize(g_emuFrame.size());
        memcpy(g_vidBuf.data(), g_emuFrame.data(), g_emuFrame.size() * 4);
        g_vidW = w; g_vidH = h; g_vidNew = true;
    }
    g_vidCv.notify_one();
    if (w != g_reportedW || h != g_reportedH || g_aspect != g_reportedAspect) {
        g_reportedW = w; g_reportedH = h; g_reportedAspect = g_aspect;
        env_for_thread()->CallStaticVoidMethod(g_emuClass, g_onVideo, (jint)w, (jint)h, (jfloat)g_aspect);
    }
}

// ------------------------------------------------------------------ audio
static const uint32_t RING_FRAMES = 1 << 14; // ~340 ms at 48 kHz
static int16_t g_ring[RING_FRAMES * 2];
static std::atomic<uint64_t> g_ringWrite{0}, g_ringRead{0};
static AAudioStream* g_stream;
static std::atomic<bool> g_audioOk{false}, g_audioRestart{false};
static std::atomic<int32_t> g_maxCallbackFrames{0};
static std::atomic<uint32_t> g_underruns{0};

static uint32_t ring_fill() { return (uint32_t)(g_ringWrite.load(std::memory_order_acquire) - g_ringRead.load(std::memory_order_acquire)); }

static aaudio_data_callback_result_t audio_cb(AAudioStream*, void*, void* audioData, int32_t numFrames) {
    int16_t* out = (int16_t*)audioData;
    if (numFrames > g_maxCallbackFrames.load(std::memory_order_relaxed)) g_maxCallbackFrames.store(numFrames, std::memory_order_relaxed);
    uint64_t r = g_ringRead.load(std::memory_order_relaxed);
    uint64_t wpos = g_ringWrite.load(std::memory_order_acquire);
    uint32_t avail = (uint32_t)(wpos - r);
    uint32_t n = avail < (uint32_t)numFrames ? avail : (uint32_t)numFrames;
    for (uint32_t i = 0; i < n; i++) {
        uint32_t idx = (uint32_t)((r + i) & (RING_FRAMES - 1)) * 2;
        out[i * 2] = g_ring[idx];
        out[i * 2 + 1] = g_ring[idx + 1];
    }
    if (n < (uint32_t)numFrames) {
        memset(out + n * 2, 0, ((uint32_t)numFrames - n) * 4);
        if (n) g_underruns.fetch_add(1, std::memory_order_relaxed);
    }
    g_ringRead.store(r + n, std::memory_order_release);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void audio_error_cb(AAudioStream*, void*, aaudio_result_t err) {
    LOGW("audio stream error %d, will reopen", err);
    g_audioRestart = true; // reopened on the emulation thread (not allowed from this callback)
}

static void audio_close() {
    if (g_stream) {
        AAudioStream_requestStop(g_stream);
        AAudioStream_close(g_stream);
        g_stream = nullptr;
    }
    g_audioOk = false;
}

static void audio_open() {
    audio_close();
    AAudioStreamBuilder* b = nullptr;
    if (AAudio_createStreamBuilder(&b) != AAUDIO_OK) return;
    AAudioStreamBuilder_setSampleRate(b, (int32_t)g_sampleRate);
    AAudioStreamBuilder_setChannelCount(b, 2);
    AAudioStreamBuilder_setFormat(b, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setSharingMode(b, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_NONE);
    AAudioStreamBuilder_setDataCallback(b, audio_cb, nullptr);
    AAudioStreamBuilder_setErrorCallback(b, audio_error_cb, nullptr);
    aaudio_result_t r = AAudioStreamBuilder_openStream(b, &g_stream);
    AAudioStreamBuilder_delete(b);
    if (r != AAUDIO_OK) { LOGE("AAudio open failed: %s", AAudio_convertResultToText(r)); g_stream = nullptr; return; }
    g_ringRead.store(g_ringWrite.load());
    if (AAudioStream_requestStart(g_stream) != AAUDIO_OK) { audio_close(); return; }
    LOGI("audio: %d Hz, burst %d frames", AAudioStream_getSampleRate(g_stream), AAudioStream_getFramesPerBurst(g_stream));
    g_audioOk = true;
}

static size_t RETRO_CALLCONV audio_batch_cb(const int16_t* data, size_t frames) {
    uint64_t wpos = g_ringWrite.load(std::memory_order_relaxed);
    uint32_t free = RING_FRAMES - ring_fill();
    size_t n = frames < free ? frames : free; // drop what doesn't fit
    for (size_t i = 0; i < n; i++) {
        uint32_t idx = (uint32_t)((wpos + i) & (RING_FRAMES - 1)) * 2;
        g_ring[idx] = data[i * 2];
        g_ring[idx + 1] = data[i * 2 + 1];
    }
    g_ringWrite.store(wpos + n, std::memory_order_release);
    return frames;
}

static void RETRO_CALLCONV audio_sample_cb(int16_t l, int16_t r) {
    int16_t s[2] = {l, r};
    audio_batch_cb(s, 1);
}

// ------------------------------------------------------------------ input
static void RETRO_CALLCONV input_poll_cb() {
    std::vector<InputEvent> evs;
    {
        std::lock_guard<std::mutex> lk(g_inputMtx);
        evs.swap(g_inputQueue);
    }
    g_mouseDx = g_mouseDy = 0;
    for (const InputEvent& e : evs) {
        switch (e.type) {
            case EV_KEY:
                if (e.a <= 0 || e.a >= RETROK_LAST) break;
                g_keyDown[e.a] = e.b != 0;
                if (g_keyboardCb) g_keyboardCb(e.b != 0, (unsigned)e.a, 0, 0);
                break;
            case EV_MOUSE_MOVE: g_mouseDx += e.a; g_mouseDy += e.b; break;
            case EV_MOUSE_BUTTON:
                if (e.b) g_mouseButtons |= (1 << e.a); else g_mouseButtons &= ~(1 << e.a);
                break;
            case EV_POINTER: g_pointerX = e.a; g_pointerY = e.b; g_pointerPressed = e.c; break;
            case EV_RELEASE_ALL:
                for (int k = 1; k < RETROK_LAST; k++)
                    if (g_keyDown[k]) { g_keyDown[k] = false; if (g_keyboardCb) g_keyboardCb(false, (unsigned)k, 0, 0); }
                g_mouseButtons = 0;
                break;
        }
    }
}

static int16_t RETRO_CALLCONV input_state_cb(unsigned port, unsigned device, unsigned index, unsigned id) {
    if (port != 0) return 0;
    switch (device & RETRO_DEVICE_MASK) {
        case RETRO_DEVICE_KEYBOARD: return (id < RETROK_LAST && g_keyDown[id]) ? 1 : 0;
        case RETRO_DEVICE_MOUSE:
            switch (id) {
                case RETRO_DEVICE_ID_MOUSE_X: return (int16_t)g_mouseDx;
                case RETRO_DEVICE_ID_MOUSE_Y: return (int16_t)g_mouseDy;
                case RETRO_DEVICE_ID_MOUSE_LEFT: return (g_mouseButtons & 1) ? 1 : 0;
                case RETRO_DEVICE_ID_MOUSE_RIGHT: return (g_mouseButtons & 2) ? 1 : 0;
                case RETRO_DEVICE_ID_MOUSE_MIDDLE: return (g_mouseButtons & 4) ? 1 : 0;
            }
            return 0;
        case RETRO_DEVICE_POINTER:
            if (index != 0) return 0;
            switch (id) {
                case RETRO_DEVICE_ID_POINTER_X: return (int16_t)g_pointerX;
                case RETRO_DEVICE_ID_POINTER_Y: return (int16_t)g_pointerY;
                case RETRO_DEVICE_ID_POINTER_PRESSED: return (int16_t)g_pointerPressed;
            }
            return 0;
    }
    return 0;
}

static void push_input(int type, int a, int b = 0, int c = 0) {
    std::lock_guard<std::mutex> lk(g_inputMtx);
    if (type == EV_MOUSE_MOVE && !g_inputQueue.empty() && g_inputQueue.back().type == EV_MOUSE_MOVE) {
        g_inputQueue.back().a += a; g_inputQueue.back().b += b; // coalesce
        return;
    }
    if (type == EV_POINTER && !g_inputQueue.empty() && g_inputQueue.back().type == EV_POINTER && g_inputQueue.back().c == c) {
        g_inputQueue.back().a = a; g_inputQueue.back().b = b;
        return;
    }
    g_inputQueue.push_back({type, a, b, c});
}

// ------------------------------------------------------------------ environment
static void core_log(enum retro_log_level level, const char* fmt, ...) {
    char buf[2048];
    va_list ap; va_start(ap, fmt); vsnprintf(buf, sizeof(buf), fmt, ap); va_end(ap);
    int prio = level >= RETRO_LOG_ERROR ? ANDROID_LOG_ERROR : level == RETRO_LOG_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_INFO;
    if (level == RETRO_LOG_DEBUG) prio = ANDROID_LOG_DEBUG;
    __android_log_print(prio, "DOSBoxPure", "%s", buf);
}

static retro_time_t RETRO_CALLCONV perf_get_time_usec() {
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
    return (retro_time_t)ts.tv_sec * 1000000 + ts.tv_nsec / 1000;
}

static bool RETRO_CALLCONV environment_cb(unsigned cmd, void* data) {
    switch (cmd & ~RETRO_ENVIRONMENT_EXPERIMENTAL) {
        case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
            ((retro_log_callback*)data)->log = core_log; return true;
        case RETRO_ENVIRONMENT_GET_PERF_INTERFACE: {
            retro_perf_callback* p = (retro_perf_callback*)data;
            memset(p, 0, sizeof(*p));
            p->get_time_usec = perf_get_time_usec;
            return true;
        }
        case RETRO_ENVIRONMENT_SET_KEYBOARD_CALLBACK:
            g_keyboardCb = ((const retro_keyboard_callback*)data)->callback; return true;
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
            return *(const retro_pixel_format*)data == RETRO_PIXEL_FORMAT_XRGB8888;
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
            *(const char**)data = g_systemDir.c_str(); return true;
        case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
            *(const char**)data = g_saveDir.c_str(); return true;
        case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION:
            *(unsigned*)data = 0; return true; // makes the core use SET_VARIABLES, which we ignore
        case RETRO_ENVIRONMENT_SET_VARIABLES:
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS:
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_DISPLAY:
            return true;
        case RETRO_ENVIRONMENT_GET_VARIABLE: {
            retro_variable* v = (retro_variable*)data;
            auto it = g_options.find(v->key);
            if (it == g_options.end()) { v->value = nullptr; return false; }
            v->value = it->second.c_str();
            return true;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE: {
            std::lock_guard<std::mutex> lk(g_optMtx);
            *(bool*)data = g_optionsDirty;
            g_optionsDirty = false;
            return true;
        }
        case RETRO_ENVIRONMENT_SET_MESSAGE: {
            const retro_message* m = (const retro_message*)data;
            if (m && m->msg) { g_lastCoreMessage = m->msg; java_message(m->msg, 1); }
            return true;
        }
        case RETRO_ENVIRONMENT_SET_MESSAGE_EXT: {
            const retro_message_ext* m = (const retro_message_ext*)data;
            if (!m || !m->msg) return true;
            core_log(m->level, "[notify] %s", m->msg);
            if (m->target == RETRO_MESSAGE_TARGET_LOG) return true;
            if (m->type == RETRO_MESSAGE_TYPE_STATUS || m->type == RETRO_MESSAGE_TYPE_PROGRESS) return true;
            g_lastCoreMessage = m->msg;
            java_message(m->msg, m->level >= RETRO_LOG_WARN ? 2 : 1);
            return true;
        }
        case RETRO_ENVIRONMENT_GET_MESSAGE_INTERFACE_VERSION:
            *(unsigned*)data = 1; return true;
        case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO: {
            const retro_system_av_info* av = (const retro_system_av_info*)data;
            if (av->timing.fps > 1) g_fps = av->timing.fps;
            if (av->geometry.aspect_ratio > 0) g_aspect = av->geometry.aspect_ratio;
            if (av->timing.sample_rate > 1000 && av->timing.sample_rate != g_sampleRate) {
                g_sampleRate = av->timing.sample_rate;
                g_audioRestart = true;
            }
            return true;
        }
        case RETRO_ENVIRONMENT_SET_GEOMETRY: {
            const retro_game_geometry* gm = (const retro_game_geometry*)data;
            if (gm->aspect_ratio > 0) g_aspect = gm->aspect_ratio;
            return true;
        }
        case RETRO_ENVIRONMENT_SHUTDOWN:
            g_shutdownRequested = true; return true;
        case RETRO_ENVIRONMENT_GET_FASTFORWARDING:
            *(bool*)data = false; return true;
        case RETRO_ENVIRONMENT_GET_LANGUAGE:
            *(unsigned*)data = RETRO_LANGUAGE_ENGLISH; return true;
        case RETRO_ENVIRONMENT_GET_INPUT_BITMASKS:
            return false;
        case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
        case RETRO_ENVIRONMENT_SET_CONTROLLER_INFO:
        case RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME:
        case RETRO_ENVIRONMENT_SET_MEMORY_MAPS:
        case RETRO_ENVIRONMENT_SET_SUPPORT_ACHIEVEMENTS:
        case RETRO_ENVIRONMENT_SET_PERFORMANCE_LEVEL:
        case RETRO_ENVIRONMENT_SET_SERIALIZATION_QUIRKS:
            return true;
        default:
            return false; // no HW render, VFS, MIDI, disk control, ...
    }
}

// ------------------------------------------------------------------ save states
static jintArray make_thumb(JNIEnv* env) {
    const int TW = 160, TH = 120;
    if (!g_emuW || !g_emuH || g_emuFrame.size() < (size_t)g_emuW * g_emuH) return nullptr;
    std::vector<jint> px(TW * TH);
    for (int y = 0; y < TH; y++) {
        const uint32_t* row = &g_emuFrame[(size_t)(y * g_emuH / TH) * g_emuW];
        for (int x = 0; x < TW; x++) px[y * TW + x] = (jint)(0xFF000000u | row[x * g_emuW / TW]);
    }
    jintArray arr = env->NewIntArray(TW * TH);
    env->SetIntArrayRegion(arr, 0, TW * TH, px.data());
    return arr;
}

static bool save_state(const std::string& path, std::string& err) {
    g_lastCoreMessage.clear();
    size_t size = retro_serialize_size();
    if (!size) { err = g_lastCoreMessage.empty() ? "Save states work only while a game is running" : g_lastCoreMessage; return false; }
    std::vector<uint8_t> buf(size);
    if (!retro_serialize(buf.data(), size)) { err = g_lastCoreMessage.empty() ? "The emulator could not save its state" : g_lastCoreMessage; return false; }
    std::string tmp = path + ".tmp";
    gzFile f = gzopen(tmp.c_str(), "wb6");
    if (!f) { err = "Cannot write the save file"; return false; }
    bool ok = gzwrite(f, STATE_MAGIC, sizeof(STATE_MAGIC)) == (int)sizeof(STATE_MAGIC);
    for (size_t off = 0; ok && off < size; off += 1 << 20) {
        unsigned n = (unsigned)(size - off < (1u << 20) ? size - off : (1u << 20));
        ok = gzwrite(f, buf.data() + off, n) == (int)n;
    }
    if (gzclose(f) != Z_OK) ok = false;
    if (!ok || rename(tmp.c_str(), path.c_str()) != 0) { unlink(tmp.c_str()); err = "Writing the save file failed"; return false; }
    return true;
}

static bool load_state(const std::string& path, std::string& err) {
    gzFile f = gzopen(path.c_str(), "rb");
    if (!f) { err = "This slot is empty"; return false; }
    char magic[sizeof(STATE_MAGIC)];
    if (gzread(f, magic, sizeof(magic)) != (int)sizeof(magic) || memcmp(magic, STATE_MAGIC, sizeof(magic))) {
        gzclose(f); err = "Not a DOS Emulator save state"; return false;
    }
    std::vector<uint8_t> buf;
    for (;;) {
        size_t off = buf.size();
        buf.resize(off + (1 << 20));
        int n = gzread(f, buf.data() + off, 1 << 20);
        if (n < 0) { gzclose(f); err = "The save file is damaged"; return false; }
        buf.resize(off + n);
        if (n == 0) break;
    }
    gzclose(f);
    g_lastCoreMessage.clear();
    {   // drop keys held right now; the restored machine has its own keyboard state
        std::lock_guard<std::mutex> lk(g_inputMtx);
        g_inputQueue.push_back({EV_RELEASE_ALL, 0, 0, 0});
    }
    input_poll_cb();
    if (!retro_unserialize(buf.data(), buf.size())) {
        err = g_lastCoreMessage.empty() ? "The state could not be loaded" : g_lastCoreMessage;
        return false;
    }
    return true;
}

static void run_commands(JNIEnv* env) {
    for (;;) {
        Command c;
        {
            std::lock_guard<std::mutex> lk(g_cmdMtx);
            if (g_cmds.empty()) return;
            c = g_cmds.front();
            g_cmds.pop_front();
        }
        std::string err;
        bool ok = c.op == CMD_SAVE ? save_state(c.path, err) : load_state(c.path, err);
        jintArray thumb = (ok && c.op == CMD_SAVE) ? make_thumb(env) : nullptr;
        jstring msg = env->NewStringUTF(err.c_str());
        env->CallStaticVoidMethod(g_emuClass, g_onStateDone, (jint)c.op, (jint)c.slot, (jboolean)ok, msg, thumb);
        env->DeleteLocalRef(msg);
        if (thumb) env->DeleteLocalRef(thumb);
    }
}

// ------------------------------------------------------------------ emulation loop
static void apply_pending_options() {
    std::lock_guard<std::mutex> lk(g_optMtx);
    if (g_pendingOptions.empty()) return;
    for (auto& kv : g_pendingOptions) g_options[kv.first] = kv.second;
    g_pendingOptions.clear();
    g_optionsDirty = true;
}

static void sleep_ns(int64_t ns) {
    if (ns <= 0) return;
    struct timespec ts = {(time_t)(ns / 1000000000), (long)(ns % 1000000000)};
    nanosleep(&ts, nullptr);
}

static int64_t now_ns() {
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000 + ts.tv_nsec;
}

static void emu_main(std::string contentPath) {
    JNIEnv* env = env_for_thread();
    std::string exitReason;

    retro_set_environment(environment_cb);
    retro_set_video_refresh(video_cb);
    retro_set_audio_sample(audio_sample_cb);
    retro_set_audio_sample_batch(audio_batch_cb);
    retro_set_input_poll(input_poll_cb);
    retro_set_input_state(input_state_cb);
    retro_init();

    retro_game_info gi = {contentPath.c_str(), nullptr, 0, nullptr};
    if (!retro_load_game(&gi)) {
        exitReason = "The emulator could not start this game";
    } else {
        retro_system_av_info av;
        memset(&av, 0, sizeof(av));
        retro_get_system_av_info(&av);
        if (av.timing.fps > 1) g_fps = av.timing.fps;
        if (av.timing.sample_rate > 1000) g_sampleRate = av.timing.sample_rate;
        if (av.geometry.aspect_ratio > 0) g_aspect = av.geometry.aspect_ratio;
        audio_open();
        g_audioRestart = false;
        LOGI("started: %.2f fps, %.0f Hz", g_fps, g_sampleRate);

        int64_t next = now_ns(), statsStart = next;
        unsigned framesRun = 0;
        while (!g_quit) {
            if (g_paused) {
                if (g_stream) AAudioStream_requestPause(g_stream);
                std::unique_lock<std::mutex> lk(g_pauseMtx);
                g_pauseCv.wait(lk, [] { return !g_paused || g_quit; });
                lk.unlock();
                if (g_quit) break;
                if (g_stream) AAudioStream_requestStart(g_stream);
                next = statsStart = now_ns();
                framesRun = 0;
            }
            if (g_audioRestart) { g_audioRestart = false; audio_open(); }
            apply_pending_options();
            run_commands(env);

            retro_run();
            if (g_shutdownRequested) break;
            if (++framesRun % 2100 == 0) { // ~30 s
                int64_t t = now_ns();
                LOGI("stats: %.1f fps emulated, %u drawn, audio %s fill %u cb %d underruns %u",
                     2100 * 1e9 / (double)(t - statsStart), g_framesDrawn, g_audioOk ? "on" : "off",
                     ring_fill(), g_maxCallbackFrames.load(), g_underruns.load());
                statsStart = t; g_framesDrawn = 0;
            }

            // Pace to the audio clock: keep enough sound queued to cover one audio callback plus
            // one emulated frame (at least 2 frames / 40 ms), and sleep off anything beyond that.
            const int64_t frameNs = (int64_t)(1e9 / (g_fps > 1 ? g_fps : 60));
            if (g_audioOk) {
                const double perFrame = g_sampleRate / (g_fps > 1 ? g_fps : 60);
                double target = g_sampleRate * 0.04;
                if (target < perFrame * 2) target = perFrame * 2;
                if (target < g_maxCallbackFrames.load() + perFrame) target = g_maxCallbackFrames.load() + perFrame;
                const double excess = (double)ring_fill() - target;
                if (excess > 0) {
                    int64_t ns = (int64_t)(excess / g_sampleRate * 1e9);
                    sleep_ns(ns < frameNs * 3 ? ns : frameNs * 3);
                }
                next = now_ns();
            } else {
                next += frameNs;
                int64_t now = now_ns();
                if (next < now - frameNs * 4) next = now; // fell behind: don't try to catch up
                sleep_ns(next - now);
            }
        }
        audio_close();
        if (g_shutdownRequested) exitReason = "exit";
        retro_unload_game();
    }
    retro_deinit();
    g_running = false;
    jstring s = env->NewStringUTF(exitReason.c_str());
    env->CallStaticVoidMethod(g_emuClass, g_onExit, s);
    env->DeleteLocalRef(s);
    g_vm->DetachCurrentThread();
}

// ------------------------------------------------------------------ JNI exports
extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    g_vm = vm;
    JNIEnv* env;
    if (vm->GetEnv((void**)&env, JNI_VERSION_1_6) != JNI_OK) return -1;
    jclass c = env->FindClass("com/dosemulator/Emu");
    g_emuClass = (jclass)env->NewGlobalRef(c);
    g_onMessage = env->GetStaticMethodID(c, "onMessage", "(Ljava/lang/String;I)V");
    g_onVideo = env->GetStaticMethodID(c, "onVideo", "(IIF)V");
    g_onStateDone = env->GetStaticMethodID(c, "onStateDone", "(IIZLjava/lang/String;[I)V");
    g_onExit = env->GetStaticMethodID(c, "onExit", "(Ljava/lang/String;)V");
    return JNI_VERSION_1_6;
}

JNIEXPORT jboolean JNICALL Java_com_dosemulator_Emu_nativeStart(JNIEnv* env, jclass, jstring content,
        jstring systemDir, jstring saveDir, jobjectArray options) {
    if (g_running) return JNI_FALSE;
    auto str = [env](jstring s) { const char* c = env->GetStringUTFChars(s, nullptr); std::string r(c); env->ReleaseStringUTFChars(s, c); return r; };
    std::string path = str(content);
    g_systemDir = str(systemDir);
    g_saveDir = str(saveDir);
    g_options.clear();
    jsize n = env->GetArrayLength(options);
    for (jsize i = 0; i + 1 < n; i += 2) {
        jstring k = (jstring)env->GetObjectArrayElement(options, i);
        jstring v = (jstring)env->GetObjectArrayElement(options, i + 1);
        g_options[str(k)] = str(v);
        env->DeleteLocalRef(k); env->DeleteLocalRef(v);
    }
    g_quit = false; g_paused = false; g_shutdownRequested = false; g_running = true;
    g_renderQuit = false;
    g_renderThread = std::thread(render_loop);
    g_emuThread = std::thread(emu_main, path);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_dosemulator_Emu_nativeStop(JNIEnv*, jclass) {
    g_quit = true;
    g_pauseCv.notify_all();
    if (g_emuThread.joinable()) g_emuThread.join();
    {
        std::lock_guard<std::mutex> lk(g_vidMtx);
        g_renderQuit = true;
    }
    g_vidCv.notify_all();
    if (g_renderThread.joinable()) g_renderThread.join();
}

JNIEXPORT void JNICALL Java_com_dosemulator_Emu_nativeSetSurface(JNIEnv* env, jclass, jobject surface) {
    ANativeWindow* w = surface ? ANativeWindow_fromSurface(env, surface) : nullptr;
    {
        std::lock_guard<std::mutex> wl(g_winMtx);
        if (g_window) ANativeWindow_release(g_window);
        g_window = w;
        g_windowGen++;
    }
    {
        std::lock_guard<std::mutex> lk(g_vidMtx);
        g_windowDirty = true;
    }
    g_vidCv.notify_one();
}

JNIEXPORT void JNICALL Java_com_dosemulator_Emu_nativeSetScale(JNIEnv*, jclass, jint scale) {
    g_scale = scale < 1 ? 1 : scale > 3 ? 3 : scale;
    { std::lock_guard<std::mutex> lk(g_vidMtx); g_windowDirty = true; }
    g_vidCv.notify_one();
}

JNIEXPORT void JNICALL Java_com_dosemulator_Emu_nativePause(JNIEnv*, jclass, jboolean paused) {
    { std::lock_guard<std::mutex> lk(g_pauseMtx); g_paused = paused; }
    g_pauseCv.notify_all();
}

JNIEXPORT void JNICALL Java_com_dosemulator_Emu_nativeKey(JNIEnv*, jclass, jint retrok, jboolean down) {
    push_input(EV_KEY, retrok, down ? 1 : 0);
}

JNIEXPORT void JNICALL Java_com_dosemulator_Emu_nativeMouseMove(JNIEnv*, jclass, jint dx, jint dy) {
    push_input(EV_MOUSE_MOVE, dx, dy);
}

JNIEXPORT void JNICALL Java_com_dosemulator_Emu_nativeMouseButton(JNIEnv*, jclass, jint button, jboolean down) {
    push_input(EV_MOUSE_BUTTON, button, down ? 1 : 0);
}

JNIEXPORT void JNICALL Java_com_dosemulator_Emu_nativePointer(JNIEnv*, jclass, jint x, jint y, jboolean pressed) {
    push_input(EV_POINTER, x, y, pressed ? 1 : 0);
}

JNIEXPORT void JNICALL Java_com_dosemulator_Emu_nativeReleaseAll(JNIEnv*, jclass) {
    push_input(EV_RELEASE_ALL, 0);
}

JNIEXPORT void JNICALL Java_com_dosemulator_Emu_nativeSetOption(JNIEnv* env, jclass, jstring key, jstring value) {
    const char* k = env->GetStringUTFChars(key, nullptr);
    const char* v = env->GetStringUTFChars(value, nullptr);
    { std::lock_guard<std::mutex> lk(g_optMtx); g_pendingOptions.emplace_back(k, v); }
    env->ReleaseStringUTFChars(key, k);
    env->ReleaseStringUTFChars(value, v);
}

JNIEXPORT void JNICALL Java_com_dosemulator_Emu_nativeState(JNIEnv* env, jclass, jint op, jint slot, jstring path) {
    const char* p = env->GetStringUTFChars(path, nullptr);
    { std::lock_guard<std::mutex> lk(g_cmdMtx); g_cmds.push_back({op, slot, p}); }
    env->ReleaseStringUTFChars(path, p);
}

} // extern "C"
