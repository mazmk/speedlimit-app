import NetworkExtension
import Networking
import Shared

/// Writes down which app owns a connection, where the tunnel can read it. Keeps the current
/// connections only, and never a history.
final class FilterControlProvider: NEFilterControlProvider {
    private let queue = DispatchQueue(label: "filter-control")
    private let store = SharedStore.current
    private lazy var ring = store.flatMap { IdentityRing.Writer(url: $0.identityFile) }
    private lazy var seenApps = store?.loadSeenApps() ?? []

    override func startFilter(completionHandler: @escaping (Error?) -> Void) {
        completionHandler(nil)
    }

    override func stopFilter(with reason: NEProviderStopReason, completionHandler: @escaping () -> Void) {
        queue.async { [self] in
            ring?.clear()
            completionHandler()
        }
    }

    override func handleNewFlow(_ flow: NEFilterFlow, completionHandler: @escaping (NEFilterControlVerdict) -> Void) {
        queue.async { [self] in
            publish(flow)
            // The connection waits for this answer, so give it in every case.
            completionHandler(.allow(withUpdateRules: false))
        }
    }

    override func handle(_ report: NEFilterReport) {
        guard let flow = report.flow, report.event == .newFlow else { return }
        queue.async { [self] in publish(flow) }
    }

    private func publish(_ flow: NEFilterFlow) {
        guard let app = flow.sourceAppIdentifier.flatMap(AppIdentifier.bundleIdentifier(from:)) else { return }
        if let record = flow.identityRecord(app: app) {
            ring?.append(record)
            DarwinNotification.post(IdentityRing.notification)
        }
        if seenApps.insert(app).inserted { try? store?.saveSeenApps(seenApps) }
    }
}
