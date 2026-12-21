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

// provider->getLocalPlayer() (same accessor the armor HUD uses).
constexpr size_t kProviderActorSlot = 0x108 / sizeof(void *);

// MobEffectInstance is a fixed 0x80-byte slot inside the actor's effect vector, indexed by id.
constexpr size_t kEffectVectorStride = 0x80;
constexpr size_t kEffectInstanceDurationOffset = 0x04;   // FUN_0ac841b8: ldr w0, [x0, #4]
constexpr size_t kEffectInstanceAmplifierOffset = 0x20;  // FUN_0ac84254: ldr w0, [x0, #0x20]
constexpr size_t kEffectDefColorOffset = 0x10;           // MobEffect ctor: RGBA floats +0x10..+0x1c

constexpr uint32_t kCaptureIntervalMs = 100;  // effect timers are in 50 ms ticks

// HudMobEffectsRenderer::render prologue (0x05f8fea0): SIMD saves, stp x29/x30, add x29, sp, #0x10
// and the saved callee registers. All six integer argument registers x0..x5 are preserved.
constexpr uint8_t kRenderEntry[] = {
    0xef, 0x3b, 0xb6, 0x6d, 0xed, 0x33, 0x01, 0x6d, 0xeb, 0x2b, 0x02, 0x6d, 0xe9, 0x23, 0x03, 0x6d,
    0xfd, 0x7b, 0x04, 0xa9, 0xfd, 0x03, 0x01, 0x91, 0xfc, 0x6f, 0x05, 0xa9, 0xfa, 0x67, 0x06, 0xa9,
    0xf8, 0x5f, 0x07, 0xa9};
// Pack19 pattern for the same function (offset +0x10, 32 bytes); covers the remaining saved
// registers and the 0x15c0-byte frame allocation. Verified byte-for-byte in 1.21.80.
constexpr uint8_t kRenderBodyPattern[] = {
    0xfd, 0x7b, 0x04, 0xa9, 0xfd, 0x03, 0x01, 0x91, 0xfc, 0x6f, 0x05, 0xa9, 0xfa, 0x67, 0x06, 0xa9,
    0xf8, 0x5f, 0x07, 0xa9, 0xf6, 0x57, 0x08, 0xa9, 0xf4, 0x4f, 0x09, 0xa9, 0xff, 0xc3, 0x15, 0xd1};
constexpr size_t kRenderBodyPatternOffset = 0x10;

// FUN_0b083e54(actor) -> std::vector<MobEffectInstance>*:
//   stp x29,x30; mov x29,sp; bl FUN_0b084268; cbz x0, trap; ldp x29,x30; ret; bl trap
// Returns the vector pointer in x0; traps only when the actor has no mob-effects component
// (the same precondition the vanilla renderer relies on).
constexpr char kGetEffectsSignature[] =
    "fd 7b bf a9 fd 03 00 91 03 01 00 94 60 00 00 b4 "
    "fd 7b c1 a8 c0 03 5f d6 7d da 68 96";
constexpr uint8_t kGetEffectsEntry[] = {
    0xfd, 0x7b, 0xbf, 0xa9, 0xfd, 0x03, 0x00, 0x91, 0x03, 0x01, 0x00, 0x94, 0x60, 0x00,
    0x00, 0xb4, 0xfd, 0x7b, 0xc1, 0xa8, 0xc0, 0x03, 0x5f, 0xd6, 0x7d, 0xda, 0x68, 0x96};

// FUN_0ac82d44(id) -> MobEffect*: cmp w0,#0x24; b.ls load; mov x0,xzr; ret;
// load: adrp/add &DAT_0ed98040; ldr x0,[x8,w0,uxtw #3]; ret. Occurrence count in 1.21.80: 1.
constexpr char kGetEffectDefSignature[] =
    "1f 90 00 71 69 00 00 54 e0 03 1f aa c0 03 5f d6 "
    "a8 08 02 d0 08 01 01 91 00 59 60 f8 c0 03 5f d6";
constexpr uint8_t kGetEffectDefEntry[] = {
    0x1f, 0x90, 0x00, 0x71, 0x69, 0x00, 0x00, 0x54, 0xe0, 0x03, 0x1f, 0xaa, 0xc0, 0x03, 0x5f, 0xd6,
    0xa8, 0x08, 0x02, 0xd0, 0x08, 0x01, 0x01, 0x91, 0x00, 0x59, 0x60, 0xf8, 0xc0, 0x03, 0x5f, 0xd6};

