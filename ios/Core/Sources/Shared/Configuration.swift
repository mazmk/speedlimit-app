import Foundation

/// Everything the user can set. The app writes it, the extensions only read it.
public struct Configuration: Codable, Equatable {
    public static let currentVersion = 1
    /// Below this most connections time out. Blocking is a separate setting.
    public static let lowestLimit = 8_000
    public static let highestLimit = 10_000_000_000

    public var version = Configuration.currentVersion
    public var isEnabled = false
    /// Bytes per second. `nil` means unlimited, never zero.
    public var downloadLimit: Int?
    public var uploadLimit: Int?
    /// Keyed by bundle identifier.
    public var rules: [String: AppRule] = [:]
    /// Ask for the owner of every connection, not only those of apps with rules.
    public var identifiesAllApps = true
    public var identification = IdentificationMethod.firstData

    public init() {}

    public static func validLimit(_ value: Int?) -> Int? {
        value.map { min(max($0, lowestLimit), highestLimit) }
    }

    /// What the engine and the filter should enforce now. Empty while the master switch is off.
    public var activeRules: [String: AppRule] {
        isEnabled ? rules.filter { $0.value.isOn && $0.value.mode != .normal } : [:]
    }

    public var blockedApps: Set<String> {
        Set(activeRules.filter { $0.value.mode == .blocked }.keys)
    }

    public func appLimits(_ limit: KeyPath<AppRule, Int?>) -> [String: Int] {
        activeRules.filter { $0.value.mode == .limited }
            .compactMapValues { Self.validLimit($0[keyPath: limit]) }
    }
}

public struct AppRule: Codable, Equatable {
    public enum Mode: String, Codable, CaseIterable {
        case normal, limited, blocked
    }

    public var mode = Mode.normal
    /// Turning a rule off keeps its values.
    public var isOn = true
    public var downloadLimit: Int?
    public var uploadLimit: Int?

    public init(mode: Mode = .normal, isOn: Bool = true, downloadLimit: Int? = nil, uploadLimit: Int? = nil) {
        self.mode = mode
        self.isOn = isOn
        self.downloadLimit = downloadLimit
        self.uploadLimit = uploadLimit
    }
}

/// How the content filter tells the tunnel which app owns a connection. Which one works best on a
/// real iPhone is the main question this prototype answers.
public enum IdentificationMethod: String, Codable, CaseIterable {
    /// Hold each connection until its first data. The local port is known by then, so the match is exact.
    case firstData
    /// Hold each connection as it's created. Earliest, but the local port may be missing.
    case newConnection
    /// Don't hold connections. Ask iOS to report them afterwards.
    case report
}
