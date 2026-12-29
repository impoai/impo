import AVFoundation
import CoreGraphics
import InstantClient
import PDFKit
import QuickLook
import QuickLookThumbnailing
import SwiftUI
import UniformTypeIdentifiers

enum FileStillRules {
    static let videoBytes = 100 * 1024 * 1024
    static let documentBytes = 32 * 1024 * 1024
    private static let pageTypes: Set<String> = ["pdf", "document", "spreadsheet", "presentation", "text"]
    private static let unsupportedExtensions: Set<String> = ["odt", "ods", "odp", "wpd"]

    static func hasPage(name: String, mediaType: String) -> Bool {
        pageTypes.contains(FileType.lookup(name: name, mediaType: mediaType).id)
            && !unsupportedExtensions.contains((name as NSString).pathExtension.lowercased())
    }

    static func streams(_ file: DeliveredFile) -> Bool {
        DriveRules.isChatUpload(file.fileId) && VideoSendRules.isVideo(mediaType: file.mediaType)
    }

    static func loadsWhole(_ file: DeliveredFile) -> Bool {
        file.isVideo ? systemPlays(name: file.name, mediaType: file.mediaType) && (1...videoBytes).contains(file.sizeBytes)
            : (1...documentBytes).contains(file.sizeBytes)
    }

    static func canMake(_ file: DeliveredFile) -> Bool {
        guard file.isVideo || hasPage(name: file.name, mediaType: file.mediaType) else { return false }
        return file.preview != nil || streams(file) || loadsWhole(file)
    }

    static func systemMediaType(_ mediaType: String) -> String? {
        let type = baseType(mediaType)
        return AVURLAsset.audiovisualMIMETypes().contains(type) ? type : nil
    }

    static func systemPlays(name: String, mediaType: String) -> Bool {
        if systemMediaType(mediaType) != nil { return true }
        guard let type = UTType(filenameExtension: (name as NSString).pathExtension) else { return false }
        return AVURLAsset.audiovisualTypes().contains { $0.rawValue == type.identifier }
    }

    static func contentType(name: String, mediaType: String) -> UTType? {
        if FileType.lookup(name: name, mediaType: mediaType).id == "text" { return .plainText }
        if let type = declaredType(mediaType) { return type }
        return UTType(filenameExtension: (name as NSString).pathExtension)
    }

    static func declaredType(_ mediaType: String) -> UTType? {
        guard let type = UTType(mimeType: baseType(mediaType)), type != .data, !type.isDynamic else { return nil }
        return type
    }

    private static func baseType(_ mediaType: String) -> String {
        mediaType.split(separator: ";", omittingEmptySubsequences: false)[0].trimmingCharacters(in: .whitespaces).lowercased()
    }
}

enum FileStill {
    static let localName = ".still.jpg"
    static let pagePixels = 1000

    static func image(_ url: URL, name: String, mediaType: String) async -> UIImage? {
        await page(url, name: name, mediaType: mediaType).map { UIImage(cgImage: $0) }
    }

    static func encoded(_ url: URL, name: String, mediaType: String, video: Bool) async -> ImageEncoder.Encoded? {
        let picture = video
            ? await VideoPoster.frame(url, mediaType: FileStillRules.systemMediaType(mediaType), pixels: ImageEncoder.previewPixels)
            : await page(url, name: name, mediaType: mediaType)
        return picture.flatMap { ImageEncoder.jpeg($0, bytes: ImageEncoder.previewBytes) }
    }

    private static func page(_ url: URL, name: String, mediaType: String) async -> CGImage? {
        let request = QLThumbnailGenerator.Request(fileAt: url, size: CGSize(width: pagePixels, height: pagePixels), scale: 1,
                                                   representationTypes: .thumbnail)
        if let type = FileStillRules.contentType(name: name, mediaType: mediaType) { request.contentType = type }
        if let picture = try? await QLThumbnailGenerator.shared.generateBestRepresentation(for: request).cgImage { return picture }
        guard FileType.lookup(name: name, mediaType: mediaType).id == "pdf" else { return nil }
        return pdfPage(url)
    }

    static func pdfPage(_ url: URL) -> CGImage? {
        guard let page = PDFDocument(url: url)?.page(at: 0) else { return nil }
        return page.thumbnail(of: CGSize(width: pagePixels, height: pagePixels), for: .cropBox).cgImage
    }
}

@MainActor final class FileQuickLook: NSObject, QLPreviewControllerDataSource, @preconcurrency QLPreviewControllerDelegate {
    static let shared = FileQuickLook()

