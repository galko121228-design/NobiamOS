// AutoClicker native module (Minecraft Bedrock 1.21.80 / 1.26.60,
// libminecraftpe.so).
//
// v2 design: the click scheduler runs entirely on the game thread. The driver
// is a chain hook on LocalPlayer::tick (vtable slot 25 on both builds,
// 20 tps) - the thread the game itself ticks the local player on (proven
// in-game by AutoTotem's tick hook). One tick fires at most one click, so the
// usable range is 1..20 CPS; before every click a random CPS is drawn from
// the configured [min,max] range and the next click is scheduled exactly one
// interval ahead (resynchronised after game lag - never caught up with a
// burst).
//
// Each click calls the shared touch attack action handler directly:
//   handler(ClientInstance, &actionId /* int32 0x44 */, source, context)
// where source/context are resolved exactly like the game's own attack
// button path. 1.21.80 (RVA 0x5efa1c8..0x5efa1f8):
// CI->vt[0x618]()->vt[0xa10]() and ->vt[0xa18](). 1.26.60 (the
// button.destroy_or_attack lambda at RVA 0x9b6bbd4, reached through the
// MinecraftInputHandler button registration): holder = CI->vt[0x538](),
// source = holder->vt[0xa80]() and context = holder->vt[0xa88](); the
// handler is RVA 0x9b6db54. Unlike the press routines (RVA 0x5efa140 on
// 1.21.80) the input state is never touched, so the physical attack button
// is not pressed or held and the player keeps full control while the clicks
// run. The handler is already hooked by attackhook.cpp for the CPS counter;
// gSyntheticAttackDepth tells those counter hooks to skip synthetic clicks -
// Java reports them through this module's own click counter instead
// (nativeGetClickCount).
//
// ClientInstance capture: a byte-verified inline hook on
// ClientInstance::getLocalPlayer (vtable slot byte offset 0x108 on 1.21.80,
// 0xf8 on 1.26.60). The hook only performs atomic stores, and the captured
// pointer is re-validated through the ClientInstance vtable data before every
// click and refused when the last capture is older than 500 ms (a stale
// ClientInstance after leaving a world must never be dereferenced).
//
// Fail closed: everything below is verified before any hook is installed -
// getLocalPlayer entry bytes (this module is that function's only hook, and
// the 1.21.80 / 1.26.60 entry prefixes differ), the ClientInstance vtable
// data slots, the tick slot through vtable data (AutoTotem may have hooked
// the entry first; GlossHook chains hooks, it never rewrites vtable slots),
// and the shared action handler through the verified BL that targets it
// (1.21.80: 0x5efa20c; 1.26.60: 0x9b6bc68; its entry bytes belong to the
// attackhook.cpp hook and are intentionally not checked here). A single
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

// LocalPlayer primary vtable slot 25 -> LocalPlayer::tick (the driver); the
// slot is identical on 1.21.80 and 1.26.60.
constexpr size_t kTickVtableSlot = 0xc8 / sizeof(void *);  // 25

constexpr int32_t kActionId = 0x44;  // button.destroy_or_attack

// Per-build click path. Every vtable slot and RVA below was verified against
// the matching libminecraftpe.so through static ELF analysis of the game's
// own attack-button dispatch.
struct ClickerProfile {
  // ClientInstance vtable (address point) RVA and the byte offsets of the
  // slots the capture validation and the click path resolve through.
  uintptr_t ciVtableRva;
  size_t ciGetLocalPlayerSlot;   // capture anchor + the only inline hook
  size_t ciSenderGetterSlot;
  size_t ciHolderGetterSlot;
  uintptr_t ciGetLocalPlayerRva;
  uintptr_t ciSenderGetterRva;
  uintptr_t ciHolderGetterRva;
  // On 1.21.80 the holder returned by CI->vt[0x618]() shares the
  // ClientInstance vtable, so the source/context getters are CI vtable
  // slots as well and verified at install time. On 1.26.60 the holder
  // (CI->vt[0x538]()) is a separate object; its source/context getters are
  // only resolved at click time, exactly like the game's own button path.
  bool ciSourceContextSlots;
  size_t ciSourceGetterSlot;
  size_t ciContextGetterSlot;
  uintptr_t ciSourceGetterRva;
  uintptr_t ciContextGetterRva;
  // Byte offsets inside the holder vtable (fireClick dispatch).
  size_t holderSourceGetterSlot;
  size_t holderContextGetterSlot;
  // LocalPlayer::tick RVA (vtable slot 25 on both builds).
  uintptr_t tickRva;
  // Shared touch attack action handler and the verified BL from the game's
  // attack-button path that targets it.
  uintptr_t actionHandlerRva;
  uintptr_t actionBlSiteRva;
  const uint8_t *actionBlBytes;
  size_t actionBlSize;
};

