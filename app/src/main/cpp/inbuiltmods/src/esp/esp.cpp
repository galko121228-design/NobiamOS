// ESP overlay for other players (Minecraft Bedrock 1.21.80, libminecraftpe.so).
//
// Draws, on a Java overlay above the game surface, the nickname, the armor and
// a body box of every other player the client knows about. Only data the game
// itself has already computed is used; nothing is written into game memory:
//
//   * The hook is HudNameTagRenderer::render (vtable slot 17 of
//     "15NameTagRenderer", RVA 0x5e0c8f0; the same function the nametag icon
//     module hooks - multiple hooks per function are chained by the preloader).
//     The game performs the world-to-screen projection itself and writes the
//     tag rectangle into the 6th argument; after the original call we read
//     that rectangle, the formatted player name from renderer+0x10 (a libc++
//     std::string) and the actor from ctx+0x10.
//   * LocalPlayer is excluded through the Itanium RTTI type name: our own
//     actor is "11LocalPlayer", other players are "6Player". Any actor whose
//     type name is not exactly "6Player" (mobs with custom names, villagers,
//     armor stands) is skipped, and unknown names are logged once each so a
//     wrong assumption would be visible in logcat.
//   * Armor comes from ActorEquipmentComponent::getItem(actor, slot 0..3)
//     (RVA 0x0b0730c8, resolved by the byte signature shared with the armor
//     HUD module). The material is recognised from the item id string stored
//     inline in the Item object ("diamond_helmet", "chainmail_boots", ...),
//     read through process_vm_readv exactly like the armor HUD module does.
//
// Positions update per frame and inherit the game's own interpolation, so no
// extra smoothing is needed. Entries go stale after kStaleMs, which hides a
// player as soon as the game stops rendering the tag (behind the camera,
// world unload).
//
// Safety: the hook is installed at most once per process, only after the
// vtable slot, the LocalPlayer-independent RTTI names and getItem resolved
// and were byte-verified; otherwise init fails closed. The detour only reads
// memory and calls getItem on the render thread (the same call the HUD
// makes); the component lookup is wrapped in try/catch like in the armor
// module because it can throw while a world is being torn down.
//
// ESP v2 (variant B) adds a real 3D x-ray: while ActorRenderer::render
// (vtable slot 6 of "11MobRenderer", 0x61e5ac0) draws a remote player, the
// material-state hook at 0xcf6d23c temporarily ORs DisableDepthTest |
// DisableDepthWrite (0x0041) into the per-draw material state, so the model
// (body, armor, held items) is drawn through walls. The two extra hooks
// resolve and byte-verify independently; if they fail, the overlay from v1
// keeps working. See the block comment above slot6Detour.

#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>
#include <sys/uio.h>
#include <unistd.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cinttypes>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <ctime>
#include <mutex>
#include <span>
#include <string>
#include <string_view>

#include "pl/Gloss.h"
#include "pl/memory/Hook.hpp"
#include "pl/memory/Signature.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "LeviEsp"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr std::string_view kModule = "libminecraftpe.so";

// Itanium RTTI name of the tag renderer, including its length prefix.
constexpr std::string_view kRendererTypeName = "15NameTagRenderer";
constexpr size_t kRenderVtableSlot = 17;

// HudNameTagRenderer::render prologue + body pattern (shared with the nametag
// icon module; verified byte-for-byte on 1.21.80).
constexpr uint8_t kRenderEntry[] = {
    0xff, 0xc3, 0x05, 0xd1, 0xec, 0x73, 0x00, 0xfd, 0xeb, 0x2b, 0x0f, 0x6d,
    0xe9, 0x23, 0x10, 0x6d};
constexpr uint8_t kRenderBodyPattern[] = {
    0xfa, 0x67, 0x13, 0xa9, 0xf8, 0x5f, 0x14, 0xa9, 0xf6, 0x57, 0x15, 0xa9,
    0xf4, 0x4f, 0x16, 0xa9, 0x5c, 0xd0, 0x3b, 0xd5, 0xf3, 0x03, 0x00, 0xaa,
    0x88, 0x17, 0x40, 0xf9, 0xe0, 0x03, 0x03, 0xaa};
constexpr size_t kRenderBodyPatternOffset = 0x1c;

// FUN_074a4350(ctx) == *(ctx + 0x10): the actor whose tag is being rendered.
constexpr size_t kCtxActorOffset = 0x10;
// Formatted player name, libc++ std::string (short: size at +0x10>>1, data at
// +0x11; long: size at +0x18, data pointer at +0x20).
constexpr size_t kNameOffset = 0x10;