    private final class Item: NSObject, QLPreviewItem {
        let previewItemURL: URL?
        let previewItemTitle: String?
        init(url: URL?, title: String) { previewItemURL = url; previewItemTitle = title }
    }

    private var item: Item?
    private weak var shown: QLPreviewController?

    nonisolated static func readable(_ url: URL, mediaType: String) -> URL {
        if let known = UTType(filenameExtension: url.pathExtension), !known.isDynamic { return url }
        guard let suffix = FileStillRules.declaredType(mediaType)?.preferredFilenameExtension else { return url }
        let named = url.deletingLastPathComponent().appendingPathComponent(url.lastPathComponent + "." + suffix)
        do {
            if FileManager.default.fileExists(atPath: named.path) { try FileManager.default.removeItem(at: named) }
            do { try FileManager.default.linkItem(at: url, to: named) }
            catch { try FileManager.default.copyItem(at: url, to: named) }
            return named
        } catch { return url }
    }

    static func canPreview(_ url: URL) -> Bool { QLPreviewController.canPreview(url as NSURL) }

    func open(_ file: DeliveredFile, using model: AppModel) async throws {
        let access = try model.deliveredFileAccess(file.fileId)
        let scope = model.listeningScope
        let url = try await model.downloadFile(file)
        var top = Self.top()
        for _ in 0..<20 where top == nil || top?.isBeingDismissed == true || top?.isBeingPresented == true {
            try await Task.sleep(for: .milliseconds(100))
            top = Self.top()
        }
        try access.validate()
        guard let top, !top.isBeingDismissed, !top.isBeingPresented else { throw CocoaError(.fileReadUnknown) }
        guard !(top is QLPreviewController) else { return }
        let named = Self.readable(url, mediaType: file.mediaType)
        guard Self.canPreview(named) else {
            guard ShareLinkSheet.present(file: url) else { throw CocoaError(.fileReadUnknown) }
            return
        }
        item = Item(url: named, title: file.name)
        let controller = QLPreviewController()
        controller.dataSource = self
        controller.delegate = self
        shown = controller
        top.present(controller, animated: true)
        watch(model, scope: scope, controller: controller)
    }

    private func watch(_ model: AppModel, scope: String?, controller: QLPreviewController) {
        withObservationTracking { _ = model.listeningScope } onChange: { [weak self, weak model, weak controller] in
            Task { @MainActor in
                guard let self, let controller, self.shown === controller else { return }
                if let model, model.listeningScope == scope { self.watch(model, scope: scope, controller: controller) }
                else { controller.dismiss(animated: false); self.shown = nil; self.item = nil }
            }
        }
    }

    private static func top() -> UIViewController? {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            .first { $0.activationState == .foregroundActive && $0.keyWindow != nil }
        guard let window = scene?.keyWindow, !window.isHidden, var top = window.rootViewController else { return nil }
        while let next = top.presentedViewController { top = next }
        return top
    }

    func numberOfPreviewItems(in controller: QLPreviewController) -> Int { item == nil ? 0 : 1 }

    func previewController(_ controller: QLPreviewController, previewItemAt index: Int) -> any QLPreviewItem {
        item ?? Item(url: nil, title: "")
    }

    func previewControllerDidDismiss(_ controller: QLPreviewController) {
        if shown == nil || shown === controller { item = nil; shown = nil }
    }
}

@MainActor final class SharedFileWork {
    @MainActor private final class Flight {
        let task: Task<URL, any Error>
        var waiting: Set<UUID> = []
        init(_ task: Task<URL, any Error>) { self.task = task }
    }

    private static let simultaneousStills = 2
    var unreadable: Set<String> = []
    private var flights: [String: Flight] = [:]
    private var running = 0
    private var queue: [CheckedContinuation<Void, Never>] = []

    func value(_ key: String, _ work: @escaping @MainActor () async throws -> URL) async throws -> URL {
        try Task.checkCancellation()
        let flight = flights[key] ?? Flight(Task { @MainActor in try await work() })
        flights[key] = flight
        let waiter = UUID()
        flight.waiting.insert(waiter)
        defer { leave(key, flight, waiter) }
        return try await withTaskCancellationHandler {
            let url = try await flight.task.value
            try Task.checkCancellation()
            return url
        } onCancel: {
            Task { @MainActor in self.leave(key, flight, waiter) }
        }
    }

