// Chunk Borders for Minecraft Bedrock 1.21.80 / 1.26.60 (libminecraftpe.so).
//
// Draws chunk border lines around the player on the local screen only. No
// world state, player state or packet is modified; the lines are appended to
// the game's immediate-mode tessellator and flushed through the same selection
// box material the vanilla block outline uses.
//
// Verified 1.21.80 profile (fail closed on any other build):
//
//   * LocalPlayer primary vtable slot 70 (0x230/8) -> handleActorEvent
//     (RVA 0x654a460, 48-byte pristine prologue) is used only as the image
//     base anchor (the same verified anchor as AutoTotem/DeathPoint/ViewModel).
//   * In-game screen world pass helper (RVA 0x747c2f0, 64-byte entry
//     verified). Called from InGamePlayScreen::render (slot +0x370 of the
//     in-game screens, RVA 0x5b16f44) with x0 = LevelRendererPlayer, x1 = the
//     per-frame render wrapper, x2..x4 forwarded to the block selection
//     renderer. Its prologue is identical in shape to the code below.
//     The screen context is read from [wrapper+0x28] (helper 0x63e53a4),
//     its tessellator from [sc+0xc8] and the shader color holder from
//     [sc+0x30] (both verified in 0x747ac5c, the vanilla selection box
//     renderer, which is the exact reference for this draw sequence).
//   * LevelRendererPlayer camera position at +0x630 and the selection box
//     material field at +0x1110 (passed by address to renderMeshImmediately,
//     inner pointer checked non-null, same check as 0xcf6d904).
//   * Tessellator::reset (0x62b6790), setOrigin (0x62b82a4),
//     begin (0x62b6828), color4f (0x62b6d34) and vertex (0x62b6e70) entry
//     prefixes (32/16 bytes) verified. begin(tess, 4, vertexCount, 0) matches
//     the call made by the vanilla outline renderer 0x747aa98 (w1=4 lines,
//     w2=vertex count hint, w3=0 indices on); the hint only pre-reserves the
//     vertex buffer through 0xcf6eb8c, vertex() still grows it on demand.
//   * MeshHelpers::renderMeshImmediately (0x74131ac) takes the screen context,
//     tessellator, material field pointer and a 0x58-byte render-data variant.
//     After the call the variant tag at +0x20 indexes the destructor table at
//     RVA 0xe6f9610 (six entries) exactly as 0x747ac5c does before returning.
//
// Verified 1.26.60 profile (same fail-closed rules):
//
//   * The hook is LevelRendererPlayer::renderLevel (primary vtable slot 24,
//     RVA 0xb7b2b50, 64-byte entry verified). It runs once per frame for the
//     world pass with x0 = LevelRendererPlayer and x1 = the per-frame render
//     wrapper; the only branch before the body is a lazy registration check
//     that falls through into the function, so the call is unconditional.
//     Inside, the screen context comes from 0xae17d74(wrapper) = [wrapper
//     +0x28], the tessellator from [sc+0xb0] and the shader color holder from
//     [sc+0x30] (verified in 0xb7c5210, the 1.26.60 vanilla selection box
//     renderer, which is the reference draw sequence for this version).
//   * LevelRendererPlayer camera position at +0x620 and the selection box
//     material field at +0x1088 (passed by address to renderMeshImmediately,
//     inner pointer checked non-null, same check as 0xb7c5210).
//   * Tessellator::reset (0xac2a360), setOrigin (0xac2c6c8), begin
//     (0xac2a408), color4f (0xac2a9bc) and vertex (0xac2ac58) entry prefixes
//     verified. begin(tess, ignored, 4, 0, 0) matches the vanilla call in
//     0xb7c5210; with flags 0 vertex() appends positions to the 12-byte
//     vector and the current color4f state [tess+0x1b0] to the color vector
//     (color4f itself sets the per-vertex color flag [tess+0x1b4]).
//   * MeshHelpers::renderMeshImmediately (0xb769d24) takes the screen context,
//     tessellator, material field pointer and a stack render-data variant
//     whose tag at +0x18 indexes the destructor table at RVA 0x13a56488
//     (eight entries, -1 = empty) exactly as 0xb7c5210 does before returning.
//
// Threading: the detour runs on the game render thread, JNI setters on the UI
// thread. Shared state is a set of atomics; no allocation, locks or logging
// happen on the render path.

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
#include <mutex>
#include <string_view>

#include "pl/memory/Hook.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "LeviChunkBorders"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr const char *kModule = "libminecraftpe.so";
constexpr const char *kLocalPlayerTypeName = "11LocalPlayer";

constexpr size_t kActorEventVtableSlot = 0x230 / sizeof(void *);  // 70
constexpr uintptr_t kActorEventRva = 0x654a460;

constexpr uintptr_t kOverlayRenderHookRva = 0x747c2f0;
constexpr uintptr_t kRenderMeshRva = 0x74131ac;
constexpr uintptr_t kTessBeginRva = 0x62b6828;
constexpr uintptr_t kTessColorRva = 0x62b6d34;
constexpr uintptr_t kTessVertexRva = 0x62b6e70;
constexpr uintptr_t kTessOriginRva = 0x62b82a4;
constexpr uintptr_t kTessResetRva = 0x62b6790;
constexpr uintptr_t kRenderVariantDtorTableRva = 0xe6f9610;
constexpr uint32_t kRenderVariantDtorCount = 6;

