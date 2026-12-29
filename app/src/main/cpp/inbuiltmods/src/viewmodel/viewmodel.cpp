// View Model for Minecraft Bedrock 1.21.80 (libminecraftpe.so).
//
// Moves, tilts and scales the first-person hand and held item on the local
// screen only. The game builds the first-person pose on its matrix stack; the
// hooks below modify the top matrix for the duration of the vanilla calls and
// restore the exact original bytes afterwards, so nothing about the player,
// the world or what is sent to the server changes.
//
// Verified profiles (fail closed on any other build):
//
// 1.26.60 profile (Android 1.26.60.4; see the *60 constants/detours below):
//   renderFirstPerson RVA 0xb812b4c (4 args), hand renderer RVA 0xb80f504
//   (float partial-tick in s0), item renderer RVA 0xb809bf8 (8 args). Same
//   top-matrix approach; the 1.26.60 matrix-stack accessors 0xae04bb0 /
//   0x11a191b8 confirm the unchanged stack layout.
//
// 1.21.80 profile:
//
//   * LocalPlayer primary vtable slot 70 (0x230/8) -> handleActorEvent
//     (RVA 0x654a460, 48-byte pristine prologue) is used only as the image
//     base anchor (the same verified anchor as AutoTotem/DeathPoint).
//   * ItemInHandRenderer::renderFirstPerson (RVA 0x743ae88, 64-byte entry
//     verified). Called only from the local InGamePlayScreen first-person
//     pass. It pushes the matrix stack, applies the camera sway, calls the
//     hand renderer, pops, then calls the item renderer. The detour appends
//     T(position) * Rx(pitch) * Ry(yaw) * Rz(roll) to the top matrix around
//     the original call and restores the saved matrix afterwards.
//   * First-person hand renderer (RVA 0x7438bb4, 64-byte entry verified),
//     called only from renderFirstPerson. The detour scales the top matrix
//     around the original call.
//   * First-person item renderer (RVA 0x743bc74, 64-byte entry verified),
//     called only from renderFirstPerson. The detour scales the top matrix
//     around the original call.
//
// Matrix stack layout (verified by disassembling 0x63de4dc / 0xd1f5c54 /
// 0xd1f648c on 1.21.80):
//   Q = [rc+0x28]; W = [Q+0x18]; stack = W+0x48
//   blocks = [stack+0x08]; start = [stack+0x20]; size = [stack+0x28]
//   last = start + size - 1
//   top = blocks[last / 64] + (last % 64) * 64   (64 bytes, 16 floats)
// Matrices are column-major (Minecraft Matrix4f); translation is at
// +0x30/+0x34/+0x38 (floats 12/13/14).
//
// Threading: the hooks run on the game render thread, JNI setters on the UI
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

#define LOG_TAG "LeviViewModel"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr const char *kModule = "libminecraftpe.so";
constexpr const char *kLocalPlayerTypeName = "11LocalPlayer";

constexpr size_t kActorEventVtableSlot = 0x230 / sizeof(void *);  // 70
constexpr uintptr_t kActorEventRva = 0x654a460;

constexpr uintptr_t kRenderFirstPersonRva = 0x743ae88;
constexpr uintptr_t kRenderHandRva = 0x7438bb4;
constexpr uintptr_t kRenderItemRva = 0x743bc74;

// 1.26.60 profile (Android 1.26.60.4). ItemInHandRenderer::renderFirstPerson
// (RVA 0xb812b4c, 4 arguments), first-person hand renderer (0xb80f504, extra
// float partial-tick argument in s0) and first-person item renderer
// (0xb809bf8, 8 arguments). The matrix stack layout is unchanged on 1.26.60:
// verified through the game's own matrix-stack accessors 0xae04bb0
// (ldr x8,[rc,#0x28]; ldr x8,[x8,#0x18]; add x0,x8,#0x48) and 0x11a191b8
// (blocks+0x08, start+0x20, size+0x28, 64-byte blocks). The three 64-byte
// entry prefixes are checked byte-for-byte before any hook is installed.
constexpr uintptr_t kRenderFirstPersonRva60 = 0xb812b4c;
constexpr uintptr_t kRenderHandRva60 = 0xb80f504;
constexpr uintptr_t kRenderItemRva60 = 0xb809bf8;

