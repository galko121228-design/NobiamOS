// NoRender native module (Minecraft Bedrock 1.21.80 / 1.26.60, libminecraftpe.so).
//
// Removes the visual fog and the screen effects of Blindness (id 15),
// Darkness (id 30) and Nausea (id 9) without touching gameplay logic:
//
//   * Fog: a detour on the fog pass that returns immediately while the module
//     is enabled, so the frame keeps no fresh fog parameters/colors.
//     1.21.80: RVA 0x7459ea4. 1.26.60: LevelRendererPlayer vtable slot 20
//     (SetupFogPlayer, RVA 0xb7bf714, void(this, arg, float)); it is the
//     function that computes the frame fog state and queries Blindness
//     through Mob::getEffect(this, 15).
//   * Effects: detours on Mob::hasEffect and Mob::getEffect. While enabled
//     hasEffect answers false and getEffect answers nullptr for ids 9/15/30,
//     so every consumer that asks the effect system (camera/vision predicates,
//     view bobbing, HUD overlays, lightmap) sees no active effect. The effect
//     is never removed from the player: nothing is written into game memory
//     and the effect timer/duration keeps running normally.
//       1.21.80: hasEffect 0xaf65ca4 / getEffect 0xaf65d1c take
//                (Mob*, MobEffect*); the id is read at MobEffect+8 (getter
//                0xab7daa8).
//       1.26.60: hasEffect 0xfd98d48 (getEffect != null wrapper) and
//                getEffect 0xfdad7e8 take (Mob*, int id) - the id is the
//                second argument, no MobEffect object is involved.
//   * 1.26.60 additionally suppresses the render passes that libware 1.26.60
//     gates behind its confirmed NoRender flags (inline prologue hooks, the
//     target bytes were checked in libminecraftpe.so 1.26.60.4):
//       particles 0xb05e91c, clouds 0xb7f6414, fire 0xab4e9f4,
//       weather   0xb767fb0 and the shared overlay pass 0xb7fef24
//       (pumpkin / spyglass / screen fire).
//     All five are void render passes (their callers ignore x0/s0); while the
//     module is enabled the detour returns before any work is done.
//
// When the module is disabled every detour forwards the call to the original
// function unchanged (full pass-through).
//
// Fail closed: the image base is taken from the dynamic loader
// (dl_iterate_phdr), the ELF header and the full entry prefixes of every
// hooked function are byte-verified against the selected profile before any
// hook is installed; a failed install rolls back the hooks already placed.
// Hooks are installed at most once per process (g_installAttempted CAS). On
// game threads the detours only perform atomic loads, a 32-bit read of the
// effect id (1.21.80) or an integer compare (1.26.60); JNI setters only flip
// an atomic.

#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>

#include <atomic>
#include <cinttypes>
#include <cstdint>
#include <cstring>
#include <mutex>

#include "pl/memory/Hook.hpp"

#define LOG_TAG "NoRender"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr const char *kModuleName = "libminecraftpe.so";

// ---------------------------------------------------------------------------
// 1.21.80 profile (unchanged). The text segment is mapped vaddr == file
// offset, so these RVAs are also the load-relative addresses.
// ---------------------------------------------------------------------------
constexpr uintptr_t kHasEffectRva = 0xaf65ca4;       // bool hasEffect(Mob*, MobEffect*)
constexpr uintptr_t kGetEffectRva = 0xaf65d1c;       // void* getEffect(Mob*, MobEffect*)
constexpr uintptr_t kRenderFogRva = 0x7459ea4;       // void renderFog(void* this)
constexpr uintptr_t kEffectIdGetterRva = 0xab7daa8;  // uint32_t getId() const