// ---- 1.26.60 overlay profile ----
// HudNameTagRenderer::render (RVA 0x9a2861c) lost the out-buffer argument; the
// rendered text lives in the libc++ string at renderer+0x28 and the tag quad is
// passed to the shared nametag background helper (RVA 0x99d2968, called from
// 0x9a289d0) in s0=left, s1=top, s2=right, s3=bottom with the actor in x1. We
// hook both: render only tracks the current renderer (thread-local) and the
// quad helper publishes remote players. Armor is read through the 1.26.60
// armor accessor (RVA 0xfd9bda0, slots 0..3 = head/chest/legs/feet). The x-ray
// material-state hooks are 1.21.80-only and stay disabled on 1.26.60.
constexpr uintptr_t kRenderRva60 = 0x9a2861c;
constexpr uintptr_t kQuadRendererRva60 = 0x99d2968;
constexpr uintptr_t kQuadReturnRva60 = 0x9a289d4;
constexpr uintptr_t kGetItemRva60 = 0xfd9bda0;
constexpr size_t kNameOffset60 = 0x28;
constexpr uint8_t kRenderEntry60[] = {
    0xff, 0xc3, 0x05, 0xd1, 0xec, 0x73, 0x00, 0xfd, 0xeb, 0x2b, 0x0f, 0x6d,
    0xe1, 0x23, 0x10, 0x6d, 0xfd, 0x7b, 0x11, 0xa9, 0xfc, 0x6f, 0x12, 0xa9,
    0xfa, 0x67, 0x13, 0xa9, 0xf8, 0x5f, 0x14, 0xa9, 0xf6, 0x57, 0x15, 0xa9,
    0xf4, 0x4f, 0x16, 0xa9, 0xfd, 0x43, 0x04, 0x91, 0x5a, 0xd0, 0x3b, 0xd5};
constexpr uint8_t kQuadEntry60[] = {
    0xff, 0x03, 0x02, 0xd1, 0xeb, 0x2b, 0x03, 0x6d, 0xe9, 0x23, 0x04, 0x6d,
    0xfd, 0x7b, 0x05, 0xa9, 0xf5, 0x33, 0x00, 0xf9, 0xf4, 0x4f, 0x07, 0xa9,
    0xfd, 0x43, 0x01, 0x91, 0x55, 0xd0, 0x3b, 0xd5};
constexpr uint8_t kGetItemEntry60[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf3, 0x0b, 0x00, 0xf9, 0xfd, 0x03, 0x00, 0x91,
    0x00, 0x20, 0x00, 0x91, 0xf3, 0x03, 0x01, 0x2a, 0xf5, 0x94, 0x10, 0x94,
    0x08, 0x00, 0x40, 0xf9, 0xe1, 0x03, 0x13, 0x2a, 0x02, 0x21, 0x40, 0xf9,
    0xf3, 0x0b, 0x40, 0xf9, 0xfd, 0x7b, 0xc2, 0xa8, 0x40, 0x00, 0x1f, 0xd6};
constexpr size_t kMaxNameBytes = 47;  // + NUL fits a 48-byte buffer

// Remote players are exactly "6Player"; our own actor is "11LocalPlayer".
constexpr std::string_view kPlayerTypeName = "6Player";
constexpr size_t kMaxTypeNameBytes = 63;

// ActorEquipmentComponent::getItem(actor, slot), slots 0..3 = head/chest/
// legs/feet. The same 40-byte signature the armor HUD module resolves;
// the bytes are also verified directly below.
constexpr char kGetItemSignature[] =
    "fd 7b be a9 f3 0b 00 f9 fd 03 00 91 00 20 00 91 f3 03 01 2a "
    "6b 3a f3 97 08 00 40 f9 e1 03 13 2a f3 0b 40 f9 02 21 40 f9 "
    "fd 7b c2 a8";
constexpr uint8_t kGetItemEntry[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf3, 0x0b, 0x00, 0xf9, 0xfd, 0x03, 0x00, 0x91,
    0x00, 0x20, 0x00, 0x91, 0xf3, 0x03, 0x01, 0x2a, 0x6b, 0x3a, 0xf3, 0x97,
    0x08, 0x00, 0x40, 0xf9, 0xe1, 0x03, 0x13, 0x2a, 0xf3, 0x0b, 0x40, 0xf9,
    0x02, 0x21, 0x40, 0xf9, 0xfd, 0x7b, 0xc2, 0xa8};
// The returned stack's +0x8 holds a handle whose first pointer is the Item.
constexpr size_t kStackItemHandleField = 0x08;
constexpr size_t kItemScanBytes = 0x400;

// Armor materials, sent to Java as small ints. 0 = nothing in the slot.
constexpr uint32_t kMaterialNone = 0;
constexpr uint32_t kMaterialLeather = 1;
constexpr uint32_t kMaterialGolden = 2;
constexpr uint32_t kMaterialChainmail = 3;
constexpr uint32_t kMaterialIron = 4;
constexpr uint32_t kMaterialDiamond = 5;
constexpr uint32_t kMaterialNetherite = 6;
constexpr uint32_t kMaterialTurtle = 7;
constexpr uint32_t kMaterialElytra = 8;
constexpr uint32_t kMaterialOther = 9;

constexpr size_t kArmorSlots = 4;
constexpr uint64_t kArmorRefreshMs = 120;  // armor lookup is throttled
constexpr uint64_t kStaleMs = 250;         // hide entries the game stopped updating
constexpr size_t kMaxEntries = 24;
constexpr size_t kNameStride = 48;

