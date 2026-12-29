#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <link.h>
#include <sys/uio.h>
#include <unistd.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cinttypes>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <jni.h>
#include <mutex>
#include <string_view>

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

// ---- 1.26.60 option profile ----
// No hooks: the game's own "gfx_field_of_view" OptionFloat object (vtable address point
// base+0x13B56C68, slot 0 = 0xcfac744, ctor 0xcf966b8) is located by scanning rw anonymous
// memory and its value fields (+0x18/+0x1c) are written directly, mirroring libware. While
// zooming the range (+0x10 min, +0x14 max) is widened to 1..170 and restored afterwards.
constexpr uintptr_t kOptionFloatVtableRva60 = 0x13b56c68;
constexpr uintptr_t kOptionFloatSlot0Rva60 = 0xcfac744;
constexpr uintptr_t kOptionFloatCtorRva60 = 0xcf966b8;
constexpr uint8_t kOptionFloatSlot0Entry60[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf3, 0x0b, 0x00, 0xf9, 0xfd, 0x03, 0x00, 0x91, 0x13, 0x04, 0x40, 0xf9};
constexpr uint8_t kOptionFloatCtorEntry60[] = {
    0xff, 0xc3, 0x02, 0xd1, 0xeb, 0x2b, 0x04, 0x6d, 0xe9, 0x23, 0x05, 0x6d, 0xfd, 0x7b, 0x06, 0xa9};
constexpr size_t kFovOptionMinOffset = 0x10;
constexpr size_t kFovOptionMaxOffset = 0x14;
constexpr size_t kFovOptionValueOffset = 0x18;
constexpr size_t kFovOptionValue2Offset = 0x1c;
constexpr size_t kOptionNameHolderField = 0x08;
constexpr size_t kOptionHolderNameOffset = 0x110;
constexpr float kFovRangeMin60 = 30.0f;
constexpr float kFovRangeMax60 = 110.0f;
constexpr float kFovArenaMin60 = 1.0f;
constexpr float kFovArenaMax60 = 170.0f;
constexpr char kFovOptionName[] = "gfx_field_of_view";
constexpr size_t kFovOptionNameLength = 18;

std::atomic<bool> g_option60{false};
std::atomic<uintptr_t> g_fovOption{0};
bool g_fovOptionSaved = false;
float g_fovOptionOriginals[4] = {0.0f, 0.0f, 0.0f, 0.0f};

uintptr_t moduleBase(std::string_view name) {
  struct Query {
    std::string_view name;
    uintptr_t base;
  } query{name, 0};
  dl_iterate_phdr(
      [](dl_phdr_info *info, size_t, void *data) -> int {
        auto *q = static_cast<Query *>(data);
        const std::string_view path = info->dlpi_name != nullptr ? info->dlpi_name : "";
        if (path.size() >= q->name.size() &&
            path.compare(path.size() - q->name.size(), q->name.size(), q->name) == 0) {
          q->base = static_cast<uintptr_t>(info->dlpi_addr);
          return 1;
        }
        return 0;
      },
      &query);
  return query.base;
}

bool safeReadMem(uintptr_t address, void *out, size_t size) {
  if (address < 0x10000 || out == nullptr || size == 0) {
    return false;
  }
  iovec local{out, size};
  iovec remote{reinterpret_cast<void *>(address), size};
  return process_vm_readv(getpid(), &local, 1, &remote, 1, 0) ==
         static_cast<ssize_t>(size);
}

bool safeWriteMem(uintptr_t address, const void *data, size_t size) {
  if (address < 0x10000 || data == nullptr || size == 0) {
    return false;
  }
  iovec local{const_cast<void *>(data), size};
  iovec remote{reinterpret_cast<void *>(address), size};
  return process_vm_writev(getpid(), &local, 1, &remote, 1, 0) ==
         static_cast<ssize_t>(size);
}

bool isOptionFloatProfile60(uintptr_t base) {
  if (base == 0) {
    return false;
  }
  uintptr_t slot0 = 0;
  return safeReadMem(base + kOptionFloatVtableRva60, &slot0, sizeof(slot0)) &&
         slot0 == base + kOptionFloatSlot0Rva60 &&
         matchesEntry(base + kOptionFloatSlot0Rva60, kOptionFloatSlot0Entry60,
                      sizeof(kOptionFloatSlot0Entry60)) &&
         matchesEntry(base + kOptionFloatCtorRva60, kOptionFloatCtorEntry60,
                      sizeof(kOptionFloatCtorEntry60));
}

