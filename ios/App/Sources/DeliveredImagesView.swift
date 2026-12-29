import SwiftUI
import UIKit
import ImageIO
import WebKit
import InstantClient

struct DeliveredImagesView: View {
    let files: [DeliveredFile]
    var trailing = false
    var mark: OutgoingDelivery.Presentation = .none
    var messageID: String? = nil
    var loading: String? = nil
    var imageActions: ((DeliveredFile) -> MessageMenu.ImageActions)? = nil
    var videoActions: ((DeliveredFile) -> MessageMenu.VideoActions)? = nil
    @Environment(AppModel.self) private var model
    @Environment(ChatImageRoute.self) private var chatImages: ChatImageRoute?
    @State private var selected: DeliveredFile?

    var body: some View {
        if !files.isEmpty {
            WrappingFlow(spacing: 8, trailing: trailing) {
                ForEach(Array(files.enumerated()), id: \.element.fileId) { index, file in
                    DeliveredImageTile(file: file, index: index, count: files.count, mark: index == 0 ? mark : .none,
                                       loading: loading == file.fileId, imageActions: imageActions, videoActions: videoActions) { open(file) }
                }
            }
            .fullScreenCover(item: $selected) { file in
                DeliveredImageViewer(images: files.map(ViewedImage.delivered), selected: .delivered(file))
            }
        }
    }

    private func open(_ file: DeliveredFile) {
        if let chatImages, let messageID {
            chatImages.open(messageID: messageID, fileID: file.fileId, scope: model.listeningScope, items: model.chatImageItems())
        } else {
            selected = file
        }
    }
}

private struct DeliveredImageTile: View {
    let file: DeliveredFile
    let index: Int
    let count: Int
    let mark: OutgoingDelivery.Presentation
    let loading: Bool
    let imageActions: ((DeliveredFile) -> MessageMenu.ImageActions)?
    var videoActions: ((DeliveredFile) -> MessageMenu.VideoActions)? = nil
    let open: () -> Void
    @Environment(\.messageMenu) private var messageMenu

    private var menu: MessageMenu? {
        if file.isVideo {
            guard var menu = messageMenu, let videoActions else { return messageMenu }
            menu.video = videoActions(file)
            return menu
        }
        guard var menu = messageMenu, let imageActions else { return messageMenu }
        menu.image = imageActions(file)
        return menu
    }

    var body: some View {
        Button(action: open) {
            DeliveredImageThumbnail(file: file, scansCodes: imageActions != nil && !file.isVideo).id(file.fileId).overlay {
                if file.isVideo, !loading { VideoMark(durationMs: file.video?.durationMs) }
                if loading {
                    ZStack {
                        Color.black.opacity(0.38)
                        ProgressView().progressViewStyle(.circular).tint(.white)
                    }.clipShape(RoundedRectangle(cornerRadius: DeliveredImageThumbnail.radius))
                }
            }
        }
            .buttonStyle(.plain)
            .messageMenu(menu, in: RoundedRectangle(cornerRadius: DeliveredImageThumbnail.radius))
            .accessibilityLabel(file.isVideo ? Text(VideoMark.label(index: index, count: count, file: file))
                                : Text("Open image \(String(describing: index + 1)) of \(String(describing: count)): \(file.name)"))
            .accessibilityIdentifier(file.isVideo ? "message.video" : "message.image")
            .deliveryMark(mark)
    }
}

enum ViewedImage: Identifiable, Hashable {
    case delivered(DeliveredFile)
    case card(TodayMedia)

    var id: String {
        switch self {
        case .delivered(let file): file.fileId
        case .card(let media): media.fileId
        }
    }
    var name: String {
        switch self {
        case .delivered(let file): file.name
        case .card(let media): media.alt
        }
    }
}

extension AppModel {
    func download(_ image: ViewedImage) async throws -> URL {
        switch image {
        case .delivered(let file): return try await downloadFile(file)
        case .card(let media): return try await downloadMedia(media)
        }
    }
}

struct CardPictureView: View {
    let media: TodayMedia
    var square = false
    @Environment(AppModel.self) private var model
    @State private var visible = false
    @State private var image: UIImage?
    @State private var failed = false