// LocalPlayer::handleActorEvent 0x654a460 (image-base anchor, same 48 bytes
// verified by AutoTotem/DeathPoint).
constexpr uint8_t kActorEventEntry[] = {
    0xff, 0xc3, 0x02, 0xd1, 0xe8, 0x3b, 0x00, 0xfd,
    0xfd, 0xfb, 0x07, 0xa9, 0xfd, 0xe3, 0x01, 0x91,
    0xf7, 0x47, 0x00, 0xf9, 0xf6, 0x57, 0x09, 0xa9,
    0xf4, 0x4f, 0x0a, 0xa9, 0x57, 0xd0, 0x3b, 0xd5,
    0x29, 0x1c, 0x00, 0x12, 0xf4, 0x03, 0x02, 0x2a,
    0xf5, 0x03, 0x01, 0x2a, 0xf3, 0x03, 0x00, 0xaa,
};

// ItemInHandRenderer::renderFirstPerson 0x743ae88.
constexpr uint8_t kRenderFirstPersonEntry[] = {
    0xff, 0x43, 0x03, 0xd1, 0xec, 0x2b, 0x00, 0xfd,
    0xeb, 0xab, 0x05, 0x6d, 0xe9, 0xa3, 0x06, 0x6d,
    0xfd, 0xfb, 0x07, 0xa9, 0xfd, 0xe3, 0x01, 0x91,
    0xfb, 0x47, 0x00, 0xf9, 0xfa, 0x67, 0x09, 0xa9,
    0xf8, 0x5f, 0x0a, 0xa9, 0xf6, 0x57, 0x0b, 0xa9,
    0xf4, 0x4f, 0x0c, 0xa9, 0x59, 0xd0, 0x3b, 0xd5,
    0xf4, 0x03, 0x00, 0xaa, 0x28, 0x17, 0x40, 0xf9,
    0xf3, 0x03, 0x02, 0x2a, 0xf5, 0x03, 0x01, 0xaa,
};

// First-person hand renderer 0x7438bb4.
constexpr uint8_t kRenderHandEntry[] = {
    0xff, 0x43, 0x04, 0xd1, 0xe8, 0x53, 0x00, 0xfd,
    0xfd, 0x7b, 0x0b, 0xa9, 0xfd, 0xc3, 0x02, 0x91,
    0xfc, 0x6f, 0x0c, 0xa9, 0xfa, 0x67, 0x0d, 0xa9,
    0xf8, 0x5f, 0x0e, 0xa9, 0xf6, 0x57, 0x0f, 0xa9,
    0xf4, 0x4f, 0x10, 0xa9, 0x5b, 0xd0, 0x3b, 0xd5,
    0xf4, 0x03, 0x00, 0xaa, 0x68, 0x17, 0x40, 0xf9,
    0xe0, 0x03, 0x01, 0xaa, 0xf5, 0x03, 0x03, 0x2a,
    0xf6, 0x03, 0x02, 0xaa, 0xf3, 0x03, 0x01, 0xaa,
};

// First-person item renderer 0x743bc74.
constexpr uint8_t kRenderItemEntry[] = {
    0xff, 0x43, 0x03, 0xd1, 0xe8, 0x3b, 0x00, 0xfd,
    0xfd, 0xfb, 0x07, 0xa9, 0xfd, 0xe3, 0x01, 0x91,
    0xfb, 0x47, 0x00, 0xf9, 0xfa, 0x67, 0x09, 0xa9,
    0xf8, 0x5f, 0x0a, 0xa9, 0xf6, 0x57, 0x0b, 0xa9,
    0xf4, 0x4f, 0x0c, 0xa9, 0x5b, 0xd0, 0x3b, 0xd5,
    0xf5, 0x03, 0x01, 0xaa, 0x68, 0x17, 0x40, 0xf9,
    0xf6, 0x03, 0x00, 0xaa, 0xe0, 0x03, 0x01, 0xaa,
    0xe1, 0x03, 0x02, 0xaa, 0xf4, 0x03, 0x03, 0x2a,
};

