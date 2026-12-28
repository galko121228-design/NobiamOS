// Potion effect HUD for the in-game overlay.
//
// The module mirrors the game's own read path instead of inventing one (verified on
// Minecraft 1.21.80 libminecraftpe.so):
//
//   HudMobEffectsRenderer::render(self, arg1, provider, layout, unused, alphaState)
//     (RTTI "21HudMobEffectsRenderer", vtable slot 17 -> 0x05f8fea0)
//     provider->vtable[+0x108](provider)            -> Actor* (local player)
//     FUN_0b083e54(actor)                           -> std::vector<MobEffectInstance>*
//                                                       [begin, end, cap], stride 0x80 per id
//     MobEffectInstance +0x00 id, +0x04 duration ticks (-1 = infinite), +0x20 amplifier
//     FUN_0ac82d44(id)                              -> MobEffect* definition (1..36, else null)
//     MobEffect +0x10..+0x1c RGBA floats, +0x88 bit 31 = hidden gate (0 = shown)
//
// render() runs every frame while the HUD is alive. We call the original first and only read
// memory afterwards, so nothing the game displays can change.
//
// Safety:
//   * the hook is installed at most once per process and only after the renderer vtable slot,
//     the effect-vector resolver, the effect-definition lookup and the display gate were
//     resolved and byte-verified; otherwise PotionMod.init() fails closed;
//   * the effect vector is bounds-checked (aligned begin/end, cap >= end, stride 0x80, ids 1..36);
//     like the vanilla renderer we require a non-zero slot id, and additionally require it to
//     equal the slot index so a stale or corrupted slot can never be paired with the wrong
//     effect definition;
//   * rendering never waits for the UI thread: a busy snapshot lock simply skips that frame;
//   * no game function is called from JNI; nativeFillEffects() only copies the cached snapshot.
#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cinttypes>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <ctime>
#include <mutex>
#include <span>
#include <string>
#include <string_view>

#include "pl/memory/Hook.hpp"
#include "pl/memory/Signature.hpp"
#include "pl/memory/Vtable.hpp"
#include "potion/potion_core.h"

#define LOG_TAG "LeviPotion"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

using namespace potion;

constexpr std::string_view kModule = "libminecraftpe.so";

// Itanium RTTI name of the renderer, including its length prefix.
constexpr std::string_view kRendererTypeName = "21HudMobEffectsRenderer";
constexpr size_t kRenderVtableSlot = 17;

// ---- 1.21.80 profile ----
// provider->getLocalPlayer() (same accessor the armor HUD uses).
constexpr size_t kProviderActorSlot80 = 0x108 / sizeof(void *);

// MobEffectInstance is a fixed 0x80-byte slot inside the actor's effect vector, indexed by id.
constexpr size_t kEffectVectorStride80 = 0x80;
constexpr size_t kEffectInstanceDurationOffset80 = 0x04;   // FUN_0ac841b8: ldr w0, [x0, #4]
constexpr size_t kEffectInstanceAmplifierOffset80 = 0x20;  // FUN_0ac84254: ldr w0, [x0, #0x20]
constexpr size_t kEffectDefColorOffset80 = 0x10;           // MobEffect ctor: RGBA floats +0x10..+0x1c

// HudMobEffectsRenderer::render prologue (0x05f8fea0): SIMD saves, stp x29/x30, add x29, sp, #0x10
// and the saved callee registers. All six integer argument registers x0..x5 are preserved.
constexpr uint8_t kRenderEntry80[] = {
    0xef, 0x3b, 0xb6, 0x6d, 0xed, 0x33, 0x01, 0x6d, 0xeb, 0x2b, 0x02, 0x6d, 0xe9, 0x23, 0x03, 0x6d,
    0xfd, 0x7b, 0x04, 0xa9, 0xfd, 0x03, 0x01, 0x91, 0xfc, 0x6f, 0x05, 0xa9, 0xfa, 0x67, 0x06, 0xa9,
    0xf8, 0x5f, 0x07, 0xa9};
