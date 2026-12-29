// Nametag icon for the in-game HUD.
//
// The module hooks HudNameTagRenderer::render (verified on Minecraft 1.21.80
// libminecraftpe.so) and, after the game has drawn its own name tag, reads the screen-pixel
// rectangle the game itself computed. That rect is written by the vanilla renderer into its
// 6th argument (an out-buffer), so we never recompute text metrics or projection: we copy
// four floats. The Java overlay draws the client icon to the left of that rectangle.
//
// The icon is only published for the local player. The local player is detected
// by comparing the rendered actor's vptr against the LocalPlayer primary vtable address
// point (typeinfo "11LocalPlayer"), resolved once at install time by scanning the game's
// RTTI tables via Gloss and byte-verified. No game function is called from JNI;
// nativeFillRect() only copies the cached snapshot, and the render hook only reads memory.
//
// Safety:
//   * the hook is installed at most once per process and only after the render
//     slot and the LocalPlayer vtable were resolved and byte-verified; otherwise
//     NametagMod.init() fails closed;
//   * the offsets, vtable slot and signatures below were verified on Minecraft
//     1.21.80 (libminecraftpe.so); the Java wrapper refuses to install anywhere
//     else;
//   * a failed hook install rolls back before the module is marked initialized.
#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>

#include <atomic>
#include <cinttypes>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <ctime>
#include <mutex>
#include <string>
#include <string_view>

#include "pl/Gloss.h"
#include "pl/memory/Hook.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "LeviNametag"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr std::string_view kModule = "libminecraftpe.so";

// Itanium RTTI name of the renderer, including its length prefix. The vtable lives at
// 0x0e6eba10; the render function sits at slot 17 counted from the vtable address point
// (base + 0x10 + 17 * 8 == base + 0x98 == 0x05f0c8f0).
constexpr std::string_view kRendererTypeName = "15NameTagRenderer";
constexpr size_t kRenderVtableSlot = 17;

// HudNameTagRenderer::render prologue (sub sp, sp, #0x170; SIMD/int saves).
constexpr uint8_t kRenderEntry[] = {
    0xff, 0xc3, 0x05, 0xd1, 0xec, 0x73, 0x00, 0xfd, 0xeb, 0x2b, 0x0f, 0x6d,
    0xe9, 0x23, 0x10, 0x6d};

// Pack19 pattern for the same function, 32 exact bytes at function+0x1c; it covers the
// remaining callee-saved register stores and the first argument shuffling. Verified
// byte-for-byte in 1.21.80.
constexpr uint8_t kRenderBodyPattern[] = {
    0xfa, 0x67, 0x13, 0xa9, 0xf8, 0x5f, 0x14, 0xa9, 0xf6, 0x57, 0x15, 0xa9,
    0xf4, 0x4f, 0x16, 0xa9, 0x5c, 0xd0, 0x3b, 0xd5, 0xf3, 0x03, 0x00, 0xaa,
    0x88, 0x17, 0x40, 0xf9, 0xe0, 0x03, 0x03, 0xaa};
constexpr size_t kRenderBodyPatternOffset = 0x1c;

// 1.26.60 profile. HudNameTagRenderer::render is still at vtable slot 17 but its
// signature lost the out-buffer argument (only self, ctx, screenCtx, renderData);
// the tag quad is computed on the stack and handed to the shared nametag
// background helper (RVA 0x99d2968, called from 0x9a289d0 with the rectangle in
// s0=left, s1=top, s2=right, s3=bottom and the actor in x1). We therefore hook
// that helper, accept only calls returning to 0x9a289d4 inside the renderer and
// publish the rectangle for the local player. The render entry is verified as a
// profile anchor as well.
constexpr uintptr_t kRenderRva60 = 0x9a2861c;
constexpr uintptr_t kQuadRendererRva60 = 0x99d2968;
constexpr uintptr_t kQuadReturnRva60 = 0x9a289d4;
constexpr uint8_t kRenderEntry60[] = {
    0xff, 0xc3, 0x05, 0xd1, 0xec, 0x73, 0x00, 0xfd, 0xeb, 0x2b, 0x0f, 0x6d,
    0xe1, 0x23, 0x10, 0x6d, 0xfd, 0x7b, 0x11, 0xa9, 0xfc, 0x6f, 0x12, 0xa9,
    0xfa, 0x67, 0x13, 0xa9, 0xf8, 0x5f, 0x14, 0xa9, 0xf6, 0x57, 0x15, 0xa9,
    0xf4, 0x4f, 0x16, 0xa9, 0xfd, 0x43, 0x04, 0x91, 0x5a, 0xd0, 0x3b, 0xd5};
