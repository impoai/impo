import Foundation

// Family everyday (contracts/family-everyday.md): albums, photos, loves, comments, plans and invite codes.
// These routes act on the Family `Impo-Owner` names, or without it on the person's first Family (a super admin may
// be in several); photo bytes and uploads use a client scoped to the Family (`owner(familyId)`).

/// Who made an item: a member (with `self` for the reader's own) or a deleted account.
public struct FamilyAuthor: Decodable, Equatable, Hashable, Sendable {
    public let userId: String?
    public let name: String
    public let imageUrl: String?
    public let isSelf: Bool

    public init(userId: String?, name: String, imageUrl: String? = nil, isSelf: Bool = false) {
        self.userId = userId; self.name = name; self.imageUrl = imageUrl; self.isSelf = isSelf
    }
    private enum CodingKeys: String, CodingKey { case kind, userId, name, imageUrl, isSelf = "self" }
    public init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let kind = (try? c.decodeIfPresent(String.self, forKey: .kind)) ?? "member"
        userId = try? c.decodeIfPresent(String.self, forKey: .userId)
        let name = (try? c.decodeIfPresent(String.self, forKey: .name))?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        self.name = name.isEmpty ? (kind == "member" ? FamilyText.impoUser : FamilyText.formerMember) : name
        imageUrl = (try? c.decodeIfPresent(String.self, forKey: .imageUrl)).flatMap { $0?.isEmpty == false ? $0 : nil }
        isSelf = (try? c.decodeIfPresent(Bool.self, forKey: .isSelf)) ?? false
    }
}

public struct FamilyImage: Decodable, Equatable, Hashable, Sendable {
    /// `upload_<attachmentId>`, read with `GET /files/{fileId}` and `Impo-Owner: <familyId>`.
    public let fileId: String
    public let width: Int
    public let height: Int
    public let mediaType: String
    public init(fileId: String, width: Int, height: Int, mediaType: String = "image/jpeg") {
        self.fileId = fileId; self.width = width; self.height = height; self.mediaType = mediaType
    }
}

public struct FamilyPhoto: Decodable, Equatable, Hashable, Identifiable, Sendable {
    public let id: String
    public let albumId: String
    public let author: FamilyAuthor
    public let image: FamilyImage
    public let thumbnail: FamilyImage
    public let takenAt: String?
    public let createdAt: String
    public let loves: Int
    public let lovedBy: [FamilyPerson]
    public let comments: Int

    public init(id: String, albumId: String, author: FamilyAuthor, image: FamilyImage, thumbnail: FamilyImage, takenAt: String? = nil, createdAt: String = "",
                loves: Int = 0, lovedBy: [FamilyPerson] = [], comments: Int = 0) {
        self.id = id; self.albumId = albumId; self.author = author; self.image = image; self.thumbnail = thumbnail; self.takenAt = takenAt
        self.createdAt = createdAt; self.loves = loves; self.lovedBy = lovedBy; self.comments = comments
    }
    /// The reader loves this photo.
    public var lovedBySelf: Bool { lovedBy.contains(where: \.isSelf) }
}

public struct FamilyAlbum: Decodable, Equatable, Hashable, Identifiable, Sendable {
    public let id: String
    public let title: String
    public let note: String?
    public let author: FamilyAuthor
    public let createdAt: String
    public let updatedAt: String
    public let photoCount: Int
    public let cover: FamilyPhoto?
    public let previews: [FamilyPhoto]
    public let loves: Int
    public let comments: Int
    public let lovedBySelf: Int
    public let commentedBySelf: Int

    public init(id: String, title: String, note: String? = nil, author: FamilyAuthor, createdAt: String = "", updatedAt: String = "", photoCount: Int = 0,
                cover: FamilyPhoto? = nil, previews: [FamilyPhoto] = [], loves: Int = 0, comments: Int = 0, lovedBySelf: Int = 0, commentedBySelf: Int = 0) {
        self.id = id; self.title = title; self.note = note; self.author = author; self.createdAt = createdAt; self.updatedAt = updatedAt
        self.photoCount = photoCount; self.cover = cover; self.previews = previews; self.loves = loves; self.comments = comments
        self.lovedBySelf = lovedBySelf; self.commentedBySelf = commentedBySelf
    }
}

