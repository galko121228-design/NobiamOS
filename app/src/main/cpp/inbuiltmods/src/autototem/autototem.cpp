// Auto Totem (rebuild) for Minecraft 1.21.80 / libminecraftpe.so.
//
// Everything below is based on CONFIRMED binary facts (RVA = file offset; VA = RVA + 0x100000).
// See docs/autototem/NOTES.md and docs/autototem/EVIDENCE.md for the disassembly evidence.
//
// Trigger:
//   LocalPlayer::handleActorEvent (vtable slot 70 = 0x230/8, RVA 0x654a460) with
//   ActorEvent 0x41 (totem activation) opens a refill window (kPendingWindowMs).
//   LocalPlayer::tick (vtable slot 25 = 0xc8/8, RVA 0x6540bf4) drives the window every game
//   tick: Level::tick 0xb4bdfe8 walks its actor list and calls vt[+0xc8] for every actor.
//
// Which hand fired (shield + totem in the main hand):
//   Mob::consumeTotem 0xac8b5d4 / Mob::getEquippedTotem 0xac9e024 use the offhand first,
//   then the selected hotbar slot (PlayerInventory+0x10). The refill mirrors that:
//     offhand still Totem  -> wait (the server's slot update has not arrived yet)
//     offhand Empty        -> the totem fired from the offhand -> refill the offhand
//     offhand Shield/Other -> the totem fired from the selected slot -> refill the selected
//                             hotbar slot; it is never used as the request source while it
//                             may still be stale, and an occupied slot is never swapped out.
//   The pure decision logic lives in autototem_core.h and is unit-tested on the host
//   (tests/autototem_core_test.cpp, run by the Android CI).
//
// Idle behaviour: an empty offhand gets a totem (Place); a shield or any other item in the
//   offhand is never touched without an activation. NOTE: the previous design triggered only
//   on ActorEvent 0x41 -- the empty-offhand refill supersedes that (see EVIDENCE.md section 2 for the
//   documented conflict). Detecting "the player opened their own inventory" is NOT possible
//   with confirmed 1.21.80 facts (no packet exists for it), so nothing is guessed here.
//
// Request slot addressing (SlotInfo serialization 0xabb25cc):
//   hotbar index i (0..8) -> container 28, slot i; main-inventory index i (9..35) ->
//   container 29, slot i (the raw Inventory index, NOT i-9). Offhand -> container 34, slot 1.
//   A totem always moves amount = 1 (count is a u8 @ ItemStack+0x22, stack size 1).
//
// Request lifecycle (ItemStackNetManagerClient @ LocalPlayer+0x9e8):
//   guard 0xab04034 (beginRequest, requestId i32 @ request+8 from the game's own counter) ->
//   addAction 0xab04094 (the action must land in the request vector request+0x30/+0x38) ->
//   finish 0xab0405c (queue @ mgr+0x68). The pending window is NOT cleared after "Sent":
//   handleItemStackResponse 0xaaf877c (hooked) records result u8 @+0x00 / requestId u32 @+0x10
//   of every response element (stride 0x30); on an error or a kStepTimeoutMs step timeout the
//   request is repeated at most kMaxRetries times.
//
// v7/v8/v9.3 screen-routed transfer: the server rejects inventory ItemStackRequests while
//   no inventory screen is open (v9.2 test: the identical Place gets result=50 =
//   FailedToValidateDstSlot without a screen, and result=0 with it, see EVIDENCE.md sect.
//   22), so the refill runs a state machine in the tick: with no container model it opens
//   the player inventory exactly like the inventory key does (0x5ef60ac: InteractPacket
//   action 6). The opened inventory screen installs CraftingContainerManagerModel at
//   [player+0x568] (vptr = base+0xe895350 = vtable 0xe895340 + 0x10, type 0xff, cid
//   dynamic) ~70 ms later (v9.2 test log; the Hud model at +0x790 is separate). The mod
//   waits for that model, settles kContainerSettleTicks, re-plans, sends the Place, then
//   closes ONLY the screen it raised itself (LocalPlayer vt[0x700] = 0x65424ec: queue
//   drain + UI controller notify through 0xac8bde8). A screen the USER opened (an inventory
//   model already installed) is used as is, never opened or closed by the mod; any other
//   model (chest/furnace/menu) is foreign: nothing is ever sent into it.
//
// v9.4 hidden screen: the UI raise the installer performs (0xac8bf1c installs the model at
//   [player+0x568] first, then calls 0xac9dc8c(UI controller [player+0x578], &model)) is
//   swallowed while the mod itself is opening the inventory, so the screen never flashes:
//   g_suppressInventoryUi is armed right before the open and the showScreenHook disarms
//   itself once it suppresses exactly one INVENTORY model raise. The server is unaffected
//   (the packets are the same; ContainerClosePacket is sent by the close routine regardless
//   of the UI). The close path calls 0xac9dc8c with a null model (passes through) and a
//   foreign container that races the window still gets its screen shown.
//   IN-GAME TEST: the raise was swallowed but the screen STILL flashed - 0xac9dc8c turned
//   out to be a listener NOTIFY, not the screen raise itself.
// v9.5 truly hidden open: the visible inventory screen is raised by the ContainerOpenPacket
//   main-thread handler 0x6751a7c (lambda of LegacyClientNetworkHandler::handle): its
//   player-inventory branch (windowType byte 0xff at functor+0x35) calls
//   ClientInstance vt[0x638] (0x5f1dd4c), which synchronously creates CraftingScreenController
//   (ctor 0x5924ba0) - and its ctor creates AND installs the model (0x592508c ->
//   0x59578f8 -> 0xabfe054 -> 0xac8bf1c). So the model and the screen are inseparable, but
//   the model is only the mod's readiness signal - the server never sees it. The server only
//   needs its own container open (the InteractPacket action 6 round trip). v9.5 therefore
//   hooks 0x6751a7c: while the mod is opening the inventory it swallows the whole
//   windowType==0xff event (no controller, no model, no screen), records the event as the
//   readiness signal (g_serverOpenedSeq), waits for it + the settle, sends the Place (the
//   send path never touches the model - v9.2 proved requests go out with no screen at all;
//   the 50 back then was the "without opening anything" branch: no InteractPacket ever went
//   out, so the SERVER had no open container) and closes through 0x65424ec, which sends
//   ContainerClosePacket with an empty model pair just fine. A non-0xff window (chest,
//   horse, ...) always passes through. If the server ever rejects the hidden Place, the
//   sticky g_hiddenFallback switches the mod back to the visible v9.4 path.
// v9 port of the working v5 mechanics: the request is only QUEUED in sendRequest - the
//   game's own tick drains the queue (sendPending 0xaaf80dc at 0x65416bc, behind the
//   screen gates, which stay 1; v9.2 log), which is the exact mechanism that made the
//   totem appear in the hand in the v5 in-game tests; a manual drain is only a logged
//   fallback after kDrainGraceTicks. After an accepted response the screen stays open
//   kCloseDelayTicks more ticks so the gated tick refreshes the visible hand itself
//   (cache +0xc70 + the render notification) before the mod closes the screen.
//
// Mirror fix (v3, kept as a guarded fallback): the slot infos of an ItemStackResponse are
//   only applied to container models registered in the request context (mgr+0x38). With the
//   mod-opened screen the inventory model applies the response itself; the mirror below
//   still covers the case where the model did not (and the user-opened-screen path where
//   the response may race the model setup). It mirrors both ends through the game's own
//   setters, guarded so that an already applied or changed slot is never overwritten:
//   * destination offhand (cid 34, slot 1): LocalPlayer::setOffhandSlot 0x654933c - the
//     vtable slot 80 (0x280) override of the LocalPlayer 0xe624fa8 vtable. It compares with
//     the current offhand, calls the base Player::setOffhandSlot 0xac9c694 (whose
//     server-auth branch, manager flag +8 == 1, jumps to 0xac9c754 -> 0xaf736f4 -> 0xaf732e0
//     ending in a local PlayerInventory vt+0x68(slot=1, stack) write, no request built) and
//     then fires PlayerEventCoordinator::sendPlayerItemEquipped (vt+0x740, 0xab5408c) when
//     the new stack is non-empty - the event that refreshes the visible hand. Calling only
//     the base 0xac9c694 writes the storage but skips the event, so the totem stayed
//     invisible until the inventory screen resynced the models. This is exactly the path
//     the game itself takes when the player equips the offhand locally.
//   * destination hotbar slot (cid 28, slot = selected 0..8): Inventory::setItem 0xac7c368.
//   * source slot: cleared through Inventory::setItem(slot, ItemStack::EMPTY_ITEM): thunk
//     0xac7c368 (vtable+0x68) tail-calls vtable+0x70 (impl 0xac7c378), which validates the
//     slot against getContainerSize(), notifies the content listener (+0x158) and writes the
//     slot vector (+0x140, stride 0x98) in 0xaaeeb20.
//   The destination is only filled while it still reads Empty and the source is only cleared
//   while it still mirrors a totem; the player/inventory objects must be the ones captured
//   at send time.
//
// Safety:
//   * hooks are installed at most once and only after every vtable slot, entry prefix and
//     helper was resolved and byte-verified against the 1.21.80 binary; otherwise fail closed;
//   * the detours call the original first; no JNI work, logging only on state changes;
//   * the response hook only does bounded memory reads and atomic stores;
//   * nothing touches the inventory when the module is disabled;
//   * the offhand/selected slots are READ through the game's own getters.
#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>

#include <atomic>
#include <cinttypes>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <mutex>

#include "autototem/autototem_core.h"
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
constexpr size_t kCloseVtableSlot = 0x700 / sizeof(void *);      // 224: close container screen

// 1.21.80 RVAs (file offsets) relative to the loaded libminecraftpe.so.
constexpr uintptr_t kTickRva = 0x6540bf4;         // LocalPlayer::tick
constexpr uintptr_t kActorEventRva = 0x654a460;   // LocalPlayer::handleActorEvent
constexpr uintptr_t kResponseHandlerRva = 0xaaf877c; // ItemStackNetManagerClient::handleItemStackResponse
constexpr uintptr_t kGetOffhandRva = 0xaf736fc;   // getOffhandSlot(player) -> ItemStack const&
constexpr uintptr_t kGetSelectedRva = 0xac48f3c;  // getSelectedStack(PlayerInventory) -> ItemStack const&
constexpr uintptr_t kIsItemRva = 0xb9e2b60;       // isItem(stack, HashedString const*, bool)
constexpr uintptr_t kPlaceFactoryRva = 0xabb2934; // make_unique<ItemStackRequestActionPlace>
constexpr uintptr_t kTakeFactoryRva = 0xabb29a0;  // make_unique<ItemStackRequestActionTake>
constexpr uintptr_t kSwapFactoryRva = 0xabb2a0c;  // make_unique<ItemStackRequestActionSwap>
constexpr uintptr_t kGuardRva = 0xab04034;        // ItemStackRequest guard / beginRequest
constexpr uintptr_t kFinishRva = 0xab0405c;      // endRequest + push to outgoing queue
constexpr uintptr_t kAddActionRva = 0xab04094;    // addRequestAction wrapper
constexpr uintptr_t kSlotInfoPayloadRva = 0xaaf23c8; // copy net-id payload from stack+0x80
constexpr uintptr_t kStackNetIdRva = 0xb9fa624;   // add x0, x0, #0x80 ; ret
constexpr uintptr_t kSetItemThunkRva = 0xac7c368; // Inventory vtable+0x68: setItem(slot, stack)
constexpr uintptr_t kSetOffhandRva = 0x654933c;   // LocalPlayer::setOffhandSlot (vtable slot 80):
                                                  // base 0xac9c694 + sendPlayerItemEquipped event
constexpr uintptr_t kStackAssignRva = 0xb9dd710;  // ItemStack::operator=(ItemStack const&):
                                                  // copies the body and the +0x80 net-id tail
constexpr uintptr_t kEventCtxGetterRva = 0xaf62f68; // player -> event ctx (hash-lookup in
                                                    // [player+0x10]; used by the tick notify)
constexpr uintptr_t kEventCtorRva = 0x8e9a3c4;      // container-changed event ctor:
                                                    // (event, ctx, ItemStack const&, 1, 0, containerId)
constexpr uintptr_t kDrainRva = 0xaaf80dc;          // mgr::sendPending: sends the mgr+0x68
                                                    // outgoing queue (DROPS it when mgr+8 == 0)
constexpr uintptr_t kScreenGate1Rva = 0xc40b27c;    // LocalPlayer::tick screen gate #1
                                                    // (player+8 -> bool, component hash 0x48f5d1e7)
constexpr uintptr_t kScreenGate2Rva = 0xc3d2e94;    // screen gate #2 (hash 0x9557c713)
constexpr uintptr_t kEmptyItemRva = 0xecb0518;   // ItemStack::EMPTY_ITEM (runtime-constructed)
constexpr uintptr_t kItemStackVtableRva = 0xe982d28; // vtable stored by the ItemStack copy ctor
// v9.6 legacy Normal InventoryTransaction path (used when mgr+8 == 0, i.e. the server runs
// with EnableItemStackNetManager=false). LocalPlayer+0x9a0 is the embedded
// InventoryTransactionManager; 0xba5ea48 adds an InventoryAction (deep-copied into the pending
// TransactionData at +0x8, auto-sent once balanced), 0xba5ecc0 flushes, 0x53473f4 destroys the
// stack-built action, 0xaf736f4(player, stack) is the local offhand equip setter the vanilla
// legacy setOffhandSlot 0xac9c694 calls after its action.
constexpr uintptr_t kLegacyAddActionRva = 0xba5ea48;
constexpr uintptr_t kLegacyFlushRva = 0xba5ecc0;
constexpr uintptr_t kInvActionDtorRva = 0x53473f4;
constexpr uintptr_t kActionStackCopyRva = 0xb9d10c0;
constexpr uintptr_t kActionStateCopyRva = 0xb9f8378;
constexpr uintptr_t kLocalOffhandSetRva = 0xaf736f4;
constexpr size_t kLtmOffset = 0x9a0;             // LocalPlayer embedded InventoryTransactionManager
constexpr size_t kLtmPendingOffset = 0x08;       // pending TransactionData*
constexpr size_t kLegacyActionSize = 0x1e0;
constexpr size_t kLegacyActionCidOffset = 0x04;
constexpr size_t kLegacyActionSlotOffset = 0x0c;
constexpr size_t kLegacyActionBeforeStack = 0x10;
constexpr size_t kLegacyActionAfterStack = 0x60;
constexpr size_t kLegacyActionBeforeState = 0xb0;
constexpr size_t kLegacyActionAfterState = 0x148;
constexpr uint8_t kLegacyCidInventory = 0x00;
constexpr uint8_t kLegacyCidOffhand = 0x77;
constexpr uint8_t kLegacyOffhandSlot = 1;         // 0xac7aec4/0xac7be70 encode offhand as 0x77/1

// Global pointer slot -> static HashedString("minecraft:totem_of_undying") and
// static HashedString("minecraft:shield"); both are sanity-checked by hash at runtime.
constexpr uintptr_t kTotemHashSlotRva = 0xeb6d1a0;
constexpr uint64_t kTotemHash = 0x4f6f857bc820ff04ull;
constexpr uintptr_t kShieldHashSlotRva = 0xeb6ca68;
constexpr uint64_t kShieldHash = 0xa1cd604ea7d4cacfull;

// Entry byte prefixes used to verify that the loaded library matches the 1.21.80 profile.
// LocalPlayer::tick is NOT entry-verified: the Auto Clicker also hooks it through
// the GlossHook chain, so tick is validated through the vtable data instead
// (slot 25 must resolve to base + kTickRva, see installHooks).

// LocalPlayer::handleActorEvent: sub sp,sp,#0xb0; str d8,[sp,#0x70]; ...
constexpr uint8_t kActorEventEntry[] = {
    0xff, 0xc3, 0x02, 0xd1, 0xe8, 0x3b, 0x00, 0xfd,
    0xfd, 0xfb, 0x07, 0xa9, 0xfd, 0xe3, 0x01, 0x91,
    0xf7, 0x47, 0x00, 0xf9, 0xf6, 0x57, 0x09, 0xa9,
    0xf4, 0x4f, 0x0a, 0xa9, 0x57, 0xd0, 0x3b, 0xd5,
    0x29, 0x1c, 0x00, 0x12, 0xf4, 0x03, 0x02, 0x2a,
    0xf5, 0x03, 0x01, 0x2a, 0xf3, 0x03, 0x00, 0xaa,
};

// handleItemStackResponse: sub sp,sp,#0x180; stp x29,x30,[sp,#0x120]; add x29,sp,#0x120;
// stp x28,x27,[sp,#0x130]; stp x26,x25,[sp,#0x140]; stp x24,x23,[sp,#0x150]
constexpr uint8_t kResponseHandlerEntry[] = {
    0xff, 0x03, 0x06, 0xd1, 0xfd, 0x7b, 0x12, 0xa9,
    0xfd, 0x83, 0x04, 0x91, 0xfc, 0x6f, 0x13, 0xa9,
    0xfa, 0x67, 0x14, 0xa9, 0xf8, 0x5f, 0x15, 0xa9,
};

