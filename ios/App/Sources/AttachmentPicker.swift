import SwiftUI
import PhotosUI
import CryptoKit
import InstantClient
import UniformTypeIdentifiers
import AVFoundation
import ImageIO

/// A file handed to the composer from outside the pickers (Share to Impo, contracts/share-to-impo.md).
struct IncomingAttachment: Equatable {
    let name: String
    let mediaType: String
    let bytes: Data
}

private struct UploadDraft: Identifiable {
    let id: String
    let name: String
    let mediaType: String
    let bytes: Data
    let previewID = UUID().uuidString.lowercased()
    var preview: ImageEncoder.Encoded?
    var previewMade = false
    var error: String?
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
    var incoming: Binding<[IncomingAttachment]>?
    @ViewBuilder var composer: (AttachmentActions) -> Content
    @State private var importing = false
    @State private var capturing = false
    @State private var showingPhotos = false
    @State private var pickerOwner: String?
    @State private var selectionJob: Task<Void, Never>?
    @State private var reading = false
    /// Recent photos being read before they become uploads.
    @State private var recentJobs = 0
    @State private var photos: [PhotosPickerItem] = []
    @State private var drafts: [UploadDraft] = []
    @State private var jobs: [String: Task<Void, Never>] = [:]
    @State private var notice: String?
    @State private var order: [String] = []
    @State private var thumbnails: [String: UIImage] = [:]
    @State private var decoding: Set<String> = []
    @State private var undecodable: Set<String> = []
    @Environment(\.displayScale) private var displayScale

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
            if let notice { Text(notice).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
            composer(AttachmentActions(
                disabled: disabled || model.liveClient() == nil || files.count + drafts.count >= 8,
                remaining: max(0, 8 - files.count - drafts.count),
                openCamera: openCamera,
                openPhotos: { pickerOwner = model.listeningScope; showingPhotos = true },
                openFiles: { pickerOwner = model.listeningScope; importing = true },
                addPhotos: addPhotos))
        }
        .fullScreenCover(isPresented: $capturing) {
            CameraCapture { image in
                capturing = false
                guard let image, model.listeningScope == pickerOwner else { return }
                addCamera(image)
            }.ignoresSafeArea()
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data], allowsMultipleSelection: true) { result in
            guard model.listeningScope == pickerOwner else { return }
            do { for url in try result.get() { importFile(url) } }
            catch { notice = "Couldn't open that file. Try choosing it again." }
        }
        .photosPicker(isPresented: $showingPhotos, selection: $photos, maxSelectionCount: max(1, 8 - files.count - drafts.count), matching: .images)
        .onChange(of: photos) { _, selection in
            guard !selection.isEmpty, let owner = pickerOwner, model.listeningScope == owner else { return }
            selectionJob?.cancel(); reading = true; syncBlocked()
            selectionJob = Task {
                defer { if model.listeningScope == owner { reading = false; syncBlocked() } }
                for photo in selection {
                    do {
                        guard let data = try await photo.loadTransferable(type: Data.self), let upload = await Self.photoUpload(data)
                        else { throw InstantClientError.invalidResponse }
                        guard !Task.isCancelled, model.listeningScope == owner else { return }
                        addPhoto(data, as: upload)
                    } catch { if !Task.isCancelled, model.listeningScope == owner { notice = "Couldn't load that photo. Try choosing it again." } }
                }
                photos = []
            }
        }
        .onChange(of: model.listeningScope) { _, _ in reset() }
        .task(id: files.map(\.id)) { await loadUploadedThumbnails() }
        .onChange(of: files.map(\.id) + drafts.map(\.id)) { _, _ in pruneThumbnails() }
        // Shared files upload here exactly like picked ones; nothing is sent until the person sends.
        .onChange(of: incoming?.wrappedValue ?? [], initial: true) { _, files in
            guard !files.isEmpty, model.listeningScope != nil else { return }
            incoming?.wrappedValue = []
            addShared(files)
        }
        .onDisappear { selectionJob?.cancel(); selectionJob = nil; reading = false; for job in jobs.values { job.cancel() }; jobs = [:]; drafts = []; pruneThumbnails(); syncBlocked() }
    }

    private func showsThumbnail(_ entry: ComposerEntry) -> Bool {
        ComposerThumbnail.isImage(name: entry.name, mediaType: entry.mediaType) && !undecodable.contains(entry.id)
    }

    private func remove(_ entry: ComposerEntry) {
        switch entry {
        case .file(let file): files.removeAll { $0.id == file.id }
        case .draft(let draft): jobs.removeValue(forKey: draft.id)?.cancel(); drafts.removeAll { $0.id == draft.id }; syncBlocked()
        }
    }

    private func fileChip(_ entry: ComposerEntry) -> some View {
        HStack {
            switch entry {
            case .file(let file):
                ImpoIcon(file.mediaType.hasPrefix("image/") ? "photo" : "doc.text")
                Text(file.name).lineLimit(1).frame(maxWidth: 170)
                Button { remove(entry) } label: { ImpoIcon("xmark").frame(width: 44, height: 44) }
                    .accessibilityLabel("Remove \(file.name)").disabled(disabled)
            case .draft(let draft):
                if draft.error == nil { ProgressView().controlSize(.small) }
                Text(draft.name).lineLimit(1).frame(maxWidth: 130)
                if draft.error != nil { Button("Retry") { upload(draft) }.frame(minHeight: 44) }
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
                    else { ImpoIcon("photo", size: 20).foregroundStyle(InstantStyle.muted) }
                }
                .overlay {
                    if draft != nil { Color.black.opacity(0.35) }
                    if failed { ImpoIcon("exclamationmark.circle", size: 20).foregroundStyle(.white) }
                    else if draft != nil { ProgressView().controlSize(.small).tint(.white) }
                }
                .clipShape(RoundedRectangle(cornerRadius: ComposerThumbnail.cornerRadius, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: ComposerThumbnail.cornerRadius, style: .continuous))
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Image, \(entry.name)")
                .accessibilityValue(failed ? "Upload failed" : draft != nil ? "Uploading" : "")
                .overlay(alignment: .topTrailing) {
                    Button { remove(entry) } label: {
                        ImpoIcon("xmark", size: 11).foregroundStyle(.white)
                            .frame(width: 22, height: 22).background(Color.black.opacity(0.55), in: Circle())
                            .padding(AppSpace.s1).frame(width: 44, height: 44, alignment: .topTrailing).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Remove \(entry.name)").disabled(draft == nil && disabled)
                }
            if let draft, failed {
                Button("Retry") { upload(draft) }.font(AppFont.meta).frame(minHeight: 44)
                    .accessibilityLabel("Retry \(draft.name)")
            }
        }
        .accessibilityElement(children: .contain)
    }

    private func makeThumbnail(_ draft: UploadDraft) {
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
        for file in files where ComposerThumbnail.isImage(name: file.name, mediaType: file.mediaType)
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
        order.removeAll { !present.contains($0) }
    }

    private func addPhotos(_ read: @escaping @MainActor () async -> [Data]) {
        guard let owner = model.listeningScope else { return }
        recentJobs += 1; syncBlocked()
        Task {
            defer { if model.listeningScope == owner { recentJobs -= 1; syncBlocked() } }
            let picked = await read()
            var uploads: [(Data, ImageEncoder.PhotoUpload)] = []
            for data in picked { if let upload = await Self.photoUpload(data) { uploads.append((data, upload)) } }
            guard !Task.isCancelled, model.listeningScope == owner else { return }
            if uploads.count < picked.count || picked.isEmpty { notice = "Couldn't load that photo. Try choosing it again." }
            for (data, upload) in uploads { addPhoto(data, as: upload) }
        }
    }

    private func addCamera(_ image: UIImage) {
        guard let owner = model.listeningScope else { return }
        recentJobs += 1; syncBlocked()
        Task {
            defer { if model.listeningScope == owner { recentJobs -= 1; syncBlocked() } }
            let copy = await Task.detached(priority: .userInitiated) { ImageEncoder.sendCopy(of: image) }.value
            guard model.listeningScope == owner else { return }
            guard let copy else { notice = "Couldn't use that photo. Take it again."; return }
            add(name: Self.photoName(nil, fileExtension: "jpg"), mediaType: "image/jpeg", bytes: copy.data)
        }
    }

    private func addPhoto(_ data: Data, as upload: ImageEncoder.PhotoUpload) {
        switch upload {
        case .sendCopy(let copy): add(name: Self.photoName(nil, fileExtension: "jpg"), mediaType: "image/jpeg", bytes: copy.data)
        case .original(let mediaType, let fileExtension): add(name: Self.photoName(nil, fileExtension: fileExtension), mediaType: mediaType, bytes: data)
        }
    }

    private static func photoUpload(_ data: Data) async -> ImageEncoder.PhotoUpload? {
        await Task.detached(priority: .userInitiated) { ImageEncoder.photoUpload(data) }.value
    }

    private func addShared(_ shared: [IncomingAttachment]) {
        guard let owner = model.listeningScope else { return }
        recentJobs += 1; syncBlocked()
        Task {
            defer { if model.listeningScope == owner { recentJobs -= 1; syncBlocked() } }
            for file in shared {
                let upload = ComposerThumbnail.isImage(name: file.name, mediaType: file.mediaType) ? await Self.photoUpload(file.bytes) : nil
                guard model.listeningScope == owner else { return }
                if case .sendCopy(let copy) = upload { add(name: Self.photoName(file.name, fileExtension: "jpg"), mediaType: "image/jpeg", bytes: copy.data) }
                else { add(name: file.name, mediaType: file.mediaType, bytes: file.bytes) }
            }
        }
    }

    private static func photoName(_ name: String?, fileExtension: String) -> String {
        let base = name.map { ($0 as NSString).deletingPathExtension } ?? ""
        return (base.isEmpty ? "Photo-\(UUID().uuidString.prefix(8))" : base) + "." + fileExtension
    }

    /// The system camera; a device without one, or without access, gets a notice instead.
    private func openCamera() {
        guard UIImagePickerController.isSourceTypeAvailable(.camera) else { notice = "No camera is available on this device."; return }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .denied, .restricted: notice = "Allow camera access for Impo in Settings to take a photo."
        default: pickerOwner = model.listeningScope; capturing = true
        }
    }

    private func importFile(_ url: URL) {
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        do {
            let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
            guard size > 0, size <= 10 * 1024 * 1024 else { notice = "Choose a file up to 10 MB."; return }
            add(name: url.lastPathComponent, mediaType: SharedInbox.mediaType(fileName: url.lastPathComponent), bytes: try Data(contentsOf: url))
        } catch { notice = "Couldn't open that file. Download it to your device and try again." }
    }
    private func add(name: String, mediaType: String, bytes: Data) {
        guard files.count + drafts.count < 8 else { notice = "Attach up to eight files per message."; return }
        guard !bytes.isEmpty, bytes.count <= 10 * 1024 * 1024 else { notice = "Choose a file up to 10 MB."; return }
        let draft = UploadDraft(id: UUID().uuidString.lowercased(), name: name, mediaType: mediaType, bytes: bytes)
        drafts.append(draft); order.append(draft.id); makeThumbnail(draft); upload(draft)
    }
    private func syncBlocked() { blocked = reading || recentJobs > 0 || !drafts.isEmpty }
    private func reset() { selectionJob?.cancel(); selectionJob = nil; reading = false; recentJobs = 0; pickerOwner = nil; for job in jobs.values { job.cancel() }; jobs = [:]; drafts = []; files = []; photos = []; notice = nil; order = []; thumbnails = [:]; undecodable = []; syncBlocked() }
    private func upload(_ draft: UploadDraft) {
        guard let client = model.liveClient(), let owner = model.listeningScope else { return }
        if let index = drafts.firstIndex(where: { $0.id == draft.id }) { drafts[index].error = nil }
        notice = nil; syncBlocked()
        jobs[draft.id] = Task {
            do {
                let preview: ImageEncoder.Encoded?
                if draft.previewMade || !ComposerThumbnail.isImage(name: draft.name, mediaType: draft.mediaType) { preview = draft.preview }
                else {
                    let bytes = draft.bytes
                    preview = await Task.detached(priority: .userInitiated) { ImageEncoder.preview(of: bytes) }.value
                    if let index = drafts.firstIndex(where: { $0.id == draft.id }) { drafts[index].preview = preview; drafts[index].previewMade = true }
                }
                try Task.checkCancellation()
                guard model.listeningScope == owner else { throw CancellationError() }
                let previewID = draft.previewID
                async let previewReady: Void = Self.uploadPreview(preview, id: previewID, using: client)
                let checksum = SHA256.hash(data: draft.bytes).map { String(format: "%02x", $0) }.joined()
                let ticket = try await client.prepareAttachment(id: draft.id, name: draft.name, mediaType: draft.mediaType, sizeBytes: draft.bytes.count, sha256: checksum)
                try Task.checkCancellation()
                guard model.listeningScope == owner else { throw CancellationError() }
                try await AttachmentObjectUpload.put(ticket, draft.bytes)
                try await previewReady
                guard model.listeningScope == owner else { throw CancellationError() }
                let file = try await client.completeAttachment(draft.id, preview: preview.map { (id: previewID, width: $0.width, height: $0.height) })
                try Task.checkCancellation()
                guard model.listeningScope == owner, drafts.contains(where: { $0.id == draft.id }), file.id == draft.id, file.status == "ready" else { throw CancellationError() }
                model.keepUpload(draft.bytes, as: file.deliveredFile, scope: owner)
                if let preview, let kept = file.preview { model.keepUpload(preview.data, as: kept, scope: owner) }
                files.append(file); drafts.removeAll { $0.id == draft.id }; jobs[draft.id] = nil; syncBlocked()
            } catch {
                guard model.listeningScope == owner, !Task.isCancelled else { return }
                if let index = drafts.firstIndex(where: { $0.id == draft.id }) { drafts[index].error = "Upload failed" }
                notice = "Upload didn't finish. Retry or remove the file before sending."; jobs[draft.id] = nil; syncBlocked()
            }
        }
    }

    private static func uploadPreview(_ preview: ImageEncoder.Encoded?, id: String, using client: InstantClient) async throws {
        guard let preview else { return }
        let checksum = SHA256.hash(data: preview.data).map { String(format: "%02x", $0) }.joined()
        let ticket = try await client.prepareAttachment(id: id, name: AttachmentPreview.localName, mediaType: "image/jpeg",
                                                        sizeBytes: preview.data.count, sha256: checksum, purpose: "preview")
        try await AttachmentObjectUpload.put(ticket, preview.data)
        let file = try await client.completeAttachment(id)
        guard file.id == id, file.status == "ready" else { throw InstantClientError.invalidResponse }
    }
}

