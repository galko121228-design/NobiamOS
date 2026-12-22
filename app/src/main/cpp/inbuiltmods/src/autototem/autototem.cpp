// Auto Totem for the in-game overlay (Minecraft 1.21.80, libminecraftpe.so).
//
// The module uses the game's own item-stack-request pipeline: it never edits the inventory
// directly, it only builds a vanilla ItemStackRequestActionSwap (same recipe the UI handler at
// 0xabaac54 uses) and hands it to the client ItemStackNetManager:
//
//   LocalPlayer::tick  (vtable slot 0xc8/8 = 25, RVA 0x6540bf4)
//     original tick first  ->  ItemStackNetManagerClient::sendPending (0xaaf80dc) is called
//     inside the original tick (0x65416bc), so the outgoing queue is drained every tick
//     then, when the module is enabled:
//       mgr = *(LocalPlayer + 0x9e8)
//       skip unless mgr != 0, *(u8*)(mgr + 8) != 0 (the flag sendPending 0xaaf80dc
//       checks before draining the queue), *(mgr + 0x60) == 0, *(mgr + 0x68) == 0
//       offhand stack = *(PlayerInventory + 0x580) + 0x18   (empty or not a totem?)
//       search the 36 inventory stacks (Inventory + 0x140 vector, stride 0x98)
//       find "totem_of_undying" by item name string (Item + 0xa8 HashedString -> +0xb0 string)
//       SlotInfo src = {containerId 28 (hotbar) / 29 (inventory), slot idx, net-id payload}
//       SlotInfo dst = {containerId 34 (offhand), slot 1, net-id payload of the offhand stack}
//       guard   0xab04034(&guard, mgr)         begin request
//       factory 0xabb2a0c(src, dst) -> swap action
//       add     0xab04094(&guard, &action)     addRequestAction (0xaaf82a4)
//       finish  0xab0405c(&guard)              end request + push to outgoing queue
//
// The request is drained by the original tick on the next tick.
//
// Safety:
//   * the hook is installed at most once (CAS) and only after the LocalPlayer tick vtable slot,
//     its 48-byte entry prefix and every helper function used by the module were resolved,
//     bounds-checked as executable and byte-verified against the 1.21.80 binary; otherwise the
//     module fails closed;
//   * the detour calls the original tick first and does no JNI calls, allocation or logging on
//     the hot path (a log line is emitted only when a swap request is sent or the search state
//     changes);
//   * a 500 ms cooldown between requests guards against spamming the server.
#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>

#include <atomic>
#include <cinttypes>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <ctime>
#include <mutex>

#include "pl/memory/Hook.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "LeviAutoTotem"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr const char *kLocalPlayerTypeName = "11LocalPlayer";
// LocalPlayer vtable slot 25 (0xc8/8) is LocalPlayer::tick at RVA 0x6540bf4.
// Slot 0x700/8 (224) at 0x65424ec is setContainerManagerModel(shared_ptr), not the tick.
constexpr size_t kLocalPlayerTickVtableSlot = 0xc8 / sizeof(void *);  // 25
constexpr uintptr_t kLocalPlayerTickRva = 0x6540bf4;

// 1.21.80 helper RVAs, all relative to the loaded libminecraftpe.so.
constexpr uintptr_t kSlotInfoPayloadRva = 0xaaf23c8;  // copy net-id payload from stack+0x80
constexpr uintptr_t kStackNetIdRva = 0xb9fa624;       // add x0, x0, #0x80 ; ret
constexpr uintptr_t kGuardRva = 0xab04034;            // ItemStackRequest guard / beginRequest
constexpr uintptr_t kFinishRva = 0xab0405c;           // endRequest + push to outgoing queue
constexpr uintptr_t kAddActionRva = 0xab04094;        // addRequestAction wrapper (0xaaf82a4)
constexpr uintptr_t kSwapFactoryRva = 0xabb2a0c;      // make_unique<ItemStackRequestActionSwap>

