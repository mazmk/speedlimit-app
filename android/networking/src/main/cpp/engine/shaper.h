// Hierarchical traffic shaper for one direction (upload or download).
//
// Each direction has one optional global token bucket and one optional bucket per app. Service is
// round-robin between apps, then between the flows of an app, so a busy app can't starve a limited
// one. See docs/ARCHITECTURE.md, section 4.
//
// Not thread-safe: owned by the engine thread. Time is passed in, so tests can use a fake clock.
#pragma once

#include <cstddef>
#include <cstdint>
#include <list>
#include <memory>
#include <unordered_map>
#include <vector>

namespace speedbreaker {

using Nanos = int64_t;
constexpr Nanos kMillis = 1'000'000;
constexpr Nanos kSecond = 1'000'000'000;
constexpr Nanos kNever = INT64_MAX;

// Bytes per second. kUnlimited means there is no bucket at all.
using Rate = int64_t;
constexpr Rate kUnlimited = 0;

// A token bucket that may go into debt by one transfer. A transfer starts only when the balance is
// positive, and the debt is repaid before the next one, so the long-run average is exact whatever
// the packet sizes are.
class TokenBucket {
 public:
  explicit TokenBucket(size_t minimumBurst = 0) : minimumBurst_(minimumBurst) {}

  void setRate(Rate rate, Nanos now);
  Rate rate() const { return rate_; }
  bool limited() const { return rate_ != kUnlimited; }

  void refill(Nanos now);
  bool ready() const { return !limited() || tokens_ > 0; }
  void consume(size_t bytes) {
    if (limited()) tokens_ -= static_cast<double>(bytes);
  }
  // Time at which ready() becomes true, assuming refill(now) was just called.
  Nanos readyAt(Nanos now) const;

 private:
  double burst() const;

  size_t minimumBurst_;
  Rate rate_ = kUnlimited;
  double tokens_ = 0;
  Nanos last_ = 0;
};

// Largest single transfer at a given rate: 20 ms worth of data, between one packet and 32 KiB.
size_t quantumFor(Rate rate);

class Shaper;

// Something that has bytes to move in one direction, such as one side of a TCP connection.
class ShapedSource {
 public:
  struct Result {
    size_t bytes = 0;   // moved now
    bool more = false;  // could move more straight away
  };

  virtual ~ShapedSource();
  // Moves up to about `max` bytes. A datagram source may exceed `max` by less than one datagram.
  // Must not return {0, true}: with nothing to move now, return `more = false` and activate later.
  virtual Result transfer(size_t max, Nanos now) = 0;

 private:
  friend class Shaper;
  Shaper* shaper_ = nullptr;  // set while queued
  int uid_ = -1;
  std::list<ShapedSource*>::iterator position_;
};

class Shaper {
 public:
  void setGlobalRate(Rate rate, Nanos now);
  void setAppRate(int uid, Rate rate, Nanos now);
  // Apps without an entry in `rates` become unlimited at app level.
  void setAppRates(const std::unordered_map<int, Rate>& rates, Nanos now);

  // The tightest limit that applies to an app, or kUnlimited.
  Rate effectiveRate(int uid) const;

  // Queues a source that has data ready. No-op if it is queued already.
  void activate(ShapedSource* source, int uid);
  void remove(ShapedSource* source);

  // Accounts for bytes that were sent without waiting (DNS).
  void charge(int uid, size_t bytes, Nanos now);

  // Moves whatever the buckets allow. Returns true if it stopped only because it reached
  // `byteBudget`, so the caller should run it again soon.
  bool run(Nanos now, size_t byteBudget);

  // When run() could next make progress. kNever if nothing is waiting.
  Nanos nextWake(Nanos now);

 private:
  struct App {
    int uid;
    TokenBucket bucket;
    std::list<ShapedSource*> sources;
    double turn = 0;  // bytes left in this app's turn (deficit round-robin)
  };

  App& appFor(int uid);
  void refillAll(Nanos now);
  void dropIfIdle(size_t index);

  TokenBucket global_;
  std::unordered_map<int, std::unique_ptr<App>> apps_;
  std::vector<App*> ring_;  // apps with queued sources
  size_t cursor_ = 0;
};

}  // namespace speedbreaker
