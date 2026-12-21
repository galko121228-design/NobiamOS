#pragma once

/**
 * Pure potion-effect snapshot logic shared by the runtime module and its host test.
 *
 * The runtime reads raw MobEffectInstance values (id, duration, amplifier) and the colour from
 * the game's MobEffect definition; everything that can be wrong about those values is normalised
 * here so the HUD never draws nonsense:
 *   * unknown effect ids are dropped (only 1..36 exist in 1.21.80);
 *   * duplicate ids collapse into the first entry;
 *   * duration -1 means "infinite"; any other negative duration is clamped to 0;
 *   * amplifier is 0-based in memory and clamped to 0..255 (the HUD shows amplifier + 1);
 *   * non-finite RGBA components mark the colour invalid so the UI falls back to its palette.
 */

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace potion {

/** Bedrock 1.21.80 registers mob effects 1..36 (DAT_0ed98040 holds 0x25 entries, slot 0 unused). */
constexpr int kMaxEffectId = 36;
constexpr int kMaxEffects = kMaxEffectId;
/** Snapshots older than this are treated as unavailable (hooks stopped or world unloaded). */
constexpr uint32_t kSnapshotMaxAgeMs = 1000;

struct RawEffect {
    uint32_t id = 0;
    int32_t durationTicks = 0;  // MobEffectInstance +0x04; -1 = infinite
    int32_t amplifier = 0;      // MobEffectInstance +0x20; 0-based
    float r = 0.0f;             // MobEffect +0x10..+0x1c (linear RGBA in 0..1)
    float g = 0.0f;
    float b = 0.0f;
    float a = 1.0f;
    bool hasColor = false;      // the runtime read the definition colour block
};

struct Effect {
    uint8_t id = 0;             // 1..kMaxEffectId
    bool infinite = false;      // duration == -1
    bool hasColor = false;      // sanitized RGBA was finite
    int32_t durationTicks = 0;  // >= 0; 0 for infinite effects
    uint8_t amplifier = 0;      // 0-based (display level = amplifier + 1)
    uint32_t colorArgb = 0;     // opaque 0xFFRRGGBB when hasColor, otherwise 0
};

struct Snapshot {
    Effect effects[kMaxEffects];
    int count = 0;
    uint64_t capturedAtMs = 0;
};

inline float clampUnit(float value) {
    if (!std::isfinite(value)) {
        return 0.0f;
    }
    return std::max(0.0f, std::min(1.0f, value));
}

inline uint32_t toByte(float value) {
    return static_cast<uint32_t>(clampUnit(value) * 255.0f + 0.5f);
}

inline bool makeEffect(const RawEffect &raw, Effect &out) {
    if (raw.id == 0 || raw.id > static_cast<uint32_t>(kMaxEffectId)) {
        return false;
    }

    out = Effect{};
    out.id = static_cast<uint8_t>(raw.id);
    if (raw.durationTicks == -1) {
        out.infinite = true;
        out.durationTicks = 0;
    } else if (raw.durationTicks < 0) {
        out.durationTicks = 0;
    } else {
        out.durationTicks = raw.durationTicks;
    }

    const int32_t amplifier = std::max<int32_t>(0, std::min<int32_t>(raw.amplifier, 255));
    out.amplifier = static_cast<uint8_t>(amplifier);

    const bool finite = std::isfinite(raw.r) && std::isfinite(raw.g) &&
                        std::isfinite(raw.b) && std::isfinite(raw.a);
    if (raw.hasColor && finite) {
        out.hasColor = true;
        out.colorArgb = 0xFF000000u | (toByte(raw.r) << 16) | (toByte(raw.g) << 8) |
                        toByte(raw.b);
    }
    return true;
}

inline Snapshot makeSnapshot(const RawEffect *raw, std::size_t count, uint64_t nowMs) {
    Snapshot snapshot;
    snapshot.capturedAtMs = nowMs;
    if (raw == nullptr) {
        return snapshot;
    }

    const std::size_t limited = std::min(count, static_cast<std::size_t>(kMaxEffects));
    for (std::size_t i = 0; i < limited; ++i) {
        Effect effect;
        if (!makeEffect(raw[i], effect)) {
            continue;
        }
        bool duplicate = false;
        for (int j = 0; j < snapshot.count; ++j) {
            if (snapshot.effects[j].id == effect.id) {
                duplicate = true;
                break;
            }
        }
        if (!duplicate) {
            snapshot.effects[snapshot.count++] = effect;
        }
    }

    std::sort(snapshot.effects, snapshot.effects + snapshot.count,
              [](const Effect &left, const Effect &right) { return left.id < right.id; });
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

}  // namespace potion
