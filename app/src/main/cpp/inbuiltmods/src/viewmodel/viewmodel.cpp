// View Model for Minecraft Bedrock 1.21.80 (libminecraftpe.so).
//
// Moves, tilts and scales the first-person hand and held item on the local
// screen only. The game builds the first-person pose on its matrix stack; the
// hooks below modify the top matrix for the duration of the vanilla calls and
// restore the exact original bytes afterwards, so nothing about the player,
// the world or what is sent to the server changes.
//
// Verified 1.21.80 profile (fail closed on any other build):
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

bool installHooks(bool verifyV1_21_80Profile) {
    std::lock_guard<std::mutex> lock(g_initMutex);
    if (g_initialized.load(std::memory_order_acquire)) {
        return true;
    }
    if (g_installAttempted.load(std::memory_order_acquire)) {
        LOGE("View Model hook installation was already attempted and did not complete");
        return false;
    }
    if (!verifyV1_21_80Profile) {
        LOGE("View Model profile is only verified for Minecraft 1.21.80.x");
        return false;
    }

    // Anchor: LocalPlayer::handleActorEvent (pristine prologue in 1.21.80).
    const uintptr_t eventTarget = pl::memory::resolveVtableFunction(
        kLocalPlayerTypeName, kActorEventVtableSlot, kModule);
    if (eventTarget == 0 || eventTarget < kActorEventRva ||
        !isExecutable(reinterpret_cast<const void *>(eventTarget)) ||
        !matchesEntry(eventTarget, kActorEventEntry, sizeof(kActorEventEntry))) {
        LOGE("LocalPlayer::handleActorEvent slot %zu at 0x%" PRIxPTR
             " did not match the verified 1.21.80 profile",
             kActorEventVtableSlot, eventTarget);
        return false;
    }
    const uintptr_t base = eventTarget - kActorEventRva;

    const uintptr_t firstPersonTarget = base + kRenderFirstPersonRva;
    const uintptr_t handTarget = base + kRenderHandRva;
    const uintptr_t itemTarget = base + kRenderItemRva;

    if (!isExecutable(reinterpret_cast<const void *>(firstPersonTarget)) ||
        !matchesEntry(firstPersonTarget, kRenderFirstPersonEntry,
                      sizeof(kRenderFirstPersonEntry))) {
        LOGE("renderFirstPerson at RVA 0x%" PRIxPTR
             " did not match the verified 1.21.80 profile", kRenderFirstPersonRva);
        return false;
    }
    if (!isExecutable(reinterpret_cast<const void *>(handTarget)) ||
        !matchesEntry(handTarget, kRenderHandEntry, sizeof(kRenderHandEntry))) {
        LOGE("first-person hand renderer at RVA 0x%" PRIxPTR
             " did not match the verified 1.21.80 profile", kRenderHandRva);
        return false;
    }
    if (!isExecutable(reinterpret_cast<const void *>(itemTarget)) ||
        !matchesEntry(itemTarget, kRenderItemEntry, sizeof(kRenderItemEntry))) {
        LOGE("first-person item renderer at RVA 0x%" PRIxPTR
             " did not match the verified 1.21.80 profile", kRenderItemRva);
        return false;
    }

    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                    std::memory_order_acq_rel)) {
        return false;
    }

    const bool handHooked =
        pl::memory::hook(reinterpret_cast<void *>(handTarget),
                         reinterpret_cast<void *>(renderHandDetour),
                         reinterpret_cast<void **>(&g_renderHandOrig),
                         pl::memory::HookPriority::High) == 0 &&
        g_renderHandOrig != nullptr;
    const bool itemHooked =
        pl::memory::hook(reinterpret_cast<void *>(itemTarget),
                         reinterpret_cast<void *>(renderItemDetour),
                         reinterpret_cast<void **>(&g_renderItemOrig),
                         pl::memory::HookPriority::High) == 0 &&
        g_renderItemOrig != nullptr;
    const bool firstPersonHooked =
        pl::memory::hook(reinterpret_cast<void *>(firstPersonTarget),
                         reinterpret_cast<void *>(renderFirstPersonDetour),
                         reinterpret_cast<void **>(&g_renderFirstPersonOrig),
                         pl::memory::HookPriority::High) == 0 &&
        g_renderFirstPersonOrig != nullptr;
    if (!handHooked || !itemHooked || !firstPersonHooked) {
        LOGE("Failed to install View Model hooks (hand=%d item=%d firstPerson=%d)",
             handHooked ? 1 : 0, itemHooked ? 1 : 0, firstPersonHooked ? 1 : 0);
        return false;
    }

    LOGI("View Model hooks ready (firstPerson=0x%" PRIxPTR ", hand=0x%" PRIxPTR
         ", item=0x%" PRIxPTR ")",
         firstPersonTarget, handTarget, itemTarget);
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
