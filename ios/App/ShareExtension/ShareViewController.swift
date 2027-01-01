import UIKit
import UniformTypeIdentifiers

/// Share to Impo (contracts/share-to-impo.md): copies the shared photos, files and text into the App Group inbox,
/// then opens Impo, which sends them to Main Chat. No compose sheet: sharing to Impo is the send.
@objc(ShareViewController)
final class ShareViewController: UIViewController {
    private let status = UILabel()

    override func viewDidLoad() {
        ExtensionCrashReporting.start(surface: "ios_share")
        super.viewDidLoad()
        view.backgroundColor = .systemBackground
        status.text = String(localized: "Sending to Impo…")
        status.font = .preferredFont(forTextStyle: .headline)
        status.textAlignment = .center
        status.numberOfLines = 0
        status.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(status)
        NSLayoutConstraint.activate([
            status.centerYAnchor.constraint(equalTo: view.centerYAnchor),
            status.leadingAnchor.constraint(equalTo: view.layoutMarginsGuide.leadingAnchor),
            status.trailingAnchor.constraint(equalTo: view.layoutMarginsGuide.trailingAnchor),
        ])
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        let providers = (extensionContext?.inputItems as? [NSExtensionItem] ?? []).flatMap { $0.attachments ?? [] }
        Task { await collect(providers) }
    }

    private func collect(_ providers: [NSItemProvider]) async {
        let id = UUID().uuidString.lowercased()
        guard let folder = SharedInbox.folder(for: id) else { return fail(String(localized: "Impo couldn't receive this share. Open Impo and attach it from the composer.")) }
        var texts: [String] = []
        var files: [SharedInbox.Item.File] = []
        var problem: String?
        for provider in providers {
            do {
                if let file = try await copyFile(provider, into: folder, index: files.count) {
                    files.append(file)
                } else if let text = try await loadText(provider), !text.isEmpty, !texts.contains(text) {
                    texts.append(text)
                }
            } catch let error as ShareError { problem = error.message }
              catch { problem = String(localized: "Couldn't open a shared file. Save it to your iPhone and share it again.") }
        }
        let text = texts.joined(separator: "\n")
        guard !text.isEmpty || !files.isEmpty else {
            SharedInbox.remove(id)
            return fail(problem ?? String(localized: "There was nothing Impo could send in that share."))
        }
        do { try SharedInbox.save(.init(text: text, files: files, problem: problem, createdAt: Date()), id: id) }
        catch { SharedInbox.remove(id); return fail(String(localized: "Impo couldn't receive this share. Open Impo and attach it from the composer.")) }
        open(SharedInbox.openURL(id))
        extensionContext?.completeRequest(returningItems: nil)
    }

    private func copyFile(_ provider: NSItemProvider, into folder: URL, index: Int) async throws -> SharedInbox.Item.File? {
        let types = provider.registeredContentTypes
        let suggested = provider.suggestedName.flatMap { $0.isEmpty ? nil : $0 }
        let isFile = types.contains { $0.conforms(to: .fileURL) } || !(suggested.map { ($0 as NSString).pathExtension } ?? "").isEmpty
        let audio = types.filter { $0.conforms(to: .audio) }
        let media = audio.first { $0.preferredMIMEType != nil } ?? audio.first ?? types.first { $0.conforms(to: .image) }
        guard let document = media ?? types.first(where: { $0.conforms(to: .data) && !$0.conforms(to: .url) && (isFile || !$0.conforms(to: .plainText)) })
        else { return nil }
        guard index < SharedInbox.maxFiles else { throw ShareError(String(localized: "Impo sends up to eight files at a time. The first eight were sent.")) }
        let target = folder.appendingPathComponent(UUID().uuidString)
        let copied: String
        do { copied = try await provider.copyFile(type: document, to: target) }
        catch let error as ShareError { throw error }
        catch {
            guard document.conforms(to: .image), document != .image else { throw error }
            copied = try await provider.copyFile(type: .image, to: target)
        }
        var name = (suggested ?? copied).replacingOccurrences(of: "/", with: "-")
        if (name as NSString).pathExtension.isEmpty, let ext = document.preferredFilenameExtension { name += ".\(ext)" }
        let mediaType = SharedInbox.mediaType(document, fileName: name)
        return .init(name: name, mediaType: mediaType, path: target.lastPathComponent)
    }

    private func loadText(_ provider: NSItemProvider) async throws -> String? {
        if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier),
           let url = try await provider.loadItem(forTypeIdentifier: UTType.url.identifier) as? URL { return url.absoluteString }
        if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
            let item = try await provider.loadItem(forTypeIdentifier: UTType.plainText.identifier)
            if let text = item as? String { return text.trimmingCharacters(in: .whitespacesAndNewlines) }
            if let data = item as? Data { return String(data: data, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines) }
        }
        return nil
    }

    /// The share sheet has no API to open the containing app; the responder chain reaches UIApplication, whose
    /// open method is called through the runtime because extensions may not reference it.
    /// If this fails, the share still waits in the inbox and is sent the next time Impo opens.
    private func open(_ url: URL) {
        let selector = NSSelectorFromString("openURL:options:completionHandler:")
        var responder: UIResponder? = self
        while let current = responder {
            if let application = current as? UIApplication, application.responds(to: selector) {
                typealias Open = @convention(c) (AnyObject, Selector, NSURL, NSDictionary, AnyObject?) -> Void
                unsafeBitCast(application.method(for: selector), to: Open.self)(application, selector, url as NSURL, [:] as NSDictionary, nil)
                return
            }
            responder = current.next
        }
    }

    private func fail(_ message: String) {
        status.text = message
        Task {
            try? await Task.sleep(for: .seconds(2.5))
            extensionContext?.cancelRequest(withError: CocoaError(.userCancelled))
        }
    }
}

private struct ShareError: Error {
    let message: String
    init(_ message: String) { self.message = message }
}

private extension NSItemProvider {
    /// Copies the file and returns its own name, which Files does not always give as `suggestedName`.
    @MainActor func copyFile(type: UTType, to target: URL) async throws -> String {
        try await withCheckedThrowingContinuation { (done: CheckedContinuation<String, Error>) in
            _ = loadFileRepresentation(for: type, openInPlace: false) { url, _, error in
                if let url {
                    do {
                        let properties = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey, .isSymbolicLinkKey])
                        guard properties.isRegularFile == true, properties.isSymbolicLink != true, let size = properties.fileSize, size > 0 else {
                            throw CocoaError(.fileReadCorruptFile)
                        }
                        guard size <= SharedInbox.maxBytes || type.conforms(to: .movie) || SharedInbox.isVideo(SharedInbox.mediaType(type)) else {
                            throw ShareError(String(localized: "Impo accepts files up to 200 MB."))
                        }
                        try FileManager.default.copyItem(at: url, to: target)
                        guard try target.resourceValues(forKeys: [.fileSizeKey]).fileSize == size else { throw CocoaError(.fileReadCorruptFile) }
                        done.resume(returning: url.lastPathComponent)
                    } catch {
                        try? FileManager.default.removeItem(at: target)
                        done.resume(throwing: error)
                    }
                } else { done.resume(throwing: error ?? CocoaError(.fileReadUnknown)) }
            }
        }
    }
}