// BL #0x5efd0b4 (from 0x5efa20c): aa 0b 00 94
constexpr uint8_t kActionBlBytes12180[] = {0xaa, 0x0b, 0x00, 0x94};
// BL #0x9b6db54 (from 0x9b6bc68, inside the 1.26.60 attack-button lambda):
// bb 07 00 94
constexpr uint8_t kActionBlBytes12660[] = {0xbb, 0x07, 0x00, 0x94};

// 1.21.80: verified against 1.21.80 libminecraftpe.so.
constexpr ClickerProfile kProfile12180 = {
    0xe5f65a0,                        // ciVtableRva
    0x108, 0xa48, 0x618,              // ci getter slots (byte offsets)
    0x5f0f440, 0x5f2a594, 0x5f1dc48,  // ci getter RVAs
    true,                             // source/context are CI vtable slots
    0xa10, 0xa18,                     // ci source/context slots
    0x5f25688, 0x5f29e84,             // ci source/context RVAs
    0xa10, 0xa18,                     // holder source/context slots
    0x6540bf4,                        // LocalPlayer::tick
    0x5efd0b4,                        // shared action handler
    0x5efa20c,                        // verified BL site
    kActionBlBytes12180, sizeof(kActionBlBytes12180),
};

// 1.26.60 (Android 1.26.60.4): the attack button is the
// button.destroy_or_attack lambda at RVA 0x9b6bbd4 (registered by
// MinecraftInputHandler at RVA 0xa435848 through the button registry).
// After the CI->vt[0x4e0]() gate it stores the 0x44 action id
// (CI->vt[0x9b8]) and calls the shared handler at RVA 0x9b6db54 with
// CI->vt[0x910]() (pointer to the action id), holder = CI->vt[0x538]() ->
// source = holder->vt[0xa80](), context = holder->vt[0xa88](), through the
// BL at RVA 0x9b6bc68. ClientInstance::getLocalPlayer moved from vtable
// byte offset 0x108 (1.21.80) to 0xf8; LocalPlayer::tick (BedrockTools
// NormalTick) stays in slot 25.
constexpr ClickerProfile kProfile12660 = {
    0x1388fe70,                       // ciVtableRva
    0xf8, 0xa48, 0x538,               // ci getter slots (byte offsets)
    0x9b7f610, 0x9b815a4, 0x9b8bcb8,  // ci getter RVAs
    false,                            // holder is a separate object
    0, 0, 0, 0,                       // no CI-vtable source/context slots
    0xa80, 0xa88,                     // holder source/context slots
    0xaf5e460,                        // LocalPlayer::tick
    0x9b6db54,                        // shared action handler
    0x9b6bc68,                        // verified BL site
    kActionBlBytes12660, sizeof(kActionBlBytes12660),
};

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
// allocation, guarded by the vtable revalidation below. On 1.26.60 these
// offsets are not verified, so only the freshness/counter line is logged
// there (the 0x270 read additionally checks that the sub-object pointer is
// readable before dereferencing it).
constexpr size_t kCiByte5c0Offset = 0x5c0;           // CI byte flag #1
constexpr size_t kCiSubObjectOffset = 0x5d8;         // sub-object pointer
constexpr size_t kCiSubObjectByte270Offset = 0x270;  // sub-object byte flag #2

// A click is refused when ClientInstance::getLocalPlayer has not been seen
// for this long: in gameplay it is called every frame, so this both stops
// clicks outside gameplay and protects against a stale, freed ClientInstance.
constexpr uint64_t kCiFreshnessNs = 500000000ull;  // 500 ms

// ClientInstance::getLocalPlayer 0x5f0f440 (1.21.80):
// sub sp,sp,#0x50; stp x29,x30,[sp,#0x30]; add x29,sp,#0x30; str x19,[sp,#0x40]
constexpr uint8_t kCiGetLocalPlayerEntry[] = {
    0xff, 0x43, 0x01, 0xd1, 0xfd, 0x7b, 0x03, 0xa9,
    0xfd, 0xc3, 0x00, 0x91, 0xf3, 0x23, 0x00, 0xf9,
};

