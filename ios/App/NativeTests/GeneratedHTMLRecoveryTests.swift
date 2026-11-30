import XCTest
@testable import Instant

final class GeneratedHTMLRecoveryTests: XCTestCase {
    func testProcessExitWhileHiddenWaitsForReattachment() {
        var state = GeneratedHTMLRecovery()
        XCTAssertFalse(state.beginIfNeeded(visible: false))
        XCTAssertTrue(state.beginIfNeeded(visible: true))
        state.finished()
        state.failed()
        XCTAssertFalse(state.beginIfNeeded(visible: false))
        XCTAssertEqual(state.phase, .pending)
        XCTAssertTrue(state.beginIfNeeded(visible: true))
        state.finished()
        XCTAssertEqual(state.phase, .ready)
    }

    func testReparentingOrForegroundingHealthyContentDoesNotReloadIt() {
        var state = GeneratedHTMLRecovery()
        XCTAssertTrue(state.beginIfNeeded(visible: true))
        XCTAssertFalse(state.beginIfNeeded(visible: true), "Do not restart an in-flight load")
        state.finished()
        XCTAssertFalse(state.beginIfNeeded(visible: false))
        XCTAssertFalse(state.beginIfNeeded(visible: true), "Keep local game and form state")
    }

    func testRepeatedFailuresStopAndAllowExplicitRetry() {
        var state = GeneratedHTMLRecovery()
        for _ in 0..<3 {
            XCTAssertTrue(state.beginIfNeeded(visible: true))
            state.failed()
        }
        XCTAssertEqual(state.phase, .failed)
        XCTAssertFalse(state.beginIfNeeded(visible: true))
        state.finished()
        XCTAssertEqual(state.phase, .failed, "A late completion cannot hide the failure")
        state.retry()
        XCTAssertTrue(state.beginIfNeeded(visible: true))
        state.finished()
        XCTAssertEqual(state.phase, .ready)
    }

    func testDisposalRejectsLateEventsAndRetries() {
        var state = GeneratedHTMLRecovery()
        _ = state.beginIfNeeded(visible: true)
        state.dispose()
        state.failed()
        state.finished()
        state.retry()
        XCTAssertFalse(state.beginIfNeeded(visible: true))
        XCTAssertEqual(state.phase, .disposed)
    }
}
