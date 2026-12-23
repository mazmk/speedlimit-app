// Parsing and building of the few packet types the engine handles itself. TCP is left to lwIP.
#pragma once

#include <sys/socket.h>

#include <cstddef>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

namespace speedbreaker {

struct IpAddress {
  uint8_t bytes[16] = {};
  bool v6 = false;

  size_t size() const { return v6 ? 16 : 4; }
  bool operator==(const IpAddress& o) const {
    return v6 == o.v6 && std::memcmp(bytes, o.bytes, 16) == 0;
  }
};

struct Endpoint {
  IpAddress ip;
  uint16_t port = 0;     // host order. For ICMP echo, the identifier
  uint32_t scopeId = 0;  // only for link-local IPv6 DNS servers

  bool operator==(const Endpoint& o) const { return port == o.port && ip == o.ip; }
};

struct FlowKey {
  uint8_t protocol = 0;
  Endpoint local;   // the app's side
  Endpoint remote;  // the internet side, as the app sees it

  bool operator==(const FlowKey& o) const {
    return protocol == o.protocol && local == o.local && remote == o.remote;
  }
};

struct FlowKeyHash {
  size_t operator()(const FlowKey& k) const;
};

// Accepts "1.2.3.4", "2001:db8::1" and "fe80::1%wlan0".
bool parseEndpoint(const std::string& ip, uint16_t port, Endpoint* out);
socklen_t toSockaddr(const Endpoint& endpoint, sockaddr_storage* out);
Endpoint fromSockaddr(const sockaddr_storage& address);

struct Packet {
  const uint8_t* data = nullptr;  // start of the IP header
  size_t length = 0;
  uint8_t protocol = 0;
  bool fragment = false;
  FlowKey flow;
  const uint8_t* transport = nullptr;  // TCP, UDP or ICMP header
  size_t transportLength = 0;

  bool tcpSyn() const;  // SYN without ACK: a new connection
  uint32_t tcpSequence() const;
};

// Returns false for anything malformed or not understood. Every length is checked, because the
// contents come from other apps.
bool parsePacket(const uint8_t* data, size_t length, Packet* out);

uint16_t internetChecksum(const uint8_t* data, size_t length, uint32_t sum = 0);

// Builders return a complete IP packet addressed to the app.
std::vector<uint8_t> buildUdp(const Endpoint& from, const Endpoint& to, const uint8_t* payload,
                              size_t length);
// `message` is a full ICMP or ICMPv6 message. Its checksum is recomputed.
std::vector<uint8_t> buildIcmp(const IpAddress& from, const IpAddress& to, const uint8_t* message,
                               size_t length);
// Refuses a connection attempt.
std::vector<uint8_t> buildTcpReset(const Packet& syn);
// Tells the sender of a UDP packet that it was refused ("port unreachable").
std::vector<uint8_t> buildUnreachable(const Packet& original);

}  // namespace speedbreaker
