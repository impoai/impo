import Foundation

/// A person's photo life (contracts/photo-life.md): the evidence sources their iPhones contributed and the
/// profile Impo wrote from them. Always the person's own: every route acts in Personal, never in a Family.
public struct PhotoLife: Decodable, Equatable, Sendable {
    public struct Coverage: Codable, Equatable, Sendable {
        public var indexed: Int
        public var total: Int?
        public var photos: Int
        public var videos: Int
        public var screenshots: Int
        public var oldest: String?
        public var newest: String?
        /// `recent` or `all`.
        public var scope: String
        /// `limited` or `full`.
        public var access: String
        public var people: Bool
        public var places: Bool
        public var complete: Bool
        public init(indexed: Int, total: Int?, photos: Int, videos: Int, screenshots: Int, oldest: String?, newest: String?, scope: String, access: String, people: Bool, places: Bool, complete: Bool) {
            self.indexed = indexed; self.total = total; self.photos = photos; self.videos = videos; self.screenshots = screenshots; self.oldest = oldest; self.newest = newest
            self.scope = scope; self.access = access; self.people = people; self.places = places; self.complete = complete
        }
    }

    /// One device's contribution. A withdrawn source is a tombstone: it keeps `epoch` and `sequence` and holds no evidence.
    public struct Source: Decodable, Equatable, Identifiable, Sendable {
        public let id: String
        public let deviceId: String
        /// `open` or `withdrawn`.
        public let status: String
        public let epoch: Int
        public let sequence: Int
        public let revision: String?
        public let coverage: Coverage?
        /// When the current evidence arrived (ISO 8601).
        public let syncedAt: String?
        public var isOpen: Bool { status == "open" }
        public init(id: String, deviceId: String, status: String, epoch: Int, sequence: Int, revision: String? = nil, coverage: Coverage? = nil, syncedAt: String? = nil) {
            self.id = id; self.deviceId = deviceId; self.status = status; self.epoch = epoch; self.sequence = sequence; self.revision = revision; self.coverage = coverage; self.syncedAt = syncedAt
        }
    }

    /// One evidence item a statement rests on, with the version of the item the run read.
    public struct EvidenceRef: Decodable, Equatable, Hashable, Sendable {
        public let source: String
        public let item: String
        public let hash: String
        public init(source: String, item: String, hash: String) { self.source = source; self.item = item; self.hash = hash }
    }
    public struct Statement: Decodable, Equatable, Sendable {
        public let text: String
        public let evidence: [EvidenceRef]
        public init(text: String, evidence: [EvidenceRef]) { self.text = text; self.evidence = evidence }
    }
    /// An evidence item as text, for a client that does not hold the photos.
    public struct Item: Decodable, Equatable, Sendable {
        public let kind: String
        public let title: String
        public let text: String
        public let photos: Int
        public let hash: String
        public init(kind: String, title: String, text: String, photos: Int, hash: String) { self.kind = kind; self.title = title; self.text = text; self.photos = photos; self.hash = hash }
    }
    public struct Profile: Decodable, Equatable, Sendable {
        /// `none`, `pending`, `running`, `ready` or `failed`.
        public let status: String
        /// The evidence changed since the shown statements were written.
        public let stale: Bool
        public let generatedAt: String?
        public let summary: Statement?
        /// By field name; a field the evidence does not answer is absent.
        public let fields: [String: [Statement]]
        /// Statements not shown because their evidence changed or is gone.
        public let hidden: Int
        public var isWriting: Bool { status == "pending" || status == "running" }
        public var hasContent: Bool { summary != nil || !fields.isEmpty }