// Entry prefixes (40 / 40 / 64 / 8 bytes).
constexpr uint8_t kHasEffectEntry[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf4, 0x4f, 0x01, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xf4, 0x03, 0x01, 0xaa,
    0x6d, 0x79, 0x00, 0x94, 0x00, 0x03, 0x00, 0xb4,
    0xf3, 0x03, 0x00, 0xaa, 0xe0, 0x03, 0x14, 0xaa,
    0x79, 0x5f, 0xf0, 0x97, 0x68, 0x26, 0x40, 0xa9,
};
constexpr uint8_t kGetEffectEntry[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf4, 0x4f, 0x01, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xf4, 0x03, 0x01, 0xaa,
    0x4f, 0x79, 0x00, 0x94, 0xe0, 0x02, 0x00, 0xb4,
    0xf3, 0x03, 0x00, 0xaa, 0xe0, 0x03, 0x14, 0xaa,
    0x5b, 0x5f, 0xf0, 0x97, 0x68, 0x26, 0x40, 0xa9,
};
constexpr uint8_t kRenderFogEntry[] = {
    0xff, 0x83, 0x02, 0xd1, 0xe8, 0x33, 0x00, 0xfd,
    0xfd, 0x7b, 0x07, 0xa9, 0xfd, 0xc3, 0x01, 0x91,
    0xf6, 0x57, 0x08, 0xa9, 0xf4, 0x4f, 0x09, 0xa9,
    0x56, 0xd0, 0x3b, 0xd5, 0xf3, 0x03, 0x00, 0xaa,
    0xc8, 0x16, 0x40, 0xf9, 0xa8, 0x83, 0x1e, 0xf8,
    0x23, 0x19, 0x00, 0x94, 0x60, 0x52, 0x50, 0xbd,
    0xe0, 0x03, 0x13, 0xaa, 0x61, 0x5a, 0x50, 0xbd,
    0x62, 0x62, 0x50, 0xbd, 0x63, 0x6a, 0x50, 0xbd,
};
constexpr uint8_t kEffectIdGetterEntry[] = {
    0x00, 0x08, 0x40, 0xb9, 0xc0, 0x03, 0x5f, 0xd6,
};

// ---------------------------------------------------------------------------
// 1.26.60 profile (verified against Android 1.26.60.4 libminecraftpe.so).
// Every prefix below was checked to occur exactly once in the executable
// segment.
// ---------------------------------------------------------------------------
constexpr uintptr_t kHasEffectRva60 = 0xfd98d48;   // bool hasEffect(Mob*, int id)
constexpr uintptr_t kGetEffectRva60 = 0xfdad7e8;   // void* getEffect(Mob*, int id)
constexpr uintptr_t kRenderFogRva60 = 0xb7bf714;   // LRP::SetupFogPlayer(void*, void*, float)

// hasEffect 0xfd98d48, whole function (28 bytes): ldr getEffect wrapper -
// stp x29,x30,[sp,#-0x10]!; mov x29,sp; bl getEffect; cmp x0,#0; cset w0,ne;
// ldp; ret.
constexpr uint8_t kHasEffectEntry60[] = {
    0xfd, 0x7b, 0xbf, 0xa9, 0xfd, 0x03, 0x00, 0x91,
    0xa6, 0x52, 0x00, 0x94, 0x1f, 0x00, 0x00, 0xf1,
    0xe0, 0x07, 0x9f, 0x1a, 0xfd, 0x7b, 0xc1, 0xa8,
    0xc0, 0x03, 0x5f, 0xd6,
};
// getEffect 0xfdad7e8, 72-byte prefix. A second identical-body function
// exists at 0xfdad6b4; the two differ at byte 0x40 (0x40 vs 0x80), so 72
// bytes identify 0xfdad7e8 uniquely.
constexpr uint8_t kGetEffectEntry60[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf3, 0x0b, 0x00, 0xf9,
    0xfd, 0x03, 0x00, 0x91, 0x09, 0x08, 0x40, 0xf9,
    0x0a, 0xaa, 0x96, 0x52, 0x2a, 0xd4, 0xbc, 0x72,
    0x2b, 0xa1, 0x43, 0xa9, 0x08, 0x01, 0x0b, 0xcb,
    0x08, 0xfd, 0x43, 0xd3, 0x08, 0x05, 0x00, 0x51,
    0x0c, 0x01, 0x0a, 0x8a, 0x08, 0x18, 0x40, 0xb9,
    0x6b, 0x0d, 0x0c, 0x8b, 0x2c, 0x29, 0x40, 0xf9,
    0x6b, 0x01, 0x40, 0xf9, 0x7f, 0x05, 0x00, 0xb1,
    0x40, 0x07, 0x00, 0x54, 0x8b, 0x15, 0x0b, 0x8b,
};
// SetupFogPlayer 0xb7bf714, 40-byte prefix.
constexpr uint8_t kRenderFogEntry60[] = {
    0xff, 0xc3, 0x02, 0xd1, 0xea, 0x2b, 0x00, 0xfd,
    0xe9, 0x23, 0x06, 0x6d, 0xfd, 0x7b, 0x07, 0xa9,
    0xf8, 0x5f, 0x08, 0xa9, 0xf6, 0x57, 0x09, 0xa9,
    0xf4, 0x4f, 0x0a, 0xa9, 0xfd, 0xc3, 0x01, 0x91,
    0x57, 0xd0, 0x3b, 0xd5, 0xf3, 0x03, 0x00, 0xaa,
};

