import Foundation
#if !targetEnvironment(macCatalyst)
import FirebaseCrashlytics
import MetricKit
#endif

enum MetricKitReports {
    enum Kind: String, CaseIterable, Sendable {
        case crash
        case hang
        case cpuException = "cpu_exception"
        case diskWriteException = "disk_write_exception"
        case appLaunch = "app_launch"
        case foregroundMemoryLimitExit = "foreground_memory_limit_exit"
        case backgroundMemoryLimitExit = "background_memory_limit_exit"
        case foregroundWatchdogExit = "foreground_watchdog_exit"
        case backgroundWatchdogExit = "background_watchdog_exit"

        var domain: String { "ai.impo.metrickit.\(rawValue)" }

        var code: Int {
            switch self {
            case .crash: 1
            case .hang: 2
            case .cpuException: 3
            case .diskWriteException: 4
            case .appLaunch: 5
            case .foregroundMemoryLimitExit: 6
            case .backgroundMemoryLimitExit: 7
            case .foregroundWatchdogExit: 8
            case .backgroundWatchdogExit: 9
            }
        }

        var customKey: String { "metrickit_\(rawValue)s" }
    }

    struct Report: Equatable, Sendable {
        let kind: Kind
        let userInfo: [String: String]
        let logLines: [String]
        var domain: String { kind.domain }
        var code: Int { kind.code }
    }

    struct MetricSummary: Equatable, Sendable {
        let customKeys: [String: Int]
        let reports: [Report]
    }

    struct Field: Sendable {
        let json: String
        let key: String
    }

    struct Source: Sendable {
        let json: String
        let kind: Kind
        let fields: [Field]
    }

    struct ExitCounter: Sendable {
        let state: String
        let json: String
        let kind: Kind
    }

    static let frameLimit = 16
    static let textLimit = 200

    static let versionFields = [
        Field(json: "appVersion", key: "app_version"),
        Field(json: "appBuildVersion", key: "app_build"),
        Field(json: "osVersion", key: "os_version"),
    ]

    static let sources = [
        Source(json: "crashDiagnostics", kind: .crash, fields: [
            Field(json: "exceptionType", key: "exception_type"),
            Field(json: "exceptionCode", key: "exception_code"),
            Field(json: "signal", key: "signal"),
            Field(json: "terminationReason", key: "termination_reason"),
        ]),
        Source(json: "hangDiagnostics", kind: .hang, fields: [Field(json: "hangDuration", key: "hang_duration")]),
        Source(json: "cpuExceptionDiagnostics", kind: .cpuException, fields: [
            Field(json: "totalCPUTime", key: "cpu_time"),
            Field(json: "totalSampledTime", key: "sampled_time"),
        ]),
        Source(json: "diskWriteExceptionDiagnostics", kind: .diskWriteException, fields: [Field(json: "writesCaused", key: "writes_caused")]),
        Source(json: "appLaunchDiagnostics", kind: .appLaunch, fields: [Field(json: "launchDuration", key: "launch_duration")]),
    ]

    static let exceptionReasonFields = [
        Field(json: "exceptionName", key: "objc_exception_name"),
        Field(json: "className", key: "objc_exception_class"),
    ]

    static let exitCounters = [
        ExitCounter(state: "foregroundExitData", json: "cumulativeMemoryResourceLimitExitCount", kind: .foregroundMemoryLimitExit),
        ExitCounter(state: "backgroundExitData", json: "cumulativeMemoryResourceLimitExitCount", kind: .backgroundMemoryLimitExit),
        ExitCounter(state: "foregroundExitData", json: "cumulativeAppWatchdogExitCount", kind: .foregroundWatchdogExit),
        ExitCounter(state: "backgroundExitData", json: "cumulativeAppWatchdogExitCount", kind: .backgroundWatchdogExit),
    ]

    static func diagnosticReports(json: Data) -> [Report] {
        guard let payload = object(json) else { return [] }
        let windowEnd = text(payload["timeStampEnd"])
        var reports: [Report] = []
        for source in sources {
            for diagnostic in payload[source.json] as? [[String: Any]] ?? [] {
                reports.append(report(source, diagnostic, windowEnd: windowEnd, position: reports.count + 1))
            }
        }
        return reports
    }

    static func metricSummary(json: Data) -> MetricSummary? {
        guard let payload = object(json), let exits = payload["applicationExitMetrics"] as? [String: Any] else { return nil }
        let metadata = payload["metaData"] as? [String: Any] ?? [:]
        var versions = values(versionFields, from: metadata)
        versions["app_version"] = versions["app_version"] ?? text(payload["appVersion"])
        versions["window_end"] = text(payload["timeStampEnd"])
        var keys: [String: Int] = [:]
        var reports: [Report] = []
        for counter in exitCounters {
            let count = ((exits[counter.state] as? [String: Any])?[counter.json] as? NSNumber)?.intValue ?? 0
            keys[counter.kind.customKey] = count
            guard count > 0 else { continue }
            var info = versions
            info["exit_count"] = String(count)
            reports.append(Report(kind: counter.kind, userInfo: info, logLines: ["metrickit \(counter.kind.rawValue) \(count)"]))
        }
        return MetricSummary(customKeys: keys, reports: reports)
    }