// Pack19 pattern for the same function (offset +0x10, 32 bytes); covers the remaining saved
// registers and the 0x15c0-byte frame allocation. Verified byte-for-byte in 1.21.80.
constexpr uint8_t kRenderBodyPattern80[] = {
    0xfd, 0x7b, 0x04, 0xa9, 0xfd, 0x03, 0x01, 0x91, 0xfc, 0x6f, 0x05, 0xa9, 0xfa, 0x67, 0x06, 0xa9,
    0xf8, 0x5f, 0x07, 0xa9, 0xf6, 0x57, 0x08, 0xa9, 0xf4, 0x4f, 0x09, 0xa9, 0xff, 0xc3, 0x15, 0xd1};
constexpr size_t kRenderBodyPatternOffset = 0x10;

// FUN_0b083e54(actor) -> std::vector<MobEffectInstance>*:
//   stp x29,x30; mov x29,sp; bl FUN_0b084268; cbz x0, trap; ldp x29,x30; ret; bl trap
// Returns the vector pointer in x0; traps only when the actor has no mob-effects component
// (the same precondition the vanilla renderer relies on).
constexpr char kGetEffectsSignature80[] =
    "fd 7b bf a9 fd 03 00 91 03 01 00 94 60 00 00 b4 "
    "fd 7b c1 a8 c0 03 5f d6 7d da 68 96";
constexpr uint8_t kGetEffectsEntry80[] = {
    0xfd, 0x7b, 0xbf, 0xa9, 0xfd, 0x03, 0x00, 0x91, 0x03, 0x01, 0x00, 0x94, 0x60, 0x00,
    0x00, 0xb4, 0xfd, 0x7b, 0xc1, 0xa8, 0xc0, 0x03, 0x5f, 0xd6, 0x7d, 0xda, 0x68, 0x96};

// FUN_0ac82d44(id) -> MobEffect*: cmp w0,#0x24; b.ls load; mov x0,xzr; ret;
// load: adrp/add &DAT_0ed98040; ldr x0,[x8,w0,uxtw #3]; ret. Occurrence count in 1.21.80: 1.
constexpr char kGetEffectDefSignature80[] =
    "1f 90 00 71 69 00 00 54 e0 03 1f aa c0 03 5f d6 "
    "a8 08 02 d0 08 01 01 91 00 59 60 f8 c0 03 5f d6";
constexpr uint8_t kGetEffectDefEntry80[] = {
    0x1f, 0x90, 0x00, 0x71, 0x69, 0x00, 0x00, 0x54, 0xe0, 0x03, 0x1f, 0xaa, 0xc0, 0x03, 0x5f, 0xd6,
    0xa8, 0x08, 0x02, 0xd0, 0x08, 0x01, 0x01, 0x91, 0x00, 0x59, 0x60, 0xf8, 0xc0, 0x03, 0x5f, 0xd6};

// FUN_0ac8389c(effect) -> 1 when the definition is visible:
//   ldr w8,[x0,#0x88]; mvn w8,w8; lsr w0,w8,#0x1f; ret (bit 31 clear = shown).
// Occurrence count in 1.21.80: 1.
constexpr char kIsDisplayedSignature80[] =
    "08 88 40 b9 e8 03 28 2a 00 7d 1f 53 c0 03 5f d6";
constexpr uint8_t kIsDisplayedEntry80[] = {
    0x08, 0x88, 0x40, 0xb9, 0xe8, 0x03, 0x28, 0x2a, 0x00, 0x7d, 0x1f, 0x53, 0xc0, 0x03, 0x5f, 0xd6};

