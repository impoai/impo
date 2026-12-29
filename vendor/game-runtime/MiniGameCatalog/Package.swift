// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "MiniGameCatalog",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [
        .library(name: "MiniGameCatalog", targets: ["MiniGameCatalog"]),
        .library(name: "MiniGameWeb", targets: ["MiniGameWeb"])
    ],
    targets: [
        .target(name: "MiniGameCatalog"),
        .target(name: "MiniGameWeb", dependencies: ["MiniGameCatalog"], resources: [.copy("bridge.js"), .process("GNM.metal")]),
        .testTarget(name: "MiniGameCatalogTests", dependencies: ["MiniGameCatalog"]),
        .testTarget(name: "MiniGameWebTests", dependencies: ["MiniGameWeb"])
    ]
)
