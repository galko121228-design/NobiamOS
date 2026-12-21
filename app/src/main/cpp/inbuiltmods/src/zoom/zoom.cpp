#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <link.h>
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cinttypes>
#include <cstdint>
#include <cstring>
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
constexpr double kQ32Scale = 4294967296.0;
constexpr uint64_t kUnitScaleQ32 = 1ULL << 32;
// ZoomOverlay maps 0..100% to 1x..4x around this reference value, expressed
// in the legacy Q32.32-radian units. On 1.21.80 it is converted to a scale
// factor applied to the FOV returned by the game's own calculator.
constexpr double kZoomReferenceFov = 5360000000.0;

// 1.21.80 CameraAPI vtable slot 6 (thunk entry RVA 0x4bad51c) forwards to the
// game's tryGetFOV. The thunk itself is not used by the renderer, so it is only
// used as a verified anchor to locate the real FOV calculator below.
constexpr uint8_t kTryGetFovThunkEntry[] = {
    0xfd, 0x7b, 0xbd, 0xa9, 0xf5, 0x0b, 0x00, 0xf9, 0xfd, 0x03, 0x00, 0x91,
    0xf4, 0x4f, 0x02, 0xa9, 0xf3, 0x03, 0x00, 0xaa, 0x00, 0x04, 0x40, 0xf9,
    0x08, 0x00, 0x40, 0xf9, 0x08, 0x5d, 0x43, 0xf9};
constexpr size_t kV1_21_80TryGetFovVtableSlot = 6;
constexpr size_t kLegacyTryGetFovVtableSlot = 7;
// Offset of the verified `bl 0x7430dec` at the end of the slot 6 thunk.
constexpr size_t kTryGetFovToFovCalculatorBlOffset = 0x68;

// 1.21.80 camera FOV calculator (RVA 0x7430dec, Ghidra 0x7530dec), called
// directly by the projection-matrix builder and by tryGetFOV. It takes the
// dynamic FOV modifier in s0, the player/camera state in x0 and flags in x1,
// and returns the effective FOV in degrees. This 32-byte prefix occurs exactly
// once in the 1.21.80 libminecraftpe.so.
constexpr uint8_t kFovDegreesEntry[] = {
    0xff, 0xc3, 0x01, 0xd1, 0xea, 0x13, 0x00, 0xfd, 0xe9, 0x23, 0x03, 0x6d,
    0xfd, 0x7b, 0x04, 0xa9, 0xfd, 0x03, 0x01, 0x91, 0xf6, 0x57, 0x05, 0xa9,
    0xf4, 0x4f, 0x06, 0xa9, 0x08, 0x40, 0x20, 0x1e};

std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};
// True only when the verified 1.21.80 path (degrees, multiplicative scale) is
// active. False keeps the legacy 1.26.52 Q32.32 absolute-FOV behavior intact.
std::atomic<bool> g_degreesFovAbi{false};
std::mutex g_initMutex;
std::mutex g_stateMutex;
bool g_zoomKeyDown = false;
bool g_animated = true;
uint64_t g_zoomLevel = 4958000000ULL; // 10% strength, matching the Java default
uint64_t g_lastClientZoom = kDefaultFov;
// 1.21.80: current multiplicative scale in Q32.32 (1.0 == kUnitScaleQ32).
uint64_t g_scaleValue = kUnitScaleQ32;
Transition g_transition;
int g_transitionDuration = 150;

uint64_t (*g_CameraAPI_tryGetFOV_orig)(void *) = nullptr;
float (*g_FovDegrees_orig)(float, void *, uint64_t) = nullptr;

bool matchesEntry(uintptr_t address, const uint8_t *expected, size_t size) {
  return address != 0 &&
         std::memcmp(reinterpret_cast<const void *>(address), expected, size) == 0;
}

bool isExecutable(const void *pointer) {
  struct Query {
    uintptr_t address;
    bool found;
  } query{reinterpret_cast<uintptr_t>(pointer), false};

  dl_iterate_phdr(
      [](dl_phdr_info *info, size_t, void *data) -> int {
        auto *q = static_cast<Query *>(data);
        for (int i = 0; i < info->dlpi_phnum; ++i) {
          const ElfW(Phdr) &phdr = info->dlpi_phdr[i];
          if (phdr.p_type != PT_LOAD || (phdr.p_flags & PF_X) == 0) {
            continue;
          }
          const uintptr_t start = info->dlpi_addr + phdr.p_vaddr;
          if (q->address >= start && q->address < start + phdr.p_memsz) {
            q->found = true;
            return 1;
          }
        }
        return 0;
      },
      &query);
  return query.found;
}

uint64_t targetScaleQ32Locked() {
  const double multiplier = static_cast<double>(g_zoomLevel) / kZoomReferenceFov;
  const double clamped = std::clamp(multiplier, 0.05, 4.0);
  return static_cast<uint64_t>(std::llround(clamped * kQ32Scale));
}

