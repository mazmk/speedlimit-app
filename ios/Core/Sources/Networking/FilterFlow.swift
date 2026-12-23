#if os(iOS)
import NetworkExtension
import Shared

public extension NEFilterFlow {
    /// `nil` while iOS hasn't chosen one.
    var localPort: UInt16? {
        ((self as? NEFilterSocketFlow)?.localEndpoint as? NWHostEndpoint).flatMap { UInt16($0.port) }.flatMap { $0 == 0 ? nil : $0 }
    }

    /// What the tunnel needs to find this connection. `nil` for anything but TCP and UDP.
    func identityRecord(app: String) -> IdentityRecord? {
        guard let flow = self as? NEFilterSocketFlow,
              let transport = UInt8(exactly: flow.socketProtocol).flatMap(IdentityRecord.Transport.init(rawValue:)),
              let remote = flow.remoteEndpoint as? NWHostEndpoint, let port = UInt16(remote.port)
        else { return nil }
        // The host may be a name instead of an address.
        let isAddress = Endpoint(text: remote.hostname, port: port) != nil
        return IdentityRecord(app: app, transport: transport, localPort: localPort,
                              remoteAddress: isAddress ? remote.hostname : nil, remotePort: port, time: MonotonicClock.now)
    }
}
#endif
