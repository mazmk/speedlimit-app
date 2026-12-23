import Foundation

/// The owner of one connection, as the content filter reported it.
public struct IdentityRecord: Codable, Equatable {
    public enum Transport: UInt8, Codable {
        case tcp = 6, udp = 17
    }

    /// Bundle identifier.
    public var app: String
    public var transport: Transport
    /// `nil` when the filter didn't know it yet.
    public var localPort: UInt16?
    /// Numeric address. `nil` when the filter only had a host name.
    public var remoteAddress: String?
    public var remotePort: UInt16
    /// `MonotonicClock` time, which all processes share.
    public var time: UInt64

    public init(app: String, transport: Transport, localPort: UInt16?, remoteAddress: String?,
                remotePort: UInt16, time: UInt64) {
        self.app = app
        self.transport = transport
        self.localPort = localPort
        self.remoteAddress = remoteAddress
        self.remotePort = remotePort
        self.time = time
    }
}

/// Hands connection owners from the filter to the tunnel through a small shared file.
///
/// The file has a fixed number of slots that are overwritten in place, so it never grows into a
/// history. Each slot holds a sequence number, a length and a JSON record.
public enum IdentityRing {
    static let slots = 256
    static let slotSize = 512
    /// Posted across processes after each record.
    public static let notification = "com.mazmk.speedbreaker.identity"

    /// Only one process may write.
    public final class Writer {
        private let file: Int32
        private var next: UInt64

        public init?(url: URL) {
            file = open(url.path, O_RDWR | O_CREAT, 0o600)
            guard file >= 0 else { return nil }
            #if canImport(Darwin)
            try? FileManager.default.setAttributes(
                [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: url.path)
            #endif
            next = (IdentityRing.newestSequence(in: file) ?? 0) + 1
        }

        deinit { close(file) }

        public func append(_ record: IdentityRecord) {
            guard let json = try? JSONEncoder().encode(record), json.count <= IdentityRing.slotSize - 12 else { return }
            var slot = Data(capacity: IdentityRing.slotSize)
            withUnsafeBytes(of: next.littleEndian) { slot.append(contentsOf: $0) }
            withUnsafeBytes(of: UInt32(json.count).littleEndian) { slot.append(contentsOf: $0) }
            slot.append(json)
            slot.append(Data(count: IdentityRing.slotSize - slot.count))
            let offset = off_t(Int(next % UInt64(IdentityRing.slots)) * IdentityRing.slotSize)
            _ = slot.withUnsafeBytes { pwrite(file, $0.baseAddress, $0.count, offset) }
            next += 1
        }

        /// Forgets all connections, for when the filter starts or stops.
        public func clear() {
            ftruncate(file, 0)
        }
    }

    public final class Reader {
        private let file: Int32
        private var last: UInt64

        /// Skips what's already there, because those connections predate the reader.
        public init?(url: URL) {
            file = open(url.path, O_RDONLY | O_CREAT, 0o600)
            guard file >= 0 else { return nil }
            last = IdentityRing.newestSequence(in: file) ?? 0
        }

        deinit { close(file) }

        /// Records added since the last call, oldest first.
        public func readNew() -> [IdentityRecord] {
            var found: [(sequence: UInt64, record: IdentityRecord)] = []
            var sequence = last + 1
            // Usually finds one record and stops at the next slot.
            while let entry = IdentityRing.read(slot: Int(sequence % UInt64(IdentityRing.slots)), from: file),
                  entry.sequence >= sequence {
                if entry.sequence > sequence {
                    // The writer went round once. Take what's left.
                    found = (0..<IdentityRing.slots).compactMap { IdentityRing.read(slot: $0, from: file) }
                        .filter { $0.sequence > last }.sorted { $0.sequence < $1.sequence }
                    break
                }
                found.append(entry)
                sequence += 1
            }
            if let newest = found.last { last = newest.sequence }
            return found.map(\.record)
        }
    }

    private static func newestSequence(in file: Int32) -> UInt64? {
        (0..<slots).compactMap { read(slot: $0, from: file)?.sequence }.max()
    }

    private static func read(slot: Int, from file: Int32) -> (sequence: UInt64, record: IdentityRecord)? {
        var bytes = [UInt8](repeating: 0, count: slotSize)
        guard pread(file, &bytes, slotSize, off_t(slot * slotSize)) == slotSize else { return nil }
        let sequence = bytes[0..<8].reversed().reduce(UInt64(0)) { $0 << 8 | UInt64($1) }
        let length = bytes[8..<12].reversed().reduce(0) { $0 << 8 | Int($1) }
        guard sequence > 0, length <= slotSize - 12,
              let record = try? JSONDecoder().decode(IdentityRecord.self, from: Data(bytes[12..<(12 + length)]))
        else { return nil }
        return (sequence, record)
    }
}
