import Shared
import XCTest
@testable import Networking

final class PacketTests: XCTestCase {
    private func endpoint(_ text: String, _ port: UInt16) -> Endpoint { Endpoint(text: text, port: port)! }

    func testUDPPacketsSurviveARoundTrip() {
        for (server, app) in [("93.184.216.34", "10.0.0.2"), ("2606:2800:220:1::1", "fd00::2")] {
            for size in [0, 1, 7, 1200] {
                let payload = Data((0..<size).map { UInt8(truncatingIfNeeded: $0 &* 7) })
                let data = payload.withUnsafeBytes { Packet.udp(from: endpoint(server, 443), to: endpoint(app, 50000), payload: $0) }
                data.withUnsafeBytes { bytes in
                    let packet = Packet(bytes)
                    XCTAssertEqual(packet?.key, FlowKey(transport: .udp, app: endpoint(server, 443), remote: endpoint(app, 50000)))
                    XCTAssertEqual(packet.map { Data(bytes[$0.payload]) }, payload)
                }
            }
        }
    }

    func testChecksumMatchesTheExampleInRFC1071() {
        let bytes: [UInt8] = [0x00, 0x01, 0xf2, 0x03, 0xf4, 0xf5, 0xf6, 0xf7]
        XCTAssertEqual(bytes.withUnsafeBytes { Packet.checksum($0) }, ~0xddf2)
    }

    func testTruncatedAndCorruptPacketsAreRejectedSafely() {
        let good = Data([1, 2, 3, 4]).withUnsafeBytes { Packet.udp(from: endpoint("1.2.3.4", 53), to: endpoint("10.0.0.2", 5000), payload: $0) }
        for length in 0..<good.count {
            good.prefix(length).withUnsafeBytes { XCTAssertNil(Packet($0), "\(length) bytes") }
        }
        var fragment = good
        fragment[6] = 0x20
        fragment.withUnsafeBytes { XCTAssertNil(Packet($0)) }
        var generator = SystemRandomNumberGenerator()
        for _ in 0..<20_000 {
            var noise = Data((0..<Int.random(in: 1...90)).map { _ in UInt8.random(in: 0...255, using: &generator) })
            noise[0] = Bool.random() ? 0x45 : 0x60
            noise.withUnsafeBytes { bytes in
                if let packet = Packet(bytes) { XCTAssertLessThanOrEqual(packet.payload.upperBound, bytes.count) }
            }
        }
    }

    func testMappedAddressesCompareAsIPv4() {
        XCTAssertEqual(Endpoint(text: "::ffff:1.2.3.4", port: 1), Endpoint(text: "1.2.3.4", port: 1))
        XCTAssertNotNil(Endpoint(text: "fe80::1%en0", port: 1))
        XCTAssertNil(Endpoint(text: "example.com", port: 1))
    }
}

final class AttributorTests: XCTestCase {
    private let second: UInt64 = 1_000_000_000

    private func key(_ port: UInt16, _ remote: String = "1.1.1.1") -> FlowKey {
        FlowKey(transport: .tcp, app: Endpoint(text: "10.0.0.2", port: port)!, remote: Endpoint(text: remote, port: 443)!)
    }

    private func record(_ app: String, port: UInt16?, _ remote: String? = "1.1.1.1", at time: UInt64) -> IdentityRecord {
        IdentityRecord(app: app, transport: .tcp, localPort: port, remoteAddress: remote, remotePort: 443, time: time)
    }

    func testRecordAfterConnection() {
        var attributor = Attributor(ownApp: "own")
        XCTAssertEqual(attributor.opened(key(1000), now: second), [])
        XCTAssertEqual(attributor.add(record("a", port: 1000, at: second), now: second + 20_000_000), [.init(key: key(1000), app: "a")])
        XCTAssertEqual(attributor.statistics.exact, 1)
        XCTAssertEqual(attributor.statistics.within100ms, 1)
        XCTAssertEqual(attributor.statistics.slowestMilliseconds, 20)
    }

    func testRecordBeforeConnection() {
        var attributor = Attributor(ownApp: "own")
        XCTAssertEqual(attributor.add(record("a", port: 1000, at: second), now: second), [])
        XCTAssertEqual(attributor.opened(key(1000), now: second + 1), [.init(key: key(1000), app: "a")])
    }

    func testStaleRecordIsNotUsedForALaterConnection() {
        var attributor = Attributor(ownApp: "own")
        _ = attributor.add(record("a", port: 1000, at: second), now: second)
        XCTAssertEqual(attributor.opened(key(1000), now: second * 10), [])
    }

    func testReusedPortToAnotherServerDoesNotMatch() {
        var attributor = Attributor(ownApp: "own")
        _ = attributor.opened(key(1000, "2.2.2.2"), now: second)
        XCTAssertEqual(attributor.add(record("a", port: 1000, at: second), now: second), [])
    }

    func testDestinationMatchWithoutPort() {
        var attributor = Attributor(ownApp: "own")
        _ = attributor.opened(key(1000), now: second)
        XCTAssertEqual(attributor.add(record("a", port: nil, at: second), now: second), [.init(key: key(1000), app: "a")])
        XCTAssertEqual(attributor.statistics.byDestination, 1)
        XCTAssertEqual(attributor.statistics.recordsWithoutPort, 1)
    }

    func testTwoAppsAtOneServerStayUnidentified() {
        var attributor = Attributor(ownApp: "own")
        _ = attributor.opened(key(1000), now: second)
        _ = attributor.opened(key(1001), now: second)
        _ = attributor.add(record("a", port: nil, at: second), now: second)
        let changes = attributor.add(record("b", port: nil, at: second), now: second)
        XCTAssertEqual(changes.count, 1)
        XCTAssertNil(changes.first?.app)
        XCTAssertEqual(attributor.statistics.byDestination, 0)
        XCTAssertEqual(attributor.statistics.ambiguous, 2)
        // An exact record settles it.
        XCTAssertEqual(attributor.add(record("b", port: 1001, at: second), now: second), [.init(key: key(1001), app: "b")])
        XCTAssertEqual(attributor.statistics.ambiguous, 1)
    }

    func testOwnSocketsAreIgnoredUnlessTheyNameAnotherAppsConnection() {
        var attributor = Attributor(ownApp: "own")
        _ = attributor.opened(key(1000), now: second)
        XCTAssertEqual(attributor.add(record("own.PacketTunnel", port: 4000, at: second), now: second), [])
        XCTAssertEqual(attributor.statistics.misnamed, 0)
        XCTAssertEqual(attributor.add(record("own.PacketTunnel", port: 1000, at: second), now: second), [])
        XCTAssertEqual(attributor.statistics.misnamed, 1)
    }

    func testClosedConnectionIsForgotten() {
        var attributor = Attributor(ownApp: "own")
        _ = attributor.opened(key(1000), now: second)
        attributor.closed(key(1000))
        XCTAssertEqual(attributor.add(record("a", port: nil, at: second), now: second), [])
    }
}
