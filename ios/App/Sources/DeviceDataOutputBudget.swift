import Foundation
import InstantClient

/// Keep a device result inside the result route's body limit, with room for its
/// command envelope. Health data never comes through here as rows: it is a CSV attachment. Measure encoded UTF-8 bytes, not Swift characters or counts.
/// Trimming follows the contract's fixed order so a reader knows what was dropped.
enum DeviceDataOutputBudget {
    enum Failure: Error { case tooLarge }

    static let maximumBytes = 256 * 1024
    static let shortNotes = 300
    static let shortAttendees = 10

    static func bound(_ output: JSONValue, maximumBytes: Int = maximumBytes) throws -> JSONValue {
        guard case .object(var fields) = output else { throw Failure.tooLarge }
        let encoder = JSONEncoder()
        func fits(_ value: [String: JSONValue]) throws -> Bool {
            try encoder.encode(JSONValue.object(value)).count <= maximumBytes
        }
        if try fits(fields) { return output }
        fields["truncated"] = .bool(true)

        // Calendar: notes, then attendees, then events from the end.
        if case .array(let events) = fields["events"] {
            let shortened = events.map { shortenText($0, key: "notes") }
            if shortened != events { fields["events"] = .array(shortened); fields["text_fields_truncated"] = .bool(true) }
            if try !fits(fields), case .array(let current) = fields["events"] {
                fields["events"] = .array(current.map { shortenArray($0, key: "attendees", keep: shortAttendees) })
            }
            if try !fits(fields) { fields = try dropFromEnd(fields, key: "events", countKey: "returned_count", fits: fits) }
        }
        // Reminders: notes, then reminders from the end.
        if try !fits(fields), case .array(let reminders) = fields["reminders"] {
            fields["reminders"] = .array(reminders.map { shortenText($0, key: "notes") })
            if try !fits(fields) { fields = try dropFromEnd(fields, key: "reminders", countKey: "returned_count", fits: fits) }
        }
        if try !fits(fields), fields["contacts"] != nil { fields = try dropFromEnd(fields, key: "contacts", countKey: "returned_count", fits: fits) }
        // Health results carry files and a small summary, never rows, so nothing of theirs is trimmed.
        if try fits(fields) { return .object(fields) }
        throw Failure.tooLarge
    }

    private static func shortenText(_ item: JSONValue, key: String) -> JSONValue {
        guard case .object(var fields) = item, case .string(let text) = fields[key], text.count > shortNotes else { return item }
        fields[key] = .string(String(text.prefix(shortNotes)))
        return .object(fields)
    }

    private static func shortenArray(_ item: JSONValue, key: String, keep: Int) -> JSONValue {
        guard case .object(var fields) = item, case .array(let values) = fields[key], values.count > keep else { return item }
        fields[key] = .array(Array(values.prefix(keep)))
        fields["truncated"] = .bool(true)
        return .object(fields)
    }

    private static func dropFromEnd(_ fields: [String: JSONValue], key: String, countKey: String,
                                    fits: ([String: JSONValue]) throws -> Bool) throws -> [String: JSONValue] {
        guard case .array(let items) = fields[key] else { return fields }
        return try largestPrefix(items, fields: fields, fits: fits) { current, values in
            var candidate = current
            candidate[key] = .array(values)
            candidate[countKey] = .number(Double(values.count))
            return candidate
        }
    }

    private static func largestPrefix(_ values: [JSONValue], fields: [String: JSONValue],
                                      fits: ([String: JSONValue]) throws -> Bool,
                                      replacing: ([String: JSONValue], [JSONValue]) -> [String: JSONValue]) throws -> [String: JSONValue] {
        var lower = 0
        var upper = values.count
        // If metadata alone is too large, return the empty array so the caller
        // can trim the next known collection, or reject the whole result.
        var result = replacing(fields, [])
        while lower <= upper {
            let count = lower + (upper - lower) / 2
            let candidate = replacing(fields, Array(values.prefix(count)))
            if try fits(candidate) { result = candidate; lower = count + 1 }
            else { upper = count - 1 }
        }
        return result
    }
}
