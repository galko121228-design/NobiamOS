// Auto Totem (rebuild) for Minecraft 1.21.80 / libminecraftpe.so.
//
// Everything below is based on CONFIRMED binary facts (RVA = file offset; VA = RVA + 0x100000).
// See docs/autototem/NOTES.md and docs/autototem/EVIDENCE.md for the disassembly evidence.
//
// Trigger:
//   LocalPlayer::handleActorEvent (vtable slot 70 = 0x230/8, RVA 0x654a460) with
//   ActorEvent 0x41 (totem activation). Player::handleActorEvent (0xac9a3fc, slot 70 of the
//   Player vtable) ignores 0x41 and RemotePlayer inherits Player, so this slot fires ONLY for the
//   local player's own totem.
//
// Refill logic (order-independent w.r.t. the server's slot update packet):
//   handleActorEventHook: call the original first, then if enabled and eventId == 0x41 arm a
//   pending refill with a short window (kPendingWindowMs).
//   tickHook (vtable slot 25 = 0xc8/8, RVA 0x6540bf4): call the original first, then while armed:
//     offhand = getOffhand(self)            0xaf736fc -> ItemStack const& (offhand slot)
//     isTotem(offhand)                      -> keep waiting: either the slot update has not arrived
//                                              yet, or the totem really remains in the offhand
//     offhand is not a totem:
//       find a totem among the 36 Inventory slots (vector @ Inventory+0x140/+0x148, stride 0x98)
//       no totem -> disarm
//       offhand empty     -> ItemStackRequestActionPlace(amount, src, dst=offhand)
//       offhand occupied  -> ItemStackRequestActionSwap(src, dst=offhand)   (e.g. shield)
//     the request goes through the vanilla ItemStackNetManagerClient pipeline:
//       request guard 0xab04034 -> add action 0xab04094 -> finish 0xab0405c
//
// Item identification:
//   isItem = 0xb9e2b60(stack, HashedString const*, false). The HashedString of
//   "minecraft:totem_of_undying" (hash 0x4f6f857bc820ff04) is loaded from the global slot at
//   RVA 0xeb6d1a0 (the same slot Mob::getEquippedTotem 0xac9e024 uses).
//
// Safety:
//   * hooks are installed at most once and only after every vtable slot, entry prefix and
//     helper was resolved and byte-verified against the 1.21.80 binary; otherwise fail closed;
//   * the detours call the original first; no JNI, no allocation, logging only on state changes;
//   * nothing touches the inventory when the module is disabled;
//   * the offhand is READ through the game's own getter; no inventory memory is written directly.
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

// Vtable slots of LocalPlayer (RTTI "11LocalPlayer").
constexpr size_t kTickVtableSlot = 0xc8 / sizeof(void *);        // 25
constexpr size_t kActorEventVtableSlot = 0x230 / sizeof(void *); // 70

// 1.21.80 RVAs (file offsets) relative to the loaded libminecraftpe.so.
constexpr uintptr_t kTickRva = 0x6540bf4;         // LocalPlayer::tick
constexpr uintptr_t kActorEventRva = 0x654a460;   // LocalPlayer::handleActorEvent
constexpr uintptr_t kGetOffhandRva = 0xaf736fc;   // getOffhandSlot(player) -> ItemStack const&
constexpr uintptr_t kIsItemRva = 0xb9e2b60;       // isItem(stack, HashedString const*, bool)
constexpr uintptr_t kPlaceFactoryRva = 0xabb2934; // make_unique<ItemStackRequestActionPlace>
constexpr uintptr_t kSwapFactoryRva = 0xabb2a0c;  // make_unique<ItemStackRequestActionSwap>
constexpr uintptr_t kGuardRva = 0xab04034;        // ItemStackRequest guard / beginRequest
constexpr uintptr_t kFinishRva = 0xab0405c;       // endRequest + push to outgoing queue
constexpr uintptr_t kAddActionRva = 0xab04094;    // addRequestAction wrapper
constexpr uintptr_t kSlotInfoPayloadRva = 0xaaf23c8; // copy net-id payload from stack+0x80
constexpr uintptr_t kStackNetIdRva = 0xb9fa624;   // add x0, x0, #0x80 ; ret

// Global pointer slot -> static HashedString("minecraft:totem_of_undying");
// also holds the expected 64-bit hash for a runtime sanity check.
constexpr uintptr_t kTotemHashSlotRva = 0xeb6d1a0;
constexpr uint64_t kTotemHash = 0x4f6f857bc820ff04ull;