// 1.26.60 entries (64 bytes each, verified against Android 1.26.60.4).
constexpr uint8_t kRenderFirstPersonEntry60[] = {
    0xff, 0xc3, 0x07, 0xd1, 0xef, 0x3b, 0x15, 0x6d,
    0xed, 0x33, 0x16, 0x6d, 0xeb, 0x2b, 0x17, 0x6d,
    0xe9, 0x23, 0x18, 0x6d, 0xfd, 0x7b, 0x19, 0xa9,
    0xfc, 0x6f, 0x1a, 0xa9, 0xfa, 0x67, 0x1b, 0xa9,
    0xf8, 0x5f, 0x1c, 0xa9, 0xf6, 0x57, 0x1d, 0xa9,
    0xf4, 0x4f, 0x1e, 0xa9, 0xfd, 0x43, 0x06, 0x91,
    0x5c, 0xd0, 0x3b, 0xd5, 0xf4, 0x03, 0x00, 0xaa,
    0xfa, 0x03, 0x03, 0x2a, 0x88, 0x17, 0x40, 0xf9,
};

constexpr uint8_t kRenderHandEntry60[] = {
    0xff, 0xc3, 0x05, 0xd1, 0xee, 0x73, 0x00, 0xfd,
    0xed, 0xb3, 0x0e, 0x6d, 0xeb, 0xab, 0x0f, 0x6d,
    0xe9, 0xa3, 0x10, 0x6d, 0xfd, 0xfb, 0x11, 0xa9,
    0xfc, 0x97, 0x00, 0xf9, 0xfa, 0x67, 0x13, 0xa9,
    0xf8, 0x5f, 0x14, 0xa9, 0xf6, 0x57, 0x15, 0xa9,
    0xf4, 0x4f, 0x16, 0xa9, 0xfd, 0x63, 0x04, 0x91,
    0x59, 0xd0, 0x3b, 0xd5, 0x08, 0x40, 0x20, 0x1e,
    0x37, 0x00, 0x80, 0x52, 0x28, 0x17, 0x40, 0xf9,
};

constexpr uint8_t kRenderItemEntry60[] = {
    0xef, 0x3b, 0xb6, 0x6d, 0xed, 0x33, 0x01, 0x6d,
    0xeb, 0x2b, 0x02, 0x6d, 0xe9, 0x23, 0x03, 0x6d,
    0xfd, 0x7b, 0x04, 0xa9, 0xfc, 0x6f, 0x05, 0xa9,
    0xfa, 0x67, 0x06, 0xa9, 0xf8, 0x5f, 0x07, 0xa9,
    0xf6, 0x57, 0x08, 0xa9, 0xf4, 0x4f, 0x09, 0xa9,
    0xfd, 0x03, 0x01, 0x91, 0xff, 0x83, 0x17, 0xd1,
    0x48, 0xd0, 0x3b, 0xd5, 0xf7, 0x03, 0x00, 0xaa,
    0xe0, 0x03, 0x03, 0xaa, 0xe8, 0x2f, 0x00, 0xf9,
};

// Render context -> matrix stack offsets.
constexpr uintptr_t kCtxMatrixStackWrapper = 0x28;
constexpr uintptr_t kWrapperMatrixStack = 0x18;
constexpr uintptr_t kStackOffsetInHolder = 0x48;
constexpr uintptr_t kStackBlocks = 0x08;
constexpr uintptr_t kStackStart = 0x20;
constexpr uintptr_t kStackSize = 0x28;
constexpr uint64_t kBlockCapacity = 64;
constexpr uint64_t kElementSize = 64;
constexpr uint64_t kMaxStackSize = 4096;
constexpr uint64_t kMaxStackStart = 1u << 16;

constexpr float kDegToRad = 0.017453292519943295f;

using RenderFirstPersonFn = void (*)(void *self, void *renderContext, int itemFlags);
using RenderHandFn = void (*)(void *self, void *renderContext, void *player, int flag);
using RenderItemFn = void (*)(void *self, void *renderContext, void *player, int itemFlags);

using RenderFirstPersonFn60 = void (*)(void *self, void *renderContext, void *arg2,
                                       int itemFlags);
using RenderHandFn60 = void (*)(void *self, void *renderContext, void *player, int flag,
                                float partialTick);
using RenderItemFn60 = void (*)(void *self, void *renderContext, void *player, void *obj,
                                int a4, int a5, int a6, int a7);

std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};
std::atomic<bool> g_enabled{false};
std::mutex g_initMutex;