// LevelRendererPlayer / wrapper / ScreenContext / Tessellator offsets.
constexpr uintptr_t kLrpCameraPos = 0x630;
constexpr uintptr_t kLrpSelectionMaterial = 0x1110;
constexpr uintptr_t kWrapperScreenContext = 0x28;
constexpr uintptr_t kScreenContextTessellator = 0xc8;
constexpr uintptr_t kScreenContextColorHolder = 0x30;
constexpr uintptr_t kColorHolderDirty = 0x10;
constexpr uintptr_t kMaterialVtableSlot = 0x38;
constexpr uintptr_t kTessBusyFlag = 0x248;
constexpr uintptr_t kTessHasContentFlag = 0x20d;
constexpr size_t kRenderDataSize = 0x58;
constexpr uintptr_t kRenderDataTag = 0x20;
constexpr size_t kScratchSize = 0x80;

// ---- 1.26.60 profile ----
constexpr uintptr_t kOverlayRenderHookRva60 = 0xb7b2b50;
constexpr uintptr_t kRenderMeshRva60 = 0xb769d24;
constexpr uintptr_t kTessBeginRva60 = 0xac2a408;
constexpr uintptr_t kTessColorRva60 = 0xac2a9bc;
constexpr uintptr_t kTessVertexRva60 = 0xac2ac58;
constexpr uintptr_t kTessOriginRva60 = 0xac2c6c8;
constexpr uintptr_t kTessResetRva60 = 0xac2a360;
constexpr uintptr_t kRenderVariantDtorTableRva60 = 0x13a56488;
constexpr uint32_t kRenderVariantDtorCount60 = 8;

// LevelRendererPlayer / ScreenContext / Tessellator offsets (1.26.60). The
// wrapper and color-holder layouts are unchanged; only the fields below move.
constexpr uintptr_t kLrpCameraPos60 = 0x620;
constexpr uintptr_t kLrpSelectionMaterial60 = 0x1088;
constexpr uintptr_t kScreenContextTessellator60 = 0xb0;
constexpr uintptr_t kTessBusyFlag60 = 0x298;
constexpr uintptr_t kTessHasContentFlag60 = 0x255;
constexpr size_t kRenderDataSize60 = 0x40;
constexpr uintptr_t kRenderDataTag60 = 0x18;

// Parameter ranges (mirrored in ChunkBordersMod.java / InbuiltModManager).
constexpr int kRadiusMin = 0;
constexpr int kRadiusMax = 3;
constexpr int kRadiusDefault = 1;
constexpr int kVertSpacingMin = 0;
constexpr int kVertSpacingMax = 16;
constexpr int kVertSpacingDefault = 2;
constexpr int kHorizSpacingMin = 1;
constexpr int kHorizSpacingMax = 16;
constexpr int kHorizSpacingDefault = 2;
constexpr int kThicknessMin = 1;
constexpr int kThicknessMax = 4;
constexpr int kThicknessDefault = 1;
constexpr uint32_t kColorMainDefault = 0xFF0000FFu;
constexpr uint32_t kColorGridDefault = 0xFF00FFFFu;
constexpr uint32_t kColorAdjDefault = 0xFFFF0000u;
constexpr float kChunkSize = 16.0f;
constexpr float kWorldBottom = -64.0f;
constexpr float kWorldTop = 320.0f;
// Spacing between the parallel copies used to fake line thickness (blocks).
constexpr float kThicknessStep = 0.015f;

// LocalPlayer::handleActorEvent 0x654a460 (image-base anchor, same 48 bytes
// verified by AutoTotem/DeathPoint/ViewModel).
constexpr uint8_t kActorEventEntry[] = {
    0xff, 0xc3, 0x02, 0xd1, 0xe8, 0x3b, 0x00, 0xfd,
    0xfd, 0xfb, 0x07, 0xa9, 0xfd, 0xe3, 0x01, 0x91,
    0xf7, 0x47, 0x00, 0xf9, 0xf6, 0x57, 0x09, 0xa9,
    0xf4, 0x4f, 0x0a, 0xa9, 0x57, 0xd0, 0x3b, 0xd5,
    0x29, 0x1c, 0x00, 0x12, 0xf4, 0x03, 0x02, 0x2a,
    0xf5, 0x03, 0x01, 0x2a, 0xf3, 0x03, 0x00, 0xaa,
};

// In-game screen world pass helper 0x747c2f0 (64-byte prologue).
constexpr uint8_t kOverlayRenderHookEntry[] = {
    0xfd, 0x7b, 0xbb, 0xa9, 0xf9, 0x0b, 0x00, 0xf9,
    0xfd, 0x03, 0x00, 0x91, 0xf8, 0x5f, 0x02, 0xa9,
    0xf6, 0x57, 0x03, 0xa9, 0xf4, 0x4f, 0x04, 0xa9,
    0x48, 0x00, 0x40, 0xf9, 0xf6, 0x03, 0x01, 0xaa,
    0xf5, 0x03, 0x00, 0xaa, 0xe0, 0x03, 0x02, 0xaa,
    0xe1, 0x03, 0x03, 0xaa, 0xf8, 0x03, 0x04, 0x2a,
    0x08, 0x0d, 0x40, 0xf9, 0xf3, 0x03, 0x03, 0xaa,
    0xf4, 0x03, 0x02, 0xaa, 0x00, 0x01, 0x3f, 0xd6,
};

// MeshHelpers::renderMeshImmediately 0x74131ac.
constexpr uint8_t kRenderMeshEntry[] = {
    0xfd, 0x7b, 0xbc, 0xa9, 0xfc, 0x5f, 0x01, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xf6, 0x57, 0x02, 0xa9,
    0xf4, 0x4f, 0x03, 0xa9, 0xff, 0xc3, 0x08, 0xd1,
    0x57, 0xd0, 0x3b, 0xd5, 0xf6, 0x03, 0x00, 0xaa,
};

