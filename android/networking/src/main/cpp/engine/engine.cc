#include "engine.h"

#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <sys/epoll.h>
#include <sys/eventfd.h>
#include <sys/socket.h>
#include <sys/timerfd.h>
#include <sys/uio.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <deque>
#include <functional>
#include <future>
#include <mutex>
#include <thread>

#include "lwip/init.h"
#include "lwip/ip.h"
#include "lwip/netif.h"
#include "lwip/priv/tcp_priv.h"
#include "lwip/tcp.h"

extern "C" u32_t sys_now(void) {
  timespec t{};
  clock_gettime(CLOCK_MONOTONIC, &t);
  return static_cast<u32_t>(t.tv_sec * 1000 + t.tv_nsec / 1'000'000);
}

// lwIP asks for its timer here. The engine checks for itself, see tcpTimerNeeded().
extern "C" void tcp_timer_needed(void) {}

namespace speedbreaker {

namespace {

constexpr size_t kMaxPacket = 65536;
constexpr int kTunBatch = 64;                   // packets read before serving other work
constexpr size_t kShaperBudget = 512 * 1024;    // bytes moved before serving other work
constexpr size_t kMaxTcpFlows = 1024;
constexpr size_t kMaxUdpFlows = 1024;
constexpr size_t kMaxBufferedUpload = 32 * 1024 * 1024;
constexpr int kResolverThreads = 2;

constexpr Nanos kTcpTimer = TCP_TMR_INTERVAL * kMillis;
constexpr Nanos kSweep = 2 * kSecond;
constexpr Nanos kConnectTimeout = 60 * kSecond;
constexpr Nanos kHandshakeTimeout = 20 * kSecond;
constexpr Nanos kUdpIdle = 60 * kSecond;
constexpr Nanos kDnsIdle = 10 * kSecond;
constexpr Nanos kRefusedMemory = 5 * kSecond;
constexpr Nanos kReverifyAfter = 5 * kSecond;   // a local UDP port may have a new owner by then
constexpr Nanos kUnresolvedMemory = 30 * kSecond;

constexpr double kDatagramQueueSeconds = 0.150;
constexpr size_t kMinDatagramQueue = 12'000;
constexpr size_t kUnlimitedDatagramQueue = 512 * 1024;
constexpr Nanos kMaxDatagramAge = 500 * kMillis;
constexpr size_t kMaxRemotesPerSocket = 256;

constexpr uint16_t kDnsPort = 53;
constexpr Rate kDnsBypassRate = 4000;           // DNS above this waits like everything else
constexpr size_t kDnsBypassBurst = 8000;

Nanos monotonicNow() {
  timespec t{};
  clock_gettime(CLOCK_MONOTONIC, &t);
  return static_cast<Nanos>(t.tv_sec) * kSecond + t.tv_nsec;
}

ip_addr_t toLwip(const IpAddress& ip) {
  ip_addr_t out;
  std::memset(&out, 0, sizeof(out));
  if (ip.v6) {
    std::memcpy(ip_2_ip6(&out)->addr, ip.bytes, 16);
    IP_SET_TYPE(&out, IPADDR_TYPE_V6);
  } else {
    std::memcpy(&ip_2_ip4(&out)->addr, ip.bytes, 4);
    IP_SET_TYPE(&out, IPADDR_TYPE_V4);
  }
  return out;
}

IpAddress fromLwip(const ip_addr_t& ip) {
  IpAddress out;
  out.v6 = IP_IS_V6(&ip);
  if (out.v6) {
    std::memcpy(out.bytes, ip_2_ip6(&ip)->addr, 16);
  } else {
    std::memcpy(out.bytes, &ip_2_ip4(&ip)->addr, 4);
  }
  return out;
}

FlowKey keyOf(const tcp_pcb* pcb) {
  FlowKey key;
  key.protocol = IPPROTO_TCP;
  key.local.ip = fromLwip(pcb->remote_ip);  // lwIP plays the server, so its remote is the app
  key.local.port = pcb->remote_port;
  key.remote.ip = fromLwip(pcb->local_ip);
  key.remote.port = pcb->local_port;
  return key;
}

bool wouldBlock(int error) { return error == EAGAIN || error == EWOULDBLOCK || error == EINTR; }

}  // namespace

class Engine::Impl {
 public:
  Impl(EngineConfig config, std::unique_ptr<Platform> platform);
  ~Impl();

  void post(std::function<void()> command);
  bool stats(Stats* out, int timeoutMs);

  // The following run on the engine thread only.
  void applyRules(Rules rules);
  void swapTunnel(int fd);
  void changeNetwork(std::vector<std::string> dnsServers, bool resetFlows);

 private:
  // Anything registered with epoll.
  struct Handler {
    virtual ~Handler() = default;
    virtual void onEvents(uint32_t events) = 0;
  };
  template <typename F>
  struct FunctionHandler : Handler {
    explicit FunctionHandler(F f) : f(std::move(f)) {}
    void onEvents(uint32_t events) override { f(events); }
    F f;
  };

  // Forwards the shaper's calls for one direction of a flow to its owner.
  template <typename Owner, ShapedSource::Result (Owner::*Method)(size_t, Nanos)>
  struct Side : ShapedSource {
    explicit Side(Owner* owner) : owner(owner) {}
    Result transfer(size_t max, Nanos now) override { return (owner->*Method)(max, now); }
    Owner* owner;
  };

  struct Job {
    uint64_t id;
    FlowKey flow;
    int family = 0;  // 0: only look up the owner, no socket needed
  };
  struct JobResult {
    uint64_t id;
    int uid;
    int fd;
  };
  struct Resolvable {
    virtual ~Resolvable() = default;
    // Takes ownership of `fd`, which is -1 if no socket could be made.
    virtual void onResolved(int uid, int fd) = 0;
    uint64_t jobId = 0;
  };

  enum class Verdict { kAllow, kDrop, kRefuse };

  // One TCP connection. It ends the app's connection in lwIP and relays to a kernel socket.
  struct TcpFlow : Handler, Resolvable {
    enum class State { kResolving, kConnecting, kHandshaking, kOpen, kDead };

    TcpFlow(Impl* e, const Packet& synPacket)
        : engine(e), key(synPacket.flow), syn(synPacket.data, synPacket.data + synPacket.length) {}
    ~TcpFlow() override;

    void onResolved(int uid, int fd) override;
    void onEvents(uint32_t events) override;
    void onAccepted(tcp_pcb* accepted);
    void refuse();         // answers the pending SYN with a reset
    void kill();           // resets both sides
    void finishIfDone();
    void detachPcb();
    void releaseListener();
    void closeSocket(bool reset);
    void wakeDown();
    void wakeUp();
    ShapedSource::Result pullDown(size_t max, Nanos now);  // internet to app
    ShapedSource::Result pushUp(size_t max, Nanos now);    // app to internet

    static err_t onReceive(void* arg, tcp_pcb* pcb, pbuf* data, err_t error);
    static err_t onSent(void* arg, tcp_pcb* pcb, u16_t length);
    static void onError(void* arg, err_t error);

