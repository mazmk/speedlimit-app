#include "../engine/packet.h"

#include <netinet/in.h>

#include <random>

#include "check.h"

using namespace speedbreaker;

namespace {

Endpoint at(const char* ip, uint16_t port) {
  Endpoint e;
  CHECK(parseEndpoint(ip, port, &e));
  return e;
}

// The checksum over data that already contains a correct checksum is zero.
bool transportChecksumOk(const Packet& p) {
  std::vector<uint8_t> v;
  const auto& f = p.flow;
  v.insert(v.end(), f.local.ip.bytes, f.local.ip.bytes + f.local.ip.size());
  v.insert(v.end(), f.remote.ip.bytes, f.remote.ip.bytes + f.remote.ip.size());
  v.push_back(0);
  v.push_back(p.protocol);
  v.push_back(static_cast<uint8_t>(p.transportLength >> 8));
  v.push_back(static_cast<uint8_t>(p.transportLength));
  v.insert(v.end(), p.transport, p.transport + p.transportLength);
  return internetChecksum(v.data(), v.size()) == 0;
}

void udpRoundTrip() {
  for (auto [from, to] : {std::pair{at("192.0.2.1", 53), at("10.0.0.2", 40000)},
                          std::pair{at("2001:db8::1", 443), at("fd00::2", 40001)}}) {
    for (size_t size : {0u, 1u, 7u, 1200u, 9000u}) {
      const std::vector<uint8_t> payload(size, 0xab);
      const auto bytes = buildUdp(from, to, payload.data(), size);
      Packet p;
      CHECK(parsePacket(bytes.data(), bytes.size(), &p));
      CHECK(p.protocol == IPPROTO_UDP && !p.fragment);
      CHECK(p.flow.local == from && p.flow.remote == to);
      CHECK(p.transportLength == size + 8);
      CHECK(transportChecksumOk(p));
      if (!from.ip.v6) CHECK(internetChecksum(bytes.data(), 20) == 0);
    }
  }
}

std::vector<uint8_t> syn(const Endpoint& from, const Endpoint& to) {
  // Reuse the reset builder for a TCP packet, then turn it into a SYN with a known sequence.
  Packet fake;
  fake.flow = {IPPROTO_TCP, to, from};
  uint8_t header[20] = {};
  fake.transport = header;
  auto bytes = buildTcpReset(fake);
  uint8_t* tcp = bytes.data() + (from.ip.v6 ? 40 : 20);
  tcp[4] = 0xff, tcp[5] = 0xff, tcp[6] = 0xff, tcp[7] = 0xff;
  tcp[13] = 0x02;
  return bytes;
}

void resetAnswersSyn() {
  for (auto [app, server] : {std::pair{at("10.0.0.2", 50000), at("192.0.2.1", 443)},
                             std::pair{at("fd00::2", 50000), at("2001:db8::1", 443)}}) {
    const auto bytes = syn(app, server);
    Packet p;
    CHECK(parsePacket(bytes.data(), bytes.size(), &p));
    CHECK(p.tcpSyn());
    const auto reply = buildTcpReset(p);
    Packet r;
    CHECK(parsePacket(reply.data(), reply.size(), &r));
    CHECK(r.flow.local == server && r.flow.remote == app);
    CHECK(r.transport[13] == 0x14);
    for (int i = 8; i < 12; ++i) CHECK(r.transport[i] == 0);  // 0xffffffff + 1 wraps
    CHECK(transportChecksumOk(r));
  }
}

void unreachableQuotesOriginal() {
  for (auto [app, server] : {std::pair{at("10.0.0.2", 5000), at("192.0.2.1", 443)},
                             std::pair{at("fd00::2", 5000), at("2001:db8::1", 443)}}) {
    const std::vector<uint8_t> payload(4000, 1);
    const auto bytes = buildUdp(app, server, payload.data(), payload.size());
    Packet p;
    CHECK(parsePacket(bytes.data(), bytes.size(), &p));
    const auto reply = buildUnreachable(p);
    CHECK(reply.size() <= (app.ip.v6 ? 1280u : 576u));
    Packet r;
    CHECK(parsePacket(reply.data(), reply.size(), &r));
    CHECK(r.flow.remote.ip == app.ip);
    CHECK(std::memcmp(r.transport + 8, bytes.data(), 28) == 0);
  }
}

void fragmentsAreFlagged() {
  auto bytes = buildUdp(at("10.0.0.2", 1), at("192.0.2.1", 2), nullptr, 0);
  bytes[6] = 0x20;  // more fragments
  Packet p;
  CHECK(parsePacket(bytes.data(), bytes.size(), &p) && p.fragment);
  bytes[6] = 0x40;  // don't fragment alone is a normal packet
  CHECK(parsePacket(bytes.data(), bytes.size(), &p) && !p.fragment);
}

void rejectsBadLengths() {
  const auto good = buildUdp(at("10.0.0.2", 1), at("192.0.2.1", 2), nullptr, 0);
  Packet p;
  for (size_t n = 0; n < good.size(); ++n) {
    const std::vector<uint8_t> cut(good.begin(), good.begin() + static_cast<long>(n));
    CHECK(!parsePacket(cut.data(), n, &p));  // address sanitizer checks the bounds
  }
  auto bad = good;
  bad[24] = 0xff;  // UDP length far beyond the packet
  CHECK(!parsePacket(bad.data(), bad.size(), &p));
}

void survivesRandomInput() {
  std::mt19937 random(1);
  for (int i = 0; i < 300'000; ++i) {
    std::vector<uint8_t> bytes(random() % 120);
    for (auto& b : bytes) b = static_cast<uint8_t>(random());
    if (!bytes.empty()) bytes[0] = i % 2 ? 0x45 : 0x60;
    if (bytes.size() > 6 && i % 3 == 0) {  // plausible lengths reach deeper code
      const size_t n = i % 2 ? bytes.size() : bytes.size() - std::min<size_t>(bytes.size(), 40);
      bytes[i % 2 ? 2 : 4] = 0;
      bytes[i % 2 ? 3 : 5] = static_cast<uint8_t>(n);
    }
    Packet p;
    if (parsePacket(bytes.data(), bytes.size(), &p) && !p.fragment &&
        p.protocol == IPPROTO_UDP) {
      buildUnreachable(p);
    }
  }
}

void parsesAddresses() {
  Endpoint e;
  CHECK(!parseEndpoint("example.com", 1, &e));
  CHECK(!parseEndpoint("", 1, &e));
  CHECK(parseEndpoint("fe80::1%lo", 53, &e) && e.scopeId != 0);
  sockaddr_storage address;
  toSockaddr(at("2001:db8::5", 99), &address);
  CHECK(fromSockaddr(address) == at("2001:db8::5", 99));
}

}  // namespace

int main() {
  RUN(udpRoundTrip);
  RUN(resetAnswersSyn);
  RUN(unreachableQuotesOriginal);
  RUN(fragmentsAreFlagged);
  RUN(rejectsBadLengths);
  RUN(survivesRandomInput);
  RUN(parsesAddresses);
}
