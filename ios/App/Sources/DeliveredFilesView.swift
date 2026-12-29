import CryptoKit
import SwiftUI
import UniformTypeIdentifiers
import InstantClient

/// Image attachments share a gallery; other files keep their native Quick Look actions.
struct DeliveredFilesView: View {
    let files: [DeliveredFile]
    var trailing = false
    var mark: OutgoingDelivery.Presentation = .none
    var messageID: String? = nil
    var imageActions = false
    @Environment(AppModel.self) private var model
    @Environment(\.messageMenu) private var menu
    @Environment(DriveLinkRoute.self) private var driveRoute: DriveLinkRoute?
    @State private var loading: String?
    @State private var error: String?
    @State private var downloadTask: Task<Void, Never>?
    @State private var sharing: SharedImage?
    @State private var code: ImageCodeChoice?
    @State private var notice: String?

    private struct SharedImage: Identifiable {
        let id = UUID()
        let url: URL
    }

    var body: some View {
        VStack(alignment: trailing ? .trailing : .leading, spacing: AppSpace.s2) {
            let images = files.filter { $0.isPreviewImage || $0.isVideo }
            DeliveredImagesView(files: images, trailing: trailing, mark: mark, messageID: messageID, loading: loading,
                                imageActions: imageMenus, videoActions: videoMenus)
            ForEach(Array(files.filter { !$0.isPreviewImage && !$0.isVideo }.enumerated()), id: \.element.id) { index, file in
                let actions = fileActions(file)
                Button { open(file) } label: { card(file) }
                    .buttonStyle(.plain)
                    .disabled(loading != nil)
                    .messageMenu(fileMenu(actions), in: RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
                    .accessibilityActions {
                        if let reveal = actions.showInFiles { Button(DriveText.showInFiles, action: reveal) }
                        Button(DriveText.download, action: actions.download)
                    }
                    .accessibilityLabel("\(file.name), \(Self.size(file.sizeBytes))")
                    .accessibilityHint("Opens the file")
                    .accessibilityIdentifier("message.file")
                    .deliveryMark(images.isEmpty && index == 0 ? mark : .none)
            }
            if let error {
                Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            } else if let notice {
                Text(notice).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("message.image.notice")
            }
        }
        .frame(maxWidth: .infinity, alignment: trailing ? .trailing : .leading)
        .padding(.leading, trailing ? ConversationStyle.senderInset : 0)
        .sheet(item: $sharing) { InviteActivityView(items: [$0.url]) }
        .imageCodeSheet($code)
        .onDisappear { downloadTask?.cancel() }
    }

    private var imageMenus: ((DeliveredFile) -> MessageMenu.ImageActions)? {
        guard imageActions else { return nil }
        return { file in imageMenu(file) }
    }

    private var videoMenus: ((DeliveredFile) -> MessageMenu.VideoActions)? {
        guard imageActions else { return nil }
        return { file in
            MessageMenu.VideoActions(share: { downloadOriginal(file) { sharing = SharedImage(url: $0) } },
                                     save: { saveToPhotos(file) })
        }
    }

    private func fileActions(_ file: DeliveredFile) -> MessageMenu.FileActions {
        let locate: (() -> Void)? = if let driveRoute, let context = model.driveLinkContext, DriveRules.isChatUpload(file.fileId) {
            { driveRoute.showUploadInFiles(file.fileId, from: context, using: model) }
        } else { nil }
        return MessageMenu.FileActions(showInFiles: locate, download: {
            downloadOriginal(file) { sharing = SharedImage(url: $0) }
        })
    }

    private func fileMenu(_ actions: MessageMenu.FileActions) -> MessageMenu {
        var fileMenu = menu ?? MessageMenu(text: { "" }, reply: nil)
        fileMenu.file = actions
        return fileMenu
    }

    private func imageMenu(_ file: DeliveredFile) -> MessageMenu.ImageActions {
        let found = ImageCodeScanner.shared.action(for: file.fileId)
        return MessageMenu.ImageActions(copy: { downloadOriginal(file) { try await Self.copyImage($0, file: file) } },
                                        share: { downloadOriginal(file) { sharing = SharedImage(url: $0) } },
                                        saveToPhotos: { saveToPhotos(file) },
                                        openCode: found.map { action in { ImageCodeOpen.inChat(action, model: model) { code = $0 } } })
    }

    private func saveToPhotos(_ file: DeliveredFile) {
        guard loading == nil else { return }
        notice = SavedPhotoText.saving
        downloadOriginal(file) { url in
            do {
                try await PhotoSaver.save(file.isVideo ? .video(url, name: file.name) : .image(url, name: file.name))
                showNotice(SavedPhotoText.saved)
            } catch {
                notice = nil
                self.error = PhotoSaver.message(for: error, video: file.isVideo)
            }
        }
    }

    private func showNotice(_ text: String) {
        notice = text
        UIAccessibility.post(notification: .announcement, argument: text)
        Task {
            try? await Task.sleep(for: .seconds(2))
            if notice == text { notice = nil }
        }
    }

    private func downloadOriginal(_ file: DeliveredFile, then perform: @escaping @MainActor (URL) async throws -> Void) {
        guard loading == nil else { return }
        loading = file.fileId; error = nil
        downloadTask = Task {
            defer { loading = nil; if notice == SavedPhotoText.saving { notice = nil } }
            do {
                let url = try await model.downloadFile(file)
                try Task.checkCancellation()
                try await perform(url)
            } catch is CancellationError { }
            catch { self.error = Self.openError(error, file: file) }
        }
    }

    private static func copyImage(_ url: URL, file: DeliveredFile) async throws {
        let data = try await Task.detached(priority: .userInitiated) { try Data(contentsOf: url) }.value
        let mediaType = file.mediaType.split(separator: ";", omittingEmptySubsequences: false)[0].trimmingCharacters(in: .whitespaces)
        let type = UTType(mimeType: mediaType) ?? UTType(filenameExtension: (file.name as NSString).pathExtension)
        if let type, type.conforms(to: .image), !type.conforms(to: .svg), UIImage(data: data) != nil {
            UIPasteboard.general.setData(data, forPasteboardType: type.identifier)
        } else {
            UIPasteboard.general.image = try await DeliveredImageDecoder.load(url, maximumPixels: 2400, priority: .userInitiated)
        }
    }

    private func card(_ file: DeliveredFile) -> some View {
        ChatFileCard(name: file.name, mediaType: file.mediaType, size: Self.size(file.sizeBytes), loading: loading == file.fileId,
                     still: FileStillRules.canMake(file) ? .delivered(file) : nil)
    }

    private func open(_ file: DeliveredFile) {
        loading = file.fileId; error = nil
        downloadTask = Task {
            defer { loading = nil }
            do { try await FileQuickLook.shared.open(file, using: model) }
            catch is CancellationError { }
            catch { self.error = Self.openError(error, file: file) }
        }
    }

    private static func openError(_ error: any Error, file: DeliveredFile) -> String {
        if DriveRules.isChatUpload(file.fileId), DriveRules.isUnavailable(error) { return DriveText.unavailableLink }
        return String(localized: "Couldn't open \(file.name). Check your connection and try again.")
    }

    static func size(_ bytes: Int, locale: Locale = .current) -> String {
        let bytes = max(0, bytes)
        if bytes < 1_000 { return "\(bytes.formatted(.number.locale(locale))) B" }

        let units: [UnitInformationStorage] = [.kilobytes, .megabytes, .gigabytes, .terabytes, .petabytes, .exabytes]
        var value = Double(bytes) / 1_000
        var unit = 0
        while value >= 1_000 && unit + 1 < units.count {
            value /= 1_000
            unit += 1
        }
        return Measurement(value: value, unit: units[unit]).formatted(
            .measurement(width: .abbreviated, usage: .asProvided,
                         numberFormatStyle: .number.precision(.fractionLength(value < 10 ? 1 : 0)))
                .locale(locale)
        )
    }
}

struct ChatFileCard: View {
    let name: String
    let mediaType: String
    let size: String?
    let loading: Bool
    var still: FileCardStill? = nil