// LocalPlayer::tick entry: str d8, [sp, #-0x70]!; stp x29, x30, [sp, #0x10];
// add x29, sp, #0x10; stp x28, x27, [sp, #0x20]; stp x26, x25, [sp, #0x30];
// stp x24, x23, [sp, #0x40]; stp x22, x21, [sp, #0x50]; stp x20, x19, [sp, #0x60];
// sub sp, sp, #0x270; mrs x25, tpidr_el0; mov x19, x0; ldr x8, [x25, #0x28];
// stur x8, [x29, #-0x20]; ldrb w8, [x0, #0xdc8]
constexpr uint8_t kTickEntry[] = {
    0xe8, 0x0f, 0x19, 0xfc, 0xfd, 0x7b, 0x01, 0xa9,
    0xfd, 0x43, 0x00, 0x91, 0xfc, 0x6f, 0x02, 0xa9,
    0xfa, 0x67, 0x03, 0xa9, 0xf8, 0x5f, 0x04, 0xa9,
    0xf6, 0x57, 0x05, 0xa9, 0xf4, 0x4f, 0x06, 0xa9,
    0xff, 0xc3, 0x09, 0xd1, 0x59, 0xd0, 0x3b, 0xd5,
    0xf3, 0x03, 0x00, 0xaa, 0x28, 0x17, 0x40, 0xf9,
};

constexpr uint8_t kSlotInfoPayloadEntry[] = {
    0xff, 0x43, 0x01, 0xd1, 0xfd, 0x7b, 0x02, 0xa9,
    0xfd, 0x83, 0x00, 0x91, 0xf5, 0x1b, 0x00, 0xf9,
    0xf4, 0x4f, 0x04, 0xa9, 0x55, 0xd0, 0x3b, 0xd5,
    0x09, 0x00, 0x80, 0x12, 0xa8, 0x16, 0x40, 0xf9,
};

constexpr uint8_t kStackNetIdEntry[] = {
    0x00, 0x00, 0x02, 0x91, 0xc0, 0x03, 0x5f, 0xd6,
};

constexpr uint8_t kGuardEntry[] = {
    0x01, 0x00, 0x00, 0xf9, 0x28, 0x30, 0x40, 0xf9,
    0x1f, 0x01, 0x00, 0xf1, 0xe9, 0x17, 0x9f, 0x1a,
    0x09, 0x20, 0x00, 0x39, 0x48, 0x00, 0x00, 0xb4,
    0xc0, 0x03, 0x5f, 0xd6,
};

constexpr uint8_t kFinishEntry[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf3, 0x0b, 0x00, 0xf9,
    0xfd, 0x03, 0x00, 0x91, 0xf3, 0x03, 0x00, 0xaa,
    0x08, 0x20, 0x40, 0x39,
};

constexpr uint8_t kAddActionEntry[] = {
    0xff, 0xc3, 0x00, 0xd1, 0xfd, 0x7b, 0x01, 0xa9,
    0xfd, 0x43, 0x00, 0x91, 0xf3, 0x13, 0x00, 0xf9,
    0x53, 0xd0, 0x3b, 0xd5,
};

constexpr uint8_t kSwapFactoryEntry[] = {
    0xfd, 0x7b, 0xbd, 0xa9, 0xf6, 0x57, 0x01, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xf4, 0x4f, 0x02, 0xa9,
    0xf6, 0x03, 0x00, 0xaa, 0x00, 0x0c, 0x80, 0x52,
    0xf5, 0x03, 0x01, 0xaa,
};

// LocalPlayer / PlayerInventory layout on 1.21.80.
constexpr size_t kPlayerItemStackNetManager = 0x9e8;
constexpr size_t kPlayerInventory = 0x580;
constexpr size_t kPlayerInventoryOffhand = 0x18;   // embedded ItemStack
constexpr size_t kPlayerInventoryContainer = 0xb8; // Inventory*
constexpr size_t kInventoryItemsBegin = 0x140;     // std::vector<ItemStack>
constexpr size_t kInventoryItemsEnd = 0x148;
constexpr size_t kItemStackStride = 0x98;
constexpr size_t kItemStackHandle = 0x08;          // handle -> [handle] = Item*
constexpr size_t kItemStackNetIdOffset = 0x80;     // ItemStack extra part (net-id payload)
constexpr size_t kItemNameString = 0xb0;           // Item+0xa8 HashedString, std::string at +0xb0
constexpr size_t kInventorySlots = 36;
constexpr size_t kHotbarSlots = 9;