bool fovOptionMatches(uintptr_t object, uintptr_t vptr) {
  uintptr_t holder = 0;
  if (!safeReadMem(object + kOptionNameHolderField, &holder, sizeof(holder)) ||
      holder == 0 || (holder & 7) != 0) {
    return false;
  }
  uint8_t raw[24] = {0};
  if (!safeReadMem(holder + kOptionHolderNameOffset, raw, sizeof(raw))) {
    return false;
  }
  const uint8_t first = raw[0];
  if ((first & 1) == 0) {
    if (static_cast<size_t>(first >> 1) != kFovOptionNameLength ||
        std::memcmp(raw + 1, kFovOptionName, kFovOptionNameLength) != 0) {
      return false;
    }
  } else {
    uint64_t length = 0;
    uint64_t pointer = 0;
    std::memcpy(&length, raw + 8, sizeof(length));
    std::memcpy(&pointer, raw + 16, sizeof(pointer));
    if (length != kFovOptionNameLength || pointer < 0x10000) {
      return false;
    }
    char name[24] = {0};
    if (!safeReadMem(static_cast<uintptr_t>(pointer), name, kFovOptionNameLength) ||
        std::memcmp(name, kFovOptionName, kFovOptionNameLength) != 0) {
      return false;
    }
  }
  uintptr_t confirmedVptr = 0;
  if (!safeReadMem(object, &confirmedVptr, sizeof(confirmedVptr)) ||
      confirmedVptr != vptr) {
    return false;
  }
  float range[2] = {0.0f, 0.0f};
  if (!safeReadMem(object + kFovOptionMinOffset, range, sizeof(range))) {
    return false;
  }
  return range[0] == kFovRangeMin60 && range[1] == kFovRangeMax60;
}

uintptr_t findFovOption(uintptr_t base) {
  const uintptr_t vptr = base + kOptionFloatVtableRva60;
  FILE *maps = std::fopen("/proc/self/maps", "r");
  if (maps == nullptr) {
    return 0;
  }
  constexpr size_t kChunk = 16 * 1024;
  std::array<uint8_t, kChunk> buffer{};
  uintptr_t found = 0;
  char line[512];
  while (found == 0 && std::fgets(line, sizeof(line), maps) != nullptr) {
    unsigned long start = 0;
    unsigned long end = 0;
    char perms[8] = {0};
    if (std::sscanf(line, "%lx-%lx %7s", &start, &end, perms) != 3) {
      continue;
    }
    if (perms[0] != 'r' || perms[1] != 'w' || perms[2] != 'p') {
      continue;
    }
    if (std::strstr(line, ".so") != nullptr || std::strstr(line, "/dev/") != nullptr ||
        std::strstr(line, "[stack") != nullptr) {
      continue;
    }
    if (end <= start || end - start > 0x10000000UL || start < 0x10000UL) {
      continue;
    }
    uintptr_t cursor = static_cast<uintptr_t>(start);
    const uintptr_t limit = static_cast<uintptr_t>(end);
    while (cursor < limit && found == 0) {
      const size_t want =
          static_cast<size_t>(limit - cursor) < kChunk
              ? static_cast<size_t>(limit - cursor)
              : kChunk;
      if (!safeReadMem(cursor, buffer.data(), want)) {
        cursor += 0x1000;
        continue;
      }
      for (size_t offset = 0; offset + 8 <= want; offset += 8) {
        uintptr_t word = 0;
        std::memcpy(&word, buffer.data() + offset, sizeof(word));
        if (word == vptr && fovOptionMatches(cursor + offset, vptr)) {
          found = cursor + offset;
          break;
        }
      }
      cursor += want;
    }
  }
  std::fclose(maps);
  return found;
}

// Caller holds g_stateMutex.
bool resolveFovOptionLocked() {
  const uintptr_t base = moduleBase("libminecraftpe.so");
  if (!isOptionFloatProfile60(base)) {
    return false;
  }
  const uintptr_t vptr = base + kOptionFloatVtableRva60;
  uintptr_t option = g_fovOption.load(std::memory_order_acquire);
  if (option != 0 && fovOptionMatches(option, vptr)) {
    return true;
  }
  option = findFovOption(base);
  if (option == 0) {
    g_fovOption.store(0, std::memory_order_release);
    return false;
  }
  g_fovOption.store(option, std::memory_order_release);
  return true;
}