// ---- 1.26.60 profile (libminecraftpe.so 1.26.60.4) ----
// HudMobEffectsRenderer::render at slot 17 -> 0x9a1fae8 (0x165c bytes). It reads the actor
// through provider vtable slot 0xf8/8 = 31, resolves the effect vector through the ECS
// component lookup 0xfdad2f0 (three identical copies exist: 0xfa86180, 0xfdac81c, 0xfdad2f0),
// iterates 0xa0-byte slots from index 1 (slot 0 is the sentinel at &0x141d8a40), looks up the
// definition via 0x10101a80 (cmp w0,#0x26; table at 0x141d8908), gates it through
// 0x101025bc (same 16-byte body as 1.21.80) and reads duration via 0x10102e60
// (ldr w0,[x0,#4]). The amplifier offset +0x20 is verified by the potency formatter at
// 0x1010366c (ldr w8,[x21,#0x20]; sub w8,w8,#1; cmp w8,#4) and the accessor at 0x10102efc.
// The MobEffect constructor at 0x100fc9e0 stores RGBA floats at +0x10..+0x1c and the hidden
// gate at +0x88 (bit 31 set = hidden), identical to 1.21.80.
constexpr size_t kProviderActorSlot60 = 0xf8 / sizeof(void *);
constexpr size_t kEffectVectorStride60 = 0xa0;
constexpr size_t kEffectInstanceDurationOffset60 = 0x04;
constexpr size_t kEffectInstanceAmplifierOffset60 = 0x20;
constexpr size_t kEffectDefColorOffset60 = 0x10;

constexpr uintptr_t kRenderRva60 = 0x9a1fae8;
constexpr uintptr_t kGetEffectsRva60 = 0xfdad2f0;
constexpr uintptr_t kGetEffectDefRva60 = 0x10101a80;
constexpr uintptr_t kIsDisplayedRva60 = 0x101025bc;

constexpr uint8_t kRenderEntry60[] = {
    0xef, 0x3b, 0xb6, 0x6d, 0xed, 0x33, 0x01, 0x6d, 0xeb, 0x2b, 0x02, 0x6d, 0xe9, 0x23, 0x03, 0x6d,
    0xfd, 0x7b, 0x04, 0xa9, 0xfc, 0x6f, 0x05, 0xa9, 0xfa, 0x67, 0x06, 0xa9, 0xf8, 0x5f, 0x07, 0xa9,
    0xf6, 0x57, 0x08, 0xa9, 0xf4, 0x4f, 0x09, 0xa9, 0xfd, 0x03, 0x01, 0x91, 0xff, 0x03, 0x17, 0xd1,
    0x5c, 0xd0, 0x3b, 0xd5, 0xf3, 0x03, 0x02, 0xaa};
constexpr uint8_t kRenderBodyPattern60[] = {
    0xfd, 0x7b, 0x04, 0xa9, 0xfc, 0x6f, 0x05, 0xa9, 0xfa, 0x67, 0x06, 0xa9, 0xf8, 0x5f, 0x07, 0xa9,
    0xf6, 0x57, 0x08, 0xa9, 0xf4, 0x4f, 0x09, 0xa9, 0xfd, 0x03, 0x01, 0x91, 0xff, 0x03, 0x17, 0xd1,
    0x5c, 0xd0, 0x3b, 0xd5, 0xf3, 0x03, 0x02, 0xaa};
