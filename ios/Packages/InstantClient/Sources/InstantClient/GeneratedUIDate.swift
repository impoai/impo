import Foundation

/// Calendar-only values have no time zone. Parse and format them in the same
/// local calendar; treating midnight as UTC can move them to the previous day.
public enum GeneratedUIDate {
    public static func parse(_ value: String, date: Bool, time: Bool, timeZone: TimeZone = .current) -> Date? {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.timeZone = timeZone
        formatter.isLenient = false
        let formats = date && time ? ["yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd HH:mm"] : time ? ["HH:mm:ss", "HH:mm"] : ["yyyy-MM-dd"]
        for format in formats {
            formatter.dateFormat = format
            if let result = formatter.date(from: value) { return result }
        }
        let iso = ISO8601DateFormatter()
        iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let result = iso.date(from: value) { return result }
        iso.formatOptions = [.withInternetDateTime]
        return iso.date(from: value)
    }
    public static func format(_ value: Date, date: Bool, time: Bool, timeZone: TimeZone = .current) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.timeZone = timeZone
        formatter.dateFormat = date && time ? "yyyy-MM-dd'T'HH:mm" : time ? "HH:mm" : "yyyy-MM-dd"
        return formatter.string(from: value)
    }
}
