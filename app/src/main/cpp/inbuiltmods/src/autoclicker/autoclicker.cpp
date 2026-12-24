// AutoClicker native module (Minecraft Bedrock 1.21.80, libminecraftpe.so).
//
// v2 design: the click scheduler runs entirely on the game thread. The driver
// is a chain hook on LocalPlayer::tick (vtable slot 25, 20 tps) - the thread
// the game itself ticks the local player on (proven in-game by AutoTotem's
// tick hook). One tick fires at most one click, so the usable range is
// 1..20 CPS; before every click a random CPS is drawn from the configured
// [min,max] range and the next click is scheduled exactly one interval ahead
// (resynchronised after game lag - never caught up with a burst).
//
// Each click calls the shared touch attack action handler directly:
//   handler(ClientInstance, &actionId /* int32 0x44 */, source, context)
// where source/context are resolved exactly like the game's own attack
// button path (RVA 0x5efa1c8..0x5efa1f8): CI->vt[0x618]()->vt[0xa10]() and
// ->vt[0xa18](). Unlike the press routine (RVA 0x5efa140) the input state is
// never touched, so the physical attack button is not pressed or held and
// the player keeps full control while the clicks run. The handler is already
// hooked by attackhook.cpp for the CPS counter; gSyntheticAttackDepth tells
// those counter hooks to skip synthetic clicks - Java reports them through
// this module's own click counter instead (nativeGetClickCount).
//
// ClientInstance capture: a byte-verified inline hook on
// ClientInstance::getLocalPlayer (vtable slot 0x108). The hook only performs
// atomic stores, and the captured pointer is re-validated through the
// ClientInstance vtable data before every click and refused when the last
// capture is older than 500 ms (a stale ClientInstance after leaving a world
// must never be dereferenced).
//
// Fail closed: everything below is verified before any hook is installed -
// getLocalPlayer entry bytes (this module is that function's only hook),
// the ClientInstance vtable data slots, the tick slot through vtable data
// (AutoTotem may have hooked the entry first; GlossHook chains hooks, it
// never rewrites vtable slots), and the shared action handler through the
// verified BL at RVA 0x5efa20c that targets it (its entry bytes belong to
// the attackhook.cpp hook and are intentionally not checked here). A single
// install attempt per process.

#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>

#include <atomic>
#include <cinttypes>
#include <cstdint>
#include <cstring>
#include <mutex>

#include "common/synthetic_attack.h"
#include "pl/memory/Hook.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "AutoClicker"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr const char *kLocalPlayerTypeName = "11LocalPlayer";
constexpr const char *kClientInstanceTypeName = "14ClientInstance";

// LocalPlayer primary vtable slot 25 -> LocalPlayer::tick (the driver).
constexpr size_t kTickVtableSlot = 0xc8 / sizeof(void *);  // 25
constexpr uintptr_t kTickRva = 0x6540bf4;                 // LocalPlayer::tick

// ClientInstance vtable data (byte offsets) and the verified 1.21.80 slots.
constexpr uintptr_t kCiVtableRva = 0xe5f65a0;          // ClientInstance vtable
constexpr size_t kCiGetLocalPlayerSlot = 0x108;       // -> 0x5f0f440
constexpr size_t kCiSenderGetterSlot = 0xa48;         // -> 0x5f2a594
constexpr size_t kCiHolderGetterSlot = 0x618;         // -> 0x5f1dc48
constexpr size_t kCiSourceGetterSlot = 0xa10;         // -> 0x5f25688
constexpr size_t kCiContextGetterSlot = 0xa18;        // -> 0x5f29e84
constexpr uintptr_t kCiGetLocalPlayerRva = 0x5f0f440;   // CI::getLocalPlayer
constexpr uintptr_t kCiSenderGetterRva = 0x5f2a594;    // CI::getSender
constexpr uintptr_t kCiHolderGetterRva = 0x5f1dc48;    // source holder getter
constexpr uintptr_t kCiSourceGetterRva = 0x5f25688;    // source getter
constexpr uintptr_t kCiContextGetterRva = 0x5f29e84;   // context getter

// Shared touch attack action handler and the verified BL that the game's
// attack-button path (RVA 0x5efa1c8..0x5efa20c) uses to call it.
constexpr uintptr_t kActionHandlerRva = 0x5efd0b4;
constexpr uintptr_t kActionBlSiteRva = 0x5efa20c;
// BL #0x5efd0b4 (from 0x5efa20c): aa 0b 00 94
constexpr uint8_t kActionBlBytes[] = {0xaa, 0x0b, 0x00, 0x94};
constexpr int32_t kActionId = 0x44;  // button.destroy_or_attack

