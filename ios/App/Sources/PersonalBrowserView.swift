import SwiftUI
import WebKit
import InstantClient

enum BrowserKey: String, CaseIterable {
    case tab = "Tab", backspace = "Backspace", enter = "Enter"

    var title: String {
        switch self {
        case .tab: String(localized: "Tab")
        case .backspace: String(localized: "Backspace")
        case .enter: String(localized: "Enter")
        }
    }
}

@MainActor @Observable
final class PersonalBrowserModel {
    var status: PersonalBrowserStatus?
    var viewer: BrowserViewer?
    var error: String?
    var busy = false
    var domain = ""
    var pageId: String?
    var touchMode = true
    private(set) var client: InstantClient?
    let controllerId = UUID().uuidString.lowercased()
    private var renewal = Date.distantPast
    private var resumeId = UUID().uuidString
    private var operation = UUID()
    private var controlRevision = 0
    var statusLabel: String {
        switch status?.status {
        case "ready": domain.isEmpty ? String(localized: "Your browser") : domain
        case "idle": String(localized: "Session ended")
        case "failed": String(localized: "Could not connect")
        case "closing": String(localized: "Saving your browser…")
        default: String(localized: "Connecting…")
        }
    }
    func endingSoon(at now: Date) -> String? {
        guard status?.status == "ready", let end = status?.expiresAt.flatMap(ServerDate.parse) else { return nil }
        let left = end.timeIntervalSince(now)
        guard left > 0, left <= 120 else { return nil }
        return left > 60 ? String(localized: "This browser session ends in less than 2 minutes. Finish what you are doing.")
            : String(localized: "This browser session ends in less than 1 minute. Finish what you are doing.")
    }
    var humanControl: Bool { status?.humanControl == true && status?.controllerId == controllerId }
    var canControl: Bool { humanControl && viewer != nil && viewer?.generation == status?.generation && !busy }

    /// Fired by `browser` notices (contracts/sync.md).
    let changes = ChangeSignal()

