import SwiftUI
import PhotosUI
import CryptoKit
import CoreTransferable
import InstantClient
import UniformTypeIdentifiers
import AVFoundation
import ImageIO

final class LocalAttachment: Sendable, Equatable, Transferable {
    enum Failure: Error { case tooLarge }
    let url: URL
    let bytes: Data

    static func == (lhs: LocalAttachment, rhs: LocalAttachment) -> Bool { lhs === rhs }

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { received in
            try LocalAttachment(copying: received.file)
        }
    }

    init(copying source: URL, inbox: Bool = false) throws {
        let access = source.startAccessingSecurityScopedResource()
        defer { if access { source.stopAccessingSecurityScopedResource() } }
        let properties = try source.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey, .isSymbolicLinkKey])
        guard properties.isRegularFile == true, properties.isSymbolicLink != true, let size = properties.fileSize, size > 0 else {
            throw CocoaError(.fileReadCorruptFile)
        }
        guard size <= VideoSendRules.maxFileBytes else { throw Failure.tooLarge }
        let copy = try inbox ? VideoWork.adopt(source) : VideoWork.keep(source)
        do {
            let data = try Data(contentsOf: copy, options: .alwaysMapped)
            guard data.count == size else { throw CocoaError(.fileReadCorruptFile) }
            url = copy
            bytes = data
        } catch {
            VideoWork.discard(copy)
            throw error
        }
    }

    init(staging data: Data) throws {
        guard data.count <= VideoSendRules.maxFileBytes else { throw Failure.tooLarge }
        let copy = try VideoWork.place("image")
        do {
            try data.write(to: copy, options: .completeFileProtectionUntilFirstUserAuthentication)
            bytes = try Data(contentsOf: copy, options: .alwaysMapped)
            url = copy
        } catch {
            VideoWork.discard(copy)
            throw error
        }
    }

    deinit { VideoWork.discard(url) }
}

/// A file handed to the composer from outside the pickers (Share to Impo, contracts/share-to-impo.md).
struct IncomingAttachment: Equatable {
    let name: String
    let mediaType: String
    var original: LocalAttachment? = nil
    var video: URL? = nil
}

private struct UploadDraft: Identifiable {
    let scope: String
    let id: String
    let name: String
    let mediaType: String
    var bytes: Data
    let previewID = UUID().uuidString.lowercased()
    var file: ChatUpload { ChatUpload(id: id, name: name, mediaType: mediaType, previewID: previewID, video: video) }
    var error: String?
    var isVideo = false
    var load: (@MainActor @Sendable (TransferProgress) async throws -> URL)? = nil
    var loading = false
    var source: URL? = nil
    var prepared: URL? = nil
    var original: LocalAttachment? = nil
    var uploadURL: URL? { prepared ?? original?.url }
    var refused = false
    var preparing: Double? = nil
    var interrupted = false
    var restarts = 0
    var sent: Double? = nil
    var video: AttachmentVideo? = nil
    var poster: ImageEncoder.Encoded? = nil
}

private struct PictureSlot {
    let item: PhotosPickerItem
    let id: String
}

@MainActor private enum KeptUploadDrafts {
    struct Kept {
        var drafts: [UploadDraft]
        var order: [String]
        var pictures: [PictureSlot] = []
    }
    static var byScope: [String: Kept] = [:]
}

private enum ComposerEntry: Identifiable {
    case file(UploadedAttachment)
    case draft(UploadDraft)

    var id: String {
        switch self { case .file(let file): file.id; case .draft(let draft): draft.id }
    }
    var name: String {
        switch self { case .file(let file): file.name; case .draft(let draft): draft.name }
    }
    var mediaType: String {
        switch self { case .file(let file): file.mediaType; case .draft(let draft): draft.mediaType }
    }
    var draft: UploadDraft? {
        guard case .draft(let draft) = self else { return nil }
        return draft
    }
    var isVideo: Bool {
        switch self { case .file(let file): file.deliveredFile.isVideo; case .draft(let draft): draft.isVideo }
    }
    var durationMs: Int? {
        switch self { case .file(let file): file.video?.durationMs; case .draft(let draft): draft.video?.durationMs }
    }
    static func ordered(_ entries: [ComposerEntry], by order: [String]) -> [ComposerEntry] {
        ComposerThumbnail.ordered(entries, id: \.id, by: order)
    }
}

enum ComposerThumbnail {
    static let side: CGFloat = 64
    static let cornerRadius = AppRadii.md

    static func isImage(name: String, mediaType: String) -> Bool {
        DeliveredFile(fileId: "", name: name, mediaType: mediaType, sizeBytes: 0).isPreviewImage
    }

    nonisolated static func maximumPixelSize(width: Int, height: Int, scale: CGFloat) -> Int {
        let target = (Double(side) * min(max(Double(scale), 1), 3)).rounded(.up)
        let shorter = Double(max(1, min(width, height))), longer = Double(max(1, width, height))
        let cap = Int(target) * 8
        guard shorter > target else { return min(Int(longer), cap) }
        return min(Int((longer * target / shorter).rounded(.up)), cap)
    }

    static func ordered<Item>(_ items: [Item], id: (Item) -> String, by order: [String]) -> [Item] {
        let rank = Dictionary(order.enumerated().map { ($1, $0) }, uniquingKeysWith: { first, _ in first })
        return items.enumerated()
            .sorted { (rank[id($0.element)] ?? -1, $0.offset) < (rank[id($1.element)] ?? -1, $1.offset) }
            .map(\.element)
    }