    private var aspectRatio: CGFloat {
        var ratio: CGFloat = 0.8
        if let known = media.aspectRatio { ratio = CGFloat(known) }
        if let image, image.size.height > 0 { ratio = image.size.width / image.size.height }
        return min(max(ratio, 0.4), 3)
    }

    var body: some View {
        InstantStyle.secondary.aspectRatio(square ? 1 : aspectRatio, contentMode: .fit)
        .overlay {
            if let image {
                Image(uiImage: image).resizable().aspectRatio(contentMode: square ? .fill : .fit)
            } else if failed {
                ImpoIcon("photo", size: 28).foregroundStyle(InstantStyle.muted)
            } else {
                ProgressView().controlSize(.small)
            }
        }
        .frame(maxWidth: .infinity)
        .clipShape(RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
        .onScrollVisibilityChange(threshold: 0.01) { visible = $0 }
        .task(id: visible) {
            guard visible, image == nil, !failed else { return }
            do {
                let url = try await model.downloadMedia(media)
                let decoded = try await DeliveredImageDecoder.load(url, maximumPixels: square ? 480 : 1200)
                try Task.checkCancellation()
                image = decoded
            } catch is CancellationError { }
            catch { if !Task.isCancelled { failed = true } }
        }
    }
}

private struct DeliveredImageThumbnail: View {
    static let radius: CGFloat = 12
    let file: DeliveredFile
    var scansCodes = false
    @Environment(AppModel.self) private var model
    @State private var image: UIImage?
    @State private var failed = false

    var body: some View {
        ZStack {
            InstantStyle.secondary
            if let image { Image(uiImage: image).resizable().scaledToFill() }
            else if failed { ImpoIcon(file.isVideo ? "file-video" : "photo", size: 24).foregroundStyle(InstantStyle.muted) }
            else { ProgressView().controlSize(.small) }
        }
        .frame(width: 104, height: 104)
        .clipShape(RoundedRectangle(cornerRadius: Self.radius))
        .task(id: file.fileId) {
            guard image == nil else { return }
            failed = false
            do {
                let url = file.isVideo ? try await model.fileStill(file) : try await model.downloadThumbnail(file)
                let decoded = try await DeliveredImageDecoder.load(url, maximumPixels: 320)
                try Task.checkCancellation()
                image = decoded
                if scansCodes { ImageCodeScanner.shared.scan(file.fileId, urls: [url] + [model.keptOriginal(file)].compactMap { $0 }, soon: false) }
            } catch is CancellationError { }
            catch { if !Task.isCancelled { failed = true } }
        }
    }
}

struct DeliveredImageViewer: View {
    let images: [ViewedImage]
    let caption: String?
    @Environment(\.dismiss) private var dismiss
    @Environment(AppModel.self) private var model
    @State private var index: Int
    @State private var urls: [String: URL] = [:]
    @State private var notice: String?
    @State private var code: ImageCodeChoice?

    init(images: [ViewedImage], selected: ViewedImage, caption: String? = nil) {
        self.images = images
        self.caption = caption
        _index = State(initialValue: images.firstIndex(where: { $0.id == selected.id }) ?? 0)
    }

