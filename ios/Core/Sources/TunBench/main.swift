// Measures the whole engine on a computer: real TCP and UDP sockets, a real tunnel interface, and
// limits that are checked from the outside by counting what arrives.
//
// Needs root. Every address in 10.99.0.0/16 and fd99::/64 leads through the tunnel and back to
// servers in this process. Exits with an error if a result misses its target.

import Foundation
import Networking
import Shared

setvbuf(stdout, nil, _IOLBF, 0)

let arguments = Set(CommandLine.arguments.dropFirst())
let seconds = arguments.contains("--long") ? 30.0 : 6.0

var options = Engine.Options()
options.redirectToLoopback()

let tunnel = try TunnelInterface()
let engine = Engine(options: options) { packets in
    for packet in packets { tunnel.write(packet.data, isIPv6: packet.isIPv6) }
}
engine.start()
tunnel.startReading { packets in
    let handled = DispatchSemaphore(value: 0)
    engine.receive(packets) { handled.signal() }
    handled.wait()
}

let servers = try Servers(hasIPv6: tunnel.hasIPv6)
var failures = 0
var nextHost = 1

/// A new address per connection, so scenarios can't affect each other.
func host(v6: Bool = false) -> String {
    nextHost += 1
    return v6 ? "fd99::\(String(nextHost, radix: 16))" : "10.99.\(nextHost / 250).\(nextHost % 250 + 1)"
}

func check(_ name: String, _ measured: Double, target: Double, tolerance: Double) {
    let error = (measured - target) / target
    let passed = abs(error) <= tolerance
    if !passed { failures += 1 }
    print(String(format: "%@  %@  target %@  measured %@  error %+.1f%%", passed ? "ok  " : "FAIL",
                 name.padding(toLength: 44, withPad: " ", startingAt: 0), ByteFormat.speed(target).padding(toLength: 9, withPad: " ", startingAt: 0),
                 ByteFormat.speed(measured).padding(toLength: 9, withPad: " ", startingAt: 0), error * 100))
}

func check(_ name: String, _ condition: Bool) {
    if !condition { failures += 1 }
    print("\(condition ? "ok  " : "FAIL")  \(name)")
}

func configure(_ change: (inout Configuration) -> Void) {
    var configuration = Configuration()
    configuration.isEnabled = true
    change(&configuration)
    engine.apply(configuration)
}

/// Does what the content filter does on the phone: names the owner of a local port.
func identify(_ client: Client, as app: String) {
    engine.identify([IdentityRecord(app: app, transport: client.isUDP ? .udp : .tcp, localPort: client.localPort,
                                    remoteAddress: client.host, remotePort: client.port, time: MonotonicClock.now)])
}

/// Average rates after a short start-up phase.
func measure(_ clients: [Client]) -> [Double] {
    clients.forEach { $0.start(floodSeconds: seconds + 2) }
    Thread.sleep(forTimeInterval: 1)
    let before = clients.map(\.bytes)
    let start = MonotonicClock.now
    Thread.sleep(forTimeInterval: seconds)
    let elapsed = Double(MonotonicClock.now - start) / 1e9
    let after = clients.map(\.bytes)
    clients.forEach { $0.stop() }
    return zip(before, after).map { Double($1 - $0) / elapsed }
}

if ProcessInfo.processInfo.environment["DIAG"] != nil {
    configure { _ in }
    let client = try Client(.upload, host())
    client.start()
    for _ in 0..<14 {
        let b = servers.received, p = diagPackets, r = diagBatches, w = diagWrites
        var u0 = rusage(); getrusage(RUSAGE_SELF, &u0)
        Thread.sleep(forTimeInterval: 1)
        var u1 = rusage(); getrusage(RUSAGE_SELF, &u1)
        func t(_ x: timeval) -> Double { Double(x.tv_sec) + Double(x.tv_usec) / 1e6 }
        print("DIAG MB/s", Double(servers.received - b) / 1e6, "packets", diagPackets - p, "batches", diagBatches - r, "writes", diagWrites - w,
              "user", t(u1.ru_utime) - t(u0.ru_utime), "sys", t(u1.ru_stime) - t(u0.ru_stime))
    }
    exit(0)
}

// MARK: Global limits

