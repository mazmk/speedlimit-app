// Shaper tests with a fake clock. The fairness scenarios are the ones in docs/ARCHITECTURE.md.
#include "../engine/shaper.h"

#include <memory>
#include <vector>

#include "check.h"

using namespace speedbreaker;

namespace {

constexpr Rate KB = 1000;

// Always has data, in chunks of `unit` bytes (0 = a byte stream).
class Greedy : public ShapedSource {
 public:
  explicit Greedy(size_t unit = 0) : unit_(unit) {}
  Result transfer(size_t max, Nanos) override {
    size_t n = max;
    if (unit_ != 0) {
      for (n = unit_; n < max; n += unit_) {
      }
    }
    total += n;
    largest = std::max(largest, n);
    return {n, true};
  }
  size_t total = 0;
  size_t largest = 0;

 private:
  size_t unit_;
};

// Runs until `end`, sleeping exactly as long as the shaper asks. `lag` simulates late wake-ups.
int drive(Shaper& s, Nanos& now, Nanos end, Nanos lag = 0) {
  int wakes = 0;
  while (now < end) {
    s.run(now, SIZE_MAX);
    const Nanos wake = s.nextWake(now);
    CHECK(wake > now);  // never spins
    now = wake == kNever ? end : wake + lag;
    ++wakes;
  }
  return wakes;
}

double kbps(const Greedy& g, Nanos duration) {
  return static_cast<double>(g.total) / KB / (static_cast<double>(duration) / kSecond);
}

void holdsRateAcrossTheSupportedRange() {
  for (Rate rate : {8 * KB, 64 * KB, 128 * KB, 1000 * KB, 5000 * KB, 100'000 * KB}) {
    Shaper s;
    Nanos now = 0;
    s.setGlobalRate(rate, now);
    Greedy g;
    s.activate(&g, 1);
    drive(s, now, 30 * kSecond);
    CHECK_NEAR(kbps(g, 30 * kSecond), rate / KB, rate / KB * 0.01);
  }
}

void holdsRateWithDatagramsAndLateWakeups() {
  Shaper s;
  Nanos now = 0;
  s.setGlobalRate(256 * KB, now);
  Greedy big(1350), small(100);
  s.activate(&big, 1);
  s.activate(&small, 1);
  drive(s, now, 30 * kSecond, 3 * kMillis);
  CHECK_NEAR(kbps(big, now) + kbps(small, now), 256, 3);
  CHECK_NEAR(kbps(small, now), 128, 5);  // small packets aren't penalised
}

void sleepsInsteadOfPolling() {
  Shaper s;
  Nanos now = 0;
  s.setGlobalRate(1000 * KB, now);
  Greedy g;
  s.activate(&g, 1);
  CHECK(drive(s, now, 10 * kSecond) <= 520);  // about 50 wake-ups a second
}

void burstIsBounded() {
  Shaper s;
  Nanos now = 0;
  s.setGlobalRate(1000 * KB, now);
  s.run(now, SIZE_MAX);
  now = 60 * kSecond;  // a minute of silence must not be saved up
  Greedy g;
  s.activate(&g, 1);
  s.run(now, SIZE_MAX);
  CHECK(g.total <= 50 * KB + quantumFor(1000 * KB));
}

void limitedAppIsNotStarvedByBusyApp() {
  Shaper s;
  Nanos now = 0;
  s.setGlobalRate(1024 * KB, now);
  s.setAppRate(1, 256 * KB, now);
  Greedy a, b[4];
  s.activate(&a, 1);
  for (auto& g : b) s.activate(&g, 2);
  drive(s, now, 8 * kSecond);
  double bTotal = 0;
  for (auto& g : b) {
    bTotal += kbps(g, now);
    CHECK_NEAR(kbps(g, now), 192, 5);  // fair between the flows of one app
  }
  CHECK_NEAR(kbps(a, now), 256, 5);
  CHECK_NEAR(bTotal, 768, 8);
}

void limitAtHalfOfGlobalSplitsEvenly() {
  Shaper s;
  Nanos now = 0;
  s.setGlobalRate(1024 * KB, now);
  s.setAppRate(1, 512 * KB, now);
  Greedy a[2], b;
  for (auto& g : a) s.activate(&g, 1);
  s.activate(&b, 2);
  drive(s, now, 8 * kSecond);
  CHECK_NEAR(kbps(a[0], now) + kbps(a[1], now), 512, 10);
  CHECK_NEAR(kbps(b, now), 512, 10);
}

void threeAppsWithDifferentLimits() {
  Shaper s;
  Nanos now = 0;
  s.setGlobalRate(1024 * KB, now);
  s.setAppRate(1, 256 * KB, now);
  s.setAppRate(2, 64 * KB, now);
  Greedy a, b, c[6];
  s.activate(&a, 1);
  s.activate(&b, 2);
  for (auto& g : c) s.activate(&g, 3);
  drive(s, now, 8 * kSecond);
  double cTotal = 0;
  for (auto& g : c) cTotal += kbps(g, now);
  CHECK_NEAR(kbps(a, now), 256, 5);
  CHECK_NEAR(kbps(b, now), 64, 2);
  CHECK_NEAR(cTotal, 704, 10);
}

void appLimitAboveGlobalCannotExceedGlobal() {
  Shaper s;
  Nanos now = 0;
  s.setGlobalRate(100 * KB, now);
  s.setAppRate(1, 900 * KB, now);
  CHECK(s.effectiveRate(1) == 100 * KB);
  CHECK(s.effectiveRate(2) == 100 * KB);
  Greedy a;
  s.activate(&a, 1);
  drive(s, now, 10 * kSecond);
  CHECK_NEAR(kbps(a, now), 100, 1.5);
}

void appLimitWorksWithoutGlobalLimit() {
  Shaper s;
  Nanos now = 0;
  s.setAppRate(1, 50 * KB, now);
  Greedy a;
  s.activate(&a, 1);
  drive(s, now, 10 * kSecond);
  CHECK_NEAR(kbps(a, now), 50, 1);
  CHECK(s.effectiveRate(2) == kUnlimited);
}

void rateChangesApplyAtOnce() {
  Shaper s;
  Nanos now = 0;
  s.setGlobalRate(5000 * KB, now);
  Greedy g;
  s.activate(&g, 1);
  drive(s, now, 2 * kSecond);
  s.setGlobalRate(64 * KB, now);
  size_t before = g.total;
  Nanos start = now;
  drive(s, now, start + 5 * kSecond);
  CHECK_NEAR(static_cast<double>(g.total - before) / KB / 5, 64, 2);

  s.setGlobalRate(kUnlimited, now);
  before = g.total;
  CHECK(s.run(now, 1'000'000));  // stops on the budget, not on tokens
  CHECK(g.total - before >= 1'000'000);
  CHECK(s.nextWake(now) == now);
}

void removingRulesRestoresUnlimited() {
  Shaper s;
  s.setAppRates({{1, 10 * KB}, {2, 20 * KB}}, 0);
  CHECK(s.effectiveRate(1) == 10 * KB);
  s.setAppRates({{2, 30 * KB}}, 0);
  CHECK(s.effectiveRate(1) == kUnlimited);
  CHECK(s.effectiveRate(2) == 30 * KB);
}

void chargedBytesCountTowardsTheLimit() {
  Shaper s;
  Nanos now = 0;
  s.setGlobalRate(100 * KB, now);
  Greedy g;
  s.activate(&g, 1);
  s.charge(2, 50 * KB, now);
  drive(s, now, 10 * kSecond);
  CHECK_NEAR(static_cast<double>(g.total) / KB, 950, 8);
}

void sourcesCanDisappear() {
  Shaper s;
  Nanos now = 0;
  s.setGlobalRate(100 * KB, now);
  auto a = std::make_unique<Greedy>();
  Greedy b;
  s.activate(a.get(), 1);
  s.activate(&b, 2);
  drive(s, now, kSecond);
  a.reset();
  const size_t before = b.total;
  drive(s, now, now + kSecond);
  CHECK_NEAR(static_cast<double>(b.total - before) / KB, 100, 4);
  s.remove(&b);
  CHECK(s.nextWake(now) == kNever);
}

}  // namespace

int main() {
  RUN(holdsRateAcrossTheSupportedRange);
  RUN(holdsRateWithDatagramsAndLateWakeups);
  RUN(sleepsInsteadOfPolling);
  RUN(burstIsBounded);
  RUN(limitedAppIsNotStarvedByBusyApp);
  RUN(limitAtHalfOfGlobalSplitsEvenly);
  RUN(threeAppsWithDifferentLimits);
  RUN(appLimitAboveGlobalCannotExceedGlobal);
  RUN(appLimitWorksWithoutGlobalLimit);
  RUN(rateChangesApplyAtOnce);
  RUN(removingRulesRestoresUnlimited);
  RUN(chargedBytesCountTowardsTheLimit);
  RUN(sourcesCanDisappear);
}
