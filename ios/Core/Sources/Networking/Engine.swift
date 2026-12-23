import CLwIP
import CSystem
import Foundation
import Limiter
import Shared

/// Forwards the tunnel's traffic through ordinary sockets and applies the limits on the way.
///
/// One thread does everything, driven by `poll`. Public methods may be called from any thread.
public final class Engine {
    public struct Options {
        public var mtu = 1500
        public var maximumConnections = 512
        /// Bundle identifier of the app itself.
        public var ownApp = "com.mazmk.speedlimit"
        /// Changes where connections really go. Only tests use it.
        var dial: (Endpoint) -> Endpoint = { $0 }

        public init() {}

        /// Sends every connection to this computer instead, keeping the port.
        public mutating func redirectToLoopback() {
            dial = { Endpoint(text: $0.isIPv6 ? "::1" : "127.0.0.1", port: $0.port)! }
        }
    }

    public struct OutgoingPacket {
        public var data: Data
        public var isIPv6: Bool
    }

    static let bufferSize = 65536
    private static let dnsBytesPerSecond = 4_000.0
    /// Bytes moved per direction before looking at new packets again.
    private static let turn = 256 * 1024
    /// Sleeping a little longer saves power, and the burst allowance makes up for it.
    private static let shortestSleep: UInt64 = 4_000_000

    let options: Options
    private let deliver: ([OutgoingPacket]) -> Void

    // Shared between threads, guarded by the lock.
    private let lock = NSLock()
    private var tasks: [() -> Void] = []
    private var heartbeatTime = MonotonicClock.now
    private var isStopping = false
    private let wakeRead: Int32
    private let wakeWrite: Int32

    // Engine thread only.
    let downloads = Shaper()
    let uploads = Shaper()
    let buffer = UnsafeMutableRawBufferPointer.allocate(byteCount: Engine.bufferSize, alignment: 16)
    var droppedPackets = 0
    private var unsupportedPackets = 0
    private var configuration = Configuration()
    private var attributor: Attributor
    private var flows: [FlowKey: Flow] = [:]
    private var listeners: [Endpoint: Int] = [:]
    private var deferred: [() -> Void] = []
    private var flushes: [TCPFlow] = []
    private var outgoing: [OutgoingPacket] = []
    private var total = TunnelStatus.Traffic()
    private var apps: [String: TunnelStatus.Traffic] = [:]
    private var dnsTokens = Engine.dnsBytesPerSecond
    private var dnsUpdated = MonotonicClock.now
    private var nextSweep: UInt64 = 0

    /// - Parameter deliver: receives packets for the apps, on the engine thread.
    public init(options: Options = Options(), deliver: @escaping ([OutgoingPacket]) -> Void) {
        self.options = options
        self.deliver = deliver
        attributor = Attributor(ownApp: options.ownApp)
        var ends: [Int32] = [-1, -1]
        precondition(pipe(&ends) == 0, "out of file descriptors")
        for end in ends { _ = fcntl(end, F_SETFL, O_NONBLOCK) }
        wakeRead = ends[0]
        wakeWrite = ends[1]
    }

    deinit {
        close(wakeRead)
        close(wakeWrite)
        buffer.deallocate()
    }

    // MARK: Any thread

    public func start() {
        Self.raiseSocketLimit()
        let thread = Thread { [self] in run() }
        thread.name = "SpeedLimit engine"
        thread.qualityOfService = .userInitiated
        thread.start()
    }

    /// Ends all connections and the thread.
    public func stop() {
        lock.lock()
        isStopping = true
        lock.unlock()
        wake()
    }

    /// Takes packets from the apps. `done` runs once they're handled, so the caller can wait for
    /// it before reading more.
    public func receive(_ packets: [Data], done: @escaping () -> Void = {}) {
        perform { [self] in
            let now = MonotonicClock.now
            for packet in packets { handle(packet, now: now) }
            done()
        }
    }

