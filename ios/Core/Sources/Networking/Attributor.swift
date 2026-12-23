import Foundation
import Shared

/// Matches the content filter's records to the tunnel's connections.
///
/// Either can come first. A record with a local port matches exactly. Without one, the
/// destination and time have to do, and if two apps fit, neither is chosen.
struct Attributor {
    struct Change: Equatable {
        var key: FlowKey
        /// `nil` withdraws an earlier match that turned out to be ambiguous.
        var app: String?
    }

    /// How far apart a connection and a record without a port may be.
    static let window: UInt64 = 1_000_000_000
    /// How long an exact record waits for its connection.
    static let patience: UInt64 = 5_000_000_000

    private struct PortKey: Hashable {
        var transport: IdentityRecord.Transport
        var port: UInt16
    }

    private struct Open {
        var opened: UInt64
        var app: String?
        var isExact = false
        var isAmbiguous = false
    }

    private struct Record {
        var app: String
        var remote: Endpoint
        var value: IdentityRecord
        var isUsed = false
    }

    /// Bundle identifier of the app itself, whose extensions add a suffix.
    let ownApp: String
    private(set) var statistics = TunnelStatus.Identification()
    private var open: [FlowKey: Open] = [:]
    private var byPort: [PortKey: [FlowKey]] = [:]
    private var waiting: [IdentityRecord] = []
    private var byDestination: [Record] = []

    init(ownApp: String) {
        self.ownApp = ownApp
    }

    mutating func opened(_ key: FlowKey, now: UInt64) -> [Change] {
        statistics.connections += 1
        open[key] = Open(opened: now)
        byPort[PortKey(transport: key.transport, port: key.app.port), default: []].append(key)

        waiting.removeAll { now > $0.time + Self.patience }
        if let index = waiting.firstIndex(where: { Self.fits($0, key) }) {
            return matchExactly(waiting.remove(at: index), key, now: now)
        }
        if let index = byDestination.firstIndex(where: {
            !$0.isUsed && $0.remote == key.remote && $0.value.transport == key.transport && Self.near($0.value.time, now)
        }) {
            return matchByDestination(index, now: now)
        }
        return []
    }

    mutating func closed(_ key: FlowKey) {
        open[key] = nil
        let port = PortKey(transport: key.transport, port: key.app.port)
        byPort[port]?.removeAll { $0 == key }
        if byPort[port]?.isEmpty == true { byPort[port] = nil }
    }

    mutating func add(_ record: IdentityRecord, now: UInt64) -> [Change] {
        statistics.records += 1
        if record.localPort == nil { statistics.recordsWithoutPort += 1 }
        if record.remoteAddress == nil { statistics.recordsWithoutAddress += 1 }

        if let port = record.localPort {
            let match = byPort[PortKey(transport: record.transport, port: port)]?.first { Self.fits(record, $0) }
            if isOwn(record.app) {
                // Our own sockets are reported too. Only one that sits inside the tunnel is a mix-up.
                if match != nil { statistics.misnamed += 1 }
                return []
            }
            guard let match else {
                waiting.append(record)
                return []
            }
            return matchExactly(record, match, now: now)
        }

        guard !isOwn(record.app),
              let remote = record.remoteAddress.flatMap({ Endpoint(text: $0, port: record.remotePort) })
        else { return [] }
        byDestination.removeAll { !Self.near($0.value.time, now) }
        byDestination.append(Record(app: record.app, remote: remote, value: record))
        return matchByDestination(byDestination.count - 1, now: now)
    }

    private func isOwn(_ app: String) -> Bool {
        app == ownApp || app.hasPrefix(ownApp + ".")
    }

    private static func near(_ a: UInt64, _ b: UInt64) -> Bool {
        (a > b ? a - b : b - a) <= window
    }

    private static func fits(_ record: IdentityRecord, _ key: FlowKey) -> Bool {
        guard record.transport == key.transport, record.localPort == key.app.port, record.remotePort == key.remote.port else { return false }
        guard let address = record.remoteAddress else { return true }
        return Endpoint(text: address, port: record.remotePort) == key.remote
    }

    private mutating func matchExactly(_ record: IdentityRecord, _ key: FlowKey, now: UInt64) -> [Change] {
        guard var connection = open[key], !connection.isExact else { return [] }
        if connection.app != nil {
            statistics.byDestination -= 1
        } else {
            noteDelay(since: connection.opened, now: now)
        }
        if connection.isAmbiguous { statistics.ambiguous -= 1 }
        statistics.exact += 1
        let changed = connection.app != record.app
        connection.app = record.app
        connection.isExact = true
        connection.isAmbiguous = false
        open[key] = connection
        return changed ? [Change(key: key, app: record.app)] : []
    }

    private mutating func matchByDestination(_ index: Int, now: UInt64) -> [Change] {
        let record = byDestination[index]
        let candidates = open.filter { key, connection in
            !connection.isExact && key.remote == record.remote && key.transport == record.value.transport
                && Self.near(connection.opened, record.value.time)
        }
        let isDisputed = byDestination.contains {
            $0.app != record.app && $0.remote == record.remote && $0.value.transport == record.value.transport
                && Self.near($0.value.time, record.value.time)
        }
        if isDisputed {
            var changes: [Change] = []
            for (key, var connection) in candidates where !connection.isAmbiguous {
                if connection.app != nil {
                    statistics.byDestination -= 1
                    changes.append(Change(key: key, app: nil))
                }
                connection.app = nil
                connection.isAmbiguous = true
                statistics.ambiguous += 1
                open[key] = connection
            }
            return changes
        }
        guard let key = candidates.filter({ $0.value.app == nil }).min(by: { $0.value.opened < $1.value.opened })?.key else { return [] }
        byDestination[index].isUsed = true
        noteDelay(since: open[key]!.opened, now: now)
        open[key]!.app = record.app
        statistics.byDestination += 1
        return [Change(key: key, app: record.app)]
    }

    private mutating func noteDelay(since opened: UInt64, now: UInt64) {
        let milliseconds = Int((now - min(opened, now)) / 1_000_000)
        if milliseconds <= 100 { statistics.within100ms += 1 }
        statistics.slowestMilliseconds = max(statistics.slowestMilliseconds, milliseconds)
    }
}
