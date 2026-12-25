// NoRender native module (Minecraft Bedrock 1.21.80, libminecraftpe.so).
//
// Removes the visual fog and the screen effects of Blindness (id 15),
// Darkness (id 30) and Nausea (id 9) without touching gameplay logic:
//
//   * Fog: a detour on the fog render pass (RVA 0x7459ea4) that returns
//     immediately while the module is enabled. The pass itself computes the
//     fog factor, colour and the PerFrameConstants FOG_CONTROL/FOG_COLOR
//     values for the frame; skipping it leaves no fog to render.
//   * Effects: detours on Mob::hasEffect (RVA 0xaf65ca4) and Mob::getEffect
//     (RVA 0xaf65d1c). Both receive the Mob in x0 and the MobEffect* in x1;
//     the effect id is read exactly like the game's own getter
//     (RVA 0xab7daa8: `ldr w0, [x0, #8]; ret`). While enabled, hasEffect
//     answers false and getEffect answers nullptr for ids 9/15/30, so every
//     consumer that asks the effect system (camera/vision predicates, view
//     bobbing, HUD overlays, lightmap) sees no active effect. The effect is
//     never removed from the player: nothing is written into game memory and
//     the effect timer/duration keeps running normally.
//
// When the module is disabled every detour forwards the call to the original
// function unchanged (full pass-through).
//
// Fail closed: the image base is taken from the dynamic loader
// (dl_iterate_phdr), the ELF header and the full entry prefixes of all three
// hooked functions plus the id getter are byte-verified against the 1.21.80
// profile before any hook is installed; a failed install rolls back the hooks
// already placed. Hooks are installed at most once per process
// (g_installAttempted CAS). On game threads the detours only perform atomic
// loads and a 32-bit read of the effect id; JNI setters only flip an atomic.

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

// Verified 1.21.80 profile. The text segment is mapped vaddr == file offset,
// so these RVAs are also the load-relative addresses.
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

// MobEffect id lives at +8 (the game's getter is `ldr w0, [x0, #8]; ret`).
constexpr size_t kEffectIdOffset = 8;

// MobEffect ids hidden from the effect queries: nausea, blindness, darkness.
constexpr uint32_t kEffectNausea = 9;
constexpr uint32_t kEffectBlindness = 15;
constexpr uint32_t kEffectDarkness = 30;

using HasEffectFn = bool (*)(void *, void *);
using GetEffectFn = void *(*)(void *, void *);
using RenderFogFn = void (*)(void *);

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};
std::mutex g_initMutex;

HasEffectFn g_hasEffectOrig = nullptr;
GetEffectFn g_getEffectOrig = nullptr;
RenderFogFn g_renderFogOrig = nullptr;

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

// Game-thread fast path: only called with the MobEffect* the game itself is
// about to dereference, so a null check is enough.
inline bool isHiddenEffect(const void *effect) {
    if (effect == nullptr) {
        return false;
    }
    uint32_t id = 0;
    std::memcpy(&id, static_cast<const uint8_t *>(effect) + kEffectIdOffset, sizeof(id));
    return id == kEffectNausea || id == kEffectBlindness || id == kEffectDarkness;
}

bool hasEffectDetour(void *mob, void *effect) {
    if (g_enabled.load(std::memory_order_relaxed) && isHiddenEffect(effect)) {
        return false;
    }
    return g_hasEffectOrig != nullptr ? g_hasEffectOrig(mob, effect) : false;
}

void *getEffectDetour(void *mob, void *effect) {
    if (g_enabled.load(std::memory_order_relaxed) && isHiddenEffect(effect)) {
        return nullptr;
    }
    return g_getEffectOrig != nullptr ? g_getEffectOrig(mob, effect) : nullptr;
}

void renderFogDetour(void *self) {
    if (g_enabled.load(std::memory_order_relaxed)) {
        return;
    }
    if (g_renderFogOrig != nullptr) {
        g_renderFogOrig(self);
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

    // 2) Fail closed: verify the ELF header and the exact entry prefix of
    //    every function this module hooks (plus the effect id getter that
    //    documents the +8 id offset). None of these is hooked by another
    //    inbuilt module.
    const auto *elfMagic = reinterpret_cast<const uint8_t *>(base);
    if (elfMagic[0] != 0x7f || elfMagic[1] != 'E' || elfMagic[2] != 'L' ||
        elfMagic[3] != 'F') {
        LOGE("Image at 0x%" PRIxPTR " is not an ELF image", base);
        return false;
    }
    const uintptr_t hasEffectAddr = base + kHasEffectRva;
    const uintptr_t getEffectAddr = base + kGetEffectRva;
    const uintptr_t renderFogAddr = base + kRenderFogRva;
    const uintptr_t idGetterAddr = base + kEffectIdGetterRva;
    if (!matchesEntry(hasEffectAddr, kHasEffectEntry, sizeof(kHasEffectEntry)) ||
        !matchesEntry(getEffectAddr, kGetEffectEntry, sizeof(kGetEffectEntry)) ||
        !matchesEntry(renderFogAddr, kRenderFogEntry, sizeof(kRenderFogEntry)) ||
        !matchesEntry(idGetterAddr, kEffectIdGetterEntry, sizeof(kEffectIdGetterEntry))) {
        LOGE("NoRender targets did not match the verified 1.21.80 profile (base=0x%" PRIxPTR
             ", hasEffect=0x%" PRIxPTR ", getEffect=0x%" PRIxPTR ", renderFog=0x%" PRIxPTR
             ", idGetter=0x%" PRIxPTR ")",
             base, hasEffectAddr, getEffectAddr, renderFogAddr, idGetterAddr);
        return false;
    }

    // Resolution/verification failures above are retryable. The first actual
    // hook call is not: a partial install must never be stacked on.
    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                    std::memory_order_acq_rel)) {
        return false;
    }

    if (pl::memory::hook(reinterpret_cast<void *>(hasEffectAddr),
                         reinterpret_cast<void *>(hasEffectDetour),
                         reinterpret_cast<void **>(&g_hasEffectOrig)) != 0 ||
        g_hasEffectOrig == nullptr) {
        LOGE("Failed to install hasEffect hook at 0x%" PRIxPTR, hasEffectAddr);
        return false;
    }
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

    LOGI("NoRender hooked: base=0x%" PRIxPTR " hasEffect=0x%" PRIxPTR
         " getEffect=0x%" PRIxPTR " renderFog=0x%" PRIxPTR,
         base, hasEffectAddr, getEffectAddr, renderFogAddr);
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
