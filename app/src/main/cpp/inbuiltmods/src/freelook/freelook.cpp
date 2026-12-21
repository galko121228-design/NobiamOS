#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <link.h>

#include <atomic>
#include <cmath>
#include <cinttypes>
#include <cstdint>
#include <cstring>
#include <jni.h>
#include <mutex>

#include "pl/memory/Hook.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "LeviFreelook"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// Render-only Freelook for 1.21.80.
//
// The render camera is stored in the ECS RenderCamera component (id
// 0xd51f40fd). Each frame LevelRenderer::renderCamera (LevelRenderer vtable
// slot 0xe0, Ghidra 0x0755aef0) writes:
//   +0x38..+0x40  camera position (vanilla third-person camera)
//   +0x44         aspect/fov
//   +0x28..+0x34  camera orientation
// The orientation is produced by a single call to the quaternion builder
// FUN_061a1290(component, direction, up) with direction = playerPos - cameraPos,
// where playerPos (FUN_061a8f58(LocalPlayer)) is the head pivot and the vector
// length is the vanilla third-person distance R.
//
// We hook that quaternion builder (inline hook, verified BL target) and act only
// when the return address is the verified call site inside LevelRenderer: the
// component pointer is then the RenderCamera itself, the incoming direction is
// the real look direction, and cameraPos + direction is the head pivot.
// While Freelook is active we replace the camera position and orientation with
//   newCamPos = pivot - forward(camYaw, camPitch) * R
//   newDir    = forward(camYaw, camPitch) * R
// The player's real rotation, the actor head/model rotation (which reads the
// actor rotation component directly), movement direction and server-bound view
// packets are never touched. camYaw/camPitch change only through finger deltas
// delivered by JNI, so a stopped finger means a stopped camera.

constexpr const char *kLevelRendererTypeName = "13LevelRenderer";
constexpr size_t kLevelRendererRenderVtableSlot = 0xe0 / 8;  // slot 28

// Offsets (Ghidra VA space, both inside the verified 1.21.80 profile):
//   FUN_0755aef0 + 0x6e0 -> BL FUN_061a1290
//   return address after that BL = FUN_0755aef0 + 0x6e4
constexpr uintptr_t kCameraDirCallOffset = 0x6e0;
constexpr uintptr_t kCameraDirReturnOffset = 0x6e4;
constexpr size_t kRenderCameraPositionOffset = 0x38;

constexpr float kDegToRad = 0.017453292f;
constexpr float kRadToDeg = 57.2957795f;
// Vanilla clamps pitch near +/-90 degrees; 89.9 keeps the forward/up basis
// non-degenerate for the game's quaternion builder (no flips, no gimbal lock).
constexpr float kMaxPitchDegrees = 89.9f;

// 1.21.80 LevelRenderer vtable slot 0xe0 (RVA 0x745aef0). The 64-byte entry is
// verified before hooking and occurs exactly once in libminecraftpe.so.
constexpr uint8_t kLevelRendererRenderEntry[] = {
    0xe8, 0x0f, 0x19, 0xfc, 0xfd, 0x7b, 0x01, 0xa9,
    0xfd, 0x43, 0x00, 0x91, 0xfc, 0x6f, 0x02, 0xa9,
    0xfa, 0x67, 0x03, 0xa9, 0xf8, 0x5f, 0x04, 0xa9,
    0xf6, 0x57, 0x05, 0xa9, 0xf4, 0x4f, 0x06, 0xa9,
    0xff, 0x83, 0x0c, 0xd1, 0x58, 0xd0, 0x3b, 0xd5,
    0xf3, 0x03, 0x00, 0xaa, 0x08, 0x17, 0x40, 0xf9,
    0xe0, 0xe3, 0x04, 0x91, 0xf4, 0x03, 0x05, 0xaa,
    0xf7, 0x03, 0x04, 0xaa, 0xfb, 0x03, 0x03, 0xaa,
};