// One LocalPlayer tick per 50 ms; one click per tick at most.
constexpr int32_t kMaxCps = 20;
constexpr int32_t kDefaultMinCps = 5;
constexpr int32_t kDefaultMaxCps = 10;

// 1.21.80 screen-state candidates (the bundled preloader rules cover 1.26.30+
// only, so no Java-side screen observation exists on this build). These are the
// two data bytes the game's own attack-button press routine (RVA 0x5efa140)
// reads before it presses: CI+0x5c0 (checked inverted by CI->vt[0x5e8]()) and
// (CI+0x5d8)+0x270 (non-zero blocks the attack when the touch gate at
// (*(CI+0xd8))->vt[0x78]() is true). They are logged once per second while the
// scheduler is armed so a real in-game session tells us which of them (if any)
// discriminates gameplay from the inventory/pause/chat screens - then it can
// become a native fail-closed gate. Pure data reads inside the ClientInstance
// allocation, guarded by the vtable revalidation below.
constexpr size_t kCiByte5c0Offset = 0x5c0;              // CI byte flag #1
constexpr size_t kCiByte270Offset = 0x5d8 + 0x270;      // sub-object (CI+0x5d8) byte flag #2

// A click is refused when ClientInstance::getLocalPlayer has not been seen
// for this long: in gameplay it is called every frame, so this both stops
// clicks outside gameplay and protects against a stale, freed ClientInstance.
constexpr uint64_t kCiFreshnessNs = 500000000ull;  // 500 ms

// ClientInstance::getLocalPlayer 0x5f0f440:
// sub sp,sp,#0x50; stp x29,x30,[sp,#0x30]; add x29,sp,#0x30; str x19,[sp,#0x40]
constexpr uint8_t kCiGetLocalPlayerEntry[] = {
    0xff, 0x43, 0x01, 0xd1, 0xfd, 0x7b, 0x03, 0xa9,
    0xfd, 0xc3, 0x00, 0x91, 0xf3, 0x23, 0x00, 0xf9,
};

using GetLocalPlayerFn = void *(*)(void *);
using TickFn = void (*)(void *);
using VtGetterFn = void *(*)(void *);
using ActionHandlerFn = void (*)(void *, const int32_t *, void *, void *);

std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};
std::mutex g_initMutex;
GetLocalPlayerFn g_getLocalPlayerOrig = nullptr;
TickFn g_tickOrig = nullptr;
ActionHandlerFn g_actionHandler = nullptr;
uintptr_t g_base = 0;

// Captured ClientInstance (validated through its vtable) + freshness.
std::atomic<uintptr_t> g_clientInstance{0};
std::atomic<uint64_t> g_ciSeenNs{0};

// Runtime state pushed by Java (lightweight JNI setters, atomic stores only).
std::atomic<bool> g_armed{false};       // floating button toggle
std::atomic<bool> g_gate{false};        // gameplay gate (fail closed)
std::atomic<int32_t> g_minCps{kDefaultMinCps};
std::atomic<int32_t> g_maxCps{kDefaultMaxCps};
std::atomic<uint32_t> g_clickCount{0};

// Scheduler state confined to the game thread: only read and written inside
// the LocalPlayer::tick detour, never from JNI setters.
uint64_t g_nextClickAtNs = 0;
bool g_firing = false;
uint32_t g_rng = 0;
uint64_t g_lastDiagNs = 0;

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

inline uint32_t currentTid() {
  return static_cast<uint32_t>(syscall(SYS_gettid));
}

// Validates the ClientInstance pointer through vtable slots the inventory
// key handler dereferences first (getLocalPlayer +0x108, sender +0xa48) -
// the same check autototem's validClientInstance performs.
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

// obj->vtable[slot]() - the same virtual dispatch the game performs.
void *vtCall(void *object, size_t slot) {
  const uintptr_t vptr = heapVtableOf(object);
  if (vptr == 0) return nullptr;
  const auto fn = reinterpret_cast<VtGetterFn>(
      load<uintptr_t>(reinterpret_cast<const void *>(vptr), slot));
  if (fn == nullptr) return nullptr;
  return fn(object);
}