    public func apply(_ configuration: Configuration) {
        perform { [self] in update(configuration) }
    }

    public func identify(_ records: [IdentityRecord]) {
        perform { [self] in
            let now = MonotonicClock.now
            for record in records { apply(attributor.add(record, now: now), now: now) }
        }
    }

    /// For when the phone changed networks. Sockets of the old network are dead, and apps reconnect.
    public func resetConnections() {
        perform { [self] in
            for flow in Array(flows.values) { finish(flow, reset: true) }
        }
    }

    public func status(_ completion: @escaping (TunnelStatus) -> Void) {
        perform { [self] in completion(makeStatus()) }
    }

    /// When the thread last showed signs of life, or `nil` if it has nothing to do.
    public var stalledSince: UInt64? {
        lock.lock()
        defer { lock.unlock() }
        return tasks.isEmpty ? nil : heartbeatTime
    }

    private func perform(_ task: @escaping () -> Void) {
        lock.lock()
        // An idle engine sleeps, so its heartbeat is old. Start counting from the first task.
        if tasks.isEmpty { heartbeatTime = MonotonicClock.now }
        tasks.append(task)
        lock.unlock()
        wake()
    }

    private func wake() {
        var byte: UInt8 = 1
        _ = write(wakeWrite, &byte, 1)
    }

    /// iOS gives extensions 256 descriptors by default.
    private static func raiseSocketLimit() {
        #if canImport(Darwin)
        let resource = RLIMIT_NOFILE
        #else
        let resource = __rlimit_resource_t(RLIMIT_NOFILE.rawValue)
        #endif
        var limit = rlimit()
        guard getrlimit(resource, &limit) == 0, limit.rlim_cur < 2048 else { return }
        limit.rlim_cur = min(2048, limit.rlim_max)
        setrlimit(resource, &limit)
    }

    // MARK: Loop

    private func run() {
        let context = Unmanaged.passUnretained(self).toOpaque()
        sl_stack_init(sl_callbacks(
            ctx: context,
            output: { context, bytes, length, isIPv6 in
                Engine.from(context).emit(Data(bytes: bytes!, count: length), isIPv6: isIPv6)
            },
            accepted: { context, conn, app, remote in
                Engine.from(context).accepted(conn!, key: FlowKey(transport: .tcp, app: Endpoint(app), remote: Endpoint(remote)))
            },
            readable: { _, flow in TCPFlow.from(flow).appIsReadable(now: MonotonicClock.now) },
            writable: { _, flow in TCPFlow.from(flow).appIsWritable(now: MonotonicClock.now) },
            failed: { context, flow in
                let flow = TCPFlow.from(flow)
                Engine.from(context).later { flow.engine.finish(flow, reset: true) }
            }
        ), UInt16(options.mtu))

        var polled: [pollfd] = []
        var waiting: [Flow] = []
        var running = true
        while running {
            #if canImport(Darwin)
            running = autoreleasepool { step(&polled, &waiting) }
            #else
            running = step(&polled, &waiting)
            #endif
        }
        for flow in Array(flows.values) { finish(flow, reset: true) }
        runDeferred()
        deliverOutgoing()
    }

    private static func from(_ context: UnsafeMutableRawPointer?) -> Engine {
        Unmanaged<Engine>.fromOpaque(context!).takeUnretainedValue()
    }

