import Foundation

/// A text save the server combined with a newer version (contracts/group-drive.md, A text save).
public struct DriveMerge: Codable, Equatable, Hashable, Sendable {
    /// The version the writer started from.
    public let fromVersionId: String
    /// In how many places both variants were kept.
    public let keptBoth: Int

    public init(fromVersionId: String, keptBoth: Int) {
        self.fromVersionId = fromVersionId; self.keptBoth = keptBoth
    }
}

/// A file a chat message points at: the `data-impo-drive-file` part of a member message, and the `driveFile` or
/// `clientContext.file` a client sends (contracts/group-drive.md, In the Group's chat).
public struct DriveFileReference: Codable, Equatable, Hashable, Sendable {
    public let itemId: String
    public let versionId: String?
    public let name: String?
    /// `edited` or `created` on the card the server writes after a person's save; nil on a comment.
    public let change: String?

    public init(itemId: String, versionId: String? = nil, name: String? = nil, change: String? = nil) {
        self.itemId = itemId; self.versionId = versionId; self.name = name; self.change = change
    }

    /// The code of the 404 that refuses a message because its file is no longer a visible file of the space. Nothing
    /// was saved, and the same request fails again: the words can go without the file.
    public static let unavailableCode = "drive_file_unavailable"

    /// The server refused a send for the reason above.
    public static func isUnavailable(_ error: any Error) -> Bool { (error as? InstantAPIError)?.code == unavailableCode }

    init?(_ value: JSONValue?) {
        guard let itemId = value?["itemId"]?.string, UUID(uuidString: itemId) != nil else { return nil }
        self.init(itemId: itemId.lowercased(), versionId: value?["versionId"]?.string?.lowercased(), name: value?["name"]?.string,
                  change: value?["change"]?.string)
    }

    /// What a client sends: the ids only.
    var json: JSONValue {
        var values: [String: JSONValue] = ["itemId": .string(itemId)]
        if let versionId { values["versionId"] = .string(versionId) }
        return .object(values)
    }
}

public struct DriveVersion: Codable, Equatable, Hashable, Sendable, Identifiable {
    public let id: String
    public let number: Int
    public let baseVersionId: String?
    public let restoredFromVersionId: String?
    public let merged: DriveMerge?
    public let fileId: String
    public let name: String
    public let mediaType: String
    public let sizeBytes: Int
    public let sha256: String
    public let preview: AttachmentPreview?
    public let author: FamilyAuthor?
    public let impo: Bool
    public let requestedBy: FamilyAuthor?
    public let createdAt: String

    public init(id: String, number: Int, baseVersionId: String? = nil, restoredFromVersionId: String? = nil, fileId: String,
                name: String, mediaType: String, sizeBytes: Int, sha256: String, preview: AttachmentPreview? = nil,
                author: FamilyAuthor? = nil, impo: Bool = false, requestedBy: FamilyAuthor? = nil, createdAt: String,
                merged: DriveMerge? = nil) {
        self.id = id; self.number = number; self.baseVersionId = baseVersionId; self.restoredFromVersionId = restoredFromVersionId
        self.merged = merged
        self.fileId = fileId; self.name = name; self.mediaType = mediaType; self.sizeBytes = sizeBytes; self.sha256 = sha256
        self.preview = preview; self.author = author; self.impo = impo; self.requestedBy = requestedBy; self.createdAt = createdAt
    }

    enum CodingKeys: String, CodingKey {
        case id, number, baseVersionId, restoredFromVersionId, merged, fileId, name, mediaType, sizeBytes, sha256, preview, author, impo, requestedBy, createdAt
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        number = try container.decode(Int.self, forKey: .number)
        baseVersionId = try container.decodeIfPresent(String.self, forKey: .baseVersionId)
        restoredFromVersionId = try container.decodeIfPresent(String.self, forKey: .restoredFromVersionId)
        merged = (try? container.decodeIfPresent(DriveMerge.self, forKey: .merged)) ?? nil
        fileId = try container.decode(String.self, forKey: .fileId)
        name = try container.decode(String.self, forKey: .name)
        mediaType = try container.decode(String.self, forKey: .mediaType)
        sizeBytes = try container.decode(Int.self, forKey: .sizeBytes)
        sha256 = try container.decode(String.self, forKey: .sha256)
        preview = (try? container.decodeIfPresent(AttachmentPreview.self, forKey: .preview)) ?? nil
        author = try container.decodeIfPresent(FamilyAuthor.self, forKey: .author)
        impo = try container.decodeIfPresent(Bool.self, forKey: .impo) ?? false
        requestedBy = try container.decodeIfPresent(FamilyAuthor.self, forKey: .requestedBy)
        createdAt = try container.decode(String.self, forKey: .createdAt)
    }