// Tessellator::begin 0x62b6828.
constexpr uint8_t kTessBeginEntry[] = {
    0xfd, 0x7b, 0xbc, 0xa9, 0xf8, 0x5f, 0x01, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xf6, 0x57, 0x02, 0xa9,
    0xf4, 0x4f, 0x03, 0xa9, 0x08, 0x20, 0x49, 0x39,
    0x09, 0x34, 0x48, 0x39, 0x08, 0x01, 0x09, 0x2a,
};

// Tessellator::color4f 0x62b6d34.
constexpr uint8_t kTessColorEntry[] = {
    0xe8, 0x6f, 0xa8, 0x52, 0x04, 0x01, 0x27, 0x1e,
    0x00, 0x08, 0x24, 0x1e, 0x21, 0x08, 0x24, 0x1e,
    0x42, 0x08, 0x24, 0x1e, 0x63, 0x08, 0x24, 0x1e,
    0x08, 0x00, 0x38, 0x1e, 0x29, 0x00, 0x38, 0x1e,
};

// Tessellator::vertex 0x62b6e70.
constexpr uint8_t kTessVertexEntry[] = {
    0xff, 0x43, 0x02, 0xd1, 0xea, 0x13, 0x00, 0xfd,
    0xe9, 0xa3, 0x02, 0x6d, 0xfd, 0xfb, 0x03, 0xa9,
    0xfd, 0xe3, 0x00, 0x91, 0xfb, 0x27, 0x00, 0xf9,
    0xfa, 0x67, 0x05, 0xa9, 0xf8, 0x5f, 0x06, 0xa9,
};

// Tessellator::setOrigin 0x62b82a4.
constexpr uint8_t kTessOriginEntry[] = {
    0x28, 0x08, 0x40, 0xb9, 0x29, 0x00, 0x40, 0xf9,
    0x08, 0x88, 0x01, 0xb9, 0x09, 0xc0, 0x00, 0xf9,
};

// Tessellator::reset 0x62b6790.
constexpr uint8_t kTessResetEntry[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf3, 0x0b, 0x00, 0xf9,
    0xfd, 0x03, 0x00, 0x91, 0xf3, 0x03, 0x00, 0xaa,
};

// ---- 1.26.60 entry prefixes ----

// LevelRendererPlayer::renderLevel 0xb7b2b50 (64-byte prologue).
constexpr uint8_t kOverlayRenderHookEntry60[] = {
    0xeb, 0x2b, 0xb8, 0x6d, 0xe9, 0x23, 0x01, 0x6d,
    0xfd, 0x7b, 0x02, 0xa9, 0xfc, 0x6f, 0x03, 0xa9,
    0xfa, 0x67, 0x04, 0xa9, 0xf8, 0x5f, 0x05, 0xa9,
    0xf6, 0x57, 0x06, 0xa9, 0xf4, 0x4f, 0x07, 0xa9,
    0xfd, 0x83, 0x00, 0x91, 0xff, 0x83, 0x24, 0xd1,
    0x48, 0xd0, 0x3b, 0xd5, 0xf7, 0x03, 0x03, 0xaa,
    0xf3, 0x03, 0x02, 0xaa, 0xe8, 0x17, 0x00, 0xf9,
    0xf6, 0x03, 0x01, 0xaa, 0xf4, 0x03, 0x00, 0xaa,
};

// MeshHelpers::renderMeshImmediately 0xb769d24.
constexpr uint8_t kRenderMeshEntry60[] = {
    0xfd, 0x7b, 0xbc, 0xa9, 0xfc, 0x5f, 0x01, 0xa9,
    0xf6, 0x57, 0x02, 0xa9, 0xf4, 0x4f, 0x03, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xff, 0xc3, 0x09, 0xd1,
    0x57, 0xd0, 0x3b, 0xd5, 0xf6, 0x03, 0x00, 0xaa,
};

// Tessellator::begin 0xac2a408.
constexpr uint8_t kTessBeginEntry60[] = {
    0xfd, 0x7b, 0xbc, 0xa9, 0xf8, 0x5f, 0x01, 0xa9,
    0xf6, 0x57, 0x02, 0xa9, 0xf4, 0x4f, 0x03, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0x08, 0x60, 0x4a, 0x39,
    0x09, 0x54, 0x49, 0x39, 0x08, 0x01, 0x09, 0x2a,
};

// Tessellator::color4f 0xac2a9bc.
constexpr uint8_t kTessColorEntry60[] = {
    0xe8, 0x6f, 0xa8, 0x52, 0x0c, 0x50, 0x49, 0x39,
    0x04, 0x01, 0x27, 0x1e, 0x00, 0x08, 0x24, 0x1e,
    0x21, 0x08, 0x24, 0x1e, 0x42, 0x08, 0x24, 0x1e,
    0x63, 0x08, 0x24, 0x1e, 0x08, 0x00, 0x38, 0x1e,
};

// Tessellator::vertex 0xac2ac58.
constexpr uint8_t kTessVertexEntry60[] = {
    0xff, 0xc3, 0x02, 0xd1, 0xea, 0x1b, 0x00, 0xfd,
    0xe9, 0x23, 0x04, 0x6d, 0xfd, 0x7b, 0x05, 0xa9,
};

// Tessellator::setOrigin 0xac2c6c8.
constexpr uint8_t kTessOriginEntry60[] = {
    0x28, 0x08, 0x40, 0xb9, 0x29, 0x00, 0x40, 0xf9,
    0x0a, 0x30, 0x07, 0x91, 0x08, 0xd4, 0x01, 0xb9,
};