    nonisolated static func decode(_ data: Data, scale: CGFloat) async -> UIImage? {
        await Task.detached(priority: .utility) {
            thumbnail(CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary), scale: scale)
        }.value
    }

    nonisolated static func decode(_ url: URL, scale: CGFloat) async -> UIImage? {
        await Task.detached(priority: .utility) {
            thumbnail(CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary), scale: scale)
        }.value
    }

    nonisolated private static func thumbnail(_ source: CGImageSource?, scale: CGFloat) -> UIImage? {
        guard let source, let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? Int, let height = properties[kCGImagePropertyPixelHeight] as? Int,
              width > 0, height > 0,
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                  kCGImageSourceCreateThumbnailFromImageAlways: true,
                  kCGImageSourceCreateThumbnailWithTransform: true,
                  kCGImageSourceThumbnailMaxPixelSize: maximumPixelSize(width: width, height: height, scale: scale),
                  kCGImageSourceShouldCacheImmediately: true
              ] as CFDictionary) else { return nil }
        return UIImage(cgImage: image)
    }
}

/// The camera, both pickers and recent photos share one upload path. Only ready, account-owned IDs enter message commands.
struct AttachmentPicker<Content: View>: View {
    @Environment(AppModel.self) private var model
    @Binding var files: [UploadedAttachment]
    @Binding var blocked: Bool
    var disabled = false
    var allowsPendingSend = false
    var keepsBySpace = false
    var incoming: Binding<[IncomingAttachment]>?
    @ViewBuilder var composer: (AttachmentActions) -> Content
    @State private var importing = false
    @State private var capturing = false
    @State private var showingPhotos = false
    @State private var pickerOwner: String?
    @State private var selectionJob: Task<Void, Never>?
    @State private var reading = false
    @State private var importJobs: [UUID: Task<Void, Never>] = [:]
    @State private var photos: [PhotosPickerItem] = []
    @State private var drafts: [UploadDraft] = []
    @State private var jobs: [String: Task<UploadedAttachment, Error>] = [:]
    @State private var notice: String?
    @State private var order: [String] = []
    @State private var thumbnails: [String: UIImage] = [:]
    @State private var decoding: Set<String> = []
    @State private var undecodable: Set<String> = []
    @State private var preparing: [String: Task<Void, Never>] = [:]
    @State private var reserved: Set<String> = []
    @State private var selections = 0
    @State private var unread: [PictureSlot] = []
    @State private var screenHold = UUID().uuidString
    @Environment(\.displayScale) private var displayScale
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            if !files.isEmpty || !drafts.isEmpty {
                let entries = ComposerEntry.ordered(files.map(ComposerEntry.file) + drafts.map(ComposerEntry.draft), by: order)
                ScrollViewReader { row in
                    ScrollView(.horizontal) {
                        HStack(spacing: AppSpace.s2) {
                            ForEach(entries) { entry in
                                Group { if showsThumbnail(entry) { thumbnailTile(entry) } else { fileChip(entry) } }.id(entry.id)
                            }
                        }
                    }
                    .defaultScrollAnchor(.trailing)
                    .onChange(of: order.last) { _, added in
                        guard let added else { return }
                        withAnimation { row.scrollTo(added, anchor: .trailing) }
                    }
                }
                .scrollIndicators(.hidden).frame(height: entries.contains(where: showsThumbnail) ? ComposerThumbnail.side : 44)
            }
            if let problem = videoProblem { videoProblemNotice(problem) }
            else if let videoStatus {
                Text(videoStatus).font(AppFont.meta).monospacedDigit().foregroundStyle(InstantStyle.muted).accessibilityIdentifier("composer.video.status")
            }
            if let notice { Text(notice).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
            composer(AttachmentActions(
                disabled: disabled || model.liveClient() == nil || files.count + drafts.count >= 8,
                remaining: max(0, 8 - files.count - drafts.count),
                hasUploads: !drafts.isEmpty,
                hasFailedUploads: drafts.contains { $0.error != nil },
                isReading: reading || !importJobs.isEmpty || drafts.contains { $0.bytes.isEmpty },
                hasVideoProblem: videoProblem != nil,
                handoff: handoff,
                openCamera: openCamera,
                openPhotos: { pickerOwner = model.listeningScope; showingPhotos = true },
                openFiles: { pickerOwner = model.listeningScope; importing = true },
                addPhotos: addPhotos))
        }
        .fullScreenCover(isPresented: $capturing) {
            CameraCapture(recorded: { url in
                guard model.listeningScope == pickerOwner else { VideoWork.discard(url); return }
                guard let url else { notice = String(localized: "Couldn't use that video. Choose it again."); return }
                addVideo(source: url)
            }) { image in
                capturing = false
                guard let image, model.listeningScope == pickerOwner else { return }
                addCamera(image)
            }.ignoresSafeArea()
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data], allowsMultipleSelection: true) { result in
            guard model.listeningScope == pickerOwner else { return }
            do { importFiles(try result.get()) }
            catch { notice = String(localized: "Couldn't open that file. Try choosing it again.") }
        }
        .photosPicker(isPresented: $showingPhotos, selection: $photos, maxSelectionCount: max(1, 8 - files.count - drafts.count), matching: .any(of: [.images, .videos]))
        .onChange(of: photos) { _, selection in
            guard !selection.isEmpty, let owner = pickerOwner, model.listeningScope == owner else { return }
            photos = []
            let slots = selection.map { PictureSlot(item: $0, id: UUID().uuidString.lowercased()) }
            reserved.formUnion(slots.map(\.id)); order += slots.map(\.id)
            for slot in slots where Self.isMovie(slot.item) { addMovie(slot.item, id: slot.id) }
            let pictures = slots.filter { !Self.isMovie($0.item) }
            guard !pictures.isEmpty else { return }
            readPictures(pictures, owner: owner)
        }
        .onChange(of: model.listeningScope) { old, new in changeScope(from: old, to: new) }
        .onChange(of: scenePhase) { _, phase in
            guard phase == .active else { return }
            for draft in drafts where draft.interrupted { prepare(draft) }
        }
        .task(id: files.map(\.id)) { await loadUploadedThumbnails() }
        .onChange(of: files.map(\.id) + drafts.map(\.id)) { _, _ in pruneThumbnails() }
        // Shared files upload here exactly like picked ones; nothing is sent until the person sends.
        .onChange(of: incoming?.wrappedValue ?? [], initial: true) { _, files in
            guard !files.isEmpty, model.listeningScope != nil else { return }
            incoming?.wrappedValue = []
            addShared(files)
        }
        .onAppear { restoreKept(model.listeningScope) }
        .onDisappear {
            if keepsBySpace, let scope = model.listeningScope { keep(scope) } else { discardVideos() }
            selectionJob?.cancel(); selectionJob = nil; reading = false; cancelImports(); unread = []
            for job in jobs.values { job.cancel() }
            for job in preparing.values { job.cancel() }
            jobs = [:]; preparing = [:]; drafts = []; reserved = []; pruneThumbnails(); syncBlocked()
        }
    }

    private func readPictures(_ pictures: [PictureSlot], owner: String) {
        let earlier = selectionJob
        unread += pictures
        selections += 1; reading = true; syncBlocked()
        let current = selections
        selectionJob = Task {
            await withTaskCancellationHandler { await earlier?.value } onCancel: { earlier?.cancel() }
            var missing = 0
            for slot in pictures {
                guard !Task.isCancelled, model.listeningScope == owner else { return }
                do {
                    guard let source = try await slot.item.loadTransferable(type: LocalAttachment.self), let upload = await Self.photoUpload(source.bytes)
                    else { throw InstantClientError.invalidResponse }
                    guard !Task.isCancelled, model.listeningScope == owner else { return }
                    unread.removeAll { $0.id == slot.id }
                    addPhoto(source, as: upload, id: slot.id)
                } catch {
                    if !Task.isCancelled, model.listeningScope == owner {
                        unread.removeAll { $0.id == slot.id }
                        release(slot.id)
                        if error is LocalAttachment.Failure { notice = String(localized: "Choose a file up to 200 MB.") }
                        else { missing += 1 }
                    }
                }
            }
            if missing > 0, !Task.isCancelled, model.listeningScope == owner { notice = Self.missingPhotos(missing) }
            guard !Task.isCancelled, model.listeningScope == owner, selections == current else { return }
            reading = false; syncBlocked()
        }
    }

    private func showsThumbnail(_ entry: ComposerEntry) -> Bool {
        entry.isVideo || ComposerThumbnail.isImage(name: entry.name, mediaType: entry.mediaType) && !undecodable.contains(entry.id)
    }

    private func remove(_ entry: ComposerEntry) {
        switch entry {
        case .file(let file): files.removeAll { $0.id == file.id }
        case .draft(let draft):
            jobs.removeValue(forKey: draft.id)?.cancel(); preparing.removeValue(forKey: draft.id)?.cancel()
            discard(drafts.first { $0.id == draft.id })
            drafts.removeAll { $0.id == draft.id }; syncBlocked()
        }
    }

    private func discard(_ draft: UploadDraft?) { VideoWork.discard(draft?.source); VideoWork.discard(draft?.prepared) }

    private func release(_ id: String) {
        reserved.remove(id)
        pruneThumbnails()
    }

    private var videoProblem: String? {
        ComposerThumbnail.ordered(drafts, id: \.id, by: order).first { $0.isVideo && $0.bytes.isEmpty && $0.error != nil }?.error
    }

    private var videoStatus: String? {
        guard let draft = ComposerThumbnail.ordered(drafts, id: \.id, by: order).first(where: { $0.isVideo && $0.error == nil }) else { return nil }
        func percent(_ fraction: Double) -> String { min(1, max(0, fraction)).formatted(.percent.precision(.fractionLength(0))) }
        if draft.loading {
            guard let read = draft.preparing, read > 0 else { return String(localized: "Reading video…") }
            return String(localized: "Reading video… \(percent(read))")
        }
        if let prepared = draft.preparing { return String(localized: "Preparing video… \(percent(prepared))") }
        return String(localized: "Uploading video… \(percent(draft.sent ?? 0))")
    }

    private func videoProblemNotice(_ problem: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
            ImpoIcon("exclamationmark.circle", size: 16).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: AppSpace.s1) {
                Text(problem).fontWeight(.semibold)
                Text("Remove the video to send your message without it.")
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        .font(AppFont.meta).foregroundStyle(InstantStyle.record)
        .accessibilityElement(children: .combine).accessibilityIdentifier("composer.video.problem")
    }

    private static func sizeProblem(bytes: Int, expected: Bool) -> String {
        let size = VideoSendRules.megabytes(bytes).formatted(.number.precision(.fractionLength(0...1)))
        return expected ? String(localized: "This video would be about \(size) MB after compression. The limit is 200 MB. Trim the video or send it in parts.")
            : String(localized: "This video is \(size) MB after compression. The limit is 200 MB. Trim the video or send it in parts.")
    }

    private func fileChip(_ entry: ComposerEntry) -> some View {
        HStack {
            FileTypeTile(name: entry.name, mediaType: entry.mediaType)
            switch entry {
            case .file(let file):
                Text(file.name).lineLimit(1).frame(maxWidth: 170)
                Button { remove(entry) } label: { ImpoIcon("xmark").frame(width: 44, height: 44) }
                    .accessibilityLabel("Remove \(file.name)").disabled(disabled)
            case .draft(let draft):
                if draft.error == nil { ProgressView().controlSize(.small) }
                Text(draft.name).lineLimit(1).frame(maxWidth: 130)
                if draft.error != nil { Button("Retry") { retry(draft) }.frame(minHeight: 44) }
                Button { remove(entry) } label: { ImpoIcon("xmark").frame(width: 44, height: 44) }
                    .accessibilityLabel("Remove \(draft.name)")
            }
        }.font(AppFont.meta).foregroundStyle(InstantStyle.ink).padding(.leading, AppSpace.s3).background(InstantStyle.secondary, in: Capsule())
    }

    private func thumbnailTile(_ entry: ComposerEntry) -> some View {
        let draft = entry.draft
        let failed = draft?.error != nil
        return HStack(spacing: AppSpace.s1) {
            Color.clear
                .frame(width: ComposerThumbnail.side, height: ComposerThumbnail.side)
                .background(InstantStyle.secondary)
                .overlay {
                    if let image = thumbnails[entry.id] { Image(uiImage: image).resizable().scaledToFill().allowsHitTesting(false) }
                    else { ImpoIcon(entry.isVideo ? "file-video" : "photo", size: 20).foregroundStyle(InstantStyle.muted) }
                }
                .overlay {
                    if draft != nil { Color.black.opacity(0.35) }
                    if failed { ImpoIcon("exclamationmark.circle", size: 20).foregroundStyle(.white) }
                    else if let draft, draft.isVideo { VideoTransferRing(fraction: draft.preparing ?? draft.sent ?? 0) }
                    else if draft != nil { ProgressView().progressViewStyle(.circular).tint(.white) }
                    else if entry.isVideo { VideoMark(durationMs: entry.durationMs, compact: true) }
                }
                .clipShape(RoundedRectangle(cornerRadius: ComposerThumbnail.cornerRadius, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: ComposerThumbnail.cornerRadius, style: .continuous))
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(entry.isVideo ? Text("Video, \(entry.name)") : Text("Image, \(entry.name)"))
                .accessibilityValue(failed ? (draft?.bytes.isEmpty == true ? draft?.error ?? "" : String(localized: "Upload failed")) : draft?.preparing != nil ? String(localized: "Preparing video")
                                    : draft != nil ? String(localized: "Uploading") : "")
                .accessibilityIdentifier(entry.isVideo ? "composer.video" : "composer.image")
                .overlay(alignment: .topTrailing) {
                    Button { remove(entry) } label: {
                        ImpoIcon("xmark", size: 11).foregroundStyle(.white)
                            .frame(width: 22, height: 22).background(Color.black.opacity(0.55), in: Circle())
                            .padding(AppSpace.s1).frame(width: 44, height: 44, alignment: .topTrailing).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Remove \(entry.name)").disabled(draft == nil && disabled)
                }
            if let draft, failed, !draft.refused {
                Button("Retry") { retry(draft) }.font(AppFont.meta).frame(minHeight: 44)
                    .accessibilityLabel("Retry \(draft.name)")
            }
        }
        .accessibilityElement(children: .contain)
    }

    private func makeThumbnail(_ draft: UploadDraft) {
        if draft.isVideo {
            if let data = draft.poster?.data, let image = UIImage(data: data) { thumbnails[draft.id] = image }
            return
        }
        guard ComposerThumbnail.isImage(name: draft.name, mediaType: draft.mediaType), let owner = model.listeningScope else { return }
        decoding.insert(draft.id)
        Task {
            let image = await ComposerThumbnail.decode(draft.bytes, scale: displayScale)
            decoding.remove(draft.id)
            guard model.listeningScope == owner, files.contains(where: { $0.id == draft.id }) || drafts.contains(where: { $0.id == draft.id }) else { return }
            if let image { thumbnails[draft.id] = image } else { undecodable.insert(draft.id) }
        }
    }

    private func loadUploadedThumbnails() async {
        guard let owner = model.listeningScope else { return }
        for file in files where (ComposerThumbnail.isImage(name: file.name, mediaType: file.mediaType) || file.deliveredFile.isVideo && file.preview != nil)
            && thumbnails[file.id] == nil && !undecodable.contains(file.id) && !decoding.contains(file.id) {
            var image: UIImage?
            if let url = try? await model.downloadThumbnail(file.deliveredFile) { image = await ComposerThumbnail.decode(url, scale: displayScale) }
            guard !Task.isCancelled, model.listeningScope == owner, files.contains(where: { $0.id == file.id }) else { return }
            if let image { thumbnails[file.id] = image } else { undecodable.insert(file.id) }
        }
    }

    private func pruneThumbnails() {
        let present = Set(files.map(\.id) + drafts.map(\.id))
        thumbnails = thumbnails.filter { present.contains($0.key) }
        undecodable.formIntersection(present)
        reserved.subtract(present)
        order.removeAll { !present.contains($0) && !reserved.contains($0) }
    }

    private func readSource(_ work: @escaping @MainActor () async -> Void) {
        let id = UUID()
        importJobs[id] = Task { @MainActor in
            if !Task.isCancelled { await work() }
            importJobs[id] = nil
            syncBlocked()
        }
        syncBlocked()
    }

    private func cancelImports() {
        for job in importJobs.values { job.cancel() }
        importJobs = [:]
    }

    private func addPhotos(_ count: Int, _ read: @escaping @MainActor (Int) async -> Data?) {
        guard let owner = model.listeningScope else { return }
        readSource {
            var missing = 0
            for index in 0..<count {
                guard !Task.isCancelled, model.listeningScope == owner else { return }
                guard let data = await read(index) else { missing += 1; continue }
                guard data.count <= VideoSendRules.maxFileBytes else {
                    if !Task.isCancelled, model.listeningScope == owner { notice = String(localized: "Choose a file up to 200 MB.") }
                    continue
                }
                guard let upload = await Self.photoUpload(data) else { missing += 1; continue }
                guard !Task.isCancelled, model.listeningScope == owner else { return }
                switch upload {
                case .sendCopy(let copy): add(name: Self.photoName(nil, fileExtension: "jpg"), mediaType: "image/jpeg", bytes: copy.data)
                case .original:
                    do {
                        let source = try await Task.detached(priority: .userInitiated) { try LocalAttachment(staging: data) }.value
                        guard !Task.isCancelled, model.listeningScope == owner else { return }
                        addPhoto(source, as: upload)
                    } catch { missing += 1 }
                }
            }
            if missing > 0, !Task.isCancelled, model.listeningScope == owner { notice = Self.missingPhotos(missing) }
        }
    }

    private static func missingPhotos(_ count: Int) -> String {
        count == 1 ? String(localized: "Couldn't load that photo. Try choosing it again.")
            : String(localized: "Couldn't load \(count) photos. Try choosing them again.")
    }

    private func addCamera(_ image: UIImage) {
        guard let owner = model.listeningScope else { return }
        readSource {
            let copy = await Task.detached(priority: .userInitiated) { ImageEncoder.sendCopy(of: image) }.value
            guard !Task.isCancelled, model.listeningScope == owner else { return }
            guard let copy else { notice = String(localized: "Couldn't use that photo. Take it again."); return }
            add(name: Self.photoName(nil, fileExtension: "jpg"), mediaType: "image/jpeg", bytes: copy.data)
        }
    }

    private static func isMovie(_ item: PhotosPickerItem) -> Bool {
        let types = item.supportedContentTypes
        return types.contains { $0.conforms(to: .movie) } && !types.contains { $0.conforms(to: .image) }
    }

    private func addMovie(_ item: PhotosPickerItem, id: String) {
        addVideo(id: id) { progress in
            let load = MovieLoad()
            let watch = Task { while !Task.isCancelled { progress.set(load.fraction); try? await Task.sleep(for: .milliseconds(250)) } }
            defer { watch.cancel() }
            return try await load.url(item)
        }
    }

    private func addVideo(id: String = UUID().uuidString.lowercased(), source: URL? = nil, load: (@MainActor @Sendable (TransferProgress) async throws -> URL)? = nil) {
        guard files.count + drafts.count < 8 else { VideoWork.discard(source); release(id); notice = String(localized: "Attach up to eight files per message."); return }
        guard let scope = model.listeningScope else { VideoWork.discard(source); release(id); return }
        let draft = UploadDraft(scope: scope, id: id, name: VideoSendRules.fileName(), mediaType: VideoSendRules.mediaType, bytes: Data(), isVideo: true,
                                load: load, source: source, preparing: 0)
        notice = nil
        drafts.append(draft)
        if !order.contains(id) { order.append(id) }
        if source == nil { read(draft) } else { prepare(draft) }
    }

    private func read(_ draft: UploadDraft) {
        guard let load = draft.load, let owner = model.listeningScope else { return }
        let id = draft.id
        update(id) { $0.loading = true; $0.preparing = 0; $0.error = nil }
        notice = nil; syncBlocked()
        preparing.removeValue(forKey: id)?.cancel()
        preparing[id] = Task {
            let progress = TransferProgress()
            let watch = Task {
                while !Task.isCancelled {
                    update(id) { if $0.loading { $0.preparing = progress.fraction } }
                    try? await Task.sleep(for: .milliseconds(250))
                }
            }
            defer { watch.cancel() }
            do {
                let url = try await load(progress)
                guard !Task.isCancelled, model.listeningScope == owner, drafts.contains(where: { $0.id == id }) else { VideoWork.discard(url); return }
                preparing[id] = nil
                update(id) { $0.source = url; $0.loading = false }
                if let ready = drafts.first(where: { $0.id == id }) { prepare(ready) }
            } catch {
                guard !Task.isCancelled, model.listeningScope == owner, drafts.contains(where: { $0.id == id }) else { return }
                preparing[id] = nil
                fail(id, String(localized: "Couldn't load that video. Try choosing it again."))
            }
        }
    }

    private func fail(_ id: String, _ problem: String, refused: Bool = false) {
        update(id) { $0.loading = false; $0.preparing = nil; $0.error = problem; $0.refused = refused }
        AccessibilityNotification.Announcement(problem).post()
        syncBlocked()
    }

    private func update(_ id: String, _ change: (inout UploadDraft) -> Void) {
        guard let index = drafts.firstIndex(where: { $0.id == id }) else { return }
        change(&drafts[index])
    }

    private func prepare(_ draft: UploadDraft) {
        guard let source = draft.source, let owner = model.listeningScope else { return }
        let id = draft.id
        update(id) { $0.preparing = 0; $0.interrupted = false; $0.error = nil }
        notice = nil; syncBlocked()
        preparing.removeValue(forKey: id)?.cancel()
        preparing[id] = Task {
            let progress = TransferProgress()
            let work = Task.detached(priority: .userInitiated) { () async throws -> VideoSendCopy.Prepared in
                try await VideoSendCopy.make(from: source, progress: progress)
            }
            let watch = Task {
                while !Task.isCancelled {
                    update(id) { $0.preparing = progress.fraction }
                    try? await Task.sleep(for: .milliseconds(250))
                }
            }
            defer { watch.cancel() }
            do {
                let prepared = try await withTaskCancellationHandler { try await work.value } onCancel: { work.cancel() }
                guard !Task.isCancelled, model.listeningScope == owner, drafts.contains(where: { $0.id == id }) else {
                    VideoWork.discard(prepared.url)
                    return
                }
                let bytes: Data
                do { bytes = try Data(contentsOf: prepared.url, options: .alwaysMapped) } catch { VideoWork.discard(prepared.url); throw error }
                VideoWork.discard(source)
                update(id) {
                    $0.bytes = bytes; $0.prepared = prepared.url; $0.video = prepared.video; $0.poster = prepared.poster
                    $0.isVideo = prepared.video != nil; $0.preparing = nil; $0.source = nil
                }
                preparing[id] = nil
                guard let ready = drafts.first(where: { $0.id == id }) else { return }
                makeThumbnail(ready)
                syncBlocked()
                upload(ready)
            } catch {
                guard !Task.isCancelled, model.listeningScope == owner, drafts.contains(where: { $0.id == id }) else { return }
                preparing[id] = nil
                if case .tooLarge(let bytes, let expected)? = error as? VideoSendCopy.Failure {
                    VideoWork.discard(source)
                    update(id) { $0.source = nil; $0.load = nil }
                    fail(id, Self.sizeProblem(bytes: bytes, expected: expected), refused: true)
                    return
                }
                let active = UIApplication.shared.applicationState == .active
                if !active || VideoSendCopy.interrupted(error) && (drafts.first { $0.id == id }?.restarts ?? 0) < 2 {
                    update(id) { $0.interrupted = true; $0.preparing = 0; $0.restarts += 1 }
                    if active, let again = drafts.first(where: { $0.id == id }) { prepare(again) }
                    return
                }
                fail(id, String(localized: "Couldn't use that video. Choose it again."))
            }
        }
    }

    private func watchUpload(_ id: String, progress: TransferProgress, owner: String) {
        Task {
            while !Task.isCancelled, model.listeningScope == owner, jobs[id] != nil, drafts.contains(where: { $0.id == id && $0.error == nil }) {
                update(id) { $0.sent = progress.fraction }
                try? await Task.sleep(for: .milliseconds(250))
            }
        }
    }

    private func discardVideos() {
        for job in preparing.values { job.cancel() }
        preparing = [:]
        for draft in drafts { discard(draft) }
    }

    private func addPhoto(_ source: LocalAttachment, as upload: ImageEncoder.PhotoUpload, id: String = UUID().uuidString.lowercased()) {
        switch upload {
        case .sendCopy(let copy): add(id: id, name: Self.photoName(nil, fileExtension: "jpg"), mediaType: "image/jpeg", bytes: copy.data)
        case .original(let mediaType, let fileExtension): add(id: id, name: Self.photoName(nil, fileExtension: fileExtension), mediaType: mediaType, bytes: source.bytes, original: source)
        }
    }

    private static func photoUpload(_ data: Data) async -> ImageEncoder.PhotoUpload? {
        await Task.detached(priority: .userInitiated) { ImageEncoder.photoUpload(data) }.value
    }

    private func addShared(_ shared: [IncomingAttachment]) {
        guard let owner = model.listeningScope else { return }
        for file in shared { if let video = file.video { addVideo(source: video) } }
        let shared = shared.filter { $0.video == nil }
        guard !shared.isEmpty else { return }
        readSource {
            for file in shared {
                guard let source = file.original else { continue }
                let upload = ComposerThumbnail.isImage(name: file.name, mediaType: file.mediaType) ? await Self.photoUpload(source.bytes) : nil
                guard !Task.isCancelled, model.listeningScope == owner else { return }
                if case .sendCopy(let copy) = upload { add(name: Self.photoName(file.name, fileExtension: "jpg"), mediaType: "image/jpeg", bytes: copy.data) }
                else { add(name: file.name, mediaType: file.mediaType, bytes: source.bytes, original: source) }
            }
        }
    }

    private static func photoName(_ name: String?, fileExtension: String) -> String {
        let base = name.map { ($0 as NSString).deletingPathExtension } ?? ""
        return (base.isEmpty ? "Photo-\(UUID().uuidString.prefix(8))" : base) + "." + fileExtension
    }

    /// The system camera; a device without one, or without access, gets a notice instead.
    private func openCamera() {
        guard UIImagePickerController.isSourceTypeAvailable(.camera) else { notice = String(localized: "No camera is available on this device."); return }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .denied, .restricted: notice = String(localized: "Allow camera access for Impo in Settings to take a photo.")
        default: pickerOwner = model.listeningScope; capturing = true
        }
    }

    private func importFiles(_ urls: [URL]) {
        guard let scope = model.listeningScope else { return }
        let room = max(0, 8 - drafts.count - files.count)
        let slots = urls.prefix(room).map { ($0, UUID().uuidString.lowercased()) }
        order += slots.map { $0.1 }
        reserved.formUnion(slots.map { $0.1 })
        readSource {
            var problem: String?
            for (url, id) in slots {
                guard !Task.isCancelled, model.listeningScope == scope, reserved.contains(id) else { return }
                let mediaType = SharedInbox.mediaType(fileName: url.lastPathComponent)
                if VideoSendRules.isVideo(mediaType: mediaType) {
                    addVideo(id: id) { _ in
                        try await Task.detached(priority: .userInitiated) {
                            let access = url.startAccessingSecurityScopedResource()
                            defer { if access { url.stopAccessingSecurityScopedResource() } }
                            return try VideoWork.keep(url)
                        }.value
                    }
                    continue
                }
                do {
                    let source = try await Task.detached(priority: .userInitiated) { try LocalAttachment(copying: url) }.value
                    guard !Task.isCancelled, model.listeningScope == scope, reserved.contains(id) else { return }
                    add(id: id, name: url.lastPathComponent, mediaType: mediaType, bytes: source.bytes, original: source)
                } catch {
                    guard !Task.isCancelled, model.listeningScope == scope, reserved.contains(id) else { return }
                    release(id)
                    problem = error is LocalAttachment.Failure ? String(localized: "Choose a file up to 200 MB.")
                        : String(localized: "Couldn't open that file. Download it to your device and try again.")
                }
            }
            if urls.count > room { notice = String(localized: "Attach up to eight files per message.") }
            else if let problem { notice = problem }
        }
    }

    private func add(id: String = UUID().uuidString.lowercased(), name: String, mediaType: String, bytes: Data, original: LocalAttachment? = nil) {
        guard files.count + drafts.count < 8 else { release(id); notice = String(localized: "Attach up to eight files per message."); return }
        guard !bytes.isEmpty, bytes.count <= VideoSendRules.maxFileBytes else { release(id); notice = String(localized: "Choose a file up to 200 MB."); return }
        guard let scope = model.listeningScope else { return }
        let draft = UploadDraft(scope: scope, id: id, name: name, mediaType: mediaType, bytes: bytes, original: original)
        drafts.append(draft)
        if !order.contains(id) { order.append(id) }
        makeThumbnail(draft); upload(draft)
    }
    private func retry(_ draft: UploadDraft) {
        if draft.refused { return }
        if !draft.bytes.isEmpty { upload(draft) } else if draft.source != nil { prepare(draft) } else { read(draft) }
    }
    private func syncBlocked() {
        blocked = reading || !importJobs.isEmpty || !drafts.isEmpty
        ScreenAwake.hold(screenHold, drafts.contains { $0.preparing != nil })
    }
    private func reset(keepingFiles: Bool = false) {
        selectionJob?.cancel(); selectionJob = nil; reading = false; cancelImports(); pickerOwner = nil; unread = []
        for job in jobs.values { job.cancel() }
        if !keepingFiles { discardVideos() }
        for job in preparing.values { job.cancel() }
        preparing = [:]
        jobs = [:]; drafts = []; photos = []; notice = nil; order = []; thumbnails = [:]; undecodable = []; reserved = []
        if !keepingFiles { files = [] }
        syncBlocked()
    }

    private func changeScope(from old: String?, to new: String?) {
        guard keepsBySpace else { reset(); return }
        if let old { keep(old) }
        reset(keepingFiles: true)
        restoreKept(new)
    }

    private func keep(_ scope: String) {
        KeptUploadDrafts.byScope[scope] = drafts.isEmpty && files.isEmpty && unread.isEmpty ? nil
            : .init(drafts: drafts, order: order, pictures: unread)
    }

    private func restoreKept(_ scope: String?) {
        guard keepsBySpace, drafts.isEmpty, unread.isEmpty, let scope, let kept = KeptUploadDrafts.byScope.removeValue(forKey: scope) else { return }
        order = kept.order
        reserved = Set(kept.pictures.map(\.id))
        drafts = kept.drafts
        for draft in kept.drafts {
            makeThumbnail(draft)
            retry(draft)
        }
        if !kept.pictures.isEmpty { readPictures(kept.pictures, owner: scope) }
        syncBlocked()
    }
    private func handoff(_ send: ([ComposerUpload]) -> Bool) {
        guard !reading, importJobs.isEmpty, !drafts.contains(where: { $0.bytes.isEmpty }) else { return }
        let pending = ComposerThumbnail.ordered(drafts, id: \.id, by: order)
            .map { ComposerUpload(scope: $0.scope, file: $0.file, bytes: $0.bytes, source: $0.uploadURL, job: jobs[$0.id]) }
        guard send(pending) else { return }
        for item in pending { jobs[item.file.id] = nil }
        for draft in drafts where draft.uploadURL != nil {
            let job = pending.first { $0.file.id == draft.id }?.job
            Task { _ = await job?.result; discard(draft) }
        }
        drafts = []; notice = nil; syncBlocked()
    }

    private func upload(_ draft: UploadDraft) {
        guard let client = model.listeningClient(), let owner = model.listeningScope, let auth = model.listeningAuthorizationID else { return }
        if let index = drafts.firstIndex(where: { $0.id == draft.id }) { drafts[index].error = nil }
        notice = nil; syncBlocked()
        let progress = draft.isVideo ? TransferProgress() : nil
        let job = Task<UploadedAttachment, Error> {
            let background = draft.uploadURL != nil ? VideoBackgroundWork("Attachment upload") : nil
            defer { background?.end() }
            return try await draft.file.upload(draft.bytes, using: client, check: {
                try Task.checkCancellation()
                guard model.listeningAuthorizationID == auth else { throw CancellationError() }
            }, keep: model.uploadCache(scope: owner), poster: draft.poster, source: draft.uploadURL, progress: progress)
        }
        jobs[draft.id] = job
        if let progress { watchUpload(draft.id, progress: progress, owner: owner) }
        Task {
            do {
                let file = try await job.value
                guard model.listeningScope == owner, drafts.contains(where: { $0.id == draft.id }) else { return }
                files.append(file); drafts.removeAll { $0.id == draft.id }; jobs[draft.id] = nil; discard(draft); syncBlocked()
            } catch {
                guard model.listeningScope == owner, let index = drafts.firstIndex(where: { $0.id == draft.id }) else { return }
                drafts[index].error = String(localized: "Upload failed")
                notice = allowsPendingSend ? nil : String(localized: "Upload didn't finish. Retry or remove the file before sending.")
                jobs[draft.id] = nil; syncBlocked()
            }
        }
    }
}