// Legacy 1.26.52 ABI: CameraAPI slot 7 returns the current FOV directly in
// Q32.32 radians. Keep the original absolute-FOV behavior unchanged.
uint64_t CameraAPI_tryGetFOV_hook(void *thisPtr) {
  if (!g_CameraAPI_tryGetFOV_orig) {
    return kDefaultFov;
  }

  const uint64_t original = g_CameraAPI_tryGetFOV_orig(thisPtr);
  std::lock_guard<std::mutex> lock(g_stateMutex);
  if (original != 0) {
    g_lastClientZoom = original;
  }

  const uint64_t fallbackFov = g_lastClientZoom != 0 ? g_lastClientZoom : kDefaultFov;
  bool useTarget = false;
  uint64_t targetFov = fallbackFov;

  if (!g_animated) {
    if (g_zoomKeyDown) {
      useTarget = true;
      targetFov = g_zoomLevel;
    }
  } else if (g_transition.inProgress() || g_zoomKeyDown) {
    g_transition.tick();
    const uint64_t current = g_transition.getCurrent();
    if (current != 0) {
      useTarget = true;
      targetFov = current;
    }
  }

  return useTarget ? targetFov : fallbackFov;
}

// 1.21.80: the game's FOV calculator returns degrees. Scale that value so the
// user's FOV option and the game's dynamic FOV effects are preserved.
float FovDegrees_hook(float fovModifier, void *state, uint64_t flags) {
  if (!g_FovDegrees_orig) {
    return 70.0f;
  }

  const float original = g_FovDegrees_orig(fovModifier, state, flags);
  if (!std::isfinite(original) || original <= 0.0f) {
    return original;
  }

  std::lock_guard<std::mutex> lock(g_stateMutex);
  if (g_transition.inProgress()) {
    g_transition.tick();
    const uint64_t current = g_transition.getCurrent();
    if (current != 0) {
      g_scaleValue = current;
    }
  }

  const double scale = static_cast<double>(g_scaleValue) / kQ32Scale;
  if (!(scale > 0.0) || !std::isfinite(scale) || std::fabs(scale - 1.0) < 1e-6) {
    return original;
  }

  const float scaled = original * static_cast<float>(scale);
  return std::isfinite(scaled) && scaled > 0.0f ? scaled : original;
}

