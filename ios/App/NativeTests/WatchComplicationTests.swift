import Foundation
import XCTest
@testable import Instant

final class WatchComplicationTests: XCTestCase {
    private func withDefaults(_ body: (UserDefaults, UserDefaults) throws -> Void) throws {
        let name = "watch-countdown-test-\(UUID().uuidString)"
        let writer = try XCTUnwrap(UserDefaults(suiteName: name))
        let reader = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { writer.removePersistentDomain(forName: name) }
        try body(writer, reader)
    }

    func testPublishesTheSelectedDeadlineForOneAndEightHourRewinds() throws {
        try withDefaults { writer, reader in
            let start = Date(timeIntervalSince1970: 1_800_000_000)
            for duration in [3600.0, 28800.0] {
                let recording = WatchRecording(startedAt: start, plannedEndAt: start.addingTimeInterval(duration), timeZone: "UTC", owner: nil)
                WatchComplicationState.write(recording: recording, defaults: writer)
                let countdown = try XCTUnwrap(WatchComplicationState.countdown(at: start.addingTimeInterval(120), defaults: reader))
                XCTAssertEqual(countdown.interval, start...recording.plannedEndAt)
                XCTAssertEqual(countdown.plannedEndAt.timeIntervalSince(start.addingTimeInterval(120)), duration - 120)
            }
        }
    }

    func testReturnsToIdleAtTheDeadlineWithoutAStopMessage() throws {
        try withDefaults { writer, reader in
            let start = Date(timeIntervalSince1970: 1_800_000_000)
            let recording = WatchRecording(startedAt: start, plannedEndAt: start.addingTimeInterval(3600), timeZone: "UTC", owner: nil)
            WatchComplicationState.write(recording: recording, defaults: writer)
            XCTAssertNotNil(WatchComplicationState.countdown(at: recording.plannedEndAt.addingTimeInterval(-1), defaults: reader))
            XCTAssertNil(WatchComplicationState.countdown(at: recording.plannedEndAt, defaults: reader))
            XCTAssertNil(WatchComplicationState.countdown(at: recording.plannedEndAt.addingTimeInterval(3600), defaults: reader))
        }
    }

    func testStopAndCompletedRecordingsClearSharedTimerState() throws {
        try withDefaults { writer, reader in
            let now = Date()
            var recording = WatchRecording(startedAt: now, plannedEndAt: now.addingTimeInterval(3600), timeZone: "UTC", owner: nil)
            WatchComplicationState.write(recording: recording, defaults: writer)
            WatchComplicationState.write(recording: nil, defaults: writer)
            XCTAssertNil(WatchComplicationState.countdown(at: now, defaults: reader))
            WatchComplicationState.write(recording: recording, defaults: writer)
            recording.complete = true
            WatchComplicationState.write(recording: recording, defaults: writer)
            XCTAssertNil(WatchComplicationState.countdown(at: now, defaults: reader))
        }
    }

    func testLegacyOrPartialStateDoesNotInventADeadline() throws {
        try withDefaults { writer, reader in
            let now = Date()
            writer.set(now.timeIntervalSince1970, forKey: "rewind.startedAt")
            XCTAssertNil(WatchComplicationState.countdown(at: now, defaults: reader))
            writer.set(["startedAt": now.timeIntervalSince1970], forKey: "rewind.countdown")
            XCTAssertNil(WatchComplicationState.countdown(at: now, defaults: reader))
            WatchComplicationState.write(recording: nil, defaults: writer)
            XCTAssertNil(reader.object(forKey: "rewind.startedAt"))
        }
    }

    func testRejectsInvalidBoundsAndFutureStarts() throws {
        let now = Date()
        XCTAssertNil(WatchRewindCountdown(startedAt: now, plannedEndAt: now))
        XCTAssertNil(WatchRewindCountdown(startedAt: now, plannedEndAt: now.addingTimeInterval(-1)))
        XCTAssertNil(WatchRewindCountdown(startedAt: Date(timeIntervalSince1970: .nan), plannedEndAt: now))
        XCTAssertNil(WatchRewindCountdown(startedAt: now, plannedEndAt: Date(timeIntervalSince1970: .infinity)))
        try withDefaults { writer, reader in
            let future = WatchRecording(startedAt: now.addingTimeInterval(3600), plannedEndAt: now.addingTimeInterval(7200), timeZone: "UTC", owner: nil)
            WatchComplicationState.write(recording: future, defaults: writer)
            XCTAssertNil(WatchComplicationState.countdown(at: now, defaults: reader))
        }
    }
}