        public init(status: String = "none", stale: Bool = false, generatedAt: String? = nil, summary: Statement? = nil, fields: [String: [Statement]] = [:], hidden: Int = 0) {
            self.status = status; self.stale = stale; self.generatedAt = generatedAt; self.summary = summary; self.fields = fields; self.hidden = hidden
        }
        private enum CodingKeys: String, CodingKey { case status, stale, generatedAt, summary, fields, hidden }
        public init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            status = try c.decodeIfPresent(String.self, forKey: .status) ?? "none"
            stale = try c.decodeIfPresent(Bool.self, forKey: .stale) ?? false
            generatedAt = try c.decodeIfPresent(String.self, forKey: .generatedAt)
            summary = try c.decodeIfPresent(Statement.self, forKey: .summary)
            // Every field is present on the wire; null is "the evidence does not say".
            fields = (try c.decodeIfPresent([String: [Statement]?].self, forKey: .fields) ?? [:]).compactMapValues { $0 }
            hidden = try c.decodeIfPresent(Int.self, forKey: .hidden) ?? 0
        }
    }

    public let sources: [Source]
    public let profile: Profile
    /// `sourceId → itemId → item`: the items the shown statements cite.
    public let evidence: [String: [String: Item]]

    public init(sources: [Source] = [], profile: Profile = Profile(), evidence: [String: [String: Item]] = [:]) {
        self.sources = sources; self.profile = profile; self.evidence = evidence
    }
    private enum CodingKeys: String, CodingKey { case sources, profile, evidence }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        sources = try c.decodeIfPresent([Source].self, forKey: .sources) ?? []
        profile = try c.decodeIfPresent(Profile.self, forKey: .profile) ?? Profile()
        evidence = try c.decodeIfPresent([String: [String: Item]].self, forKey: .evidence) ?? [:]
    }

    /// The profile's fields in the order every client shows them, with their headings.
    public static let fields: [(key: String, title: String)] = [
        ("home", String(localized: "Home", bundle: .module)), ("places", String(localized: "Places", bundle: .module)), ("travel", String(localized: "Travel", bundle: .module)), ("interests", String(localized: "Interests", bundle: .module)), ("food", String(localized: "Food", bundle: .module)),
        ("routines", String(localized: "Routines", bundle: .module)), ("pets", String(localized: "Pets", bundle: .module)), ("social", String(localized: "Company", bundle: .module)), ("recent", String(localized: "Lately", bundle: .module)),
    ]

    public func source(device id: String?) -> Source? {
        guard let id else { return nil }
        return sources.first { $0.deviceId.lowercased() == id.lowercased() }
    }
}

/// What an iPhone sends for its open epoch. `revision` and each item's `hash` are computed on the iPhone.
public struct PhotoLifeEvidence: Encodable, Equatable, Sendable {
    public struct Item: Codable, Equatable, Sendable {
        public var id: String
        public var kind: String
        public var title: String
        public var text: String
        public var photos: Int
        public var hash: String
        public init(id: String, kind: String, title: String, text: String, photos: Int, hash: String) {
            self.id = id; self.kind = kind; self.title = title; self.text = text; self.photos = photos; self.hash = hash
        }
    }
    public var epoch: Int
    public var sequence: Int
    public var revision: String
    public var schemaVersion = 1
    public var analysisVersion: String
    public var coverage: PhotoLife.Coverage
    public var items: [Item]
    public init(epoch: Int, sequence: Int, revision: String, analysisVersion: String, coverage: PhotoLife.Coverage, items: [Item]) {
        self.epoch = epoch; self.sequence = sequence; self.revision = revision; self.analysisVersion = analysisVersion; self.coverage = coverage; self.items = items
    }
}

/// What a source command did. Anything but `opened`, `stored` and `unchanged` came with 409: the source is as `source` says.
public struct PhotoLifeSourceResult: Decodable, Equatable, Sendable {
    public let outcome: String
    public let source: PhotoLife.Source?
    public init(outcome: String, source: PhotoLife.Source?) { self.outcome = outcome; self.source = source }
}

public extension InstantClient {
    /// `GET /photo-life`, in Personal whatever the client's context is.
    func photoLife() async throws -> PhotoLife { try await owner(nil).send("GET", ["photo-life"]) }

    /// The person turned the profile on, on this iPhone: a new epoch by compare-and-set on `expectedEpoch`.
    /// The same `commandId` again answers the same epoch while the source is still open in it.
    func openPhotoLifeSource(deviceID: String, expectedEpoch: Int, commandID: String) async throws -> PhotoLifeSourceResult {
        try await owner(nil).photoLifeCommand("POST", ["photo-life", "sources", deviceID, "open"],
            body: try JSONEncoder().encode(JSONValue.object(["expectedEpoch": .number(Double(expectedEpoch)), "commandId": .string(commandID)])))
    }

    /// The iPhone's evidence for its open epoch.
    func putPhotoLifeEvidence(deviceID: String, _ evidence: PhotoLifeEvidence) async throws -> PhotoLifeSourceResult {
        try await owner(nil).photoLifeCommand("PUT", ["photo-life", "sources", deviceID], body: try PhotoLifeEvidence.encoder.encode(evidence))
    }

