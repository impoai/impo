import Foundation
import Observation
import UniformTypeIdentifiers
import InstantClient

enum DriveFilter: Hashable, Sendable {
    case all, photos, files
    case person(id: String, name: String)

    var key: String {
        switch self {
        case .all: "all"
        case .photos: "photo"
        case .files: "file"
        case .person(let id, _): "author:" + id
        }
    }
}

struct DriveLocation: Hashable, Sendable {
    var parentId: String?
    var filter: DriveFilter = .all

    var query: DriveListQuery {
        switch filter {
        case .all: DriveListQuery(parentId: parentId)
        case .photos: DriveListQuery(parentId: parentId, kind: "photo")
        case .files: DriveListQuery(parentId: parentId, kind: "file")
        case .person(let id, _): DriveListQuery(parentId: parentId, author: id)
        }
    }

    var key: String { (parentId ?? "top") + "|" + filter.key }
}

struct DrivePerson: Hashable, Identifiable, Sendable {
    let id: String
    let name: String
}

struct DriveLink: Hashable, Sendable {
    static let prefix = "ai.impo://files/"

    let itemID: String
    let versionID: String?

    init(itemID: String, versionID: String? = nil) {
        self.itemID = itemID.lowercased()
        self.versionID = versionID?.lowercased()
    }

    init?(_ url: URL) {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              parts.scheme?.lowercased() == "ai.impo", parts.host?.lowercased() == "files",
              parts.user == nil, parts.password == nil, parts.port == nil, parts.fragment == nil,
              parts.path.hasPrefix("/"), let item = UUID(uuidString: String(parts.path.dropFirst())) else { return nil }
        let query = parts.queryItems ?? []
        if parts.query == nil {
            versionID = nil
        } else {
            guard query.count == 1, let version = query.first, version.name == "v", let value = version.value,
                  let id = UUID(uuidString: value) else { return nil }
            versionID = id.uuidString.lowercased()
        }
        itemID = item.uuidString.lowercased()
    }

    func destination(item: DriveItem, path: [DriveFolderStep]?, versions: [DriveVersion] = [], showInFiles: Bool) -> DriveLinkDestination? {
        guard item.id == itemID else { return nil }
        if showInFiles {
            return path.map { .folder(DriveFolderDestination(path: $0, highlighted: item)) }
        }
        if item.isFolder {
            guard versionID == nil, let path else { return nil }
            let folder = DriveFolderStep(id: item.id, name: item.name, system: item.system)
            return .folder(DriveFolderDestination(path: path + [folder]))
        }
        let version = item.currentVersion
        if let versionID, version?.id != versionID {
            return versions.first { $0.id == versionID }.map { .document($0.deliveredFile) }
        }
        return version.map { .document($0.deliveredFile) }
    }
}

struct DriveFolderDestination: Equatable, Identifiable {
    let path: [DriveFolderStep]
    var highlighted: DriveItem? = nil

    var id: String { highlighted?.id ?? path.last?.id ?? "" }
}

enum DriveLinkDestination: Equatable {
    case document(DeliveredFile)
    case folder(DriveFolderDestination)
}

struct DriveReplyFile: Identifiable, Equatable {
    let url: URL
    let target: DriveLink
    let label: String

    var id: DriveLink { target }
}

struct DriveLinkContext: Hashable {
    let scope: String
    let authorization: String
}

enum SkillCommands {
    static func query(in draft: String, caret: NSRange) -> String? {
        guard draft.first == "/", caret.length == 0, caret.location > 0, caret.location <= draft.utf16.count,
              !draft.contains(where: \.isWhitespace) else { return nil }
        return draft
    }

    static func choices(for query: String, in skills: [DriveSkill]) -> [DriveSkill] {
        let prefix = query.lowercased()
        return Array(skills.lazy.filter { $0.command.lowercased().hasPrefix(prefix) }.prefix(6))
    }

    static func completing(_ draft: String, with command: String) -> String {
        guard query(in: draft, caret: NSRange(location: draft.utf16.count, length: 0)) != nil else { return draft }
        return command + " "
    }

    static func matches(_ text: String, in skills: [DriveSkill]) -> Bool {
        guard text.first == "/" else { return false }
        let word = text.prefix { !$0.isWhitespace }.lowercased()
        return skills.contains { $0.command.lowercased() == word }
    }
}