// Full 0xd0-byte body of the ECS mob-effects component resolver (returns the vector in x0).
constexpr uint8_t kGetEffectsEntry60[] = {
    0xfd, 0x7b, 0xbf, 0xa9, 0xfd, 0x03, 0x00, 0x91, 0x09, 0x08, 0x40, 0xf9, 0x0a, 0xaa, 0x96, 0x52,
    0x2a, 0xd4, 0xbc, 0x72, 0x2b, 0xa1, 0x43, 0xa9, 0x08, 0x01, 0x0b, 0xcb, 0x08, 0xfd, 0x43, 0xd3,
    0x08, 0x05, 0x00, 0x51, 0x0c, 0x01, 0x0a, 0x8a, 0x08, 0x18, 0x40, 0xb9, 0x6b, 0x0d, 0x0c, 0x8b,
    0x2c, 0x29, 0x40, 0xf9, 0x6b, 0x01, 0x40, 0xf9, 0x7f, 0x05, 0x00, 0xb1, 0x80, 0x04, 0x00, 0x54,
    0x8b, 0x15, 0x0b, 0x8b, 0x6d, 0x09, 0x40, 0xb9, 0xbf, 0x01, 0x0a, 0x6b, 0x41, 0xff, 0xff, 0x54,
    0x29, 0x2d, 0x40, 0xf9, 0x7f, 0x01, 0x09, 0xeb, 0xa0, 0x03, 0x00, 0x54, 0x69, 0x09, 0x40, 0xf9,
    0x69, 0x03, 0x00, 0xb4, 0x2a, 0xb1, 0x40, 0xa9, 0x0b, 0x45, 0x4b, 0xd3, 0x8c, 0x01, 0x0a, 0xcb,
    0x7f, 0x0d, 0x8c, 0xeb, 0xc2, 0x02, 0x00, 0x54, 0x4a, 0x79, 0x6b, 0xf8, 0x8a, 0x02, 0x00, 0xb4,
    0x0b, 0x45, 0x40, 0x92, 0x08, 0x35, 0x0e, 0x12, 0x6b, 0x29, 0x40, 0x92, 0x4a, 0x79, 0x6b, 0xb8,
    0xeb, 0x43, 0x1f, 0x32, 0x48, 0x01, 0x08, 0x4a, 0x1f, 0x01, 0x0b, 0x6b, 0x88, 0x01, 0x00, 0x54,
    0x48, 0xfd, 0x44, 0xd3, 0x29, 0x29, 0x40, 0xf9, 0x08, 0x29, 0x7d, 0x92, 0x28, 0x69, 0x68, 0xf8,
    0xe8, 0x00, 0x00, 0xb4, 0x49, 0x45, 0x40, 0x92, 0x0a, 0x03, 0x80, 0x52, 0x29, 0x19, 0x40, 0x92,
    0x20, 0x21, 0xaa, 0x9b, 0xfd, 0x7b, 0xc1, 0xa8, 0xc0, 0x03, 0x5f, 0xd6, 0xeb, 0xdd, 0x2b, 0x96};
// Whole 0x20-byte definition lookup (cmp w0,#0x26; else table[id] at 0x141d8908).
constexpr uint8_t kGetEffectDefEntry60[] = {
    0x1f, 0x98, 0x00, 0x71, 0x69, 0x00, 0x00, 0x54, 0xe0, 0x03, 0x1f, 0xaa, 0xc0, 0x03, 0x5f, 0xd6,
    0xa8, 0x06, 0x02, 0xf0, 0x08, 0x21, 0x24, 0x91, 0x00, 0x59, 0x60, 0xf8, 0xc0, 0x03, 0x5f, 0xd6};
// Whole 0x10-byte hidden-gate test (bit 31 clear = shown), identical body to 1.21.80.
constexpr uint8_t kIsDisplayedEntry60[] = {
    0x08, 0x88, 0x40, 0xb9, 0xe8, 0x03, 0x28, 0x2a, 0x00, 0x7d, 0x1f, 0x53, 0xc0, 0x03, 0x5f, 0xd6};

struct Profile {
    const char *name;
    uintptr_t renderRva;      // 0 = resolve helper functions by signature (1.21.80)
    uintptr_t getEffectsRva;
    uintptr_t getEffectDefRva;
    uintptr_t isDisplayedRva;
    const uint8_t *renderEntry;
    size_t renderEntrySize;
    const uint8_t *renderBody;
    size_t renderBodySize;
    size_t renderBodyOffset;
    const uint8_t *getEffectsEntry;
    size_t getEffectsEntrySize;
    const uint8_t *getEffectDefEntry;
    size_t getEffectDefEntrySize;
    const uint8_t *isDisplayedEntry;
    size_t isDisplayedEntrySize;
    size_t providerActorSlot;
    size_t effectVectorStride;
    size_t durationOffset;
    size_t amplifierOffset;
    size_t colorOffset;
};