    Impl* engine;
    FlowKey key;
    std::vector<uint8_t> syn;
    State state = State::kResolving;
    Nanos stateSince = 0;
    int uid = kUnknownUid;
    int fd = -1;
    tcp_pcb* pcb = nullptr;
    bool holdsListener = false;
    pbuf* upload = nullptr;    // received from the app, not yet sent. At most TCP_WND bytes
    bool readable = false;
    bool writable = false;
    bool appFinished = false;     // the app sent FIN
    bool uploadClosed = false;    // and we passed it on
    bool remoteFinished = false;  // the server sent FIN
    bool downloadClosed = false;  // and we passed it on
    bool needsOutput = false;
    Side<TcpFlow, &TcpFlow::pullDown> down{this};
    Side<TcpFlow, &TcpFlow::pushUp> up{this};
  };

  struct Datagram {
    Endpoint peer;  // where to send it (upload), or where it came from (download)
    std::vector<uint8_t> payload;
    Nanos queuedAt;
  };

  struct DatagramQueue {
    std::deque<Datagram> items;
    size_t bytes = 0;
  };

  // One app-side UDP port, or one ping. It keeps one outside socket for all remotes, so that
  // peer-to-peer calls see a stable address. DNS flows are kept apart, one per server.
  struct UdpFlow : Handler, Resolvable {
    UdpFlow(Impl* e, const FlowKey& k) : engine(e), key(k) {}
    ~UdpFlow() override;

    void onPacket(const Packet& packet);
    void onResolved(int uid, int fd) override;
    void onEvents(uint32_t events) override;
    void send(const Endpoint& appRemote, const uint8_t* payload, size_t length);
    void enqueue(DatagramQueue& queue, bool isDownload, Datagram datagram);
    void transmit(const Datagram& datagram);  // to the internet
    void deliver(const Datagram& datagram);   // to the app
    void close();
    bool isDns() const { return key.protocol == IPPROTO_UDP && key.remote.port == kDnsPort; }
    ShapedSource::Result pullDown(size_t max, Nanos now);
    ShapedSource::Result pushUp(size_t max, Nanos now);
    ShapedSource::Result drain(DatagramQueue& queue, bool isDownload, size_t max, Nanos now);

    Impl* engine;
    FlowKey key;
    int uid = kUnknownUid;
    int fd = -1;
    bool resolving = false;
    bool refused = false;
    bool dead = false;
    Nanos createdAt = 0;
    Nanos lastActive = 0;
    Nanos lastUpload = 0;
    std::vector<Endpoint> verified;  // remotes whose owner lookup gave this flow's UID
    std::vector<std::vector<uint8_t>> pending;  // whole packets waiting for a lookup
    DatagramQueue downQueue;
    DatagramQueue upQueue;
    Side<UdpFlow, &UdpFlow::pullDown> down{this};
    Side<UdpFlow, &UdpFlow::pushUp> up{this};
  };

  struct Listener {
    tcp_pcb* pcb;
    int users;
  };

  void run();
  void resolverLoop();
  void submit(Resolvable* owner, const FlowKey& flow, int family);
  void drainResults();
  void drainCommands();
  void readTunnel();
  void handleTcp(const Packet& packet);
  void handleDatagram(const Packet& packet);
  void inputToLwip(const uint8_t* data, size_t length);
  void writeTunnel(const iovec* parts, int count);
  void writeTunnel(const std::vector<uint8_t>& packet);
  void flushTcp();
  void sweep();
  bool tcpTimerNeeded() const;
  void armTimer(Nanos at);
  void watch(int fd, uint32_t events, Handler* handler);
  void fail(const std::string& reason);

  Verdict judge(const FlowKey& flow, int uid);
  bool isBlocked(int uid) const;
  Endpoint outsideAddress(const Endpoint& appRemote) const;
  AppStats& counters(int uid);
  void killTcp(TcpFlow* flow);
  bool acquireListener(const Endpoint& at);
  void releaseListener(const Endpoint& at);

  static err_t output(netif* n, pbuf* p);
  static err_t output4(netif* n, pbuf* p, const ip4_addr_t*) { return output(n, p); }
  static err_t output6(netif* n, pbuf* p, const ip6_addr_t*) { return output(n, p); }
  static err_t initNetif(netif* n);
  static err_t onAccept(void* arg, tcp_pcb* pcb, err_t error);

  std::unique_ptr<Platform> platform_;
  int tunFd_;
  const int mtu_;
  int epollFd_ = -1;
  int wakeFd_ = -1;
  int timerFd_ = -1;
  Handler* tunnelHandler_ = nullptr;
  std::vector<uint8_t> buffer_ = std::vector<uint8_t>(kMaxPacket);

  std::vector<Endpoint> virtualDns_;
  std::vector<Endpoint> dnsServers_;
  Rules rules_;
  bool anyBlocked_ = false;
  Shaper downShaper_;
  Shaper upShaper_;
  TokenBucket dnsDown_{kDnsBypassBurst};
  TokenBucket dnsUp_{kDnsBypassBurst};
  Stats totals_;
  std::unordered_map<int, AppStats> counters_;

  netif netif_{};
  std::unordered_map<FlowKey, std::unique_ptr<TcpFlow>, FlowKeyHash> tcp_;
  std::unordered_map<FlowKey, std::unique_ptr<UdpFlow>, FlowKeyHash> udp_;
  std::unordered_map<FlowKey, Listener, FlowKeyHash> listeners_;
  std::unordered_map<FlowKey, Nanos, FlowKeyHash> unresolved_;
  std::vector<TcpFlow*> needOutput_;
  // Flows that ended during this loop turn. They are freed at the end of it, so that events
  // already fetched from epoll never point at freed memory.
  std::vector<std::unique_ptr<TcpFlow>> deadTcp_;
  std::vector<std::unique_ptr<UdpFlow>> deadUdp_;
  size_t bufferedUpload_ = 0;
  Nanos now_ = 0;
  Nanos nextTcpTimer_ = kNever;
  Nanos nextSweep_ = kNever;
  Nanos armedFor_ = kNever;

  std::unordered_map<uint64_t, Resolvable*> waiting_;
  uint64_t nextJobId_ = 1;

  std::mutex mutex_;  // guards the next four members
  std::vector<std::function<void()>> commands_;
  std::deque<Job> jobs_;
  std::vector<JobResult> results_;
  bool resolversStop_ = false;
  std::condition_variable jobsReady_;

  std::atomic<bool> running_{true};
  std::vector<std::thread> resolvers_;
  std::thread thread_;
};

// ---------------------------------------------------------------------------------------------
// Life cycle and event loop

Engine::Impl::Impl(EngineConfig config, std::unique_ptr<Platform> platform)
    : platform_(std::move(platform)), tunFd_(config.tunFd), mtu_(config.mtu) {
  static std::once_flag lwipReady;
  std::call_once(lwipReady, [] { lwip_init(); });

  epollFd_ = epoll_create1(EPOLL_CLOEXEC);
  wakeFd_ = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
  timerFd_ = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK | TFD_CLOEXEC);
  now_ = monotonicNow();

