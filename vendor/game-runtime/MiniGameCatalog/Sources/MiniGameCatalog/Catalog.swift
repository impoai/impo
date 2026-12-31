import CoreFoundation
import CryptoKit
import Foundation

public enum CatalogError: Int, Error, Sendable {
    case invalidCatalog = 2, stale, size, missing, integrity, package, unavailable
    public var code: String { "MG-C\(rawValue)" }
}

public struct MiniGame: Identifiable, Sendable, Equatable {
    public enum Genre: String, Sendable { case room, arcade, aim, puzzle }
    public enum Creator: String, Sendable { case system, user }

    public let id: String
    public let creator: Creator
    public let version: Int
    public let genre: Genre
    public let icon: Data?
    public let minPlayers: Int
    public let maxPlayers: Int
    public let bytes: Int
    public let sha256: String
    let copy: [String: [String]]
    public internal(set) var agent = false
    public internal(set) var runtime: MiniGameRuntime = .legacy
    public internal(set) var minRuntime = 1
    public internal(set) var phoneTilt = false
    public internal(set) var faceMotion: String? = nil

    public var needsUpdate: Bool { !MiniGameRuntime.current.acceptsMinimum(minRuntime) || runtime == .unsupported }

    public func requireRuntime(_ host: MiniGameRuntime = .current) throws {
        if !host.acceptsMinimum(minRuntime) || runtime == .unsupported || runtime.rawValue > host.rawValue {
            throw GameRuntimeUpdate(minimum: max(minRuntime, runtime.rawValue), installed: host)
        }
    }

    public var multiplayer: Bool { genre == .room }
    public var isSystem: Bool { creator == .system && !id.hasPrefix("u-") }

    /// Only a first-party solo game that needs host 2.4 can ask for the camera. Its pack must say so too.
    var mayUseCamera: Bool {
        isSystem && !multiplayer && !agent && !needsUpdate && runtime == .sdk20 && minRuntime == MiniGameRuntime.host24.rawValue || mayTrack
    }

    /// Host 2.6 follows a body or hands for the pack. Nothing checks who made it, and the player still agrees each time.
    var mayTrack: Bool {
        !multiplayer && !agent && !needsUpdate && runtime == .sdk20 && minRuntime == MiniGameRuntime.host26.rawValue
    }

    /// Only a first-party solo Godot toy can add tilt to its touch controls. Its pack must say so too.
    var mayTiltGodot: Bool {
        isSystem && !multiplayer && !agent && !needsUpdate && runtime == .godot && minRuntime == MiniGameRuntime.godot.rawValue
    }

    /// The longest input of the two games that have a first-party model route, or nil for every other game.
    public var readingLimit: Int? {
        guard isSystem, !multiplayer, !needsUpdate else { return nil }
        if id == "tarot-reading", minRuntime == 8, runtime == .legacy { return 40 }
        return id == "fingertip-sky" && mayUseCamera ? 1024 : nil
    }

    /// The pack that asks a model through `wx.experimental.llm`, or nil. The server then checks `llm` on its listing.
    public var modelDigest: String? { isSystem && !multiplayer && !needsUpdate ? sha256 : nil }

    public func label(language: String) -> (title: String, hint: String) {
        let words = copy[language] ?? copy["en"]!
        return (words[0], words[1])
    }

    public static func language(_ locale: Locale) -> String {
        switch locale.language.languageCode?.identifier {
        case "zh": locale.language.script?.identifier == "Hant" ? "zh-Hant" : "zh-Hans"
        case "ja": "ja"
        case "ko": "ko"
        case "es": "es"
        default: "en"
        }
    }

    public static func isUserID(_ id: String) -> Bool { id.wholeMatch(of: /u-[0-9a-f]{20}/) != nil }
}

public struct GameIndex: Sendable {
    public let etag: String
    public let games: [MiniGame]
    public let newerGameIDs: Set<String>
    public let offline: Bool

    public func visible(grants: [String]) -> [MiniGame] {
        games.filter { $0.isSystem && grants.contains($0.multiplayer ? $0.id : "solo") }
    }

