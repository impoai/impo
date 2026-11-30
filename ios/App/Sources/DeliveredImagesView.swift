import SwiftUI
import UIKit
import ImageIO
import WebKit
import InstantClient

struct DeliveredImagesView: View {
    let files: [DeliveredFile]
    var trailing = false
    var sending = false
    @State private var selected: DeliveredFile?

    var body: some View {
        if !files.isEmpty {
            WrappingFlow(spacing: 8, trailing: trailing) {
                ForEach(Array(files.enumerated()), id: \.element.fileId) { index, file in
                    Button { selected = file } label: { DeliveredImageThumbnail(file: file) }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Open image \(index + 1) of \(files.count): \(file.name)")
                        .accessibilityIdentifier("message.image")
                        .sendingIndicator(sending && index == 0)
                }
            }
            .fullScreenCover(item: $selected) { file in
                DeliveredImageViewer(images: files.map(ViewedImage.delivered), selected: .delivered(file))
            }
        }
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
        ZStack {
            InstantStyle.secondary
            if let image { Image(uiImage: image).resizable().scaledToFit() }
            else if failed { ImpoIcon("photo", size: 28).foregroundStyle(InstantStyle.muted) }
            else { ProgressView().controlSize(.small) }
        }
        .aspectRatio(aspectRatio, contentMode: .fit)
        .frame(maxWidth: .infinity)
        .clipShape(RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
        .onScrollVisibilityChange(threshold: 0.01) { visible = $0 }
        .task(id: visible) {
            guard visible, image == nil, !failed else { return }
            do {
                let url = try await model.downloadMedia(media)
                let decoded = try await DeliveredImageDecoder.load(url, maximumPixels: 1200)
                try Task.checkCancellation()
                image = decoded
            } catch is CancellationError { }
            catch { if !Task.isCancelled { failed = true } }
        }
    }
}

private struct DeliveredImageThumbnail: View {
    let file: DeliveredFile
    @Environment(AppModel.self) private var model
    @State private var image: UIImage?
    @State private var failed = false

    var body: some View {
        ZStack {
            InstantStyle.secondary
            if let image { Image(uiImage: image).resizable().scaledToFill() }
            else if failed { ImpoIcon("photo", size: 24).foregroundStyle(InstantStyle.muted) }
            else { ProgressView().controlSize(.small) }
        }
        .frame(width: 104, height: 104)
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .task(id: file.fileId) {
            guard image == nil, !failed else { return }
            do {
                let url = try await model.downloadThumbnail(file)
                let decoded = try await DeliveredImageDecoder.load(url, maximumPixels: 320)
                try Task.checkCancellation()
                image = decoded
            } catch is CancellationError { }
            catch { if !Task.isCancelled { failed = true } }
        }
    }
}

struct DeliveredImageViewer: View {
    let images: [ViewedImage]
    @Environment(\.dismiss) private var dismiss
    @State private var index: Int
    @State private var urls: [String: URL] = [:]

    init(images: [ViewedImage], selected: ViewedImage) {
        self.images = images
        _index = State(initialValue: images.firstIndex(where: { $0.id == selected.id }) ?? 0)
    }

    var body: some View {
        NavigationStack {
            TabView(selection: $index) {
                ForEach(Array(images.enumerated()), id: \.element.id) { position, image in
                    DeliveredImagePage(image: image) { urls[image.id] = $0 }.tag(position)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .background(InstantStyle.paper)
            .navigationTitle("Image \(index + 1) of \(images.count)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Done") { dismiss() }.accessibilityIdentifier("image.close")
                }
                ToolbarItem(placement: .topBarTrailing) {
                    if let url = urls[images[index].id] {
                        ShareLink(item: url) { Text("Share") }
                            .accessibilityLabel("Save or share image")
                    }
                }
            }
            .safeAreaInset(edge: .bottom) {
                HStack(spacing: 12) {
                    Button { index -= 1 } label: { ImpoIcon("chevron.left", size: 20).frame(width: 44, height: 44) }
                        .disabled(index == 0).accessibilityLabel("Previous image")
                    Text(images[index].name).font(AppFont.bodySmall).lineLimit(2)
                        .multilineTextAlignment(.center).frame(maxWidth: .infinity)
                    Button { index += 1 } label: { ImpoIcon("chevron.right", size: 20).frame(width: 44, height: 44) }
                        .disabled(index == images.count - 1).accessibilityLabel("Next image")
                }.padding(.horizontal).padding(.vertical, 8).background(InstantStyle.paper)
            }
        }
    }
}

private struct DeliveredImagePage: View {
    let image: ViewedImage
    var loaded: (URL) -> Void
    @Environment(AppModel.self) private var model
    @State private var picture: UIImage?
    @State private var sharp = false
    @State private var failed = false
    @State private var attempt = 0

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
        .task(id: attempt) {
            guard !sharp else { return }
            failed = false
            if picture == nil, case .delivered(let file) = image, let preview = file.preview,
               let url = try? await model.downloadPreview(preview),
               let shown = try? await DeliveredImageDecoder.load(url, maximumPixels: ImageEncoder.previewPixels),
               !Task.isCancelled, picture == nil {
                picture = shown
            }
            do {
                let url = try await model.download(image)
                try Task.checkCancellation()
                loaded(url)
                let decoded = try await DeliveredImageDecoder.load(url, maximumPixels: 2400)
                try Task.checkCancellation()
                picture = decoded; sharp = true
            } catch is CancellationError { }
            catch { if !Task.isCancelled, picture == nil { failed = true } }
        }
    }
}

enum DeliveredImageDecoder {
    /// Downsample from the file instead of allocating the original full-resolution bitmap.
    /// ImageIO cannot read SVG, so an SVG file is drawn by WebKit instead.
    nonisolated static func load(_ url: URL, maximumPixels: Int) async throws -> UIImage {
        let decoded = await Task.detached(priority: .utility) {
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
        guard let data = try? Data(contentsOf: url, options: .mappedIfSafe), data.count <= 10_000_000 else { return nil }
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

private struct ZoomableDeliveredImage: UIViewRepresentable {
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
