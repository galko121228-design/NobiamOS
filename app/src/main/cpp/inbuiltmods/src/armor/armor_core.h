#pragma once

/**
 * Pure armor-durability math shared by the runtime module and its host test.
 *
 * The runtime reads raw ItemStack values (damage and max damage); everything that can be
 * wrong about those values is normalised here so the HUD never draws nonsense:
 *   * a missing stack is "not present";
 *   * an item without durability (max == 0) is present but has no bar;
 *   * damage above max is clamped instead of producing a negative remainder.
 */

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <string_view>

namespace armor {

/** Equipment slots exposed by ActorEquipmentComponent: head, chest, legs, feet, body. */
constexpr int kSlotCount = 5;
/** The local player wears four pieces; the fifth (body) slot belongs to tamed mobs. */
constexpr int kPlayerSlotCount = 4;
/** Snapshots older than this are treated as unavailable (hooks stopped or world unloaded). */
constexpr uint32_t kSnapshotMaxAgeMs = 1000;

struct RawSlot {
    bool present = false;    // a non-null ItemStack with an item sits in the slot
    uint16_t damage = 0;     // ItemStackBase damage ("Damage" tag via the 0x0bae28a8 getter)
    uint16_t maxDamage = 0;  // Item::getMaxDamage (0 for items without durability)
    bool chainmail = false;  // recognised by name, see isChainmail()
};

struct Slot {
    bool present = false;
    bool durable = false;  // present && maxDamage > 0
    uint16_t damage = 0;
    uint16_t maxDamage = 0;
    uint16_t remaining = 0;
    float fraction = 0.0f;  // remaining / maxDamage in [0, 1]; 0 when not durable
    bool chainmail = false;
};

struct Snapshot {
    Slot slots[kSlotCount];
    uint64_t capturedAtMs = 0;
};

/**
 * Chainmail has the same durability as iron, so it is told apart by the id string stored inline in
 * the Item object. The window read from memory may run past the object into a neighbouring Item,
 * therefore the FIRST iron or chainmail id of this slot's piece wins: an item's own id comes first.
 * No id found means "not chainmail".
 */
inline bool isChainmail(std::string_view itemBytes, int slot) {
    constexpr std::string_view kChain[kPlayerSlotCount] = {
        "chainmail_helmet", "chainmail_chestplate", "chainmail_leggings", "chainmail_boots"};
    constexpr std::string_view kIron[kPlayerSlotCount] = {
        "iron_helmet", "iron_chestplate", "iron_leggings", "iron_boots"};
    if (slot < 0 || slot >= kPlayerSlotCount) {
        return false;
    }
    const auto chain = itemBytes.find(kChain[slot]);
    return chain != std::string_view::npos && chain < itemBytes.find(kIron[slot]);
}

inline Slot makeSlot(const RawSlot &raw) {
    Slot slot;
    slot.present = raw.present;
    slot.chainmail = raw.present && raw.chainmail;
    if (!raw.present || raw.maxDamage == 0) {
        slot.maxDamage = raw.present ? raw.maxDamage : 0;
        return slot;
    }

    slot.durable = true;
    slot.maxDamage = raw.maxDamage;
    slot.damage = std::min(raw.damage, raw.maxDamage);
    slot.remaining = static_cast<uint16_t>(slot.maxDamage - slot.damage);
    slot.fraction = static_cast<float>(slot.remaining) / static_cast<float>(slot.maxDamage);
    return slot;
}

inline Snapshot makeSnapshot(const RawSlot *raw, std::size_t count, uint64_t nowMs) {
    Snapshot snapshot;
    snapshot.capturedAtMs = nowMs;
    if (raw == nullptr) {
        return snapshot;
    }

    const std::size_t slots = std::min(count, static_cast<std::size_t>(kSlotCount));
    for (std::size_t i = 0; i < slots; ++i) {
        snapshot.slots[i] = makeSlot(raw[i]);
    }
    return snapshot;
}

inline bool isStale(uint64_t capturedAtMs, uint64_t nowMs) {
    if (capturedAtMs == 0) {
        return true;
    }
    if (nowMs < capturedAtMs) {
        return false;  // monotonic clock restarted; the snapshot itself is still the newest one
    }
    return nowMs - capturedAtMs > kSnapshotMaxAgeMs;
}

}  // namespace armor