    /// Reads the browser's state once, then again on each `browser` notice. While this screen
    /// controls a starting or ready browser it also sends the 25-second heartbeat that keeps the
    /// controller ownership fresh and renews the viewer grant; it does not extend session lifetime.
    func run(_ client: InstantClient) async {
        let operation = UUID(); self.operation = operation; self.client = client
        do {
            status = try await client.browserControl("open", controllerId: controllerId)
            var reopenAfterCleanup = status?.status == "closing"
            var heartbeat = Date.distantPast
            var read = true
            while !Task.isCancelled && self.operation == operation {
                let revision = controlRevision
                let next: PersonalBrowserStatus
                if read || status == nil { next = try await client.browserStatus() } else { next = status! }
                guard !Task.isCancelled, self.operation == operation else { return }
                if revision != controlRevision { read = true; continue }
                status = next
                if next.status != "ready" { viewer = nil; pageId = nil }
                if next.status == "idle" {
                    if reopenAfterCleanup {
                        reopenAfterCleanup = false
                        status = try await client.browserControl("open", controllerId: controllerId)
                        read = true
                        continue
                    }
                    viewer = nil
                    error = String(localized: "Your browser session ended. Reopen it to continue with your saved profile.")
                }
                if next.status == "failed" { error = next.error ?? String(localized: "Could not open your browser.") }
                if next.status == "ready" {
                    if viewer?.generation != next.generation || Date() >= renewal { try await refreshViewer() }
                }
                let leased = ["starting", "ready"].contains(next.status)
                if leased, Date().timeIntervalSince(heartbeat) > 25 {
                    status = try await client.browserControl("heartbeat", controllerId: controllerId); heartbeat = Date()
                    read = false
                    continue
                }
                var due: Duration?
                if leased {
                    let renewAt = next.status == "ready" ? renewal : .distantFuture
                    due = .seconds(max(1, min(heartbeat.addingTimeInterval(25), renewAt).timeIntervalSinceNow))
                }
                // A notice reads the state again; a due heartbeat or renewal works from the known state.
                read = await changes.wait(timeout: due)
            }
        } catch {
            if !Task.isCancelled && self.operation == operation { viewer = nil; pageId = nil; self.error = error.localizedDescription }
        }
    }
    func refreshViewer(_ selected: String? = nil) async throws {
        guard let client, let generation = status?.generation, status?.status == "ready" else { return }
        let operation = self.operation, revision = controlRevision
        let result = try await client.browserViewer(controllerId: controllerId, generation: generation, pageId: selected)
        try Task.checkCancellation()
        guard operation == self.operation, revision == controlRevision, status?.generation == generation, status?.status == "ready" else { return }
        viewer = result; pageId = result.pageId; error = nil
        renewal = Date().addingTimeInterval(TimeInterval(result.refreshAfterSeconds ?? 480))
        if let page = result.pages?.first(where: { $0.id == result.pageId }) { setLocation(page.url) }
    }
    func setLocation(_ value: String) { domain = URL(string: value)?.host ?? String(localized: "Your browser") }
    func control(_ action: String) async -> Bool {
        guard !busy, let client else { return false }
        controlRevision += 1
        busy = true; defer { busy = false }
        do {
            status = try await client.browserControl(action, controllerId: controllerId, clientMessageId: action == "resume" ? resumeId : nil)
            if action == "resume" { resumeId = UUID().uuidString }
            error = nil; return true
        } catch { self.error = error.localizedDescription; return false }
    }
    func input(_ command: JSONValue) async -> Bool {
        guard canControl, let client, let generation = status?.generation, let pageId else { return false }
        controlRevision += 1
        busy = true; defer { busy = false }
        do {
            try await client.browserInput(controllerId: controllerId, generation: generation, pageId: pageId, command: command)
            error = nil; return true
        } catch { self.error = error.localizedDescription; return false }
    }
    func detach() {
        operation = UUID(); viewer = nil
        guard let client else { return }
        let controller = controllerId
        Task { _ = try? await client.browserControl("detach", controllerId: controller) }
    }
}

struct BrowserCards: View {
    let cards: [BrowserCard]
    /// Set only on the live reply, as for reply links; older sign-in requests show a plain card.
    var onSignIn: ((String) -> Void)? = nil
    var body: some View { ForEach(cards) { BrowserCardView(card: $0, onSignIn: onSignIn) } }
}
private struct BrowserCardView: View {
    @Environment(AppModel.self) private var app
    let card: BrowserCard
    var onSignIn: ((String) -> Void)?
    @State private var showBrowser = false
    @State private var preview: UIImage?
    private var signIn: BrowserCard.SignIn? { onSignIn == nil ? nil : card.signIn }
    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                ImpoIcon(signIn == nil ? "globe" : "lock").font(.system(size: 21)).foregroundStyle(.white)
                    .frame(width: 42, height: 42).background(Color.blue, in: RoundedRectangle(cornerRadius: 12))
                VStack(alignment: .leading, spacing: 4) {
                    Text(signIn.map { String(localized: "Sign in to \($0.website)") } ?? String(localized: "Browser")).font(AppFont.h3)
                    Text(signIn == nil ? card.title : String(localized: "Saved to Saved logins. Impo types it into the website; the agent never sees your password."))
                        .font(AppFont.ui).foregroundStyle(InstantStyle.muted).lineLimit(signIn == nil ? 2 : nil)
                }
                Spacer(minLength: 0)
            }
            if let signIn, let onSignIn {
                BrowserSignInForm(website: signIn.website) { onSignIn(VaultSignIn.message(signIn.website)) }
            } else if let preview {
                Image(uiImage: preview).resizable().scaledToFill().frame(height: 184, alignment: .top)
                    .clipped().clipShape(RoundedRectangle(cornerRadius: 14)).accessibilityHidden(true)
            }
            Button { showBrowser = true } label: {
                Text(signIn == nil ? String(localized: "Open browser") : String(localized: "Sign in myself in the browser"))
                    .font(AppFont.body.weight(signIn == nil ? .semibold : .regular)).frame(maxWidth: .infinity, minHeight: signIn == nil ? 48 : 36)
                    .background(signIn == nil ? InstantStyle.paper : .clear, in: Capsule())
                    .contentShape(Capsule())
                    .foregroundStyle(signIn == nil ? InstantStyle.ink : InstantStyle.muted)
            }.buttonStyle(.plain).accessibilityIdentifier("browser.card.open")
        }.padding(16).background(InstantStyle.paperElevated, in: RoundedRectangle(cornerRadius: 22))
            .sheet(isPresented: $showBrowser) {
                PersonalBrowserView().id(app.listeningScope).swipeToDismiss()
                    .presentationDetents([.large]).presentationDragIndicator(.hidden).presentationCornerRadius(28)
            }
            .task(id: app.listeningScope) { if signIn == nil { await loadPreview() } }
            // The preview follows `browser` notices (contracts/sync.md).
            .syncs([SyncResource.browser]) { if signIn == nil { await loadPreview() } }
    }

    private func loadPreview() async {
        guard let client = app.listeningClient() else { return }
        if let result = try? await client.browserPreview(), let image = result.image,
           let data = Data(base64Encoded: image), !Task.isCancelled { preview = UIImage(data: data) }
    }
}