    private func step(_ polled: inout [pollfd], _ waiting: inout [Flow]) -> Bool {
        lock.lock()
        let stopping = isStopping
        let tasks = self.tasks
        self.tasks.removeAll(keepingCapacity: true)
        heartbeatTime = MonotonicClock.now
        lock.unlock()
        if stopping { return false }
        for task in tasks { task() }

        let stackDelay = sl_stack_tick()
        runDeferred()
        let now = MonotonicClock.now
        let nextDownload = downloads.run(now: now, budget: Self.turn)
        let nextUpload = uploads.run(now: now, budget: Self.turn)
        for flow in flushes { flow.flush() }
        flushes.removeAll(keepingCapacity: true)
        runDeferred()
        sweep(now: now)
        deliverOutgoing()

        // Sleep until a socket is ready, a packet arrives, or something is due.
        var delay = UInt64.max
        for next in [nextDownload, nextUpload].compactMap({ $0 }) {
            delay = min(delay, next <= now ? 0 : max(next - now, Self.shortestSleep))
        }
        if stackDelay != UInt32.max { delay = min(delay, UInt64(stackDelay) * 1_000_000) }
        if !flows.isEmpty { delay = min(delay, nextSweep > now ? nextSweep - now : 0) }

        polled.removeAll(keepingCapacity: true)
        waiting.removeAll(keepingCapacity: true)
        polled.append(pollfd(fd: wakeRead, events: Int16(POLLIN), revents: 0))
        for flow in flows.values where flow.waitsForRead || flow.waitsForWrite {
            guard let socket = flow.socket else { continue }
            let events = (flow.waitsForRead ? POLLIN : 0) | (flow.waitsForWrite ? POLLOUT : 0)
            polled.append(pollfd(fd: socket.descriptor, events: Int16(events), revents: 0))
            waiting.append(flow)
        }
        let timeout = delay == .max ? -1 : Int32(min((delay + 999_999) / 1_000_000, 60_000))
        let t0 = MonotonicClock.now // DIAG
        let got = poll(&polled, nfds_t(polled.count), timeout)
        if timeout >= 0 { let el = Int((MonotonicClock.now - t0) / 1_000_000); if got == 0 { Diag.n += 1; let late = el - Int(timeout); Diag.sum += late; Diag.worst = max(Diag.worst, late); if late > 10 { Diag.over10 += 1 }; if late > 40 { Diag.over40 += 1 } } }
        guard got > 0 else { return true }

        if polled[0].revents != 0 {
            var drain = [UInt8](repeating: 0, count: 256)
            while read(wakeRead, &drain, drain.count) == drain.count {}
        }
        let ready = MonotonicClock.now
        for (index, flow) in waiting.enumerated() where polled[index + 1].revents != 0 && !flow.isClosed {
            flow.lastActive = ready
            flow.socketReady(now: ready)
        }
        return true
    }

    /// Runs `action` once lwIP isn't in the middle of something.
    func later(_ action: @escaping () -> Void) {
        deferred.append(action)
    }

    private func runDeferred() {
        while !deferred.isEmpty {
            let actions = deferred
            deferred.removeAll()
            for action in actions { action() }
        }
    }

    func emit(_ packet: Data, isIPv6: Bool) {
        outgoing.append(OutgoingPacket(data: packet, isIPv6: isIPv6))
    }

    private func deliverOutgoing() {
        guard !outgoing.isEmpty else { return }
        deliver(outgoing)
        outgoing.removeAll(keepingCapacity: true)
    }

    func needsFlush(_ flow: TCPFlow) {
        if flushes.last !== flow { flushes.append(flow) }
    }

    // MARK: Packets

    private func handle(_ data: Data, now: UInt64) {
        data.withUnsafeBytes { bytes in
            guard let packet = Packet(bytes) else {
                unsupportedPackets += 1
                return
            }
            switch packet.key.transport {
            case .tcp:
                if let flow = flows[packet.key] as? TCPFlow {
                    flow.lastActive = now
                    // While connecting, the app only repeats its request.
                    if flow.waitsForWrite, !flow.isOpen { return }
                } else if packet.isConnectionRequest {
                    openTCP(packet.key, request: data, now: now)
                    return
                }
                feedStack(bytes, destination: packet.key.remote)
            case .udp:
                let flow = flows[packet.key] as? UDPFlow ?? openUDP(packet.key, now: now)
                flow?.send(UnsafeRawBufferPointer(rebasing: bytes[packet.payload]), now: now)
            }
        }
    }