extension ChatUpload {
    @MainActor func upload(_ bytes: Data, using client: InstantClient, check: @escaping ChatOutbox.Check,
                           keep: UploadKeep? = nil,
                           purpose: String? = nil, poster: ImageEncoder.Encoded? = nil, source: URL? = nil,
                           progress: TransferProgress? = nil) async throws -> UploadedAttachment {
        let limit = purpose == "drive" ? DriveRules.maximumBytes : VideoSendRules.maxFileBytes
        guard (1...limit).contains(bytes.count) else { throw InstantClientError.invalidResponse }
        let isImage = ComposerThumbnail.isImage(name: name, mediaType: mediaType)
        let video = VideoSendRules.isVideo(mediaType: mediaType) ? self.video : nil
        let preview: ImageEncoder.Encoded?
        if isImage { preview = await Task.detached(priority: .userInitiated) { ImageEncoder.preview(of: bytes) }.value }
        else if video != nil, let poster { preview = poster }
        else if video != nil, let source { preview = await VideoPoster.make(source, mediaType: mediaType) }
        else { preview = nil }
        try check()
        async let previewReady: Void = Self.uploadPreview(preview, id: previewID, using: client, check: check)
        let checksum: String
        if bytes.count > ImageEncoder.previewBytes {
            checksum = await Task.detached(priority: .userInitiated) { SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined() }.value
        } else { checksum = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined() }
        let ticket = try await client.prepareAttachment(id: id, name: name, mediaType: mediaType, sizeBytes: bytes.count, sha256: checksum, purpose: purpose)
        try check()
        try await AttachmentObjectUpload.put(ticket, bytes, source: source, progress: progress)
        try await previewReady
        try check()
        let file = try await client.completeAttachment(id, preview: preview.map { (id: previewID, width: $0.width, height: $0.height) }, video: video)
        guard file.id == id, file.status == "ready", file.sizeBytes == bytes.count else { throw InstantClientError.invalidResponse }
        try check()
        keep?(bytes, file, preview, source)
        return file
    }

