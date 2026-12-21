// Host-side test for potion_core.h.
//   g++ -std=c++17 -O1 -Wall -Wextra -Isrc tests/potion_core_test.cpp -o /tmp/potion_test && /tmp/potion_test
#include <cmath>
#include <cstdio>
#include <limits>

#include "potion/potion_core.h"

using namespace potion;

static int g_fail = 0;
#define CHECK(cond, ...) do { if (!(cond)) { std::printf("FAIL line %d: ", __LINE__); std::printf(__VA_ARGS__); std::printf("\n"); ++g_fail; } } while (0)

static RawEffect raw(uint32_t id, int32_t duration, int32_t amplifier,
                     float r = 0.25f, float g = 0.5f, float b = 0.75f, float a = 1.0f,
                     bool hasColor = true) {
    RawEffect effect;
    effect.id = id;
    effect.durationTicks = duration;
    effect.amplifier = amplifier;
    effect.r = r;
    effect.g = g;
    effect.b = b;
    effect.a = a;
    effect.hasColor = hasColor;
    return effect;
}

int main() {
    // 1. unknown ids are dropped
    { RawEffect none = raw(0, 100, 0);
      RawEffect high = raw(37, 100, 0);
      Snapshot s = makeSnapshot(&none, 1, 10);
      CHECK(s.count == 0, "id 0 must be dropped");
      s = makeSnapshot(&high, 1, 10);
      CHECK(s.count == 0, "id > 36 must be dropped"); }

    // 2. regular finite effect keeps duration, amplifier and colour
    { RawEffect in[1] = {raw(1, 600, 1, 0.25f, 0.5f, 0.75f, 1.0f)};
      Snapshot s = makeSnapshot(in, 1, 5000);
      CHECK(s.capturedAtMs == 5000, "timestamp is kept");
      CHECK(s.count == 1 && s.effects[0].id == 1, "speed captured");
      CHECK(!s.effects[0].infinite && s.effects[0].durationTicks == 600, "duration copied");
      CHECK(s.effects[0].amplifier == 1, "amplifier copied");
      CHECK(s.effects[0].hasColor && s.effects[0].colorArgb == 0xFF4080BFu,
            "colour converted to opaque ARGB (0x%08X)", s.effects[0].colorArgb); }

    // 3. duration -1 is infinite; other negative durations clamp to 0
    { RawEffect inf = raw(16, -1, 0);
      RawEffect neg = raw(10, -50, 0);
      Effect e;
      CHECK(makeEffect(inf, e) && e.infinite && e.durationTicks == 0, "-1 is infinite");
      CHECK(makeEffect(neg, e) && !e.infinite && e.durationTicks == 0, "other negatives clamp to 0"); }

    // 4. amplifier clamps to 0..255
    { Effect e;
      CHECK(makeEffect(raw(5, 100, -7), e) && e.amplifier == 0, "negative amplifier clamps to 0");
      CHECK(makeEffect(raw(5, 100, 999), e) && e.amplifier == 255, "large amplifier clamps to 255"); }

    // 5. RGBA components clamp to 0..1; non-finite or missing colour marks colour invalid
    { RawEffect tooBig = raw(12, 100, 0, 2.0f, -1.0f, 0.5f, 1.0f);
      RawEffect nan = raw(12, 100, 0, std::numeric_limits<float>::quiet_NaN(), 0.5f, 0.5f, 1.0f);
      RawEffect missing = raw(12, 100, 0, 0.1f, 0.2f, 0.3f, 1.0f, false);
      Effect e;
      CHECK(makeEffect(tooBig, e) && e.hasColor && e.colorArgb == 0xFFFF0080u,
            "components clamp (0x%08X)", e.colorArgb);
      CHECK(makeEffect(nan, e) && !e.hasColor && e.colorArgb == 0, "NaN colour is rejected");
      CHECK(makeEffect(missing, e) && !e.hasColor && e.colorArgb == 0, "missing colour is rejected"); }

    // 6. duplicate ids keep the first entry, results are sorted by id
    { RawEffect in[4] = {raw(19, 100, 0), raw(1, 200, 0), raw(19, 999, 4), raw(12, 300, 0)};
      Snapshot s = makeSnapshot(in, 4, 77);
      CHECK(s.count == 3, "duplicate dropped (count=%d)", s.count);
      CHECK(s.effects[0].id == 1 && s.effects[1].id == 12 && s.effects[2].id == 19, "sorted ids");
      CHECK(s.effects[2].durationTicks == 100 && s.effects[2].amplifier == 0,
            "first duplicate wins"); }

    // 7. makeSnapshot clips at kMaxEffects and handles null raw
    { RawEffect many[kMaxEffects + 5] = {};
      for (int i = 0; i < kMaxEffects + 5; ++i) many[i] = raw(static_cast<uint32_t>(i + 1), 20, 0);
      Snapshot s = makeSnapshot(many, kMaxEffects + 5, 1);
      CHECK(s.count == kMaxEffects, "snapshot capped at kMaxEffects (count=%d)", s.count);
      for (int i = 0; i < kMaxEffects; ++i) {
          CHECK(s.effects[i].id == i + 1, "effect %d keeps its id", i);
      }
      Snapshot empty = makeSnapshot(nullptr, kMaxEffects, 77);
      CHECK(empty.capturedAtMs == 77 && empty.count == 0, "null source is empty snapshot"); }

    // 8. staleness: zero timestamp, exact boundary and a monotonic clock that restarted
    CHECK(isStale(0, 1234), "never-captured snapshot is stale");
    CHECK(!isStale(1000, 1000 + kSnapshotMaxAgeMs), "exact max age is still usable");
    CHECK(isStale(1000, 1000 + kSnapshotMaxAgeMs + 1), "one ms past max age is stale");
    CHECK(!isStale(2000, 1500), "a timestamp from the future is not stale");
    CHECK(!isStale(1, 2), "fresh snapshot is not stale");

    std::printf(g_fail ? "\n%d check(s) FAILED\n" : "\nALL OK\n", g_fail);
    return g_fail ? 1 : 0;
}
