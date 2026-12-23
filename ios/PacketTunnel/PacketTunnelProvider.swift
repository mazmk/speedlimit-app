import CSystem
import Network
import NetworkExtension
import Networking
import Shared

/// Receives the phone's traffic from iOS and hands it to the engine. All on this phone: the
/// "server address" iOS asks for is a label, and nothing is sent to a VPN server.
final class PacketTunnelProvider: NEPacketTunnelProvider {
    private static let mtu = 1500
    private static let stallLimit: UInt64 = 10_000_000_000

    private let queue = DispatchQueue(label: "tunnel")
    private var engine: Engine?
    private var store: SharedStore?
    private var identities: IdentityRing.Reader?
    private var identitySignal: DarwinNotification?
    private var pathMonitor: NWPathMonitor?
    private var currentInterface: String?
    private var watchdog: DispatchSourceTimer?

    override func startTunnel(options: [String: NSObject]?, completionHandler: @escaping (Error?) -> Void) {
        queue.async { [self] in
            guard let store = SharedStore.current else {
                completionHandler(TunnelError.noSharedFolder)
                return
            }
            self.store = store
            setTunnelNetworkSettings(Self.settings()) { [self] error in
                if let error {
                    completionHandler(error)
                    return
                }
                queue.async { [self] in
                    startEngine(store)
                    completionHandler(nil)
                }
            }
        }
    }

    private func startEngine(_ store: SharedStore) {
        var options = Engine.Options()
        options.mtu = Self.mtu
        options.ownApp = AppIdentifier.ownApp
        let engine = Engine(options: options) { [weak self] packets in
            self?.packetFlow.writePackets(packets.map(\.data), withProtocols: packets.map { NSNumber(value: $0.isIPv6 ? AF_INET6 : AF_INET) })
        }
        self.engine = engine
        engine.apply(store.loadConfiguration() ?? Configuration())
        engine.start()
        readPackets(into: engine)

        identities = IdentityRing.Reader(url: store.identityFile)
        identitySignal = DarwinNotification(name: IdentityRing.notification) { [weak self] in
            self?.queue.async { [weak self] in
                guard let self, let records = identities?.readNew(), !records.isEmpty else { return }
                self.engine?.identify(records)
            }
        }
        watchNetwork()
        watchEngine()
    }

    private func readPackets(into engine: Engine) {
        packetFlow.readPackets { [weak self] packets, _ in
            // Reading more only after these are handled keeps memory bounded.
            engine.receive(packets) { self?.readPackets(into: engine) }
        }
    }

    override func stopTunnel(with reason: NEProviderStopReason, completionHandler: @escaping () -> Void) {
        queue.async { [self] in
            pathMonitor?.cancel()
            watchdog?.cancel()
            identitySignal = nil
            engine?.stop()
            engine = nil
            completionHandler()
        }
    }

    override func handleAppMessage(_ messageData: Data, completionHandler: ((Data?) -> Void)?) {
        queue.async { [self] in
            switch String(data: messageData, encoding: .utf8).flatMap(TunnelMessage.init) {
            case .status:
                guard let engine else {
                    completionHandler?(nil)
                    return
                }
                engine.status { completionHandler?(try? JSONEncoder().encode($0)) }
            case .reloadConfiguration:
                engine?.apply(store?.loadConfiguration() ?? Configuration())
                completionHandler?(nil)
            case nil:
                completionHandler?(nil)
            }
        }
    }

    // MARK: Safety

    /// If the engine hangs, closing the tunnel gives normal internet back.
    private func watchEngine() {
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + 5, repeating: 5, leeway: .seconds(1))
        timer.setEventHandler { [weak self] in
            guard let self, let since = engine?.stalledSince, MonotonicClock.now > since + Self.stallLimit else { return }
            cancelTunnelWithError(TunnelError.engineStalled)
        }
        timer.resume()
        watchdog = timer
    }

    /// Moving between Wi-Fi and mobile data kills open sockets and may change the DNS servers.
    private func watchNetwork() {
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self, path.status == .satisfied,
                  let interface = path.availableInterfaces.first(where: { $0.type != .other && $0.type != .loopback })?.name
            else { return }
            defer { currentInterface = interface }
            guard let old = currentInterface, old != interface else { return }
            engine?.resetConnections()
            reasserting = true
            // The network's own DNS servers are only visible while ours aren't set.
            setTunnelNetworkSettings(nil) { [weak self] _ in
                self?.setTunnelNetworkSettings(Self.settings()) { [weak self] error in
                    self?.reasserting = false
                    if let error { self?.cancelTunnelWithError(error) }
                }
            }
        }
        monitor.start(queue: queue)
        pathMonitor = monitor
    }

    // MARK: Settings

    private static func settings() -> NEPacketTunnelNetworkSettings {
        let settings = NEPacketTunnelNetworkSettings(tunnelRemoteAddress: "127.0.0.1")
        settings.mtu = NSNumber(value: mtu)

        // Local networks stay outside, so printing and casting keep working.
        let ipv4 = NEIPv4Settings(addresses: ["198.18.0.1"], subnetMasks: ["255.255.255.252"])
        ipv4.includedRoutes = [.default()]
        ipv4.excludedRoutes = [
            NEIPv4Route(destinationAddress: "10.0.0.0", subnetMask: "255.0.0.0"),
            NEIPv4Route(destinationAddress: "172.16.0.0", subnetMask: "255.240.0.0"),
            NEIPv4Route(destinationAddress: "192.168.0.0", subnetMask: "255.255.0.0"),
            NEIPv4Route(destinationAddress: "169.254.0.0", subnetMask: "255.255.0.0"),
            NEIPv4Route(destinationAddress: "224.0.0.0", subnetMask: "240.0.0.0"),
        ]
        settings.ipv4Settings = ipv4

        let ipv6 = NEIPv6Settings(addresses: ["fd5e:ed11:317::1"], networkPrefixLengths: [126])
        ipv6.includedRoutes = [.default()]
        ipv6.excludedRoutes = [
            NEIPv6Route(destinationAddress: "fe80::", networkPrefixLength: 10),
            NEIPv6Route(destinationAddress: "fc00::", networkPrefixLength: 7),
            NEIPv6Route(destinationAddress: "ff00::", networkPrefixLength: 8),
        ]
        settings.ipv6Settings = ipv6

        let servers = systemDNSServers()
        if !servers.isEmpty {
            let dns = NEDNSSettings(servers: servers)
            dns.matchDomains = [""] // all names
            settings.dnsSettings = dns
        }
        return settings
    }

    private static func systemDNSServers() -> [String] {
        let longest = Int(SL_DNS_TEXT)
        return withUnsafeTemporaryAllocation(of: CChar.self, capacity: 4 * longest) { text in
            (0..<Int(sl_dns_servers(text.baseAddress, 4))).map { String(cString: text.baseAddress! + $0 * longest) }
        }
    }
}

enum TunnelError: LocalizedError {
    case noSharedFolder, engineStalled

    var errorDescription: String? {
        switch self {
        case .noSharedFolder: return "This copy was signed without the App Group that speed-breaker's parts share."
        case .engineStalled: return "The limiter stopped responding, so it was turned off to restore your internet."
        }
    }
}