// Newest first. A profile is accepted only when the anchor renderer and every helper
// match byte-for-byte.
constexpr Profile kProfiles[] = {
    {"1.26.60", kRenderRva60, kGetEffectsRva60, kGetEffectDefRva60, kIsDisplayedRva60,
     kRenderEntry60, sizeof(kRenderEntry60),
     kRenderBodyPattern60, sizeof(kRenderBodyPattern60), kRenderBodyPatternOffset,
     kGetEffectsEntry60, sizeof(kGetEffectsEntry60),
     kGetEffectDefEntry60, sizeof(kGetEffectDefEntry60),
     kIsDisplayedEntry60, sizeof(kIsDisplayedEntry60),
     kProviderActorSlot60, kEffectVectorStride60, kEffectInstanceDurationOffset60,
     kEffectInstanceAmplifierOffset60, kEffectDefColorOffset60},
    {"1.21.80", 0, 0, 0, 0,
     kRenderEntry80, sizeof(kRenderEntry80),
     kRenderBodyPattern80, sizeof(kRenderBodyPattern80), kRenderBodyPatternOffset,
     kGetEffectsEntry80, sizeof(kGetEffectsEntry80),
     kGetEffectDefEntry80, sizeof(kGetEffectDefEntry80),
     kIsDisplayedEntry80, sizeof(kIsDisplayedEntry80),
     kProviderActorSlot80, kEffectVectorStride80, kEffectInstanceDurationOffset80,
     kEffectInstanceAmplifierOffset80, kEffectDefColorOffset80},
};

// Active profile geometry, chosen once at install time.
size_t g_providerActorSlot = kProviderActorSlot80;
size_t g_effectVectorStride = kEffectVectorStride80;
size_t g_effectInstanceDurationOffset = kEffectInstanceDurationOffset80;
size_t g_effectInstanceAmplifierOffset = kEffectInstanceAmplifierOffset80;
size_t g_effectDefColorOffset = kEffectDefColorOffset80;

constexpr uint32_t kCaptureIntervalMs = 100;  // effect timers are in 50 ms ticks

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};
std::atomic<uint64_t> g_lastCaptureMs{0};
std::atomic<bool> g_loggedFirstEffect{false};

// The 12-parameter decompiler signature is an artifact: only x0..x5 are read by the function
// (x0 = this, x1 = arg1, x2 = provider, x3 = layout, x4 = unused, x5 = alpha state struct).
// Keep all six pointer arguments so the original call is forwarded unchanged.
using RenderFn = void (*)(void *, void *, void *, void *, void *, void *);
using GetEffectsFn = void *(*)(void *);
using GetEffectDefFn = void *(*)(uint32_t);
using IsDisplayedFn = uint32_t (*)(void *);

RenderFn g_renderOrig = nullptr;
GetEffectsFn g_getEffects = nullptr;
GetEffectDefFn g_getEffectDef = nullptr;
IsDisplayedFn g_isDisplayed = nullptr;

std::mutex g_snapshotMutex;
Snapshot g_snapshot;
bool g_haveSnapshot = false;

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

void publish(const RawEffect *raw, int count) {
    const Snapshot snapshot = makeSnapshot(raw, static_cast<std::size_t>(std::max(0, count)), nowMs());
    std::unique_lock<std::mutex> lock(g_snapshotMutex, std::try_to_lock);
    if (!lock.owns_lock()) {
        return;  // the UI thread is reading right now; keep the previous frame
    }
    g_snapshot = snapshot;
    g_haveSnapshot = true;
}

