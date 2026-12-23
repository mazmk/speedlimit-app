import NetworkExtension
import Networking
import Shared

/// Sees every new connection together with the app that opened it. Blocks apps, and passes the
/// owner of other connections on, so the tunnel can apply that app's limit.
///
/// iOS doesn't let this extension write or send anything. It asks for "rules" instead, which
/// hands the connection to `FilterControlProvider`. It never reads page contents.
final class FilterDataProvider: NEFilterDataProvider {
    private let watcher = SharedStore.current.map(ConfigurationWatcher.init(store:))
    /// Apps already passed on at least once, so that new ones appear in the app list.
    private var known: Set<String> = []

    override func startFilter(completionHandler: @escaping (Error?) -> Void) {
        completionHandler(nil)
    }

    override func stopFilter(with reason: NEProviderStopReason, completionHandler: @escaping () -> Void) {
        completionHandler()
    }

    override func handleNewFlow(_ flow: NEFilterFlow) -> NEFilterNewFlowVerdict {
        // Whenever something is missing, let the connection through. A filter must not break the internet.
        guard let configuration = watcher?.configuration, configuration.isEnabled,
              let app = flow.sourceAppIdentifier.flatMap(AppIdentifier.bundleIdentifier(from:)),
              app != AppIdentifier.ownApp, !app.hasPrefix(AppIdentifier.ownApp + ".")
        else { return .allow() }
        if configuration.blockedApps.contains(app) { return .drop() }

        let isNew = known.insert(app).inserted
        guard isNew || configuration.identifiesAllApps || configuration.activeRules[app] != nil else { return .allow() }
        switch configuration.identification {
        case .newConnection:
            return .needRules()
        case .firstData:
            if flow.localPort != nil { return .needRules() }
            return .filterDataVerdict(withFilterInbound: true, peekInboundBytes: 1, filterOutbound: true, peekOutboundBytes: 1)
        case .report:
            let verdict = NEFilterNewFlowVerdict.allow()
            verdict.shouldReport = true
            return verdict
        }
    }

    override func handleOutboundData(from flow: NEFilterFlow, readBytesStartOffset offset: Int, readBytes: Data) -> NEFilterDataVerdict {
        .needRules()
    }

    override func handleInboundData(from flow: NEFilterFlow, readBytesStartOffset offset: Int, readBytes: Data) -> NEFilterDataVerdict {
        .needRules()
    }

    override func handleOutboundDataComplete(for flow: NEFilterFlow) -> NEFilterDataVerdict { .allow() }
    override func handleInboundDataComplete(for flow: NEFilterFlow) -> NEFilterDataVerdict { .allow() }
}
