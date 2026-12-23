import XCTest
@testable import Shared

final class SharedTests: XCTestCase {
    private var folder: URL!

    override func setUpWithError() throws {
        folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try FileManager.default.removeItem(at: folder)
    }

    // MARK: Units

    func testSpeedsUseDecimalUnits() {
        XCTAssertEqual(ByteFormat.speed(0), "0 B/s")
        XCTAssertEqual(ByteFormat.speed(999), "999 B/s")
        XCTAssertEqual(ByteFormat.speed(1000), "1.0 KB/s")
        XCTAssertEqual(ByteFormat.speed(512_000), "512 KB/s")
        XCTAssertEqual(ByteFormat.speed(1_500_000), "1.5 MB/s")
        XCTAssertEqual(ByteFormat.speed(999_600), "1.0 MB/s")
        XCTAssertEqual(ByteFormat.speed(1_000_000, unit: .bits), "8.0 Mbit/s")
        XCTAssertEqual(ByteFormat.size(2_340_000_000), "2.3 GB")
    }

    // MARK: Rules

    func testMasterSwitchDisablesEveryRule() {
        var configuration = Configuration()
        configuration.rules = ["a": AppRule(mode: .blocked), "b": AppRule(mode: .limited, downloadLimit: 50_000)]
        XCTAssertTrue(configuration.blockedApps.isEmpty)
        XCTAssertTrue(configuration.appLimits(\.downloadLimit).isEmpty)
        configuration.isEnabled = true
        XCTAssertEqual(configuration.blockedApps, ["a"])
        XCTAssertEqual(configuration.appLimits(\.downloadLimit), ["b": 50_000])
        XCTAssertTrue(configuration.appLimits(\.uploadLimit).isEmpty)
    }

    func testRuleThatIsOffKeepsItsValuesButDoesNothing() {
        var configuration = Configuration()
        configuration.isEnabled = true
        configuration.rules = ["a": AppRule(mode: .limited, isOn: false, downloadLimit: 50_000)]
        XCTAssertTrue(configuration.activeRules.isEmpty)
        XCTAssertEqual(configuration.rules["a"]?.downloadLimit, 50_000)
    }

    func testLimitsAreKeptInRange() {
        XCTAssertNil(Configuration.validLimit(nil))
        XCTAssertEqual(Configuration.validLimit(0), 8_000)
        XCTAssertEqual(Configuration.validLimit(100_000), 100_000)
        XCTAssertEqual(Configuration.validLimit(.max), 10_000_000_000)
    }

    // MARK: Storage

    func testConfigurationSurvivesSaving() throws {
        let store = SharedStore(folder: folder)
        XCTAssertNil(store.loadConfiguration())
        var configuration = Configuration()
        configuration.isEnabled = true
        configuration.downloadLimit = 128_000
        configuration.rules["com.example"] = AppRule(mode: .limited, uploadLimit: 64_000)
        try store.save(configuration)
        XCTAssertEqual(store.loadConfiguration(), configuration)
    }

    func testConfigurationOfANewerVersionIsNotApplied() throws {
        let store = SharedStore(folder: folder)
        var configuration = Configuration()
        configuration.version = Configuration.currentVersion + 1
        try store.save(configuration)
        XCTAssertNil(store.loadConfiguration())
    }

    func testWatcherNoticesChangesAndRemoval() throws {
        let store = SharedStore(folder: folder)
        let watcher = ConfigurationWatcher(store: store)
        XCTAssertNil(watcher.configuration)
        var configuration = Configuration()
        try store.save(configuration)
        XCTAssertEqual(watcher.configuration?.isEnabled, false)
        configuration.isEnabled = true
        usleep(20_000)
        try store.save(configuration)
        XCTAssertEqual(watcher.configuration?.isEnabled, true)
        try FileManager.default.removeItem(at: folder.appendingPathComponent("configuration.json"))
        XCTAssertNil(watcher.configuration)
    }

    // MARK: Identity ring

    private func record(_ number: Int) -> IdentityRecord {
        IdentityRecord(app: "app\(number)", transport: .tcp, localPort: UInt16(number), remoteAddress: "1.2.3.4", remotePort: 443, time: 1)
    }

    func testRingDeliversNewRecordsOnceAndInOrder() throws {
        let url = folder.appendingPathComponent("ring")
        let writer = try XCTUnwrap(IdentityRing.Writer(url: url))
        writer.append(record(1))
        let reader = try XCTUnwrap(IdentityRing.Reader(url: url))
        XCTAssertEqual(reader.readNew(), [], "older connections are skipped")
        writer.append(record(2))
        writer.append(record(3))
        XCTAssertEqual(reader.readNew(), [record(2), record(3)])
        XCTAssertEqual(reader.readNew(), [])
    }

