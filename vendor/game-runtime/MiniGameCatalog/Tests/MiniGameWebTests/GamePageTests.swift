import Foundation
import Testing
#if canImport(WebKit)
import WebKit
#endif
@testable import MiniGameWeb

private let origin = "impo-game://g0123456789abcdef0123456789abcdef"
private let page = GamePage(origin: origin, files: [
    "game.js": Data("require('./play');".utf8),
    "play.js": Data("\u{FEFF}module.exports = '</script>';".utf8),
    "game.json": Data("{\"title\":\"Tofu\"}".utf8),
    "art/tofu.png": Data([1, 2, 3]),
    "sound.mp3": Data([4])
], runtime: Data("runtime".utf8), bridge: Data("bridge".utf8), launch: "{\"options\":{}}")

private func body(_ path: String, method: String? = "GET") -> GamePage.Served { page.serve(origin + path, method: method) }
private func text(_ path: String) -> String { String(decoding: body(path).body, as: UTF8.self) }

@Test func bootPageLoadsTheBridgeAndEveryModuleBeforeBootAndCarriesThePolicy() throws {
    let served = body("/")
    #expect(served.status == 200)
    #expect(served.mime == "text/html")
    let html = String(decoding: served.body, as: UTF8.self)
    let scripts = html.matches(of: /<script src="([^"]+)"><\/script>/).map { String($0.1) }
    #expect(scripts == ["/bridge.js", "/launch.js", "/runtime.js", "/m/game.js", "/m/game.json", "/m/play.js", "/boot.js"])
    #expect(!html.contains("<link") && !html.contains("<style") && !html.contains("<iframe"))
    let policy = try #require(served.headers["Content-Security-Policy"])
    let directives = policy.components(separatedBy: "; ")
    for rule in ["default-src 'none'", "script-src 'self'", "style-src 'none'", "connect-src https: wss:",
                 "img-src 'self' data: blob: https:", "media-src 'self' data: blob: https:", "font-src 'self' https:",
                 "frame-src 'none'", "child-src 'none'", "worker-src 'none'", "object-src 'none'", "base-uri 'none'",
                 "form-action 'none'", "sandbox allow-scripts", "require-trusted-types-for 'script'", "trusted-types 'none'"] {
        #expect(directives.contains(rule), "\(rule)")
    }
    #expect(!policy.contains("unsafe") && !policy.contains("allow-same-origin"))
    #expect(served.headers["Permissions-Policy"]?.contains("geolocation=()") == true)
    #expect(served.headers["Referrer-Policy"] == "no-referrer")
    #expect(served.headers["Cache-Control"] == "no-store")
}

@Test func contentRulesPermitSecureGameRequestsButNoRemoteCodeOrDocuments() throws {
    let json = try JSONSerialization.jsonObject(with: Data(GamePage.contentRules.utf8))
    let rules = try #require(json as? [[String: [String: Any]]])
    #expect(rules.map { $0["action"]?["type"] as? String } == [
        "block", "ignore-previous-rules", "ignore-previous-rules", "ignore-previous-rules", "block-cookies"
    ])
    let triggers = rules.compactMap { $0["trigger"] }
    try #require(triggers.count == 5)
    #expect(triggers.map { $0["url-filter"] as? String } == [".*", "^impo-game:", "^https:", "^wss:", ".*"])
    #expect(triggers[0]["resource-type"] == nil)
    #expect(triggers[1]["resource-type"] == nil)
    #expect(triggers[2]["resource-type"] as? [String] == ["fetch", "image", "media", "font"])
    #expect(triggers[3]["resource-type"] as? [String] == ["websocket"])
}

@Test func aCameraPageReachesNoServer() throws {
    let camera = GamePage(origin: origin, files: [:], runtime: Data(), bridge: Data(), launch: "{}", assetAccess: true, camera: true)
    let headers = camera.serve(origin + "/", method: "GET").headers
    let policy = try #require(headers["Content-Security-Policy"])
    #expect(!policy.contains("https:") && !policy.contains("wss:"))
    let directives = policy.components(separatedBy: "; ")
    #expect(directives.contains("connect-src " + origin) && directives.contains("sandbox allow-scripts allow-same-origin"))
    #expect(headers["Permissions-Policy"]?.contains("camera=(self)") == true)
    #expect(headers["Permissions-Policy"]?.contains("microphone=()") == true)
    let rules = try #require(JSONSerialization.jsonObject(with: Data(GamePage.cameraRules.utf8)) as? [[String: [String: Any]]])
    #expect(rules.compactMap { $0["trigger"]?["url-filter"] as? String } == [".*", "^impo-game:", ".*"])
}

