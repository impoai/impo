import Foundation
import UniformTypeIdentifiers

/// Share to Impo (contracts/share-to-impo.md). The share extension cannot upload, because the account token lives in the app.
/// It copies what was shared into the App Group container; the app uploads it and sends one Main Chat message.
enum SharedInbox {
    static let group = "group.ai.impo.watch"
    static let maxFiles = 8
    static let maxBytes = 200 * 1024 * 1024
    /// Any file type is accepted (contracts/attachments.md): the type's MIME type, or application/octet-stream.
    static func mediaType(_ type: UTType?) -> String { type?.preferredMIMEType ?? "application/octet-stream" }
    static func mediaType(_ type: UTType, fileName: String) -> String {
        if type.conforms(to: .audio), type.preferredMIMEType == nil {
            let named = mediaType(fileName: fileName)
            return named.hasPrefix("audio/") ? named : "application/octet-stream"
        }
        guard type.conforms(to: .movie), !isVideo(mediaType(type)) else { return mediaType(type) }
        let named = mediaType(fileName: fileName)
        return isVideo(named) ? named : "video/quicktime"
    }
    static func isVideo(_ mediaType: String) -> Bool { mediaType.lowercased().hasPrefix("video/") }
    static func mediaType(fileName: String) -> String { mediaType(UTType(filenameExtension: (fileName as NSString).pathExtension)) }

    struct Item: Codable {
        struct File: Codable { var name: String; var mediaType: String; var path: String }
        var text: String
        var files: [File]
        var problem: String?
        var createdAt: Date
    }

    private static var root: URL? {
        #if targetEnvironment(macCatalyst)
        nil
        #else
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group)?.appendingPathComponent("Shares", isDirectory: true)
        #endif
    }

    /// A fresh folder for one share; files go in it before `save`.
    static func folder(for id: String) -> URL? {
        guard let folder = root?.appendingPathComponent(id, isDirectory: true) else { return nil }
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder
    }

    static func save(_ item: Item, id: String) throws {
        guard let folder = folder(for: id) else { throw CocoaError(.fileNoSuchFile) }
        try JSONEncoder().encode(item).write(to: folder.appendingPathComponent("item.json"), options: .atomic)
    }

    /// Complete shares, oldest first. A folder without item.json is a share still being written.
    static func pending() -> [(id: String, item: Item, folder: URL)] {
        guard let root, let ids = try? FileManager.default.contentsOfDirectory(atPath: root.path) else { return [] }
        return ids.compactMap { id in
            let folder = root.appendingPathComponent(id, isDirectory: true)
            guard let data = try? Data(contentsOf: folder.appendingPathComponent("item.json")),
                  let item = try? JSONDecoder().decode(Item.self, from: data) else { return nil }
            return (id, item, folder)
        }.sorted { $0.item.createdAt < $1.item.createdAt }
    }

    static func remove(_ id: String) {
        guard let folder = root?.appendingPathComponent(id, isDirectory: true) else { return }
        try? FileManager.default.removeItem(at: folder)
    }

    static func openURL(_ id: String) -> URL { URL(string: "ai.impo://share/\(id)")! }
}
