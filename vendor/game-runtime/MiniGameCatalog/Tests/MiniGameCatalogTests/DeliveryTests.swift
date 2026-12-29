import CryptoKit
import Foundation
import Testing
@testable import MiniGameCatalog

private let own = "u-0123456789abcdef0123"

private enum Fixture {
    static func pack(_ paths: [String] = ["game.js", "game.json"], id: String = "mango") throws -> Data {
        let files = paths.map { ["path": $0, "bytes": 2] as [String: Any] }
        var bytes = try JSONSerialization.data(withJSONObject: ["format": 1, "files": files, "id": id])
        bytes.append(10)
        for _ in paths { bytes.append(Data("{}".utf8)) }
        return bytes
    }

    static func item(_ pack: Data, id: String = "mango", creator: String = "system", version: Int = 1, genre: String = "aim",
                     count: Int = 1, runtime: Int = 1) -> [String: Any] {
        let hash = SHA256.hash(data: pack).map { String(format: "%02x", $0) }.joined()
        return [
            "id": id, "creator": creator, "version": version, "latestVersion": version, "minPlayers": count, "maxPlayers": count,
            "genre": genre, "icon": creator == "user" ? NSNull() : "AQ==", "bytes": pack.count, "sha256": hash, "minRuntime": runtime,
            "copy": ["en": ["Mango", "Tap"]], "updatedAt": "2026-12-15T08:00:00.000Z"
        ]
    }

    static func list(_ items: [[String: Any]], etag: String = String(repeating: "a", count: 32)) throws -> Data {
        try JSONSerialization.data(withJSONObject: ["etag": etag, "games": items])
    }

    static func list(_ pack: Data, etag: String = String(repeating: "a", count: 32), id: String = "mango", creator: String = "system",
                     genre: String = "aim", count: Int = 1, runtime: Int = 1, duplicate: Bool = false) throws -> Data {
        let entry = item(pack, id: id, creator: creator, genre: genre, count: count, runtime: runtime)
        return try list(duplicate ? [entry, entry] : [entry], etag: etag)
    }

    static func ticket(_ item: [String: Any], url: String = "https://packs.example/a.pack") throws -> Data {
        try JSONSerialization.data(withJSONObject: ["game": item, "url": url, "expiresAt": "2026-12-15T08:10:00.000Z"])
    }
}

private actor Service {
    var listing: Data
    var tickets = [String: Data]()
    var packs = [String: Data]()
    var disconnected = false
    var etags = [String?]()
    var plays = [String]()
    var downloads = 0

    init(_ listing: Data) { self.listing = listing }
    func update(_ data: Data) { listing = data }
    func offer(_ id: String, version: Int, ticket: Data?, pack: Data? = nil, url: String = "https://packs.example/a.pack") {
        tickets["\(id)/\(version)"] = ticket
        if let pack { packs[url] = pack }
    }
    func goOffline() { disconnected = true }

    func list(_ etag: String?) throws -> Data {
        if disconnected { throw URLError(.notConnectedToInternet) }
        etags.append(etag)
        return listing
    }

    func play(_ id: String, _ version: Int?) throws -> Data {
        if disconnected { throw URLError(.notConnectedToInternet) }
        plays.append("\(id)/\(version ?? 0)")
        guard let ticket = tickets["\(id)/\(version ?? 0)"] else { throw CatalogError.missing }
        return ticket
    }

    func fetch(_ url: URL) throws -> Data {
        if disconnected { throw URLError(.notConnectedToInternet) }
        guard let pack = packs[url.absoluteString] else { throw CatalogError.missing }
        downloads += 1
        return pack
    }

    nonisolated func source(_ scope: String = "alice", plainHTTP: Bool = false) -> GameSource {
        GameSource(scope: scope, plainHTTP: plainHTTP, list: { try await self.list($0) }, play: { try await self.play($0, $1) })
    }
}