struct EspEntry {
    uintptr_t actor = 0;
    float left = 0.0f;
    float right = 0.0f;
    float top = 0.0f;
    float bottom = 0.0f;
    uint32_t armor[kArmorSlots] = {0, 0, 0, 0};
    char name[kNameStride] = {};
    uint32_t nameLen = 0;
    uint64_t armorAtMs = 0;
    uint64_t updatedAtMs = 0;
    bool valid = false;
};

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};

using RenderFn = void (*)(void *, void *, void *, void *, void *, void *);
using RenderFn60 = void (*)(void *, void *, void *, void *);
using QuadFn = void (*)(void *, void *, void *, float, float, float, float);
using GetItemFn = void *(*)(void *, int);

RenderFn g_renderOrig = nullptr;
RenderFn60 g_renderOrig60 = nullptr;
QuadFn g_quadOrig = nullptr;
std::atomic<uintptr_t> g_expectedQuadReturn{0};
thread_local uintptr_t g_currentRendererSelf = 0;
GetItemFn g_getItem = nullptr;

uintptr_t moduleBase() {
    struct Query {
        uintptr_t base = 0;
    } query;
    dl_iterate_phdr(
        [](dl_phdr_info *info, size_t, void *data) -> int {
            auto *q = static_cast<Query *>(data);
            const std::string_view path = info->dlpi_name != nullptr ? info->dlpi_name : "";
            constexpr std::string_view kSuffix = "libminecraftpe.so";
            if (path.size() >= kSuffix.size() &&
                path.compare(path.size() - kSuffix.size(), kSuffix.size(), kSuffix) == 0) {
                q->base = static_cast<uintptr_t>(info->dlpi_addr);
                return 1;
            }
            return 0;
        },
        &query);
    return query.base;
}

std::mutex g_snapshotMutex;  // writer: render thread, reader: UI thread
EspEntry g_entries[kMaxEntries];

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

template <typename T>
bool readValue(uintptr_t address, T *out) {
    if (address == 0 || out == nullptr) {
        return false;
    }
    std::memcpy(out, reinterpret_cast<const void *>(address), sizeof(T));
    return true;
}

std::once_flag g_glossOnce;

void ensureGlossInitialized() {
    std::call_once(g_glossOnce, [] { GlossInit(true); });
}

/** Reads the Itanium RTTI type name of an object through its vptr. */
bool readTypeName(uintptr_t actor, char *out, size_t outSize) {
    uintptr_t vptr = 0;
    if (!readValue(actor, &vptr) || vptr < 8) {
        return false;
    }
    uintptr_t typeInfo = 0;
    if (!readValue(vptr - sizeof(void *), &typeInfo) || typeInfo == 0) {
        return false;
    }
    uintptr_t namePtr = 0;
    if (!readValue(typeInfo + sizeof(void *), &namePtr) || namePtr == 0) {
        return false;
    }
    const size_t max = outSize - 1;
    std::memcpy(out, reinterpret_cast<const void *>(namePtr), max);
    out[max] = '\0';
    return true;
}

/**
 * Only remote players: exactly "6Player". Our own actor ("11LocalPlayer") and
 * every mob with a custom name are rejected here. Unknown names are logged
 * once each so a wrong assumption is visible in logcat.
 */
bool isRemotePlayer(uintptr_t actor) {
    char typeName[kMaxTypeNameBytes + 1];
    if (!readTypeName(actor, typeName, sizeof(typeName))) {
        return false;
    }
    if (std::strcmp(typeName, "6Player") == 0) {
        return true;
    }
    static std::mutex logMutex;
    static std::array<std::string, 8> logged;
    std::lock_guard<std::mutex> lock(logMutex);
    for (std::string &seen : logged) {
        if (seen == typeName) {
            return false;
        }
        if (seen.empty()) {
            seen = typeName;
            LOGI("ESP skipped non-player actor type \"%s\"", typeName);
            return false;
        }
    }
    return false;
}

// ---- ESP v2: 3D x-ray (variant B) -----------------------------------------
//
// Bracket: ActorRenderer::render, vtable slot 6 of "11MobRenderer" (RVA
// 0x61e5ac0). No renderer in 1.21.80 overrides it, so it wraps the draw of
// every actor (body, armor, held items, nametag). The actor being drawn is
// the first word of the third argument; the original entry starts with
//   ldr x20, [x2]; cbz x20; ldr x8, [x20]; ldr x8, [x8, #0x188]; blr x8
// and uses that pointer again for the AABB and the name tag. Only the three
// integer argument registers x0..x2 are read by the function.
//
// Flag patch: the material state setter 0xcf6d23c is hooked. Its arguments
// are x0 = render context, x1 = pointer to the 0x45-byte material state
// (built on the caller's stack by 0xd016a48). The setter calls 0xcf6a510,
// which copies the 0x45 bytes from x1 to ctx+0x1c8 and converts them in the
// same call (0xcf4b7dc) into draw parameters, so the bind is synchronous.
// While a remote player is being drawn (TLS counter > 0) the hook ORs two
// state bits into x1 for the duration of the call and restores them:
//
//   bit 0 / 0x0001  DisableDepthTest   -> depth func 7/8 (always)
//   bit 6 / 0x0040  DisableDepthWrite  -> the x-ray body does not pollute
//                                         the depth buffer for later draws
//
// State flag layout (u16 at state+0) from the table initializer 0xd2c6a28:
// 0 DisableDepthTest, 1 Blending, 2 DisableCulling, 3 DisableColorWrite,
// 4 DisableAlphaWrite, 5 StencilWrite, 6 DisableDepthWrite, 7 InvertCulling,
// 8 EnableStencilTest, 9 EnableAlphaToCoverage. State values are constants
// per bit (0xd1f680c never reads the state object), so only the flag bits
// are touched.
//
// Safety: x1 is a per-draw stack copy, so nothing shared is modified; the
// original call is always invoked and the restore is an RAII guard. Our own
// actor ("11LocalPlayer") and every non-"6Player" actor are skipped.

