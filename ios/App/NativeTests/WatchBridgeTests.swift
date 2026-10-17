import Foundation
import XCTest
@testable import Instant

/// The watch's recording record, as both the watch and (for the shared file) the phone compile it.
final class WatchBridgeTests: XCTestCase {
    func testCaptureAndUploaderMergeProgressAcrossSuspendedNetworkRequests() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try WatchRecordingStore(directory: root)
        var capture = WatchRecording(startedAt: Date(), plannedEndAt: Date().addingTimeInterval(3600), timeZone: "UTC", owner: nil)
        capture.parts.append(.init(sequence: 1, startedAt: capture.startedAt, endedAt: capture.startedAt.addingTimeInterval(30)))
        try store.save(capture)
        var upload = capture
        upload.owner = "alice"; upload.registered = true; upload.parts[0].uploaded = true
        try store.save(upload)
        // Capture still holds its pre-upload snapshot when the next part ends.
        capture.parts.append(.init(sequence: 2, startedAt: capture.parts[0].endedAt, endedAt: capture.parts[0].endedAt.addingTimeInterval(30)))
        capture.complete = true; capture.endedAt = capture.parts[1].endedAt
        try store.save(capture)
        // Then an older network callback writes the one-part snapshot again.
        try store.save(upload)
        let current = try store.recording(capture.id)
        XCTAssertEqual(current.parts.count, 2); XCTAssertEqual(current.pendingParts, 1)
        XCTAssertTrue(current.registered); XCTAssertTrue(current.complete)
        XCTAssertEqual(current.endedAt, capture.endedAt); XCTAssertEqual(current.owner, "alice")
        var otherAccount = current; otherAccount.owner = "bob"
        XCTAssertThrowsError(try store.save(otherAccount))
        XCTAssertEqual(try store.recording(capture.id).owner, "alice")
    }

    func testWatchRecordingKeepsPartsAndCountsWhatIsStillOwed() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try WatchRecordingStore(directory: root)
        var recording = WatchRecording(startedAt: Date().addingTimeInterval(-200), plannedEndAt: Date().addingTimeInterval(3400), timeZone: "UTC", owner: nil)
        for sequence in 1...3 {
            let startedAt = recording.startedAt.addingTimeInterval(Double(sequence - 1) * 60)
            recording.parts.append(.init(sequence: sequence, startedAt: startedAt, endedAt: startedAt.addingTimeInterval(60)))
            try Data("audio \(sequence)".utf8).write(to: store.audio(recording.id, part: sequence))
        }
        recording.complete = true; recording.endedAt = recording.parts.last!.endedAt
        try store.save(recording)
        var loaded = try XCTUnwrap(try store.recordings().first)
        XCTAssertEqual(loaded.parts.count, 3); XCTAssertEqual(loaded.pendingParts, 3); XCTAssertEqual(loaded.duration, 180, accuracy: 0.001)
        XCTAssertEqual(loaded.registered, false); XCTAssertEqual(loaded.closed, false)
        XCTAssertEqual(Set(loaded.parts.map(\.batchId)).count, 3, "every part is its own batch")
        loaded.parts[0].uploaded = true; try store.save(loaded); try store.removeAudio(loaded.id, part: 1)
        XCTAssertEqual(try store.recordings().first?.pendingParts, 2)
        XCTAssertFalse(FileManager.default.fileExists(atPath: store.audio(loaded.id, part: 1).path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: store.audio(loaded.id, part: 2).path))
        try store.remove(loaded.id)
        XCTAssertEqual(try store.recordings().count, 0)
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: root.path).count, 0, "removing a recording removes every part file")
    }

    func testRecordingFilesFromEarlierBuildsDecodeWithDefaults() throws {
        let old = Data("""
        {"id":"2b7c0c1a-5f9e-4d6a-9e7b-3c2a1b0d9e8f","startedAt":780000000,"plannedEndAt":780003600,"timeZone":"UTC","owner":"alice","endedAt":780000100,"complete":true,"duration":100}
        """.utf8)
        let recording = try JSONDecoder().decode(WatchRecording.self, from: old)
        XCTAssertEqual(recording.owner, "alice"); XCTAssertTrue(recording.complete); XCTAssertEqual(recording.parts, []); XCTAssertFalse(recording.registered)
    }
}