    var body: some View {
        NavigationStack {
            TabView(selection: $index) {
                ForEach(Array(images.enumerated()), id: \.element.id) { position, image in
                    DeliveredMediaPage(image: image, distance: abs(position - index)) { urls[image.id] = $0 }.tag(position)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .background(InstantStyle.paper)
            .navigationTitle("Image \(String(describing: index + 1)) of \(String(describing: images.count))")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Done") { dismiss() }.accessibilityIdentifier("image.close")
                }
                ToolbarItem(placement: .topBarTrailing) {
                    if case .delivered(let file) = images[index], file.isVideo {
                        VideoShareButton(file: file, notice: $notice) { Text("Share") }
                    } else if let url = urls[images[index].id] {
                        ShareLink(item: url) { Text("Share") }
                            .accessibilityLabel("Save or share image")
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    SaveToPhotosButton(image: images[index], url: urls[images[index].id], notice: $notice)
                }
            }
            .overlay(alignment: .bottom) {
                VStack(spacing: AppSpace.s2) {
                    if let notice { ImageViewerNotice(text: notice) }
                    if let action = ImageCodeScanner.shared.action(for: images[index].id) {
                        ImageCodeButton { ImageCodeOpen.inViewer(action, dismiss: dismiss, model: model) { code = $0 } }
                    }
                }.padding(.bottom, AppSpace.s3)
            }
            .imageCodeSheet($code)
            .safeAreaInset(edge: .bottom) {
                HStack(spacing: 12) {
                    Button { index -= 1 } label: { ImpoIcon("chevron.left", size: 20).frame(width: 44, height: 44) }
                        .disabled(index == 0).accessibilityLabel("Previous image")
                    Text(caption ?? images[index].name).font(AppFont.bodySmall).lineLimit(2)
                        .multilineTextAlignment(.center).frame(maxWidth: .infinity)
                    Button { index += 1 } label: { ImpoIcon("chevron.right", size: 20).frame(width: 44, height: 44) }
                        .disabled(index == images.count - 1).accessibilityLabel("Next image")
                }.padding(.horizontal).padding(.vertical, 8).background(InstantStyle.paper)
            }
        }
    }
}

struct DeliveredImagePage: View {
    let image: ViewedImage
    var distance = 0
    var loaded: (URL) -> Void
    @Environment(AppModel.self) private var model
    @State private var picture: UIImage?
    @State private var sharp = false
    @State private var failed = false
    @State private var attempt = 0

    private enum Stage { case shown, near, far }

    private struct Load: Equatable {
        let stage: Stage
        let attempt: Int
    }

    private var stage: Stage { distance == 0 ? .shown : distance <= 2 ? .near : .far }

    var body: some View {
        Group {
            if let picture { ZoomableDeliveredImage(image: picture).accessibilityLabel(image.name) }
            else if failed {
                VStack(spacing: AppSpace.s3) {
                    ImpoIcon("photo", size: 32)
                    Text("Couldn't preview this image.").font(AppFont.body)
                    Text("Check your connection, or save the original with Share.").font(AppFont.bodySmall)
                        .foregroundStyle(InstantStyle.muted).multilineTextAlignment(.center)
                    Button("Try again") { attempt += 1 }.buttonStyle(.bordered)
                }.padding()
            } else { ProgressView("Loading image…") }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .overlay(alignment: .bottom) {
            if stage == .shown, picture != nil, failed {
                Button("Retry full image") { attempt += 1 }
                    .buttonStyle(.borderedProminent).padding(AppSpace.s3)
                    .accessibilityIdentifier("image.retryOriginal")
            }
        }
        .task(id: Load(stage: stage, attempt: attempt)) {
            switch stage {
            case .far:
                picture = nil; sharp = false; failed = false
            case .near:
                guard picture == nil else { return }
                try? await Task.sleep(for: .milliseconds(200))
                guard !Task.isCancelled, let shown = await preview(priority: .utility), !Task.isCancelled, picture == nil else { return }
                picture = shown
            case .shown:
                guard !sharp else { return }
                failed = false
                if case .delivered(let file) = image { ImageCodeScanner.shared.prepare(file, using: model) }
                if picture == nil, let shown = await preview(priority: .userInitiated), !Task.isCancelled, picture == nil {
                    picture = shown
                }
                do {
                    let url = try await model.download(image)
                    try Task.checkCancellation()
                    loaded(url)
                    ImageCodeScanner.shared.scan(image.id, urls: [url])
                    let decoded = try await DeliveredImageDecoder.load(url, maximumPixels: 2400, priority: .userInitiated)
                    try Task.checkCancellation()
                    picture = decoded; sharp = true
                } catch is CancellationError { }
                catch { if !Task.isCancelled { failed = true } }
            }
        }
    }

    private func preview(priority: TaskPriority) async -> UIImage? {
        guard case .delivered(let file) = image else { return nil }
        let url: URL?
        if let preview = file.preview { url = try? await model.downloadPreview(preview) }
        else if stage == .near { url = try? await model.downloadThumbnail(file) }
        else { url = nil }
        guard let url, !Task.isCancelled else { return nil }
        return try? await DeliveredImageDecoder.load(url, maximumPixels: ImageEncoder.previewPixels, priority: priority)
    }
}

enum DeliveredImageDecoder {
    /// Downsample from the file instead of allocating the original full-resolution bitmap.
    /// ImageIO cannot read SVG, so an SVG file is drawn by WebKit instead.
    nonisolated static func load(_ url: URL, maximumPixels: Int, priority: TaskPriority = .utility) async throws -> UIImage {
        let decoded = await Task.detached(priority: priority) {
            Result { try thumbnail(CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary), maximumPixels: maximumPixels) }
        }.value
        if case .failure = decoded, let svg = await Task.detached(priority: .utility, operation: { SVGSnapshot.document(at: url) }).value {
            return try await SVGSnapshot.render(svg, maximumPixels: maximumPixels)
        }
        return try decoded.get()
    }
    /// The same for downloaded bytes, such as a merchant photo or an app logo.
    nonisolated static func load(_ data: Data, maximumPixels: Int) async throws -> UIImage {
        try await Task.detached(priority: .utility) {
            try thumbnail(CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary), maximumPixels: maximumPixels)
        }.value
    }
    nonisolated private static func thumbnail(_ source: CGImageSource?, maximumPixels: Int) throws -> UIImage {
        guard let source, let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maximumPixels,
            kCGImageSourceShouldCacheImmediately: true
        ] as CFDictionary) else { throw CocoaError(.fileReadCorruptFile) }
        return UIImage(cgImage: image)
    }
}