enum DriveDocumentKind: Equatable, Sendable {
    case image, pdf, markdown, text, html, other

    static func of(_ file: DeliveredFile) -> Self {
        if file.isPreviewImage { return .image }
        let mediaType = file.mediaType.split(separator: ";", omittingEmptySubsequences: false)[0]
            .trimmingCharacters(in: .whitespaces).lowercased()
        let fileExtension = (file.name as NSString).pathExtension.lowercased()
        if mediaType == "text/markdown" || ["md", "markdown"].contains(fileExtension) { return .markdown }
        guard let type = UTType(mimeType: mediaType).flatMap({ $0 == .data || $0.isDynamic ? nil : $0 }) ?? UTType(filenameExtension: fileExtension) else {
            return mediaType.hasPrefix("text/") ? .text : .other
        }
        if type.conforms(to: .pdf) { return .pdf }
        if type.conforms(to: .html) { return file.sizeBytes <= 10 * 1024 * 1024 ? .html : .other }
        if type.conforms(to: .plainText) || type.conforms(to: .json) || type.conforms(to: .sourceCode) || mediaType == "text/plain" { return .text }
        return .other
    }
}

enum DriveRules {
    static let maximumBytes = VideoSendRules.maxFileBytes

    static func isChatUpload(_ fileID: String) -> Bool {
        fileID.lowercased().hasPrefix("upload_") && UUID(uuidString: String(fileID.dropFirst(7))) != nil
    }

    static func showsHide(_ item: DriveItem) -> Bool {
        item.canHide && !item.isChatFiles && (!item.isFolder || (item.childCount ?? 0) == 0)
    }

    static func changesPlace(_ item: DriveItem) -> Bool { !item.isChatFiles }

    static func isPhoto(_ item: DriveItem) -> Bool {
        !item.isFolder && item.currentVersion?.deliveredFile.isPreviewImage == true
    }

    static func photos(in items: [DriveItem]) -> [DeliveredFile] {
        var seen = Set<String>()
        return items.filter(isPhoto).compactMap(\.currentVersion?.deliveredFile).filter { seen.insert($0.fileId).inserted }
    }

    static func keptPath(to parentID: String?, lookup: (String) -> DriveItem?) -> [DriveFolderStep]? {
        var parents: [DriveFolderStep] = []
        var seen: Set<String> = []
        var next = parentID
        while let id = next {
            guard seen.insert(id).inserted, let folder = lookup(id), folder.isFolder else { return nil }
            parents.append(DriveFolderStep(id: folder.id, name: folder.name, system: folder.system))
            next = folder.parentId
        }
        return parents.reversed()
    }

    static func merged(_ items: [DriveItem], with page: [DriveItem]) -> [DriveItem] {
        let known = Set(items.map(\.id))
        return items + page.filter { !known.contains($0.id) }
    }

    static func undo(_ version: DriveVersion, current: DriveVersion?) -> (baseVersionId: String, fromVersionId: String)? {
        guard let from = version.baseVersionId, let current else { return nil }
        return (current.id, from)
    }

    static func validName(_ name: String) -> String? {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.count <= 200, !trimmed.contains("/"), !trimmed.contains("\\"),
              trimmed.unicodeScalars.allSatisfy({ !CharacterSet.controlCharacters.contains($0) }) else { return nil }
        return trimmed
    }

    static func documentName(_ name: String) -> String? {
        guard let valid = validName(name) else { return nil }
        let named = ["md", "markdown", "txt"].contains((valid as NSString).pathExtension.lowercased()) ? valid : valid + ".md"
        return named.count <= 200 ? named : nil
    }

    static func people(members: [FamilyPerson], items: [DriveItem]) -> [DrivePerson] {
        var seen = Set<String>()
        let listed = members.map { DrivePerson(id: $0.userId, name: $0.name) }
            + items.compactMap { item in item.createdBy?.userId.map { DrivePerson(id: $0, name: item.createdBy?.name ?? "") } }
        return listed.filter { !$0.name.isEmpty && seen.insert($0.id).inserted }
    }

    static func isConflict(_ error: any Error) -> Bool {
        (error as? InstantAPIError).map { $0.statusCode == 409 && $0.code == "drive_version_conflict" } ?? false
    }

