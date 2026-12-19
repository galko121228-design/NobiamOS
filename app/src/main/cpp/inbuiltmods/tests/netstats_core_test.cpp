// Host-side test for netstats_core.h.
//   g++ -std=c++17 -O1 -Wall -Wextra -I../src tests/netstats_core_test.cpp -o /tmp/netstats_test && /tmp/netstats_test
#include <cstdio>
#include <cstdlib>
#include <random>
#include <vector>
#include "netstats/netstats_core.h"

using namespace netstats;

static int g_fail = 0;
#define CHECK(cond, ...) do { if (!(cond)) { std::printf("FAIL line %d: ", __LINE__); std::printf(__VA_ARGS__); std::printf("\n"); ++g_fail; } } while (0)

static std::vector<uint8_t> dataDatagram(uint32_t seq, size_t extra = 20) {
    std::vector<uint8_t> v(4 + extra, 0x55);
    v[0] = 0x84;
    v[1] = seq & 0xFF; v[2] = (seq >> 8) & 0xFF; v[3] = (seq >> 16) & 0xFF;
    return v;
}
static void put24(std::vector<uint8_t>& v, uint32_t x) { v.push_back(x & 0xFF); v.push_back((x >> 8) & 0xFF); v.push_back((x >> 16) & 0xFF); }
static std::vector<uint8_t> ackOf(const std::vector<uint32_t>& seqs, bool nak = false) {
    // collapse into ranges like RakNet does
    std::vector<uint8_t> body; uint16_t count = 0;
    size_t i = 0;
    while (i < seqs.size()) {
        size_t j = i;
        while (j + 1 < seqs.size() && seqs[j + 1] == ((seqs[j] + 1) & kSeqMask)) ++j;
        if (i == j) { body.push_back(1); put24(body, seqs[i]); }
        else { body.push_back(0); put24(body, seqs[i]); put24(body, seqs[j]); }
        ++count; i = j + 1;
    }
    std::vector<uint8_t> v{(uint8_t)(nak ? 0xA0 : 0xC0), (uint8_t)(count >> 8), (uint8_t)(count & 0xFF)};
    v.insert(v.end(), body.begin(), body.end());
    return v;
}

struct SimResult { Snapshot snap; };

// Simulates `seconds` of a link: 50 datagrams/s each way, one-way latency owd ms,
// independent loss probabilities per direction (loss only shapes the traffic here: the module
// reports ping only). ACKs are sent every 10 ms, never lost by default (ackLoss).
static Snapshot simulate(int seconds, int owdMs, double lossC2S, double lossS2C, double ackLoss, uint32_t startSeq, uint32_t seed) {
    std::mt19937 rng(seed);
    std::uniform_real_distribution<double> u(0, 1);
    Monitor mon;
    PeerKey key; key.family = 2; key.port = 19132; key.addr[0] = 1; key.addr[1] = 2; key.addr[2] = 3; key.addr[3] = 4;

    struct Ev { uint64_t at; int type; uint32_t seq; };  // type 0: server receives c2s datagram; 1: client receives s2c datagram; 2: client receives ACK
    std::vector<Ev> evs;
    uint64_t t0 = 5000000;  // arbitrary non-zero clock
    uint32_t cseq = startSeq, sseq = (startSeq + 777) & kSeqMask;
    std::vector<uint32_t> pendingAckAtServer;
    uint64_t end = t0 + seconds * 1000ull;
    Snapshot last;

    // time-stepped at 1 ms
    std::vector<std::pair<uint64_t, uint32_t>> inFlightC2S, inFlightS2C;
    std::vector<std::pair<uint64_t, std::vector<uint32_t>>> inFlightAck;
    for (uint64_t t = t0; t < end; t += 1) {
        // client sends a datagram every 20 ms
        if ((t - t0) % 20 == 0) {
            auto d = dataDatagram(cseq);
            mon.onPacket(true, key, d.data(), d.size(), t);
            if (u(rng) >= lossC2S) inFlightC2S.push_back({t + owdMs, cseq});
            cseq = (cseq + 1) & kSeqMask;
        }
        // server sends a datagram every 20 ms (offset 7)
        if ((t - t0) % 20 == 7) {
            if (u(rng) >= lossS2C) inFlightS2C.push_back({t + owdMs, sseq});
            sseq = (sseq + 1) & kSeqMask;
        }
        // arrivals
        for (size_t i = 0; i < inFlightC2S.size();) {
            if (inFlightC2S[i].first <= t) { pendingAckAtServer.push_back(inFlightC2S[i].second); inFlightC2S.erase(inFlightC2S.begin() + i); } else ++i;
        }
        for (size_t i = 0; i < inFlightS2C.size();) {
            if (inFlightS2C[i].first <= t) { auto d = dataDatagram(inFlightS2C[i].second); mon.onPacket(false, key, d.data(), d.size(), t); inFlightS2C.erase(inFlightS2C.begin() + i); } else ++i;
        }
        // server flushes ACKs every 10 ms
        if ((t - t0) % 10 == 3 && !pendingAckAtServer.empty()) {
            if (u(rng) >= ackLoss) inFlightAck.push_back({t + owdMs, pendingAckAtServer});
            pendingAckAtServer.clear();
        }
        for (size_t i = 0; i < inFlightAck.size();) {
            if (inFlightAck[i].first <= t) { auto a = ackOf(inFlightAck[i].second); mon.onPacket(false, key, a.data(), a.size(), t); inFlightAck.erase(inFlightAck.begin() + i); } else ++i;
        }
        if ((t - t0) % 250 == 0) last = mon.snapshot(t);
    }
    return last;
}