    func testRingWrapsWithoutGrowing() throws {
        let url = folder.appendingPathComponent("ring")
        let writer = try XCTUnwrap(IdentityRing.Writer(url: url))
        let reader = try XCTUnwrap(IdentityRing.Reader(url: url))
        for number in 1...600 { writer.append(record(number)) }
        let read = reader.readNew()
        XCTAssertEqual(read.count, IdentityRing.slots)
        XCTAssertEqual(read.last, record(600))
        XCTAssertEqual(read, read.sorted { $0.localPort! < $1.localPort! })
        writer.append(record(601))
        XCTAssertEqual(reader.readNew(), [record(601)])
        let size = try FileManager.default.attributesOfItem(atPath: url.path)[.size] as? Int
        XCTAssertEqual(size, IdentityRing.slots * IdentityRing.slotSize)
    }

    func testRestartedWriterContinuesAfterClearing() throws {
        let url = folder.appendingPathComponent("ring")
        var writer = try XCTUnwrap(IdentityRing.Writer(url: url))
        writer.append(record(1))
        writer = try XCTUnwrap(IdentityRing.Writer(url: url))
        let reader = try XCTUnwrap(IdentityRing.Reader(url: url))
        writer.append(record(2))
        XCTAssertEqual(reader.readNew(), [record(2)])
        writer.clear()
        writer.append(record(3))
        XCTAssertEqual(reader.readNew(), [record(3)])
    }

    // MARK: Signing

    private func profile(groups: [String], extensions: [String]?, debug: Bool) throws -> Data {
        var entitlements: [String: Any] = ["get-task-allow": debug, "com.apple.security.application-groups": groups]
        entitlements["com.apple.developer.networking.networkextension"] = extensions
        let plist: [String: Any] = ["Entitlements": entitlements, "ExpirationDate": Date(timeIntervalSince1970: 1_800_000_000)]
        // Real profiles wrap the list in a binary signature.
        return try Data([0x30, 0x82, 0xff]) + PropertyListSerialization.data(fromPropertyList: plist, format: .xml, options: 0) + Data([0xa0, 0x82])
    }

    func testDevelopmentProfileWithNetworkPermission() throws {
        let info = try XCTUnwrap(SigningInfo(profile: profile(
            groups: ["group.com.mazmk.speedbreaker"], extensions: ["packet-tunnel-provider", "content-filter-provider"], debug: true)))
        XCTAssertTrue(info.canRunTunnel)
        XCTAssertTrue(info.canRunFilter)
        XCTAssertEqual(info.expires, Date(timeIntervalSince1970: 1_800_000_000))
    }

    func testFreeAccountProfileCannotLimit() throws {
        let info = try XCTUnwrap(SigningInfo(profile: profile(groups: ["group.com.mazmk.speedbreaker.TEAM123456"], extensions: nil, debug: true)))
        XCTAssertFalse(info.canRunTunnel)
        XCTAssertFalse(info.canRunFilter)
    }

    func testDistributionProfileCanLimitButNotFilter() throws {
        let info = try XCTUnwrap(SigningInfo(profile: profile(
            groups: [], extensions: ["packet-tunnel-provider", "content-filter-provider"], debug: false)))
        XCTAssertTrue(info.canRunTunnel)
        XCTAssertFalse(info.canRunFilter)
        XCTAssertNil(info.sharedGroup)
    }

    func testRenamedGroupIsFoundInEveryExtension() {
        // Impactor adds the team, and one extra group for each bundle.
        for bundle in ["", ".PacketTunnel", ".FilterControl"] {
            let info = SigningInfo(appGroups: ["group.com.mazmk.speedbreaker\(bundle).TEAM123456", "group.com.mazmk.speedbreaker.TEAM123456"],
                                   networkExtensions: [], isDevelopment: true, expires: nil)
            XCTAssertEqual(info.sharedGroup, "group.com.mazmk.speedbreaker.TEAM123456")
        }
    }

    func testGarbageProfileIsRejected() {
        XCTAssertNil(SigningInfo(profile: Data("not a profile".utf8)))
        XCTAssertNil(SigningInfo(profile: Data("</plist><?xml".utf8)))
    }

    // MARK: App identifiers

    func testTeamIsRemovedFromAppIdentifiers() {
        XCTAssertEqual(AppIdentifier.bundleIdentifier(from: "ABCDE12345.com.example.app"), "com.example.app")
        XCTAssertEqual(AppIdentifier.bundleIdentifier(from: ".com.apple.mobilesafari"), "com.apple.mobilesafari")
        XCTAssertEqual(AppIdentifier.bundleIdentifier(from: "com.apple.mobilesafari"), "com.apple.mobilesafari")
        XCTAssertNil(AppIdentifier.bundleIdentifier(from: ""))
    }
}
