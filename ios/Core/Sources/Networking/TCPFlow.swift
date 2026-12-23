import CLwIP
import Foundation
import Limiter

/// One TCP connection, ended on the phone and continued through an ordinary socket.
///
/// Limits never drop TCP data. Without tokens the engine stops reading, the window closes, and the
/// sender slows down by itself.
final class TCPFlow: Flow {
    private enum Phase {
        /// Reaching the real server. The app's request waits, so connection errors stay truthful.
        case connecting(request: Data)
        /// The server answered. The app now completes its handshake with lwIP.
        case handshaking
        case open(OpaquePointer)
        case closed
    }

    private var phase: Phase
    private var connection: Socket?
    private var serverFinished = false
    private var appFinished = false

    override var socket: Socket? { connection }

    override var patience: UInt64 {
        switch phase {
        case .connecting: return 75_000_000_000
        case .handshaking: return 20_000_000_000
        // A half-closed connection has little reason to stay silent for long.
        default: return serverFinished || appFinished ? 300_000_000_000 : 7_200_000_000_000
        }
    }

    /// Whether the engine may end this quiet connection to make room.
    var isOpen: Bool {
        if case .open = phase { return true }
        return false
    }

    init(engine: Engine, key: FlowKey, request: Data, now: UInt64) {
        phase = .connecting(request: request)
        super.init(engine: engine, key: key, now: now)
    }

    /// Separate from `init`, because the owner may already be known by then.
    func start() {
        connection = Socket(connectingTo: engine.options.dial(key.remote), stream: true, bufferSize: engine.bufferSize(for: app))
        if connection == nil {
            engine.finish(self, reset: true)
        } else {
            waitsForWrite = true
        }
    }


    override func socketReady(now: UInt64) {
        switch phase {
        case .connecting(let request):
            waitsForWrite = false
            guard connection?.isConnected == true, engine.listen(to: key.remote) else {
                engine.finish(self, reset: true)
                return
            }
            phase = .handshaking
            lastActive = now
            request.withUnsafeBytes { engine.feedStack($0, destination: key.remote) }
        case .open:
            if waitsForRead {
                waitsForRead = false
                engine.downloads.activate(download, now: now)
            }
            if waitsForWrite {
                waitsForWrite = false
                engine.uploads.activate(upload, now: now)
            }
        case .handshaking, .closed:
            break
        }
    }

    /// The app completed its handshake.
    func accepted(_ conn: OpaquePointer) {
        guard case .handshaking = phase else {
            engine.later { sl_conn_abort(conn) }
            return
        }
        phase = .open(conn)
        sl_conn_set_context(conn, Unmanaged.passUnretained(self).toOpaque())
        waitsForRead = true
        engine.later { [engine, key] in engine.stopListening(to: key.remote) }
    }

    override func moveDown(_ limit: Int) -> Transfer {
        guard case .open(let conn) = phase, let connection, !serverFinished else { return Transfer(bytes: 0, hasMore: false) }
        let room = min(limit, Int(sl_conn_space(conn)), Engine.bufferSize)
        // Without room, lwIP's "writable" callback queues this flow again.
        guard room > 0 else { return Transfer(bytes: 0, hasMore: false) }
        let target = UnsafeMutableRawBufferPointer(rebasing: engine.buffer.prefix(room))
        switch connection.receive(into: target) {
        case .bytes(0):
            serverFinished = true
            sl_conn_finish_writing(conn)
            engine.needsFlush(self)
            finishIfDone()
            return Transfer(bytes: 0, hasMore: false)
        case .bytes(let count):
            guard sl_conn_write(conn, target.baseAddress!.assumingMemoryBound(to: UInt8.self), count) else {
                engine.finish(self, reset: true)
                return Transfer(bytes: count, hasMore: false)
            }
            engine.needsFlush(self)
            engine.count(self, downloaded: count)
            if count < room { waitsForRead = true }
            return Transfer(bytes: count, hasMore: count == room)
        case .wouldBlock:
            waitsForRead = true
        case .failed:
            engine.finish(self, reset: true)
        }
        return Transfer(bytes: 0, hasMore: false)
    }

    /// The app acknowledged data, so there's room again.
    func appIsWritable(now: UInt64) {
        guard !serverFinished, !waitsForRead else { return }
        engine.downloads.activate(download, now: now)
    }

    /// The app sent data or finished sending.
    func appIsReadable(now: UInt64) {
        guard !waitsForWrite else { return }
        engine.uploads.activate(upload, now: now)
    }

    override func moveUp(_ limit: Int) -> Transfer {
        guard case .open(let conn) = phase, let connection, !appFinished else { return Transfer(bytes: 0, hasMore: false) }
        var bytes = 0
        if sl_conn_pending(conn) > 0 {
            var wanted = 0
            let result = withUnsafeTemporaryAllocation(of: iovec.self, capacity: 16) { parts -> Socket.Result in
                let count = Int(sl_conn_peek(conn, parts.baseAddress, 16, limit))
                wanted = parts.prefix(count).reduce(0) { $0 + $1.iov_len }
                return connection.send(UnsafeMutableBufferPointer(rebasing: parts.prefix(count)))
            }
            switch result {
            case .bytes(let count):
                bytes = count
                sl_conn_consume(conn, count)
                engine.needsFlush(self)
                engine.count(self, uploaded: count)
                if count < wanted { waitsForWrite = true }
            case .wouldBlock:
                waitsForWrite = true
            case .failed:
                engine.finish(self, reset: true)
                return Transfer(bytes: 0, hasMore: false)
            }
        }
        if sl_conn_pending(conn) == 0, sl_conn_app_finished(conn) {
            appFinished = true
            connection.finishSending()
            finishIfDone()
        }
        if sl_conn_pending(conn) == 0 { diagStarved += 1 } // DIAG
        return Transfer(bytes: bytes, hasMore: !waitsForWrite && sl_conn_pending(conn) > 0)
    }

    func flush() {
        if case .open(let conn) = phase { sl_conn_flush(conn) }
    }

    private func finishIfDone() {
        if serverFinished, appFinished { engine.finish(self, reset: false) }
    }

    override func close(reset: Bool) {
        switch phase {
        case .connecting(let request):
            // Without a listener, lwIP answers the app's request with a reset.
            if reset { request.withUnsafeBytes { engine.feedStack($0, destination: key.remote) } }
        case .handshaking:
            engine.stopListening(to: key.remote)
        case .open(let conn):
            if reset { sl_conn_abort(conn) } else { sl_conn_close(conn) }
        case .closed:
            break
        }
        phase = .closed
        connection = nil
        super.close(reset: reset)
    }
}