void capture(void *provider) {
    RawEffect raw[kMaxEffects];
    int count = 0;

    void *actor = nullptr;
    void **providerVtable = *reinterpret_cast<void ***>(provider);
    if (providerVtable != nullptr) {
        auto getActor = reinterpret_cast<void *(*)(void *)>(providerVtable[g_providerActorSlot]);
        if (getActor != nullptr) {
            actor = getActor(provider);
        }
    }

    if (actor != nullptr && g_getEffects != nullptr && g_getEffectDef != nullptr &&
        g_isDisplayed != nullptr) {
        void *vector = g_getEffects(actor);
        if (vector != nullptr) {
            uintptr_t begin = 0;
            uintptr_t end = 0;
            uintptr_t capacity = 0;
            std::memcpy(&begin, static_cast<uint8_t *>(vector) + 0x00, sizeof(begin));
            std::memcpy(&end, static_cast<uint8_t *>(vector) + 0x08, sizeof(end));
            std::memcpy(&capacity, static_cast<uint8_t *>(vector) + 0x10, sizeof(capacity));

            const bool sane = begin != 0 && end > begin && capacity >= end &&
                              (begin & 0x7u) == 0 && (end & 0x7u) == 0;
            if (sane) {
                const uintptr_t bytes = end - begin;
                const size_t slots = static_cast<size_t>(bytes / g_effectVectorStride);
                const size_t limit = std::min<size_t>(slots, static_cast<size_t>(kMaxEffectId + 1));
                for (size_t id = 1; id < limit && count < kMaxEffects; ++id) {
                    const uint8_t *slot =
                        reinterpret_cast<const uint8_t *>(begin) + id * g_effectVectorStride;

                    // FUN_0ac84adc(slot, sentinel) is `*(u32*)slot != *(u32*)sentinel` (slot 0 is
                    // the sentinel with id 0). The vector is indexed by effect id, so a live slot
                    // stores its own index; requiring that is strictly stronger than vanilla.
                    uint32_t slotId = 0;
                    std::memcpy(&slotId, slot + 0x00, sizeof(slotId));
                    if (slotId != id) {
                        continue;
                    }

                    void *effectDef = g_getEffectDef(static_cast<uint32_t>(id));
                    if (effectDef == nullptr) {
                        continue;
                    }
                    if ((g_isDisplayed(effectDef) & 1u) == 0u) {
                        continue;
                    }

                    int32_t duration = 0;
                    int32_t amplifier = 0;
                    float rgba[4] = {0.0f, 0.0f, 0.0f, 0.0f};
                    std::memcpy(&duration, slot + g_effectInstanceDurationOffset, sizeof(duration));
                    std::memcpy(&amplifier, slot + g_effectInstanceAmplifierOffset,
                                sizeof(amplifier));
                    std::memcpy(rgba,
                                static_cast<const uint8_t *>(effectDef) + g_effectDefColorOffset,
                                sizeof(rgba));

                    RawEffect &effect = raw[count++];
                    effect.id = static_cast<uint32_t>(id);
                    effect.durationTicks = duration;
                    effect.amplifier = amplifier;
                    effect.r = rgba[0];
                    effect.g = rgba[1];
                    effect.b = rgba[2];
                    effect.a = rgba[3];
                    effect.hasColor = true;
                }
            }
        }
    }

    if (count > 0 && !g_loggedFirstEffect.exchange(true, std::memory_order_relaxed)) {
        LOGI("first effect read: count=%d first id=%u duration=%d amplifier=%d",
             count, static_cast<unsigned>(raw[0].id), raw[0].durationTicks, raw[0].amplifier);
    }

    publish(raw, count);
}

void renderDetour(void *self, void *arg1, void *provider, void *layout, void *unused,
                  void *alphaState) {
    if (g_renderOrig != nullptr) {
        g_renderOrig(self, arg1, provider, layout, unused, alphaState);
    }
    if (!g_enabled.load(std::memory_order_relaxed) || provider == nullptr) {
        return;
    }

    // The hook runs on the render thread, so the read must stay cheap and must never block.
    const uint64_t now = nowMs();
    uint64_t last = g_lastCaptureMs.load(std::memory_order_relaxed);
    if (now - last < kCaptureIntervalMs ||
        !g_lastCaptureMs.compare_exchange_strong(last, now, std::memory_order_relaxed)) {
        return;
    }

    try {
        capture(provider);
    } catch (...) {
        // A component lookup can throw while the world is being torn down; a missing sample is
        // harmless because the UI treats old snapshots as unavailable.
    }
}