    static func isUnavailable(_ error: any Error) -> Bool {
        if let api = error as? InstantAPIError { return api.statusCode == 404 || api.statusCode == 403 }
        if let client = error as? InstantClientError, case .unexpectedHTTPStatus(let status) = client { return status == 404 || status == 403 }
        return false
    }

    static func failure(_ error: any Error, fallback: String) -> String {
        guard let api = error as? InstantAPIError, !api.message.isEmpty,
              ["author_only", "drive_system_folder", "drive_invalid_move", "drive_folder_not_empty", "not_found", "attachment_too_large"]
                .contains(api.code) else { return fallback }
        return api.message
    }
}

@MainActor @Observable final class DriveModel {
    typealias Fetch = @MainActor (DriveListQuery) async throws -> DriveListing
    typealias Keep = @MainActor (String, DriveListing) -> Void

    private(set) var location = DriveLocation()
    private(set) var items: [DriveItem] = []
    private(set) var nextCursor: String?
    private(set) var answered = false
    private(set) var failed = false
    private(set) var loadingMore = false
    @ObservationIgnored private var generation = 0

    func show(_ location: DriveLocation, kept: DriveListing?) {
        self.location = location
        generation += 1
        items = kept?.items ?? []
        nextCursor = kept?.nextCursor
        answered = false
        failed = false
        loadingMore = false
    }

    func refresh(fetch: Fetch, keep: Keep) async {
        let location = location, generation = generation
        do {
            let page = try await fetch(location.query)
            guard generation == self.generation else { return }
            items = page.items
            nextCursor = page.nextCursor
            answered = true
            failed = false
            keep(location.key, page)
        } catch {
            guard generation == self.generation, !(error is CancellationError) else { return }
            failed = true
        }
    }

    func loadMore(fetch: Fetch) async {
        guard answered, let cursor = nextCursor, !loadingMore else { return }
        let generation = generation
        var query = location.query
        query.cursor = cursor
        loadingMore = true
        defer { if generation == self.generation { loadingMore = false } }
        guard let page = try? await fetch(query), generation == self.generation else { return }
        items = DriveRules.merged(items, with: page.items)
        nextCursor = page.nextCursor
    }
}

extension AppModel {
    var driveOwnerKey: String { activeOwnerID?.lowercased() ?? "" }

    var driveLinkContext: DriveLinkContext? {
        guard let scope = listeningScope, let authorization = listeningAuthorizationID else { return nil }
        return DriveLinkContext(scope: scope, authorization: authorization)
    }

    func keptDrive(_ location: DriveLocation) -> DriveListing? {
        guard let data = try? mainChatSync.database?.keptDrivePage(owner: driveOwnerKey, list: location.key) else { return nil }
        return try? JSONDecoder().decode(DriveListing.self, from: data)
    }

    var keptDriveSkills: DriveSkillListing? {
        guard let context = driveLinkContext else { return nil }
        if let driveSkillsSnapshot, driveSkillsSnapshot.context == context { return driveSkillsSnapshot.listing }
        guard mainChatSync.scope == accountScope,
              let data = try? mainChatSync.database?.keptDrivePage(owner: driveOwnerKey, list: "skills") else { return nil }
        return try? JSONDecoder().decode(DriveSkillListing.self, from: data)
    }

    @discardableResult
    func refreshDriveSkills() async throws -> DriveSkillListing {
        guard let context = driveLinkContext, let client = listeningClient() else { throw CancellationError() }
        let owner = driveOwnerKey
        let epoch = mainChatSync.fileEpoch(owner: owner)
        driveSkillsRequest += 1
        let request = driveSkillsRequest
        let listing = try await client.driveSkills()
        try Task.checkCancellation()
        guard driveLinkContext == context, mainChatSync.fileEpoch(owner: owner) == epoch else { throw CancellationError() }
        guard request > driveSkillsApplied else { return keptDriveSkills ?? listing }
        driveSkillsApplied = request
        driveSkillsSnapshot = (context, listing)
        if mainChatSync.scope == accountScope, let raw = try? JSONEncoder().encode(listing) {
            try? mainChatSync.database?.keepDrivePage(owner: owner, list: "skills", raw: raw)
        }
        return listing
    }

