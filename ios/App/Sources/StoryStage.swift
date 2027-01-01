#if IMPO_STORY_PREVIEW
import SwiftUI
import WebKit

struct StoryStage: UIViewRepresentable {
    let game: StorySession
    let frame: StoryFrame
    @Binding var unavailable: Bool

    func makeCoordinator() -> Coordinator { Coordinator(game: game, unavailable: $unavailable) }

    func makeUIView(context: Context) -> WKWebView {
        let bridge = context.coordinator
        let settings = WKWebViewConfiguration()
        settings.websiteDataStore = .nonPersistent()
        settings.userContentController.add(bridge, name: "story")
        let view = WKWebView(frame: .zero, configuration: settings)
        view.overrideUserInterfaceStyle = .dark
        view.navigationDelegate = bridge
        view.isOpaque = false
        view.backgroundColor = .clear
        view.allowsLinkPreview = false
        view.scrollView.contentInsetAdjustmentBehavior = .never
        view.scrollView.isScrollEnabled = false
        view.scrollView.bounces = false
        bridge.view = view
        game.voice.changed = { [weak bridge] playback in bridge?.audio(playback) }
        bridge.load()
        return view
    }

    func updateUIView(_ view: WKWebView, context: Context) {
        context.coordinator.update(frame)
    }

    static func dismantleUIView(_ view: WKWebView, coordinator: Coordinator) {
        view.configuration.userContentController.removeScriptMessageHandler(forName: "story")
        view.navigationDelegate = nil
        view.stopLoading()
        coordinator.cancelImages()
        coordinator.cancelCovers()
        coordinator.game.voice.changed = nil
        coordinator.game.voice.stop()
    }

    @MainActor
    final class Coordinator: NSObject, WKScriptMessageHandler, WKNavigationDelegate {
        weak var view: WKWebView?
        let game: StorySession
        let unavailable: Binding<Bool>
        private let page = Bundle.main.url(forResource: "index", withExtension: "html", subdirectory: "StoryStage")
        private var frame: String?
        private var ready = false
        private var recoveries = 0
        private var roomId: String?
        private var images: [String: Task<Void, Never>] = [:]
        private var covers: [String: Task<Void, Never>] = [:]

        init(game: StorySession, unavailable: Binding<Bool>) {
            self.game = game
            self.unavailable = unavailable
        }

        func load() {
            ready = false
            cancelImages()
            cancelCovers()
            guard let page else { fail(); return }
            view?.loadFileURL(page, allowingReadAccessTo: page.deletingLastPathComponent())
        }

        private func fail() {
            Task { @MainActor [weak self] in self?.unavailable.wrappedValue = true }
        }

        func update(_ state: StoryFrame) {
            if roomId != state.room?.id {
                cancelImages()
                roomId = state.room?.id
            }
            var snapshot = state
            if snapshot.room != nil { snapshot.books = [] }
            guard let data = try? JSONEncoder().encode(snapshot) else { fail(); return }
            let payload = String(decoding: data, as: UTF8.self)
            guard payload != frame else { return }
            frame = payload
            render()
        }

        func cancelImages() {
            for task in images.values { task.cancel() }
            images.removeAll()
        }

        func cancelCovers() {
            for task in covers.values { task.cancel() }
            covers.removeAll()
        }

        private func loadCover(_ intent: StoryIntent) {
            guard let key = intent.id, key.utf8.count == 64, covers[key] == nil, covers.count < 3 else { return }
            covers[key] = Task { [weak self, game] in
                let data = await game.cover(key)
                guard !Task.isCancelled, let self else { return }
                covers[key] = nil
                guard ready, game.valid else { return }
                view?.callAsyncJavaScript("window.ImpoStage.cover(key, data)",
                                          arguments: ["key": key, "data": data ?? ""],
                                          in: nil, in: .page, completionHandler: nil)
            }
        }

        private func loadImage(_ intent: StoryIntent) {
            guard let roomId, intent.id == roomId, let id = intent.illustrationId, images[id] == nil else { return }
            images[id] = Task { [weak self, game] in
                let data = await game.illustration(in: roomId, id: id)
                guard !Task.isCancelled, let self else { return }
                images[id] = nil
                guard ready, game.valid, game.state.room?.id == roomId else { return }
                view?.callAsyncJavaScript("window.ImpoStage.image(room, id, data)",
                                          arguments: ["room": roomId, "id": id, "data": data ?? ""],
                                          in: nil, in: .page, completionHandler: nil)
            }
        }

        private func render() {
            guard ready, let frame else { return }
            view?.callAsyncJavaScript("window.ImpoStage.frame(JSON.parse(payload))",
                                      arguments: ["payload": frame], in: nil, in: .page) { [weak self] result in
                if case .failure = result, self?.ready == true { self?.fail() }
            }
        }

        func audio(_ playback: StoryPlayback) {
            guard ready, let data = try? JSONEncoder().encode(playback) else { return }
            view?.callAsyncJavaScript("window.ImpoStage.sound(JSON.parse(payload))",
                                      arguments: ["payload": String(decoding: data, as: UTF8.self)],
                                      in: nil, in: .page, completionHandler: nil)
        }

        func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
            guard ready, message.name == "story", message.webView === view, message.frameInfo.isMainFrame,
                  let page, view?.url?.standardizedFileURL == page.standardizedFileURL,
                  let body = message.body as? String, body.utf8.count <= 512 * 1024,
                  let intent = try? JSONDecoder().decode(StoryIntent.self, from: Data(body.utf8)) else { return }
            if intent.action == "image" { loadImage(intent) }
            else if intent.action == "cover" { loadCover(intent) }
            else { Task { await game.receive(intent) } }
        }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                     decisionHandler: @escaping @MainActor @Sendable (WKNavigationActionPolicy) -> Void) {
            guard navigationAction.targetFrame?.isMainFrame == true, let page,
                  navigationAction.request.url?.standardizedFileURL == page.standardizedFileURL else {
                decisionHandler(.cancel)
                return
            }
            decisionHandler(.allow)
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            ready = true
            render()
        }

        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { fail() }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { fail() }

        func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
            game.voice.stop()
            guard recoveries < 2 else { fail(); return }
            recoveries += 1
            load()
        }
    }
}
#endif