/// Draws an SVG as an `<img>` in an off-screen web view and keeps a bitmap snapshot. An SVG in
/// `<img>` runs no scripts and loads nothing, JavaScript is off, and the CSP allows only the inline
/// image. A transparent SVG is drawn on white, as a browser shows it on a plain page.
@MainActor enum SVGSnapshot {
    /// The SVG bytes and the size its root element declares, or nil for a file that is not SVG.
    nonisolated static func document(at url: URL) -> (data: Data, size: CGSize)? {
        guard let data = try? Data(contentsOf: url, options: .mappedIfSafe) else { return nil }
        return document(data)
    }

    nonisolated static func document(_ data: Data) -> (data: Data, size: CGSize)? {
        guard data.count <= 10_000_000 else { return nil }
        let head = String(decoding: data.prefix(8192), as: UTF8.self)
        guard let root = head.range(of: "<svg[\\s>][^>]*>", options: [.regularExpression, .caseInsensitive]) else { return nil }
        return (data, size(ofRoot: String(head[root])))
    }

    /// `width` and `height` in user units, else the `viewBox` size, else the browser default 300 × 150.
    nonisolated static func size(ofRoot tag: String) -> CGSize {
        func attribute(_ name: String) -> String? {
            guard let match = tag.range(of: "\\s\(name)\\s*=\\s*(\"[^\"]*\"|'[^']*')", options: .regularExpression) else { return nil }
            let value = tag[match].split(separator: "=", maxSplits: 1)[1].trimmingCharacters(in: .whitespaces)
            return String(value.dropFirst().dropLast())
        }
        func length(_ name: String) -> CGFloat? {
            guard let value = attribute(name)?.trimmingCharacters(in: .whitespaces), !value.hasSuffix("%") else { return nil }
            let number = value.prefix { $0.isNumber || $0 == "." }
            return Double(number).map { CGFloat($0) }.flatMap { $0 > 0 ? $0 : nil }
        }
        let box = attribute("viewBox")?.split { $0 == " " || $0 == "," }.compactMap { Double($0) }
        let boxSize = box?.count == 4 && box![2] > 0 && box![3] > 0 ? CGSize(width: box![2], height: box![3]) : nil
        switch (length("width"), length("height"), boxSize) {
        case let (width?, height?, _): return CGSize(width: width, height: height)
        case let (width?, nil, box?): return CGSize(width: width, height: width * box.height / box.width)
        case let (nil, height?, box?): return CGSize(width: height * box.width / box.height, height: height)
        case let (nil, nil, box?): return box
        default: return CGSize(width: 300, height: 150)
        }
    }