  for (const auto& ip : config.virtualDns) {
    Endpoint e;
    if (parseEndpoint(ip, kDnsPort, &e)) virtualDns_.push_back(e);
  }
  changeNetwork(std::move(config.dnsServers), false);
  dnsDown_.setRate(kDnsBypassRate, now_ - 10 * kSecond);
  dnsUp_.setRate(kDnsBypassRate, now_ - 10 * kSecond);
  applyRules(std::move(config.rules));

  for (int i = 0; i < kResolverThreads; ++i) resolvers_.emplace_back([this] { resolverLoop(); });
  thread_ = std::thread([this] {
    platform_->onThreadStart();
    run();
    platform_->onThreadStop();
  });
}

Engine::Impl::~Impl() {
  running_ = false;
  post([] {});
  thread_.join();
  {
    std::lock_guard<std::mutex> lock(mutex_);
    resolversStop_ = true;
  }
  jobsReady_.notify_all();
  for (auto& t : resolvers_) t.join();
  for (const auto& r : results_) {
    if (r.fd >= 0) ::close(r.fd);
  }
  for (int fd : {tunFd_, epollFd_, wakeFd_, timerFd_}) {
    if (fd >= 0) ::close(fd);
  }
}

void Engine::Impl::post(std::function<void()> command) {
  {
    std::lock_guard<std::mutex> lock(mutex_);
    commands_.push_back(std::move(command));
  }
  const uint64_t one = 1;
  (void)!::write(wakeFd_, &one, sizeof(one));
}

bool Engine::Impl::stats(Stats* out, int timeoutMs) {
  auto promise = std::make_shared<std::promise<Stats>>();
  auto future = promise->get_future();
  post([this, promise] {
    Stats s = totals_;
    s.tcpFlows = static_cast<uint32_t>(tcp_.size());
    s.udpFlows = static_cast<uint32_t>(udp_.size());
    for (const auto& entry : counters_) s.apps.push_back(entry.second);
    promise->set_value(std::move(s));
  });
  if (future.wait_for(std::chrono::milliseconds(timeoutMs)) != std::future_status::ready) {
    return false;
  }
  *out = future.get();
  return true;
}

void Engine::Impl::watch(int fd, uint32_t events, Handler* handler) {
  epoll_event event{};
  event.events = events;
  event.data.ptr = handler;
  epoll_ctl(epollFd_, EPOLL_CTL_ADD, fd, &event);
}

void Engine::Impl::armTimer(Nanos at) {
  if (at == armedFor_) return;
  armedFor_ = at;
  itimerspec spec{};
  if (at != kNever) {
    at = std::max<Nanos>(at, 1);  // zero would disarm it
    spec.it_value.tv_sec = at / kSecond;
    spec.it_value.tv_nsec = at % kSecond;
  }
  timerfd_settime(timerFd_, TFD_TIMER_ABSTIME, &spec, nullptr);
}

void Engine::Impl::fail(const std::string& reason) {
  if (!running_.exchange(false)) return;
  platform_->onFatal(reason);
}

void Engine::Impl::run() {
  ip4_addr_t address, mask, none;
  IP4_ADDR(&address, 192, 0, 2, 1);  // replaced for every packet, see inputToLwip()
  IP4_ADDR(&mask, 255, 255, 255, 255);
  ip4_addr_set_zero(&none);
  netif_add(&netif_, &address, &mask, &none, this, &Impl::initNetif, ip_input);
  netif_set_default(&netif_);
  netif_set_up(&netif_);
  netif_set_link_up(&netif_);

  bool tunnelReady = false;
  auto onTunnel = [&](uint32_t) { tunnelReady = true; };
  auto onWake = [&](uint32_t) {
    uint64_t ignored;
    (void)!::read(wakeFd_, &ignored, sizeof(ignored));
  };
  auto onTimer = [&](uint32_t) {
    uint64_t ignored;
    (void)!::read(timerFd_, &ignored, sizeof(ignored));
    armedFor_ = kNever;
  };
  FunctionHandler<decltype(onTunnel)> tunnelHandler(onTunnel);
  FunctionHandler<decltype(onWake)> wakeHandler(onWake);
  FunctionHandler<decltype(onTimer)> timerHandler(onTimer);
  tunnelHandler_ = &tunnelHandler;
  watch(tunFd_, EPOLLIN, &tunnelHandler);
  watch(wakeFd_, EPOLLIN, &wakeHandler);
  watch(timerFd_, EPOLLIN, &timerHandler);

  bool runAgain = false;
  epoll_event events[128];
  while (running_) {
    const int count = epoll_wait(epollFd_, events, 128, runAgain ? 0 : -1);
    if (count < 0 && errno != EINTR) {
      fail(std::string("epoll_wait: ") + std::strerror(errno));
      break;
    }
    now_ = monotonicNow();
    for (int i = 0; i < count; ++i) {
      static_cast<Handler*>(events[i].data.ptr)->onEvents(events[i].events);
    }
    drainCommands();
    drainResults();
    if (tunnelReady) {
      tunnelReady = false;
      readTunnel();
    }
    flushTcp();
    runAgain = upShaper_.run(now_, kShaperBudget);
    runAgain |= downShaper_.run(now_, kShaperBudget);
    flushTcp();

    if (now_ >= nextTcpTimer_) {
      tcp_tmr();
      nextTcpTimer_ = kNever;
    }
    if (nextTcpTimer_ == kNever && tcpTimerNeeded()) nextTcpTimer_ = now_ + kTcpTimer;
    if (now_ >= nextSweep_) {
      sweep();
      nextSweep_ = kNever;
    }
    if (nextSweep_ == kNever && !(tcp_.empty() && udp_.empty() && unresolved_.empty())) {
      nextSweep_ = now_ + kSweep;
    }
    deadTcp_.clear();
    deadUdp_.clear();
    armTimer(std::min({nextTcpTimer_, nextSweep_, upShaper_.nextWake(now_),
                       downShaper_.nextWake(now_)}));
  }

  std::vector<TcpFlow*> open;
  for (auto& entry : tcp_) open.push_back(entry.second.get());
  for (TcpFlow* flow : open) flow->kill();
  deadTcp_.clear();
  udp_.clear();
  deadUdp_.clear();
  // Connections that lwIP was still closing on its own.
  while (tcp_active_pcbs != nullptr) tcp_abort(tcp_active_pcbs);
  while (tcp_tw_pcbs != nullptr) tcp_abort(tcp_tw_pcbs);
  netif_remove(&netif_);
}

void Engine::Impl::drainCommands() {
  std::vector<std::function<void()>> commands;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    commands.swap(commands_);
  }
  for (auto& command : commands) command();
}

