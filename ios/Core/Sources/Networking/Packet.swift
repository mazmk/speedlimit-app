import CLwIP
import Foundation
import Shared

/// An IP address and port, stored inline because one is made for every packet.
struct Endpoint: Hashable {
    var high: UInt64 = 0
    var low: UInt64 = 0
    var port: UInt16 = 0
    var isIPv6 = false

    /// - Parameter address: 4 or 16 bytes in network order.
    init(address: UnsafeRawBufferPointer, port: UInt16) {
        isIPv6 = address.count == 16
        self.port = port
        withUnsafeMutableBytes(of: &high) { $0.copyMemory(from: UnsafeRawBufferPointer(rebasing: address.prefix(8))) }
        if isIPv6 {
            withUnsafeMutableBytes(of: &low) { $0.copyMemory(from: UnsafeRawBufferPointer(rebasing: address[8..<16])) }
        }
    }

    /// Parses a numeric address. IPv4 addresses mapped into IPv6 become plain IPv4.
    init?(text: String, port: UInt16) {
        // Link-local addresses may carry an interface, as in "fe80::1%en0".
        let host = String(text.prefix { $0 != "%" })
        var v4 = in_addr()
        var v6 = in6_addr()
        if inet_pton(AF_INET, host, &v4) == 1 {
            self = withUnsafeBytes(of: &v4) { Endpoint(address: $0, port: port) }
        } else if inet_pton(AF_INET6, host, &v6) == 1 {
            self = withUnsafeBytes(of: &v6) { bytes in
                let mapped = bytes.prefix(10).allSatisfy { $0 == 0 } && bytes[10] == 0xff && bytes[11] == 0xff
                return Endpoint(address: mapped ? UnsafeRawBufferPointer(rebasing: bytes[12..<16]) : bytes, port: port)
            }
        } else {
            return nil
        }
    }

    init(_ other: sl_endpoint) {
        var other = other
        let length = other.is_v6 ? 16 : 4
        self = withUnsafeBytes(of: &other.addr) {
            Endpoint(address: UnsafeRawBufferPointer(rebasing: $0.prefix(length)), port: other.port)
        }
    }

    var addressLength: Int { isIPv6 ? 16 : 4 }

    func copyAddress(to target: UnsafeMutableRawBufferPointer) {
        withUnsafeBytes(of: high) { target.copyMemory(from: UnsafeRawBufferPointer(rebasing: $0.prefix(min(8, addressLength)))) }
        if isIPv6 {
            withUnsafeBytes(of: low) { UnsafeMutableRawBufferPointer(rebasing: target[8..<16]).copyMemory(from: $0) }
        }
    }

    var forStack: sl_endpoint {
        var out = sl_endpoint()
        out.port = port
        out.is_v6 = isIPv6
        withUnsafeMutableBytes(of: &out.addr) { copyAddress(to: $0) }
        return out
    }

    /// Calls `body` with this endpoint as a socket address.
    func withSocketAddress<T>(_ body: (UnsafePointer<sockaddr>, socklen_t) -> T) -> T {
        var storage = sockaddr_storage()
        let length: Int
        if isIPv6 {
            length = MemoryLayout<sockaddr_in6>.size
            withUnsafeMutableBytes(of: &storage) { raw in
                let address = raw.baseAddress!.assumingMemoryBound(to: sockaddr_in6.self)
                address.pointee.sin6_family = sa_family_t(AF_INET6)
                address.pointee.sin6_port = port.bigEndian
                withUnsafeMutableBytes(of: &address.pointee.sin6_addr) { copyAddress(to: $0) }
                #if canImport(Darwin)
                address.pointee.sin6_len = UInt8(length)
                #endif
            }
        } else {
            length = MemoryLayout<sockaddr_in>.size
            withUnsafeMutableBytes(of: &storage) { raw in
                let address = raw.baseAddress!.assumingMemoryBound(to: sockaddr_in.self)
                address.pointee.sin_family = sa_family_t(AF_INET)
                address.pointee.sin_port = port.bigEndian
                withUnsafeMutableBytes(of: &address.pointee.sin_addr) { copyAddress(to: $0) }
                #if canImport(Darwin)
                address.pointee.sin_len = UInt8(length)
                #endif
            }
        }
        return withUnsafePointer(to: &storage) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { body($0, socklen_t(length)) }
        }
    }
}

/// Identifies one connection. `app` is the phone's side, `remote` the server's.
struct FlowKey: Hashable {
    var transport: IdentityRecord.Transport
    var app: Endpoint
    var remote: Endpoint
}

/// The parts of an outgoing packet the engine needs. Everything is bounds-checked, because any
/// app can send malformed packets.
struct Packet {
    var key: FlowKey
    /// Where the TCP or UDP payload lies in the packet.
    var payload: Range<Int>
    var isConnectionRequest = false