// Entry byte prefixes used to verify that the loaded library matches the 1.21.80 profile.
// LocalPlayer::tick: str d8,[sp,#-0x70]!; stp x29,x30,[sp,#0x10]; ...; ldrb w8,[x0,#0xdc8]
constexpr uint8_t kTickEntry[] = {
    0xe8, 0x0f, 0x19, 0xfc, 0xfd, 0x7b, 0x01, 0xa9,
    0xfd, 0x43, 0x00, 0x91, 0xfc, 0x6f, 0x02, 0xa9,
    0xfa, 0x67, 0x03, 0xa9, 0xf8, 0x5f, 0x04, 0xa9,
    0xf6, 0x57, 0x05, 0xa9, 0xf4, 0x4f, 0x06, 0xa9,
    0xff, 0xc3, 0x09, 0xd1, 0x59, 0xd0, 0x3b, 0xd5,
    0xf3, 0x03, 0x00, 0xaa, 0x28, 0x17, 0x40, 0xf9,
};

// LocalPlayer::handleActorEvent: sub sp,sp,#0xb0; str d8,[sp,#0x70]; ...
constexpr uint8_t kActorEventEntry[] = {
    0xff, 0xc3, 0x02, 0xd1, 0xe8, 0x3b, 0x00, 0xfd,
    0xfd, 0xfb, 0x07, 0xa9, 0xfd, 0xe3, 0x01, 0x91,
    0xf7, 0x47, 0x00, 0xf9, 0xf6, 0x57, 0x09, 0xa9,
    0xf4, 0x4f, 0x0a, 0xa9, 0x57, 0xd0, 0x3b, 0xd5,
    0x29, 0x1c, 0x00, 0x12, 0xf4, 0x03, 0x02, 0x2a,
    0xf5, 0x03, 0x01, 0x2a, 0xf3, 0x03, 0x00, 0xaa,
};

// getOffhandSlot trampoline: stp x29,x30,[sp,#-0x10]!; add x0,x0,#8; bl ...; ldr x8,[x0];
// mov w1,#1; ldr x2,[x8,#0x40]; ldp ...; br x2
constexpr uint8_t kGetOffhandEntry[] = {
    0xfd, 0x7b, 0xbf, 0xa9, 0xfd, 0x03, 0x00, 0x91,
    0x00, 0x20, 0x00, 0x91, 0x98, 0x38, 0xf3, 0x97,
    0x08, 0x00, 0x40, 0xf9, 0x21, 0x00, 0x80, 0x52,
    0x02, 0x21, 0x40, 0xf9, 0xfd, 0x7b, 0xc1, 0xa8,
    0x40, 0x00, 0x1f, 0xd6,
};

// isItem 0xb9e2b60: stp x29,x30,[sp,#-0x20]!; ...; tbz w2,#0 ...
constexpr uint8_t kIsItemEntry[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf3, 0x0b, 0x00, 0xf9,
    0xfd, 0x03, 0x00, 0x91, 0xf3, 0x03, 0x00, 0xaa,
    0xc2, 0x01, 0x00, 0x36, 0xe0, 0x03, 0x01, 0xaa,
    0xf0, 0xb7, 0x9a, 0x94, 0xe8, 0x03, 0x00, 0xaa,
};

// makePlace 0xabb2934: stp x29,x30,[sp,#-0x40]!; ...; mov w0,#0x60
constexpr uint8_t kPlaceFactoryEntry[] = {
    0xfd, 0x7b, 0xbc, 0xa9, 0xf7, 0x0b, 0x00, 0xf9,
    0xfd, 0x03, 0x00, 0x91, 0xf6, 0x57, 0x02, 0xa9,
    0xf4, 0x4f, 0x03, 0xa9, 0xf7, 0x03, 0x00, 0xaa,
    0x00, 0x0c, 0x80, 0x52, 0xf5, 0x03, 0x02, 0xaa,
};

