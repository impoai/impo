import Foundation
import XCTest
@testable import Instant

final class MetricKitReportsTests: XCTestCase {
    private func fixture(_ name: String) throws -> Data {
        try Data(contentsOf: XCTUnwrap(Bundle(for: Self.self).url(forResource: name, withExtension: "json")))
    }

    private let versions = ["app_version": "1.7.5", "app_build": "425", "os_version": "iPhone OS 26.2 (23C55)"]
    private let instantTop = "Instant A1A2A3A4-0000-4000-8000-000000000001 +0x1e240 0x10001e240"

    func testEveryKindHasItsOwnStableDomainAndCode() {
        let expected: [MetricKitReports.Kind: Int] = [
            .crash: 1, .hang: 2, .cpuException: 3, .diskWriteException: 4, .appLaunch: 5,
            .foregroundMemoryLimitExit: 6, .backgroundMemoryLimitExit: 7, .foregroundWatchdogExit: 8, .backgroundWatchdogExit: 9,
        ]
        XCTAssertEqual(Dictionary(uniqueKeysWithValues: MetricKitReports.Kind.allCases.map { ($0, $0.code) }), expected)
        XCTAssertEqual(MetricKitReports.Kind.hang.domain, "ai.impo.metrickit.hang")
        XCTAssertEqual(MetricKitReports.Kind.cpuException.domain, "ai.impo.metrickit.cpu_exception")
        XCTAssertEqual(Set(MetricKitReports.Kind.allCases.map(\.domain)).count, MetricKitReports.Kind.allCases.count)
    }

    func testDiagnosticPayloadBecomesOneReportPerDiagnostic() throws {
        let reports = MetricKitReports.diagnosticReports(json: try fixture("metrickit-diagnostic"))
        XCTAssertEqual(reports.map(\.kind), [.crash, .hang, .cpuException, .diskWriteException, .appLaunch])
        XCTAssertEqual(reports.map(\.logLines.first), ["metrickit crash 1", "metrickit hang 2", "metrickit cpu_exception 3",
                                                        "metrickit disk_write_exception 4", "metrickit app_launch 5"])
        XCTAssertEqual(reports.map(\.domain), ["ai.impo.metrickit.crash", "ai.impo.metrickit.hang", "ai.impo.metrickit.cpu_exception",
                                               "ai.impo.metrickit.disk_write_exception", "ai.impo.metrickit.app_launch"])
        XCTAssertEqual(reports.map(\.code), [1, 2, 3, 4, 5])
    }

    func testCrashKeepsFixedKeysAndTheAttributedThreadsTopFrames() throws {
        let crash = try XCTUnwrap(MetricKitReports.diagnosticReports(json: try fixture("metrickit-diagnostic")).first)
        XCTAssertEqual(crash.userInfo, versions.merging([
            "exception_type": "1", "exception_code": "0", "signal": "11",
            "termination_reason": "Namespace SIGNAL, Code 11 Segmentation fault: 11",
            "objc_exception_name": "NSInvalidArgumentException", "objc_exception_class": "NSException",
            "window_end": "2026-12-13 08:59:00 +0000", "frame_count": "3", "top_frame": instantTop,
        ]) { $1 })
        XCTAssertEqual(crash.logLines, [
            "metrickit crash 1",
            "0 \(instantTop)",
            "1 SwiftUI B1B2B3B4-0000-4000-8000-000000000002 +0x800 0x180000800",
            "2 dyld C1C2C3C4-0000-4000-8000-000000000003 +0x200 0x190000200",
        ])
    }

    func testHangCarriesItsDuration() throws {
        let hang = MetricKitReports.diagnosticReports(json: try fixture("metrickit-diagnostic"))[1]
        XCTAssertEqual(hang.userInfo, versions.merging([
            "hang_duration": "3.5 sec", "window_end": "2026-12-13 08:59:00 +0000", "frame_count": "1",
            "top_frame": "Instant A1A2A3A4-0000-4000-8000-000000000001 +0x10000 0x100010000",
        ]) { $1 })
    }

    func testAggregatedTreeFollowsTheHeaviestPath() throws {
        let reports = MetricKitReports.diagnosticReports(json: try fixture("metrickit-diagnostic"))
        let cpu = reports[2]
        XCTAssertEqual(cpu.userInfo["cpu_time"], "90 sec")
        XCTAssertEqual(cpu.userInfo["sampled_time"], "180 sec")
        XCTAssertEqual(Array(cpu.logLines.dropFirst()), [
            "0 Instant A1A2A3A4-0000-4000-8000-000000000001 +0x5000 0x100005000",
            "1 onnxruntime D1D2D3D4-0000-4000-8000-000000000004 +0x2000 0x104002000",
        ])
        XCTAssertEqual(reports[3].userInfo, versions.merging(["writes_caused": "1,073,741,824 bytes", "window_end": "2026-12-13 08:59:00 +0000", "frame_count": "0"]) { $1 })
        XCTAssertEqual(reports[4].userInfo, versions.merging(["launch_duration": "12.5 sec", "window_end": "2026-12-13 08:59:00 +0000", "frame_count": "0"]) { $1 })
        XCTAssertEqual(reports[3].logLines, ["metrickit disk_write_exception 4"])
    }

