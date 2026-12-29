// Armor durability HUD for the in-game overlay.
//
// The module mirrors the game's own read path instead of inventing one:
//
//   HudArmorRenderer::update(self, provider, context)  (vtable slot 4)
//     provider->vtable[+0x108](provider)  -> Actor*    (the local player)
//     ActorEquipmentComponent::getItem(slot)            (0x0b0730c8, slots 0..4)
//       ItemStackBase*                                  -> damage via 0x0bae28a8 ("Damage" tag)
//       item handle at stack+0x8 -> Item*               -> max damage via vtable slot 36
//
// update() is the function that refreshes the vanilla armor bar every frame; hooking it gives a
// stable per-frame point with the player pointer already resolved by the game. We call the
// original first and only read memory afterwards, so nothing the game displays can change.
//
// Safety:
//   * the hook is installed at most once per process and only after the renderer vtable slot and
//     all three accessors (getItem, stack damage, Item::getMaxDamage) were resolved and
//     byte-verified; otherwise ArmorMod.init() fails closed;
//   * profiles for Minecraft 1.26.60 and 1.21.80 are byte-verified (RVA entry bytes on 1.26.60,
//     signature scan on 1.21.80) and tried newest first; nothing matches -> init fails closed;
//   * rendering never waits for the UI thread: a busy snapshot lock simply skips that frame;
//   * no game function is called from JNI; nativeFillStats() only copies the cached snapshot.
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
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <ctime>
#include <mutex>
#include <span>
#include <string>
#include <string_view>

#include "armor/armor_core.h"
#include "pl/memory/Hook.hpp"
#include "pl/memory/Signature.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "LeviArmor"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

using namespace armor;

constexpr std::string_view kModule = "libminecraftpe.so";

// Itanium RTTI name of the renderer, including its length prefix.
constexpr std::string_view kRendererTypeName = "16HudArmorRenderer";
constexpr size_t kUpdateVtableSlot = 4;

constexpr size_t kProviderActorSlot80 = 0x108 / sizeof(void *);  // provider->getLocalPlayer()
constexpr size_t kProviderActorSlot60 = 0xf8 / sizeof(void *);   // provider->getLocalPlayer()
// stack+0x8 holds the item handle, not the Item itself: ItemStackBase::getRawNameId does
// `ldr x8,[stack,#8]; cbz; ldr x20,[x8]` on both 1.21.80 and 1.26.60, so both reads are required.
constexpr size_t kStackItemHandleField = 0x08;

// ---- 1.26.60 profile ----
// HudArmorRenderer::update (vtable slot 4) at RVA 0x9a5662c, 48-byte prologue (frame + tpidr).
constexpr uintptr_t kUpdateRva60 = 0x9a5662c;
constexpr uint8_t kUpdateEntry60[] = {
    0xfd, 0x7b, 0xbb, 0xa9, 0xfc, 0x67, 0x01, 0xa9, 0xf8, 0x5f, 0x02, 0xa9, 0xf6, 0x57, 0x03, 0xa9,
    0xf4, 0x4f, 0x04, 0xa9, 0xfd, 0x03, 0x00, 0x91, 0xff, 0x83, 0x12, 0xd1, 0x59, 0xd0, 0x3b, 0xd5,
    0xf5, 0x03, 0x02, 0xaa, 0xf3, 0x03, 0x00, 0xaa, 0x28, 0x17, 0x40, 0xf9, 0xf4, 0x03, 0x01, 0xaa};
// 0xfd9bda0: armor-equipment accessor `ItemStackBase* f(Actor*, int slot)` used directly by the
// game (e.g. `bl 0xfd9bda0` with w1=2 at 0xcd131a0). ECS lookup of the armor component at
// actor+8 (0x101c1188) then virtual getItem(component, slot) via vtable+0x40. Slots 0..4 are
// head, chest, legs, feet, body. Whole 0x30-byte body verified.
constexpr uintptr_t kGetItemRva60 = 0xfd9bda0;
constexpr uint8_t kGetItemEntry60[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf3, 0x0b, 0x00, 0xf9, 0xfd, 0x03, 0x00, 0x91, 0x00, 0x20, 0x00, 0x91,
    0xf3, 0x03, 0x01, 0x2a, 0xf5, 0x94, 0x10, 0x94, 0x08, 0x00, 0x40, 0xf9, 0xe1, 0x03, 0x13, 0x2a,
    0x02, 0x21, 0x40, 0xf9, 0xf3, 0x0b, 0x40, 0xf9, 0xfd, 0x7b, 0xc2, 0xa8, 0x40, 0x00, 0x1f, 0xd6};