// Confirmed 1.26.60 NoRender render passes (libware targets).
constexpr uint8_t kParticlesEntry60[] = {
    0xff, 0x83, 0x01, 0xd1, 0xfd, 0x7b, 0x03, 0xa9,
    0xf6, 0x57, 0x04, 0xa9, 0xf4, 0x4f, 0x05, 0xa9,
    0xfd, 0xc3, 0x00, 0x91, 0x55, 0xd0, 0x3b, 0xd5,
    0xf3, 0x03, 0x01, 0xaa, 0xf4, 0x03, 0x00, 0xaa,
    0xa8, 0x16, 0x40, 0xf9, 0xa8, 0x83, 0x1f, 0xf8,
    0x28, 0x82, 0x04, 0x90, 0x08, 0x21, 0x22, 0x91,
};
constexpr uint8_t kCloudsEntry60[] = {
    0xef, 0x3b, 0xb6, 0x6d, 0xed, 0x33, 0x01, 0x6d,
    0xeb, 0x2b, 0x02, 0x6d, 0xe9, 0x23, 0x03, 0x6d,
    0xfd, 0x7b, 0x04, 0xa9, 0xfc, 0x6f, 0x05, 0xa9,
    0xfa, 0x67, 0x06, 0xa9, 0xf8, 0x5f, 0x07, 0xa9,
    0xf6, 0x57, 0x08, 0xa9, 0xf4, 0x4f, 0x09, 0xa9,
    0xfd, 0x03, 0x01, 0x91, 0xff, 0xc3, 0x08, 0xd1,
    0x49, 0xd0, 0x3b, 0xd5, 0x28, 0x15, 0x40, 0xf9,
    0xa8, 0x03, 0x1b, 0xf8, 0x1b, 0x0c, 0x40, 0xf9,
};
constexpr uint8_t kFireEntry60[] = {
    0xec, 0x0f, 0x17, 0xfc, 0xeb, 0x2b, 0x01, 0x6d,
    0xe9, 0x23, 0x02, 0x6d, 0xfd, 0x7b, 0x03, 0xa9,
    0xfc, 0x6f, 0x04, 0xa9, 0xfa, 0x67, 0x05, 0xa9,
    0xf8, 0x5f, 0x06, 0xa9, 0xf6, 0x57, 0x07, 0xa9,
    0xf4, 0x4f, 0x08, 0xa9, 0xfd, 0xc3, 0x00, 0x91,
    0xff, 0x43, 0x0f, 0xd1, 0x5a, 0xd0, 0x3b, 0xd5,
};
constexpr uint8_t kWeatherEntry60[] = {
    0xef, 0x3b, 0xb6, 0x6d, 0xed, 0x33, 0x01, 0x6d,
    0xeb, 0x2b, 0x02, 0x6d, 0xe9, 0x23, 0x03, 0x6d,
    0xfd, 0x7b, 0x04, 0xa9, 0xfc, 0x6f, 0x05, 0xa9,
    0xfa, 0x67, 0x06, 0xa9, 0xf8, 0x5f, 0x07, 0xa9,
    0xf6, 0x57, 0x08, 0xa9, 0xf4, 0x4f, 0x09, 0xa9,
    0xfd, 0x03, 0x01, 0x91, 0xff, 0x83, 0x0d, 0xd1,
    0xe3, 0x6b, 0x00, 0xf9, 0xf8, 0x03, 0x04, 0xaa,
    0xf4, 0x03, 0x02, 0xaa, 0xe1, 0x77, 0x00, 0xf9,
};
constexpr uint8_t kOverlayEntry60[] = {
    0xfd, 0x7b, 0xba, 0xa9, 0xfc, 0x6f, 0x01, 0xa9,
    0xfa, 0x67, 0x02, 0xa9, 0xf8, 0x5f, 0x03, 0xa9,
    0xf6, 0x57, 0x04, 0xa9, 0xf4, 0x4f, 0x05, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xff, 0x83, 0x07, 0xd1,
    0x5b, 0xd0, 0x3b, 0xd5, 0xf5, 0x03, 0x00, 0xaa,
    0xe0, 0x03, 0x01, 0xaa, 0x68, 0x17, 0x40, 0xf9,
};

