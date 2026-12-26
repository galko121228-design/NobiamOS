// Friends highlight hook (Minecraft Bedrock 1.21.80, libminecraftpe.so).
//
// Standalone module: highlights the players on the friends list on a Java
// overlay above the game surface (green frame, nickname, FRIEND badge). It does
// not depend on the ESP module and does not touch anything ESP draws.
//
//   * Own hook on HudNameTagRenderer::render (vtable slot 17 of
//     "15NameTagRenderer", RVA 0x5e0c8f0; chained with the nametag icon and
//     ESP hooks by the preloader). After the original call the hook reads the
//     tag rectangle the game itself projected into the 6th argument and the
//     actor from ctx+0x10 (FUN_074a4350(ctx) == *(ctx + 0x10)).
//   * Only remote players are considered: the Itanium RTTI type name must be
//     exactly "6Player" (own actor is "11LocalPlayer", mobs are other types).
//   * Nickname: the tag renderer reads the raw nickname through [actor+0xf0]
//     (char*; the render code at 0x5e0ca1c dereferences it the same way before
//     building the display text). That C string is copied with
//     process_vm_readv so an unmapped pointer can never crash the render
//     thread. As a fallback the formatted string at renderer+0x10 is read the
//     same way ESP does. A player is published when either candidate matches a
//     friends key.
//   * Keys are normalized like FriendNames.key on Java side: '§' formatting
//     codes dropped, whitespace collapsed, trimmed, ASCII lowercased.
//
// Safety: the hook is installed at most once per process, only after the
// render slot was resolved and byte-verified on the 1.21.80 profile; otherwise
// init fails closed. The detour only reads memory, never calls a game function
// and never modifies game data. Entries go stale after kStaleMs (game stopped
// rendering the tag: behind the camera, world unload).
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
#include <cmath>
#include <cinttypes>
#include <cstdint>
#include <cstring>
#include <ctime>
#include <mutex>
#include <string>
#include <string_view>
#include <vector>

#include "pl/memory/Hook.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "LeviFriends"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr std::string_view kModule = "libminecraftpe.so";

// Itanium RTTI name of the tag renderer, including its length prefix.
constexpr std::string_view kRendererTypeName = "15NameTagRenderer";
constexpr size_t kRenderVtableSlot = 17;

// HudNameTagRenderer::render prologue + body pattern (verified byte-for-byte
// on 1.21.80; shared with the nametag icon and ESP modules).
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
// Actor field read by render() at 0x5e0ca1c: pointer to the raw nickname chars.
constexpr size_t kActorNamePtrOffset = 0xf0;
// Formatted name string inside the renderer (fallback source).
constexpr size_t kNameOffset = 0x10;
constexpr size_t kMaxNameBytes = 47;  // + NUL fits a 48-byte buffer

// Remote players are exactly "6Player"; our own actor is "11LocalPlayer".
constexpr std::string_view kPlayerTypeName = "6Player";
constexpr size_t kMaxTypeNameBytes = 63;

constexpr uint64_t kStaleMs = 250;  // hide entries the game stopped updating
constexpr size_t kMaxEntries = 24;
constexpr size_t kNameStride = 48;

struct FriendEntry {
    uintptr_t actor = 0;
    float left = 0.0f;
    float right = 0.0f;
    float top = 0.0f;
    float bottom = 0.0f;
    char name[kNameStride] = {};
    uint64_t updatedAtMs = 0;
    bool valid = false;
};

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};

using RenderFn = void (*)(void *, void *, void *, void *, void *, void *);
RenderFn g_renderOrig = nullptr;

std::mutex g_snapshotMutex;  // writer: render thread, reader: UI thread
FriendEntry g_entries[kMaxEntries];

std::mutex g_friendsMutex;   // writer: JNI thread, reader: render thread
std::vector<std::string> g_friendKeys;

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

