// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "RewindASR",
    platforms: [.iOS(.v18), .macCatalyst(.v18), .macOS(.v12)],
    products: [.library(name: "RewindASR", targets: ["RewindASR"])],
    targets: [
        .target(name: "RewindASR", dependencies: ["CTinyASR"], resources: [.process("Resources")]),
        .binaryTarget(name: "CTinyASR",
                      url: "https://deps.impo.ai/rewind/tinyasr/v1/cf15b2e57bbbb19424f3d48045f57ebe98ce86c07e47f691cf0ce8b6664f2ebe/CTinyASR.zip",
                      checksum: "cf15b2e57bbbb19424f3d48045f57ebe98ce86c07e47f691cf0ce8b6664f2ebe")
    ]
)