/// Saves the login to the Vault, then the card sends the follow-up (contracts/personal-browser.md#sign-in-requests).
/// The password lives only in this form's state and is cleared once saved.
private struct BrowserSignInForm: View {
    @Environment(AppModel.self) private var app
    let website: String
    let onSaved: () -> Void
    @State private var existing: VaultLogin?
    @State private var loaded = false
    @State private var username = ""
    @State private var password = ""
    @State private var showPassword = false
    @State private var saving = false
    @State private var error: String?
    @State private var newID = UUID().uuidString.lowercased()
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            TextField("Username, email or phone", text: $username)
                .textContentType(.username).textInputAutocapitalization(.never).autocorrectionDisabled()
                .padding(.horizontal, 14).frame(minHeight: 46).background(InstantStyle.paper, in: RoundedRectangle(cornerRadius: 12))
                .accessibilityIdentifier("browser.signIn.username")
            HStack(spacing: 8) {
                Group {
                    if showPassword { TextField("Password", text: $password) } else { SecureField("Password", text: $password) }
                }.textContentType(.password).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .submitLabel(.go).onSubmit { Task { await save() } }
                    .accessibilityIdentifier("browser.signIn.password")
                Button { showPassword.toggle() } label: {
                    ImpoIcon(showPassword ? "eye-off" : "eye").foregroundStyle(InstantStyle.muted).frame(width: 32, height: 32).contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityLabel(showPassword ? String(localized: "Hide password") : String(localized: "Show password"))
            }.padding(.leading, 14).padding(.trailing, 6).frame(minHeight: 46).background(InstantStyle.paper, in: RoundedRectangle(cornerRadius: 12))
            if let error { Text(error).font(AppFont.meta).foregroundStyle(.red).accessibilityIdentifier("browser.signIn.error") }
            Button { Task { await save() } } label: {
                Group { if saving { ProgressView() } else { Text("Save and sign in") } }
                    .font(AppFont.body.weight(.semibold)).foregroundStyle(.white).frame(maxWidth: .infinity, minHeight: 48)
                    .background(InstantStyle.ink, in: Capsule())
            }.buttonStyle(.plain).disabled(password.isEmpty || !loaded || saving).opacity(password.isEmpty || !loaded ? 0.5 : 1)
                .accessibilityIdentifier("browser.signIn.save")
        }
        .task(id: app.listeningScope) { await load() }
    }

    @MainActor private func load() async {
        guard let client = app.liveClient() else { error = String(localized: "Sign in to save logins."); return }
        do {
            existing = VaultSignIn.login(in: try await client.vault().logins.filter { app.groupPermissions.editsOwnItem($0.author) }, for: website)
            if let existing, username.isEmpty { username = existing.username }
            loaded = true
        } catch { if !Task.isCancelled { self.error = String(localized: "Couldn't read your saved logins. Try again later or sign in in the browser.") } }
    }

    @MainActor private func save() async {
        guard !password.isEmpty, loaded, !saving, let client = app.liveClient() else { return }
        saving = true; error = nil
        defer { saving = false }
        do {
            if let existing {
                _ = try await client.updateVaultLogin(existing.id, .init(name: existing.name, username: username, password: password, websites: existing.websites))
            } else {
                _ = try await client.createVaultLogin(id: newID, .init(name: website, username: username, password: password, websites: [website]))
            }
            password = ""
            onSaved()
        } catch {
            self.error = (error as? InstantAPIError).flatMap { $0.code == "invalid_vault_login" ? $0.message : nil }
                ?? String(localized: "Couldn't save. Check your connection and try again.")
        }
    }
}