    var body: some View {
        VStack(spacing: 0) {
            if let still { FileCardPage(source: still, name: name, mediaType: mediaType).id(still.id) }
            details
        }
        .frame(maxWidth: 360, alignment: .leading)
        .paperSurface(cornerRadius: AppRadii.lg)
        .contentShape(RoundedRectangle(cornerRadius: AppRadii.lg))
    }

    private var details: some View {
        HStack(spacing: AppSpace.s3) {
            FileTypeTile(name: name, mediaType: mediaType)
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                    .lineLimit(2).multilineTextAlignment(.leading)
                if let size {
                    Text(verbatim: size).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if loading { ProgressView().controlSize(.small).accessibilityHidden(true) }
        }
        .padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2).frame(minHeight: 64)
    }
}

extension DeliveredFile {
    var isPreviewImage: Bool {
        let type = mediaType.split(separator: ";", omittingEmptySubsequences: false)[0]
            .trimmingCharacters(in: .whitespaces).lowercased()
        if type.hasPrefix("image/") { return true }
        return (type.isEmpty || type == "application/octet-stream")
            && ["jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif", "bmp", "tif", "tiff", "svg"]
                .contains((name as NSString).pathExtension.lowercased())
    }
}

/// Downloaded reply files. Cleared with the rest of an account's local state.
enum DeliveredFileCache {
    static var directory: URL {
        FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("DeliveredFiles", isDirectory: true)
    }
    static func clear() { try? FileManager.default.removeItem(at: directory) }
    static let limit: Int64 = 1_000_000_000