// Tessellator::reset 0xac2a360.
constexpr uint8_t kTessResetEntry60[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf3, 0x0b, 0x00, 0xf9,
    0xfd, 0x03, 0x00, 0x91, 0xf3, 0x03, 0x00, 0xaa,
};

using OverlayRenderFn = void (*)(void *lrp, void *wrapper, void *a3, void *a4, uint32_t a5);
using OverlayRenderFn60 = void (*)(void *lrp, void *wrapper, void *a3, void *a4);
using RenderMeshFn = void (*)(void *sc, void *tess, void *materialField, void *renderData);
using TessBeginFn = void (*)(void *tess, uint32_t primitiveMode, uint32_t vertexCount,
                             uint32_t noIndices);
// 1.26.60 begin() takes an extra ignored pointer argument and a flags word
// (verified in 0xac2a408: x1 is dead, w2 = primitive mode, w3 = count,
// w4 = flags; the vanilla selection box renderer passes (tess, ?, 4, 0, 0)).
using TessBeginFn60 = void (*)(void *tess, void *ignored, uint32_t primitiveMode,
                               uint32_t vertexCount, uint32_t flags);
using TessColorFn = void (*)(void *tess, float r, float g, float b, float a);
using TessVertexFn = void (*)(void *tess, float x, float y, float z);
using TessOriginFn = void (*)(void *tess, const float *origin);
using TessResetFn = void (*)(void *tess);
using VariantDtorFn = void (*)(void *scratch, void *renderData);

// Everything the render path needs for one verified game version. Filled in
// once by installHooks() before g_initialized is published; read-only after.
struct RenderProfile {
    uintptr_t lrpCameraPos = 0;
    uintptr_t lrpSelectionMaterial = 0;
    uintptr_t screenContextTessellator = 0;
    uintptr_t tessBusyFlag = 0;
    uintptr_t tessHasContentFlag = 0;
    uintptr_t renderDataTag = 0;
    uint32_t variantDtorCount = 0;
    size_t renderDataSize = 0;
    TessBeginFn begin4 = nullptr;   // 1.21.80 begin(tess, mode, count, 0)
    TessBeginFn60 begin5 = nullptr; // 1.26.60 begin(tess, ?, mode, count, 0)
    TessColorFn color = nullptr;
    TessVertexFn vertex = nullptr;
    TessOriginFn origin = nullptr;
    TessResetFn reset = nullptr;
    RenderMeshFn renderMesh = nullptr;
    uintptr_t variantDtorTable = 0;
};

std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};
std::atomic<bool> g_enabled{false};
std::mutex g_initMutex;

std::atomic<int> g_radius{kRadiusDefault};
std::atomic<int> g_vertSpacing{kVertSpacingDefault};
std::atomic<int> g_horizSpacing{kHorizSpacingDefault};
std::atomic<int> g_thickness{kThicknessDefault};
std::atomic<uint32_t> g_colorMain{kColorMainDefault};
std::atomic<uint32_t> g_colorGrid{kColorGridDefault};
std::atomic<uint32_t> g_colorAdj{kColorAdjDefault};

// Written once before g_initialized is published; read-only afterwards.
RenderProfile g_profile;
OverlayRenderFn g_overlayOrig = nullptr;
OverlayRenderFn60 g_overlayOrig60 = nullptr;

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

uintptr_t readPointer(uintptr_t address) {
    uintptr_t value = 0;
    std::memcpy(&value, reinterpret_cast<const void *>(address), sizeof(value));
    return value;
}

uint8_t readByte(uintptr_t address) {
    uint8_t value = 0;
    std::memcpy(&value, reinterpret_cast<const void *>(address), sizeof(value));
    return value;
}

int clampInt(int value, int fallback, int lo, int hi) {
    if (value < lo || value > hi) return fallback;
    return value;
}

int readIntParam(const std::atomic<int> &slot, int fallback, int lo, int hi) {
    return clampInt(slot.load(std::memory_order_relaxed), fallback, lo, hi);
}

// Saves the ScreenContext shader color, forces it to opaque white for the
// duration of the draw and restores it (marking the holder dirty again so the
// original color is re-uploaded). Mirrors the vanilla 0x747ac5c + the 26.x
// ScopedShaderColor reference.
struct ShaderColorGuard {
    uintptr_t holder = 0;
    uint8_t savedColor[16]{};
    bool active = false;

    explicit ShaderColorGuard(uintptr_t colorHolder) : holder(colorHolder) {
        if (holder == 0) return;
        std::memcpy(savedColor, reinterpret_cast<const void *>(holder), sizeof(savedColor));
        const float white[4] = {1.0f, 1.0f, 1.0f, 1.0f};
        std::memcpy(reinterpret_cast<void *>(holder), white, sizeof(white));
        const uint8_t dirty = 1;
        std::memcpy(reinterpret_cast<void *>(holder + kColorHolderDirty), &dirty, 1);
        active = true;
    }

    ~ShaderColorGuard() {
        if (!active || holder == 0) return;
        std::memcpy(reinterpret_cast<void *>(holder), savedColor, sizeof(savedColor));
        const uint8_t dirty = 1;
        std::memcpy(reinterpret_cast<void *>(holder + kColorHolderDirty), &dirty, 1);
    }

    ShaderColorGuard(const ShaderColorGuard &) = delete;
    ShaderColorGuard &operator=(const ShaderColorGuard &) = delete;
};

void setTessColor(void *tess, uint32_t argb) {
    g_profile.color(tess,
                    static_cast<float>((argb >> 16) & 0xFFu) / 255.0f,
                    static_cast<float>((argb >> 8) & 0xFFu) / 255.0f,
                    static_cast<float>(argb & 0xFFu) / 255.0f,
                    static_cast<float>((argb >> 24) & 0xFFu) / 255.0f);
}

