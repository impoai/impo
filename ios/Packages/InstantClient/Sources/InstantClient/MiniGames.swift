import Foundation

public struct MiniGameLink: Hashable, Sendable, Codable {
    public enum Kind: String, Codable, Sendable { case score, invite, replay }
    public let version: Int
    public let game: String
    public let kind: Kind

    static func validID(_ id: String) -> Bool {
        let bytes = id.utf8
        guard bytes.count <= 40, let first = bytes.first, (97...122).contains(first) else { return false }
        return bytes.allSatisfy { (97...122).contains($0) || (48...57).contains($0) || $0 == 45 }
    }
}

/// The Moments card a game was opened from (contracts/mini-games.md, Games in Moments): it lets the player send
/// that game's score to one of their groups.
public struct MiniGameMoment: Hashable, Sendable {
    public let post: String
    public let card: String

    public init(post: String, card: String) {
        self.post = post
        self.card = card
    }

    var isValid: Bool {
        UUID(uuidString: post) != nil && card.utf8.count == 24 && card.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }
}

/// How one Toymix link looks to this account and where it opens (contracts/mini-games.md, Play from a Toymix link).
public struct ToymixCard: Equatable, Sendable {
    public let game: String
    public let title: String
    /// A PNG of at most 64 KiB, or nil for the plain cover.
    public let icon: Data?
    /// The server chose Impo. A person's work and a room always open in Toymix.
    public let opensInImpo: Bool
    /// The game's own page on toymix.app, checked against `game`.
    public let url: URL

    public init(game: String, title: String, icon: Data?, opensInImpo: Bool, url: URL) {
        self.game = game
        self.title = title
        self.icon = icon
        self.opensInImpo = opensInImpo
        self.url = url
    }

    /// An official name such as `orbit`, or `u-` and 20 hexadecimal digits for a person's work.
    public static func validID(_ id: String) -> Bool {
        guard MiniGameLink.validID(id) else { return false }
        return !id.hasPrefix("u-") || id.wholeMatch(of: /u-[0-9a-f]{20}/) != nil
    }
}

/// The server's answer for one link. No card means the account cannot see the game; the server gives no reason.
public struct ToymixAnswer: Equatable, Sendable {
    public let card: ToymixCard?
    /// Seconds to use the answer without asking again.
    public let fresh: TimeInterval
    /// Seconds an unconfirmed card may stay visible.
    public let keep: TimeInterval

    public init(card: ToymixCard?, fresh: TimeInterval, keep: TimeInterval) {
        self.card = card
        self.fresh = fresh
        self.keep = keep
    }
}

struct ToymixResolution: Decodable {
    struct Card: Decodable {
        let title: String
        let icon: String?
    }

    struct Open: Decodable {
        let app: String
        let url: String
    }

    struct Cache: Decodable {
        let fresh: Double
        let keep: Double
    }

    let version: Int
    let id: String
    let status: String
    let card: Card?
    let open: Open?
    let cache: Cache

    func checked(_ expected: String) throws -> ToymixAnswer {
        guard version == 1, id == expected, (0...86_400).contains(cache.fresh), (0...2_592_000).contains(cache.keep) else {
            throw InstantClientError.invalidResponse
        }
        if status == "unavailable" { return ToymixAnswer(card: nil, fresh: cache.fresh, keep: 0) }
        guard status == "available", let card, let open, let url = URL(string: open.url),
              ["https://toymix.app/play/" + id, "https://toymix.app/agents/" + id].contains(open.url),
              !card.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, card.title.count <= 60,
              card.title.rangeOfCharacter(from: .controlCharacters) == nil else { throw InstantClientError.invalidResponse }
        let icon = card.icon.flatMap { Data(base64Encoded: $0) }.flatMap {
            $0.count <= 65_536 && $0.starts(with: [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A]) ? $0 : nil
        }
        let here = open.app == "impo" && !id.hasPrefix("u-") && id != "five" && id != "sketch"
        return ToymixAnswer(card: ToymixCard(game: id, title: card.title, icon: icon, opensInImpo: here, url: url),
                            fresh: cache.fresh, keep: cache.keep)
    }
}

public enum MiniGameMessage: Hashable, Sendable {
    case play(MiniGameLink)
    case needsUpdate
    case result
    case text

    public var canForwardResult: Bool { self == .result || link?.kind == .score || link?.kind == .replay }

    public var link: MiniGameLink? {
        if case .play(let link) = self { return link }
        return nil
    }