constexpr std::string_view kMobRendererTypeName = "11MobRenderer";
constexpr size_t kSlot6VtableSlot = 6;
constexpr uintptr_t kSlot6Rva = 0x61e5ac0;
constexpr uintptr_t kBindStateRva = 0xcf6d23c;
constexpr uint16_t kXrayStateBits = 0x0001u | 0x0040u;
constexpr uint64_t kXrayLogPeriodMs = 3000;

// ActorRenderer::render prologue (sub sp / stp d11,d10 / stp d9,d8 /
// stp x29,x30 / add x29 / stp x28,x25 / stp x24,x23 / stp x22,x21 / ...).
constexpr uint8_t kSlot6Entry[] = {
    0xff, 0x83, 0x07, 0xd1, 0xeb, 0x2b, 0x17, 0x6d, 0xe9, 0x23, 0x18, 0x6d,
    0xfd, 0x7b, 0x19, 0xa9, 0xfd, 0x43, 0x06, 0x91, 0xfc, 0x67, 0x1a, 0xa9};
// Material state setter prologue (sub sp / stp x29,x30 / add x29 / ...).
constexpr uint8_t kBindStateEntry[] = {
    0xff, 0x83, 0x01, 0xd1, 0xfd, 0x7b, 0x02, 0xa9, 0xfd, 0x83, 0x00, 0x91,
    0xf7, 0x1b, 0x00, 0xf9, 0xf6, 0x57, 0x04, 0xa9, 0xf4, 0x4f, 0x05, 0xa9};

using Slot6Fn = void (*)(void *self, void *arg1, void *arg2);
using BindStateFn = void (*)(void *ctx, void *state);

Slot6Fn g_slot6Orig = nullptr;
BindStateFn g_bindStateOrig = nullptr;
thread_local int g_xrayDepth = 0;
std::atomic<uint64_t> g_xrayRenderCalls{0};
std::atomic<uint64_t> g_xrayTargetCalls{0};
std::atomic<uint64_t> g_xrayPatchedCalls{0};

void slot6Detour(void *self, void *arg1, void *arg2) {
    const bool enabled = g_enabled.load(std::memory_order_relaxed);
    bool target = false;
    if (enabled) {
        g_xrayRenderCalls.fetch_add(1, std::memory_order_relaxed);
        uintptr_t actor = 0;
        if (arg2 != nullptr && readValue(reinterpret_cast<uintptr_t>(arg2), &actor) &&
            actor != 0 && isRemotePlayer(actor)) {
            target = true;
        }
    }
    if (target) {
        g_xrayTargetCalls.fetch_add(1, std::memory_order_relaxed);
        ++g_xrayDepth;
    }
    if (g_slot6Orig != nullptr) {
        g_slot6Orig(self, arg1, arg2);
    }
    if (target) {
        --g_xrayDepth;
    }
    if (enabled) {
        static thread_local uint64_t lastLogMs = 0;
        const uint64_t now = nowMs();
        if (now - lastLogMs >= kXrayLogPeriodMs) {
            lastLogMs = now;
            const uint64_t renderCalls = g_xrayRenderCalls.load(std::memory_order_relaxed);
            if (renderCalls != 0) {
                LOGI("xray: render=%llu targets=%llu patched=%llu",
                     static_cast<unsigned long long>(renderCalls),
                     static_cast<unsigned long long>(
                         g_xrayTargetCalls.load(std::memory_order_relaxed)),
                     static_cast<unsigned long long>(
                         g_xrayPatchedCalls.load(std::memory_order_relaxed)));
            }
        }
    }
}

struct XrayFlagRestore {
    void *state = nullptr;
    uint16_t saved = 0;
    ~XrayFlagRestore() {
        if (state != nullptr) {
            std::memcpy(state, &saved, sizeof(saved));
        }
    }
};

void bindStateDetour(void *ctx, void *state) {
    XrayFlagRestore restore;
    if (g_xrayDepth > 0 && state != nullptr) {
        std::memcpy(&restore.saved, state, sizeof(restore.saved));
        const uint16_t patched =
            static_cast<uint16_t>(restore.saved | kXrayStateBits);
        std::memcpy(state, &patched, sizeof(patched));
        restore.state = state;
        g_xrayPatchedCalls.fetch_add(1, std::memory_order_relaxed);
    }
    if (g_bindStateOrig != nullptr) {
        g_bindStateOrig(ctx, state);
    }
}

