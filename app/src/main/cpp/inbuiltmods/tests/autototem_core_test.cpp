// Host-side test for autototem_core.h.
//   g++ -std=c++17 -O1 -Wall -Wextra -Isrc tests/autototem_core_test.cpp -o /tmp/autototem_test && /tmp/autototem_test
#include <cstdio>

#include "autototem/autototem_core.h"

using namespace autototem;

static int g_fail = 0;
#define CHECK(cond, ...) do { if (!(cond)) { std::printf("FAIL line %d: ", __LINE__); std::printf(__VA_ARGS__); std::printf("\n"); ++g_fail; } } while (0)

static SlotView slot(StackKind kind, uint8_t count = 1) {
    SlotView view;
    view.kind = kind;
    view.count = count;
    return view;
}

// World with an empty offhand, an empty selected slot and totems at the given indices.
static WorldState worldWithTotems(const int* indices, int count, StackKind offhandKind = StackKind::Empty,
                                  int selected = -1) {
    WorldState world;
    world.offhand.kind = offhandKind;
    world.selected = selected;
    for (int i = 0; i < count; ++i) {
        CHECK(indices[i] >= 0 && indices[i] < kInventorySlots, "test fixture index in range");
        world.slots[indices[i]] = slot(StackKind::Totem);
    }
    if (selectedValid(world)) {
        // A fresh selected slot in the fixtures is empty unless a totem was placed there.
        if (world.slots[world.selected].kind != StackKind::Totem) {
            world.slots[world.selected] = slot(StackKind::Empty);
        }
    }
    return world;
}