/** Only remote players: exactly "6Player". Own actor and mobs are rejected. */
bool isRemotePlayer(uintptr_t actor) {
    char typeName[kMaxTypeNameBytes + 1];
    if (!readTypeName(actor, typeName, sizeof(typeName))) {
        return false;
    }
    return std::strcmp(typeName, kPlayerTypeName.data()) == 0;
}

/**
 * Normalizes a nickname for comparison: drops '§' formatting codes (both the
 * UTF-8 form C2 A7 and a lone A7), control characters and whitespace runs,
 * trims the edges and lowercases ASCII. Mirrors FriendNames.key on Java side.
 */
std::string normalizeKey(std::string_view raw) {
    std::string out;
    out.reserve(raw.size());
    bool pendingSpace = false;
    for (size_t i = 0; i < raw.size();) {
        const unsigned char c = static_cast<unsigned char>(raw[i]);
        // '§' formatting code: skip the marker and the following character.
        if (c == 0xC2 && i + 1 < raw.size() &&
            static_cast<unsigned char>(raw[i + 1]) == 0xA7) {
            i += 2;
            if (i < raw.size()) {
                const unsigned char lead = static_cast<unsigned char>(raw[i]);
                size_t step = 1;
                if ((lead & 0xE0) == 0xC0) step = 2;
                else if ((lead & 0xF0) == 0xE0) step = 3;
                else if ((lead & 0xF8) == 0xF0) step = 4;
                i += step;
            }
            continue;
        }
        if (c == 0xA7) {
            ++i;
            if (i < raw.size()) ++i;
            continue;
        }
        if (c < 0x20 || c == 0x7f) {
            ++i;
            continue;
        }
        if (c == ' ') {
            pendingSpace = !out.empty();
            ++i;
            continue;
        }
        if (pendingSpace) {
            out.push_back(' ');
            pendingSpace = false;
        }
        out.push_back(c >= 'A' && c <= 'Z' ? static_cast<char>(c - 'A' + 'a')
                                            : static_cast<char>(c));
        ++i;
    }
    return out;
}

bool isFriend(std::string_view candidate) {
    std::string key = normalizeKey(candidate);
    if (key.empty()) {
        return false;
    }
    std::lock_guard<std::mutex> lock(g_friendsMutex);
    for (const std::string &friendKey : g_friendKeys) {
        if (friendKey == key) {
            return true;
        }
    }
    return false;
}

/**
 * Reads the raw nickname pointer at actor+0xf0 as a bounded C string through
 * process_vm_readv (unmapped memory is reported as an error instead of
 * crashing the render thread). Rejects control characters.
 */
bool readActorName(uintptr_t actor, char *out, size_t outSize) {
    uintptr_t ptr = 0;
    if (!readValue(actor + kActorNamePtrOffset, &ptr) || ptr < 0x10000 ||
        out == nullptr || outSize < 2) {
        return false;
    }
    const size_t want = std::min<size_t>(outSize - 1, 47);
    const uintptr_t page = static_cast<uintptr_t>(sysconf(_SC_PAGESIZE));
    if (page == 0) {
        return false;
    }
    const size_t first = std::min<size_t>(want, page - ptr % page);
    iovec local{out, want};
    iovec remote[2] = {
        {reinterpret_cast<void *>(ptr), first},
        {reinterpret_cast<void *>(ptr + first), want - first}};
    const ssize_t got =
        process_vm_readv(getpid(), &local, 1, remote, first < want ? 2 : 1, 0);
    if (got <= 0) {
        return false;
    }
    const size_t limit = std::min<size_t>(static_cast<size_t>(got), want);
    size_t length = 0;
    while (length < limit && out[length] != '\0') {
        ++length;
    }
    if (length == 0) {
        return false;
    }
    for (size_t i = 0; i < length; ++i) {
        const unsigned char c = static_cast<unsigned char>(out[i]);
        if (c < 0x20 || c == 0x7f) {
            return false;
        }
    }
    out[length] = '\0';
    return true;
}