    public var deliveredFile: DeliveredFile {
        DeliveredFile(fileId: fileId, name: name, mediaType: mediaType, sizeBytes: sizeBytes, preview: preview)
    }
}

public struct DriveItem: Codable, Equatable, Hashable, Sendable, Identifiable {
    public let id: String
    public let parentId: String?
    public let kind: String
    public let name: String
    public let system: String?
    public let source: String
    public let sourceMessageId: String?
    public let createdBy: FamilyAuthor?
    public let createdAt: String
    public let updatedAt: String
    public let canHide: Bool
    public let fileId: String?
    public let currentVersion: DriveVersion?
    public let versionCount: Int?
    public let childCount: Int?

    public init(id: String, parentId: String? = nil, kind: String, name: String, system: String? = nil, source: String = "drive",
                sourceMessageId: String? = nil, createdBy: FamilyAuthor? = nil, createdAt: String, updatedAt: String,
                canHide: Bool = false, fileId: String? = nil, currentVersion: DriveVersion? = nil, versionCount: Int? = nil,
                childCount: Int? = nil) {
        self.id = id; self.parentId = parentId; self.kind = kind; self.name = name; self.system = system; self.source = source
        self.sourceMessageId = sourceMessageId; self.createdBy = createdBy; self.createdAt = createdAt; self.updatedAt = updatedAt
        self.canHide = canHide; self.fileId = fileId; self.currentVersion = currentVersion; self.versionCount = versionCount
        self.childCount = childCount
    }

    public var isFolder: Bool { kind == "folder" }
    public var isChatFiles: Bool { system == "chatFiles" }
}

public struct DriveUsage: Codable, Equatable, Hashable, Sendable {
    public let bytes: Int

    public init(bytes: Int) { self.bytes = bytes }
}

public struct DriveListing: Codable, Equatable, Sendable {
    public let items: [DriveItem]
    public let nextCursor: String?
    public let usage: DriveUsage?

    public init(items: [DriveItem], nextCursor: String? = nil, usage: DriveUsage? = nil) {
        self.items = items; self.nextCursor = nextCursor; self.usage = usage
    }
}

public struct DriveSkill: Codable, Equatable, Sendable, Identifiable {
    public let item: DriveItem
    public let command: String
    public let description: String

    public var id: String { item.id }
}

public struct DriveSkillListing: Codable, Equatable, Sendable {
    public let folder: DriveItem
    public let skills: [DriveSkill]
}

public struct DriveFolderStep: Codable, Equatable, Hashable, Sendable, Identifiable {
    public let id: String
    public let name: String
    public let system: String?

    public init(id: String, name: String, system: String? = nil) {
        self.id = id; self.name = name; self.system = system
    }
}

public struct DriveItemDetail: Decodable, Equatable, Sendable {
    public let item: DriveItem
    public let path: [DriveFolderStep]
    public let versions: [DriveVersion]
}

public struct DriveVersionReceipt: Decodable, Equatable, Sendable {
    public let item: DriveItem
    public let version: DriveVersion
    /// The combined text, when the server combined a text save with a newer version.
    public let text: String?

    public init(item: DriveItem, version: DriveVersion, text: String? = nil) {
        self.item = item; self.version = version; self.text = text
    }
}

public struct DriveListQuery: Equatable, Hashable, Sendable {
    public var parentId: String?
    public var kind: String?
    public var author: String?
    public var fileId: String?
    public var cursor: String?
    public var limit: Int?

    public init(parentId: String? = nil, kind: String? = nil, author: String? = nil, fileId: String? = nil,
                cursor: String? = nil, limit: Int? = nil) {
        self.parentId = parentId; self.kind = kind; self.author = author; self.fileId = fileId; self.cursor = cursor; self.limit = limit
    }