@Test func listingAndPermissions() throws {
    let bytes = try Fixture.pack()
    let index = try GameCatalog.index(Fixture.list(bytes))
    #expect(index.visible(grants: ["solo"]).map(\.id) == ["mango"])
    #expect(index.visible(grants: ["five"]).isEmpty)
    #expect(index.games[0].label(language: "unknown").title == "Mango")
    #expect(index.games[0].isSystem && index.games[0].version == 1)
    #expect(MiniGame.language(Locale(identifier: "zh_TW")) == "zh-Hant")
    #expect(MiniGame.language(Locale(identifier: "zh_CN")) == "zh-Hans")
    #expect(try GameCatalog.index(Fixture.list(bytes, runtime: 2)).games.isEmpty)
    let room = try GameCatalog.index(Fixture.list(bytes, id: "sketch", genre: "room", count: 2))
    #expect(room.visible(grants: ["solo"]).isEmpty)
    #expect(room.visible(grants: ["sketch"]).count == 1)
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.index(Fixture.list(bytes, etag: "short")) }
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.index(Fixture.list(bytes, id: "../x")) }
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.index(Fixture.list(bytes, duplicate: true)) }
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.index(Fixture.list(bytes, genre: "room")) }
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.index(Fixture.list(bytes, count: 3)) }
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.index(Fixture.list(bytes, id: "five")) }
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.index(Fixture.list(bytes, id: own)) }
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.index(Fixture.list(bytes, creator: "admin")) }
    #expect(throws: CatalogError.size) { try GameCatalog.index(Data(count: GameCatalog.indexLimit + 1)) }
    let unchanged = try JSONSerialization.data(withJSONObject: ["etag": String(repeating: "b", count: 32), "unchanged": true])
    #expect(try GameCatalog.unchanged(unchanged) == String(repeating: "b", count: 32))
    #expect(try GameCatalog.unchanged(Fixture.list(bytes)) == nil)
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.index(unchanged) }
}

@Test func manyCoversFitTheAccountListButSingleGameLimitsStillApply() throws {
    let bytes = try Fixture.pack()
    let cover = Data(repeating: 42, count: 48 * 1024)
    let items = (0..<33).map { number in
        var item = Fixture.item(bytes, id: "game-\(number)")
        item["icon"] = cover.base64EncodedString()
        return item
    }
    let list = try Fixture.list(items)
    #expect(list.count > 2 * 1024 * 1024)
    let index = try GameCatalog.index(list)
    #expect(index.games.count == items.count)
    #expect(index.games.last?.icon == cover)
    let padding = Data(repeating: 32, count: 2 * 1024 * 1024)
    let ticket = try Fixture.ticket(items[0]) + padding
    #expect(throws: CatalogError.size) { try GameCatalog.ticket(ticket, plainHTTP: false) }
    let message = try JSONSerialization.data(withJSONObject: items[0]) + padding
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.messageGame(message, id: "game-0", room: false) }
}

@Test func onlyOfficialGamesAreEligibleForTheShelf() throws {
    let bytes = try Fixture.pack(id: own)
    let mixed = try GameCatalog.index(Fixture.list([Fixture.item(try Fixture.pack()), Fixture.item(bytes, id: own, creator: "user", version: 3)]))
    #expect(mixed.games.map(\.id) == ["mango"])
    #expect(mixed.visible(grants: ["solo", own]).map(\.id) == ["mango"])
    #expect(mixed.newerGameIDs.isEmpty)
    let mine = try GameCatalog.ticket(Fixture.ticket(Fixture.item(bytes, id: own, creator: "user", version: 3)), plainHTTP: false).game
    #expect(mine.creator == .user && mine.version == 3 && mine.icon == nil && !mine.isSystem)
    let system = mixed.games[0]
    #expect(system.isSystem)
    for (id, creator) in [(own, MiniGame.Creator.system), ("u-short", .system), ("mango", .user)] {
        let forged = MiniGame(id: id, creator: creator, version: 1, genre: .aim, icon: nil, minPlayers: 1, maxPlayers: 1,
                              bytes: 1, sha256: system.sha256, copy: ["en": ["A", "B"]])
        #expect(!forged.isSystem)
    }
    #expect(MiniGame.isUserID(own) && !MiniGame.isUserID("u-0123456789ABCDEF0123") && !MiniGame.isUserID("orbit"))
    for (id, creator) in [("mango", "user"), (own, "system"), ("u-1", "user")] {
        #expect(throws: CatalogError.invalidCatalog) {
            try GameCatalog.ticket(Fixture.ticket(Fixture.item(bytes, id: id, creator: creator)), plainHTTP: false)
        }
    }
}

