import Photos
import SwiftUI
import UIKit

enum SavedPhotoText {
    static var save: String { String(localized: "Save to Photos") }
    static var saving: String { String(localized: "Saving…") }
    static var saved: String { String(localized: "Saved") }
    static var notAllowed: String { String(localized: "Allow Impo to add photos in Settings, then try again.") }
    static var failed: String { String(localized: "Couldn't save the image. Please try again.") }
    static var videoNotAllowed: String { String(localized: "Allow Impo to add to Photos in Settings to save videos.") }
    static var videoFailed: String { String(localized: "Couldn't save this video to Photos.") }
}

enum SavedMedia: Sendable {
    case image(URL, name: String)
    case video(URL, name: String)
}

enum PhotoSaver {
    enum Failure: Error { case notAllowed }

    static func save(_ media: SavedMedia) async throws {
        let access = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard access == .authorized || access == .limited else { throw Failure.notAllowed }
        switch media {
        case .image(let url, let name):
            do {
                try await add(url, type: .photo, name: name)
            } catch {
                let image = try await DeliveredImageDecoder.load(url, maximumPixels: 4096, priority: .userInitiated)
                try await PHPhotoLibrary.shared().performChanges { @Sendable in
                    _ = PHAssetChangeRequest.creationRequestForAsset(from: image)
                }
            }
        case .video(let url, let name):
            try await add(url, type: .video, name: name)
        }
    }

    static func message(for error: any Error, video: Bool = false) -> String {
        if (error as? Failure) == .notAllowed { return video ? SavedPhotoText.videoNotAllowed : SavedPhotoText.notAllowed }
        return video ? SavedPhotoText.videoFailed : SavedPhotoText.failed
    }

    private nonisolated static func add(_ url: URL, type: PHAssetResourceType, name: String) async throws {
        try await PHPhotoLibrary.shared().performChanges { @Sendable in
            let options = PHAssetResourceCreationOptions()
            options.originalFilename = name
            PHAssetCreationRequest.forAsset().addResource(with: type, fileURL: url, options: options)
        }
    }
}

struct SaveToPhotosButton: View {
    let image: ViewedImage
    let url: URL?
    @Binding var notice: String?
    var icon = "image"
    @Environment(AppModel.self) private var model
    @State private var saving = false
    @State private var task: Task<Void, Never>?

    private var video: Bool {
        if case .delivered(let file) = image { return file.isVideo }
        return false
    }

    var body: some View {
        Button(action: save) {
            Group {
                if saving { ProgressView().controlSize(.small) } else { ImpoIcon(icon, size: 20).accessibilityHidden(true) }
            }
            .frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .disabled(saving)
        .accessibilityLabel(SavedPhotoText.save)
        .accessibilityIdentifier(video ? "video.saveToPhotos" : "image.saveToPhotos")
        .onChange(of: image.id) { _, _ in task?.cancel(); saving = false }
        .onDisappear { task?.cancel() }
    }

    private func save() {
        guard !saving else { return }
        saving = true
        notice = SavedPhotoText.saving
        task = Task {
            defer { saving = false }
            do {
                var original = url
                if original == nil { original = try await model.download(image) }
                try Task.checkCancellation()
                guard let original else { return }
                try await PhotoSaver.save(video ? .video(original, name: image.name) : .image(original, name: image.name))
                show(SavedPhotoText.saved)
            } catch is CancellationError {
                notice = nil
            } catch {
                show(PhotoSaver.message(for: error, video: video))
            }
        }
    }

    private func show(_ text: String) {
        notice = text
        UIAccessibility.post(notification: .announcement, argument: text)
        Task {
            try? await Task.sleep(for: .seconds(2))
            if notice == text { notice = nil }
        }
    }
}

struct ImageViewerNotice: View {
    let text: String

    var body: some View {
        Text(text).font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.ink)
            .padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2)
            .background(.regularMaterial, in: Capsule())
            .accessibilityIdentifier("image.notice")
    }
}

struct ImageCodeButton: View {
    let open: () -> Void

    var body: some View {
        Button(action: open) {
            ImpoLabel(ImageCodeText.open, icon: "maximize")
                .font(AppFont.ui.weight(.medium))
                .padding(.horizontal, AppSpace.s3).frame(minHeight: 40)
                .background(.regularMaterial, in: Capsule())
        }
        .buttonStyle(.plain)
        .foregroundStyle(InstantStyle.ink)
        .accessibilityIdentifier("image.openCode")
    }
}
