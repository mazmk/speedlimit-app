// The packet engine: reads IP packets from a tunnel, ends each flow in user space, applies the
// rules and the shaper, and relays the data through ordinary sockets.
//
// One thread owns all flow state. The public methods are thread-safe and post work to it.
#pragma once

#include <cstdint>
#include <memory>
#include <string>
#include <unordered_map>
#include <vector>

#include "packet.h"
#include "shaper.h"

namespace speedbreaker {

constexpr int kUnknownUid = -1;

struct AppRule {
  bool blocked = false;
  Rate down = kUnlimited;
  Rate up = kUnlimited;
};

struct Rules {
  Rate globalDown = kUnlimited;
  Rate globalUp = kUnlimited;
  std::unordered_map<int, AppRule> apps;  // by UID
};

struct AppStats {
  int uid = kUnknownUid;
  uint64_t downBytes = 0;  // payload delivered to the app
  uint64_t upBytes = 0;    // payload sent to the internet
  uint64_t refused = 0;    // connections or packets refused because the app is blocked
};

struct Stats {
  std::vector<AppStats> apps;
  uint64_t droppedDatagrams = 0;  // UDP over the limit
  uint32_t tcpFlows = 0;
  uint32_t udpFlows = 0;
};

// What the engine needs from the platform. Called from engine-owned threads.
class Platform {
 public:
  virtual ~Platform() = default;
  // The UID that owns a flow, or kUnknownUid. May block briefly.
  virtual int lookupUid(const FlowKey& flow) = 0;
  // Keeps a socket out of the tunnel. False if that failed, and the socket must not be used.
  virtual bool protect(int fd) = 0;
  // The engine can't continue. It has stopped forwarding, and the tunnel must be closed.
  virtual void onFatal(const std::string& reason) = 0;
  // Called on every engine-owned thread when it starts and ends.
  virtual void onThreadStart() {}
  virtual void onThreadStop() {}
};

struct EngineConfig {
  int tunFd = -1;  // non-blocking. The engine takes ownership
  int mtu = 1500;
  // Apps send DNS to these addresses inside the tunnel. The engine forwards to `dnsServers`, so a
  // network change doesn't need a new tunnel.
  std::vector<std::string> virtualDns;
  std::vector<std::string> dnsServers;
  Rules rules;
};

class Engine {
 public:
  // At most one Engine may run at a time, because lwIP keeps global state.
  Engine(EngineConfig config, std::unique_ptr<Platform> platform);
  ~Engine();  // stops, resets all flows and closes the tunnel descriptor

  Engine(const Engine&) = delete;
  Engine& operator=(const Engine&) = delete;

  // Applies at once: existing flows move to the new limits, and flows of blocked apps are reset.
  void setRules(Rules rules);
  // Moves to a new tunnel without losing flows, and closes the old descriptor.
  void replaceTunnel(int tunFd);
  // Updates the DNS servers. If the device moved to another network, `resetFlows` ends the flows
  // whose sockets belonged to the old one, so that apps reconnect straight away.
  void onNetworkChanged(std::vector<std::string> dnsServers, bool resetFlows);
  // Returns false if the engine didn't answer in time, which means it is stalled or stopped.
  bool stats(Stats* out, int timeoutMs);

 private:
  class Impl;
  std::unique_ptr<Impl> impl_;
};

}  // namespace speedbreaker