    static func render(_ svg: (data: Data, size: CGSize), maximumPixels: Int) async throws -> UIImage {
        let window = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first
        let scale = window?.screen.scale ?? 3
        let fit = CGFloat(maximumPixels) / scale / max(svg.size.width, svg.size.height)
        let size = CGSize(width: max(1, (svg.size.width * fit).rounded()), height: max(1, (svg.size.height * fit).rounded()))
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.defaultWebpagePreferences.allowsContentJavaScript = false
        let web = WKWebView(frame: CGRect(origin: CGPoint(x: -20_000, y: 0), size: size), configuration: configuration)
        web.isUserInteractionEnabled = false
        web.isOpaque = true; web.backgroundColor = .white; web.scrollView.backgroundColor = .white
        web.scrollView.contentInsetAdjustmentBehavior = .never
        // WebKit draws only views in a window.
        window?.addSubview(web)
        defer { web.removeFromSuperview() }
        let loader = SVGLoad()
        web.navigationDelegate = loader
        let html = "<!doctype html><meta http-equiv=Content-Security-Policy content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'\"><style>html,body{margin:0;background:#fff;overflow:hidden}img{display:block;width:100vw;height:100vh;object-fit:contain}</style><img alt='' src='data:image/svg+xml;base64,\(svg.data.base64EncodedString())'>"
        // The load ends after the image has loaded.
        try await loader.load(html, in: web)
        let snapshot = WKSnapshotConfiguration()
        snapshot.rect = CGRect(origin: .zero, size: size)
        snapshot.afterScreenUpdates = true
        return try await web.takeSnapshot(configuration: snapshot)
    }
}

@MainActor private final class SVGLoad: NSObject, WKNavigationDelegate {
    private var continuation: CheckedContinuation<Void, Error>?
    func load(_ html: String, in web: WKWebView) async throws {
        try await withCheckedThrowingContinuation { continuation = $0; web.loadHTMLString(html, baseURL: nil) }
    }
    private func finish(_ error: Error?) {
        if let error { continuation?.resume(throwing: error) } else { continuation?.resume() }
        continuation = nil
    }
    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction) async -> WKNavigationActionPolicy {
        navigationAction.request.url?.absoluteString == "about:blank" ? .allow : .cancel
    }
    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) { finish(nil) }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { finish(error) }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { finish(error) }
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { finish(CocoaError(.fileReadCorruptFile)) }
}

struct ZoomableDeliveredImage: UIViewRepresentable {
    let image: UIImage
    func makeUIView(context: Context) -> ImageScrollView { ImageScrollView() }
    func updateUIView(_ view: ImageScrollView, context: Context) { view.setImage(image) }

    final class ImageScrollView: UIScrollView, UIScrollViewDelegate {
        private let picture = UIImageView()
        private var viewport = CGSize.zero
        override init(frame: CGRect) {
            super.init(frame: frame)
            delegate = self; maximumZoomScale = 5; minimumZoomScale = 1
            panGestureRecognizer.isEnabled = false
            showsHorizontalScrollIndicator = false; showsVerticalScrollIndicator = false
            picture.contentMode = .scaleAspectFit
            addSubview(picture)
            let tap = UITapGestureRecognizer(target: self, action: #selector(doubleTap))
            tap.numberOfTapsRequired = 2; addGestureRecognizer(tap)
        }
        required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }
        func setImage(_ image: UIImage) {
            guard picture.image !== image else { return }
            picture.image = image; viewport = .zero; setNeedsLayout()
        }
        override func layoutSubviews() {
            super.layoutSubviews()
            guard bounds.size != viewport else { return }
            viewport = bounds.size
            zoomScale = 1; picture.frame = CGRect(origin: .zero, size: viewport); contentSize = viewport
        }
        func viewForZooming(in scrollView: UIScrollView) -> UIView? { picture }
        func scrollViewDidZoom(_ scrollView: UIScrollView) {
            // Let the outer page view handle horizontal swipes while the image fits.
            panGestureRecognizer.isEnabled = zoomScale > 1.01
        }
        @objc private func doubleTap() { setZoomScale(zoomScale > 1 ? 1 : 2.5, animated: true) }
    }
}
