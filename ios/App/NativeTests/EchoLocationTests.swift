import AVFoundation
import Foundation
import InstantClient
import XCTest
@testable import Instant

final class EchoLocationTests: XCTestCase {
    private let origin = Date(timeIntervalSince1970: 1_700_000_000)
    private func iso(_ seconds: Double) -> String {
        let f = ISO8601DateFormatter(); f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f.string(from: origin.addingTimeInterval(seconds))
    }
    func testSamePlaceNameInDifferentCountriesRemainsMultipleLocations() {
        let spans = ["United Kingdom", "Canada"].map { country in
            EchoLocationSpan(from: iso(0), to: iso(30), capturedAt: iso(0), accuracyMeters: 1000, granularity: "city", city: "London", country: country)
        }
        XCTAssertEqual(EchoLocationContext(spans: spans).displayLabel, "Multiple locations")
    }
    /// The iOS app records no Rewind places (App Review, Guideline 2.5.4): a new recording and its sealed batch carry none.
    func testNewRecordingsCarryNoPlaces() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try ListeningStore(scope: "location", root: root)
        let writer = ListeningSegmentWriter(store: store, origin: origin)
        try writer.handle(.begin(sample: 0, audio: [Float](repeating: 0.1, count: 16_000), overlap: 0))
        try writer.handle(.end(sample: 16_000))
        let recording = try XCTUnwrap(store.recordings().first)
        XCTAssertNil(recording.locations)
        let queue = ListeningBatchStore(store: store), batch = try XCTUnwrap(queue.seal().first)
        let payload = try JSONSerialization.jsonObject(with: Data(contentsOf: queue.payloadURL(batch.batchId))) as! [String: Any]
        let item = (payload["items"] as! [[String: Any]])[0]
        XCTAssertTrue(item["locations"] == nil || item["locations"] is NSNull)
    }
}