// 1.21.80 FUN_061a1290 (RVA 0x51a1290): thunk that calls
// FUN_061a0f44(component + 0x28, direction, up) to build the camera quaternion.
// The 48-byte entry occurs exactly once in libminecraftpe.so.
constexpr uint8_t kCameraDirEntry[] = {
    0xff, 0x43, 0x01, 0xd1, 0xfd, 0x7b, 0x03, 0xa9,
    0xfd, 0xc3, 0x00, 0x91, 0xf3, 0x23, 0x00, 0xf9,
    0x53, 0xd0, 0x3b, 0xd5, 0x00, 0xa0, 0x00, 0x91,
    0x68, 0x16, 0x40, 0xf9, 0xa8, 0x83, 0x1f, 0xf8,
    0x20, 0x00, 0x40, 0xfd, 0x21, 0x08, 0x40, 0xbd,
    0xe1, 0x63, 0x00, 0x91, 0x42, 0x00, 0x40, 0xfd,
};

using CameraDirFn = void (*)(void *component, float *direction, float *up);

std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};
std::atomic<bool> g_active{false};
std::atomic<float> g_camYaw{0.0f};
std::atomic<float> g_camPitch{0.0f};
std::atomic<float> g_realYaw{0.0f};
std::atomic<float> g_realPitch{0.0f};
// Set when Freelook is switched on: the first rendered third-person frame
// seeds camYaw/camPitch from the real look direction of that frame. This also
// covers enabling Freelook from first person, where no third-person frame has
// been observed yet.
std::atomic<bool> g_seedFromFrame{false};
std::mutex g_initMutex;

CameraDirFn g_cameraDirOrig = nullptr;
uintptr_t g_expectedReturn = 0;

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

bool matchesEntry(uintptr_t address, const uint8_t *expected, size_t size) {
  return address != 0 &&
         std::memcmp(reinterpret_cast<const void *>(address), expected, size) ==
             0;
}

float wrapYaw(float yaw) {
  yaw = std::fmod(yaw, 360.0f);
  if (yaw < 0.0f) {
    yaw += 360.0f;
  }
  return yaw;
}

float clampPitch(float pitch) {
  if (pitch > kMaxPitchDegrees) {
    return kMaxPitchDegrees;
  }
  if (pitch < -kMaxPitchDegrees) {
    return -kMaxPitchDegrees;
  }
  return pitch;
}

// Render-thread hook around FUN_061a1290(component, direction, up).
void cameraDirHook(void *component, float *direction, float *up) {
  if (!g_cameraDirOrig) {
    return;
  }
  const uintptr_t returnAddress =
      reinterpret_cast<uintptr_t>(__builtin_return_address(0));
  if (component == nullptr || direction == nullptr || up == nullptr ||
      returnAddress != g_expectedReturn) {
    // Other callers of the quaternion builder are unrelated to the camera.
    g_cameraDirOrig(component, direction, up);
    return;
  }

  const float dx = direction[0];
  const float dy = direction[1];
  const float dz = direction[2];
  const float distance = std::sqrt(dx * dx + dy * dy + dz * dz);
  if (!std::isfinite(distance) || !(distance > 1e-3f)) {
    // Camera is still on the pivot (first-person / transition frame).
    g_cameraDirOrig(component, direction, up);
    return;
  }

  // direction = playerHeadPivot - vanillaCameraPos is the player's real look
  // direction. Track it every frame so Freelook can start from the real
  // rotation even when the real player turned between frames.
  // Game convention (FUN_07584e48, verified against its cos/sin calls):
  //   forward(yaw, pitch) = (-sin(yaw)*cos(pitch), -sin(pitch), cos(yaw)*cos(pitch))
  // Inverse: yaw = atan2(-x, z), pitch = asin(-y).
  const float realYaw = wrapYaw(std::atan2(-dx, dz) * kRadToDeg);
  const float yRatio = -dy / distance;
  const float realPitch =
      std::asin(yRatio > 1.0f ? 1.0f : (yRatio < -1.0f ? -1.0f : yRatio)) *
      kRadToDeg;
  const bool realValid =
      std::isfinite(realYaw) && std::isfinite(realPitch);
  if (realValid) {
    g_realYaw.store(realYaw, std::memory_order_relaxed);
    g_realPitch.store(realPitch, std::memory_order_relaxed);
  }

  if (!g_active.load(std::memory_order_acquire)) {
    g_cameraDirOrig(component, direction, up);
    return;
  }

  float yaw = g_camYaw.load(std::memory_order_relaxed);
  float pitch = g_camPitch.load(std::memory_order_relaxed);
  if (g_seedFromFrame.exchange(false, std::memory_order_acq_rel) &&
      realValid) {
    // Start the orbit from the player's real rotation on the first
    // third-person frame after activation.
    yaw = realYaw;
    pitch = realPitch;
    g_camYaw.store(yaw, std::memory_order_relaxed);
    g_camPitch.store(pitch, std::memory_order_relaxed);
  }
  pitch = clampPitch(pitch);
  if (!std::isfinite(yaw) || !std::isfinite(pitch)) {
    g_cameraDirOrig(component, direction, up);
    return;
  }

  const float yawRad = yaw * kDegToRad;
  const float pitchRad = pitch * kDegToRad;
  const float cosYaw = std::cos(yawRad);
  const float sinYaw = std::sin(yawRad);
  const float cosPitch = std::cos(pitchRad);
  const float sinPitch = std::sin(pitchRad);
  const float fx = -sinYaw * cosPitch;
  const float fy = -sinPitch;
  const float fz = cosYaw * cosPitch;

  // The vanilla camera position was written to the RenderCamera component just
  // before this call, so pivot = cameraPos + direction. R is the vanilla
  // third-person distance for this frame (it stays constant while orbiting and
  // still honours vanilla camera collision).
  float *position = reinterpret_cast<float *>(
      reinterpret_cast<uint8_t *>(component) + kRenderCameraPositionOffset);
  const float pivotX = position[0] + dx;
  const float pivotY = position[1] + dy;
  const float pivotZ = position[2] + dz;
  if (!std::isfinite(pivotX) || !std::isfinite(pivotY) ||
      !std::isfinite(pivotZ)) {
    g_cameraDirOrig(component, direction, up);
    return;
  }

  position[0] = pivotX - fx * distance;
  position[1] = pivotY - fy * distance;
  position[2] = pivotZ - fz * distance;

  float newDirection[3] = {fx * distance, fy * distance, fz * distance};
  float newUp[3] = {0.0f, 1.0f, 0.0f};
  g_cameraDirOrig(component, newDirection, newUp);
}

