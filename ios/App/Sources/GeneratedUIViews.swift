import SwiftUI
import WebKit
import InstantClient
@preconcurrency import AGenUI

struct GeneratedUICards: View {
    let cards: [GeneratedUI]
    let enabled: Bool
    let send: (String) -> Void

    var body: some View {
        ForEach(cards) { card in
            GeneratedUICard(card: card, enabled: enabled, send: send)
        }
    }
}

private struct GeneratedUICard: View {
    let card: GeneratedUI
    let enabled: Bool
    let send: (String) -> Void
    @StateObject private var session: GeneratedSurfaceSession
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    init(card: GeneratedUI, enabled: Bool, send: @escaping (String) -> Void) {
        self.card = card; self.enabled = enabled; self.send = send
        _session = StateObject(wrappedValue: GeneratedSurfaceSession(card: card))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            if dynamicTypeSize.isAccessibilitySize {
                expandButton.frame(maxWidth: .infinity, alignment: .trailing)
                title
            } else {
                HStack(alignment: .top, spacing: AppSpace.s2) {
                    title.frame(maxWidth: .infinity, alignment: .leading)
                    expandButton
                }
            }
            if card.isSupported {
                GeneratedSurface(session: session, expanded: false, enabled: enabled, send: send)
                    .frame(height: CGFloat(card.height))
                    .clipShape(RoundedRectangle(cornerRadius: AppRadii.md))
            } else { Text(card.summary).font(AppFont.body) }
        }
        .padding(AppSpace.s4)
        .paperSurface()
        .fullScreenCover(isPresented: $session.isExpanded) {
            VStack(spacing: 0) {
                HStack(alignment: .top, spacing: AppSpace.s3) {
                    title.lineLimit(2).frame(maxWidth: .infinity, alignment: .leading)
                    CircleButton(symbol: "x", label: "Close full screen") { session.setExpanded(false) }
                        .accessibilityIdentifier("generated-ui.close")
                }
                .padding(.horizontal, AppLayout.pageInset)
                .padding(.vertical, AppSpace.s2)
                Divider()
                GeneratedSurface(session: session, expanded: true, enabled: enabled, send: send)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
        }
    }

    private var title: some View {
        Text(card.title).font(AppFont.h3).fixedSize(horizontal: false, vertical: true)
            .frame(minHeight: AppLayout.touchTarget, alignment: .leading)
            .accessibilityAddTraits(.isHeader)
    }

    @ViewBuilder private var expandButton: some View {
        if card.isSupported {
            Button { session.setExpanded(true) } label: {
                HStack(spacing: AppSpace.s1) {
                    ImpoIcon("maximize-2", size: 16).accessibilityHidden(true)
                    Text("Full screen").font(AppFont.bodySmall.weight(.medium))
                }
                .fixedSize()
                .padding(.horizontal, AppSpace.s2)
                .frame(minHeight: AppLayout.touchTarget)
                .contentShape(Rectangle())
            }
            .buttonStyle(PressStyle()).foregroundStyle(InstantStyle.ink)
            .accessibilityLabel("Full screen")
            .accessibilityIdentifier("generated-ui.expand.\(card.surfaceId)")
            .accessibilityHint("Expand \(card.title)")
        }
    }
}

/// Reparent one live surface so expanding never resets form values or sandbox state.
@MainActor final class GeneratedSurfaceSession: ObservableObject {
    @Published var isExpanded = false
    let view: GeneratedSurfaceView
    init(card: GeneratedUI) { view = GeneratedSurfaceView(card: card) }
    func setExpanded(_ expanded: Bool) {
        view.endEditing(true)
        isExpanded = expanded
    }
    deinit {
        let view = view
        Task { @MainActor in view.dispose() }
    }
}

private struct GeneratedSurface: UIViewRepresentable {
    @ObservedObject var session: GeneratedSurfaceSession
    let expanded: Bool
    let enabled: Bool
    let send: (String) -> Void
    @Environment(\.colorScheme) private var colorScheme
    func makeUIView(context: Context) -> GeneratedSurfaceContainer { GeneratedSurfaceContainer() }
    func updateUIView(_ container: GeneratedSurfaceContainer, context: Context) {
        AGenUISDK.setDayNightMode(colorScheme == .dark ? "dark" : "light")
        session.view.send = enabled ? send : nil
        if session.isExpanded == expanded { container.attach(session.view) }
    }
}

final class GeneratedSurfaceContainer: UIView {
    func attach(_ surface: GeneratedSurfaceView) {
        if surface.superview !== self { addSubview(surface) }
        surface.frame = bounds
        surface.autoresizingMask = [.flexibleWidth, .flexibleHeight]
    }
}

private final class SurfaceWidth: @unchecked Sendable {
    private let lock = NSLock()
    private var width: CGFloat = 320
    func set(_ value: CGFloat) { lock.lock(); width = value; lock.unlock() }
    func get() -> CGFloat { lock.lock(); defer { lock.unlock() }; return width }
}

final class GeneratedSurfaceView: UIScrollView, SurfaceManagerListener {
    private let card: GeneratedUI
    private var manager: SurfaceManager?
    private var surface: Surface?
    private nonisolated let availableWidth = SurfaceWidth()
    private var started = false
    private var disposed = false
    var send: ((String) -> Void)?
    private static var registered = false

