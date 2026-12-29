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

#include "common/synthetic_attack.h"
#include "pl/memory/Hook.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "LeviAttackCps"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// 1.21.80 attack CPS sources.
//
// LocalPlayer::swing() is the client-side hook the game invokes for an
// attack click that reaches the target/block resolution (entity hit, block
// mining). The legacy 1.26.52 preloader uses the same semantic, but its
// signature no longer matches this build. The LocalPlayer primary vtable slot
// below and the 48-byte entry prefix were verified against 1.21.80
// libminecraftpe.so; the full entry prefix occurs exactly once in that library.
//
// On touch, the attack buttons registered in MinecraftInputHandler
// (button.destroy_or_attack -> action id 0x44, button.build_or_attack and
// button.build_or_attack_or_block_select -> action id 0x60) invoke the shared
// action handler at RVA 0x5efd0b4(client, &actionId, source, context) before
// any target is resolved. When nothing is targeted the game can skip
// LocalPlayer::swing(), so an air tap produced no event for the swing hook.
// The action handler entry is located relative to the verified
// LocalPlayer::swing address, its 48-byte prefix is byte-verified (also unique
// in libminecraftpe.so), and only the two attack action ids are counted;
// interact/build buttons (0x90, 0xb0, 0x94) are ignored.
//
// Both hooks only increment a monotonic sequence counter and immediately call
// the original function. They perform no JNI calls, allocation or locking on
// the game thread. Java polls the counter and correlates each new native
// attack with an unused touch-down edge (or a primary mouse press), so holding
// the attack button does not count every auto-swing, unrelated touches are
// never counted, and a single press that trips both hooks is still counted
// once. Installation is attempted at most once (CAS) and only after resolving
// and byte-verifying the profiles; otherwise it fails closed.
constexpr const char *kLocalPlayerTypeName = "11LocalPlayer";
constexpr size_t kLocalPlayerSwingVtableSlot = 112;
constexpr uintptr_t kLocalPlayerSwingRva = 0x6543f10;
constexpr uintptr_t kTouchAttackActionRva = 0x5efd0b4;
constexpr int32_t kActionDestroyOrAttack = 0x44;
constexpr int32_t kActionBuildOrAttack = 0x60;

constexpr uint8_t kLocalPlayerSwingEntry[] = {
    0xff, 0xc3, 0x01, 0xd1, 0xfd, 0x7b, 0x05, 0xa9,
    0xfd, 0x43, 0x01, 0x91, 0xf4, 0x4f, 0x06, 0xa9,
    0x54, 0xd0, 0x3b, 0xd5, 0xf3, 0x03, 0x00, 0xaa,
    0x88, 0x16, 0x40, 0xf9, 0xa8, 0x83, 0x1f, 0xf8,
    0x3c, 0x39, 0x26, 0x95, 0xe0, 0x03, 0x13, 0xaa,
    0x2b, 0xfc, 0xff, 0x97, 0x40, 0x04, 0x00, 0xb4,
};

constexpr uint8_t kTouchAttackActionEntry[] = {
    0xff, 0x43, 0x05, 0xd1, 0xfd, 0x7b, 0x0f, 0xa9,
    0xfd, 0xc3, 0x03, 0x91, 0xfc, 0x6f, 0x10, 0xa9,
    0xfa, 0x67, 0x11, 0xa9, 0xf8, 0x5f, 0x12, 0xa9,
    0xf6, 0x57, 0x13, 0xa9, 0xf4, 0x4f, 0x14, 0xa9,
    0x57, 0xd0, 0x3b, 0xd5, 0xfc, 0x03, 0x03, 0xaa,
    0xe8, 0x16, 0x40, 0xf9, 0xf5, 0x03, 0x02, 0xaa,
};