// Game-thread-only xorshift, seeded from the monotonic clock on first use.
uint32_t nextRandom() {
  uint32_t x = g_rng;
  if (x == 0) {
    x = static_cast<uint32_t>(nowNs() ^ (static_cast<uint64_t>(currentTid()) << 16)) | 1u;
  }
  x ^= x << 13;
  x ^= x >> 17;
  x ^= x << 5;
  g_rng = x;
  return x;
}

// One random interval from the configured [min,max] CPS range.
uint64_t pickIntervalNs() {
  int32_t minCps = g_minCps.load(std::memory_order_relaxed);
  int32_t maxCps = g_maxCps.load(std::memory_order_relaxed);
  if (minCps < 1) minCps = 1;
  if (maxCps > kMaxCps) maxCps = kMaxCps;
  if (maxCps < minCps) maxCps = minCps;
  const int32_t cps = minCps + static_cast<int32_t>(
      nextRandom() % static_cast<uint32_t>(maxCps - minCps + 1));
  return 1000000000ull / static_cast<uint64_t>(cps);
}

// Screen-state diagnostics: once per second while the scheduler is armed it
// prints the two candidate screen bytes the game's own press routine reads
// (see the constants above) plus the ClientInstance freshness. A real game
// session (gameplay vs inventory vs pause vs chat) then shows whether either
// byte discriminates them, and it can become a fail-closed gate. Read-only.
void logScreenDiagnostics(uint64_t now) {
  if (now - g_lastDiagNs < 1000000000ull) return;
  g_lastDiagNs = now;
  const uintptr_t ci = g_clientInstance.load(std::memory_order_relaxed);
  if (ci == 0 || !validClientInstance(ci)) {
    LOGI("diag: no client instance yet (tid=%u)", currentTid());
    return;
  }
  const auto *ciObj = reinterpret_cast<const uint8_t *>(ci);
  const int b5c0 = load<uint8_t>(ciObj, kCiByte5c0Offset);
  const int b270 = load<uint8_t>(ciObj, kCiByte270Offset);
  const uint64_t seen = g_ciSeenNs.load(std::memory_order_relaxed);
  const uint64_t freshMs = (seen != 0 && now >= seen) ? (now - seen) / 1000000ull : 9999;
  LOGI("diag: ci5c0=%d obj270=%d freshMs=%llu clicks=%u (tid=%u)",
       b5c0, b270, (unsigned long long)freshMs,
       g_clickCount.load(std::memory_order_relaxed), currentTid());
}

// Runs one attack through the shared action handler with the captured
// (fresh, re-validated) ClientInstance. Game thread only.
bool fireClick() {
  const uintptr_t ci = g_clientInstance.load(std::memory_order_relaxed);
  if (ci == 0 || !validClientInstance(ci)) {
    return false;
  }
  const uint64_t seen = g_ciSeenNs.load(std::memory_order_relaxed);
  const uint64_t now = nowNs();
  if (seen == 0 || now < seen || now - seen > kCiFreshnessNs) {
    return false;  // ClientInstance not seen recently - refuse to dereference
  }

  void *const ciObj = reinterpret_cast<void *>(ci);
  // source/context: the same objects the game's attack button path resolves
  // at RVA 0x5efa1c8..0x5efa1f8 before calling the handler.
  void *const holder = vtCall(ciObj, kCiHolderGetterSlot);
  if (holder == nullptr) {
    return false;
  }
  void *const source = vtCall(holder, kCiSourceGetterSlot);
  void *const context = vtCall(holder, kCiContextGetterSlot);

  int32_t actionId = kActionId;
  gSyntheticAttackDepth.fetch_add(1, std::memory_order_relaxed);
  g_actionHandler(ciObj, &actionId, source, context);
  gSyntheticAttackDepth.fetch_sub(1, std::memory_order_relaxed);

  const uint32_t n = g_clickCount.fetch_add(1, std::memory_order_relaxed) + 1;
  if (n <= 3 || (n % 25) == 0) {
    LOGI("click #%u (ci=0x%" PRIxPTR ", tid=%u)", n, ci, currentTid());
  }
  return true;
}

