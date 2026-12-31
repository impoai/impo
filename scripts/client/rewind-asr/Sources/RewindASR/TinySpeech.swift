import CryptoKit
import CTinyASR
import Foundation

/// Offline file recognition. Only an explicit install can initiate a download.
public actor TinySpeech {
    public static let shared = TinySpeech()
    public struct Line: Sendable {
        public let startMs: Int
        public let endMs: Int
        public let text: String
    }

    enum Failure: Error { case unsupported, missing, invalid, decode }
    private struct Catalog: Decodable {
        let vad: Asset
        let packs: [Asset]
        let languages: [String: String]
    }
    private struct Asset: Decodable, Sendable {
        let sha256: String
        let size: Int
        let languages: [String]?
    }
    private struct Selection: Sendable {
        let code: String
        let model: Asset
        let vad: Asset
    }

    private static let catalog: Catalog? = {
        #if SWIFT_PACKAGE
        let bundle = Bundle.module
        #else
        let bundle = Bundle.main
        #endif
        guard let url = bundle.url(forResource: "TinyModels", withExtension: "json"),
              let bytes = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(Catalog.self, from: bytes)
    }()

    private static func code(for locale: String) -> String? {
        let parts = locale.lowercased().split(whereSeparator: { $0 == "-" || $0 == "_" }).map(String.init)
        guard let base = parts.first else { return nil }
        let key: String
        switch base {
        case "zh", "cmn":
            let traditional = parts.contains("hant") ||
                (!parts.contains("hans") && !Set(parts).isDisjoint(with: ["tw", "hk", "mo"]))
            key = traditional ? "zh-Hant" : "zh-Hans"
        case "uz": key = parts.contains("cyrl") ? "uz-Cyrl" : "uz-Latn"
        case "sr" where parts.contains("latn"): key = "sr-Latn"
        case "no": key = "nb"
        case "iw": key = "he"
        case "in": key = "id"
        default: key = base
        }
        return catalog?.languages[key]
    }

    private static func select(_ locale: String) -> Selection? {
        guard let catalog, let code = code(for: locale),
              let model = catalog.packs.first(where: { $0.languages?.contains(code) == true })
        else { return nil }
        return Selection(code: code, model: model, vad: catalog.vad)
    }

    public static func addingLanguages(to original: [String]) -> [String] {
        guard let catalog else { return original }
        var seen = Set(original.compactMap { code(for: $0) })
        return original + catalog.languages.keys.sorted().filter { locale in
            guard let code = code(for: locale) else { return false }
            return seen.insert(code).inserted
        }
    }

    public static func size(_ locale: String) -> String? {
        guard let item = select(locale) else { return nil }
        return ByteCountFormatter.string(fromByteCount: Int64(item.model.size + item.vad.size), countStyle: .file)
    }

    public static func supports(_ locale: String) -> Bool { select(locale) != nil }

    private let directory: URL?
    private var downloads = [String: Task<Void, Error>]()
    private var model: TinyDecoder?
    private var release: Task<Void, Never>?
    private var generation = 0

    private init() {
        directory = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first?
            .appendingPathComponent(Bundle.main.bundleIdentifier ?? "ai.impo", isDirectory: true)
            .appendingPathComponent("RewindModels", isDirectory: true)
    }

    private func path(_ asset: Asset) -> URL? {
        directory?.appendingPathComponent(asset.sha256 + ".bin")
    }

    private func present(_ asset: Asset) -> Bool {
        guard let url = path(asset),
              let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
        else { return false }
        return values.isRegularFile == true && values.isSymbolicLink == false && values.fileSize == asset.size
    }

    public func installed(_ locale: String) -> Bool {
        guard let item = Self.select(locale) else { return false }
        return present(item.vad) && present(item.model)
    }

    public func install(_ locale: String) async throws {
        guard let item = Self.select(locale) else { throw Failure.unsupported }
        for asset in [item.vad, item.model] {
            try Task.checkCancellation()
            if present(asset) { continue }
            if let pending = downloads[asset.sha256] {
                try await pending.value
                continue
            }
            guard let url = path(asset) else { throw Failure.missing }
            let job = Task { try await Self.fetch(asset, to: url) }
            downloads[asset.sha256] = job
            defer { downloads[asset.sha256] = nil }
            try await job.value
        }
    }

    private static func validate(_ asset: Asset, at path: URL) throws {
        let input = try FileHandle(forReadingFrom: path)
        defer { try? input.close() }
        var hasher = SHA256()
        var count = 0
        while let bytes = try input.read(upToCount: 256 * 1024), !bytes.isEmpty {
            try Task.checkCancellation()
            count += bytes.count
            guard count <= asset.size else { throw Failure.invalid }
            hasher.update(data: bytes)
        }
        guard count == asset.size, hasher.finalize().map({ String(format: "%02x", $0) }).joined() == asset.sha256
        else { throw Failure.invalid }
    }

    private static func fetch(_ asset: Asset, to file: URL) async throws {
        guard let url = URL(string: "https://deps.impo.ai/rewind/tinyasr/v1/" + asset.sha256 + ".bin")
        else { throw Failure.invalid }
        let config = URLSessionConfiguration.ephemeral
        config.urlCredentialStorage = nil
        config.httpCookieStorage = nil
        config.timeoutIntervalForResource = 900
        let session = URLSession(configuration: config)
        defer { session.finishTasksAndInvalidate() }
        let (temp, response) = try await session.download(from: url)
        defer { try? FileManager.default.removeItem(at: temp) }
        guard (response as? HTTPURLResponse)?.statusCode == 200, response.url == url else { throw Failure.invalid }
        try validate(asset, at: temp)
        try Task.checkCancellation()
        var folder = file.deletingLastPathComponent()
        let fm = FileManager.default
        try fm.createDirectory(at: folder, withIntermediateDirectories: true)
        var attributes = URLResourceValues()
        attributes.isExcludedFromBackup = true
        try folder.setResourceValues(attributes)
        #if os(iOS)
        try fm.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
                             ofItemAtPath: temp.path)
        #endif
        if fm.fileExists(atPath: file.path) {
            _ = try fm.replaceItemAt(file, withItemAt: temp)
        } else {
            try fm.moveItem(at: temp, to: file)
        }
    }

    private func checked(_ asset: Asset) throws -> URL {
        guard let url = path(asset) else { throw Failure.missing }
        do { try Self.validate(asset, at: url) }
        catch Failure.invalid {
            try? FileManager.default.removeItem(at: url)
            throw Failure.invalid
        }
        return url
    }

    public func transcribe(_ file: URL, language: String) throws -> [Line] {
        try Task.checkCancellation()
        guard let item = Self.select(language) else { throw Failure.unsupported }
        if model?.key != item.model.sha256 {
            model = nil
            model = try TinyDecoder(key: item.model.sha256, file: checked(item.model), vad: checked(item.vad))
        }
        guard let model else { throw Failure.missing }
        generation &+= 1
        let current = generation
        release?.cancel()
        defer {
            release = Task { [weak self] in
                try? await Task.sleep(nanoseconds: 90_000_000_000)
                if !Task.isCancelled { await self?.unload(current) }
            }
        }
        return try model.decode(file, language: item.code)
    }

    private func unload(_ id: Int) {
        if generation == id { model = nil }
    }
}
