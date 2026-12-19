#include <jni.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <EGL/egl.h>
#include <array>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <mutex>

#include "common/gloss_once.h"
#include "fps/fps_meter.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "LeviFPS", __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "LeviFPS", __VA_ARGS__)

namespace {
using Clock = std::chrono::steady_clock;
using Swap = EGLBoolean (*)(EGLDisplay, EGLSurface);
using SwapDamage = EGLBoolean (*)(EGLDisplay, EGLSurface, const EGLint*, EGLint);
using CreateWindow = EGLSurface (*)(EGLDisplay, EGLConfig, EGLNativeWindowType, const EGLint*);
using CreatePlatformExt = EGLSurface (*)(EGLDisplay, EGLConfig, void*, const EGLint*);
using CreatePlatform = EGLSurface (*)(EGLDisplay, EGLConfig, void*, const intptr_t*);
using DestroySurface = EGLBoolean (*)(EGLDisplay, EGLSurface);
using Interval = EGLBoolean (*)(EGLDisplay, EGLint);

std::mutex installMutex;
bool installAttempted = false;
std::atomic<bool> initialized{false};
std::atomic<bool> counter{false};
std::atomic<bool> unlock{false};
std::atomic<bool> eglUnlocked{false};
std::atomic<uint32_t> epoch{1}; // Window surface lifetime and buffer-size changes
std::atomic<uint64_t> dimensions{0};
std::atomic<uint32_t> counterEpoch{0};
std::mutex sampleMutex;
fps::Reading latestReading;
uint32_t readingEpoch = 0;

int64_t monotonicNs() {
    return std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now().time_since_epoch()).count();
}
Swap originalSwap = nullptr;
SwapDamage originalKhr = nullptr;
SwapDamage originalExt = nullptr;
Interval originalInterval = nullptr;
CreateWindow originalCreate = nullptr;
CreatePlatform originalPlatform = nullptr;
CreatePlatformExt originalPlatformExt = nullptr;
DestroySurface originalDestroy = nullptr;
// Hold a reference so the identity cannot be recycled while the Java surface is alive.
std::mutex windowMutex;
ANativeWindow* gameWindow = nullptr;
EGLDisplay windowDisplay = EGL_NO_DISPLAY;
EGLSurface windowSurface = EGL_NO_SURFACE;
std::atomic<EGLSurface> exactGameSurface{EGL_NO_SURFACE};

EGLSurface recordWindow(EGLDisplay display, void* window, EGLSurface result) {
    if (result != EGL_NO_SURFACE) {
        std::lock_guard<std::mutex> lock(windowMutex);
        if (gameWindow != nullptr && gameWindow == window && windowSurface != result) {
            windowDisplay = display;
            windowSurface = result;
            exactGameSurface.store(result, std::memory_order_release);
            counterEpoch.fetch_add(1, std::memory_order_release);
            epoch.fetch_add(1, std::memory_order_release);
        }
    }
    return result;
}

EGLSurface hookCreateWindow(EGLDisplay display, EGLConfig config, EGLNativeWindowType window,
                            const EGLint* attrs) {
    return originalCreate ? recordWindow(display, window, originalCreate(display, config, window, attrs))
                          : EGL_NO_SURFACE;
}

EGLSurface hookPlatform(EGLDisplay display, EGLConfig config, void* window, const intptr_t* attrs) {
    return originalPlatform ? recordWindow(display, window, originalPlatform(display, config, window, attrs))
                            : EGL_NO_SURFACE;
}

EGLSurface hookPlatformExt(EGLDisplay display, EGLConfig config, void* window, const EGLint* attrs) {
    return originalPlatformExt ? recordWindow(display, window, originalPlatformExt(display, config, window, attrs))
                               : EGL_NO_SURFACE;
}