// The click scheduler. LocalPlayer::tick detour, game thread only: when the
// schedule falls due it fires at most one click per tick and advances the
// schedule by one fresh random interval (resynchronised after lag).
void scheduleClicks() {
  const bool firing = g_armed.load(std::memory_order_acquire)
      && g_gate.load(std::memory_order_acquire);
  if (!firing) {
    if (g_firing) {
      g_firing = false;
      LOGI("clicks stopped (tid=%u, clicks=%u)", currentTid(),
           g_clickCount.load(std::memory_order_relaxed));
    }
    return;
  }
  const uint64_t now = nowNs();
  logScreenDiagnostics(now);
  if (!g_firing) {
    // Fresh schedule: the first click lands one interval after arming.
    g_firing = true;
    g_nextClickAtNs = now + pickIntervalNs();
    LOGI("clicks started (tid=%u)", currentTid());
    return;
  }
  if (now < g_nextClickAtNs) return;
  if (fireClick()) {
    g_nextClickAtNs += pickIntervalNs();
    if (g_nextClickAtNs <= now) {
      g_nextClickAtNs = now + pickIntervalNs();  // resync after lag, no burst
    }
  }
}

// LocalPlayer::tick chain hook (shared with autototem through the GlossHook
// chain). Atomic loads only, one click per tick at most.
void tickHook(void *self) {
  if (g_tickOrig != nullptr) {
    g_tickOrig(self);
  }
  scheduleClicks();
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
        LOGI("ClientInstance captured: 0x%" PRIxPTR, ci);
      }
    }
    g_ciSeenNs.store(nowNs(), std::memory_order_relaxed);
  }
  if (g_getLocalPlayerOrig != nullptr) {
    return g_getLocalPlayerOrig(client);
  }
  return nullptr;
}

