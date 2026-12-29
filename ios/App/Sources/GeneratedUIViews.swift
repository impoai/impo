import SwiftUI
import WebKit
import InstantClient
@preconcurrency import AGenUI

/// A widget is part of the answer: no title, frame or full-screen view. It is as tall as its laid-out
/// content, up to `maximumHeight`, and scrolls inside beyond that.
struct GeneratedUIWidget: View {
    static let maximumHeight: CGFloat = 640
    let card: GeneratedUI
    let enabled: Bool
    let send: (String) -> Void
    @ObservedObject private var session: GeneratedSurfaceSession

    /// `scope` names where the widget is shown, such as its message, so each place keeps its own surface.
    init(card: GeneratedUI, scope: String, enabled: Bool, send: @escaping (String) -> Void) {
        self.card = card; self.enabled = enabled; self.send = send
        session = GeneratedSurfaceSessions.session(for: card, scope: scope)
    }

    var body: some View {
        if card.isSupported {
            GeneratedSurface(session: session, enabled: enabled, send: send)
                .frame(height: min(max(session.contentHeight, 1), Self.maximumHeight))
                .frame(maxWidth: .infinity)
                .accessibilityElement(children: .contain)
                .accessibilityLabel(card.summary)
        } else {
            Text(card.summary).font(AppFont.body).frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// Keeps one live surface per widget, so a row built again shows the same form values and HTML.
@MainActor final class GeneratedSurfaceSession: ObservableObject {
    /// The laid-out content height in points; the widget's height follows it.
    @Published private(set) var contentHeight: CGFloat = 0
    let view: GeneratedSurfaceView
    init(card: GeneratedUI) {
        view = GeneratedSurfaceView(card: card)
        // UIKit reports heights during layout; publishing then would change SwiftUI state mid-update.
        view.onContentHeight = { [weak self] height in
            Task { @MainActor [weak self] in
                guard let self, abs(height - contentHeight) >= 0.5 else { return }
                contentHeight = height
            }
        }
    }
    deinit {
        let view = view
        Task { @MainActor in view.dispose() }
    }
}

/// The conversation list releases rows far from the screen. A widget's live surface waits here, so
/// scrolling back shows the same form values and HTML. Past the limit, the least recently shown
/// surfaces that are off screen are disposed.
@MainActor enum GeneratedSurfaceSessions {
    static let limit = 8
    private static var sessions: [String: GeneratedSurfaceSession] = [:]
    private static var order: [String] = []
    private static var scope: AnyHashable?

    /// Cached form values and action closures belong to the account/mode that created them.
    static func configure(scope: AnyHashable) {
        guard self.scope != scope else { return }
        for session in sessions.values { session.view.dispose() }
        sessions = [:]; order = []
        self.scope = scope
    }

    static func session(for card: GeneratedUI, scope: String) -> GeneratedSurfaceSession {
        let key = "\(scope)/\(card.id)"
        order.removeAll { $0 == key }
        order.append(key)
        if let session = sessions[key] { return session }
        let session = GeneratedSurfaceSession(card: card)
        sessions[key] = session
        var index = 0
        while sessions.count > limit, index < order.count - 1 {
            let id = order[index]
            if let old = sessions[id], old.view.window == nil {
                sessions[id] = nil; order.remove(at: index)
            } else { index += 1 }
        }
        return session
    }
}

private struct GeneratedSurface: UIViewRepresentable {
    @Environment(\.primaryPageActive) private var pageActive
    @ObservedObject var session: GeneratedSurfaceSession
    let enabled: Bool
    let send: (String) -> Void
    @Environment(\.colorScheme) private var colorScheme
    func makeUIView(context: Context) -> GeneratedSurfaceContainer { GeneratedSurfaceContainer() }
    func updateUIView(_ container: GeneratedSurfaceContainer, context: Context) {
        AGenUISDK.setDayNightMode(colorScheme == .dark ? "dark" : "light")
        session.view.pageActive = pageActive
        session.view.send = enabled ? send : nil
        container.attach(session.view)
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
    private var requestedWidth: CGFloat = 0
    var send: ((String) -> Void)?
    var pageActive = true { didSet { updateActivity() } }
    /// Called with the laid-out content height whenever layout changes.
    var onContentHeight: ((CGFloat) -> Void)?
    private var surfaceWidth: CGFloat { max(0, bounds.width) }
    private static var registered = false

    init(card: GeneratedUI) {
        self.card = card
        super.init(frame: .zero)
        backgroundColor = .clear
        accessibilityIdentifier = "generated-ui.\(card.surfaceId)"
        if !Self.registered {
            AGenUISDK.setDebug(false)
            AGenUISDK.setMinLogLevel(.error)
            _ = AGenUISDK.registerDefaultTheme(GeneratedUIAppearanceData.theme, designToken: GeneratedUIAppearanceData.tokens)
            AGenUISDK.registerFunction(GeneratedRichTextFunction())
            AGenUISDK.registerComponent("ImpoHTML") { id, properties in
                MainActor.assumeIsolated { ImpoHTMLComponent(componentId: id, properties: properties) }
            }
            AGenUISDK.registerComponent("DateTimeInput") { id, properties in
                MainActor.assumeIsolated { GeneratedDateTimeComponent(componentId: id, properties: properties) }
            }
            AGenUISDK.registerComponent("Icon") { id, properties in
                MainActor.assumeIsolated { GeneratedIconComponent(componentId: id, properties: properties) }
            }
            AGenUISDK.registerComponent("Chart") { id, properties in
                MainActor.assumeIsolated { GeneratedChartComponent(componentId: id, properties: properties) }
            }
            Self.registered = true
        }
        let manager = SurfaceManager()
        self.manager = manager
        manager.addListener(self)
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }
    override func didMoveToWindow() {
        super.didMoveToWindow()
        updateActivity()
    }
    private func updateActivity() {
        surface?.animationEnabled = pageActive && window != nil && !UIAccessibility.isReduceMotionEnabled
        if let surface { updateHTMLActivity(in: surface.view) }
    }
    private func updateHTMLActivity(in view: UIView) {
        if let html = view as? ImpoHTMLComponent { html.setPageActive(pageActive); return }
        for child in view.subviews { updateHTMLActivity(in: child) }
    }
    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.width > 0, !disposed else { return }
        availableWidth.set(surfaceWidth)
        if !started {
            ChatOpenMonitor.mark(.widget, String(card.document.utf8.count))
            started = true
            manager?.beginTextStream()
            manager?.receiveTextChunk(GeneratedUIAppearance.document(card.document) + "\n")
            manager?.endTextStream()
        }
        if let surface {
            // The surface may lay out to a slightly different width; comparing with it resized and
            // relaid out on every frame, so compare with the width last requested instead.
            if requestedWidth != surfaceWidth { requestedWidth = surfaceWidth; surface.updateSize(width: surfaceWidth, height: .infinity) }
            contentSize = CGSize(width: bounds.width, height: max(surface.view.frame.maxY, bounds.height))
            onContentHeight?(surface.view.frame.maxY)
        }
    }
    nonisolated func surfaceSize(for surfaceId: String) -> CGSize { CGSize(width: availableWidth.get(), height: 0) }
    nonisolated func onCreateSurface(_ surface: Surface) {
        Task { @MainActor [weak self] in
            guard let self, !disposed, surface.surfaceId == card.surfaceId else { return }
            self.surface = surface
            updateActivity()
            addSubview(surface.view)
            surface.onLayoutChanged = { [weak self] in
                Task { @MainActor in self?.setNeedsLayout() }
            }
            requestedWidth = surfaceWidth
            surface.updateSize(width: surfaceWidth, height: .infinity)
            setNeedsLayout()
        }
    }
    nonisolated func onReceiveActionEvent(_ event: String) {
        Task { @MainActor [weak self] in
            guard let self, !disposed, pageActive, window != nil else { return }
            if let url = card.actionURL(event) {
                UIApplication.shared.open(url)
                return
            }
            guard let message = card.actionMessage(event) else { return }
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
        onContentHeight?(label.sizeThatFits(CGSize(width: label.bounds.width, height: .greatestFiniteMagnitude)).height + 24)
    }
    func dispose() {
        disposed = true; send = nil; onContentHeight = nil
        manager?.removeAllListeners(); surface?.onLayoutChanged = nil
        if let surface { disposeHTML(in: surface.view) }
        surface?.view.removeFromSuperview(); surface = nil; manager = nil
    }

    private func disposeHTML(in view: UIView) {
        if let html = view as? ImpoHTMLComponent { html.dispose(); return }
        for child in view.subviews { disposeHTML(in: child) }
    }
}

/// No native message handlers, credentials, navigation or persistent website data enter generated code.
final class ImpoHTMLComponent: Component, WKNavigationDelegate {
    private var web: WKWebView?
    private var navigation: WKNavigation?
    private var recovery = GeneratedHTMLRecovery()
    private var loadDeadline: Task<Void, Never>?
    private var status: UIStackView?
    private(set) var pageActive = true
    private var appActive = UIApplication.shared.applicationState == .active
    private var sentActivity: Bool?

    init(componentId: String, properties: [String: Any]) {
        super.init(componentId: componentId, componentType: "ImpoHTML", properties: properties)
        NotificationCenter.default.addObserver(self, selector: #selector(appBecameActive),
                                               name: UIApplication.didBecomeActiveNotification, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(appWillResignActive),
                                               name: UIApplication.willResignActiveNotification, object: nil)
    }
    deinit { loadDeadline?.cancel() }
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }
    override func createView() {
        super.createView()
        guard web == nil, properties["html"] is String else { return }
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.preferences.javaScriptCanOpenWindowsAutomatically = false
        let web = WKWebView(frame: bounds, configuration: configuration)
        web.navigationDelegate = self
        web.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        web.isOpaque = false; web.backgroundColor = .clear
        addSubview(web); self.web = web
        showStatus()
        inheritPageActivity()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        web?.frame = bounds
        inheritPageActivity()
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        inheritPageActivity()
    }

    func setPageActive(_ active: Bool) {
        pageActive = active
        resumeIfNeeded()
    }

    private func inheritPageActivity() {
        // SDK components can be created after their surface's last SwiftUI update.
        var ancestor = superview
        while let view = ancestor {
            if let surface = view as? GeneratedSurfaceView { pageActive = surface.pageActive; break }
            ancestor = view.superview
        }
        resumeIfNeeded()
    }

    @objc private func appBecameActive() { appActive = true; resumeIfNeeded() }
    @objc private func appWillResignActive() { appActive = false; resumeIfNeeded() }

    private func pauseDeadline() {
        loadDeadline?.cancel()
        loadDeadline = nil
    }

    /// Reparenting a released row's surface must keep a healthy document and in-flight load.
    /// Reload only after a failure, when this component has a visible viewport.
    private var active: Bool {
        pageActive && appActive && window != nil && bounds.width > 0 && bounds.height > 0 && recovery.phase != .disposed
    }

    private func sendActivity(_ visible: Bool) {
        guard let web, sentActivity != visible else { return }
        sentActivity = visible
        // The trusted outer document relays only to this widget's opaque iframe.
        web.evaluateJavaScript("window.impoSetWidgetVisible?.(\(visible ? "true" : "false"))", completionHandler: nil)
    }

    private func resumeIfNeeded() {
        guard let web, let html = properties["html"] as? String else { return }
        guard active else { pauseDeadline(); sendActivity(false); return }
        if recovery.beginIfNeeded(visible: true) {
            sentActivity = nil
            navigation = web.loadHTMLString(Self.sandbox(html), baseURL: nil)
            showStatus()
        }
        sendActivity(true)
        if recovery.phase == .loading, loadDeadline == nil {
            loadDeadline = Task { @MainActor [weak self] in
                do { try await Task.sleep(for: .seconds(15)) } catch { return }
                guard let self else { return }
                loadDeadline = nil
                guard active,
                      recovery.phase == .loading else { return }
                loadFailed()
            }
        }
    }

    private func loadFailed() {
        loadDeadline?.cancel()
        loadDeadline = nil
        navigation = nil
        web?.stopLoading()
        recovery.failed()
        showStatus()
        // Leave the delegate callback before starting another navigation.
        Task { @MainActor [weak self] in self?.resumeIfNeeded() }
    }

    private func showStatus() {
        status?.removeFromSuperview()
        status = nil
        guard recovery.phase != .ready, recovery.phase != .disposed else { return }
        let label = UILabel()
        label.text = recovery.phase == .failed ? String(localized: "This interactive content could not load.") : String(localized: "Loading interactive content…")
        label.font = .preferredFont(forTextStyle: .body)
        label.adjustsFontForContentSizeCategory = true
        label.textColor = .label
        label.numberOfLines = 0
        label.textAlignment = .center
        let stack = UIStackView(arrangedSubviews: [label])
        stack.axis = .vertical; stack.alignment = .center; stack.spacing = 12
        stack.backgroundColor = UIColor(InstantStyle.paperElevated)
        stack.isLayoutMarginsRelativeArrangement = true
        stack.directionalLayoutMargins = NSDirectionalEdgeInsets(top: 12, leading: 12, bottom: 12, trailing: 12)
        if recovery.phase == .failed {
            var configuration = UIButton.Configuration.tinted()
            configuration.title = String(localized: "Retry")
            configuration.baseForegroundColor = UIColor(InstantStyle.ink)
            let retry = UIButton(configuration: configuration, primaryAction: UIAction { [weak self] _ in
                self?.retry()
            })
            retry.accessibilityIdentifier = "generated-ui.html.retry"
            retry.heightAnchor.constraint(greaterThanOrEqualToConstant: 44).isActive = true
            stack.addArrangedSubview(retry)
        } else {
            let spinner = UIActivityIndicatorView(style: .medium)
            spinner.startAnimating()
            stack.addArrangedSubview(spinner)
        }
        stack.translatesAutoresizingMaskIntoConstraints = false
        addSubview(stack)
        NSLayoutConstraint.activate([
            stack.centerXAnchor.constraint(equalTo: centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: centerYAnchor),
            stack.widthAnchor.constraint(lessThanOrEqualTo: widthAnchor)
        ])
        status = stack
    }

    private func retry() {
        recovery.retry()
        showStatus()
        resumeIfNeeded()
    }

    func dispose() {
        recovery.dispose()
        sendActivity(false)
        loadDeadline?.cancel()
        loadDeadline = nil
        navigation = nil
        NotificationCenter.default.removeObserver(self)
        web?.navigationDelegate = nil
        web?.stopLoading()
        status?.removeFromSuperview()
        status = nil
    }
    static func sandbox(_ html: String) -> String {
        let policy = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; font-src data:; frame-src about:; connect-src 'none'; base-uri 'none'; form-action 'none'"
        let document = "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'><meta http-equiv=Content-Security-Policy content=\"\(policy)\"><style>html{color-scheme:light dark}body{margin:12px;font:17px system-ui}button,input{font:inherit;min-height:44px}canvas,svg{max-width:100%}\(GeneratedWidgetActivity.pausedStyle)</style><script>\(GeneratedWidgetActivity.script)</script>" + html
        let escaped = document.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "\"", with: "&quot;").replacingOccurrences(of: "<", with: "&lt;").replacingOccurrences(of: ">", with: "&gt;")
        let title = String(localized: "Interactive content").replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "\"", with: "&quot;").replacingOccurrences(of: "<", with: "&lt;")
        return "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'><meta http-equiv=Content-Security-Policy content=\"\(policy)\"><style>html,body,iframe{margin:0;width:100%;height:100%;border:0}</style><script>\(GeneratedWidgetActivity.relay)</script><iframe title=\"\(title)\" sandbox='allow-scripts' srcdoc=\"\(escaped)\"></iframe>"
    }
    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping @MainActor (WKNavigationActionPolicy) -> Void) {
        let url = navigationAction.request.url?.absoluteString ?? ""
        decisionHandler(url == "about:blank" || url == "about:srcdoc" ? .allow : .cancel)
    }
    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard webView === web, let navigation, navigation === self.navigation else { return }
        self.navigation = nil
        loadDeadline?.cancel()
        loadDeadline = nil
        recovery.finished()
        showStatus()
        // A message sent while the outer document was loading may predate its relay.
        sentActivity = nil
        resumeIfNeeded()
    }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        guard webView === web, let navigation, navigation === self.navigation else { return }
        loadFailed()
    }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        self.webView(webView, didFail: navigation, withError: error)
    }
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        guard webView === web else { return }
        loadFailed()
    }
}