bool installHook() {
    // Try each byte-verified profile (newest first).
    const Profile *profile = nullptr;
    uintptr_t render = 0;
    uintptr_t getEffects = 0;
    uintptr_t getEffectDef = 0;
    uintptr_t isDisplayed = 0;

    for (const Profile &candidate : kProfiles) {
        const uintptr_t r = pl::memory::resolveVtableFunction(
            kRendererTypeName, kRenderVtableSlot, kModule);
        if (r == 0 || !isExecutable(reinterpret_cast<const void *>(r)) ||
            !matchesEntry(r, candidate.renderEntry, candidate.renderEntrySize) ||
            !matchesEntry(r + candidate.renderBodyOffset, candidate.renderBody,
                          candidate.renderBodySize)) {
            continue;
        }

        uintptr_t effects = 0;
        uintptr_t def = 0;
        uintptr_t gate = 0;
        if (candidate.renderRva != 0) {
            if (r < candidate.renderRva) {
                continue;
            }
            const uintptr_t base = r - candidate.renderRva;
            effects = base + candidate.getEffectsRva;
            def = base + candidate.getEffectDefRva;
            gate = base + candidate.isDisplayedRva;
        } else {
            const std::array<std::string, 3> signatures{
                std::string(kGetEffectsSignature80), std::string(kGetEffectDefSignature80),
                std::string(kIsDisplayedSignature80)};
            const auto found =
                pl::memory::resolveSignatures(std::span<const std::string>(signatures), kModule);
            const auto lookup = [&found](const char *signature) -> uintptr_t {
                const auto it = found.find(signature);
                return it == found.end() ? 0 : it->second;
            };
            effects = lookup(kGetEffectsSignature80);
            def = lookup(kGetEffectDefSignature80);
            gate = lookup(kIsDisplayedSignature80);
        }

        if (effects == 0 || !isExecutable(reinterpret_cast<const void *>(effects)) ||
            !matchesEntry(effects, candidate.getEffectsEntry, candidate.getEffectsEntrySize)) {
            continue;
        }
        if (def == 0 || !isExecutable(reinterpret_cast<const void *>(def)) ||
            !matchesEntry(def, candidate.getEffectDefEntry, candidate.getEffectDefEntrySize)) {
            continue;
        }
        if (gate == 0 || !isExecutable(reinterpret_cast<const void *>(gate)) ||
            !matchesEntry(gate, candidate.isDisplayedEntry, candidate.isDisplayedEntrySize)) {
            continue;
        }

        profile = &candidate;
        render = r;
        getEffects = effects;
        getEffectDef = def;
        isDisplayed = gate;
        break;
    }
    if (profile == nullptr) {
        LOGE("potion HUD: no verified profile matched (1.26.60 / 1.21.80); render slot %zu at 0x%"
             PRIxPTR,
             kRenderVtableSlot,
             pl::memory::resolveVtableFunction(kRendererTypeName, kRenderVtableSlot, kModule));
        return false;
    }

    // The first actual hook call is not retryable: if it half-succeeds, a second attempt could
    // stack a detour on an already patched prologue.
    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true, std::memory_order_acq_rel)) {
        LOGE("potion hook installation was already attempted and did not complete");
        return false;
    }

    g_providerActorSlot = profile->providerActorSlot;
    g_effectVectorStride = profile->effectVectorStride;
    g_effectInstanceDurationOffset = profile->durationOffset;
    g_effectInstanceAmplifierOffset = profile->amplifierOffset;
    g_effectDefColorOffset = profile->colorOffset;
    g_getEffects = reinterpret_cast<GetEffectsFn>(getEffects);
    g_getEffectDef = reinterpret_cast<GetEffectDefFn>(getEffectDef);
    g_isDisplayed = reinterpret_cast<IsDisplayedFn>(isDisplayed);
    if (pl::memory::hook(reinterpret_cast<void *>(render), reinterpret_cast<void *>(renderDetour),
                         reinterpret_cast<void **>(&g_renderOrig),
                         pl::memory::HookPriority::High) != 0 ||
        g_renderOrig == nullptr) {
        LOGE("Failed to install HudMobEffectsRenderer::render hook at 0x%" PRIxPTR, render);
        g_getEffects = nullptr;
        g_getEffectDef = nullptr;
        g_isDisplayed = nullptr;
        return false;
    }

    LOGI("potion HUD profile %s selected (render 0x%" PRIxPTR ", effects 0x%" PRIxPTR
         ", def 0x%" PRIxPTR ", gate 0x%" PRIxPTR ")",
         profile->name, render, getEffects, getEffectDef, isDisplayed);
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_PotionMod_nativeInit(JNIEnv *, jclass) {
    if (g_initialized.load(std::memory_order_acquire)) {
        g_enabled.store(true, std::memory_order_relaxed);
        return JNI_TRUE;
    }
    if (g_installAttempted.load(std::memory_order_acquire)) {
        // A previous attempt already patched (or half-patched) the vtable slot; never hook twice.
        return JNI_FALSE;
    }
    if (!installHook()) {
        return JNI_FALSE;
    }

    g_initialized.store(true, std::memory_order_release);
    g_enabled.store(true, std::memory_order_relaxed);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_PotionMod_nativeSetEnabled(JNIEnv *, jclass,
                                                                              jboolean enabled) {
    g_enabled.store(enabled == JNI_TRUE && g_initialized.load(std::memory_order_acquire),
                    std::memory_order_relaxed);
    if (enabled == JNI_TRUE) {
        // Drop the sampling throttle so the very next hook call reads the game state: the panel
        // shows what is already equipped / active right after it is switched on.
        g_lastCaptureMs.store(0, std::memory_order_relaxed);
    }
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_PotionMod_nativeIsInitialized(JNIEnv *,
                                                                                 jclass) {
    return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

// out layout, five ints per effect: id, durationTicks (-1 = infinite), amplifier (0-based),
// colorArgb (0xFFRRGGBB when flags bit 1 is set), flags (bit 0 infinite, bit 1 colour valid).
// Returns the number of effects, or -1 when the module is off or the snapshot is stale.
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_PotionMod_nativeFillEffects(JNIEnv *env,
                                                                               jclass,
                                                                               jintArray out) {
    Effect effects[kMaxEffects];
    int count = 0;
    bool ready = false;

    {
        std::lock_guard<std::mutex> lock(g_snapshotMutex);
        if (g_haveSnapshot && g_initialized.load(std::memory_order_relaxed) &&
            g_enabled.load(std::memory_order_relaxed) &&
            !isStale(g_snapshot.capturedAtMs, nowMs())) {
            count = std::max(0, std::min(g_snapshot.count, static_cast<int>(kMaxEffects)));
            for (int i = 0; i < count; ++i) {
                effects[i] = g_snapshot.effects[i];
            }
            ready = true;
        }
    }

    constexpr int kValuesPerEffect = 5;
    jint values[kMaxEffects * kValuesPerEffect] = {};
    if (ready) {
        for (int i = 0; i < count; ++i) {
            const Effect &effect = effects[i];
            values[i * kValuesPerEffect + 0] = static_cast<jint>(effect.id);
            values[i * kValuesPerEffect + 1] =
                effect.infinite ? -1 : static_cast<jint>(effect.durationTicks);
            values[i * kValuesPerEffect + 2] = static_cast<jint>(effect.amplifier);
            values[i * kValuesPerEffect + 3] =
                effect.hasColor ? static_cast<jint>(effect.colorArgb) : 0;
            values[i * kValuesPerEffect + 4] =
                (effect.infinite ? 1 : 0) | (effect.hasColor ? 2 : 0);
        }
    }

    if (out != nullptr &&
        env->GetArrayLength(out) >= static_cast<jsize>(kMaxEffects * kValuesPerEffect)) {
        env->SetIntArrayRegion(out, 0, static_cast<jsize>(kMaxEffects * kValuesPerEffect), values);
    }
    return ready ? count : -1;
}

}  // extern "C"