#if canImport(WebKit)
@Test @MainActor func webKitAcceptsTheGameContentRules() async throws {
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent("game-rules-" + UUID().uuidString)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: directory) }
    let store = try #require(WKContentRuleListStore(url: directory))
    let rules = try await store.compileContentRuleList(forIdentifier: "game", encodedContentRuleList: GamePage.contentRules)
    #expect(rules?.identifier == "game")
}
#endif

@Test func modulesAreWrappedAndJsonStaysData() {
    let play = text("/m/play.js")
    #expect(play.hasPrefix("__igDefine(\"play.js\", function (require, module, exports, __filename, __dirname) {\nmodule.exports"))
    #expect(play.hasSuffix("\n});\n"))
    #expect(text("/m/game.json") == "__igDefineJson(\"game.json\", \"{\\\"title\\\":\\\"Tofu\\\"}\");\n")
    #expect(text("/launch.js") == "window.__igLaunch = {\"options\":{}};\n")
    #expect(text("/runtime.js") == "runtime")
    #expect(text("/bridge.js") == "bridge")
    #expect(body("/m/play.js").headers["X-Content-Type-Options"] == "nosniff")
    #expect(body("/m/play.js").headers["Access-Control-Allow-Origin"] == nil)
}

@Test func packAssetsAreServedOnlyAsAssets() {
    #expect(body("/pack/art/tofu.png").mime == "image/png")
    #expect(body("/pack/art/tofu.png").body == Data([1, 2, 3]))
    #expect(body("/pack/art/tofu.png").headers["Access-Control-Allow-Origin"] == "*")
    #expect(body("/pack/sound.mp3").mime == "audio/mpeg")
    #expect(body("/pack/game.js").status == 404)
    #expect(body("/pack/game.json").status == 404)
    #expect(body("/m/art/tofu.png").status == 404)
}

@Test func everythingElseIsRefused() {
    for path in ["/m/../game.js", "/m/game%2Ejs", "/pack/../game.js", "/m/missing.js", "/favicon.ico", "/m/", "/pack/", "/host.css"] {
        #expect(body(path).status == 404, "\(path)")
    }
    #expect(body("/?x=1").status == 403)
    #expect(body("/m/game.js#x").status == 403)
    #expect(body("/", method: "POST").status == 403)
    #expect(body("/", method: nil).status == 403)
    for address in ["https://games.impo.ai/v1/index.json", "impo-game://g0123456789abcdef0123456789abcdee/",
                    origin + ":8443/", origin + "@example.com/", origin, "file:///private/var/runtime.js", "not a url"] {
        #expect(page.serve(address, method: "GET").status == 403, "\(address)")
    }
    #expect(page.serve(nil, method: "GET").status == 403)
}

@Test func originsAreRandomAndNeverANetworkScheme() {
    let first = GamePage.randomOrigin(), second = GamePage.randomOrigin()
    #expect(first != second)
    #expect(first.wholeMatch(of: /impo-game:\/\/g[0-9a-f]{32}/) != nil)
    #expect(GamePage(origin: first, files: [:], runtime: Data(), bridge: Data(), launch: "{}").entry.absoluteString == first + "/")
}

