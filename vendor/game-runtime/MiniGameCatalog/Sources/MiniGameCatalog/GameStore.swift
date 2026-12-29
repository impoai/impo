import CryptoKit
import Foundation

public struct GameSource: Sendable {
    public typealias List = @Sendable (_ etag: String?) async throws -> Data
    public typealias Play = @Sendable (_ id: String, _ version: Int?) async throws -> Data

    public let scope: String
    public let plainHTTP: Bool
    public let runtime: MiniGameRuntime
    public let list: List
    public let play: Play

    public init(scope: String, plainHTTP: Bool, runtime: MiniGameRuntime = .legacy, list: @escaping List, play: @escaping Play) {
        self.scope = scope
        self.plainHTTP = plainHTTP
        self.runtime = runtime
        self.list = list
        self.play = play
    }
}

private final class PackTransport: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        let from = task.originalRequest?.url?.scheme?.lowercased()
        let next = request.url?.scheme?.lowercased()
        completionHandler(next == "https" || (next == "http" && from == "http") ? request : nil)
    }

    static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.httpShouldSetCookies = false
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForRequest = 12
        // The request limit ends a download that stands still. This one only ends a download that would never finish.
        config.timeoutIntervalForResource = 300
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        return URLSession(configuration: config, delegate: PackTransport(), delegateQueue: nil)
    }()

    static func fetch(_ url: URL, limit: Int) async throws -> Data {
        var request = URLRequest(url: url)
        request.httpShouldHandleCookies = false
        let (stream, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            stream.task.cancel()
            if (response as? HTTPURLResponse)?.statusCode ?? 0 >= 500 { throw CatalogError.unavailable }
            throw CatalogError.missing
        }
        guard response.expectedContentLength <= limit else {
            stream.task.cancel()
            throw CatalogError.size
        }
        var data = Data()
        data.reserveCapacity(Int(max(0, response.expectedContentLength)))
        for try await byte in stream {
            guard data.count < limit else {
                stream.task.cancel()
                throw CatalogError.size
            }
            data.append(byte)
        }
        return data
    }
}

