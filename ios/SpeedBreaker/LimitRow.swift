import Shared
import SwiftUI

/// Chooses a limit from presets or a custom value.
struct LimitRow: View {
    private static let presets = [64_000, 128_000, 256_000, 512_000, 1_000_000, 2_000_000, 5_000_000]

    let title: String
    let limit: Int?
    let onChange: (Int?) -> Void

    @State private var isEntering = false
    @State private var custom = ""

    var body: some View {
        LabeledContent(title) {
            Menu(limit.map { ByteFormat.speed(Double($0)) } ?? "Unlimited") {
                Button("Unlimited") { onChange(nil) }
                ForEach(Self.presets, id: \.self) { preset in
                    Button(ByteFormat.speed(Double(preset))) { onChange(preset) }
                }
                Button("Custom…") {
                    custom = limit.map { String($0 / 1000) } ?? ""
                    isEntering = true
                }
            }
        }
        .alert(title, isPresented: $isEntering) {
            TextField("KB/s", text: $custom).keyboardType(.numberPad)
            Button("Cancel", role: .cancel) {}
            Button("Set") {
                // Clamped before multiplying, so a long number can't overflow.
                guard let value = Int(custom) else { return }
                onChange(Configuration.validLimit(min(value, Configuration.highestLimit / 1000) * 1000))
            }
        } message: {
            Text("In KB/s, at least \(Configuration.lowestLimit / 1000). 1 KB/s is 1000 bytes per second.")
        }
    }
}
