import Shared
import SwiftUI

struct AppsView: View {
    @Environment(AppModel.self) private var model
    @State private var search = ""

    private struct Entry: Identifiable {
        let id: String
        var name: String { AppIdentifier.displayName(for: id) ?? id }
    }

    private var entries: [Entry] {
        model.seenApps.union(model.configuration.rules.keys).map(Entry.init)
            .filter { search.isEmpty || $0.name.localizedCaseInsensitiveContains(search) || $0.id.localizedCaseInsensitiveContains(search) }
            .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    var body: some View {
        NavigationStack {
            Group {
                if case .unavailable(let reason) = model.state {
                    UnavailableView(reason: reason)
                } else if !model.canControlApps {
                    ContentUnavailableView("Per-app control is unavailable", systemImage: "lock", description: Text(
                        "iOS only allows the content filter in copies signed for development. This one was signed for distribution. Limits for the whole iPhone still work."))
                } else if entries.isEmpty, search.isEmpty {
                    ContentUnavailableView("No apps yet", systemImage: "square.grid.2x2", description: Text(
                        "iOS doesn't let apps list what's installed. Turn speed-breaker on and use your apps, and they appear here when they go online."))
                } else {
                    list.searchable(text: $search)
                }
            }
            .navigationTitle("Apps")
        }
    }

    private var list: some View {
        List {
            Section {
                ForEach(entries) { entry in
                    NavigationLink {
                        AppRuleView(app: entry.id, name: entry.name)
                    } label: {
                        VStack(alignment: .leading) {
                            Text(entry.name)
                            Text(summary(entry.id)).font(.subheadline).foregroundStyle(.secondary)
                        }
                    }
                }
            } footer: {
                Text("Per-app limits haven't been tested on an iPhone yet. The Checks tab shows whether they work on yours.")
            }
        }
    }

    private func summary(_ app: String) -> String {
        let rule = model.configuration.rules[app]
        var text = "Normal"
        if let rule, rule.isOn {
            if rule.mode == .blocked { text = "Blocked" }
            if rule.mode == .limited { text = "Limited" }
        }
        if let speed = model.appSpeeds[app], speed.download + speed.upload > 0 {
            text += ", \(ByteFormat.speed(speed.download)) down, \(ByteFormat.speed(speed.upload)) up"
        }
        return text
    }
}

struct AppRuleView: View {
    @Environment(AppModel.self) private var model
    let app: String
    let name: String

    private var rule: AppRule { model.configuration.rules[app] ?? AppRule() }

    private func change(_ edit: @escaping (inout AppRule) -> Void) {
        model.update { edit(&$0.rules[app, default: AppRule()]) }
    }

    var body: some View {
        Form {
            Section {
                Picker("Internet access", selection: Binding(get: { rule.mode }, set: { mode in change { $0.mode = mode } })) {
                    Text("Normal").tag(AppRule.Mode.normal)
                    Text("Limited").tag(AppRule.Mode.limited)
                    Text("Blocked").tag(AppRule.Mode.blocked)
                }
                .pickerStyle(.inline)
                .labelsHidden()
            } footer: {
                if rule.mode == .blocked {
                    Text("Notifications may still arrive, because iOS delivers them itself.")
                }
            }
            if rule.mode == .limited {
                Section {
                    LimitRow(title: "Download limit", limit: rule.downloadLimit) { limit in change { $0.downloadLimit = limit } }
                    LimitRow(title: "Upload limit", limit: rule.uploadLimit) { limit in change { $0.uploadLimit = limit } }
                } footer: {
                    Text("The limit for the whole iPhone applies as well, so the lower one counts.")
                }
            }
            if rule.mode != .normal {
                Section { Toggle("Use this rule", isOn: Binding(get: { rule.isOn }, set: { on in change { $0.isOn = on } })) }
            }
            Section("Identifier") { Text(app).font(.footnote).textSelection(.enabled) }
        }
        .navigationTitle(name)
        .navigationBarTitleDisplayMode(.inline)
    }
}