// lwIP needs its timer only for retransmission, zero-window probes, delayed ACKs and connections
// that are opening or closing. Idle connections must not wake the phone four times a second.
bool Engine::Impl::tcpTimerNeeded() const {
  if (tcp_tw_pcbs != nullptr) return true;
  for (const tcp_pcb* p = tcp_active_pcbs; p != nullptr; p = p->next) {
    if (p->state != ESTABLISHED && p->state != CLOSE_WAIT) return true;
    if (p->unacked != nullptr || p->unsent != nullptr || p->refused_data != nullptr) return true;
    if (p->flags & (TF_ACK_DELAY | TF_CLOSEPEND)) return true;
  }
  return false;
}

void Engine::Impl::sweep() {
  std::vector<TcpFlow*> stuck;
  for (auto& [key, flow] : tcp_) {
    const Nanos age = now_ - flow->stateSince;
    if ((flow->state == TcpFlow::State::kConnecting && age > kConnectTimeout) ||
        (flow->state == TcpFlow::State::kHandshaking && age > kHandshakeTimeout)) {
      stuck.push_back(flow.get());
    }
  }
  for (TcpFlow* flow : stuck) {
    if (flow->state == TcpFlow::State::kConnecting) {
      flow->refuse();
    } else {
      flow->kill();
    }
  }

  std::vector<UdpFlow*> idle;
  for (auto& [key, flow] : udp_) {
    const Nanos quiet = now_ - flow->lastActive;
    const bool expired = flow->refused ? now_ - flow->createdAt > kRefusedMemory
                                       : quiet > (flow->isDns() ? kDnsIdle : kUdpIdle);
    if (expired && !flow->resolving) idle.push_back(flow.get());
  }
  for (UdpFlow* flow : idle) flow->close();

  for (auto it = unresolved_.begin(); it != unresolved_.end();) {
    it = now_ - it->second > kUnresolvedMemory ? unresolved_.erase(it) : std::next(it);
  }
}

// ---------------------------------------------------------------------------------------------
// Owner lookup and socket creation, on helper threads because both are calls into the system

void Engine::Impl::submit(Resolvable* owner, const FlowKey& flow, int family) {
  owner->jobId = nextJobId_++;
  waiting_[owner->jobId] = owner;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    jobs_.push_back({owner->jobId, flow, family});
  }
  jobsReady_.notify_one();
}

void Engine::Impl::resolverLoop() {
  platform_->onThreadStart();
  while (true) {
    Job job;
    {
      std::unique_lock<std::mutex> lock(mutex_);
      jobsReady_.wait(lock, [this] { return resolversStop_ || !jobs_.empty(); });
      if (resolversStop_) break;
      job = jobs_.front();
      jobs_.pop_front();
    }
    JobResult result{job.id, kUnknownUid, -1};
    const uint8_t protocol = job.flow.protocol;
    if (protocol == IPPROTO_TCP || protocol == IPPROTO_UDP) {
      result.uid = platform_->lookupUid(job.flow);
    }
    if (job.family != 0) {
      const int type = protocol == IPPROTO_TCP ? SOCK_STREAM : SOCK_DGRAM;
      result.fd = ::socket(job.family, type | SOCK_NONBLOCK | SOCK_CLOEXEC, protocol);
      if (result.fd >= 0 && !platform_->protect(result.fd)) {
        ::close(result.fd);
        result.fd = -1;
      }
    }
    {
      std::lock_guard<std::mutex> lock(mutex_);
      results_.push_back(result);
    }
    const uint64_t one = 1;
    (void)!::write(wakeFd_, &one, sizeof(one));
  }
  platform_->onThreadStop();
}

void Engine::Impl::drainResults() {
  std::vector<JobResult> results;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    results.swap(results_);
  }
  for (const JobResult& r : results) {
    const auto it = waiting_.find(r.id);
    if (it == waiting_.end()) {
      if (r.fd >= 0) ::close(r.fd);
      continue;
    }
    Resolvable* owner = it->second;
    waiting_.erase(it);
    owner->jobId = 0;
    owner->onResolved(r.uid, r.fd);
  }
}

// ---------------------------------------------------------------------------------------------
// Rules

bool Engine::Impl::isBlocked(int uid) const {
  const auto it = rules_.apps.find(uid);
  return it != rules_.apps.end() && it->second.blocked;
}

// Unidentified flows are fine unless an app is blocked. Then the first try is dropped and the
// owner is looked up again on the retry, so that a blocked app can't slip through.
Engine::Impl::Verdict Engine::Impl::judge(const FlowKey& flow, int uid) {
  if (uid != kUnknownUid) return isBlocked(uid) ? Verdict::kRefuse : Verdict::kAllow;
  if (!anyBlocked_) return Verdict::kAllow;
  const auto [it, firstTime] = unresolved_.emplace(flow, now_);
  (void)it;
  return firstTime ? Verdict::kDrop : Verdict::kRefuse;
}

void Engine::Impl::applyRules(Rules rules) {
  rules_ = std::move(rules);
  std::unordered_map<int, Rate> down, up;
  anyBlocked_ = false;
  for (const auto& [uid, rule] : rules_.apps) {
    down[uid] = rule.down;
    up[uid] = rule.up;
    anyBlocked_ |= rule.blocked;
  }
  downShaper_.setGlobalRate(rules_.globalDown, now_);
  upShaper_.setGlobalRate(rules_.globalUp, now_);
  downShaper_.setAppRates(down, now_);
  upShaper_.setAppRates(up, now_);

  std::vector<TcpFlow*> tcpToKill;
  for (auto& [key, flow] : tcp_) {
    if (flow->state != TcpFlow::State::kResolving && isBlocked(flow->uid)) {
      tcpToKill.push_back(flow.get());
    }
  }
  for (TcpFlow* flow : tcpToKill) flow->kill();

  std::vector<UdpFlow*> udpToClose;
  for (auto& [key, flow] : udp_) {
    if (!flow->resolving && flow->refused != isBlocked(flow->uid)) udpToClose.push_back(flow.get());
  }
  for (UdpFlow* flow : udpToClose) flow->close();
  unresolved_.clear();
}

void Engine::Impl::changeNetwork(std::vector<std::string> dnsServers, bool resetFlows) {
  dnsServers_.clear();
  for (const auto& ip : dnsServers) {
    Endpoint e;
    if (parseEndpoint(ip, kDnsPort, &e)) dnsServers_.push_back(e);
  }
  if (!resetFlows) return;
  std::vector<TcpFlow*> tcp;
  for (auto& entry : tcp_) tcp.push_back(entry.second.get());
  for (TcpFlow* flow : tcp) flow->kill();
  std::vector<UdpFlow*> udp;
  for (auto& entry : udp_) udp.push_back(entry.second.get());
  for (UdpFlow* flow : udp) flow->close();
}

Endpoint Engine::Impl::outsideAddress(const Endpoint& appRemote) const {
  for (size_t i = 0; i < virtualDns_.size(); ++i) {
    if (!(virtualDns_[i].ip == appRemote.ip) || dnsServers_.empty()) continue;
    Endpoint server = dnsServers_[std::min(i, dnsServers_.size() - 1)];
    server.port = appRemote.port;
    return server;
  }
  return appRemote;
}