    func feedStack(_ packet: UnsafeRawBufferPointer, destination: Endpoint) {
        sl_stack_input(packet.baseAddress!.assumingMemoryBound(to: UInt8.self), packet.count, destination.forStack)
    }

    private func openTCP(_ key: FlowKey, request: Data, now: UInt64) {
        guard makeRoom(now: now) else {
            request.withUnsafeBytes { feedStack($0, destination: key.remote) }
            return
        }
        let flow = TCPFlow(engine: self, key: key, request: request, now: now)
        flows[key] = flow
        apply(attributor.opened(key, now: now), now: now)
        if !flow.isClosed { flow.start() }
    }

    /// `nil` if there's no room, or the app that owns it is blocked.
    private func openUDP(_ key: FlowKey, now: UInt64) -> UDPFlow? {
        guard makeRoom(now: now) else {
            droppedPackets += 1
            return nil
        }
        let flow = UDPFlow(engine: self, key: key, now: now)
        flows[key] = flow
        // Name lookups come from the system, not from the app that needs them.
        if !flow.isDNS { apply(attributor.opened(key, now: now), now: now) }
        return flow.isClosed ? nil : flow
    }

    private func makeRoom(now: UInt64) -> Bool {
        guard flows.count >= options.maximumConnections else { return true }
        let quiet = flows.values.filter { flow in
            guard let tcp = flow as? TCPFlow else { return true }
            return tcp.isOpen && now - min(now, tcp.lastActive) > 300_000_000_000
        }
        guard let victim = quiet.min(by: { ($0 is TCPFlow ? 1 : 0, $0.lastActive) < ($1 is TCPFlow ? 1 : 0, $1.lastActive) })
        else { return false }
        finish(victim, reset: true)
        return true
    }

    private func sweep(now: UInt64) {
        guard now >= nextSweep else { return }
        nextSweep = now + 1_000_000_000
        for flow in Array(flows.values) where now > flow.lastActive + flow.patience { finish(flow, reset: true) }
    }

    func finish(_ flow: Flow, reset: Bool) {
        guard !flow.isClosed else { return }
        downloads.remove(flow.download)
        uploads.remove(flow.upload)
        flow.close(reset: reset)
        attributor.closed(flow.key)
        if flows[flow.key] === flow { flows[flow.key] = nil }
        // Callers may still be using it further up.
        later { withExtendedLifetime(flow) {} }
    }

    // MARK: Handshakes

    private func accepted(_ conn: OpaquePointer, key: FlowKey) {
        if let flow = flows[key] as? TCPFlow {
            flow.accepted(conn)
        } else {
            later { sl_conn_abort(conn) }
        }
    }

    func listen(to remote: Endpoint) -> Bool {
        guard sl_listen(remote.forStack) else { return false }
        listeners[remote, default: 0] += 1
        return true
    }

    func stopListening(to remote: Endpoint) {
        guard let count = listeners[remote] else { return }
        if count > 1 {
            listeners[remote] = count - 1
        } else {
            listeners[remote] = nil
            sl_unlisten(remote.forStack)
        }
    }

    // MARK: Rules

    private func update(_ configuration: Configuration) {
        self.configuration = configuration
        let now = MonotonicClock.now
        let isOn = configuration.isEnabled
        downloads.setLimits(global: isOn ? Configuration.validLimit(configuration.downloadLimit) : nil,
                            apps: configuration.appLimits(\.downloadLimit), now: now)
        uploads.setLimits(global: isOn ? Configuration.validLimit(configuration.uploadLimit) : nil,
                          apps: configuration.appLimits(\.uploadLimit), now: now)
        let blocked = configuration.blockedApps
        for flow in Array(flows.values) {
            if let app = flow.app, blocked.contains(app) {
                finish(flow, reset: true)
            } else {
                resizeBuffers(of: flow)
            }
        }
    }