/** Copies the libc++ std::string at renderer+offset (the formatted name). */
bool readNameAt(uintptr_t renderer, size_t offset, char *out, uint32_t *outLen) {
    uint8_t first = 0;
    if (!readValue(renderer + offset, &first)) {
        return false;
    }
    const char *data = nullptr;
    size_t length = 0;
    if ((first & 1) != 0) {
        size_t longSize = 0;
        if (!readValue(renderer + offset + 0x8, &longSize)) {
            return false;
        }
        uintptr_t dataPtr = 0;
        if (!readValue(renderer + offset + 0x10, &dataPtr) || dataPtr == 0) {
            return false;
        }
        data = reinterpret_cast<const char *>(dataPtr);
        length = longSize;
    } else {
        data = reinterpret_cast<const char *>(renderer + offset + 1);
        length = static_cast<size_t>(first >> 1);
    }
    if (data == nullptr || length == 0) {
        return false;
    }
    length = std::min<size_t>(length, kMaxNameBytes);
    std::memcpy(out, data, length);
    out[length] = '\0';
    *outLen = static_cast<uint32_t>(length);
    return true;
}

bool readName(uintptr_t renderer, char *out, uint32_t *outLen) {
    return readNameAt(renderer, kNameOffset, out, outLen);
}

/**
 * Recognises the armor material from the item id string stored inline in the
 * Item object. process_vm_readv() reports unmapped memory as an error instead
 * of crashing; the window is split at the page boundary like in the armor
 * HUD module.
 */
bool readItemBytes(uintptr_t item, uint8_t *out, size_t outSize) {
    const uintptr_t page = static_cast<uintptr_t>(sysconf(_SC_PAGESIZE));
    const size_t first = std::min<size_t>(outSize, page - item % page);
    iovec local{out, outSize};
    iovec remote[2] = {
        {reinterpret_cast<void *>(item), first},
        {reinterpret_cast<void *>(item + first), outSize - first}};
    const ssize_t got =
        process_vm_readv(getpid(), &local, 1, remote, first < outSize ? 2 : 1, 0);
    return got > 0;
}

uint32_t recognizeMaterial(const uint8_t *bytes, size_t size) {
    struct Token {
        std::string_view token;
        uint32_t material;
    };
    static constexpr Token kTokens[] = {
        {"leather_", kMaterialLeather},   {"golden_", kMaterialGolden},
        {"chainmail_", kMaterialChainmail}, {"iron_", kMaterialIron},
        {"diamond_", kMaterialDiamond},   {"netherite_", kMaterialNetherite},
        {"turtle_", kMaterialTurtle},     {"elytra", kMaterialElytra},
    };
    size_t best = static_cast<size_t>(-1);
    uint32_t material = kMaterialOther;
    for (const Token &token : kTokens) {
        const uint8_t *start = bytes;
        const uint8_t *end = bytes + size;
        while (start + token.token.size() <= end) {
            const uint8_t *match = static_cast<const uint8_t *>(
                std::memchr(start, token.token[0], static_cast<size_t>(end - start) -
                                                        token.token.size() + 1));
            if (match == nullptr) {
                break;
            }
            if (std::memcmp(match, token.token.data(), token.token.size()) == 0) {
                const size_t offset = static_cast<size_t>(match - bytes);
                if (offset < best) {
                    best = offset;
                    material = token.material;
                }
                break;
            }
            start = match + 1;
        }
    }
    return material;
}

void captureArmor(uintptr_t actor, EspEntry *entry, uint64_t now) {
    if (g_getItem == nullptr) {
        return;
    }
    // The component lookup can throw while a world is being torn down; a
    // failed capture only keeps the previous armor for this entry.
    try {
        uint8_t itemBytes[kItemScanBytes];
        for (size_t slot = 0; slot < kArmorSlots; ++slot) {
            entry->armor[slot] = kMaterialNone;
            void *stack = g_getItem(reinterpret_cast<void *>(actor),
                                    static_cast<int>(slot));
            if (stack == nullptr) {
                continue;
            }
            uintptr_t itemHandle = 0;
            if (!readValue(reinterpret_cast<uintptr_t>(stack) + kStackItemHandleField,
                           &itemHandle) ||
                itemHandle == 0) {
                continue;  // an empty stack object is not equipment
            }
            uintptr_t item = 0;
            if (!readValue(itemHandle, &item) || item == 0) {
                continue;
            }
            if (!readItemBytes(item, itemBytes, sizeof(itemBytes))) {
                continue;
            }
            entry->armor[slot] = recognizeMaterial(itemBytes, sizeof(itemBytes));
        }
    } catch (...) {
        // keep whatever was in entry->armor
    }
    entry->armorAtMs = now;
}

