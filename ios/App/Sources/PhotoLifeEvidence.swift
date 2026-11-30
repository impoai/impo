import CryptoKit
import Foundation
import InstantClient
import PhotoIntelligence

/// The evidence this iPhone derives from its photo index for the person's profile (contracts/photo-life.md,
/// Evidence): bounded text with counts, dates, places, activities and labels. No photo, no photo identifier,
/// no face, no coordinate and no text read from an image is in it. A place is a city, a country or a kind of place
/// (café, park), never a venue's name or position. The photos behind each item stay here, in
/// `photos`, with the hash of the item they stand behind.
struct PhotoLifeLocalEvidence: Codable, Equatable, Sendable {
    /// What is sent, without the epoch and the sequence (PhotoLifeModel adds them).
    var analysisVersion: String
    var coverage: PhotoLife.Coverage
    var items: [PhotoLifeEvidence.Item]
    /// `itemId → photos`: the photos behind each item of exactly this revision, newest first. Never sent.
    var photos: [String: [String]]
    /// SHA-256 of the canonical content: the same evidence is the same revision.
    var revision: String

    static let itemLimit = 200
    static let byteLimit = 60_000

    /// The photos behind an item, only for the version of the item a statement cites: a statement written for
    /// other photos never gets these.
    func photos(item: String, hash: String) -> [String]? {
        guard items.contains(where: { $0.id == item && $0.hash == hash }) else { return nil }
        return photos[item] ?? []
    }

    func hash(of item: String) -> String? { items.first { $0.id == item }?.hash }
}

enum PhotoLifeEvidenceBuilder {
    struct Scope: Equatable, Sendable {
        var allPhotos: Bool
        /// Only the photos the person chose: the coverage says `chosen`.
        var chosen = false
        var people: Bool
        /// The index names the kinds of place of its visits from POIs (contracts/photo-intelligence.md, Places).
        var places: Bool = true
        var limitedAccess: Bool
        /// The index holds every photo its choices take.
        var complete: Bool
        /// Photos the choices take, when the run knows it.
        var total: Int?
    }

    /// How many items of each kind are sent at most, in the order they are kept when the whole is too large.
    private static let quotas: [(LifeGroup.Kind, Int)] = [
        (.interest, 30), (.city, 25), (.country, 20), (.trip, 25), (.food, 1), (.cuisine, 12), (.label, 30), (.place, 10),
        (.year, 10), (.daypart, 4), (.weekpart, 2), (.people, 1), (.media, 5), (.saved, 8),
    ]

    static func build(_ summary: LifeSummary, scope: Scope) -> PhotoLifeLocalEvidence {
        var items: [PhotoLifeEvidence.Item] = []
        var photos: [String: [String]] = [:]
        func add(id: String, kind: String, title: String, text: String, count: Int, fingerprint: String, samples: [String]) {
            guard !PhotoLifeSensitive.matches(title), !PhotoLifeSensitive.matches(text), id.count <= 96 else { return }
            let title = String(title.prefix(80)), text = String(text.prefix(240))
            items.append(.init(id: id, kind: kind, title: title, text: text, photos: count, hash: hash([id, kind, title, text, String(count), fingerprint])))
            photos[id] = samples
        }
        // Home first: where most everyday photos are taken, as the index placed it.
        if let home = summary.home, let city = summary.groups.first(where: { $0.kind == .city && $0.facts["city"] == home.city && $0.facts["countryCode"] == home.countryCode }) {
            let name = home.countryCode.isEmpty ? home.city : "\(home.city), \(home.countryCode)"
            add(id: "home", kind: "place", title: "Home", text: "Home: most everyday photos are taken in \(name)", count: city.photoCount, fingerprint: city.membersFingerprint, samples: city.sampleAssetIDs)
        }
        let moments = max(1, summary.library.indexed - summary.library.screenshots)
        for (kind, quota) in quotas {
            for group in summary.groups.filter({ $0.kind == kind }).prefix(quota) {
                // Faces are counted only when the person turned grouping on.
                if kind == .people, !scope.people { continue }
                add(id: group.id, kind: wireKind(kind), title: group.title, text: text(group, moments: moments), count: group.photoCount, fingerprint: group.membersFingerprint, samples: group.sampleAssetIDs)
            }
        }
        items = Array(items.prefix(PhotoLifeLocalEvidence.itemLimit))
        let coverage = PhotoLife.Coverage(indexed: summary.library.indexed, total: scope.total.map { max($0, summary.library.indexed) }, photos: summary.library.photos, videos: summary.library.videos,
            screenshots: summary.library.screenshots, oldest: summary.library.firstDay, newest: summary.library.lastDay, scope: scope.chosen ? "chosen" : scope.allPhotos ? "all" : "recent",
            access: scope.limitedAccess ? "limited" : "full", people: scope.people, places: scope.places, complete: scope.complete)
        // The whole stays under the server's size limit: the last items go first.
        while items.count > 1, PhotoLifeEvidence.canonical(analysisVersion: summary.analysisVersion, coverage: coverage, items: items).count > PhotoLifeLocalEvidence.byteLimit { items.removeLast() }
        let kept = Set(items.map(\.id))
        let canonical = PhotoLifeEvidence.canonical(analysisVersion: summary.analysisVersion, coverage: coverage, items: items)
        return PhotoLifeLocalEvidence(analysisVersion: summary.analysisVersion, coverage: coverage, items: items, photos: photos.filter { kept.contains($0.key) },
                                      revision: SHA256.hash(data: canonical).map { String(format: "%02x", $0) }.joined())
    }

