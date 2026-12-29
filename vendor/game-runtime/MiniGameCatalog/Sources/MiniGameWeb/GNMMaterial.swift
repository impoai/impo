#if os(iOS)
import CryptoKit
import Foundation
import MiniGameCatalog

enum GNMError: Error { case unavailable }

struct GNMMaterial: Sendable {
    let graph: Data
    let weights: Data
    let basis: Data

    private static func load(_ name: String, _ hash: String, _ count: Int, from folder: URL) throws -> Data {
        try Task.checkCancellation()
        let bytes = try Data(contentsOf: folder.appendingPathComponent(name), options: .mappedIfSafe)
        guard bytes.count == count, SHA256.hash(data: bytes).map({ String(format: "%02x", $0) }).joined() == hash
        else { throw GNMError.unavailable }
        return bytes
    }

    /// The model ships inside the app. Nothing is downloaded.
    static func prepare() async throws -> Self {
        guard let folder = MiniGameRuntime.resources("gnm") else { throw GNMError.unavailable }
        return try await Task.detached(priority: .userInitiated) {
            Self(graph: try load("plan.json", "c442d12f01afe56ee0fee746fff96ef6a38099c628e50c33f2ea47f3e2dacb40", 29602, from: folder),
                 weights: try load("weights.bin", "c48cced8f22fa3b0591772f0fbac66c90d41c82d8fa5092b97685ce6ecc923c5", 16653312, from: folder),
                 basis: try load("basis.bin", "e637c26c48933e2276562d53ba225b25bb1857ccb875f1a4e203adf86e2f16b6", 288684, from: folder))
        }.value
    }
}
#endif