    func testReportsCarryNoMessageOrDeviceDetails() throws {
        let reports = MetricKitReports.diagnosticReports(json: try fixture("metrickit-diagnostic"))
        let text = reports.flatMap { $0.logLines + $0.userInfo.keys + $0.userInfo.values }.joined(separator: "\n")
        for secret in ["private", "Alex", "%@", "CN", "iPhone17,1", "4242", "region", "arm64e", "ai.impo"] {
            XCTAssertFalse(text.contains(secret), secret)
        }
    }

    func testDeepStacksKeepOnlyTheTopFrames() throws {
        var frame: [String: Any] = ["binaryName": "Instant", "binaryUUID": "U", "offsetIntoBinaryTextSegment": 40, "address": 40, "sampleCount": 1]
        for depth in (0..<40).reversed() {
            frame = ["binaryName": "Instant", "binaryUUID": "U", "offsetIntoBinaryTextSegment": depth, "address": depth, "sampleCount": 1, "subFrames": [frame]]
        }
        let tree: [String: Any] = ["callStacks": [["threadAttributed": true, "callStackRootFrames": [frame]]]]
        for key in ["crashDiagnostics", "hangDiagnostics", "cpuExceptionDiagnostics", "diskWriteExceptionDiagnostics", "appLaunchDiagnostics"] {
            let payload: [String: Any] = [key: [["callStackTree": tree]]]
            let report = try XCTUnwrap(MetricKitReports.diagnosticReports(json: JSONSerialization.data(withJSONObject: payload)).first)
            let crash = key == "crashDiagnostics"
            XCTAssertEqual(report.userInfo["frame_count"], String(MetricKitReports.frameLimit))
            XCTAssertEqual(report.logLines.count, MetricKitReports.frameLimit + 1)
            XCTAssertEqual(report.userInfo["top_frame"], crash ? "Instant U +0x0 0x0" : "Instant U +0x28 0x28", key)
            XCTAssertEqual(report.logLines[1], crash ? "0 Instant U +0x0 0x0" : "0 Instant U +0x28 0x28", key)
            XCTAssertEqual(report.logLines.last, crash ? "15 Instant U +0xf 0xf" : "15 Instant U +0x19 0x19", key)
        }
    }

    func testLongTextIsCut() throws {
        let payload: [String: Any] = ["crashDiagnostics": [["diagnosticMetaData": ["terminationReason": String(repeating: "x", count: 500)]]]]
        let crash = try XCTUnwrap(MetricKitReports.diagnosticReports(json: JSONSerialization.data(withJSONObject: payload)).first)
        XCTAssertEqual(crash.userInfo["termination_reason"]?.count, MetricKitReports.textLimit)
    }

    func testMetricPayloadReportsMemoryLimitAndWatchdogExits() throws {
        let summary = try XCTUnwrap(MetricKitReports.metricSummary(json: try fixture("metrickit-metric")))
        XCTAssertEqual(summary.customKeys, [
            "metrickit_foreground_memory_limit_exits": 2, "metrickit_background_memory_limit_exits": 0,
            "metrickit_foreground_watchdog_exits": 0, "metrickit_background_watchdog_exits": 1,
        ])
        XCTAssertEqual(summary.reports.map(\.kind), [.foregroundMemoryLimitExit, .backgroundWatchdogExit])
        XCTAssertEqual(summary.reports.map(\.code), [6, 9])
        XCTAssertEqual(summary.reports[0].userInfo, versions.merging(["window_end": "2026-12-12 23:59:00 +0000", "exit_count": "2"]) { $1 })
        XCTAssertEqual(summary.reports[1].logLines, ["metrickit background_watchdog_exit 1"])
    }

    func testUnreadablePayloadsReportNothing() {
        XCTAssertEqual(MetricKitReports.diagnosticReports(json: Data("not json".utf8)), [])
        XCTAssertEqual(MetricKitReports.diagnosticReports(json: Data("[]".utf8)), [])
        XCTAssertNil(MetricKitReports.metricSummary(json: Data("{}".utf8)))
        XCTAssertNil(MetricKitReports.metricSummary(json: Data("not json".utf8)))
    }
}
