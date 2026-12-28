// DeathPoint for Minecraft Bedrock 1.21.80 (libminecraftpe.so).
//
// Records where the local player last died and publishes, to the Java
// overlay, the death position together with the live player position and
// look direction. Nothing is written into game memory: every game function
// below is a verified read-only getter.
//
// Verified 1.21.80 profile (fail closed on any other build):
//
//   * LocalPlayer primary vtable slot 70 (0x230/8) -> handleActorEvent
//     (RVA 0x654a460). Used as the image-base anchor (pristine prologue,
//     48 bytes verified, shared with the AutoTotem module) and as the death
//     trigger: the server announces a player death with ActorEvent ID 3,
//     which the client dispatches to LocalPlayer::handleActorEvent. The
//     detour records the last tick-sampled position as the death point.
//   * LocalPlayer primary vtable slot 25 (0xc8/8) -> tick (RVA 0x6540bf4).
//     Already chain-hooked by AutoTotem/Auto Clicker; verified through the
//     vtable slot (must equal base + kTickRva). Each tick samples the
//     player's position and head yaw.
//   * LocalPlayer primary vtable slot 12 (0x60/8) -> getPosition
//     (RVA 0xaf67aa8, 32-byte prologue verified). It reads the cached
//     position component pointer at actor+0x208 and returns Vec3 in
//     s0/s1/s2.
//   * Head rotation reader RVA 0xaf86004 (36-byte prologue verified,
//     looks up ECS component 0xbabe7211 = ActorHeadRotationComponent and
//     returns {current, previous} head yaw in s0/s1; zero when missing).
//     Yaw uses the standard Minecraft convention: 0 = +Z, 90 = -X, and
//     forward(yaw) = (-sin(yaw), 0, cos(yaw)).
//
// Threading: tick / handleActorEvent run on the game thread; JNI is called
// from the UI thread. All shared state is a set of atomics; the UI only
// reads a snapshot (a tick of skew between fields is invisible on screen).

#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>

#include <atomic>
#include <cinttypes>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <ctime>

#include "pl/memory/Hook.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "LeviDeathPoint"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr const char *kModule = "libminecraftpe.so";
constexpr const char *kLocalPlayerTypeName = "11LocalPlayer";

constexpr int kActorEventDeath = 3;

// ---- 1.21.80 profile ----
constexpr size_t kGetPositionVtableSlot80 = 0x60 / sizeof(void *);   // 12
constexpr size_t kTickVtableSlot80 = 0xc8 / sizeof(void *);          // 25
constexpr size_t kActorEventVtableSlot80 = 0x230 / sizeof(void *);   // 70
constexpr uintptr_t kGetPositionRva80 = 0xaf67aa8;
constexpr uintptr_t kTickRva80 = 0x6540bf4;
constexpr uintptr_t kActorEventRva80 = 0x654a460;
constexpr uintptr_t kHeadRotationRva80 = 0xaf86004;

// LocalPlayer::handleActorEvent 0x654a460 (same bytes verified by AutoTotem):
// sub sp,sp,#0xb0; str d8,[sp,#0x70]; stp x29,x30,[sp,#0x78]; ...
constexpr uint8_t kActorEventEntry80[] = {
    0xff, 0xc3, 0x02, 0xd1, 0xe8, 0x3b, 0x00, 0xfd,
    0xfd, 0xfb, 0x07, 0xa9, 0xfd, 0xe3, 0x01, 0x91,
    0xf7, 0x47, 0x00, 0xf9, 0xf6, 0x57, 0x09, 0xa9,
    0xf4, 0x4f, 0x0a, 0xa9, 0x57, 0xd0, 0x3b, 0xd5,
    0x29, 0x1c, 0x00, 0x12, 0xf4, 0x03, 0x02, 0x2a,
    0xf5, 0x03, 0x01, 0x2a, 0xf3, 0x03, 0x00, 0xaa,
};

// getPosition 0xaf67aa8: stp x29,x30,[sp,#-0x10]!; mov x29,sp;
// ldr x8,[x0,#0x208]; cbz x8,#0xaf67ac8; ldp s0,s1,[x8]; ldr s2,[x8,#8];
// ldp x29,x30,[sp],#0x10; ret
constexpr uint8_t kGetPositionEntry80[] = {
    0xfd, 0x7b, 0xbf, 0xa9, 0xfd, 0x03, 0x00, 0x91,
    0x08, 0x04, 0x41, 0xf9, 0xa8, 0x00, 0x00, 0xb4,
    0x00, 0x05, 0x40, 0x2d, 0x02, 0x09, 0x40, 0xbd,
    0xfd, 0x7b, 0xc1, 0xa8, 0xc0, 0x03, 0x5f, 0xd6,
};

