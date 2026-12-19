#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <cinttypes>
#include <cstdint>
#include <jni.h>
#include <mutex>

#include "common/transition.h"
#include "pl/memory/Hook.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "LeviZoom"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {
constexpr uint64_t kDefaultFov = 5360000000ULL;
constexpr uint64_t kMinFov = 1340000000ULL; // 4x zoom
constexpr uint64_t kMaxFov = 6164000000ULL; // modest zoom-out allowance
constexpr uint64_t kScrollStep = 25000000ULL;

std::atomic<bool> g_initialized{false};
std::mutex g_stateMutex;
bool g_zoomKeyDown = false;
bool g_animated = true;
uint64_t g_zoomLevel = 4958000000ULL; // 10% strength, matching the Java default
uint64_t g_lastClientZoom = kDefaultFov;
Transition g_transition;
int g_transitionDuration = 150;

uint64_t (*g_CameraAPI_tryGetFOV_orig)(void *) = nullptr;

uint64_t CameraAPI_tryGetFOV_hook(void *thisPtr) {
  if (!g_CameraAPI_tryGetFOV_orig) {
    return kDefaultFov;
  }

  const uint64_t clientFov = g_CameraAPI_tryGetFOV_orig(thisPtr);
  std::lock_guard<std::mutex> lock(g_stateMutex);

  // Preserve the live game FOV as the value to restore after releasing zoom.
  // A zero return is treated as unavailable rather than fed into a transition.
  if (clientFov != 0) {
    g_lastClientZoom = clientFov;
  }
  const uint64_t fallbackFov = g_lastClientZoom != 0 ? g_lastClientZoom : kDefaultFov;

  if (!g_animated) {
    return g_zoomKeyDown ? g_zoomLevel : fallbackFov;
  }

  if (g_transition.inProgress() || g_zoomKeyDown) {
    g_transition.tick();
    const uint64_t current = g_transition.getCurrent();
    return current != 0 ? current : fallbackFov;
  }

  return fallbackFov;
}

bool findAndHookCameraAPI() {
  const uintptr_t target =
      pl::memory::resolveVtableFunction("9CameraAPI", 7, "libminecraftpe.so");
  if (target == 0) {
    LOGE("Failed to resolve CameraAPI::tryGetFOV: 0x%" PRIxPTR, target);
    return false;
  }

  if (pl::memory::hook(
          reinterpret_cast<void *>(target),
          reinterpret_cast<void *>(CameraAPI_tryGetFOV_hook),
          reinterpret_cast<void **>(&g_CameraAPI_tryGetFOV_orig)) != 0) {
    LOGE("Failed to install CameraAPI::tryGetFOV hook at 0x%" PRIxPTR, target);
    return false;
  }

  LOGI("Successfully hooked CameraAPI::tryGetFOV at 0x%" PRIxPTR, target);
  return true;
}
} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeInit(
    JNIEnv *env, jclass clazz) {
  if (g_initialized.load(std::memory_order_acquire)) {
    return JNI_TRUE;
  }

  LOGI("Initializing zoom mod...");
  if (!findAndHookCameraAPI()) {
    LOGE("Failed to hook CameraAPI");
    return JNI_FALSE;
  }

  g_initialized.store(true, std::memory_order_release);
  LOGI("Zoom mod initialized successfully");
  return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeOnKeyDown(
    JNIEnv *env, jclass clazz) {
  if (!g_initialized.load(std::memory_order_acquire)) return;

  std::lock_guard<std::mutex> lock(g_stateMutex);
  if (g_zoomKeyDown) return;

  g_zoomKeyDown = true;
  const uint64_t currentFov = g_lastClientZoom != 0 ? g_lastClientZoom : kDefaultFov;
  if (g_animated && g_transitionDuration > 0) {
    g_transition.startTransition(currentFov, g_zoomLevel, g_transitionDuration);
  } else {
    g_transition.startTransition(g_zoomLevel, g_zoomLevel, 0);
    g_transition.tick(); // Clear any previous animated transition immediately.
  }
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeOnKeyUp(
    JNIEnv *env, jclass clazz) {
  if (!g_initialized.load(std::memory_order_acquire)) return;

  std::lock_guard<std::mutex> lock(g_stateMutex);
  if (!g_zoomKeyDown) return;

  g_zoomKeyDown = false;
  const uint64_t currentFov = g_lastClientZoom != 0 ? g_lastClientZoom : kDefaultFov;
  if (g_animated && g_transitionDuration > 0) {
    g_transition.startTransition(g_zoomLevel, currentFov, g_transitionDuration);
  } else {
    g_transition.startTransition(currentFov, currentFov, 0);
    g_transition.tick();
  }
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeOnScroll(
    JNIEnv *env, jclass clazz, jfloat delta) {
  if (!g_initialized.load(std::memory_order_acquire) || delta == 0.0f) return;

  std::lock_guard<std::mutex> lock(g_stateMutex);
  if (!g_zoomKeyDown) return;

  uint64_t nextFov = g_zoomLevel;
  if (delta > 0.0f) {
    nextFov = g_zoomLevel > kMinFov + kScrollStep
                  ? g_zoomLevel - kScrollStep
                  : kMinFov;
  } else {
    nextFov = g_zoomLevel < kMaxFov - kScrollStep
                  ? g_zoomLevel + kScrollStep
                  : kMaxFov;
  }

  if (nextFov != g_zoomLevel) {
    if (g_animated && g_transitionDuration > 0) {
      g_transition.startTransition(g_zoomLevel, nextFov, g_transitionDuration);
    }
    g_zoomLevel = nextFov;
  }
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeSetAnimated(
    JNIEnv *env, jclass clazz, jboolean animated) {
  std::lock_guard<std::mutex> lock(g_stateMutex);
  g_animated = animated == JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeIsZooming(
    JNIEnv *env, jclass clazz) {
  std::lock_guard<std::mutex> lock(g_stateMutex);
  return g_zoomKeyDown ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeSetZoomLevel(
    JNIEnv *env, jclass clazz, jlong level) {
  std::lock_guard<std::mutex> lock(g_stateMutex);
  const uint64_t requested = level > 0 ? static_cast<uint64_t>(level) : kDefaultFov;
  g_zoomLevel = std::clamp(requested, kMinFov, kMaxFov);
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeSetTransitionDuration(
    JNIEnv *env, jclass clazz, jint duration) {
  std::lock_guard<std::mutex> lock(g_stateMutex);
  g_transitionDuration = std::clamp(static_cast<int>(duration), 0, 1000);
  g_animated = g_transitionDuration > 0;
  if (!g_animated && g_transition.inProgress()) {
    g_transition.tick();
  }
}

JNIEXPORT jlong JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeGetZoomLevel(
    JNIEnv *env, jclass clazz) {
  std::lock_guard<std::mutex> lock(g_stateMutex);
  return static_cast<jlong>(g_zoomLevel);
}

} // extern "C"