int main() {
    // 1. classification
    { uint8_t ack[] = {0xC0, 0, 1, 1, 1, 0, 0}; uint8_t nak[] = {0xA0, 0, 1, 1, 1, 0, 0}; uint8_t dat[] = {0x84, 1, 0, 0, 9};
      uint8_t off[] = {0x05, 0, 0xff, 0xff, 0, 0xfe}; uint8_t quic[] = {0xC3, 0, 0, 0, 1};
      CHECK(classify(ack, 7) == Kind::Ack, "ack"); CHECK(classify(nak, 7) == Kind::Nak, "nak"); CHECK(classify(dat, 5) == Kind::Data, "data");
      CHECK(classify(off, 6) == Kind::Other, "offline msg is not a datagram"); CHECK(classify(quic, 5) == Kind::Ack || classify(quic, 5) == Kind::Other, "quic");
      // QUIC long header 0xC3 collides with ACK class -> must never create a peer by itself (Monitor requires Data first)
      Monitor m; PeerKey k; k.family = 2; k.port = 443; m.onPacket(false, k, quic, 5, 1000); CHECK(!m.snapshot(1000).state, "ack-like noise must not create a peer"); }

    // 2. seqDiff wraparound
    CHECK(seqDiff(0, 0xFFFFFF) == 1, "wrap +1"); CHECK(seqDiff(0xFFFFFF, 0) == -1, "wrap -1"); CHECK(seqDiff(5, 3) == 2, "plain");

    // 3. clean link, 40 ms RTT (20 ms each way): ping ~ 40..55 (ACK flush delay up to 10 ms)
    { Snapshot s = simulate(12, 20, 0, 0, 0, 100, 1);
      std::printf("clean : state=%d ping=%.1f jitter=%.1f\n", s.state, s.pingMs, s.jitterMs);
      CHECK(s.state == kConnected, "connected"); CHECK(s.pingMs >= 38 && s.pingMs <= 56, "ping %.1f", s.pingMs); }

    // 4. a lossy link must still give a sane ping (10% loss s->c, 5% c->s, 60 ms RTT)
    { Snapshot s = simulate(25, 30, 0.05, 0.10, 0, 4000, 2);
      std::printf("lossy : state=%d ping=%.1f\n", s.state, s.pingMs);
      CHECK(s.state == kConnected, "connected"); CHECK(s.pingMs >= 58 && s.pingMs <= 76, "ping %.1f (expected ~60-70)", s.pingMs); }

    // 5. sequence numbers wrapping through 0xFFFFFF during the session
    { Snapshot s = simulate(12, 15, 0.02, 0.02, 0, 0xFFFFFF - 100, 3);
      std::printf("wrap  : state=%d ping=%.1f\n", s.state, s.pingMs);
      CHECK(s.state == kConnected, "connected across wrap"); CHECK(s.pingMs > 25 && s.pingMs < 45, "ping %.1f", s.pingMs); }

    // 6. connection stall: packets stop arriving -> Stalled then Lost then Idle
    { Monitor m; PeerKey k; k.family = 2; k.port = 19132; k.addr[0] = 9;
      uint64_t t = 1000000; for (uint32_t i = 0; i < 40; ++i, t += 20) { auto d = dataDatagram(i); m.onPacket(false, k, d.data(), d.size(), t); }
      CHECK(m.snapshot(t).state == kConnected, "connected");
      CHECK(m.snapshot(t + 2500).state == kStalled, "stalled"); CHECK(m.snapshot(t + 7000).state == kLost, "lost"); CHECK(m.snapshot(t + 25000).state == kIdle, "idle"); }

    // 7. non-RakNet random UDP never validates
    { Monitor m; PeerKey k; k.family = 2; k.port = 53; std::mt19937 rng(7); uint64_t t = 1000;
      for (int i = 0; i < 5000; ++i, t += 5) { std::vector<uint8_t> d(60); for (auto& b : d) b = (uint8_t)rng(); d[0] = 0x80 | (rng() & 0x1F); m.onPacket(false, k, d.data(), d.size(), t); }
      CHECK(m.snapshot(t).state == kIdle, "random 0x80-flagged noise must not look like a session"); }

    // 8. reconnect to same address with a fresh counter resets cleanly
    { Monitor m; PeerKey k; k.family = 2; k.port = 19132; k.addr[0] = 5; uint64_t t = 1000000;
      for (uint32_t i = 0; i < 100; ++i, t += 20) { auto d = dataDatagram(i); m.onPacket(false, k, d.data(), d.size(), t); }
      for (uint32_t i = 0; i < 100; ++i, t += 20) { auto d = dataDatagram(900000 + i); m.onPacket(false, k, d.data(), d.size(), t); }
      Snapshot s = m.snapshot(t); CHECK(s.state == kConnected, "still connected after counter reset"); }

    // 9. NAK records are ignored: they must neither crash nor produce a ping
    { Monitor m; PeerKey k; k.family = 2; k.port = 19132; k.addr[0] = 6; uint64_t t = 1000000;
      for (uint32_t i = 0; i < 40; ++i, t += 20) { auto d = dataDatagram(i); m.onPacket(true, k, d.data(), d.size(), t); auto r = dataDatagram(500 + i); m.onPacket(false, k, r.data(), r.size(), t + 5); }
      auto nk = ackOf({10, 11, 12}, true); m.onPacket(false, k, nk.data(), nk.size(), t);
      Snapshot s = m.snapshot(t); CHECK(s.state == kConnected && s.pingMs < 0.f, "NAK must not produce a ping (%.1f)", s.pingMs); }

    // 10. hostile / truncated input never crashes (run with -fsanitize=address,undefined)
    { Monitor m; PeerKey k; k.family = 2; k.port = 19132; k.addr[0] = 7; std::mt19937 rng(99); uint64_t t = 1000;
      for (uint32_t i = 0; i < 20; ++i, t += 20) { auto d = dataDatagram(i); m.onPacket(true, k, d.data(), d.size(), t); m.onPacket(false, k, d.data(), d.size(), t); }
      for (int i = 0; i < 200000; ++i, t += 1) {
          size_t len = 4 + rng() % 40; std::vector<uint8_t> d(len); for (auto& b : d) b = (uint8_t)rng();
          static const uint8_t heads[] = {0x84, 0xC0, 0xA0, 0x80, 0xFF};
          d[0] = heads[rng() % 5]; if (d[0] == 0xC0 || d[0] == 0xA0) { d[1] = (uint8_t)(rng() % 4); d[2] = (uint8_t)(rng() % 4); }
          m.onPacket(rng() & 1, k, d.data(), d.size(), t);
          if (i % 1000 == 0) (void)m.snapshot(t);
      } }

    // Live ACKs are liveness even with no inbound payload; old RTT must not survive silence.
    { Monitor m; PeerKey k; k.family = 2; k.socketFd = 3; k.port = 19132;
      for (uint32_t i = 0; i < 12; ++i) { auto d = dataDatagram(800 + i); m.onPacket(false, k, d.data(), d.size(), 1000 + i * 20); }
      auto d = dataDatagram(200);
      m.onPacket(true, k, d.data(), d.size(), 3400);
      auto a = ackOf({200});
      a[0] = 0xe0; a.insert(a.begin() + 1, 4, 0); // optional RakNet arrival-rate field
      m.onPacket(false, k, a.data(), a.size(), 3467);
      Snapshot s = m.snapshot(3467);
      CHECK(s.state == kConnected && s.pingMs == 67, "live ACK with rate field: %.1f", s.pingMs);
      CHECK(m.snapshot(5000).state == kStalled && m.snapshot(5000).pingMs < 0, "silence hides old RTT");
      d = dataDatagram(812); m.onPacket(false, k, d.data(), d.size(), 7000);
      CHECK(m.snapshot(7000).state == kConnected && m.snapshot(7000).pingMs < 0, "inbound game packets alone cannot keep RTT fresh");
      d = dataDatagram(201); m.onPacket(true, k, d.data(), d.size(), 7130);
      a = ackOf({201}); m.onPacket(false, k, a.data(), a.size(), 7240);
      CHECK(m.snapshot(7240).pingMs == 110, "first fresh sample is not blended with a stale ping");
      uint8_t open[] = {5, 0x00, 0xff, 0xff, 0x00, 0xfe, 0xfe, 0xfe, 0xfe, 0xfd, 0xfd, 0xfd, 0xfd, 0x12, 0x34, 0x56, 0x78, 11};
      m.onPacket(true, k, open, sizeof(open), 7250);
      CHECK(m.snapshot(7250).state == kIdle && m.snapshot(7250).pingMs < 0, "reconnect to the same address clears old RTT"); }

    // No matching across sockets, no partial ACK parsing, and no duplicate/retry RTT samples.
    { Monitor m; PeerKey k; k.family = 2; k.socketFd = 3; k.port = 19132;
      for (uint32_t i = 0; i < 12; ++i) { auto d = dataDatagram(800 + i); m.onPacket(false, k, d.data(), d.size(), 1000 + i * 20); }
      auto d = dataDatagram(50); m.onPacket(true, k, d.data(), d.size(), 1300);
      auto a = ackOf({50});
      PeerKey other = k; other.socketFd = 4;
      m.onPacket(false, other, a.data(), a.size(), 1330);
      CHECK(m.snapshot(1330).pingMs < 0, "ACK from another socket cannot confirm this send");
      auto truncated = ackOf({50, 53}); truncated.pop_back();
      m.onPacket(false, k, truncated.data(), truncated.size(), 1340);
      CHECK(m.snapshot(1340).pingMs < 0, "partial ACK never contributes a sample");
      m.onPacket(false, k, a.data(), a.size(), 1370);
      CHECK(m.snapshot(1370).pingMs == 70, "malformed ACK did not consume pending sequence");
      d = dataDatagram(51); m.onPacket(true, k, d.data(), d.size(), 1400);
      m.onPacket(true, k, d.data(), d.size(), 1450);
      a = ackOf({51}); m.onPacket(false, k, a.data(), a.size(), 1470);
      CHECK(m.snapshot(1470).pingMs == 70, "ambiguous retransmission cannot change the result");
      m.reset(); CHECK(m.snapshot(1500).state == kIdle, "disable clears data"); }

    std::printf(g_fail ? "\n%d check(s) FAILED\n" : "\nALL OK\n", g_fail);
    return g_fail ? 1 : 0;
}