    init?(parts: [JSONValue]) {
        let matches = parts.filter { $0["type"]?.string == "data-impo-mini-game" }
        guard !matches.isEmpty else { return nil }
        self = .text
        guard matches.count == 1, case .object(let fields) = matches[0]["data"],
              case .number(let number) = fields["version"], let version = Int(exactly: number), version > 0,
              let game = fields["game"]?.string, MiniGameLink.validID(game),
              let raw = fields["kind"]?.string, !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        let room = game == "five" || game == "sketch"
        if raw == "replay" && version > 1 { self = .needsUpdate; return }
        if raw == "result" || raw == "replay" {
            guard version == 1, room, case .array(let scores) = fields["scores"], scores.count == 2,
                  case .number(let left) = scores[0], case .number(let right) = scores[1],
                  (left == 0 || left == 1), (right == 0 || right == 1),
                  game == "sketch" ? left == right : left + right <= 1 else { return }
            if raw == "result" {
                if fields.count == 5, let round = fields["round"]?.string, UUID(uuidString: round) != nil { self = .result }
            } else if fields.count == 4 {
                self = .play(MiniGameLink(version: version, game: game, kind: .replay))
            }
            return
        }
        guard version == 1, let kind = MiniGameLink.Kind(rawValue: raw) else {
            self = .needsUpdate
            return
        }
        switch kind {
        case .replay: return
        case .score:
            guard !room, !game.hasPrefix("u-"), fields.count == 5, let title = fields["title"]?.string,
                  !title.isEmpty, title.utf16.count <= 60, case .number(let score) = fields["score"],
                  let points = Int(exactly: score), (0...999_999_999).contains(points) else { return }
        case .invite:
            guard fields.count == 4, let round = fields["round"]?.string, UUID(uuidString: round) != nil else { return }
            guard room else { self = .needsUpdate; return }
        }
        self = .play(MiniGameLink(version: version, game: game, kind: kind))
    }
}

public extension InstantClient {
    func openMiniGame(_ link: MiniGameLink, messageID: String) async throws {
        guard ownerID != nil, link.version == 1, UUID(uuidString: messageID) != nil else { throw InstantClientError.invalidIdentifier }
        let verified: MiniGameLink = try await send("POST", ["mini-games", "open"], body: .object([
            "version": .number(1), "messageId": .string(messageID)
        ]))
        guard verified == link else { throw InstantClientError.invalidResponse }
    }

    /// Loads just the Group message's game. The host verifies the listing and pack before playing it.
    func miniGameMessagePack(_ link: MiniGameLink, messageID: String, sdkVersion: String? = nil) async throws -> (listing: Data, pack: Data) {
        struct Answer: Decodable {
            let link: MiniGameLink
            let game: JSONValue
            let pack: Data?
            let updateRequired: Bool?
        }
        guard ownerID != nil, link.version == 1, UUID(uuidString: messageID) != nil else { throw InstantClientError.invalidIdentifier }
        let answer: Answer = try await send("POST", ["mini-games", "message-pack"], body: .object([
            "version": .number(1), "messageId": .string(messageID)
        ]), gameSDK: sdkVersion)
        guard answer.link == link, (answer.updateRequired == true) == (answer.pack == nil) else { throw InstantClientError.invalidResponse }
        return (try JSONEncoder().encode(answer.game), answer.pack ?? Data())
    }

    /// Asks what one trusted Toymix link shows and where it opens. The answer depends on the account, the interface
    /// language and `sdkVersion`, never on a Group. Send only the ID, not the link or its message. Any thrown error
    /// means "not known", which is different from an answer without a card.
    func resolveToymix(id: String, sdkVersion: String) async throws -> ToymixAnswer {
        guard ToymixCard.validID(id) else { throw InstantClientError.invalidIdentifier }
        let answer: ToymixResolution = try await owner(nil).send("POST", ["mini-games", "resolve"], body: .object([
            "version": .number(1), "id": .string(id)
        ]), gameSDK: sdkVersion)
        return try answer.checked(id)
    }

    /// Asks to play a game at its current version, or at `version`: `{ game, url, expiresAt }`. `url` is the package's
    /// address for ten minutes; download it without this client's credentials and accept the bytes only when their
    /// length, SHA-256 and header ID are the ones in `game`. A game the account may not play, an unknown version and
    /// a game that was turned off answer 404 `mini_game_unavailable`.
    func playMiniGame(id: String, version: Int? = nil, sdkVersion: String? = nil) async throws -> JSONValue {
        guard MiniGameLink.validID(id), version.map({ (1...999_999).contains($0) }) ?? true else { throw InstantClientError.invalidIdentifier }
        return try await send("POST", ["mini-games", "games", id, "play"],
                              body: .object(version.map { ["version": .number(Double($0))] } ?? [:]), gameSDK: sdkVersion)
    }

    func miniGameAI(game: String, sha256: String, input: String, sdkVersion: String?) async throws -> JSONValue {
        try await send("POST", ["mini-games", "ai"], body: .object([
            "version": .number(1), "game": .string(game), "sha256": .string(sha256), "input": .string(input)
        ]), gameSDK: sdkVersion)
    }

