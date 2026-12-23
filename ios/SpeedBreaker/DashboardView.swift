import Charts
import Shared
import SwiftUI

struct DashboardView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        NavigationStack {
            Group {
                if case .unavailable(let reason) = model.state {
                    UnavailableView(reason: reason)
                } else {
                    controls
                }
            }
            .navigationTitle("speed-breaker")
        }
    }

    private var controls: some View {
        Form {
            Section {
                Toggle(isOn: Binding(get: { model.configuration.isEnabled }, set: { on in Task { await model.setEnabled(on) } })) {
                    Label(stateTitle, systemImage: stateIcon)
                }
            } footer: {
                Text(model.problem ?? stateExplanation)
            }

            if model.state == .active {
                Section("Now") {
                    LabeledContent { Text(ByteFormat.speed(model.speed.download)).monospacedDigit() } label: {
                        Label("Download", systemImage: "arrow.down")
                    }
                    LabeledContent { Text(ByteFormat.speed(model.speed.upload)).monospacedDigit() } label: {
                        Label("Upload", systemImage: "arrow.up")
                    }
                    SpeedChart(history: model.history)
                }
            }

            Section {
                LimitRow(title: "Download limit", limit: model.configuration.downloadLimit) { limit in model.update { $0.downloadLimit = limit } }
                LimitRow(title: "Upload limit", limit: model.configuration.uploadLimit) { limit in model.update { $0.uploadLimit = limit } }
            } header: {
                Text("Whole iPhone")
            } footer: {
                Text("Applies to all apps together. Devices on your local network and some iOS services aren't limited.")
            }

            if let total = model.status?.total {
                Section("Since it was turned on") {
                    LabeledContent("Downloaded", value: ByteFormat.size(total.downloaded))
                    LabeledContent("Uploaded", value: ByteFormat.size(total.uploaded))
                }
            }
        }
    }

    private var stateTitle: String {
        switch model.state {
        case .active: return "Limiting"
        case .starting: return "Starting"
        case .stopping: return "Stopping"
        case .interrupted: return "Interrupted"
        case .off, .unavailable: return "Off"
        }
    }

    private var stateIcon: String {
        switch model.state {
        case .active: return "checkmark.circle.fill"
        case .interrupted: return "exclamationmark.triangle.fill"
        case .starting, .stopping: return "hourglass"
        case .off, .unavailable: return "circle"
        }
    }

    private var stateExplanation: String {
        switch model.state {
        case .active: return "Traffic is handled on this iPhone. iOS shows a VPN sign, but nothing goes to a VPN server."
        case .interrupted: return "Nothing is limited or blocked right now. Another VPN may have taken over, or iOS stopped the limiter. Turn the switch off and on again to restart."
        case .starting, .stopping: return " "
        case .off, .unavailable: return "Your internet works normally. Turning this on asks for permission to add a VPN configuration, which stays on this iPhone."
        }
    }
}

/// Shown instead of the controls, so that nothing looks as if it worked.
struct UnavailableView: View {
    let reason: AppModel.Unavailable

    var body: some View {
        ContentUnavailableView {
            Label("Limiting is unavailable", systemImage: "network.slash")
        } description: {
            Text(explanation)
        }
    }

    private var explanation: String {
        switch reason {
        case .noNetworkPermission:
            return "This copy was signed without Apple's Network Extensions permission, so iOS won't let it limit or block anything. Apple only gives that permission to paid developer accounts. To use speed-breaker, sign the same file again with one."
        case .noSharedFolder:
            return "This copy was signed without the App Group that speed-breaker's parts use to work together. Sign it again with App Groups turned on."
        case .simulator:
            return "The simulator can't run network extensions. Use a real iPhone."
        }
    }
}

struct SpeedChart: View {
    let history: [AppModel.Speed]

    var body: some View {
        Chart(Array(history.enumerated()), id: \.offset) { index, speed in
            LineMark(x: .value("Second", index), y: .value("Speed", speed.download), series: .value("Direction", "Download"))
                .foregroundStyle(by: .value("Direction", "Download"))
            LineMark(x: .value("Second", index), y: .value("Speed", speed.upload), series: .value("Direction", "Upload"))
                .foregroundStyle(by: .value("Direction", "Upload"))
        }
        .chartXAxis(.hidden)
        .chartXScale(domain: 0...59)
        .chartYAxis {
            AxisMarks { value in
                AxisGridLine()
                AxisValueLabel { Text(ByteFormat.speed(value.as(Double.self) ?? 0)) }
            }
        }
        .frame(height: 140)
        .accessibilityLabel("Speed over the last minute")
    }
}