// Head rotation reader 0xaf86004: ldr x9,[x0,#0x10];
// mov w10,#0x7211; movk w10,#0xbabe,lsl#16; movi d0,#0; ...
// (component 0xbabe7211 = ActorHeadRotationComponent).
constexpr uint8_t kHeadRotationEntry80[] = {
    0x09, 0x08, 0x40, 0xf9, 0x2a, 0x42, 0x8e, 0x52,
    0xca, 0x57, 0xb7, 0x72, 0x00, 0xe4, 0x00, 0x2f,
    0x2b, 0xa1, 0x43, 0xa9, 0x08, 0x01, 0x0b, 0xcb,
    0x08, 0xfd, 0x43, 0xd3, 0x08, 0x05, 0x00, 0x51,
    0x08, 0x01, 0x0a, 0x8a,
};

// ---- 1.26.60 profile (libminecraftpe.so 1.26.60.4) ----
// LocalPlayer primary vtable 0x139f6e90: getPosition moved to slot 13
// (0xfd8e62c, loader at actor+0x228), tick stays slot 25 and
// handleActorEvent stays slot 70. Head rotation reader moved to 0xfdafbbc
// (same ECS component 0xbabe7211 lookup, returns {current, previous}).
constexpr size_t kGetPositionVtableSlot60 = 13;
constexpr size_t kTickVtableSlot60 = 25;
constexpr size_t kActorEventVtableSlot60 = 70;
constexpr uintptr_t kGetPositionRva60 = 0xfd8e62c;
constexpr uintptr_t kTickRva60 = 0xaf5e460;
constexpr uintptr_t kActorEventRva60 = 0x1020b574;
constexpr uintptr_t kHeadRotationRva60 = 0xfdafbbc;

constexpr uint8_t kActorEventEntry60[] = {
    0xfd, 0x7b, 0xbd, 0xa9, 0xf6, 0x57, 0x01, 0xa9,
    0xf4, 0x4f, 0x02, 0xa9, 0xfd, 0x03, 0x00, 0x91,
    0x0a, 0x08, 0x40, 0xf9, 0x29, 0x6f, 0x8a, 0x52,
    0x13, 0x0c, 0x45, 0xf9, 0x89, 0x70, 0xa1, 0x72,
    0x48, 0x41, 0x40, 0xb9, 0x4b, 0x1d, 0x40, 0xf9,
    0x08, 0x01, 0x0b, 0x4b, 0x08, 0x7d, 0x03, 0x53,
};

// getPosition 0xfd8e62c: ldr x8,[x0,#0x228]; ldp s0,s1,[x8];
// ldr s2,[x8,#8]; ret (16 bytes, the whole function).
constexpr uint8_t kGetPositionEntry60[] = {
    0x08, 0x14, 0x41, 0xf9, 0x00, 0x05, 0x40, 0x2d,
    0x02, 0x09, 0x40, 0xbd, 0xc0, 0x03, 0x5f, 0xd6,
};

constexpr uint8_t kHeadRotationEntry60[] = {
    0x09, 0x08, 0x40, 0xf9, 0x2a, 0x42, 0x8e, 0x52,
    0x00, 0xe4, 0x00, 0x2f, 0xca, 0x57, 0xb7, 0x72,
    0x2b, 0xa1, 0x43, 0xa9, 0x08, 0x01, 0x0b, 0xcb,
    0x08, 0xfd, 0x43, 0xd3, 0x08, 0x05, 0x00, 0x51,
    0x0c, 0x01, 0x0a, 0x8a,
};

struct Profile {
    const char *name;
    size_t getPositionSlot;
    size_t tickSlot;
    size_t actorEventSlot;
    uintptr_t getPositionRva;
    uintptr_t tickRva;
    uintptr_t actorEventRva;
    uintptr_t headRotationRva;
    const uint8_t *actorEventEntry;
    size_t actorEventEntrySize;
    const uint8_t *getPositionEntry;
    size_t getPositionEntrySize;
    const uint8_t *headRotationEntry;
    size_t headRotationEntrySize;
};

