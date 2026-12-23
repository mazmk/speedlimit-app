import Foundation

/// What the running tunnel reports to the app. Counters only grow while the tunnel runs.
public struct TunnelStatus: Codable, Equatable {
    public struct Traffic: Codable, Equatable {
        public var downloaded: UInt64 = 0
        public var uploaded: UInt64 = 0

        public init() {}
    }

    /// How well connections are matched to apps.
    public struct Identification: Codable, Equatable {
        /// TCP and UDP connections, without DNS.
        public var connections = 0
        /// Matched by local port, which can't be wrong.
        public var exact = 0
        /// Matched by destination and time.
        public var byDestination = 0
        /// Two apps fitted, so none was chosen.
        public var ambiguous = 0
        /// The filter named speed-breaker for another app's connection.
        public var misnamed = 0
        /// Records without a local port, and without a numeric address.
        public var recordsWithoutPort = 0
        public var recordsWithoutAddress = 0
        public var records = 0
        /// Identified connections that got their name within 100 ms.
        public var within100ms = 0
        public var slowestMilliseconds = 0

        public init() {}
    }

    public var time: UInt64 = 0
    public var total = Traffic()
    /// Identified apps only.
    public var apps: [String: Traffic] = [:]
    public var identification = Identification()
    public var openConnections = 0
    /// UDP packets dropped to hold a limit, or because a queue was full.
    public var droppedPackets = 0
    /// Packets the prototype doesn't handle, such as ping and IP fragments.
    public var unsupportedPackets = 0
    public var memoryBytes: UInt64 = 0

    public init() {}
}

/// Messages from the app to the running tunnel.
public enum TunnelMessage: String {
    case status
    case reloadConfiguration
}
