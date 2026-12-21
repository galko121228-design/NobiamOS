// Tab List for the in-game HUD.
//
// The module hooks PlayerListPacket_handler (0x068197a0 on Minecraft 1.21.80)
// and mirrors the players the server publishes in PlayerListPacket add/remove
// entries into a small snapshot. The Java overlay draws that snapshot as a
// draggable panel; the game itself has no tab-list UI to reuse.
//
// Packet layout (verified by decompiling the 1.21.80 handler):
//   packet+0x30 / packet+0x38  vector begin / end of entries, stride 0x240
//   packet+0x48                0 = ADD (upsert entries), 1 = REMOVE (by UUID)
//   entry+0x08                 16-byte UUID
//   entry+0x18                 player name, libc++ std::string (24 bytes)
//   entry+0x68                 SerializedSkin (inline, 0x1d8 bytes):
//     skin+0x7c / skin+0x80    skin image width / height
//     skin+0x90                pointer to the PNG image bytes
//     skin+0xa0                PNG image byte count
//
// Safety:
//   * the hook is installed at most once per process and only after the pack19
//     body pattern (32 exact bytes at function+0x10) was found in the game
//     library and the function prologue at pattern-0x10 matched byte-for-byte;
//     otherwise TabListMod.init() fails closed;
//   * the offsets and signature above were verified on Minecraft 1.21.80
//     (libminecraftpe.so); the Java wrapper refuses to install anywhere else;
//   * no game function is called from JNI and the hook only reads memory; a
//     failed hook install is never retried on top of a patched prologue;
//   * the hook only publishes a copy of the names under a short mutex; the UI
//     thread copies cached bytes and never touches game memory.
#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cinttypes>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <span>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "pl/memory/Hook.hpp"
#include "pl/memory/Signature.hpp"

#define LOG_TAG "LeviTabList"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr std::string_view kModule = "libminecraftpe.so";

// PlayerListPacket_handler prologue: stp x29, x30, [sp, #-0x60]!;
// stp x28, x27, [sp, #0x10]; mov x29, sp; stp x26, x25, [sp, #0x20].
constexpr uint8_t kHandlerEntry[] = {
    0xfd, 0x7b, 0xba, 0xa9, 0xfc, 0x6f, 0x01, 0xa9,
    0xfd, 0x03, 0x00, 0x91, 0xfa, 0x67, 0x02, 0xa9};

// Pack19 H-11 pattern: 32 exact bytes at function+0x10. Verified unique in the
// 1.21.80 libminecraftpe.so.
constexpr uint8_t kHandlerBodyPattern[] = {
    0xf8, 0x5f, 0x03, 0xa9, 0xf6, 0x57, 0x04, 0xa9, 0xf4, 0x4f, 0x05, 0xa9,
    0xff, 0x83, 0x0b, 0xd1, 0x53, 0xd0, 0x3b, 0xd5, 0x68, 0x16, 0x40, 0xf9,
    0xa8, 0x03, 0x1f, 0xf8, 0x08, 0xcc, 0x40, 0xf9};
constexpr char kHandlerBodySignature[] =
    "f8 5f 03 a9 f6 57 04 a9 f4 4f 05 a9 ff 83 0b d1 "
    "53 d0 3b d5 68 16 40 f9 a8 03 1f f8 08 cc 40 f9";
constexpr size_t kHandlerBodyPatternOffset = 0x10;

constexpr size_t kPacketEntriesBegin = 0x30;
constexpr size_t kPacketEntriesEnd = 0x38;
constexpr size_t kPacketTypeOffset = 0x48;
constexpr uint8_t kPacketTypeAdd = 0;
constexpr uint8_t kPacketTypeRemove = 1;
constexpr size_t kEntryStride = 0x240;
constexpr size_t kEntryUuidOffset = 0x08;
constexpr size_t kEntryNameOffset = 0x18;
constexpr size_t kEntrySkinOffset = 0x68;
constexpr size_t kSkinImageWidthOffset = 0x7c;
constexpr size_t kSkinImageHeightOffset = 0x80;
constexpr size_t kSkinImageDataOffset = 0x90;
constexpr size_t kSkinImageLengthOffset = 0xa0;
constexpr uint32_t kMinSkinDimension = 16;
constexpr uint32_t kMaxSkinDimension = 512;
constexpr size_t kMaxSkinBytes = 65536;
constexpr size_t kMaxTotalSkinBytes = 2 * 1024 * 1024;
constexpr uint8_t kPngSignature[8] = {
    0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
constexpr size_t kUuidBytes = 16;

constexpr size_t kMaxPlayers = 128;
constexpr size_t kNameBytes = 24;
constexpr size_t kMaxPacketEntries = 256;
constexpr size_t kMaxRawNameLength = 64;

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};