// MobEffect id lives at +8 on 1.21.80 (the game's getter is
// `ldr w0, [x0, #8]; ret`). 1.26.60 passes the id directly as w1.
constexpr size_t kEffectIdOffset = 8;

// MobEffect ids hidden from the effect queries: nausea, blindness, darkness.
constexpr uint32_t kEffectNausea = 9;
constexpr uint32_t kEffectBlindness = 15;
constexpr uint32_t kEffectDarkness = 30;

// Mob::hasEffect / Mob::getEffect. On 1.21.80 the second argument is the
// MobEffect* (read at +8); on 1.26.60 it is the int id. Both fit a uintptr_t
// register, forwarded unchanged to the original.
using HasEffectFn = bool (*)(void *, uintptr_t);
using GetEffectFn = void *(*)(void *, uintptr_t);
// 1.21.80 renderFog(this); 1.26.60 SetupFogPlayer(this, arg, float).
using FogFn = void (*)(void *, void *, float);
// Blanket signature for the void 1.26.60 render passes: the first 8
// integer-class and the first 8 FP arguments are forwarded in their own
// register files, which reproduces any AAPCS64 argument split exactly.
using WideFn = void (*)(void *, void *, void *, void *, void *, void *, void *,
                        void *, double, double, double, double, double,
                        double, double, double);

struct RenderTarget {
    uintptr_t rva;
    const uint8_t *entry;
    size_t entrySize;
};

constexpr RenderTarget kRenderTargets60[] = {
    {0xb05e91c, kParticlesEntry60, sizeof(kParticlesEntry60)},  // particles
    {0xb7f6414, kCloudsEntry60, sizeof(kCloudsEntry60)},        // clouds
    {0xab4e9f4, kFireEntry60, sizeof(kFireEntry60)},            // fire
    {0xb767fb0, kWeatherEntry60, sizeof(kWeatherEntry60)},      // weather
    {0xb7fef24, kOverlayEntry60, sizeof(kOverlayEntry60)},      // pumpkin/spyglass/screen fire
};
constexpr int kRenderTargetCount60 =
    static_cast<int>(sizeof(kRenderTargets60) / sizeof(kRenderTargets60[0]));

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};
std::mutex g_initMutex;

HasEffectFn g_hasEffectOrig = nullptr;
GetEffectFn g_getEffectOrig = nullptr;
FogFn g_renderFogOrig = nullptr;
// true: 1.21.80 (effect argument is MobEffect*); false: 1.26.60 (int id).
bool g_effectTakesId = false;
WideFn g_wideOrig[kRenderTargetCount60] = {};

bool matchesEntry(uintptr_t address, const uint8_t *expected, size_t size) {
    return address != 0 &&
           std::memcmp(reinterpret_cast<const void *>(address), expected, size) == 0;
}

struct ModuleQuery {
    const char *name;
    uintptr_t base;
};