    /// Withdraws the device's evidence of `epoch` and erases the profile. A source in another epoch is left as it is.
    func withdrawPhotoLifeSource(deviceID: String, epoch: Int) async throws -> PhotoLife {
        try await owner(nil).send("DELETE", ["photo-life", "sources", deviceID], query: [URLQueryItem(name: "epoch", value: String(epoch))])
    }

    /// Update, Try again: a run on the evidence of now.
    func requestPhotoLifeProfile() async throws -> PhotoLife { try await owner(nil).send("POST", ["photo-life", "profile"]) }

    /// Delete profile: withdraws each named source that is still open in the epoch given (the epoch the person
    /// saw). Sent again as it is, it changes nothing, also after a source was turned on again.
    func erasePhotoLife(epochs: [String: Int]) async throws -> PhotoLife {
        try await owner(nil).send("POST", ["photo-life", "erase"], body: .object(["epochs": .object(epochs.mapValues { .number(Double($0)) })]))
    }

    /// A source command: 200 and 409 both answer `{outcome | error, source}`.
    private func photoLifeCommand(_ method: String, _ path: [String], body: Data) async throws -> PhotoLifeSourceResult {
        var request = try await makeRequest(method, path, query: [])
        request.httpBody = body
        let (data, response) = try await authorizedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
        struct Refused: Decodable { struct Failure: Decodable { let code: String }; let error: Failure; let source: PhotoLife.Source? }
        if http.statusCode == 409, let refused = try? JSONDecoder().decode(Refused.self, from: data) { return PhotoLifeSourceResult(outcome: refused.error.code, source: refused.source) }
        guard (200..<300).contains(http.statusCode) else { throw decodeError(data: data, statusCode: http.statusCode) }
        return try JSONDecoder().decode(PhotoLifeSourceResult.self, from: data)
    }
}

extension PhotoLifeEvidence {
    /// Sorted keys, so the same evidence is the same bytes.
    static let encoder: JSONEncoder = { let encoder = JSONEncoder(); encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]; return encoder }()

    /// What `revision` is computed from: everything but the epoch and the sequence, which name where it is sent.
    public struct Content: Encodable {
        let schemaVersion: Int
        let analysisVersion: String
        let coverage: PhotoLife.Coverage
        let items: [Item]
    }
    /// The canonical bytes of the evidence's content.
    public static func canonical(analysisVersion: String, coverage: PhotoLife.Coverage, items: [Item]) -> Data {
        (try? encoder.encode(Content(schemaVersion: 1, analysisVersion: analysisVersion, coverage: coverage, items: items))) ?? Data()
    }
}

/// Subjects Impo never writes about a person from their photos: health, religion, sexuality, ethnicity or race,
/// politics, children (contracts/photo-life.md, Data boundary). An evidence item that names one is not sent. The
/// server holds the same lists (server/src/photo-life/contract.ts); contracts/fixtures/photo-life-sensitive.json
/// holds both to the same cases.
public enum PhotoLifeSensitive {
    /// Match at the start of a word: "pregnan" matches "pregnancy".
    public static let prefixes = ["hospital", "clinic", "medical", "medicine", "medication", "doctor", "nurse", "patient", "surgery", "surgical", "therapy", "disease", "illness", "diagnos", "pregnan", "disabilit", "wheelchair", "pharmac", "health",
        "church", "mosque", "synagogue", "temple", "shrine", "cathedral", "chapel", "worship", "prayer", "religio", "christian", "muslim", "jewish", "hindu", "buddhis", "catholic",
        "sexual", "lesbian", "lgbt", "queer",
        "ethnic", "racial",
        "politic", "protest", "election", "democrat", "republican", "campaign",
        "infant", "toddler", "child", "school", "kindergarten", "playground", "daycare", "nursery", "stroller"]
    /// Match a whole word only: "kid" does not match "kidney".
    public static let words: Set<String> = ["gay", "pride", "race", "rally", "baby", "babies", "kid", "kids"]

    public static func matches(_ text: String) -> Bool {
        // A word is a run of the letters a to z, as on the server.
        for word in text.lowercased().split(whereSeparator: { !("a"..."z").contains($0) }) {
            if words.contains(String(word)) || prefixes.contains(where: { word.hasPrefix($0) }) { return true }
        }
        return false
    }
}
