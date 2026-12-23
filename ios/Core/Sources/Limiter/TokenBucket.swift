/// Allows an average rate, plus a small burst.
///
/// Spending may take the balance below zero, because a datagram can't be split. The debt is paid
/// back before anything else moves, so the average still holds.
struct TokenBucket {
    /// Time worth of data that may be sent at once after a pause. Systems sometimes hold a process up
    /// for longer than 50 ms, and with less credit than that, the average falls below the limit.
    static let burstSeconds = 0.2
    static let largestQuantum = 4096.0
    static let smallestQuantum = 1024.0

    private(set) var rate: Double
    private(set) var burst: Double
    /// Bytes moved per turn. Smaller at low rates, so one turn doesn't take too long.
    private(set) var quantum: Double
    private var tokens: Double
    private var updated: UInt64

    /// - Parameter rate: bytes per second, above zero.
    init(rate: Int, now: UInt64) {
        self.rate = 0
        burst = 0
        quantum = 0
        tokens = 0
        updated = now
        setRate(rate, now: now)
        tokens = burst
    }

    mutating func setRate(_ newRate: Int, now: UInt64) {
        precondition(newRate > 0)
        refill(now: now)
        rate = Double(newRate)
        quantum = min(Self.largestQuantum, max(Self.smallestQuantum, rate / 50))
        burst = max(rate * Self.burstSeconds, quantum)
        tokens = min(tokens, burst)
    }

    /// Nanoseconds until one quantum may be sent. Zero means now.
    mutating func wait(now: UInt64) -> UInt64 {
        refill(now: now)
        guard tokens < quantum else { return 0 }
        return UInt64(((quantum - tokens) / rate * 1e9).rounded(.up))
    }

    mutating func spend(_ bytes: Int) {
        tokens -= Double(bytes)
    }

    private mutating func refill(now: UInt64) {
        guard now > updated else { return }
        tokens = min(burst, tokens + Double(now - updated) / 1e9 * rate)
        updated = now
    }
}