EGLBoolean hookDestroySurface(EGLDisplay display, EGLSurface surface) {
    if (!originalDestroy) return EGL_FALSE;
    const EGLBoolean result = originalDestroy(display, surface);
    if (result == EGL_TRUE) {
        std::lock_guard<std::mutex> lock(windowMutex);
        if (windowDisplay == display && windowSurface == surface) {
            windowDisplay = EGL_NO_DISPLAY;
            windowSurface = EGL_NO_SURFACE;
            exactGameSurface.store(EGL_NO_SURFACE, std::memory_order_release);
            counterEpoch.fetch_add(1, std::memory_order_release);
            eglUnlocked.store(false, std::memory_order_relaxed);
            epoch.fetch_add(1, std::memory_order_release);
        }
    }
    return result;
}

struct Entry {
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLSurface surface = EGL_NO_SURFACE;
    bool game = false;
    bool testZero = true;
    bool forcedZero = false;
    EGLint gameInterval = 1; // EGL default for a newly created window surface
};
struct RenderState {
    std::array<Entry, 4> entries{};
    unsigned next = 0;
    uint32_t surfaceEpoch = 0;
    uint32_t fpsEpoch = 0;
    EGLSurface measuredSurface = EGL_NO_SURFACE;
    bool inSwap = false;
    fps::Meter meter;
};
thread_local RenderState render;

Entry& entryFor(EGLDisplay display, EGLSurface surface) {
    const uint32_t generation = epoch.load(std::memory_order_acquire);
    if (render.surfaceEpoch != generation) {
        render.entries = {};
        render.next = 0;
        render.surfaceEpoch = generation;
        render.measuredSurface = EGL_NO_SURFACE;
    }
    for (auto& e : render.entries) {
        if (e.display == display && e.surface == surface) return e;
    }
    auto& e = render.entries[render.next++ % render.entries.size()];
    e = Entry{display, surface};
    const uint64_t size = dimensions.load(std::memory_order_relaxed);
    const EGLSurface exact = exactGameSurface.load(std::memory_order_acquire);
    if (exact != EGL_NO_SURFACE) {
        e.game = exact == surface;
        return e;
    }
    // Some Bedrock builds create the EGL window before this hook (e.g. enabling only
    // the counter in-game). In that case use a size match on a back-buffered surface.
    EGLint width = 0, height = 0, buffer = 0;
    e.game = size != 0 && eglQuerySurface(display, surface, EGL_WIDTH, &width) == EGL_TRUE
            && eglQuerySurface(display, surface, EGL_HEIGHT, &height) == EGL_TRUE
            && width == static_cast<EGLint>(size >> 32) && height == static_cast<EGLint>(size)
            && eglQuerySurface(display, surface, EGL_RENDER_BUFFER, &buffer) == EGL_TRUE
            && buffer == EGL_BACK_BUFFER;
    return e;
}

bool supportsIntervalZero(EGLDisplay display, EGLSurface surface) {
    EGLint id = 0, count = 0, min = 1;
    EGLConfig config{};
    if (!eglQuerySurface(display, surface, EGL_CONFIG_ID, &id) || id <= 0) return false;
    const EGLint filter[] = {EGL_CONFIG_ID, id, EGL_NONE};
    return eglChooseConfig(display, filter, &config, 1, &count) && count == 1
            && eglGetConfigAttrib(display, config, EGL_MIN_SWAP_INTERVAL, &min) && min == 0;
}

EGLBoolean setInterval(EGLDisplay display, EGLint interval) {
    return originalInterval ? originalInterval(display, interval) : eglSwapInterval(display, interval);
}

EGLBoolean hookInterval(EGLDisplay display, EGLint interval) {
    if (!originalInterval) return EGL_FALSE;
    if (dimensions.load(std::memory_order_relaxed) == 0) return originalInterval(display, interval);
    const EGLSurface surface = eglGetCurrentSurface(EGL_DRAW);
    if (surface == EGL_NO_SURFACE || eglGetCurrentDisplay() != display) return originalInterval(display, interval);
    auto& e = entryFor(display, surface);
    if (!e.game) return originalInterval(display, interval);
    e.gameInterval = interval;
    return originalInterval(display,
            unlock.load(std::memory_order_relaxed) && e.forcedZero ? 0 : interval);
}