for limit in [64_000, 512_000, 5_000_000] {
    configure { $0.downloadLimit = limit }
    check("TCP download", measure([try Client(.download, host())])[0], target: Double(limit), tolerance: 0.05)
}
// Uploads are counted where they arrive, because the sender's own buffers hide the start.
for limit in [64_000, 512_000, 5_000_000] {
    configure { $0.uploadLimit = limit }
    let client = try Client(.upload, host())
    client.start()
    Thread.sleep(forTimeInterval: 1.5)
    let before = servers.received
    let start = MonotonicClock.now
    Thread.sleep(forTimeInterval: seconds)
    check("TCP upload", Double(servers.received - before) / (Double(MonotonicClock.now - start) / 1e9), target: Double(limit), tolerance: 0.05)
    client.stop()
}
configure { $0.downloadLimit = 1_000_000 }
if tunnel.hasIPv6 {
    check("TCP download over IPv6", measure([try Client(.download, host(v6: true))])[0], target: 1_000_000, tolerance: 0.05)
} else {
    print("skip  IPv6 isn't available on this computer")
}
check("8 TCP downloads together", measure(try (0..<8).map { _ in try Client(.download, host()) }).reduce(0, +), target: 1_000_000, tolerance: 0.05)
check("UDP download, sender ignores the limit", measure([try Client(.udpFlood, host())])[0], target: 1_000_000, tolerance: 0.10)

// The flood must be over, or it would take its share of the next test.
Thread.sleep(forTimeInterval: 2)

// MARK: Apps

configure {
    $0.downloadLimit = 1_024_000
    $0.rules["a"] = AppRule(mode: .limited, downloadLimit: 256_000)
}
let limited = try Client(.download, host())
let busy = try (0..<4).map { _ in try Client(.download, host()) }
identify(limited, as: "a")
busy.forEach { identify($0, as: "b") }
let shared = measure([limited] + busy)
check("Limited app beside a busy one", shared[0], target: 256_000, tolerance: 0.05)
check("The busy app gets the rest", shared.dropFirst().reduce(0, +), target: 768_000, tolerance: 0.05)

configure { $0.rules["c"] = AppRule(mode: .blocked) }
let victim = try Client(.download, host())
victim.start()
Thread.sleep(forTimeInterval: 0.3)
let openWorked = victim.bytes > 0
identify(victim, as: "c")
Thread.sleep(forTimeInterval: 0.5)
let atBlock = victim.bytes
Thread.sleep(forTimeInterval: 0.5)
check("Blocking an app cuts its open connection", openWorked && victim.hasEnded && victim.bytes == atBlock)
victim.stop()

// MARK: Behaviour

configure { _ in }
check("Data arrives unchanged, 20 MB each way", try Client.echoes(20_000_000, host: host(), port: servers.echoPort))
check("Closed port is refused", !Client.canConnect(host: host(), port: 1))
let elapsed = try (0..<20).map { _ in try Client.udpRoundTrip(host: host(), port: servers.echoPort) }.max()!
check("20 UDP round trips, slowest \(String(format: "%.1f", elapsed * 1000)) ms", elapsed < 0.1)

configure { $0.downloadLimit = 200_000 }
let changing = try Client(.download, host())
changing.start()
Thread.sleep(forTimeInterval: 2)
engine.apply(Configuration())
Thread.sleep(forTimeInterval: 1)
let beforeOff = changing.bytes
Thread.sleep(forTimeInterval: 1)
check("Switching off restores full speed on open connections", changing.bytes - beforeOff > 5_000_000)
changing.stop()

let unlimited = measure([try Client(.download, host())])[0]
print("      Unlimited TCP download: \(ByteFormat.speed(unlimited)), \(ByteFormat.speed(unlimited, unit: .bits))")
let unlimitedUpload = try Client(.upload, host())
unlimitedUpload.start()
Thread.sleep(forTimeInterval: 1)
let beforeUpload = servers.received
Thread.sleep(forTimeInterval: 3)
let uploadSpeed = Double(servers.received - beforeUpload) / 3
unlimitedUpload.stop()
print("      Unlimited TCP upload: \(ByteFormat.speed(uploadSpeed)), \(ByteFormat.speed(uploadSpeed, unit: .bits))")

// Many short connections, to find leaks.
Thread.sleep(forTimeInterval: 1)
for _ in 0..<300 { _ = Client.canConnect(host: host(), port: servers.echoPort) }
Thread.sleep(forTimeInterval: 1)
let answered = DispatchSemaphore(value: 0)
var final = TunnelStatus()
engine.status { final = $0; answered.signal() }
answered.wait()
check("Closed connections are released, \(final.openConnections) left", final.openConnections < 30)
print("      Memory at the end: \(ByteFormat.size(final.memoryBytes)), including this test program")

print(failures == 0 ? "All passed" : "\(failures) failed")
exit(failures == 0 ? 0 : 1)
