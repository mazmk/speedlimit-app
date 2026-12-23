#include "packet.h"

#include <arpa/inet.h>
#include <net/if.h>
#include <netinet/in.h>

#include <algorithm>

namespace speedbreaker {

namespace {

constexpr size_t kIpv4Header = 20;
constexpr size_t kIpv6Header = 40;
constexpr size_t kMaxQuotedV4 = 548;   // RFC 1812: keep ICMP errors within 576 bytes
constexpr size_t kMaxQuotedV6 = 1232;  // RFC 4443: keep ICMPv6 errors within 1280 bytes

uint16_t read16(const uint8_t* p) { return static_cast<uint16_t>(p[0] << 8 | p[1]); }
uint32_t read32(const uint8_t* p) {
  return static_cast<uint32_t>(p[0]) << 24 | static_cast<uint32_t>(p[1]) << 16 |
         static_cast<uint32_t>(p[2]) << 8 | p[3];
}
void write16(uint8_t* p, size_t v) {
  p[0] = static_cast<uint8_t>(v >> 8);
  p[1] = static_cast<uint8_t>(v);
}
void write32(uint8_t* p, uint32_t v) {
  write16(p, v >> 16);
  write16(p + 2, v & 0xffff);
}

uint32_t addBytes(uint32_t sum, const uint8_t* data, size_t length) {
  for (; length > 1; data += 2, length -= 2) {
    sum += read16(data);
    if (sum >> 31) sum = (sum & 0xffff) + (sum >> 16);
  }
  if (length != 0) sum += static_cast<uint32_t>(data[0]) << 8;
  return sum;
}

// Writes the IP header and returns the offset of the transport header.
size_t writeIpHeader(std::vector<uint8_t>& packet, const IpAddress& from, const IpAddress& to,
                     uint8_t protocol) {
  uint8_t* p = packet.data();
  if (from.v6) {
    p[0] = 0x60;
    write16(p + 4, packet.size() - kIpv6Header);
    p[6] = protocol;
    p[7] = 64;
    std::memcpy(p + 8, from.bytes, 16);
    std::memcpy(p + 24, to.bytes, 16);
    return kIpv6Header;
  }
  p[0] = 0x45;
  write16(p + 2, packet.size());
  write16(p + 6, 0x4000);  // don't fragment, so an ID of zero is allowed
  p[8] = 64;
  p[9] = protocol;
  std::memcpy(p + 12, from.bytes, 4);
  std::memcpy(p + 16, to.bytes, 4);
  write16(p + 10, internetChecksum(p, kIpv4Header));
  return kIpv4Header;
}

uint32_t pseudoHeader(const IpAddress& from, const IpAddress& to, uint8_t protocol, size_t length) {
  uint32_t sum = addBytes(0, from.bytes, from.size());
  sum = addBytes(sum, to.bytes, to.size());
  return sum + protocol + static_cast<uint32_t>(length >> 16) +
         static_cast<uint32_t>(length & 0xffff);
}

size_t headerSize(const IpAddress& ip) { return ip.v6 ? kIpv6Header : kIpv4Header; }

}  // namespace

size_t FlowKeyHash::operator()(const FlowKey& k) const {
  uint64_t h = 1469598103934665603ULL ^ k.protocol;
  const auto mix = [&h](const Endpoint& e) {
    uint64_t parts[2];
    std::memcpy(parts, e.ip.bytes, 16);
    for (uint64_t v : {parts[0], parts[1], static_cast<uint64_t>(e.port)}) {
      h = (h ^ v) * 1099511628211ULL;
      h ^= h >> 29;
    }
  };
  mix(k.local);
  mix(k.remote);
  return static_cast<size_t>(h);
}

bool parseEndpoint(const std::string& ip, uint16_t port, Endpoint* out) {
  *out = Endpoint{};
  out->port = port;
  const size_t percent = ip.find('%');
  const std::string address = ip.substr(0, percent);
  if (inet_pton(AF_INET, address.c_str(), out->ip.bytes) == 1) return true;
  if (inet_pton(AF_INET6, address.c_str(), out->ip.bytes) != 1) return false;
  out->ip.v6 = true;
  if (percent != std::string::npos) {
    out->scopeId = if_nametoindex(ip.substr(percent + 1).c_str());
  }
  return true;
}

socklen_t toSockaddr(const Endpoint& endpoint, sockaddr_storage* out) {
  std::memset(out, 0, sizeof(*out));
  if (endpoint.ip.v6) {
    auto* in6 = reinterpret_cast<sockaddr_in6*>(out);
    in6->sin6_family = AF_INET6;
    in6->sin6_port = htons(endpoint.port);
    in6->sin6_scope_id = endpoint.scopeId;
    std::memcpy(&in6->sin6_addr, endpoint.ip.bytes, 16);
    return sizeof(sockaddr_in6);
  }
  auto* in = reinterpret_cast<sockaddr_in*>(out);
  in->sin_family = AF_INET;
  in->sin_port = htons(endpoint.port);
  std::memcpy(&in->sin_addr, endpoint.ip.bytes, 4);
  return sizeof(sockaddr_in);
}

Endpoint fromSockaddr(const sockaddr_storage& address) {
  Endpoint e;
  if (address.ss_family == AF_INET6) {
    const auto& in6 = reinterpret_cast<const sockaddr_in6&>(address);
    e.ip.v6 = true;
    e.port = ntohs(in6.sin6_port);
    std::memcpy(e.ip.bytes, &in6.sin6_addr, 16);
  } else {
    const auto& in = reinterpret_cast<const sockaddr_in&>(address);
    e.port = ntohs(in.sin_port);
    std::memcpy(e.ip.bytes, &in.sin_addr, 4);
  }
  return e;
}

bool Packet::tcpSyn() const {
  constexpr uint8_t kSyn = 0x02, kRst = 0x04, kAck = 0x10;
  return (transport[13] & (kSyn | kRst | kAck)) == kSyn;
}

uint32_t Packet::tcpSequence() const { return read32(transport + 4); }

bool parsePacket(const uint8_t* data, size_t length, Packet* out) {
  *out = Packet{};
  if (length < 1) return false;
  size_t offset;
  const uint8_t version = data[0] >> 4;
  FlowKey& flow = out->flow;
  if (version == 4) {
    if (length < kIpv4Header) return false;
    const size_t header = static_cast<size_t>(data[0] & 0x0f) * 4;
    const size_t total = read16(data + 2);
    if (header < kIpv4Header || total < header || total > length) return false;
    length = total;
    out->fragment = (read16(data + 6) & 0x3fff) != 0;  // more fragments, or a fragment offset
    out->protocol = data[9];
    std::memcpy(flow.local.ip.bytes, data + 12, 4);
    std::memcpy(flow.remote.ip.bytes, data + 16, 4);
    offset = header;
  } else if (version == 6) {
    if (length < kIpv6Header) return false;
    const size_t total = kIpv6Header + read16(data + 4);
    if (total > length) return false;
    length = total;
    flow.local.ip.v6 = flow.remote.ip.v6 = true;
    std::memcpy(flow.local.ip.bytes, data + 8, 16);
    std::memcpy(flow.remote.ip.bytes, data + 24, 16);
    uint8_t next = data[6];
    offset = kIpv6Header;
    // Skip hop-by-hop, routing and destination options.
    while (next == IPPROTO_HOPOPTS || next == IPPROTO_ROUTING || next == IPPROTO_DSTOPTS) {
      if (offset + 8 > length) return false;
      next = data[offset];
      offset += (static_cast<size_t>(data[offset + 1]) + 1) * 8;
      if (offset > length) return false;
    }
    out->fragment = next == IPPROTO_FRAGMENT;
    out->protocol = next;
  } else {
    return false;
  }

  out->data = data;
  out->length = length;
  out->transport = data + offset;
  out->transportLength = length - offset;
  flow.protocol = out->protocol;
  if (out->fragment) return true;

  switch (out->protocol) {
    case IPPROTO_TCP:
      if (out->transportLength < 20) return false;
      break;
    case IPPROTO_UDP: {
      if (out->transportLength < 8) return false;
      const size_t udpLength = read16(out->transport + 4);
      if (udpLength < 8 || udpLength > out->transportLength) return false;
      out->transportLength = udpLength;
      break;
    }
    case IPPROTO_ICMP:
    case IPPROTO_ICMPV6:
      if (out->transportLength < 8) return false;
      flow.local.port = read16(out->transport + 4);  // echo identifier
      return true;
    default:
      return true;
  }
  flow.local.port = read16(out->transport);
  flow.remote.port = read16(out->transport + 2);
  return true;
}

uint16_t internetChecksum(const uint8_t* data, size_t length, uint32_t sum) {
  sum = addBytes(sum, data, length);
  while (sum >> 16) sum = (sum & 0xffff) + (sum >> 16);
  return static_cast<uint16_t>(~sum);
}

std::vector<uint8_t> buildUdp(const Endpoint& from, const Endpoint& to, const uint8_t* payload,
                              size_t length) {
  std::vector<uint8_t> packet(headerSize(from.ip) + 8 + length);
  uint8_t* udp = packet.data() + writeIpHeader(packet, from.ip, to.ip, IPPROTO_UDP);
  write16(udp, from.port);
  write16(udp + 2, to.port);
  write16(udp + 4, 8 + length);
  if (length != 0) std::memcpy(udp + 8, payload, length);
  const uint16_t sum = internetChecksum(
      udp, 8 + length, pseudoHeader(from.ip, to.ip, IPPROTO_UDP, 8 + length));
  write16(udp + 6, sum == 0 ? 0xffff : sum);
  return packet;
}

std::vector<uint8_t> buildIcmp(const IpAddress& from, const IpAddress& to, const uint8_t* message,
                               size_t length) {
  const auto protocol = static_cast<uint8_t>(from.v6 ? int{IPPROTO_ICMPV6} : int{IPPROTO_ICMP});
  std::vector<uint8_t> packet(headerSize(from) + length);
  uint8_t* icmp = packet.data() + writeIpHeader(packet, from, to, protocol);
  std::memcpy(icmp, message, length);
  write16(icmp + 2, 0);
  const uint32_t seed = from.v6 ? pseudoHeader(from, to, protocol, length) : 0;
  write16(icmp + 2, internetChecksum(icmp, length, seed));
  return packet;
}

std::vector<uint8_t> buildTcpReset(const Packet& syn) {
  const Endpoint& from = syn.flow.remote;
  const Endpoint& to = syn.flow.local;
  std::vector<uint8_t> packet(headerSize(from.ip) + 20);
  uint8_t* tcp = packet.data() + writeIpHeader(packet, from.ip, to.ip, IPPROTO_TCP);
  write16(tcp, from.port);
  write16(tcp + 2, to.port);
  write32(tcp + 8, syn.tcpSequence() + 1);
  tcp[12] = 5 << 4;
  tcp[13] = 0x14;  // RST | ACK
  write16(tcp + 16, internetChecksum(tcp, 20, pseudoHeader(from.ip, to.ip, IPPROTO_TCP, 20)));
  return packet;
}

std::vector<uint8_t> buildUnreachable(const Packet& original) {
  const bool v6 = original.flow.local.ip.v6;
  const size_t quoted = std::min(original.length, v6 ? kMaxQuotedV6 : kMaxQuotedV4);
  std::vector<uint8_t> message(8 + quoted);
  message[0] = v6 ? 1 : 3;
  message[1] = v6 ? 4 : 3;
  std::memcpy(message.data() + 8, original.data, quoted);
  return buildIcmp(original.flow.remote.ip, original.flow.local.ip, message.data(),
                   message.size());
}

}  // namespace speedbreaker
