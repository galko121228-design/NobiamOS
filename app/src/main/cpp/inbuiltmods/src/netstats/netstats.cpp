// Live ping monitor for the in-game HUD (ping only, no packet-loss tracking).
//
// Redirects the UDP send/receive imports of libminecraftpe.so and feeds every RakNet-looking
// datagram (read-only) to netstats::Monitor, which follows RakNet's own sequence/ACK bookkeeping.
// See netstats_core.h for the algorithm. No packet is ever created, delayed or modified.
//
// Safety notes (the hooks run on the game's own network threads):
//   * only sendto/recvfrom/sendmsg/recvmsg are hooked; the batch variants (sendmmsg/recvmmsg) are
//     left alone: they are tiny libc syscall stubs that the DNS resolver uses too, and RakNet does not
//     need them;
//   * hooks are installed at most once per process, even if the first attempt only half-worked
//     (installing a second hook on top of a hook is a classic crash);
//   * the observer never blocks: if the stats lock is busy the sample is simply skipped.
#include <jni.h>
#include <android/log.h>
#include <arpa/inet.h>
#include <cerrno>
#include <cstring>
#include <dlfcn.h>
#include <elf.h>
#include <link.h>
#include <sys/mman.h>
#include <unistd.h>
#include <ctime>
#include <atomic>
#include <mutex>
#include <sys/socket.h>
#include <sys/uio.h>

#include "netstats/netstats_core.h"

#define LOG_TAG "LeviNet"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

using namespace netstats;

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};  // hooks are installed at most once per process
std::atomic<unsigned> g_seenSend{0};   // number of observed datagrams, for logcat diagnostics
std::atomic<unsigned> g_seenRecv{0};

std::mutex g_mutex;
Monitor g_monitor;  // guarded by g_mutex

// Cache the socket type briefly; look up the peer only when the call didn't supply an address.
struct FdEntry { int fd = -1; bool udp = false; uint64_t expiryMs = 0; };
FdEntry g_fdCache[128];                                                                   // guarded by g_mutex

uint64_t nowMs() {
    timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000ull + (uint64_t)ts.tv_nsec / 1000000ull;
}

bool keyFromSockaddr(const sockaddr* sa, socklen_t len, PeerKey& key) {
    if (!sa || len < sizeof(sa_family_t)) return false;
    if (sa->sa_family == AF_INET && len >= sizeof(sockaddr_in)) {
        const auto* in = reinterpret_cast<const sockaddr_in*>(sa);
        key = PeerKey();
        key.family = AF_INET;
        key.port = ntohs(in->sin_port);
        std::memcpy(key.addr, &in->sin_addr, 4);
        return true;
    }
    if (sa->sa_family == AF_INET6 && len >= sizeof(sockaddr_in6)) {
        const auto* in6 = reinterpret_cast<const sockaddr_in6*>(sa);
        key = PeerKey();
        key.family = AF_INET6;
        key.port = ntohs(in6->sin6_port);
        key.scope = in6->sin6_scope_id;
        std::memcpy(key.addr, &in6->sin6_addr, 16);
        return true;
    }
    return false;
}

// Caller holds g_mutex.
bool isDatagramSocket(int fd, uint64_t now) {
    FdEntry& e = g_fdCache[(unsigned)fd & 127u];
    if (e.fd == fd && now < e.expiryMs) return e.udp;
    int type = 0;
    socklen_t tl = sizeof(type);
    const bool udp = getsockopt(fd, SOL_SOCKET, SO_TYPE, &type, &tl) == 0 && type == SOCK_DGRAM;
    e = {fd, udp, now + 1000};
    return udp;
}

bool connectedPeer(int fd, PeerKey& key) {
    sockaddr_storage ss{};
    socklen_t sl = sizeof(ss);
    return getpeername(fd, reinterpret_cast<sockaddr*>(&ss), &sl) == 0
            && keyFromSockaddr(reinterpret_cast<sockaddr*>(&ss), sl, key);
}

void observe(bool outgoing, int fd, const void* buf, size_t n, const sockaddr* sa, socklen_t sl) {
    if (!buf || n < 4) return;
    const uint8_t* d = static_cast<const uint8_t*>(buf);
    if (classify(d, n) == Kind::Other) return;  // cheap reject: most traffic (TLS, DNS, ...) stops here

    const uint64_t now = nowMs();
    PeerKey key;
    // Never block the game's network thread: if the UI thread is reading stats right now, skip this sample.
    std::unique_lock<std::mutex> lock(g_mutex, std::try_to_lock);
    if (!lock.owns_lock() || !g_enabled.load(std::memory_order_relaxed) || !isDatagramSocket(fd, now)) return;
    if (!keyFromSockaddr(sa, sl, key) && !connectedPeer(fd, key)) return;
    key.socketFd = fd;
    (outgoing ? g_seenSend : g_seenRecv).fetch_add(1, std::memory_order_relaxed);
    g_monitor.onPacket(outgoing, key, d, n, now);
}