bool ensureFreelookHook(bool verifyV1_21_80Profile) {
  std::lock_guard<std::mutex> lock(g_initMutex);
  if (g_initialized.load(std::memory_order_acquire)) {
    return true;
  }
  if (g_installAttempted.load(std::memory_order_acquire)) {
    LOGE("Freelook hook installation was already attempted and did not complete");
    return false;
  }

  // This profile is verified only for 1.21.80.x; fail closed everywhere else.
  if (!verifyV1_21_80Profile) {
    LOGE("Freelook profile is only verified for Minecraft 1.21.80.x");
    return false;
  }

  const uintptr_t levelRenderer = pl::memory::resolveVtableFunction(
      kLevelRendererTypeName, kLevelRendererRenderVtableSlot,
      "libminecraftpe.so");
  if (levelRenderer == 0 ||
      !isExecutable(reinterpret_cast<const void *>(levelRenderer)) ||
      !matchesEntry(levelRenderer, kLevelRendererRenderEntry,
                    sizeof(kLevelRendererRenderEntry))) {
    LOGE("LevelRenderer slot %zu at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         kLevelRendererRenderVtableSlot, levelRenderer);
    return false;
  }

  const uintptr_t blSite = levelRenderer + kCameraDirCallOffset;
  if (!isExecutable(reinterpret_cast<const void *>(blSite))) {
    LOGE("Camera quaternion call site 0x%" PRIxPTR " is not executable", blSite);
    return false;
  }
  uint32_t blWord = 0;
  std::memcpy(&blWord, reinterpret_cast<const void *>(blSite), sizeof(blWord));
  if ((blWord & 0xFC000000U) != 0x94000000U) {
    LOGE("Expected BL at 0x%" PRIxPTR ", found 0x%08" PRIx32, blSite, blWord);
    return false;
  }
  const int32_t blImm = static_cast<int32_t>((blWord & 0x03FFFFFFU) << 6) >> 6;
  const uintptr_t cameraDirTarget =
      static_cast<uintptr_t>(static_cast<intptr_t>(blSite) +
                             static_cast<intptr_t>(blImm) * 4);
  if (cameraDirTarget == 0 ||
      !isExecutable(reinterpret_cast<const void *>(cameraDirTarget)) ||
      !matchesEntry(cameraDirTarget, kCameraDirEntry,
                    sizeof(kCameraDirEntry))) {
    LOGE("Camera quaternion builder at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         cameraDirTarget);
    return false;
  }

  bool expected = false;
  if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                  std::memory_order_acq_rel)) {
    return false;
  }

  g_expectedReturn = levelRenderer + kCameraDirReturnOffset;
  if (pl::memory::hook(reinterpret_cast<void *>(cameraDirTarget),
                       reinterpret_cast<void *>(cameraDirHook),
                       reinterpret_cast<void **>(&g_cameraDirOrig)) != 0 ||
      g_cameraDirOrig == nullptr) {
    LOGE("Failed to install camera quaternion hook at 0x%" PRIxPTR,
         cameraDirTarget);
    return false;
  }

  g_initialized.store(true, std::memory_order_release);
  LOGI("Successfully hooked render camera quaternion builder at 0x%" PRIxPTR,
       cameraDirTarget);
  return true;
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FreelookMod_nativeInit(
    JNIEnv *env, jclass clazz, jboolean verifyV1_21_80Profile) {
  if (g_initialized.load(std::memory_order_acquire)) {
    return JNI_TRUE;
  }
  LOGI("Initializing freelook mod...");
  if (!ensureFreelookHook(verifyV1_21_80Profile == JNI_TRUE)) {
    LOGE("Failed to hook freelook render camera path");
    return JNI_FALSE;
  }
  LOGI("Freelook mod initialized successfully");
  return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FreelookMod_nativeOnKeyDown(
    JNIEnv *env, jclass clazz) {
  if (!g_initialized.load(std::memory_order_acquire)) return;
  // Start the orbit from the player's real rotation. The value is the last
  // rotation observed by the render hook (updated every frame while inactive).
  float yaw = g_realYaw.load(std::memory_order_relaxed);
  float pitch = g_realPitch.load(std::memory_order_relaxed);
  if (!std::isfinite(yaw)) yaw = 0.0f;
  if (!std::isfinite(pitch)) pitch = 0.0f;
  g_camYaw.store(wrapYaw(yaw), std::memory_order_relaxed);
  g_camPitch.store(clampPitch(pitch), std::memory_order_relaxed);
  // Re-seed on the first rendered third-person frame as well, so enabling
  // Freelook from first person starts from the real rotation, not a stale one.
  g_seedFromFrame.store(true, std::memory_order_release);
  g_active.store(true, std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FreelookMod_nativeOnKeyUp(
    JNIEnv *env, jclass clazz) {
  g_active.store(false, std::memory_order_release);
  g_seedFromFrame.store(false, std::memory_order_release);
  g_camYaw.store(0.0f, std::memory_order_relaxed);
  g_camPitch.store(0.0f, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FreelookMod_nativeAddDelta(
    JNIEnv *env, jclass clazz, jfloat yawDelta, jfloat pitchDelta) {
  if (!g_active.load(std::memory_order_acquire)) return;
  if (!std::isfinite(yawDelta) || !std::isfinite(pitchDelta)) return;
  // Axes are independent: horizontal drag changes only yaw (0..360) and
  // vertical drag changes only pitch (clamped to +/-90, no flipping).
  const float yaw =
      wrapYaw(g_camYaw.load(std::memory_order_relaxed) + yawDelta);
  const float pitch =
      clampPitch(g_camPitch.load(std::memory_order_relaxed) + pitchDelta);
  g_camYaw.store(yaw, std::memory_order_relaxed);
  g_camPitch.store(pitch, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FreelookMod_nativeResetDelta(
    JNIEnv *env, jclass clazz) {
  // Back to the real rotation (same as before any drag).
  g_seedFromFrame.store(false, std::memory_order_release);
  const float yaw = wrapYaw(g_realYaw.load(std::memory_order_relaxed));
  const float pitch = clampPitch(g_realPitch.load(std::memory_order_relaxed));
  if (std::isfinite(yaw) && std::isfinite(pitch)) {
    g_camYaw.store(yaw, std::memory_order_relaxed);
    g_camPitch.store(pitch, std::memory_order_relaxed);
  }
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FreelookMod_nativeIsActive(
    JNIEnv *env, jclass clazz) {
  return g_active.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FreelookMod_nativeIsInitialized(
    JNIEnv *env, jclass clazz) {
  return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
