#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>

#include <atomic>
#include <cinttypes>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string_view>

#include "pl/memory/Hook.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "LeviSnaplook"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr std::string_view kCameraApiTypeName = "16VanillaCameraAPI";
constexpr size_t kPerspectiveVtableSlot = 7;

// 1.21.80 VanillaCameraAPI vtable slot 7 (RVA 0x4bae508) forwards to the game's
// perspective option getter:
//   stp x29, x30, [sp, #-0x10]!; mov x29, sp; ldr x0, [x0, #8]; ldr x8, [x0];
//   ldr x8, [x8, #0x648]; blr x8; ldr x8, [x0]; ldr x1, [x8, #0x450];
//   ldp x29, x30, [sp], #0x10; br x1
// The 20-byte prefix occurs exactly once in the 1.21.80 libminecraftpe.so and is
// verified before the native perspective cycle is allowed to hook the slot.
constexpr uint8_t kPerspectiveThunkEntry[] = {
    0xfd, 0x7b, 0xbf, 0xa9, 0xfd, 0x03, 0x00, 0x91, 0x00, 0x04,
    0x40, 0xf9, 0x08, 0x00, 0x40, 0xf9, 0x08, 0x25, 0x43, 0xf9};

std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};
std::atomic<bool> g_snaplookActive{false};
static std::atomic<int> g_targetPerspective{2};  // 1 = сзади, 2 = спереди
// Quick Perspective button override: -1 = off, 0 = first person, 1 = third person back,
// 2 = third person front.
std::atomic<int> g_forcedPerspective{-1};
// Freelook: while true the camera is forced to third person (back) so the
// render camera can orbit the player. The game's own option is never changed,
// so releasing the flag restores the previous view by itself.
std::atomic<bool> g_freelookView{false};
std::atomic<int> g_lastOriginalPerspective{0};
std::mutex g_initMutex;

int (*g_VanillaCameraAPI_getPlayerViewPerspectiveOption_orig)(void *) =
    nullptr;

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
         std::memcmp(reinterpret_cast<const void *>(address), expected,
                     size) == 0;
}

int VanillaCameraAPI_getPlayerViewPerspectiveOption_hook(void *thisPtr) {
  if (!g_VanillaCameraAPI_getPlayerViewPerspectiveOption_orig) {
    return 0;
  }
  const int original =
      g_VanillaCameraAPI_getPlayerViewPerspectiveOption_orig(thisPtr);
  g_lastOriginalPerspective.store(original, std::memory_order_relaxed);
  // Пока удерживается Snaplook, временно принудительно включаем выбранный
  // ракурс. Это работает и из первого лица, и из любого режима третьего лица.
  // После отпускания возвращается исходное значение самой игры.
  if (g_snaplookActive.load(std::memory_order_relaxed)) {
    return g_targetPerspective.load(std::memory_order_relaxed);
  }
  // Freelook: вид сзади (орбита вокруг игрока), приоритет выше кнопки Quick
  // Perspective, но ниже Snaplook.
  if (g_freelookView.load(std::memory_order_relaxed)) {
    return 1;
  }
  // Quick Perspective button: принудительный ракурс, пока игра не сменит свой
  // собственный режим (сброс флага делает Java-обёртка).
  const int forced = g_forcedPerspective.load(std::memory_order_relaxed);
  if (forced >= 0 && forced <= 2) {
    return forced;
  }
  return original;
}