    func keptDriveDestination(_ link: DriveLink, showInFiles: Bool) -> DriveLinkDestination? {
        guard mainChatSync.scope == accountScope, let database = mainChatSync.database,
              let item = try? database.keptDriveItem(owner: driveOwnerKey, id: link.itemID) else { return nil }
        let path = item.isFolder || showInFiles ? DriveRules.keptPath(to: item.parentId) { id in
            try? database.keptDriveItem(owner: driveOwnerKey, id: id)
        } : nil
        return link.destination(item: item, path: path, showInFiles: showInFiles)
    }

    func keptDriveItem(_ id: String) -> DriveItem? {
        guard mainChatSync.scope == accountScope, let database = mainChatSync.database else { return nil }
        return try? database.keptDriveItem(owner: driveOwnerKey, id: id)
    }

    func keptDriveUploadDestination(_ fileID: String) -> DriveFolderDestination? {
        guard mainChatSync.scope == accountScope, let database = mainChatSync.database,
              let item = try? database.keptDriveUpload(owner: driveOwnerKey, fileID: fileID),
              let path = DriveRules.keptPath(to: item.parentId, lookup: keptDriveItem) else { return nil }
        return DriveFolderDestination(path: path, highlighted: item)
    }

    func driveSource() -> (fetch: DriveModel.Fetch, keep: DriveModel.Keep)? {
        guard let client = listeningClient(), let scope = listeningScope, let authorization = listeningAuthorizationID else { return nil }
        let owner = driveOwnerKey
        let fetch: DriveModel.Fetch = { [weak self] query in
            let page = try await client.driveItems(query)
            guard let self, listeningScope == scope, listeningAuthorizationID == authorization else { throw CancellationError() }
            return page
        }
        let keep: DriveModel.Keep = { [weak self] key, listing in
            guard let self, listeningScope == scope, listeningAuthorizationID == authorization,
                  let raw = try? JSONEncoder().encode(listing) else { return }
            try? mainChatSync.database?.keepDrivePage(owner: owner, list: key, raw: raw)
        }
        return (fetch, keep)
    }

    var drivePeople: [FamilyPerson] {
        guard family.openFamily(activeOwnerID) != nil else { return [] }
        return family.members.filter { $0.status == "active" }.compactMap(\.person)
    }
}

enum DriveText {
    static var title: String { String(localized: "drive.title", defaultValue: "Files") }
    static var groupTitle: String { String(localized: "drive.groupTitle", defaultValue: "Group files") }
    static func title(inGroup: Bool) -> String { inGroup ? groupTitle : title }
    static var skills: String { String(localized: "Skills") }
    static var newSkill: String { String(localized: "New skill") }
    static var download: String { String(localized: "Download") }
    static var chatFiles: String { String(localized: "drive.chatFiles", defaultValue: "Chat files") }
    static var showInFiles: String { String(localized: "Show in Files") }
    static var unavailableLink: String { String(localized: "This file is no longer in Files") }

    static func newSkillDraft(inGroup: Bool) -> String {
        let request = String(localized: "Help me write a skill:")
        let separator = request.hasSuffix("：") ? "" : " "
        return (inGroup ? "@Impo " : "") + request + separator
    }

    static func name(_ item: DriveItem) -> String { item.isChatFiles ? chatFiles : item.name }
    static func name(_ step: DriveFolderStep) -> String { step.system == "chatFiles" ? chatFiles : step.name }

    static func filter(_ filter: DriveFilter) -> String {
        switch filter {
        case .all: String(localized: "All")
        case .photos: String(localized: "drive.filter.photos", defaultValue: "Photos")
        case .files: String(localized: "Files")
        case .person(_, let name): name
        }
    }

    static func person(_ author: FamilyAuthor?, agent: String) -> String {
        guard let author else { return agent }
        return author.isSelf ? String(localized: "Me") : author.name
    }

    static func when(_ value: String, now: Date = .now) -> String? {
        ServerDate.parse(value).map { TaskActivityLabel.text(for: $0, now: now) }
    }

