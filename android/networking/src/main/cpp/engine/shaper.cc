#include "shaper.h"

#include <algorithm>
#include <cmath>

namespace speedbreaker {

namespace {
constexpr size_t kMinQuantum = 1400;
constexpr size_t kMaxQuantum = 32 * 1024;
constexpr double kBurstSeconds = 0.050;

Rate tighter(Rate a, Rate b) {
  if (a == kUnlimited) return b;
  if (b == kUnlimited) return a;
  return std::min(a, b);
}
}  // namespace

size_t quantumFor(Rate rate) {
  if (rate == kUnlimited) return kMaxQuantum;
  return std::clamp(static_cast<size_t>(rate / 50), kMinQuantum, kMaxQuantum);
}

double TokenBucket::burst() const {
  return std::max(static_cast<double>(rate_) * kBurstSeconds,
                  static_cast<double>(std::max(quantumFor(rate_), minimumBurst_)));
}

void TokenBucket::setRate(Rate rate, Nanos now) {
  if (rate == rate_) return;
  refill(now);
  const bool wasLimited = limited();
  rate_ = rate;
  last_ = now;
  if (!limited() || !wasLimited) {
    tokens_ = 0;
    return;
  }
  // Neither savings nor debt from a faster limit may carry over into a slower one.
  tokens_ = std::clamp(tokens_, -static_cast<double>(quantumFor(rate_)), burst());
}

void TokenBucket::refill(Nanos now) {
  if (limited() && now > last_) {
    tokens_ = std::min(burst(), tokens_ + static_cast<double>(now - last_) *
                                              static_cast<double>(rate_) / kSecond);
  }
  last_ = std::max(last_, now);
}

Nanos TokenBucket::readyAt(Nanos now) const {
  if (ready()) return now;
  const double wait = (1.0 - tokens_) * kSecond / static_cast<double>(rate_);
  return now + static_cast<Nanos>(std::ceil(wait));
}

ShapedSource::~ShapedSource() {
  if (shaper_ != nullptr) shaper_->remove(this);
}

Shaper::App& Shaper::appFor(int uid) {
  auto& slot = apps_[uid];
  if (!slot) {
    slot = std::make_unique<App>();
    slot->uid = uid;
  }
  return *slot;
}

void Shaper::setGlobalRate(Rate rate, Nanos now) { global_.setRate(rate, now); }

void Shaper::setAppRate(int uid, Rate rate, Nanos now) { appFor(uid).bucket.setRate(rate, now); }

void Shaper::setAppRates(const std::unordered_map<int, Rate>& rates, Nanos now) {
  for (auto& [uid, app] : apps_) {
    if (rates.find(uid) == rates.end()) app->bucket.setRate(kUnlimited, now);
  }
  for (const auto& [uid, rate] : rates) setAppRate(uid, rate, now);
}

Rate Shaper::effectiveRate(int uid) const {
  const auto it = apps_.find(uid);
  return tighter(global_.rate(), it == apps_.end() ? kUnlimited : it->second->bucket.rate());
}

void Shaper::activate(ShapedSource* source, int uid) {
  if (source->shaper_ != nullptr) return;
  App& app = appFor(uid);
  if (app.sources.empty()) ring_.push_back(&app);
  source->shaper_ = this;
  source->uid_ = uid;
  source->position_ = app.sources.insert(app.sources.end(), source);
}

void Shaper::dropIfIdle(size_t index) {
  if (!ring_[index]->sources.empty()) return;
  ring_.erase(ring_.begin() + static_cast<std::ptrdiff_t>(index));
  if (cursor_ > index) --cursor_;
}

void Shaper::remove(ShapedSource* source) {
  if (source->shaper_ != this) return;
  App& app = appFor(source->uid_);
  app.sources.erase(source->position_);
  source->shaper_ = nullptr;
  if (app.sources.empty()) {
    const auto it = std::find(ring_.begin(), ring_.end(), &app);
    dropIfIdle(static_cast<size_t>(it - ring_.begin()));
  }
}

void Shaper::charge(int uid, size_t bytes, Nanos now) {
  global_.refill(now);
  global_.consume(bytes);
  App& app = appFor(uid);
  app.bucket.refill(now);
  app.bucket.consume(bytes);
}

void Shaper::refillAll(Nanos now) {
  global_.refill(now);
  for (App* app : ring_) app->bucket.refill(now);
}

bool Shaper::run(Nanos now, size_t byteBudget) {
  refillAll(now);
  size_t moved = 0;
  size_t skipped = 0;  // consecutive apps that had to wait for their own bucket
  // Every app gets the same number of bytes per turn, even if its own low limit makes it take them
  // in smaller pieces.
  const auto turnBytes = static_cast<double>(quantumFor(global_.rate()));
  const auto endTurn = [&](App& app) {
    app.turn = 0;
    ++cursor_;
  };
  while (!ring_.empty() && global_.ready() && skipped < ring_.size()) {
    if (moved >= byteBudget) return true;
    if (cursor_ >= ring_.size()) cursor_ = 0;
    App& app = *ring_[cursor_];
    if (!app.bucket.ready()) {
      endTurn(app);
      ++skipped;
      continue;
    }
    skipped = 0;
    if (app.turn <= 0) app.turn += turnBytes;
    ShapedSource* source = app.sources.front();
    const size_t quantum = quantumFor(tighter(global_.rate(), app.bucket.rate()));
    const ShapedSource::Result result = source->transfer(quantum, now);
    // The source stays queued during transfer() so that activate() from inside it is a no-op.
    global_.consume(result.bytes);
    app.bucket.consume(result.bytes);
    app.turn -= static_cast<double>(result.bytes);
    moved += result.bytes;
    if (result.more) {
      app.sources.splice(app.sources.end(), app.sources, source->position_);
    } else {
      remove(source);
      if (app.sources.empty()) {  // the next app has moved into this slot
        app.turn = 0;
        continue;
      }
    }
    if (app.turn <= 0) ++cursor_;  // any overshoot is taken from its next turn
  }
  return false;
}

Nanos Shaper::nextWake(Nanos now) {
  if (ring_.empty()) return kNever;
  refillAll(now);
  Nanos earliest = kNever;
  for (const App* app : ring_) earliest = std::min(earliest, app->bucket.readyAt(now));
  return std::max(earliest, global_.readyAt(now));
}

}  // namespace speedbreaker