    func with(offline: Bool) -> GameIndex {
        GameIndex(etag: etag, games: games, newerGameIDs: newerGameIDs, offline: offline)
    }
}

public struct PlayableGame: Sendable, Identifiable {
    public let game: MiniGame
    public let files: [String: Data]
    public internal(set) var assets: [String: MiniGameAsset] = [:]
    public internal(set) var camera = false
    /// `body` or `hand`: the verified pack follows it with the engine and the models of the host.
    public internal(set) var tracking: String?
    /// The verified Godot pack can use tilt. Without a motion sensor it plays with touch, as on an older host.
    public internal(set) var godotTilt = false
    public var id: String { game.id }
}

enum GameCatalog {
    static let indexLimit = 16 * 1024 * 1024
    private static let gameLimit = 2 * 1024 * 1024
    static let packLimit = 8 * 1024 * 1024

    private struct Item: Decodable {
        let id: String
        let creator: String
        let version: Int
        let genre: String
        let icon: Data?
        let sha256: String
        let bytes: Int
        let minRuntime: Int
        let packRuntime: Int?
        let minPlayers: Int
        let maxPlayers: Int
        let copy: [String: [String]]
        let agent: Bool?
        let agents: Bool?
        let draft: Bool?
        let phoneTilt: Bool?
        let visibility: String?
        let unfinished: Bool?
        let faceMotion: String?
        let camera: Bool?
    }

    private struct Listing: Decodable {
        let etag: String
        let unchanged: Bool?
        let games: [Item]?
    }

    private struct Ticket: Decodable {
        let game: Item
        let url: String?
    }

    private static func named(_ item: Item) -> Bool {
        item.id.wholeMatch(of: /[a-z][a-z0-9-]{0,39}/) != nil && item.minRuntime >= 1
    }

    private static func entry(_ item: Item, runtime: MiniGameRuntime) throws -> MiniGame? {
        guard named(item), (1...999_999).contains(item.version),
              let creator = MiniGame.Creator(rawValue: item.creator),
              creator == .user ? MiniGame.isUserID(item.id) : !item.id.hasPrefix("u-")
        else { throw CatalogError.invalidCatalog }
        let profile = item.packRuntime ?? item.minRuntime
        guard item.minRuntime <= Int32.max, (1...item.minRuntime).contains(profile),
              item.packRuntime == nil || item.minRuntime >= MiniGameRuntime.baseline.rawValue else { throw CatalogError.invalidCatalog }
        let modern = runtime.rawValue >= MiniGameRuntime.baseline.rawValue
        if !modern && item.minRuntime > runtime.rawValue { return nil }
        let minimum = modern ? max(MiniGameRuntime.baseline.rawValue, item.minRuntime) : item.minRuntime
        let required = MiniGameRuntime.pack(profile) ?? .unsupported
        if minimum == 12 || minimum == MiniGameRuntime.face.rawValue || minimum == MiniGameRuntime.tilt.rawValue {
            guard runtime.acceptsMinimum(minimum), creator == .system, required == .sdk20, item.genre != "room",
                  item.minPlayers == 1, item.maxPlayers == 1, item.agent == nil, item.visibility == nil,
                  item.unfinished != true, item.draft != true, item.agents != true, item.camera == nil else { return nil }
            if minimum == MiniGameRuntime.tilt.rawValue {
                guard item.phoneTilt == true, item.faceMotion == nil else { return nil }
            } else {
                guard item.phoneTilt == nil, item.faceMotion == "jaw" || item.faceMotion == "tilt" else { return nil }
            }
        } else if item.phoneTilt != nil || item.faceMotion != nil { return nil }
        guard let genre = MiniGame.Genre(rawValue: item.genre),
              required == .legacy || (genre != .room && item.agent != true),
              (genre == .room) == ["sketch", "five"].contains(item.id),
              item.minPlayers == (genre == .room ? 2 : 1), item.maxPlayers == item.minPlayers,
              item.sha256.wholeMatch(of: /[a-f0-9]{64}/) != nil,
              (1...(required == .unsupported ? MiniGameRuntime.current.packLimit : required.packLimit)).contains(item.bytes),
              item.icon.map({ (1...65536).contains($0.count) }) ?? true,
              item.copy["en"] != nil, item.copy.values.allSatisfy({ pair in
                  pair.count == 2 && pair[0].count <= 60 && pair[1].count <= 140 &&
                  pair.allSatisfy { !$0.isEmpty && $0.rangeOfCharacter(from: .controlCharacters) == nil }
              })
        else { throw CatalogError.invalidCatalog }
        return MiniGame(id: item.id, creator: creator, version: item.version, genre: genre, icon: item.icon,
                        minPlayers: item.minPlayers, maxPlayers: item.maxPlayers, bytes: item.bytes,
                        sha256: item.sha256, copy: item.copy, agent: item.agent == true, runtime: required, minRuntime: minimum, phoneTilt: item.phoneTilt == true,
                        faceMotion: item.faceMotion)
    }