    /// Sends one model question of a first-party toy, or asks again for its answer with only the question's `id`. It always
    /// goes with the person's own account, without `Impo-Owner`. `request` is the JSON object that the toy's page sent.
    func miniGameModel(game: String, sha256: String, request: Data) async throws -> JSONValue {
        guard MiniGameLink.validID(game), case .object(var body) = try JSONDecoder().decode(JSONValue.self, from: request)
        else { throw InstantClientError.invalidIdentifier }
        body["version"] = .number(1)
        body["game"] = .string(game)
        body["sha256"] = .string(sha256)
        return try await owner(nil).send("POST", ["mini-games", "llm"], body: .object(body))
    }

    func miniGameAgent(game: String, session: String? = nil, source: String? = nil, sdkVersion: String? = nil) async throws -> JSONValue {
        guard MiniGameLink.validID(game),
              session.map({ $0.hasPrefix("sess_") && (6...133).contains($0.utf8.count) && $0.utf8.allSatisfy { (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) || $0 == 45 || $0 == 95 } }) ?? true
        else { throw InstantClientError.invalidIdentifier }
        var body: [String: JSONValue] = ["version": .number(1), "game": .string(game)]
        if let session { body["session"] = .string(session) }
        if let source {
            guard ownerID != nil, UUID(uuidString: source) != nil else { throw InstantClientError.invalidIdentifier }
            body["source"] = .string(source)
        }
        return try await send("POST", ["mini-games", "agent"], body: .object(body), gameSDK: sdkVersion)
    }

    func forwardMiniGameResult(sourceOwnerID: String, messageID: String, clientMessageID: String) async throws -> FamilyChatReceipt {
        guard ownerID != nil, UUID(uuidString: sourceOwnerID) != nil, UUID(uuidString: messageID) != nil else {
            throw InstantClientError.invalidIdentifier
        }
        return try await send("POST", ["mini-games", "forward"], body: .object([
            "version": .number(1), "sourceOwnerId": .string(sourceOwnerID), "sourceMessageId": .string(messageID),
            "clientMessageId": .string(clientMessageID)
        ]))
    }

    func shareMiniGame(game: String, title: String, score: Int, clientMessageID: String, source: String? = nil) async throws -> FamilyChatReceipt {
        guard ownerID != nil, MiniGameLink.validID(game), game != "five", game != "sketch", !game.hasPrefix("u-"),
              (0...999_999_999).contains(score), UUID(uuidString: clientMessageID) != nil else { throw InstantClientError.invalidIdentifier }
        var body: [String: JSONValue] = [
            "version": .number(1), "game": .string(game), "score": .number(Double(score)), "clientMessageId": .string(clientMessageID)
        ]
        if let source {
            guard UUID(uuidString: source) != nil else { throw InstantClientError.invalidIdentifier }
            body["source"] = .string(source)
        } else {
            guard !title.isEmpty, title.utf16.count <= 60 else { throw InstantClientError.invalidIdentifier }
            body["title"] = .string(title)
        }
        return try await send("POST", ["mini-games", "share"], body: .object(body))
    }

    /// Sends the score of a game opened from a Moments card to this client's group. The server checks the card in
    /// the person's own Moments and names the game itself; keep `clientMessageID` across retries of one score.
    func shareMomentGame(game: String, score: Int, clientMessageID: String, moment: MiniGameMoment) async throws -> FamilyChatReceipt {
        guard ownerID != nil, MiniGameLink.validID(game), game != "five", game != "sketch", !game.hasPrefix("u-"),
              (0...999_999_999).contains(score), UUID(uuidString: clientMessageID) != nil, moment.isValid else { throw InstantClientError.invalidIdentifier }
        return try await send("POST", ["mini-games", "share"], body: .object([
            "version": .number(1), "game": .string(game), "score": .number(Double(score)), "clientMessageId": .string(clientMessageID),
            "moment": .object(["post": .string(moment.post), "card": .string(moment.card)])
        ]))
    }

    func miniGameRoom(game: String, device: UUID, session: UUID, action: String, revision: Int,
                      cursor: Int, data: [Int], share: Bool = false, source: String? = nil) async throws -> JSONValue {
        guard ownerID != nil, ["five", "sketch"].contains(game), revision >= 0, cursor >= 0,
              data.count <= 256, data.allSatisfy({ (0...4095).contains($0) }) else { throw InstantClientError.invalidIdentifier }
        var body: [String: JSONValue] = [
            "game": .string(game), "device": .string(device.uuidString), "session": .string(session.uuidString),
            "action": .string(action), "revision": .number(Double(revision)), "cursor": .number(Double(cursor)),
            "data": .array(data.map { .number(Double($0)) })
        ]
        if share || source != nil { body["chatVersion"] = .number(1) }
        if let source {
            guard UUID(uuidString: source) != nil else { throw InstantClientError.invalidIdentifier }
            body["source"] = .string(source)
        }
        return try await send("POST", ["mini-games", "room"], body: .object(body))
    }
}