void publish(uintptr_t actor, const float *rect, const char *name, bool hasName, uint64_t now) {
    std::unique_lock<std::mutex> lock(g_snapshotMutex, std::try_to_lock);
    if (!lock.owns_lock()) {
        return;  // the UI thread is reading right now; keep the previous frame
    }

    EspEntry *slot = nullptr;
    EspEntry *oldest = &g_entries[0];
    for (EspEntry &candidate : g_entries) {
        if (candidate.valid && candidate.actor == actor) {
            slot = &candidate;
            break;
        }
    }
    if (slot == nullptr) {
        for (EspEntry &candidate : g_entries) {
            if (!candidate.valid) {
                slot = &candidate;
                break;
            }
        }
    }
    if (slot == nullptr) {
        for (EspEntry &candidate : g_entries) {
            if (oldest == nullptr || !oldest->valid ||
                candidate.updatedAtMs < oldest->updatedAtMs) {
                oldest = &candidate;
            }
        }
        slot = oldest;  // all slots busy: drop the least recently updated entry
    }

    if (slot->actor != actor) {
        *slot = EspEntry{};
        slot->actor = actor;
    }
    if (hasName) {
        std::memcpy(slot->name, name, kNameStride);
        slot->nameLen = static_cast<uint32_t>(std::strlen(slot->name));
    }
    slot->left = rect[0];
    slot->right = rect[1];
    slot->top = rect[2];
    slot->bottom = rect[3];
    slot->updatedAtMs = now;
    slot->valid = true;

    if (now - slot->armorAtMs >= kArmorRefreshMs) {
        captureArmor(actor, slot, now);
    }
}

void renderDetour(void *self, void *ctx, void *screenCtx, void *renderData, void *arg5,
                  void *rectOut) {
    if (g_renderOrig != nullptr) {
        g_renderOrig(self, ctx, screenCtx, renderData, arg5, rectOut);
    }
    if (!g_enabled.load(std::memory_order_relaxed) || self == nullptr || ctx == nullptr ||
        rectOut == nullptr) {
        return;
    }

    uintptr_t actor = 0;
    if (!readValue(reinterpret_cast<uintptr_t>(ctx) + kCtxActorOffset, &actor) ||
        actor == 0) {
        return;
    }
    if (!isRemotePlayer(actor)) {
        return;
    }

    // The vanilla renderer writes the quad as [x0, x1, y0, y1]; with HUD y-down
    // coordinates x0/y0 are the left/top edges and x1/y1 the right/bottom ones.
    float rect[4] = {};
    std::memcpy(rect, rectOut, sizeof(rect));
    constexpr float kMaxCoord = 16384.0f;
    if (!std::isfinite(rect[0]) || !std::isfinite(rect[1]) || !std::isfinite(rect[2]) ||
        !std::isfinite(rect[3]) || rect[1] <= rect[0] || rect[3] <= rect[2] ||
        rect[0] < -kMaxCoord || rect[1] > kMaxCoord || rect[2] < -kMaxCoord ||
        rect[3] > kMaxCoord) {
        return;  // never publish a garbage quad
    }

    char name[kNameStride] = {};
    uint32_t nameLen = 0;
    const bool hasName = readName(reinterpret_cast<uintptr_t>(self), name, &nameLen);

    publish(actor, rect, name, hasName, nowMs());
}

// 1.26.60 HudNameTagRenderer::render (self, ctx, screenCtx, renderData): only
// tracks the current renderer for readNameAt(+0x28) while the original runs.
void renderDetour60(void *self, void *ctx, void *screenCtx, void *renderData) {
    const uintptr_t previous = g_currentRendererSelf;
    if (self != nullptr) {
        g_currentRendererSelf = reinterpret_cast<uintptr_t>(self);
    }
    if (g_renderOrig60 != nullptr) {
        g_renderOrig60(self, ctx, screenCtx, renderData);
    }
    g_currentRendererSelf = previous;
}

// 1.26.60 nametag background quad (s0=left, s1=top, s2=right, s3=bottom).
void quadDetour(void *self, void *actorPtr, void *text, float left, float top, float right,
                float bottom) {
    if (g_quadOrig != nullptr) {
        g_quadOrig(self, actorPtr, text, left, top, right, bottom);
    }
    if (!g_enabled.load(std::memory_order_relaxed) || actorPtr == nullptr) {
        return;
    }
    const uintptr_t returnAddress =
        reinterpret_cast<uintptr_t>(__builtin_return_address(0));
    if (returnAddress != g_expectedQuadReturn.load(std::memory_order_relaxed)) {
        return;  // some other nametag helper call site
    }
    const uintptr_t actor = reinterpret_cast<uintptr_t>(actorPtr);
    if (!isRemotePlayer(actor)) {
        return;
    }
    const float rect[4] = {left, right, top, bottom};
    constexpr float kMaxCoord = 16384.0f;
    if (!std::isfinite(rect[0]) || !std::isfinite(rect[1]) || !std::isfinite(rect[2]) ||
        !std::isfinite(rect[3]) || rect[1] <= rect[0] || rect[3] <= rect[2] ||
        rect[0] < -kMaxCoord || rect[1] > kMaxCoord || rect[2] < -kMaxCoord ||
        rect[3] > kMaxCoord) {
        return;  // never publish a garbage quad
    }
    char name[kNameStride] = {};
    uint32_t nameLen = 0;
    const uintptr_t renderer = g_currentRendererSelf;
    const bool hasName =
        renderer != 0 && readNameAt(renderer, kNameOffset60, name, &nameLen);
    publish(actor, rect, name, hasName, nowMs());
}