constexpr uint8_t kSwapFactoryEntry[] = {
    0xfd, 0x7b, 0xbd, 0xa9, 0xf6, 0x57, 0x01, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xf4, 0x4f, 0x02, 0xa9,
    0xf6, 0x03, 0x00, 0xaa, 0x00, 0x0c, 0x80, 0x52,
    0xf5, 0x03, 0x01, 0xaa,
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

constexpr uint8_t kSlotInfoPayloadEntry[] = {
    0xff, 0x43, 0x01, 0xd1, 0xfd, 0x7b, 0x02, 0xa9,
    0xfd, 0x83, 0x00, 0x91, 0xf5, 0x1b, 0x00, 0xf9,
    0xf4, 0x4f, 0x04, 0xa9, 0x55, 0xd0, 0x3b, 0xd5,
    0x09, 0x00, 0x80, 0x12, 0xa8, 0x16, 0x40, 0xf9,
};

constexpr uint8_t kStackNetIdEntry[] = {
    0x00, 0x00, 0x02, 0x91, 0xc0, 0x03, 0x5f, 0xd6,
};

// 1.21.80 layouts.
constexpr size_t kPlayerItemStackNetManager = 0x9e8; // ItemStackNetManagerClient*
constexpr size_t kPlayerInventory = 0x580;           // PlayerInventory*
constexpr size_t kPlayerInventoryContainer = 0xb8;   // Inventory*
constexpr size_t kInventoryItemsBegin = 0x140;       // std::vector<ItemStack>
constexpr size_t kInventoryItemsEnd = 0x148;
constexpr size_t kItemStackStride = 0x98;
constexpr size_t kItemStackHandle = 0x08;            // handle -> [handle] = Item*
constexpr size_t kItemStackCount = 0x24;             // short count
constexpr size_t kItemStackNetIdOffset = 0x80;       // net-id payload tail
constexpr size_t kInventorySlots = 36;
constexpr size_t kHotbarSlots = 9;

// Container ids of the 1.21.80 container models (verified via their ctors + slot mapping:
// InventoryContainerModel::getSlot(29, slot) = Inventory::getItem(9 + slot), hotbar -> 0 + slot).
constexpr uint8_t kContainerHotbar = 28;
constexpr uint8_t kContainerInventory = 29;
constexpr uint8_t kContainerOffhand = 34;
constexpr uint8_t kOffhandSlot = 1;

constexpr int kActorEventTotem = 0x41;
constexpr uint64_t kPendingWindowMs = 1000; // wait for the server's slot update after the event
constexpr uint64_t kCooldownMs = 500;

// ItemStackNetManagerClient request guard object (16 bytes): {mgr, bool active}.
struct RequestGuard {
  uintptr_t mgr;
  uint8_t active;
  uint8_t pad[7];
};

// SlotInfo (0x28 bytes) as serialized by the item-stack-request codec:
//   +0x00 u8 containerId, +0x04 i32 netIdRaw, +0x08 i32 hasValue, +0x0c u8 slot,
//   +0x10 payload[0x10] (net-id variant values), +0x20 i32 variant type.
struct SlotInfo {
  uint8_t containerId;
  uint8_t pad0[3];
  int32_t rawId;
  uint8_t hasValue;
  uint8_t pad1[3];
  uint8_t slot;
  uint8_t pad2[3];
  uint8_t payload[0x10];
  int32_t variant;
  uint8_t pad3[4];
};
static_assert(sizeof(SlotInfo) == 0x28, "SlotInfo layout");
static_assert(sizeof(RequestGuard) == 16, "RequestGuard layout");

// Non-trivial return type so the compiler passes the hidden return slot in x8, matching the
// AAPCS64 C++ ABI of the factories. The destructor deliberately does not free: 0xab04094 moves
// the action out of this storage before taking ownership.
struct ActionSlot {
  void *action;
  ~ActionSlot() {}
};

using TickFn = void (*)(void *);
using ActorEventFn = void (*)(void *, int, int);
using GetOffhandFn = const void *(*)(void *);
using IsItemFn = bool (*)(const void *, const void *, bool);
using GuardFn = void (*)(RequestGuard *, void *);
using FinishFn = void (*)(RequestGuard *);
using AddActionFn = void (*)(RequestGuard *, ActionSlot *);
using PlaceFactoryFn = ActionSlot (*)(const int32_t *, const SlotInfo *, const SlotInfo *);
using SwapFactoryFn = ActionSlot (*)(const SlotInfo *, const SlotInfo *);
using SlotInfoPayloadFn = void (*)(void *, void *);
using StackNetIdFn = void *(*)(void *);

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};