    @MainActor private static func uploadPreview(_ preview: ImageEncoder.Encoded?, id: String, using client: InstantClient,
                                                 check: ChatOutbox.Check) async throws {
        guard let preview else { return }
        let checksum = SHA256.hash(data: preview.data).map { String(format: "%02x", $0) }.joined()
        let ticket = try await client.prepareAttachment(id: id, name: AttachmentPreview.localName, mediaType: "image/jpeg",
                                                        sizeBytes: preview.data.count, sha256: checksum, purpose: "preview")
        try check()
        try await AttachmentObjectUpload.put(ticket, preview.data)
        try check()
        let file = try await client.completeAttachment(id)
        guard file.id == id, file.status == "ready" else { throw InstantClientError.invalidResponse }
    }
}

/// What the composer can do to add attachments; every path ends in the same upload.
struct AttachmentActions {
    let disabled: Bool
    /// How many more files this message can take.
    let remaining: Int
    let hasUploads: Bool
    let hasFailedUploads: Bool
    let isReading: Bool
    let hasVideoProblem: Bool
    let handoff: (([ComposerUpload]) -> Bool) -> Void
    let openCamera: () -> Void
    let openPhotos: () -> Void
    let openFiles: () -> Void
    let addPhotos: (_ count: Int, _ read: @escaping @MainActor (Int) async -> Data?) -> Void
}

