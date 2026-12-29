import CryptoKit
import Foundation
import Testing
@testable import MiniGameCatalog

private func nextFiles(_ runtime: MiniGameRuntime, asset: Data = Data([1, 2, 3])) throws -> [String: Data] {
    let modules = ["math", "resources"]
    var files = ["game.js": Data("{}".utf8), "godot.js": Data("{}".utf8)]
    for name in modules { files["toyNext/\(name).js"] = Data("{}".utf8) }
    files["assets/model.bin"] = asset
    files["game.json"] = try JSONSerialization.data(withJSONObject: [
        "requiresSDK": runtime.sdkVersion!, "sdkModules": modules,
        "assets": [["path": "assets/model.bin", "bytes": asset.count, "type": "application/octet-stream"]]
    ])
    return files
}

private func nextPack(_ files: [String: Data]) throws -> Data {
    let keys = files.keys.sorted()
    var data = try JSONSerialization.data(withJSONObject: ["format": 1, "id": "sample", "files": keys.map { ["path": $0, "bytes": files[$0]!.count] }])
    data.append(10)
    for key in keys { data.append(files[key]!) }
    return data
}

private func nextListing(_ data: Data, runtime: Int) throws -> Data {
    try JSONSerialization.data(withJSONObject: ["etag": String(repeating: "a", count: 32), "games": [[
        "id": "sample", "creator": "system", "genre": "arcade", "version": 1, "minRuntime": runtime,
        "minPlayers": 1, "maxPlayers": 1, "bytes": data.count, "copy": ["en": ["Sample", "Tap to play."]],
        "sha256": SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    ]]])
}

@Test func nextRuntimesAreOptInAndKeepTheirExactSDK() throws {
    for runtime in [MiniGameRuntime.sdk13, .sdk14, .sdk15, .sdk20] {
        let bytes = try nextPack(nextFiles(runtime))
        let list = try nextListing(bytes, runtime: runtime.rawValue)
        #expect(try GameCatalog.index(list).games.isEmpty)
        let game = try #require(GameCatalog.index(list, runtime: .sdk20).games.first)
        #expect(game.runtime == runtime)
        let play = try GameCatalog.unpack(bytes, for: game)
        #expect(play.assets["assets/model.bin"]?.bytes == 3)
        #expect(runtime.sdkVersion == [4: "1.3", 5: "1.4", 6: "1.5", 7: "2.0"][runtime.rawValue])
    }
    let future = try nextListing(Data([1]), runtime: 8)
    #expect(try GameCatalog.index(future, runtime: .sdk20).newerGameIDs == ["sample"])
    #expect(try GameCatalog.index(future, runtime: .host21).games.isEmpty)
    #expect(!MiniGameRuntime.sdk20.supports(minRuntime: 8, packRuntime: 1))
    #expect(MiniGameRuntime.host21.supports(minRuntime: 8, packRuntime: 1))
    #expect(!MiniGameRuntime.host21.supports(minRuntime: 8, packRuntime: 8))
    #expect(!MiniGameRuntime.host21.supports(minRuntime: 7, packRuntime: 8))
}

@Test func largeAssetsAreOnlyAvailableToNewRuntimeGames() throws {
    let bytes = try nextPack(nextFiles(.sdk13, asset: Data(repeating: 0, count: 9 * 1024 * 1024)))
    let list = try nextListing(bytes, runtime: 4)
    let game = try #require(GameCatalog.index(list, runtime: .sdk13).games.first)
    #expect(try GameCatalog.unpack(bytes, for: game).assets["assets/model.bin"]?.bytes == 9 * 1024 * 1024)
    for runtime in 1...3 {
        #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.index(nextListing(bytes, runtime: runtime), runtime: .sdk20) }
    }
}

@Test func newRuntimeRejectsUndeclaredMixedAndOversizedFiles() throws {
    let original = try nextFiles(.sdk13)
    var invalid = [[String: Data]]()
    for path in ["toy12/math.js", "toyNext/extra.js", "lobby.js", "table-client.js", "assets/unlisted.bin"] {
        var files = original
        files[path] = Data([1])
        invalid.append(files)
    }
    var large = original
    large["game.js"] = Data(repeating: 32, count: 1024 * 1024 + 1)
    invalid.append(large)
    for config in [
        #"{"requiresSDK":"1.4","sdkModules":["math","resources"],"assets":[]}"#,
        #"{"requiresSDK":"1.3","sdkModules":["resources","math"],"assets":[]}"#,
        #"{"requiresSDK":"1.3","sdkModules":["math","resources"],"assets":[{"path":"assets/model.bin","bytes":true,"type":"application/octet-stream"}]}"#,
        #"{"requiresSDK":"1.3","sdkModules":["math","resources"],"assets":[{"path":"assets/model.bin","bytes":3,"type":"image/png"}]}"#
    ] {
        var files = original
        files["game.json"] = Data(config.utf8)
        invalid.append(files)
    }
    for files in invalid {
        let bytes = try nextPack(files)
        let game = try #require(GameCatalog.index(nextListing(bytes, runtime: 4), runtime: .sdk13).games.first)
        #expect(throws: CatalogError.package) { try GameCatalog.unpack(bytes, for: game) }
    }
}