    static func report(_ source: Source, _ diagnostic: [String: Any], windowEnd: String?, position: Int) -> Report {
        let metadata = diagnostic["diagnosticMetaData"] as? [String: Any] ?? [:]
        var info = values(versionFields + source.fields, from: metadata)
        if source.kind == .crash,
           let reason = (metadata["objectiveCexceptionReason"] ?? diagnostic["objectiveCexceptionReason"]) as? [String: Any] {
            info.merge(values(exceptionReasonFields, from: reason)) { $1 }
        }
        info["window_end"] = windowEnd
        let frames = topFrames(diagnostic["callStackTree"] as? [String: Any], kind: source.kind)
        info["frame_count"] = String(frames.count)
        info["top_frame"] = frames.first
        let lines = frames.enumerated().map { "\($0.offset) \($0.element)" }
        return Report(kind: source.kind, userInfo: info, logLines: ["metrickit \(source.kind.rawValue) \(position)"] + lines)
    }

    static func topFrames(_ tree: [String: Any]?, kind: Kind) -> [String] {
        let stacks = tree?["callStacks"] as? [[String: Any]] ?? []
        let attributed = stacks.first { ($0["threadAttributed"] as? Bool) == true }
        guard let stack = attributed ?? stacks.max(by: { weight($0) < weight($1) }) else { return [] }
        var level = stack["callStackRootFrames"] as? [[String: Any]] ?? []
        var frames: [String] = []
        while let frame = level.max(by: { samples($0) < samples($1) }) {
            frames.append(frameText(frame))
            level = frame["subFrames"] as? [[String: Any]] ?? []
        }
        if kind != .crash { frames.reverse() }
        return Array(frames.prefix(frameLimit))
    }

    static func frameText(_ frame: [String: Any]) -> String {
        let name = text(frame["binaryName"]) ?? "?"
        let uuid = text(frame["binaryUUID"]) ?? "?"
        let offset = (frame["offsetIntoBinaryTextSegment"] as? NSNumber)?.uint64Value ?? 0
        let address = (frame["address"] as? NSNumber)?.uint64Value ?? 0
        return "\(name) \(uuid) +0x\(String(offset, radix: 16)) 0x\(String(address, radix: 16))"
    }

    static func text(_ value: Any?) -> String? {
        let string: String? = switch value {
        case let value as String: value
        case let value as NSNumber: value.stringValue
        default: nil
        }
        guard let trimmed = string?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else { return nil }
        return String(trimmed.prefix(textLimit))
    }

    static func values(_ fields: [Field], from dictionary: [String: Any]) -> [String: String] {
        var result: [String: String] = [:]
        for field in fields { result[field.key] = text(dictionary[field.json]) }
        return result
    }

    static func samples(_ frame: [String: Any]) -> Int { (frame["sampleCount"] as? NSNumber)?.intValue ?? 0 }

    static func weight(_ stack: [String: Any]) -> Int {
        (stack["callStackRootFrames"] as? [[String: Any]] ?? []).reduce(0) { $0 + samples($1) }
    }

    static func object(_ json: Data) -> [String: Any]? {
        (try? JSONSerialization.jsonObject(with: json)) as? [String: Any]
    }
}

#if !targetEnvironment(macCatalyst)
final class MetricKitSubscriber: NSObject, MXMetricManagerSubscriber, Sendable {
    func didReceive(_ payloads: [MXDiagnosticPayload]) {
        for payload in payloads {
            MetricKitReports.diagnosticReports(json: payload.jsonRepresentation()).forEach(Self.record)
        }
    }

    func didReceive(_ payloads: [MXMetricPayload]) {
        for payload in payloads {
            guard let summary = MetricKitReports.metricSummary(json: payload.jsonRepresentation()) else { continue }
            let sdk = Crashlytics.crashlytics()
            for (key, count) in summary.customKeys { sdk.setCustomValue(count, forKey: key) }
            summary.reports.forEach(Self.record)
        }
    }

    static func record(_ report: MetricKitReports.Report) {
        let sdk = Crashlytics.crashlytics()
        for line in report.logLines { sdk.log(line) }
        HangProbe.shared.record("metrickit.\(report.kind.rawValue)", report.userInfo.filter { $0.value.allSatisfy(\.isASCII) },
                                stack: report.logLines.map { String($0.prefix(118)) })
        sdk.record(error: NSError(domain: report.domain, code: report.code, userInfo: report.userInfo))
    }
}
#endif
