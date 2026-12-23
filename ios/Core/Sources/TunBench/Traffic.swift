import Foundation

#if canImport(Darwin)
let streamType = SOCK_STREAM
let datagramType = SOCK_DGRAM
#else
let streamType = Int32(SOCK_STREAM.rawValue)
let datagramType = Int32(SOCK_DGRAM.rawValue)
#endif

private func withAddress<T>(_ host: String, _ port: UInt16, _ body: (UnsafePointer<sockaddr>, socklen_t) -> T) -> T {
    var hints = addrinfo()
    hints.ai_flags = AI_NUMERICHOST
    var result: UnsafeMutablePointer<addrinfo>?
    precondition(getaddrinfo(host, String(port), &hints, &result) == 0)
    defer { freeaddrinfo(result) }
    return body(result!.pointee.ai_addr, socklen_t(result!.pointee.ai_addrlen))
}

private func setTimeout(_ socket: Int32, seconds: Int) {
    var time = timeval(tv_sec: .init(seconds), tv_usec: 0)
    setsockopt(socket, SOL_SOCKET, SO_RCVTIMEO, &time, socklen_t(MemoryLayout<timeval>.size))
    setsockopt(socket, SOL_SOCKET, SO_SNDTIMEO, &time, socklen_t(MemoryLayout<timeval>.size))
}

private func inBackground(_ work: @escaping () -> Void) {
    let thread = Thread(block: work)
    thread.start()
}

/// Servers on fixed ports of this computer: an endless source, a sink, an echo and a UDP flood.
final class Servers {
    static let sourcePort: UInt16 = 47001
    static let sinkPort: UInt16 = 47002
    static let floodPort: UInt16 = 47004
    let echoPort: UInt16 = 47003

    private let lock = NSLock()
    private var total = 0
    /// Bytes that reached the sink.
    var received: Int { lock.withLock { total } }

    init(hasIPv6: Bool) throws {
        signal(SIGPIPE, SIG_IGN)
        for host in hasIPv6 ? ["127.0.0.1", "::1"] : ["127.0.0.1"] {
            try listen(host, Self.sourcePort) { socket in
                let block = [UInt8](repeating: 0x5a, count: 65536)
                while send(socket, block, block.count, 0) > 0 {}
            }
            try listen(host, Self.sinkPort) { [unowned self] socket in
                var block = [UInt8](repeating: 0, count: 65536)
                while case let count = recv(socket, &block, block.count, 0), count > 0 { lock.withLock { total += count } }
            }
            try listen(host, echoPort) { socket in
                var block = [UInt8](repeating: 0, count: 65536)
                while case let count = recv(socket, &block, block.count, 0), count > 0 {
                    var sent = 0
                    while sent < count {
                        let step = block.withUnsafeBytes { send(socket, $0.baseAddress! + sent, count - sent, 0) }
                        if step <= 0 { return }
                        sent += step
                    }
                }
            }
        }
        try serveDatagrams(echoPort) { socket, data, address, length in
            sendto(socket, data.baseAddress, data.count, 0, address, length)
        }
        try serveDatagrams(Self.floodPort) { socket, request, address, length in
            // 4 MB/s for the requested number of seconds, whatever the receiver does.
            let payload = [UInt8](repeating: 1, count: 1200)
            let end = DispatchTime.now() + .seconds(Int(request.first ?? 0))
            while DispatchTime.now() < end {
                for _ in 0..<4 { sendto(socket, payload, payload.count, 0, address, length) }
                usleep(1000)
            }
        }
    }

    private func listen(_ host: String, _ port: UInt16, serve: @escaping (Int32) -> Void) throws {
        let listener = socket(host.contains(":") ? AF_INET6 : AF_INET, streamType, 0)
        var on: Int32 = 1
        setsockopt(listener, SOL_SOCKET, SO_REUSEADDR, &on, 4)
        guard withAddress(host, port, { bind(listener, $0, $1) }) == 0,
              listenSocket(listener) == 0 else { throw BenchError("listen on \(host) \(port)") }
        inBackground {
            while case let socket = accept(listener, nil, nil), socket >= 0 {
                inBackground {
                    serve(socket)
                    close(socket)
                }
            }
        }
    }

    private func listenSocket(_ socket: Int32) -> Int32 {
        #if canImport(Darwin)
        return Darwin.listen(socket, 128)
        #else
        return Glibc.listen(socket, 128)
        #endif
    }

    private func serveDatagrams(_ port: UInt16, answer: @escaping (Int32, UnsafeRawBufferPointer, UnsafePointer<sockaddr>, socklen_t) -> Void) throws {
        let server = socket(AF_INET, datagramType, 0)
        guard withAddress("127.0.0.1", port, { bind(server, $0, $1) }) == 0 else { throw BenchError("bind UDP") }
        inBackground {
            var block = [UInt8](repeating: 0, count: 65536)
            while true {
                var from = sockaddr_storage()
                var length = socklen_t(MemoryLayout<sockaddr_storage>.size)
                let count = withUnsafeMutablePointer(to: &from) {
                    $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { recvfrom(server, &block, block.count, 0, $0, &length) }
                }
                guard count >= 0 else { continue }
                block.withUnsafeBytes { data in
                    withUnsafePointer(to: &from) {
                        $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                            answer(server, UnsafeRawBufferPointer(rebasing: data.prefix(count)), $0, length)
                        }
                    }
                }
            }
        }
    }
}