    private func apply(_ changes: [Attributor.Change], now: UInt64) {
        for change in changes {
            guard let flow = flows[change.key] else { continue }
            if let old = flow.app {
                apps[old]?.downloaded -= flow.downloaded
                apps[old]?.uploaded -= flow.uploaded
            }
            flow.app = change.app
            if let app = change.app {
                apps[app, default: .init()].downloaded += flow.downloaded
                apps[app, default: .init()].uploaded += flow.uploaded
                if configuration.blockedApps.contains(app) {
                    finish(flow, reset: true)
                    continue
                }
            }
            downloads.assign(flow.download, to: change.app, now: now)
            uploads.assign(flow.upload, to: change.app, now: now)
            resizeBuffers(of: flow)
        }
    }

    private func resizeBuffers(of flow: Flow) {
        if let size = bufferSize(for: flow.app) { flow.socket?.setBufferSize(size) }
    }

    /// The lower of the app's limit and the global one.
    private func limit(for app: String?, download: Bool) -> Int? {
        guard configuration.isEnabled else { return nil }
        let global = Configuration.validLimit(download ? configuration.downloadLimit : configuration.uploadLimit)
        let own = app.flatMap { configuration.appLimits(download ? \.downloadLimit : \.uploadLimit)[$0] }
        return [global, own].compactMap { $0 }.min()
    }

    /// A quarter second of data at the current limit. `nil` when unlimited.
    func queueSize(for app: String?, download: Bool) -> Int? {
        limit(for: app, download: download).map { $0 / 4 }
    }

    /// `nil` leaves the choice to the system, which grows buffers as needed.
    func bufferSize(for app: String?) -> Int? {
        let sizes = [true, false].compactMap { queueSize(for: app, download: $0) }
        return sizes.max().map { min(max($0, 32 * 1024), 1024 * 1024) }
    }

    /// Whether name lookups may skip the queue. Capped, so this can't become a way around the limit.
    func allowsDNS(_ bytes: Int, now: UInt64) -> Bool {
        dnsTokens = min(Self.dnsBytesPerSecond, dnsTokens + Double(now - min(dnsUpdated, now)) / 1e9 * Self.dnsBytesPerSecond)
        dnsUpdated = max(now, dnsUpdated)
        guard dnsTokens > 0 else { return false }
        dnsTokens -= Double(bytes)
        return true
    }

    // MARK: Counting

    func count(_ flow: Flow, downloaded: Int = 0, uploaded: Int = 0) {
        flow.downloaded += UInt64(downloaded)
        flow.uploaded += UInt64(uploaded)
        total.downloaded += UInt64(downloaded)
        total.uploaded += UInt64(uploaded)
        if let app = flow.app {
            apps[app, default: .init()].downloaded += UInt64(downloaded)
            apps[app, default: .init()].uploaded += UInt64(uploaded)
        }
    }

    private func makeStatus() -> TunnelStatus {
        var status = TunnelStatus()
        status.time = MonotonicClock.now
        status.total = total
        status.apps = apps
        status.identification = attributor.statistics
        status.openConnections = flows.count
        status.droppedPackets = droppedPackets
        status.unsupportedPackets = unsupportedPackets
        status.memoryBytes = sl_memory_footprint()
        return status
    }
}

private extension TCPFlow {
    static func from(_ context: UnsafeMutableRawPointer?) -> TCPFlow {
        Unmanaged<TCPFlow>.fromOpaque(context!).takeUnretainedValue()
    }
}

public enum Diag { // DIAG
    public static var n = 0, sum = 0, worst = 0, over10 = 0, over40 = 0
    public static func dump() { print("DIAG timeouts \(n) mean late \(n == 0 ? 0 : Double(sum) / Double(n)) ms worst \(worst) >10:\(over10) >40:\(over40) lost \(Limiter.diagLost) starved \(diagStarved)"); n = 0; sum = 0; worst = 0; over10 = 0; over40 = 0; Limiter.diagLost = 0; diagStarved = 0 }
}
public var diagStarved = 0
