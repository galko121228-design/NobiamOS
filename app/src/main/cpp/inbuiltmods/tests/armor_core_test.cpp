// Host-side test for armor_core.h.
//   g++ -std=c++17 -O1 -Wall -Wextra -Isrc tests/armor_core_test.cpp -o /tmp/armor_test && /tmp/armor_test
#include <cstdio>
#include "armor/armor_core.h"

using namespace armor;

static int g_fail = 0;
#define CHECK(cond, ...) do { if (!(cond)) { std::printf("FAIL line %d: ", __LINE__); std::printf(__VA_ARGS__); std::printf("\n"); ++g_fail; } } while (0)

static RawSlot raw(bool present, uint16_t damage, uint16_t maxDamage) {
    RawSlot slot;
    slot.present = present;
    slot.damage = damage;
    slot.maxDamage = maxDamage;
    return slot;
}

int main() {
    // 1. a missing stack is not equipment: no bar, and nothing to draw
    { Slot s = makeSlot(raw(false, 0, 0));
      CHECK(!s.present && !s.durable, "missing stack must not be present");
      CHECK(s.remaining == 0 && s.fraction == 0.0f, "missing stack has no bar"); }

    // 2. an item without durability (max == 0) is present but must never draw a bar
    { Slot s = makeSlot(raw(true, 0, 0));
      CHECK(s.present && !s.durable, "non-durable item is present but has no bar");
      CHECK(s.fraction == 0.0f, "non-durable fraction stays 0"); }

    // 3. a fresh piece of armor is full
    { Slot s = makeSlot(raw(true, 0, 407));
      CHECK(s.durable && s.remaining == 407, "fresh armor is full");
      CHECK(s.fraction > 0.999f, "fresh fraction is 1 (%.4f)", s.fraction); }

    // 4. damage above max is clamped instead of wrapping to a negative remainder
    { Slot s = makeSlot(raw(true, 600, 407));
      CHECK(s.durable && s.damage == 407 && s.remaining == 0, "damage clamps to max");
      CHECK(s.fraction == 0.0f, "destroyed fraction is 0"); }

    // 5. typical wear
    { Slot s = makeSlot(raw(true, 100, 400));
      CHECK(s.remaining == 300, "remaining is max - damage");
      CHECK(s.fraction > 0.749f && s.fraction < 0.751f, "fraction is 0.75 (%.4f)", s.fraction); }

    // 6. uint16 edge: max damage and zero stored damage
    { Slot s = makeSlot(raw(true, 0, 65535));
      CHECK(s.durable && s.remaining == 65535 && s.fraction > 0.999f, "max uint16 armor"); }

    // 7. snapshots copy at most kSlotCount entries and never read past the array
    { RawSlot small[2] = {raw(true, 10, 100), raw(true, 0, 0)};
      Snapshot s = makeSnapshot(small, 2, 5000);
      CHECK(s.capturedAtMs == 5000, "timestamp is kept");
      CHECK(s.slots[0].durable && s.slots[0].remaining == 90, "first slot copied");
      CHECK(s.slots[1].present && !s.slots[1].durable, "second slot copied");
      CHECK(!s.slots[2].present && !s.slots[3].present && !s.slots[4].present, "untouched slots stay empty"); }

    // 8. a longer array is clipped to the slot count
    { RawSlot many[kSlotCount + 3] = {};
      for (int i = 0; i < kSlotCount + 3; ++i) many[i] = raw(true, 1, 100);
      Snapshot s = makeSnapshot(many, kSlotCount + 3, 1);
      for (int i = 0; i < kSlotCount; ++i) CHECK(s.slots[i].durable, "slot %d clipped copy", i); }

    // 9. null raw pointer is a valid "no data" snapshot
    { Snapshot s = makeSnapshot(nullptr, kSlotCount, 77);
      CHECK(s.capturedAtMs == 77, "timestamp kept for empty snapshot");
      for (int i = 0; i < kSlotCount; ++i) CHECK(!s.slots[i].present, "null source slot %d empty", i); }

    // 10. staleness: zero timestamp, exact boundary, and a monotonic clock that restarted
    CHECK(isStale(0, 1234), "never-captured snapshot is stale");
    CHECK(!isStale(1000, 1000 + kSnapshotMaxAgeMs), "exact max age is still usable");
    CHECK(isStale(1000, 1000 + kSnapshotMaxAgeMs + 1), "one ms past max age is stale");
    CHECK(!isStale(2000, 1500), "a timestamp from the future is not stale");
    CHECK(!isStale(1, 2), "fresh snapshot is not stale");

    // 11. chainmail is recognised by id; the first id of the piece wins over a neighbour's
    CHECK(isChainmail("..chainmail_helmet..", 0), "chainmail helmet");
    CHECK(!isChainmail("..iron_helmet..chainmail_helmet", 0), "iron before a chain neighbour");
    CHECK(isChainmail("chainmail_boots..iron_boots", 3), "chain before an iron neighbour");
    CHECK(!isChainmail("chainmail_boots", 0), "another piece does not match");
    CHECK(!isChainmail("", 1) && !isChainmail("chainmail_helmet", 4), "empty data, bad slot");
    { RawSlot r = raw(true, 0, 165); r.chainmail = true;
      CHECK(makeSlot(r).chainmail, "flag is kept"); }

    std::printf(g_fail ? "\n%d check(s) FAILED\n" : "\nALL OK\n", g_fail);
    return g_fail ? 1 : 0;
}