/// What the composer can do to add attachments; every path ends in the same upload.
struct AttachmentActions {
    let disabled: Bool
    /// How many more files this message can take.
    let remaining: Int
    let openCamera: () -> Void
    let openPhotos: () -> Void
    let openFiles: () -> Void
    let addPhotos: (@escaping @MainActor () async -> [Data]) -> Void
}

/// The system camera for one photo; nil when the person cancels.
private struct CameraCapture: UIViewControllerRepresentable {
    let done: (UIImage?) -> Void

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        picker.cameraCaptureMode = .photo
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ picker: UIImagePickerController, context: Context) { context.coordinator.done = done }
    func makeCoordinator() -> Coordinator { Coordinator(done: done) }

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        var done: (UIImage?) -> Void
        init(done: @escaping (UIImage?) -> Void) { self.done = done }
        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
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
    static func put(_ ticket: AttachmentUploadTicket, _ bytes: Data, expensive: Bool = true) async throws {
        if ticket.status == "uploaded" || ticket.status == "ready" { return }
        guard ticket.status == "upload", let url = ticket.url, url.scheme == "https", let headers = ticket.headers else { throw InstantClientError.invalidResponse }
        var request = URLRequest(url: url); request.httpMethod = "PUT"; request.timeoutInterval = 120
        for (name, value) in headers {
            guard !["authorization", "cookie", "proxy-authorization", "host"].contains(name.lowercased()) else { throw InstantClientError.invalidResponse }
            request.setValue(value, forHTTPHeaderField: name)
        }
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false; config.urlCredentialStorage = nil
        config.allowsExpensiveNetworkAccess = expensive; config.allowsConstrainedNetworkAccess = expensive
        let session = URLSession(configuration: config, delegate: UploadRedirectBlocker(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let (_, response) = try await session.upload(for: request, from: bytes)
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else { throw InstantClientError.invalidResponse }
    }
}

private final class UploadRedirectBlocker: NSObject, URLSessionTaskDelegate, Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) { completionHandler(nil) }
}