std::atomic<float> g_posX{0.0f};
std::atomic<float> g_posY{0.0f};
std::atomic<float> g_posZ{0.0f};
std::atomic<float> g_rotPitch{0.0f};
std::atomic<float> g_rotYaw{0.0f};
std::atomic<float> g_rotRoll{0.0f};
std::atomic<float> g_handScale{1.0f};
std::atomic<float> g_itemScale{1.0f};

RenderFirstPersonFn g_renderFirstPersonOrig = nullptr;
RenderHandFn g_renderHandOrig = nullptr;
RenderItemFn g_renderItemOrig = nullptr;
RenderFirstPersonFn60 g_renderFirstPersonOrig60 = nullptr;
RenderHandFn60 g_renderHandOrig60 = nullptr;
RenderItemFn60 g_renderItemOrig60 = nullptr;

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

float finiteOr(float value, float fallback) {
    return std::isfinite(value) ? value : fallback;
}

float clampFloat(float value, float fallback, float lo, float hi) {
    value = finiteOr(value, fallback);
    if (value < lo) return lo;
    if (value > hi) return hi;
    return value;
}

float readFloatParam(const std::atomic<float> &slot, float fallback, float lo, float hi) {
    return clampFloat(slot.load(std::memory_order_relaxed), fallback, lo, hi);
}

// Column-major 4x4 helpers. out may alias neither a nor b.
void multiplyMatrix(const float a[16], const float b[16], float out[16]) {
    float tmp[16];
    for (int c = 0; c < 4; ++c) {
        for (int r = 0; r < 4; ++r) {
            float sum = 0.0f;
            for (int k = 0; k < 4; ++k) {
                sum += a[k * 4 + r] * b[c * 4 + k];
            }
            tmp[c * 4 + r] = sum;
        }
    }
    std::memcpy(out, tmp, sizeof(tmp));
}

void makeTranslation(float x, float y, float z, float out[16]) {
    std::memset(out, 0, 16 * sizeof(float));
    out[0] = out[5] = out[10] = out[15] = 1.0f;
    out[12] = x;
    out[13] = y;
    out[14] = z;
}

void makeRotationX(float radians, float out[16]) {
    std::memset(out, 0, 16 * sizeof(float));
    const float c = std::cos(radians);
    const float s = std::sin(radians);
    out[0] = 1.0f;
    out[5] = c;
    out[6] = s;
    out[9] = -s;
    out[10] = c;
    out[15] = 1.0f;
}

void makeRotationY(float radians, float out[16]) {
    std::memset(out, 0, 16 * sizeof(float));
    const float c = std::cos(radians);
    const float s = std::sin(radians);
    out[0] = c;
    out[2] = -s;
    out[5] = 1.0f;
    out[8] = s;
    out[10] = c;
    out[15] = 1.0f;
}

void makeRotationZ(float radians, float out[16]) {
    std::memset(out, 0, 16 * sizeof(float));
    const float c = std::cos(radians);
    const float s = std::sin(radians);
    out[0] = c;
    out[1] = s;
    out[4] = -s;
    out[5] = c;
    out[10] = 1.0f;
    out[15] = 1.0f;
}

// Top element of the render context's matrix stack, or nullptr when the
// context/stack pointers fail basic sanity checks.
float *getTopMatrix(void *renderContext) {
    if (renderContext == nullptr) return nullptr;
    const uintptr_t rc = reinterpret_cast<uintptr_t>(renderContext);
    uintptr_t wrapper = 0;
    std::memcpy(&wrapper, reinterpret_cast<const void *>(rc + kCtxMatrixStackWrapper),
                sizeof(wrapper));
    if (wrapper == 0) return nullptr;

    uintptr_t holder = 0;
    std::memcpy(&holder, reinterpret_cast<const void *>(wrapper + kWrapperMatrixStack),
                sizeof(holder));
    if (holder == 0) return nullptr;

    const uintptr_t stack = holder + kStackOffsetInHolder;
    uintptr_t blocks = 0;
    uint64_t start = 0;
    uint64_t size = 0;
    std::memcpy(&blocks, reinterpret_cast<const void *>(stack + kStackBlocks), sizeof(blocks));
    std::memcpy(&start, reinterpret_cast<const void *>(stack + kStackStart), sizeof(start));
    std::memcpy(&size, reinterpret_cast<const void *>(stack + kStackSize), sizeof(size));
    if (blocks == 0 || size == 0 || size > kMaxStackSize || start > kMaxStackStart) {
        return nullptr;
    }
    const uint64_t last = start + size - 1;
    const uint64_t blockIndex = last / kBlockCapacity;
    if (blockIndex > (1u << 20)) return nullptr;

    uintptr_t block = 0;
    std::memcpy(&block, reinterpret_cast<const void *>(blocks + blockIndex * sizeof(uintptr_t)),
                sizeof(block));
    if (block == 0) return nullptr;
    return reinterpret_cast<float *>(block + (last % kBlockCapacity) * kElementSize);
}

