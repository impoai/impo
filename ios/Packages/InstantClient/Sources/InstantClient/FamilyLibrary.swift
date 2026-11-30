import Foundation

/// Which of a member's photos their iPhone shares with their Family (contracts/family-everyday.md, Shared photos):
/// none; only the photos they chose (fixed: it never follows the library); or how far back, as Photo Recap chooses it:
/// 3 months, 1 year or all, counted from when it was chosen, then every new photo.
public enum FamilyPhotoSharing: String, Codable, Equatable, Sendable, CaseIterable {
    case off, chosen, recent, year, all

    /// A range follows the library; chosen photos and off do not.
    public var followsLibrary: Bool { self == .recent || self == .year || self == .all }
}

/// A photo a member shares from their iPhone: a thumbnail and the facts Photos keeps for it.
public struct FamilyLibraryPhoto: Decodable, Equatable, Hashable, Identifiable, Sendable {
    public let id: String
    public let person: FamilyPerson
    public let takenAt: String?
    /// WGS-84, as Photos stores them; both or neither.
    public let latitude: Double?
    public let longitude: Double?
    public let place: String?
    public let thumbnail: FamilyImage

    public init(id: String, person: FamilyPerson, takenAt: String?, latitude: Double?, longitude: Double?, place: String?, thumbnail: FamilyImage) {
        self.id = id; self.person = person; self.takenAt = takenAt; self.latitude = latitude; self.longitude = longitude; self.place = place
        self.thumbnail = thumbnail
    }

    public var date: Date? { takenAt.flatMap(FamilyDates.parse) }
    public var located: Bool { latitude != nil && longitude != nil }
}

/// `[label](ai.impo://family/photos/<id>,<id>)` in a Family's reply (contracts/reply-parts.md, Family photo links):
/// the shared photos an answer rests on, at most 12, in the model's order.
public struct FamilyPhotosLink: Equatable, Hashable, Sendable {
    public static let limit = 12
    public let ids: [String]

    public init?(_ address: String) {
        guard let url = URLComponents(string: address), url.scheme?.lowercased() == "ai.impo", url.host?.lowercased() == "family",
              url.query == nil else { return nil }
        let path = url.path.split(separator: "/").map(String.init)
        guard path.count == 2, path[0] == "photos" else { return nil }
        var seen = Set<String>(), ids: [String] = []
        for part in path[1].split(separator: ",") {
            guard UUID(uuidString: String(part)) != nil else { return nil }
            let id = part.lowercased()
            if seen.insert(id).inserted { ids.append(id) }
        }
        guard !ids.isEmpty, ids.count <= Self.limit else { return nil }
        self.ids = ids
    }
}

/// A photo the phone shares: its row, sent after its thumbnail upload finished.
public struct FamilyLibraryUpload: Equatable, Sendable {
    public let id: String
    public let assetId: String
    public let thumbnailId: String
    public let thumbnailWidth: Int
    public let thumbnailHeight: Int
    public let takenAt: Date?
    public let latitude: Double?
    public let longitude: Double?
    public let place: String?

    public init(id: String = UUID().uuidString.lowercased(), assetId: String, thumbnailId: String, thumbnailWidth: Int, thumbnailHeight: Int,
                takenAt: Date?, latitude: Double?, longitude: Double?, place: String?) {
        self.id = id; self.assetId = assetId; self.thumbnailId = thumbnailId; self.thumbnailWidth = thumbnailWidth; self.thumbnailHeight = thumbnailHeight
        self.takenAt = takenAt; self.latitude = latitude; self.longitude = longitude; self.place = place
    }

    var json: JSONValue {
        var fields: [String: JSONValue] = ["id": .string(id), "assetId": .string(assetId), "thumbnailId": .string(thumbnailId),
                                           "thumbnailWidth": .number(Double(thumbnailWidth)), "thumbnailHeight": .number(Double(thumbnailHeight))]
        if let takenAt { fields["takenAt"] = .string(FamilyDates.string(takenAt)) }
        if let latitude, let longitude { fields["latitude"] = .number(latitude); fields["longitude"] = .number(longitude) }
        if let place, !place.isEmpty { fields["place"] = .string(String(place.prefix(200))) }
        return .object(fields)
    }
}

/// What the phone does to keep the Family's copy equal to the photos it shares (those taken since the server's
/// `from`): which shared assets to remove (gone, or outside) and which photos to add, newest first. Only the
/// identifiers and dates; reading photos is the app's.
public enum FamilyLibraryPlan {
    public struct Asset: Equatable, Sendable {
        public let id: String
        public let date: Date?
        public init(id: String, date: Date?) { self.id = id; self.date = date }
    }