public struct FamilyComment: Decodable, Equatable, Hashable, Identifiable, Sendable {
    public let id: String
    public let photoId: String
    public let author: FamilyAuthor
    public let text: String
    public let createdAt: String
    public init(id: String, photoId: String, author: FamilyAuthor, text: String, createdAt: String = "") {
        self.id = id; self.photoId = photoId; self.author = author; self.text = text; self.createdAt = createdAt
    }
}

public enum FamilyPlanAnswer: String, Codable, Sendable { case going, notGoing = "not_going" }

public struct FamilyPlan: Decodable, Equatable, Hashable, Identifiable, Sendable {
    public struct Answer: Decodable, Equatable, Hashable, Sendable {
        public let person: FamilyPerson
        public let answer: FamilyPlanAnswer
        public let at: String
    }
    public let id: String
    public let title: String
    public let startsAt: String
    public let allDay: Bool
    public let timeZone: String
    public let place: String?
    public let note: String?
    public let author: FamilyAuthor
    public let createdAt: String
    public let updatedAt: String
    public let answers: [Answer]
    public let selfAnswer: FamilyPlanAnswer?

    public var going: [FamilyPerson] { answers.filter { $0.answer == .going }.map(\.person) }
    public var startDate: Date? { FamilyDates.parse(startsAt) }
}

/// What a valid code shows before anyone signs in (`POST /family/codes/check`).
public struct CodeInvite: Decodable, Equatable, Sendable {
    public struct Group: Decodable, Equatable, Sendable {
        public struct Person: Decodable, Equatable, Sendable { public let name: String; public let imageUrl: String? }
        public let name: String
        public let people: [Person]
    }
    public let family: Group
    public let from: FamilyPerson
    public let expiresAt: String
}

/// A new invite's code, shown once (`POST /family/members`, `POST /family/members/{id}/code`).
public struct InviteCode: Decodable, Equatable, Sendable {
    public let value: String
    public let expiresAt: String
    public init(value: String, expiresAt: String) { self.value = value; self.expiresAt = expiresAt }
}

/// One photo the client shares: its uploads and sizes (`PhotoInput`).
public struct FamilyPhotoInput: Equatable, Hashable, Sendable {
    public let id: String
    public let imageId: String
    public let thumbnailId: String
    public let width: Int
    public let height: Int
    public let thumbnailWidth: Int
    public let thumbnailHeight: Int
    public let takenAt: Date?

    public init(id: String, imageId: String, thumbnailId: String, width: Int, height: Int, thumbnailWidth: Int, thumbnailHeight: Int, takenAt: Date?) {
        self.id = id; self.imageId = imageId; self.thumbnailId = thumbnailId; self.width = width; self.height = height
        self.thumbnailWidth = thumbnailWidth; self.thumbnailHeight = thumbnailHeight; self.takenAt = takenAt
    }
    var json: JSONValue {
        var fields: [String: JSONValue] = ["id": .string(id), "imageId": .string(imageId), "thumbnailId": .string(thumbnailId),
            "width": .number(Double(width)), "height": .number(Double(height)), "thumbnailWidth": .number(Double(thumbnailWidth)), "thumbnailHeight": .number(Double(thumbnailHeight))]
        if let takenAt { fields["takenAt"] = .string(FamilyDates.string(takenAt)) }
        return .object(fields)
    }
}

public struct FamilyPlanInput: Equatable, Sendable {
    public let id: String
    public var title: String
    public var startsAt: Date
    public var allDay: Bool
    public var timeZone: String
    public var place: String?
    public var note: String?
    public init(id: String = UUID().uuidString.lowercased(), title: String, startsAt: Date, allDay: Bool = false, timeZone: String = TimeZone.current.identifier, place: String? = nil, note: String? = nil) {
        self.id = id; self.title = title; self.startsAt = startsAt; self.allDay = allDay; self.timeZone = timeZone; self.place = place; self.note = note
    }
    var json: JSONValue {
        var fields: [String: JSONValue] = ["id": .string(id), "title": .string(title), "startsAt": .string(FamilyDates.string(startsAt)), "allDay": .bool(allDay), "timeZone": .string(timeZone)]
        if let place, !place.isEmpty { fields["place"] = .string(place) }
        if let note, !note.isEmpty { fields["note"] = .string(note) }
        return .object(fields)
    }
}