bool installHooks() {
  std::lock_guard<std::mutex> lock(g_initMutex);
  if (g_initialized.load(std::memory_order_acquire)) return true;
  if (g_installAttempted.load(std::memory_order_acquire)) {
    LOGE("AutoClicker hook installation was already attempted and did not complete");
    return false;
  }

  // 1) Image base anchor: ClientInstance::getLocalPlayer (this module is its
  //    only hook, so the entry bytes are verified before we hook it).
  const uintptr_t getLocalPlayerAddr = pl::memory::resolveVtableFunction(
      kClientInstanceTypeName, kCiGetLocalPlayerSlot / sizeof(void *),
      "libminecraftpe.so");
  if (getLocalPlayerAddr == 0
      || !isExecutable(reinterpret_cast<const void *>(getLocalPlayerAddr))) {
    LOGE("Failed to resolve ClientInstance::getLocalPlayer: 0x%" PRIxPTR,
         getLocalPlayerAddr);
    return false;
  }
  if (!matchesEntry(getLocalPlayerAddr, kCiGetLocalPlayerEntry,
                    sizeof(kCiGetLocalPlayerEntry))) {
    LOGE("ClientInstance::getLocalPlayer at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         getLocalPlayerAddr);
    return false;
  }
  if (getLocalPlayerAddr < kCiGetLocalPlayerRva) {
    LOGE("ClientInstance::getLocalPlayer address 0x%" PRIxPTR
         " is below its RVA",
         getLocalPlayerAddr);
    return false;
  }
  const uintptr_t base = getLocalPlayerAddr - kCiGetLocalPlayerRva;

  // 2) ClientInstance vtable data: the capture validation slots and the click
  //    path slots must hold the verified targets. Checked through the vtable
  //    contents because inline hooks rewrite function entries, never vtable
  //    slots.
  const uintptr_t ciVtableAddr = base + kCiVtableRva;
  if (!isReadable(reinterpret_cast<const void *>(ciVtableAddr))
      || load<uintptr_t>(reinterpret_cast<const void *>(ciVtableAddr),
                         kCiGetLocalPlayerSlot)
             != base + kCiGetLocalPlayerRva
      || load<uintptr_t>(reinterpret_cast<const void *>(ciVtableAddr),
                         kCiSenderGetterSlot)
             != base + kCiSenderGetterRva
      || load<uintptr_t>(reinterpret_cast<const void *>(ciVtableAddr),
                         kCiHolderGetterSlot)
             != base + kCiHolderGetterRva
      || load<uintptr_t>(reinterpret_cast<const void *>(ciVtableAddr),
                         kCiSourceGetterSlot)
             != base + kCiSourceGetterRva
      || load<uintptr_t>(reinterpret_cast<const void *>(ciVtableAddr),
                         kCiContextGetterSlot)
             != base + kCiContextGetterRva) {
    LOGE("ClientInstance vtable at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         ciVtableAddr);
    return false;
  }

  // 3) LocalPlayer::tick (the driver) through vtable data: the tick entry is
  //    already hooked by autototem in a GlossHook chain, and chains never
  //    rewrite vtable slots, so the slot must still resolve to base + RVA.
  const uintptr_t tickTarget = pl::memory::resolveVtableFunction(
      kLocalPlayerTypeName, kTickVtableSlot, "libminecraftpe.so");
  if (tickTarget == 0
      || !isExecutable(reinterpret_cast<const void *>(tickTarget))
      || tickTarget != base + kTickRva) {
    LOGE("LocalPlayer::tick slot %zu at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         kTickVtableSlot, tickTarget);
    return false;
  }

  // 4) The shared attack action handler is identified through the verified BL
  //    the game's own attack path uses (RVA 0x5efa20c -> 0x5efd0b4). Its
  //    entry bytes are intentionally not checked: attackhook.cpp
  //    legitimately hooks that function, whichever module installs first.
  const uintptr_t blSite = base + kActionBlSiteRva;
  const uintptr_t actionAddr = base + kActionHandlerRva;
  if (!isReadable(reinterpret_cast<const void *>(blSite))
      || !matchesEntry(blSite, kActionBlBytes, sizeof(kActionBlBytes))
      || !isExecutable(reinterpret_cast<const void *>(actionAddr))) {
    LOGE("Attack action handler at 0x%" PRIxPTR
         " (BL site 0x%" PRIxPTR ") did not match the verified 1.21.80 profile",
         actionAddr, blSite);
    return false;
  }

  bool expected = false;
  if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                  std::memory_order_acq_rel)) {
    return false;
  }

  g_base = base;
  g_actionHandler = reinterpret_cast<ActionHandlerFn>(actionAddr);

  if (pl::memory::hook(reinterpret_cast<void *>(getLocalPlayerAddr),
                       reinterpret_cast<void *>(getLocalPlayerHook),
                       reinterpret_cast<void **>(&g_getLocalPlayerOrig)) != 0
      || g_getLocalPlayerOrig == nullptr) {
    LOGE("Failed to install ClientInstance::getLocalPlayer hook at 0x%" PRIxPTR,
         getLocalPlayerAddr);
    return false;
  }

  if (pl::memory::hook(reinterpret_cast<void *>(tickTarget),
                       reinterpret_cast<void *>(tickHook),
                       reinterpret_cast<void **>(&g_tickOrig)) != 0
      || g_tickOrig == nullptr) {
    LOGE("Failed to install LocalPlayer::tick hook at 0x%" PRIxPTR,
         tickTarget);
    return false;
  }

  LOGI("AutoClicker hooked: base=0x%" PRIxPTR " getLocalPlayer=0x%" PRIxPTR
       " tick=0x%" PRIxPTR " action=0x%" PRIxPTR " (bl=0x%" PRIxPTR ")",
       base, getLocalPlayerAddr, tickTarget, actionAddr, blSite);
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

// Runtime armed state (floating button). Atomic store only - fail closed:
// the scheduler keeps refusing clicks until this and the gate are both set.
JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AutoClickerMod_nativeSetArmed(
    JNIEnv *, jclass, jboolean armed) {
  g_armed.store(armed == JNI_TRUE, std::memory_order_release);
  LOGI("armed=%d", armed == JNI_TRUE ? 1 : 0);
}

// Gameplay gate pushed by the overlay manager while the gameplay HUD is
// confirmed open (about 10 Hz, on change only).
JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AutoClickerMod_nativeSetGate(
    JNIEnv *, jclass, jboolean gate) {
  g_gate.store(gate == JNI_TRUE, std::memory_order_release);
  LOGI("gate=%d", gate == JNI_TRUE ? 1 : 0);
}

// Configured [min,max] CPS range (clamped to 1..20, max never below min).
JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AutoClickerMod_nativeSetRange(
    JNIEnv *, jclass, jint minCps, jint maxCps) {
  int32_t min = minCps;
  int32_t max = maxCps;
  if (min < 1) min = 1;
  if (min > kMaxCps) min = kMaxCps;
  if (max < min) max = min;
  if (max > kMaxCps) max = kMaxCps;
  g_minCps.store(min, std::memory_order_relaxed);
  g_maxCps.store(max, std::memory_order_relaxed);
  LOGI("range=[%d,%d]", min, max);
}

// Monotonic synthetic click counter; Java polls the delta for the CPS display.
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AutoClickerMod_nativeGetClickCount(
    JNIEnv *, jclass) {
  return static_cast<jint>(g_clickCount.load(std::memory_order_relaxed));
}

}  // extern "C"
