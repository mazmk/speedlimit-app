import Foundation

struct BenchError: Error, CustomStringConvertible {
    var description: String

    init(_ text: String) {
        description = "\(text): \(String(cString: strerror(errno)))"
    }
}

var diagPackets = 0, diagBatches = 0, diagWrites = 0
/// A tunnel interface on Linux or macOS, with routes for the test addresses.
final class TunnelInterface {
    private let descriptor: Int32
    /// Some Linux containers have no IPv6 at all.
    let hasIPv6: Bool

    #if canImport(Darwin)
    init() throws {
        let descriptor = socket(PF_SYSTEM, SOCK_DGRAM, 2) // SYSPROTO_CONTROL
        guard descriptor >= 0 else { throw BenchError("socket") }
        var info = ctl_info()
        withUnsafeMutableBytes(of: &info.ctl_name) { $0.copyBytes(from: "com.apple.net.utun_control".utf8) }
        guard ioctl(descriptor, 0xc0644e03, &info) == 0 else { throw BenchError("CTLIOCGINFO") }
        var address = sockaddr_ctl()
        address.sc_len = UInt8(MemoryLayout<sockaddr_ctl>.size)
        address.sc_family = UInt8(AF_SYSTEM)
        address.ss_sysaddr = 2 // AF_SYS_CONTROL
        address.sc_id = info.ctl_id
        address.sc_unit = 0
        let result = withUnsafePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { connect(descriptor, $0, socklen_t(MemoryLayout<sockaddr_ctl>.size)) }
        }
        guard result == 0 else { throw BenchError("connect utun") }
        var name = [CChar](repeating: 0, count: 32)
        var length = socklen_t(name.count)
        guard getsockopt(descriptor, 2, 2, &name, &length) == 0 else { throw BenchError("utun name") }
        let interface = String(cString: name)
        self.descriptor = descriptor
        hasIPv6 = true
        try run("/sbin/ifconfig", interface, "10.98.0.1", "10.98.0.2", "mtu", "1500", "up")
        try run("/sbin/ifconfig", interface, "inet6", "fd98::1", "prefixlen", "64")
        try run("/sbin/route", "-n", "add", "-net", "10.99.0.0/16", "-interface", interface)
        try run("/sbin/route", "-n", "add", "-inet6", "fd99::/64", "-interface", interface)
        Thread.sleep(forTimeInterval: 2) // IPv6 address checks
    }
    #else
    init() throws {
        descriptor = open("/dev/net/tun", O_RDWR)
        guard descriptor >= 0 else { throw BenchError("open /dev/net/tun") }
        var request = [UInt8](repeating: 0, count: 40)
        request.replaceSubrange(0..<4, with: Array("slb0".utf8))
        request[16] = 0x01 // IFF_TUN
        request[17] = 0x10 // IFF_NO_PI
        guard ioctl(descriptor, 0x400454ca, &request) == 0 else { throw BenchError("TUNSETIFF") }
        hasIPv6 = FileManager.default.fileExists(atPath: "/proc/net/if_inet6")
        try run("/sbin/ip", "addr", "add", "10.98.0.1/24", "dev", "slb0")
        if hasIPv6 { try run("/sbin/ip", "-6", "addr", "add", "fd98::1/64", "dev", "slb0", "nodad") }
        try run("/sbin/ip", "link", "set", "slb0", "mtu", "1500", "up")
        try run("/sbin/ip", "route", "add", "10.99.0.0/16", "dev", "slb0")
        if hasIPv6 { try run("/sbin/ip", "-6", "route", "add", "fd99::/64", "dev", "slb0") }
    }
    #endif

    private func run(_ command: String...) throws {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: command[0])
        process.arguments = Array(command.dropFirst())
        process.standardOutput = FileHandle.nullDevice
        try process.run()
        process.waitUntilExit()
        guard process.terminationStatus == 0 else { throw BenchError(command.joined(separator: " ")) }
    }

    /// macOS puts the address family in front of every packet.
    private static let prefix: Int = {
        #if canImport(Darwin)
        return 4
        #else
        return 0
        #endif
    }()

    func startReading(_ handler: @escaping ([Data]) -> Void) {
        let thread = Thread { [descriptor] in
            var buffer = [UInt8](repeating: 0, count: 65536)
            while true {
                // Like iOS, hand over everything that is waiting, not one packet at a time.
                var packets: [Data] = []
                var waiting = pollfd(fd: descriptor, events: Int16(POLLIN), revents: 0)
                repeat {
                    let count = read(descriptor, &buffer, buffer.count)
                    guard count > Self.prefix else { return }
                    packets.append(Data(buffer[Self.prefix..<count]))
                } while packets.count < 64 && poll(&waiting, 1, 0) > 0
                diagPackets += packets.count; diagBatches += 1
                handler(packets)
            }
        }
        thread.start()
    }

    func write(_ packet: Data, isIPv6: Bool) {
        diagWrites += 1
        #if canImport(Darwin)
        var framed = Data([0, 0, 0, UInt8(isIPv6 ? AF_INET6 : AF_INET)])
        framed.append(packet)
        #else
        let framed = packet
        #endif
        framed.withUnsafeBytes { bytes in
            #if canImport(Darwin)
            _ = Darwin.write(descriptor, bytes.baseAddress, bytes.count)
            #else
            _ = Glibc.write(descriptor, bytes.baseAddress, bytes.count)
            #endif
        }
    }
}
