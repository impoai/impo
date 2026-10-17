import Foundation
import XCTest
@testable import Instant

final class RewindEnergyTests: XCTestCase {
    private func reading(_ seconds: Double, battery: Double? = 0.8, charging: String = "unplugged", cpu: Double? = nil) -> RewindEnergyReading {
        .init(elapsedSeconds: seconds, cpuSeconds: cpu ?? seconds / 10, battery: battery, charging: charging)
    }

    func testBatteryWindowAndCPUUseDifferentDenominators() throws {
        var tracker = RewindEnergyTracker()
        _ = tracker.sample(reading(0), context: "recording")
        for time in stride(from: 60.0, through: 240, by: 60) {
            let sample = tracker.sample(reading(time, battery: 0.79), context: "recording")
            XCTAssertNil(sample["batteryPercentagePointsPerHour"], "Do not extrapolate a one-minute battery step")
            XCTAssertEqual(sample["cpuPercentOneCore"], "10.000")
        }
        let sample = tracker.sample(reading(300, battery: 0.78), context: "recording")
        XCTAssertEqual(sample["batteryDropPercentagePoints"], "2.000")
        XCTAssertEqual(sample["batteryPercentagePointsPerHour"], "24.000")
        XCTAssertEqual(sample["batteryWindowSeconds"], "300.000")
        XCTAssertEqual(sample["cpuDeltaSeconds"], "6.000")
        let multicore = tracker.sample(reading(360, battery: 0.78, cpu: 150), context: "recording")
        XCTAssertEqual(multicore["cpuPercentOneCore"], "200.000", "100% is one core, not the whole phone")
    }

    func testChargingUnknownBatteryAndSuspensionNeverBecomeDrain() {
        for bad in [reading(120, charging: "charging"), reading(120, battery: -1), reading(120, battery: .nan),
                    reading(120, battery: nil), reading(120, battery: 0.9), reading(600)] {
            var tracker = RewindEnergyTracker()
            _ = tracker.sample(reading(0), context: "recording")
            _ = tracker.sample(reading(60, battery: 0.79), context: "recording")
            let sample = tracker.sample(bad, context: "recording")
            XCTAssertNil(sample["batteryPercentagePointsPerHour"])
            let after = tracker.sample(reading(bad.elapsedSeconds + 60, battery: 0.78), context: "recording")
            XCTAssertNil(after["batteryPercentagePointsPerHour"])
        }
        var tracker = RewindEnergyTracker()
        XCTAssertEqual(tracker.sample(reading(0, battery: -1), context: "idle")["batteryPercent"], "unknown")
    }

    func testPhaseAndClockChangesResetBatteryComparison() {
        var tracker = RewindEnergyTracker()
        for time in stride(from: 0.0, through: 300, by: 60) { _ = tracker.sample(reading(time), context: "recording") }
        XCTAssertNil(tracker.sample(reading(360, battery: 0.79), context: "idle")["batteryPercentagePointsPerHour"])
        let restart = tracker.sample(reading(1), context: "idle")
        XCTAssertNil(restart["cpuPercentOneCore"])
        XCTAssertNil(restart["batteryPercentagePointsPerHour"])
    }

    func testRetryBackoffSurvivesNewWorkAndHasBoundedDelay() {
        var retry = RewindUploadRetry()
        let start = Date(timeIntervalSince1970: 1000)
        XCTAssertTrue(retry.allowsAttempt(at: start))
        var now = start
        for delay: TimeInterval in [30, 60, 120, 240, 300, 300] {
            retry.failed(at: now)
            XCTAssertFalse(retry.allowsAttempt(at: now.addingTimeInterval(delay - 0.1)))
            now = now.addingTimeInterval(delay)
            XCTAssertTrue(retry.allowsAttempt(at: now))
        }
        retry.reset()
        XCTAssertTrue(retry.allowsAttempt(at: start))
    }

    func testExportIncludesEnergyButRejectsSensitiveFieldsAndDuplicateWatchSnapshots() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let log = ListeningDiagnostics(root: root)
        log.record("energy.sample", ["device": "iphone", "cpuSeconds": "42", "token": "secret-token", "transcript": "private speech"])
        let formatter = ISO8601DateFormatter(); formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        let row: [String: Any] = ["at": formatter.string(from: Date()), "elapsedSinceLaunch": 60.0, "launch": UUID().uuidString,
            "event": "energy.sample", "fields": ["device": "watch", "cpuSeconds": "12", "token": "watch-secret", "transcript": "private speech"]]
        let data = try JSONSerialization.data(withJSONObject: row)
        try await log.importWatchLog(data); try await log.importWatchLog(data)
        let export = try await log.export()
        let text = try String(contentsOf: export, encoding: .utf8)
        XCTAssertFalse(text.contains("secret")); XCTAssertFalse(text.contains("private speech"))
        let rows = try text.split(separator: "\n").map { try XCTUnwrap(JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any]) }
        let energy = rows.filter { $0["event"] as? String == "energy.sample" }
        XCTAssertEqual(energy.count, 2)
        XCTAssertEqual(energy.compactMap { ($0["fields"] as? [String: String])?["device"] }.sorted(), ["iphone", "watch"])
        XCTAssertEqual(energy.first { ($0["fields"] as? [String: String])?["device"] == "watch" }?["at"] as? String, row["at"] as? String)
    }

    func testInvalidWatchImportCannotReplacePreviousLogs() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let log = ListeningDiagnostics(root: root, maxBytes: 1024)
        log.record("energy.sample", ["device": "iphone", "batteryPercent": "unknown"])
        for invalid in [Data(repeating: 32, count: 1025), Data("{}".utf8), Data("not json".utf8)] {
            do { try await log.importWatchLog(invalid); XCTFail("Expected rejection") } catch { }
        }
        let text = try await log.read()
        XCTAssertTrue(text.contains("unknown"))
    }
}
