// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "ManusUI",
    platforms: [.iOS(.v18), .macOS(.v14)],
    products: [.library(name: "ManusUI", targets: ["ManusUI"])],
    targets: [.target(name: "ManusUI")]
)