public enum FamilyDates {
    public static func parse(_ value: String) -> Date? {
        let fractional = ISO8601DateFormatter(); fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return fractional.date(from: value) ?? ISO8601DateFormatter().date(from: value)
    }
    public static func string(_ date: Date) -> String {
        let formatter = ISO8601DateFormatter(); formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter.string(from: date)
    }
}

public extension InstantClient {

    func familyAlbums() async throws -> [FamilyAlbum] {
        struct Response: Decodable { let albums: [FamilyAlbum] }
        let response: Response = try await send("GET", ["family", "albums"])
        return response.albums
    }
    func familyAlbum(_ id: String) async throws -> (album: FamilyAlbum, photos: [FamilyPhoto]) {
        struct Response: Decodable { let album: FamilyAlbum; let photos: [FamilyPhoto] }
        let response: Response = try await send("GET", ["family", "albums", id])
        return (response.album, response.photos)
    }
    /// Shares uploaded photos as a new album. The same id and photos again is the retry of a lost answer.
    func createFamilyAlbum(id: String, title: String, note: String?, photos: [FamilyPhotoInput]) async throws -> FamilyAlbum {
        struct Response: Decodable { let album: FamilyAlbum }
        var body: [String: JSONValue] = ["id": .string(id), "title": .string(title), "photos": .array(photos.map(\.json))]
        if let note, !note.isEmpty { body["note"] = .string(note) }
        let response: Response = try await send("POST", ["family", "albums"], body: .object(body))
        return response.album
    }
    func addFamilyPhotos(albumId: String, photos: [FamilyPhotoInput]) async throws -> (album: FamilyAlbum, photos: [FamilyPhoto]) {
        struct Response: Decodable { let album: FamilyAlbum; let photos: [FamilyPhoto] }
        let response: Response = try await send("POST", ["family", "albums", albumId, "photos"], body: .object(["photos": .array(photos.map(\.json))]))
        return (response.album, response.photos)
    }
    func editFamilyAlbum(_ id: String, title: String? = nil, note: String?? = nil) async throws -> FamilyAlbum {
        struct Response: Decodable { let album: FamilyAlbum }
        var body: [String: JSONValue] = [:]
        if let title { body["title"] = .string(title) }
        if let note { body["note"] = note.map(JSONValue.string) ?? .null }
        let response: Response = try await send("PATCH", ["family", "albums", id], body: .object(body))
        return response.album
    }
    func deleteFamilyAlbum(_ id: String) async throws {
        struct Status: Decodable { let status: String }
        let _: Status = try await send("DELETE", ["family", "albums", id])
    }
    /// Deletes one photo; nil when it was the album's last, which deletes the album too.
    func deleteFamilyPhoto(_ id: String) async throws -> FamilyAlbum? {
        struct Response: Decodable { let album: FamilyAlbum? }
        let response: Response = try await send("DELETE", ["family", "photos", id])
        return response.album
    }
    func setFamilyPhotoLove(_ id: String, loved: Bool) async throws -> FamilyPhoto {
        struct Response: Decodable { let photo: FamilyPhoto }
        let response: Response = loved ? try await send("PUT", ["family", "photos", id, "love"], body: .object([:])) : try await send("DELETE", ["family", "photos", id, "love"])
        return response.photo
    }
    func familyComments(photoId: String) async throws -> [FamilyComment] {
        struct Response: Decodable { let comments: [FamilyComment] }
        let response: Response = try await send("GET", ["family", "photos", photoId, "comments"])
        return response.comments
    }
    /// The same id and text again is the retry of a lost answer.
    func postFamilyComment(photoId: String, id: String, text: String) async throws -> FamilyComment {
        struct Response: Decodable { let comment: FamilyComment }
        let response: Response = try await send("POST", ["family", "photos", photoId, "comments"], body: .object(["id": .string(id), "text": .string(text)]))
        return response.comment
    }
    func deleteFamilyComment(_ id: String) async throws {
        struct Status: Decodable { let status: String }
        let _: Status = try await send("DELETE", ["family", "comments", id])
    }