void drawChunkBorders(void *lrpRaw, void *wrapperRaw) {
    if (lrpRaw == nullptr || wrapperRaw == nullptr) return;
    const RenderProfile &profile = g_profile;
    if (profile.color == nullptr || profile.vertex == nullptr ||
        profile.origin == nullptr || profile.reset == nullptr ||
        profile.renderMesh == nullptr || profile.variantDtorTable == 0 ||
        (profile.begin4 == nullptr && profile.begin5 == nullptr)) {
        return;
    }

    const uintptr_t lrp = reinterpret_cast<uintptr_t>(lrpRaw);
    const uintptr_t wrapper = reinterpret_cast<uintptr_t>(wrapperRaw);
    if (lrp < 0x10000 || wrapper < 0x10000) return;

    // 0x63e53a4(wrapper) is literally "ldr x0, [x0, #0x28]; ret"; it is the
    // ScreenContext passed to the vanilla selection box renderer 0x747ac5c.
    // 1.26.60 resolves it through 0xae17d74 with the same wrapper offset.
    const uintptr_t sc = readPointer(wrapper + kWrapperScreenContext);
    if (sc < 0x10000) return;
    const uintptr_t tessPtr = readPointer(sc + profile.screenContextTessellator);
    const uintptr_t holderPtr = readPointer(sc + kScreenContextColorHolder);
    if (tessPtr < 0x10000 || holderPtr < 0x10000) return;

    // Material field is passed by address; 0xcf6d904 (1.21.80) and 0xb769d24
    // callers check the inner object and its vtable slot +0x38 are non-null
    // before drawing anything.
    const uintptr_t materialField = lrp + profile.lrpSelectionMaterial;
    const uintptr_t material = readPointer(materialField);
    if (material < 0x10000) return;
    const uintptr_t materialVtable = readPointer(material);
    if (materialVtable < 0x10000 || readPointer(materialVtable + kMaterialVtableSlot) == 0) {
        return;
    }

    float cam[3];
    std::memcpy(cam, reinterpret_cast<const void *>(lrp + profile.lrpCameraPos), sizeof(cam));
    if (!std::isfinite(cam[0]) || !std::isfinite(cam[1]) || !std::isfinite(cam[2])) {
        return;
    }

    // Fail closed when the shared tessellator is in the middle of another
    // batch; an idle tessellator is reset so our geometry is the only content.
    if (readByte(tessPtr + profile.tessBusyFlag) != 0) return;
    void *tess = reinterpret_cast<void *>(tessPtr);
    profile.reset(tess);
    if (readByte(tessPtr + profile.tessBusyFlag) != 0 ||
        readByte(tessPtr + profile.tessHasContentFlag) != 0) {
        return;
    }

    const int radius = readIntParam(g_radius, kRadiusDefault, kRadiusMin, kRadiusMax);
    const int vertSpacing =
        readIntParam(g_vertSpacing, kVertSpacingDefault, kVertSpacingMin, kVertSpacingMax);
    const int horizSpacing =
        readIntParam(g_horizSpacing, kHorizSpacingDefault, kHorizSpacingMin, kHorizSpacingMax);
    const int thickness =
        readIntParam(g_thickness, kThicknessDefault, kThicknessMin, kThicknessMax);
    const uint32_t colorMain = g_colorMain.load(std::memory_order_relaxed);
    const uint32_t colorGrid = g_colorGrid.load(std::memory_order_relaxed);
    const uint32_t colorAdj = g_colorAdj.load(std::memory_order_relaxed);

    // Player's chunk minimum corner relative to the camera; the tessellator
    // origin is set to -camPos so vertex coordinates are camera-relative.
    const float x = std::floor(cam[0] / kChunkSize) * kChunkSize - cam[0];
    const float z = std::floor(cam[2] / kChunkSize) * kChunkSize - cam[2];
    const float bottom = kWorldBottom - cam[1];
    const float top = kWorldTop - cam[1];

    // Exact vertex count so begin() reserves once (0x62b6828 calls
    // 0xcf6eb8c(tess+8, vertexCount) when w3 (noIndices) is 0); the vertex
    // buffer keeps its capacity across resets, so later frames never allocate.
    int innerLines = 0;
    for (int offset = horizSpacing; offset < static_cast<int>(kChunkSize);
         offset += horizSpacing) {
        innerLines += 4;
    }
    int layerLines = 0;
    if (vertSpacing > 0) {
        const int rows =
            static_cast<int>(std::floor((kWorldTop - kWorldBottom) /
                                        static_cast<float>(vertSpacing))) + 1;
        layerLines = rows * 4;
    }
    int adjacentLines = 0;
    if (radius > 0) {
        const int side = radius * 2 + 2;
        adjacentLines = side * side - 4;
    }
    const int thicknessClamped = static_cast<int>(thickness);
    const uint32_t vertexCount = static_cast<uint32_t>(
        (4 + innerLines + layerLines + adjacentLines) * thicknessClamped * 2);

    static const float kZeroOrigin[3] = {0.0f, 0.0f, 0.0f};
    const float negCam[3] = {-cam[0], -cam[1], -cam[2]};
    profile.origin(tess, negCam);
    // Same call shape as the vanilla outline renderer 0x747aa98 (1.21.80:
    // primitive mode 4 / lines, indices on) and 0xb7c5210 (1.26.60: the extra
    // pointer argument is dead and the flags word is 0). The explicit vertex
    // count only pre-reserves the buffers; vertex() still grows them on
    // demand if the estimate is short.
    if (profile.begin4 != nullptr) {
        profile.begin4(tess, 4, vertexCount, 0);
    } else {
        profile.begin5(tess, nullptr, 4, vertexCount, 0);
    }

    auto vertex = [tess, &profile](float vx, float vy, float vz) {
        profile.vertex(tess, vx, vy, vz);
    };
    auto offsetFor = [thickness](int copy) {
        return (static_cast<float>(copy) - static_cast<float>(thickness - 1) * 0.5f) *
               kThicknessStep;
    };
    // Full-height chunk border lines. Extra thickness copies are shifted
    // diagonally in the horizontal plane so they read as thicker from any yaw.
    auto verticalLine = [&](float lx, float lz) {
        for (int copy = 0; copy < thickness; ++copy) {
            const float o = offsetFor(copy);
            vertex(lx + o, bottom, lz + o);
            vertex(lx + o, top, lz + o);
        }
    };
    // Horizontal lines inside the player's chunk. Thickness copies are shifted
    // along the vertical axis and the in-plane perpendicular axis.
    auto horizontalAlongX = [&](float y, float lz) {
        for (int copy = 0; copy < thickness; ++copy) {
            const float o = offsetFor(copy);
            vertex(x, y + o, lz + o);
            vertex(x + kChunkSize, y + o, lz + o);
        }
    };
    auto horizontalAlongZ = [&](float y, float lx) {
        for (int copy = 0; copy < thickness; ++copy) {
            const float o = offsetFor(copy);
            vertex(lx + o, y + o, z);
            vertex(lx + o, y + o, z + kChunkSize);
        }
    };

    // Player's chunk border (four full-height corner lines).
    setTessColor(tess, colorMain);
    verticalLine(x, z);
    verticalLine(x + kChunkSize, z);
    verticalLine(x, z + kChunkSize);
    verticalLine(x + kChunkSize, z + kChunkSize);

    // Inner grid lines parallel to the chunk borders.
    setTessColor(tess, colorGrid);
    for (int offset = horizSpacing; offset < static_cast<int>(kChunkSize);
         offset += horizSpacing) {
        const float o = static_cast<float>(offset);
        verticalLine(x + o, z);
        verticalLine(x + o, z + kChunkSize);
        verticalLine(x, z + o);
        verticalLine(x + kChunkSize, z + o);
    }

    // Horizontal grid layers between build height limits.
    if (vertSpacing > 0) {
        const int rows =
            static_cast<int>(std::floor((top - bottom) / static_cast<float>(vertSpacing))) + 1;
        for (int row = 0; row < rows; ++row) {
            const float y = bottom + static_cast<float>(row * vertSpacing);
            if (y > top) break;
            horizontalAlongX(y, z);
            horizontalAlongZ(y, x);
            horizontalAlongZ(y, x + kChunkSize);
            horizontalAlongX(y, z + kChunkSize);
        }
    }

    // Neighbouring chunk corner lines: grid points i,j in [-radius, radius+1],
    // excluding the four points that belong to the player's own chunk.
    // radius=1 reproduces the 12 adjacent lines of the 26.x reference.
    if (radius > 0) {
        setTessColor(tess, colorAdj);
        for (int i = -radius; i <= radius + 1; ++i) {
            for (int j = -radius; j <= radius + 1; ++j) {
                if (i >= 0 && i <= 1 && j >= 0 && j <= 1) continue;
                verticalLine(x + static_cast<float>(i) * kChunkSize,
                             z + static_cast<float>(j) * kChunkSize);
            }
        }
    }

    profile.origin(tess, kZeroOrigin);

    ShaderColorGuard colorGuard(holderPtr);

    const size_t renderDataSize = profile.renderDataSize;
    alignas(16) uint8_t renderData[0x58];
    if (renderDataSize == 0 || renderDataSize > sizeof(renderData)) return;
    std::memset(renderData, 0, renderDataSize);
    profile.renderMesh(reinterpret_cast<void *>(sc), tess,
                        reinterpret_cast<void *>(materialField), renderData);

    // Post-call variant cleanup, identical to 0x747ac5c (1.21.80) and
    // 0xb7c5210 (1.26.60): the tag written by renderMeshImmediately selects a
    // destructor from the version's table (0 is a no-op; -1 means "empty").
    // Bound the tag to the verified entry count before indexing.
    int32_t tag = 0;
    std::memcpy(&tag, renderData + profile.renderDataTag, sizeof(tag));
    if (tag >= 0 && static_cast<uint32_t>(tag) < profile.variantDtorCount) {
        const uintptr_t dtorAddress =
            readPointer(profile.variantDtorTable +
                        static_cast<uintptr_t>(tag) * sizeof(uintptr_t));
        if (dtorAddress != 0) {
            alignas(16) uint8_t scratch[kScratchSize];
            std::memset(scratch, 0, sizeof(scratch));
            reinterpret_cast<VariantDtorFn>(dtorAddress)(scratch, renderData);
        }
    }
}

