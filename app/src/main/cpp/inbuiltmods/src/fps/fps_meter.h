#pragma once

#include <cstdint>

namespace fps {

// Counts the actual intervals between successful frame submissions on one game surface.
// The timestamp is monotonic and in nanoseconds, not the Android display mode's refresh rate.
constexpr int64_t kWindowNs = 1'000'000'000;
constexpr int64_t kExpiryNs = 1'600'000'000;
constexpr int kUnknown = -1;

struct Reading {
    int value = kUnknown;
    int64_t atNs = -1;

    int current(int64_t nowNs) const {
        return atNs >= 0 && nowNs >= atNs && nowNs - atNs <= kExpiryNs ? value : kUnknown;
    }
};

class Meter {
public:
    Reading submitted(int64_t nowNs) {
        if (lastNs_ < 0 || nowNs < lastNs_ || nowNs - lastNs_ > kExpiryNs) {
            startNs_ = lastNs_ = nowNs;
            intervals_ = 0;
            return {};
        }
        lastNs_ = nowNs;
        ++intervals_;
        const int64_t duration = nowNs - startNs_;
        if (duration < kWindowNs) return {};
        const int nearest = static_cast<int>((intervals_ * kWindowNs + duration / 2) / duration);
        startNs_ = nowNs;
        intervals_ = 0;
        return {nearest, nowNs};
    }

private:
    int64_t startNs_ = -1;
    int64_t lastNs_ = -1;
    int64_t intervals_ = 0;
};

}  // namespace fps