// ---- originals -----------------------------------------------------------------------------
ssize_t (*o_sendto)(int, const void*, size_t, int, const sockaddr*, socklen_t) = nullptr;
ssize_t (*o_recvfrom)(int, void*, size_t, int, sockaddr*, socklen_t*) = nullptr;
ssize_t (*o_sendmsg)(int, const msghdr*, int) = nullptr;
ssize_t (*o_recvmsg)(int, msghdr*, int) = nullptr;

void observeMsg(bool outgoing, int fd, const msghdr* m, size_t bytes) {
    if (!m || !m->msg_iov || m->msg_iovlen != 1) return;  // RakNet uses one buffer per datagram
    const iovec& v = m->msg_iov[0];
    if (!v.iov_base || bytes > v.iov_len) return;
    observe(outgoing, fd, v.iov_base, bytes, static_cast<const sockaddr*>(m->msg_name), m->msg_namelen);
}

ssize_t h_sendto(int fd, const void* buf, size_t len, int flags, const sockaddr* addr, socklen_t alen) {
    if (!o_sendto) { errno = ENOSYS; return -1; }
    ssize_t r = o_sendto(fd, buf, len, flags, addr, alen);
    if (r > 0 && g_enabled.load(std::memory_order_relaxed)) { int e = errno; observe(true, fd, buf, (size_t)r, addr, alen); errno = e; }
    return r;
}

ssize_t h_recvfrom(int fd, void* buf, size_t len, int flags, sockaddr* addr, socklen_t* alen) {
    if (!o_recvfrom) { errno = ENOSYS; return -1; }
    const bool observeRecv = (flags & MSG_PEEK) == 0 && g_enabled.load(std::memory_order_relaxed);
    const socklen_t capacity = observeRecv && addr && alen ? *alen : 0;
    ssize_t r = o_recvfrom(fd, buf, len, flags, addr, alen);
    if (observeRecv && r > 0 && (size_t)r < len) {  // a full receive buffer might have been truncated
        int e = errno;
        const socklen_t safe = capacity > 0 && *alen <= capacity ? *alen : 0;
        observe(false, fd, buf, (size_t)r, addr, safe);
        errno = e;
    }
    return r;
}

ssize_t h_sendmsg(int fd, const msghdr* msg, int flags) {
    if (!o_sendmsg) { errno = ENOSYS; return -1; }
    ssize_t r = o_sendmsg(fd, msg, flags);
    if (r > 0 && g_enabled.load(std::memory_order_relaxed)) { int e = errno; observeMsg(true, fd, msg, (size_t)r); errno = e; }
    return r;
}

ssize_t h_recvmsg(int fd, msghdr* msg, int flags) {
    if (!o_recvmsg) { errno = ENOSYS; return -1; }
    const bool observeRecv = (flags & MSG_PEEK) == 0 && g_enabled.load(std::memory_order_relaxed);
    const socklen_t capacity = observeRecv && msg ? msg->msg_namelen : 0;
    ssize_t r = o_recvmsg(fd, msg, flags);
    if (observeRecv && r > 0 && msg && !(msg->msg_flags & MSG_TRUNC)) {
        int e = errno;
        msghdr safe = *msg;
        if (safe.msg_namelen > capacity) safe.msg_namelen = 0;
        observeMsg(false, fd, &safe, (size_t)r);
        errno = e;
    }
    return r;
}

// GOT (import table) patching of the game library only. No machine code is rewritten and the rest of
// the process keeps calling libc directly, unlike an inline hook on libc's tiny syscall stubs.
struct Import { const char* name; void* replacement; int patched; };