@Test func storageKeepsScopedValuesWithinTheLimits() throws {
    let root = FileManager.default.temporaryDirectory.appendingPathComponent("mini-game-storage-" + UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: root) }
    let file = root.appendingPathComponent("a/storage.json")
    let first = GameStorage(file: file)
    #expect(first.apply("set", key: "best", value: "12"))
    #expect(!first.apply("set", key: "", value: "1"))
    #expect(!first.apply("set", key: String(repeating: "k", count: 1025), value: "1"))
    #expect(!first.apply("set", key: "big", value: String(repeating: "x", count: 1024 * 1024 + 1)))
    #expect(!first.apply("remove", key: "absent", value: nil))
    #expect(!first.apply("drop", key: "best", value: nil))
    let chunk = String(repeating: "x", count: 1024 * 1024 - 8)
    var stored = 0
    while first.apply("set", key: "k\(stored)", value: chunk) { stored += 1 }
    #expect(stored == 9)
    #expect(first.snapshot()["best"] == "12")
    first.flush()
    #expect(GameStorage(file: file).snapshot()["best"] == "12")
    #expect(GameStorage(file: root.appendingPathComponent("b/storage.json")).snapshot().isEmpty)
    #expect(first.apply("clear", key: nil, value: nil))
    first.flush()
    #expect(GameStorage(file: file).snapshot().isEmpty)
    try Data("not json".utf8).write(to: file)
    #expect(GameStorage(file: file).snapshot().isEmpty)
    try JSONSerialization.data(withJSONObject: ["audio-v1": "{\"music\":false}", "odd": 3]).write(to: file)
    #expect(GameStorage(file: file).snapshot() == ["audio-v1": "{\"music\":false}"])
}

@Test func storagePathsStayStableAcrossAppUpdates() {
    let scope = GameStorage.scope(game: "lantern-pears", account: "https://api.example|clerk:user_1", owner: "family_1")
    #expect(scope == "games.lantern-pears.6ff23087be926012bfe57127058770899378a9fc0b7485fcb4e1eda7ecc30b08")
    let file = GameStorage.file(scope: scope, root: URL(fileURLWithPath: "/root", isDirectory: true))
    #expect(file.path == "/root/ImpoGames/84983c60f7daadc1cb8698621f802c0d9f9a3c3c295c810748fb048115c186ec/c0ff3e40fc3ff9ee5fcf44b4a308394edd6a3fedd22ac65f338099dc59f87a34/storage.json")
}

@Test func verifiedAssetReadsOnlyAddTheCurrentPresentationOrigin() throws {
    let isolated = GamePage(origin: origin, files: ["assets/model.bin": Data([1, 2, 3])], runtime: Data(), bridge: Data(),
                            launch: "{}", assetAccess: true)
    let policy = try #require(isolated.serve(origin + "/", method: "GET").headers["Content-Security-Policy"])
    let directives = policy.split(separator: ";").map { directive in
        directive.split(whereSeparator: { $0.isWhitespace }).map(String.init)
    }
    let connections = directives.filter { $0.first?.lowercased() == "connect-src" }
    #expect(connections.count == 1)
    let tokens = try #require(connections.first)
    #expect(tokens == ["connect-src", origin, "https:", "wss:"])
    #expect(isolated.serve(origin + "/pack/assets/model.bin", method: "GET").body == Data([1, 2, 3]))
    #expect(isolated.serve(origin + "/pack/assets/model.bin?path=../game.js", method: "GET").status == 403)
    #expect(isolated.serve(origin + "/pack/assets%2fmodel.bin", method: "GET").status == 404)
}

@Test func onlyGodotGamesGetTheEngineAndPermissionToCompileIt() throws {
    let godot = GamePage(origin: origin, files: ["game.js": Data("0".utf8)], runtime: Data(), bridge: Data(), launch: "{}", assetAccess: true,
                         engine: { Data($0.utf8) })
    let policy = try #require(godot.serve(origin + "/", method: "GET").headers["Content-Security-Policy"])
    #expect(policy.contains("script-src 'self' 'wasm-unsafe-eval';") && !policy.contains("'unsafe-eval'"))
    #expect(String(decoding: godot.serve(origin + "/", method: "GET").body, as: UTF8.self).contains("<script src=\"/engine/godot.js\">"))
    #expect(godot.serve(origin + "/engine/godot.wasm", method: "GET").mime == "application/wasm")
    #expect(godot.serve(origin + "/engine/NOTICES.txt", method: "GET").status == 404)
    #expect(body("/engine/godot.wasm").status == 404)
    #expect(!text("/").contains("/engine/"))
}