// Caller holds g_stateMutex and g_fovOptionSaved is true.
bool writeFovTargetLocked() {
  const uintptr_t option = g_fovOption.load(std::memory_order_acquire);
  if (option == 0) {
    return false;
  }
  const float baseFov = g_fovOptionOriginals[2];
  const double scale = std::clamp(
      static_cast<double>(g_zoomLevel) / kZoomReferenceFov, 0.05, 4.0);
  float target = static_cast<float>(static_cast<double>(baseFov) * scale);
  if (!std::isfinite(target)) {
    target = baseFov;
  }
  target = std::clamp(target, kFovArenaMin60, kFovArenaMax60);
  const float values[2] = {target, target};
  return safeWriteMem(option + kFovOptionValueOffset, values, sizeof(values));
}

bool setFovOptionZoomLocked(bool enable) {
  if (!resolveFovOptionLocked()) {
    return false;
  }
  const uintptr_t option = g_fovOption.load(std::memory_order_acquire);
  if (enable) {
    if (!g_fovOptionSaved) {
      float fields[4] = {0.0f, 0.0f, 0.0f, 0.0f};
      if (!safeReadMem(option + kFovOptionMinOffset, fields, sizeof(fields)) ||
          !std::isfinite(fields[2])) {
        return false;
      }
      g_fovOptionOriginals[0] = kFovRangeMin60;
      g_fovOptionOriginals[1] = kFovRangeMax60;
      g_fovOptionOriginals[2] = fields[2];
      g_fovOptionOriginals[3] = fields[3];
      g_fovOptionSaved = true;
      const float arena[2] = {kFovArenaMin60, kFovArenaMax60};
      if (!safeWriteMem(option + kFovOptionMinOffset, arena, sizeof(arena))) {
        g_fovOptionSaved = false;
        return false;
      }
    }
    return writeFovTargetLocked();
  }
  if (!g_fovOptionSaved) {
    return true;
  }
  const bool restored = safeWriteMem(option + kFovOptionMinOffset, g_fovOptionOriginals,
                                     sizeof(g_fovOptionOriginals));
  g_fovOptionSaved = false;
  return restored;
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

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeInitOption60(
    JNIEnv *env, jclass clazz) {
  if (g_initialized.load(std::memory_order_acquire)) {
    return JNI_TRUE;
  }
  std::lock_guard<std::mutex> lock(g_initMutex);
  if (g_initialized.load(std::memory_order_acquire)) {
    return JNI_TRUE;
  }
  const uintptr_t base = moduleBase("libminecraftpe.so");
  if (!isOptionFloatProfile60(base)) {
    LOGE("OptionFloat vtable/ctor did not match the 1.26.60 profile");
    return JNI_FALSE;
  }
  const uintptr_t option = findFovOption(base);
  if (option == 0) {
    LOGI("gfx_field_of_view option not found yet");
    return JNI_FALSE;
  }
  g_fovOption.store(option, std::memory_order_release);
  g_option60.store(true, std::memory_order_release);
  g_initialized.store(true, std::memory_order_release);
  LOGI("Zoom ready (1.26.60 option profile, gfx_field_of_view 0x%llx)",
       static_cast<unsigned long long>(option));
  return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ZoomMod_nativeOnKeyDown(
    JNIEnv *env, jclass clazz) {
  if (!g_initialized.load(std::memory_order_acquire)) return;

  std::lock_guard<std::mutex> lock(g_stateMutex);
  if (g_zoomKeyDown) return;
  g_zoomKeyDown = true;

  if (g_option60.load(std::memory_order_acquire)) {
    if (!setFovOptionZoomLocked(true)) {
      g_zoomKeyDown = false;
      LOGE("gfx_field_of_view option is not available");
    }
    return;
  }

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

  if (g_option60.load(std::memory_order_acquire)) {
    setFovOptionZoomLocked(false);
    return;
  }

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

  if (g_option60.load(std::memory_order_acquire)) {
    if (g_fovOptionSaved) {
      writeFovTargetLocked();
    }
    return;
  }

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
  if (g_zoomKeyDown && g_option60.load(std::memory_order_acquire) && g_fovOptionSaved) {
    writeFovTargetLocked();
  }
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
