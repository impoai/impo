import Foundation

public struct TodayLocation: Codable, Equatable, Sendable {
    public enum Source: String, Codable, Sendable { case device, manual }
    public let city: String
    public let country: String
    public let capturedAt: String
    public let source: Source?
    public init(city: String, country: String, capturedAt: String, source: Source? = nil) { self.city = city; self.country = country; self.capturedAt = capturedAt; self.source = source }
    var json: JSONValue {
        var fields: [String: JSONValue] = ["city": .string(city), "country": .string(country), "capturedAt": .string(capturedAt)]
        if let source { fields["source"] = .string(source.rawValue) }
        return .object(fields)
    }
}
/// Today settings. `enabled` turns the Scheduling check (every four hours by day) on or off; a missing value means on.
public struct TodaySettings: Codable, Equatable, Sendable {
    public var enabled: Bool
    public init(enabled: Bool = true) { self.enabled = enabled }
    enum CodingKeys: String, CodingKey { case enabled }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        enabled = try c.decodeIfPresent(Bool.self, forKey: .enabled) ?? true
    }
}
public struct TodaySettingsResponse: Codable, Sendable { public let settings: TodaySettings? }
public struct TodayPage: Codable, Sendable { public let briefs: [TodayBrief]; public let nextCursor: String? }
public struct TodayBrief: Codable, Equatable, Identifiable, Sendable {
    public let id: String
    public let localDate: String
    public let timeZone: String
    public let kind: String
    public let label: String
    /// Who posted it (contracts/brief.md, Origin): impo, rewind, trigger, profile, connection. Absent from older servers.
    public let origin: String?
    public let scheduledAt: String
    public let createdAt: String
    public let completedAt: String?
    public let status: String
    public var content: TodayContent?
    public let errorCode: String?
    public let inputCutoff: String?
    public let inputTruncated: Bool
    public let sources: [TodaySource]
}
/// A post is a flat list of cards, each about one thing; it has no headline or summary of its own.
public struct TodayContent: Codable, Equatable, Sendable {
    public var cards: [TodayCard]
}
public struct TodayCard: Codable, Equatable, Sendable {
    public var kind: String? = nil
    /// An app item to act on: the card has a checkbox (`completed`, `revision`).
    public var intent: String? = nil
    public var completed: Bool? = nil
    public var revision: Int? = nil
    /// A card the user starred; absent means not starred.
    public var starred: Bool? = nil
    public let id: String?
    public let type: String?
    public let expiresAt: String?
    public let action: TodayAction?
    public let style: String
    public let eyebrow: String
    public let title: String
    public let body: String
    public let bullets: [String]
    public let sourceIds: [String]
    public let links: [TodayLink]
    var mediaList: TodayMediaList? = nil
    /// The card's pictures (`cardVersion` 5, contracts/moments.md): up to nine images, empty when the
    /// server sent none. A malformed item is left out instead of failing the post.
    public var media: [TodayMedia] { mediaList?.items ?? [] }

    enum CodingKeys: String, CodingKey {
        case kind, intent, completed, revision, starred, id, type, expiresAt, action, style, eyebrow, title, body, bullets, sourceIds, links
        case mediaList = "media"
    }
}

/// One picture of a card: a delivered file (`GET /files/{fileId}`), downloaded with `InstantClient.downloadMedia`.
public struct TodayMedia: Codable, Equatable, Hashable, Sendable, Identifiable {
    public let fileId: String
    public let mediaType: String
    /// The accessibility label; it can be empty.
    public let alt: String
    /// The pixel size when the server knows it; the client keeps the picture's own aspect ratio either way.
    public let width: Double?
    public let height: Double?
    /// The file's size in bytes when the server sends it; a download must then match it exactly. Without it, any
    /// size up to 100 MB is taken, checked against the response's length.
    public let sizeBytes: Int?
    public var id: String { fileId }

    public init(fileId: String, mediaType: String, alt: String, width: Double? = nil, height: Double? = nil, sizeBytes: Int? = nil) {
        self.fileId = fileId; self.mediaType = mediaType; self.alt = alt
        self.width = width.flatMap { $0.isFinite && $0 > 0 ? $0 : nil }
        self.height = height.flatMap { $0.isFinite && $0 > 0 ? $0 : nil }
        self.sizeBytes = sizeBytes.flatMap { (1...104_857_600).contains($0) ? $0 : nil }
    }

    enum CodingKeys: String, CodingKey { case fileId, mediaType, alt, width, height, sizeBytes }