    static func detail(_ item: DriveItem, agent: String, now: Date = .now) -> String {
        if item.isChatFiles { return String(localized: "Everything sent in chat") }
        if item.isFolder {
            let count = item.childCount ?? 0
            return [String(localized: "\(count) items"), when(item.updatedAt, now: now)].compactMap { $0 }.joined(separator: " · ")
        }
        var parts = [person(item.createdBy, agent: agent)]
        if let time = when(item.updatedAt, now: now) { parts.append(time) }
        if let bytes = item.currentVersion?.sizeBytes { parts.append(DeliveredFilesView.size(bytes)) }
        if let count = item.versionCount, count > 1 { parts.append(String(localized: "version \(count)")) }
        return parts.joined(separator: " · ")
    }

    static func author(_ version: DriveVersion, agent: String) -> String {
        let who: String
        if version.impo, let asked = version.requestedBy { who = String(localized: "\(agent) for \(asked.name)") }
        else if version.impo { who = agent }
        else { who = person(version.author, agent: agent) }
        return version.restoredFromVersionId == nil ? who : who + " · " + String(localized: "Undid a change")
    }

    static var conflict: String { String(localized: "Someone just changed this; refreshed.") }
    static var saveFailed: String { String(localized: "Couldn't save the change. Try again.") }

    static func other(_ version: DriveVersion?, agent: String) -> String? {
        guard let version else { return nil }
        if version.impo { return agent }
        guard let author = version.author, !author.isSelf, !author.name.isEmpty else { return nil }
        return author.name
    }

    static func status(_ writing: DriveWriting?, sending: Bool, other: (String) -> String?) -> DriveStatus? {
        guard let writing else { return nil }
        switch writing.refusal {
        case .conflict?:
            return DriveStatus(text: String(localized: "Couldn't combine your text with the newest version. Your text is kept on this device."), action: .useMyText, discards: true)
        case .rejected(let message)?:
            return DriveStatus(text: message ?? String(localized: "Couldn't save your text. It is kept on this device."), action: .retry, discards: true)
        case nil:
            break
        }
        if writing.draft != nil {
            return DriveStatus(text: String(localized: "You have unfinished changes on this device."), action: .continueEditing, discards: true)
        }
        if writing.unsaved != nil {
            return sending ? DriveStatus(text: String(localized: "Saving…"), busy: true)
                : DriveStatus(text: String(localized: "Saved on this device. It will be sent when you are online."), action: .retry)
        }
        switch writing.notice {
        case .combined(let onto, let keptBoth)?:
            let name = other(onto)
            if keptBoth > 0 {
                return DriveStatus(text: name.map { String(localized: "You and \($0) changed the same lines. Both are kept; places to check: \(keptBoth).") }
                    ?? String(localized: "The same lines were changed twice. Both are kept; places to check: \(keptBoth)."))
            }
            return DriveStatus(text: name.map { String(localized: "Combined with the changes \($0) made.") } ?? String(localized: "Combined with newer changes."))
        case .savedAsNew?:
            return DriveStatus(text: String(localized: "This file was no longer in Files. Your text is saved as a new document."))
        case nil:
            return nil
        }
    }

    static func state(_ writing: DriveWriting?, sending: Bool) -> String? {
        guard let writing else { return nil }
        if writing.refusal != nil { return String(localized: "Not saved yet") }
        if writing.unsaved != nil { return sending ? String(localized: "Saving…") : String(localized: "Saved on this device") }
        if writing.draft != nil { return String(localized: "Unfinished changes") }
        switch writing.notice {
        case .combined(_, let keptBoth)?:
            return keptBoth > 0 ? String(localized: "Both changes kept") : String(localized: "Combined with newer changes.")
        case .savedAsNew?:
            return String(localized: "Saved as a new document")
        case nil:
            return nil
        }
    }

    static func newer(_ name: String?) -> String {
        name.map { String(localized: "\($0) saved changes. They will be combined with yours when you finish.") }
            ?? String(localized: "A newer version was saved. It will be combined with yours when you finish.")
    }

    static func change(_ file: DriveFileReference, by author: String?) -> String {
        let name = file.name ?? title
        if file.change == "created" {
            return author.map { String(localized: "\($0) started \(name)") } ?? String(localized: "You started \(name)")
        }
        return author.map { String(localized: "\($0) changed \(name)") } ?? String(localized: "You changed \(name)")
    }
}

struct DriveStatus: Equatable {
    enum Action: Equatable { case useMyText, retry, continueEditing }

    let text: String
    var action: Action? = nil
    var discards = false
    var busy = false
}