// FUN_0ac8389c(effect) -> 1 when the definition is visible:
//   ldr w8,[x0,#0x88]; mvn w8,w8; lsr w0,w8,#0x1f; ret (bit 31 clear = shown).
// Occurrence count in 1.21.80: 1.
constexpr char kIsDisplayedSignature[] =
    "08 88 40 b9 e8 03 28 2a 00 7d 1f 53 c0 03 5f d6";
constexpr uint8_t kIsDisplayedEntry[] = {
    0x08, 0x88, 0x40, 0xb9, 0xe8, 0x03, 0x28, 0x2a, 0x00, 0x7d, 0x1f, 0x53, 0xc0, 0x03, 0x5f, 0xd6};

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
        auto getActor = reinterpret_cast<void *(*)(void *)>(providerVtable[kProviderActorSlot]);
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
                const size_t slots = static_cast<size_t>(bytes / kEffectVectorStride);
                const size_t limit = std::min<size_t>(slots, static_cast<size_t>(kMaxEffectId + 1));
                for (size_t id = 1; id < limit && count < kMaxEffects; ++id) {
                    const uint8_t *slot =
                        reinterpret_cast<const uint8_t *>(begin) + id * kEffectVectorStride;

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
                    std::memcpy(&duration, slot + kEffectInstanceDurationOffset, sizeof(duration));
                    std::memcpy(&amplifier, slot + kEffectInstanceAmplifierOffset,
                                sizeof(amplifier));
                    std::memcpy(rgba,
                                static_cast<const uint8_t *>(effectDef) + kEffectDefColorOffset,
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
    const uintptr_t render = pl::memory::resolveVtableFunction(
        kRendererTypeName, kRenderVtableSlot, kModule);
    if (render == 0 || !isExecutable(reinterpret_cast<const void *>(render)) ||
        !matchesEntry(render, kRenderEntry, sizeof(kRenderEntry)) ||
        !matchesEntry(render + kRenderBodyPatternOffset, kRenderBodyPattern,
                      sizeof(kRenderBodyPattern))) {
        LOGE("HudMobEffectsRenderer::render was not found or did not match the 1.21.80 profile "
             "(slot %zu at 0x%" PRIxPTR ")",
             kRenderVtableSlot, render);
        return false;
    }

    // One pass over the game library for all three signatures instead of one full scan each.
    const std::array<std::string, 3> signatures{std::string(kGetEffectsSignature),
                                                std::string(kGetEffectDefSignature),
                                                std::string(kIsDisplayedSignature)};
    const auto found = pl::memory::resolveSignatures(
        std::span<const std::string>(signatures), kModule);
    const auto lookup = [&found](const char *signature) -> uintptr_t {
        const auto it = found.find(signature);
        return it == found.end() ? 0 : it->second;
    };

    const uintptr_t getEffects = lookup(kGetEffectsSignature);
    if (getEffects == 0 || !isExecutable(reinterpret_cast<const void *>(getEffects)) ||
        !matchesEntry(getEffects, kGetEffectsEntry, sizeof(kGetEffectsEntry))) {
        LOGE("mob effect vector resolver was not found or did not match (0x%" PRIxPTR ")",
             getEffects);
        return false;
    }

    const uintptr_t getEffectDef = lookup(kGetEffectDefSignature);
    if (getEffectDef == 0 || !isExecutable(reinterpret_cast<const void *>(getEffectDef)) ||
        !matchesEntry(getEffectDef, kGetEffectDefEntry, sizeof(kGetEffectDefEntry))) {
        LOGE("mob effect definition lookup was not found or did not match (0x%" PRIxPTR ")",
             getEffectDef);
        return false;
    }

    const uintptr_t isDisplayed = lookup(kIsDisplayedSignature);
    if (isDisplayed == 0 || !isExecutable(reinterpret_cast<const void *>(isDisplayed)) ||
        !matchesEntry(isDisplayed, kIsDisplayedEntry, sizeof(kIsDisplayedEntry))) {
        LOGE("mob effect display gate was not found or did not match (0x%" PRIxPTR ")",
             isDisplayed);
        return false;
    }

    // Resolution failures above are retryable (the game library may simply not be loaded yet).
    // The first actual hook call is not: if it half-succeeds, a second attempt could stack a
    // detour on an already patched prologue.
    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true, std::memory_order_acq_rel)) {
        LOGE("potion hook installation was already attempted and did not complete");
        return false;
    }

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

    LOGI("potion HUD ready (render 0x%" PRIxPTR ", effects 0x%" PRIxPTR
         ", def 0x%" PRIxPTR ", gate 0x%" PRIxPTR ")",
         render, getEffects, getEffectDef, isDisplayed);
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
