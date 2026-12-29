import CoreImage
import ImageIO
import InstantClient
import SwiftUI
import UIKit

enum ImageCodeText {
    static var open: String { String(localized: "Open QR code") }
    static var linkTitle: String { String(localized: "Open this link?") }
    static var textTitle: String { String(localized: "QR code text") }
    static var copyLink: String { String(localized: "Copy link") }
}

enum ImageCodeReader {
    nonisolated static func payloads(at url: URL, priority: TaskPriority = .userInitiated) async -> [String] {
        await Task.detached(priority: priority) {
            guard let source = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary),
                  let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                      kCGImageSourceCreateThumbnailFromImageAlways: true,
                      kCGImageSourceCreateThumbnailWithTransform: true,
                      kCGImageSourceThumbnailMaxPixelSize: 2048
                  ] as CFDictionary) else { return [] }
            return payloads(in: image)
        }.value
    }

    nonisolated static func payloads(in image: CGImage) -> [String] {
        guard let detector = CIDetector(ofType: CIDetectorTypeQRCode, context: nil, options: [CIDetectorAccuracy: CIDetectorAccuracyHigh]) else { return [] }
        let width = CGFloat(image.width), height = CGFloat(image.height)
        let found = detector.features(in: CIImage(cgImage: image)).compactMap { feature -> FoundImageCode? in
            guard let code = feature as? CIQRCodeFeature, let payload = code.messageString, width > 0, height > 0 else { return nil }
            return FoundImageCode(payload: payload, top: 1 - code.bounds.maxY / height, left: code.bounds.minX / width)
        }
        return ImageCodeRules.inReadingOrder(found)
    }
}

@MainActor @Observable final class ImageCodeScanner {
    static let shared = ImageCodeScanner()
    private(set) var found: [String: ImageCodeAction] = [:]
    @ObservationIgnored private var checked: Set<String> = []
    @ObservationIgnored private var waiting: [Pending] = []
    @ObservationIgnored private var running = false

    private struct Pending {
        let key: String
        let url: URL
        let soon: Bool
    }

    func action(for key: String) -> ImageCodeAction? { found[key] }

    func prepare(_ file: DeliveredFile, using model: AppModel) {
        guard found[file.fileId] == nil else { return }
        Task {
            var urls: [URL] = []
            if let preview = file.preview, let url = try? await model.downloadPreview(preview) { urls.append(url) }
            if let original = model.keptOriginal(file) { urls.append(original) }
            scan(file.fileId, urls: urls)
        }
    }

    func scan(_ key: String, urls: [URL], soon: Bool = true) {
        guard found[key] == nil else { return }
        let fresh = urls.filter { !checked.contains($0.path) }
        guard !fresh.isEmpty else { return }
        if soon {
            waiting.removeAll { fresh.contains($0.url) }
            waiting.insert(contentsOf: fresh.map { Pending(key: key, url: $0, soon: true) }, at: 0)
        } else {
            let added = fresh.filter { url in !waiting.contains { $0.url == url } }
            waiting.append(contentsOf: added.map { Pending(key: key, url: $0, soon: false) })
        }
        guard !running else { return }
        running = true
        Task { await drain() }
    }

    private func drain() async {
        while !waiting.isEmpty {
            let next = waiting.removeFirst()
            guard found[next.key] == nil, !checked.contains(next.url.path) else { continue }
            let payloads = await ImageCodeReader.payloads(at: next.url, priority: next.soon ? .userInitiated : .utility)
            checked.insert(next.url.path)
            if found[next.key] == nil, let action = ImageCodeRules.action(for: payloads) { found[next.key] = action }
        }
        running = false
    }
}

extension AppModel {
    func keptOriginal(_ file: DeliveredFile) -> URL? {
        guard let folder = try? deliveredFileAccess(file.fileId).folder else { return nil }
        let url = InstantClient.downloadLocation(in: folder, fileId: file.fileId, name: file.localName)
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }
}

struct ImageCodeChoice: Identifiable, Equatable {
    let id = UUID()
    let action: ImageCodeAction
}

struct ImageCodeSheet: View {
    let choice: ImageCodeChoice
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            switch choice.action {
            case .link(let url):
                Text(ImageCodeText.linkTitle).font(AppFont.h3).accessibilityAddTraits(.isHeader)
                Text(Self.address(url)).font(AppFont.body).textSelection(.enabled)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("imageCode.address")
                Button(String(localized: "Open")) { dismiss(); openURL(url) }
                    .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("imageCode.open")
                Button(ImageCodeText.copyLink) { UIPasteboard.general.url = url; dismiss() }
                    .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("imageCode.copy")
            case .text(let text):
                Text(ImageCodeText.textTitle).font(AppFont.h3).accessibilityAddTraits(.isHeader)
                ScrollView {
                    Text(text).font(AppFont.body).textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading)
                }
                .frame(maxHeight: 240)
                .accessibilityIdentifier("imageCode.text")
                Button(String(localized: "Copy")) { UIPasteboard.general.string = text; dismiss() }
                    .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("imageCode.copy")
            case .invite:
                EmptyView()
            }
            Button(String(localized: "Cancel")) { dismiss() }
                .buttonStyle(TextButtonStyle()).frame(maxWidth: .infinity)
                .accessibilityIdentifier("imageCode.cancel")
        }
        .padding(AppSpace.s5)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(InstantBackground())
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .presentationDetents([.medium])
        .presentationDragIndicator(.visible)
    }

    static func address(_ url: URL) -> AttributedString {
        let parts = ImageCodeRules.addressParts(url)
        var host = AttributedString(parts.host)
        host.inlinePresentationIntent = .stronglyEmphasized
        return AttributedString(parts.before) + host + AttributedString(parts.after)
    }
}

extension View {
    func imageCodeSheet(_ choice: Binding<ImageCodeChoice?>) -> some View {
        sheet(item: choice) { ImageCodeSheet(choice: $0) }
    }

    func chatInviteLinks() -> some View {
        modifier(ChatInviteLinks())
    }
}

enum ImageCodeOpen {
    @MainActor static func inChat(_ action: ImageCodeAction, model: AppModel, show: (ImageCodeChoice) -> Void) {
        if case .invite(let code) = action { model.openInvite(code: code) } else { show(ImageCodeChoice(action: action)) }
    }

    @MainActor static func inViewer(_ action: ImageCodeAction, dismiss: DismissAction, model: AppModel, show: (ImageCodeChoice) -> Void) {
        guard case .invite(let code) = action else { show(ImageCodeChoice(action: action)); return }
        dismiss()
        Task {
            try? await Task.sleep(for: .milliseconds(500))
            model.openInvite(code: code)
        }
    }
}

private struct ChatInviteLinks: ViewModifier {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL

    func body(content: Content) -> some View {
        content.environment(\.openURL, OpenURLAction { [model, openURL] url in
            if let code = FamilyEverydayRules.inviteCode(in: url) {
                model.openInvite(code: code)
            } else {
                openURL(url)
            }
            return .handled
        })
    }
}