@Test func aTicketNamesASafeAddress() throws {
    let item = Fixture.item(try Fixture.pack())
    #expect(try GameCatalog.ticket(Fixture.ticket(item), plainHTTP: false).url.absoluteString == "https://packs.example/a.pack")
    #expect(try GameCatalog.ticket(Fixture.ticket(item, url: "http://127.0.0.1:3043/a.pack"), plainHTTP: true).url.port == 3043)
    #expect(try GameCatalog.ticket(Fixture.ticket(item, url: "https://packs.example/a.pack?X-Amz-Signature=abc"), plainHTTP: true).game.id == "mango")
    for url in ["http://packs.example/a.pack", "file:///a.pack", "impo-game://a/a.pack", "https://user:secret@packs.example/a.pack",
                "https:///a.pack", "/a.pack", ""] {
        #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.ticket(Fixture.ticket(item, url: url), plainHTTP: false) }
    }
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.ticket(Fixture.ticket(item, url: "ftp://packs.example/a.pack"), plainHTTP: true) }
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.ticket(Fixture.ticket(Fixture.item(try Fixture.pack(), runtime: 2)), plainHTTP: false) }
}

@Test func newerGameIsDistinctFromRemovedAndPlayableGames() throws {
    let bytes = try Fixture.pack()
    let future = try GameCatalog.index(Fixture.list(bytes, runtime: 2))
    #expect(future.newerGameIDs == ["mango"])
    #expect(future.visible(grants: ["solo"]).isEmpty)
    #expect(!future.newerGameIDs.contains("absent"))
    let current = try GameCatalog.index(Fixture.list(bytes))
    #expect(current.newerGameIDs.isEmpty)
    #expect(current.games.map(\.id) == ["mango"])
}

@Test func messageGameOpensWithoutListingItAndVerifiesThePack() async throws {
    let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    let store = GameStore(root: root)
    let data = try Fixture.pack(id: "xiangqi")
    var item = Fixture.item(data, id: "xiangqi")
    item["agent"] = true
    let listing = try JSONSerialization.data(withJSONObject: item)
    let loaded = try await store.openMessage(id: "xiangqi", room: false, listing: listing, pack: data)
    #expect(loaded?.game.agent == true)
    #expect(!FileManager.default.fileExists(atPath: root.path))
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.messageGame(listing, id: "chess", room: false) }
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.messageGame(listing, id: "xiangqi", room: true) }
    let ownListing = try JSONSerialization.data(withJSONObject: Fixture.item(data, id: own, creator: "user"))
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.messageGame(ownListing, id: own, room: false) }
    let newer = try JSONSerialization.data(withJSONObject: Fixture.item(data, id: "xiangqi", runtime: 2))
    #expect(try GameCatalog.messageGame(newer, id: "xiangqi", room: false) == nil)
    await #expect(throws: CatalogError.integrity) {
        try await store.openMessage(id: "xiangqi", room: false, listing: listing, pack: Data(count: data.count))
    }
}

@Test func validateWholePackageBeforeLaunch() throws {
    let data = try Fixture.pack(["game.js", "game.json", "a/pic.png"])
    let item = try GameCatalog.index(Fixture.list(data)).games[0]
    #expect(try GameCatalog.unpack(data, for: item).files["a/pic.png"] == Data("{}".utf8))
    #expect(throws: CatalogError.size) { try GameCatalog.unpack(data.dropLast(), for: item) }
    var altered = data
    altered[altered.count-1] = 2
    #expect(throws: CatalogError.integrity) { try GameCatalog.unpack(altered, for: item) }
    for payload in [
        try Fixture.pack(id: "another"), try Fixture.pack(["game.js", "game.json", "../secret.js"]),
        try Fixture.pack(["game.js", "game.json", "/lib.js"]), try Fixture.pack(["game.js", "game.json", "a.dylib"]),
        try Fixture.pack(["game.js", "game.json", "GAME.js"]), try Fixture.pack(["game.json"]),
        try Fixture.pack(["game.js", "game.json", "wxfile://usr/hello.js"]), data + Data([0])
    ] {
        let game = try GameCatalog.index(Fixture.list(payload)).games[0]
        #expect(throws: CatalogError.package) { try GameCatalog.unpack(payload, for: game) }
    }
}