    func familyPlans() async throws -> [FamilyPlan] {
        struct Response: Decodable { let plans: [FamilyPlan] }
        let response: Response = try await send("GET", ["family", "plans"])
        return response.plans
    }
    func createFamilyPlan(_ plan: FamilyPlanInput) async throws -> FamilyPlan {
        struct Response: Decodable { let plan: FamilyPlan }
        let response: Response = try await send("POST", ["family", "plans"], body: plan.json)
        return response.plan
    }
    func deleteFamilyPlan(_ id: String) async throws {
        struct Status: Decodable { let status: String }
        let _: Status = try await send("DELETE", ["family", "plans", id])
    }
    /// The reader's answer; nil clears it.
    func answerFamilyPlan(_ id: String, answer: FamilyPlanAnswer?) async throws -> FamilyPlan {
        struct Response: Decodable { let plan: FamilyPlan }
        let response: Response = if let answer { try await send("PUT", ["family", "plans", id, "answer"], body: .object(["answer": .string(answer.rawValue)])) }
            else { try await send("DELETE", ["family", "plans", id, "answer"]) }
        return response.plan
    }

    /// The bytes of a Family photo or thumbnail (`upload_<id>`); this client must be scoped to the Family.
    func familyFile(_ fileId: String) async throws -> Data {
        var request = try await makeRequest("GET", ["files", fileId])
        request.timeoutInterval = 60
        request.setValue(nil, forHTTPHeaderField: "Content-Type")
        let (data, response) = try await authorizedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
        guard (200..<300).contains(http.statusCode) else { throw decodeError(data: data, statusCode: http.statusCode) }
        return data
    }


    /// Makes an invite that is only a code: whoever enters it, signed in any way, joins. The code is answered once.
    func createFamilyInvite() async throws -> (member: FamilyMember, code: InviteCode?) {
        struct Response: Decodable { let member: FamilyMember; let code: InviteCode? }
        let response: Response = try await send("POST", ["family", "members"], body: .object([:]))
        return (response.member, response.code)
    }
    /// A new code for a pending invite; the old one stops working.
    func newInviteCode(memberId: String) async throws -> InviteCode {
        struct Response: Decodable { let code: InviteCode }
        let response: Response = try await send("POST", ["family", "members", memberId, "code"], body: .object([:]))
        return response.code
    }
    /// Joins with a code as the signed-in account. A retry after a lost answer returns the same Family.
    func redeemInviteCode(_ code: String) async throws -> Family {
        let response: FamilyEverydayResponse = try await send("POST", ["family", "codes", "redeem"], body: .object(["code": .string(code)]))
        return response.family
    }

    /// Checks a code before anyone signs in: no account and no token are sent.
    static func checkInviteCode(_ code: String, baseURL: URL, session: URLSession = .shared) async throws -> CodeInvite {
        var request = URLRequest(url: baseURL.appendingPathComponent("api/v1/family/codes/check"))
        request.httpMethod = "POST"
        request.timeoutInterval = 15
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(JSONValue.object(["code": .string(code)]))
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
        guard http.statusCode == 200 else {
            struct Envelope: Decodable { struct Detail: Decodable { let code: String; let message: String; let retryable: Bool? }; let error: Detail; let requestId: String? }
            guard let body = try? JSONDecoder().decode(Envelope.self, from: data) else { throw InstantClientError.unexpectedHTTPStatus(http.statusCode) }
            throw InstantAPIError(statusCode: http.statusCode, code: body.error.code, message: body.error.message, retryable: body.error.retryable ?? false, requestId: body.requestId)
        }
        struct Response: Decodable { let invite: CodeInvite }
        return try JSONDecoder().decode(Response.self, from: data).invite
    }
}

private struct FamilyEverydayResponse: Decodable { let family: Family }

/// Rules the screens share (contracts/family-everyday.md).
public enum FamilyEverydayRules {
    public static let alphabet = Set("ABCDEFGHJKMNPQRSTUVWXYZ23456789")
    public static let titleLimit = 80
    public static let noteLimit = 500
    public static let commentLimit = 1000
    public static let placeLimit = 120
    public static let photosPerShare = 50

