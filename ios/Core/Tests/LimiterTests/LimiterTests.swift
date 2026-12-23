import XCTest
@testable import Limiter

/// Runs both sides against a clock that only moves when the shaper asks for it.
private final class Simulation {
    let shaper = Shaper()
    var now: UInt64 = 1_000_000_000
    var moved: [String: Int] = [:]
    private var flows: [ShapedFlow] = []

    /// A connection that always has more data.
    func addGreedyFlow(_ app: String?, name: String? = nil, datagram: Int? = nil) {
        let name = name ?? app ?? "unknown"
        let flow = ShapedFlow(app: app) { [unowned self] limit in
            let bytes = datagram ?? limit
            moved[name, default: 0] += bytes
            return Transfer(bytes: bytes, hasMore: true)
        }
        flows.append(flow)
        shaper.activate(flow, now: now)
    }

    /// Measures the steady rate, after the opening burst is over.
    func measure(seconds: Double, shortestSleep: UInt64 = 1_000_000) {
        run(seconds: 1, shortestSleep: shortestSleep)
        moved = [:]
        run(seconds: seconds, shortestSleep: shortestSleep)
    }

    func run(seconds: Double, shortestSleep: UInt64 = 1_000_000) {
        let end = now + UInt64(seconds * 1e9)
        while now < end, let next = shaper.run(now: now, budget: 256 * 1024) {
            now = max(next, now + shortestSleep)
        }
        now = max(now, end)
    }

    /// KiB per second.
    func rate(_ name: String, over seconds: Double) -> Double {
        Double(moved[name] ?? 0) / seconds / 1024
    }
}

final class LimiterTests: XCTestCase {
    private let kib = 1024

    func testGlobalLimitHoldsFromSlowToFast() {
        for limit in [8_000, 64_000, 512_000, 5_000_000, 50_000_000] {
            let simulation = Simulation()
            simulation.shaper.setLimits(global: limit, apps: [:], now: simulation.now)
            simulation.addGreedyFlow("a")
            simulation.measure(seconds: 20, shortestSleep: 4_000_000)
            XCTAssertEqual(Double(simulation.moved["a"]!) / 20, Double(limit), accuracy: Double(limit) * 0.02, "\(limit)")
        }
    }

    func testLimitedAppGetsItsShareBesideABusyOne() {
        let simulation = Simulation()
        simulation.shaper.setLimits(global: 1024 * kib, apps: ["a": 256 * kib], now: simulation.now)
        simulation.addGreedyFlow("a")
        for _ in 0..<4 { simulation.addGreedyFlow("b") }
        simulation.measure(seconds: 8)
        XCTAssertEqual(simulation.rate("a", over: 8), 256, accuracy: 6)
        XCTAssertEqual(simulation.rate("b", over: 8), 768, accuracy: 14)
    }

    func testAppsShareEquallyWhateverTheirConnectionCount() {
        let simulation = Simulation()
        simulation.shaper.setLimits(global: 1024 * kib, apps: ["a": 512 * kib], now: simulation.now)
        for _ in 0..<2 { simulation.addGreedyFlow("a") }
        simulation.addGreedyFlow("b")
        simulation.measure(seconds: 8)
        XCTAssertEqual(simulation.rate("a", over: 8), 512, accuracy: 10)
        XCTAssertEqual(simulation.rate("b", over: 8), 512, accuracy: 10)
    }

    func testThreeAppsWithDifferentLimits() {
        let simulation = Simulation()
        simulation.shaper.setLimits(global: 1024 * kib, apps: ["a": 256 * kib, "b": 64 * kib], now: simulation.now)
        simulation.addGreedyFlow("a")
        simulation.addGreedyFlow("b")
        for _ in 0..<6 { simulation.addGreedyFlow("c") }
        simulation.measure(seconds: 8)
        XCTAssertEqual(simulation.rate("a", over: 8), 256, accuracy: 6)
        XCTAssertEqual(simulation.rate("b", over: 8), 64, accuracy: 3)
        XCTAssertEqual(simulation.rate("c", over: 8), 704, accuracy: 14)
    }

    func testAppLimitAboveGlobalDoesNotBypassIt() {
        let simulation = Simulation()
        simulation.shaper.setLimits(global: 100_000, apps: ["a": 1_000_000], now: simulation.now)
        simulation.addGreedyFlow("a")
        simulation.measure(seconds: 10)
        XCTAssertEqual(Double(simulation.moved["a"]!) / 10, 100_000, accuracy: 2_000)
    }