@Test func refreshReuseRepairOfflineAndDelist() async throws {
    let raw = try Fixture.pack()
    let first = try Fixture.list(raw)
    let net = Service(first)
    try await net.offer("mango", version: 1, ticket: Fixture.ticket(Fixture.item(raw)), pack: raw)
    let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: root) }
    let store = GameStore(root: root) { url, _ in try await net.fetch(url) }
    let fresh = try await store.refresh(from: net.source())
    let game = fresh.games[0]
    #expect(await net.downloads == 0)
    _ = try await store.load(game, from: net.source())
    _ = try await store.load(game, from: net.source())
    #expect(await store.installed([game]) == Set(["mango"]))
    #expect(await net.downloads == 1)
    #expect(await net.plays == ["mango/1"])
    try Data(repeating: 0, count: raw.count).write(to: root.appendingPathComponent(game.sha256 + ".pack"))
    _ = try await store.load(game, from: net.source())
    #expect(await net.downloads == 2)
    await net.update(try JSONSerialization.data(withJSONObject: ["etag": fresh.etag, "unchanged": true]))
    let same = try await store.refresh(from: net.source())
    #expect(same.games == fresh.games && !same.offline)
    #expect(await net.etags == [nil, fresh.etag])
    await #expect(throws: CatalogError.stale) { try await store.load(game, from: net.source("bob")) }
    await net.update(try Fixture.list(raw, etag: String(repeating: "c", count: 32), runtime: 2))
    #expect(try await store.refresh(from: net.source()).games.isEmpty)
    await #expect(throws: CatalogError.stale) { try await store.load(game, from: net.source()) }
    #expect(await store.installed([game]).isEmpty)
    await net.update(first)
    _ = try await store.refresh(from: net.source())
    _ = try await store.load(game, from: net.source())
    await net.goOffline()
    let reopened = GameStore(root: root) { url, _ in try await net.fetch(url) }
    let previous = try await reopened.refresh(from: net.source())
    #expect(previous.offline)
    #expect(try await reopened.load(previous.games[0], from: net.source()).id == game.id)
    await #expect(throws: URLError.self) { try await reopened.refresh(from: net.source("bob")) }
}

@Test func aSystemPackMustMatchTheList() async throws {
    let raw = try Fixture.pack()
    let other = try Fixture.pack(["game.js", "game.json", "b.js"])
    let net = Service(try Fixture.list(raw))
    let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: root) }
    let store = GameStore(root: root) { url, _ in try await net.fetch(url) }
    let game = try await store.refresh(from: net.source()).games[0]
    await #expect(throws: CatalogError.missing) { try await store.load(game, from: net.source()) }
    try await net.offer("mango", version: 1, ticket: Fixture.ticket(Fixture.item(other)), pack: other)
    await #expect(throws: CatalogError.stale) { try await store.load(game, from: net.source()) }
    try await net.offer("mango", version: 1, ticket: Fixture.ticket(Fixture.item(raw)), pack: other)
    await #expect(throws: CatalogError.size) { try await store.load(game, from: net.source()) }
    try await net.offer("mango", version: 1, ticket: Fixture.ticket(Fixture.item(raw), url: "http://packs.example/a.pack"), pack: raw)
    await #expect(throws: CatalogError.invalidCatalog) { try await store.load(game, from: net.source()) }
    #expect(await net.downloads == 1)
    #expect(await store.installed([game]).isEmpty)
}