constexpr Profile kProfiles[] = {
    {"1.26.60", kGetPositionVtableSlot60, kTickVtableSlot60, kActorEventVtableSlot60,
     kGetPositionRva60, kTickRva60, kActorEventRva60, kHeadRotationRva60,
     kActorEventEntry60, sizeof(kActorEventEntry60),
     kGetPositionEntry60, sizeof(kGetPositionEntry60),
     kHeadRotationEntry60, sizeof(kHeadRotationEntry60)},
    {"1.21.80", kGetPositionVtableSlot80, kTickVtableSlot80, kActorEventVtableSlot80,
     kGetPositionRva80, kTickRva80, kActorEventRva80, kHeadRotationRva80,
     kActorEventEntry80, sizeof(kActorEventEntry80),
     kGetPositionEntry80, sizeof(kGetPositionEntry80),
     kHeadRotationEntry80, sizeof(kHeadRotationEntry80)},
};

constexpr uint64_t kPlayerStaleMs = 1000;
constexpr uint64_t kHeartbeatMs = 3000;

struct Vec3f {
    float x;
    float y;
    float z;
};

struct Vec2f {
    float x;
    float y;
};

using TickFn = void (*)(void *);
using ActorEventFn = void (*)(void *, int, int);
using GetPositionFn = Vec3f (*)(void *);
using HeadRotationFn = Vec2f (*)(void *);

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};

TickFn g_tickOrig = nullptr;
ActorEventFn g_actorEventOrig = nullptr;
GetPositionFn g_getPosition = nullptr;
HeadRotationFn g_headRotation = nullptr;

std::atomic<float> g_playerX{0.0f};
std::atomic<float> g_playerY{0.0f};
std::atomic<float> g_playerZ{0.0f};
std::atomic<float> g_playerYaw{0.0f};
std::atomic<uint64_t> g_playerAtMs{0};
std::atomic<bool> g_hasPlayer{false};

std::atomic<float> g_deathX{0.0f};
std::atomic<float> g_deathY{0.0f};
std::atomic<float> g_deathZ{0.0f};
std::atomic<uint32_t> g_deathSeq{0};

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

bool matchesEntry(uintptr_t address, const uint8_t *expected, size_t size) {
    return address != 0 &&
           std::memcmp(reinterpret_cast<const void *>(address), expected, size) == 0;
}

bool validPosition(const Vec3f &p) {
    constexpr float kLimit = 3.0e7f;
    return std::isfinite(p.x) && std::isfinite(p.y) && std::isfinite(p.z) &&
           std::fabs(p.x) < kLimit && std::fabs(p.y) < kLimit && std::fabs(p.z) < kLimit;
}

float wrapYaw(float yaw) {
    yaw = std::fmod(yaw, 360.0f);
    if (yaw < 0.0f) {
        yaw += 360.0f;
    }
    return yaw;
}

// LocalPlayer::tick detour: original first, then sample position / head yaw.
void tickDetour(void *self) {
    if (g_tickOrig != nullptr) {
        g_tickOrig(self);
    }
    if (self == nullptr || !g_initialized.load(std::memory_order_acquire) ||
        !g_enabled.load(std::memory_order_relaxed)) {
        return;
    }
    if (g_getPosition == nullptr || g_headRotation == nullptr) {
        return;
    }
    // Both getters are read-only game helpers; the ECS lookup in the head
    // rotation reader can throw while a world is being torn down, so a failed
    // sample simply keeps the previous snapshot.
    try {
        const Vec3f pos = g_getPosition(self);
        if (!validPosition(pos)) {
            return;
        }
        const Vec2f head = g_headRotation(self);
        float yaw = head.x;
        if (!std::isfinite(yaw) || yaw < -720.0f || yaw > 720.0f) {
            return;
        }
        yaw = wrapYaw(yaw);
        g_playerX.store(pos.x, std::memory_order_relaxed);
        g_playerY.store(pos.y, std::memory_order_relaxed);
        g_playerZ.store(pos.z, std::memory_order_relaxed);
        g_playerYaw.store(yaw, std::memory_order_relaxed);
        const uint64_t now = nowMs();
        g_playerAtMs.store(now, std::memory_order_relaxed);
        g_hasPlayer.store(true, std::memory_order_release);

        static thread_local uint64_t lastLogMs = 0;
        if (now - lastLogMs >= kHeartbeatMs) {
            lastLogMs = now;
            const uint32_t seq = g_deathSeq.load(std::memory_order_relaxed);
            if (seq == 0) {
                LOGI("t=%llu player pos=(%.2f, %.2f, %.2f) yaw=%.1f (no death recorded)",
                     static_cast<unsigned long long>(now), pos.x, pos.y, pos.z, yaw);
            } else {
                LOGI("t=%llu player pos=(%.2f, %.2f, %.2f) yaw=%.1f death#%u at "
                     "(%.2f, %.2f, %.2f)",
                     static_cast<unsigned long long>(now), pos.x, pos.y, pos.z, yaw, seq,
                     g_deathX.load(std::memory_order_relaxed),
                     g_deathY.load(std::memory_order_relaxed),
                     g_deathZ.load(std::memory_order_relaxed));
            }
        }
    } catch (...) {
        // keep the previous snapshot
    }
}