@Test func nativeResourceHeadersAreCheckedBeforeDecode() throws {
    let png = try #require(Data(base64Encoded: "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="))
    #expect(validPackAsset("assets/a.png", png))
    #expect(!validPackAsset("assets/a.png", png.dropLast()))
    var bomb = png
    bomb.replaceSubrange(16..<20, with: [0x7f, 0xff, 0xff, 0xff])
    #expect(!validPackAsset("assets/a.png", bomb))
    for name in ["png", "jpg", "webp", "mp3", "wav"] { #expect(!validPackAsset("assets/a.\(name)", Data("bad".utf8))) }
    #expect(!validPackAsset("assets/a.bin", Data("glTFbad".utf8)))
    #expect(validPackAsset("assets/a.bin", Data([1])))
}

private func linkedBudgetFiles(bytes: Int = 8 * 1024 * 1024, entries: Int = 256) throws -> [String: Data] {
    var files = try nextFiles(.sdk13)
    var padding = [String]()
    while files.count < entries {
        let path = "support/f\(padding.count)." + (padding.count.isMultiple(of: 2) ? "json" : "js")
        files[path] = Data("{}".utf8)
        padding.append(path)
    }
    var remaining = bytes - files.filter { $0.key.hasSuffix(".js") || $0.key.hasSuffix(".json") }.values.reduce(0) { $0 + $1.count }
    for path in padding where remaining > 0 {
        let count = min(1024 * 1024 - files[path]!.count, remaining)
        files[path]!.append(Data(repeating: 32, count: count))
        remaining -= count
    }
    #expect(remaining == 0)
    return files
}

@Test func linkedCodeUsesTheWireBudgetAndFullFileTable() throws {
    let files = try linkedBudgetFiles()
    let code = files.filter { $0.key.hasSuffix(".js") || $0.key.hasSuffix(".json") }
    #expect(files.count == 256 && code.count > 96)
    #expect(code.values.reduce(0) { $0 + $1.count } == 8 * 1024 * 1024)
    let bytes = try nextPack(files)
    let game = try #require(GameCatalog.index(nextListing(bytes, runtime: 4), runtime: .sdk13).games.first)
    #expect(try GameCatalog.unpack(bytes, for: game).files.count == 256)
    let validManifest = try #require(JSONSerialization.jsonObject(with: files["game.json"]!) as? [String: Any])
    #expect(MiniGameRuntime.sdk13.accepts(validManifest, files: files))
    for invalid in [try linkedBudgetFiles(bytes: 8 * 1024 * 1024 + 1), try linkedBudgetFiles(entries: 257)] {
        let bytes = try nextPack(invalid)
        let game = try #require(GameCatalog.index(nextListing(bytes, runtime: 4), runtime: .sdk13).games.first)
        #expect(throws: CatalogError.package) { try GameCatalog.unpack(bytes, for: game) }
    }
    let oversized = try linkedBudgetFiles(bytes: 8 * 1024 * 1024 + 1)
    let manifest = try #require(JSONSerialization.jsonObject(with: oversized["game.json"]!) as? [String: Any])
    #expect(!MiniGameRuntime.sdk13.accepts(manifest, files: oversized))
}

@Test func hostMinimumCannotChangeThePackageOrBypassAnUpdate() throws {
    let bytes = try nextPack(nextFiles(.sdk13))
    let old = try nextListing(bytes, runtime: 4)
    let game = try #require(GameCatalog.index(old, runtime: .current).games.first)
    #expect(game.runtime == .sdk13 && game.minRuntime == 7)
    var row = try #require((JSONSerialization.jsonObject(with: old) as? [String: Any])?["games"] as? [[String: Any]]).first!
    row["packRuntime"] = 4
    row["minRuntime"] = 7
    let ticket = try JSONSerialization.data(withJSONObject: ["game": row, "url": "https://example.com/sample"])
    let admitted = try GameCatalog.ticket(ticket, plainHTTP: false, runtime: .current)
    #expect(admitted.game == game)
    #expect(try GameCatalog.unpack(bytes, for: admitted.game).game.runtime == .sdk13)
    row["minRuntime"] = 8
    let upgraded = try JSONSerialization.data(withJSONObject: ["game": row, "url": "https://example.com/sample"])
    #expect(try GameCatalog.ticket(upgraded, plainHTTP: false, runtime: .current).game.runtime == .sdk13)
    #expect(throws: GameRuntimeUpdate(minimum: 8, installed: .sdk20)) {
        try GameCatalog.ticket(upgraded, plainHTTP: false, runtime: .sdk20)
    }
    let message = try JSONSerialization.data(withJSONObject: row)
    #expect(try GameCatalog.messageGame(message, id: "sample", room: false, runtime: .sdk20) == nil)
    #expect(try GameCatalog.messageGame(message, id: "sample", room: false, runtime: .host21)?.minRuntime == 8)
    row["minRuntime"] = 9
    let speech = try JSONSerialization.data(withJSONObject: row)
    #expect(MiniGameRuntime.current.sdkVersion == "2.4")
    #expect(!MiniGameRuntime.current.supports(minRuntime: 9, packRuntime: 9))
    #expect(try GameCatalog.messageGame(speech, id: "sample", room: false, runtime: .host21) == nil)
    #expect(try GameCatalog.messageGame(speech, id: "sample", room: false, runtime: .current)?.minRuntime == 9)
    row["minRuntime"] = 12
    let denied = try JSONSerialization.data(withJSONObject: ["game": row])
    #expect(throws: GameRuntimeUpdate(minimum: 12)) {
        try GameCatalog.ticket(denied, plainHTTP: false, runtime: .current)
    }
    let listing = try JSONSerialization.data(withJSONObject: ["etag": String(repeating: "a", count: 32), "games": [row]])
    let hidden = try GameCatalog.index(listing, runtime: .current)
    #expect(hidden.games.isEmpty && hidden.newerGameIDs == ["sample"])
    var future = admitted.game
    future.minRuntime = 12
    #expect(throws: GameRuntimeUpdate(minimum: 12)) { try GameCatalog.unpack(bytes, for: future) }
    row["packRuntime"] = 13
    let bad = try JSONSerialization.data(withJSONObject: ["game": row, "url": "https://example.com/sample"])
    #expect(throws: CatalogError.invalidCatalog) { try GameCatalog.ticket(bad, plainHTTP: false, runtime: .current) }
}