// ClientInstance::getLocalPlayer 0x9b7f610 (1.26.60, 32-byte prefix):
// sub sp,sp,#0x50; stp x29,x30,[sp,#0x30]; str x19,[sp,#0x40];
// add x29,sp,#0x30; mrs x19,tpidr_el0; mov x8,x0; add x0,sp,#8;
// ldr x9,[x19,#0x28]
constexpr uint8_t kCiGetLocalPlayerEntry60[] = {
    0xff, 0x43, 0x01, 0xd1, 0xfd, 0x7b, 0x03, 0xa9,
    0xf3, 0x23, 0x00, 0xf9, 0xfd, 0xc3, 0x00, 0x91,
    0x53, 0xd0, 0x3b, 0xd5, 0xe8, 0x03, 0x00, 0xaa,
    0xe0, 0x23, 0x00, 0x91, 0x69, 0x16, 0x40, 0xf9,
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
// Selected profile; set once in installHooks() before any hook is installed
// and immutable afterwards (every hook is installed last, so all readers run
// strictly after the write).
const ClickerProfile *g_profile = nullptr;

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
  const ClickerProfile *profile = g_profile;
  if (ci == 0 || g_base == 0 || profile == nullptr) return false;
  const uintptr_t vptr = heapVtableOf(reinterpret_cast<const void *>(ci));
  if (vptr == 0) return false;
  if (load<uintptr_t>(reinterpret_cast<const void *>(vptr),
                      profile->ciGetLocalPlayerSlot)
          != g_base + profile->ciGetLocalPlayerRva) {
    return false;
  }
  if (load<uintptr_t>(reinterpret_cast<const void *>(vptr),
                      profile->ciSenderGetterSlot)
          != g_base + profile->ciSenderGetterRva) {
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
  const uint64_t seen = g_ciSeenNs.load(std::memory_order_relaxed);
  const uint64_t freshMs = (seen != 0 && now >= seen) ? (now - seen) / 1000000ull : 9999;
  const auto *ciObj = reinterpret_cast<const uint8_t *>(ci);
  if (g_profile != &kProfile12180) {
    // 1.26.60: the 1.21.80 candidate offsets are not verified on this build,
    // so only the freshness/counter line is logged.
    LOGI("diag: freshMs=%llu clicks=%u (tid=%u)",
         (unsigned long long)freshMs,
         g_clickCount.load(std::memory_order_relaxed), currentTid());
    return;
  }
  const int b5c0 = load<uint8_t>(ciObj, kCiByte5c0Offset);
  const uintptr_t sub = load<uintptr_t>(ciObj, kCiSubObjectOffset);
  const int b270 = (sub != 0 && isReadable(reinterpret_cast<const void *>(sub)))
      ? load<uint8_t>(reinterpret_cast<const void *>(sub),
                      kCiSubObjectByte270Offset)
      : -1;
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
  const ClickerProfile *profile = g_profile;
  if (profile == nullptr) {
    return false;
  }
  // source/context: the same objects the game's attack button path resolves
  // before calling the handler (1.21.80 RVA 0x5efa1c8..0x5efa1f8; 1.26.60
  // attack-button lambda RVA 0x9b6bbd4).
  void *const holder = vtCall(ciObj, profile->ciHolderGetterSlot);
  if (holder == nullptr) {
    return false;
  }
  void *const source = vtCall(holder, profile->holderSourceGetterSlot);
  void *const context = vtCall(holder, profile->holderContextGetterSlot);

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

// Resolves the getLocalPlayer anchor for a candidate profile: the vtable
// slot must resolve to an executable function whose entry bytes match.
bool matchesProfileAnchor(const ClickerProfile &profile, const uint8_t *entry,
                          size_t entrySize, uintptr_t *outAddr) {
  const uintptr_t addr = pl::memory::resolveVtableFunction(
      kClientInstanceTypeName, profile.ciGetLocalPlayerSlot / sizeof(void *),
      "libminecraftpe.so");
  if (addr == 0 || !isExecutable(reinterpret_cast<const void *>(addr))
      || !matchesEntry(addr, entry, entrySize)) {
    return false;
  }
  *outAddr = addr;
  return true;
}

bool installHooks() {
  std::lock_guard<std::mutex> lock(g_initMutex);
  if (g_initialized.load(std::memory_order_acquire)) return true;
  if (g_installAttempted.load(std::memory_order_acquire)) {
    LOGE("AutoClicker hook installation was already attempted and did not complete");
    return false;
  }

  // 1) Image base anchor: ClientInstance::getLocalPlayer (this module is its
  //    only hook, so the entry bytes are verified before we hook it). The
  //    1.21.80 and 1.26.60 profiles resolve different vtable slots
  //    (0x108 vs 0xf8) with distinct entry prefixes; exactly one must match.
  const ClickerProfile *profile = nullptr;
  uintptr_t getLocalPlayerAddr = 0;
  if (matchesProfileAnchor(kProfile12180, kCiGetLocalPlayerEntry,
                           sizeof(kCiGetLocalPlayerEntry),
                           &getLocalPlayerAddr)) {
    profile = &kProfile12180;
  } else if (matchesProfileAnchor(kProfile12660, kCiGetLocalPlayerEntry60,
                                  sizeof(kCiGetLocalPlayerEntry60),
                                  &getLocalPlayerAddr)) {
    profile = &kProfile12660;
  }
  if (profile == nullptr) {
    LOGE("Failed to resolve a verified ClientInstance::getLocalPlayer profile");
    return false;
  }
  if (getLocalPlayerAddr < profile->ciGetLocalPlayerRva) {
    LOGE("ClientInstance::getLocalPlayer address 0x%" PRIxPTR
         " is below its RVA",
         getLocalPlayerAddr);
    return false;
  }
  const uintptr_t base = getLocalPlayerAddr - profile->ciGetLocalPlayerRva;
  const bool is12180 = profile == &kProfile12180;

  // 2) ClientInstance vtable data: the capture validation slots and the click
  //    path slots must hold the verified targets. Checked through the vtable
  //    contents because inline hooks rewrite function entries, never vtable
  //    slots.
  const uintptr_t ciVtableAddr = base + profile->ciVtableRva;
  const auto *ciVtable = reinterpret_cast<const void *>(ciVtableAddr);
  const bool ciVtableOk =
      isReadable(ciVtable)
      && load<uintptr_t>(ciVtable, profile->ciGetLocalPlayerSlot)
             == base + profile->ciGetLocalPlayerRva
      && load<uintptr_t>(ciVtable, profile->ciSenderGetterSlot)
             == base + profile->ciSenderGetterRva
      && load<uintptr_t>(ciVtable, profile->ciHolderGetterSlot)
             == base + profile->ciHolderGetterRva
      && (!profile->ciSourceContextSlots
          || (load<uintptr_t>(ciVtable, profile->ciSourceGetterSlot)
                  == base + profile->ciSourceGetterRva
              && load<uintptr_t>(ciVtable, profile->ciContextGetterSlot)
                  == base + profile->ciContextGetterRva));
  if (!ciVtableOk) {
    LOGE("ClientInstance vtable at 0x%" PRIxPTR
         " did not match the verified %s profile",
         ciVtableAddr, is12180 ? "1.21.80" : "1.26.60");
    return false;
  }

  // 3) LocalPlayer::tick (the driver) through vtable data: the tick entry is
  //    already hooked by autototem in a GlossHook chain on 1.21.80, and
  //    chains never rewrite vtable slots, so the slot (25 on both builds)
  //    must still resolve to base + RVA.
  const uintptr_t tickTarget = pl::memory::resolveVtableFunction(
      kLocalPlayerTypeName, kTickVtableSlot, "libminecraftpe.so");
  if (tickTarget == 0
      || !isExecutable(reinterpret_cast<const void *>(tickTarget))
      || tickTarget != base + profile->tickRva) {
    LOGE("LocalPlayer::tick slot %zu at 0x%" PRIxPTR
         " did not match the verified %s profile",
         kTickVtableSlot, tickTarget, is12180 ? "1.21.80" : "1.26.60");
    return false;
  }

  // 4) The shared attack action handler is identified through the verified BL
  //    the game's own attack path uses (1.21.80: 0x5efa20c -> 0x5efd0b4;
  //    1.26.60: 0x9b6bc68 -> 0x9b6db54). Its entry bytes are intentionally not
  //    checked: attackhook.cpp legitimately hooks that function, whichever
  //    module installs first.
  const uintptr_t blSite = base + profile->actionBlSiteRva;
  const uintptr_t actionAddr = base + profile->actionHandlerRva;
  if (!isReadable(reinterpret_cast<const void *>(blSite))
      || !matchesEntry(blSite, profile->actionBlBytes, profile->actionBlSize)
      || !isExecutable(reinterpret_cast<const void *>(actionAddr))) {
    LOGE("Attack action handler at 0x%" PRIxPTR
         " (BL site 0x%" PRIxPTR ") did not match the verified %s profile",
         actionAddr, blSite, is12180 ? "1.21.80" : "1.26.60");
    return false;
  }

  bool expected = false;
  if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                  std::memory_order_acq_rel)) {
    return false;
  }

  g_base = base;
  g_profile = profile;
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

  LOGI("AutoClicker hooked: profile=%s base=0x%" PRIxPTR " getLocalPlayer=0x%" PRIxPTR
       " tick=0x%" PRIxPTR " action=0x%" PRIxPTR " (bl=0x%" PRIxPTR ")",
       is12180 ? "1.21.80" : "1.26.60",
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