    func limited(_ work: @MainActor () async throws -> URL) async throws -> URL {
        while running >= Self.simultaneousStills { await withCheckedContinuation { queue.append($0) } }
        running += 1
        defer {
            running -= 1
            if !queue.isEmpty { queue.removeFirst().resume() }
        }
        try Task.checkCancellation()
        return try await work()
    }

    private func leave(_ key: String, _ flight: Flight, _ waiter: UUID) {
        flight.waiting.remove(waiter)
        guard flight.waiting.isEmpty else { return }
        flight.task.cancel()
        if flights[key] === flight { flights[key] = nil }
    }
}

extension AppModel {
    func keptStill(_ file: DeliveredFile) -> URL? {
        guard let folder = try? deliveredFileAccess(file.fileId).folder else { return nil }
        let url = InstantClient.downloadLocation(in: folder, fileId: file.fileId, name: FileStill.localName)
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        DeliveredFileCache.markUsed(url)
        return url
    }

    func fileStill(_ file: DeliveredFile) async throws -> URL {
        if let preview = file.preview {
            if let url = try? await downloadPreview(preview) { return url }
            try Task.checkCancellation()
        }
        if let kept = keptStill(file) { return kept }
        guard keptVideo(file) != nil || FileStillRules.canMake(file) else { throw CocoaError(.fileReadUnknown) }
        let access = try deliveredFileAccess(file.fileId)
        let url = try await fileWork.value("still|\(access.key)|\(file.fileId)|\(file.sizeBytes)") { [weak self] in
            guard let self else { throw CancellationError() }
            return try await self.fileWork.limited {
                try access.validate()
                return try await self.makeStill(file, folder: access.folder, validate: access.validate)
            }
        }
        try access.validate()
        return url
    }

    private func makeStill(_ file: DeliveredFile, folder: URL, validate: @MainActor @Sendable () throws -> Void) async throws -> URL {
        let source: URL
        if let kept = keptVideo(file) { source = kept }
        else if FileStillRules.streams(file) { source = try await videoStream(file).url }
        else {
            guard FileStillRules.loadsWhole(file) else { throw CocoaError(.fileReadTooLarge) }
            source = try await downloadFile(file)
        }
        try validate()
        let still = await FileStill.encoded(source, name: file.name, mediaType: file.mediaType, video: file.isVideo)
        try Task.checkCancellation()
        try validate()
        guard let still else {
            if source.isFileURL { fileWork.unreadable.insert(file.fileId) }
            throw CocoaError(.fileReadCorruptFile)
        }
        try InstantClient.keepDownload(still.data, fileId: file.fileId, name: FileStill.localName, in: folder)
        return InstantClient.downloadLocation(in: folder, fileId: file.fileId, name: FileStill.localName)
    }
}

enum FileCardStill: Equatable {
    case delivered(DeliveredFile)
    case local(URL)

    var id: String {
        switch self {
        case .delivered(let file): file.fileId
        case .local(let url): url.path
        }
    }
}

struct FileCardPage: View {
    static let height: CGFloat = 150
    let source: FileCardStill
    let name: String
    let mediaType: String
    @Environment(AppModel.self) private var model
    @State private var image: UIImage?
    @State private var failed = false

    private var hidden: Bool { image == nil && (failed || model.fileWork.unreadable.contains(source.id)) }

    var body: some View {
        InstantStyle.secondary
            .frame(maxWidth: .infinity).frame(height: hidden ? 0 : Self.height)
            .overlay(alignment: .top) {
                if let image { Image(uiImage: image).resizable().scaledToFill() }
            }
            .overlay { if image == nil, !hidden { ProgressView().controlSize(.small) } }
            .clipShape(UnevenRoundedRectangle(topLeadingRadius: AppRadii.lg, topTrailingRadius: AppRadii.lg, style: .continuous))
            .accessibilityHidden(true)
            .task {
                guard image == nil, !model.fileWork.unreadable.contains(source.id) else { return }
                do {
                    let shown = try await load()
                    try Task.checkCancellation()
                    image = shown
                    failed = false
                } catch is CancellationError { }
                catch { if !Task.isCancelled { failed = true } }
            }
    }

    private func load() async throws -> UIImage {
        switch source {
        case .delivered(let file):
            return try await DeliveredImageDecoder.load(model.fileStill(file), maximumPixels: FileStill.pagePixels)
        case .local(let url):
            guard let page = await FileStill.image(url, name: name, mediaType: mediaType) else {
                model.fileWork.unreadable.insert(source.id)
                throw CocoaError(.fileReadCorruptFile)
            }
            return page
        }
    }
}
