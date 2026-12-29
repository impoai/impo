import SwiftUI
import WebKit
import InstantClient

struct ReplyMapCard: View {
    @Environment(AppModel.self) private var model
    @Environment(\.colorScheme) private var scheme
    let places: [String]
    let messageID: String?
    @State private var image: UIImage?
    @State private var unavailable = false
    @State private var loaded: Preview?
    @State private var expanded: Selection?

    private struct Selection: Identifiable { let id: Int }
    private struct Preview: Hashable {
        let id: String?
        let places: [String]
        let dark: Bool
    }

    var body: some View {
        let title = Self.caption(places)
        let dark = scheme == .dark
        let request = Preview(id: messageID, places: places, dark: dark)
        VStack(alignment: .leading, spacing: 0) {
            VStack(alignment: .leading, spacing: AppSpace.s1) {
                Text(verbatim: title).font(AppFont.rowTitle).fontWeight(.semibold)
                    .foregroundStyle(InstantStyle.ink).lineLimit(2)
                Text("\(places.count) places").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
            .padding(.horizontal, AppSpace.s4)
            .padding(.vertical, AppSpace.s3)
            if let image {
                Button { expanded = Selection(id: -1) } label: {
                    Image(uiImage: image).resizable().scaledToFit()
                        .overlay(alignment: .topTrailing) {
                            ImpoIcon("maximize-2", size: 17)
                                .foregroundStyle(InstantStyle.ink)
                                .frame(width: 36, height: 36)
                                .background(.regularMaterial, in: Circle())
                                .shadow(color: .black.opacity(0.16), radius: 4, y: 1)
                                .padding(AppSpace.s2)
                        }
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Expand map").accessibilityIdentifier("reply.map.expand")
            } else if unavailable {
                Text("Map preview unavailable.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    .padding(.horizontal, AppSpace.s4)
            } else if messageID != nil {
                Rectangle().fill(InstantStyle.accentMuted).aspectRatio(400 / 304, contentMode: .fit)
                    .overlay { ProgressView() }
            }
            ScrollView(.horizontal) {
                HStack(spacing: AppSpace.s2) {
                    ForEach(places.indices, id: \.self) { index in
                        placeCard(index)
                            .containerRelativeFrame(.horizontal) { width, _ in
                                places.count == 1 ? width : min(340, width * 0.89)
                            }
                    }
                }
                .scrollTargetLayout()
            }
            .scrollIndicators(.hidden)
            .scrollTargetBehavior(.viewAligned)
            .contentMargins(.horizontal, AppSpace.s3, for: .scrollContent)
            .padding(.vertical, AppSpace.s3)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(InstantStyle.secondary)
        .clipShape(RoundedRectangle(cornerRadius: AppRadii.xl))
        .overlay { RoundedRectangle(cornerRadius: AppRadii.xl).strokeBorder(InstantStyle.border, lineWidth: 0.5).allowsHitTesting(false) }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reply.map")
        .task(id: request) {
            guard loaded != request else { return }
            loaded = nil
            image = nil
            unavailable = false
            guard let messageID else { return }
            let scope = model.listeningScope
            let data = try? await model.listeningClient()?.replyMap(messageID: messageID, places: places, dark: dark)
            guard !Task.isCancelled, scope == model.listeningScope else { return }
            loaded = request
            image = data.flatMap { UIImage(data: $0) }
            unavailable = image == nil
        }
        .fullScreenCover(item: $expanded) { selection in
            PlaceMapScreen(places: places, title: title, index: selection.id, dark: dark)
        }
    }

    private func placeCard(_ index: Int) -> some View {
        let place = places[index]
        let parts = Self.parts(place)
        return HStack(spacing: AppSpace.s2) {
            Button {
                if image != nil { expanded = Selection(id: index) }
                else if let url = Self.searchURL(place) { UIApplication.shared.open(url) }
            } label: {
                HStack(spacing: AppSpace.s3) {
                    Text(verbatim: String(index + 1)).font(AppFont.rowTitle).fontWeight(.semibold)
                        .foregroundStyle(InstantStyle.onForest).frame(width: 34, height: 34)
                        .background(InstantStyle.forest, in: Circle())
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        Text(verbatim: parts.first ?? place).font(AppFont.bodySmall).fontWeight(.semibold)
                            .foregroundStyle(InstantStyle.ink).lineLimit(2)
                        if parts.count > 1 {
                            Text(verbatim: parts.dropFirst().joined(separator: ", ")).font(AppFont.meta)
                                .foregroundStyle(InstantStyle.muted).lineLimit(2)
                        }
                    }
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .frame(minHeight: 52)
                .contentShape(Rectangle())
            }
            .accessibilityLabel(Text(verbatim: "\(index + 1). \(place)"))
            .accessibilityHint(image == nil ? Text("Open in Google Maps") : Text("Show on map"))
            if let url = Self.searchURL(place) {
                Link(destination: url) {
                    ImpoIcon("arrow-up-right", size: 18).foregroundStyle(InstantStyle.link)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .accessibilityLabel("Open in Google Maps")
                .accessibilityValue(Text(verbatim: place))
            }
        }
        .buttonStyle(.plain)
        .padding(.leading, AppSpace.s3).padding(.trailing, AppSpace.s1)
        .padding(.vertical, AppSpace.s2)
        .background(InstantStyle.card, in: RoundedRectangle(cornerRadius: AppRadii.lg))
    }

    private static func parts(_ label: String) -> [String] {
        label.split { $0 == "," || $0 == "，" }.map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
    }

    static func caption(_ places: [String]) -> String {
        let areas = places.map { parts($0).dropFirst().joined(separator: ", ") }
        if let first = areas.first, !first.isEmpty, areas.allSatisfy({ $0 == first }) { return first }
        return places.count == 1 ? places[0] : String(localized: "Google Maps")
    }

    static func searchURL(_ place: String) -> URL? {
        let allowed = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
        guard let query = place.addingPercentEncoding(withAllowedCharacters: allowed) else { return nil }
        return URL(string: "https://www.google.com/maps/search/?api=1&query=\(query)")
    }
}

private struct PlaceMapScreen: View {
    @Environment(\.dismiss) private var dismiss
    let places: [String]
    let title: String
    let index: Int
    let dark: Bool
    @State private var state = LoadState.loading
    enum LoadState { case loading, ready, failed }

    var body: some View {
        VStack(spacing: 0) {
            BackHeader(title: title, onBack: { dismiss() }) { EmptyView() }
            if state == .failed {
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                        Text("Couldn’t load the interactive map.").font(AppFont.body)
                        ForEach(places.indices, id: \.self) { i in
                            if let url = ReplyMapCard.searchURL(places[i]) {
                                Link(destination: url) {
                                    HStack {
                                        Text(verbatim: "\(i + 1). \(places[i])").multilineTextAlignment(.leading)
                                        Spacer()
                                        ImpoIcon("arrow-up-right", size: 18)
                                    }.frame(minHeight: 44)
                                }.foregroundStyle(InstantStyle.link)
                            }
                        }
                    }.padding(AppLayout.pageInset)
                }
            } else {
                PlaceMapWebView(places: places, index: index, dark: dark, state: $state)
                    .overlay { if state == .loading { ProgressView() } }
                    .task {
                        try? await Task.sleep(for: .seconds(18))
                        if !Task.isCancelled && state == .loading { state = .failed }
                    }
            }
        }
        .background(InstantStyle.paper)
        .accessibilityIdentifier("reply.map.detail")
    }
}

private struct PlaceMapWebView: UIViewRepresentable {
    static let viewer = URL(string: "https://impo-place-map.pages.dev/")!
    let places: [String]
    let index: Int
    let dark: Bool
    @Binding var state: PlaceMapScreen.LoadState

    func makeCoordinator() -> Coordinator { Coordinator(self) }
    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.preferences.javaScriptCanOpenWindowsAutomatically = false
        let web = WKWebView(frame: .zero, configuration: configuration)
        web.isOpaque = false
        web.scrollView.contentInsetAdjustmentBehavior = .never
        web.scrollView.bounces = false
        web.navigationDelegate = context.coordinator
        web.load(URLRequest(url: Self.viewer, timeoutInterval: 15))
        return web
    }

    func updateUIView(_ webView: WKWebView, context: Context) {}
    static func dismantleUIView(_ webView: WKWebView, coordinator: Coordinator) {
        webView.navigationDelegate = nil
        webView.stopLoading()
    }

    @MainActor final class Coordinator: NSObject, WKNavigationDelegate {
        let page: PlaceMapWebView
        init(_ page: PlaceMapWebView) { self.page = page }

        func webView(_ web: WKWebView, decidePolicyFor action: WKNavigationAction, decisionHandler: @escaping @MainActor (WKNavigationActionPolicy) -> Void) {
            let url = action.request.url
            if action.targetFrame?.isMainFrame == false || (url == PlaceMapWebView.viewer && action.targetFrame != nil) {
                decisionHandler(.allow)
                return
            }
            decisionHandler(.cancel)
            if let url, url.scheme == "https", let host = url.host, host == "google.com" || host.hasSuffix(".google.com"),
               action.navigationType == .linkActivated || action.targetFrame == nil {
                UIApplication.shared.open(url)
            }
        }

        func webView(_ web: WKWebView, didFinish navigation: WKNavigation!) {
            let launch: [String: Any] = ["type": "impo.place-map.v1", "places": page.places, "index": page.index,
                                         "language": InterfaceLanguage.current, "appearance": page.dark ? "dark" : "light"]
            guard web.url == PlaceMapWebView.viewer, let data = try? JSONSerialization.data(withJSONObject: launch),
                  let json = String(data: data, encoding: .utf8) else { page.state = .failed; return }
            let script = "document.documentElement.dataset.placeMap === 'impo.place-map.v1' && (window.postMessage(\(json), '\(PlaceMapWebView.viewer.absoluteString)'), true)"
            start(web, script: script)
        }

        private func start(_ web: WKWebView, script: String) {
            guard page.state == .loading, web.url == PlaceMapWebView.viewer else { return }
            web.evaluateJavaScript(script) { [weak self, weak web] value, error in
                guard let self, let web, self.page.state == .loading else { return }
                if error != nil { self.page.state = .failed }
                else if value as? Bool == true { self.page.state = .ready }
                else {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) { [weak self, weak web] in
                        if let web { self?.start(web, script: script) }
                    }
                }
            }
        }
        func webView(_ web: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { page.state = .failed }
        func webView(_ web: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { page.state = .failed }
        func webViewWebContentProcessDidTerminate(_ web: WKWebView) { page.state = .failed }
    }
}