using HandlerFn = void (*)(void *, void *, void *);
HandlerFn g_handlerOrig = nullptr;

std::mutex g_snapshotMutex;
struct PlayerRecord {
    uint8_t uuid[kUuidBytes]{};
    char name[kNameBytes]{};
    uint8_t nameLength = 0;
    std::vector<uint8_t> skin;
    uint32_t skinStamp = 0;
};
struct Snapshot {
    PlayerRecord players[kMaxPlayers];
    uint32_t count = 0;
    size_t skinBytesTotal = 0;
};
Snapshot g_snapshot{};
bool g_haveSnapshot = false;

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

// Returns the length of the longest valid UTF-8 prefix of `bytes` (incomplete or
// malformed trailing sequences are dropped).
size_t completeUtf8Prefix(const char *bytes, size_t size) {
    size_t index = 0;
    while (index < size) {
        const uint8_t lead = static_cast<uint8_t>(bytes[index]);
        size_t needed = 0;
        if (lead < 0x80) {
            needed = 1;
        } else if ((lead & 0xE0) == 0xC0) {
            needed = 2;
        } else if ((lead & 0xF0) == 0xE0) {
            needed = 3;
        } else if ((lead & 0xF8) == 0xF0) {
            needed = 4;
        } else {
            return index;
        }
        if (index + needed > size) {
            return index;
        }
        for (size_t offset = 1; offset < needed; ++offset) {
            if ((static_cast<uint8_t>(bytes[index + offset]) & 0xC0) != 0x80) {
                return index;
            }
        }
        index += needed;
    }
    return size;
}

// Reads the libc++ std::string at `stringAddress`:
//   short: (byte0 & 1) == 0 -> length = byte0 >> 1, data at +1 (max 22 bytes)
//   long:  (byte0 & 1) == 1 -> data pointer at +0, size at +8
bool readPlayerName(uintptr_t stringAddress, char *out, uint8_t *outLength) {
    if (stringAddress == 0 || out == nullptr || outLength == nullptr) {
        return false;
    }
    uint8_t header[24];
    std::memcpy(header, reinterpret_cast<const void *>(stringAddress), sizeof(header));
    uintptr_t dataAddress = 0;
    size_t length = 0;
    if ((header[0] & 1) == 0) {
        length = static_cast<size_t>(header[0] >> 1);
        dataAddress = stringAddress + 1;
    } else {
        std::memcpy(&dataAddress, header, sizeof(dataAddress));
        std::memcpy(&length, header + 8, sizeof(length));
    }
    if (dataAddress == 0 || length == 0 || length > kMaxRawNameLength) {
        return false;
    }

    char raw[kMaxRawNameLength];
    std::memcpy(raw, reinterpret_cast<const void *>(dataAddress), length);
    // Strip control characters so the name is safe to render and cannot inject a
    // NUL terminator into the fixed-size JNI slot.
    for (size_t i = 0; i < length; ++i) {
        const uint8_t value = static_cast<uint8_t>(raw[i]);
        if (value < 0x20 || value == 0x7F) {
            raw[i] = '?';
        }
    }
    const size_t usable = completeUtf8Prefix(raw, std::min(length, kNameBytes));
    if (usable == 0) {
        return false;
    }

    std::memset(out, 0, kNameBytes);
    std::memcpy(out, raw, usable);
    *outLength = static_cast<uint8_t>(usable);
    return true;
}

uint32_t hashSkin(const uint8_t *data, size_t length, uint32_t width, uint32_t height) {
    uint32_t hash = 2166136261u;
    auto mix = [&hash](uint8_t value) {
        hash ^= value;
        hash *= 16777619u;
    };
    for (int shift = 0; shift < 32; shift += 8) {
        mix(static_cast<uint8_t>(width >> shift));
    }
    for (int shift = 0; shift < 32; shift += 8) {
        mix(static_cast<uint8_t>(height >> shift));
    }
    for (size_t i = 0; i < length; ++i) {
        mix(data[i]);
    }
    return hash == 0 ? 1u : hash;
}