    private static func listing(_ raw: Data) throws -> Listing {
        guard raw.count <= indexLimit else { throw CatalogError.size }
        guard let listing = try? JSONDecoder().decode(Listing.self, from: raw),
              listing.etag.wholeMatch(of: /[0-9a-f]{32}/) != nil
        else { throw CatalogError.invalidCatalog }
        return listing
    }

    static func unchanged(_ raw: Data) throws -> String? {
        let listing = try listing(raw)
        return listing.unchanged == true && listing.games == nil ? listing.etag : nil
    }

    static func index(_ raw: Data, offline: Bool = false, runtime: MiniGameRuntime = .legacy) throws -> GameIndex {
        let listing = try listing(raw)
        guard let items = listing.games, items.count <= 512 else { throw CatalogError.invalidCatalog }
        var ids = Set<String>()
        var games = [MiniGame]()
        var newer = Set<String>()
        for item in items {
            guard named(item), ids.insert(item.id).inserted else { throw CatalogError.invalidCatalog }
            if item.creator == MiniGame.Creator.user.rawValue { continue }
            guard runtime.supports(minRuntime: item.minRuntime, packRuntime: item.packRuntime) else {
                newer.insert(item.id)
                continue
            }
            if let game = try entry(item, runtime: runtime) { games.append(game) }
        }
        return GameIndex(etag: listing.etag, games: games, newerGameIDs: newer, offline: offline)
    }

    static func ticket(_ raw: Data, plainHTTP: Bool, runtime: MiniGameRuntime = .legacy) throws -> (game: MiniGame, url: URL) {
        guard raw.count <= gameLimit else { throw CatalogError.size }
        guard let ticket = try? JSONDecoder().decode(Ticket.self, from: raw), let game = try entry(ticket.game, runtime: runtime)
        else { throw CatalogError.invalidCatalog }
        try game.requireRuntime(runtime)
        guard let urlString = ticket.url, let address = URLComponents(string: urlString), let scheme = address.scheme?.lowercased(),
              scheme == "https" || (plainHTTP && scheme == "http"),
              address.host?.isEmpty == false, address.user == nil, address.password == nil, address.fragment == nil, let url = address.url
        else { throw CatalogError.invalidCatalog }
        return (game, url)
    }

    static func messageGame(_ raw: Data, id: String, room: Bool, runtime: MiniGameRuntime = .legacy) throws -> MiniGame? {
        guard raw.count <= gameLimit, let item = try? JSONDecoder().decode(Item.self, from: raw),
              item.id == id, item.creator == MiniGame.Creator.system.rawValue else { throw CatalogError.invalidCatalog }
        guard runtime.supports(minRuntime: item.minRuntime, packRuntime: item.packRuntime),
              let game = try entry(item, runtime: runtime) else { return nil }
        guard game.isSystem, game.multiplayer == room else { throw CatalogError.invalidCatalog }
        return game
    }

    private struct Header: Decodable {
        struct Entry: Decodable { let path: String; let bytes: Int }
        let format: Int
        let id: String
        let files: [Entry]
    }

