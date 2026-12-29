import CryptoKit
import Foundation

public final class GameStorage: @unchecked Sendable {
    public static let limit = 10 * 1024 * 1024
    /// Posted on the main queue, at most once for each storage, when progress could not be written. The device is usually full.
    public static let writeFailed = Notification.Name("ai.impo.mini-games.storage.write-failed")

    public static func scope(game: String, account: String, owner: String?) -> String {
        "games." + game + "." + digest(account + "|" + (owner ?? ""))
    }

    public static func file(scope: String, root: URL = .applicationSupportDirectory) -> URL {
        root.appending(path: "ImpoGames", directoryHint: .isDirectory)
            .appending(path: digest("guest"), directoryHint: .isDirectory)
            .appending(path: digest(scope), directoryHint: .isDirectory)
            .appending(path: "storage.json", directoryHint: .notDirectory)
    }

    private static func digest(_ text: String) -> String {
        SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private let file: URL
    private let lock = NSLock()
    private let writer = DispatchQueue(label: "ai.impo.mini-games.storage")
    private var values = [String: String]()
    private var loaded = false
    /// Belongs to `writer`.
    private var reported = false

    public init(file: URL) {
        self.file = file
    }

    public func snapshot() -> [String: String] {
        lock.withLock {
            load()
            return values
        }
    }

    @discardableResult public func apply(_ operation: String, key: String?, value: String?) -> Bool {
        lock.withLock {
            load()
            let before = values
            switch operation {
            case "set":
                guard let key, let value, !key.isEmpty, key.utf16.count <= 1024, value.utf8.count <= 1024 * 1024 else { return false }
                values[key] = value
            case "remove":
                guard let key, values.removeValue(forKey: key) != nil else { return false }
            case "clear":
                values.removeAll()
            default:
                return false
            }
            guard let copy = Self.encoded(values), copy.count <= Self.limit else {
                values = before
                return false
            }
            writer.async { [self] in
                do {
                    try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
                    try copy.write(to: file, options: .atomic)
                } catch {
                    guard !reported else { return }
                    reported = true
                    DispatchQueue.main.async { NotificationCenter.default.post(name: Self.writeFailed, object: nil) }
                }
            }
            return true
        }
    }

    public func flush() {
        writer.sync {}
    }

    private func load() {
        guard !loaded else { return }
        loaded = true
        guard let size = try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize, size <= Self.limit * 2,
              let data = try? Data(contentsOf: file),
              let stored = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return }
        for (key, value) in stored { if let text = value as? String { values[key] = text } }
        if (Self.encoded(values)?.count ?? .max) > Self.limit { values.removeAll() }
    }

    private static func encoded(_ values: [String: String]) -> Data? {
        try? JSONSerialization.data(withJSONObject: values)
    }
}