AppStats& Engine::Impl::counters(int uid) {
  AppStats& s = counters_[uid];
  s.uid = uid;
  return s;
}

// ---------------------------------------------------------------------------------------------
// Tunnel

void Engine::Impl::swapTunnel(int fd) {
  epoll_ctl(epollFd_, EPOLL_CTL_DEL, tunFd_, nullptr);
  ::close(tunFd_);
  tunFd_ = fd;
  watch(tunFd_, EPOLLIN, tunnelHandler_);
}

void Engine::Impl::readTunnel() {
  for (int i = 0; i < kTunBatch && running_; ++i) {
    const ssize_t n = ::read(tunFd_, buffer_.data(), buffer_.size());
    if (n < 0 && wouldBlock(errno)) return;
    if (n <= 0) {
      fail(n == 0 ? "tunnel closed" : std::string("tunnel read: ") + std::strerror(errno));
      return;
    }
    Packet packet;
    if (!parsePacket(buffer_.data(), static_cast<size_t>(n), &packet) || packet.fragment) continue;
    switch (packet.protocol) {
      case IPPROTO_TCP:
        handleTcp(packet);
        break;
      case IPPROTO_UDP:
      case IPPROTO_ICMP:
      case IPPROTO_ICMPV6:
        handleDatagram(packet);
        break;
      default:
        break;
    }
  }
}

void Engine::Impl::writeTunnel(const iovec* parts, int count) {
  // If the tunnel's queue is full the packet is lost, as on any network. TCP will resend it.
  (void)!::writev(tunFd_, parts, count);
}

void Engine::Impl::writeTunnel(const std::vector<uint8_t>& packet) {
  const iovec part{const_cast<uint8_t*>(packet.data()), packet.size()};
  writeTunnel(&part, 1);
}

// ---------------------------------------------------------------------------------------------
// lwIP glue

err_t Engine::Impl::initNetif(netif* n) {
  auto* self = static_cast<Impl*>(n->state);
  n->name[0] = 's';
  n->name[1] = 'l';
  n->mtu = static_cast<u16_t>(self->mtu_);
  n->mtu6 = static_cast<u16_t>(self->mtu_);
  n->output = &Impl::output4;
  n->output_ip6 = &Impl::output6;
  return ERR_OK;
}

err_t Engine::Impl::output(netif* n, pbuf* p) {
  iovec parts[16];
  int count = 0;
  for (; p != nullptr && count < 16; p = p->next) parts[count++] = {p->payload, p->len};
  if (p != nullptr) return ERR_BUF;
  static_cast<Impl*>(n->state)->writeTunnel(parts, count);
  return ERR_OK;
}

void Engine::Impl::inputToLwip(const uint8_t* data, size_t length) {
  pbuf* p = pbuf_alloc(PBUF_RAW, static_cast<u16_t>(length), PBUF_RAM);
  if (p == nullptr) return;
  pbuf_take(p, data, static_cast<u16_t>(length));
  // lwIP accepts only packets for its own address. We stand in for every server, so take on the
  // address this packet is for. Set directly, because the setters would reset open connections.
  if (data[0] >> 4 == 4) {
    std::memcpy(&ip_2_ip4(&netif_.ip_addr)->addr, data + 16, 4);
  } else {
    std::memcpy(ip_2_ip6(&netif_.ip6_addr[0])->addr, data + 24, 16);
    netif_.ip6_addr_state[0] = IP6_ADDR_PREFERRED;
  }
  if (netif_.input(p, &netif_) != ERR_OK) pbuf_free(p);
}

bool Engine::Impl::acquireListener(const Endpoint& at) {
  FlowKey key;
  key.remote = at;
  const auto it = listeners_.find(key);
  if (it != listeners_.end()) {
    ++it->second.users;
    return true;
  }
  tcp_pcb* pcb = tcp_new_ip_type(at.ip.v6 ? IPADDR_TYPE_V6 : IPADDR_TYPE_V4);
  if (pcb == nullptr) return false;
  ip_set_option(pcb, SOF_REUSEADDR);
  const ip_addr_t ip = toLwip(at.ip);
  if (tcp_bind(pcb, &ip, at.port) != ERR_OK) {
    tcp_abort(pcb);
    return false;
  }
  tcp_pcb* listening = tcp_listen(pcb);
  if (listening == nullptr) {
    tcp_abort(pcb);
    return false;
  }
  tcp_arg(listening, this);
  tcp_accept(listening, &Impl::onAccept);
  listeners_[key] = {listening, 1};
  return true;
}

void Engine::Impl::releaseListener(const Endpoint& at) {
  FlowKey key;
  key.remote = at;
  const auto it = listeners_.find(key);
  if (it == listeners_.end() || --it->second.users > 0) return;
  tcp_close(it->second.pcb);
  listeners_.erase(it);
}

err_t Engine::Impl::onAccept(void* arg, tcp_pcb* pcb, err_t error) {
  auto* self = static_cast<Impl*>(arg);
  if (error != ERR_OK || pcb == nullptr) return ERR_VAL;
  const auto it = self->tcp_.find(keyOf(pcb));
  if (it == self->tcp_.end() || it->second->state != TcpFlow::State::kHandshaking) return ERR_VAL;
  it->second->onAccepted(pcb);
  return ERR_OK;
}

void Engine::Impl::flushTcp() {
  for (TcpFlow* flow : needOutput_) {
    flow->needsOutput = false;
    if (flow->pcb == nullptr) continue;
    // Acknowledge once per batch rather than waiting for lwIP's 250 ms timer.
    if (flow->pcb->flags & TF_ACK_DELAY) tcp_ack_now(flow->pcb);
    tcp_output(flow->pcb);
  }
  needOutput_.clear();
}

void Engine::Impl::handleTcp(const Packet& packet) {
  if (!packet.tcpSyn()) {
    // Unknown connections are answered with a reset by lwIP itself.
    inputToLwip(packet.data, packet.length);
    return;
  }
  const auto it = tcp_.find(packet.flow);
  if (it != tcp_.end()) {
    // A repeated SYN while we are still connecting needs no answer yet.
    if (it->second->state >= TcpFlow::State::kHandshaking) inputToLwip(packet.data, packet.length);
    return;
  }
  if (tcp_.size() >= kMaxTcpFlows || bufferedUpload_ > kMaxBufferedUpload) {
    writeTunnel(buildTcpReset(packet));
    return;
  }
  auto flow = std::make_unique<TcpFlow>(this, packet);
  flow->stateSince = now_;
  submit(flow.get(), packet.flow, outsideAddress(packet.flow.remote).ip.v6 ? AF_INET6 : AF_INET);
  tcp_.emplace(packet.flow, std::move(flow));
}

void Engine::Impl::killTcp(TcpFlow* flow) {
  const auto it = tcp_.find(flow->key);
  if (it == tcp_.end() || it->second.get() != flow) return;
  deadTcp_.push_back(std::move(it->second));
  tcp_.erase(it);
}

// ---------------------------------------------------------------------------------------------
// TCP flow