bool finiteMatrix(const float matrix[16]) {
    for (int i = 0; i < 16; ++i) {
        if (!std::isfinite(matrix[i])) return false;
    }
    return true;
}

// Saves the top matrix and restores it when leaving scope (also on unwind).
struct MatrixGuard {
    float *matrix = nullptr;
    float saved[16]{};
    bool active = false;

    explicit MatrixGuard(float *top) : matrix(top) {
        if (matrix != nullptr && finiteMatrix(matrix)) {
            std::memcpy(saved, matrix, sizeof(saved));
            active = true;
        }
    }

    ~MatrixGuard() {
        if (active && matrix != nullptr) {
            std::memcpy(matrix, saved, sizeof(saved));
        }
    }

    MatrixGuard(const MatrixGuard &) = delete;
    MatrixGuard &operator=(const MatrixGuard &) = delete;
};

void applyFirstPersonTransform(float *matrix) {
    const float x = readFloatParam(g_posX, 0.0f, -8.0f, 8.0f);
    const float y = readFloatParam(g_posY, 0.0f, -8.0f, 8.0f);
    const float z = readFloatParam(g_posZ, 0.0f, -8.0f, 8.0f);
    const float pitch = readFloatParam(g_rotPitch, 0.0f, -180.0f, 180.0f);
    const float yaw = readFloatParam(g_rotYaw, 0.0f, -180.0f, 180.0f);
    const float roll = readFloatParam(g_rotRoll, 0.0f, -180.0f, 180.0f);
    if (x == 0.0f && y == 0.0f && z == 0.0f &&
        pitch == 0.0f && yaw == 0.0f && roll == 0.0f) {
        return;
    }

    float translation[16];
    float rx[16];
    float ry[16];
    float rz[16];
    float rotation[16];
    float combined[16];
    float result[16];

    makeTranslation(x, y, z, translation);
    makeRotationX(pitch * kDegToRad, rx);
    makeRotationY(yaw * kDegToRad, ry);
    makeRotationZ(roll * kDegToRad, rz);

    // combined = T * Rx * Ry * Rz
    multiplyMatrix(rx, ry, combined);
    multiplyMatrix(combined, rz, rotation);
    multiplyMatrix(translation, rotation, combined);
    // top = top * combined
    multiplyMatrix(matrix, combined, result);
    if (finiteMatrix(result)) {
        std::memcpy(matrix, result, sizeof(result));
    }
}

void applyScale(float *matrix, float scale) {
    if (!std::isfinite(scale) || scale == 1.0f) return;
    scale = clampFloat(scale, 1.0f, 0.05f, 4.0f);
    if (scale == 1.0f) return;
    float result[16];
    std::memcpy(result, matrix, sizeof(result));
    for (int column = 0; column < 3; ++column) {
        for (int row = 0; row < 4; ++row) {
            result[column * 4 + row] *= scale;
        }
    }
    if (finiteMatrix(result)) {
        std::memcpy(matrix, result, sizeof(result));
    }
}

void renderFirstPersonDetour(void *self, void *renderContext, int itemFlags) {
    if (!g_enabled.load(std::memory_order_acquire) ||
        g_renderFirstPersonOrig == nullptr) {
        if (g_renderFirstPersonOrig != nullptr) {
            g_renderFirstPersonOrig(self, renderContext, itemFlags);
        }
        return;
    }

    float *matrix = getTopMatrix(renderContext);
    if (matrix == nullptr) {
        g_renderFirstPersonOrig(self, renderContext, itemFlags);
        return;
    }

    MatrixGuard guard(matrix);
    if (guard.active) {
        applyFirstPersonTransform(matrix);
    }
    g_renderFirstPersonOrig(self, renderContext, itemFlags);
}