/** Copies the formatted name string at renderer+0x10 (same reader as ESP). */
bool readRendererName(uintptr_t renderer, char *out, uint32_t *outLen) {
    uint8_t first = 0;
    if (!readValue(renderer + kNameOffset, &first)) {
        return false;
    }
    const char *data = nullptr;
    size_t length = 0;
    if ((first & 1) != 0) {
        size_t longSize = 0;
        if (!readValue(renderer + kNameOffset + 0x8, &longSize)) {
            return false;
        }
        uintptr_t dataPtr = 0;
        if (!readValue(renderer + kNameOffset + 0x10, &dataPtr) || dataPtr == 0) {
            return false;
        }
        if (longSize == 0 || longSize > kMaxNameBytes) {
            return false;
        }
        data = reinterpret_cast<const char *>(dataPtr);
        length = longSize;
    } else {
        data = reinterpret_cast<const char *>(renderer + kNameOffset + 1);
        length = static_cast<size_t>(first >> 1);
    }
    if (data == nullptr || length == 0) {
        return false;
    }
    length = std::min<size_t>(length, kMaxNameBytes);
    std::memcpy(out, data, length);
    out[length] = '\0';
    if (outLen != nullptr) {
        *outLen = static_cast<uint32_t>(length);
    }
    return true;
}

