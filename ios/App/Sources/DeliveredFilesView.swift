import SwiftUI
import QuickLook
import UniformTypeIdentifiers
import InstantClient

/// Image attachments share a gallery; other files keep their native Quick Look actions.
struct DeliveredFilesView: View {
    let files: [DeliveredFile]
    var trailing = false
    var sending = false
    @Environment(AppModel.self) private var model
    @State private var loading: String?
    @State private var preview: URL?
    @State private var error: String?
    @State private var downloadTask: Task<Void, Never>?

    var body: some View {
        VStack(alignment: trailing ? .trailing : .leading, spacing: AppSpace.s2) {
            let images = files.filter(\.isPreviewImage)
            DeliveredImagesView(files: images, trailing: trailing, sending: sending)
            ForEach(Array(files.filter { !$0.isPreviewImage }.enumerated()), id: \.element.id) { index, file in
                Button { open(file) } label: { card(file) }
                    .buttonStyle(.plain)
                    .disabled(loading != nil)
                    .accessibilityLabel("\(file.name), \(Self.size(file.sizeBytes))")
                    .accessibilityHint("Opens the file")
                    .accessibilityIdentifier("message.file")
                    .sendingIndicator(sending && images.isEmpty && index == 0)
            }
            if let error {
                Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            }
        }
        .frame(maxWidth: .infinity, alignment: trailing ? .trailing : .leading)
        .padding(.leading, trailing ? ConversationStyle.senderInset : 0)
        .quickLookPreview($preview)
        .onDisappear { downloadTask?.cancel() }
    }

    private func card(_ file: DeliveredFile) -> some View {
        HStack(spacing: AppSpace.s3) {
            ImpoIcon(Self.symbol(file), size: 21).foregroundStyle(InstantStyle.iconStrong)
                .frame(width: 42, height: 42).background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
            VStack(alignment: .leading, spacing: 3) {
                Text(file.name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                    .lineLimit(2).multilineTextAlignment(.leading)
                Text(Self.size(file.sizeBytes)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
            Spacer(minLength: 8)
            if loading == file.fileId { ProgressView().controlSize(.small) }
            else { ImpoIcon("download", size: 19).foregroundStyle(InstantStyle.iconStrong).frame(width: 44, height: 44) }
        }
        .padding(.leading, AppSpace.s3).padding(.trailing, AppSpace.s1).padding(.vertical, AppSpace.s2).frame(minHeight: 64)
        .frame(maxWidth: 360, alignment: .leading)
        .paperSurface(cornerRadius: AppRadii.lg)
        .contentShape(RoundedRectangle(cornerRadius: AppRadii.lg))
    }

    private func open(_ file: DeliveredFile) {
        loading = file.fileId; error = nil
        downloadTask = Task {
            defer { loading = nil }
            do { preview = try await model.downloadFile(file) }
            catch is CancellationError { }
            catch { self.error = "Couldn't open \(file.name). Check your connection and try again." }
        }
    }

    static func size(_ bytes: Int) -> String {
        ByteCountFormatter.string(fromByteCount: Int64(bytes), countStyle: .file)
    }

    static func symbol(_ file: DeliveredFile) -> String {
        guard let type = UTType(mimeType: file.mediaType) ?? UTType(filenameExtension: (file.name as NSString).pathExtension) else { return "doc" }
        if type.conforms(to: .pdf) { return "doc.richtext" }
        if type.conforms(to: .image) { return "photo" }
        if type.conforms(to: .audio) { return "file-audio" }
        if type.conforms(to: .movie) { return "film" }
        if type.conforms(to: .spreadsheet) { return "tablecells" }
        if type.conforms(to: .presentation) { return "rectangle.on.rectangle" }
        if type.conforms(to: .archive) { return "doc.zipper" }
        if type.conforms(to: .text) { return "doc.text" }
        return "doc"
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
}