@Test func aPersonsGameAsksTheServerBeforeEveryLaunch() async throws {
    let system = try Fixture.pack()
    let one = try Fixture.pack(id: own)
    let two = try Fixture.pack(["game.js", "game.json", "more.js"], id: own)
    let three = try Fixture.pack(["game.js", "game.json", "more.js", "last.js"], id: own)
    let net = Service(try Fixture.list(system))
    try await net.offer("mango", version: 1, ticket: Fixture.ticket(Fixture.item(system), url: "https://packs.example/s.pack"),
                    pack: system, url: "https://packs.example/s.pack")
    try await net.offer(own, version: 1, ticket: Fixture.ticket(Fixture.item(one, id: own, creator: "user", version: 1)), pack: one)
    try await net.offer(own, version: 2, ticket: Fixture.ticket(Fixture.item(two, id: own, creator: "user", version: 2), url: "https://packs.example/b.pack"),
                    pack: two, url: "https://packs.example/b.pack")
    let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: root) }
    let store = GameStore(root: root) { url, _ in try await net.fetch(url) }
    let shelf = try await store.refresh(from: net.source()).games[0]
    _ = try await store.load(shelf, from: net.source())
    let first = try await store.play(id: own, version: 1, from: net.source())
    #expect(first.game.version == 1 && first.files.count == 2)
    #expect(try await store.play(id: own, version: 2, from: net.source()).files.count == 3)
    #expect(try await store.play(id: own, version: 1, from: net.source()).game == first.game)
    #expect(await net.downloads == 3)
    #expect(await net.plays == ["mango/1", own + "/1", own + "/2", own + "/1"])
    #expect(await store.installed([shelf]) == Set(["mango"]))
    _ = try await store.refresh(from: net.source())
    _ = try await store.play(id: own, version: 1, from: net.source())
    #expect(await net.downloads == 3)
    await net.offer(own, version: 1, ticket: nil)
    await #expect(throws: CatalogError.missing) { try await store.play(id: own, version: 1, from: net.source()) }
    try await net.offer(own, version: 1, ticket: Fixture.ticket(Fixture.item(two, id: own, creator: "user", version: 2)))
    await #expect(throws: CatalogError.invalidCatalog) { try await store.play(id: own, version: 1, from: net.source()) }
    try await net.offer(own, version: 2, ticket: Fixture.ticket(Fixture.item(three, id: own, creator: "user", version: 2)), pack: two)
    await #expect(throws: CatalogError.size) { try await store.play(id: own, version: 2, from: net.source()) }
    let before = await net.plays.count
    await #expect(throws: CatalogError.missing) { try await store.play(id: "mango", version: 1, from: net.source()) }
    await #expect(throws: CatalogError.missing) { try await store.play(id: own, version: 0, from: net.source()) }
    #expect(await net.plays.count == before)
    await net.goOffline()
    await #expect(throws: URLError.self) { try await store.play(id: own, version: 1, from: net.source()) }
}

@Test func settlementAcceptsOneScoreAndNoIdentities() {
    var round = GameRound()
    for input: [AnyHashable: Any] in [
        ["score": -2], ["score": 2.5], ["score": "15"], ["score": true], ["score": 1_000_000_000],
        ["score": 5, "owner": "other"], ["score": 7, "text": "inject"], ["user": "not the player"]
    ] {
        #expect(round.finish(input) == nil)
    }
    #expect(round.finish(["score": 0]) == 0)
    #expect(round.finish(["score": 42]) == nil)
    #expect(round.score == 0)
}

private func runtimePack(_ config: String, files: [String]) throws -> Data {
    let entries = ["game.js", "game.json"] + files
    let index = entries.map { ["path": $0, "bytes": $0 == "game.json" ? config.utf8.count : 2] as [String: Any] }
    var data = try JSONSerialization.data(withJSONObject: ["format": 1, "files": index, "id": "mango"])
    data.append(10)
    for entry in entries { data.append(Data((entry == "game.json" ? config : "{}").utf8)) }
    return data
}