    init(card: GeneratedUI) {
        self.card = card
        super.init(frame: .zero)
        backgroundColor = .clear
        accessibilityIdentifier = "generated-ui.\(card.surfaceId)"
        if !Self.registered {
            AGenUISDK.setDebug(false)
            AGenUISDK.setMinLogLevel(.error)
            AGenUISDK.registerComponent("ImpoHTML") { id, properties in
                MainActor.assumeIsolated { ImpoHTMLComponent(componentId: id, properties: properties) }
            }
            Self.registered = true
        }
        let manager = SurfaceManager()
        self.manager = manager
        manager.addListener(self)
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }
    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.width > 0, !disposed else { return }
        availableWidth.set(bounds.width)
        if !started {
            started = true
            manager?.beginTextStream()
            manager?.receiveTextChunk(card.document + "\n")
            manager?.endTextStream()
        }
        if let surface {
            if surface.view.bounds.width != bounds.width { surface.updateSize(width: bounds.width, height: .infinity) }
            updateFieldAppearance(in: surface.view)
            contentSize = CGSize(width: bounds.width, height: max(surface.view.frame.maxY, bounds.height))
        }
    }
    private func updateFieldAppearance(in view: UIView) {
        guard !(view is WKWebView) else { return }
        if let field = view as? UITextField {
            field.textColor = .label
            field.tintColor = .label
        }
        for child in view.subviews { updateFieldAppearance(in: child) }
    }
    nonisolated func surfaceSize(for surfaceId: String) -> CGSize { CGSize(width: availableWidth.get(), height: 0) }
    nonisolated func onCreateSurface(_ surface: Surface) {
        Task { @MainActor [weak self] in
            guard let self, !disposed, surface.surfaceId == card.surfaceId else { return }
            self.surface = surface
            surface.animationEnabled = !UIAccessibility.isReduceMotionEnabled
            addSubview(surface.view)
            surface.onLayoutChanged = { [weak self] in
                Task { @MainActor in self?.setNeedsLayout() }
            }
            surface.updateSize(width: bounds.width, height: .infinity)
            setNeedsLayout()
        }
    }
    nonisolated func onReceiveActionEvent(_ event: String) {
        Task { @MainActor [weak self] in
            guard let self, !disposed, let message = card.actionMessage(event) else { return }
            send?(message)
        }
    }
    nonisolated func onError(_ surface: Surface?, code: Int, message: String) {
        Task { @MainActor [weak self] in self?.showFallback() }
    }
    private func showFallback() {
        guard !disposed else { return }
        surface?.view.removeFromSuperview()
        let label = UILabel(frame: bounds.insetBy(dx: 12, dy: 12))
        label.numberOfLines = 0; label.text = card.summary
        label.font = .preferredFont(forTextStyle: .body); label.adjustsFontForContentSizeCategory = true
        addSubview(label)
    }
    func dispose() {
        disposed = true; send = nil
        manager?.removeAllListeners(); surface?.onLayoutChanged = nil
        surface?.view.removeFromSuperview(); surface = nil; manager = nil
    }
}

/// No message handlers, credentials, navigation or persistent website data enter generated code.
final class ImpoHTMLComponent: Component, WKNavigationDelegate {
    private var web: WKWebView?
    init(componentId: String, properties: [String: Any]) {
        super.init(componentId: componentId, componentType: "ImpoHTML", properties: properties)
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }
    override func createView() {
        super.createView()
        guard web == nil, let html = properties["html"] as? String else { return }
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.preferences.javaScriptCanOpenWindowsAutomatically = false
        let web = WKWebView(frame: bounds, configuration: configuration)
        web.navigationDelegate = self
        web.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        web.isOpaque = false; web.backgroundColor = .clear
        addSubview(web); self.web = web
        web.loadHTMLString(Self.sandbox(html), baseURL: nil)
    }
    static func sandbox(_ html: String) -> String {
        let policy = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; font-src data:; frame-src about:; connect-src 'none'; base-uri 'none'; form-action 'none'"
        let document = "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'><meta http-equiv=Content-Security-Policy content=\"\(policy)\"><style>html{color-scheme:light dark}body{margin:12px;font:17px system-ui}button,input{font:inherit;min-height:44px}canvas,svg{max-width:100%}</style>" + html
        let escaped = document.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "\"", with: "&quot;").replacingOccurrences(of: "<", with: "&lt;").replacingOccurrences(of: ">", with: "&gt;")
        return "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'><meta http-equiv=Content-Security-Policy content=\"\(policy)\"><style>html,body,iframe{margin:0;width:100%;height:100%;border:0}</style><iframe title='Interactive content' sandbox='allow-scripts' srcdoc=\"\(escaped)\"></iframe>"
    }
    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping @MainActor (WKNavigationActionPolicy) -> Void) {
        let url = navigationAction.request.url?.absoluteString ?? ""
        decisionHandler(url == "about:blank" || url == "about:srcdoc" ? .allow : .cancel)
    }
    override func removeFromSuperview() { web?.stopLoading(); super.removeFromSuperview() }
}
