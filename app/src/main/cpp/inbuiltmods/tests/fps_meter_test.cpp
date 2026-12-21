// Host-side test; no EGL, Android or phone required.
#include <cassert>
#include <cstdio>
#include "fps/fps_meter.h"

static void testRate(int expected, int numerator, int denominator) {
    fps::Meter meter;
    constexpr int64_t start = 123 * fps::kWindowNs;
    fps::Reading latest;
    for (int i = 0; i <= expected * 3; ++i) {
        int64_t t = start + i * fps::kWindowNs * denominator / numerator;
        auto r = meter.submitted(t);
        if (r.value != fps::kUnknown) latest = r;
    }
    assert(latest.current(latest.atNs) == expected);
    assert(latest.current(latest.atNs + fps::kExpiryNs) == expected);
    assert(latest.current(latest.atNs + fps::kExpiryNs + 1) == fps::kUnknown);
}

int main() {
    testRate(24, 24, 1);
    testRate(60, 60000, 1001); // 59.94 must not be displayed as 59 (floor bias).
    testRate(90, 90, 1);
    testRate(120, 120, 1);

    fps::Meter meter;
    assert(meter.submitted(0).value == fps::kUnknown);
    assert(meter.submitted(4 * fps::kWindowNs).value == fps::kUnknown);
    assert(meter.submitted(4 * fps::kWindowNs + 250'000'000).value == fps::kUnknown);
    assert(meter.submitted(4 * fps::kWindowNs + 500'000'000).value == fps::kUnknown);
    assert(meter.submitted(4 * fps::kWindowNs + 750'000'000).value == fps::kUnknown);
    assert(meter.submitted(5 * fps::kWindowNs).value == 4);
    std::puts("FPS rate, rounding, staleness and restart: OK");
}