    /// Accepts an image with a file ID that is one path component; an invalid size is ignored.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let fileId = try c.decode(String.self, forKey: .fileId)
        let mediaType = try c.decode(String.self, forKey: .mediaType)
        guard fileId.range(of: "^[A-Za-z0-9_-]{1,256}$", options: .regularExpression) != nil,
              mediaType.lowercased().hasPrefix("image/") else {
            throw DecodingError.dataCorruptedError(forKey: .fileId, in: c, debugDescription: String(localized: "Not an image file", bundle: .module))
        }
        self.init(fileId: fileId, mediaType: mediaType, alt: (try? c.decodeIfPresent(String.self, forKey: .alt)) ?? "",
                  width: try? c.decodeIfPresent(Double.self, forKey: .width), height: try? c.decodeIfPresent(Double.self, forKey: .height),
                  sizeBytes: try? c.decodeIfPresent(Int.self, forKey: .sizeBytes))
    }

    /// Width over height when both are known.
    public var aspectRatio: Double? {
        guard let width, let height else { return nil }
        return width / height
    }

    /// The name of the downloaded copy, which the share sheet shows.
    public var fileName: String {
        let type = mediaType.split(separator: ";", omittingEmptySubsequences: false)[0].trimmingCharacters(in: .whitespaces).lowercased()
        let known = ["image/jpeg": "jpg", "image/jpg": "jpg", "image/png": "png", "image/webp": "webp", "image/gif": "gif",
                     "image/heic": "heic", "image/heif": "heif", "image/avif": "avif"]
        return String(localized: "Impo Moments.\(String(describing: known[type] ?? "png"))", bundle: .module)
    }
}

/// A card's `media` list, kept lenient: an item that is not a valid image, or a value that is not a list, is
/// dropped, and only the first nine unique images are kept.
struct TodayMediaList: Codable, Equatable, Sendable {
    var items: [TodayMedia]
    init(items: [TodayMedia]) { self.items = items }

    private struct Skipped: Decodable { init(from decoder: Decoder) throws {} }

    init(from decoder: Decoder) throws {
        var items: [TodayMedia] = []
        var seen = Set<String>()
        if var list = try? decoder.unkeyedContainer() {
            while !list.isAtEnd && items.count < 9 {
                if let item = try? list.decode(TodayMedia.self) {
                    if seen.insert(item.fileId).inserted { items.append(item) }
                } else if (try? list.decode(Skipped.self)) == nil { break }
            }
        }
        self.items = items
    }

    func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(items)
    }
}
public struct TodayItemState: Codable, Equatable, Sendable {
    public let id: String
    public let completed: Bool
    public let revision: Int
}
/// Briefs this device deleted and cards it hid ("Hide for a week", "Hide this suggestion"), kept so a list
/// answer read before the change landed cannot bring them back.
public struct TodayRemovals: Equatable, Sendable {
    public var briefs: Set<String> = []
    /// "briefId/cardId".
    public var cards: Set<String> = []
    public init() {}
    public mutating func removeCard(_ cardID: String, of briefID: String) { cards.insert(briefID + "/" + cardID) }
    public func hidesCard(_ cardID: String, of briefID: String) -> Bool { cards.contains(briefID + "/" + cardID) }
}

/// The client side of Today's list rules, kept free of UI so each rule is testable.
public enum TodayRules {
    /// A list answer applied over the briefs this device holds. Removed briefs and cards stay gone, and a
    /// card with a checkbox keeps the known state when the answer's revision is lower (it was read before this
    /// device's tick landed): a revision never goes back.
    public static func merge(_ fresh: [TodayBrief], known: [TodayBrief], removed: TodayRemovals) -> [TodayBrief] {
        let held = Dictionary(known.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        return fresh.compactMap { merge($0, known: held[$0.id], removed: removed) }
    }

    /// One brief answer applied over the held copy; nil when this device deleted it.
    public static func merge(_ fresh: TodayBrief, known: TodayBrief?, removed: TodayRemovals) -> TodayBrief? {
        guard !removed.briefs.contains(fresh.id) else { return nil }
        guard var content = fresh.content else { return fresh }
        var revisions: [String: TodayCard] = [:]
        for card in known?.content?.cards ?? [] { if let id = card.id, card.revision != nil { revisions[id] = card } }
        content.cards = content.cards.filter { card in card.id.map { !removed.hidesCard($0, of: fresh.id) } ?? true }.map { card in
            var card = card
            if let id = card.id, let held = revisions[id], let heldRevision = held.revision, heldRevision > card.revision ?? 0 {
                card.completed = held.completed; card.revision = heldRevision
            }
            return card
        }
        var merged = fresh
        merged.content = content
        return merged
    }
}
public struct FeedTaskSource: Codable, Equatable, Sendable {
    public let briefId: String
    public let cardId: String
    public init(briefId: String, cardId: String) { self.briefId = briefId; self.cardId = cardId }
}
public struct TodayAction: Codable, Equatable, Sendable {
    public let id: String
    public let kind: String
    public let target: String
    public let label: String
    public let prompt: String?
    public let feedSource: FeedTaskSource?
}
public struct TodayActionResponse: Codable, Sendable { public let action: TodayAction }
public struct TodayLink: Codable, Equatable, Sendable { public let title: String; public let url: String }
public struct TodaySource: Codable, Equatable, Identifiable, Sendable {
    public let id: String
    public let kind: String
    public let recordId: String
    public let title: String
    public let occurredAt: String
    public let version: String
    public let text: String?
}