    static func unpack(_ data: Data, for game: MiniGame) throws -> PlayableGame {
        try game.requireRuntime()
        guard data.count == game.bytes, data.count <= game.runtime.packLimit else { throw CatalogError.size }
        let hash = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
        guard hash == game.sha256 else { throw CatalogError.integrity }
        guard let start = data.prefix(65536).firstIndex(of: 10),
              let header = try? JSONDecoder().decode(Header.self, from: data[..<start]),
              header.format == 1, header.id == game.id, header.files.count <= 256
        else { throw CatalogError.package }
        var offset = start + 1
        var seen = Set<String>()
        var files = [String: Data]()
        var sourceBytes = 0, assetBytes = 0, assetCount = 0
        for file in header.files {
            guard file.path.utf8.count <= 160,
                  file.path.wholeMatch(of: /(?:[a-zA-Z0-9_-]+\/)*[a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)*\.(?:js|json|png|jpg|jpeg|webp|mp3|wav|bin)/) != nil,
                  seen.insert(file.path.lowercased()).inserted,
                  file.bytes > 0, file.bytes <= data.endIndex - offset
            else { throw CatalogError.package }
            if game.runtime.rawValue >= 4 {
                let code = file.path.hasSuffix(".js") || file.path.hasSuffix(".json")
                guard file.bytes <= (code ? 1 : 16) * 1024 * 1024 else { throw CatalogError.package }
                if code { sourceBytes += file.bytes } else { assetBytes += file.bytes; assetCount += 1 }
                guard sourceBytes <= 8 * 1024 * 1024, assetBytes <= 48 * 1024 * 1024,
                      assetCount <= 96 else { throw CatalogError.package }
            }
            files[file.path] = data.subdata(in: offset..<(offset + file.bytes))
            offset += file.bytes
        }
        guard offset == data.endIndex, files["game.js"] != nil,
              let config = files["game.json"],
              let manifest = try? JSONSerialization.jsonObject(with: config) as? [String: Any],
              game.runtime.accepts(manifest, files: files)
        else { throw CatalogError.package }
        if let action = game.faceMotion {
            guard game.isSystem, game.runtime == .sdk20, !game.phoneTilt, !game.multiplayer, !game.agent,
                  game.minRuntime == 12 || game.minRuntime == MiniGameRuntime.face.rawValue,
                  manifest["faceMotion"] as? String == action, manifest["camera"] == nil else { throw CatalogError.package }
        } else if manifest["faceMotion"] != nil { throw CatalogError.package }
        if game.phoneTilt {
            guard let flag = manifest["phoneTilt"] as? NSNumber, CFGetTypeID(flag) == CFBooleanGetTypeID(),
                  flag.boolValue, manifest["camera"] == nil else { throw CatalogError.package }
        } else if manifest["phoneTilt"] != nil { throw CatalogError.package }
        var playable = PlayableGame(game: game, files: files)
        playable.assets = game.runtime.assets(manifest, files: files) ?? [:]
        playable.camera = game.mayUseCamera && manifest["camera"] as? Bool == true
        if game.mayTrack {
            guard playable.camera, let kind = manifest["tracking"] as? String, ["body", "hand"].contains(kind) else { throw CatalogError.package }
            playable.tracking = kind
        }
        // Older hosts ignore this flag, so a wrong one grants nothing and never refuses the pack.
        if game.mayTiltGodot, manifest["camera"] == nil, manifest["tracking"] == nil,
           let flag = manifest["godotTilt"] as? NSNumber, CFGetTypeID(flag) == CFBooleanGetTypeID() {
            playable.godotTilt = flag.boolValue
        }
        return playable
    }
}


extension MiniGameRuntime {
    public func admitsInput(in row: [String: Any], minimum: Int) -> Bool {
        guard minimum == 12 || minimum == Self.tilt.rawValue || minimum == Self.face.rawValue else {
            return row["phoneTilt"] == nil && row["faceMotion"] == nil
        }
        guard let id = row["id"] as? String, let raw = try? JSONSerialization.data(withJSONObject: row),
              let game = try? GameCatalog.messageGame(raw, id: id, room: false, runtime: self) else { return false }
        return game.minRuntime == minimum && (game.phoneTilt || game.faceMotion != nil)
    }
}