    /// The code a person typed or pasted, as `XXXX-XXXX`; nil until it is 8 letters of the alphabet.
    public static func normalizedCode(_ raw: String) -> String? {
        let code = raw.uppercased().filter { !$0.isWhitespace && $0 != "-" }
        guard code.count == 8, code.allSatisfy(alphabet.contains) else { return nil }
        return String(code.prefix(4)) + "-" + String(code.suffix(4))
    }
    /// What the field shows while typing: up to 8 letters, the dash after the fourth.
    public static func codeFieldText(_ raw: String) -> String {
        let letters = raw.uppercased().filter { alphabet.contains($0) }.prefix(8)
        return letters.count > 4 ? String(letters.prefix(4)) + "-" + String(letters.dropFirst(4)) : String(letters)
    }
    /// The invite link for a code (contracts/family-everyday.md, Invite links). On an iPhone with Impo it opens the
    /// join screen; anywhere else impo.ai shows the code and how to join.
    public static func inviteLink(_ code: String) -> String { "https://impo.ai/join/\(normalizedCode(code) ?? code)" }
    /// The code in an invite link: `https://impo.ai/join/ABCD-EF23`, or the page's `ai.impo://join?code=ABCD-EF23`.
    public static func inviteCode(in url: URL) -> String? {
        let scheme = url.scheme?.lowercased(), host = url.host?.lowercased()
        if scheme == "ai.impo", host == "join" {
            return URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "code" }?.value.flatMap(normalizedCode)
        }
        guard scheme == "https", host == "impo.ai" || host == "www.impo.ai" else { return nil }
        let parts = url.path.split(separator: "/")
        guard parts.count == 2, parts[0] == "join" else { return nil }
        return normalizedCode(String(parts[1]))
    }
    /// The invite in text copied from another app: an invite link, or "Impo" next to a code written `XXXX-XXXX` in
    /// capitals. Ordinary words (BACKPACK) are never taken for a code, so a copy that is not an invite opens nothing.
    public static func copiedInvite(_ text: String) -> String? {
        if let range = text.range(of: #"https://(www\.)?impo\.ai/join/[A-Za-z0-9-]+"#, options: [.regularExpression, .caseInsensitive]),
           let url = URL(string: String(text[range])), let code = inviteCode(in: url) { return code }
        guard text.range(of: "impo", options: .caseInsensitive) != nil,
              let range = text.range(of: #"\b[A-HJKMNP-Z2-9]{4}-[A-HJKMNP-Z2-9]{4}\b"#, options: .regularExpression) else { return nil }
        return normalizedCode(String(text[range]))
    }
    /// The first code-shaped run of letters in pasted text (an email or message), if any.
    public static func codeIn(_ text: String) -> String? {
        let pattern = #"(?i)\b([A-HJ-KM-NP-Z2-9]{4})[\s-]?([A-HJ-KM-NP-Z2-9]{4})\b"#
        guard let match = text.range(of: pattern, options: .regularExpression) else { return nil }
        return normalizedCode(String(text[match]))
    }
    public static func validTitle(_ raw: String) -> String? {
        let title = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        return title.isEmpty || title.count > titleLimit || title.contains("\u{0}") ? nil : title
    }
    /// A person's own tools show once they set up Personal or used it; joining a Family never counts.
    public static func showsOwnTools(onboarded: Bool) -> Bool { onboarded }

    /// The person-facing message for a code or album error.
    public static func message(for error: any Error) -> String {
        guard let error = error as? InstantAPIError else { return FamilyText.message(for: error) }
        switch error.code {
        case "invalid_code": return "That isn't an invite code. It has 8 letters and numbers, like ABCD-EF23."
        case "code_not_found": return "That code doesn't match an invite. Check it against your invite."
        case "code_expired": return "This code has expired. Ask the person who invited you for a new one."
        case "code_used": return "This code was already used. Ask the person who invited you for a new one."
        case "already_in_this_family": return "You're already in this group."
        case "rate_limited": return "Too many tries. Wait a few minutes, then try again."
        case "invalid_photo": return "A photo couldn't be shared. Try choosing it again."
        case "id_conflict": return "This was changed somewhere else. Pull to refresh and try again."
        case "album_full": return "An album holds up to 500 photos. Start a new album."
        case "author_only": return "Only the person who added this can change it."
        case "ai_consent_required": return "Allow AI processing in Settings to add to your group."
        default: return FamilyText.message(for: error)
        }
    }
}

public extension SyncResource {
    static let familyAlbums = "familyAlbums"
    static let familyPlans = "familyPlans"
}


/// What a share publishes, fixed when publishing starts: a retry sends exactly this again, so the server's
/// idempotency (the same album id, title, note and photo ids) makes it count once (contracts/family-everyday.md).
public struct FamilySharePayload: Equatable, Sendable {
    public enum Target: Equatable, Sendable {
        case newAlbum(id: String, title: String, note: String?)
        case album(id: String)
    }
    public let target: Target
    public let photos: [FamilyPhotoInput]
    public init(target: Target, photos: [FamilyPhotoInput]) { self.target = target; self.photos = photos }
    public var albumID: String { switch target { case .newAlbum(let id, _, _), .album(let id): id } }
}

/// What one publish attempt or one check learned.
public enum FamilyShareOutcome: Equatable, Sendable {
    /// The photos are in the Family. `photos` is the album's full list when the answer carried it.
    case shared(FamilyAlbum, photos: [FamilyPhoto]?)
    /// The server answered this attempt without publishing it. It says nothing about an earlier attempt
    /// that went unanswered.
    case refused(InstantAPIError)
    /// No answer, a timeout, a server error, or a check that didn't find every photo (an earlier publish may
    /// still commit after the check).
    case unknown
}

/// What is known about one share's publish across all its attempts (contracts/family-everyday.md, Sharing).
/// Only a refusal of the very first attempt proves nothing was shared. Once any attempt went unanswered,
/// the share stays unconfirmed until an attempt or a check shows every photo: a later refusal or a check
/// that finds nothing never proves the unanswered attempt failed, since it may still commit.
public struct FamilySharePublishHistory: Equatable, Sendable {
    public enum State: Equatable, Sendable {
        case publishing
        case shared(FamilyAlbum, photos: [FamilyPhoto]?)
        /// Settled: the only attempt was refused, so nothing is in the Family.
        case notShared(InstantAPIError)
        /// An attempt may have been published; `lastRefusal` is a later attempt's refusal, if any.
        case unconfirmed(lastRefusal: InstantAPIError?)
    }
    public let payload: FamilySharePayload
    public private(set) var state: State = .publishing
    /// Some attempt left without an answer, so it may have committed.
    public private(set) var unanswered = false

    public init(payload: FamilySharePayload) { self.payload = payload }

    public var isSettled: Bool { switch state { case .shared, .notShared: true; default: false } }

    /// A new attempt or check is running.
    public mutating func started() { if !isSettled { state = .publishing } }

    public mutating func record(_ outcome: FamilyShareOutcome) {
        guard !isSettled else { return }
        switch outcome {
        case .shared(let album, let photos): state = .shared(album, photos: photos)
        case .unknown: unanswered = true; state = .unconfirmed(lastRefusal: nil)
        case .refused(let error): state = unanswered ? .unconfirmed(lastRefusal: error) : .notShared(error)
        }
    }
}

public enum FamilySharePublisher {
    /// Sends the publish. A 4xx answer refuses this attempt; a lost answer, a timeout or a server error
    /// after the request left is `unknown`.
    public static func publish(_ payload: FamilySharePayload, api: InstantClient) async -> FamilyShareOutcome {
        do {
            switch payload.target {
            case .newAlbum(let id, let title, let note):
                return .shared(try await api.createFamilyAlbum(id: id, title: title, note: note, photos: payload.photos), photos: nil)
            case .album(let id):
                let answer = try await api.addFamilyPhotos(albumId: id, photos: payload.photos)
                return .shared(answer.album, photos: answer.photos)
            }
        } catch let error as InstantAPIError where refusedWithoutPublishing(error) {
            return .refused(error)
        } catch {
            return .unknown
        }
    }

    /// Reads the album: it confirms the share only when every photo is there. Anything else stays unknown,
    /// because an unanswered publish may still commit after this read.
    public static func confirm(_ payload: FamilySharePayload, api: InstantClient) async -> FamilyShareOutcome {
        guard let (album, photos) = try? await api.familyAlbum(payload.albumID) else { return .unknown }
        return Set(payload.photos.map(\.id)).isSubset(of: Set(photos.map(\.id))) ? .shared(album, photos: photos) : .unknown
    }

    /// A 4xx answer is the server's decision on this attempt before it wrote anything; 408 and 5xx are not.
    public static func refusedWithoutPublishing(_ error: InstantAPIError) -> Bool {
        (400..<500).contains(error.statusCode) && error.statusCode != 408
    }
}

/// Metadata only: each clipboard change is detected once, and a stale async result never replaces a newer hint.
public struct CopiedInviteLinkHint: Equatable, Sendable {
    public private(set) var change: Int?
    public private(set) var hasLink = false
    public init() {}
    public mutating func begin(change: Int) -> Bool {
        guard self.change != change else { return false }
        self.change = change; hasLink = false
        return true
    }
    public mutating func detected(change: Int, hasLink: Bool) {
        guard self.change == change else { return }
        self.hasLink = hasLink
    }
}