struct PersonalBrowserView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    var onClose: (() -> Void)?
    @State private var browser = PersonalBrowserModel()
    @State private var showKeyboard = false
    @State private var secureInput = false
    @State private var text = ""
    @State private var address = ""
    @State private var showAddress = false
    @State private var resetConfirmation = false
    @State private var runId = UUID()
    @FocusState private var textFocused: Bool
    private let surface = InstantStyle.paper
    private var human: Bool { browser.humanControl }
    var body: some View {
        VStack(spacing: 0) {
            HStack(alignment: .center, spacing: 12) {
                Menu {
                    Button { showAddress = true } label: { ImpoLabel(String(localized: "Go to website"), icon: "globe") }
                        .disabled(!browser.canControl)
                    Button { Task { try? await browser.refreshViewer() } } label: { ImpoLabel(String(localized: "Refresh connection"), icon: "refresh-cw") }
                    ForEach(browser.viewer?.pages ?? []) { page in
                        Button(page.title.isEmpty ? String(localized: "Browser tab") : page.title) { Task { try? await browser.refreshViewer(page.id) } }
                    }
                    Button(role: .destructive) { resetConfirmation = true } label: { ImpoLabel(String(localized: "Clear browser data"), icon: "trash-2") }
                } label: {
                    ImpoIcon("ellipsis").foregroundStyle(InstantStyle.iconStrong).frame(width: 44, height: 44).instantGlass(cornerRadius: 22)
                }.accessibilityLabel("Browser options")
                VStack(spacing: 5) {
                    Text(human ? String(localized: "You're in control") : browser.status?.title ?? String(localized: "Your browser"))
                        .font(AppFont.navigationTitle).lineLimit(1)
                    Button { if human { showAddress = true } } label: {
                        Text(browser.statusLabel)
                            .font(AppFont.scaled(13)).foregroundStyle(InstantStyle.muted).lineLimit(1)
                    }.buttonStyle(.plain)
                }.frame(maxWidth: .infinity)
                Button {
                    if human, browser.status?.submissionId != nil {
                        Task { if await browser.control("resume") { showKeyboard = false; text = "" } }
                    } else { close() }
                } label: {
                    ImpoIcon(human ? "checkmark" : "xmark").font(AppFont.h3.weight(.semibold))
                        .foregroundStyle(InstantStyle.iconStrong).frame(width: 44, height: 44).instantGlass(cornerRadius: 22)
                }.disabled(browser.busy).accessibilityLabel(human ? String(localized: "Done using browser") : String(localized: "Close browser"))
                    .accessibilityIdentifier("browser.done")
            }.padding(.horizontal, 16).padding(.top, 18).padding(.bottom, 18)

            ZStack {
                if let viewer = browser.viewer, let url = URL(string: viewer.url) {
                    BrowserLiveView(url: url, touchMode: browser.touchMode, location: browser.setLocation,
                                    disconnected: { browser.error = String(localized: "Connection lost. Refresh the connection to continue.") })
                        .allowsHitTesting(human && !browser.busy)
                        .accessibilityIdentifier("browser.viewer")
                } else {
                    VStack(spacing: 16) {
                        if browser.error == nil { ProgressView().tint(InstantStyle.ink); Text("Opening your browser…").foregroundStyle(InstantStyle.muted) }
                        else { ImpoIcon("globe").font(.system(size: 44)).foregroundStyle(InstantStyle.tertiary) }
                    }.frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }.background(InstantStyle.paperElevated).clipShape(RoundedRectangle(cornerRadius: 20)).padding(.horizontal, 8)

            TimelineView(.periodic(from: .now, by: 5)) { context in
                if browser.error == nil, let ending = browser.endingSoon(at: context.date) {
                    StatusLine(text: ending, tone: .attention).frame(maxWidth: .infinity, alignment: .leading).padding(12)
                        .accessibilityIdentifier("browser.ending")
                }
            }
            if let error = browser.error {
                HStack(alignment: .top) {
                    Text(error).font(AppFont.bodySmall).frame(maxWidth: .infinity, alignment: .leading)
                    Button("Retry") { runId = UUID() }.font(AppFont.bodySmall.weight(.bold))
                }.padding(12).foregroundStyle(InstantStyle.ink).accessibilityIdentifier("browser.error")
            }
            if showKeyboard && human { keyboard }
            HStack(spacing: 12) {
                if browser.status?.submissionId != nil {
                    Button { Task { _ = await browser.control("stop") } } label: {
                        ImpoLabel(String(localized: "Stop current action"), icon: "square").font(AppFont.body.weight(.medium))
                            .frame(minHeight: 50).padding(.horizontal, 20).background(InstantStyle.secondary, in: Capsule())
                    }.accessibilityIdentifier("browser.stop")
                } else {
                    Button { Task { _ = await browser.input(.object(["type": .string("back")])) } } label: {
                        ImpoIcon("chevron.left").frame(width: 50, height: 50).background(InstantStyle.secondary, in: Capsule())
                    }.disabled(!browser.canControl).accessibilityLabel("Back")
                }
                Spacer(minLength: 0)
                if human {
                    HStack(spacing: 0) {
                        Button { showKeyboard.toggle(); textFocused = showKeyboard } label: {
                            ImpoIcon("keyboard").frame(width: 62, height: 50)
                                .foregroundStyle(showKeyboard ? InstantStyle.link : InstantStyle.ink)
                        }.accessibilityLabel("Keyboard").accessibilityIdentifier("browser.keyboard")
                        Rectangle().fill(InstantStyle.border).frame(width: 1, height: 22)
                        Button { browser.touchMode.toggle() } label: {
                            ImpoIcon(browser.touchMode ? "hand" : "mouse-pointer-2").frame(width: 62, height: 50)
                        }.accessibilityLabel(browser.touchMode ? String(localized: "Touch mode") : String(localized: "Pointer mode"))
                    }.background(InstantStyle.secondary, in: Capsule())
                } else {
                    Button { Task { _ = await browser.control("take") } } label: {
                        Text("Take control")
                            .font(AppFont.body.weight(.semibold)).frame(minHeight: 50).padding(.horizontal, 24)
                            .foregroundStyle(InstantStyle.onForest).background(InstantStyle.forest, in: Capsule())
                    }.disabled(browser.busy || browser.status?.status != "ready")
                        .accessibilityIdentifier("browser.take")
                }
            }.padding(16)
        }.foregroundStyle(InstantStyle.ink).background(surface.ignoresSafeArea())
            .task(id: "\(app.listeningScope ?? "none")-\(runId)-\(scenePhase == .active)") {
                guard scenePhase == .active, let client = app.listeningClient() else { return }
                await browser.run(client)
            }
            .syncs([SyncResource.browser]) { browser.changes.fire() }
            .onDisappear { text = ""; browser.detach() }
            .onChange(of: scenePhase) { _, phase in if phase != .active { text = ""; showKeyboard = false; browser.detach() } }
            .onChange(of: human) { _, value in if !value { showKeyboard = false; text = "" } }
            .alert("Go to website", isPresented: $showAddress) {
                TextField("https://example.com", text: $address).textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
                Button("Go") { Task {
                    let url = address.contains("://") ? address : "https://" + address
                    _ = await browser.input(.object(["type": .string("navigate"), "url": .string(url)]))
                } }
                Button("Cancel", role: .cancel) {}
            }
            .confirmationDialog("Clear saved cookies and website logins?", isPresented: $resetConfirmation, titleVisibility: .visible) {
                Button("Clear browser data", role: .destructive) { Task { if await browser.control("reset") { close() } } }
            }
    }
    private func close() {
        if let onClose { onClose() } else { dismiss() }
    }

    private var keyboard: some View {
        VStack(spacing: 10) {
            HStack {
                Group {
                    if secureInput { SecureField("Type in the selected field", text: $text) }
                    else { TextField("Type in the selected field", text: $text) }
                }.textInputAutocapitalization(.never).autocorrectionDisabled().focused($textFocused)
                    .accessibilityIdentifier("browser.text").padding(12).background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: 12))
                Button { Task {
                    if await browser.input(.object(["type": .string("text"), "text": .string(text)])) { text = "" }
                } } label: { ImpoIcon("arrow.up").frame(width: 46, height: 46)
                    .foregroundStyle(InstantStyle.onForest).background(InstantStyle.forest, in: Circle()) }
                    .disabled(text.isEmpty || !browser.canControl).accessibilityLabel("Send text").accessibilityIdentifier("browser.sendText")
            }
            HStack {
                Button { secureInput.toggle() } label: { ImpoIcon(secureInput ? "lock" : "lock-open").frame(width: 44, height: 44) }
                    .accessibilityLabel(secureInput ? String(localized: "Password input on") : String(localized: "Password input off"))
                Spacer()
                ForEach(BrowserKey.allCases, id: \.self) { key in
                    Button(key.title) { Task { _ = await browser.input(.object(["type": .string("key"), "key": .string(key.rawValue)])) } }
                        .font(AppFont.bodySmall.weight(.medium)).frame(minWidth: 50, minHeight: 44)
                }
            }.disabled(!browser.canControl)
        }.padding(.horizontal, 16).padding(.top, 12)
    }
}