void renderHandDetour(void *self, void *renderContext, void *player, int flag) {
    if (g_renderHandOrig == nullptr) return;
    const float scale = g_handScale.load(std::memory_order_relaxed);
    if (!g_enabled.load(std::memory_order_acquire) || scale == 1.0f) {
        g_renderHandOrig(self, renderContext, player, flag);
        return;
    }

    float *matrix = getTopMatrix(renderContext);
    if (matrix == nullptr) {
        g_renderHandOrig(self, renderContext, player, flag);
        return;
    }

    MatrixGuard guard(matrix);
    if (guard.active) {
        applyScale(matrix, scale);
    }
    g_renderHandOrig(self, renderContext, player, flag);
}

void renderItemDetour(void *self, void *renderContext, void *player, int itemFlags) {
    if (g_renderItemOrig == nullptr) return;
    const float scale = g_itemScale.load(std::memory_order_relaxed);
    if (!g_enabled.load(std::memory_order_acquire) || scale == 1.0f) {
        g_renderItemOrig(self, renderContext, player, itemFlags);
        return;
    }

    float *matrix = getTopMatrix(renderContext);
    if (matrix == nullptr) {
        g_renderItemOrig(self, renderContext, player, itemFlags);
        return;
    }

    MatrixGuard guard(matrix);
    if (guard.active) {
        applyScale(matrix, scale);
    }
    g_renderItemOrig(self, renderContext, player, itemFlags);
}

void renderFirstPersonDetour60(void *self, void *renderContext, void *arg2, int itemFlags) {
    if (!g_enabled.load(std::memory_order_acquire) ||
        g_renderFirstPersonOrig60 == nullptr) {
        if (g_renderFirstPersonOrig60 != nullptr) {
            g_renderFirstPersonOrig60(self, renderContext, arg2, itemFlags);
        }
        return;
    }

    float *matrix = getTopMatrix(renderContext);
    if (matrix == nullptr) {
        g_renderFirstPersonOrig60(self, renderContext, arg2, itemFlags);
        return;
    }

    MatrixGuard guard(matrix);
    if (guard.active) {
        applyFirstPersonTransform(matrix);
    }
    g_renderFirstPersonOrig60(self, renderContext, arg2, itemFlags);
}

void renderHandDetour60(void *self, void *renderContext, void *player, int flag,
                        float partialTick) {
    if (g_renderHandOrig60 == nullptr) return;
    const float scale = g_handScale.load(std::memory_order_relaxed);
    if (!g_enabled.load(std::memory_order_acquire) || scale == 1.0f) {
        g_renderHandOrig60(self, renderContext, player, flag, partialTick);
        return;
    }

    float *matrix = getTopMatrix(renderContext);
    if (matrix == nullptr) {
        g_renderHandOrig60(self, renderContext, player, flag, partialTick);
        return;
    }

    MatrixGuard guard(matrix);
    if (guard.active) {
        applyScale(matrix, scale);
    }
    g_renderHandOrig60(self, renderContext, player, flag, partialTick);
}

void renderItemDetour60(void *self, void *renderContext, void *player, void *obj, int a4,
                        int a5, int a6, int a7) {
    if (g_renderItemOrig60 == nullptr) return;
    const float scale = g_itemScale.load(std::memory_order_relaxed);
    if (!g_enabled.load(std::memory_order_acquire) || scale == 1.0f) {
        g_renderItemOrig60(self, renderContext, player, obj, a4, a5, a6, a7);
        return;
    }

    float *matrix = getTopMatrix(renderContext);
    if (matrix == nullptr) {
        g_renderItemOrig60(self, renderContext, player, obj, a4, a5, a6, a7);
        return;
    }

    MatrixGuard guard(matrix);
    if (guard.active) {
        applyScale(matrix, scale);
    }
    g_renderItemOrig60(self, renderContext, player, obj, a4, a5, a6, a7);
}

