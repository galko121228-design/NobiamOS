// Fullbright for the in-game overlay.
//
// The module rewrites the lightmap every time the game regenerates it (verified on
// Minecraft 1.21.80 libminecraftpe.so):
//
//   LightTextureImageBuilder vtables (slot 3 = terrain/End generator, slot 4 = shared secondary):
//     28BaseLightTextureImageBuilder         slot 3 -> 0x07514410, slot 4 -> 0x07513fa0
//     33OverworldLightTextureImageBuilder    slot 3 -> 0x07514410, slot 4 -> 0x07513fa0
//     30NetherLightTextureImageBuilder       slot 3 -> 0x07514410, slot 4 -> 0x07513fa0
//     30TheEndLightTextureImageBuilder       slot 3 -> 0x04aa74b0, slot 4 -> 0x07513fa0
//
// Both generators and the shared secondary writer receive the lightmap image in x2. Its pixel
// buffer lives at *(void **)(image + 0x18) (FUN_0e20c638 is just `return *param_1`), a 16x16 RGBA8
// texture = 256 pixels = 1024 bytes. After calling the original writer we fill that buffer with
// 0xFF: the game still builds the lightmap normally, then uploads an all-white texture.
//
// The shared orchestrator FUN_07515af0 runs from the frame render paths, but it only calls the
// writers when the "light settings changed?" predicate (FUN_07513b34, called at 07515bdc)
// reports a change or the dimension flag flipped. A bare toggle therefore sat idle until the
// next natural regeneration (world/dimension change), which is why Fullbright used to work only
// after re-entering a world. The predicate is hooked as well: after every enable/disable the
// detour answers "changed" until a writer call - proof that a regeneration really ran - clears
// the request again. One forced regeneration applies (or restores) the lightmap on the next
// frame, and nothing is repeated while the request is idle.
//
// Safety:
//   * all three writers are resolved from their builder RTTI vtables and cross-checked against
//     unique 48-byte signatures taken at function+0x20, then byte-verified at entry and +0x20;
//     the predicate is resolved from two independent signatures (entry and function+0xC0) that
//     must agree on the same address and is byte-verified the same way; any mismatch makes
//     FullbrightMod.init() fail closed;
//   * the hooks are installed at most once per process (g_installAttempted CAS); a failed install
//     rolls back hooks that were already placed and leaves the module disabled;
//   * no game function is called from JNI; nativeSetEnabled() only flips an atomic flag.
#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>

#include <array>
#include <atomic>
#include <cinttypes>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <span>
#include <string>
#include <string_view>

#include "pl/memory/Hook.hpp"
#include "pl/memory/Signature.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "LeviFullbright"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr std::string_view kModule = "libminecraftpe.so";

// Itanium RTTI names, including their length prefix.
constexpr std::string_view kBaseBuilderTypeName = "28BaseLightTextureImageBuilder";
constexpr std::string_view kOverworldBuilderTypeName = "33OverworldLightTextureImageBuilder";
constexpr std::string_view kNetherBuilderTypeName = "30NetherLightTextureImageBuilder";
constexpr std::string_view kEndBuilderTypeName = "30TheEndLightTextureImageBuilder";
constexpr size_t kGeneratorVtableSlot = 3;
constexpr size_t kSecondaryVtableSlot = 4;

constexpr size_t kImageBufferOffset = 0x18;
constexpr size_t kLightmapBytes = 16 * 16 * 4;
constexpr size_t kBodyPatternOffset = 0x20;

// Writer A (0x07513fa0, shared slot 4). Prologue: frame + callee-saved registers, up to x28/x27.
constexpr uint8_t kWriterAEntry[] = {
    0xff, 0x83, 0x04, 0xd1, 0xef, 0x3b, 0x08, 0x6d, 0xed, 0x33, 0x09, 0x6d, 0xeb, 0x2b, 0x0a, 0x6d,
    0xe9, 0x23, 0x0b, 0x6d, 0xfd, 0x7b, 0x0c, 0xa9, 0xfd, 0x03, 0x03, 0x91, 0xfc, 0x6f, 0x0d, 0xa9};