private struct BrowserLiveView: UIViewRepresentable {
    let url: URL
    let touchMode: Bool
    let location: (String) -> Void
    let disconnected: () -> Void
    func makeCoordinator() -> Coordinator { Coordinator(location: location, disconnected: disconnected) }
    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration(); config.websiteDataStore = .nonPersistent()
        config.userContentController.add(context.coordinator, name: "impoBrowser")
        config.userContentController.addUserScript(WKUserScript(source: Self.bridge, injectionTime: .atDocumentStart, forMainFrameOnly: false))
        let view = WKWebView(frame: .zero, configuration: config)
        view.isOpaque = false; view.backgroundColor = .clear; view.scrollView.isScrollEnabled = false; view.scrollView.bounces = false
        view.navigationDelegate = context.coordinator; view.load(URLRequest(url: url)); context.coordinator.loaded = url
        return view
    }
    func updateUIView(_ view: WKWebView, context: Context) {
        if context.coordinator.loaded != url { context.coordinator.loaded = url; view.load(URLRequest(url: url)) }
        view.evaluateJavaScript("window.impoTouchMode = \(touchMode ? "true" : "false");", completionHandler: nil)
    }
    static func dismantleUIView(_ view: WKWebView, coordinator: Coordinator) {
        view.stopLoading(); view.configuration.userContentController.removeScriptMessageHandler(forName: "impoBrowser")
        view.loadHTMLString("", baseURL: nil)
    }
    final class Coordinator: NSObject, WKNavigationDelegate, WKScriptMessageHandler {
        var loaded: URL?
        let location: (String) -> Void
        let disconnected: () -> Void
        init(location: @escaping (String) -> Void, disconnected: @escaping () -> Void) { self.location = location; self.disconnected = disconnected }
        func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
            guard message.frameInfo.securityOrigin.protocol == "https", message.frameInfo.securityOrigin.host == "www.browserbase.com",
                  let body = message.body as? [String: String] else { return }
            if let url = body["url"] { location(url) }
            if body["state"] == "disconnected" { disconnected() }
        }
        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction, decisionHandler: @escaping @MainActor (WKNavigationActionPolicy) -> Void) {
            let host = action.request.url?.host ?? ""
            decisionHandler(action.request.url?.scheme == "https" && (host == "browserbase.com" || host.hasSuffix(".browserbase.com")) ? .allow : .cancel)
        }
        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: any Error) { disconnected() }
    }
    // Compatibility shim for the tested Browserbase canvas viewer. Native input stays on the Impo API.
    static let bridge = """
    if (location.protocol === 'https:' && location.hostname === 'www.browserbase.com') {
      window.impoTouchMode = true;
      let canvas = null, lastURL = '', start = null, previous = null, moved = false;
      const roots = root => [root, ...[...root.querySelectorAll('*')].flatMap(node => node.shadowRoot ? roots(node.shadowRoot) : [])];
      setInterval(() => {
        for (const root of roots(document)) {
          if (!root.querySelector('[data-impo-style]')) {
            const style = document.createElement('style'); style.dataset.impoStyle = 'true';
            style.textContent = '.screencast-navigation{display:none!important}.screencast-viewport{border-radius:0!important}';
            (root.head || root).appendChild(style);
          }
          const name = 'Use mouse';
          const button = [...root.querySelectorAll('button')].find(b => b.title === name || b.getAttribute('aria-label') === name);
          if (button && !button.disabled) button.click();
          const address = root.querySelector('input[aria-label="Address bar"],input[title="Address bar"]');
          if (address && address.value !== lastURL) { lastURL = address.value; webkit.messageHandlers.impoBrowser.postMessage({url:lastURL}); }
        }
      }, 700);
      for (const touch of ['touchstart','touchmove','touchend','touchcancel']) {
        document.addEventListener(touch, event => {
          if (touch === 'touchstart') {
            canvas = event.composedPath().find(node => node.tagName === 'CANVAS');
            start = event.changedTouches[0]; previous = start; moved = false;
          }
          const point = event.changedTouches[0]; if (!canvas || !point) return;
          event.preventDefault();
          const mouse = type => canvas.dispatchEvent(new MouseEvent(type, {bubbles:true,composed:true,cancelable:true,
            clientX:point.clientX,clientY:point.clientY,button:0,detail:1,buttons:type === 'mouseup' ? 0 : 1}));
          if (!window.impoTouchMode) {
            mouse(touch === 'touchstart' ? 'mousedown' : touch === 'touchmove' ? 'mousemove' : 'mouseup');
          } else if (touch === 'touchmove' && start && previous) {
            if (Math.hypot(point.clientX-start.clientX,point.clientY-start.clientY) > 6) moved = true;
            if (moved) canvas.dispatchEvent(new WheelEvent('wheel', {bubbles:true,cancelable:true,
              clientX:point.clientX,clientY:point.clientY,deltaX:previous.clientX-point.clientX,deltaY:previous.clientY-point.clientY}));
            previous = point;
          } else if (touch === 'touchend' && !moved) { mouse('mousedown'); mouse('mouseup'); }
          if (touch === 'touchend' || touch === 'touchcancel') { canvas = null; start = null; previous = null; }
        }, {capture:true,passive:false});
      }
      window.addEventListener('message', event => {
        if (event.data === 'browserbase-disconnected') webkit.messageHandlers.impoBrowser.postMessage({state:'disconnected'});
      });
    }
    """
}