bool resolveProfile12180(uintptr_t &firstPersonTarget, uintptr_t &handTarget,
                         uintptr_t &itemTarget) {
    // Anchor: LocalPlayer::handleActorEvent (pristine prologue in 1.21.80).
    const uintptr_t eventTarget = pl::memory::resolveVtableFunction(
        kLocalPlayerTypeName, kActorEventVtableSlot, kModule);
    if (eventTarget == 0 || eventTarget < kActorEventRva ||
        !isExecutable(reinterpret_cast<const void *>(eventTarget)) ||
        !matchesEntry(eventTarget, kActorEventEntry, sizeof(kActorEventEntry))) {
        return false;
    }
    const uintptr_t base = eventTarget - kActorEventRva;

    firstPersonTarget = base + kRenderFirstPersonRva;
    handTarget = base + kRenderHandRva;
    itemTarget = base + kRenderItemRva;

    return isExecutable(reinterpret_cast<const void *>(firstPersonTarget)) &&
           matchesEntry(firstPersonTarget, kRenderFirstPersonEntry,
                        sizeof(kRenderFirstPersonEntry)) &&
           isExecutable(reinterpret_cast<const void *>(handTarget)) &&
           matchesEntry(handTarget, kRenderHandEntry, sizeof(kRenderHandEntry)) &&
           isExecutable(reinterpret_cast<const void *>(itemTarget)) &&
           matchesEntry(itemTarget, kRenderItemEntry, sizeof(kRenderItemEntry));
}

bool resolveProfile12660(uintptr_t &firstPersonTarget, uintptr_t &handTarget,
                         uintptr_t &itemTarget) {
    const uintptr_t base = moduleBase();
    if (base == 0) {
        return false;
    }
    firstPersonTarget = base + kRenderFirstPersonRva60;
    handTarget = base + kRenderHandRva60;
    itemTarget = base + kRenderItemRva60;
    return isExecutable(reinterpret_cast<const void *>(firstPersonTarget)) &&
           matchesEntry(firstPersonTarget, kRenderFirstPersonEntry60,
                        sizeof(kRenderFirstPersonEntry60)) &&
           isExecutable(reinterpret_cast<const void *>(handTarget)) &&
           matchesEntry(handTarget, kRenderHandEntry60, sizeof(kRenderHandEntry60)) &&
           isExecutable(reinterpret_cast<const void *>(itemTarget)) &&
           matchesEntry(itemTarget, kRenderItemEntry60, sizeof(kRenderItemEntry60));
}