/// The system camera for one photo; nil when the person cancels.
struct CameraCapture: UIViewControllerRepresentable {
    var recorded: ((URL?) -> Void)? = nil
    let done: (UIImage?) -> Void

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        if recorded != nil, (UIImagePickerController.availableMediaTypes(for: .camera) ?? []).contains(UTType.movie.identifier) {
            picker.mediaTypes = [UTType.image.identifier, UTType.movie.identifier]
            picker.videoMaximumDuration = TimeInterval(AttachmentVideo.maxDurationMs / 1000)
            picker.videoQuality = .typeHigh
        }
        picker.cameraCaptureMode = .photo
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ picker: UIImagePickerController, context: Context) {
        context.coordinator.done = done; context.coordinator.recorded = recorded
    }
    func makeCoordinator() -> Coordinator { Coordinator(done: done, recorded: recorded) }

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        var done: (UIImage?) -> Void
        var recorded: ((URL?) -> Void)?
        init(done: @escaping (UIImage?) -> Void, recorded: ((URL?) -> Void)?) { self.done = done; self.recorded = recorded }
        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            if let movie = info[.mediaURL] as? URL, let recorded {
                recorded(try? VideoWork.adopt(movie))
                done(nil)
                return
            }
            done(info[.originalImage] as? UIImage)
        }
        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { done(nil) }
    }
}