    static func markUsed(_ file: URL) {
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: file.path)
    }

    static func trim(to limit: Int64 = limit, root: URL = directory) {
        let keys: Set<URLResourceKey> = [.isRegularFileKey, .totalFileAllocatedSizeKey, .fileSizeKey, .contentModificationDateKey]
        guard let walk = FileManager.default.enumerator(at: root, includingPropertiesForKeys: Array(keys), errorHandler: { _, _ in true }) else { return }
        var files: [(url: URL, bytes: Int64, used: Date)] = []
        for case let url as URL in walk {
            guard let values = try? url.resourceValues(forKeys: keys), values.isRegularFile == true else { continue }
            files.append((url, Int64(values.totalFileAllocatedSize ?? values.fileSize ?? 0), values.contentModificationDate ?? .distantPast))
        }
        var total = files.reduce(Int64(0)) { $0 + $1.bytes }
        for file in files.sorted(by: { $0.used < $1.used }) {
            guard total > limit else { break }
            guard (try? FileManager.default.removeItem(at: file.url)) != nil else { continue }
            total -= file.bytes
            let folder = file.url.deletingLastPathComponent()
            if (try? FileManager.default.contentsOfDirectory(atPath: folder.path))?.isEmpty == true { try? FileManager.default.removeItem(at: folder) }
        }
    }

    static func trimSoon() {
        Task.detached(priority: .background) { trim() }
    }

    static func folder(_ scope: String, root: URL = directory) -> URL {
        let hash = SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
        return root.appendingPathComponent(hash, isDirectory: true)
    }

    static func purge(_ purge: MainChatDatabase.FilePurge, account: String, root: URL = directory) throws {
        let scope = account + AppModel.ownerSuffix(purge.scopeOwner.isEmpty ? nil : purge.scopeOwner)
        let folder = folder(scope, root: root)
        let path: URL
        if purge.fileID.isEmpty { path = folder }
        else {
            guard purge.fileID.range(of: "^[A-Za-z0-9_-]{1,256}$", options: .regularExpression) != nil else { return }
            path = folder.appendingPathComponent(purge.fileID, isDirectory: true)
        }
        do { try FileManager.default.removeItem(at: path) }
        catch let error as CocoaError where error.code == .fileNoSuchFile || error.code == .fileReadNoSuchFile { }
    }

    static func sweep(account: String, keeping spaces: [MessageSyncSpace], root: URL = directory) throws {
        let allowed = Set([folder(account, root: root).lastPathComponent] + spaces.map {
            folder(account + AppModel.ownerSuffix($0.kind == "personal" ? nil : $0.ownerId), root: root).lastPathComponent
        })
        guard FileManager.default.fileExists(atPath: root.path) else { return }
        for entry in try FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)
        where !allowed.contains(entry.lastPathComponent) && entry.lastPathComponent.range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil {
            try FileManager.default.removeItem(at: entry)
        }
    }

    static func processPurges(in database: MainChatDatabase, account: String, root: URL = directory, invalidate: (String) -> Void) {
        guard let requests = try? database.pendingFilePurges() else { return }
        for request in requests {
            invalidate(request.scopeOwner)
            do {
                let shared = if request.fileID.isEmpty { false }
                    else { try database.hasFileReference(scopeOwner: request.scopeOwner, fileID: request.fileID) }
                if !shared { try purge(request, account: account, root: root) }
                try database.finishFilePurge(request, stillReadable: shared)
            } catch { }
        }
    }
}