constexpr uint8_t kQuadEntry60[] = {
    0xff, 0x03, 0x02, 0xd1, 0xeb, 0x2b, 0x03, 0x6d, 0xe9, 0x23, 0x04, 0x6d,
    0xfd, 0x7b, 0x05, 0xa9, 0xf5, 0x33, 0x00, 0xf9, 0xf4, 0x4f, 0x07, 0xa9,
    0xfd, 0x43, 0x01, 0x91, 0x55, 0xd0, 0x3b, 0xd5};
constexpr size_t kCtxActorOffset = 0x10;

// LocalPlayer RTTI type name (Itanium ABI length-prefixed, NUL-terminated). The primary
// vtable address point is what an object's vptr actually points to.
constexpr std::string_view kLocalPlayerTypeName = "11LocalPlayer";

// How long a snapshot stays usable after the last own-name-tag render. The render hook
// runs once per frame while the tag is visible, so this only hides the icon when the tag
// disappears (sneak, third-person off, menu covers it, world unload).
constexpr uint64_t kStaleMs = 250;

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};
std::atomic<uintptr_t> g_localPlayerVptr{0};

using RenderFn = void (*)(void *, void *, void *, void *, void *, void *);
RenderFn g_renderOrig = nullptr;

using QuadFn = void (*)(void *, void *, void *, float, float, float, float);
QuadFn g_quadOrig = nullptr;
std::atomic<uintptr_t> g_expectedQuadReturn{0};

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

std::mutex g_snapshotMutex;
struct Snapshot {
    float left = 0.0f;
    float right = 0.0f;
    float top = 0.0f;
    float bottom = 0.0f;
    uint64_t capturedAtMs = 0;
    bool valid = false;
};
Snapshot g_snapshot;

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

std::once_flag g_glossOnce;

void ensureGlossInitialized() {
    std::call_once(g_glossOnce, [] { GlossInit(true); });
}

bool readMemory(uintptr_t address, void *out, size_t size) {
    if (address == 0 || out == nullptr || size == 0) {
        return false;
    }
    std::memcpy(out, reinterpret_cast<const void *>(address), size);
    return true;
}

uintptr_t readPointer(uintptr_t base, size_t offset) {
    uintptr_t value = 0;
    std::memcpy(&value, reinterpret_cast<const void *>(base + offset), sizeof(value));
    return value;
}

uintptr_t findBytes(uintptr_t base, size_t size, const void *pattern, size_t patternSize) {
    if (base == 0 || pattern == nullptr || patternSize == 0 || size < patternSize) {
        return 0;
    }
    const auto *patternBytes = static_cast<const uint8_t *>(pattern);
    const uint8_t first = patternBytes[0];
    const size_t lastStart = size - patternSize;
    size_t offset = 0;
    while (offset <= lastStart) {
        const void *match = std::memchr(reinterpret_cast<const void *>(base + offset), first,
                                        lastStart - offset + 1);
        if (match == nullptr) {
            return 0;
        }
        if (std::memcmp(match, pattern, patternSize) == 0) {
            return reinterpret_cast<uintptr_t>(match);
        }
        offset = reinterpret_cast<uintptr_t>(match) - base + 1;
    }
    return 0;
}

/**
 * Resolves and verifies the LocalPlayer primary vtable address point by scanning RTTI.
 *
 * Mirrors the preloader's Vtable.cpp: the mangled type name lives in .rodata, the typeinfo
 * object ([vtable ptr][name ptr]) in .data.rel.ro, and the primary vtable starts with
 * [offset-to-top == 0][typeinfo ptr] followed by the address point. The first slot at that
 * address point must be an executable address before the pointer is trusted.
 */