    /// The first 16 hex characters of SHA-256 over the item's own words and the fingerprint of the photos behind it.
    static func hash(_ parts: [String]) -> String {
        SHA256.hash(data: Data(parts.joined(separator: "\u{1f}").utf8)).prefix(8).map { String(format: "%02x", $0) }.joined()
    }

    static func wireKind(_ kind: LifeGroup.Kind) -> String {
        switch kind {
        case .interest: "interest"
        case .country, .city, .place: "place"
        case .trip: "trip"
        case .label: "label"
        case .food, .cuisine: "food"
        case .year, .daypart, .weekpart: "time"
        case .people: "people"
        case .media, .saved: "media"
        }
    }

    private static func span(_ group: LifeGroup) -> String {
        guard let first = group.firstDay, let last = group.lastDay else { return "" }
        return first == last ? ", on \(first)" : ", \(first) to \(last)"
    }
    private static func counted(_ n: Int, _ one: String, _ many: String) -> String { "\(n) \(n == 1 ? one : many)" }
    private static func volume(_ group: LifeGroup) -> String { "\(counted(group.photoCount, "photo", "photos")) on \(counted(group.dayCount, "day", "days"))" }

    /// One line a person can read and the agent can cite. Counts and dates are the group's own.
    static func text(_ group: LifeGroup, moments: Int) -> String {
        switch group.kind {
        case .interest:
            let days = Int(group.facts["days"] ?? "") ?? group.dayCount, recent = Int(group.facts["daysLastYear"] ?? "") ?? 0
            let status = ["active": "active now", "emerging": "new and growing", "lapsed": "not seen in the last year", "moment": "seen on one day", "typical": "about as often as most people"][group.facts["status"] ?? ""] ?? ""
            let path = group.facts["path"].flatMap { $0.contains(">") ? " (\($0))" : nil } ?? ""
            return "\(group.title)\(path): \(counted(days, "day", "days")) with photos, \(recent) in the last year\(span(group))\(status.isEmpty ? "" : ", \(status)")"
        case .country, .city: return "\(group.title): \(volume(group))\(span(group))"
        case .trip: return "Trip away from home to \(group.title): \(volume(group))\(span(group))"
        case .label: return "\(group.title): \(volume(group))\(span(group))"
        case .food: return "Food: \(volume(group))"
        case .cuisine: return "\(group.title) food: \(volume(group))\(span(group))"
        case .place: return "\(group.title) (a kind of place): \(volume(group))"
        case .year: return "\(group.title): \(volume(group))"
        case .daypart, .weekpart: return "\(group.title): \(counted(group.photoCount, "photo", "photos")), \(Int((Double(group.photoCount) / Double(moments) * 100).rounded()))% of all, on \(counted(group.dayCount, "day", "days"))"
        case .people:
            let groups = Int(group.facts["groups"] ?? "") ?? 0, company = Int(group.facts["photosWithTwoOrMore"] ?? "") ?? 0
            return "People: \(counted(group.photoCount, "photo shows", "photos show")) faces, \(company) with two or more; \(counted(groups, "person appears", "people appear")) in more than one photo"
        case .media: return "\(group.title): \(group.photoCount)"
        case .saved: return "Saved screenshots about \(group.title.lowercased()): \(group.photoCount)"
        }
    }
}