bool findAndHookFovCalculator(bool verifyV1_21_80Profile) {
  std::lock_guard<std::mutex> lock(g_initMutex);
  if (g_initialized.load(std::memory_order_acquire)) {
    return true;
  }
  if (g_installAttempted.load(std::memory_order_acquire)) {
    LOGE("Zoom hook installation was already attempted and did not complete");
    return false;
  }

  if (!verifyV1_21_80Profile) {
    const uintptr_t target = pl::memory::resolveVtableFunction(
        "9CameraAPI", kLegacyTryGetFovVtableSlot, "libminecraftpe.so");
    if (target == 0) {
      LOGE("Failed to resolve legacy CameraAPI::tryGetFOV (slot %zu)",
           kLegacyTryGetFovVtableSlot);
      return false;
    }

    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                    std::memory_order_acq_rel)) {
      return false;
    }
    g_degreesFovAbi.store(false, std::memory_order_release);

    if (pl::memory::hook(
            reinterpret_cast<void *>(target),
            reinterpret_cast<void *>(CameraAPI_tryGetFOV_hook),
            reinterpret_cast<void **>(&g_CameraAPI_tryGetFOV_orig)) != 0 ||
        g_CameraAPI_tryGetFOV_orig == nullptr) {
      LOGE("Failed to install legacy CameraAPI::tryGetFOV hook at 0x%" PRIxPTR,
           target);
      return false;
    }

    LOGI("Successfully hooked legacy CameraAPI::tryGetFOV at 0x%" PRIxPTR,
         target);
    return true;
  }

  // 1.21.80: resolve and verify the CameraAPI slot 6 thunk, then follow its
  // verified BL to the game's real FOV calculator.
  const uintptr_t anchor = pl::memory::resolveVtableFunction(
      "9CameraAPI", kV1_21_80TryGetFovVtableSlot, "libminecraftpe.so");
  if (anchor == 0 ||
      !matchesEntry(anchor, kTryGetFovThunkEntry, sizeof(kTryGetFovThunkEntry))) {
    LOGE("CameraAPI slot %zu at 0x%" PRIxPTR
         " did not match the verified 1.21.80 tryGetFOV thunk",
         kV1_21_80TryGetFovVtableSlot, anchor);
    return false;
  }

  const uintptr_t blSite = anchor + kTryGetFovToFovCalculatorBlOffset;
  if (!isExecutable(reinterpret_cast<const void *>(blSite))) {
    LOGE("FOV calculator call site 0x%" PRIxPTR " is not executable", blSite);
    return false;
  }
  uint32_t blWord = 0;
  std::memcpy(&blWord, reinterpret_cast<const void *>(blSite), sizeof(blWord));
  if ((blWord & 0xFC000000U) != 0x94000000U) {
    LOGE("Expected BL at 0x%" PRIxPTR ", found 0x%08" PRIx32, blSite, blWord);
    return false;
  }
  const int32_t blImm =
      static_cast<int32_t>((blWord & 0x03FFFFFFU) << 6) >> 6;
  const uintptr_t target =
      static_cast<uintptr_t>(static_cast<intptr_t>(blSite) +
                             static_cast<intptr_t>(blImm) * 4);
  if (!isExecutable(reinterpret_cast<const void *>(target)) ||
      !matchesEntry(target, kFovDegreesEntry, sizeof(kFovDegreesEntry))) {
    LOGE("FOV calculator at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         target);
    return false;
  }

  bool expected = false;
  if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                  std::memory_order_acq_rel)) {
    return false;
  }
  g_degreesFovAbi.store(true, std::memory_order_release);

  if (pl::memory::hook(
          reinterpret_cast<void *>(target),
          reinterpret_cast<void *>(FovDegrees_hook),
          reinterpret_cast<void **>(&g_FovDegrees_orig)) != 0 ||
      g_FovDegrees_orig == nullptr) {
    LOGE("Failed to install FOV calculator hook at 0x%" PRIxPTR, target);
    return false;
  }

  LOGI("Successfully hooked camera FOV calculator at 0x%" PRIxPTR, target);
  return true;
}
} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeInit(
    JNIEnv *env, jclass clazz, jboolean verifyV1_21_80Profile) {
  if (g_initialized.load(std::memory_order_acquire)) {
    return JNI_TRUE;
  }

  LOGI("Initializing zoom mod...");
  if (!findAndHookFovCalculator(verifyV1_21_80Profile == JNI_TRUE)) {
    LOGE("Failed to hook zoom FOV path");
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

  if (g_degreesFovAbi.load(std::memory_order_acquire)) {
    const uint64_t targetScale = targetScaleQ32Locked();
    const int duration = (g_animated && g_transitionDuration > 0)
                             ? g_transitionDuration
                             : 0;
    g_transition.startTransition(g_scaleValue, targetScale, duration);
    if (duration == 0) {
      g_scaleValue = targetScale;
    }
    return;
  }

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

  if (g_degreesFovAbi.load(std::memory_order_acquire)) {
    const int duration = (g_animated && g_transitionDuration > 0)
                             ? g_transitionDuration
                             : 0;
    g_transition.startTransition(g_scaleValue, kUnitScaleQ32, duration);
    if (duration == 0) {
      g_scaleValue = kUnitScaleQ32;
    }
    return;
  }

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

  if (nextFov == g_zoomLevel) {
    return;
  }
  const uint64_t previousFov = g_zoomLevel;
  g_zoomLevel = nextFov;

  if (g_degreesFovAbi.load(std::memory_order_acquire)) {
    const uint64_t targetScale = targetScaleQ32Locked();
    if (g_animated && g_transitionDuration > 0) {
      g_transition.startTransition(g_scaleValue, targetScale,
                                   g_transitionDuration);
    } else {
      g_scaleValue = targetScale;
    }
    return;
  }

  if (g_animated && g_transitionDuration > 0) {
    g_transition.startTransition(previousFov, nextFov, g_transitionDuration);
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
  if (g_zoomKeyDown && g_degreesFovAbi.load(std::memory_order_acquire) &&
      !g_animated) {
    g_scaleValue = targetScaleQ32Locked();
  }
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeSetTransitionDuration(
    JNIEnv *env, jclass clazz, jint duration) {
  std::lock_guard<std::mutex> lock(g_stateMutex);
  g_transitionDuration = std::clamp(static_cast<int>(duration), 0, 1000);
  g_animated = g_transitionDuration > 0;
  if (!g_animated && g_transition.inProgress()) {
    const uint64_t snapped = g_degreesFovAbi.load(std::memory_order_acquire)
                                 ? (g_zoomKeyDown ? targetScaleQ32Locked()
                                                  : kUnitScaleQ32)
                                 : g_transition.getCurrent();
    g_transition.startTransition(snapped, snapped, 0);
    g_transition.tick();
    if (g_degreesFovAbi.load(std::memory_order_acquire)) {
      g_scaleValue = snapped;
    }
  }
}

JNIEXPORT jlong JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeGetZoomLevel(
    JNIEnv *env, jclass clazz) {
  std::lock_guard<std::mutex> lock(g_stateMutex);
  return static_cast<jlong>(g_zoomLevel);
}

} // extern "C"