TickFn g_tickOrig = nullptr;
ActorEventFn g_actorEventOrig = nullptr;
GetOffhandFn g_getOffhand = nullptr;
IsItemFn g_isItem = nullptr;
GuardFn g_guard = nullptr;
FinishFn g_finish = nullptr;
AddActionFn g_addAction = nullptr;
PlaceFactoryFn g_placeFactory = nullptr;
SwapFactoryFn g_swapFactory = nullptr;
SlotInfoPayloadFn g_slotInfoPayload = nullptr;
StackNetIdFn g_stackNetId = nullptr;
const void *g_totemHashString = nullptr;

// Game-thread only (rendezvous inside the hooks), kept atomic for clean visibility.
std::atomic<bool> g_pending{false};
std::atomic<uint64_t> g_pendingDeadlineMs{0};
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

inline bool isTotemStack(const void *stack) {
  return g_isItem != nullptr && stack != nullptr &&
         g_isItem(stack, g_totemHashString, false);
}

// An ItemStack is empty when it has no item handle (stack+0x08 -> pointer whose first word is
// the Item*, verified in 0xb9e2b60 / 0xac9e024 / 0xb9ff66c).
inline bool stackIsEmpty(const void *stack) {
  const void *handle = load<const void *>(stack, kItemStackHandle);
  if (handle == nullptr) return true;
  return load<const void *>(handle, 0) == nullptr;
}

void setStateAndLog(int state, const char *message) {
  if (g_lastLoggedState.load(std::memory_order_relaxed) == state) return;
  g_lastLoggedState.store(state, std::memory_order_relaxed);
  if (message != nullptr) LOGI("%s", message);
}

// Tries to refill the offhand. Called from the tick hook while a totem activation is pending.
void tryRefill(void *self, uint64_t now) {
  // Reads offhand through the game's own getter (0xaf736fc -> ItemStack const&).
  const void *offhand = g_getOffhand(self);
  if (offhand == nullptr) return;

  // A totem is still in the offhand: either the server's slot update has not arrived yet or the
  // totem really remains (e.g. the stack had more than one). Keep waiting until the window ends.
  if (isTotemStack(offhand)) return;

  const uintptr_t mgr = load<uintptr_t>(self, kPlayerItemStackNetManager);
  if (mgr == 0) {
    setStateAndLog(6, "No ItemStackNetManagerClient yet");
    return;
  }
  // 0xaaf3bb0 (vtable+0x10) = ldrb w0,[x0,#8] ; ret. sendPending (0xaaf80dc) tests this byte
  // through the vtable and drops the outgoing queue when it is zero.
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
    g_pending.store(false, std::memory_order_release);
    return;
  }
  const uintptr_t bytes = end - begin;
  if (bytes > kInventorySlots * kItemStackStride || bytes % kItemStackStride != 0) {
    setStateAndLog(11, "Inventory vector has an unexpected size");
    g_pending.store(false, std::memory_order_release);
    return;
  }
  const size_t count = bytes / kItemStackStride;

  uintptr_t srcStack = 0;
  size_t srcIndex = 0;
  for (size_t i = 0; i < count; ++i) {
    const uintptr_t stack = begin + i * kItemStackStride;
    if (isTotemStack(reinterpret_cast<const void *>(stack))) {
      srcStack = stack;
      srcIndex = i;
      break;
    }
  }
  if (srcStack == 0) {
    g_pending.store(false, std::memory_order_release);
    setStateAndLog(0, "No totem of undying found in inventory");
    return;
  }

  if (now < g_nextAllowedMs.load(std::memory_order_relaxed)) {
    setStateAndLog(8, "Cooldown between requests");
    return;
  }

  // Slot mapping (verified via InventoryContainerModel 0xabe7f60/0xabe8214 + 0xaaef0d4):
  //   hotbar    cid 28, slot 0..8   -> Inventory index 0..8
  //   inventory cid 29, slot 0..26  -> Inventory index 9..35
  //   offhand   cid 34, slot 1
  SlotInfo src{};
  if (srcIndex < kHotbarSlots) {
    src.containerId = kContainerHotbar;
    src.slot = static_cast<uint8_t>(srcIndex);
  } else {
    src.containerId = kContainerInventory;
    src.slot = static_cast<uint8_t>(srcIndex - kHotbarSlots);
  }
  SlotInfo dst{};
  dst.containerId = kContainerOffhand;
  dst.slot = kOffhandSlot;

  g_slotInfoPayload(src.payload, g_stackNetId(reinterpret_cast<void *>(srcStack)));
  g_slotInfoPayload(dst.payload, g_stackNetId(const_cast<void *>(offhand)));

  const bool offhandEmpty = stackIsEmpty(offhand);

  RequestGuard guard{};
  g_guard(&guard, reinterpret_cast<void *>(mgr));
  if (guard.active == 0) {
    // Should not happen: *(mgr+0x60) == 0 was checked above. Finish to be safe.
    g_finish(&guard);
    setStateAndLog(12, "Request guard was not activated");
    return;
  }

  ActionSlot action{nullptr};
  int32_t amount = 0;
  if (offhandEmpty) {
    int16_t stackCount = load<int16_t>(reinterpret_cast<const void *>(srcStack),
                                       kItemStackCount);
    if (stackCount <= 0) stackCount = 1;
    amount = static_cast<int32_t>(stackCount);
    action = g_placeFactory(&amount, &src, &dst);
  } else {
    action = g_swapFactory(&src, &dst);
  }
  if (action.action == nullptr) {
    g_finish(&guard);
    setStateAndLog(3, "Failed to allocate request action");
    return;
  }
  g_addAction(&guard, &action);
  g_finish(&guard);
  action.action = nullptr; // moved into the request by 0xab04094

  g_nextAllowedMs.store(now + kCooldownMs, std::memory_order_relaxed);
  g_pending.store(false, std::memory_order_release);
  g_lastLoggedState.store(4, std::memory_order_relaxed);
  LOGI("Sent %s request: totem idx=%zu (container=%u slot=%u) -> offhand (container=%u slot=%u)%s",
       offhandEmpty ? "Place" : "Swap", srcIndex,
       static_cast<unsigned>(src.containerId), static_cast<unsigned>(src.slot),
       static_cast<unsigned>(dst.containerId), static_cast<unsigned>(dst.slot),
       offhandEmpty ? "" : " [offhand occupied]");
}

