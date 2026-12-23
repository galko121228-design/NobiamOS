#pragma once

/**
 * Pure refill-planning logic for AutoTotem, shared by the runtime module and its host test.
 *
 * Every rule below mirrors a confirmed 1.21.80 binary fact (see docs/autototem/EVIDENCE.md):
 *   * Mob::consumeTotem 0xac8b5d4 / getEquippedTotem 0xac9e024 consume the totem from the
 *     offhand first, then from the selected hotbar slot — so the refilled hand is decided the
 *     same way: offhand empty -> refill the offhand; offhand shield/other -> the activation
 *     came from the selected slot.
 *   * The selected slot is never used as a request source while it may still be stale
 *     (the server's slot update after the activation has not arrived yet).
 *   * A totem always moves one at a time (stack size 1; count is a u8 @ ItemStack+0x22).
 *   * Request slot addressing (SlotInfo serialization 0xabb25cc): hotbar index i (0..8) is
 *     container 28, slot i; main-inventory index i (9..35) is container 29, slot i — the raw
 *     Inventory index, NOT i-9. The offhand is container 34, slot 1.
 *   * Without an activation an empty offhand gets a totem (requirement), a shield or any
 *     other item in the offhand is never touched.
 */

#include <cstdint>

namespace autototem {

constexpr uint8_t kContainerHotbar = 28;     // InventoryContainerModel, 9 slots, slot = index 0..8
constexpr uint8_t kContainerInventory = 29;  // main inventory, slot = raw Inventory index 9..35
constexpr uint8_t kContainerOffhand = 34;    // offhand, single slot
constexpr uint8_t kOffhandSlot = 1;
constexpr int kHotbarSlots = 9;
constexpr int kInventorySlots = 36;

enum class StackKind : uint8_t { Empty, Totem, Shield, Other };

struct SlotView {
    StackKind kind = StackKind::Empty;
    uint8_t count = 0;  // ItemStack count, u8 @ +0x22 (verified: setCount 0xb9fc20c)
};

enum class Decision : uint8_t { None, Wait, Place };

struct Plan {
    Decision decision = Decision::None;
    const char* reason = "";
    uint8_t srcContainer = 0;
    uint8_t srcSlot = 0;
    uint8_t dstContainer = kContainerOffhand;
    uint8_t dstSlot = kOffhandSlot;
    uint8_t amount = 1;   // a totem always moves one at a time
    int srcIndex = -1;    // raw Inventory index of the source stack (0..35)
    int dstHotbar = -1;   // selected hotbar index when refilling the main hand
};

struct WorldState {
    SlotView offhand;
    SlotView slots[kInventorySlots];  // 0..8 hotbar, 9..35 main inventory
    int selected = -1;                // PlayerInventory+0x10; valid values are 0..8, else -1
    bool activation = false;          // ActorEvent 0x41 refill window is open
    // The selected slot was observed holding a totem during this window while the offhand
    // was empty (the caller tracks it across ticks). When that totem disappears without the
    // offhand getting one, the totem fired from the MAIN hand — exactly what Mob::consumeTotem
    // 0xac8b5d4 consumes when the offhand has none — so the main hand is the refill target.
    bool selectedWasTotem = false;
};

inline bool selectedValid(const WorldState& world) {
    return world.selected >= 0 && world.selected < kHotbarSlots;
}

/**
 * Request slot addressing: the raw Inventory index is sent as the slot number for both
 * containers (hotbar 28 keeps 0..8, main inventory 29 keeps 9..35).
 */
inline void fillSourceSlot(int index, uint8_t& container, uint8_t& slot) {
    container = index < kHotbarSlots ? kContainerHotbar : kContainerInventory;
    slot = static_cast<uint8_t>(index);
}

/** Lowest-index totem that is not the excluded slot (the destination or a stale hand). */
inline int findTotemSource(const WorldState& world, int excludeIndex) {
    for (int i = 0; i < kInventorySlots; ++i) {
        if (i == excludeIndex) continue;
        if (world.slots[i].kind == StackKind::Totem) return i;
    }
    return -1;
}

inline Plan planRefill(const WorldState& world) {
    Plan plan;
    if (world.activation) {
        // Which hand fired is decided exactly like Mob::consumeTotem 0xac8b5d4: the offhand
        // first, the selected slot otherwise (an offhand that still shows a totem is simply
        // not updated yet; a shield or any other item in the offhand means the totem fired
        // from the selected hotbar slot).
        if (world.offhand.kind == StackKind::Totem) {
            plan.decision = Decision::Wait;
            plan.reason = "offhand still shows the consumed totem (slot update pending)";
            return plan;
        }

        const bool offhandHeldTotem = world.offhand.kind == StackKind::Empty &&
                                      !world.selectedWasTotem;
        if (offhandHeldTotem && selectedValid(world) &&
            world.slots[world.selected].kind == StackKind::Totem) {
            // The selected slot shows a totem: either its slot update has not arrived yet
            // (the totem fired from the main hand) or the player really holds one. Wait
            // until it settles instead of moving a possibly stale stack.
            plan.decision = Decision::Wait;
            plan.reason = "selected slot still shows a totem (stale or real, waiting)";
            return plan;
        }

        if (offhandHeldTotem) {
            // The offhand really held the consumed totem: refill the offhand.
            const int src = findTotemSource(world, -1);
            if (src < 0) {
                plan.reason = "activation: no totem left in the inventory";
                return plan;
            }
            plan.decision = Decision::Place;
            plan.reason = "activation: refill the empty offhand";
            plan.srcIndex = src;
            fillSourceSlot(src, plan.srcContainer, plan.srcSlot);
            plan.dstContainer = kContainerOffhand;
            plan.dstSlot = kOffhandSlot;
            return plan;
        }

        // The totem fired from the selected (main hand) slot: a shield or other item in the
        // offhand, or a main-hand totem that has settled. Refill the selected slot itself.
        if (!selectedValid(world)) {
            plan.reason = "activation: selected slot index is invalid";
            return plan;
        }
        const SlotView& selected = world.slots[world.selected];
        if (selected.kind == StackKind::Totem) {
            plan.decision = Decision::Wait;
            plan.reason = "selected slot still shows the consumed totem (slot update pending)";
            return plan;
        }
        if (selected.kind != StackKind::Empty) {
            plan.reason = "activation: the selected slot is occupied by another item";
            return plan;
        }
        // The selected slot is the destination and may still be stale: never source from it.
        const int src = findTotemSource(world, world.selected);
        if (src < 0) {
            plan.reason = "activation: no totem for the selected slot";
            return plan;
        }
        plan.decision = Decision::Place;
        plan.reason = "activation: refill the selected (main hand) slot";
        plan.srcIndex = src;
        fillSourceSlot(src, plan.srcContainer, plan.srcSlot);
        plan.dstContainer = kContainerHotbar;
        plan.dstSlot = static_cast<uint8_t>(world.selected);
        plan.dstHotbar = world.selected;
        return plan;
    }

    // Idle: an empty offhand gets a totem; a shield or any other item is left alone.
    if (world.offhand.kind != StackKind::Empty) {
        plan.reason = world.offhand.kind == StackKind::Totem
                          ? "idle: the offhand already holds a totem"
                          : "idle: the offhand is not empty";
        return plan;
    }
    const int src = findTotemSource(world, -1);
    if (src < 0) {
        plan.reason = "idle: no totem in the inventory";
        return plan;
    }
    plan.decision = Decision::Place;
    plan.reason = "idle: place a totem into the empty offhand";
    plan.srcIndex = src;
    fillSourceSlot(src, plan.srcContainer, plan.srcSlot);
    plan.dstContainer = kContainerOffhand;
    plan.dstSlot = kOffhandSlot;
    return plan;
}

}  // namespace autototem