int findModule(dl_phdr_info *info, size_t, void *data) {
    auto *query = static_cast<ModuleQuery *>(data);
    if (info->dlpi_name == nullptr) {
        return 0;
    }
    const char *slash = std::strrchr(info->dlpi_name, '/');
    const char *leaf = slash != nullptr ? slash + 1 : info->dlpi_name;
    if (std::strcmp(leaf, query->name) == 0) {
        query->base = static_cast<uintptr_t>(info->dlpi_addr);
        return 1;
    }
    return 0;
}

inline bool isHiddenEffectId(uint32_t id) {
    return id == kEffectNausea || id == kEffectBlindness || id == kEffectDarkness;
}

// 1.21.80: the argument is the MobEffect* the game itself is about to
// dereference, so a null check is enough.
inline bool isHiddenEffect(const void *effect) {
    if (effect == nullptr) {
        return false;
    }
    uint32_t id = 0;
    std::memcpy(&id, static_cast<const uint8_t *>(effect) + kEffectIdOffset, sizeof(id));
    return isHiddenEffectId(id);
}

bool hasEffectDetour(void *mob, uintptr_t effectOrId) {
    if (g_enabled.load(std::memory_order_relaxed)) {
        const bool hidden = g_effectTakesId
            ? isHiddenEffectId(static_cast<uint32_t>(effectOrId))
            : isHiddenEffect(reinterpret_cast<const void *>(effectOrId));
        if (hidden) {
            return false;
        }
    }
    return g_hasEffectOrig != nullptr ? g_hasEffectOrig(mob, effectOrId) : false;
}

void *getEffectDetour(void *mob, uintptr_t effectOrId) {
    if (g_enabled.load(std::memory_order_relaxed)) {
        const bool hidden = g_effectTakesId
            ? isHiddenEffectId(static_cast<uint32_t>(effectOrId))
            : isHiddenEffect(reinterpret_cast<const void *>(effectOrId));
        if (hidden) {
            return nullptr;
        }
    }
    return g_getEffectOrig != nullptr ? g_getEffectOrig(mob, effectOrId) : nullptr;
}

void renderFogDetour(void *self, void *arg1, float amount) {
    if (g_enabled.load(std::memory_order_relaxed)) {
        return;
    }
    if (g_renderFogOrig != nullptr) {
        g_renderFogOrig(self, arg1, amount);
    }
}

template <int I>
void renderPassDetour(void *a0, void *a1, void *a2, void *a3, void *a4, void *a5,
                      void *a6, void *a7, double d0, double d1, double d2,
                      double d3, double d4, double d5, double d6, double d7) {
    if (g_enabled.load(std::memory_order_relaxed)) {
        return;
    }
    WideFn orig = g_wideOrig[I];
    if (orig != nullptr) {
        orig(a0, a1, a2, a3, a4, a5, a6, a7, d0, d1, d2, d3, d4, d5, d6, d7);
    }
}

WideFn *renderPassOrigSlot(int index) {
    switch (index) {
        case 0: return &g_wideOrig[0];
        case 1: return &g_wideOrig[1];
        case 2: return &g_wideOrig[2];
        case 3: return &g_wideOrig[3];
        case 4: return &g_wideOrig[4];
        default: return nullptr;
    }
}

WideFn renderPassDetourFor(int index) {
    switch (index) {
        case 0: return &renderPassDetour<0>;
        case 1: return &renderPassDetour<1>;
        case 2: return &renderPassDetour<2>;
        case 3: return &renderPassDetour<3>;
        case 4: return &renderPassDetour<4>;
        default: return nullptr;
    }
}

