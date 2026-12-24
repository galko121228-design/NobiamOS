// AutoClicker native module (Minecraft Bedrock 1.21.80, libminecraftpe.so).
//
// Behaviour: while the mod is enabled, Java schedules attack clicks on the
// Android main looper (which is the game/client thread on Bedrock Android -
// the same thread the touch input path dispatches the shared attack action
// handler on). Each click calls the ClientInstance vtable method at RVA
// 0x5efa140 - the exact routine the game itself runs when the attack button
// is pressed (screen gates, action id 0x44, source/context resolution, then
// the shared action handler 0x5efd0b4). Calling it directly reproduces a real
// button press, so the clicks also flow through the attackhook.cpp hooks and
// are counted by the CPS display.
//
// ClientInstance capture: a byte-verified inline hook on
// ClientInstance::getLocalPlayer (RVA 0x5f0f440, vtable slot 0x108) - the
// standard hot capture point. The hook only performs atomic stores (pointer
// + freshness timestamp), so it is safe from any thread that calls it. The
// captured pointer is re-validated through the ClientInstance vtable slots
// before every use, and clicks are refused when the last capture is older
// than 500 ms (a stale ClientInstance after leaving a world must never be
// dereferenced).
//
// Fail closed: every address below is verified (LocalPlayer::tick entry via
// vtable slot resolution, ClientInstance vtable data slots, and the byte
// prefixes of getLocalPlayer / the recipe / the shared action handler)
// before any hook is installed. A single install attempt per process.

#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>
#include <time.h>

#include <atomic>
#include <cinttypes>
#include <cstdint>
#include <cstring>
#include <mutex>

#include "pl/memory/Hook.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "AutoClicker"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr const char *kLocalPlayerTypeName = "11LocalPlayer";

// LocalPlayer primary vtable slot 25 -> LocalPlayer::tick (used read-only to
// compute the image base; the function itself stays hooked only by autototem).
constexpr size_t kTickVtableSlot = 0xc8 / sizeof(void *);  // 25
constexpr uintptr_t kTickRva = 0x6540bf4;                 // LocalPlayer::tick

// ClientInstance vtable (data) and the slots the capture validation reads.
constexpr uintptr_t kCiVtableRva = 0xe5f65a0;              // ClientInstance vtable
constexpr size_t kCiGetLocalPlayerSlot = 0x108;            // -> 0x5f0f440
constexpr size_t kCiSenderGetterSlot = 0xa48;             // -> 0x5f2a594
constexpr uintptr_t kCiGetLocalPlayerRva = 0x5f0f440;      // CI::getLocalPlayer
constexpr uintptr_t kCiSenderGetterRva = 0x5f2a594;        // CI::getSender

// The attack-button press routine (CI vtable method): gates -> action 0x44 ->
// shared action handler. Called once per click.
constexpr uintptr_t kAttackRecipeRva = 0x5efa140;
// Shared touch attack action handler (already hooked by attackhook.cpp for
// the CPS counter; verified here only to confirm the build profile).
constexpr uintptr_t kTouchAttackActionRva = 0x5efd0b4;

// A click is refused when ClientInstance::getLocalPlayer has not been seen
// for this long: in gameplay it is called every frame, so this both stops
// clicks outside gameplay and protects against a stale, freed ClientInstance.
constexpr uint64_t kCiFreshnessNs = 500000000ull;  // 500 ms

// Entry byte prefixes verified against 1.21.80 libminecraftpe.so.
// LocalPlayer::tick: str d8,[sp,#-0x70]!; stp x29,x30,[sp,#0x10]; ...
constexpr uint8_t kTickEntry[] = {
    0xe8, 0x0f, 0x19, 0xfc, 0xfd, 0x7b, 0x01, 0xa9,
    0xfd, 0x43, 0x00, 0x91, 0xfc, 0x6f, 0x02, 0xa9,
    0xfa, 0x67, 0x03, 0xa9, 0xf8, 0x5f, 0x04, 0xa9,
    0xf6, 0x57, 0x05, 0xa9, 0xf4, 0x4f, 0x06, 0xa9,
    0xff, 0xc3, 0x09, 0xd1, 0x59, 0xd0, 0x3b, 0xd5,
    0xf3, 0x03, 0x00, 0xaa, 0x28, 0x17, 0x40, 0xf9,
};

