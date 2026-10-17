import XCTest
import CryptoKit
@testable import Instant

final class DeviceDataCSVTests: XCTestCase {
    private let zone = TimeZone(identifier: "America/Los_Angeles")!
    private let start = Date(timeIntervalSince1970: 1_792_000_000) // 2026-10-14T19:46:40Z
    private var directory: URL!

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory.appendingPathComponent("csv-tests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }
    override func tearDownWithError() throws { try? FileManager.default.removeItem(at: directory) }

    private func row(_ metric: String, offset: TimeInterval, duration: TimeInterval = 0, value: Double? = nil, source: String = "Alex’s Apple Watch", id: String = "com.apple.health.watch") -> HealthCSVRow {
        HealthCSVRow(metric: metric, start: start.addingTimeInterval(offset), end: start.addingTimeInterval(offset + duration), value: value, unit: value == nil ? nil : "beats/min", sourceName: source, sourceId: id, device: "Apple Watch")
    }

    func testQuotingNumbersAndTimestamps() {
        XCTAssertEqual(DeviceDataCSV.field("plain"), "plain")
        XCTAssertEqual(DeviceDataCSV.field("a,b"), "\"a,b\"")
        XCTAssertEqual(DeviceDataCSV.field("say \"hi\""), "\"say \"\"hi\"\"\"")
        XCTAssertEqual(DeviceDataCSV.field("line\nbreak"), "\"line\nbreak\"")
        XCTAssertEqual(DeviceDataCSV.field("nul\0byte"), "nulbyte")
        XCTAssertEqual(DeviceDataCSV.number(62), "62")
        XCTAssertEqual(DeviceDataCSV.number(62.5), "62.5")
        XCTAssertEqual(DeviceDataCSV.number(0.00001), "0.00001")
        XCTAssertEqual(DeviceDataCSV.number(36.6123456789), "36.612346")
        XCTAssertEqual(DeviceDataCSV.number(nil), "")
        XCTAssertEqual(DeviceDataCSV.number(.infinity), "")
        let line = DeviceDataCSV.line(row("heart_rate", offset: 0, duration: 300, value: 70), zone: zone)
        XCTAssertEqual(line, "heart_rate,2026-10-14T10:46:40-07:00,2026-10-14T10:51:40-07:00,70,beats/min,,,,,,,,Alex’s Apple Watch,com.apple.health.watch,Apple Watch")
        XCTAssertEqual(DeviceDataCSV.columns.count, 15)
        XCTAssertEqual(DeviceDataCSV.columns.first, "metric")
        XCTAssertEqual(DeviceDataCSV.columns.last, "device")
    }

    func testFileNamesUseRequestZoneDates() {
        let end = start.addingTimeInterval(2 * 86_400)
        XCTAssertEqual(DeviceDataCSV.fileName(metrics: ["heart_rate"], start: start, end: end, zone: zone), "health-heart_rate-2026-10-14-2026-10-16.csv")
        XCTAssertEqual(DeviceDataCSV.fileName(metrics: ["heart_rate", "sleep"], start: start, end: end, zone: zone, part: 2), "health-multi-2026-10-14-2026-10-16-part2.csv")
        XCTAssertEqual(DeviceDataCSV.fileName(metrics: ["steps"], start: start, end: end, zone: TimeZone(identifier: "Asia/Tokyo")!), "health-steps-2026-10-15-2026-10-17.csv")
    }

    func testRowsInterleaveAscendingAndHashMatchesTheFile() throws {
        let rows = [row("sleep", offset: 600, duration: 1800), row("heart_rate", offset: 0, value: 61), row("heart_rate", offset: 900, value: 58, source: "Google Health", id: "com.fitbit.FitbitMobile"),
                    row("steps", offset: 300, duration: 600, value: 120)]
        let parts = try DeviceDataCSV.write(rows: rows, metrics: ["heart_rate", "sleep", "steps"], start: start, end: start.addingTimeInterval(3600), zone: zone, directory: directory)
        XCTAssertEqual(parts.count, 1)
        let part = parts[0]
        XCTAssertEqual(part.name, "health-multi-2026-10-14-2026-10-14.csv")
        XCTAssertEqual(part.rows, 4)
        XCTAssertEqual(part.index, 1)
        XCTAssertEqual(part.metrics, ["heart_rate", "steps", "sleep"], "Metrics in first-appearance order after sorting by start")
        let data = try Data(contentsOf: part.url)
        XCTAssertEqual(data.count, part.bytes)
        XCTAssertEqual(SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined(), part.sha256)
        let lines = String(decoding: data, as: UTF8.self).split(separator: "\r\n").map(String.init)
        XCTAssertEqual(lines.count, 5)
        XCTAssertEqual(lines[0], DeviceDataCSV.columns.joined(separator: ","))
        XCTAssertTrue(lines[1].hasPrefix("heart_rate,2026-10-14T10:46:40-07:00,2026-10-14T10:46:40-07:00,61,"))
        XCTAssertTrue(lines[2].hasPrefix("steps,2026-10-14T10:51:40-07:00,2026-10-14T11:01:40-07:00,120,"))
        XCTAssertTrue(lines[3].hasPrefix("sleep,2026-10-14T10:56:40-07:00,2026-10-14T11:26:40-07:00,,,"))
        XCTAssertTrue(lines[4].contains(",Google Health,com.fitbit.FitbitMobile,"))
    }

    func testHeaderOnlyFileWhenThereAreNoRows() throws {
        let parts = try DeviceDataCSV.write(rows: [], metrics: ["heart_rate"], start: start, end: start.addingTimeInterval(3600), zone: zone, directory: directory)
        XCTAssertEqual(parts.count, 1)
        XCTAssertEqual(parts[0].rows, 0)
        XCTAssertEqual(parts[0].metrics, [])
        XCTAssertEqual(String(decoding: try Data(contentsOf: parts[0].url), as: UTF8.self), DeviceDataCSV.columns.joined(separator: ",") + "\r\n")
        XCTAssertEqual(parts[0].name, "health-heart_rate-2026-10-14-2026-10-14.csv")
    }

    func testSplitsIntoPartsWithTheirOwnHeaders() throws {
        let rows = (0..<40).map { row("heart_rate", offset: Double($0) * 60, value: 60 + Double($0)) }
        let parts = try DeviceDataCSV.write(rows: rows, metrics: ["heart_rate"], start: start, end: start.addingTimeInterval(3600), zone: zone, directory: directory, partBytes: 1500)
        XCTAssertGreaterThan(parts.count, 1)
        XCTAssertLessThanOrEqual(parts.count, DeviceDataCSV.maximumParts)
        XCTAssertEqual(parts.map(\.rows).reduce(0, +), 40)
        XCTAssertEqual(parts.map(\.index), Array(1...parts.count))
        for part in parts {
            XCTAssertLessThanOrEqual(part.bytes, 1500)
            XCTAssertEqual(part.name, "health-heart_rate-2026-10-14-2026-10-14-part\(part.index).csv")
            let text = String(decoding: try Data(contentsOf: part.url), as: UTF8.self)
            XCTAssertTrue(text.hasPrefix(DeviceDataCSV.columns.joined(separator: ",") + "\r\n"))
            XCTAssertEqual(text.components(separatedBy: "\r\n").count - 2, part.rows)
        }
        XCTAssertTrue(String(decoding: try Data(contentsOf: parts[0].url), as: UTF8.self).contains(",60,"))
        XCTAssertTrue(String(decoding: try Data(contentsOf: parts.last!.url), as: UTF8.self).contains(",99,"), "Ascending order survives the split")
    }

    func testMoreThanEightPartsIsTooLargeAndLeavesNoFiles() throws {
        let rows = (0..<200).map { row("heart_rate", offset: Double($0) * 60, value: 60 + Double($0 % 30)) }
        XCTAssertThrowsError(try DeviceDataCSV.write(rows: rows, metrics: ["heart_rate"], start: start, end: start.addingTimeInterval(86_400), zone: zone, directory: directory, partBytes: 400)) { error in
            guard case DeviceDataCSV.Failure.tooLarge = error else { return XCTFail("Expected tooLarge, got \(error)") }
        }
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: directory.path), [])
        XCTAssertEqual(DeviceDataCSV.maximumParts, 8)
        XCTAssertEqual(DeviceDataCSV.defaultPartBytes, 10 * 1024 * 1024)
    }
}
