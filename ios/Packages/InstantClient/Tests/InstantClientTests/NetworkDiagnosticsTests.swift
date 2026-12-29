import Foundation
import XCTest
@testable import InstantClient

final class NetworkDiagnosticsTests: XCTestCase {
    func testResetIncludesOnlyNewCallsAndLaterStreamBytes() throws {
        let meter = InstantNetworkMeter()
        let time = Date(timeIntervalSince1970: 1_800_000_000)
        let streamRequest = URLRequest(url: URL(string: "https://api.example.com/api/v1/events?token=secret")!)
        XCTAssertNil(meter.start(streamRequest))
        meter.setEnabled(true)
        meter.reset(at: time)
        let stream = try XCTUnwrap(meter.start(streamRequest, now: time))
        stream.add(received: 200, sent: 10)
        XCTAssertEqual(meter.snapshot(at: time.addingTimeInterval(30)).perMinute, 2)
        XCTAssertEqual(meter.snapshot().received, 200)

        meter.reset(at: time.addingTimeInterval(30))
        XCTAssertTrue(meter.snapshot().endpoints.isEmpty)
        stream.add(received: 17)
        XCTAssertEqual(meter.snapshot().received, 17)
        XCTAssertEqual(meter.snapshot().requests, 0)
        stream.finish(error: CancellationError(), at: time.addingTimeInterval(60))
        XCTAssertEqual(meter.snapshot().received, 17)
        XCTAssertEqual(meter.snapshot().cancelled, 0)
        XCTAssertEqual(meter.snapshot().sent, 0)

        meter.setEnabled(false)
        XCTAssertNil(meter.start(streamRequest))
        stream.add(received: 30)
        XCTAssertEqual(meter.snapshot().received, 17)
    }

    func testRetriesAndCancellationsRetainTheLastTwentyCallsUnderOneTemplate() throws {
        let meter = InstantNetworkMeter()
        meter.setEnabled(true)
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        meter.reset(at: start)
        for attempt in 0..<22 {
            let url = URL(string: "https://api.example.com/api/v1/messages/message-\(attempt)/feedback?token=secret")!
            let time = start.addingTimeInterval(Double(attempt))
            let call = try XCTUnwrap(meter.start(URLRequest(url: url), now: time))
            call.add(received: 40, sent: 10)
            call.attach(response: HTTPURLResponse(url: url, statusCode: attempt == 20 ? 401 : 200, httpVersion: nil, headerFields: nil))
            call.finish(error: attempt == 21 ? URLError(.cancelled) : nil, at: time.addingTimeInterval(0.25))
        }
        let snapshot = meter.snapshot(at: start.addingTimeInterval(60))
        let row = try XCTUnwrap(snapshot.endpoints.first)
        XCTAssertEqual(snapshot.endpoints.count, 1)
        XCTAssertEqual(snapshot.requests, 22)
        XCTAssertEqual(snapshot.perMinute, 22)
        XCTAssertEqual(snapshot.received, 880)
        XCTAssertEqual(snapshot.sent, 220)
        XCTAssertEqual(snapshot.cancelled, 1)
        XCTAssertEqual(row.id, "GET /messages/{id}/feedback")
        XCTAssertEqual(row.calls.count, 20)
        XCTAssertTrue(row.calls[0].cancelled)
        XCTAssertEqual(row.calls[0].duration, 0.25)
        XCTAssertEqual(row.calls[1].status, 401)
        XCTAssertEqual(row.calls.last?.time, start.addingTimeInterval(2))
        XCTAssertEqual(InstantNetworkMeter.pathTemplate(for: URL(string: "https://api.example.com/api/v1/family/codes/redeem")), "/family/codes/redeem")
    }
}