void tickHook(void *self) {
  if (g_tickOrig != nullptr) {
    g_tickOrig(self);
  }
  if (self == nullptr || !g_enabled.load(std::memory_order_acquire)) return;
  if (!g_pending.load(std::memory_order_acquire)) return;

  const uint64_t now = nowMs();
  if (now > g_pendingDeadlineMs.load(std::memory_order_relaxed)) {
    g_pending.store(false, std::memory_order_release);
    LOGI("Pending refill expired: offhand still holds a totem");
    return;
  }
  tryRefill(self, now);
}

void actorEventHook(void *self, int eventId, int data) {
  if (g_actorEventOrig != nullptr) {
    g_actorEventOrig(self, eventId, data);
  }
  if (self == nullptr || !g_enabled.load(std::memory_order_acquire)) return;
  if ((eventId & 0xff) != kActorEventTotem) return;

  const uint64_t deadline = nowMs() + kPendingWindowMs;
  g_pendingDeadlineMs.store(deadline, std::memory_order_relaxed);
  g_lastLoggedState.store(-1, std::memory_order_relaxed);
  g_pending.store(true, std::memory_order_release);
  LOGI("Local totem activation (ActorEvent 0x41, data=%d) -> pending offhand refill", data);
}

static std::mutex g_initMutex;

