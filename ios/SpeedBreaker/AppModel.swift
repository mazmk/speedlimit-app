import NetworkExtension
import Observation
import Shared

/// Connects the screens to the tunnel and the filter. What it shows as active comes from iOS and
/// the running engine, never from the saved switch position.
@MainActor @Observable
final class AppModel {
    enum State: Equatable {
        case unavailable(Unavailable)
        case off
        case starting
        case active
        case stopping
        /// Should be on, but iOS or another VPN turned it off.
        case interrupted
    }

    /// Reasons why this copy can't limit anything, whatever the user does in the app.
    enum Unavailable: Equatable {
        case noNetworkPermission, noSharedFolder, simulator
    }

    struct Speed: Equatable {
        var download = 0.0
        var upload = 0.0
    }

    let signing = SigningInfo.current
    private(set) var configuration: Configuration
    private(set) var state: State = .off
    private(set) var isFilterRunning = false
    private(set) var status: TunnelStatus?
    private(set) var speed = Speed()
    private(set) var appSpeeds: [String: Speed] = [:]
    private(set) var history: [Speed] = []
    private(set) var seenApps: Set<String> = []
    var problem: String?

    @ObservationIgnored private let store = SharedStore.current
    @ObservationIgnored private var manager: NETunnelProviderManager?

    init() {
        configuration = store?.loadConfiguration() ?? Configuration()
        if let unavailable { state = .unavailable(unavailable) }
    }

    private var unavailable: Unavailable? {
        #if targetEnvironment(simulator)
        return .simulator
        #else
        if signing?.canRunTunnel != true { return .noNetworkPermission }
        return store == nil ? .noSharedFolder : nil
        #endif
    }

    var isAvailable: Bool { unavailable == nil }
    /// Blocking and per-app limits need the filter, which has stricter signing rules.
    var canControlApps: Bool { isAvailable && signing?.canRunFilter == true }

    // MARK: Actions

    func setEnabled(_ enabled: Bool) async {
        guard isAvailable else { return }
        problem = nil
        update { $0.isEnabled = enabled }
        do {
            if enabled { try await start() } else { try await stop() }
        } catch {
            problem = error.localizedDescription
            if enabled { update { $0.isEnabled = false } }
        }
        refreshState()
    }

    func update(_ change: (inout Configuration) -> Void) {
        guard let store else { return }
        var changed = configuration
        change(&changed)
        do {
            try store.save(changed)
            configuration = changed
        } catch {
            problem = "Your change couldn't be saved. \(error.localizedDescription)"
            return
        }
        send(.reloadConfiguration) { _ in }
    }

    private func start() async throws {
        let manager = try await loadManager() ?? NETunnelProviderManager()
        let settings = NETunnelProviderProtocol()
        settings.providerBundleIdentifier = AppIdentifier.ownApp + ".PacketTunnel"
        settings.serverAddress = "This iPhone"
        manager.protocolConfiguration = settings
        manager.localizedDescription = "speed-breaker"
        manager.isEnabled = true
        try await manager.saveToPreferences()
        // Without loading again, the first start after creating the configuration fails.
        try await manager.loadFromPreferences()
        self.manager = manager
        try manager.connection.startVPNTunnel()

        guard canControlApps else { return }
        do {
            try await setFilter(true)
        } catch {
            // Global limits work without the filter.
            problem = "Per-app rules are off, because iOS refused the content filter: \(error.localizedDescription)"
        }
    }

    private func stop() async throws {
        manager?.connection.stopVPNTunnel()
        if isFilterRunning { try await setFilter(false) }
    }

    private func setFilter(_ enabled: Bool) async throws {
        let filter = NEFilterManager.shared()
        try await filter.loadFromPreferences()
        if filter.providerConfiguration == nil {
            let configuration = NEFilterProviderConfiguration()
            configuration.filterSockets = true
            filter.providerConfiguration = configuration
            filter.localizedDescription = "speed-breaker"
        }
        filter.isEnabled = enabled
        try await filter.saveToPreferences()
        isFilterRunning = filter.isEnabled
    }

    private func loadManager() async throws -> NETunnelProviderManager? {
        try await NETunnelProviderManager.loadAllFromPreferences().first
    }

    // MARK: Watching

    /// Updates the screens once a second, while the app is visible.
    func follow() async {
        guard isAvailable else { return }
        manager = try? await loadManager()
        if canControlApps, (try? await NEFilterManager.shared().loadFromPreferences()) != nil {
            isFilterRunning = NEFilterManager.shared().isEnabled
        }
        while !Task.isCancelled {
            refreshState()
            seenApps = store?.loadSeenApps() ?? []
            send(.status) { [weak self] data in
                guard let data, let status = try? JSONDecoder().decode(TunnelStatus.self, from: data) else { return }
                Task { @MainActor in self?.receive(status) }
            }
            try? await Task.sleep(for: .seconds(1))
        }
    }

    private func refreshState() {
        guard isAvailable else { return }
        switch manager?.connection.status {
        case .connected: state = .active
        case .connecting, .reasserting: state = .starting
        case .disconnecting: state = .stopping
        default: state = configuration.isEnabled ? .interrupted : .off
        }
        if state != .active {
            status = nil
            speed = Speed()
            appSpeeds = [:]
            history = []
        }
    }

    private func receive(_ new: TunnelStatus) {
        guard state == .active else { return }
        defer { status = new }
        guard let old = status, new.time > old.time, new.total.downloaded >= old.total.downloaded else { return }
        let seconds = Double(new.time - old.time) / 1e9
        func speed(_ before: TunnelStatus.Traffic, _ after: TunnelStatus.Traffic) -> Speed {
            // Totals of one app can shrink, when a connection turns out to belong to another.
            Speed(download: max(0, Double(after.downloaded) - Double(before.downloaded)) / seconds,
                  upload: max(0, Double(after.uploaded) - Double(before.uploaded)) / seconds)
        }
        self.speed = speed(old.total, new.total)
        appSpeeds = Dictionary(uniqueKeysWithValues: new.apps.map { ($0, speed(old.apps[$0] ?? .init(), $1)) })
        history = (history + [self.speed]).suffix(60)
    }

    private func send(_ message: TunnelMessage, answer: @escaping (Data?) -> Void) {
        guard let session = manager?.connection as? NETunnelProviderSession, session.status == .connected else { return }
        try? session.sendProviderMessage(Data(message.rawValue.utf8), responseHandler: answer)
    }
}