int main() {
    // 1. slot addressing: hotbar keeps its index, main inventory sends the RAW index
    //    (regression for the old `slot = index - 9` bug: cid 29 slot must be 9..35).
    { uint8_t c = 0, s = 0;
      fillSourceSlot(0, c, s);
      CHECK(c == kContainerHotbar && s == 0, "hotbar index 0 -> container %u slot %u", c, s);
      fillSourceSlot(8, c, s);
      CHECK(c == kContainerHotbar && s == 8, "hotbar index 8 -> container %u slot %u", c, s);
      fillSourceSlot(9, c, s);
      CHECK(c == kContainerInventory && s == 9, "inventory index 9 -> container %u slot %u (not slot 0)", c, s);
      fillSourceSlot(35, c, s);
      CHECK(c == kContainerInventory && s == 35, "inventory index 35 -> container %u slot %u", c, s); }

    // 2. activation + offhand still shows the totem -> wait for the server's slot update
    { WorldState w = worldWithTotems(nullptr, 0, StackKind::Totem);
      w.activation = true;
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::Wait, "stale offhand waits, got %d", (int)p.decision); }

    // 3. activation + empty offhand + totem in the main inventory -> place into the offhand
    { const int idx[] = {12};
      WorldState w = worldWithTotems(idx, 1, StackKind::Empty);
      w.activation = true;
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::Place, "empty offhand is refilled");
      CHECK(p.srcContainer == kContainerInventory && p.srcSlot == 12, "source cid=%u slot=%u", p.srcContainer, p.srcSlot);
      CHECK(p.dstContainer == kContainerOffhand && p.dstSlot == kOffhandSlot, "destination is the offhand");
      CHECK(p.amount == 1, "a totem moves exactly one");
      CHECK(p.srcIndex == 12, "source index kept for logging"); }

    // 4. activation + empty offhand + totem only in the hotbar -> container 28, slot = index
    { const int idx[] = {3};
      WorldState w = worldWithTotems(idx, 1, StackKind::Empty);
      w.activation = true;
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::Place, "hotbar totem is used");
      CHECK(p.srcContainer == kContainerHotbar && p.srcSlot == 3, "hotbar source cid=%u slot=%u", p.srcContainer, p.srcSlot);
      CHECK(p.dstContainer == kContainerOffhand, "destination is the offhand"); }

    // 5. activation + empty offhand + no totem -> nothing (fail closed)
    { WorldState w; w.activation = true;
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::None, "no totem means no action"); }

    // 6. activation + shield in the offhand + the selected slot still shows the totem -> wait
    { const int idx[] = {7};
      WorldState w = worldWithTotems(idx, 1, StackKind::Shield, 7);
      w.activation = true;
      w.slots[7] = slot(StackKind::Totem);
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::Wait, "stale selected slot waits, got %d", (int)p.decision); }

    // 7. activation + shield + the selected slot emptied + totem elsewhere -> refill the MAIN hand
    { const int idx[] = {20};
      WorldState w = worldWithTotems(idx, 1, StackKind::Shield, 4);
      w.activation = true;
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::Place, "the main hand is refilled behind the shield");
      CHECK(p.srcContainer == kContainerInventory && p.srcSlot == 20, "source cid=%u slot=%u", p.srcContainer, p.srcSlot);
      CHECK(p.dstContainer == kContainerHotbar && p.dstSlot == 4, "destination is the selected hotbar slot");
      CHECK(p.dstHotbar == 4, "destination hotbar index kept");
      CHECK(p.srcIndex != w.selected, "the selected slot is never the source"); }

    // 8. activation + shield + the selected slot is occupied by another item -> do nothing
    { const int idx[] = {20};
      WorldState w = worldWithTotems(idx, 1, StackKind::Shield, 4);
      w.activation = true;
      w.slots[4] = slot(StackKind::Other);
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::None, "the player's held item is never swapped out"); }

    // 9. activation + shield + the only totem sits in the stale selected slot -> nothing
    { const int idx[] = {4};
      WorldState w = worldWithTotems(idx, 1, StackKind::Shield, 4);
      w.activation = true;
      w.slots[4] = slot(StackKind::Empty);  // the totem in the slot is stale/consumed
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::None, "a stale slot is never used as the source"); }

    // 10. activation + other item in the offhand also goes to the main-hand path
    { const int idx[] = {10};
      WorldState w = worldWithTotems(idx, 1, StackKind::Other, 2);
      w.activation = true;
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::Place, "sword in the offhand -> the main hand is refilled");
      CHECK(p.dstContainer == kContainerHotbar && p.dstSlot == 2, "destination is the selected slot"); }

    // 11. activation + invalid selected index -> fail closed
    { WorldState w = worldWithTotems(nullptr, 0, StackKind::Shield);
      w.selected = 9;  // out of range
      w.activation = true;
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::None, "an invalid selected index means no action");
      w.selected = -1;
      p = planRefill(w);
      CHECK(p.decision == Decision::None, "a missing selected index means no action"); }

    // 12. idle + empty offhand + totem available -> place into the offhand
    { const int idx[] = {30};
      WorldState w = worldWithTotems(idx, 1);
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::Place, "idle refill of the empty offhand");
      CHECK(p.srcContainer == kContainerInventory && p.srcSlot == 30, "source cid=%u slot=%u", p.srcContainer, p.srcSlot);
      CHECK(p.dstContainer == kContainerOffhand && p.dstSlot == kOffhandSlot, "destination is the offhand"); }

    // 13. idle + empty offhand + no totem -> nothing
    { WorldState w;
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::None, "idle without a totem does nothing"); }

    // 14. idle + shield in the offhand -> the shield is never touched
    { const int idx[] = {15};
      WorldState w = worldWithTotems(idx, 1, StackKind::Shield);
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::None, "a shield in the offhand stays there"); }

    // 15. idle + totem in the offhand -> nothing to do
    { WorldState w = worldWithTotems(nullptr, 0, StackKind::Totem);
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::None, "a totem already in the offhand is left alone"); }

    // 16. idle + other item in the offhand -> not touched
    { const int idx[] = {15};
      WorldState w = worldWithTotems(idx, 1, StackKind::Other);
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::None, "a non-empty offhand is never touched while idle"); }

    // 17. the source picks the LOWEST index and never the excluded slot
    { const int idx[] = {17, 5, 2};
      WorldState w = worldWithTotems(idx, 3, StackKind::Empty);
      w.activation = true;
      Plan p = planRefill(w);
      CHECK(p.srcIndex == 2, "lowest totem index wins, got %d", p.srcIndex); }

    // 18. amount stays 1 whatever the stack counts say (totems never stack)
    { const int idx[] = {11};
      WorldState w = worldWithTotems(idx, 1, StackKind::Empty);
      w.slots[11].count = 3;  // corrupted/hacked stack: the plan still moves exactly one
      w.activation = true;
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::Place && p.amount == 1, "amount is always 1"); }

    // 19. activation + empty offhand + the selected slot shows a totem -> wait (stale or real)
    { const int idx[] = {6};
      WorldState w = worldWithTotems(idx, 1, StackKind::Empty, 6);
      w.activation = true;
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::Wait, "a totem in the selected slot must settle first, got %d", (int)p.decision);
      w.selectedWasTotem = true;  // observed on a later tick; still settling
      p = planRefill(w);
      CHECK(p.decision == Decision::Wait, "a settling selected totem keeps waiting"); }

    // 20. a settled main-hand totem (flag observed, slot now empty) -> refill the MAIN hand
    { const int idx[] = {10};
      WorldState w = worldWithTotems(idx, 1, StackKind::Empty, 3);
      w.activation = true;
      w.selectedWasTotem = true;
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::Place, "the main hand is refilled after the settle");
      CHECK(p.dstContainer == kContainerHotbar && p.dstSlot == 3, "destination is the selected slot");
      CHECK(p.srcContainer == kContainerInventory && p.srcSlot == 10, "source cid=%u slot=%u", p.srcContainer, p.srcSlot); }

    // 21. flag observed but the selected slot got re-occupied -> leave the player's item alone
    { const int idx[] = {10};
      WorldState w = worldWithTotems(idx, 1, StackKind::Empty, 3);
      w.activation = true;
      w.selectedWasTotem = true;
      w.slots[3] = slot(StackKind::Other);
      Plan p = planRefill(w);
      CHECK(p.decision == Decision::None, "a re-occupied selected slot is never swapped out"); }

    std::printf(g_fail ? "\n%d check(s) FAILED\n" : "\nALL OK\n", g_fail);
    return g_fail ? 1 : 0;
}