// Reads the SerializedSkin at entry+0x68. Only PNG images inside the verified
// 1.21.80 limits are accepted; anything else leaves the player without a skin
// and the overlay falls back to its procedural face.
bool readSkin(uintptr_t entry, const uint8_t **data, size_t *length, uint32_t *width,
              uint32_t *height) {
    const uintptr_t skin = entry + kEntrySkinOffset;
    uint32_t imageWidth = 0;
    uint32_t imageHeight = 0;
    uintptr_t dataAddress = 0;
    size_t dataLength = 0;
    std::memcpy(&imageWidth, reinterpret_cast<const void *>(skin + kSkinImageWidthOffset),
                sizeof(imageWidth));
    std::memcpy(&imageHeight, reinterpret_cast<const void *>(skin + kSkinImageHeightOffset),
                sizeof(imageHeight));
    std::memcpy(&dataAddress, reinterpret_cast<const void *>(skin + kSkinImageDataOffset),
                sizeof(dataAddress));
    std::memcpy(&dataLength, reinterpret_cast<const void *>(skin + kSkinImageLengthOffset),
                sizeof(dataLength));
    if (imageWidth < kMinSkinDimension || imageHeight < kMinSkinDimension ||
        imageWidth > kMaxSkinDimension || imageHeight > kMaxSkinDimension ||
        (imageWidth % 8) != 0 || (imageHeight % 8) != 0) {
        return false;
    }
    if (dataAddress == 0 || dataLength < sizeof(kPngSignature) ||
        dataLength > kMaxSkinBytes) {
        return false;
    }
    uint8_t signature[sizeof(kPngSignature)];
    std::memcpy(signature, reinterpret_cast<const void *>(dataAddress), sizeof(signature));
    if (std::memcmp(signature, kPngSignature, sizeof(signature)) != 0) {
        return false;
    }
    *data = reinterpret_cast<const uint8_t *>(dataAddress);
    *length = dataLength;
    *width = imageWidth;
    *height = imageHeight;
    return true;
}

void setSkinLocked(PlayerRecord &record, const uint8_t *data, size_t length, uint32_t width,
                   uint32_t height) {
    const size_t oldLength = record.skin.size();
    const bool valid = data != nullptr && length > 0 && length <= kMaxSkinBytes &&
                       g_snapshot.skinBytesTotal - oldLength + length <= kMaxTotalSkinBytes;
    if (!valid) {
        g_snapshot.skinBytesTotal -= oldLength;
        record.skin.clear();
        record.skinStamp = 0;
        return;
    }
    try {
        record.skin.resize(length);
        std::memcpy(record.skin.data(), data, length);
    } catch (...) {
        g_snapshot.skinBytesTotal -= oldLength;
        record.skin.clear();
        record.skinStamp = 0;
        return;
    }
    g_snapshot.skinBytesTotal = g_snapshot.skinBytesTotal - oldLength + length;
    record.skinStamp = hashSkin(record.skin.data(), length, width, height);
}

void upsertLocked(const uint8_t *uuid, const char *name, uint8_t nameLength,
                  const uint8_t *skinData, size_t skinLength, uint32_t skinWidth,
                  uint32_t skinHeight) {
    for (uint32_t i = 0; i < g_snapshot.count; ++i) {
        PlayerRecord &record = g_snapshot.players[i];
        if (std::memcmp(record.uuid, uuid, kUuidBytes) == 0) {
            std::memset(record.name, 0, sizeof(record.name));
            std::memcpy(record.name, name, nameLength);
            record.nameLength = nameLength;
            setSkinLocked(record, skinData, skinLength, skinWidth, skinHeight);
            return;
        }
    }
    if (g_snapshot.count >= kMaxPlayers) {
        return;
    }
    PlayerRecord &record = g_snapshot.players[g_snapshot.count++];
    std::memcpy(record.uuid, uuid, kUuidBytes);
    std::memset(record.name, 0, sizeof(record.name));
    std::memcpy(record.name, name, nameLength);
    record.nameLength = nameLength;
    setSkinLocked(record, skinData, skinLength, skinWidth, skinHeight);
}

void removeByUuidLocked(const uint8_t *uuid) {
    for (uint32_t i = 0; i < g_snapshot.count; ++i) {
        if (std::memcmp(g_snapshot.players[i].uuid, uuid, kUuidBytes) != 0) {
            continue;
        }
        g_snapshot.skinBytesTotal -= g_snapshot.players[i].skin.size();
        for (uint32_t j = i; j + 1 < g_snapshot.count; ++j) {
            g_snapshot.players[j] = std::move(g_snapshot.players[j + 1]);
        }
        --g_snapshot.count;
        g_snapshot.players[g_snapshot.count] = PlayerRecord{};
        return;
    }
}