// ContainerId values of the 1.21.80 container models.
constexpr uint8_t kContainerHotbar = 28;
constexpr uint8_t kContainerInventory = 29;
constexpr uint8_t kContainerOffhand = 34;
constexpr uint8_t kOffhandSlot = 1;

// ItemStackNetManagerClient request guard object (16 bytes): {mgr, bool active}.
struct RequestGuard {
  uintptr_t mgr;
  uint8_t active;
  uint8_t pad[7];
};

// SlotInfo (0x28 bytes) as serialized by the item-stack-request codec.
struct SlotInfo {
  uint8_t containerId;  // +0x00
  uint8_t pad0[3];
  int32_t rawId;        // +0x04
  uint8_t hasValue;     // +0x08
  uint8_t pad1[3];
  uint8_t slot;         // +0x0c
  uint8_t pad2[3];
  uint8_t payload[0x10]; // +0x10 net-id payload
  int32_t variant;      // +0x20
  uint8_t pad3[4];
};
static_assert(sizeof(SlotInfo) == 0x28, "SlotInfo layout");
static_assert(sizeof(RequestGuard) == 16, "RequestGuard layout");

// Non-trivial return type so the compiler passes the hidden return slot in x8, matching the
// AAPCS64 C++ ABI of 0xabb2a0c. The destructor deliberately does not free: 0xab04094 moves the
// action out of this storage (and clears it) before taking ownership.
struct ActionSlot {
  void *action;
  ~ActionSlot() {}
};

using LocalPlayerTickFn = void (*)(void *);
using GuardFn = void (*)(RequestGuard *, void *);
using FinishFn = void (*)(RequestGuard *);
using AddActionFn = void (*)(RequestGuard *, ActionSlot *);
using SwapFactoryFn = ActionSlot (*)(const SlotInfo *, const SlotInfo *);
using SlotInfoPayloadFn = void (*)(void *, void *);
using StackNetIdFn = void *(*)(void *);

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};

LocalPlayerTickFn g_tickOrig = nullptr;
GuardFn g_guard = nullptr;
FinishFn g_finish = nullptr;
AddActionFn g_addAction = nullptr;
SwapFactoryFn g_swapFactory = nullptr;
SlotInfoPayloadFn g_slotInfoPayload = nullptr;
StackNetIdFn g_stackNetId = nullptr;

// Game-thread only (rendezvous inside the hook), kept atomic for clean visibility.
std::atomic<uint64_t> g_nextAllowedMs{0};
std::atomic<int> g_lastLoggedState{-1};

