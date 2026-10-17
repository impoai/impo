import Foundation
import CryptoKit

/// One row of the long-format health table (docs/client-side-data-analysis.md, "File format").
/// Plain data: the writer never looks at HealthKit.
struct HealthCSVRow: Sendable {
    var metric: String
    var start: Date
    var end: Date
    var value: Double? = nil
    var unit: String? = nil
    var stage: String? = nil
    var systolic: Double? = nil
    var diastolic: Double? = nil
    var activity: String? = nil
    var durationSeconds: Double? = nil
    var activeEnergyKcal: Double? = nil
    var distanceMeters: Double? = nil
    var sourceName: String
    var sourceId: String
    var device: String? = nil
}

/// Uploads one finished CSV part as an owned attachment and returns where the agent will find it.
@MainActor protocol DeviceDataUploader {
    func upload(fileURL: URL, name: String, mediaType: String, sizeBytes: Int, sha256: String) async throws -> (attachmentId: String, path: String)
}

/// Streams rows into CSV part files: header per part, RFC 4180 quoting, ISO 8601 timestamps in the
/// request zone, SHA-256 and byte count computed while writing. The encoded table never sits in memory.
enum DeviceDataCSV {
    enum Failure: Error { case tooLarge }

    static let columns = ["metric", "start", "end", "value", "unit", "stage", "systolic", "diastolic", "activity",
                          "duration_s", "active_energy_kcal", "distance_m", "source_name", "source_id", "device"]
    static let mediaType = "text/csv"
    static let defaultPartBytes = 10 * 1024 * 1024
    static let maximumParts = 8
    private static let flushBytes = 64 * 1024

    struct Part: Sendable {
        let url: URL
        let name: String
        let bytes: Int
        let sha256: String
        let rows: Int
        let metrics: [String]
        let index: Int
    }

    /// `health-<metric|multi>-<start date>-<end date>.csv`, dates in the request zone; parts add `-partN`.
    static func fileName(metrics: [String], start: Date, end: Date, zone: TimeZone, part: Int? = nil) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.timeZone = zone
        formatter.dateFormat = "yyyy-MM-dd"
        let subject = metrics.count == 1 ? metrics[0] : "multi"
        let base = "health-\(subject)-\(formatter.string(from: start))-\(formatter.string(from: end))"
        return part.map { "\(base)-part\($0).csv" } ?? "\(base).csv"
    }

    /// Writes `rows` (sorted by start here) into `directory`, splitting at `partBytes`. More than
    /// `maximumParts` parts is a range the model must narrow; nothing is left on disk in that case.
    static func write(rows: [HealthCSVRow], metrics: [String], start: Date, end: Date, zone: TimeZone, directory: URL,
                      partBytes: Int = defaultPartBytes) throws -> [Part] {
        let ordered = rows.sorted { $0.start < $1.start }
        let header = Data((columns.joined(separator: ",") + "\r\n").utf8)
        var parts: [Part] = []
        var writer: PartWriter?
        func close() throws {
            guard let open = writer else { return }
            parts.append(try open.finish())
            writer = nil
        }
        func discard() {
            for part in parts { try? FileManager.default.removeItem(at: part.url) }
            if let open = writer { open.abandon() }
        }
        do {
            for row in ordered {
                let line = Data((self.line(row, zone: zone) + "\r\n").utf8)
                if let open = writer, open.rows > 0, open.bytes + line.count > partBytes { try close() }
                if writer == nil {
                    if parts.count >= maximumParts { throw Failure.tooLarge }
                    let index = parts.count + 1
                    let url = directory.appendingPathComponent("part\(index).csv")
                    writer = try PartWriter(url: url, index: index, header: header)
                }
                try writer!.append(line, metric: row.metric)
            }
            if writer == nil {
                if parts.count >= maximumParts { throw Failure.tooLarge }
                writer = try PartWriter(url: directory.appendingPathComponent("part\(parts.count + 1).csv"), index: parts.count + 1, header: header)
            }
            try close()
        } catch {
            discard()
            throw error
        }
        let total = parts.count
        return try parts.map { part in
            let name = fileName(metrics: metrics, start: start, end: end, zone: zone, part: total > 1 ? part.index : nil)
            let url = directory.appendingPathComponent(name)
            try? FileManager.default.removeItem(at: url)
            try FileManager.default.moveItem(at: part.url, to: url)
            return Part(url: url, name: name, bytes: part.bytes, sha256: part.sha256, rows: part.rows, metrics: part.metrics, index: part.index)
        }
    }

    static func line(_ row: HealthCSVRow, zone: TimeZone) -> String {
        [row.metric, DeviceDataInput.timestamp(row.start, in: zone), DeviceDataInput.timestamp(row.end, in: zone),
         number(row.value), row.unit ?? "", row.stage ?? "", number(row.systolic), number(row.diastolic), row.activity ?? "",
         number(row.durationSeconds), number(row.activeEnergyKcal), number(row.distanceMeters), row.sourceName, row.sourceId, row.device ?? ""]
            .map(field).joined(separator: ",")
    }

    /// RFC 4180: quote when the field holds a comma, quote, CR or LF; double embedded quotes. NUL never survives.
    static func field(_ raw: String) -> String {
        let value = raw.replacingOccurrences(of: "\0", with: "")
        guard value.contains(where: { $0 == "," || $0 == "\"" || $0 == "\r" || $0 == "\n" }) else { return value }
        return "\"" + value.replacingOccurrences(of: "\"", with: "\"\"") + "\""
    }

    /// Plain decimal notation, integers without a fraction, never an exponent; non-finite values are empty.
    static func number(_ value: Double?) -> String {
        guard let value, value.isFinite else { return "" }
        if value == value.rounded(), abs(value) < 1e15 { return String(Int64(value)) }
        var text = String(format: "%.6f", value)
        while text.hasSuffix("0") { text.removeLast() }
        if text.hasSuffix(".") { text.removeLast() }
        return text
    }

    /// One open part: buffered appends, running hash and size.
    private final class PartWriter {
        let url: URL
        let index: Int
        private let handle: FileHandle
        private var buffer = Data()
        private var hasher = SHA256()
        private(set) var bytes = 0
        private(set) var rows = 0
        private var metricNames: [String] = []
        private var metricSet: Set<String> = []

        init(url: URL, index: Int, header: Data) throws {
            self.url = url
            self.index = index
            FileManager.default.createFile(atPath: url.path, contents: nil)
            handle = try FileHandle(forWritingTo: url)
            try append(header, metric: nil)
        }

        var metrics: [String] { metricNames }

        func append(_ data: Data, metric: String?) throws {
            buffer.append(data)
            hasher.update(data: data)
            bytes += data.count
            if let metric {
                rows += 1
                if metricSet.insert(metric).inserted { metricNames.append(metric) }
            }
            if buffer.count >= DeviceDataCSV.flushBytes { try flush() }
        }

        private func flush() throws {
            guard !buffer.isEmpty else { return }
            try handle.write(contentsOf: buffer)
            buffer.removeAll(keepingCapacity: true)
        }

        func finish() throws -> Part {
            try flush()
            try handle.close()
            let digest = hasher.finalize().map { String(format: "%02x", $0) }.joined()
            return Part(url: url, name: url.lastPathComponent, bytes: bytes, sha256: digest, rows: rows, metrics: metricNames, index: index)
        }

        func abandon() {
            try? handle.close()
            try? FileManager.default.removeItem(at: url)
        }
    }
}