void overlayRenderDetour(void *lrp, void *wrapper, void *a3, void *a4, uint32_t a5) {
    if (g_enabled.load(std::memory_order_acquire)) {
        drawChunkBorders(lrp, wrapper);
    }
    if (g_overlayOrig != nullptr) {
        g_overlayOrig(lrp, wrapper, a3, a4, a5);
    }
}

// 1.26.60: LevelRendererPlayer::renderLevel(lrp, wrapper, a3, a4).
void overlayRenderDetour60(void *lrp, void *wrapper, void *a3, void *a4) {
    if (g_enabled.load(std::memory_order_acquire)) {
        drawChunkBorders(lrp, wrapper);
    }
    if (g_overlayOrig60 != nullptr) {
        g_overlayOrig60(lrp, wrapper, a3, a4);
    }
}

bool resolveProfile12180(RenderProfile &profile, uintptr_t &hookTarget) {
    // Anchor: LocalPlayer::handleActorEvent (pristine prologue in 1.21.80).
    const uintptr_t eventTarget = pl::memory::resolveVtableFunction(
        kLocalPlayerTypeName, kActorEventVtableSlot, kModule);
    if (eventTarget == 0 || eventTarget < kActorEventRva ||
        !isExecutable(reinterpret_cast<const void *>(eventTarget)) ||
        !matchesEntry(eventTarget, kActorEventEntry, sizeof(kActorEventEntry))) {
        return false;
    }
    const uintptr_t base = eventTarget - kActorEventRva;

    struct TargetCheck {
        uintptr_t rva;
        const uint8_t *bytes;
        size_t size;
        const char *name;
    };
    const TargetCheck checks[] = {
        {kOverlayRenderHookRva, kOverlayRenderHookEntry, sizeof(kOverlayRenderHookEntry),
         "overlay render helper"},
        {kRenderMeshRva, kRenderMeshEntry, sizeof(kRenderMeshEntry), "renderMeshImmediately"},
        {kTessBeginRva, kTessBeginEntry, sizeof(kTessBeginEntry), "Tessellator::begin"},
        {kTessColorRva, kTessColorEntry, sizeof(kTessColorEntry), "Tessellator::color4f"},
        {kTessVertexRva, kTessVertexEntry, sizeof(kTessVertexEntry), "Tessellator::vertex"},
        {kTessOriginRva, kTessOriginEntry, sizeof(kTessOriginEntry), "Tessellator::setOrigin"},
        {kTessResetRva, kTessResetEntry, sizeof(kTessResetEntry), "Tessellator::reset"},
    };
    for (const TargetCheck &check : checks) {
        const uintptr_t target = base + check.rva;
        if (!isExecutable(reinterpret_cast<const void *>(target)) ||
            !matchesEntry(target, check.bytes, check.size)) {
            LOGD("%s at RVA 0x%" PRIxPTR " did not match the 1.21.80 profile",
                 check.name, check.rva);
            return false;
        }
    }

    profile = RenderProfile{};
    profile.lrpCameraPos = kLrpCameraPos;
    profile.lrpSelectionMaterial = kLrpSelectionMaterial;
    profile.screenContextTessellator = kScreenContextTessellator;
    profile.tessBusyFlag = kTessBusyFlag;
    profile.tessHasContentFlag = kTessHasContentFlag;
    profile.renderDataTag = kRenderDataTag;
    profile.variantDtorCount = kRenderVariantDtorCount;
    profile.renderDataSize = kRenderDataSize;
    profile.begin4 = reinterpret_cast<TessBeginFn>(base + kTessBeginRva);
    profile.color = reinterpret_cast<TessColorFn>(base + kTessColorRva);
    profile.vertex = reinterpret_cast<TessVertexFn>(base + kTessVertexRva);
    profile.origin = reinterpret_cast<TessOriginFn>(base + kTessOriginRva);
    profile.reset = reinterpret_cast<TessResetFn>(base + kTessResetRva);
    profile.renderMesh = reinterpret_cast<RenderMeshFn>(base + kRenderMeshRva);
    profile.variantDtorTable = base + kRenderVariantDtorTableRva;
    hookTarget = base + kOverlayRenderHookRva;
    return true;
}