// ItemStackBase::getDamageValue at RVA 0x11a1a120 (`ldrh w0,[x0,#0x20]; ret`) - BedrockTools
// signature ItemStackBaseGetDamageValue. Damage is a plain uint16 field on 1.26.60; whole body.
constexpr uintptr_t kGetStackDamageRva60 = 0x11a1a120;
constexpr uint8_t kGetStackDamageEntry60[] = {0x00, 0x40, 0x40, 0x79,
                                              0xc0, 0x03, 0x5f, 0xd6};
// Item::getMaxDamage moved from slot 36 to slot 37 (`4Item` primary vtable, offset 0x128):
// 0x1079eaec = `ldrh w0,[x0,#0x110]; ret`, same body as on 1.21.80. Whole 8-byte body.
constexpr size_t kItemMaxDamageSlot60 = 37;
constexpr uint8_t kItemMaxDamageEntry60[] = {0x00, 0x20, 0x42, 0x79,
                                             0xc0, 0x03, 0x5f, 0xd6};

// ---- 1.21.80 profile ----
// Item damage is not virtual on 1.21.80. The game's own durability queries (Molang
// `query.remaining_durability`) subtract the result of 0x0bae28a8(stack) from the durability
// component's max damage, so the HUD calls that same getter. It guards the item handle and the
// user-data tag internally and returns 0 when the stack carries no "Damage" tag (full durability).
// The 36-byte prologue below occurs exactly once in the 1.21.80 libminecraftpe.so.
constexpr char kGetStackDamageSignature80[] =
    "fd 7b be a9 f4 4f 01 a9 fd 03 00 91 08 04 40 f9 68 03 00 b4 "
    "08 01 40 f9 28 03 00 b4 13 08 40 f9 f3 02 00 b4";
constexpr uint8_t kGetStackDamageEntry80[] = {
    0xfd, 0x7b, 0xbe, 0xa9, 0xf4, 0x4f, 0x01, 0xa9, 0xfd, 0x03, 0x00, 0x91,
    0x08, 0x04, 0x40, 0xf9, 0x68, 0x03, 0x00, 0xb4, 0x08, 0x01, 0x40, 0xf9,
    0x28, 0x03, 0x00, 0xb4, 0x13, 0x08, 0x40, 0xf9, 0xf3, 0x02, 0x00, 0xb4};

// Item::getMaxDamage is vtable slot 0x120/8 = 36 (`4Item` primary vtable). On 1.21.80 it points
// at 0x0bae15e4: `ldrh w0, [x0, #0x110]; ret` (0 for items without durability). The getter is
// resolved through RTTI at install time and its body is byte-verified before it is ever called.
constexpr std::string_view kItemTypeName = "4Item";
constexpr size_t kItemMaxDamageSlot80 = 0x120 / sizeof(void *);
constexpr uint8_t kItemMaxDamageEntry80[] = {0x00, 0x20, 0x42, 0x79,
                                             0xc0, 0x03, 0x5f, 0xd6};

// HudArmorRenderer::update prologue (sub sp, sp, #0x70; str d8; stp x29, x30; add x29, sp, #0x30).
// 16 bytes is enough to tell it from HudArmorRenderer::render, whose second and third words differ.
constexpr uint8_t kUpdateEntry80[] = {0xff, 0xc3, 0x01, 0xd1, 0xe8, 0x13, 0x00, 0xfd,
                                      0xfd, 0x7b, 0x03, 0xa9, 0xfd, 0xc3, 0x00, 0x91};

// 0x0b0730c8, the ActorEquipmentComponent wrapper used by the HUD and by Molang armor queries.
// The long exact prefix (prologue + entt lookup + virtual dispatch) cannot be confused with a
// different accessor in this build.
constexpr char kGetItemSignature80[] =
    "fd 7b be a9 f3 0b 00 f9 fd 03 00 91 00 20 00 91 f3 03 01 2a "
    "6b 3a f3 97 08 00 40 f9 e1 03 13 2a f3 0b 40 f9 02 21 40 f9 "
    "fd 7b c2 a8";