Engine::Impl::TcpFlow::~TcpFlow() {
  if (jobId != 0) engine->waiting_.erase(jobId);
  if (needsOutput) {
    auto& list = engine->needOutput_;
    list.erase(std::remove(list.begin(), list.end(), this), list.end());
  }
  if (upload != nullptr) {
    engine->bufferedUpload_ -= upload->tot_len;
    pbuf_free(upload);
  }
  closeSocket(false);
}

void Engine::Impl::TcpFlow::onResolved(int owner, int socket) {
  uid = owner;
  fd = socket;
  switch (engine->judge(key, uid)) {
    case Verdict::kAllow:
      break;
    case Verdict::kDrop:  // the app will repeat its SYN
      state = State::kDead;
      engine->killTcp(this);
      return;
    case Verdict::kRefuse:
      ++engine->counters(uid).refused;
      refuse();
      return;
  }
  if (fd < 0) {
    refuse();
    return;
  }
  const int on = 1;
  setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &on, sizeof(on));
  sockaddr_storage address;
  const socklen_t length = toSockaddr(engine->outsideAddress(key.remote), &address);
  if (::connect(fd, reinterpret_cast<sockaddr*>(&address), length) != 0 && errno != EINPROGRESS) {
    refuse();
    return;
  }
  state = State::kConnecting;
  stateSince = engine->now_;
  engine->watch(fd, EPOLLIN | EPOLLOUT | EPOLLRDHUP | EPOLLET, this);
}

void Engine::Impl::TcpFlow::onEvents(uint32_t events) {
  if (state == State::kDead) return;
  if (state == State::kConnecting) {
    int error = 0;
    socklen_t length = sizeof(error);
    getsockopt(fd, SOL_SOCKET, SO_ERROR, &error, &length);
    if (error != 0) {
      refuse();
      return;
    }
    if (!(events & EPOLLOUT)) return;
    if (!engine->acquireListener(key.remote)) {
      refuse();
      return;
    }
    holdsListener = true;
    state = State::kHandshaking;
    stateSince = engine->now_;
    // The app may have reused a port that lwIP still remembers from a finished connection.
    for (tcp_pcb* old = tcp_tw_pcbs; old != nullptr; old = old->next) {
      if (keyOf(old) == key) {
        tcp_abort(old);
        break;
      }
    }
    engine->inputToLwip(syn.data(), syn.size());
    syn = {};
  }
  if (events & (EPOLLIN | EPOLLRDHUP | EPOLLHUP | EPOLLERR)) {
    readable = true;
    wakeDown();
  }
  if (events & (EPOLLOUT | EPOLLHUP | EPOLLERR)) {
    writable = true;
    wakeUp();
  }
}

void Engine::Impl::TcpFlow::onAccepted(tcp_pcb* accepted) {
  pcb = accepted;
  state = State::kOpen;
  releaseListener();
  tcp_arg(pcb, this);
  tcp_recv(pcb, &TcpFlow::onReceive);
  tcp_sent(pcb, &TcpFlow::onSent);
  tcp_err(pcb, &TcpFlow::onError);
  tcp_nagle_disable(pcb);
  wakeDown();
}

void Engine::Impl::TcpFlow::releaseListener() {
  if (!holdsListener) return;
  holdsListener = false;
  engine->releaseListener(key.remote);
}

void Engine::Impl::TcpFlow::wakeDown() {
  if (state == State::kOpen && pcb != nullptr && readable && !remoteFinished) {
    engine->downShaper_.activate(&down, uid);
  }
}

void Engine::Impl::TcpFlow::wakeUp() {
  if (state == State::kOpen && writable && (upload != nullptr || (appFinished && !uploadClosed))) {
    engine->upShaper_.activate(&up, uid);
  }
}

// Reading only when tokens allow is what limits a download: the kernel's receive window fills up
// and the server slows down, without any lost packets.
ShapedSource::Result Engine::Impl::TcpFlow::pullDown(size_t max, Nanos) {
  if (state != State::kOpen || pcb == nullptr || !readable || remoteFinished) return {};
  // onSent() wakes us when the app has taken more data.
  const size_t segments = max / 500 + 4;
  if (tcp_sndbuf(pcb) == 0 || tcp_sndqueuelen(pcb) + segments > TCP_SND_QUEUELEN) return {};
  const size_t want = std::min<size_t>(max, tcp_sndbuf(pcb));
  const ssize_t n = ::recv(fd, engine->buffer_.data(), want, 0);
  if (n < 0) {
    if (wouldBlock(errno)) {
      readable = false;
    } else {
      kill();
    }
    return {};
  }
  if (n == 0) {
    remoteFinished = true;
    if (tcp_shutdown(pcb, 0, 1) != ERR_OK) {
      kill();
      return {};
    }
    downloadClosed = true;
    finishIfDone();
    return {};
  }
  const auto length = static_cast<size_t>(n);
  if (tcp_write(pcb, engine->buffer_.data(), static_cast<u16_t>(length), TCP_WRITE_FLAG_COPY) !=
      ERR_OK) {
    kill();  // out of memory, and the data is gone
    return {};
  }
  if (!needsOutput) {
    needsOutput = true;
    engine->needOutput_.push_back(this);
  }
  engine->counters(uid).downBytes += length;
  return {length, true};
}

// Data the app sends stays unacknowledged at window level until it leaves here, so a limited
// upload closes the app's send window.
ShapedSource::Result Engine::Impl::TcpFlow::pushUp(size_t max, Nanos) {
  if (state != State::kOpen || !writable) return {};
  size_t sent = 0;
  if (upload != nullptr) {
    iovec parts[32];
    msghdr message{};
    message.msg_iov = parts;
    size_t planned = 0;
    for (pbuf* p = upload; p != nullptr && planned < max && message.msg_iovlen < 32; p = p->next) {
      const size_t take = std::min<size_t>(p->len, max - planned);
      parts[message.msg_iovlen++] = {p->payload, take};
      planned += take;
    }
    const ssize_t n = ::sendmsg(fd, &message, MSG_NOSIGNAL);
    if (n < 0) {
      if (wouldBlock(errno)) {
        writable = false;
      } else {
        kill();
      }
      return {};
    }
    sent = static_cast<size_t>(n);
    upload = pbuf_free_header(upload, static_cast<u16_t>(sent));
    engine->bufferedUpload_ -= sent;
    engine->counters(uid).upBytes += sent;
    if (pcb != nullptr) tcp_recved(pcb, static_cast<u16_t>(sent));
  }
  if (upload == nullptr && appFinished && !uploadClosed) {
    ::shutdown(fd, SHUT_WR);
    uploadClosed = true;
    finishIfDone();
  }
  return {sent, upload != nullptr && sent > 0};
}