bool resolveProfile12660(RenderProfile &profile, uintptr_t &hookTarget) {
    const uintptr_t base = moduleBase();
    if (base == 0) {
        return false;
    }

    struct TargetCheck {
        uintptr_t rva;
        const uint8_t *bytes;
        size_t size;
        const char *name;
    };
    const TargetCheck checks[] = {
        {kOverlayRenderHookRva60, kOverlayRenderHookEntry60,
         sizeof(kOverlayRenderHookEntry60), "LevelRendererPlayer::renderLevel"},
        {kRenderMeshRva60, kRenderMeshEntry60, sizeof(kRenderMeshEntry60),
         "renderMeshImmediately"},
        {kTessBeginRva60, kTessBeginEntry60, sizeof(kTessBeginEntry60), "Tessellator::begin"},
        {kTessColorRva60, kTessColorEntry60, sizeof(kTessColorEntry60), "Tessellator::color4f"},
        {kTessVertexRva60, kTessVertexEntry60, sizeof(kTessVertexEntry60),
         "Tessellator::vertex"},
        {kTessOriginRva60, kTessOriginEntry60, sizeof(kTessOriginEntry60),
         "Tessellator::setOrigin"},
        {kTessResetRva60, kTessResetEntry60, sizeof(kTessResetEntry60), "Tessellator::reset"},
    };
    for (const TargetCheck &check : checks) {
        const uintptr_t target = base + check.rva;
        if (!isExecutable(reinterpret_cast<const void *>(target)) ||
            !matchesEntry(target, check.bytes, check.size)) {
            LOGD("%s at RVA 0x%" PRIxPTR " did not match the 1.26.60 profile",
                 check.name, check.rva);
            return false;
        }
    }

    profile = RenderProfile{};
    profile.lrpCameraPos = kLrpCameraPos60;
    profile.lrpSelectionMaterial = kLrpSelectionMaterial60;
    profile.screenContextTessellator = kScreenContextTessellator60;
    profile.tessBusyFlag = kTessBusyFlag60;
    profile.tessHasContentFlag = kTessHasContentFlag60;
    profile.renderDataTag = kRenderDataTag60;
    profile.variantDtorCount = kRenderVariantDtorCount60;
    profile.renderDataSize = kRenderDataSize60;
    profile.begin5 = reinterpret_cast<TessBeginFn60>(base + kTessBeginRva60);
    profile.color = reinterpret_cast<TessColorFn>(base + kTessColorRva60);
    profile.vertex = reinterpret_cast<TessVertexFn>(base + kTessVertexRva60);
    profile.origin = reinterpret_cast<TessOriginFn>(base + kTessOriginRva60);
    profile.reset = reinterpret_cast<TessResetFn>(base + kTessResetRva60);
    profile.renderMesh = reinterpret_cast<RenderMeshFn>(base + kRenderMeshRva60);
    profile.variantDtorTable = base + kRenderVariantDtorTableRva60;
    hookTarget = base + kOverlayRenderHookRva60;
    return true;
}