/// The object part of an upload (contracts/attachments.md): after `prepare` answers `upload`, the bytes go straight to
/// the storage URL with only its own headers, no cookies, credentials or redirects. `uploaded` and `ready` need nothing.
enum AttachmentObjectUpload {
    /// `expensive: false` waits for Wi-Fi: on a cellular or constrained network the request fails at once
    /// (URLError.networkUnavailableReason).
    static func put(_ ticket: AttachmentUploadTicket, _ bytes: Data, source: URL? = nil, expensive: Bool = true, progress: TransferProgress? = nil) async throws {
        if ticket.status == "uploaded" || ticket.status == "ready" { return }
        guard ticket.status == "upload", let url = ticket.url, url.scheme == "https", let headers = ticket.headers else { throw InstantClientError.invalidResponse }
        var request = URLRequest(url: url); request.httpMethod = "PUT"; request.timeoutInterval = 120
        for (name, value) in headers {
            guard !["authorization", "cookie", "proxy-authorization", "host"].contains(name.lowercased()) else { throw InstantClientError.invalidResponse }
            if name.lowercased() == "content-length", Int(value) != bytes.count { throw InstantClientError.invalidResponse }
            request.setValue(value, forHTTPHeaderField: name)
        }
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false; config.urlCredentialStorage = nil
        config.allowsExpensiveNetworkAccess = expensive; config.allowsConstrainedNetworkAccess = expensive
        let session = URLSession(configuration: config, delegate: UploadRedirectBlocker(progress: progress), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let response: URLResponse
        if let source {
            guard try source.resourceValues(forKeys: [.fileSizeKey]).fileSize == bytes.count else { throw InstantClientError.invalidResponse }
            response = try await session.impoUpload(for: request, fromFile: source, template: "/attachment-uploads/{id}").1
        } else {
            response = try await session.impoUpload(for: request, from: bytes, template: "/attachment-uploads/{id}").1
        }
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else { throw InstantClientError.invalidResponse }
        progress?.set(1)
    }
}

private final class UploadRedirectBlocker: NSObject, URLSessionTaskDelegate, Sendable {
    let progress: TransferProgress?
    init(progress: TransferProgress? = nil) { self.progress = progress; super.init() }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) { completionHandler(nil) }
    func urlSession(_ session: URLSession, didCreateTask task: URLSessionTask) { progress?.watch(task) }
    func urlSession(_ session: URLSession, task: URLSessionTask, didSendBodyData bytesSent: Int64, totalBytesSent: Int64, totalBytesExpectedToSend: Int64) {
        if totalBytesExpectedToSend > 0 { progress?.set(Double(totalBytesSent) / Double(totalBytesExpectedToSend)) }
    }
}
