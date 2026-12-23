import Foundation

#if canImport(Darwin)
private let streamType = SOCK_STREAM
private let datagramType = SOCK_DGRAM
private let sendFlags: Int32 = 0
#else
private let streamType = Int32(SOCK_STREAM.rawValue)
private let datagramType = Int32(SOCK_DGRAM.rawValue)
private let sendFlags = Int32(MSG_NOSIGNAL)
#endif

/// A non-blocking socket to the real server. iOS keeps an extension's own sockets out of its tunnel.
final class Socket {
    enum Result {
        case bytes(Int)
        case wouldBlock
        case failed
    }

    let descriptor: Int32

    /// Starts connecting. `nil` if that fails at once, for example without a route.
    init?(connectingTo remote: Endpoint, stream: Bool, bufferSize: Int?) {
        descriptor = socket(remote.isIPv6 ? AF_INET6 : AF_INET, stream ? streamType : datagramType, 0)
        guard descriptor >= 0 else { return nil }
        _ = fcntl(descriptor, F_SETFL, fcntl(descriptor, F_GETFL) | O_NONBLOCK)
        #if canImport(Darwin)
        set(SO_NOSIGPIPE, 1)
        #endif
        if stream { set(TCP_NODELAY, 1, level: Int32(IPPROTO_TCP)) }
        if let bufferSize { setBufferSize(bufferSize) }
        let result = remote.withSocketAddress { connect(descriptor, $0, $1) }
        guard result == 0 || errno == EINPROGRESS else {
            close(descriptor)
            return nil
        }
    }

    deinit { close(descriptor) }

    /// Smaller buffers make the server feel a limit sooner, instead of filling the phone first.
    func setBufferSize(_ size: Int) {
        set(SO_RCVBUF, Int32(size))
        set(SO_SNDBUF, Int32(size))
    }

    private func set(_ option: Int32, _ value: Int32, level: Int32 = SOL_SOCKET) {
        var value = value
        setsockopt(descriptor, level, option, &value, socklen_t(MemoryLayout<Int32>.size))
    }

    /// Whether a finished connection attempt succeeded.
    var isConnected: Bool {
        var error: Int32 = 0
        var length = socklen_t(MemoryLayout<Int32>.size)
        return getsockopt(descriptor, SOL_SOCKET, SO_ERROR, &error, &length) == 0 && error == 0
    }

    func receive(into buffer: UnsafeMutableRawBufferPointer) -> Result {
        Self.result(recv(descriptor, buffer.baseAddress, buffer.count, 0))
    }

    func send(_ bytes: UnsafeRawBufferPointer) -> Result {
        #if canImport(Darwin)
        return Self.result(Darwin.send(descriptor, bytes.baseAddress, bytes.count, sendFlags))
        #else
        return Self.result(Glibc.send(descriptor, bytes.baseAddress, bytes.count, sendFlags))
        #endif
    }

    func send(_ parts: UnsafeMutableBufferPointer<iovec>) -> Result {
        var message = msghdr()
        message.msg_iov = parts.baseAddress
        #if canImport(Darwin)
        message.msg_iovlen = Int32(parts.count)
        #else
        message.msg_iovlen = parts.count
        #endif
        return Self.result(sendmsg(descriptor, &message, sendFlags))
    }

    func finishSending() {
        #if canImport(Darwin)
        shutdown(descriptor, SHUT_WR)
        #else
        shutdown(descriptor, Int32(SHUT_WR))
        #endif
    }

    private static func result(_ count: Int) -> Result {
        if count >= 0 { return .bytes(count) }
        return errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR ? .wouldBlock : .failed
    }
}