bool installHooks(bool verifyProfile) {
    std::lock_guard<std::mutex> lock(g_initMutex);
    if (g_initialized.load(std::memory_order_acquire)) {
        return true;
    }
    if (g_installAttempted.load(std::memory_order_acquire)) {
        LOGE("View Model hook installation was already attempted and did not complete");
        return false;
    }
    if (!verifyProfile) {
        LOGE("View Model profile was not verified for the running Minecraft version");
        return false;
    }

    uintptr_t firstPersonTarget = 0;
    uintptr_t handTarget = 0;
    uintptr_t itemTarget = 0;
    bool profile60 = false;
    if (!resolveProfile12180(firstPersonTarget, handTarget, itemTarget)) {
        profile60 = resolveProfile12660(firstPersonTarget, handTarget, itemTarget);
        if (!profile60) {
            LOGE("View Model hooks did not match a verified profile (1.21.80 or 1.26.60)");
            return false;
        }
    }

    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                    std::memory_order_acq_rel)) {
        return false;
    }

    bool firstPersonHooked = false;
    bool handHooked = false;
    bool itemHooked = false;
    if (profile60) {
        firstPersonHooked =
            pl::memory::hook(reinterpret_cast<void *>(firstPersonTarget),
                             reinterpret_cast<void *>(renderFirstPersonDetour60),
                             reinterpret_cast<void **>(&g_renderFirstPersonOrig60),
                             pl::memory::HookPriority::High) == 0 &&
            g_renderFirstPersonOrig60 != nullptr;
        handHooked =
            pl::memory::hook(reinterpret_cast<void *>(handTarget),
                             reinterpret_cast<void *>(renderHandDetour60),
                             reinterpret_cast<void **>(&g_renderHandOrig60),
                             pl::memory::HookPriority::High) == 0 &&
            g_renderHandOrig60 != nullptr;
        itemHooked =
            pl::memory::hook(reinterpret_cast<void *>(itemTarget),
                             reinterpret_cast<void *>(renderItemDetour60),
                             reinterpret_cast<void **>(&g_renderItemOrig60),
                             pl::memory::HookPriority::High) == 0 &&
            g_renderItemOrig60 != nullptr;
    } else {
        firstPersonHooked =
            pl::memory::hook(reinterpret_cast<void *>(firstPersonTarget),
                             reinterpret_cast<void *>(renderFirstPersonDetour),
                             reinterpret_cast<void **>(&g_renderFirstPersonOrig),
                             pl::memory::HookPriority::High) == 0 &&
            g_renderFirstPersonOrig != nullptr;
        handHooked =
            pl::memory::hook(reinterpret_cast<void *>(handTarget),
                             reinterpret_cast<void *>(renderHandDetour),
                             reinterpret_cast<void **>(&g_renderHandOrig),
                             pl::memory::HookPriority::High) == 0 &&
            g_renderHandOrig != nullptr;
        itemHooked =
            pl::memory::hook(reinterpret_cast<void *>(itemTarget),
                             reinterpret_cast<void *>(renderItemDetour),
                             reinterpret_cast<void **>(&g_renderItemOrig),
                             pl::memory::HookPriority::High) == 0 &&
            g_renderItemOrig != nullptr;
    }
    if (!handHooked || !itemHooked || !firstPersonHooked) {
        LOGE("Failed to install View Model hooks (%s: hand=%d item=%d firstPerson=%d)",
             profile60 ? "1.26.60" : "1.21.80", handHooked ? 1 : 0, itemHooked ? 1 : 0,
             firstPersonHooked ? 1 : 0);
        return false;
    }

    LOGI("View Model hooks ready (%s: firstPerson=0x%" PRIxPTR ", hand=0x%" PRIxPTR
         ", item=0x%" PRIxPTR ")",
         profile60 ? "1.26.60" : "1.21.80", firstPersonTarget, handTarget, itemTarget);
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ViewModelMod_nativeInit(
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
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ViewModelMod_nativeSetEnabled(
    JNIEnv *, jclass, jboolean enabled) {
    g_enabled.store(enabled == JNI_TRUE &&
                        g_initialized.load(std::memory_order_acquire),
                    std::memory_order_release);
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ViewModelMod_nativeIsInitialized(
    JNIEnv *, jclass) {
    return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ViewModelMod_nativeSetParams(
    JNIEnv *, jclass,
    jfloat posX, jfloat posY, jfloat posZ,
    jfloat rotPitch, jfloat rotYaw, jfloat rotRoll,
    jfloat handScale, jfloat itemScale) {
    g_posX.store(clampFloat(posX, 0.0f, -1.0f, 1.0f), std::memory_order_relaxed);
    g_posY.store(clampFloat(posY, 0.0f, -1.0f, 1.0f), std::memory_order_relaxed);
    g_posZ.store(clampFloat(posZ, 0.0f, -1.0f, 1.0f), std::memory_order_relaxed);
    g_rotPitch.store(clampFloat(rotPitch, 0.0f, -90.0f, 90.0f), std::memory_order_relaxed);
    g_rotYaw.store(clampFloat(rotYaw, 0.0f, -90.0f, 90.0f), std::memory_order_relaxed);
    g_rotRoll.store(clampFloat(rotRoll, 0.0f, -90.0f, 90.0f), std::memory_order_relaxed);
    g_handScale.store(clampFloat(handScale, 1.0f, 0.25f, 2.0f), std::memory_order_relaxed);
    g_itemScale.store(clampFloat(itemScale, 1.0f, 0.25f, 2.0f), std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ViewModelMod_nativeResetParams(
    JNIEnv *, jclass) {
    g_posX.store(0.0f, std::memory_order_relaxed);
    g_posY.store(0.0f, std::memory_order_relaxed);
    g_posZ.store(0.0f, std::memory_order_relaxed);
    g_rotPitch.store(0.0f, std::memory_order_relaxed);
    g_rotYaw.store(0.0f, std::memory_order_relaxed);
    g_rotRoll.store(0.0f, std::memory_order_relaxed);
    g_handScale.store(1.0f, std::memory_order_relaxed);
    g_itemScale.store(1.0f, std::memory_order_relaxed);
}

}  // extern "C"
