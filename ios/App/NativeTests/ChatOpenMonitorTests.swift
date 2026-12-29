import Foundation
import XCTest
@testable import Instant

final class ChatOpenMonitorTests: XCTestCase {
    private let start = DispatchTime(uptimeNanoseconds: 100_000_000_000)

    func testBlockedBeforeFirstHeartbeatKeepsLastCheckpointAndReportsOnce() throws {
        var window = ChatOpenMonitor.Window(now: start)
        window.checkpoint = .history
        XCTAssertNil(window.sample(at: start + .milliseconds(2_999), mainResponded: false))
        let stall = try XCTUnwrap(window.sample(at: start + .seconds(3), mainResponded: false))
        XCTAssertEqual(stall, .init(checkpoint: .history, elapsedMS: 3_000, unresponsiveMS: 3_000))
        XCTAssertNil(window.sample(at: start + .seconds(4), mainResponded: true))
        XCTAssertFalse(window.active)
    }

    func testHeartbeatMovesDeadlineButWritingAnUpdatedCheckpointDoesNot() throws {
        var window = ChatOpenMonitor.Window(now: start)
        XCTAssertNil(window.sample(at: start + .seconds(2), mainResponded: true))
        window.checkpoint = .rows
        XCTAssertNil(window.sample(at: start + .seconds(3), mainResponded: false))
        window.checkpoint = .widget
        let stall = try XCTUnwrap(window.sample(at: start + .seconds(5), mainResponded: false))
        XCTAssertEqual(stall, .init(checkpoint: .widget, elapsedMS: 5_000, unresponsiveMS: 3_000))
    }

    func testLateHeartbeatCanWinRaceWithTheBackgroundCheck() {
        var window = ChatOpenMonitor.Window(now: start)
        XCTAssertNotNil(window.sample(at: start + .seconds(4), mainResponded: true))
        XCTAssertNil(window.sample(at: start + .seconds(4), mainResponded: false))
    }

    func testResponsiveOpeningAndCancelledOpeningNeverReport() {
        var normal = ChatOpenMonitor.Window(now: start)
        for second in 1...5 {
            XCTAssertNil(normal.sample(at: start + .seconds(second), mainResponded: true))
        }
        XCTAssertFalse(normal.active)
        XCTAssertNil(normal.sample(at: start + .seconds(12), mainResponded: false))
        var cancelled = ChatOpenMonitor.Window(now: start)
        cancelled.cancel()
        XCTAssertNil(cancelled.sample(at: start + .seconds(3), mainResponded: false))
    }

    func testReportContainsOnlyFixedLabelsAndDurations() {
        let error = ChatOpenMonitor.Stall(checkpoint: .markdown, elapsedMS: 3_500, unresponsiveMS: 3_000).error
        XCTAssertEqual(error.domain, "ai.impo.chat_open_stall")
        XCTAssertEqual(error.code, 1)
        XCTAssertEqual(Set(error.userInfo.keys), [NSLocalizedDescriptionKey, "last_checkpoint", "elapsed_ms", "unresponsive_ms"])
        XCTAssertEqual(error.localizedDescription, "chat_open_stall")
        XCTAssertEqual(error.userInfo["last_checkpoint"] as? String, "markdown")
        XCTAssertEqual(error.userInfo["elapsed_ms"] as? UInt64, 3_500)
        XCTAssertEqual(error.userInfo["unresponsive_ms"] as? UInt64, 3_000)
    }
}