int patchGame(dl_phdr_info* info, size_t, void* data) {
    if (!info->dlpi_name || !std::strstr(info->dlpi_name, "libminecraftpe.so")) return 0;
    auto* imports = static_cast<Import*>(data);
    const uintptr_t base = info->dlpi_addr;
    const ElfW(Dyn)* dyn = nullptr;
    uintptr_t relroStart = 0, relroEnd = 0;
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        const auto& p = info->dlpi_phdr[i];
        if (p.p_type == PT_DYNAMIC) dyn = reinterpret_cast<const ElfW(Dyn)*>(base + p.p_vaddr);
        if (p.p_type == PT_GNU_RELRO) { relroStart = base + p.p_vaddr; relroEnd = relroStart + p.p_memsz; }
    }
    if (!dyn) return 1;
    const char* strings = nullptr;
    const ElfW(Sym)* symbols = nullptr;
    const ElfW(Rela)* tables[2] = {nullptr, nullptr};
    size_t sizes[2] = {0, 0};
    for (; dyn->d_tag != DT_NULL; ++dyn) {
        const uintptr_t at = base + dyn->d_un.d_ptr;
        switch (dyn->d_tag) {
            case DT_STRTAB: strings = reinterpret_cast<const char*>(at); break;
            case DT_SYMTAB: symbols = reinterpret_cast<const ElfW(Sym)*>(at); break;
            case DT_JMPREL: tables[0] = reinterpret_cast<const ElfW(Rela)*>(at); break;
            case DT_PLTRELSZ: sizes[0] = dyn->d_un.d_val; break;
            case DT_RELA: tables[1] = reinterpret_cast<const ElfW(Rela)*>(at); break;
            case DT_RELASZ: sizes[1] = dyn->d_un.d_val; break;
        }
    }
    if (!strings || !symbols) return 1;
    const uintptr_t page = (uintptr_t)sysconf(_SC_PAGESIZE);
    for (int t = 0; t < 2; ++t) {
        for (size_t i = 0; tables[t] && i < sizes[t] / sizeof(ElfW(Rela)); ++i) {
            const ElfW(Rela)& r = tables[t][i];
            const auto type = ELF64_R_TYPE(r.r_info);
            if (type != R_AARCH64_JUMP_SLOT && type != R_AARCH64_GLOB_DAT) continue;
            const char* name = strings + symbols[ELF64_R_SYM(r.r_info)].st_name;
            for (int k = 0; k < 4; ++k) {
                if (std::strcmp(name, imports[k].name) != 0) continue;
                const uintptr_t slot = base + r.r_offset;
                void* start = reinterpret_cast<void*>(slot & ~(page - 1));
                const bool readOnly = slot >= relroStart && slot < relroEnd;
                if (readOnly && mprotect(start, page, PROT_READ | PROT_WRITE) != 0) continue;
                __atomic_store_n(reinterpret_cast<void**>(slot), imports[k].replacement, __ATOMIC_SEQ_CST);
                if (readOnly) mprotect(start, page, PROT_READ);
                ++imports[k].patched;
            }
        }
    }
    return 1;
}

bool installHooks() {
    // The originals must be ready before the first slot points at our functions.
    o_sendto = reinterpret_cast<decltype(o_sendto)>(dlsym(RTLD_DEFAULT, "sendto"));
    o_recvfrom = reinterpret_cast<decltype(o_recvfrom)>(dlsym(RTLD_DEFAULT, "recvfrom"));
    o_sendmsg = reinterpret_cast<decltype(o_sendmsg)>(dlsym(RTLD_DEFAULT, "sendmsg"));
    o_recvmsg = reinterpret_cast<decltype(o_recvmsg)>(dlsym(RTLD_DEFAULT, "recvmsg"));
    if (!o_sendto || !o_recvfrom || !o_sendmsg || !o_recvmsg) return false;
    Import imports[4] = {{"sendto", (void*)h_sendto, 0}, {"sendmsg", (void*)h_sendmsg, 0},
                         {"recvfrom", (void*)h_recvfrom, 0}, {"recvmsg", (void*)h_recvmsg, 0}};
    dl_iterate_phdr(patchGame, imports);
    for (const Import& i : imports) LOGI("%s: %d import slot(s) patched", i.name, i.patched);
    return (imports[0].patched + imports[1].patched) > 0 && (imports[2].patched + imports[3].patched) > 0;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NetStatsMod_nativeInit(JNIEnv*, jclass) {
    if (g_initialized.load()) {
        g_enabled = true;
        return JNI_TRUE;
    }
    if (g_installAttempted.exchange(true)) {
        // An earlier attempt already patched (some of) the functions; never patch them twice.
        LOGE("network hooks were already attempted and are incomplete");
        return JNI_FALSE;
    }
    if (!installHooks()) {
        LOGE("network hooks could not be installed");
        return JNI_FALSE;
    }
    g_initialized = true;
    g_enabled = true;
    LOGI("net stats ready");
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NetStatsMod_nativeSetEnabled(JNIEnv*, jclass, jboolean enabled) {
    if (enabled == JNI_TRUE) {
        if (g_initialized.load()) g_enabled = true;
        return;
    }
    g_enabled = false;
    std::lock_guard<std::mutex> lock(g_mutex);
    g_monitor.reset();
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NetStatsMod_nativeIsInitialized(JNIEnv*, jclass) {
    return g_initialized.load() ? JNI_TRUE : JNI_FALSE;
}

// out[0]=state, [1]=ping ms, [2]=jitter ms, [3]=ms since last packet (-1 means "unknown"). Returns the state.
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NetStatsMod_nativeFillStats(JNIEnv* env, jclass, jfloatArray out) {
    Snapshot s;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (g_enabled.load(std::memory_order_relaxed)) s = g_monitor.snapshot(nowMs());
    }
    if (out && env->GetArrayLength(out) >= 4) {
        const jfloat v[4] = {(jfloat)s.state, s.pingMs, s.jitterMs, (jfloat)s.msSinceRecv};
        env->SetFloatArrayRegion(out, 0, 4, v);
    }
    return s.state;
}

// Diagnostics: how many datagrams the hooks have seen (tx in the high 16 bits, rx in the low 16).
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NetStatsMod_nativeSeenPackets(JNIEnv*, jclass) {
    return (jint)(((g_seenSend.load() & 0x7FFFu) << 16) | (g_seenRecv.load() & 0xFFFFu));
}

}  // extern "C"