bool ensureCameraHook(const uint8_t *expectedEntry, size_t expectedSize) {
  std::lock_guard<std::mutex> lock(g_initMutex);
  if (g_initialized.load(std::memory_order_acquire)) {
    return true;
  }
  if (g_installAttempted.load(std::memory_order_acquire)) {
    LOGE("VanillaCameraAPI hook installation was already attempted and did not "
         "complete");
    return false;
  }

  const uintptr_t target = pl::memory::resolveVtableFunction(
      kCameraApiTypeName, kPerspectiveVtableSlot, "libminecraftpe.so");
  if (target == 0 || !isExecutable(reinterpret_cast<const void *>(target))) {
    LOGE("Failed to resolve VanillaCameraAPI::getPlayerViewPerspectiveOption: "
         "0x%" PRIxPTR,
         target);
    return false;
  }
  if (expectedEntry != nullptr &&
      !matchesEntry(target, expectedEntry, expectedSize)) {
    LOGE("VanillaCameraAPI slot %zu at 0x%" PRIxPTR
         " did not match the verified profile",
         kPerspectiveVtableSlot, target);
    return false;
  }

  bool expected = false;
  if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                  std::memory_order_acq_rel)) {
    return false;
  }

  if (pl::memory::hook(
          reinterpret_cast<void *>(target),
          reinterpret_cast<void *>(
              VanillaCameraAPI_getPlayerViewPerspectiveOption_hook),
          reinterpret_cast<void **>(
              &g_VanillaCameraAPI_getPlayerViewPerspectiveOption_orig)) != 0 ||
      g_VanillaCameraAPI_getPlayerViewPerspectiveOption_orig == nullptr) {
    LOGE("Failed to install VanillaCameraAPI::getPlayerViewPerspectiveOption "
         "hook at 0x%" PRIxPTR,
         target);
    return false;
  }

  g_initialized.store(true, std::memory_order_release);
  LOGI("Successfully hooked VanillaCameraAPI::getPlayerViewPerspectiveOption");
  return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_SnaplookMod_nativeInit(
    JNIEnv *env, jclass clazz, jboolean verifyV1_21_80Profile) {
  if (g_initialized.load(std::memory_order_acquire)) {
    return JNI_TRUE;
  }

  LOGI("Initializing snaplook mod...");

  // 1.21.80: verify the unique 20-byte VanillaCameraAPI slot 7 thunk prefix
  // before hooking. Legacy 1.26.52 profile keeps its previous unconditional hook.
  const bool verifyProfile = verifyV1_21_80Profile == JNI_TRUE;
  if (!ensureCameraHook(verifyProfile ? kPerspectiveThunkEntry : nullptr,
                        verifyProfile ? sizeof(kPerspectiveThunkEntry) : 0)) {
    LOGE("Failed to hook VanillaCameraAPI");
    return JNI_FALSE;
  }

  LOGI("Snaplook mod initialized successfully");
  return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_SnaplookMod_nativeOnKeyDown(
    JNIEnv *env, jclass clazz) {
  if (!g_initialized.load(std::memory_order_acquire))
    return;
  g_snaplookActive = true;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_SnaplookMod_nativeOnKeyUp(
    JNIEnv *env, jclass clazz) {
  if (!g_initialized.load(std::memory_order_acquire))
    return;
  g_snaplookActive = false;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_SnaplookMod_nativeSetPerspective(
    JNIEnv *env, jclass clazz, jint perspective) {
  g_targetPerspective = (perspective == 2) ? 2 : 1;
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_SnaplookMod_nativeIsActive(
    JNIEnv *env, jclass clazz) {
  return g_snaplookActive.load() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_SnaplookMod_nativeIsInitialized(
    JNIEnv *env, jclass clazz) {
  return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

// Reports whether the shared VanillaCameraAPI perspective getter hook is installed.
JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_CameraPerspectiveMod_nativeIsInitialized(
    JNIEnv *env, jclass clazz) {
  return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

// Installs the shared VanillaCameraAPI perspective getter hook after verifying the
// 1.21.80 slot 7 thunk bytes. Fails closed on any mismatch.
JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_CameraPerspectiveMod_nativeInit(
    JNIEnv *env, jclass clazz) {
  if (!ensureCameraHook(kPerspectiveThunkEntry,
                        sizeof(kPerspectiveThunkEntry))) {
    LOGE("Failed to initialize native camera perspective");
    return JNI_FALSE;
  }
  return JNI_TRUE;
}

// Cycles the forced perspective 0 -> 1 -> 2 -> 0 relative to the game's own option.
// Returns the newly selected option (0..2), or -1 when the hook is not installed.
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_CameraPerspectiveMod_nativeCycle(
    JNIEnv *env, jclass clazz) {
  if (!g_initialized.load(std::memory_order_acquire)) {
    return -1;
  }
  const int original = g_lastOriginalPerspective.load(std::memory_order_relaxed);
  const int forced = g_forcedPerspective.load(std::memory_order_relaxed);
  const int current = (forced >= 0 && forced <= 2) ? forced : original;
  const int next = (current + 1) % 3;
  // Hand control back to the game once the cycle reaches its own option.
  g_forcedPerspective.store(next == original ? -1 : next,
                            std::memory_order_release);
  return next;
}

// Returns the camera to the game's own perspective option.
JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_CameraPerspectiveMod_nativeReset(
    JNIEnv *env, jclass clazz) {
  g_forcedPerspective.store(-1, std::memory_order_release);
}

// Freelook: force/release third-person-back while the free camera is on.
JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_CameraPerspectiveMod_nativeSetFreelookView(
    JNIEnv *env, jclass clazz, jboolean enabled) {
  g_freelookView.store(enabled == JNI_TRUE, std::memory_order_release);
}
}