// LocalPlayer::handleActorEvent detour: original first, then capture death.
void actorEventDetour(void *self, int eventId, int data) {
    if (g_actorEventOrig != nullptr) {
        g_actorEventOrig(self, eventId, data);
    }
    if (self == nullptr || !g_initialized.load(std::memory_order_acquire) ||
        !g_enabled.load(std::memory_order_relaxed)) {
        return;
    }
    if ((eventId & 0xff) != kActorEventDeath) {
        return;
    }
    const uint64_t now = nowMs();
    const uint64_t at = g_playerAtMs.load(std::memory_order_relaxed);
    if (!g_hasPlayer.load(std::memory_order_acquire) || at == 0 ||
        now - at > kPlayerStaleMs) {
        LOGE("death event (data=%d) ignored: no fresh local player position",
             data);
        return;
    }
    const Vec3f death{g_playerX.load(std::memory_order_relaxed),
                      g_playerY.load(std::memory_order_relaxed),
                      g_playerZ.load(std::memory_order_relaxed)};
    if (!validPosition(death)) {
        LOGE("death event (data=%d) ignored: invalid position", data);
        return;
    }
    g_deathX.store(death.x, std::memory_order_relaxed);
    g_deathY.store(death.y, std::memory_order_relaxed);
    g_deathZ.store(death.z, std::memory_order_relaxed);
    const uint32_t seq = g_deathSeq.load(std::memory_order_relaxed) + 1;
    g_deathSeq.store(seq, std::memory_order_release);
    LOGI("t=%llu death #%u captured at (%.2f, %.2f, %.2f) (ActorEvent id=%d data=%d)",
         static_cast<unsigned long long>(now), seq, death.x, death.y, death.z,
         eventId & 0xff, data);
}