bool installHook() {
    const uintptr_t render = pl::memory::resolveVtableFunction(
        kRendererTypeName, kRenderVtableSlot, kModule);
    const bool profile12180 =
        render != 0 && isExecutable(reinterpret_cast<const void *>(render)) &&
        matchesEntry(render, kRenderEntry, sizeof(kRenderEntry)) &&
        matchesEntry(render + kRenderBodyPatternOffset, kRenderBodyPattern,
                     sizeof(kRenderBodyPattern));
    const uintptr_t base = moduleBase();
    const bool profile12660 =
        base != 0 && render == base + kRenderRva60 &&
        matchesEntry(render, kRenderEntry60, sizeof(kRenderEntry60));
    if (!profile12180 && !profile12660) {
        LOGE("HudNameTagRenderer::render was not found or did not match a known "
             "profile (slot %zu at 0x%" PRIxPTR ")",
             kRenderVtableSlot, render);
        return false;
    }

    uintptr_t getItem = 0;
    if (profile12180) {
        ensureGlossInitialized();
        const std::array<std::string, 1> signatures{std::string(kGetItemSignature)};
        const auto found = pl::memory::resolveSignatures(
            std::span<const std::string>(signatures), kModule);
        if (!found.empty()) {
            getItem = found.begin()->second;
        }
        if (getItem == 0 || !isExecutable(reinterpret_cast<const void *>(getItem)) ||
            !matchesEntry(getItem, kGetItemEntry, sizeof(kGetItemEntry))) {
            LOGE("ActorEquipmentComponent::getItem was not found or did not match "
                 "(0x%" PRIxPTR ")",
                 getItem);
            return false;
        }
    } else {
        getItem = base + kGetItemRva60;
        if (!isExecutable(reinterpret_cast<const void *>(getItem)) ||
            !matchesEntry(getItem, kGetItemEntry60, sizeof(kGetItemEntry60))) {
            LOGE("1.26.60 armor accessor did not match at 0x%" PRIxPTR, getItem);
            return false;
        }
    }

    // ESP v2 (x-ray) is 1.21.80-only; on 1.26.60 the overlay ESP works alone.
    uintptr_t slot6 = 0;
    uintptr_t bindState = 0;
    uintptr_t quad = 0;
    if (profile12180) {
        // ESP v2 (x-ray): slot 6 of MobRenderer is ActorRenderer::render; the
        // material state setter lives at a fixed RVA from the same module base.
        slot6 = pl::memory::resolveVtableFunction(
            kMobRendererTypeName, kSlot6VtableSlot, kModule);
        if (slot6 == 0 || !isExecutable(reinterpret_cast<const void *>(slot6)) ||
            !matchesEntry(slot6, kSlot6Entry, sizeof(kSlot6Entry))) {
            LOGE("ActorRenderer::render (MobRenderer slot %zu) was not found or did not "
                 "match (0x%" PRIxPTR ")",
                 kSlot6VtableSlot, slot6);
            return false;
        }
        const uintptr_t moduleBase = slot6 - kSlot6Rva;
        bindState = moduleBase + kBindStateRva;
        if (!isExecutable(reinterpret_cast<const void *>(bindState)) ||
            !matchesEntry(bindState, kBindStateEntry, sizeof(kBindStateEntry))) {
            LOGE("Material state setter at RVA 0x%" PRIxPTR " did not match the 1.21.80 "
                 "profile (base 0x%" PRIxPTR ", target 0x%" PRIxPTR ")",
                 kBindStateRva, moduleBase, bindState);
            return false;
        }
    } else {
        quad = base + kQuadRendererRva60;
        if (!isExecutable(reinterpret_cast<const void *>(quad)) ||
            !matchesEntry(quad, kQuadEntry60, sizeof(kQuadEntry60))) {
            LOGE("1.26.60 nametag background helper did not match at 0x%" PRIxPTR, quad);
            return false;
        }
    }

    // Resolution failures above are retryable (the game library may simply not
    // be loaded yet). The first actual hook call is not: if it half-succeeds, a
    // second attempt could stack a detour on an already patched prologue.
    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                    std::memory_order_acq_rel)) {
        LOGE("ESP hook installation was already attempted and did not complete");
        return false;
    }

    g_getItem = reinterpret_cast<GetItemFn>(getItem);
    if (profile12180) {
        if (pl::memory::hook(reinterpret_cast<void *>(render),
                             reinterpret_cast<void *>(renderDetour),
                             reinterpret_cast<void **>(&g_renderOrig),
                             pl::memory::HookPriority::High) != 0 ||
            g_renderOrig == nullptr) {
            LOGE("Failed to install HudNameTagRenderer::render hook at 0x%" PRIxPTR, render);
            g_getItem = nullptr;
            return false;
        }
    } else {
        g_expectedQuadReturn.store(base + kQuadReturnRva60, std::memory_order_relaxed);
        if (pl::memory::hook(reinterpret_cast<void *>(render),
                             reinterpret_cast<void *>(renderDetour60),
                             reinterpret_cast<void **>(&g_renderOrig60),
                             pl::memory::HookPriority::High) != 0 ||
            g_renderOrig60 == nullptr ||
            pl::memory::hook(reinterpret_cast<void *>(quad),
                             reinterpret_cast<void *>(quadDetour),
                             reinterpret_cast<void **>(&g_quadOrig),
                             pl::memory::HookPriority::High) != 0 ||
            g_quadOrig == nullptr) {
            LOGE("Failed to install 1.26.60 ESP hooks (render 0x%" PRIxPTR
                 ", quad 0x%" PRIxPTR ")",
                 render, quad);
            g_getItem = nullptr;
            return false;
        }
        LOGI("ESP ready (1.26.60 overlay profile: render 0x%" PRIxPTR
             ", quad 0x%" PRIxPTR ", getItem 0x%" PRIxPTR "); x-ray disabled",
             render, quad, getItem);
        return true;
    }

    const bool slot6Hooked =
        pl::memory::hook(reinterpret_cast<void *>(slot6),
                         reinterpret_cast<void *>(slot6Detour),
                         reinterpret_cast<void **>(&g_slot6Orig),
                         pl::memory::HookPriority::High) == 0 &&
        g_slot6Orig != nullptr;
    const bool bindStateHooked =
        pl::memory::hook(reinterpret_cast<void *>(bindState),
                         reinterpret_cast<void *>(bindStateDetour),
                         reinterpret_cast<void **>(&g_bindStateOrig),
                         pl::memory::HookPriority::High) == 0 &&
        g_bindStateOrig != nullptr;
    if (slot6Hooked && bindStateHooked) {
        LOGI("ESP x-ray ready (slot6 0x%" PRIxPTR ", bindState 0x%" PRIxPTR ")", slot6,
             bindState);
    } else {
        LOGE("ESP x-ray hooks failed (slot6=%d bindState=%d); the overlay ESP stays active",
             slot6Hooked ? 1 : 0, bindStateHooked ? 1 : 0);
    }

    LOGI("ESP ready (render 0x%" PRIxPTR ", getItem 0x%" PRIxPTR ")", render, getItem);
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_EspMod_nativeInit(JNIEnv *, jclass) {
    if (g_initialized.load(std::memory_order_acquire)) {
        return JNI_TRUE;
    }
    if (g_installAttempted.load(std::memory_order_acquire)) {
        // A previous attempt already patched (or half-patched) the render slot;
        // never hook twice.
        return JNI_FALSE;
    }
    if (!installHook()) {
        return JNI_FALSE;
    }
    g_initialized.store(true, std::memory_order_release);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_EspMod_nativeSetEnabled(JNIEnv *, jclass,
                                                                            jboolean enabled) {
    g_enabled.store(enabled == JNI_TRUE && g_initialized.load(std::memory_order_acquire),
                    std::memory_order_relaxed);
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_EspMod_nativeIsInitialized(JNIEnv *,
                                                                               jclass) {
    return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

/**
 * Copies the fresh ESP entries into the Java arrays. rects is filled with
 * count * 4 floats (left, right, top, bottom in HUD pixels), armor with
 * count * 4 material codes and names with count * 48 bytes of NUL-terminated
 * UTF-8. Returns the entry count; 0 while the module is off or has no data.
 */
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_EspMod_nativeFillEsp(
    JNIEnv *env, jclass, jfloatArray rects, jintArray armor, jbyteArray names) {
    if (env == nullptr || !g_enabled.load(std::memory_order_acquire)) {
        return 0;
    }
    if (rects == nullptr || armor == nullptr || names == nullptr) {
        return 0;
    }
    const jsize rectsCapacity = env->GetArrayLength(rects) / 4;
    const jsize armorCapacity = env->GetArrayLength(armor) / 4;
    const jsize namesCapacity = env->GetArrayLength(names) / static_cast<jsize>(kNameStride);
    const jsize capacity = std::min(std::min(rectsCapacity, armorCapacity), namesCapacity);
    if (capacity <= 0) {
        return 0;
    }

    const uint64_t now = nowMs();
    float rectOut[kMaxEntries * 4];
    jint armorOut[kMaxEntries * 4];
    char nameOut[kMaxEntries * kNameStride];
    jsize count = 0;

    {
        std::lock_guard<std::mutex> lock(g_snapshotMutex);
        for (const EspEntry &entry : g_entries) {
            if (count >= capacity || count >= static_cast<jsize>(kMaxEntries)) {
                break;
            }
            if (!entry.valid || now - entry.updatedAtMs > kStaleMs) {
                continue;
            }
            const jsize base = count * 4;
            rectOut[base + 0] = entry.left;
            rectOut[base + 1] = entry.right;
            rectOut[base + 2] = entry.top;
            rectOut[base + 3] = entry.bottom;
            for (size_t slot = 0; slot < kArmorSlots; ++slot) {
                armorOut[base + slot] = static_cast<jint>(entry.armor[slot]);
            }
            std::memcpy(nameOut + count * kNameStride, entry.name, kNameStride);
            ++count;
        }
    }

    if (count == 0) {
        return 0;
    }
    env->SetFloatArrayRegion(rects, 0, count * 4, rectOut);
    env->SetIntArrayRegion(armor, 0, count * 4, armorOut);
    env->SetByteArrayRegion(names, 0, count * static_cast<jsize>(kNameStride),
                            reinterpret_cast<const jbyte *>(nameOut));
    return count;
}

}  // extern "C"
