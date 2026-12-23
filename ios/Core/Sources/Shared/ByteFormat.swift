import Foundation

public enum SpeedUnit: String, Codable, CaseIterable {
    case bytes, bits
}

/// Speeds use decimal units: 1 KB/s is 1000 bytes per second, or 8 kbit/s.
public enum ByteFormat {
    public static func speed(_ bytesPerSecond: Double, unit: SpeedUnit = .bytes) -> String {
        switch unit {
        case .bytes: return scaled(bytesPerSecond, ["B/s", "KB/s", "MB/s", "GB/s"])
        case .bits: return scaled(bytesPerSecond * 8, ["bit/s", "kbit/s", "Mbit/s", "Gbit/s"])
        }
    }

    public static func size(_ bytes: UInt64) -> String {
        scaled(Double(bytes), ["B", "KB", "MB", "GB", "TB"])
    }

    private static func scaled(_ value: Double, _ units: [String]) -> String {
        var value = max(0, value)
        var index = 0
        // 999.5 would print as 1000, so move up before that.
        while value >= 999.5, index < units.count - 1 {
            value /= 1000
            index += 1
        }
        let digits = index == 0 || value >= 99.95 ? 0 : 1
        return String(format: "%.\(digits)f", value) + " " + units[index]
    }
}