void beforeSwap(EGLDisplay display, EGLSurface surface, bool wantUnlock) {
    if (surface == EGL_NO_SURFACE || dimensions.load(std::memory_order_relaxed) == 0) return;
    auto& e = entryFor(display, surface);
    if (!e.game) return;
    if (wantUnlock && e.testZero && !e.forcedZero && eglGetCurrentSurface(EGL_DRAW) == surface) {
        e.testZero = false; // Once per surface lifetime, not once per frame on an unsupported driver.
        e.forcedZero = supportsIntervalZero(display, surface) && setInterval(display, 0) == EGL_TRUE;
        eglUnlocked.store(e.forcedZero, std::memory_order_relaxed);
        if (e.forcedZero) LOGI("EGL interval 0 accepted on the game surface");
        else LOGW("EGL interval 0 unavailable on this game surface; Android display vote still applies");
    } else if (!wantUnlock) {
        if (e.forcedZero && eglGetCurrentSurface(EGL_DRAW) == surface) {
            if (setInterval(display, e.gameInterval) != EGL_TRUE) LOGW("EGL interval restore failed");
            e.forcedZero = false;
            eglUnlocked.store(false, std::memory_order_relaxed);
        }
        e.testZero = true;
    }
}

void countSwap(EGLSurface surface, uint32_t version) {
    if (render.measuredSurface != surface || render.fpsEpoch != version) {
        render.measuredSurface = surface;
        render.fpsEpoch = version;
        render.meter = {};
    }
    const auto reading = render.meter.submitted(monotonicNs());
    if (reading.value == fps::kUnknown) return;
    // Publishing is once per second. Never wait for the HUD on the render thread.
    std::unique_lock<std::mutex> lock(sampleMutex, std::try_to_lock);
    if (lock.owns_lock() && counterEpoch.load(std::memory_order_acquire) == version) {
        latestReading = reading;
        readingEpoch = version;
    }
}

template<class Present>
EGLBoolean swap(EGLDisplay display, EGLSurface surface, Present present) {
    const bool count = counter.load(std::memory_order_relaxed);
    const bool uncap = unlock.load(std::memory_order_relaxed);
    if ((!count && !uncap && !eglUnlocked.load(std::memory_order_relaxed)) || render.inSwap) return present();
    render.inSwap = true; // One sample when a vendor's regular/EXT/KHR wrappers call each other.
    const auto version = counterEpoch.load(std::memory_order_acquire);
    // A same-size offscreen surface is not evidence that this is Minecraft's frame.
    const bool measure = count && surface != EGL_NO_SURFACE
            && surface == exactGameSurface.load(std::memory_order_acquire);
    if (uncap || eglUnlocked.load(std::memory_order_relaxed)) beforeSwap(display, surface, uncap);
    const EGLBoolean result = present();
    if (measure && result == EGL_TRUE && counterEpoch.load(std::memory_order_acquire) == version) {
        countSwap(surface, version);
    }
    render.inSwap = false;
    return result;
}

EGLBoolean hookSwap(EGLDisplay display, EGLSurface surface) {
    return originalSwap ? swap(display, surface, [&] { return originalSwap(display, surface); }) : EGL_FALSE;
}
EGLBoolean hookKhr(EGLDisplay display, EGLSurface surface, const EGLint* rects, EGLint n) {
    return originalKhr ? swap(display, surface, [&] { return originalKhr(display, surface, rects, n); }) : EGL_FALSE;
}
EGLBoolean hookExt(EGLDisplay display, EGLSurface surface, const EGLint* rects, EGLint n) {
    return originalExt ? swap(display, surface, [&] { return originalExt(display, surface, rects, n); }) : EGL_FALSE;
}