/// The one visibility rule on the iPhone (contracts/photo-life.md, Incremental rules): a statement stands only
/// while every item it cites of this iPhone's source is, in the evidence this iPhone holds now, the version the
/// statement cites. Without evidence here (the profile is off, or was withdrawn and the server does not know yet)
/// nothing that rests on this iPhone stands. Items of other devices are judged by the server alone.
enum PhotoLifeRules {
    static func stands(_ statement: PhotoLife.Statement, sourceID: String?, local: PhotoLifeLocalEvidence?) -> Bool {
        guard let sourceID else { return true }
        return statement.evidence.allSatisfy { ref in ref.source != sourceID || (local != nil && local?.hash(of: ref.item) == ref.hash) }
    }

    /// The photos a statement may open here: those behind the cited versions of this iPhone's items, in the
    /// order cited, without repeats. Nothing for another device's items.
    static func photos(for statement: PhotoLife.Statement, sourceID: String?, local: PhotoLifeLocalEvidence?) -> [String] {
        guard let sourceID, let local else { return [] }
        var seen = Set<String>()
        return statement.evidence.filter { $0.source == sourceID }.flatMap { local.photos(item: $0.item, hash: $0.hash) ?? [] }.filter { seen.insert($0).inserted }
    }

    /// During a long run evidence goes out when the run ends and each time the indexed count has doubled.
    static func uploadDue(indexed: Int, lastUploaded: Int?, running: Bool) -> Bool {
        guard let lastUploaded else { return indexed > 0 }
        return running ? indexed >= max(1, lastUploaded) * 2 : indexed != lastUploaded
    }

    /// One photo link of an answer as the server grounded it (contracts/reply-parts.md, Photo links):
    /// `[label](ai.impo://photos/<deviceId>/<id>,<id>)`. `deviceID` is nil for a link the server could not ground
    /// (`ai.impo://photos/`), which opens nothing anywhere.
    struct PhotoLink: Equatable { var label: String; var deviceID: String?; var ids: [String] }

    static let photoLinkPrefix = "ai.impo://photos/"

    /// The device and the photo identifiers of a photo link's address, or nil when it is not one.
    static func photoLinkTarget(_ address: String) -> (deviceID: String?, ids: [String])? {
        guard address.hasPrefix(photoLinkPrefix) else { return nil }
        let rest = address.dropFirst(photoLinkPrefix.count)
        guard let slash = rest.firstIndex(of: "/"), UUID(uuidString: String(rest[..<slash])) != nil else { return (nil, []) }
        let ids = rest[rest.index(after: slash)...].split(separator: ",").compactMap { String($0).removingPercentEncoding?.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        return (String(rest[..<slash]).lowercased(), Array(ids.prefix(12)))
    }

    /// The photo links of an answer, in order.
    static func photoLinks(in answer: String) -> [PhotoLink] {
        var links: [PhotoLink] = []
        var rest = Substring(answer)
        while let open = rest.range(of: "](" + photoLinkPrefix) {
            let before = rest[..<open.lowerBound]
            guard let bracket = before.lastIndex(of: "["), let close = rest[open.upperBound...].firstIndex(of: ")") else { break }
            let target = photoLinkTarget(photoLinkPrefix + rest[open.upperBound..<close])
            links.append(PhotoLink(label: String(before[before.index(after: bracket)...]), deviceID: target?.deviceID, ids: target?.ids ?? []))
            rest = rest[rest.index(after: close)...]
        }
        return links
    }

    /// An answer as plain reading text: every photo link becomes its label.
    static func withoutPhotoLinks(_ answer: String) -> String {
        var out = "", rest = Substring(answer)
        while let open = rest.range(of: "](ai.impo://photos/") {
            let before = rest[..<open.lowerBound]
            guard let bracket = before.lastIndex(of: "["), let close = rest[open.upperBound...].firstIndex(of: ")") else { break }
            out += before[..<bracket] + before[before.index(after: bracket)...]
            rest = rest[rest.index(after: close)...]
        }
        return out + rest
    }
}
