// swift-tools-version: 5.9
import PackageDescription

// Optional local build manifest. Copy this directory into the consuming
// repository; no remote renderer package or cross-repository link is required.
let package = Package(
    name: "ResponseText",
    platforms: [.iOS("18.0")],
    products: [.library(name: "ResponseText", targets: ["ResponseText"])],
    dependencies: [
        .package(url: "https://github.com/colinc86/MathJaxSwift", from: "3.4.0"),
        .package(url: "https://github.com/swhitty/SwiftDraw", from: "0.20.1")
    ],
    targets: [
        .target(name: "EnrichedMarkdownCppShim", path: ".",
            sources: ["cpp/SwiftParserShim.cpp", "core/parser/MD4CParser.cpp", "core/md4c/md4c.c"],
            publicHeadersPath: "cpp",
            cSettings: [.define("MD4C_USE_UTF8", to: "1")],
            cxxSettings: [.headerSearchPath("core/parser"), .headerSearchPath("core/md4c")]),
        .target(name: "ResponseText", dependencies: ["EnrichedMarkdownCppShim", "MathJaxSwift", "SwiftDraw"], path: "Sources"),
        .testTarget(name: "ResponseTextTests", dependencies: ["ResponseText"], path: "Tests")
    ],
    swiftLanguageVersions: [.v5],
    cxxLanguageStandard: .cxx17
)
