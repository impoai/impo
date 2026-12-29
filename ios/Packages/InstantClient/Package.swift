// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "InstantClient",
    defaultLocalization: "en",
    platforms: [.iOS(.v16), .macOS(.v13), .watchOS(.v10)],
    products: [.library(name: "InstantClient", targets: ["InstantClient"])],
    targets: [
        .target(name: "InstantClient", resources: [.process("Resources")]),
        .testTarget(name: "InstantClientTests", dependencies: ["InstantClient"]),
    ]
)