// Writer B (0x07514410, slot 3 for Base/Overworld/Nether).
constexpr uint8_t kWriterBEntry[] = {
    0xff, 0x03, 0x05, 0xd1, 0xef, 0x3b, 0x0a, 0x6d, 0xed, 0x33, 0x0b, 0x6d, 0xeb, 0x2b, 0x0c, 0x6d,
    0xe9, 0x23, 0x0d, 0x6d, 0xfd, 0x7b, 0x0e, 0xa9, 0xfd, 0x83, 0x03, 0x91, 0xfc, 0x6f, 0x0f, 0xa9};
// Writer C (0x04aa74b0, slot 3 for TheEnd) shares A's entry prologue; the body below separates them.
constexpr uint8_t kWriterCEntry[] = {
    0xff, 0x83, 0x04, 0xd1, 0xef, 0x3b, 0x08, 0x6d, 0xed, 0x33, 0x09, 0x6d, 0xeb, 0x2b, 0x0a, 0x6d,
    0xe9, 0x23, 0x0b, 0x6d, 0xfd, 0x7b, 0x0c, 0xa9, 0xfd, 0x03, 0x03, 0x91, 0xfc, 0x6f, 0x0d, 0xa9};

// Unique 48-byte patterns at function+0x20.
constexpr uint8_t kWriterABody[] = {
    0xfa, 0x67, 0x0e, 0xa9, 0xf8, 0x5f, 0x0f, 0xa9, 0xf6, 0x57, 0x10, 0xa9, 0xf4, 0x4f, 0x11, 0xa9,
    0x48, 0xd0, 0x3b, 0xd5, 0xe8, 0x07, 0x00, 0xf9, 0x08, 0x15, 0x40, 0xf9, 0xa8, 0x03, 0x1b, 0xf8,
    0x08, 0x04, 0x40, 0xf9, 0xe8, 0x03, 0x00, 0xf9, 0xc8, 0x1e, 0x00, 0xb4, 0xf6, 0x03, 0x00, 0xaa};
constexpr uint8_t kWriterBBody[] = {
    0xfa, 0x67, 0x10, 0xa9, 0xf8, 0x5f, 0x11, 0xa9, 0xf6, 0x57, 0x12, 0xa9, 0xf4, 0x4f, 0x13, 0xa9,
    0xe1, 0x33, 0x00, 0xfd, 0x48, 0xd0, 0x3b, 0xd5, 0xe8, 0x03, 0x00, 0xf9, 0x08, 0x15, 0x40, 0xf9,
    0xa8, 0x03, 0x1b, 0xf8, 0x08, 0x04, 0x40, 0xf9, 0xe8, 0x07, 0x00, 0xf9, 0x68, 0x1f, 0x00, 0xb4};
constexpr uint8_t kWriterCBody[] = {
    0xfa, 0x67, 0x0e, 0xa9, 0xf8, 0x5f, 0x0f, 0xa9, 0xf6, 0x57, 0x10, 0xa9, 0xf4, 0x4f, 0x11, 0xa9,
    0xe1, 0x2b, 0x00, 0xfd, 0x48, 0xd0, 0x3b, 0xd5, 0xe8, 0x07, 0x00, 0xf9, 0x08, 0x15, 0x40, 0xf9,
    0xa8, 0x03, 0x1b, 0xf8, 0x08, 0x04, 0x40, 0xf9, 0xe8, 0x03, 0x00, 0xf9, 0xe8, 0x15, 0x00, 0xb4};

// The settings predicate (0x07513b34) compares two settings structs field by field with a 0.01
// epsilon and returns "equal" (true = unchanged). Entry bytes and a second pattern at
// function+0xC0; both must resolve to the same address before the hook is accepted.
constexpr uint8_t kPredicateEntry[] = {
    0x20, 0x00, 0x40, 0xfd, 0x48, 0xe1, 0x9a, 0x52, 0x01, 0x00, 0x40, 0xfd, 0x68, 0x84, 0xa7, 0x72,
    0x02, 0x08, 0x40, 0xbd, 0x00, 0xd4, 0xa1, 0x2e, 0x21, 0x08, 0x40, 0xbd, 0x21, 0xd4, 0xa2, 0x7e};