uintptr_t resolveLocalPlayerVptr() {
    ensureGlossInitialized();

    const std::string module(kModule);
    size_t rodataSize = 0;
    const uintptr_t rodata = GlossGetLibSection(module.c_str(), ".rodata", &rodataSize);
    if (rodata == 0 || rodataSize == 0) {
        LOGE("libminecraftpe.so .rodata section not found");
        return 0;
    }

    const uintptr_t typeName = findBytes(rodata, rodataSize, kLocalPlayerTypeName.data(),
                                         kLocalPlayerTypeName.size() + 1);
    if (typeName == 0) {
        LOGE("LocalPlayer typeinfo name not found");
        return 0;
    }

    size_t relRoSize = 0;
    const uintptr_t relRo = GlossGetLibSection(module.c_str(), ".data.rel.ro", &relRoSize);
    if (relRo == 0 || relRoSize < sizeof(uintptr_t) * 3) {
        LOGE("libminecraftpe.so .data.rel.ro section not found");
        return 0;
    }

    uintptr_t typeInfo = 0;
    for (size_t offset = sizeof(uintptr_t); offset + sizeof(uintptr_t) <= relRoSize;
         offset += sizeof(uintptr_t)) {
        if (readPointer(relRo, offset) == typeName) {
            typeInfo = relRo + offset - sizeof(uintptr_t);
            break;
        }
    }
    if (typeInfo == 0) {
        LOGE("LocalPlayer typeinfo object not found");
        return 0;
    }

    uintptr_t addressPoint = 0;
    for (size_t offset = sizeof(uintptr_t); offset + sizeof(uintptr_t) <= relRoSize;
         offset += sizeof(uintptr_t)) {
        if (readPointer(relRo, offset) != typeInfo) {
            continue;
        }
        if (readPointer(relRo, offset - sizeof(uintptr_t)) != 0) {
            continue;  // not the primary vtable (offset-to-top must be 0)
        }
        const uintptr_t candidate = relRo + offset + sizeof(uintptr_t);
        uintptr_t firstSlot = 0;
        if (!readMemory(candidate, &firstSlot, sizeof(firstSlot)) ||
            !isExecutable(reinterpret_cast<const void *>(firstSlot))) {
            continue;
        }
        addressPoint = candidate;
        break;
    }
    if (addressPoint == 0) {
        LOGE("LocalPlayer primary vtable address point not found");
        return 0;
    }

    LOGI("LocalPlayer vtable resolved at 0x%" PRIxPTR, addressPoint);
    return addressPoint;
}

// The rectangle is in the game's HUD pixel space (top-left origin, y grows downward), the
// same units the HUD/name-tag layout uses: pos + 0.5 * size is the box center and the vanilla
// renderer measures text/padding in pixels. Only clearly bogus values are rejected.
void publish(float left, float right, float top, float bottom) {
    constexpr float kMaxCoord = 16384.0f;
    if (!std::isfinite(left) || !std::isfinite(right) || !std::isfinite(top) ||
        !std::isfinite(bottom) || right <= left || bottom <= top || left < -kMaxCoord ||
        right > kMaxCoord || top < -kMaxCoord || bottom > kMaxCoord) {
        return;  // never publish a garbage quad
    }

    Snapshot next;
    next.left = left;
    next.right = right;
    next.top = top;
    next.bottom = bottom;
    next.capturedAtMs = nowMs();
    next.valid = true;

    std::unique_lock<std::mutex> lock(g_snapshotMutex, std::try_to_lock);
    if (!lock.owns_lock()) {
        return;  // the UI thread is reading right now; keep the previous frame
    }
    g_snapshot = next;
}

void renderDetour(void *self, void *ctx, void *screenCtx, void *renderData, void *arg5,
                  void *rectOut) {
    if (g_renderOrig != nullptr) {
        g_renderOrig(self, ctx, screenCtx, renderData, arg5, rectOut);
    }
    if (!g_enabled.load(std::memory_order_relaxed) || ctx == nullptr || rectOut == nullptr) {
        return;
    }

    const uintptr_t localPlayerVptr = g_localPlayerVptr.load(std::memory_order_relaxed);
    if (localPlayerVptr == 0) {
        return;
    }

    uintptr_t actor = 0;
    if (!readMemory(reinterpret_cast<uintptr_t>(ctx) + kCtxActorOffset, &actor, sizeof(actor)) ||
        actor == 0) {
        return;
    }

    uintptr_t actorVptr = 0;
    if (!readMemory(actor, &actorVptr, sizeof(actorVptr)) || actorVptr != localPlayerVptr) {
        return;
    }

    float rect[4] = {};
    std::memcpy(rect, rectOut, sizeof(rect));
    // The vanilla renderer writes the quad as [x0, x1, y0, y1]; with HUD y-down coordinates
    // x0/y0 are the left/top edges and x1/y1 the right/bottom edges.
    publish(rect[0], rect[1], rect[2], rect[3]);
}