    public static func plan(local: [Asset], shared: Set<String>) -> (remove: [String], add: [Asset]) {
        let here = Set(local.map(\.id))
        let remove = shared.subtracting(here).sorted()
        let add = local.filter { !shared.contains($0.id) }
            .sorted { ($0.date ?? .distantPast, $0.id) > ($1.date ?? .distantPast, $1.id) }
        return (remove, add)
    }
}

/// What a picker's Done changes for chosen photos: the photos newly picked go into the upload queue, shared ones no
/// longer picked are removed, and queued ones no longer picked leave the queue. Only identifiers; this iPhone's library.
public enum FamilyChosenPhotos {
    public struct Change: Equatable, Sendable {
        /// The queue after Done, in the order picked: picked photos not shared yet.
        public let queue: [String]
        /// Shared photos of this library that are no longer picked.
        public let remove: [String]
    }

    public static func apply(picked: [String], shared: Set<String>, queued: [String]) -> Change {
        var seen = Set<String>(), queue: [String] = []
        for id in queued + picked where !shared.contains(id) && picked.contains(id) && seen.insert(id).inserted { queue.append(id) }
        let kept = Set(picked)
        return Change(queue: queue, remove: shared.subtracting(kept).sorted())
    }

    /// The queue's photos still to upload, in order, and those to drop because they are shared already.
    public static func pending(queued: [String], shared: Set<String>) -> (upload: [String], done: [String]) {
        (queued.filter { !shared.contains($0) }, queued.filter { shared.contains($0) })
    }
}

public extension InstantClient {
    /// Sets the person's photo sharing (`PUT /family/library/sharing`); off deletes what they shared.
    @discardableResult
    func setFamilyPhotoSharing(_ range: FamilyPhotoSharing) async throws -> FamilyPhotoSharing {
        struct Response: Decodable { let range: FamilyPhotoSharing }
        let response: Response = try await send("PUT", ["family", "library", "sharing"], body: .object(["range": .string(range.rawValue)]))
        return response.range
    }

    /// What this person shared from this iPhone's `library` (`GET /family/library/mine`): their setting, the first
    /// moment a range shares (nil: every photo, or chosen ones) and the asset ids.
    func myFamilyLibrary(library: String) async throws -> (range: FamilyPhotoSharing, from: Date?, assetIds: Set<String>) {
        struct Asset: Decodable { let assetId: String }
        struct Response: Decodable { let range: FamilyPhotoSharing; let from: String?; let assets: [Asset] }
        let response: Response = try await send("GET", ["family", "library", "mine"], query: [URLQueryItem(name: "library", value: library)])
        return (response.range, response.from.flatMap(FamilyDates.parse), Set(response.assets.map(\.assetId)))
    }

    /// Adds up to 50 photos from this iPhone's `library` (`POST /family/library`); answers how many were new.
    /// 409 `photos_not_shared` while off.
    @discardableResult
    func addFamilyLibraryPhotos(_ photos: [FamilyLibraryUpload], library: String) async throws -> Int {
        struct Response: Decodable { let stored: Int }
        let response: Response = try await send("POST", ["family", "library"], body: .object(["library": .string(library), "photos": .array(photos.map(\.json))]))
        return response.stored
    }

    /// Removes up to 200 of this library's shared photos by asset id (`POST /family/library/remove`).
    @discardableResult
    func removeFamilyLibraryPhotos(_ assetIds: [String], library: String) async throws -> Int {
        struct Response: Decodable { let removed: Int }
        let response: Response = try await send("POST", ["family", "library", "remove"],
                                                body: .object(["library": .string(library), "assetIds": .array(assetIds.map(JSONValue.string))]))
        return response.removed
    }

    /// Removes one of the person's own shared photos by its id, from any of their iPhones (`DELETE /family/library/{id}`);
    /// 409 `photos_not_chosen` unless they share chosen photos.
    func removeFamilyLibraryPhoto(_ id: String) async throws {
        struct Response: Decodable { let removed: Int }
        let _: Response = try await send("DELETE", ["family", "library", id])
    }

    /// Every active member's shared photos, newest first, at most 500 (`GET /family/library`); `truncated` says there
    /// are more.
    func familyLibrary() async throws -> (photos: [FamilyLibraryPhoto], truncated: Bool) {
        struct Response: Decodable { let photos: [FamilyLibraryPhoto]; let truncated: Bool }
        let response: Response = try await send("GET", ["family", "library"])
        return (response.photos, response.truncated)
    }

    /// Shared photos by id, those that still exist, newest first (`GET /family/library?ids=`).
    func familyLibrary(ids: [String]) async throws -> [FamilyLibraryPhoto] {
        struct Response: Decodable { let photos: [FamilyLibraryPhoto] }
        let response: Response = try await send("GET", ["family", "library"], query: [URLQueryItem(name: "ids", value: ids.joined(separator: ","))])
        return response.photos
    }
}

public extension SyncResource {
    static let familyLibrary = "familyLibrary"
}