    /// `nil` for anything that isn't complete, unfragmented TCP or UDP.
    init?(_ bytes: UnsafeRawBufferPointer) {
        guard let first = bytes.first else { return nil }
        let addresses: Range<Int>
        var next: UInt8
        var offset: Int
        let end: Int
        switch first >> 4 {
        case 4:
            offset = Int(first & 0x0f) * 4
            guard offset >= 20, bytes.count >= offset else { return nil }
            end = Int(Self.word(bytes, 2))
            // Any fragment: more to come, or a non-zero offset.
            guard Self.word(bytes, 6) & 0x3fff == 0 else { return nil }
            next = bytes[9]
            addresses = 12..<20
        case 6:
            offset = 40
            guard bytes.count >= offset else { return nil }
            end = offset + Int(Self.word(bytes, 4))
            next = bytes[6]
            addresses = 8..<40
            // Hop-by-hop, routing and destination options may precede the transport header.
            while next == 0 || next == 43 || next == 60 {
                guard bytes.count >= offset + 8 else { return nil }
                next = bytes[offset]
                offset += (Int(bytes[offset + 1]) + 1) * 8
            }
        default:
            return nil
        }
        guard end <= bytes.count, offset <= end, let transport = IdentityRecord.Transport(rawValue: next) else { return nil }

        switch transport {
        case .tcp:
            guard end - offset >= 20 else { return nil }
            let header = Int(bytes[offset + 12] >> 4) * 4
            guard header >= 20, offset + header <= end else { return nil }
            payload = (offset + header)..<end
            let flags = bytes[offset + 13]
            isConnectionRequest = flags & 0x12 == 0x02 // SYN without ACK
        case .udp:
            guard end - offset >= 8 else { return nil }
            let length = Int(Self.word(bytes, offset + 4))
            guard length >= 8, offset + length <= end else { return nil }
            payload = (offset + 8)..<(offset + length)
        }
        let half = addresses.count / 2
        let source = UnsafeRawBufferPointer(rebasing: bytes[addresses.prefix(half)])
        let destination = UnsafeRawBufferPointer(rebasing: bytes[addresses.suffix(half)])
        key = FlowKey(transport: transport,
                      app: Endpoint(address: source, port: Self.word(bytes, offset)),
                      remote: Endpoint(address: destination, port: Self.word(bytes, offset + 2)))
    }

    private static func word(_ bytes: UnsafeRawBufferPointer, _ offset: Int) -> UInt16 {
        UInt16(bytes[offset]) << 8 | UInt16(bytes[offset + 1])
    }

    /// Builds a UDP packet from the server to the app.
    static func udp(from remote: Endpoint, to app: Endpoint, payload: UnsafeRawBufferPointer) -> Data {
        let header = remote.isIPv6 ? 40 : 20
        let length = 8 + payload.count
        var packet = Data(count: header + length)
        packet.withUnsafeMutableBytes { (out: UnsafeMutableRawBufferPointer) in
            func put(_ value: UInt16, at offset: Int) {
                out[offset] = UInt8(value >> 8)
                out[offset + 1] = UInt8(value & 0xff)
            }
            func slice(_ range: Range<Int>) -> UnsafeMutableRawBufferPointer {
                UnsafeMutableRawBufferPointer(start: out.baseAddress! + range.lowerBound, count: range.count)
            }

            let addresses: Range<Int>
            if remote.isIPv6 {
                out.storeBytes(of: 0x60, toByteOffset: 0, as: UInt8.self)
                put(UInt16(length), at: 4)
                out.storeBytes(of: 17, toByteOffset: 6, as: UInt8.self)
                out.storeBytes(of: 64, toByteOffset: 7, as: UInt8.self)
                addresses = 8..<40
            } else {
                out.storeBytes(of: 0x45, toByteOffset: 0, as: UInt8.self)
                put(UInt16(header + length), at: 2)
                out.storeBytes(of: 64, toByteOffset: 8, as: UInt8.self)
                out.storeBytes(of: 17, toByteOffset: 9, as: UInt8.self)
                addresses = 12..<20
            }
            let half = addresses.count / 2
            remote.copyAddress(to: slice(addresses.lowerBound..<(addresses.lowerBound + half)))
            app.copyAddress(to: slice((addresses.lowerBound + half)..<addresses.upperBound))
            if !remote.isIPv6 { put(checksum(UnsafeRawBufferPointer(slice(0..<20))), at: 10) }

            put(remote.port, at: header)
            put(app.port, at: header + 2)
            put(UInt16(length), at: header + 4)
            slice((header + 8)..<(header + length)).copyMemory(from: payload)
            // The pseudo header is the addresses, the protocol and the length.
            let sum = checksum(UnsafeRawBufferPointer(slice(addresses.lowerBound..<(header + length))), adding: 17 + UInt64(length))
            put(sum == 0 ? 0xffff : sum, at: header + 6)
        }
        return packet
    }

    /// The internet checksum. `bytes` must start at an even offset of the covered data.
    static func checksum(_ bytes: UnsafeRawBufferPointer, adding initial: UInt64 = 0) -> UInt16 {
        var sum = initial
        var index = 0
        while index + 1 < bytes.count {
            sum += UInt64(bytes[index]) << 8 | UInt64(bytes[index + 1])
            index += 2
        }
        if index < bytes.count { sum += UInt64(bytes[index]) << 8 }
        while sum > 0xffff { sum = (sum & 0xffff) + (sum >> 16) }
        return ~UInt16(sum)
    }
}