    public var queryItems: [URLQueryItem] {
        let values: [(String, String?)] = [("parentId", parentId), ("kind", kind), ("author", author), ("fileId", fileId),
                                           ("cursor", cursor), ("limit", limit.map(String.init))]
        return values.compactMap { name, value in value.map { URLQueryItem(name: name, value: $0) } }
    }
}

extension InstantClient {
    public func driveSkills() async throws -> DriveSkillListing {
        try await send("GET", ["drive", "skills"])
    }

    public func driveItems(_ query: DriveListQuery) async throws -> DriveListing {
        try await send("GET", ["drive", "items"], query: query.queryItems)
    }

    public func driveItem(_ id: String) async throws -> DriveItemDetail {
        try await send("GET", ["drive", "items", id])
    }

    public func createDriveFolder(id: String, name: String, parentId: String?) async throws -> DriveItem {
        var body: [String: JSONValue] = ["id": .string(id), "kind": .string("folder"), "name": .string(name)]
        if let parentId { body["parentId"] = .string(parentId) }
        let response: DriveItemResponse = try await send("POST", ["drive", "items"], body: .object(body))
        return response.item
    }

    public func createDriveFile(id: String, attachmentId: String, parentId: String?) async throws -> DriveItem {
        var body: [String: JSONValue] = ["id": .string(id), "kind": .string("file"), "attachmentId": .string(attachmentId)]
        if let parentId { body["parentId"] = .string(parentId) }
        let response: DriveItemResponse = try await send("POST", ["drive", "items"], body: .object(body))
        return response.item
    }

    /// A new text document in one request; a retry with the same `id` and text answers the same item.
    public func createDriveDocument(id: String, name: String, text: String, parentId: String?) async throws -> DriveItem {
        var body: [String: JSONValue] = ["id": .string(id), "kind": .string("file"), "name": .string(name), "text": .string(text)]
        if let parentId { body["parentId"] = .string(parentId) }
        let response: DriveItemResponse = try await send("POST", ["drive", "items"], body: .object(body))
        return response.item
    }

    /// Save a file's text. `baseSha256` is the hash of the text the editor started from; the server combines the save
    /// with newer versions. A retry with the same `id` and text answers the first result.
    public func saveDriveText(itemId: String, id: String, baseVersionId: String, baseSha256: String, text: String) async throws -> DriveVersionReceipt {
        try await send("POST", ["drive", "items", itemId, "versions"], body: .object([
            "id": .string(id), "baseVersionId": .string(baseVersionId), "baseSha256": .string(baseSha256), "text": .string(text),
        ]))
    }

    /// Put this text on top of the current version with no combining, after the person chose it.
    public func replaceDriveText(itemId: String, id: String, baseVersionId: String, text: String) async throws -> DriveVersionReceipt {
        try await send("POST", ["drive", "items", itemId, "versions"], body: .object([
            "id": .string(id), "baseVersionId": .string(baseVersionId), "replace": .bool(true), "text": .string(text),
        ]))
    }

    public func addDriveVersion(itemId: String, id: String, baseVersionId: String, attachmentId: String) async throws -> DriveVersionReceipt {
        try await send("POST", ["drive", "items", itemId, "versions"], body: .object([
            "id": .string(id), "baseVersionId": .string(baseVersionId), "attachmentId": .string(attachmentId),
        ]))
    }

    public func restoreDriveVersion(itemId: String, id: String, baseVersionId: String, fromVersionId: String) async throws -> DriveVersionReceipt {
        try await send("POST", ["drive", "items", itemId, "versions"], body: .object([
            "id": .string(id), "baseVersionId": .string(baseVersionId), "fromVersionId": .string(fromVersionId),
        ]))
    }

    public func renameDriveItem(_ id: String, name: String) async throws -> DriveItem {
        let response: DriveItemResponse = try await send("PATCH", ["drive", "items", id], body: .object(["name": .string(name)]))
        return response.item
    }

    public func moveDriveItem(_ id: String, to parentId: String?) async throws -> DriveItem {
        let response: DriveItemResponse = try await send("PATCH", ["drive", "items", id],
                                                         body: .object(["parentId": parentId.map(JSONValue.string) ?? .null]))
        return response.item
    }

    public func hideDriveItem(_ id: String) async throws {
        let _: DriveHidden = try await send("DELETE", ["drive", "items", id])
    }
}

private struct DriveItemResponse: Decodable { let item: DriveItem }
private struct DriveHidden: Decodable { let hidden: Bool }