// ClientInstance::getLocalPlayer 0x5f0f440:
// sub sp,sp,#0x50; stp x29,x30,[sp,#0x30]; add x29,sp,#0x30; str x19,[sp,#0x40]
constexpr uint8_t kCiGetLocalPlayerEntry[] = {
    0xff, 0x43, 0x01, 0xd1, 0xfd, 0x7b, 0x03, 0xa9,
    0xfd, 0xc3, 0x00, 0x91, 0xf3, 0x23, 0x00, 0xf9,
};

// Attack-button press routine 0x5efa140:
// stp x29,x30,[sp,#-0x30]!; stp x22,x21; mov x29,sp; stp x20,x19;
// ldr x8,[x0]; mov x19,x0; ldr x8,[x8,#0x948]; blr x8; ...
constexpr uint8_t kAttackRecipeEntry[] = {
    0xfd, 0x7b, 0xbd, 0xa9, 0xf6, 0x57, 0x01, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xf4, 0x4f, 0x02, 0xa9,
    0x08, 0x00, 0x40, 0xf9, 0xf3, 0x03, 0x00, 0xaa,
    0x08, 0xa5, 0x44, 0xf9, 0x00, 0x01, 0x3f, 0xd6,
    0x08, 0x00, 0x40, 0xf9, 0x08, 0x3d, 0x40, 0xf9,
    0x00, 0x01, 0x3f, 0xd6, 0xe0, 0x00, 0x00, 0x36,
};

// Shared touch attack action handler 0x5efd0b4 (same prefix attackhook.cpp
// byte-verifies before installing its counter hook).
constexpr uint8_t kTouchAttackActionEntry[] = {
    0xff, 0x43, 0x05, 0xd1, 0xfd, 0x7b, 0x0f, 0xa9,
    0xfd, 0xc3, 0x03, 0x91, 0xfc, 0x6f, 0x10, 0xa9,
    0xfa, 0x67, 0x11, 0xa9, 0xf8, 0x5f, 0x12, 0xa9,
    0xf6, 0x57, 0x13, 0xa9, 0xf4, 0x4f, 0x14, 0xa9,
    0x57, 0xd0, 0x3b, 0xd5, 0xfc, 0x03, 0x03, 0xaa,
    0xe8, 0x16, 0x40, 0xf9, 0xf5, 0x03, 0x02, 0xaa,
};

using GetLocalPlayerFn = void *(*)(void *);
using AttackRecipeFn = void (*)(void *);

std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};
std::mutex g_initMutex;
GetLocalPlayerFn g_getLocalPlayerOrig = nullptr;
AttackRecipeFn g_attackRecipe = nullptr;
uintptr_t g_base = 0;

// Captured ClientInstance (validated through its vtable) + freshness.
std::atomic<uintptr_t> g_clientInstance{0};
std::atomic<uint64_t> g_ciSeenNs{0};
std::atomic<uint32_t> g_clickCount{0};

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