public actor GameStore {
    public static let shared = GameStore(
        root: URL.cachesDirectory.appending(path: "MiniGames-v1", directoryHint: .isDirectory),
        download: PackTransport.fetch
    )

    typealias Download = @Sendable (URL, Int) async throws -> Data
    private let root: URL
    private let download: Download
    private var current: (scope: String, runtime: MiniGameRuntime, index: GameIndex)?

    private func listURL(_ scope: String, runtime: MiniGameRuntime = .legacy) -> URL {
        let key = runtime == .legacy ? scope : "\(scope)\u{0}runtime-\(runtime.rawValue)"
        let name = SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
        return root.appendingPathComponent("list-" + name + ".json")
    }

    private func packURL(_ game: MiniGame) -> URL {
        root.appendingPathComponent(game.sha256 + (game.isSystem ? ".pack" : ".own.pack"))
    }

    init(root: URL, download: @escaping Download) {
        self.root = root
        self.download = download
    }

    public init(root: URL) {
        self.init(root: root, download: PackTransport.fetch)
    }

    private func cached(_ url: URL, limit: Int) -> Data? {
        guard let values = try? url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey, .isSymbolicLinkKey]),
              values.isRegularFile == true, values.isSymbolicLink != true, let bytes = values.fileSize,
              bytes > 0, bytes <= limit else { return nil }
        return try? Data(contentsOf: url)
    }

    private func save(_ data: Data, to url: URL) {
        try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        try? data.write(to: url, options: .atomic)
    }

    private func prune() {
        let keys: Set<URLResourceKey> = [.contentModificationDateKey, .fileSizeKey]
        guard let files = try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: Array(keys))
        else { return }
        try? FileManager.default.removeItem(at: root.appendingPathComponent("catalog.json"))
        let active = current.map { Set($0.index.games.map { $0.sha256 + ".pack" }) }
        let packs = files.filter { $0.pathExtension == "pack" }.map { url in
            let values = try? url.resourceValues(forKeys: keys)
            return (url, values?.contentModificationDate ?? .distantPast, values?.fileSize ?? 0)
        }
        var remaining = 64 * 1024 * 1024
        for (url, _, size) in packs.sorted(by: { $0.1 > $1.1 }) {
            let name = url.lastPathComponent
            if name.hasSuffix(".own.pack") || active?.contains(name) != false, size <= remaining {
                remaining -= size
            } else {
                try? FileManager.default.removeItem(at: url)
            }
        }
    }

    private func stored(_ game: MiniGame) -> PlayableGame? {
        let url = packURL(game)
        guard let data = cached(url, limit: game.bytes), let loaded = try? GameCatalog.unpack(data, for: game) else { return nil }
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path)
        return loaded
    }

    private func lists(_ game: MiniGame, for source: GameSource) -> Bool {
        current?.scope == source.scope && current?.runtime == source.runtime && current?.index.games.contains(game) == true
    }

    public func refresh(from source: GameSource) async throws -> GameIndex {
        let listing = listURL(source.scope, runtime: source.runtime)
        if current?.scope != source.scope || current?.runtime != source.runtime {
            current = nil
            let candidates = source.runtime == .legacy ? [listing] : [listing, listURL(source.scope)]
            for url in candidates {
                if let data = cached(url, limit: GameCatalog.indexLimit),
                   let index = try? GameCatalog.index(data, offline: true, runtime: source.runtime) {
                    current = (source.scope, source.runtime, index)
                    break
                }
            }
        }
        let known = current?.index
        let raw: Data
        do {
            raw = try await source.list(known?.etag)
        } catch {
            try Task.checkCancellation()
            guard error is URLError || error as? CatalogError == .unavailable, let known else { throw error }
            return known.with(offline: true)
        }
        try Task.checkCancellation()
        let next: GameIndex
        if let etag = try GameCatalog.unchanged(raw) {
            guard let known, known.etag == etag else { throw CatalogError.invalidCatalog }
            next = known.with(offline: false)
        } else {
            next = try GameCatalog.index(raw, runtime: source.runtime)
            save(raw, to: listing)
        }
        current = (source.scope, source.runtime, next)
        prune()
        return next
    }

    public func installed(_ games: [MiniGame]) -> Set<String> {
        Set(games.compactMap { game in
            guard !game.needsUpdate else { return nil }
            let url = packURL(game)
            let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize
            return size == game.bytes ? game.id : nil
        })
    }

    public func load(_ game: MiniGame, from source: GameSource) async throws -> PlayableGame {
        try Task.checkCancellation()
        try game.requireRuntime(source.runtime)
        guard game.isSystem, lists(game, for: source) else { throw CatalogError.stale }
        if let loaded = stored(game) { return loaded }
        let ticket = try GameCatalog.ticket(try await source.play(game.id, game.version), plainHTTP: source.plainHTTP, runtime: source.runtime)
        try Task.checkCancellation()
        guard ticket.game.isSystem, ticket.game.id == game.id, ticket.game.version == game.version,
              ticket.game.phoneTilt == game.phoneTilt, ticket.game.faceMotion == game.faceMotion,
              ticket.game.runtime == game.runtime, ticket.game.minRuntime == game.minRuntime,
              ticket.game.sha256 == game.sha256, ticket.game.bytes == game.bytes else { throw CatalogError.stale }
        let data = try await download(ticket.url, game.bytes)
        try Task.checkCancellation()
        guard lists(game, for: source) else { throw CatalogError.stale }
        let loaded = try GameCatalog.unpack(data, for: game)
        save(data, to: packURL(game))
        prune()
        return loaded
    }

    /// A message authorizes this one launch without changing the account's catalog or offline games.
    /// Returns nil when the game requires a newer runtime.
    public func openMessage(id: String, room: Bool, listing: Data, pack: Data, runtime: MiniGameRuntime = .legacy) throws -> PlayableGame? {
        try Task.checkCancellation()
        guard let game = try GameCatalog.messageGame(listing, id: id, room: room, runtime: runtime) else { return nil }
        return try GameCatalog.unpack(pack, for: game)
    }

    public func play(id: String, version: Int, from source: GameSource) async throws -> PlayableGame {
        try Task.checkCancellation()
        guard MiniGame.isUserID(id), (1...999_999).contains(version) else { throw CatalogError.missing }
        let ticket = try GameCatalog.ticket(try await source.play(id, version), plainHTTP: source.plainHTTP, runtime: source.runtime)
        try Task.checkCancellation()
        let game = ticket.game
        guard !game.isSystem, game.id == id, game.version == version else { throw CatalogError.invalidCatalog }
        if let loaded = stored(game) { return loaded }
        let data = try await download(ticket.url, game.bytes)
        try Task.checkCancellation()
        let loaded = try GameCatalog.unpack(data, for: game)
        save(data, to: packURL(game))
        prune()
        return loaded
    }
}
