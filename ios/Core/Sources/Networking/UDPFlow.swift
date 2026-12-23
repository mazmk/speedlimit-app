import Foundation
import Limiter

/// One pair of local and remote address. UDP has no way to pause the sender, so data above the
/// limit waits in a small queue and is dropped when that's full. QUIC and calls then slow down.
final class UDPFlow: Flow {
    private static let smallestQueue = 6_000
    private static let largestQueue = 256 * 1024

    private var connection: Socket?
    private var outgoing: [Data] = []
    private var outgoingBytes = 0
    let isDNS: Bool

    override var socket: Socket? { connection }
    override var patience: UInt64 { isDNS ? 10_000_000_000 : 60_000_000_000 }

    override init(engine: Engine, key: FlowKey, now: UInt64) {
        isDNS = key.remote.port == 53
        super.init(engine: engine, key: key, now: now)
        // The kernel's buffer is the download queue, which keeps it out of the extension's memory.
        connection = Socket(connectingTo: engine.options.dial(key.remote), stream: false,
                            bufferSize: engine.bufferSize(for: nil))
        waitsForRead = connection != nil
    }

    func send(_ payload: UnsafeRawBufferPointer, now: UInt64) {
        lastActive = now
        // Slow name lookups make everything feel broken, so they skip the queue, up to a cap.
        if isDNS, outgoing.isEmpty, engine.allowsDNS(payload.count, now: now) {
            transmit(payload)
            return
        }
        let room = min(max(engine.queueSize(for: app, download: false) ?? Self.largestQueue, Self.smallestQueue), Self.largestQueue)
        guard outgoingBytes + payload.count <= room else {
            engine.droppedPackets += 1
            return
        }
        outgoing.append(Data(payload))
        outgoingBytes += payload.count
        engine.uploads.activate(upload, now: now)
    }

    private func transmit(_ payload: UnsafeRawBufferPointer) {
        guard let connection else { return }
        if case .bytes(let count) = connection.send(payload) {
            engine.count(self, uploaded: count)
        } else {
            engine.droppedPackets += 1
        }
    }

    override func moveUp(_ limit: Int) -> Transfer {
        var bytes = 0
        var sent = 0
        while sent < outgoing.count, sent == 0 || bytes + outgoing[sent].count <= limit {
            outgoing[sent].withUnsafeBytes(transmit)
            bytes += outgoing[sent].count
            sent += 1
        }
        outgoing.removeFirst(sent)
        outgoingBytes -= bytes
        return Transfer(bytes: bytes, hasMore: !outgoing.isEmpty)
    }

    override func socketReady(now: UInt64) {
        waitsForRead = false
        if isDNS, engine.allowsDNS(0, now: now) {
            let moved = moveDown(Engine.bufferSize).bytes
            _ = engine.allowsDNS(moved, now: now)
        } else {
            engine.downloads.activate(download, now: now)
        }
    }

    override func moveDown(_ limit: Int) -> Transfer {
        guard let connection else { return Transfer(bytes: 0, hasMore: false) }
        var bytes = 0
        while bytes < limit {
            switch connection.receive(into: engine.buffer) {
            case .bytes(let count):
                engine.emit(Packet.udp(from: key.remote, to: key.app,
                                       payload: UnsafeRawBufferPointer(rebasing: engine.buffer.prefix(count))),
                            isIPv6: key.remote.isIPv6)
                engine.count(self, downloaded: count)
                bytes += count
                if count == 0 { bytes += 1 } // An empty datagram still uses a turn
            case .wouldBlock, .failed:
                // A failure here is an ICMP error such as "port unreachable". The flow may recover.
                waitsForRead = true
                return Transfer(bytes: bytes, hasMore: false)
            }
        }
        return Transfer(bytes: bytes, hasMore: true)
    }

    override func close(reset: Bool) {
        connection = nil
        outgoing = []
        outgoingBytes = 0
        super.close(reset: reset)
    }
}
