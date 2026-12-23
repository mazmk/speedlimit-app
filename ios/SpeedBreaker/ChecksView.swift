import Shared
import SwiftUI

/// Shows what this copy may do, and how well connections are matched to apps on this iPhone.
struct ChecksView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        NavigationStack {
            Form {
                Section("This copy") {
                    row("Speed limits", model.isAvailable)
                    row("Blocking and per-app limits", model.canControlApps)
                    if let expires = model.signing?.expires {
                        LabeledContent("Signature expires", value: expires.formatted(date: .abbreviated, time: .omitted))
                    }
                    LabeledContent("Version", value: version)
                }
                if model.canControlApps { matching }
                if let status = model.status {
                    Section("Engine") {
                        LabeledContent("Open connections", value: "\(status.openConnections)")
                        LabeledContent("Dropped packets", value: "\(status.droppedPackets)")
                        LabeledContent("Unsupported packets", value: "\(status.unsupportedPackets)")
                        LabeledContent("Memory", value: ByteFormat.size(status.memoryBytes))
                    }
                }
            }
            .navigationTitle("Checks")
        }
    }

    private var matching: some View {
        Section {
            Picker("Method", selection: Binding(get: { model.configuration.identification },
                                                set: { method in model.update { $0.identification = method } })) {
                Text("At first data").tag(IdentificationMethod.firstData)
                Text("At connection").tag(IdentificationMethod.newConnection)
                Text("By report").tag(IdentificationMethod.report)
            }
            if let result = model.status?.identification {
                LabeledContent("Connections", value: "\(result.connections)")
                LabeledContent("Matched exactly", value: share(result.exact, of: result.connections))
                LabeledContent("Matched by destination", value: share(result.byDestination, of: result.connections))
                LabeledContent("Could be two apps", value: "\(result.ambiguous)")
                LabeledContent("Matched within 100 ms", value: share(result.within100ms, of: result.connections))
                LabeledContent("Slowest match", value: "\(result.slowestMilliseconds) ms")
                LabeledContent("Wrongly named speed-breaker", value: "\(result.misnamed)")
                LabeledContent("Reports without port", value: share(result.recordsWithoutPort, of: result.records))
                LabeledContent("Reports without address", value: share(result.recordsWithoutAddress, of: result.records))
            }
        } header: {
            Text("Matching connections to apps")
        } footer: {
            Text("Per-app limits only work for matched connections. The goal is 95% within 100 ms. Turn speed-breaker off and on to start counting again.")
        }
    }

    private func row(_ title: String, _ available: Bool) -> some View {
        LabeledContent(title) {
            Label(available ? "Allowed" : "Not allowed", systemImage: available ? "checkmark.circle.fill" : "xmark.circle")
                .foregroundStyle(available ? .green : .secondary)
        }
    }

    private func share(_ part: Int, of whole: Int) -> String {
        whole == 0 ? "–" : "\(part) (\(part * 100 / whole)%)"
    }

    private var version: String {
        let info = Bundle.main.infoDictionary
        return "\(info?["CFBundleShortVersionString"] as? String ?? "?") (\(info?["CFBundleVersion"] as? String ?? "?"))"
    }
}