struct Profile {
    const char *name;
    uintptr_t updateRva;  // nonzero: helpers are base-relative RVAs from update; zero: signatures
    uintptr_t getItemRva;
    uintptr_t getStackDamageRva;
    const uint8_t *updateEntry;
    size_t updateEntrySize;
    const uint8_t *getItemEntry;  // nullptr on the signature-based 1.21.80 profile
    size_t getItemEntrySize;
    const char *getItemSignature;
    const uint8_t *getStackDamageEntry;
    size_t getStackDamageEntrySize;
    const char *getStackDamageSignature;
    size_t itemMaxDamageSlot;
    const uint8_t *itemMaxDamageEntry;
    size_t itemMaxDamageEntrySize;
    size_t providerActorSlot;
};

// Newest first. A profile is accepted only when the renderer update slot and every helper
// match byte-for-byte.
constexpr Profile kProfiles[] = {
    {"1.26.60", kUpdateRva60, kGetItemRva60, kGetStackDamageRva60,
     kUpdateEntry60, sizeof(kUpdateEntry60),
     kGetItemEntry60, sizeof(kGetItemEntry60), nullptr,
     kGetStackDamageEntry60, sizeof(kGetStackDamageEntry60), nullptr,
     kItemMaxDamageSlot60, kItemMaxDamageEntry60, sizeof(kItemMaxDamageEntry60),
     kProviderActorSlot60},
    {"1.21.80", 0, 0, 0,
     kUpdateEntry80, sizeof(kUpdateEntry80),
     nullptr, 0, kGetItemSignature80,
     kGetStackDamageEntry80, sizeof(kGetStackDamageEntry80), kGetStackDamageSignature80,
     kItemMaxDamageSlot80, kItemMaxDamageEntry80, sizeof(kItemMaxDamageEntry80),
     kProviderActorSlot80},
};

// Active profile geometry, chosen once at install time.
size_t g_providerActorSlot = kProviderActorSlot80;
size_t g_itemMaxDamageSlot = kItemMaxDamageSlot80;

constexpr uint32_t kCaptureIntervalMs = 50;  // equipping a piece shows up within ~100 ms

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};
std::atomic<uint64_t> g_lastCaptureMs{0};
std::atomic<bool> g_loggedFirstArmor{false};

using GetItemFn = void *(*)(void *, int);
// x2 is a full 64-bit context object passed through to the Molang evaluation (FUN_05f2bb1c);
// truncating it to 32 bits would corrupt the original call on 64-bit devices.
using UpdateFn = uint64_t (*)(void *, void *, void *);
using ReadShortFn = uint16_t (*)(void *);
using GetStackDamageFn = uint32_t (*)(void *);

GetItemFn g_getItem = nullptr;
UpdateFn g_updateOrig = nullptr;
GetStackDamageFn g_getStackDamage = nullptr;
ReadShortFn g_getMaxDamage = nullptr;

std::mutex g_snapshotMutex;
Snapshot g_snapshot;
bool g_haveSnapshot = false;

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

/**
 * Reads Item::getMaxDamage through the object's own vtable so Item subclasses that override the
 * getter are respected (the game's GetItemStackMaxDamageValue does the same indirect call).
 *
 * The vtable entry is checked to be executable code first; if it is not, the byte-verified base
 * Item::getMaxDamage implementation resolved at install time is used instead.
 */
uint16_t readMaxDamage(void *item) {
    void **vtable = *reinterpret_cast<void ***>(item);
    if (vtable != nullptr) {
        auto getter = reinterpret_cast<ReadShortFn>(vtable[g_itemMaxDamageSlot]);
        if (getter != nullptr && isExecutable(reinterpret_cast<const void *>(getter))) {
            return getter(item);
        }
    }
    return g_getMaxDamage(item);
}

constexpr size_t kItemScanBytes = 0x400;

/**
 * Looks for the chainmail id in the Item object. process_vm_readv() reports unmapped memory as an
 * error instead of crashing; the range is split at the page boundary so the mapped part still reads.
 */