// 1.26.60: LocalPlayer primary vtable slot 110 (slot 112 on 1.21.80 - the
// LocalPlayer vtable gained two extra entries before swing in 1.26.60) is
// LocalPlayerSwing at RVA 0xaf60d78 (BedrockTools LocalPlayerSwing). Its
// signature gained two int arguments (x1, x2) which must be forwarded
// unchanged. The shared touch attack action handler is at RVA 0x9b6db54 (the
// button.destroy_or_attack lambda at RVA 0x9b6bbd4 calls it through the BL at
// RVA 0x9b6bc68) and keeps the same (client, &actionId, source, context)
// signature as 1.21.80.
constexpr size_t kLocalPlayerSwingVtableSlot60 = 110;
constexpr uintptr_t kLocalPlayerSwingRva60 = 0xaf60d78;
constexpr uintptr_t kTouchAttackActionRva60 = 0x9b6db54;
constexpr uint8_t kLocalPlayerSwingEntry60[] = {
    0xff, 0xc3, 0x02, 0xd1, 0xfd, 0x7b, 0x07, 0xa9,
    0xf7, 0x43, 0x00, 0xf9, 0xf6, 0x57, 0x09, 0xa9,
    0xf4, 0x4f, 0x0a, 0xa9, 0xfd, 0xc3, 0x01, 0x91,
    0x57, 0xd0, 0x3b, 0xd5, 0xf5, 0x03, 0x02, 0x2a,
    0xf6, 0x03, 0x01, 0x2a, 0xe8, 0x16, 0x40, 0xf9,
    0xf4, 0x03, 0x00, 0xaa, 0xa8, 0x83, 0x1f, 0xf8,
};
constexpr uint8_t kTouchAttackActionEntry60[] = {
    0xff, 0x03, 0x06, 0xd1, 0xfd, 0x7b, 0x12, 0xa9,
    0xfc, 0x6f, 0x13, 0xa9, 0xfa, 0x67, 0x14, 0xa9,
    0xf8, 0x5f, 0x15, 0xa9, 0xf6, 0x57, 0x16, 0xa9,
    0xf4, 0x4f, 0x17, 0xa9, 0xfd, 0x83, 0x04, 0x91,
    0x5b, 0xd0, 0x3b, 0xd5, 0xf8, 0x03, 0x03, 0xaa,
    0xf5, 0x03, 0x02, 0xaa, 0x68, 0x17, 0x40, 0xf9,
};

using LocalPlayerSwingFn = void (*)(void *);
using LocalPlayerSwingFn60 = void (*)(void *, int, int);
using TouchAttackActionFn = void (*)(void *, const int32_t *, void *, void *);

std::atomic<bool> g_initialized{false};
std::atomic<bool> g_actionHookReady{false};
std::atomic<bool> g_installAttempted{false};
std::atomic<uint32_t> g_attackSequence{0};
std::mutex g_initMutex;
LocalPlayerSwingFn g_localPlayerSwingOrig = nullptr;
LocalPlayerSwingFn60 g_localPlayerSwingOrig60 = nullptr;
TouchAttackActionFn g_touchAttackActionOrig = nullptr;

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

void localPlayerSwingHook(void *self) {
  // Synthetic Auto Clicker attacks are counted through the AutoClicker counter
  // (reported by Java through the AutoClicker click counter), never through the touch edge
  // pairing below.
  if (gSyntheticAttackDepth.load(std::memory_order_relaxed) == 0) {
    g_attackSequence.fetch_add(1, std::memory_order_release);
  }
  if (g_localPlayerSwingOrig != nullptr) {
    g_localPlayerSwingOrig(self);
  }
}

void localPlayerSwingHook60(void *self, int a1, int a2) {
  if (gSyntheticAttackDepth.load(std::memory_order_relaxed) == 0) {
    g_attackSequence.fetch_add(1, std::memory_order_release);
  }
  if (g_localPlayerSwingOrig60 != nullptr) {
    g_localPlayerSwingOrig60(self, a1, a2);
  }
}