uint64_t nowMs() {
  timespec ts;
  clock_gettime(CLOCK_MONOTONIC, &ts);
  return static_cast<uint64_t>(ts.tv_sec) * 1000ull +
         static_cast<uint64_t>(ts.tv_nsec) / 1000000ull;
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

// libc++ std::string (24 bytes), verified against 0x5397fac / 0xe0907f4:
//   ldp x10, x9, [x1, #8] ; ldrb w8, [x1] ; tst w8, #1 ; lsr x8, w8, #1
//   csinc x1, x9, x1, ne ; csel x2, x8, x10, eq
// short form: size = first >> 1, characters inline from +1.
// long form:  flag in bit 0 of +0, size at +8, data pointer at +16.
bool readStdString(const uint8_t *str, char *out, size_t cap) {
  if (cap == 0) return false;
  out[0] = '\0';
  const uint8_t first = str[0];
  const char *data;
  size_t len;
  if ((first & 1) != 0) {
    len = load<size_t>(str, 8);
    const void *ptr = load<const void *>(str, 16);
    if (ptr == nullptr || len == 0 || len >= cap) return false;
    data = static_cast<const char *>(ptr);
  } else {
    len = static_cast<size_t>(first) >> 1;
    if (len == 0 || len >= cap) return false;
    data = reinterpret_cast<const char *>(str + 1);
  }
  std::memcpy(out, data, len);
  out[len] = '\0';
  return true;
}

// Returns the item's full identifier string ("minecraft:totem_of_undying") into out.
bool itemFullName(const void *item, char *out, size_t cap) {
  if (!readStdString(static_cast<const uint8_t *>(item) + kItemNameString, out, cap)) {
    return false;
  }
  return true;
}

bool isTotemItem(const void *item) {
  if (item == nullptr) return false;
  // Basic sanity: the vtable pointer must point into a readable module segment.
  const void *vtable = load<const void *>(item, 0);
  if (vtable == nullptr || !isReadable(vtable)) return false;
  char name[64];
  if (!itemFullName(item, name, sizeof(name))) return false;
  // Item ctor builds "minecraft:" + short name as a HashedString at Item+0xa8 (std::string at
  // +0xb0). Accept the short form as well in case a stack refers to an item registered without
  // a namespace.
  return std::strcmp(name, "minecraft:totem_of_undying") == 0 ||
         std::strcmp(name, "totem_of_undying") == 0;
}

bool stackItem(const void *stack, void **outItem) {
  const void *handle = load<const void *>(stack, kItemStackHandle);
  if (handle == nullptr) return false;
  const void *item = load<const void *>(handle, 0);
  if (item == nullptr) return false;
  *outItem = const_cast<void *>(item);
  return true;
}

bool isTotemStack(const void *stack) {
  void *item = nullptr;
  if (!stackItem(stack, &item)) return false;
  return isTotemItem(item);
}

void setStateAndLog(int state, const char *message) {
  if (g_lastLoggedState.load(std::memory_order_relaxed) == state) return;
  g_lastLoggedState.store(state, std::memory_order_relaxed);
  if (message != nullptr) LOGI("%s", message);
}

// Reason codes for the state-change log (one line per state change, tag LeviAutoTotem):
//   0 no totem in inventory, 1 previous request still queued, 2 offhand already holds a
//   totem, 3 swap action allocation failed, 4 request queued, 5 net manager send flag
//   (mgr+8) is off, 6 no net manager, 7 request already open (mgr+0x60), 8 cooldown,
//   9 no player inventory, 10 no inventory container, 11 unexpected inventory vector,
//   12 request guard not active.
void trySwapTotem(void *self) {
  const uintptr_t mgr = load<uintptr_t>(self, kPlayerItemStackNetManager);
  if (mgr == 0) {
    setStateAndLog(6, "No ItemStackNetManagerClient yet");
    return;
  }
  // 0xaaf3bb0 (vtable+0x10) = ldrb w0,[x0,#8] ; ret. sendPending (0xaaf80dc) tests this
  // byte through the vtable and drops the outgoing queue when it is zero, so it must be
  // read as a single byte (mgr+9 is always 1 from the constructor and must not leak in).
  if (load<uint8_t>(reinterpret_cast<const void *>(mgr), 8) == 0) {
    setStateAndLog(5, "ItemStackNetManagerClient cannot send requests (flag +8 is off)");
    return;
  }
  // A request is already open.
  if (load<uintptr_t>(reinterpret_cast<const void *>(mgr), 0x60) != 0) {
    setStateAndLog(7, "A request is already open");
    return;
  }
  // A previous request has not been drained by sendPending yet.
  if (load<uintptr_t>(reinterpret_cast<const void *>(mgr), 0x68) != 0) {
    setStateAndLog(1, "Waiting for the previous request to be sent");
    return;
  }

  const uintptr_t playerInv = load<uintptr_t>(self, kPlayerInventory);
  if (playerInv == 0) {
    setStateAndLog(9, "Player inventory is not available yet");
    return;
  }
  const uintptr_t offhandStack = playerInv + kPlayerInventoryOffhand;
  if (isTotemStack(reinterpret_cast<const void *>(offhandStack))) {
    setStateAndLog(2, "Offhand already holds a totem");
    return;
  }

  const uintptr_t inventory = load<uintptr_t>(reinterpret_cast<const void *>(playerInv),
                                              kPlayerInventoryContainer);
  if (inventory == 0) {
    setStateAndLog(10, "Inventory container is not available yet");
    return;
  }
  const uintptr_t begin = load<uintptr_t>(reinterpret_cast<const void *>(inventory),
                                          kInventoryItemsBegin);
  const uintptr_t end = load<uintptr_t>(reinterpret_cast<const void *>(inventory),
                                        kInventoryItemsEnd);
  if (begin == 0 || end <= begin) {
    setStateAndLog(11, "Inventory vector is empty or invalid");
    return;
  }
  size_t count = (end - begin) / kItemStackStride;
  if (count > kInventorySlots) {
    setStateAndLog(11, "Inventory vector is larger than 36 stacks");
    return;
  }

  const void *srcStack = nullptr;
  size_t srcIndex = 0;
  for (size_t i = 0; i < count; ++i) {
    const void *stack = reinterpret_cast<const void *>(begin + i * kItemStackStride);
    if (isTotemStack(stack)) {
      srcStack = stack;
      srcIndex = i;
      break;
    }
  }
  if (srcStack == nullptr) {
    setStateAndLog(0, "No totem of undying found in inventory");
    return;
  }

  const uint64_t now = nowMs();
  if (now < g_nextAllowedMs.load(std::memory_order_relaxed)) {
    setStateAndLog(8, "Cooldown between requests");
    return;
  }

  const uint8_t srcContainer =
      srcIndex < kHotbarSlots ? kContainerHotbar : kContainerInventory;
  const uint8_t srcSlot = static_cast<uint8_t>(srcIndex);

  // SlotInfo fields mirror 0xabb25cc: containerId (+0) and rawId (+4) come from the
  // container model description (rawId is 0 for the player inventory/offhand models,
  // see 0xabe7e90/0xab7c4c8: str wzr,[sp,#0xc]), hasValue (+8) is the description byte
  // (also 0), slot (+0xc) is getSlotOffset()+index, and the net-id payload (+0x10..+0x23,
  // ending in the -1/no-id variant tag at +0x20) is built by 0xaaf23c8 from stack+0x80.
  SlotInfo src{};
  src.containerId = srcContainer;
  src.slot = srcSlot;
  src.variant = -1;
  SlotInfo dst{};
  dst.containerId = kContainerOffhand;
  dst.slot = kOffhandSlot;
  dst.variant = -1;

  g_slotInfoPayload(src.payload, g_stackNetId(const_cast<void *>(srcStack)));
  g_slotInfoPayload(dst.payload,
                    g_stackNetId(reinterpret_cast<void *>(offhandStack)));

  RequestGuard guard{};
  g_guard(&guard, reinterpret_cast<void *>(mgr));
  if (guard.active == 0) {
    // Should not happen: we checked *(mgr+0x60) == 0 above. Finish to be safe.
    g_finish(&guard);
    setStateAndLog(12, "Request guard was not activated");
    return;
  }

  ActionSlot action = g_swapFactory(&src, &dst);
  if (action.action == nullptr) {
    g_finish(&guard);
    setStateAndLog(3, "Failed to allocate swap action");
    return;
  }
  g_addAction(&guard, &action);
  g_finish(&guard);

  g_nextAllowedMs.store(now + 500, std::memory_order_relaxed);
  setStateAndLog(4, nullptr);
  LOGI("Sent swap request: totem from index %zu (container %u, slot %u) -> offhand",
       srcIndex, static_cast<unsigned>(srcContainer),
       static_cast<unsigned>(srcSlot));
}

void localPlayerTickHook(void *self) {
  if (g_tickOrig != nullptr) {
    g_tickOrig(self);
  }
  if (self == nullptr || !g_enabled.load(std::memory_order_acquire)) return;
  trySwapTotem(self);
}

static std::mutex g_initMutex;

bool installHooks() {
  std::lock_guard<std::mutex> lock(g_initMutex);
  if (g_initialized.load(std::memory_order_acquire)) return true;
  if (g_installAttempted.load(std::memory_order_acquire)) {
    LOGE("AutoTotem hook installation was already attempted and did not complete");
    return false;
  }

  const uintptr_t target = pl::memory::resolveVtableFunction(
      kLocalPlayerTypeName, kLocalPlayerTickVtableSlot, "libminecraftpe.so");
  if (target == 0 || !isExecutable(reinterpret_cast<const void *>(target))) {
    LOGE("Failed to resolve LocalPlayer::tick: 0x%" PRIxPTR, target);
    return false;
  }
  if (!matchesEntry(target, kTickEntry, sizeof(kTickEntry))) {
    LOGE("LocalPlayer slot %zu at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         kLocalPlayerTickVtableSlot, target);
    return false;
  }
  if (target < kLocalPlayerTickRva) {
    LOGE("LocalPlayer::tick address 0x%" PRIxPTR " is below its RVA", target);
    return false;
  }
  const uintptr_t base = target - kLocalPlayerTickRva;

  const auto verifyHelper = [base](uintptr_t rva, const uint8_t *entry, size_t size,
                                   const char *name) -> uintptr_t {
    const uintptr_t addr = base + rva;
    if (addr == 0 || !isExecutable(reinterpret_cast<const void *>(addr)) ||
        !matchesEntry(addr, entry, size)) {
      LOGE("AutoTotem helper %s at 0x%" PRIxPTR
           " did not match the verified 1.21.80 profile",
           name, addr);
      return 0;
    }
    return addr;
  };

  const uintptr_t payloadAddr =
      verifyHelper(kSlotInfoPayloadRva, kSlotInfoPayloadEntry,
                   sizeof(kSlotInfoPayloadEntry), "SlotInfo payload");
  const uintptr_t netIdAddr =
      verifyHelper(kStackNetIdRva, kStackNetIdEntry, sizeof(kStackNetIdEntry),
                   "ItemStack net id");
  const uintptr_t guardAddr =
      verifyHelper(kGuardRva, kGuardEntry, sizeof(kGuardEntry), "request guard");
  const uintptr_t finishAddr =
      verifyHelper(kFinishRva, kFinishEntry, sizeof(kFinishEntry), "request finish");
  const uintptr_t addAddr =
      verifyHelper(kAddActionRva, kAddActionEntry, sizeof(kAddActionEntry),
                   "addRequestAction");
  const uintptr_t factoryAddr =
      verifyHelper(kSwapFactoryRva, kSwapFactoryEntry, sizeof(kSwapFactoryEntry),
                   "swap factory");
  if (payloadAddr == 0 || netIdAddr == 0 || guardAddr == 0 || finishAddr == 0 ||
      addAddr == 0 || factoryAddr == 0) {
    return false;
  }

  bool expected = false;
  if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                  std::memory_order_acq_rel)) {
    return false;
  }

  g_slotInfoPayload = reinterpret_cast<SlotInfoPayloadFn>(payloadAddr);
  g_stackNetId = reinterpret_cast<StackNetIdFn>(netIdAddr);
  g_guard = reinterpret_cast<GuardFn>(guardAddr);
  g_finish = reinterpret_cast<FinishFn>(finishAddr);
  g_addAction = reinterpret_cast<AddActionFn>(addAddr);
  g_swapFactory = reinterpret_cast<SwapFactoryFn>(factoryAddr);

  if (pl::memory::hook(reinterpret_cast<void *>(target),
                       reinterpret_cast<void *>(localPlayerTickHook),
                       reinterpret_cast<void **>(&g_tickOrig)) != 0 ||
      g_tickOrig == nullptr) {
    LOGE("Failed to install LocalPlayer::tick hook at 0x%" PRIxPTR, target);
    return false;
  }

  LOGI("AutoTotem hooked LocalPlayer::tick at 0x%" PRIxPTR
       " helpers guard=0x%" PRIxPTR " finish=0x%" PRIxPTR " add=0x%" PRIxPTR
       " factory=0x%" PRIxPTR " payload=0x%" PRIxPTR,
       target, guardAddr, finishAddr, addAddr, factoryAddr, payloadAddr);
  return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AutoTotemMod_nativeInit(
    JNIEnv *, jclass) {
  if (g_initialized.load(std::memory_order_acquire)) {
    return JNI_TRUE;
  }
  if (g_installAttempted.load(std::memory_order_acquire)) {
    return JNI_FALSE;
  }
  if (!installHooks()) {
    return JNI_FALSE;
  }
  g_initialized.store(true, std::memory_order_release);
  return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AutoTotemMod_nativeSetEnabled(
    JNIEnv *, jclass, jboolean enabled) {
  const bool enable = enabled == JNI_TRUE && g_initialized.load(std::memory_order_acquire);
  g_enabled.store(enable, std::memory_order_release);
  if (!enable) {
    g_lastLoggedState.store(-1, std::memory_order_relaxed);
    g_nextAllowedMs.store(0, std::memory_order_relaxed);
  }
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AutoTotemMod_nativeIsInitialized(
    JNIEnv *, jclass) {
  return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
