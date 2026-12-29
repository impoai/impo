#if os(iOS) && !targetEnvironment(macCatalyst)
import Foundation
import InstantClient
import MiniGameCatalog

struct ToymixWatch: Equatable {
    static let limit = 6
    let games: [String]
    let active: Bool
    let account: String?
}

@MainActor @Observable final class ToymixCards {
    private struct Key: Hashable {
        let account: String
        let language: String
        let sdk: String
        let game: String
    }

    private struct Entry {
        let answer: ToymixAnswer
        let received: Date

        func age(_ now: Date) -> TimeInterval { max(0, now.timeIntervalSince(received)) }
    }

    private static let limit = 200
    private static let retryDelay: TimeInterval = 30

    private var entries: [Key: Entry] = [:]
    @ObservationIgnored private var used: [Key: Date] = [:]
    @ObservationIgnored private var failed: [Key: Date] = [:]
    @ObservationIgnored private var requests: [Key: Task<Void, Never>] = [:]

    func card(_ game: String, in model: AppModel) -> ToymixCard? {
        guard let key = key(game, in: model), let entry = entries[key], entry.age(Date()) < entry.answer.keep else { return nil }
        return entry.answer.card
    }

    func watch(_ games: [String], in model: AppModel) async {
        while !Task.isCancelled {
            await withTaskGroup(of: Void.self) { group in
                for game in games { group.addTask { await self.refresh(game, in: model) } }
            }
            let now = Date()
            let waits = games.compactMap { game -> TimeInterval? in
                guard let key = key(game, in: model), let entry = entries[key], entry.answer.card != nil else { return nil }
                return max(Self.retryDelay, entry.answer.fresh - entry.age(now))
            }
            guard let wait = waits.min() else { return }
            try? await Task.sleep(for: .seconds(wait))
        }
    }

    func forget(_ game: String, in model: AppModel) {
        guard let key = key(game, in: model) else { return }
        requests.removeValue(forKey: key)?.cancel()
        entries[key] = nil
    }

    func leaveAccount() {
        for request in requests.values { request.cancel() }
        requests.removeAll()
        entries.removeAll()
        used.removeAll()
        failed.removeAll()
    }

    private func key(_ game: String, in model: AppModel) -> Key? {
        guard let account = model.accountScope, let sdk = MiniGameRuntime.impo.sdkVersion else { return nil }
        return Key(account: account, language: InterfaceLanguage.current, sdk: sdk, game: game)
    }

    private func refresh(_ game: String, in model: AppModel) async {
        guard !Task.isCancelled, let key = key(game, in: model), let client = model.accountClient() else { return }
        let now = Date()
        used[key] = now
        if let entry = entries[key], entry.age(now) < entry.answer.fresh { return }
        if let last = failed[key], (0..<Self.retryDelay).contains(now.timeIntervalSince(last)) { return }
        await (requests[key] ?? start(key, client: client)).value
    }

    private func start(_ key: Key, client: InstantClient) -> Task<Void, Never> {
        let request = Task { [weak self] in
            let answer = try? await client.resolveToymix(id: key.game, sdkVersion: key.sdk)
            guard let self, !Task.isCancelled else { return }
            requests[key] = nil
            let now = Date()
            if let answer {
                failed[key] = nil
                entries[key] = Entry(answer: answer, received: now)
                trim()
            } else {
                failed[key] = now
                if let entry = entries[key], entry.age(now) >= entry.answer.keep { entries[key] = nil }
            }
        }
        requests[key] = request
        return request
    }

    private func trim() {
        let extra = entries.count - Self.limit
        if extra > 0 {
            for key in entries.keys.sorted(by: { (used[$0] ?? .distantPast) < (used[$1] ?? .distantPast) }).prefix(extra) {
                entries[key] = nil
            }
        }
        if used.count > Self.limit * 2 { used = used.filter { entries[$0.key] != nil } }
        if failed.count > Self.limit { failed.removeAll() }
    }
}