@Test func runtimeSelectionIsExplicitAndTheGameKeepsItsOwnVersion() async throws {
    let pack = try runtimePack(#"{"requiresSDK":"1.2","sdkModules":["math"]}"#, files: ["godot.js", "toy12/math.js"])
    let list = try Fixture.list((1...4).map { Fixture.item(pack, id: "g\($0)", runtime: $0) })
    #expect(try GameCatalog.index(list).games.map(\.id) == ["g1"])
    #expect(try GameCatalog.index(list, runtime: .sdk11).games.map(\.id) == ["g1", "g2"])
    let available = try GameCatalog.index(list, runtime: .sdk12)
    #expect(available.games.map(\.runtime.sdkVersion) == [nil, "1.1", "1.2"])
    #expect(available.newerGameIDs == ["g4"])
    let listing = try JSONSerialization.data(withJSONObject: Fixture.item(pack, runtime: 3))
    let store = GameStore(root: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
    #expect(try await store.openMessage(id: "mango", room: false, listing: listing, pack: pack) == nil)
    #expect(try await store.openMessage(id: "mango", room: false, listing: listing, pack: pack, runtime: .sdk11) == nil)
    let play = try await store.openMessage(id: "mango", room: false, listing: listing, pack: pack, runtime: .sdk12)
    #expect(play?.game.runtime == .sdk12)
    let corrupted = Data(repeating: 0, count: pack.count)
    await #expect(throws: CatalogError.integrity) {
        try await store.openMessage(id: "mango", room: false, listing: listing, pack: corrupted, runtime: .sdk12)
    }
}

@Test func runtimeRejectsMixedPacksBeforeLaunch() throws {
    let v11 = #"{"requiresSDK":"1.1"}"#
    let v12 = #"{"requiresSDK":"1.2","sdkModules":["math"]}"#
    let linked = ["godot.js", "toy12/math.js"]
    func unpack(_ version: Int, _ config: String, _ paths: [String]) throws -> MiniGameRuntime {
        let pack = try runtimePack(config, files: paths)
        let game = try GameCatalog.index(Fixture.list(pack, runtime: version), runtime: .sdk12).games[0]
        return try GameCatalog.unpack(pack, for: game).game.runtime
    }
    #expect(try unpack(1, "{}", []) == .legacy)
    #expect(try unpack(2, v11, ["godot.js"]) == .sdk11)
    #expect(try unpack(3, v12, linked) == .sdk12)
    let failures = [
        (1, v11, ["godot.js"]), (2, v11, []), (2, v12, linked), (2, v11, linked),
        (3, v11, linked), (3, v12, ["godot.js"]), (3, v12, ["toy12/math.js"]),
        (3, v12, linked + ["toy12/extra.js"]), (3, v12, linked + ["lobby.js"]),
        (3, #"{"requiresSDK":"1.2","sdkModules":["math","math"]}"#, linked),
        (3, #"{"requiresSDK":"1.2","sdkModules":["math","random"]}"#, linked + ["toy12/random.js"]),
        (3, #"{"requiresSDK":"1.2","sdkModules":["math","../x"]}"#, linked)
    ]
    for (version, config, paths) in failures {
        #expect(throws: CatalogError.package) { try unpack(version, config, paths) }
    }
    var table = Fixture.item(try Fixture.pack(), runtime: 3)
    table["agent"] = true
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.index(Fixture.list([table]), runtime: .sdk12) }
}

@Test func runtimeCatalogAndTicketsStayBoundToTheSource() async throws {
    let classic = try Fixture.pack()
    let pack = try runtimePack(#"{"requiresSDK":"1.1"}"#, files: ["godot.js"])
    let first = try Fixture.list(classic, id: "first")
    let second = try Fixture.list(pack, runtime: 2)
    let service = Service(first)
    let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: root) }
    let store = GameStore(root: root) { url, _ in try await service.fetch(url) }
    let before = service.source()
    let current = GameSource(scope: before.scope, plainHTTP: false, runtime: .sdk12, list: before.list, play: before.play)
    _ = try await store.refresh(from: before)
    let unavailable = GameSource(scope: before.scope, plainHTTP: false, runtime: .sdk12,
                                 list: { _ in throw CatalogError.unavailable }, play: before.play)
    #expect(try await store.refresh(from: unavailable).games.first?.id == "first")
    await service.update(second)
    let game = try await store.refresh(from: current).games[0]
    try await service.offer("mango", version: 1, ticket: Fixture.ticket(Fixture.item(pack)), pack: pack)
    await #expect(throws: GameRuntimeUpdate.self) { try await store.load(game, from: before) }
    await #expect(throws: CatalogError.stale) { try await store.load(game, from: current) }
    #expect(await service.downloads == 0)
    try await service.offer("mango", version: 1, ticket: Fixture.ticket(Fixture.item(pack, runtime: 2)), pack: pack)
    #expect(try await store.load(game, from: current).game.runtime == .sdk11)
    await service.goOffline()
    #expect(try await store.refresh(from: before).games.first?.id == "first")
    #expect(try await store.refresh(from: current).games.first?.runtime == .sdk11)
    #expect(try await store.load(game, from: current).game.runtime == .sdk11)
    #expect(await service.downloads == 1)
}