err_t Engine::Impl::TcpFlow::onReceive(void* arg, tcp_pcb*, pbuf* data, err_t) {
  auto* flow = static_cast<TcpFlow*>(arg);
  if (data != nullptr) {
    flow->engine->bufferedUpload_ += data->tot_len;
    if (flow->upload == nullptr) {
      flow->upload = data;
    } else {
      pbuf_cat(flow->upload, data);
    }
    if (!flow->needsOutput) {
      flow->needsOutput = true;
      flow->engine->needOutput_.push_back(flow);
    }
  } else {
    flow->appFinished = true;
    if (flow->downloadClosed) flow->detachPcb();  // lwIP finishes the closing handshake alone
  }
  flow->wakeUp();
  return ERR_OK;
}

err_t Engine::Impl::TcpFlow::onSent(void* arg, tcp_pcb*, u16_t) {
  static_cast<TcpFlow*>(arg)->wakeDown();
  return ERR_OK;
}

void Engine::Impl::TcpFlow::onError(void* arg, err_t) {
  auto* flow = static_cast<TcpFlow*>(arg);
  flow->pcb = nullptr;  // already freed by lwIP: the app reset the connection
  flow->kill();
}

void Engine::Impl::TcpFlow::detachPcb() {
  if (pcb == nullptr) return;
  tcp_arg(pcb, nullptr);
  tcp_recv(pcb, nullptr);
  tcp_sent(pcb, nullptr);
  tcp_err(pcb, nullptr);
  pcb = nullptr;
}

void Engine::Impl::TcpFlow::finishIfDone() {
  if (downloadClosed && appFinished) detachPcb();
  if (!downloadClosed || !uploadClosed) return;
  state = State::kDead;
  closeSocket(false);
  engine->killTcp(this);
}

void Engine::Impl::TcpFlow::refuse() {
  Packet packet;
  if (parsePacket(syn.data(), syn.size(), &packet)) engine->writeTunnel(buildTcpReset(packet));
  state = State::kDead;
  closeSocket(true);
  engine->killTcp(this);
}

void Engine::Impl::TcpFlow::kill() {
  if (state == State::kDead) return;
  if (state == State::kResolving || state == State::kConnecting) {
    refuse();
    return;
  }
  state = State::kDead;
  releaseListener();
  if (pcb != nullptr) {
    tcp_pcb* old = pcb;
    detachPcb();
    tcp_abort(old);
  }
  closeSocket(true);
  engine->killTcp(this);
}

void Engine::Impl::TcpFlow::closeSocket(bool reset) {
  if (fd < 0) return;
  if (reset) {
    const linger now{1, 0};
    setsockopt(fd, SOL_SOCKET, SO_LINGER, &now, sizeof(now));
  }
  ::close(fd);  // also leaves epoll
  fd = -1;
  engine->downShaper_.remove(&down);
  engine->upShaper_.remove(&up);
}

// ---------------------------------------------------------------------------------------------
// UDP and ping

void Engine::Impl::handleDatagram(const Packet& packet) {
  FlowKey key = packet.flow;
  if (packet.protocol != IPPROTO_UDP) {
    const uint8_t echoRequest = packet.protocol == IPPROTO_ICMP ? 8 : 128;
    if (packet.transport[0] != echoRequest) return;
  } else if (key.remote.port != kDnsPort) {
    key.remote = Endpoint{};
    key.remote.ip.v6 = key.local.ip.v6;
  }
  auto it = udp_.find(key);
  if (it == udp_.end()) {
    if (udp_.size() >= kMaxUdpFlows) {
      const auto oldest = std::min_element(udp_.begin(), udp_.end(), [](auto& a, auto& b) {
        return a.second->lastActive < b.second->lastActive;
      });
      oldest->second->close();
    }
    auto flow = std::make_unique<UdpFlow>(this, key);
    flow->createdAt = flow->lastActive = flow->lastUpload = now_;
    it = udp_.emplace(key, std::move(flow)).first;
  }
  it->second->onPacket(packet);
}

Engine::Impl::UdpFlow::~UdpFlow() {
  if (jobId != 0) engine->waiting_.erase(jobId);
  if (fd >= 0) ::close(fd);
}

void Engine::Impl::UdpFlow::close() {
  if (dead) return;
  dead = true;
  engine->downShaper_.remove(&down);
  engine->upShaper_.remove(&up);
  if (fd >= 0) {
    ::close(fd);
    fd = -1;
  }
  const auto it = engine->udp_.find(key);
  if (it == engine->udp_.end() || it->second.get() != this) return;
  engine->deadUdp_.push_back(std::move(it->second));
  engine->udp_.erase(it);
}

void Engine::Impl::UdpFlow::onPacket(const Packet& packet) {
  const Nanos now = engine->now_;
  if (refused) {
    ++engine->counters(uid).refused;
    engine->writeTunnel(buildUnreachable(packet));
    return;
  }
  if (now - lastUpload > kReverifyAfter) verified.clear();
  lastActive = lastUpload = now;
  const Endpoint& remote = packet.flow.remote;
  if (!resolving && std::find(verified.begin(), verified.end(), remote) != verified.end()) {
    // UDP has an 8-byte header to remove. A ping is forwarded with its ICMP header.
    const size_t header = key.protocol == IPPROTO_UDP ? 8 : 0;
    send(remote, packet.transport + header, packet.transportLength - header);
    return;
  }
  if (pending.size() < 16) pending.emplace_back(packet.data, packet.data + packet.length);
  if (resolving) return;
  resolving = true;
  const int family = engine->outsideAddress(remote).ip.v6 ? AF_INET6 : AF_INET;
  engine->submit(this, packet.flow, fd >= 0 ? 0 : family);
}

void Engine::Impl::UdpFlow::onResolved(int owner, int socket) {
  resolving = false;
  if (socket >= 0) {
    fd = socket;
    engine->watch(fd, EPOLLIN, this);
  }
  std::vector<std::vector<uint8_t>> packets;
  packets.swap(pending);
  Packet first;
  if (packets.empty() || !parsePacket(packets[0].data(), packets[0].size(), &first)) {
    close();
    return;
  }

  // A closed socket can't be looked up any more. Keep the owner we already know.
  if (owner == kUnknownUid) owner = uid;
  const Verdict verdict = key.protocol == IPPROTO_UDP ? engine->judge(first.flow, owner)
                                                      : Verdict::kAllow;
  if (verdict == Verdict::kDrop) {
    close();
    return;
  }
  if (owner != uid) {  // requeue under the new owner's limits
    engine->downShaper_.remove(&down);
    engine->upShaper_.remove(&up);
    uid = owner;
    if (!downQueue.items.empty()) engine->downShaper_.activate(&down, uid);
    if (!upQueue.items.empty()) engine->upShaper_.activate(&up, uid);
  }
  if (verdict == Verdict::kRefuse || fd < 0) {
    refused = true;
    createdAt = engine->now_;
    engine->downShaper_.remove(&down);
    engine->upShaper_.remove(&up);
    if (fd >= 0) ::close(fd);
    fd = -1;
  } else {
    if (verified.size() >= kMaxRemotesPerSocket) verified.clear();
    verified.push_back(first.flow.remote);
  }
  for (const auto& bytes : packets) {
    if (dead) return;
    Packet packet;
    if (parsePacket(bytes.data(), bytes.size(), &packet)) onPacket(packet);
  }
}