bool installHooks(bool verifyProfile) {
    std::lock_guard<std::mutex> lock(g_initMutex);
    if (g_initialized.load(std::memory_order_acquire)) {
        return true;
    }
    if (g_installAttempted.load(std::memory_order_acquire)) {
        LOGE("Chunk Borders hook installation was already attempted and did not complete");
        return false;
    }
    if (!verifyProfile) {
        LOGE("Chunk Borders profile was not verified for the running Minecraft version");
        return false;
    }

    RenderProfile profile;
    uintptr_t hookTarget = 0;
    bool profile60 = false;
    if (!resolveProfile12180(profile, hookTarget)) {
        profile60 = resolveProfile12660(profile, hookTarget);
        if (!profile60) {
            LOGE("Chunk Borders hooks did not match a verified profile (1.21.80 or 1.26.60)");
            return false;
        }
    }

    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                    std::memory_order_acq_rel)) {
        return false;
    }

    g_profile = profile;

    bool hooked = false;
    if (profile60) {
        hooked = pl::memory::hook(reinterpret_cast<void *>(hookTarget),
                                   reinterpret_cast<void *>(overlayRenderDetour60),
                                   reinterpret_cast<void **>(&g_overlayOrig60),
                                   pl::memory::HookPriority::High) == 0 &&
                  g_overlayOrig60 != nullptr;
    } else {
        hooked = pl::memory::hook(reinterpret_cast<void *>(hookTarget),
                                   reinterpret_cast<void *>(overlayRenderDetour),
                                   reinterpret_cast<void **>(&g_overlayOrig),
                                   pl::memory::HookPriority::High) == 0 &&
                  g_overlayOrig != nullptr;
    }
    if (!hooked) {
        LOGE("Failed to install Chunk Borders hook at 0x%" PRIxPTR, hookTarget);
        return false;
    }

    LOGI("Chunk Borders hook ready (%s overlay=0x%" PRIxPTR ")",
         profile60 ? "1.26.60" : "1.21.80", hookTarget);
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ChunkBordersMod_nativeInit(
    JNIEnv *, jclass, jboolean verifyV1_21_80Profile) {
    if (g_initialized.load(std::memory_order_acquire)) {
        return JNI_TRUE;
    }
    if (g_installAttempted.load(std::memory_order_acquire)) {
        return JNI_FALSE;
    }
    if (!installHooks(verifyV1_21_80Profile == JNI_TRUE)) {
        return JNI_FALSE;
    }
    g_initialized.store(true, std::memory_order_release);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ChunkBordersMod_nativeSetEnabled(
    JNIEnv *, jclass, jboolean enabled) {
    g_enabled.store(enabled == JNI_TRUE &&
                        g_initialized.load(std::memory_order_acquire),
                    std::memory_order_release);
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ChunkBordersMod_nativeIsInitialized(
    JNIEnv *, jclass) {
    return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ChunkBordersMod_nativeSetParams(
    JNIEnv *, jclass,
    jint radius, jint vertSpacing, jint horizSpacing, jint thickness,
    jint colorMain, jint colorGrid, jint colorAdj) {
    g_radius.store(clampInt(radius, kRadiusDefault, kRadiusMin, kRadiusMax),
                   std::memory_order_relaxed);
    g_vertSpacing.store(
        clampInt(vertSpacing, kVertSpacingDefault, kVertSpacingMin, kVertSpacingMax),
        std::memory_order_relaxed);
    g_horizSpacing.store(
        clampInt(horizSpacing, kHorizSpacingDefault, kHorizSpacingMin, kHorizSpacingMax),
        std::memory_order_relaxed);
    g_thickness.store(clampInt(thickness, kThicknessDefault, kThicknessMin, kThicknessMax),
                      std::memory_order_relaxed);
    g_colorMain.store(static_cast<uint32_t>(colorMain), std::memory_order_relaxed);
    g_colorGrid.store(static_cast<uint32_t>(colorGrid), std::memory_order_relaxed);
    g_colorAdj.store(static_cast<uint32_t>(colorAdj), std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ChunkBordersMod_nativeResetParams(
    JNIEnv *, jclass) {
    g_radius.store(kRadiusDefault, std::memory_order_relaxed);
    g_vertSpacing.store(kVertSpacingDefault, std::memory_order_relaxed);
    g_horizSpacing.store(kHorizSpacingDefault, std::memory_order_relaxed);
    g_thickness.store(kThicknessDefault, std::memory_order_relaxed);
    g_colorMain.store(kColorMainDefault, std::memory_order_relaxed);
    g_colorGrid.store(kColorGridDefault, std::memory_order_relaxed);
    g_colorAdj.store(kColorAdjDefault, std::memory_order_relaxed);
}

}  // extern "C"