enum ToymixGames {
    static func open(_ id: String, client: InstantClient) async throws -> PlayableGame? {
        let api = client.owner(nil)
        let runtime = MiniGameRuntime.impo
        let ticket = try await miniGameAnswer { try await api.playMiniGame(id: id, sdkVersion: runtime.sdkVersion) }
        try Task.checkCancellation()
        guard let game = ticket["game"], let digest = game["sha256"]?.string, digest.wholeMatch(of: /[0-9a-f]{64}/) != nil,
              case .number(let size)? = game["bytes"], let bytes = Int(exactly: size), (1...runtime.packLimit).contains(bytes),
              let address = ticket["url"]?.string.flatMap(URL.init(string:)), address.host?.isEmpty == false,
              address.user == nil, address.password == nil,
              address.scheme == "https" || (api.usesPlainHTTP && address.scheme == "http")
        else { throw CatalogError.invalidCatalog }
        let listing = try JSONEncoder().encode(game)
        if let kept = await ToymixPacks.shared.kept(digest, bytes: bytes) {
            if let loaded = try? await GameStore.shared.openMessage(id: id, room: false, listing: listing, pack: kept, runtime: runtime) {
                return loaded
            }
        }
        let pack = try await ToymixPacks.download(address, bytes: bytes)
        try Task.checkCancellation()
        guard let loaded = try await GameStore.shared.openMessage(id: id, room: false, listing: listing, pack: pack, runtime: runtime)
        else { return nil }
        await ToymixPacks.shared.keep(pack, digest: digest)
        return loaded
    }
}

actor ToymixPacks {
    static let shared = ToymixPacks()
    private static let limit = 64 * 1024 * 1024
    private let root = URL.cachesDirectory.appending(path: "MiniGames-v1", directoryHint: .isDirectory)

    func kept(_ digest: String, bytes: Int) -> Data? {
        let file = root.appendingPathComponent(digest + ".pack")
        guard let values = try? file.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey, .isSymbolicLinkKey]),
              values.isRegularFile == true, values.isSymbolicLink != true, values.fileSize == bytes else { return nil }
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: file.path)
        return try? Data(contentsOf: file)
    }

    func keep(_ pack: Data, digest: String) {
        try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        try? pack.write(to: root.appendingPathComponent(digest + ".pack"), options: .atomic)
        let keys: Set<URLResourceKey> = [.contentModificationDateKey, .fileSizeKey]
        let packs = files(Array(keys)).filter { $0.pathExtension == "pack" }.map { file in
            let values = try? file.resourceValues(forKeys: keys)
            return (file: file, date: values?.contentModificationDate ?? .distantPast, size: values?.fileSize ?? 0)
        }
        var room = Self.limit
        for pack in packs.sorted(by: { $0.date > $1.date }) {
            if pack.size <= room { room -= pack.size } else { try? FileManager.default.removeItem(at: pack.file) }
        }
    }

    func removeSavedLists() {
        for file in files([]) where file.lastPathComponent.hasPrefix("list-") && file.pathExtension == "json" {
            try? FileManager.default.removeItem(at: file)
        }
    }

    private func files(_ keys: [URLResourceKey]) -> [URL] {
        (try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: keys)) ?? []
    }

    static func download(_ address: URL, bytes: Int) async throws -> Data {
        var request = URLRequest(url: address)
        request.httpShouldHandleCookies = false
        let (stream, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            stream.task.cancel()
            throw ((response as? HTTPURLResponse)?.statusCode ?? 0) >= 500 ? CatalogError.unavailable : CatalogError.integrity
        }
        guard http.expectedContentLength <= bytes else {
            stream.task.cancel()
            throw CatalogError.size
        }
        var data = Data()
        data.reserveCapacity(bytes)
        for try await byte in stream {
            guard data.count < bytes else {
                stream.task.cancel()
                throw CatalogError.size
            }
            data.append(byte)
        }
        return data
    }

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.httpShouldSetCookies = false
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForRequest = 12
        config.timeoutIntervalForResource = 45
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        return URLSession(configuration: config, delegate: NoRedirects(), delegateQueue: nil)
    }()
}

private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
#endif