// 1.26.60 nametag background quad (s0=left, s1=top, s2=right, s3=bottom).
void quadDetour(void *self, void *actor, void *text, float left, float top, float right,
                float bottom) {
    if (g_quadOrig != nullptr) {
        g_quadOrig(self, actor, text, left, top, right, bottom);
    }
    if (!g_enabled.load(std::memory_order_relaxed) || actor == nullptr) {
        return;
    }
    const uintptr_t returnAddress =
        reinterpret_cast<uintptr_t>(__builtin_return_address(0));
    if (returnAddress != g_expectedQuadReturn.load(std::memory_order_relaxed)) {
        return;  // some other nametag helper call site
    }
    const uintptr_t localPlayerVptr = g_localPlayerVptr.load(std::memory_order_relaxed);
    if (localPlayerVptr == 0) {
        return;
    }
    uintptr_t actorVptr = 0;
    if (!readMemory(reinterpret_cast<uintptr_t>(actor), &actorVptr, sizeof(actorVptr)) ||
        actorVptr != localPlayerVptr) {
        return;
    }
    publish(left, right, top, bottom);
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
        LOGE("HudNameTagRenderer::render was not found or did not match a known profile "
             "(slot %zu at 0x%" PRIxPTR ")",
             kRenderVtableSlot, render);
        return false;
    }

    uintptr_t hookTarget = render;
    void *detour = reinterpret_cast<void *>(renderDetour);
    void **orig = reinterpret_cast<void **>(&g_renderOrig);
    uintptr_t expectedReturn = 0;
    if (!profile12180) {
        const uintptr_t quad = base + kQuadRendererRva60;
        if (!isExecutable(reinterpret_cast<const void *>(quad)) ||
            !matchesEntry(quad, kQuadEntry60, sizeof(kQuadEntry60))) {
            LOGE("1.26.60 nametag background helper did not match at 0x%" PRIxPTR, quad);
            return false;
        }
        hookTarget = quad;
        detour = reinterpret_cast<void *>(quadDetour);
        orig = reinterpret_cast<void **>(&g_quadOrig);
        expectedReturn = base + kQuadReturnRva60;
    }

    const uintptr_t localPlayerVptr = resolveLocalPlayerVptr();
    if (localPlayerVptr == 0) {
        return false;
    }

    // The first actual hook call is not retryable: if it half-succeeds, a second attempt
    // would stack a detour on an already patched prologue.
    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true, std::memory_order_acq_rel)) {
        LOGE("nametag hook installation was already attempted and did not complete");
        return false;
    }

    g_localPlayerVptr.store(localPlayerVptr, std::memory_order_relaxed);
    g_expectedQuadReturn.store(expectedReturn, std::memory_order_relaxed);
    if (pl::memory::hook(reinterpret_cast<void *>(hookTarget), detour, orig,
                         pl::memory::HookPriority::High) != 0 ||
        *orig == nullptr) {
        LOGE("Failed to install nametag hook at 0x%" PRIxPTR, hookTarget);
        g_localPlayerVptr.store(0, std::memory_order_relaxed);
        g_expectedQuadReturn.store(0, std::memory_order_relaxed);
        return false;
    }

    LOGI("nametag HUD ready (profile %s, target 0x%" PRIxPTR ", localPlayer vptr 0x%" PRIxPTR
         ")",
         profile12180 ? "1.21.80" : "1.26.60", hookTarget, localPlayerVptr);
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NametagMod_nativeInit(JNIEnv *, jclass) {
    if (g_initialized.load(std::memory_order_acquire)) {
        return JNI_TRUE;
    }
    if (g_installAttempted.load(std::memory_order_acquire)) {
        // A previous attempt already patched (or half-patched) the render slot; never hook twice.
        return JNI_FALSE;
    }
    if (!installHook()) {
        return JNI_FALSE;
    }

    g_initialized.store(true, std::memory_order_release);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NametagMod_nativeSetEnabled(JNIEnv *, jclass,
                                                                               jboolean enabled) {
    g_enabled.store(enabled == JNI_TRUE && g_initialized.load(std::memory_order_acquire),
                    std::memory_order_relaxed);
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NametagMod_nativeIsInitialized(JNIEnv *,
                                                                                  jclass) {
    return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

// Fills `out` (length >= 4) with the own-name-tag rectangle in HUD pixels:
// [left, right, top, bottom]. Returns JNI_TRUE while the snapshot is fresh and the module is
// enabled.
JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NametagMod_nativeFillRect(JNIEnv *env, jclass,
                                                                             jfloatArray out) {
    if (out == nullptr || env->GetArrayLength(out) < 4) {
        return JNI_FALSE;
    }

    float rect[4] = {};
    bool fresh = false;
    {
        std::lock_guard<std::mutex> lock(g_snapshotMutex);
        if (g_snapshot.valid && g_initialized.load(std::memory_order_relaxed) &&
            g_enabled.load(std::memory_order_relaxed) &&
            nowMs() - g_snapshot.capturedAtMs <= kStaleMs) {
            rect[0] = g_snapshot.left;
            rect[1] = g_snapshot.right;
            rect[2] = g_snapshot.top;
            rect[3] = g_snapshot.bottom;
            fresh = true;
        }
    }

    if (fresh) {
        env->SetFloatArrayRegion(out, 0, 4, rect);
    }
    return fresh ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