void publish(uintptr_t actor, const float *rect, const char *name, uint64_t now) {
    std::unique_lock<std::mutex> lock(g_snapshotMutex, std::try_to_lock);
    if (!lock.owns_lock()) {
        return;  // the UI thread is reading right now; keep the previous frame
    }

    FriendEntry *slot = nullptr;
    FriendEntry *oldest = &g_entries[0];
    for (FriendEntry &candidate : g_entries) {
        if (candidate.valid && candidate.actor == actor) {
            slot = &candidate;
            break;
        }
    }
    if (slot == nullptr) {
        for (FriendEntry &candidate : g_entries) {
            if (!candidate.valid) {
                slot = &candidate;
                break;
            }
        }
    }
    if (slot == nullptr) {
        for (FriendEntry &candidate : g_entries) {
            if (oldest == nullptr || !oldest->valid ||
                candidate.updatedAtMs < oldest->updatedAtMs) {
                oldest = &candidate;
            }
        }
        slot = oldest;  // all slots busy: drop the least recently updated entry
    }

    if (slot->actor != actor) {
        *slot = FriendEntry{};
        slot->actor = actor;
    }
    if (name != nullptr) {
        std::memset(slot->name, 0, kNameStride);
        std::memcpy(slot->name, name, strnlen(name, kNameStride - 1));
    }
    slot->left = rect[0];
    slot->right = rect[1];
    slot->top = rect[2];
    slot->bottom = rect[3];
    slot->updatedAtMs = now;
    slot->valid = true;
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

    char actorName[kNameStride] = {};
    char rendererName[kNameStride] = {};
    uint32_t rendererNameLen = 0;
    const bool hasActorName = readActorName(actor, actorName, sizeof(actorName));
    const bool hasRendererName =
        readRendererName(reinterpret_cast<uintptr_t>(self), rendererName, &rendererNameLen);
    if (!hasActorName && !hasRendererName) {
        return;
    }
    const bool friendMatch = (hasActorName && isFriend(actorName)) ||
                             (hasRendererName && isFriend(rendererName));
    if (!friendMatch) {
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

    publish(actor, rect, hasActorName ? actorName : rendererName, nowMs());
}

bool installHook() {
    const uintptr_t render = pl::memory::resolveVtableFunction(
        kRendererTypeName, kRenderVtableSlot, kModule);
    if (render == 0 || !isExecutable(reinterpret_cast<const void *>(render)) ||
        !matchesEntry(render, kRenderEntry, sizeof(kRenderEntry)) ||
        !matchesEntry(render + kRenderBodyPatternOffset, kRenderBodyPattern,
                      sizeof(kRenderBodyPattern))) {
        LOGE("HudNameTagRenderer::render was not found or did not match the 1.21.80 "
             "profile (slot %zu at 0x%" PRIxPTR ")",
             kRenderVtableSlot, render);
        return false;
    }

    // The first actual hook call is not retryable: if it half-succeeds, a second
    // attempt would stack a detour on an already patched prologue.
    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                    std::memory_order_acq_rel)) {
        LOGE("Friends hook installation was already attempted and did not complete");
        return false;
    }

    if (pl::memory::hook(reinterpret_cast<void *>(render),
                         reinterpret_cast<void *>(renderDetour),
                         reinterpret_cast<void **>(&g_renderOrig),
                         pl::memory::HookPriority::High) != 0 ||
        g_renderOrig == nullptr) {
        LOGE("Failed to install HudNameTagRenderer::render hook at 0x%" PRIxPTR, render);
        return false;
    }

    LOGI("Friends ready (render 0x%" PRIxPTR ")", render);
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FriendsMod_nativeInit(JNIEnv *, jclass) {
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
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FriendsMod_nativeSetEnabled(
    JNIEnv *, jclass, jboolean enabled) {
    g_enabled.store(enabled == JNI_TRUE && g_initialized.load(std::memory_order_acquire),
                    std::memory_order_relaxed);
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FriendsMod_nativeIsInitialized(
    JNIEnv *, jclass) {
    return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FriendsMod_nativeSetFriends(
    JNIEnv *env, jclass, jobjectArray names) {
    std::vector<std::string> keys;
    if (env != nullptr && names != nullptr) {
        const jsize count = env->GetArrayLength(names);
        keys.reserve(static_cast<size_t>(std::max<jsize>(count, 0)));
        for (jsize i = 0; i < count; ++i) {
            auto value = static_cast<jstring>(env->GetObjectArrayElement(names, i));
            if (value == nullptr) {
                continue;
            }
            const char *chars = env->GetStringUTFChars(value, nullptr);
            if (chars != nullptr) {
                std::string key = normalizeKey(chars);
                env->ReleaseStringUTFChars(value, chars);
                if (!key.empty()) {
                    keys.push_back(std::move(key));
                }
            }
            env->DeleteLocalRef(value);
        }
    }
    {
        std::lock_guard<std::mutex> lock(g_friendsMutex);
        g_friendKeys.swap(keys);
    }
    LOGI("friends list updated");
}

/**
 * Copies the fresh friend entries into the Java arrays: rects gets count * 4
 * floats (left, right, top, bottom in HUD pixels) and names gets count * 48
 * bytes of NUL-terminated UTF-8. Returns the entry count; 0 while the module
 * is off or no friend is on screen.
 */
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FriendsMod_nativeFillFriends(
    JNIEnv *env, jclass, jfloatArray rects, jbyteArray names) {
    if (env == nullptr || !g_enabled.load(std::memory_order_acquire)) {
        return 0;
    }
    if (rects == nullptr || names == nullptr) {
        return 0;
    }
    const jsize rectsCapacity = env->GetArrayLength(rects) / 4;
    const jsize namesCapacity = env->GetArrayLength(names) / static_cast<jsize>(kNameStride);
    const jsize capacity = std::min(rectsCapacity, namesCapacity);
    if (capacity <= 0) {
        return 0;
    }

    const uint64_t now = nowMs();
    float rectOut[kMaxEntries * 4];
    char nameOut[kMaxEntries * kNameStride];
    jsize count = 0;

    {
        std::lock_guard<std::mutex> lock(g_snapshotMutex);
        for (const FriendEntry &entry : g_entries) {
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
            std::memcpy(nameOut + count * kNameStride, entry.name, kNameStride);
            ++count;
        }
    }

    if (count == 0) {
        return 0;
    }
    env->SetFloatArrayRegion(rects, 0, count * 4, rectOut);
    env->SetByteArrayRegion(names, 0, count * static_cast<jsize>(kNameStride),
                            reinterpret_cast<const jbyte *>(nameOut));
    return count;
}

}  // extern "C"
