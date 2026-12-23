import Foundation
import Limiter

/// What TCP and UDP connections have in common.
class Flow {
    unowned let engine: Engine
    let key: FlowKey
    var app: String?
    var lastActive: UInt64
    var downloaded: UInt64 = 0
    var uploaded: UInt64 = 0
    /// Set while the engine should wake up for the socket. Cleared while waiting for the shaper.
    var waitsForRead = false
    var waitsForWrite = false
    private(set) var isClosed = false

    private(set) lazy var download = ShapedFlow(app: app) { [unowned self] in moveDown($0) }
    private(set) lazy var upload = ShapedFlow(app: app) { [unowned self] in moveUp($0) }

    init(engine: Engine, key: FlowKey, now: UInt64) {
        self.engine = engine
        self.key = key
        lastActive = now
    }

    var socket: Socket? { nil }

    /// The socket is ready for something this flow waited for.
    func socketReady(now: UInt64) {}
    func moveDown(_ limit: Int) -> Transfer { Transfer(bytes: 0, hasMore: false) }
    func moveUp(_ limit: Int) -> Transfer { Transfer(bytes: 0, hasMore: false) }
    /// How long the flow may stay silent, in nanoseconds.
    var patience: UInt64 { 0 }

    /// Releases everything. Subclasses call super last.
    func close(reset: Bool) {
        isClosed = true
    }
}
