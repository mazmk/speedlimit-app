import Foundation

/// The folder that the app and its extensions share.
public struct SharedStore {
    public let folder: URL

    public init(folder: URL) {
        self.folder = folder
    }

    #if canImport(Darwin)
    /// `nil` when this copy was signed without the App Group.
    public static let current: SharedStore? = FileManager.default
        .containerURL(forSecurityApplicationGroupIdentifier: SigningInfo.current?.sharedGroup ?? SigningInfo.baseGroup)
        .map(SharedStore.init(folder:))
    #endif

    private var configurationFile: URL { folder.appendingPathComponent("configuration.json") }
    private var seenAppsFile: URL { folder.appendingPathComponent("seen-apps.json") }
    public var identityFile: URL { folder.appendingPathComponent("identities.ring") }

    /// `nil` if nothing was saved, or a newer version of the app saved it.
    public func loadConfiguration() -> Configuration? {
        guard let data = try? Data(contentsOf: configurationFile),
              let configuration = try? JSONDecoder().decode(Configuration.self, from: data),
              configuration.version <= Configuration.currentVersion
        else { return nil }
        return configuration
    }

    public func save(_ configuration: Configuration) throws {
        try write(JSONEncoder().encode(configuration), to: configurationFile)
    }

    /// Bundle identifiers of apps the filter has seen using the network.
    public func loadSeenApps() -> Set<String> {
        guard let data = try? Data(contentsOf: seenAppsFile) else { return [] }
        return (try? JSONDecoder().decode(Set<String>.self, from: data)) ?? []
    }

    /// Only the filter's control extension writes this.
    public func saveSeenApps(_ apps: Set<String>) throws {
        try write(JSONEncoder().encode(apps.sorted()), to: seenAppsFile)
    }

    private func write(_ data: Data, to file: URL) throws {
        #if canImport(Darwin)
        // The extensions also run while the phone is locked.
        try data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try data.write(to: file, options: .atomic)
        #endif
    }
}

/// Reads the configuration again only after it changed. Cheap enough to call for every connection.
public final class ConfigurationWatcher {
    private let store: SharedStore
    private var modified: timespec?
    private var cached: Configuration?

    public init(store: SharedStore) {
        self.store = store
    }

    /// `nil` when there is none, in which case nothing may be restricted.
    public var configuration: Configuration? {
        var info = stat()
        let path = store.folder.appendingPathComponent("configuration.json").path
        guard stat(path, &info) == 0 else {
            modified = nil
            cached = nil
            return nil
        }
        #if canImport(Darwin)
        let time = info.st_mtimespec
        #else
        let time = info.st_mtim
        #endif
        if modified?.tv_sec != time.tv_sec || modified?.tv_nsec != time.tv_nsec {
            modified = time
            cached = store.loadConfiguration()
        }
        return cached
    }
}
