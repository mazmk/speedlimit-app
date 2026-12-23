// Runs the real engine on Linux, for e2e_test.py. Needs root.
//
// The "phone" is a network namespace whose default route is a tunnel created here. The engine's own
// sockets are opened in the namespace this process was started in. Apps are told apart by the UID
// that owns the socket, which is read from /proc because Linux has no getConnectionOwnerUid().
//
// Usage: tunnel_host <pid inside the phone namespace> <tunnel name> <mtu> <dns server>
// Commands on standard input, one per line, each answered with one line:
//   rules <global down> <global up> [<uid>:block | <uid>:<down>:<up>]...    (bytes/s, 0 = unlimited)
//   stats | network | open <tunnel name> | swap | quit
#include <arpa/inet.h>
#include <fcntl.h>
#include <linux/if_tun.h>
#include <net/if.h>
#include <netinet/in.h>
#include <sched.h>
#include <sys/ioctl.h>
#include <unistd.h>

#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <sstream>

#include "../engine/engine.h"

using namespace speedbreaker;

namespace {

[[noreturn]] void die(const char* what) {
  std::perror(what);
  std::exit(2);
}

int openTunnel(const std::string& pid, const std::string& name) {
  const int own = open("/proc/self/ns/net", O_RDONLY | O_CLOEXEC);
  const int phone = open(("/proc/" + pid + "/ns/net").c_str(), O_RDONLY | O_CLOEXEC);
  if (own < 0 || phone < 0 || setns(phone, CLONE_NEWNET) != 0) die("setns");
  const int fd = open("/dev/net/tun", O_RDWR | O_NONBLOCK | O_CLOEXEC);
  ifreq request{};
  request.ifr_flags = IFF_TUN | IFF_NO_PI;
  std::snprintf(request.ifr_name, IFNAMSIZ, "%s", name.c_str());
  if (fd < 0 || ioctl(fd, TUNSETIFF, &request) != 0) die("tun");
  if (setns(own, CLONE_NEWNET) != 0) die("setns");
  close(own);
  close(phone);
  return fd;
}

// Reads "0100007F:0050" or the IPv6 equivalent, as /proc/net prints it.
Endpoint parseProcAddress(const std::string& text) {
  Endpoint e;
  const size_t colon = text.find(':');
  e.ip.v6 = colon == 32;
  for (size_t word = 0; word < colon / 8; ++word) {
    const auto value =
        static_cast<uint32_t>(std::strtoul(text.substr(word * 8, 8).c_str(), nullptr, 16));
    std::memcpy(e.ip.bytes + word * 4, &value, 4);
  }
  e.port = static_cast<uint16_t>(std::strtoul(text.substr(colon + 1).c_str(), nullptr, 16));
  return e;
}

class HostPlatform : public Platform {
 public:
  explicit HostPlatform(std::string pid) : pid_(std::move(pid)) {}

  int lookupUid(const FlowKey& flow) override {
    const bool tcp = flow.protocol == IPPROTO_TCP;
    int wildcard = kUnknownUid;
    std::ifstream table("/proc/" + pid_ + "/net/" + (tcp ? "tcp" : "udp") +
                        (flow.local.ip.v6 ? "6" : ""));
    std::string line;
    std::getline(table, line);
    while (std::getline(table, line)) {
      std::istringstream fields(line);
      std::string slot, local, remote, state, queues, timer, retransmits;
      int uid;
      fields >> slot >> local >> remote >> state >> queues >> timer >> retransmits >> uid;
      const Endpoint localEnd = parseProcAddress(local);
      if (localEnd.port != flow.local.port) continue;
      if (parseProcAddress(remote) == flow.remote) return uid;
      if (!tcp && parseProcAddress(remote).port == 0) wildcard = uid;
    }
    return wildcard;
  }
  bool protect(int) override { return true; }
  void onFatal(const std::string& reason) override {
    std::cerr << "fatal: " << reason << std::endl;
  }

 private:
  std::string pid_;
};

Rules parseRules(std::istringstream& in) {
  Rules rules;
  in >> rules.globalDown >> rules.globalUp;
  std::string item;
  while (in >> item) {
    const int uid = std::stoi(item);
    const std::string rest = item.substr(item.find(':') + 1);
    AppRule rule;
    if (rest == "block") {
      rule.blocked = true;
    } else {
      rule.down = std::stoll(rest);
      rule.up = std::stoll(rest.substr(rest.find(':') + 1));
    }
    rules.apps[uid] = rule;
  }
  return rules;
}

}  // namespace

int main(int argc, char** argv) {
  if (argc != 5) {
    std::cerr << "usage: tunnel_host <pid> <tunnel> <mtu> <dns server>\n";
    return 2;
  }
  const std::string pid = argv[1], tunnel = argv[2], dns = argv[4];
  EngineConfig config;
  config.tunFd = openTunnel(pid, tunnel);
  config.mtu = std::atoi(argv[3]);
  config.virtualDns = {"10.111.222.2", "10.111.222.3"};
  config.dnsServers = {dns};
  Engine engine(std::move(config), std::make_unique<HostPlatform>(pid));
  std::cout << "ready" << std::endl;

  int nextTunnel = -1;
  std::string line;
  while (std::getline(std::cin, line)) {
    std::istringstream in(line);
    std::string command;
    in >> command;
    if (command == "rules") {
      engine.setRules(parseRules(in));
    } else if (command == "network") {
      engine.onNetworkChanged({dns}, true);
    } else if (command == "open") {
      std::string name;
      in >> name;
      nextTunnel = openTunnel(pid, name);
    } else if (command == "swap") {
      engine.replaceTunnel(nextTunnel);
    } else if (command == "quit") {
      break;
    }
    Stats stats;
    if (!engine.stats(&stats, 5000)) {
      std::cout << "stalled" << std::endl;
      continue;
    }
    std::cout << "ok tcp=" << stats.tcpFlows << " udp=" << stats.udpFlows
              << " dropped=" << stats.droppedDatagrams;
    for (const auto& app : stats.apps) {
      std::cout << " " << app.uid << ":" << app.downBytes << ":" << app.upBytes << ":"
                << app.refused;
    }
    std::cout << std::endl;
  }
}