bool installHooks() {
  std::lock_guard<std::mutex> lock(g_initMutex);
  if (g_initialized.load(std::memory_order_acquire)) return true;
  if (g_installAttempted.load(std::memory_order_acquire)) {
    LOGE("AutoTotem hook installation was already attempted and did not complete");
    return false;
  }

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

  const uintptr_t eventTarget = pl::memory::resolveVtableFunction(
      kLocalPlayerTypeName, kActorEventVtableSlot, "libminecraftpe.so");
  if (eventTarget == 0 || !isExecutable(reinterpret_cast<const void *>(eventTarget))) {
    LOGE("Failed to resolve LocalPlayer::handleActorEvent: 0x%" PRIxPTR, eventTarget);
    return false;
  }
  if (!matchesEntry(eventTarget, kActorEventEntry, sizeof(kActorEventEntry)) ||
      eventTarget < kActorEventRva || eventTarget - kActorEventRva != base) {
    LOGE("LocalPlayer::handleActorEvent slot %zu at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         kActorEventVtableSlot, eventTarget);
    return false;
  }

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

  const uintptr_t getOffhandAddr = verifyHelper(
      kGetOffhandRva, kGetOffhandEntry, sizeof(kGetOffhandEntry), "getOffhand");
  const uintptr_t isItemAddr =
      verifyHelper(kIsItemRva, kIsItemEntry, sizeof(kIsItemEntry), "isItem");
  const uintptr_t placeFactoryAddr = verifyHelper(
      kPlaceFactoryRva, kPlaceFactoryEntry, sizeof(kPlaceFactoryEntry), "place factory");
  const uintptr_t swapFactoryAddr = verifyHelper(
      kSwapFactoryRva, kSwapFactoryEntry, sizeof(kSwapFactoryEntry), "swap factory");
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
  if (getOffhandAddr == 0 || isItemAddr == 0 || placeFactoryAddr == 0 ||
      swapFactoryAddr == 0 || payloadAddr == 0 || netIdAddr == 0 || guardAddr == 0 ||
      finishAddr == 0 || addAddr == 0) {
    return false;
  }

  // Totem HashedString: global slot 0xeb6d1a0 -> static HashedString whose first word is the
  // 64-bit name hash. Verify it at runtime before trusting it.
  const uintptr_t totemSlot = base + kTotemHashSlotRva;
  if (!isReadable(reinterpret_cast<const void *>(totemSlot))) {
    LOGE("Totem hash slot is not readable: 0x%" PRIxPTR, totemSlot);
    return false;
  }
  const void *totemHashString = load<const void *>(reinterpret_cast<const void *>(base), kTotemHashSlotRva);
  if (totemHashString == nullptr || !isReadable(totemHashString) ||
      load<uint64_t>(totemHashString, 0) != kTotemHash) {
    LOGE("Totem HashedString at 0x%" PRIxPTR " is not minecraft:totem_of_undying", 
         reinterpret_cast<uintptr_t>(totemHashString));
    return false;
  }

  bool expected = false;
  if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                  std::memory_order_acq_rel)) {
    return false;
  }

  g_getOffhand = reinterpret_cast<GetOffhandFn>(getOffhandAddr);
  g_isItem = reinterpret_cast<IsItemFn>(isItemAddr);
  g_totemHashString = totemHashString;
  g_slotInfoPayload = reinterpret_cast<SlotInfoPayloadFn>(payloadAddr);
  g_stackNetId = reinterpret_cast<StackNetIdFn>(netIdAddr);
  g_guard = reinterpret_cast<GuardFn>(guardAddr);
  g_finish = reinterpret_cast<FinishFn>(finishAddr);
  g_addAction = reinterpret_cast<AddActionFn>(addAddr);
  g_placeFactory = reinterpret_cast<PlaceFactoryFn>(placeFactoryAddr);
  g_swapFactory = reinterpret_cast<SwapFactoryFn>(swapFactoryAddr);

  if (pl::memory::hook(reinterpret_cast<void *>(tickTarget),
                       reinterpret_cast<void *>(tickHook),
                       reinterpret_cast<void **>(&g_tickOrig)) != 0 ||
      g_tickOrig == nullptr) {
    LOGE("Failed to install LocalPlayer::tick hook at 0x%" PRIxPTR, tickTarget);
    return false;
  }
  if (pl::memory::hook(reinterpret_cast<void *>(eventTarget),
                       reinterpret_cast<void *>(actorEventHook),
                       reinterpret_cast<void **>(&g_actorEventOrig)) != 0 ||
      g_actorEventOrig == nullptr) {
    LOGE("Failed to install LocalPlayer::handleActorEvent hook at 0x%" PRIxPTR,
         eventTarget);
    return false;
  }

  LOGI("AutoTotem hooked tick@0x%" PRIxPTR " actorEvent@0x%" PRIxPTR
       " helpers getOffhand=0x%" PRIxPTR " isItem=0x%" PRIxPTR " place=0x%" PRIxPTR
       " swap=0x%" PRIxPTR " guard=0x%" PRIxPTR " finish=0x%" PRIxPTR
       " add=0x%" PRIxPTR " payload=0x%" PRIxPTR " totemHash=0x%016" PRIx64,
       tickTarget, eventTarget, getOffhandAddr, isItemAddr, placeFactoryAddr,
       swapFactoryAddr, guardAddr, finishAddr, addAddr, payloadAddr, kTotemHash);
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
    g_pending.store(false, std::memory_order_release);
    g_pendingDeadlineMs.store(0, std::memory_order_relaxed);
    g_nextAllowedMs.store(0, std::memory_order_relaxed);
    g_lastLoggedState.store(-1, std::memory_order_relaxed);
  }
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AutoTotemMod_nativeIsInitialized(
    JNIEnv *, jclass) {
  return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