constexpr size_t kPredicateBodyPatternOffset = 0xc0;
constexpr uint8_t kPredicateBody[] = {
    0x1f, 0x01, 0x09, 0x6b, 0x61, 0x02, 0x00, 0x54, 0x08, 0xb0, 0x40, 0x39, 0x29, 0xb0, 0x40, 0x39,
    0x1f, 0x01, 0x09, 0x6b, 0xe1, 0x01, 0x00, 0x54, 0x00, 0x30, 0x40, 0xbd, 0x21, 0x30, 0x40, 0xbd};

// All three writers return a bool in w0 (disassembly epilogue: `cset w0, ne`), which the
// LightTextureImageBuilder caller stores on the lightmap object. The detours must forward it.
// Writer A: x0 = this (builder), x1 = settings, x2 = image, w3 = count, w4 = flags.
using WriterAFn = bool (*)(void *, void *, void *, uint32_t, uint32_t);
// Writers B/C: s0/s1 = two floats, x0 = this, x1 = settings, x2 = image, w3 = count, w4 = flags.
using WriterBcFn = bool (*)(float, float, void *, void *, void *, uint32_t, uint32_t);
// The settings predicate: x0/x1 = two settings structs, returns "equal" in w0 (true = unchanged).
using PredicateFn = bool (*)(void *, void *);

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};
// Set by nativeSetEnabled() on every toggle; consumed by the writer detours (a real
// regeneration) while the predicate detour keeps answering "changed" in the meantime.
std::atomic<bool> g_regenPending{false};

WriterAFn g_writerAOrig = nullptr;
WriterBcFn g_writerBOrig = nullptr;
WriterBcFn g_writerCOrig = nullptr;
PredicateFn g_predicateOrig = nullptr;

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

bool matchesBytes(uintptr_t address, const uint8_t *expected, size_t size) {
    return address != 0 &&
           std::memcmp(reinterpret_cast<const void *>(address), expected, size) == 0;
}

bool verifyWriter(uintptr_t address, const char *name, const uint8_t *entry, size_t entrySize,
                  size_t bodyOffset, const uint8_t *body, size_t bodySize) {
    if (address == 0 || !isExecutable(reinterpret_cast<const void *>(address)) ||
        !matchesBytes(address, entry, entrySize) ||
        !matchesBytes(address + bodyOffset, body, bodySize)) {
        LOGE("%s did not match the 1.21.80 profile (0x%" PRIxPTR ")", name, address);
        return false;
    }
    return true;
}

void fillLightmap(void *image) {
    if (!g_enabled.load(std::memory_order_relaxed) || image == nullptr) {
        return;
    }
    void *buffer = nullptr;
    std::memcpy(&buffer, static_cast<const uint8_t *>(image) + kImageBufferOffset,
                sizeof(buffer));
    if (buffer == nullptr) {
        return;
    }
    std::memset(buffer, 0xFF, kLightmapBytes);
}

// A writer call is proof that the orchestrator really regenerated the lightmap: any forced
// regeneration request has been served, the predicate may go back to pass-through.
inline void lightmapRegenerated() {
    g_regenPending.store(false, std::memory_order_relaxed);
}

bool writerADetour(void *self, void *settings, void *image, uint32_t count, uint32_t flags) {
    bool result = false;
    if (g_writerAOrig != nullptr) {
        result = g_writerAOrig(self, settings, image, count, flags);
    }
    lightmapRegenerated();
    fillLightmap(image);
    return result;
}

bool writerBDetour(float first, float second, void *self, void *settings, void *image,
                   uint32_t count, uint32_t flags) {
    bool result = false;
    if (g_writerBOrig != nullptr) {
        result = g_writerBOrig(first, second, self, settings, image, count, flags);
    }
    lightmapRegenerated();
    fillLightmap(image);
    return result;
}

bool writerCDetour(float first, float second, void *self, void *settings, void *image,
                   uint32_t count, uint32_t flags) {
    bool result = false;
    if (g_writerCOrig != nullptr) {
        result = g_writerCOrig(first, second, self, settings, image, count, flags);
    }
    lightmapRegenerated();
    fillLightmap(image);
    return result;
}