void Engine::Impl::UdpFlow::send(const Endpoint& appRemote, const uint8_t* payload,
                                 size_t length) {
  Datagram datagram{engine->outsideAddress(appRemote), {payload, payload + length}, engine->now_};
  // Slow lookups make a limited connection feel broken, so a small amount of DNS doesn't wait.
  if (isDns()) {
    engine->dnsUp_.refill(engine->now_);
    if (engine->dnsUp_.ready()) {
      engine->dnsUp_.consume(length);
      engine->upShaper_.charge(uid, length, engine->now_);
      transmit(datagram);
      return;
    }
  }
  enqueue(upQueue, false, std::move(datagram));
  if (!upQueue.items.empty()) engine->upShaper_.activate(&up, uid);
}

// UDP can't be told to slow down, so the queue is short and the excess is dropped. QUIC and call
// apps take that as the signal to reduce their rate.
void Engine::Impl::UdpFlow::enqueue(DatagramQueue& queue, bool isDownload, Datagram datagram) {
  const Rate rate = (isDownload ? engine->downShaper_ : engine->upShaper_).effectiveRate(uid);
  const size_t capacity =
      rate == kUnlimited
          ? kUnlimitedDatagramQueue
          : std::max(kMinDatagramQueue,
                     static_cast<size_t>(static_cast<double>(rate) * kDatagramQueueSeconds));
  if (!queue.items.empty() && queue.bytes + datagram.payload.size() > capacity) {
    ++engine->totals_.droppedDatagrams;
    return;
  }
  queue.bytes += datagram.payload.size();
  queue.items.push_back(std::move(datagram));
}

ShapedSource::Result Engine::Impl::UdpFlow::drain(DatagramQueue& queue, bool isDownload,
                                                  size_t max, Nanos now) {
  size_t moved = 0;
  while (!queue.items.empty() && moved < max && !dead) {
    const Datagram datagram = std::move(queue.items.front());
    queue.items.pop_front();
    queue.bytes -= datagram.payload.size();
    // Keep the last one, or a rate below one packet per 500 ms would pass nothing at all.
    if (now - datagram.queuedAt > kMaxDatagramAge && !queue.items.empty()) {
      ++engine->totals_.droppedDatagrams;
      continue;
    }
    moved += std::max<size_t>(datagram.payload.size(), 1);
    if (isDownload) {
      deliver(datagram);
    } else {
      transmit(datagram);
    }
  }
  return {moved, !dead && moved > 0 && !queue.items.empty()};
}

ShapedSource::Result Engine::Impl::UdpFlow::pullDown(size_t max, Nanos now) {
  return drain(downQueue, true, max, now);
}

ShapedSource::Result Engine::Impl::UdpFlow::pushUp(size_t max, Nanos now) {
  return drain(upQueue, false, max, now);
}

void Engine::Impl::UdpFlow::transmit(const Datagram& datagram) {
  sockaddr_storage address;
  Endpoint to = datagram.peer;
  if (key.protocol != IPPROTO_UDP) to.port = 0;
  const socklen_t length = toSockaddr(to, &address);
  const ssize_t n = ::sendto(fd, datagram.payload.data(), datagram.payload.size(), MSG_NOSIGNAL,
                             reinterpret_cast<sockaddr*>(&address), length);
  if (n >= 0) {
    engine->counters(uid).upBytes += static_cast<uint64_t>(n);
    return;
  }
  if (errno == ENETUNREACH || errno == EHOSTUNREACH || errno == EADDRNOTAVAIL) {
    // For example IPv6 on an IPv4-only network. Say so, and the app falls back at once.
    const auto original =
        buildUdp(key.local, datagram.peer, datagram.payload.data(), datagram.payload.size());
    Packet packet;
    if (key.protocol == IPPROTO_UDP &&
        parsePacket(original.data(), original.size(), &packet)) {
      engine->writeTunnel(buildUnreachable(packet));
    }
  }
}

void Engine::Impl::UdpFlow::onEvents(uint32_t) {
  if (dead) return;
  for (int i = 0; i < 32; ++i) {
    sockaddr_storage address{};
    socklen_t addressLength = sizeof(address);
    const ssize_t n = ::recvfrom(fd, engine->buffer_.data(), engine->buffer_.size(), 0,
                                 reinterpret_cast<sockaddr*>(&address), &addressLength);
    if (n < 0) {
      if (wouldBlock(errno)) break;
      continue;  // a queued error, such as "port unreachable" for an earlier packet
    }
    lastActive = engine->now_;
    const auto length = static_cast<size_t>(n);
    Datagram datagram{fromSockaddr(address),
                      {engine->buffer_.data(), engine->buffer_.data() + length},
                      engine->now_};
    if (isDns()) {
      datagram.peer = key.remote;  // the app must see the address that it asked
      engine->dnsDown_.refill(engine->now_);
      if (engine->dnsDown_.ready()) {
        engine->dnsDown_.consume(length);
        engine->downShaper_.charge(uid, length, engine->now_);
        deliver(datagram);
        continue;
      }
    }
    enqueue(downQueue, true, std::move(datagram));
  }
  if (!downQueue.items.empty()) engine->downShaper_.activate(&down, uid);
}

void Engine::Impl::UdpFlow::deliver(const Datagram& datagram) {
  engine->counters(uid).downBytes += datagram.payload.size();
  if (key.protocol == IPPROTO_UDP) {
    engine->writeTunnel(
        buildUdp(datagram.peer, key.local, datagram.payload.data(), datagram.payload.size()));
    return;
  }
  // The kernel put its own identifier in the ping. Restore the app's.
  std::vector<uint8_t> message = datagram.payload;
  if (message.size() < 8) return;
  message[4] = static_cast<uint8_t>(key.local.port >> 8);
  message[5] = static_cast<uint8_t>(key.local.port);
  engine->writeTunnel(buildIcmp(key.remote.ip, key.local.ip, message.data(), message.size()));
}

// ---------------------------------------------------------------------------------------------
// Public interface

Engine::Engine(EngineConfig config, std::unique_ptr<Platform> platform)
    : impl_(std::make_unique<Impl>(std::move(config), std::move(platform))) {}

Engine::~Engine() = default;

void Engine::setRules(Rules rules) {
  impl_->post([impl = impl_.get(), rules = std::move(rules)] { impl->applyRules(rules); });
}

void Engine::replaceTunnel(int tunFd) {
  impl_->post([impl = impl_.get(), tunFd] { impl->swapTunnel(tunFd); });
}

void Engine::onNetworkChanged(std::vector<std::string> dnsServers, bool resetFlows) {
  impl_->post([impl = impl_.get(), dnsServers = std::move(dnsServers), resetFlows] {
    impl->changeNetwork(dnsServers, resetFlows);
  });
}

bool Engine::stats(Stats* out, int timeoutMs) { return impl_->stats(out, timeoutMs); }

}  // namespace speedbreaker