bool readIsChainmail(const void *item, int slot) {
    char bytes[kItemScanBytes];
    const auto address = reinterpret_cast<uintptr_t>(item);
    const auto page = static_cast<uintptr_t>(sysconf(_SC_PAGESIZE));
    const size_t first = std::min<size_t>(sizeof(bytes), page - address % page);

    iovec local{bytes, sizeof(bytes)};
    iovec remote[2] = {
        {reinterpret_cast<void *>(address), first},
        {reinterpret_cast<void *>(address + first), sizeof(bytes) - first}};
    const ssize_t got =
        process_vm_readv(getpid(), &local, 1, remote, first < sizeof(bytes) ? 2 : 1, 0);
    return got > 0 && isChainmail({bytes, static_cast<size_t>(got)}, slot);
}

void publish(const RawSlot *raw) {
    const Snapshot snapshot = makeSnapshot(raw, kSlotCount, nowMs());
    std::unique_lock<std::mutex> lock(g_snapshotMutex, std::try_to_lock);
    if (!lock.owns_lock()) {
        return;  // the UI thread is reading right now; keep the previous frame
    }
    g_snapshot = snapshot;
    g_haveSnapshot = true;
}

void capture(void *provider) {
    RawSlot raw[kSlotCount];

    void *actor = nullptr;
    void **providerVtable = *reinterpret_cast<void ***>(provider);
    if (providerVtable != nullptr) {
        auto getActor = reinterpret_cast<void *(*)(void *)>(providerVtable[g_providerActorSlot]);
        if (getActor != nullptr) {
            actor = getActor(provider);
        }
    }

    if (actor != nullptr && g_getItem != nullptr && g_getStackDamage != nullptr &&
        g_getMaxDamage != nullptr) {
        for (int slot = 0; slot < kSlotCount; ++slot) {
            void *stack = g_getItem(actor, slot);
            if (stack == nullptr) {
                continue;
            }
            void *itemHandle =
                *reinterpret_cast<void **>(static_cast<uint8_t *>(stack) + kStackItemHandleField);
            if (itemHandle == nullptr) {
                continue;  // an empty stack object is not equipment
            }
            void *item = *reinterpret_cast<void **>(itemHandle);
            if (item == nullptr) {
                continue;
            }
            raw[slot].present = true;
            const uint32_t damage = g_getStackDamage(stack);
            raw[slot].damage = static_cast<uint16_t>(std::min<uint32_t>(damage, 0xFFFFu));
            raw[slot].maxDamage = readMaxDamage(item);
            raw[slot].chainmail = slot < kPlayerSlotCount && readIsChainmail(item, slot);
        }
    }

    const bool hasArmor =
        raw[0].present || raw[1].present || raw[2].present || raw[3].present || raw[4].present;
    if (hasArmor && !g_loggedFirstArmor.exchange(true, std::memory_order_relaxed)) {
        LOGI("first armor read: head=%u/%u chest=%u/%u legs=%u/%u feet=%u/%u body=%u/%u",
             static_cast<unsigned>(raw[0].damage), static_cast<unsigned>(raw[0].maxDamage),
             static_cast<unsigned>(raw[1].damage), static_cast<unsigned>(raw[1].maxDamage),
             static_cast<unsigned>(raw[2].damage), static_cast<unsigned>(raw[2].maxDamage),
             static_cast<unsigned>(raw[3].damage), static_cast<unsigned>(raw[3].maxDamage),
             static_cast<unsigned>(raw[4].damage), static_cast<unsigned>(raw[4].maxDamage));
    }

    publish(raw);
}

uint64_t updateDetour(void *self, void *provider, void *context) {
    const uint64_t result =
        g_updateOrig != nullptr ? g_updateOrig(self, provider, context) : 1;
    if (!g_enabled.load(std::memory_order_relaxed) || provider == nullptr) {
        return result;
    }

    // The hook runs on the render thread, so the read must stay cheap and must never block.
    const uint64_t now = nowMs();
    uint64_t last = g_lastCaptureMs.load(std::memory_order_relaxed);
    if (now - last < kCaptureIntervalMs ||
        !g_lastCaptureMs.compare_exchange_strong(last, now, std::memory_order_relaxed)) {
        return result;
    }

    try {
        capture(provider);
    } catch (...) {
        // A component lookup can throw while the world is being torn down; a missing sample is
        // harmless because the UI treats old snapshots as unavailable.
    }
    return result;
}