uintptr_t moduleBase() {
  struct Query {
    uintptr_t base = 0;
  } query;
  dl_iterate_phdr(
      [](dl_phdr_info *info, size_t, void *data) -> int {
        auto *q = static_cast<Query *>(data);
        const std::string_view path =
            info->dlpi_name != nullptr ? info->dlpi_name : "";
        constexpr std::string_view kSuffix = "libminecraftpe.so";
        if (path.size() >= kSuffix.size() &&
            path.compare(path.size() - kSuffix.size(), kSuffix.size(),
                         kSuffix) == 0) {
          q->base = static_cast<uintptr_t>(info->dlpi_addr);
          return 1;
        }
        return 0;
      },
      &query);
  return query.base;
}

// Runs on the game thread for every touch attack-button action, including taps
// that target nothing (air swings). Only the two attack action ids are counted;
// the Java tracker still requires a fresh touch-down edge for each event.
void touchAttackActionHook(void *client, const int32_t *actionId, void *source,
                           void *context) {
  // Same synthetic-click exclusion as the swing hook above.
  if (gSyntheticAttackDepth.load(std::memory_order_relaxed) == 0
      && actionId != nullptr) {
    const int32_t id = *actionId;
    if (id == kActionDestroyOrAttack || id == kActionBuildOrAttack) {
      g_attackSequence.fetch_add(1, std::memory_order_release);
    }
  }
  if (g_touchAttackActionOrig != nullptr) {
    g_touchAttackActionOrig(client, actionId, source, context);
  }
}