bool settingsChangedDetour(void *left, void *right) {
    // The predicate answers "the two settings are equal" (true = unchanged). While a forced
    // regeneration is pending we answer "changed" (false) so the orchestrator rebuilds the
    // lightmap on the next frame; the writer detours clear the request once they have really run.
    if (g_regenPending.load(std::memory_order_relaxed)) {
        return false;
    }
    return g_predicateOrig != nullptr ? g_predicateOrig(left, right) : false;
}

bool installHooks() {
    const uintptr_t baseSlot4 = pl::memory::resolveVtableFunction(
        kBaseBuilderTypeName, kSecondaryVtableSlot, kModule);
    const uintptr_t overworldSlot4 = pl::memory::resolveVtableFunction(
        kOverworldBuilderTypeName, kSecondaryVtableSlot, kModule);
    const uintptr_t netherSlot4 = pl::memory::resolveVtableFunction(
        kNetherBuilderTypeName, kSecondaryVtableSlot, kModule);
    const uintptr_t endSlot4 = pl::memory::resolveVtableFunction(
        kEndBuilderTypeName, kSecondaryVtableSlot, kModule);

    const uintptr_t baseSlot3 = pl::memory::resolveVtableFunction(
        kBaseBuilderTypeName, kGeneratorVtableSlot, kModule);
    const uintptr_t overworldSlot3 = pl::memory::resolveVtableFunction(
        kOverworldBuilderTypeName, kGeneratorVtableSlot, kModule);
    const uintptr_t netherSlot3 = pl::memory::resolveVtableFunction(
        kNetherBuilderTypeName, kGeneratorVtableSlot, kModule);
    const uintptr_t endSlot3 = pl::memory::resolveVtableFunction(
        kEndBuilderTypeName, kGeneratorVtableSlot, kModule);

    if (baseSlot4 == 0 || overworldSlot4 != baseSlot4 || netherSlot4 != baseSlot4 ||
        endSlot4 != baseSlot4) {
        LOGE("shared lightmap writer slot mismatch (base=0x%" PRIxPTR ", overworld=0x%" PRIxPTR
             ", nether=0x%" PRIxPTR ", end=0x%" PRIxPTR ")",
             baseSlot4, overworldSlot4, netherSlot4, endSlot4);
        return false;
    }
    if (baseSlot3 == 0 || overworldSlot3 != baseSlot3 || netherSlot3 != baseSlot3 ||
        endSlot3 == 0 || endSlot3 == baseSlot3) {
        LOGE("lightmap generator slot mismatch (base=0x%" PRIxPTR ", overworld=0x%" PRIxPTR
             ", nether=0x%" PRIxPTR ", end=0x%" PRIxPTR ")",
             baseSlot3, overworldSlot3, netherSlot3, endSlot3);
        return false;
    }
    if (baseSlot4 == baseSlot3 || baseSlot4 == endSlot3) {
        LOGE("lightmap writers are not distinct (A=0x%" PRIxPTR ", B=0x%" PRIxPTR
             ", C=0x%" PRIxPTR ")",
             baseSlot4, baseSlot3, endSlot3);
        return false;
    }

    // Signatures are taken at function+0x20; require every one to resolve back to the exact
    // vtable function and match both its entry and its +0x20 body.
    const std::string signA =
        "fa 67 0e a9 f8 5f 0f a9 f6 57 10 a9 f4 4f 11 a9 48 d0 3b d5 e8 07 00 f9 08 15 40 f9 "
        "a8 03 1b f8 08 04 40 f9 e8 03 00 f9 c8 1e 00 b4 f6 03 00 aa";
    const std::string signB =
        "fa 67 10 a9 f8 5f 11 a9 f6 57 12 a9 f4 4f 13 a9 e1 33 00 fd 48 d0 3b d5 e8 03 00 f9 "
        "08 15 40 f9 a8 03 1b f8 08 04 40 f9 e8 07 00 f9 68 1f 00 b4";
    const std::string signC =
        "fa 67 0e a9 f8 5f 0f a9 f6 57 10 a9 f4 4f 11 a9 e1 2b 00 fd 48 d0 3b d5 e8 07 00 f9 "
        "08 15 40 f9 a8 03 1b f8 08 04 40 f9 e8 03 00 f9 e8 15 00 b4";
    // Two independent patterns from the settings predicate; they must resolve to the same
    // function start, which is the cross-check that the first byte-pattern match is unique.
    const std::string signPredicateEntry =
        "20 00 40 fd 48 e1 9a 52 01 00 40 fd 68 84 a7 72 02 08 40 bd 00 d4 a1 2e 21 08 40 bd "
        "21 d4 a2 7e";
    const std::string signPredicateBody =
        "1f 01 09 6b 61 02 00 54 08 b0 40 39 29 b0 40 39 1f 01 09 6b e1 01 00 54 00 30 40 bd "
        "21 30 40 bd";
    const std::array<std::string, 5> signatures{signA, signB, signC, signPredicateEntry,
                                                signPredicateBody};
    const auto found = pl::memory::resolveSignatures(
        std::span<const std::string>(signatures), kModule);
    const auto resolveFromBody = [&found](const std::string &signature) -> uintptr_t {
        const auto it = found.find(signature);
        if (it == found.end() || it->second < kBodyPatternOffset) {
            return 0;
        }
        return it->second - kBodyPatternOffset;
    };
    const auto resolveExact = [&found](const std::string &signature) -> uintptr_t {
        const auto it = found.find(signature);
        if (it == found.end()) {
            return 0;
        }
        return it->second;
    };

    const uintptr_t writerA = resolveFromBody(signA);
    const uintptr_t writerB = resolveFromBody(signB);
    const uintptr_t writerC = resolveFromBody(signC);
    if (writerA != baseSlot4 || writerB != baseSlot3 || writerC != endSlot3) {
        LOGE("lightmap writer signature mismatch (A=0x%" PRIxPTR "/0x%" PRIxPTR
             ", B=0x%" PRIxPTR "/0x%" PRIxPTR ", C=0x%" PRIxPTR "/0x%" PRIxPTR ")",
             writerA, baseSlot4, writerB, baseSlot3, writerC, endSlot3);
        return false;
    }
    const uintptr_t predicate = resolveExact(signPredicateEntry);
    const auto predicateBodyIt = found.find(signPredicateBody);
    const uintptr_t predicateFromBody =
        predicateBodyIt == found.end() || predicateBodyIt->second < kPredicateBodyPatternOffset
            ? 0
            : predicateBodyIt->second - kPredicateBodyPatternOffset;
    if (predicate == 0 || predicateFromBody != predicate) {
        LOGE("settings predicate signature mismatch (entry=0x%" PRIxPTR ", body=0x%" PRIxPTR ")",
             predicate, predicateFromBody);
        return false;
    }
    if (!verifyWriter(writerA, "lightmap writer A", kWriterAEntry, sizeof(kWriterAEntry),
                      kBodyPatternOffset, kWriterABody, sizeof(kWriterABody)) ||
        !verifyWriter(writerB, "lightmap writer B", kWriterBEntry, sizeof(kWriterBEntry),
                      kBodyPatternOffset, kWriterBBody, sizeof(kWriterBBody)) ||
        !verifyWriter(writerC, "lightmap writer C", kWriterCEntry, sizeof(kWriterCEntry),
                      kBodyPatternOffset, kWriterCBody, sizeof(kWriterCBody)) ||
        !verifyWriter(predicate, "light settings predicate", kPredicateEntry,
                      sizeof(kPredicateEntry), kPredicateBodyPatternOffset, kPredicateBody,
                      sizeof(kPredicateBody))) {
        return false;
    }

    // Resolution failures above are retryable. The first actual hook call is not: if it
    // half-succeeds, a second attempt could stack detours on an already patched prologue.
    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true, std::memory_order_acq_rel)) {
        LOGE("fullbright hook installation was already attempted and did not complete");
        return false;
    }

    if (pl::memory::hook(reinterpret_cast<void *>(writerA),
                         reinterpret_cast<void *>(writerADetour),
                         reinterpret_cast<void **>(&g_writerAOrig),
                         pl::memory::HookPriority::High) != 0 ||
        g_writerAOrig == nullptr) {
        LOGE("Failed to install lightmap writer A hook at 0x%" PRIxPTR, writerA);
        return false;
    }
    if (pl::memory::hook(reinterpret_cast<void *>(writerB),
                         reinterpret_cast<void *>(writerBDetour),
                         reinterpret_cast<void **>(&g_writerBOrig),
                         pl::memory::HookPriority::High) != 0 ||
        g_writerBOrig == nullptr) {
        LOGE("Failed to install lightmap writer B hook at 0x%" PRIxPTR, writerB);
        if (pl::memory::unhook(reinterpret_cast<void *>(writerA),
                               reinterpret_cast<void *>(writerADetour))) {
            g_writerAOrig = nullptr;
        }
        return false;
    }
    if (pl::memory::hook(reinterpret_cast<void *>(writerC),
                         reinterpret_cast<void *>(writerCDetour),
                         reinterpret_cast<void **>(&g_writerCOrig),
                         pl::memory::HookPriority::High) != 0 ||
        g_writerCOrig == nullptr) {
        LOGE("Failed to install lightmap writer C hook at 0x%" PRIxPTR, writerC);
        if (pl::memory::unhook(reinterpret_cast<void *>(writerB),
                               reinterpret_cast<void *>(writerBDetour))) {
            g_writerBOrig = nullptr;
        }
        if (pl::memory::unhook(reinterpret_cast<void *>(writerA),
                               reinterpret_cast<void *>(writerADetour))) {
            g_writerAOrig = nullptr;
        }
        return false;
    }
    // Installed last: the forced-regeneration trigger must not go live before the writers.
    if (pl::memory::hook(reinterpret_cast<void *>(predicate),
                         reinterpret_cast<void *>(settingsChangedDetour),
                         reinterpret_cast<void **>(&g_predicateOrig),
                         pl::memory::HookPriority::High) != 0 ||
        g_predicateOrig == nullptr) {
        LOGE("Failed to install settings predicate hook at 0x%" PRIxPTR, predicate);
        if (pl::memory::unhook(reinterpret_cast<void *>(writerC),
                                reinterpret_cast<void *>(writerCDetour))) {
            g_writerCOrig = nullptr;
        }
        if (pl::memory::unhook(reinterpret_cast<void *>(writerB),
                               reinterpret_cast<void *>(writerBDetour))) {
            g_writerBOrig = nullptr;
        }
        if (pl::memory::unhook(reinterpret_cast<void *>(writerA),
                               reinterpret_cast<void *>(writerADetour))) {
            g_writerAOrig = nullptr;
        }
        return false;
    }

    LOGI("fullbright ready (writerA 0x%" PRIxPTR ", writerB 0x%" PRIxPTR
         ", writerC 0x%" PRIxPTR ", predicate 0x%" PRIxPTR ")",
         writerA, writerB, writerC, predicate);
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FullbrightMod_nativeInit(JNIEnv *, jclass) {
    // Hooks only; the enabled flag is applied separately by nativeSetEnabled() so the module
    // can be installed at startup without turning itself on.
    if (g_initialized.load(std::memory_order_acquire)) {
        return JNI_TRUE;
    }
    if (g_installAttempted.load(std::memory_order_acquire)) {
        // A previous attempt already patched (or half-patched) a writer; never hook twice.
        return JNI_FALSE;
    }
    if (!installHooks()) {
        return JNI_FALSE;
    }

    g_initialized.store(true, std::memory_order_release);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FullbrightMod_nativeSetEnabled(
    JNIEnv *, jclass, jboolean enabled) {
    const bool enable = enabled == JNI_TRUE && g_initialized.load(std::memory_order_acquire);
    g_enabled.store(enable, std::memory_order_relaxed);
    // Ask for one regeneration on the next frame so the toggle is visible immediately; the
    // writer detours clear the request once the lightmap has really been rebuilt.
    g_regenPending.store(true, std::memory_order_relaxed);
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FullbrightMod_nativeIsInitialized(
    JNIEnv *, jclass) {
    return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