void capturePacket(uintptr_t packet) {
    if (packet == 0) {
        return;
    }
    const uint8_t type = *reinterpret_cast<const uint8_t *>(packet + kPacketTypeOffset);
    if (type != kPacketTypeAdd && type != kPacketTypeRemove) {
        return;
    }
    uintptr_t begin = 0;
    uintptr_t end = 0;
    std::memcpy(&begin, reinterpret_cast<const void *>(packet + kPacketEntriesBegin),
                sizeof(begin));
    std::memcpy(&end, reinterpret_cast<const void *>(packet + kPacketEntriesEnd),
                sizeof(end));
    if (end <= begin) {
        return;
    }
    const uintptr_t bytes = end - begin;
    if (bytes % kEntryStride != 0) {
        return;
    }
    const size_t entryCount = bytes / kEntryStride;
    if (entryCount == 0 || entryCount > kMaxPacketEntries) {
        return;
    }

    std::unique_lock<std::mutex> lock(g_snapshotMutex, std::try_to_lock);
    if (!lock.owns_lock()) {
        // Never stall the game's packet thread if the UI thread is copying a snapshot.
        return;
    }
    for (size_t i = 0; i < entryCount; ++i) {
        const uintptr_t entry = begin + i * kEntryStride;
        uint8_t uuid[kUuidBytes];
        std::memcpy(uuid, reinterpret_cast<const void *>(entry + kEntryUuidOffset),
                    kUuidBytes);
        if (type == kPacketTypeRemove) {
            removeByUuidLocked(uuid);
            continue;
        }
        char name[kNameBytes];
        uint8_t nameLength = 0;
        if (!readPlayerName(entry + kEntryNameOffset, name, &nameLength)) {
            continue;
        }
        const uint8_t *skinData = nullptr;
        size_t skinLength = 0;
        uint32_t skinWidth = 0;
        uint32_t skinHeight = 0;
        if (!readSkin(entry, &skinData, &skinLength, &skinWidth, &skinHeight)) {
            skinData = nullptr;
            skinLength = 0;
            skinWidth = 0;
            skinHeight = 0;
        }
        upsertLocked(uuid, name, nameLength, skinData, skinLength, skinWidth, skinHeight);
    }
    g_haveSnapshot = true;
}

void handlerDetour(void *self, void *arg2, void *packet) {
    if (packet != nullptr && g_initialized.load(std::memory_order_acquire)) {
        try {
            capturePacket(reinterpret_cast<uintptr_t>(packet));
        } catch (...) {
            // A missing sample is harmless: the Java panel simply keeps the previous list.
        }
    }
    if (g_handlerOrig != nullptr) {
        g_handlerOrig(self, arg2, packet);
    }
}