    func testConnectionsOfOneAppShareEqually() {
        let simulation = Simulation()
        simulation.shaper.setLimits(global: nil, apps: ["a": 300_000], now: simulation.now)
        for name in ["1", "2", "3"] { simulation.addGreedyFlow("a", name: name) }
        simulation.measure(seconds: 10)
        for name in ["1", "2", "3"] {
            XCTAssertEqual(Double(simulation.moved[name]!) / 10, 100_000, accuracy: 3_000)
        }
    }

    func testDatagramsLargerThanATurnStillAverageOut() {
        let simulation = Simulation()
        simulation.shaper.setLimits(global: 16_000, apps: [:], now: simulation.now)
        simulation.addGreedyFlow("a", datagram: 1400)
        simulation.measure(seconds: 20)
        XCTAssertEqual(Double(simulation.moved["a"]!) / 20, 16_000, accuracy: 400)
    }

    func testChangingAndRemovingALimitWhileRunning() {
        let simulation = Simulation()
        simulation.shaper.setLimits(global: 100_000, apps: [:], now: simulation.now)
        simulation.addGreedyFlow("a")
        simulation.measure(seconds: 5)
        simulation.shaper.setLimits(global: 400_000, apps: [:], now: simulation.now)
        simulation.measure(seconds: 5)
        XCTAssertEqual(Double(simulation.moved["a"]!) / 5, 400_000, accuracy: 10_000)
        simulation.shaper.setLimits(global: nil, apps: [:], now: simulation.now)
        XCTAssertEqual(simulation.shaper.run(now: simulation.now, budget: 1000), simulation.now, "only the budget should stop it")
    }

    func testAssigningAFlowMovesItToThatAppsLimit() {
        let simulation = Simulation()
        simulation.shaper.setLimits(global: nil, apps: ["a": 50_000], now: simulation.now)
        var bytes = 0
        let flow = ShapedFlow(app: nil) { bytes += $0; return Transfer(bytes: $0, hasMore: true) }
        simulation.shaper.activate(flow, now: simulation.now)
        simulation.shaper.assign(flow, to: "a", now: simulation.now)
        simulation.run(seconds: 1)
        bytes = 0
        simulation.run(seconds: 10)
        XCTAssertEqual(Double(bytes) / 10, 50_000, accuracy: 1_000)
    }

    func testFlowMayActivateItselfDuringItsTurn() {
        let shaper = Shaper()
        var turns = 0
        var flow: ShapedFlow!
        flow = ShapedFlow(app: "a") { _ in
            turns += 1
            if turns < 3 { shaper.activate(flow, now: 0) }
            return Transfer(bytes: 1, hasMore: false)
        }
        shaper.activate(flow, now: 0)
        XCTAssertNil(shaper.run(now: 0, budget: 1000))
        XCTAssertEqual(turns, 3)
        XCTAssertTrue(shaper.isIdle)
    }

    func testPausesOfTheWholeProcessDoNotLowerTheAverage() {
        let simulation = Simulation()
        simulation.shaper.setLimits(global: 512_000, apps: [:], now: simulation.now)
        simulation.addGreedyFlow("a")
        simulation.run(seconds: 1)
        simulation.moved = [:]
        for _ in 0..<20 {
            simulation.run(seconds: 0.4)
            simulation.now += 100_000_000
        }
        XCTAssertEqual(Double(simulation.moved["a"]!) / 10, 512_000, accuracy: 10_000)
    }

    func testBurstAfterALongPauseIsBounded() {
        let simulation = Simulation()
        simulation.shaper.setLimits(global: 500_000, apps: [:], now: simulation.now)
        simulation.addGreedyFlow("a")
        simulation.run(seconds: 1)
        simulation.now += 60_000_000_000
        simulation.moved = [:]
        _ = simulation.shaper.run(now: simulation.now, budget: .max)
        XCTAssertLessThanOrEqual(simulation.moved["a"]!, 110_000)
    }

    func testIdleShaperNeedsNoWakeUp() {
        let shaper = Shaper()
        shaper.setLimits(global: 1000, apps: [:], now: 0)
        XCTAssertNil(shaper.run(now: 0, budget: 1000))
    }
}
