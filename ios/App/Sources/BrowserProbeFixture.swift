#if DEBUG
import SwiftUI
import WebKit

/// Opt-in native transport acceptance against the loopback-only synthetic probe.
struct BrowserProbeFixture: View {
    @State private var text = ""
    @State private var showKeyboard = false
    @State private var notice = ""
    var body: some View {
        VStack(spacing: 0) {
            ProbeWebView().accessibilityIdentifier("browser.probe.viewer")
            if showKeyboard {
                HStack {
                    TextField("Text for remote browser", text: $text)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                        .accessibilityIdentifier("browser.probe.text")
                    Button("Send") { Task { await sendText() } }.accessibilityIdentifier("browser.probe.send")
                }.padding(AppSpace.s3)
            }
            Button("Use native keyboard") { showKeyboard.toggle() }
                .frame(minHeight: 44).accessibilityIdentifier("browser.probe.keyboard")
            if !notice.isEmpty { Text(notice).accessibilityIdentifier("browser.probe.notice") }
        }
    }
    private func sendText() async {
        var request = URLRequest(url: URL(string: "http://127.0.0.1:3977/native-type")!)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try? JSONEncoder().encode(["text": text])
        do {
            let (_, response) = try await URLSession.shared.data(for: request)
            notice = (response as? HTTPURLResponse)?.statusCode == 200 ? "Text sent" : "Input failed"
            text = ""
        } catch { notice = "Input failed" }
    }
}
private struct ProbeWebView: UIViewRepresentable {
    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.userContentController.addUserScript(WKUserScript(source: """
        if (location.hostname === 'www.browserbase.com') {
          let canvas = null;
          for (const [touch, mouse] of [['touchstart','mousedown'],['touchmove','mousemove'],['touchend','mouseup'],['touchcancel','mouseup']]) {
            document.addEventListener(touch, event => {
              if (touch === 'touchstart') canvas = event.composedPath().find(node => node.tagName === 'CANVAS');
              const point = event.changedTouches[0];
              if (!canvas || !point) return;
              event.preventDefault();
              canvas.dispatchEvent(new MouseEvent(mouse, {bubbles:true,composed:true,cancelable:true,
                clientX:point.clientX,clientY:point.clientY,button:0,detail:1,buttons:mouse === 'mouseup' ? 0 : 1}));
              if (mouse === 'mouseup') canvas = null;
            }, {capture:true,passive:false});
          }
        }
        """, injectionTime: .atDocumentStart, forMainFrameOnly: false))
        let view = WKWebView(frame: .zero, configuration: configuration)
        view.scrollView.isScrollEnabled = false
        view.scrollView.bounces = false
        view.load(URLRequest(url: URL(string: "http://127.0.0.1:3977")!))
        return view
    }
    func updateUIView(_ view: WKWebView, context: Context) {}
}
#endif
