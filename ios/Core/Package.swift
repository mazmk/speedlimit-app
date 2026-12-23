// swift-tools-version:5.9
import PackageDescription

// Everything except the app's screens and the thin extension classes lives here, so it can be
// built and tested on a computer without a phone.
let package = Package(
    name: "SpeedBreakerCore",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [
        .library(name: "Shared", targets: ["Shared"]),
        .library(name: "Networking", targets: ["Networking"]),
        .library(name: "CSystem", targets: ["CSystem"]),
    ],
    targets: [
        .target(
            name: "CLwIP",
            exclude: ["lwip/COPYING"],
            publicHeadersPath: "include",
            cSettings: [.headerSearchPath("port"), .headerSearchPath("lwip/src/include")]
        ),
        .target(name: "CSystem", linkerSettings: [.linkedLibrary("resolv", .when(platforms: [.iOS, .macOS]))]),
        .target(name: "Shared"),
        .target(name: "Limiter"),
        .target(name: "Networking", dependencies: ["CLwIP", "CSystem", "Limiter", "Shared"]),
        .executableTarget(name: "TunBench", dependencies: ["Networking", "Limiter", "Shared"]),
        .testTarget(name: "LimiterTests", dependencies: ["Limiter"]),
        .testTarget(name: "SharedTests", dependencies: ["Shared"]),
        .testTarget(name: "NetworkingTests", dependencies: ["Networking", "Shared"]),
    ]
)
