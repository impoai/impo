import Foundation
import InstantClient
import PhotoIntelligence
import UIKit

/// Pure presentation decisions shared by the recap and its native unit tests.
enum PhotoRecapPresentation {
    struct Grid: Equatable {
        var photos: [String]
        var remaining: Int
        var rows: Int
    }

    static func distinct(_ ids: [String], limit: Int) -> [String] {
        var seen = Set<String>()
        return Array(ids.filter { !$0.isEmpty && seen.insert($0).inserted }.prefix(max(0, limit)))
    }

    /// The overflow tile occupies one cell, so its count includes the photo that would have occupied that cell.
    static func grid(ids: [String], total: Int, columns: Int = 4, maxRows: Int = 2) -> Grid {
        let columns = max(1, columns), capacity = max(1, columns * max(1, maxRows))
        let available = distinct(ids, limit: capacity)
        let count = max(total, available.count)
        let overflow = count > available.count || available.count > capacity
        let photos = Array(available.prefix(overflow ? capacity - 1 : capacity))
        let remaining = max(0, count - photos.count)
        let cells = photos.count + (remaining > 0 ? 1 : 0)
        return Grid(photos: photos, remaining: remaining, rows: (cells + columns - 1) / columns)
    }

    static func years(_ groups: [LifeGroup]) -> [LifeGroup] {
        groups.filter { $0.kind == .year && $0.photoCount > 0 }.sorted { $0.title > $1.title }
    }

    static func trips(_ groups: [LifeGroup]) -> [LifeGroup] {
        groups.filter { $0.kind == .trip }.sorted {
            if $0.lastDay != $1.lastDay { return ($0.lastDay ?? "") > ($1.lastDay ?? "") }
            return $0.id < $1.id
        }
    }

    static func statements(summary: PhotoLife.Statement?, fields: [[PhotoLife.Statement]]) -> [PhotoLife.Statement] {
        let lines = fields.flatMap { $0 }
        return lines.isEmpty ? summary.map { [$0] } ?? [] : lines
    }

    static func statementPhotos(_ ids: [String]) -> [String] { distinct(ids, limit: 2) }

    static func sampleNote(total: Int, returned: Int) -> String? {
        total > returned ? String(localized: "The newest \(returned) of \(total).") : nil
    }

    static func device(isPad: Bool) -> String { isPad ? "iPad" : "iPhone" }
    @MainActor static var currentDevice: String { device(isPad: UIDevice.current.userInterfaceIdiom == .pad) }
    static func readingTitle(device: String) -> String { String(localized: "Read on this \(device)") }
    static func libraryTitle(device: String) -> String { String(localized: "Analyzed on your \(device)") }
    static func libraryCount(device: String) -> String { String(localized: "photos read on this \(device)") }
    static func readCount(_ count: Int, device: String) -> String { String(localized: "\(String(describing: PhotoCount.text(count))) read on this \(device)") }
}

/// The index's description of one completed photo. Unknown fields never become empty or invented rows.
struct PhotoRecapReading: Equatable, Sendable {
    struct Line: Equatable, Sendable { var label: String; var value: String }
    var id: String
    var lines: [Line]

    /// The SDK date is already in its chosen local time zone; formatting must not shift the clock again.
    static func formattedDate(_ value: String) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyy-MM-dd'T'HH:mm"
        guard let date = formatter.date(from: value) else { return value }
        formatter.locale = .current
        formatter.setLocalizedDateFormatFromTemplate("yMMMEdjm")
        return formatter.string(from: date)
    }

    static func parse(_ data: Data, id: String) -> Self? {
        guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let photos = root["photos"] as? [[String: Any]],
              let photo = photos.first(where: { $0["asset_id"] as? String == id }) else { return nil }
        func strings(_ value: Any?) -> [String] { (value as? [String] ?? []).filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty } }
        var lines: [Line] = []
        func add(_ label: String, _ values: [String]) {
            let values = values.filter { !$0.isEmpty }
            if !values.isEmpty { lines.append(Line(label: label, value: values.joined(separator: " · "))) }
        }
        let location = photo["location"] as? [String: Any] ?? [:]
        add(String(localized: "PLACE"), strings(photo["places"]) + [location["city"] as? String, location["country"] as? String].compactMap { $0 })
        add(String(localized: "WHEN"), [photo["date"] as? String].compactMap { $0 }.map(formattedDate))
        let labels = (photo["labels"] as? [[String: Any]] ?? []).compactMap { $0["label"] as? String }
        add(String(localized: "SEES"), Array(labels.prefix(4)))
        if let food = photo["food"] as? [String: Any] {
            let cuisines = strings(food["cuisines"]).map { $0.replacingOccurrences(of: "cuisine:", with: "").replacingOccurrences(of: "_", with: " ").capitalized }
            add(String(localized: "FOOD"), Array((strings(food["dishes"]) + cuisines).prefix(4)))
        }
        // A visit ID is not evidence of a trip; the SDK does not return trip membership in photo details.
        return Self(id: id, lines: lines)
    }
}

/// A late acceptance must not move a screen the person left or switch a newer account/context back.
struct PhotoRecapAskContext: Equatable {
    var account: String?
    var owner: String?
    var generation: Int

    func allowsNavigation(current: Self, visible: Bool) -> Bool { visible && self == current }
}