bool installHook() {
    const std::string signature(kHandlerBodySignature);
    const std::array<std::string, 1> signatures{signature};
    const auto found = pl::memory::resolveSignatures(
        std::span<const std::string>(signatures), kModule);
    const auto it = found.find(signature);
    const uintptr_t pattern = it == found.end() ? 0 : it->second;
    if (pattern == 0 || pattern < kHandlerBodyPatternOffset) {
        LOGE("PlayerListPacket_handler pattern was not found");
        return false;
    }
    const uintptr_t handler = pattern - kHandlerBodyPatternOffset;
    if (!isExecutable(reinterpret_cast<const void *>(handler)) ||
        !isExecutable(reinterpret_cast<const void *>(pattern))) {
        LOGE("PlayerListPacket_handler at 0x%" PRIxPTR " is not executable", handler);
        return false;
    }
    if (!matchesEntry(handler, kHandlerEntry, sizeof(kHandlerEntry)) ||
        !matchesEntry(pattern, kHandlerBodyPattern, sizeof(kHandlerBodyPattern))) {
        LOGE("PlayerListPacket_handler at 0x%" PRIxPTR " did not match the 1.21.80 profile",
             handler);
        return false;
    }

    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true,
                                                    std::memory_order_acq_rel)) {
        LOGE("tab list hook installation was already attempted and did not complete");
        return false;
    }

    if (pl::memory::hook(reinterpret_cast<void *>(handler),
                         reinterpret_cast<void *>(handlerDetour),
                         reinterpret_cast<void **>(&g_handlerOrig),
                         pl::memory::HookPriority::High) != 0 ||
        g_handlerOrig == nullptr) {
        LOGE("Failed to install PlayerListPacket_handler hook at 0x%" PRIxPTR, handler);
        return false;
    }

    LOGI("tab list ready (PlayerListPacket_handler 0x%" PRIxPTR ")", handler);
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_TabListMod_nativeInit(JNIEnv *, jclass) {
    if (g_initialized.load(std::memory_order_acquire)) {
        return JNI_TRUE;
    }
    if (g_installAttempted.load(std::memory_order_acquire)) {
        // Never hook twice on top of a patched prologue.
        return JNI_FALSE;
    }
    if (!installHook()) {
        return JNI_FALSE;
    }
    g_initialized.store(true, std::memory_order_release);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_TabListMod_nativeSetEnabled(
    JNIEnv *, jclass, jboolean enabled) {
    g_enabled.store(enabled == JNI_TRUE && g_initialized.load(std::memory_order_acquire),
                    std::memory_order_relaxed);
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_TabListMod_nativeIsInitialized(
    JNIEnv *, jclass) {
    return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

// Forgets every cached player (called when the game leaves the world).
JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_TabListMod_nativeClear(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(g_snapshotMutex);
    for (uint32_t i = 0; i < g_snapshot.count; ++i) {
        g_snapshot.players[i] = PlayerRecord{};
    }
    g_snapshot.count = 0;
    g_snapshot.skinBytesTotal = 0;
    g_haveSnapshot = false;
}

// Returns a non-zero fingerprint of the player's cached PNG skin (the value
// changes whenever the skin changes), or 0 when that player has no usable skin.
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_TabListMod_nativeSkinStamp(
    JNIEnv *, jclass, jint index) {
    if (index < 0) {
        return 0;
    }
    std::lock_guard<std::mutex> lock(g_snapshotMutex);
    if (!g_initialized.load(std::memory_order_relaxed) ||
        static_cast<uint32_t>(index) >= g_snapshot.count) {
        return 0;
    }
    return static_cast<jint>(g_snapshot.players[index].skinStamp);
}

// Copies the cached PNG skin of the player at `index` into `out`.
// Returns the PNG byte count, or -1 when the index/skin is unavailable.
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_TabListMod_nativeFillSkin(
    JNIEnv *env, jclass, jint index, jbyteArray out) {
    if (env == nullptr || out == nullptr || index < 0) {
        return -1;
    }
    std::lock_guard<std::mutex> lock(g_snapshotMutex);
    if (!g_initialized.load(std::memory_order_relaxed) ||
        static_cast<uint32_t>(index) >= g_snapshot.count) {
        return -1;
    }
    const PlayerRecord &record = g_snapshot.players[index];
    const size_t length = record.skin.size();
    if (length == 0 || length > kMaxSkinBytes) {
        return -1;
    }
    const jsize outLength = env->GetArrayLength(out);
    if (outLength < 0 || static_cast<size_t>(outLength) < length) {
        return -1;
    }
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(length),
                            reinterpret_cast<const jbyte *>(record.skin.data()));
    return static_cast<jint>(length);
}

// Fills `out` (length >= kMaxPlayers * kNameBytes) with NUL-padded UTF-8 player
// names in join order. Returns the number of players, or -1 while disabled /
// not initialized / no list has been received yet.
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_TabListMod_nativeFillPlayers(
    JNIEnv *env, jclass, jbyteArray out) {
    if (out == nullptr) {
        return -1;
    }
    constexpr jsize kBufferSize = static_cast<jsize>(kMaxPlayers * kNameBytes);
    if (env->GetArrayLength(out) < kBufferSize) {
        return -1;
    }

    jbyte buffer[kBufferSize];
    int count = -1;
    {
        std::lock_guard<std::mutex> lock(g_snapshotMutex);
        if (g_haveSnapshot && g_initialized.load(std::memory_order_relaxed) &&
            g_enabled.load(std::memory_order_relaxed)) {
            std::memset(buffer, 0, sizeof(buffer));
            const uint32_t players = std::min<uint32_t>(
                g_snapshot.count, static_cast<uint32_t>(kMaxPlayers));
            for (uint32_t i = 0; i < players; ++i) {
                std::memcpy(buffer + static_cast<size_t>(i) * kNameBytes,
                            g_snapshot.players[i].name, kNameBytes);
            }
            count = static_cast<int>(players);
        }
    }
    if (count >= 0) {
        env->SetByteArrayRegion(out, 0, kBufferSize, buffer);
    }
    return count;
}
}
