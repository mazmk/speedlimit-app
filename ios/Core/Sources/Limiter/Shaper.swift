/// What one turn of a flow achieved.
public struct Transfer: Equatable {
    public var bytes: Int
    /// True if the flow could move more right now. Otherwise it leaves the queue until activated again.
    public var hasMore: Bool

    public init(bytes: Int, hasMore: Bool) {
        self.bytes = bytes
        self.hasMore = hasMore
    }
}

/// One direction of one connection, waiting for its turn.
public final class ShapedFlow {
    /// Moves up to the given number of bytes. A datagram may exceed it, because it can't be split.
    let transfer: (Int) -> Transfer
    fileprivate(set) var app: String?
    fileprivate(set) var isQueued = false

    public init(app: String?, transfer: @escaping (Int) -> Transfer) {
        self.app = app
        self.transfer = transfer
    }
}

/// Shares one direction's bandwidth between apps, and between each app's connections.
///
/// Apps take turns, and so do connections within an app. Data moves only when both the app's
/// limit and the global limit allow it. An app that has used up its own limit is skipped, so it
/// never holds up the others. `nil` as app means the owner isn't known.
///
/// Not thread-safe.
public final class Shaper {
    /// Bytes per turn when nothing limits the flow.
    static let unlimitedQuantum = 16 * 1024

    private final class Queue {
        let app: String?
        var bucket: TokenBucket?
        var flows: [ShapedFlow] = []
        var isInRing = false

        init(app: String?, bucket: TokenBucket?) {
            self.app = app
            self.bucket = bucket
        }
    }

    private var global: TokenBucket?
    private var limits: [String: Int] = [:]
    /// Kept for limited apps even while idle, so pausing can't earn extra burst.
    private var queues: [String?: Queue] = [:]
    /// Apps with waiting flows, in turn order.
    private var ring: [Queue] = []
    private var cursor = 0

    public init() {}

    public var isIdle: Bool { ring.isEmpty }

    /// Limits are in bytes per second. `nil` or a missing app means unlimited.
    public func setLimits(global globalLimit: Int?, apps: [String: Int], now: UInt64) {
        Self.update(&global, to: globalLimit, now: now)
        limits = apps
        for queue in queues.values {
            Self.update(&queue.bucket, to: queue.app.flatMap { apps[$0] }, now: now)
        }
    }

    private static func update(_ bucket: inout TokenBucket?, to rate: Int?, now: UInt64) {
        guard let rate else {
            bucket = nil
            return
        }
        if bucket == nil {
            bucket = TokenBucket(rate: rate, now: now)
        } else {
            bucket?.setRate(rate, now: now)
        }
    }

    /// Queues a flow that has data to move. Does nothing if it's already queued.
    public func activate(_ flow: ShapedFlow, now: UInt64) {
        guard !flow.isQueued else { return }
        flow.isQueued = true
        let queue = queue(for: flow.app, now: now)
        if !queue.isInRing {
            queue.isInRing = true
            ring.append(queue)
        }
        queue.flows.append(flow)
    }

    public func remove(_ flow: ShapedFlow) {
        guard flow.isQueued, let queue = queues[flow.app] else { return }
        flow.isQueued = false
        queue.flows.removeAll { $0 === flow }
        if queue.flows.isEmpty { retire(queue) }
    }

    /// Moves a flow to the app that turned out to own it.
    public func assign(_ flow: ShapedFlow, to app: String?, now: UInt64) {
        guard flow.app != app else { return }
        let wasQueued = flow.isQueued
        remove(flow)
        flow.app = app
        if wasQueued { activate(flow, now: now) }
    }

    /// Moves as much as the limits allow, up to `budget` bytes.
    ///
    /// - Returns: when to call again, or `nil` if nothing is waiting. A result equal to `now` means
    ///   the budget ran out first.
    public func run(now: UInt64, budget: Int) -> UInt64? {
        var left = budget
        while !ring.isEmpty {
            guard left > 0 else { return now }
            var quantum = Self.unlimitedQuantum
            if global != nil {
                let wait = global!.wait(now: now)
                if wait > 0 { return now + wait }
                quantum = min(quantum, Int(global!.quantum))
            }
            var shortestWait = UInt64.max
            var moved = false
            for _ in 0..<ring.count {
                if cursor >= ring.count { cursor = 0 }
                let queue = ring[cursor]
                if queue.bucket != nil {
                    let wait = queue.bucket!.wait(now: now)
                    if wait > 0 {
                        shortestWait = min(shortestWait, wait)
                        cursor += 1
                        continue
                    }
                    quantum = min(quantum, Int(queue.bucket!.quantum))
                }
                left -= serve(queue, quantum: quantum)
                moved = true
                break
            }
            if !moved { return now + shortestWait }
        }
        return nil
    }

    private func serve(_ queue: Queue, quantum: Int) -> Int {
        let flow = queue.flows.removeFirst()
        // Marked as not queued first, so the transfer itself may activate it again.
        flow.isQueued = false
        let result = flow.transfer(quantum)
        global?.spend(result.bytes)
        queue.bucket?.spend(result.bytes)
        if result.hasMore, !flow.isQueued {
            flow.isQueued = true
            queue.flows.append(flow)
        }
        if queue.flows.isEmpty {
            retire(queue)
        } else {
            cursor += 1
        }
        return result.bytes
    }

    private func queue(for app: String?, now: UInt64) -> Queue {
        if let existing = queues[app] { return existing }
        let bucket = app.flatMap { limits[$0] }.map { TokenBucket(rate: $0, now: now) }
        let created = Queue(app: app, bucket: bucket)
        queues[app] = created
        return created
    }

    private func retire(_ queue: Queue) {
        if let index = ring.firstIndex(where: { $0 === queue }) {
            ring.remove(at: index)
            queue.isInRing = false
            if index < cursor { cursor -= 1 }
        }
        if queue.bucket == nil { queues[queue.app] = nil }
    }
}