bool install() {
    std::lock_guard<std::mutex> lock(installMutex);
    if (installAttempted) return initialized.load(std::memory_order_acquire);
    installAttempted = true;
    glossInitOnce();
    const GHandle egl = GlossOpen("libEGL.so");
    if (!egl) return false;
    auto symbol = [egl](const char* name) { return reinterpret_cast<void*>(GlossSymbol(egl, name, nullptr)); };
    auto hook = [](void* target, auto replacement, auto* original) {
        return target && GlossHook(target, reinterpret_cast<void*>(replacement), reinterpret_cast<void**>(original));
    };
    const auto plain = symbol("eglSwapBuffers");
    const auto khr = symbol("eglSwapBuffersWithDamageKHR");
    const auto ext = symbol("eglSwapBuffersWithDamageEXT");
    const bool plainOk = hook(plain, hookSwap, &originalSwap);
    const bool khrOk = khr != plain && hook(khr, hookKhr, &originalKhr);
    const bool extOk = ext != plain && ext != khr && hook(ext, hookExt, &originalExt);
    const bool usable = plainOk || khrOk || extOk;
    const bool intervalOk = usable && hook(symbol("eglSwapInterval"), hookInterval, &originalInterval);
    // Only record exact matches if we can also discard them when EGL destroys the surface.
    if (usable && hook(symbol("eglDestroySurface"), hookDestroySurface, &originalDestroy)) {
        const auto create = symbol("eglCreateWindowSurface");
        const auto platform = symbol("eglCreatePlatformWindowSurface");
        const auto platformExt = symbol("eglCreatePlatformWindowSurfaceEXT");
        hook(create, hookCreateWindow, &originalCreate);
        if (platform != create) hook(platform, hookPlatform, &originalPlatform);
        if (platformExt != create && platformExt != platform) hook(platformExt, hookPlatformExt, &originalPlatformExt);
    }
    initialized.store(usable, std::memory_order_release);
    LOGI("EGL hooks: Swap=%d KHR=%d EXT=%d interval=%d", plainOk, khrOk, extOk, intervalOk);
    return usable;
}
}

extern "C" {
JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeSetGameSurface(JNIEnv* env, jclass, jobject surface, jint w, jint h) {
    ANativeWindow* window = surface != nullptr ? ANativeWindow_fromSurface(env, surface) : nullptr;
    {
        std::lock_guard<std::mutex> lock(windowMutex);
        if (gameWindow != window) {
            if (gameWindow != nullptr) ANativeWindow_release(gameWindow);
            gameWindow = window;
            windowDisplay = EGL_NO_DISPLAY;
            windowSurface = EGL_NO_SURFACE;
            exactGameSurface.store(EGL_NO_SURFACE, std::memory_order_release);
            eglUnlocked.store(false, std::memory_order_relaxed);
            counterEpoch.fetch_add(1, std::memory_order_release);
            epoch.fetch_add(1, std::memory_order_release);
        } else if (window != nullptr) {
            ANativeWindow_release(window);
        }
    }
    const uint64_t size = w > 0 && h > 0 ? (uint64_t(w) << 32) | uint32_t(h) : 0;
    if (dimensions.exchange(size, std::memory_order_relaxed) != size) {
        counterEpoch.fetch_add(1, std::memory_order_release);
        if (exactGameSurface.load(std::memory_order_acquire) == EGL_NO_SURFACE)
            epoch.fetch_add(1, std::memory_order_release);
    }
}
JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeInit(JNIEnv*, jclass) {
    return install() ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeGetFps(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(sampleMutex);
    if (!counter.load(std::memory_order_acquire)
            || readingEpoch != counterEpoch.load(std::memory_order_acquire)) return fps::kUnknown;
    return latestReading.current(monotonicNs());
}
JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeSetCounterEnabled(JNIEnv*, jclass, jboolean enabled) {
    const bool on = enabled == JNI_TRUE;
    if (counter.exchange(on, std::memory_order_relaxed) != on) {
        counterEpoch.fetch_add(1, std::memory_order_release);
    }
}
JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeIsInitialized(JNIEnv*, jclass) {
    return initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeInitUnlock(JNIEnv*, jclass) {
    return install() ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeSetUnlock(JNIEnv*, jclass, jboolean enabled) {
    unlock.store(enabled == JNI_TRUE, std::memory_order_relaxed);
}
JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeIsUnlockActive(JNIEnv*, jclass) {
    return unlock.load(std::memory_order_relaxed) && eglUnlocked.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
}
}