bool isReadable(const void *pointer) {
  struct Query {
    uintptr_t address;
    bool found;
  } query{reinterpret_cast<uintptr_t>(pointer), false};

  dl_iterate_phdr(
      [](dl_phdr_info *info, size_t, void *data) -> int {
        auto *q = static_cast<Query *>(data);
        for (int i = 0; i < info->dlpi_phnum; ++i) {
          const ElfW(Phdr) &phdr = info->dlpi_phdr[i];
          if (phdr.p_type != PT_LOAD || (phdr.p_flags & PF_R) == 0) {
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

template <typename T>
inline T load(const void *base, size_t offset) {
  T value;
  std::memcpy(&value, static_cast<const uint8_t *>(base) + offset, sizeof(T));
  return value;
}

// Heap objects live outside the loaded libraries; they are validated through
// the vtable pointer they hold at +0 (the same read the game performs on
// every call), which must land inside a loaded library.
inline uintptr_t heapVtableOf(const void *object) {
  if (object == nullptr) return 0;
  const uintptr_t vptr = load<uintptr_t>(object, 0);
  if (vptr == 0 || !isReadable(reinterpret_cast<const void *>(vptr))) return 0;
  return vptr;
}

inline uint64_t nowNs() {
  timespec ts{};
  clock_gettime(CLOCK_MONOTONIC, &ts);
  return static_cast<uint64_t>(ts.tv_sec) * 1000000000ull
       + static_cast<uint64_t>(ts.tv_nsec);
}

// Validates the ClientInstance pointer through the two vtable slots the
// inventory key handler dereferences first (getLocalPlayer +0x108, sender
// +0xa48) - the same check autototem's validClientInstance performs.
bool validClientInstance(uintptr_t ci) {
  if (ci == 0 || g_base == 0) return false;
  const uintptr_t vptr = heapVtableOf(reinterpret_cast<const void *>(ci));
  if (vptr == 0) return false;
  if (load<uintptr_t>(reinterpret_cast<const void *>(vptr),
                      kCiGetLocalPlayerSlot)
          != g_base + kCiGetLocalPlayerRva) {
    return false;
  }
  if (load<uintptr_t>(reinterpret_cast<const void *>(vptr),
                      kCiSenderGetterSlot)
          != g_base + kCiSenderGetterRva) {
    return false;
  }
  return true;
}

// ClientInstance::getLocalPlayer hook: captures (and refreshes) the
// ClientInstance pointer. Atomic stores only - safe from every thread that
// may call it, and no allocation, locking or JNI on the game thread.
void *getLocalPlayerHook(void *client) {
  if (client != nullptr) {
    const uintptr_t ci = reinterpret_cast<uintptr_t>(client);
    if (ci != g_clientInstance.load(std::memory_order_relaxed)) {
      if (validClientInstance(ci)) {
        g_clientInstance.store(ci, std::memory_order_relaxed);
      }
    }
    g_ciSeenNs.store(nowNs(), std::memory_order_relaxed);
  }
  if (g_getLocalPlayerOrig != nullptr) {
    return g_getLocalPlayerOrig(client);
  }
  return nullptr;
}

// Runs the exact attack-button press routine with the captured (fresh,
// re-validated) ClientInstance. Called on the Android main looper thread,
// which is the thread the game itself dispatches attack input on.
bool runAttackClick() {
  if (!g_initialized.load(std::memory_order_acquire)
      || g_attackRecipe == nullptr) {
    return false;
  }
  const uintptr_t ci = g_clientInstance.load(std::memory_order_relaxed);
  if (ci == 0 || !validClientInstance(ci)) {
    return false;
  }
  const uint64_t seen = g_ciSeenNs.load(std::memory_order_relaxed);
  const uint64_t now = nowNs();
  if (seen == 0 || now < seen || now - seen > kCiFreshnessNs) {
    return false;  // ClientInstance not seen recently - refuse to dereference
  }
  g_attackRecipe(reinterpret_cast<void *>(ci));
  const uint32_t n = g_clickCount.fetch_add(1, std::memory_order_relaxed) + 1;
  if (n <= 5 || (n % 25) == 0) {
    LOGI("click #%u (ci=0x%" PRIxPTR ")", n, ci);
  }
  return true;
}

bool installHooks() {
  std::lock_guard<std::mutex> lock(g_initMutex);
  if (g_initialized.load(std::memory_order_acquire)) return true;
  if (g_installAttempted.load(std::memory_order_acquire)) {
    LOGE("AutoClicker hook installation was already attempted and did not complete");
    return false;
  }

  // 1) Image base through the LocalPlayer vtable tick slot (read-only; the
  //    tick function itself stays hooked only by autototem).
  const uintptr_t tickTarget = pl::memory::resolveVtableFunction(
      kLocalPlayerTypeName, kTickVtableSlot, "libminecraftpe.so");
  if (tickTarget == 0 || !isExecutable(reinterpret_cast<const void *>(tickTarget))) {
    LOGE("Failed to resolve LocalPlayer::tick: 0x%" PRIxPTR, tickTarget);
    return false;
  }
  if (!matchesEntry(tickTarget, kTickEntry, sizeof(kTickEntry))) {
    LOGE("LocalPlayer::tick slot %zu at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         kTickVtableSlot, tickTarget);
    return false;
  }
  if (tickTarget < kTickRva) {
    LOGE("LocalPlayer::tick address 0x%" PRIxPTR " is below its RVA", tickTarget);
    return false;
  }
  const uintptr_t base = tickTarget - kTickRva;

  // 2) ClientInstance vtable data: slots +0x108/+0xa48 must hold the verified
  //    getLocalPlayer/getSender targets. Checked through the vtable contents
  //    because inline hooks rewrite function entries, never vtable slots.
  const uintptr_t ciVtableAddr = base + kCiVtableRva;
  if (!isReadable(reinterpret_cast<const void *>(ciVtableAddr))
      || load<uintptr_t>(reinterpret_cast<const void *>(ciVtableAddr),
                         kCiGetLocalPlayerSlot)
             != base + kCiGetLocalPlayerRva
      || load<uintptr_t>(reinterpret_cast<const void *>(ciVtableAddr),
                         kCiSenderGetterSlot)
             != base + kCiSenderGetterRva) {
    LOGE("ClientInstance vtable at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         ciVtableAddr);
    return false;
  }

  // 3) The attack press routine and the shared action handler must be intact.
  const uintptr_t recipeAddr = base + kAttackRecipeRva;
  if (!isExecutable(reinterpret_cast<const void *>(recipeAddr))
      || !matchesEntry(recipeAddr, kAttackRecipeEntry,
                       sizeof(kAttackRecipeEntry))) {
    LOGE("Attack press routine at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         recipeAddr);
    return false;
  }
  const uintptr_t actionAddr = base + kTouchAttackActionRva;
  if (!isExecutable(reinterpret_cast<const void *>(actionAddr))
      || !matchesEntry(actionAddr, kTouchAttackActionEntry,
                       sizeof(kTouchAttackActionEntry))) {
    LOGE("Attack action handler at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         actionAddr);
    return false;
  }

  // 4) getLocalPlayer must be pristine (no other module may have hooked it)
  //    before this module installs its capture hook on it.
  const uintptr_t getLocalPlayerAddr = base + kCiGetLocalPlayerRva;
  if (!isExecutable(reinterpret_cast<const void *>(getLocalPlayerAddr))
      || !matchesEntry(getLocalPlayerAddr, kCiGetLocalPlayerEntry,
                       sizeof(kCiGetLocalPlayerEntry))) {
    LOGE("ClientInstance::getLocalPlayer at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         getLocalPlayerAddr);
    return false;
  }

  bool expected = false;
  if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                  std::memory_order_acq_rel)) {
    return false;
  }

  g_base = base;
  g_attackRecipe = reinterpret_cast<AttackRecipeFn>(recipeAddr);

  if (pl::memory::hook(reinterpret_cast<void *>(getLocalPlayerAddr),
                       reinterpret_cast<void *>(getLocalPlayerHook),
                       reinterpret_cast<void **>(&g_getLocalPlayerOrig)) != 0
      || g_getLocalPlayerOrig == nullptr) {
    LOGE("Failed to install ClientInstance::getLocalPlayer hook at 0x%" PRIxPTR,
         getLocalPlayerAddr);
    return false;
  }

  LOGI("AutoClicker hooked: base=0x%" PRIxPTR " getLocalPlayer=0x%" PRIxPTR
       " press=0x%" PRIxPTR " action=0x%" PRIxPTR,
       base, getLocalPlayerAddr, recipeAddr, actionAddr);
  return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AutoClickerMod_nativeEnsureHook(
    JNIEnv *, jclass, jboolean) {
  if (g_initialized.load(std::memory_order_acquire)) {
    return JNI_TRUE;
  }
  if (!installHooks()) {
    return JNI_FALSE;
  }
  g_initialized.store(true, std::memory_order_release);
  return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AutoClickerMod_nativeIsInitialized(
    JNIEnv *, jclass) {
  return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

// One attack-button press with the captured ClientInstance. Returns false
// when no fresh, validated ClientInstance is available (fail closed).
JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AutoClickerMod_nativeClick(
    JNIEnv *, jclass) {
  return runAttackClick() ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