bool ensureLocalPlayerSwingHook() {
  std::lock_guard<std::mutex> lock(g_initMutex);
  if (g_initialized.load(std::memory_order_acquire)) {
    return true;
  }
  if (g_installAttempted.load(std::memory_order_acquire)) {
    LOGE("LocalPlayer::swing hook installation was already attempted and did "
         "not complete");
    return false;
  }

  uintptr_t target = pl::memory::resolveVtableFunction(
      kLocalPlayerTypeName, kLocalPlayerSwingVtableSlot, "libminecraftpe.so");
  const bool profile12180 =
      target != 0 && isExecutable(reinterpret_cast<const void *>(target)) &&
      matchesEntry(target, kLocalPlayerSwingEntry,
                   sizeof(kLocalPlayerSwingEntry));
  if (!profile12180) {
    // 1.26.60: LocalPlayerSwing moved to vtable slot 110 (the vtable gained
    // two entries ahead of it).
    target = pl::memory::resolveVtableFunction(
        kLocalPlayerTypeName, kLocalPlayerSwingVtableSlot60,
        "libminecraftpe.so");
  }
  if (target == 0 || !isExecutable(reinterpret_cast<const void *>(target))) {
    LOGE("Failed to resolve LocalPlayer::swing: 0x%" PRIxPTR, target);
    return false;
  }
  const uintptr_t base = moduleBase();
  const bool profile12660 =
      !profile12180 && base != 0 && target == base + kLocalPlayerSwingRva60 &&
      matchesEntry(target, kLocalPlayerSwingEntry60,
                   sizeof(kLocalPlayerSwingEntry60));
  if (!profile12180 && !profile12660) {
    LOGE("LocalPlayer::swing at 0x%" PRIxPTR
         " did not match a verified profile",
         target);
    return false;
  }
  if (profile12660) {
    // The touch attack action handler is located relative to the verified
    // swing address and must match its own verified 1.26.60 prefix (its
    // 48-byte prefix is unique in libminecraftpe.so).
    const uintptr_t actionTarget60 =
        target - kLocalPlayerSwingRva60 + kTouchAttackActionRva60;
    if (target < kLocalPlayerSwingRva60 || actionTarget60 == 0 ||
        !isExecutable(reinterpret_cast<const void *>(actionTarget60)) ||
        !matchesEntry(actionTarget60, kTouchAttackActionEntry60,
                      sizeof(kTouchAttackActionEntry60))) {
      LOGE("Touch attack action handler at 0x%" PRIxPTR
           " did not match the verified 1.26.60 profile",
           actionTarget60);
      return false;
    }
    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(
            expected, true, std::memory_order_acq_rel)) {
      return false;
    }
    if (pl::memory::hook(
            reinterpret_cast<void *>(target),
            reinterpret_cast<void *>(localPlayerSwingHook60),
            reinterpret_cast<void **>(&g_localPlayerSwingOrig60)) != 0 ||
        g_localPlayerSwingOrig60 == nullptr) {
      LOGE("Failed to install 1.26.60 LocalPlayer::swing hook at 0x%" PRIxPTR,
           target);
      return false;
    }
    if (pl::memory::hook(reinterpret_cast<void *>(actionTarget60),
                         reinterpret_cast<void *>(touchAttackActionHook),
                         reinterpret_cast<void **>(&g_touchAttackActionOrig)) != 0 ||
        g_touchAttackActionOrig == nullptr) {
      // Target/block swings are still counted by the swing hook; air taps stay
      // uncounted rather than being guessed from touch input.
      LOGE("Failed to install 1.26.60 touch attack action hook at 0x%" PRIxPTR,
           actionTarget60);
    } else {
      g_actionHookReady.store(true, std::memory_order_release);
      LOGI("Successfully hooked 1.26.60 touch attack action handler at 0x%"
           PRIxPTR,
           actionTarget60);
    }
    g_initialized.store(true, std::memory_order_release);
    LOGI("Successfully hooked LocalPlayerSwing (1.26.60) at 0x%" PRIxPTR,
         target);
    return true;
  }

  // The touch attack action handler is located from the already verified
  // swing address and must match its own verified 1.21.80 prefix.
  const uintptr_t actionTarget =
      target - kLocalPlayerSwingRva + kTouchAttackActionRva;
  if (target < kLocalPlayerSwingRva || actionTarget == 0 ||
      !isExecutable(reinterpret_cast<const void *>(actionTarget)) ||
      !matchesEntry(actionTarget, kTouchAttackActionEntry,
                    sizeof(kTouchAttackActionEntry))) {
    LOGE("Touch attack action handler at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         actionTarget);
    return false;
  }

  bool expected = false;
  if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                  std::memory_order_acq_rel)) {
    return false;
  }

  if (pl::memory::hook(reinterpret_cast<void *>(target),
                       reinterpret_cast<void *>(localPlayerSwingHook),
                       reinterpret_cast<void **>(&g_localPlayerSwingOrig)) != 0 ||
      g_localPlayerSwingOrig == nullptr) {
    LOGE("Failed to install LocalPlayer::swing hook at 0x%" PRIxPTR, target);
    return false;
  }

  if (pl::memory::hook(reinterpret_cast<void *>(actionTarget),
                       reinterpret_cast<void *>(touchAttackActionHook),
                       reinterpret_cast<void **>(&g_touchAttackActionOrig)) != 0 ||
      g_touchAttackActionOrig == nullptr) {
    // Target/block swings are still counted by the swing hook; air taps stay
    // uncounted rather than being guessed from touch input.
    LOGE("Failed to install touch attack action hook at 0x%" PRIxPTR,
         actionTarget);
  } else {
    g_actionHookReady.store(true, std::memory_order_release);
    LOGI("Successfully hooked touch attack action handler at 0x%" PRIxPTR,
         actionTarget);
  }

  g_initialized.store(true, std::memory_order_release);
  LOGI("Successfully hooked LocalPlayer::swing for attack CPS");
  return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AttackCpsMod_nativeEnsureHook(
    JNIEnv *env, jclass clazz, jboolean verifyV1_21_80Profile) {
  // This module only ships the byte-verified 1.21.80 profile. Other versions
  // keep the legacy preloader attack hook; never install unverified bytes.
  if (verifyV1_21_80Profile != JNI_TRUE) {
    LOGE("Attack CPS hook refused without the verified 1.21.80 profile");
    return JNI_FALSE;
  }
  return ensureLocalPlayerSwingHook() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AttackCpsMod_nativeIsHookAvailable(
    JNIEnv *env, jclass clazz) {
  return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AttackCpsMod_nativeGetAttackSequence(
    JNIEnv *env, jclass clazz) {
  return static_cast<jint>(
      g_attackSequence.load(std::memory_order_acquire));
}
}