bool installHooks() {
    std::lock_guard<std::mutex> lock(g_initMutex);
    if (g_initialized.load(std::memory_order_acquire)) {
        return true;
    }
    if (g_installAttempted.load(std::memory_order_acquire)) {
        LOGE("NoRender hook installation was already attempted and did not complete");
        return false;
    }

    // 1) Image base from the dynamic loader (retryable while the library has
    //    not been loaded yet).
    ModuleQuery query{kModuleName, 0};
    dl_iterate_phdr(findModule, &query);
    if (query.base == 0) {
        LOGE("%s is not loaded yet", kModuleName);
        return false;
    }
    const uintptr_t base = query.base;

    // 2) Fail closed: verify the ELF header.
    const auto *elfMagic = reinterpret_cast<const uint8_t *>(base);
    if (elfMagic[0] != 0x7f || elfMagic[1] != 'E' || elfMagic[2] != 'L' ||
        elfMagic[3] != 'F') {
        LOGE("Image at 0x%" PRIxPTR " is not an ELF image", base);
        return false;
    }

    // 3) Select the profile from the effect-query entry prefixes (the two
    //    builds differ in both addresses and signatures). None of these
    //    functions is hooked by another inbuilt module.
    const bool profile12180 =
        matchesEntry(base + kHasEffectRva, kHasEffectEntry, sizeof(kHasEffectEntry)) &&
        matchesEntry(base + kGetEffectRva, kGetEffectEntry, sizeof(kGetEffectEntry)) &&
        matchesEntry(base + kRenderFogRva, kRenderFogEntry, sizeof(kRenderFogEntry)) &&
        matchesEntry(base + kEffectIdGetterRva, kEffectIdGetterEntry,
                     sizeof(kEffectIdGetterEntry));
    const bool profile12660 =
        !profile12180 &&
        matchesEntry(base + kHasEffectRva60, kHasEffectEntry60, sizeof(kHasEffectEntry60)) &&
        matchesEntry(base + kGetEffectRva60, kGetEffectEntry60, sizeof(kGetEffectEntry60)) &&
        matchesEntry(base + kRenderFogRva60, kRenderFogEntry60, sizeof(kRenderFogEntry60));
    if (!profile12180 && !profile12660) {
        LOGE("NoRender targets did not match a verified profile (base=0x%" PRIxPTR ")",
             base);
        return false;
    }
    const bool is12180 = profile12180;
    const uintptr_t hasEffectAddr = base + (is12180 ? kHasEffectRva : kHasEffectRva60);
    const uintptr_t getEffectAddr = base + (is12180 ? kGetEffectRva : kGetEffectRva60);
    const uintptr_t renderFogAddr = base + (is12180 ? kRenderFogRva : kRenderFogRva60);

    // 4) 1.26.60 render passes: verify every entry prefix before hooking.
    bool passValid[kRenderTargetCount60] = {};
    if (!is12180) {
        for (int i = 0; i < kRenderTargetCount60; ++i) {
            const RenderTarget &t = kRenderTargets60[i];
            passValid[i] = matchesEntry(base + t.rva, t.entry, t.entrySize);
            if (!passValid[i]) {
                LOGE("NoRender render pass 0x%" PRIxPTR
                     " did not match the verified 1.26.60 profile",
                     base + t.rva);
                return false;
            }
        }
    }

    // Resolution/verification failures above are retryable. The first actual
    // hook call is not: a partial install must never be stacked on.
    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                    std::memory_order_acq_rel)) {
        return false;
    }

    uintptr_t passAddr[kRenderTargetCount60] = {};

    if (pl::memory::hook(reinterpret_cast<void *>(hasEffectAddr),
                         reinterpret_cast<void *>(hasEffectDetour),
                         reinterpret_cast<void **>(&g_hasEffectOrig)) != 0 ||
        g_hasEffectOrig == nullptr) {
        LOGE("Failed to install hasEffect hook at 0x%" PRIxPTR, hasEffectAddr);
        return false;
    }
    g_effectTakesId = !is12180;

    if (pl::memory::hook(reinterpret_cast<void *>(getEffectAddr),
                         reinterpret_cast<void *>(getEffectDetour),
                         reinterpret_cast<void **>(&g_getEffectOrig)) != 0 ||
        g_getEffectOrig == nullptr) {
        LOGE("Failed to install getEffect hook at 0x%" PRIxPTR, getEffectAddr);
        if (pl::memory::unhook(reinterpret_cast<void *>(hasEffectAddr),
                               reinterpret_cast<void *>(hasEffectDetour))) {
            g_hasEffectOrig = nullptr;
        }
        return false;
    }

    if (pl::memory::hook(reinterpret_cast<void *>(renderFogAddr),
                         reinterpret_cast<void *>(renderFogDetour),
                         reinterpret_cast<void **>(&g_renderFogOrig)) != 0 ||
        g_renderFogOrig == nullptr) {
        LOGE("Failed to install renderFog hook at 0x%" PRIxPTR, renderFogAddr);
        if (pl::memory::unhook(reinterpret_cast<void *>(getEffectAddr),
                               reinterpret_cast<void *>(getEffectDetour))) {
            g_getEffectOrig = nullptr;
        }
        if (pl::memory::unhook(reinterpret_cast<void *>(hasEffectAddr),
                               reinterpret_cast<void *>(hasEffectDetour))) {
            g_hasEffectOrig = nullptr;
        }
        return false;
    }

    if (!is12180) {
        for (int i = 0; i < kRenderTargetCount60; ++i) {
            const RenderTarget &t = kRenderTargets60[i];
            passAddr[i] = base + t.rva;
            WideFn detour = renderPassDetourFor(i);
            if (detour == nullptr ||
                pl::memory::hook(reinterpret_cast<void *>(passAddr[i]),
                                 reinterpret_cast<void *>(detour),
                                 reinterpret_cast<void **>(renderPassOrigSlot(i))) != 0 ||
                g_wideOrig[i] == nullptr) {
                LOGE("Failed to install NoRender render pass hook at 0x%" PRIxPTR,
                     passAddr[i]);
                // Roll back the render passes installed so far, then the basic
                // hooks. If an unhook fails g_initialized stays false, so the
                // module can never be enabled and every detour is pass-through.
                for (int j = i - 1; j >= 0; --j) {
                    WideFn prev = renderPassDetourFor(j);
                    if (prev != nullptr &&
                        pl::memory::unhook(reinterpret_cast<void *>(passAddr[j]),
                                           reinterpret_cast<void *>(prev))) {
                        g_wideOrig[j] = nullptr;
                    }
                }
                if (pl::memory::unhook(reinterpret_cast<void *>(renderFogAddr),
                                       reinterpret_cast<void *>(renderFogDetour))) {
                    g_renderFogOrig = nullptr;
                }
                if (pl::memory::unhook(reinterpret_cast<void *>(getEffectAddr),
                                       reinterpret_cast<void *>(getEffectDetour))) {
                    g_getEffectOrig = nullptr;
                }
                if (pl::memory::unhook(reinterpret_cast<void *>(hasEffectAddr),
                                       reinterpret_cast<void *>(hasEffectDetour))) {
                    g_hasEffectOrig = nullptr;
                }
                return false;
            }
        }
    }

    if (is12180) {
        LOGI("NoRender hooked (1.21.80): base=0x%" PRIxPTR " hasEffect=0x%" PRIxPTR
             " getEffect=0x%" PRIxPTR " renderFog=0x%" PRIxPTR,
             base, hasEffectAddr, getEffectAddr, renderFogAddr);
    } else {
        LOGI("NoRender hooked (1.26.60): base=0x%" PRIxPTR " hasEffect=0x%" PRIxPTR
             " getEffect=0x%" PRIxPTR " fog=0x%" PRIxPTR " particles=0x%" PRIxPTR
             " clouds=0x%" PRIxPTR " fire=0x%" PRIxPTR " weather=0x%" PRIxPTR
             " overlay=0x%" PRIxPTR,
             base, hasEffectAddr, getEffectAddr, renderFogAddr, passAddr[0],
             passAddr[1], passAddr[2], passAddr[3], passAddr[4]);
    }
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NoRenderMod_nativeInit(
    JNIEnv *, jclass) {
    // Hooks only; the enabled flag is applied separately by nativeSetEnabled()
    // so the module installs at startup without turning itself on.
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
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NoRenderMod_nativeSetEnabled(
    JNIEnv *, jclass, jboolean enabled) {
    const bool enable = enabled == JNI_TRUE && g_initialized.load(std::memory_order_acquire);
    const bool previous = g_enabled.exchange(enable, std::memory_order_relaxed);
    if (previous != enable) {
        LOGI("enabled=%d", enable ? 1 : 0);
    }
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NoRenderMod_nativeIsInitialized(
    JNIEnv *, jclass) {
    return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