/// An app's connection, seen from outside the engine.
final class Client {
    enum Kind { case download, upload, udpFlood }

    let kind: Kind
    let host: String
    let port: UInt16
    let localPort: UInt16
    private let socket: Int32
    private let lock = NSLock()
    private var count = 0
    private var ended = false

    var isUDP: Bool { kind == .udpFlood }
    var bytes: Int { lock.withLock { count } }
    var hasEnded: Bool { lock.withLock { ended } }

    init(_ kind: Kind, _ host: String) throws {
        self.kind = kind
        self.host = host
        port = kind == .download ? Servers.sourcePort : kind == .upload ? Servers.sinkPort : Servers.floodPort
        guard let (socket, localPort) = Self.connect(host, port, udp: kind == .udpFlood) else { throw BenchError("connect to \(host)") }
        self.socket = socket
        self.localPort = localPort
    }

    private static func connect(_ host: String, _ port: UInt16, udp: Bool) -> (Int32, UInt16)? {
        #if canImport(Darwin)
        let descriptor = Darwin.socket(host.contains(":") ? AF_INET6 : AF_INET, udp ? datagramType : streamType, 0)
        #else
        let descriptor = Glibc.socket(host.contains(":") ? AF_INET6 : AF_INET, udp ? datagramType : streamType, 0)
        #endif
        setTimeout(descriptor, seconds: 5)
        let result = withAddress(host, port) { address, length in
            #if canImport(Darwin)
            return Darwin.connect(descriptor, address, length)
            #else
            return Glibc.connect(descriptor, address, length)
            #endif
        }
        guard result == 0 else {
            close(descriptor)
            return nil
        }
        var name = sockaddr_storage()
        var length = socklen_t(MemoryLayout<sockaddr_storage>.size)
        withUnsafeMutablePointer(to: &name) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { _ = getsockname(descriptor, $0, &length) }
        }
        // The port is at the same place for IPv4 and IPv6.
        let port = withUnsafeBytes(of: &name) { UInt16($0[2]) << 8 | UInt16($0[3]) }
        return (descriptor, port)
    }

    /// - Parameter floodSeconds: how long a UDP server should send.
    func start(floodSeconds: Double = 0) {
        inBackground { [self] in
            var block = [UInt8](repeating: 7, count: 16384)
            if isUDP { send(socket, [UInt8(floodSeconds)], 1, 0) }
            while true {
                let step = kind == .upload ? send(socket, block, block.count, 0) : recv(socket, &block, block.count, 0)
                guard step > 0 else { break }
                lock.withLock { count += step }
            }
            lock.withLock { ended = true }
        }
    }

    func stop() {
        #if canImport(Darwin)
        shutdown(socket, SHUT_RDWR)
        #else
        shutdown(socket, Int32(SHUT_RDWR))
        #endif
        while !isUDP && !hasEnded { usleep(1000) }
        close(socket)
    }

    static func canConnect(host: String, port: UInt16) -> Bool {
        guard let (socket, _) = connect(host, port, udp: false) else { return false }
        close(socket)
        return true
    }

    /// Sends a changing pattern, finishes sending, and compares everything that comes back.
    static func echoes(_ size: Int, host: String, port: UInt16) throws -> Bool {
        guard let (socket, _) = connect(host, port, udp: false) else { throw BenchError("connect") }
        defer { close(socket) }
        let sent = (0..<size).map { UInt8(truncatingIfNeeded: $0 ^ ($0 >> 8) ^ ($0 >> 16)) }
        inBackground {
            var offset = 0
            while offset < size {
                let step = sent.withUnsafeBytes { send(socket, $0.baseAddress! + offset, min(65536, size - offset), 0) }
                if step <= 0 { return }
                offset += step
            }
            #if canImport(Darwin)
            shutdown(socket, SHUT_WR)
            #else
            shutdown(socket, Int32(SHUT_WR))
            #endif
        }
        var received: [UInt8] = []
        received.reserveCapacity(size)
        var block = [UInt8](repeating: 0, count: 65536)
        while case let count = recv(socket, &block, block.count, 0), count > 0 { received.append(contentsOf: block.prefix(count)) }
        return received == sent
    }

    static func udpRoundTrip(host: String, port: UInt16) throws -> Double {
        guard let (socket, _) = connect(host, port, udp: true) else { throw BenchError("connect") }
        defer { close(socket) }
        let start = DispatchTime.now().uptimeNanoseconds
        var block: [UInt8] = [1, 2, 3]
        send(socket, block, block.count, 0)
        guard recv(socket, &block, block.count, 0) == 3 else { return .infinity }
        return Double(DispatchTime.now().uptimeNanoseconds - start) / 1e9
    }
}
