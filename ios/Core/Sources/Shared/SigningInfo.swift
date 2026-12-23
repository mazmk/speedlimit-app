import Foundation

/// How this copy was signed, read from the provisioning profile inside the bundle.
///
/// Sideloading tools rename the bundle identifier and the App Group, so neither can be a constant.
/// The profile also says whether iOS will run the tunnel and the filter at all.
public struct SigningInfo: Equatable {
    public static let baseGroup = "group.com.mazmk.speedbreaker"

    public var appGroups: [String]
    public var networkExtensions: [String]
    /// Development signing. iOS only lifts its content filter restrictions for these builds.
    public var isDevelopment: Bool
    public var expires: Date?

    public var canRunTunnel: Bool { networkExtensions.contains("packet-tunnel-provider") }
    public var canRunFilter: Bool { networkExtensions.contains("content-filter-provider") && isDevelopment }

    /// The group shared by the app and all extensions. Tools add a suffix to our name, and may add
    /// further groups that differ per extension.
    public var sharedGroup: String? {
        appGroups.filter { $0 == Self.baseGroup || $0.hasPrefix(Self.baseGroup + ".") }
            .min { ($0.count, $0) < ($1.count, $1) }
    }

    public init(appGroups: [String], networkExtensions: [String], isDevelopment: Bool, expires: Date?) {
        self.appGroups = appGroups
        self.networkExtensions = networkExtensions
        self.isDevelopment = isDevelopment
        self.expires = expires
    }

    /// - Parameter profile: contents of `embedded.mobileprovision`, a property list inside a signature.
    public init?(profile: Data) {
        guard let start = profile.range(of: Data("<?xml".utf8)),
              let end = profile.range(of: Data("</plist>".utf8), in: start.lowerBound..<profile.endIndex),
              let plist = try? PropertyListSerialization.propertyList(
                from: profile.subdata(in: start.lowerBound..<end.upperBound), format: nil) as? [String: Any],
              let entitlements = plist["Entitlements"] as? [String: Any]
        else { return nil }
        appGroups = entitlements["com.apple.security.application-groups"] as? [String] ?? []
        networkExtensions = entitlements["com.apple.developer.networking.networkextension"] as? [String] ?? []
        isDevelopment = entitlements["get-task-allow"] as? Bool ?? false
        expires = plist["ExpirationDate"] as? Date
    }

    /// `nil` when the bundle has no profile, as in the simulator.
    public static let current: SigningInfo? = Bundle.main
        .url(forResource: "embedded", withExtension: "mobileprovision")
        .flatMap { try? Data(contentsOf: $0) }
        .flatMap(SigningInfo.init(profile:))
}