// getSelectedStack: ldrb w8,[x0,#0xb0]; cbz w8,+0x10; adrp x0,#0xecb0000;
// add x0,x0,#0x518; ret
constexpr uint8_t kGetSelectedEntry[] = {
    0x08, 0xc0, 0x42, 0x39, 0x88, 0x00, 0x00, 0x34,
    0x40, 0x03, 0x02, 0x90, 0x00, 0x60, 0x14, 0x91,
    0xc0, 0x03, 0x5f, 0xd6,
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

// ItemStack::operator= 0xb9dd710: stp x29,x30,[sp,#-0x20]!; stp x20,x19,[sp,#0x10];
// mov x29,sp; mov x19,x1; mov x20,x0 (then copies body + net-id tail, returns dst in x0)
constexpr uint8_t kStackAssignEntry[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf4, 0x4f, 0x01, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xf3, 0x03, 0x01, 0xaa,
    0xf4, 0x03, 0x00, 0xaa,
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

// makeTake 0xabb29a0: identical prologue + mov w0,#0x60; mov x21,x2; then mov x22,x1;
// mov x19,x8; bl operator new (the trailing bytes differ from the place factory).
constexpr uint8_t kTakeFactoryEntry[] = {
    0xfd, 0x7b, 0xbc, 0xa9, 0xf7, 0x0b, 0x00, 0xf9,
    0xfd, 0x03, 0x00, 0x91, 0xf6, 0x57, 0x02, 0xa9,
    0xf4, 0x4f, 0x03, 0xa9, 0xf7, 0x03, 0x00, 0xaa,
    0x00, 0x0c, 0x80, 0x52, 0xf5, 0x03, 0x02, 0xaa,
    0xf6, 0x03, 0x01, 0xaa, 0xf3, 0x03, 0x08, 0xaa,
    0x62, 0xb3, 0xe1, 0x94, 0xf4, 0x03, 0x00, 0xaa,
};

// makeSwap 0xabb2a0c: stp x29,x30,[sp,#-0x30]!; ...; mov x22,x0; mov w0,#0x60;
// mov x21,x1; mov x19,x8; bl operator new (two SlotInfo arguments, no amount).
constexpr uint8_t kSwapFactoryEntry[] = {
    0xfd, 0x7b, 0xbd, 0xa9, 0xf6, 0x57, 0x01, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xf4, 0x4f, 0x02, 0xa9,
    0xf6, 0x03, 0x00, 0xaa, 0x00, 0x0c, 0x80, 0x52,
    0xf5, 0x03, 0x01, 0xaa, 0xf3, 0x03, 0x08, 0xaa,
    0x49, 0xb3, 0xe1, 0x94, 0xf4, 0x03, 0x00, 0xaa,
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

// Container::setItem thunk 0xac7c368: ldr x8,[x0]; mov w3,wzr; ldr x4,[x8,#0x70]; br x4
// (forwards to the vtable+0x70 implementation with the flags argument zeroed).
constexpr uint8_t kSetItemEntry[] = {
    0x08, 0x00, 0x40, 0xf9, 0xe3, 0x03, 0x1f, 0x2a,
    0x04, 0x39, 0x40, 0xf9, 0x80, 0x00, 0x1f, 0xd6,
};

// LocalPlayer::setOffhandSlot 0x654933c: sub sp,sp,#0xc0; stp x29,x30,[sp,#0x90]; add x29,sp,#0x90;
// stp x22,x21,[sp,#0xa0]; stp x20,x19,[sp,#0xb0]; mrs x22,tpidr_el0; mov x20,x1; ldr x8,[x22,#0x28]
constexpr uint8_t kSetOffhandEntry[] = {
    0xff, 0x03, 0x03, 0xd1, 0xfd, 0x7b, 0x09, 0xa9,
    0xfd, 0x43, 0x02, 0x91, 0xf6, 0x57, 0x0a, 0xa9,
    0xf4, 0x4f, 0x0b, 0xa9, 0x56, 0xd0, 0x3b, 0xd5,
    0xf4, 0x03, 0x01, 0xaa, 0xc8, 0x16, 0x40, 0xf9,
};

// Event ctx getter 0xaf62f68: stp x29,x30,[sp,#-0x10]!; mov x29,sp; bl +0x18;
// cbz x0,+0x10 (-> the failure path calls the assert helper 0x49ba860).
constexpr uint8_t kEventCtxGetterEntry[] = {
    0xfd, 0x7b, 0xbf, 0xa9, 0xfd, 0x03, 0x00, 0x91,
    0x06, 0x00, 0x00, 0x94, 0x80, 0x00, 0x00, 0xb4,
};

// Container-changed event ctor 0x8e9a3c4: sub sp,sp,#0xa0; stp x29,x30,[sp,#0x60];
// add x29,sp,#0x60; stp x24,x23,[sp,#0x70]; stp x22,x21,[sp,#0x80]; stp x20,x19,[sp,#0x90]
constexpr uint8_t kEventCtorEntry[] = {
    0xff, 0x83, 0x02, 0xd1, 0xfd, 0x7b, 0x06, 0xa9,
    0xfd, 0x83, 0x01, 0x91, 0xf8, 0x5f, 0x07, 0xa9,
    0xf6, 0x57, 0x08, 0xa9, 0xf4, 0x4f, 0x09, 0xa9,
};

// Legacy ActionStackCopy 0xb9d10c0 (ItemStack copy into the 0x50 action stack block):
// sub sp,sp,#0x40; stp x29,x30,[sp,#0x10]; add x29,sp,#0x10; str x27,[sp,#0x18];
// str x26,[sp,#0x30]; stp x24,x23,[sp,#0x40]
constexpr uint8_t kActionStackCopyEntry[] = {
    0xff, 0x03, 0x02, 0xd1, 0xfd, 0x7b, 0x02, 0xa9,
    0xfd, 0x83, 0x00, 0x91, 0xfb, 0x1b, 0x00, 0xf9,
    0xfa, 0x67, 0x04, 0xa9, 0xf8, 0x5f, 0x05, 0xa9,
    0xf6, 0x57, 0x06, 0xa9, 0xf4, 0x4f, 0x07, 0xa9,
};
// Legacy ActionStateCopy 0xb9f8378 (ItemStack state into the 0x98 action state block):
// stp x29,x30,[sp,#-0x30]!; str x21,[sp,#0x10]; mov x29,sp; stp x20,x19,[sp,#0x20];
// mov x21,x1; mov x19,x0; bl -0x180; adrp x8,#...
constexpr uint8_t kActionStateCopyEntry[] = {
    0xfd, 0x7b, 0xbd, 0xa9, 0xf5, 0x0b, 0x00, 0xf9,
    0xfd, 0x03, 0x00, 0x91, 0xf4, 0x4f, 0x02, 0xa9,
    0xf5, 0x03, 0x01, 0xaa, 0xf3, 0x03, 0x00, 0xaa,
    0x70, 0xfe, 0xff, 0x97, 0x48, 0x7c, 0x01, 0xd0,
};
// Legacy addAction 0xba5ea48(ltm, action, flag): stp x29,x30,[sp,#-0x30]!; str x21,[sp,#0x10];
// mov x29,sp; stp x20,x19,[sp,#0x20]; mov x19,x0; ldr x0,[x0]; mov w20,w2; mov x21,x1
constexpr uint8_t kLegacyAddActionEntry[] = {
    0xfd, 0x7b, 0xbd, 0xa9, 0xf5, 0x0b, 0x00, 0xf9,
    0xfd, 0x03, 0x00, 0x91, 0xf4, 0x4f, 0x02, 0xa9,
    0xf3, 0x03, 0x00, 0xaa, 0x00, 0x00, 0x40, 0xf9,
    0xf4, 0x03, 0x02, 0x2a, 0xf5, 0x03, 0x01, 0xaa,
};
// Legacy flush 0xba5ecc0(ltm): stp x29,x30,[sp,#-0x20]!; stp x20,x19,[sp,#0x10];
// mov x29,sp; mov x19,x0; ldr x0,[x0,#8]; cbz x0,+...; str xzr,[x19,#8] ...
constexpr uint8_t kLegacyFlushEntry[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf4, 0x4f, 0x01, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xf3, 0x03, 0x00, 0xaa,
    0x00, 0x04, 0x40, 0xf9, 0x40, 0x03, 0x00, 0xb4,
};
// InventoryAction dtor 0x53473f4(action): sub sp,sp,#0x70; stp x29,x30,[sp,#0x10];
// add x29,sp,#0x10; str x24,[sp,#0x20]; stp x22,x21,[sp,#0x30]; stp x20,x19,[sp,#0x40]
constexpr uint8_t kInvActionDtorEntry[] = {
    0xff, 0xc3, 0x01, 0xd1, 0xfd, 0x7b, 0x03, 0xa9,
    0xfd, 0xc3, 0x00, 0x91, 0xf8, 0x5f, 0x04, 0xa9,
    0xf6, 0x57, 0x05, 0xa9, 0xf4, 0x4f, 0x06, 0xa9,
    0x55, 0xd0, 0x3b, 0xd5, 0x09, 0xc1, 0x04, 0xb0,
};
// Local offhand setter 0xaf736f4(player, stack): mov w2,#1; b 0xaf732e0
// (the local equip path vanilla Player::setOffhandSlot 0xac9c694 calls after its legacy action;
// 0xaf732e0 ends in PlayerInventory vt[0x68](slot=1, stack) plus the equip events).
constexpr uint8_t kLocalOffhandSetEntry[] = {
    0x22, 0x00, 0x80, 0x52, 0xfa, 0xfe, 0xff, 0x17,
};

// sendPending 0xaaf80dc: sub sp,sp,#0x90; stp x29,x30,[sp,#0x50]; add x29,sp,#0x50;
// str x23,[sp,#0x60]; stp x22,x21,[sp,#0x70]
constexpr uint8_t kDrainEntry[] = {
    0xff, 0x43, 0x02, 0xd1, 0xfd, 0x7b, 0x05, 0xa9,
    0xfd, 0x43, 0x01, 0x91, 0xf7, 0x33, 0x00, 0xf9,
};

// LocalPlayer::tick screen gates: leaf hash-lookups in the player's component registry,
// called with player+8 (0x6540c4c: add x20,x19,#8). The tick skips its whole gated
// update block (hand caches + the sendPending drain at 0x65416bc) when either returns
// false. They are kept only for the heartbeat log: the v9.2 test showed both return 1
// even with no screen open, so they cannot tell whether a screen is up (the container
// model at [player+0x568] is the real indicator, see v9.3).
//   ldr x9,[x0,#8]; mov w10,#<hashLo>; movk w10,#<hashHi>,lsl#16; ldp x11,x8,[x9,#0x38]
constexpr uint8_t kScreenGate1Entry[] = {
    0x09, 0x04, 0x40, 0xf9, 0xea, 0x3c, 0x9a, 0x52,
    0xaa, 0x1e, 0xa9, 0x72, 0x2b, 0xa1, 0x43, 0xa9,
};
constexpr uint8_t kScreenGate2Entry[] = {
    0x09, 0x04, 0x40, 0xf9, 0x6a, 0xe2, 0x98, 0x52,
    0xea, 0xaa, 0xb2, 0x72, 0x2b, 0xa1, 0x43, 0xa9,
};

// ---------------------------------------------------------------------------
// v7: server-authorized container access. The server rejects ItemStackRequests aimed at the
// InventoryContainer while no inventory screen is open (baritone note, 49/50), so the mod
// opens the player's inventory the same way the inventory key does, transfers, then closes
// the screen it opened through the game's own close routine.
//   0x5ef60ac  inventory key handler: checks CI vt[0x108] (local player), CI vt[0x5c0],
//              0xac90450(player) (no container manager, no pending request), then builds
//              InteractPacket(action=6, runtimeId) and sends it via CI vt[0xa48] (sender)
//              -> sender vt[0x18]; the inventory screen comes up and installs
//              CraftingContainerManagerModel at [player+0x568] (EVIDENCE.md 22).
//   0x65424ec  LocalPlayer vtable +0x700 (close): drains the item-stack queue, releases
//              the model copy from [player+0x568], then 0xac8bde8 clears
//              [player+0x568/+0x570] and notifies the UI controller [player+0x578]
//              (0xac9dc8c, also with a null model), which closes the screen.
// ---------------------------------------------------------------------------
constexpr uintptr_t kOpenInventoryRva = 0x5ef60ac;    // inventory key handler
constexpr uintptr_t kCloseInventoryRva = 0x65424ec;   // LocalPlayer::closeContainer (vt +0x700)
// v9.4: the container-screen UI raise. The model installer 0xac8bf1c FIRST swaps the
// model into [player+0x568] and only THEN calls 0xac9dc8c(UI controller [player+0x578],
// &model) to show the screen; the close path 0xac8bde8 zeroes the model before calling
// it (a null model = hide). So suppressing this call while the mod itself is opening the
// inventory hides the screen flash without touching the server state: the close routine
// 0x65424ec sends ContainerClosePacket (packet ctor 0x8ebcd84 -> [player+0x788] vt[0x18]
// dispatch) regardless of the UI (proof: in the v9.2 log the server handed out cid 0x03
// on the first open and 0x04 on the second - it closed the container after our close).
// Only an inventory model (isInventoryModel) is ever suppressed, so a foreign container
// that races the window still gets its screen shown.
constexpr uintptr_t kShowScreenRva = 0xac9dc8c;        // show/hide container screen (UI)
constexpr uint8_t kShowScreenEntry[] = {
    0xfd, 0x7b, 0xbc, 0xa9, 0xfc, 0x5f, 0x01, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xf6, 0x57, 0x02, 0xa9,
    0xf4, 0x4f, 0x03, 0xa9, 0xff, 0x03, 0x09, 0xd1,
};
// v9.5: the main-thread body of the ContainerOpenPacket handler (lambda $_32 of
// LegacyClientNetworkHandler::handle(NetworkIdentifier, ContainerOpenPacket), invoked via
// the std::function vtable 0xe638a48). The functor data: +0x34 = windowId byte,
// +0x35 = windowType byte, +0x50 = player, +0x68 = sender. The player-inventory event is
// windowType 0xff (same byte the installed model carries as its type); every other
// window type belongs to a foreign container and must pass through untouched.
constexpr uintptr_t kContainerOpenHandlerRva = 0x6751a7c;
constexpr uint8_t kContainerOpenHandlerEntry[] = {
    0xfd, 0x7b, 0xbb, 0xa9, 0xfc, 0x0b, 0x00, 0xf9,
    0xfd, 0x03, 0x00, 0x91, 0xf8, 0x5f, 0x02, 0xa9,
    0xf6, 0x57, 0x03, 0xa9, 0xf4, 0x4f, 0x04, 0xa9,
};
constexpr uint8_t kInventoryWindowType = 0xff;         // ContainerOpenPacket windowType
// Offsets inside that handler functor (proven by the handler's own code: the post-raise
// fix-up calls model->vt[0x18]([functor+0x34]) after comparing the model type with
// [functor+0x35], so +0x34 is the windowId the server assigned and +0x35 the windowType;
// [functor+0x70]==0 makes the handler answer with ContainerClosePacket(-1) instead of
// raising a screen, so such an event is never swallowed).
constexpr size_t kOpenWindowIdOffset = 0x34;
constexpr size_t kOpenWindowTypeOffset = 0x35;
constexpr size_t kOpenWindowAcceptOffset = 0x70;
// ContainerClosePacket ctor 0x8ebcd84(this, containerId, containerType, serverInitiated):
// a plain stack object (Packet vptr 0xe795110; cid byte +0x2c, type byte +0x2d, flag +0x2e).
// This is the exact call the vanilla close 0x65424ec makes with (windowId, 0xf7, 0); 0xf7 =
// ContainerType::NONE. Entry: adrp x8,0x23ab000; strh wzr,[x0,#0x10]; stp xzr,xzr,[x0,#0x18];
// str wzr,[x0,#0x28]; ldr d0,[x8,#0x370]
constexpr uintptr_t kClosePacketCtorRva = 0x8ebcd84;
constexpr uint8_t kClosePacketCtorEntry[] = {
    0x68, 0xa7, 0xfc, 0xf0, 0x1f, 0x20, 0x00, 0x79,
    0x1f, 0xfc, 0x01, 0xa9, 0x1f, 0x28, 0x00, 0xb9,
    0x00, 0xb9, 0x41, 0xfd, 0xc8, 0xc6, 0x02, 0xb0,
    0x08, 0x41, 0x04, 0x91, 0x01, 0xb0, 0x00, 0x39,
};
constexpr size_t kClosePacketSize = 0x40;  // ctor writes up to +0x2e; padded generously
constexpr uint8_t kContainerTypeNone = 0xf7;  // ContainerType::NONE (as the vanilla close sends)
constexpr uintptr_t kCiGetLocalPlayerRva = 0x5f0f440; // ClientInstance vt +0x108
constexpr uintptr_t kCiSenderGetterRva = 0x5f2a594;   // ClientInstance vt +0xa48
// ClientInstance vtable itself (data): used at install time to confirm the
// verified 1.21.80 layout through the vtable CONTENTS (slots +0x108/+0xa48)
// instead of the function entry bytes. An inline hook on getLocalPlayer
// (installed by the AutoClicker module before this module in some orders)
// rewrites the function entry but never touches the vtable slots, so the
// data check keeps both modules order-independent.
constexpr uintptr_t kCiVtableRva = 0xe5f65a0;          // ClientInstance vtable

// Inventory key handler 0x5ef60ac: sub sp,sp,#0xc0; stp x29,x30,[sp,#0x80]; add x29,sp,#0x80;
// str x23,[sp,#0x90]; stp x22,x21,[sp,#0xa0]; stp x20,x19,[sp,#0xb0]; mrs x23,tpidr_el0;
// mov w20,w1; ldr x8,[x23,#0x28]; mov x19,x0; stur x8,[x29,#-8]; ldr x8,[x0]; ldr x8,[x8,#0x108]
constexpr uint8_t kOpenInventoryEntry[] = {
    0xff, 0x03, 0x03, 0xd1, 0xfd, 0x7b, 0x08, 0xa9,
    0xfd, 0x03, 0x02, 0x91, 0xf7, 0x4b, 0x00, 0xf9,
    0xf6, 0x57, 0x0a, 0xa9, 0xf4, 0x4f, 0x0b, 0xa9,
    0x57, 0xd0, 0x3b, 0xd5, 0xf4, 0x03, 0x01, 0x2a,
    0xe8, 0x16, 0x40, 0xf9, 0xf3, 0x03, 0x00, 0xaa,
    0xa8, 0x83, 0x1f, 0xf8, 0x08, 0x00, 0x40, 0xf9,
};

// LocalPlayer close routine 0x65424ec (vtable +0x700): sub sp,sp,#0x80; stp x29,x30,[sp,#0x50];
// add x29,sp,#0x50; stp x22,x21,[sp,#0x60]; stp x20,x19,[sp,#0x70]; mrs x22,tpidr_el0;
// mov x19,x0; ldr x8,[x22,#0x28]; stur x8,[x29,#-8]; ldr x0,[x0,#0x9e8]
constexpr uint8_t kCloseInventoryEntry[] = {
    0xff, 0x03, 0x02, 0xd1, 0xfd, 0x7b, 0x05, 0xa9,
    0xfd, 0x43, 0x01, 0x91, 0xf6, 0x57, 0x06, 0xa9,
    0xf4, 0x4f, 0x07, 0xa9, 0x56, 0xd0, 0x3b, 0xd5,
    0xf3, 0x03, 0x00, 0xaa, 0xc8, 0x16, 0x40, 0xf9,
};

// ClientInstance::getLocalPlayer 0x5f0f440 (vtable +0x108): sub sp,sp,#0x50; stp x29,x30,[sp,#0x30];
// add x29,sp,#0x30; str x19,[sp,#0x40]; mrs x19,tpidr_el0; add x1,x0,#0x158; ldr x8,[x19,#0x28]
// (No entry-byte verification: the AutoClicker module installs an inline hook
// on this function, so its entry bytes may be a trampoline when this module
// installs after it. The ClientInstance vtable data check below verifies the
// same 1.21.80 profile without coupling to hook state.)

// 1.21.80 layouts.
constexpr size_t kPlayerItemStackNetManager = 0x9e8; // ItemStackNetManagerClient*
constexpr size_t kPlayerContainerManager = 0x568;    // shared_ptr<ContainerManagerModel> raw ptr
                                                     // (control block @ +0x570); isContainerOpen
                                                     // 0xac9d548 = (ptr != 0)
constexpr size_t kPlayerClientInstance = 0xc40;      // ClientInstance* (read by 0x654261c)
constexpr size_t kContainerModelIdOffset = 0x50;     // u8 container id (getter 0xabd8c1c:
                                                     // ldrb w0,[x0,#0x50]; setter 0xabd8c24)
constexpr size_t kContainerModelTypeOffset = 0x51;   // u8 container type id (getter 0xabd8c2c:
                                                     // ldrb w0,[x0,#0x51]; setter 0xabd8c34)
constexpr uint8_t kInventoryContainerType = 0x1f;    // HudContainerManagerModel (ctor 0xabde8f8
                                                      // calls vt[0x28](this, 0x1f)). Built once in
                                                      // player init (0xac823a0), kept at
                                                      // [player+0x790]; never at [player+0x568]
constexpr size_t kModelGetContainerIdSlot = 0x10;     // model vtable -> 0xabd8c1c (ldrb [x0+0x50])
constexpr uintptr_t kModelGetContainerIdRva = 0xabd8c1c;
constexpr size_t kModelGetTypeSlot = 0x20;            // model vtable -> 0xabd8c2c (ldrb [x0+0x51])
constexpr uintptr_t kModelGetTypeRva = 0xabd8c2c;     // (Hud/Chest both inherit these slots)
// v9.3: the player inventory screen installs CraftingContainerManagerModel at
// [player+0x568] (vptr = vtable 0xe895340 + 0x10 = base+0xe895350) when it opens; the ctor
// 0xabd9388 sets type 0xff (vt[0x28](this, -1)) for the inventory (v9.2 test log: cid 0x03 /
// 0x04, type 0xff, ~70 ms after InteractPacket action 6). A model with the same vtable but
// another type is not the inventory screen (fail closed: treated as a foreign screen).
constexpr uintptr_t kInventoryScreenVtableRel = 0xe895350;  // CraftingContainerManagerModel
constexpr uint8_t kInventoryScreenType = 0xff;              // type byte of the inventory model
constexpr size_t kCiGetLocalPlayerSlot = 0x108;      // ClientInstance vtable -> 0x5f0f440
constexpr size_t kCiSenderGetterSlot = 0xa48;        // ClientInstance vtable -> 0x5f2a594
constexpr size_t kPlayerInventory = 0x580;           // PlayerInventory*
constexpr size_t kPlayerInventorySelected = 0x10;   // u32 selected hotbar slot 0..8
constexpr size_t kPlayerInventoryContainer = 0xb8;   // Inventory*
constexpr size_t kInventoryItemsBegin = 0x140;       // std::vector<ItemStack>
constexpr size_t kInventoryItemsEnd = 0x148;
constexpr size_t kItemStackStride = 0x98;
constexpr size_t kItemStackHandle = 0x08;            // handle -> [handle] = Item*
constexpr size_t kItemStackCount = 0x22;             // u8 count (verified: setCount 0xb9fc20c)
constexpr size_t kItemStackNetIdOffset = 0x80;       // net-id payload tail
// Visible-hand caches that LocalPlayer::tick keeps in sync with the inventory
// (0x65411d0: compare getOffhandSlot with the cache, copy on change via operator=).
// The first-person hand renders from these caches, not from the inventory, and the
// tick block that maintains them only runs behind screen-presence gates
// (0x6540c50/0xc5c exit to 0x65417bc when no screen is open).
constexpr size_t kOffhandCacheOffset = 0xc70;        // ItemStack offhand cache
constexpr size_t kMainhandCacheOffset = 0xd08;       // ItemStack mainhand cache
// The tick's cache block does not just copy the stack into the cache: it also fires a
// container-changed notification (event ctor 0x8e9a3c4, containerId 0x77 = offhand) through
// the player's event listener at +0x788 (dispatch = listener->vtable[0x18]). The visible
// hand only re-renders once that notification is delivered - copying the cache alone is
// not enough (verified by v3: the hand stayed empty until the inventory was opened).
constexpr size_t kPlayerEventListener = 0x788;        // event listener object
constexpr size_t kEventListenerDispatchSlot = 0x18;   // its vtable slot for event dispatch
constexpr size_t kPlayerUiController = 0x578;         // screen UI controller: notified by
                                                     // 0xac8bde8 when the manager clears;
                                                     // when null that path asserts, so the
                                                     // mod never closes without it
constexpr size_t kEventBufferSize = 0x98;             // ctor writes up to +0x93, no dtor needed
constexpr int32_t kOffhandEventContainerId = 0x77;   // "offhand" container id in the event
// LocalPlayer::tick runs its screen gates on player+8 (the gates resolve components in
// the registry at [player+8]+8 = player+0x10).
constexpr size_t kPlayerGateContext = 0x8;

// ItemStackNetManagerClient fields (verified via its ctor 0xaaf47a8 -> 0xaaf3514 and the
// request pipeline): +0x08 u8 send flag, +0x60 current request, +0x68 outgoing queue.
constexpr size_t kMgrSendFlag = 0x08;
constexpr size_t kMgrCurrentRequest = 0x60;
constexpr size_t kMgrQueue = 0x68;
// Request object (0x48 bytes): requestId i32 @ +0x08, action vector begin/end @ +0x30/+0x38.
constexpr size_t kRequestIdOffset = 0x08;
constexpr size_t kRequestActionsBegin = 0x30;
constexpr size_t kRequestActionsEnd = 0x38;

// std::vector<ItemStackResponse> element (verified in handleItemStackResponse 0xaaf877c):
// stride 0x30, result u8 @ +0x00 (0 = OK), requestId u32 @ +0x10.
constexpr size_t kResponseStride = 0x30;
constexpr size_t kResponseResultOffset = 0x00;
constexpr size_t kResponseRequestIdOffset = 0x10;
constexpr size_t kMaxResponses = 64;

constexpr int kActorEventTotem = 0x41;
constexpr uint64_t kPendingWindowMs = 1000;   // wait for the server's slot update after the event
constexpr uint64_t kStepTimeoutMs = 1000;     // v7: one timeout per refill step (open, settle, response)
constexpr uint64_t kGiveUpBackoffMs = 1000;   // pause after the retry budget is exhausted
constexpr uint64_t kCooldownMs = 400;        // pause between accepted requests
constexpr uint64_t kIdleScanMs = 200;         // idle refill checks (no activation window open)
constexpr uint64_t kRetryDelayMs = 250;       // pause before a retry
constexpr uint64_t kRetryResetMs = 5000;      // a quiet period resets the retry budget
constexpr int kMaxRetries = 2;                // repeat a failed request at most twice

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
// AAPCS64 C++ ABI of the factory. The destructor deliberately does not free: 0xab04094 moves
// the action out of this storage before taking ownership.
struct ActionSlot {
  void *action;
  ~ActionSlot() {}
};

using TickFn = void (*)(void *);
using ActorEventFn = void (*)(void *, int, int);
using ResponseFn = void (*)(void *, void *);
using GetOffhandFn = const void *(*)(void *);
using GetSelectedFn = const void *(*)(void *);
using IsItemFn = bool (*)(const void *, const void *, bool);
using GuardFn = void (*)(RequestGuard *, void *);
using FinishFn = void (*)(RequestGuard *);
using AddActionFn = void (*)(RequestGuard *, ActionSlot *);
using PlaceFactoryFn = ActionSlot (*)(const int32_t *, const SlotInfo *, const SlotInfo *);
using TakeFactoryFn = ActionSlot (*)(const int32_t *, const SlotInfo *, const SlotInfo *);
using SwapFactoryFn = ActionSlot (*)(const SlotInfo *, const SlotInfo *);
using SlotInfoPayloadFn = void (*)(void *, void *);
using StackNetIdFn = void *(*)(void *);
using SetItemFn = void (*)(void *, int32_t, const void *);
using SetOffhandFn = void (*)(void *, const void *);
using StackAssignFn = void (*)(void *dst, const void *src);
using EventCtxGetterFn = void *(*)(void *player);
using EventCtorFn = void (*)(void *eventOut, void *ctx, const void *stack, int32_t, int32_t,
                             int32_t);
using EventDispatchFn = void (*)(void *listener, void *event);
using DrainFn = void (*)(void *mgr);
using ScreenGateFn = int (*)(void *playerGateContext);
using OpenInventoryFn = void (*)(void *clientInstance, int mode);  // 0x5ef60ac (inventory key)
using CloseInventoryFn = void (*)(void *player);                    // 0x65424ec (vt +0x700)
// v9.4: 0xac9dc8c(controller, &model) shows (non-null model) / hides (null model) the
// container screen. x1 points at the shared_ptr-like pair whose first word is the model.
using ShowScreenFn = void (*)(void *controller, void *const *model);
using LegacyAddActionFn = void (*)(void *ltm, const void *action, int32_t flag);
using LegacyFlushFn = void (*)(void *ltm);
using InvActionDtorFn = void (*)(void *action);
using ActionStackCopyFn = void (*)(void *dst, const void *srcStack);
using ActionStateCopyFn = void (*)(void *dst, const void *srcStack);
using LocalOffhandSetFn = void (*)(void *player, const void *stack);

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};

TickFn g_tickOrig = nullptr;
ActorEventFn g_actorEventOrig = nullptr;
ResponseFn g_responseOrig = nullptr;
GetOffhandFn g_getOffhand = nullptr;
GetSelectedFn g_getSelected = nullptr;
IsItemFn g_isItem = nullptr;
GuardFn g_guard = nullptr;
FinishFn g_finish = nullptr;
AddActionFn g_addAction = nullptr;
PlaceFactoryFn g_placeFactory = nullptr;
PlaceFactoryFn g_placeFactoryOrig = nullptr;  // trampoline behind the place factory hook
TakeFactoryFn g_takeFactoryOrig = nullptr;    // trampoline behind the take factory hook
SwapFactoryFn g_swapFactoryOrig = nullptr;    // trampoline behind the swap factory hook
SlotInfoPayloadFn g_slotInfoPayload = nullptr;
StackNetIdFn g_stackNetId = nullptr;
SetItemFn g_setItem = nullptr;
SetOffhandFn g_setOffhand = nullptr;
StackAssignFn g_stackAssign = nullptr;
EventCtxGetterFn g_eventCtxGetter = nullptr;
EventCtorFn g_eventCtor = nullptr;
DrainFn g_drain = nullptr;
ScreenGateFn g_screenGate1 = nullptr;
ScreenGateFn g_screenGate2 = nullptr;
OpenInventoryFn g_openInventory = nullptr;
CloseInventoryFn g_closeInventory = nullptr;
ShowScreenFn g_showScreenOrig = nullptr;   // trampoline behind the container screen hook
LegacyAddActionFn g_legacyAddAction = nullptr;
LegacyFlushFn g_legacyFlush = nullptr;
InvActionDtorFn g_invActionDtor = nullptr;
ActionStackCopyFn g_actionStackCopy = nullptr;
ActionStateCopyFn g_actionStateCopy = nullptr;
LocalOffhandSetFn g_localOffhandSet = nullptr;
// v9.5 hidden open: g_containerOpenOrig is the trampoline behind the ContainerOpen event
// hook (0x6751a7c); g_closePacketCtor builds a stack ContainerClosePacket for the hidden
// close (the vanilla close cannot be used there - it reads the windowId from the container
// model, which the hidden open never installs).
using ContainerOpenHandlerFn = void (*)(void *self, void *blockSource);
using ClosePacketCtorFn = void (*)(void *self, uint8_t windowId, uint8_t type,
                                   uint8_t serverInitiated);
ContainerOpenHandlerFn g_containerOpenOrig = nullptr;
ClosePacketCtorFn g_closePacketCtor = nullptr;
// v9.4: armed by the tick hook right before g_openInventory and disarmed once the
// inventory model appears (Opening hands over to ContainerWait), on any other exit from
// Opening, or on a disable/reset. While armed, showScreenHook swallows the UI raise for
// an INVENTORY model only. Atomic: the screen raise runs on the packet-handling thread,
// the arm/disarm happens on the tick thread (they are usually the same, but the flag is
// cheap).
std::atomic<bool> g_suppressInventoryUi{false};
// v9.5 hidden open (all consumed on the game thread; the hook runs there too - the
// ContainerOpen event is dispatched to the main thread by the network handler, which is
// why plain variables are safe behind the atomics below):
//   g_hiddenOpen     - armed right before the mod's own InteractPacket; while armed the
//                     hook swallows exactly one player-inventory ContainerOpen event
//                     (no screen, no model) and records it; disarmed by the hook on ANY
//                     ContainerOpen event it sees, by the Opening timeout and by a reset
//   g_serverOpenSeq  - bumped by the hook for every swallowed event (the readiness
//                     signal: the server opened its container)
//   g_hiddenOpenSeen - the sequence the tick last consumed
//   g_hiddenWindowId - the windowId of the swallowed event (for the close packet)
//   g_hiddenMode     - the current attempt runs without a screen
//   g_hiddenOpened   - the swallow happened: the server's container is open and must be
//                     closed again
//   g_hiddenFallback- sticky: the server rejected a hidden request, so every later
//                     attempt uses the visible v9.4 path (a flash, but proven)
std::atomic<bool> g_hiddenOpen{false};
std::atomic<uint32_t> g_serverOpenSeq{0};
uint32_t g_hiddenOpenSeen = 0;
uint8_t g_hiddenWindowId = 0;
bool g_hiddenMode = false;
bool g_hiddenOpened = false;
bool g_hiddenFallback = false;
uintptr_t g_base = 0;                  // image base of libminecraftpe.so (tickTarget - kTickRva)
const void *g_emptyItem = nullptr;     // ItemStack::EMPTY_ITEM, constructed by static init
uintptr_t g_itemStackVtable = 0;      // the vtable pointer of a constructed ItemStack
const void *g_totemHashString = nullptr;
const void *g_shieldHashString = nullptr;

// ---------------------------------------------------------------------------
// Request lifecycle. The game thread (tick hook) owns everything except the response
// record; the packet thread only publishes result/requestId/seq behind atomics.
// ---------------------------------------------------------------------------
std::atomic<int32_t> g_inFlightId{0};     // requestId of the sent request, 0 = none
uint64_t g_inFlightDeadlineMs = 0;        // game-thread only
std::atomic<uint64_t> g_activationUntilMs{0};  // refill window deadline, 0 = closed
int g_retryCount = 0;                     // retries already performed for the current goal
uint64_t g_lastFailMs = 0;
uint64_t g_nextAllowedMs = 0;
uint64_t g_nextIdleScanMs = 0;
uint64_t g_lastHeartbeatMs = 0;              // 1 Hz diagnostic heartbeat stamp
int g_lastLoggedState = -1;
bool g_selectedTotemSeen = false;         // selected slot held a totem during this window

// v9.3 refill state machine (game-thread only). The tick hook drives it:
//   Scan             - plan and decide (activation window / idle scan); with a Place plan:
//                      no container model -> open the inventory via 0x5ef60ac
//                      (InteractPacket action 6); an inventory model (vptr
//                      base+0xe895350, type 0xff) already installed (the user's own screen)
//                      -> use it, never close it; any other model (chest/furnace/menu) ->
//                      wait without touching it and never send into it
//   Opening          - the open packet was sent by the mod; wait (until the step deadline)
//                      for the inventory model to appear at [player+0x568] (~70 ms). A
//                      foreign model instead is left alone; a timeout closes our screen.
//                      v9.5 hidden mode (default): the hook on 0x6751a7c swallows the
//                      player-inventory ContainerOpen event, so NO screen and NO model
//                      ever appear; the readiness signal is the hook's g_serverOpenSeq
//                      bump (~11 ms) and the windowId it recorded
//   ContainerWait    - the inventory is up; settle kContainerSettleTicks, re-plan and send
//                      the Place request (a Busy send is retried until the step deadline),
//                      then wait for the response. The request is only QUEUED here: the
//                      game's own tick drains the queue (sendPending 0xaaf80dc at
//                      0x65416bc) while a screen is open - the v5 mechanism; in hidden
//                      mode there is no screen, so the manual drain (v6 fallback,
//                      kDrainGraceTicks) is the primary path (proven headless by the v9.2
//                      round trip, where the server answered a model-less request)
//   AwaitingResponse - Place request in flight; wait for handleItemStackResponse. On OK:
//                      mirror, then keep the container open kCloseDelayTicks more ticks
//                      (refreshVisibleHand updates the hand itself), then close it (the
//                      hidden mode sends ContainerClosePacket itself: the vanilla close
//                      needs a model). A server ERROR in hidden mode makes g_hiddenFallback
//                      sticky: every later attempt uses the visible path again
// Only a screen raised by the mod itself (g_weOpenedScreen; the inventory model recorded
// in g_ownedManager) is ever closed by the mod (LocalPlayer vt[0x700] = 0x65424ec). A
// user-opened screen is never opened or closed. Visible mode sends the request only
// while the inventory model is installed at [player+0x568]; hidden mode sends it after
// the swallowed ContainerOpen event proved the SERVER opened the container (the v9.2
// result=50 was the no-InteractPacket case: the server had no open container at all).
enum class RefillPhase : uint8_t {
  Scan = 0,
  Opening = 1,
  ContainerWait = 2,
  AwaitingResponse = 3,
};
enum class SendOutcome : uint8_t { Sent, Busy, Failed };
RefillPhase g_phase = RefillPhase::Scan;
uintptr_t g_ownedManager = 0;   // inventory model (CraftingContainerManagerModel) recorded
                                 // when the mod opened the screen; 0 = not ours
bool g_weOpenedScreen = false;  // the mod raised the current inventory screen itself
int g_closeTicks = 0;           // ticks left before the mod closes its screen after an
                                // accepted transfer (v5 port: let the gated tick render)
int g_drainWaitTicks = 0;       // ticks the queued request has waited for the gated drain
uint64_t g_stepDeadlineMs = 0;
int g_containerTicks = 0;
bool g_attemptActivation = false;  // current attempt started inside an activation window
// v9.6 legacy Normal InventoryTransaction (mgr+8 == 0) bookkeeping: game-thread only.
bool g_legacyInFlight = false;     // a legacy transaction was sent and awaits confirmation
bool g_legacyMirrored = false;     // the local mirror was already applied as a prediction
int g_legacyWaitTicks = 0;         // ticks waited for the server's own slot update
constexpr int kLegacyPredictTicks = 3;  // wait this many ticks before predicting locally

// The source and destination of the last sent Place request, for the client-side mirror fix
// (see applyMirror). Game-thread only, like the rest of the transient state.
struct MirrorApply {
  uintptr_t playerInv;
  uintptr_t inventory;
  int32_t srcSlot;        // raw Inventory index the totem is moved out of
  uint8_t dstContainer;   // autototem::kContainerOffhand or kContainerHotbar
  int32_t dstSlot;        // hotbar: selected index (raw Inventory index 0..8)
};
MirrorApply g_mirror{};

std::atomic<uint32_t> g_hookSeq{0};       // bumped by the response hook
std::atomic<uint32_t> g_seenSeq{0};       // consumed by the tick hook
std::atomic<int32_t> g_hookRequestId{0};
std::atomic<int32_t> g_hookResult{0};

// v9.2 calibration: the server answers our Place request with ERROR result=50 even while the
// user's own screen is open and manual drags work. To learn which result byte a KNOWN-GOOD
// vanilla request gets, the response hook publishes EVERY response entry (requestId + result)
// into a lock-free ring, and the tick hook logs it on the game thread. It also stores the raw
// 0x30 bytes of OUR entry so the log shows whether the entry carries anything besides
// result/requestId. Network thread: atomic stores/loads only, exactly like g_hookSeq.
constexpr uint32_t kRespRingSize = 32;    // power of two
std::atomic<uint64_t> g_respRing[kRespRingSize];   // (uint64_t)(uint32_t)id << 8 | result
std::atomic<uint32_t> g_respRingTotal{0};          // entries ever published
uint32_t g_respRingSeen = 0;                       // tick hook only
std::atomic<uint64_t> g_ownEntry[6];               // raw 0x30 bytes of our entry (qwords)
std::atomic<uint32_t> g_ownEntrySeq{0};
uint32_t g_ownEntrySeen = 0;                       // tick hook only

// v9.2 calibration (vanilla request capture): our own Place gets ERROR result=50
// (FailedToValidateDstSlot) while a manual drag in the vanilla UI works, so the three action
// factories the game builds item-stack requests with (place 0xabb2934, take 0xabb29a0,
// swap 0xabb2a0c) are hooked. Every call records its inputs (amount, src/dst SlotInfo) and
// the built action (type @+8, hasSrc @+9, hasDst @+0xa, amount @+0xb, src SlotInfo @+0x10,
// dst SlotInfo @+0x38 - all verified in the action ctor 0xab00834) into a lock-free ring;
// the tick hook prints it on the game thread. Calls made by sendRequest itself are tagged
// own=1. The factories run on the thread that builds the request (game/UI or this tick
// hook), never on the network thread; every shared field is still a plain atomic.
enum class FactoryKind : uint8_t { Place = 0, Take = 1, Swap = 2 };
constexpr uint32_t kFactRingSize = 16;   // power of two
constexpr size_t kFactWords = 24;        // qwords per record (see publishFactoryCall)
std::atomic<uint64_t> g_factRing[kFactRingSize * kFactWords];
std::atomic<uint32_t> g_factRingTotal{0};
uint32_t g_factRingSeen = 0;             // tick hook only
std::atomic<int> g_inOwnFactory{0};      // >0 while sendRequest calls the factory itself

void publishFactoryCall(FactoryKind kind, const int32_t *amount, const SlotInfo *src,
                        const SlotInfo *dst, const void *action) {
  uint64_t w[kFactWords];
  std::memset(w, 0, sizeof(w));
  const uint64_t own = g_inOwnFactory.load(std::memory_order_relaxed) > 0 ? 1u : 0u;
  w[0] = static_cast<uint64_t>(kind) | (own << 8);
  w[1] = amount != nullptr ? static_cast<uint32_t>(*amount) : 0xffffffffffffffffull;
  if (src != nullptr) std::memcpy(&w[2], src, sizeof(SlotInfo));  // 5 qwords
  if (dst != nullptr) std::memcpy(&w[7], dst, sizeof(SlotInfo));  // 5 qwords
  if (action != nullptr) {
    const uint8_t *a = static_cast<const uint8_t *>(action);
    w[12] = static_cast<uint64_t>(a[8]) | (static_cast<uint64_t>(a[9]) << 8) |
            (static_cast<uint64_t>(a[10]) << 16) | (static_cast<uint64_t>(a[11]) << 24);
    w[13] = reinterpret_cast<uintptr_t>(action);
    std::memcpy(&w[14], a + 0x10, sizeof(SlotInfo));  // action src SlotInfo
    std::memcpy(&w[19], a + 0x38, sizeof(SlotInfo));  // action dst SlotInfo
  } else {
    w[12] = 0xffffffffull;
  }
  const uint32_t slot = g_factRingTotal.load(std::memory_order_relaxed) % kFactRingSize;
  for (size_t i = 0; i < kFactWords; ++i) {
    g_factRing[slot * kFactWords + i].store(w[i], std::memory_order_relaxed);
  }
  g_factRingTotal.fetch_add(1, std::memory_order_release);
}

ActionSlot placeFactoryHook(const int32_t *amount, const SlotInfo *src, const SlotInfo *dst) {
  if (g_placeFactoryOrig == nullptr) {
    ActionSlot empty{nullptr};
    return empty;
  }
  ActionSlot action = g_placeFactoryOrig(amount, src, dst);
  if (g_enabled.load(std::memory_order_relaxed)) {
    publishFactoryCall(FactoryKind::Place, amount, src, dst, action.action);
  }
  return action;
}

ActionSlot takeFactoryHook(const int32_t *amount, const SlotInfo *src, const SlotInfo *dst) {
  if (g_takeFactoryOrig == nullptr) {
    ActionSlot empty{nullptr};
    return empty;
  }
  ActionSlot action = g_takeFactoryOrig(amount, src, dst);
  if (g_enabled.load(std::memory_order_relaxed)) {
    publishFactoryCall(FactoryKind::Take, amount, src, dst, action.action);
  }
  return action;
}

ActionSlot swapFactoryHook(const SlotInfo *src, const SlotInfo *dst) {
  if (g_swapFactoryOrig == nullptr) {
    ActionSlot empty{nullptr};
    return empty;
  }
  ActionSlot action = g_swapFactoryOrig(src, dst);
  if (g_enabled.load(std::memory_order_relaxed)) {
    publishFactoryCall(FactoryKind::Swap, nullptr, src, dst, action.action);
  }
  return action;
}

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

// Heap objects (ClientInstance, container models, event listeners) live OUTSIDE the loaded
// libraries: isReadable (dl_iterate_phdr over PT_LOAD segments) always reports them as
// unreadable - it is only valid for addresses inside libminecraftpe.so. The vtable pointer
// such a live object holds, however, does point into the library, so a heap object is
// validated through its vtable: read the pointer at +0 (exactly what the game itself does
// on these objects every call) and require it to land inside a loaded library.
inline uintptr_t heapVtableOf(const void *object) {
  if (object == nullptr) return 0;
  const uintptr_t vptr = load<uintptr_t>(object, 0);
  if (vptr == 0 || !isReadable(reinterpret_cast<const void *>(vptr))) return 0;
  return vptr;
}

void setStateAndLog(int state, const char *message) {
  if (g_lastLoggedState == state) return;
  g_lastLoggedState = state;
  if (message != nullptr) LOGI("%s", message);
}

// Classifies one ItemStack through the game's own isItem (0xb9e2b60).
autototem::SlotView classifyStack(const void *stack, bool checkShield) {
  autototem::SlotView view;
  if (stack == nullptr) return view;
  const void *handle = load<const void *>(stack, kItemStackHandle);
  if (handle == nullptr || load<const void *>(handle, 0) == nullptr) return view;
  view.count = load<uint8_t>(stack, kItemStackCount);
  if (g_isItem(stack, g_totemHashString, false)) {
    view.kind = autototem::StackKind::Totem;
  } else if (checkShield && g_isItem(stack, g_shieldHashString, false)) {
    view.kind = autototem::StackKind::Shield;
  } else {
    view.kind = autototem::StackKind::Other;
  }
  return view;
}

// A failed attempt: retry while the budget lasts, otherwise give up.
void failAttempt(uint64_t now, const char *why) {
  g_lastFailMs = now;
  ++g_retryCount;
  g_inFlightId.store(0, std::memory_order_release);
  g_legacyInFlight = false;
  g_legacyMirrored = false;
  g_legacyWaitTicks = 0;
  if (g_retryCount > kMaxRetries) {
    g_activationUntilMs.store(0, std::memory_order_relaxed);
    g_attemptActivation = false;
    g_mirror = MirrorApply{};
    g_nextAllowedMs = now + kGiveUpBackoffMs;
    LOGE("t=%llu Giving up after %d retries: %s", (unsigned long long)now, g_retryCount, why);
    return;
  }
  LOGE("t=%llu Request failed (%s), retry %d/%d", (unsigned long long)now, why, g_retryCount,
       kMaxRetries);
  g_nextAllowedMs = now + kRetryDelayMs;
  // Keep the activation window open for the retry: re-arm it if it expired during the attempt
  // (a main-hand refill must still target the main hand on the retry).
  const uint64_t act = g_activationUntilMs.load(std::memory_order_relaxed);
  if (g_attemptActivation && act == 0) {
    g_activationUntilMs.store(now + kPendingWindowMs, std::memory_order_relaxed);
  } else if (act != 0 && act < now + kPendingWindowMs / 2) {
    g_activationUntilMs.store(now + kPendingWindowMs / 2, std::memory_order_relaxed);
  }
}

void succeed(uint64_t now) {
  g_inFlightId.store(0, std::memory_order_release);
  g_legacyInFlight = false;
  g_legacyMirrored = false;
  g_legacyWaitTicks = 0;
  g_retryCount = 0;
  g_activationUntilMs.store(0, std::memory_order_relaxed);
  g_selectedTotemSeen = false;
  g_attemptActivation = false;
  g_nextAllowedMs = now + kCooldownMs;
}

// Game-thread only: clears the transient refill state (also used when the module is disabled
// while the game keeps ticking).
void resetTransientState() {
  g_inFlightId.store(0, std::memory_order_release);
  g_legacyInFlight = false;
  g_legacyMirrored = false;
  g_legacyWaitTicks = 0;
  g_activationUntilMs.store(0, std::memory_order_relaxed);
  g_inFlightDeadlineMs = 0;
  g_retryCount = 0;
  g_lastFailMs = 0;
  g_nextAllowedMs = 0;
  g_nextIdleScanMs = 0;
  g_lastLoggedState = -1;
  g_selectedTotemSeen = false;
  g_mirror = MirrorApply{};
  g_phase = RefillPhase::Scan;
  g_ownedManager = 0;
  g_weOpenedScreen = false;
  g_closeTicks = 0;
  g_drainWaitTicks = 0;
  g_stepDeadlineMs = 0;
  g_containerTicks = 0;
  g_attemptActivation = false;
  g_suppressInventoryUi.store(false, std::memory_order_release);
  g_hiddenOpen.store(false, std::memory_order_release);
  g_hiddenMode = false;
  g_hiddenOpened = false;
  g_hiddenOpenSeen = g_serverOpenSeq.load(std::memory_order_acquire);
  g_hiddenWindowId = 0;
}

// v9.6 legacy Normal InventoryTransaction (mgr+8 == 0): builds one InventoryAction per touched
// slot (before/after ItemStacks, cid/slot) and feeds them through the embedded
// InventoryTransactionManager at LocalPlayer+0x9a0 exactly like the vanilla legacy paths
// 0xac7aec4 / 0xac7be70 / 0xac9c694 do. 0xba5ea48(ltm, action, 0) deep-copies the action into
// the pending TransactionData and auto-sends it through player vt[0x728] as soon as the
// transaction balances; 0xba5ecc0 is the explicit flush. Returns Busy (no retry counted) when
// the local state is not what the plan expects, Failed when the transaction could not be sent.
void fillLegacyAction(uint8_t *action, uint8_t containerId, uint32_t slot,
                      const void *beforeStack, const void *afterStack) {
  std::memset(action, 0, kLegacyActionSize);
  action[kLegacyActionCidOffset] = containerId;
  std::memcpy(action + kLegacyActionSlotOffset, &slot, sizeof(slot));
  g_actionStackCopy(action + kLegacyActionBeforeStack, beforeStack);
  g_actionStackCopy(action + kLegacyActionAfterStack, afterStack);
  g_actionStateCopy(action + kLegacyActionBeforeState, beforeStack);
  g_actionStateCopy(action + kLegacyActionAfterState, afterStack);
}

SendOutcome sendLegacyTransaction(void *self, uint64_t now, const autototem::Plan &plan,
                                  uintptr_t itemsBegin, const void *offhand,
                                  uintptr_t playerInv) {
  if (g_legacyAddAction == nullptr || g_legacyFlush == nullptr ||
      g_invActionDtor == nullptr || g_actionStackCopy == nullptr ||
      g_actionStateCopy == nullptr || g_emptyItem == nullptr) {
    setStateAndLog(5, "Legacy InventoryTransaction helpers are not installed");
    return SendOutcome::Busy;
  }
  void *ltm = reinterpret_cast<void *>(reinterpret_cast<uintptr_t>(self) + kLtmOffset);
  const uintptr_t owner = load<uintptr_t>(ltm, 0);
  if (owner != reinterpret_cast<uintptr_t>(self)) {
    LOGE("t=%llu legacy transaction skipped: the transaction manager owner 0x%" PRIxPTR
         " does not match the player", (unsigned long long)now, owner);
    setStateAndLog(5, "Legacy transaction manager is not bound to the player");
    return SendOutcome::Busy;
  }
  if (load<uintptr_t>(ltm, kLtmPendingOffset) != 0) {
    LOGE("t=%llu legacy transaction skipped: a pending TransactionData is still queued",
         (unsigned long long)now);
    setStateAndLog(5, "A legacy transaction is still pending");
    return SendOutcome::Busy;
  }
  if (itemsBegin == 0 || offhand == nullptr ||
      plan.srcIndex < 0 || plan.srcIndex >= autototem::kInventorySlots) {
    setStateAndLog(5, "Legacy transaction source is unavailable");
    return SendOutcome::Busy;
  }
  const void *srcStack = reinterpret_cast<const void *>(
      itemsBegin + static_cast<size_t>(plan.srcIndex) * kItemStackStride);
  if (classifyStack(srcStack, false).kind != autototem::StackKind::Totem) {
    LOGE("t=%llu legacy transaction skipped: source slot %d no longer holds a totem",
         (unsigned long long)now, plan.srcIndex);
    setStateAndLog(5, "Legacy transaction source changed");
    return SendOutcome::Busy;
  }
  uint8_t dstCid = kLegacyCidInventory;
  uint32_t dstSlot = 0;
  const void *dstStack = nullptr;
  if (plan.dstContainer == autototem::kContainerOffhand) {
    dstCid = kLegacyCidOffhand;
    dstSlot = kLegacyOffhandSlot;
    dstStack = offhand;
    if (classifyStack(dstStack, false).kind != autototem::StackKind::Empty) {
      LOGE("t=%llu legacy transaction skipped: the offhand is not empty any more",
           (unsigned long long)now);
      setStateAndLog(5, "Legacy transaction destination changed");
      return SendOutcome::Busy;
    }
  } else if (plan.dstContainer == autototem::kContainerHotbar) {
    dstCid = kLegacyCidInventory;
    dstSlot = static_cast<uint32_t>(plan.dstSlot);
    if (plan.dstSlot < 0 || plan.dstSlot >= autototem::kHotbarSlots ||
        plan.dstSlot == plan.srcIndex) {
      setStateAndLog(5, "Legacy transaction destination slot is invalid");
      return SendOutcome::Busy;
    }
    dstStack = reinterpret_cast<const void *>(itemsBegin +
                                              static_cast<size_t>(plan.dstSlot) * kItemStackStride);
    if (classifyStack(dstStack, false).kind != autototem::StackKind::Empty) {
      LOGE("t=%llu legacy transaction skipped: hotbar slot %d is not empty any more",
           (unsigned long long)now, plan.dstSlot);
      setStateAndLog(5, "Legacy transaction destination changed");
      return SendOutcome::Busy;
    }
  } else {
    setStateAndLog(5, "Legacy transaction destination container is unsupported");
    return SendOutcome::Busy;
  }

  alignas(16) uint8_t takeAction[kLegacyActionSize];
  alignas(16) uint8_t placeAction[kLegacyActionSize];
  // (1) Source: the totem leaves slot srcIndex (before = totem stack, after = EMPTY_ITEM).
  fillLegacyAction(takeAction, kLegacyCidInventory,
                   static_cast<uint32_t>(plan.srcIndex), srcStack, g_emptyItem);
  // (2) Destination: the totem arrives (before = empty stack, after = the totem stack).
  fillLegacyAction(placeAction, dstCid, dstSlot, dstStack, srcStack);

  g_legacyAddAction(ltm, takeAction, 0);
  g_invActionDtor(takeAction);
  g_legacyAddAction(ltm, placeAction, 0);
  g_invActionDtor(placeAction);
  g_legacyFlush(ltm);

  const uintptr_t pending = load<uintptr_t>(ltm, kLtmPendingOffset);
  LOGI("t=%llu legacy Normal tx: take cid=0 slot=%d -> %s cid=0x%02x slot=%u"
       " (dstHotbar=%d, pending=0x%" PRIxPTR ")",
       (unsigned long long)now, plan.srcIndex,
       plan.dstContainer == autototem::kContainerOffhand ? "offhand" : "hotbar",
       static_cast<unsigned>(dstCid), static_cast<unsigned>(dstSlot), plan.dstHotbar, pending);
  if (pending != 0) {
    LOGE("t=%llu legacy Normal tx was not balanced/sent: TransactionData is still pending",
         (unsigned long long)now);
    failAttempt(now, "the legacy transaction was not sent");
    return SendOutcome::Failed;
  }

  g_inFlightId.store(0, std::memory_order_release);
  g_legacyInFlight = true;
  g_legacyMirrored = false;
  g_legacyWaitTicks = 0;
  g_nextAllowedMs = now + kCooldownMs;
  g_drainWaitTicks = 0;
  g_lastLoggedState = 4;
  g_mirror.playerInv = playerInv;
  g_mirror.inventory =
      load<uintptr_t>(reinterpret_cast<const void *>(playerInv), kPlayerInventoryContainer);
  g_mirror.srcSlot = plan.srcIndex;
  g_mirror.dstContainer = plan.dstContainer;
  g_mirror.dstSlot = plan.dstSlot;
  return SendOutcome::Sent;
}

SendOutcome sendRequest(void *self, uint64_t now, const autototem::Plan &plan,
                        uintptr_t itemsBegin, const void *offhand, uintptr_t playerInv) {
  const uintptr_t mgr = load<uintptr_t>(self, kPlayerItemStackNetManager);
  if (mgr == 0) {
    setStateAndLog(6, "No ItemStackNetManagerClient yet");
    return SendOutcome::Busy;
  }
  // 0xaaf3bb0 (vtable+0x10) = ldrb w0,[x0,#8] ; ret. sendPending (0xaaf80dc) tests this byte
  // through the vtable and drops the outgoing queue when it is zero.
  if (load<uint8_t>(reinterpret_cast<const void *>(mgr), kMgrSendFlag) == 0) {
    // v9.6: ItemStackNetManagerClient is disabled (server runs EnableItemStackNetManager=false):
    // ItemStackRequest can never leave the client (sendPending drops the queue), so use the
    // legacy Normal InventoryTransaction path instead.
    return sendLegacyTransaction(self, now, plan, itemsBegin, offhand, playerInv);
  }
  if (load<uintptr_t>(reinterpret_cast<const void *>(mgr), kMgrCurrentRequest) != 0) {
    setStateAndLog(7, "A request is already open");
    return SendOutcome::Busy;
  }
  if (load<uintptr_t>(reinterpret_cast<const void *>(mgr), kMgrQueue) != 0) {
    setStateAndLog(13, "The outgoing request queue is not drained yet");
    return SendOutcome::Busy;
  }

  SlotInfo src{};
  src.containerId = plan.srcContainer;
  src.slot = plan.srcSlot;
  SlotInfo dst{};
  dst.containerId = plan.dstContainer;
  dst.slot = plan.dstSlot;

  const void *srcStack =
      reinterpret_cast<const void *>(itemsBegin +
                                     static_cast<size_t>(plan.srcIndex) * kItemStackStride);
  const void *dstStack = plan.dstContainer == autototem::kContainerOffhand
                              ? offhand
                              : g_getSelected(reinterpret_cast<void *>(playerInv));
  if (dstStack == nullptr) {
    setStateAndLog(14, "Destination stack is unavailable");
    return SendOutcome::Busy;
  }
  g_slotInfoPayload(src.payload, g_stackNetId(const_cast<void *>(srcStack)));
  g_slotInfoPayload(dst.payload, g_stackNetId(const_cast<void *>(dstStack)));

  RequestGuard guard{};
  g_guard(&guard, reinterpret_cast<void *>(mgr));
  if (guard.active == 0) {
    // Should not happen: *(mgr+0x60) == 0 was checked above. Finish to be safe.
    g_finish(&guard);
    setStateAndLog(12, "Request guard was not activated");
    failAttempt(now, "the request guard was not activated");
    return SendOutcome::Failed;
  }
  const uintptr_t request =
      load<uintptr_t>(reinterpret_cast<const void *>(mgr), kMgrCurrentRequest);
  if (request == 0) {
    g_finish(&guard);
    failAttempt(now, "beginRequest produced no request object");
    return SendOutcome::Failed;
  }
  const int32_t requestId = load<int32_t>(reinterpret_cast<const void *>(request),
                                          kRequestIdOffset);

  // A totem always moves exactly one (stack size 1; count is a u8 @ +0x22).
  int32_t amount = plan.amount;
  ActionSlot action{nullptr};
  g_inOwnFactory.fetch_add(1, std::memory_order_relaxed);
  action = g_placeFactory(&amount, &src, &dst);
  g_inOwnFactory.fetch_sub(1, std::memory_order_relaxed);
  if (action.action == nullptr) {
    g_finish(&guard);
    failAttempt(now, "the place factory failed");
    return SendOutcome::Failed;
  }
  g_addAction(&guard, &action);
  action.action = nullptr;  // moved into the request by 0xab04094
  // addRequestAction silently drops invalid actions: the action must really sit in the
  // request vector (request+0x30/+0x38) before finish() moves the request to the queue.
  const bool added =
      load<uintptr_t>(reinterpret_cast<const void *>(request), kRequestActionsBegin) !=
      load<uintptr_t>(reinterpret_cast<const void *>(request), kRequestActionsEnd);
  g_finish(&guard);

  if (!added) {
    failAttempt(now, "addRequestAction rejected the action");
    return SendOutcome::Failed;
  }
  if (requestId == 0) {
    failAttempt(now, "the request id could not be read");
    return SendOutcome::Failed;
  }

  g_inFlightId.store(requestId, std::memory_order_release);
  g_inFlightDeadlineMs = now + kStepTimeoutMs;
  g_nextAllowedMs = now + kCooldownMs;
  g_drainWaitTicks = 0;
  g_lastLoggedState = 4;
  // Remember both ends of the move: once the server accepts the request, the client-side
  // mirror has to reflect them itself (see applyMirror).
  g_mirror.playerInv = playerInv;
  g_mirror.inventory =
      load<uintptr_t>(reinterpret_cast<const void *>(playerInv), kPlayerInventoryContainer);
  g_mirror.srcSlot = plan.srcIndex;
  g_mirror.dstContainer = plan.dstContainer;
  g_mirror.dstSlot = plan.dstSlot;
  // v9.2 calibration: dump BOTH SlotInfos the request carries (container/slot/rawId/hasValue,
  // variant + payload as produced by g_slotInfoPayload) and the raw net-id tail of both
  // stacks (the payload input: +0x00 first qword, +0x10 variant; g_stackNetId = stack+0x80).
  const uint64_t srcPayLo = load<uint64_t>(&src, 0x10);
  const uint64_t srcPayHi = load<uint64_t>(&src, 0x18);
  const uint64_t dstPayLo = load<uint64_t>(&dst, 0x10);
  const uint64_t dstPayHi = load<uint64_t>(&dst, 0x18);
  const uint64_t srcNetV0 = load<uint64_t>(srcStack, kItemStackNetIdOffset);
  const uint64_t dstNetV0 = load<uint64_t>(dstStack, kItemStackNetIdOffset);
  const int32_t srcNetVar = load<int32_t>(srcStack, kItemStackNetIdOffset + 0x10);
  const int32_t dstNetVar = load<int32_t>(dstStack, kItemStackNetIdOffset + 0x10);
  LOGI("t=%llu Request #%d Place(amount=%d): src cid=%u slot=%u rawId=%d hasVal=%u var=%d"
       " pay=%016llx%016llx netIn[var=%d v0=0x%016llx] cnt=%u -> dst cid=%u slot=%u rawId=%d"
       " hasVal=%u var=%d pay=%016llx%016llx netIn[var=%d v0=0x%016llx] cnt=%u"
       " (srcIdx=%d dstHotbar=%d)",
       (unsigned long long)now, requestId, plan.amount,
       static_cast<unsigned>(src.containerId), static_cast<unsigned>(src.slot), src.rawId,
       static_cast<unsigned>(src.hasValue), src.variant, (unsigned long long)srcPayLo,
       (unsigned long long)srcPayHi, srcNetVar, (unsigned long long)srcNetV0,
       static_cast<unsigned>(load<uint8_t>(srcStack, kItemStackCount)),
       static_cast<unsigned>(dst.containerId), static_cast<unsigned>(dst.slot), dst.rawId,
       static_cast<unsigned>(dst.hasValue), dst.variant, (unsigned long long)dstPayLo,
       (unsigned long long)dstPayHi, dstNetVar, (unsigned long long)dstNetV0,
       static_cast<unsigned>(load<uint8_t>(dstStack, kItemStackCount)), plan.srcIndex,
       plan.dstHotbar);

  // v5 port: do NOT drain the queue from here. The game drains it itself: LocalPlayer::tick
  // calls sendPending (0xaaf80dc) on [player+0x9e8] at 0x65416bc EVERY tick behind the
  // screen gates, and this request is only queued while a screen is open, so the gated
  // tick sends it within the same tick. That is exactly the mechanism of the working v5
  // in-game tests (the totem appeared in the hand with the inventory screen open); the
  // manual drain added in v6 was for the closed-screen case, where the server rejects
  // inventory requests anyway. AwaitingResponse watches the queue and falls back to a
  // manual drain only if the gated tick has not drained it in kDrainGraceTicks ticks.
  return SendOutcome::Sent;
}

// Game-thread only, after an OK ItemStackResponse for our Place: the server moved the totem,
// but without an open inventory screen no container model ever applies the response slot
// infos, so the client-side mirror learns neither about the destination (the totem is only
// seen after the inventory is opened) nor about the emptied source slot (a ghost totem).
// Mirror both ends through the game's own setters, then refresh the Player+0xc70
// visible-hand cache AND fire the container-changed notification the tick block would
// have sent (the first-person hand only re-renders once the notification reaches the
// player's event listener at +0x788 - see steps 3-4 below; without it the equip stays
// invisible until the inventory is opened).
// Fail closed: every pointer is re-validated, the destination is only filled while it is
// still Empty (exactly what the Place action required) and the source is only cleared
// while it still mirrors the totem.
// v9: the visible-hand refresh, replicating the tick's gated block (0x65411d0..0x6541230):
// copy the current offhand stack into the hand cache (Player+0xc70) through
// ItemStack::operator= 0xb9dd710 and fire the container-changed notification
// (ctor 0x8e9a3c4, containerId 0x77) through the listener [player+0x788]->vt[0x18].
// Copying the cache alone does NOT update the rendered hand (proven by v3); the
// notification is what re-renders it - and this exact pair worked in the v5 in-game
// tests. Safe to call at any time: it only acts when the offhand slot already holds a
// totem, and it fixes the rendered hand no matter WHO wrote the offhand (the game's
// response application through the registered Hud model, or our mirror) and no matter
// whether the tick's own gated block ran for this screen.
bool refreshVisibleHand(void *self) {
  if (g_getOffhand == nullptr || g_stackAssign == nullptr) return false;
  const void *fresh = g_getOffhand(self);
  if (fresh == nullptr || classifyStack(fresh, false).kind != autototem::StackKind::Totem) {
    return false;
  }
  g_stackAssign(reinterpret_cast<void *>(reinterpret_cast<uintptr_t>(self) +
                                         kOffhandCacheOffset),
                fresh);
  LOGI("Refreshed the offhand hand cache from the inventory");
  if (g_eventCtxGetter == nullptr || g_eventCtor == nullptr) return true;
  void *listener = load<void *>(self, kPlayerEventListener);
  // The listener is a heap object: validate it through its vtable (heapVtableOf), not
  // isReadable (dl_iterate_phdr only covers the loaded libraries, never the heap).
  const uintptr_t listenerVtable = heapVtableOf(listener);
  if (listenerVtable == 0) {
    LOGE("Offhand notify skipped: the player event listener is missing");
    return true;
  }
  const EventDispatchFn dispatch =
      load<EventDispatchFn>(reinterpret_cast<const void *>(listenerVtable),
                            kEventListenerDispatchSlot);
  if (dispatch == nullptr || !isExecutable(reinterpret_cast<const void *>(dispatch))) {
    LOGE("Offhand notify skipped: the listener dispatch slot is invalid");
    return true;
  }
  void *ctx = g_eventCtxGetter(self);
  if (ctx == nullptr) {
    LOGE("Offhand notify skipped: the event context is missing");
    return true;
  }
  alignas(16) uint8_t event[kEventBufferSize];
  g_eventCtor(event, ctx, fresh, 1, 0, kOffhandEventContainerId);
  dispatch(listener, event);
  LOGI("Fired the offhand container-changed notification");
  return true;
}

void applyMirror(void *self) {
  const MirrorApply mirror = g_mirror;
  g_mirror = MirrorApply{};
  if (mirror.playerInv == 0 || mirror.inventory == 0 || mirror.srcSlot < 0) return;
  if (mirror.playerInv != load<uintptr_t>(self, kPlayerInventory) ||
      mirror.inventory !=
          load<uintptr_t>(reinterpret_cast<const void *>(mirror.playerInv),
                          kPlayerInventoryContainer)) {
    // The player inventory was recreated (respawn/dimension change): drop the stale mirror.
    return;
  }
  const void *empty = g_emptyItem;
  if (empty == nullptr || g_setItem == nullptr ||
      load<uintptr_t>(empty, 0) != g_itemStackVtable ||
      load<uint8_t>(empty, kItemStackCount) != 0) {
    LOGE("EMPTY_ITEM is not a constructed empty ItemStack; skipping the mirror fix");
    return;
  }
  const uintptr_t begin = load<uintptr_t>(reinterpret_cast<const void *>(mirror.inventory),
                                          kInventoryItemsBegin);
  const uintptr_t end = load<uintptr_t>(reinterpret_cast<const void *>(mirror.inventory),
                                        kInventoryItemsEnd);
  if (begin == 0 || end <= begin || (end - begin) % kItemStackStride != 0) return;
  const size_t count = (end - begin) / kItemStackStride;
  if (static_cast<size_t>(mirror.srcSlot) >= count) return;
  const void *src = reinterpret_cast<const void *>(
      begin + static_cast<size_t>(mirror.srcSlot) * kItemStackStride);
  if (classifyStack(src, false).kind != autototem::StackKind::Totem) {
    // The game already applied the response itself: with the inventory screen open the
    // Hud model is registered in the request context, so the slot-infos were applied to
    // the client inventory (no phantom). The visible hand is still ours to fix - the
    // tick's own cache block may not run for this screen - so refresh the hand from the
    // now-filled offhand directly.
    LOGI("Source slot %d no longer mirrors a totem; the game applied the response",
         mirror.srcSlot);
    if (mirror.dstContainer == autototem::kContainerOffhand) refreshVisibleHand(self);
    return;
  }

  // 1) Destination first (the source stack is still the totem that is copied over).
  if (mirror.dstContainer == autototem::kContainerOffhand) {
    const void *offhand = g_getOffhand(self);
    if (offhand == nullptr || mirror.dstSlot != autototem::kOffhandSlot) return;
    const autototem::StackKind kind = classifyStack(offhand, false).kind;
    if (kind == autototem::StackKind::Empty) {
      const uintptr_t mgr = load<uintptr_t>(self, kPlayerItemStackNetManager);
      // LocalPlayer::setOffhandSlot 0x654933c = the game's own local equip path: it calls
      // the base Player::setOffhandSlot 0xac9c694 and then fires
      // PlayerEventCoordinator::sendPlayerItemEquipped. The base writes the offhand locally
      // only through its server-auth branch (manager flag +8 != 0, 0xac9c754 -> 0xaf736f4
      // -> 0xaf732e0, finally PlayerInventory vt+0x68(slot 1, stack)); with the flag off it
      // would build a new request instead - never take that path. (sendPlayerItemEquipped
      // does not itself refresh the rendered hand: the hand updates from the Player+0xc70
      // cache plus the container-changed notification, both mirrored in steps 3-4 below.)
      if (g_setOffhand != nullptr && mgr != 0 &&
          load<uint8_t>(reinterpret_cast<const void *>(mgr), kMgrSendFlag) != 0) {
        g_setOffhand(self, src);
        LOGI("Mirrored the totem from slot %d into the offhand slot", mirror.srcSlot);
      } else if (mgr != 0 &&
                 load<uint8_t>(reinterpret_cast<const void *>(mgr), kMgrSendFlag) == 0 &&
                 g_localOffhandSet != nullptr) {
        // v9.6 legacy mode: LocalPlayer::setOffhandSlot would build ANOTHER legacy action;
        // call the local equip setter 0xaf736f4 that vanilla calls right after its action
        // (0xac9c694 -> 0xac9c754): it writes PlayerInventory slot 1 and fires the equip events.
        g_localOffhandSet(self, src);
        LOGI("Mirrored the totem from slot %d into the offhand slot (legacy local setter)",
             mirror.srcSlot);
      } else {
        LOGE("Offhand mirror skipped: the manager flag is off or the setter is missing");
        return;  // the source is not cleared if the destination could not be filled
      }
    } else if (kind != autototem::StackKind::Totem) {
      return;  // the offhand changed meanwhile: leave both slots alone
    }
    // kind == Totem: the destination is already applied (screen was open) - just clear src.
  } else if (mirror.dstContainer == autototem::kContainerHotbar) {
    if (mirror.dstSlot < 0 || mirror.dstSlot == mirror.srcSlot ||
        static_cast<size_t>(mirror.dstSlot) >= count) {
      return;
    }
    const void *dst = reinterpret_cast<const void *>(
        begin + static_cast<size_t>(mirror.dstSlot) * kItemStackStride);
    const autototem::StackKind kind = classifyStack(dst, false).kind;
    if (kind == autototem::StackKind::Empty) {
      g_setItem(reinterpret_cast<void *>(mirror.inventory), mirror.dstSlot, src);
      LOGI("Mirrored the totem from slot %d into hotbar slot %d", mirror.srcSlot,
           mirror.dstSlot);
    } else if (kind != autototem::StackKind::Totem) {
      return;  // the selected slot changed meanwhile: leave both slots alone
    }
  } else {
    return;
  }

  // 2) Source: clear the ghost totem (the server already moved it out of this slot).
  g_setItem(reinterpret_cast<void *>(mirror.inventory), mirror.srcSlot, empty);
  LOGI("Cleared the ghost totem from the client-side source slot %d", mirror.srcSlot);

  // 3) + 4) Offhand case only: refresh the visible-hand cache (Player+0xc70) and fire
  // the container-changed notification the tick block sends right after the copy - see
  // refreshVisibleHand above for the full rationale (validated by the v5 in-game tests).
  if (mirror.dstContainer == autototem::kContainerOffhand) {
    refreshVisibleHand(self);
  }
}

// ---------------------------------------------------------------------------
// v7: container helpers (game thread only)
// ---------------------------------------------------------------------------
constexpr int kStateOpening = 20;
constexpr int kStateSettling = 21;
constexpr int kStateForeign = 22;
constexpr int kStateNoClient = 23;
constexpr int kStateHandoff = 24;   // OK received; waiting out the close delay
constexpr int kStateQueued = 25;    // request queued; waiting for the gated tick's drain
constexpr int kContainerSettleTicks = 3;  // ticks to let the opened inventory settle
// v5 port: after an accepted transfer the screen stays open this many extra ticks so the
// game's own tick block (behind the screen gates) refreshes the visible-hand cache and
// fires the render notification - the mechanism that made the totem appear in the hand in
// the working v5 tests - before the mod closes the screen it raised.
constexpr int kCloseDelayTicks = 3;
// The gated tick should drain the queued request within the same tick; if it has not
// happened after this many ticks, drain manually (v6 fallback, logged for diagnosis).
constexpr int kDrainGraceTicks = 5;

// Activation window (ActorEvent 0x41): true while it is still running. An expired window is
// cleared here; g_selectedTotemSeen survives while an attempt that started inside the window
// is still in flight (the retry has to keep the main-hand target, see failAttempt).
bool activationWindowOpen(uint64_t now) {
  const uint64_t act = g_activationUntilMs.load(std::memory_order_relaxed);
  if (act != 0 && now > act) {
    g_activationUntilMs.store(0, std::memory_order_relaxed);
    if (!g_attemptActivation) g_selectedTotemSeen = false;
    LOGI("t=%llu Refill window expired", (unsigned long long)now);
    return false;
  }
  return act != 0;
}

// Container model installed at [player+0x568] (0 = no container screen / manager).
inline uintptr_t containerManagerOf(void *self) {
  return load<uintptr_t>(self, kPlayerContainerManager);
}

// Container type id of the model: getter 0xabd8c2c returns the u8 at +0x51; the
// HudContainerManagerModel constructor 0xabde8f8 calls vt[0x28](this, 0x1f).
inline uint8_t containerTypeOf(uintptr_t model) {
  return load<uint8_t>(reinterpret_cast<const void *>(model), kContainerModelTypeOffset);
}

inline uint8_t containerIdOf(uintptr_t model) {
  return load<uint8_t>(reinterpret_cast<const void *>(model), kContainerModelIdOffset);
}

// v9.2 calibration: the model that appears at [player+0x568] while the inventory is open has
// type=0xff, not the HudContainerManagerModel type 0x1f, so log its vtable as an RVA from
// the image base (known vptrs: Hud 0xe8954d0, Inventory 0xe895d40, Offhand 0xe891cb8,
// Chest 0xe52bfd0). 0 = the vptr is not inside a loaded library.
inline uintptr_t modelVtableRel(uintptr_t model) {
  const uintptr_t vptr = heapVtableOf(reinterpret_cast<const void *>(model));
  if (vptr == 0 || g_base == 0 || vptr < g_base) return 0;
  return vptr - g_base;
}

// One-line SlotInfo dump for the calibration logs: containerId/slot/rawId/hasValue, variant
// and the 16-byte payload as two 64-bit words.
void formatSlotInfo(const SlotInfo &s, char *out, size_t size) {
  std::snprintf(out, size, "cid=%u slot=%u rawId=%d hasVal=%u var=%d pay=%016llx%016llx",
                static_cast<unsigned>(s.containerId), static_cast<unsigned>(s.slot), s.rawId,
                static_cast<unsigned>(s.hasValue), s.variant,
                static_cast<unsigned long long>(load<uint64_t>(&s, 0x10)),
                static_cast<unsigned long long>(load<uint64_t>(&s, 0x18)));
}

// The manager is a heap object, so it is validated through its vtable (see heapVtableOf).
// Every container model (Hud/Chest/...) inherits ContainerManagerModel without overriding
// the id/type accessors: both vtables dump +0x10 -> 0xabd8c1c, +0x20 -> 0xabd8c2c.
bool validContainerModel(uintptr_t model) {
  if (model == 0 || g_base == 0) return false;
  const uintptr_t vptr = heapVtableOf(reinterpret_cast<const void *>(model));
  if (vptr == 0) return false;
  if (load<uintptr_t>(reinterpret_cast<const void *>(vptr), kModelGetContainerIdSlot) !=
      g_base + kModelGetContainerIdRva) {
    return false;
  }
  return load<uintptr_t>(reinterpret_cast<const void *>(vptr), kModelGetTypeSlot) ==
         g_base + kModelGetTypeRva;
}

// v9.3: the player inventory screen is the CraftingContainerManagerModel installed at
// [player+0x568] (vptr base+0xe895350, type 0xff). validContainerModel rejects anything
// that is not a ContainerManagerModel; the vtable + type pair keeps foreign crafting-like
// screens (other type) out (fail closed: they are treated as foreign containers).
bool isInventoryModel(uintptr_t model) {
  if (!validContainerModel(model)) return false;
  if (modelVtableRel(model) != kInventoryScreenVtableRel) return false;
  return containerTypeOf(model) == kInventoryScreenType;
}

// Closes the inventory screen ONLY when this mod raised it (g_weOpenedScreen) and the
// inventory model at [player+0x568] is still the one recorded at open time (a foreign
// screen is never closed). Vanilla close routine LocalPlayer vt[0x700] = 0x65424ec:
// drains the queue, releases the model at [player+0x568] and notifies the UI controller
// [player+0x578] through 0xac8bde8 -> 0xac9dc8c, which closes the screen.
bool closeOwnedInventory(void *self, uint64_t now, const char *why) {
  if (!g_weOpenedScreen) {
    LOGI("t=%llu not closing a screen: the mod did not open it (%s)",
         (unsigned long long)now, why);
    return false;
  }
  const uintptr_t owned = g_ownedManager;
  g_weOpenedScreen = false;
  g_ownedManager = 0;
  g_containerTicks = 0;
  g_stepDeadlineMs = 0;
  const uintptr_t manager = containerManagerOf(self);
  if (manager != owned) {
    LOGI("t=%llu not closing a screen: the container model changed since it was opened"
         " (ours=0x%" PRIxPTR " now=0x%" PRIxPTR ", %s)",
         (unsigned long long)now, owned, manager, why);
    return false;
  }
  if (g_closeInventory == nullptr) {
    LOGE("t=%llu close skipped: the close routine is not installed", (unsigned long long)now);
    return false;
  }
  // 0x65424ec ends in 0xac8bde8, which notifies the UI controller at [player+0x578] and
  // takes an assert path when it is missing: never close without the controller.
  if (load<uintptr_t>(self, kPlayerUiController) == 0) {
    LOGE("t=%llu close skipped: the UI controller [player+0x578] is missing",
         (unsigned long long)now);
    return false;
  }
  g_closeInventory(self);
  LOGI("t=%llu closed the inventory screen we opened (%s) via LocalPlayer vt[0x700]",
       (unsigned long long)now, why);
  return true;
}

// v9.4: hides the container screen raise while the mod itself opens the inventory (the
// screen flash). The model is already installed at [player+0x568] by 0xac8bf1c BEFORE
// this call, and the close routine 0x65424ec sends ContainerClosePacket regardless of
// the UI, so swallowing the raise changes nothing for the server. Only an inventory
// model while g_suppressInventoryUi is armed is suppressed: the close path calls this
// with a null model (passes through) and a foreign container that races the window still
// gets its screen.
void showScreenHook(void *controller, void *const *model) {
  if (g_suppressInventoryUi.load(std::memory_order_acquire) && model != nullptr) {
    const uintptr_t shown = load<uintptr_t>(model, 0);
    if (shown != 0 && isInventoryModel(shown)) {
      g_suppressInventoryUi.store(false, std::memory_order_release);
      LOGI("t=%llu container screen raise suppressed (inventory model 0x%" PRIxPTR
           "): the inventory stays hidden",
           (unsigned long long)nowMs(), shown);
      return;
    }
  }
  if (g_showScreenOrig != nullptr) {
    g_showScreenOrig(controller, model);
  }
}

// v9.5 hidden open: the swallow point. While g_hiddenOpen is armed, the main-thread
// ContainerOpen handler 0x6751a7c is not allowed to run for the player-inventory event:
// calling CI->vt[0x638] synchronously creates the CraftingScreenController (ctor
// 0x5924ba0), and the controller ctor creates AND installs the container model - so the
// model cannot be kept without the screen. The model is only the client's readiness
// signal though; the server never sees it (proof: v9.2 sent requests with no screen at
// all and the server answered result=50 - a server-side validation error, so the request
// path itself works model-less; the 50 came from the SERVER having no open container
// because no InteractPacket had been sent). With the swallow the server keeps its open
// container, the windowId (+0x34) is recorded for the close packet, and the tick treats
// g_serverOpenSeq as the readiness signal instead of the model. Every other event passes
// through untouched: a non-inventory windowType is a foreign container (chest, horse...)
// and an event with the accept byte (+0x70) clear is the handler's own reject path,
// which only answers with ContainerClosePacket(-1) and raises no screen either.
void containerOpenHook(void *self, void *blockSource) {
  if (self != nullptr && g_hiddenOpen.load(std::memory_order_acquire)) {
    const uint8_t windowType = load<uint8_t>(self, kOpenWindowTypeOffset);
    const bool accept = load<uint8_t>(self, kOpenWindowAcceptOffset) != 0;
    if (windowType == kInventoryWindowType && accept) {
      g_hiddenWindowId = load<uint8_t>(self, kOpenWindowIdOffset);
      g_hiddenOpen.store(false, std::memory_order_release);
      g_serverOpenSeq.fetch_add(1, std::memory_order_release);
      LOGI("t=%llu hidden open: swallowed the inventory ContainerOpen event"
           " (windowId=0x%02x) - no screen, no model",
           (unsigned long long)nowMs(), g_hiddenWindowId);
      return;
    }
    // A foreign container raced our open: pass its event through (its screen must show)
    // and disarm, so the event cannot be eaten after the attempt is over.
    LOGI("t=%llu hidden open: ContainerOpen event type=0x%02x accept=%d is not the player"
         " inventory - passing it through",
         (unsigned long long)nowMs(), windowType, accept ? 1 : 0);
    g_hiddenOpen.store(false, std::memory_order_release);
  }
  if (g_containerOpenOrig != nullptr) {
    g_containerOpenOrig(self, blockSource);
  }
}

// v9.5 hidden close. The vanilla close 0x65424ec reads the windowId from the container
// model and sends NOTHING when the model is missing - which is exactly the hidden-open
// situation. This replicates the send it performs when the model exists, one to one:
// sendPending (0xaaf80dc = g_drain), the stack ContainerClosePacket ctor 0x8ebcd84 with
// (windowId, ContainerType::NONE, serverInitiated=0), and dispatch through the player's
// event listener [player+0x788] vt[0x18] - the same validated dispatch slot
// refreshVisibleHand uses for the container-changed notification.
bool sendHiddenClose(void *self, uint8_t windowId, uint64_t now, const char *why) {
  if (g_closePacketCtor == nullptr) {
    LOGE("t=%llu hidden close skipped: the close packet ctor is not installed (%s)",
         (unsigned long long)now, why);
    return false;
  }
  void *listener = load<void *>(self, kPlayerEventListener);
  const uintptr_t listenerVtable = heapVtableOf(listener);
  if (listenerVtable == 0) {
    LOGE("t=%llu hidden close skipped: the player event listener is missing (%s)",
         (unsigned long long)now, why);
    return false;
  }
  const EventDispatchFn dispatch =
      load<EventDispatchFn>(reinterpret_cast<const void *>(listenerVtable),
                            kEventListenerDispatchSlot);
  if (dispatch == nullptr || !isExecutable(reinterpret_cast<const void *>(dispatch))) {
    LOGE("t=%llu hidden close skipped: the listener dispatch slot is invalid (%s)",
         (unsigned long long)now, why);
    return false;
  }
  const uintptr_t mgr = load<uintptr_t>(self, kPlayerItemStackNetManager);
  if (mgr != 0 && g_drain != nullptr) {
    g_drain(reinterpret_cast<void *>(mgr));  // sendPending first, exactly like 0x65424ec
  }
  alignas(16) uint8_t packet[kClosePacketSize];
  g_closePacketCtor(packet, windowId, kContainerTypeNone, 0);
  dispatch(listener, packet);
  LOGI("t=%llu hidden container closed (windowId=0x%02x, %s): ContainerClosePacket sent",
       (unsigned long long)now, windowId, why);
  return true;
}

// Game-thread only: ends the hidden attempt bookkeeping (the caller sends the close
// packet first when the server's container is known to be open, and disarms the hook
// when an event may still be in flight).
void clearHiddenOpen(bool disarm) {
  if (disarm) g_hiddenOpen.store(false, std::memory_order_release);
  g_hiddenMode = false;
  g_hiddenOpened = false;
  g_hiddenOpenSeen = g_serverOpenSeq.load(std::memory_order_acquire);
  g_hiddenWindowId = 0;
}

// Validates the ClientInstance pointer from [player+0xc40] against the two vtable slots the
// inventory key handler dereferences first (getLocalPlayer +0x108, sender +0xa48).
// CI is a heap object, so it is validated through its vtable (see heapVtableOf).
bool validClientInstance(uintptr_t ci) {
  if (ci == 0 || g_base == 0) return false;
  const uintptr_t vptr = heapVtableOf(reinterpret_cast<const void *>(ci));
  if (vptr == 0) return false;
  if (load<uintptr_t>(reinterpret_cast<const void *>(vptr), kCiGetLocalPlayerSlot) !=
      g_base + kCiGetLocalPlayerRva) {
    return false;
  }
  if (load<uintptr_t>(reinterpret_cast<const void *>(vptr), kCiSenderGetterSlot) !=
      g_base + kCiSenderGetterRva) {
    return false;
  }
  return true;
}

enum class PlanStatus : uint8_t { Planned, NothingToDo, Unavailable };

// Reads offhand + inventory and runs the pure planner. NothingToDo (offhand already holds a
// totem) and Unavailable (a required object is missing) already set the diagnostic state.
PlanStatus buildPlan(void *self, uint64_t now, bool activation, autototem::Plan *outPlan,
                     uintptr_t *outBegin, const void **outOffhand, uintptr_t *outPlayerInv) {
  const void *offhand = g_getOffhand(self);
  if (offhand == nullptr) return PlanStatus::Unavailable;
  const autototem::SlotView offhandView = classifyStack(offhand, true);
  if (offhandView.kind == autototem::StackKind::Totem) {
    // Nothing to plan - skip the full inventory scan.
    setStateAndLog(activation ? 1 : 0,
                   activation ? "Waiting: the offhand still shows the consumed totem"
                              : "Idle: the offhand already holds a totem");
    return PlanStatus::NothingToDo;
  }

  const uintptr_t playerInv = load<uintptr_t>(self, kPlayerInventory);
  if (playerInv == 0) {
    setStateAndLog(9, "Player inventory is not available yet");
    return PlanStatus::Unavailable;
  }
  const uintptr_t inventory =
      load<uintptr_t>(reinterpret_cast<const void *>(playerInv), kPlayerInventoryContainer);
  if (inventory == 0) {
    setStateAndLog(10, "Inventory container is not available yet");
    return PlanStatus::Unavailable;
  }
  const uintptr_t begin =
      load<uintptr_t>(reinterpret_cast<const void *>(inventory), kInventoryItemsBegin);
  const uintptr_t end =
      load<uintptr_t>(reinterpret_cast<const void *>(inventory), kInventoryItemsEnd);
  if (begin == 0 || end < begin) {
    setStateAndLog(11, "Inventory vector is empty or invalid");
    return PlanStatus::Unavailable;
  }
  const uintptr_t bytes = end - begin;
  if (bytes > autototem::kInventorySlots * kItemStackStride || bytes % kItemStackStride != 0) {
    setStateAndLog(11, "Inventory vector has an unexpected size");
    return PlanStatus::Unavailable;
  }

  autototem::WorldState world{};
  world.offhand = offhandView;
  world.activation = activation;
  const uint32_t selected =
      load<uint32_t>(reinterpret_cast<const void *>(playerInv), kPlayerInventorySelected);
  if (selected < static_cast<uint32_t>(autototem::kHotbarSlots)) {
    world.selected = static_cast<int>(selected);
  }
  if (world.selected >= 0) {
    const void *selStack = g_getSelected(reinterpret_cast<void *>(playerInv));
    if (selStack != nullptr) {
      world.slots[world.selected] = classifyStack(selStack, false);
      // While the offhand is empty, a totem in the selected slot is either stale (it fired
      // from the main hand) or real; remember that it was seen so the core can refill the
      // main hand once the slot settles (see autototem_core.h).
      if (activation && offhandView.kind == autototem::StackKind::Empty &&
          world.slots[world.selected].kind == autototem::StackKind::Totem) {
        g_selectedTotemSeen = true;
      }
    }
  }
  world.selectedWasTotem = g_selectedTotemSeen;
  const size_t count = bytes / kItemStackStride;
  for (size_t i = 0; i < count; ++i) {
    world.slots[i] = classifyStack(reinterpret_cast<const void *>(begin + i * kItemStackStride),
                                   false);
  }
  if (!activation) {
    g_nextIdleScanMs = now + kIdleScanMs;
  }

  *outPlan = autototem::planRefill(world);
  *outBegin = begin;
  *outOffhand = offhand;
  *outPlayerInv = playerInv;
  return PlanStatus::Planned;
}

void tickHook(void *self) {
  if (g_tickOrig != nullptr) {
    g_tickOrig(self);
  }
  if (self == nullptr) return;
  if (!g_enabled.load(std::memory_order_acquire)) {
    // The disable reset runs on the game thread (the JNI setter stays light and atomic).
    // An inventory screen this mod opened is closed first: leaving it open would strand
    // a screen the user never asked for.
    if (g_weOpenedScreen || g_ownedManager != 0) {
      closeOwnedInventory(self, nowMs(), "the module was disabled");
    }
    // v9.5: a hidden attempt leaves no screen to close, but the server's container is
    // still open when the swallow already happened - close it so nothing leaks.
    if (g_hiddenMode && g_hiddenOpened) {
      sendHiddenClose(self, g_hiddenWindowId, nowMs(), "the module was disabled");
    }
    if (g_inFlightId.load(std::memory_order_relaxed) != 0 || g_legacyInFlight ||
        g_activationUntilMs.load(std::memory_order_relaxed) != 0 ||
        g_nextAllowedMs != 0 || g_retryCount != 0 || g_lastLoggedState != -1 ||
        g_phase != RefillPhase::Scan || g_ownedManager != 0 || g_weOpenedScreen ||
        g_attemptActivation || g_suppressInventoryUi.load(std::memory_order_relaxed) ||
        g_hiddenMode || g_hiddenOpened || g_hiddenOpen.load(std::memory_order_relaxed)) {
      resetTransientState();
    }
    // Calibration rings: drop whatever was recorded while the module is off so the next
    // enable starts clean (no replay of stale factory calls or responses).
    g_factRingSeen = g_factRingTotal.load(std::memory_order_acquire);
    g_respRingSeen = g_respRingTotal.load(std::memory_order_acquire);
    g_ownEntrySeen = g_ownEntrySeq.load(std::memory_order_acquire);
    return;
  }
  if (!g_initialized.load(std::memory_order_acquire)) return;
  const uint64_t now = nowMs();

  // 1) 1 Hz diagnostic heartbeat: proves the tick hook runs while no screen is open and
  // shows the state of the tick's own screen gates (0xc40b27c/0xc3d2e94 on player+8;
  // both must return 1 for the gated block with the hand caches and the sendPending
  // drain to run - with no screen open they are 0).
  if (now - g_lastHeartbeatMs >= 1000) {
    g_lastHeartbeatMs = now;
    if (g_screenGate1 != nullptr && g_screenGate2 != nullptr) {
      const int gate1 = g_screenGate1(reinterpret_cast<uint8_t *>(self) + kPlayerGateContext);
      const int gate2 = g_screenGate2(reinterpret_cast<uint8_t *>(self) + kPlayerGateContext);
      LOGI("t=%llu tick alive: screenGates=%d%d (both 1 = the gated tick block runs)",
           (unsigned long long)now, gate1, gate2);
    }
  }

  // 2) Consume the latest response recorded by the response hook (only meaningful while a
  // request of ours is in flight; the AwaitingResponse phase below decides what to do).
  // v9.2 calibration: first print every response entry the server sent since the last tick
  // (including the responses to the user's own drags) and the raw bytes of our entry.
  const uint32_t respTotal = g_respRingTotal.load(std::memory_order_acquire);
  if (respTotal != g_respRingSeen) {
    uint32_t start = g_respRingSeen;
    if (respTotal - start > kRespRingSize) start = respTotal - kRespRingSize;
    for (uint32_t k = start; k < respTotal; ++k) {
      const uint64_t packed =
          g_respRing[k % kRespRingSize].load(std::memory_order_relaxed);
      LOGI("t=%llu response entry seen by the hook: requestId=%d result=%u",
           (unsigned long long)now,
           static_cast<int32_t>(static_cast<uint32_t>(packed >> 8)),
           static_cast<unsigned>(packed & 0xffu));
    }
    g_respRingSeen = respTotal;
  }
  const uint32_t ownSeq = g_ownEntrySeq.load(std::memory_order_acquire);
  if (ownSeq != g_ownEntrySeen) {
    g_ownEntrySeen = ownSeq;
    uint64_t q[6];
    for (int i = 0; i < 6; ++i) q[i] = g_ownEntry[i].load(std::memory_order_relaxed);
    LOGI("t=%llu our response entry raw[0x30]: %016llx %016llx %016llx %016llx %016llx %016llx",
         (unsigned long long)now, (unsigned long long)q[0], (unsigned long long)q[1],
         (unsigned long long)q[2], (unsigned long long)q[3], (unsigned long long)q[4],
         (unsigned long long)q[5]);
  }
  // v9.2 calibration: print every action factory call recorded since the last tick (vanilla
  // UI request building and our own Place, tagged own=1), input SlotInfos and the built action.
  const uint32_t factTotal = g_factRingTotal.load(std::memory_order_acquire);
  if (factTotal != g_factRingSeen) {
    uint32_t start = g_factRingSeen;
    if (factTotal - start > kFactRingSize) start = factTotal - kFactRingSize;
    for (uint32_t k = start; k < factTotal; ++k) {
      uint64_t w[kFactWords];
      const uint32_t slot = k % kFactRingSize;
      for (size_t i = 0; i < kFactWords; ++i) {
        w[i] = g_factRing[slot * kFactWords + i].load(std::memory_order_relaxed);
      }
      const unsigned kind = static_cast<unsigned>(w[0] & 0xffu);
      const unsigned own = static_cast<unsigned>((w[0] >> 8) & 0xffu);
      const char *kindName =
          kind == 0 ? "place" : (kind == 1 ? "take" : (kind == 2 ? "swap" : "unknown"));
      SlotInfo inSrc{}, inDst{}, actSrc{}, actDst{};
      std::memcpy(&inSrc, &w[2], sizeof(SlotInfo));
      std::memcpy(&inDst, &w[7], sizeof(SlotInfo));
      std::memcpy(&actSrc, &w[14], sizeof(SlotInfo));
      std::memcpy(&actDst, &w[19], sizeof(SlotInfo));
      char inSrcText[128], inDstText[128], actSrcText[128], actDstText[128];
      char amountText[16];
      formatSlotInfo(inSrc, inSrcText, sizeof(inSrcText));
      formatSlotInfo(inDst, inDstText, sizeof(inDstText));
      if (w[1] == 0xffffffffffffffffull) {
        std::snprintf(amountText, sizeof(amountText), "n/a");
      } else {
        std::snprintf(amountText, sizeof(amountText), "%d",
                      static_cast<int32_t>(static_cast<uint32_t>(w[1])));
      }
      if (w[12] == 0xffffffffull) {
        LOGI("t=%llu factory call #%u %s own=%u: in[amount=%s src{%s} dst{%s}] -> action=NULL",
             (unsigned long long)now, k, kindName, own, amountText, inSrcText, inDstText);
        continue;
      }
      formatSlotInfo(actSrc, actSrcText, sizeof(actSrcText));
      formatSlotInfo(actDst, actDstText, sizeof(actDstText));
      LOGI("t=%llu factory call #%u %s own=%u: in[amount=%s src{%s} dst{%s}] -> action"
           " 0x%llx type=%u hasSrc=%u hasDst=%u amount=%u src{%s} dst{%s}",
           (unsigned long long)now, k, kindName, own, amountText, inSrcText, inDstText,
           (unsigned long long)w[13], static_cast<unsigned>(w[12] & 0xffu),
           static_cast<unsigned>((w[12] >> 8) & 0xffu),
           static_cast<unsigned>((w[12] >> 16) & 0xffu),
           static_cast<unsigned>((w[12] >> 24) & 0xffu), actSrcText, actDstText);
    }
    g_factRingSeen = factTotal;
  }
  const uint32_t seq = g_hookSeq.load(std::memory_order_acquire);
  bool haveResponse = false;
  int32_t responseResult = 0;
  int32_t responseId = 0;
  if (seq != g_seenSeq.load(std::memory_order_relaxed)) {
    g_seenSeq.store(seq, std::memory_order_relaxed);
    if (g_inFlightId.load(std::memory_order_relaxed) != 0) {
      haveResponse = true;
      responseResult = g_hookResult.load(std::memory_order_relaxed);
      responseId = g_hookRequestId.load(std::memory_order_relaxed);
    }
  }

  const bool activation = activationWindowOpen(now);

  // 3) v8 state machine: open the inventory, settle, send, close.
  if (g_phase == RefillPhase::Opening) {
    // v9.5 hidden mode: there is no model and no screen; the readiness signal is the hook's
    // g_serverOpenSeq bump (the swallowed Container-open event). Any container model that
    // appears anyway is a screen the user (or a race) opened: leave it alone and abandon.
    if (g_hiddenMode) {
      const uintptr_t raced = containerManagerOf(self);
      if (raced != 0) {
        LOGI("t=%llu container model 0x%" PRIxPTR " (vtable=base+0x%lx, cid=0x%02x,"
             " type=0x%02x) appeared during the hidden open - it is not ours; leaving it"
             " alone",
             (unsigned long long)now, raced,
             static_cast<unsigned long>(modelVtableRel(raced)), containerIdOf(raced),
             containerTypeOf(raced));
        clearHiddenOpen(true);  // disarm: a still in-flight event must pass through
        g_containerTicks = 0;
        g_stepDeadlineMs = 0;
        g_phase = RefillPhase::Scan;
        failAttempt(now, "a foreign screen appeared during the hidden open");
        return;
      }
      const uint32_t openedSeq = g_serverOpenSeq.load(std::memory_order_acquire);
      if (openedSeq != g_hiddenOpenSeen) {
        // The hook swallowed the inventory ContainerOpen event: the container is open
        // on the server, and the windowId it recorded is the id the close packet needs.
        const int waitTicks = g_containerTicks;
        g_hiddenOpenSeen = openedSeq;
        g_hiddenOpened = true;
        g_containerTicks = 0;
        g_stepDeadlineMs = now + kStepTimeoutMs;
        g_phase = RefillPhase::ContainerWait;
        LOGI("t=%llu hidden inventory opened: the server confirmed the container after %d"
             " ticks (windowId=0x%02x); no screen was up",
             (unsigned long long)now, waitTicks, g_hiddenWindowId);
        setStateAndLog(kStateSettling, "The hidden inventory is open; settling");
        return;
      }
      if (now > g_stepDeadlineMs) {
        LOGE("t=%llu the server did not confirm the hidden open within %llu ms",
             (unsigned long long)now, (unsigned long long)kStepTimeoutMs);
        clearHiddenOpen(true);  // disarm: a late event must pass through
        g_containerTicks = 0;
        g_stepDeadlineMs = 0;
        g_phase = RefillPhase::Scan;
        failAttempt(now, "the server did not confirm the hidden open");
        return;
      }
      ++g_containerTicks;
      setStateAndLog(kStateOpening, "Waiting for the server to open the hidden inventory");
      return;
    }
    // InteractPacket(action=6) was sent through the inventory key handler. The player
    // inventory screen installs CraftingContainerManagerModel (vptr base+0xe895350, type
    // 0xff, dynamic cid) at [player+0x568] ~70 ms later (v9.2 test log). Wait for that
    // model until the step deadline: any other model is a foreign screen and is left
    // alone; a timeout closes the screen the mod raised (if the model did not appear).
    const uintptr_t manager = containerManagerOf(self);
    if (manager != 0) {
      if (isInventoryModel(manager)) {
        g_ownedManager = manager;
        // the raise hook disarms itself when it swallows the UI raise; this store is a
        // safety net in case the raise never reached it (then the flag must not linger
        // and eat a later user-opened screen)
        g_suppressInventoryUi.store(false, std::memory_order_release);
        g_containerTicks = 0;
        g_stepDeadlineMs = now + kStepTimeoutMs;
        g_phase = RefillPhase::ContainerWait;
        LOGI("t=%llu inventory screen opened by the mod: model 0x%" PRIxPTR
             " (vtable=base+0x%lx, cid=0x%02x, type=0x%02x) appeared after %d ticks",
             (unsigned long long)now, manager,
             static_cast<unsigned long>(modelVtableRel(manager)), containerIdOf(manager),
             containerTypeOf(manager), g_containerTicks);
        setStateAndLog(kStateSettling, "The inventory screen is open; settling");
        return;
      }
      // Any other model is not the player inventory (a race with a mount, a chest or
      // another UI): never touch it, never close it, never send into it.
      LOGI("t=%llu container model 0x%" PRIxPTR " (vtable=base+0x%lx, cid=0x%02x,"
           " type=0x%02x) appeared while opening the inventory; it is not the player"
           " inventory screen - leaving it alone",
           (unsigned long long)now, manager, static_cast<unsigned long>(modelVtableRel(manager)),
           containerIdOf(manager), containerTypeOf(manager));
      g_weOpenedScreen = false;
      g_ownedManager = 0;
      g_suppressInventoryUi.store(false, std::memory_order_release);
      g_stepDeadlineMs = 0;
      g_containerTicks = 0;
      g_phase = RefillPhase::Scan;
      return;
    }
    if (now > g_stepDeadlineMs) {
      LOGE("t=%llu the inventory screen model did not appear within %llu ms after"
           " InteractPacket action 6",
           (unsigned long long)now, (unsigned long long)kStepTimeoutMs);
      g_suppressInventoryUi.store(false, std::memory_order_release);
      closeOwnedInventory(self, now, "the inventory model did not appear");
      g_phase = RefillPhase::Scan;
      failAttempt(now, "the inventory screen did not appear");
      return;
    }
    ++g_containerTicks;
    setStateAndLog(kStateOpening, "Waiting for the opened inventory screen to appear");
    return;
  }

  if (g_phase == RefillPhase::ContainerWait) {
    // v9.5 hidden mode: no model ever exists, so the visible bookkeeping below does not
    // apply. Any model that appears is a screen someone else opened (the user pressed E
    // into our window, a mount/chest race): leave it alone and abandon - the retry in
    // Scan will find the user's screen and use it without closing it.
    if (g_hiddenMode) {
      const uintptr_t raced = containerManagerOf(self);
      if (raced != 0) {
        LOGI("t=%llu container model 0x%" PRIxPTR " (vtable=base+0x%lx, cid=0x%02x,"
             " type=0x%02x) appeared while the hidden inventory was open - not ours;"
             " leaving it alone",
             (unsigned long long)now, raced,
             static_cast<unsigned long>(modelVtableRel(raced)), containerIdOf(raced),
             containerTypeOf(raced));
        clearHiddenOpen(true);
        g_containerTicks = 0;
        g_stepDeadlineMs = 0;
        g_phase = RefillPhase::Scan;
        failAttempt(now, "a foreign screen appeared during the hidden transfer");
        return;
      }
      if (now > g_stepDeadlineMs) {
        LOGE("t=%llu the hidden inventory was not usable within %llu ms",
             (unsigned long long)now, (unsigned long long)kStepTimeoutMs);
        sendHiddenClose(self, g_hiddenWindowId, now, "the hidden container wait timed out");
        clearHiddenOpen(false);
        g_containerTicks = 0;
        g_stepDeadlineMs = 0;
        g_phase = RefillPhase::Scan;
        failAttempt(now, "the hidden inventory was not usable");
        return;
      }
      if (g_containerTicks < kContainerSettleTicks) {
        ++g_containerTicks;
        setStateAndLog(kStateSettling, "Waiting for the hidden inventory to settle");
        return;
      }
      if (now < g_nextAllowedMs) {
        setStateAndLog(8, "Cooldown between requests");
        return;
      }

      autototem::Plan plan{};
      uintptr_t begin = 0;
      const void *offhand = nullptr;
      uintptr_t playerInv = 0;
      const PlanStatus status =
          buildPlan(self, now, activation, &plan, &begin, &offhand, &playerInv);
      if (status == PlanStatus::Unavailable) return;  // transient: retried next tick
      if (status == PlanStatus::NothingToDo) {
        setStateAndLog(0, "Idle: the offhand already holds a totem");
        sendHiddenClose(self, g_hiddenWindowId, now, "the offhand is refilled");
        clearHiddenOpen(false);
        g_phase = RefillPhase::Scan;
        succeed(now);
        return;
      }
      if (plan.decision == autototem::Decision::Wait) {
        setStateAndLog(1, plan.reason);
        return;  // re-planned next tick, bounded by the step deadline
      }
      if (plan.decision == autototem::Decision::None) {
        setStateAndLog(0, plan.reason);
        sendHiddenClose(self, g_hiddenWindowId, now, "nothing left to move");
        clearHiddenOpen(false);
        g_phase = RefillPhase::Scan;
        succeed(now);
        return;
      }

      LOGI("t=%llu hidden inventory ready (windowId=0x%02x, settleTicks=%d): sending the"
           " Place request without a screen",
           (unsigned long long)now, g_hiddenWindowId, g_containerTicks);
      const SendOutcome outcome = sendRequest(self, now, plan, begin, offhand, playerInv);
      if (outcome == SendOutcome::Sent) {
        g_phase = RefillPhase::AwaitingResponse;
        g_stepDeadlineMs = now + kStepTimeoutMs;
        return;
      }
      if (outcome == SendOutcome::Busy) {
        // The manager is not ready to send yet (flag +8 / queue): retry until the deadline.
        g_nextAllowedMs = now + kRetryDelayMs;
        return;
      }
      // Failed: sendRequest already counted the attempt (failAttempt). Close the hidden
      // container so the retry starts clean; it reopens on its own.
      sendHiddenClose(self, g_hiddenWindowId, now, "the place request could not be built");
      clearHiddenOpen(false);
      g_phase = RefillPhase::Scan;
      return;
    }
    // The inventory screen is up: its model is CraftingContainerManagerModel (vptr
    // base+0xe895350, type 0xff). Settle kContainerSettleTicks, re-plan, then send the
    // Place request. A Busy send is retried until the step deadline. A different model
    // (chest/menu race) is a foreign container screen: abandon without closing it.
    // Losing the model means the screen was closed under us.
    const uintptr_t manager = containerManagerOf(self);
    if (manager == 0) {
      const bool ours = g_weOpenedScreen;
      LOGI("t=%llu the inventory screen closed before the request was built (ours=%d)",
           (unsigned long long)now, ours ? 1 : 0);
      g_weOpenedScreen = false;
      g_ownedManager = 0;
      g_containerTicks = 0;
      g_stepDeadlineMs = 0;
      g_phase = RefillPhase::Scan;
      if (ours) failAttempt(now, "the inventory screen closed before the request");
      return;
    }
    if (!isInventoryModel(manager)) {
      LOGI("t=%llu container model 0x%" PRIxPTR " (vtable=base+0x%lx, cid=0x%02x,"
           " type=0x%02x) appeared while the inventory was open - not ours; back to scan",
           (unsigned long long)now, manager, static_cast<unsigned long>(modelVtableRel(manager)),
           containerIdOf(manager), containerTypeOf(manager));
      g_weOpenedScreen = false;
      g_ownedManager = 0;
      g_containerTicks = 0;
      g_stepDeadlineMs = 0;
      g_phase = RefillPhase::Scan;
      return;
    }
    if (g_weOpenedScreen) g_ownedManager = manager;  // follow the model while it is ours
    if (now > g_stepDeadlineMs) {
      LOGE("t=%llu the opened inventory was not usable within %llu ms",
           (unsigned long long)now, (unsigned long long)kStepTimeoutMs);
      closeOwnedInventory(self, now, "the container wait timed out");
      g_phase = RefillPhase::Scan;
      failAttempt(now, "the opened inventory was not usable");
      return;
    }
    if (g_containerTicks < kContainerSettleTicks) {
      ++g_containerTicks;
      setStateAndLog(kStateSettling,
                     "Waiting for the opened inventory container to settle");
      return;
    }
    if (now < g_nextAllowedMs) {
      setStateAndLog(8, "Cooldown between requests");
      return;
    }

    autototem::Plan plan{};
    uintptr_t begin = 0;
    const void *offhand = nullptr;
    uintptr_t playerInv = 0;
    const PlanStatus status =
        buildPlan(self, now, activation, &plan, &begin, &offhand, &playerInv);
    if (status == PlanStatus::Unavailable) return;  // transient: retried next tick
    if (status == PlanStatus::NothingToDo) {
      // The offhand already holds a totem again: done, close our screen.
      setStateAndLog(0, "Idle: the offhand already holds a totem");
      closeOwnedInventory(self, now, "the offhand is refilled");
      g_phase = RefillPhase::Scan;
      succeed(now);
      return;
    }
    if (plan.decision == autototem::Decision::Wait) {
      setStateAndLog(1, plan.reason);
      return;  // re-planned next tick, bounded by the step deadline
    }
    if (plan.decision == autototem::Decision::None) {
      setStateAndLog(0, plan.reason);
      closeOwnedInventory(self, now, "nothing left to move");
      g_phase = RefillPhase::Scan;
      succeed(now);
      return;
    }

    LOGI("t=%llu inventory ready (manager=0x%" PRIxPTR ", vtable=base+0x%lx, cid=0x%02x,"
         " type=0x%02x, ours=%d, settleTicks=%d): sending the Place request",
         (unsigned long long)now, manager, static_cast<unsigned long>(modelVtableRel(manager)),
         containerIdOf(manager), containerTypeOf(manager), g_weOpenedScreen ? 1 : 0,
         g_containerTicks);
    const SendOutcome outcome = sendRequest(self, now, plan, begin, offhand, playerInv);
    if (outcome == SendOutcome::Sent) {
      g_phase = RefillPhase::AwaitingResponse;
      g_stepDeadlineMs = now + kStepTimeoutMs;
      return;
    }
    if (outcome == SendOutcome::Busy) {
      // The manager is not ready to send yet (flag +8 / queue): retry until the deadline.
      g_nextAllowedMs = now + kRetryDelayMs;
      return;
    }
    // Failed: sendRequest already counted the attempt (failAttempt). Close our screen so
    // the retry starts clean; it reopens on its own.
    closeOwnedInventory(self, now, "the place request could not be built");
    g_phase = RefillPhase::Scan;
    return;
  }

  if (g_phase == RefillPhase::AwaitingResponse) {
    // v9.6 legacy Normal transaction: there is no ItemStackResponse / g_inFlightId. The server
    // either updates the offhand slot itself (legacy ContainerSetSlot) or, like the vanilla
    // legacy client, the client predicts the move locally (applyMirror). Wait
    // kLegacyPredictTicks for a server update, then mirror locally; afterwards watch the
    // offhand: if the server rolls it back (rejection correction) the attempt fails and is
    // retried; if it holds the totem until the step deadline the transfer succeeded.
    if (g_legacyInFlight) {
      const void *offNow = g_getOffhand != nullptr ? g_getOffhand(self) : nullptr;
      const autototem::StackKind offKind =
          offNow != nullptr ? classifyStack(offNow, false).kind : autototem::StackKind::Empty;
      if (!g_legacyMirrored) {
        if (offKind == autototem::StackKind::Totem) {
          LOGI("t=%llu legacy transfer confirmed by the offhand slot update",
               (unsigned long long)now);
          applyMirror(self);  // destination already applied -> clears the source + refreshes hand
          refreshVisibleHand(self);
          g_legacyInFlight = false;
          if (g_hiddenMode) {
            sendHiddenClose(self, g_hiddenWindowId, now, "the legacy transfer is complete");
            clearHiddenOpen(false);
          } else {
            closeOwnedInventory(self, now, "the legacy transfer is complete");
          }
          succeed(now);
          g_phase = RefillPhase::Scan;
          return;
        }
        if (g_legacyWaitTicks < kLegacyPredictTicks && now <= g_stepDeadlineMs) {
          ++g_legacyWaitTicks;
          setStateAndLog(2, "Waiting for the server slot update (legacy transaction)");
          return;
        }
        LOGI("t=%llu no server slot update after %d ticks: applying the local legacy mirror",
             (unsigned long long)now, g_legacyWaitTicks);
        applyMirror(self);
        refreshVisibleHand(self);
        g_legacyMirrored = true;
        const void *after = g_getOffhand != nullptr ? g_getOffhand(self) : nullptr;
        const autototem::StackKind afterKind =
            after != nullptr ? classifyStack(after, false).kind : autototem::StackKind::Empty;
        LOGI("t=%llu legacy mirror result: offhand kind=%u", (unsigned long long)now,
             static_cast<unsigned>(afterKind));
        if (afterKind != autototem::StackKind::Totem) {
          LOGE("t=%llu the legacy local mirror did not fill the offhand",
               (unsigned long long)now);
          if (g_hiddenMode) {
            sendHiddenClose(self, g_hiddenWindowId, now, "the legacy mirror failed");
            clearHiddenOpen(false);
          } else {
            closeOwnedInventory(self, now, "the legacy mirror failed");
          }
          failAttempt(now, "the legacy local mirror did not fill the offhand");
          g_phase = RefillPhase::Scan;
          return;
        }
        return;  // watch the slot until the step deadline / a server rollback
      }
      if (offKind != autototem::StackKind::Totem) {
        LOGE("t=%llu the server rolled the legacy transfer back (offhand kind=%u)",
             (unsigned long long)now, static_cast<unsigned>(offKind));
        if (g_hiddenMode) {
          sendHiddenClose(self, g_hiddenWindowId, now, "the server rolled the legacy transfer back");
          clearHiddenOpen(false);
        } else {
          closeOwnedInventory(self, now, "the server rolled the legacy transfer back");
        }
        failAttempt(now, "the server rolled the legacy transfer back");
        g_phase = RefillPhase::Scan;
        return;
      }
      if (now > g_stepDeadlineMs) {
        LOGI("t=%llu legacy transfer accepted (offhand holds a totem for the whole window)",
             (unsigned long long)now);
        refreshVisibleHand(self);
        g_legacyInFlight = false;
        if (g_hiddenMode) {
          sendHiddenClose(self, g_hiddenWindowId, now, "the legacy transfer is complete");
          clearHiddenOpen(false);
        } else {
          closeOwnedInventory(self, now, "the legacy transfer is complete");
        }
        succeed(now);
        g_phase = RefillPhase::Scan;
        return;
      }
      setStateAndLog(2, "Waiting to confirm the legacy transaction");
      return;
    }
    const int32_t inFlight = g_inFlightId.load(std::memory_order_relaxed);
    if (inFlight == 0) {
      // Defensive: the request id was cleared outside this phase.
      g_phase = RefillPhase::Scan;
      return;
    }
    // v9.5 hidden mode: no model exists, by design. A model that appears now is a screen
    // the user opened (their own window id); the request is already on the wire, so it is
    // only logged - the finish below closes OUR window id and never touches the screen.
    if (g_hiddenMode) {
      const uintptr_t raced = containerManagerOf(self);
      if (raced != 0) {
        LOGI("t=%llu container model 0x%" PRIxPTR " (vtable=base+0x%lx, cid=0x%02x,"
             " type=0x%02x) appeared while the hidden request was in flight - leaving it"
             " alone; our close targets windowId=0x%02x only",
             (unsigned long long)now, raced,
             static_cast<unsigned long>(modelVtableRel(raced)), containerIdOf(raced),
             containerTypeOf(raced), g_hiddenWindowId);
      }
      if (haveResponse) {
        if (responseResult == 0) {
          LOGI("t=%llu Response for request #%d: OK (hidden)", (unsigned long long)now,
               responseId);
          applyMirror(self);
          // No screen means no gated tick block: refreshVisibleHand does the hand update
          // on the countdown ticks below (proven standalone by the v9.1/v9.2 tests).
          g_closeTicks = kCloseDelayTicks;
          g_stepDeadlineMs = now + kStepTimeoutMs;
          return;
        }
        LOGE("t=%llu Response for request #%d: ERROR result=%d (hidden)",
             (unsigned long long)now, responseId, responseResult);
        // Sticky fallback: the server did not accept the screen-less request, so every
        // later attempt uses the proven visible path (v9.4) again.
        g_hiddenFallback = true;
        LOGE("t=%llu the server rejected the hidden transfer; the visible path is used"
             " from now on",
             (unsigned long long)now);
        sendHiddenClose(self, g_hiddenWindowId, now, "the server rejected the hidden request");
        clearHiddenOpen(false);
        failAttempt(now, "the server rejected the hidden request");
        g_phase = RefillPhase::Scan;
        return;
      }
      if (g_closeTicks > 0) {
        // Same hand-off as the visible path, but without a screen the refresh is all
        // ours: applyMirror already ran, refreshVisibleHand keeps the rendered hand in
        // sync until the close.
        refreshVisibleHand(self);
        g_closeTicks--;
        if (g_closeTicks == 0) {
          sendHiddenClose(self, g_hiddenWindowId, now, "the transfer is complete");
          clearHiddenOpen(false);
          succeed(now);
          g_phase = RefillPhase::Scan;
        } else {
          setStateAndLog(kStateHandoff, "Transfer accepted; updating the hand");
        }
        return;
      }
      // No screen is open, so the game's own tick never drains the outgoing queue: the
      // manual drain (v6 fallback) is the primary path in hidden mode. Headless send was
      // proven by the v9.2 round trip (the server answered a model-less request).
      const uintptr_t pendingMgr = load<uintptr_t>(self, kPlayerItemStackNetManager);
      if (pendingMgr != 0 &&
          load<uintptr_t>(reinterpret_cast<const void *>(pendingMgr), kMgrQueue) != 0) {
        g_drainWaitTicks++;
        if (g_drainWaitTicks >= kDrainGraceTicks) {
          if (g_drain != nullptr) {
            g_drain(reinterpret_cast<void *>(pendingMgr));
            if (g_drainWaitTicks == kDrainGraceTicks) {
              LOGI("t=%llu request #%d still queued after %d ticks: drained manually",
                   (unsigned long long)now, inFlight, kDrainGraceTicks);
            }
          }
        } else {
          setStateAndLog(kStateQueued, "Request queued; waiting for the manual drain");
        }
      }
      if (now > g_stepDeadlineMs) {
        LOGE("t=%llu no ItemStackResponse for request #%d within %llu ms (hidden)",
             (unsigned long long)now, inFlight, (unsigned long long)kStepTimeoutMs);
        sendHiddenClose(self, g_hiddenWindowId, now, "the response timed out");
        clearHiddenOpen(false);
        failAttempt(now, "no ItemStackResponse before the timeout");
        g_phase = RefillPhase::Scan;
        return;
      }
      setStateAndLog(2, "Waiting for the ItemStackResponse (hidden)");
      return;
    }
    const uintptr_t manager = containerManagerOf(self);
    if (manager == 0) {
      if (g_weOpenedScreen || g_ownedManager != 0) {
        LOGI("t=%llu the inventory screen closed while the request was in flight (ours=%d)",
             (unsigned long long)now, g_weOpenedScreen ? 1 : 0);
        g_weOpenedScreen = false;
        g_ownedManager = 0;
      }
    } else if (!isInventoryModel(manager)) {
      LOGI("t=%llu container model 0x%" PRIxPTR " (vtable=base+0x%lx, cid=0x%02x,"
           " type=0x%02x) appeared while the request was in flight - not ours",
           (unsigned long long)now, manager, static_cast<unsigned long>(modelVtableRel(manager)),
           containerIdOf(manager), containerTypeOf(manager));
      g_weOpenedScreen = false;
      g_ownedManager = 0;
    } else if (g_weOpenedScreen) {
      g_ownedManager = manager;  // the inventory model is the expected screen
    }
    if (haveResponse) {
      if (responseResult == 0) {
        LOGI("t=%llu Response for request #%d: OK", (unsigned long long)now, responseId);
        applyMirror(self);
        // v5 port: do not close the screen instantly. While the inventory screen is up,
        // the game's own tick block (behind the screen gates) refreshes the visible-hand
        // cache from the offhand slot and fires the render notification - that is exactly
        // how the totem appeared in the hand in the working v5 tests. Keep the screen open
        // kCloseDelayTicks more ticks so that block runs, then close.
        g_closeTicks = kCloseDelayTicks;
        g_stepDeadlineMs = now + kStepTimeoutMs;
        return;
      } else {
        LOGE("t=%llu Response for request #%d: ERROR result=%d", (unsigned long long)now,
             responseId, responseResult);
        closeOwnedInventory(self, now, "the server rejected the request");
        failAttempt(now, "the server rejected the request");
        g_phase = RefillPhase::Scan;
      }
      return;
    }
    // The transfer succeeded; count down the close delay. The gated tick gets
    // kCloseDelayTicks ticks to update the visible hand itself while the screen is
    // still open (the v5 render path), then the mod closes the screen it raised.
    if (g_closeTicks > 0) {
      // v9.1: self-heal the visible hand on every countdown tick - if the offhand holds
      // a totem, make the hand render it even when the tick's own gated block did not run
      // for the mod-raised screen (refreshVisibleHand only acts on a totem in the offhand,
      // and never touches a hand holding something else).
      refreshVisibleHand(self);
      g_closeTicks--;
      if (g_closeTicks == 0) {
        closeOwnedInventory(self, now, "the transfer is complete");
        succeed(now);
        g_phase = RefillPhase::Scan;
      } else {
        setStateAndLog(kStateHandoff, "Transfer accepted; the tick is updating the hand");
      }
      return;
    }
    // v5 port: watch the outgoing queue (mgr+0x68). The gated tick drains it while the
    // screen is open; if it has not happened after kDrainGraceTicks ticks, drain it
    // manually (the v6 fallback) - logged, so the next in-game test shows whether the
    // game's own drain ran.
    const uintptr_t pendingMgr = load<uintptr_t>(self, kPlayerItemStackNetManager);
    if (pendingMgr != 0 &&
        load<uintptr_t>(reinterpret_cast<const void *>(pendingMgr), kMgrQueue) != 0) {
      g_drainWaitTicks++;
      if (g_drainWaitTicks >= kDrainGraceTicks) {
        if (g_drain != nullptr) {
          g_drain(reinterpret_cast<void *>(pendingMgr));
          if (g_drainWaitTicks == kDrainGraceTicks) {
            LOGI("t=%llu request #%d still queued after %d ticks: drained manually",
                 (unsigned long long)now, inFlight, kDrainGraceTicks);
          }
        }
      } else {
        setStateAndLog(kStateQueued, "Request queued; waiting for the tick to drain it");
      }
    }
    if (now > g_stepDeadlineMs) {
      LOGE("t=%llu no ItemStackResponse for request #%d within %llu ms",
           (unsigned long long)now, inFlight, (unsigned long long)kStepTimeoutMs);
      closeOwnedInventory(self, now, "the response timed out");
      failAttempt(now, "no ItemStackResponse before the timeout");
      g_phase = RefillPhase::Scan;
      return;
    }
    setStateAndLog(2, "Waiting for the ItemStackResponse");
    return;
  }

  // 4) Scan phase: quiet-period retry reset and cooldowns.
  if (g_retryCount > 0 && now - g_lastFailMs > kRetryResetMs) g_retryCount = 0;
  if (!activation && g_inFlightId.load(std::memory_order_relaxed) == 0 &&
      g_retryCount == 0 && (g_attemptActivation || g_selectedTotemSeen)) {
    // No attempt in progress (the machine is idle in Scan) and the activation window is
    // closed: drop the stale hand-tracking so the next activation plans cleanly.
    g_attemptActivation = false;
    g_selectedTotemSeen = false;
  }
  if (now < g_nextAllowedMs) {
    setStateAndLog(8, "Cooldown between requests");
    return;
  }
  if (!activation && now < g_nextIdleScanMs) return;

  // 5) Plan inside the scan phase.
  autototem::Plan plan{};
  uintptr_t begin = 0;
  const void *offhand = nullptr;
  uintptr_t playerInv = 0;
  const PlanStatus status =
      buildPlan(self, now, activation, &plan, &begin, &offhand, &playerInv);
  if (status != PlanStatus::Planned) return;
  if (plan.decision == autototem::Decision::Wait) {
    setStateAndLog(1, plan.reason);
    return;
  }
  if (plan.decision == autototem::Decision::None) {
    setStateAndLog(0, plan.reason);
    return;
  }

  // 6) A Place plan: reach the inventory screen. v9.2 proved that a Place request sent
  // without an open inventory screen is rejected with result=50 (FailedToValidateDstSlot):
  // the request only goes out while the inventory model is installed at [player+0x568].
  const uintptr_t manager = containerManagerOf(self);
  if (manager != 0) {
    if (!validContainerModel(manager)) {
      LOGE("t=%llu container manager 0x%" PRIxPTR " failed the vtable check",
           (unsigned long long)now, manager);
      return;
    }
    if (isInventoryModel(manager)) {
      // The player inventory screen is already open (the user's own screen): use it as
      // is and never open or close it (g_weOpenedScreen stays false, so closeOwnedInventory
      // leaves it alone). Settle, re-plan and send from ContainerWait.
      g_weOpenedScreen = false;
      g_ownedManager = 0;
      g_containerTicks = 0;
      g_stepDeadlineMs = now + kStepTimeoutMs;
      g_phase = RefillPhase::ContainerWait;
      LOGI("t=%llu player inventory screen already open (manager=0x%" PRIxPTR
           ", vtable=base+0x%lx, cid=0x%02x, type=0x%02x): using it without opening or"
           " closing it",
           (unsigned long long)now, manager, static_cast<unsigned long>(modelVtableRel(manager)),
           containerIdOf(manager), containerTypeOf(manager));
      setStateAndLog(kStateSettling, "The player inventory screen is open; settling");
      return;
    }
    // A chest/furnace/menu or other non-inventory model is open: never send into it and
    // never close it. The idle scan re-checks every kIdleScanMs; when it closes, the
    // refill proceeds (the activation window may have expired by then - accepted).
    LOGI("t=%llu container screen open (manager=0x%" PRIxPTR ", vtable=base+0x%lx,"
         " cid=0x%02x, type=0x%02x%s): waiting",
         (unsigned long long)now, manager, static_cast<unsigned long>(modelVtableRel(manager)),
         containerIdOf(manager), containerTypeOf(manager),
         containerTypeOf(manager) == kInventoryContainerType ? ", hud model" : "");
    setStateAndLog(kStateForeign,
                   "A container screen other than the player inventory is open; waiting");
    return;
  }

  // No screen: open the inventory the same way the inventory key does.
  // 0x5ef60ac(CI, 0) validates CI vt[0x108] (local player), CI vt[0x5c0] and
  // 0xac90450(player) itself, then sends InteractPacket(action=6, runtimeId) through
  // CI vt[0xa48] (sender) and raises the inventory screen. The inventory model appears
  // at [player+0x568] ~70 ms later; Opening waits for it.
  const uintptr_t ci = load<uintptr_t>(self, kPlayerClientInstance);
  if (g_openInventory == nullptr || !validClientInstance(ci)) {
    setStateAndLog(kStateNoClient,
                   "ClientInstance is unavailable; cannot open the inventory");
    g_nextIdleScanMs = now + kRetryDelayMs;
    return;
  }
  g_attemptActivation = activation;
  g_ownedManager = 0;
  g_containerTicks = 0;
  g_stepDeadlineMs = now + kStepTimeoutMs;
  g_phase = RefillPhase::Opening;
  // v9.5 hidden mode (default): the container-open hook swallows the inventory
  // ContainerOpen event, so neither a screen nor a container model ever appears - no
  // flash at all. The visible v9.4 path (screen raised, raise-notify suppressed) is the
  // fallback after a server rejection and when the hooks are unexpectedly missing.
  g_hiddenMode = !g_hiddenFallback && g_containerOpenOrig != nullptr &&
                 g_closePacketCtor != nullptr;
  g_hiddenOpened = false;
  g_hiddenOpenSeen = g_serverOpenSeq.load(std::memory_order_acquire);
  if (g_hiddenMode) {
    g_weOpenedScreen = false;
    g_hiddenOpen.store(true, std::memory_order_release);
    LOGI("t=%llu open (hidden): sending InteractPacket action 6 through the inventory key"
         " handler (ci=0x%" PRIxPTR ", player=0x%" PRIxPTR
         "): the container screen will be swallowed",
         (unsigned long long)now, ci, reinterpret_cast<uintptr_t>(self));
  } else {
    g_weOpenedScreen = true;
    // v9.4: swallow the UI raise that follows the ContainerOpenPacket, so the inventory
    // never becomes visible (the model still installs; the server sees the same packets).
    g_suppressInventoryUi.store(true, std::memory_order_release);
    LOGI("t=%llu open (visible, fallback): sending InteractPacket action 6 through the"
         " inventory key handler (ci=0x%" PRIxPTR ", player=0x%" PRIxPTR ", screen hidden)",
         (unsigned long long)now, ci, reinterpret_cast<uintptr_t>(self));
  }
  g_openInventory(reinterpret_cast<void *>(ci), 0);
  setStateAndLog(kStateOpening, g_hiddenMode
                                    ? "Waiting for the server to open the hidden inventory"
                                    : "Waiting for the opened inventory screen to settle");
  return;
}

void actorEventHook(void *self, int eventId, int data) {
  if (g_actorEventOrig != nullptr) {
    g_actorEventOrig(self, eventId, data);
  }
  if (self == nullptr || !g_enabled.load(std::memory_order_acquire)) return;
  if ((eventId & 0xff) != kActorEventTotem) return;

  g_activationUntilMs.store(nowMs() + kPendingWindowMs, std::memory_order_relaxed);
  g_retryCount = 0;
  g_lastLoggedState = -1;
  g_selectedTotemSeen = false;
  LOGI("t=%llu Totem activation (ActorEvent 0x41, data=%d) -> refill window %llu ms",
       (unsigned long long)nowMs(), data,
       static_cast<unsigned long long>(kPendingWindowMs));
}

// Records the result for our in-flight request id. Bounded reads + atomic stores only;
// the game thread consumes the record on its next tick.
void captureResponses(uintptr_t vec) {
  const int32_t want = g_inFlightId.load(std::memory_order_acquire);
  uintptr_t begin = 0;
  uintptr_t end = 0;
  std::memcpy(&begin, reinterpret_cast<const void *>(vec), sizeof(begin));
  std::memcpy(&end, reinterpret_cast<const void *>(vec + 8), sizeof(end));
  if (end <= begin) return;
  const uintptr_t bytes = end - begin;
  if (bytes % kResponseStride != 0) return;
  const size_t count = bytes / kResponseStride;
  if (count == 0 || count > kMaxResponses) return;
  for (size_t i = 0; i < count; ++i) {
    const uintptr_t element = begin + i * kResponseStride;
    int32_t id = 0;
    std::memcpy(&id, reinterpret_cast<const void *>(element + kResponseRequestIdOffset),
                sizeof(id));
    uint8_t result = 0;
    std::memcpy(&result,
                reinterpret_cast<const void *>(element + kResponseResultOffset),
                sizeof(result));
    // v9.2: publish every entry (even other requests') for the game-thread calibration log.
    const uint64_t packed = (static_cast<uint64_t>(static_cast<uint32_t>(id)) << 8) |
                            static_cast<uint64_t>(result);
    const uint32_t slot = g_respRingTotal.load(std::memory_order_relaxed) % kRespRingSize;
    g_respRing[slot].store(packed, std::memory_order_relaxed);
    g_respRingTotal.fetch_add(1, std::memory_order_release);
    if (want == 0 || id != want) continue;
    for (size_t k = 0; k < 6; ++k) {
      uint64_t q = 0;
      std::memcpy(&q, reinterpret_cast<const void *>(element + k * 8), sizeof(q));
      g_ownEntry[k].store(q, std::memory_order_relaxed);
    }
    g_ownEntrySeq.fetch_add(1, std::memory_order_release);
    g_hookRequestId.store(id, std::memory_order_relaxed);
    g_hookResult.store(result, std::memory_order_relaxed);
    g_hookSeq.fetch_add(1, std::memory_order_release);
  }
}

void responseHook(void *mgr, void *responses) {
  if (responses != nullptr && g_initialized.load(std::memory_order_acquire)) {
    captureResponses(reinterpret_cast<uintptr_t>(responses));
  }
  if (g_responseOrig != nullptr) {
    g_responseOrig(mgr, responses);
  }
}

static std::mutex g_initMutex;

bool installHooks() {
  std::lock_guard<std::mutex> lock(g_initMutex);
  if (g_initialized.load(std::memory_order_acquire)) return true;
  if (g_installAttempted.load(std::memory_order_acquire)) {
    LOGE("AutoTotem hook installation was already attempted and did not complete");
    return false;
  }

  // Image base anchor: LocalPlayer::handleActorEvent is not hooked by any
  // module, so its entry bytes stay pristine. LocalPlayer::tick is also the
  // Auto Clicker's driver (a GlossHook chain hook rewrites the function entry,
  // never the vtable slot), so tick is verified through the vtable data
  // instead: slot 25 must resolve to base + kTickRva.
  const uintptr_t eventTarget = pl::memory::resolveVtableFunction(
      kLocalPlayerTypeName, kActorEventVtableSlot, "libminecraftpe.so");
  if (eventTarget == 0 || !isExecutable(reinterpret_cast<const void *>(eventTarget))) {
    LOGE("Failed to resolve LocalPlayer::handleActorEvent: 0x%" PRIxPTR, eventTarget);
    return false;
  }
  if (!matchesEntry(eventTarget, kActorEventEntry, sizeof(kActorEventEntry)) ||
      eventTarget < kActorEventRva) {
    LOGE("LocalPlayer::handleActorEvent slot %zu at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         kActorEventVtableSlot, eventTarget);
    return false;
  }
  const uintptr_t base = eventTarget - kActorEventRva;

  const uintptr_t tickTarget = pl::memory::resolveVtableFunction(
      kLocalPlayerTypeName, kTickVtableSlot, "libminecraftpe.so");
  if (tickTarget == 0 || !isExecutable(reinterpret_cast<const void *>(tickTarget)) ||
      tickTarget != base + kTickRva) {
    LOGE("LocalPlayer::tick slot %zu at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         kTickVtableSlot, tickTarget);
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

  const uintptr_t responseAddr = verifyHelper(
      kResponseHandlerRva, kResponseHandlerEntry, sizeof(kResponseHandlerEntry),
      "handleItemStackResponse");
  const uintptr_t getOffhandAddr = verifyHelper(
      kGetOffhandRva, kGetOffhandEntry, sizeof(kGetOffhandEntry), "getOffhand");
  const uintptr_t getSelectedAddr = verifyHelper(
      kGetSelectedRva, kGetSelectedEntry, sizeof(kGetSelectedEntry), "getSelected");
  const uintptr_t isItemAddr =
      verifyHelper(kIsItemRva, kIsItemEntry, sizeof(kIsItemEntry), "isItem");
  const uintptr_t placeFactoryAddr = verifyHelper(
      kPlaceFactoryRva, kPlaceFactoryEntry, sizeof(kPlaceFactoryEntry), "place factory");
  const uintptr_t takeFactoryAddr = verifyHelper(
      kTakeFactoryRva, kTakeFactoryEntry, sizeof(kTakeFactoryEntry), "take factory");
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
  const uintptr_t setItemAddr = verifyHelper(
      kSetItemThunkRva, kSetItemEntry, sizeof(kSetItemEntry), "Inventory setItem");
  const uintptr_t setOffhandAddr = verifyHelper(
      kSetOffhandRva, kSetOffhandEntry, sizeof(kSetOffhandEntry), "Player offhand setter");
  const uintptr_t stackAssignAddr = verifyHelper(
      kStackAssignRva, kStackAssignEntry, sizeof(kStackAssignEntry), "ItemStack assign");
  const uintptr_t eventCtxGetterAddr = verifyHelper(
      kEventCtxGetterRva, kEventCtxGetterEntry, sizeof(kEventCtxGetterEntry),
      "event ctx getter");
  const uintptr_t eventCtorAddr = verifyHelper(
      kEventCtorRva, kEventCtorEntry, sizeof(kEventCtorEntry), "event ctor");
  const uintptr_t drainAddr =
      verifyHelper(kDrainRva, kDrainEntry, sizeof(kDrainEntry), "sendPending drain");
  const uintptr_t gate1Addr = verifyHelper(
      kScreenGate1Rva, kScreenGate1Entry, sizeof(kScreenGate1Entry), "screen gate 1");
  const uintptr_t gate2Addr = verifyHelper(
      kScreenGate2Rva, kScreenGate2Entry, sizeof(kScreenGate2Entry), "screen gate 2");
  const uintptr_t openInventoryAddr = verifyHelper(
      kOpenInventoryRva, kOpenInventoryEntry, sizeof(kOpenInventoryEntry),
      "inventory open handler");
  const uintptr_t closeInventoryAddr = verifyHelper(
      kCloseInventoryRva, kCloseInventoryEntry, sizeof(kCloseInventoryEntry),
      "container close");
  const uintptr_t showScreenAddr = verifyHelper(
      kShowScreenRva, kShowScreenEntry, sizeof(kShowScreenEntry),
      "container screen raise");
  const uintptr_t containerOpenAddr = verifyHelper(
      kContainerOpenHandlerRva, kContainerOpenHandlerEntry,
      sizeof(kContainerOpenHandlerEntry), "container open handler");
  const uintptr_t closePacketCtorAddr = verifyHelper(
      kClosePacketCtorRva, kClosePacketCtorEntry, sizeof(kClosePacketCtorEntry),
      "close packet ctor");
  const uintptr_t legacyAddAddr = verifyHelper(
      kLegacyAddActionRva, kLegacyAddActionEntry, sizeof(kLegacyAddActionEntry),
      "legacy addAction");
  const uintptr_t legacyFlushAddr = verifyHelper(
      kLegacyFlushRva, kLegacyFlushEntry, sizeof(kLegacyFlushEntry), "legacy flush");
  const uintptr_t invActionDtorAddr = verifyHelper(
      kInvActionDtorRva, kInvActionDtorEntry, sizeof(kInvActionDtorEntry),
      "InventoryAction dtor");
  const uintptr_t actionStackCopyAddr = verifyHelper(
      kActionStackCopyRva, kActionStackCopyEntry, sizeof(kActionStackCopyEntry),
      "action stack copy");
  const uintptr_t actionStateCopyAddr = verifyHelper(
      kActionStateCopyRva, kActionStateCopyEntry, sizeof(kActionStateCopyEntry),
      "action state copy");
  const uintptr_t localOffhandSetAddr = verifyHelper(
      kLocalOffhandSetRva, kLocalOffhandSetEntry, sizeof(kLocalOffhandSetEntry),
      "local offhand setter");
  // ClientInstance vtable layout: slots +0x108 (getLocalPlayer) and +0xa48
  // (sender) must hold the verified 1.21.80 targets. Verified through the
  // vtable contents - inline hooks rewrite function entries, never vtable
  // slots - so this stays correct regardless of module install order.
  const uintptr_t ciVtableAddr = base + kCiVtableRva;
  if (!isReadable(reinterpret_cast<const void *>(ciVtableAddr))
      || load<uintptr_t>(reinterpret_cast<const void *>(ciVtableAddr),
                         kCiGetLocalPlayerSlot)
             != base + kCiGetLocalPlayerRva
      || load<uintptr_t>(reinterpret_cast<const void *>(ciVtableAddr),
                         kCiSenderGetterSlot)
             != base + kCiSenderGetterRva) {
    LOGE("AutoTotem ClientInstance vtable at 0x%" PRIxPTR
         " did not match the verified 1.21.80 profile",
         ciVtableAddr);
    return false;
  }
  if (responseAddr == 0 || getOffhandAddr == 0 || getSelectedAddr == 0 || isItemAddr == 0 ||
      placeFactoryAddr == 0 || takeFactoryAddr == 0 || swapFactoryAddr == 0 ||
      payloadAddr == 0 || netIdAddr == 0 || guardAddr == 0 ||
      finishAddr == 0 || addAddr == 0 || setItemAddr == 0 || setOffhandAddr == 0 ||
      stackAssignAddr == 0 || eventCtxGetterAddr == 0 || eventCtorAddr == 0 ||
      drainAddr == 0 || gate1Addr == 0 || gate2Addr == 0 || openInventoryAddr == 0 ||
      closeInventoryAddr == 0 || showScreenAddr == 0 || containerOpenAddr == 0 ||
      closePacketCtorAddr == 0 || legacyAddAddr == 0 || legacyFlushAddr == 0 ||
      invActionDtorAddr == 0 || actionStackCopyAddr == 0 || actionStateCopyAddr == 0 ||
      localOffhandSetAddr == 0) {
    return false;
  }
  // The close routine must also be what the LocalPlayer vtable slot +0x700 points to:
  // that slot is how the game itself (and the server's ContainerClosePacket handler
  // 0x671479c -> 0x654261c) closes the container screen.
  const uintptr_t closeSlotTarget = pl::memory::resolveVtableFunction(
      kLocalPlayerTypeName, kCloseVtableSlot, "libminecraftpe.so");
  if (closeSlotTarget != closeInventoryAddr) {
    LOGE("AutoTotem LocalPlayer close slot %zu resolved to 0x%" PRIxPTR
         " but the verified close routine is 0x%" PRIxPTR,
         kCloseVtableSlot, closeSlotTarget, closeInventoryAddr);
    return false;
  }
  // ItemStack::EMPTY_ITEM lives in a zero-filled data page and is constructed by static
  // initialization; only its address is recorded here (applyMirror re-validates its
  // contents before every use).
  const uintptr_t emptyItemAddr = base + kEmptyItemRva;
  if (!isReadable(reinterpret_cast<const void *>(emptyItemAddr))) {
    LOGE("ItemStack::EMPTY_ITEM is not readable: 0x%" PRIxPTR, emptyItemAddr);
    return false;
  }

  // Totem/shield HashedStrings: global slots 0xeb6d1a0 / 0xeb6ca68 -> static HashedStrings
  // whose first word is the 64-bit name hash. Verify them at runtime before trusting them.
  const uintptr_t totemSlot = base + kTotemHashSlotRva;
  if (!isReadable(reinterpret_cast<const void *>(totemSlot))) {
    LOGE("Totem hash slot is not readable: 0x%" PRIxPTR, totemSlot);
    return false;
  }
  const void *totemHashString =
      load<const void *>(reinterpret_cast<const void *>(base), kTotemHashSlotRva);
  if (totemHashString == nullptr || !isReadable(totemHashString) ||
      load<uint64_t>(totemHashString, 0) != kTotemHash) {
    LOGE("Totem HashedString at 0x%" PRIxPTR " is not minecraft:totem_of_undying",
         reinterpret_cast<uintptr_t>(totemHashString));
    return false;
  }
  const void *shieldHashString =
      load<const void *>(reinterpret_cast<const void *>(base), kShieldHashSlotRva);
  if (shieldHashString == nullptr || !isReadable(shieldHashString) ||
      load<uint64_t>(shieldHashString, 0) != kShieldHash) {
    LOGE("Shield HashedString at 0x%" PRIxPTR " is not minecraft:shield",
         reinterpret_cast<uintptr_t>(shieldHashString));
    return false;
  }

  bool expected = false;
  if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                  std::memory_order_acq_rel)) {
    return false;
  }

  g_getOffhand = reinterpret_cast<GetOffhandFn>(getOffhandAddr);
  g_getSelected = reinterpret_cast<GetSelectedFn>(getSelectedAddr);
  g_isItem = reinterpret_cast<IsItemFn>(isItemAddr);
  g_totemHashString = totemHashString;
  g_shieldHashString = shieldHashString;
  g_slotInfoPayload = reinterpret_cast<SlotInfoPayloadFn>(payloadAddr);
  g_stackNetId = reinterpret_cast<StackNetIdFn>(netIdAddr);
  g_guard = reinterpret_cast<GuardFn>(guardAddr);
  g_finish = reinterpret_cast<FinishFn>(finishAddr);
  g_addAction = reinterpret_cast<AddActionFn>(addAddr);
  g_placeFactory = reinterpret_cast<PlaceFactoryFn>(placeFactoryAddr);
  g_setItem = reinterpret_cast<SetItemFn>(setItemAddr);
  g_setOffhand = reinterpret_cast<SetOffhandFn>(setOffhandAddr);
  g_stackAssign = reinterpret_cast<StackAssignFn>(stackAssignAddr);
  g_eventCtxGetter = reinterpret_cast<EventCtxGetterFn>(eventCtxGetterAddr);
  g_eventCtor = reinterpret_cast<EventCtorFn>(eventCtorAddr);
  g_drain = reinterpret_cast<DrainFn>(drainAddr);
  g_screenGate1 = reinterpret_cast<ScreenGateFn>(gate1Addr);
  g_screenGate2 = reinterpret_cast<ScreenGateFn>(gate2Addr);
  g_openInventory = reinterpret_cast<OpenInventoryFn>(openInventoryAddr);
  g_closeInventory = reinterpret_cast<CloseInventoryFn>(closeInventoryAddr);
  g_closePacketCtor = reinterpret_cast<ClosePacketCtorFn>(closePacketCtorAddr);
  g_legacyAddAction = reinterpret_cast<LegacyAddActionFn>(legacyAddAddr);
  g_legacyFlush = reinterpret_cast<LegacyFlushFn>(legacyFlushAddr);
  g_invActionDtor = reinterpret_cast<InvActionDtorFn>(invActionDtorAddr);
  g_actionStackCopy = reinterpret_cast<ActionStackCopyFn>(actionStackCopyAddr);
  g_actionStateCopy = reinterpret_cast<ActionStateCopyFn>(actionStateCopyAddr);
  g_localOffhandSet = reinterpret_cast<LocalOffhandSetFn>(localOffhandSetAddr);
  g_base = base;
  g_emptyItem = reinterpret_cast<const void *>(emptyItemAddr);
  g_itemStackVtable = base + kItemStackVtableRva;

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
  if (pl::memory::hook(reinterpret_cast<void *>(responseAddr),
                       reinterpret_cast<void *>(responseHook),
                       reinterpret_cast<void **>(&g_responseOrig)) != 0 ||
      g_responseOrig == nullptr) {
    LOGE("Failed to install handleItemStackResponse hook at 0x%" PRIxPTR, responseAddr);
    return false;
  }
  // v9.2 calibration: capture the item-stack actions the game builds (own Place included).
  if (pl::memory::hook(reinterpret_cast<void *>(placeFactoryAddr),
                       reinterpret_cast<void *>(placeFactoryHook),
                       reinterpret_cast<void **>(&g_placeFactoryOrig)) != 0 ||
      g_placeFactoryOrig == nullptr) {
    LOGE("Failed to install place factory hook at 0x%" PRIxPTR, placeFactoryAddr);
    return false;
  }
  if (pl::memory::hook(reinterpret_cast<void *>(takeFactoryAddr),
                       reinterpret_cast<void *>(takeFactoryHook),
                       reinterpret_cast<void **>(&g_takeFactoryOrig)) != 0 ||
      g_takeFactoryOrig == nullptr) {
    LOGE("Failed to install take factory hook at 0x%" PRIxPTR, takeFactoryAddr);
    return false;
  }
  if (pl::memory::hook(reinterpret_cast<void *>(swapFactoryAddr),
                       reinterpret_cast<void *>(swapFactoryHook),
                       reinterpret_cast<void **>(&g_swapFactoryOrig)) != 0 ||
      g_swapFactoryOrig == nullptr) {
    LOGE("Failed to install swap factory hook at 0x%" PRIxPTR, swapFactoryAddr);
    return false;
  }
  // v9.4: swallow the container-screen UI raise while the mod itself opens the inventory
  // (hides the screen flash). The model at [player+0x568] installs BEFORE this call, and
  // ContainerClosePacket goes out from the close routine regardless of the UI.
  if (pl::memory::hook(reinterpret_cast<void *>(showScreenAddr),
                       reinterpret_cast<void *>(showScreenHook),
                       reinterpret_cast<void **>(&g_showScreenOrig)) != 0 ||
      g_showScreenOrig == nullptr) {
    LOGE("Failed to install container screen raise hook at 0x%" PRIxPTR, showScreenAddr);
    return false;
  }
  // v9.5: swallow the whole player-inventory ContainerOpen event while the mod itself is
  // opening the inventory (the truly hidden open: no CraftingScreenController, no model,
  // no screen). The server still opens its container; the readiness signal becomes the
  // hook's own record, and the hidden close sends ContainerClosePacket directly.
  if (pl::memory::hook(reinterpret_cast<void *>(containerOpenAddr),
                       reinterpret_cast<void *>(containerOpenHook),
                       reinterpret_cast<void **>(&g_containerOpenOrig)) != 0 ||
      g_containerOpenOrig == nullptr) {
    LOGE("Failed to install container open handler hook at 0x%" PRIxPTR, containerOpenAddr);
    return false;
  }

  LOGI("AutoTotem v9.6 hooked tick@0x%" PRIxPTR " actorEvent@0x%" PRIxPTR
       " response@0x%" PRIxPTR " factories place=0x%" PRIxPTR " take=0x%" PRIxPTR
       " swap=0x%" PRIxPTR " screenRaise=0x%" PRIxPTR " openSwallow=0x%" PRIxPTR
       " closePacket=0x%" PRIxPTR
       " helpers getOffhand=0x%" PRIxPTR
       " getSelected=0x%" PRIxPTR " isItem=0x%" PRIxPTR
       " guard=0x%" PRIxPTR " finish=0x%" PRIxPTR " add=0x%" PRIxPTR
       " setItem=0x%" PRIxPTR " setOffhand=0x%" PRIxPTR
       " payload=0x%" PRIxPTR " totemHash=0x%016" PRIx64
       " open=0x%" PRIxPTR " close=0x%" PRIxPTR " (LocalPlayer slot %zu)"
       " legacy addAction=0x%" PRIxPTR " flush=0x%" PRIxPTR " dtor=0x%" PRIxPTR
       " stackCopy=0x%" PRIxPTR " stateCopy=0x%" PRIxPTR " localOffhand=0x%" PRIxPTR,
       tickTarget, eventTarget, responseAddr, placeFactoryAddr, takeFactoryAddr,
       swapFactoryAddr, showScreenAddr, containerOpenAddr, closePacketCtorAddr,
       getOffhandAddr, getSelectedAddr, isItemAddr,
       guardAddr, finishAddr, addAddr, setItemAddr, setOffhandAddr, payloadAddr,
       kTotemHash, openInventoryAddr, closeInventoryAddr, kCloseVtableSlot,
       legacyAddAddr, legacyFlushAddr, invActionDtorAddr, actionStackCopyAddr,
       actionStateCopyAddr, localOffhandSetAddr);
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
  // Light and atomic only: the game thread notices the change on its next tick and
  // resets the transient state itself (see resetTransientState in tickHook).
  g_enabled.store(enabled == JNI_TRUE && g_initialized.load(std::memory_order_acquire),
                  std::memory_order_release);
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_AutoTotemMod_nativeIsInitialized(
    JNIEnv *, jclass) {
  return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
