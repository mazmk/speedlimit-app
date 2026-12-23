import SwiftUI

@main
struct SpeedBreakerApp: App {
    @State private var model = AppModel()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            TabView {
                DashboardView().tabItem { Label("Dashboard", systemImage: "gauge.with.dots.needle.50percent") }
                AppsView().tabItem { Label("Apps", systemImage: "square.grid.2x2") }
                ChecksView().tabItem { Label("Checks", systemImage: "checklist") }
            }
            .environment(model)
            .task(id: scenePhase) {
                guard scenePhase == .active else { return }
                await model.follow()
            }
        }
    }
}