bool installHook() {
    const uintptr_t update = pl::memory::resolveVtableFunction(
        kRendererTypeName, kUpdateVtableSlot, kModule);
    if (update == 0 || !isExecutable(reinterpret_cast<const void *>(update))) {
        LOGE("HudArmorRenderer::update was not resolved (slot %zu at 0x%" PRIxPTR ")",
             kUpdateVtableSlot, update);
        return false;
    }

    // Try each byte-verified profile (newest first).
    const Profile *profile = nullptr;
    uintptr_t getItem = 0;
    uintptr_t getStackDamage = 0;
    uintptr_t getMaxDamage = 0;

    for (const Profile &candidate : kProfiles) {
        if (!matchesEntry(update, candidate.updateEntry, candidate.updateEntrySize)) {
            continue;
        }

        uintptr_t item = 0;
        uintptr_t damage = 0;
        if (candidate.updateRva != 0) {
            if (update < candidate.updateRva) {
                continue;
            }
            const uintptr_t base = update - candidate.updateRva;
            item = base + candidate.getItemRva;
            damage = base + candidate.getStackDamageRva;
            if (item == 0 || !isExecutable(reinterpret_cast<const void *>(item)) ||
                !matchesEntry(item, candidate.getItemEntry, candidate.getItemEntrySize)) {
                continue;
            }
            if (damage == 0 || !isExecutable(reinterpret_cast<const void *>(damage)) ||
                !matchesEntry(damage, candidate.getStackDamageEntry,
                              candidate.getStackDamageEntrySize)) {
                continue;
            }
        } else {
            // One pass over the game library for both signatures instead of one full scan each.
            const std::array<std::string, 2> signatures{
                std::string(candidate.getItemSignature),
                std::string(candidate.getStackDamageSignature)};
            const auto found = pl::memory::resolveSignatures(
                std::span<const std::string>(signatures), kModule);
            const auto lookup = [&found](const char *signature) -> uintptr_t {
                const auto it = found.find(signature);
                return it == found.end() ? 0 : it->second;
            };
            item = lookup(candidate.getItemSignature);
            if (item == 0 || !isExecutable(reinterpret_cast<const void *>(item))) {
                continue;
            }
            damage = lookup(candidate.getStackDamageSignature);
            if (damage == 0 || !isExecutable(reinterpret_cast<const void *>(damage)) ||
                !matchesEntry(damage, candidate.getStackDamageEntry,
                              candidate.getStackDamageEntrySize)) {
                continue;
            }
        }

        const uintptr_t maxDamage = pl::memory::resolveVtableFunction(
            kItemTypeName, candidate.itemMaxDamageSlot, kModule);
        if (maxDamage == 0 || !isExecutable(reinterpret_cast<const void *>(maxDamage)) ||
            !matchesEntry(maxDamage, candidate.itemMaxDamageEntry,
                          candidate.itemMaxDamageEntrySize)) {
            continue;
        }

        profile = &candidate;
        getItem = item;
        getStackDamage = damage;
        getMaxDamage = maxDamage;
        break;
    }
    if (profile == nullptr) {
        LOGE("armor HUD: no verified profile matched (1.26.60 / 1.21.80); update at 0x%" PRIxPTR
             ", getItem 0x%" PRIxPTR ", getDamage 0x%" PRIxPTR ", getMaxDamage 0x%" PRIxPTR,
             update, getItem, getStackDamage, getMaxDamage);
        return false;
    }

    // Resolution failures above are retryable (the game library may simply not be loaded yet).
    // The first actual hook call is not: if it half-succeeds, a second attempt could stack a
    // detour on an already patched prologue.
    bool expected = false;
    if (!g_installAttempted.compare_exchange_strong(expected, true, std::memory_order_acq_rel)) {
        LOGE("armor hook installation was already attempted and did not complete");
        return false;
    }

    g_providerActorSlot = profile->providerActorSlot;
    g_itemMaxDamageSlot = profile->itemMaxDamageSlot;
    g_getItem = reinterpret_cast<GetItemFn>(getItem);
    g_getStackDamage = reinterpret_cast<GetStackDamageFn>(getStackDamage);
    g_getMaxDamage = reinterpret_cast<ReadShortFn>(getMaxDamage);
    if (pl::memory::hook(reinterpret_cast<void *>(update), reinterpret_cast<void *>(updateDetour),
                         reinterpret_cast<void **>(&g_updateOrig),
                         pl::memory::HookPriority::High) != 0 ||
        g_updateOrig == nullptr) {
        LOGE("Failed to install HudArmorRenderer::update hook at 0x%" PRIxPTR, update);
        g_getItem = nullptr;
        g_getStackDamage = nullptr;
        g_getMaxDamage = nullptr;
        return false;
    }

    LOGI("armor durability ready (profile %s, update 0x%" PRIxPTR ", getItem 0x%" PRIxPTR
         ", getDamage 0x%" PRIxPTR ", getMaxDamage 0x%" PRIxPTR ")",
         profile->name, update, getItem, getStackDamage, getMaxDamage);
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ArmorMod_nativeInit(JNIEnv *, jclass) {
    if (g_initialized.load(std::memory_order_acquire)) {
        g_enabled.store(true, std::memory_order_relaxed);
        return JNI_TRUE;
    }
    if (g_installAttempted.load(std::memory_order_acquire)) {
        // A previous attempt already patched (or half-patched) the vtable slot; never hook twice.
        return JNI_FALSE;
    }
    if (!installHook()) {
        return JNI_FALSE;
    }

    g_initialized.store(true, std::memory_order_release);
    g_enabled.store(true, std::memory_order_relaxed);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ArmorMod_nativeSetEnabled(JNIEnv *, jclass,
                                                                             jboolean enabled) {
    g_enabled.store(enabled == JNI_TRUE && g_initialized.load(std::memory_order_acquire),
                    std::memory_order_relaxed);
    if (enabled == JNI_TRUE) {
        // Drop the sampling throttle so the very next hook call reads the game state: the panel
        // shows what is already equipped / active right after it is switched on.
        g_lastCaptureMs.store(0, std::memory_order_relaxed);
    }
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ArmorMod_nativeIsInitialized(JNIEnv *,
                                                                                 jclass) {
    return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

// out layout, four floats per slot: present, damage, maxDamage, remaining.
// Returns the number of equipped pieces, or -1 when the module is off or the snapshot is stale.
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_ArmorMod_nativeFillStats(JNIEnv *env, jclass,
                                                                            jfloatArray out) {
    Slot slots[kSlotCount];
    bool ready = false;

    {
        std::lock_guard<std::mutex> lock(g_snapshotMutex);
        if (g_haveSnapshot && g_initialized.load(std::memory_order_relaxed) &&
            g_enabled.load(std::memory_order_relaxed) &&
            !isStale(g_snapshot.capturedAtMs, nowMs())) {
            for (int i = 0; i < kSlotCount; ++i) {
                slots[i] = g_snapshot.slots[i];
            }
            ready = true;
        }
    }

    jfloat values[kSlotCount * 4];
    int equipped = 0;
    for (int i = 0; i < kSlotCount; ++i) {
        const Slot &slot = slots[i];
        const bool present = ready && slot.present;
        if (present) {
            ++equipped;
        }
        // 2 = present and chainmail (ArmorMod.PRESENT_CHAINMAIL).
        values[i * 4 + 0] = present ? (slot.chainmail ? 2.0f : 1.0f) : 0.0f;
        values[i * 4 + 1] = present ? static_cast<jfloat>(slot.damage) : 0.0f;
        values[i * 4 + 2] = present ? static_cast<jfloat>(slot.maxDamage) : 0.0f;
        values[i * 4 + 3] = present ? static_cast<jfloat>(slot.remaining) : 0.0f;
    }

    if (out != nullptr && env->GetArrayLength(out) >= static_cast<jsize>(kSlotCount * 4)) {
        env->SetFloatArrayRegion(out, 0, static_cast<jsize>(kSlotCount * 4), values);
    }
    return ready ? equipped : -1;
}

}  // extern "C"