bool installHooks() {
    // Try each byte-verified profile (newest first). Only a build where the
    // anchor, tick, getPosition and head-rotation reader all match is accepted.
    const Profile *profile = nullptr;
    uintptr_t eventTarget = 0;
    uintptr_t tickTarget = 0;
    uintptr_t getPositionTarget = 0;
    uintptr_t headRotationTarget = 0;
    for (const Profile &candidate : kProfiles) {
        const uintptr_t ev = pl::memory::resolveVtableFunction(
            kLocalPlayerTypeName, candidate.actorEventSlot, kModule);
        if (ev == 0 || ev < candidate.actorEventRva ||
            !isExecutable(reinterpret_cast<const void *>(ev)) ||
            !matchesEntry(ev, candidate.actorEventEntry,
                          candidate.actorEventEntrySize)) {
            continue;
        }
        const uintptr_t base = ev - candidate.actorEventRva;
        const uintptr_t tick = pl::memory::resolveVtableFunction(
            kLocalPlayerTypeName, candidate.tickSlot, kModule);
        if (tick == 0 || !isExecutable(reinterpret_cast<const void *>(tick)) ||
            tick != base + candidate.tickRva) {
            continue;
        }
        const uintptr_t pos = pl::memory::resolveVtableFunction(
            kLocalPlayerTypeName, candidate.getPositionSlot, kModule);
        if (pos == 0 || !isExecutable(reinterpret_cast<const void *>(pos)) ||
            pos != base + candidate.getPositionRva ||
            !matchesEntry(pos, candidate.getPositionEntry,
                          candidate.getPositionEntrySize)) {
            continue;
        }
        const uintptr_t head = base + candidate.headRotationRva;
        if (!isExecutable(reinterpret_cast<const void *>(head)) ||
            !matchesEntry(head, candidate.headRotationEntry,
                          candidate.headRotationEntrySize)) {
            continue;
        }
        profile = &candidate;
        eventTarget = ev;
        tickTarget = tick;
        getPositionTarget = pos;
        headRotationTarget = head;
        break;
    }
    if (profile == nullptr) {
        LOGE("DeathPoint: no verified profile matched (1.26.60 / 1.21.80)");
        return false;
    }
    LOGI("DeathPoint profile %s selected", profile->name);

    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                    std::memory_order_acq_rel)) {
        LOGE("DeathPoint hook installation was already attempted and did not complete");
        return false;
    }

    g_getPosition = reinterpret_cast<GetPositionFn>(getPositionTarget);
    g_headRotation = reinterpret_cast<HeadRotationFn>(headRotationTarget);

    const bool tickHooked =
        pl::memory::hook(reinterpret_cast<void *>(tickTarget),
                         reinterpret_cast<void *>(tickDetour),
                         reinterpret_cast<void **>(&g_tickOrig),
                         pl::memory::HookPriority::High) == 0 &&
        g_tickOrig != nullptr;
    if (!tickHooked) {
        LOGE("Failed to install LocalPlayer::tick hook at 0x%" PRIxPTR, tickTarget);
        return false;
    }
    const bool eventHooked =
        pl::memory::hook(reinterpret_cast<void *>(eventTarget),
                         reinterpret_cast<void *>(actorEventDetour),
                         reinterpret_cast<void **>(&g_actorEventOrig),
                         pl::memory::HookPriority::High) == 0 &&
        g_actorEventOrig != nullptr;
    if (!eventHooked) {
        // The tick detour stays installed but inert (g_initialized is false).
        LOGE("Failed to install LocalPlayer::handleActorEvent hook at 0x%" PRIxPTR,
             eventTarget);
        return false;
    }

    LOGI("DeathPoint hooks ready (tick 0x%" PRIxPTR ", event 0x%" PRIxPTR
         ", getPosition 0x%" PRIxPTR ", headRotation 0x%" PRIxPTR ")",
         tickTarget, eventTarget, getPositionTarget, headRotationTarget);
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_DeathPointMod_nativeInit(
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
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_DeathPointMod_nativeSetEnabled(
    JNIEnv *, jclass, jboolean enabled) {
    g_enabled.store(enabled == JNI_TRUE &&
                        g_initialized.load(std::memory_order_acquire),
                    std::memory_order_relaxed);
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_DeathPointMod_nativeIsInitialized(
    JNIEnv *, jclass) {
    return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

/**
 * Fills out[0..8] with the current snapshot and returns 1 when the module is
 * on and the local player sample is fresh, 0 otherwise:
 *   [0..2] player x, y, z (blocks)
 *   [3]    player head yaw (degrees, 0..360, Minecraft convention)
 *   [4..6] death x, y, z (blocks; valid when [7] != 0)
 *   [7]    1 when a death has been recorded this session, else 0
 *   [8]    death sequence number (increments on every captured death)
 */
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_DeathPointMod_nativeFillState(
    JNIEnv *env, jclass, jfloatArray out) {
    if (env == nullptr || out == nullptr ||
        !g_initialized.load(std::memory_order_acquire) ||
        !g_enabled.load(std::memory_order_relaxed)) {
        return 0;
    }
    if (env->GetArrayLength(out) < 9) {
        return 0;
    }
    const uint64_t now = nowMs();
    const uint64_t at = g_playerAtMs.load(std::memory_order_relaxed);
    if (!g_hasPlayer.load(std::memory_order_acquire) || at == 0 ||
        now - at > kPlayerStaleMs) {
        return 0;
    }
    float values[9];
    values[0] = g_playerX.load(std::memory_order_relaxed);
    values[1] = g_playerY.load(std::memory_order_relaxed);
    values[2] = g_playerZ.load(std::memory_order_relaxed);
    values[3] = g_playerYaw.load(std::memory_order_relaxed);
    values[4] = g_deathX.load(std::memory_order_relaxed);
    values[5] = g_deathY.load(std::memory_order_relaxed);
    values[6] = g_deathZ.load(std::memory_order_relaxed);
    const uint32_t seq = g_deathSeq.load(std::memory_order_acquire);
    values[7] = seq > 0 ? 1.0f : 0.0f;
    values[8] = static_cast<float>(seq);
    env->SetFloatArrayRegion(out, 0, 9, values);
    return 1;
}

}  // extern "C"