@Test func onlyAFirstPartyPackThatNeedsTheCameraHostGetsTheCamera() throws {
    var files = try nextFiles(.sdk20)
    var manifest = try #require(JSONSerialization.jsonObject(with: files["game.json"]!) as? [String: Any])
    manifest["camera"] = true
    files["game.json"] = try JSONSerialization.data(withJSONObject: manifest)
    let bytes = try nextPack(files)
    var row = try #require((JSONSerialization.jsonObject(with: nextListing(bytes, runtime: 7)) as? [String: Any])?["games"] as? [[String: Any]]).first!
    row["packRuntime"] = 7
    for (minimum, camera) in [(7, false), (10, false), (11, true)] {
        row["minRuntime"] = minimum
        let list = try JSONSerialization.data(withJSONObject: ["etag": String(repeating: "a", count: 32), "games": [row]])
        let game = try #require(GameCatalog.index(list, runtime: .current).games.first)
        #expect(try GameCatalog.unpack(bytes, for: game).camera == camera)
        #expect(game.readingLimit == nil)
        #expect(try GameCatalog.index(list, runtime: .godot).games.isEmpty == camera)
    }
}

private func godotFiles() throws -> [String: Data] {
    let pack = Data("GDPC-scene".utf8)
    return ["game.js": Data("'use strict';".utf8), "assets/game.bin": pack, "game.json": try JSONSerialization.data(withJSONObject: [
        "requiresSDK": "2.3", "requiresGodot": "4.6",
        "assets": [["path": "assets/game.bin", "bytes": pack.count, "type": "application/octet-stream"]]
    ])]
}

@Test func godotPacksNeedTheirOwnRevisionAndCarryOneProject() throws {
    let bytes = try nextPack(godotFiles())
    let list = try nextListing(bytes, runtime: 10)
    #expect(try GameCatalog.index(list, runtime: .host22).games.isEmpty)
    let game = try #require(GameCatalog.index(list, runtime: .godot).games.first)
    #expect(game.runtime == .godot && game.minRuntime == 10)
    #expect(try GameCatalog.unpack(bytes, for: game).assets.keys.sorted() == ["assets/game.bin"])
    #expect(!MiniGameRuntime.host22.supports(minRuntime: 10, packRuntime: 10))
    #expect(!MiniGameRuntime.godot.supports(minRuntime: 10, packRuntime: 9))
    #expect(MiniGameRuntime.godot.supports(minRuntime: 7, packRuntime: 7))
    var changed = [[String: Data]]()
    for (path, data) in ["play.js": Data([32]), "assets/more.bin": Data([1]), "assets/game.bin": Data("nope-scene".utf8), "game.js": nil] {
        var files = try godotFiles()
        files[path] = data
        changed.append(files)
    }
    for files in changed {
        let bytes = try nextPack(files)
        let game = try #require(GameCatalog.index(nextListing(bytes, runtime: 10), runtime: .godot).games.first)
        #expect(throws: CatalogError.package) { try GameCatalog.unpack(bytes, for: game) }
    }
}
