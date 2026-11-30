import XCTest
import UIKit
import WebKit
import InstantClient
import AGenUI
@testable import Instant

@MainActor final class GeneratedUIRenderingTests: XCTestCase {
    private func descendants(_ view: UIView) -> [UIView] { [view] + view.subviews.flatMap(descendants) }
    private func eventually(_ condition: () -> Bool) async throws {
        for _ in 0..<100 { if condition() { return }; try await Task.sleep(for: .milliseconds(100)) }
        XCTFail("Generated UI did not become ready")
    }
    func testNativeFormRendersAndButtonReturnsBoundData() async throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "generated-ui-v1", withExtension: "json"))
        let value = try JSONDecoder().decode(JSONValue.self, from: Data(contentsOf: url))
        let host = GeneratedSurfaceView(card: try XCTUnwrap(GeneratedUI(value)))
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        window.overrideUserInterfaceStyle = .light
        AGenUISDK.setDayNightMode("light")
        let controller = UIViewController(); controller.view.backgroundColor = .systemBackground
        window.rootViewController = controller; window.windowLevel = .alert + 1; window.makeKeyAndVisible()
        host.frame = CGRect(x: 20, y: 60, width: 350, height: 520); controller.view.addSubview(host)
        defer { host.dispose(); window.isHidden = true }
        var sent: String?
        host.send = { sent = $0 }
        host.layoutIfNeeded()
        try await eventually { self.descendants(host).contains { ($0 as? Component)?.componentType == "Button" } }
        let button = try XCTUnwrap(descendants(host).compactMap { $0 as? Component }.first { $0.componentType == "Button" })
        XCTAssertGreaterThanOrEqual(button.frame.height, 44)
        let label = try XCTUnwrap(descendants(button).compactMap { $0 as? Component }.first { $0.componentId == "label" })
        XCTAssertGreaterThan(label.bounds.height, 10)
        XCTAssertGreaterThan(label.bounds.width, 100)
        let embeddedWeb = try XCTUnwrap(descendants(host).compactMap { $0 as? WKWebView }.first)
        XCTAssertGreaterThan(embeddedWeb.bounds.width, 100)
        XCTAssertGreaterThan(embeddedWeb.bounds.height, 100)
        XCTAssertNotNil(descendants(host).compactMap { $0 as? WKWebView }.first, "The SDK must instantiate the custom HTML component")
        let field = try XCTUnwrap(descendants(host).compactMap { $0 as? UITextField }.first)
        field.text = "Paris"; field.sendActions(for: .editingChanged)
        button.handleTap()
        try await eventually { sent != nil }
        XCTAssertTrue(try XCTUnwrap(sent).contains("Paris"))
        XCTAssertTrue(try XCTUnwrap(sent).contains("Plan this trip"))
        sent = nil; host.pageActive = false
        let htmlComponent = try XCTUnwrap(descendants(host).compactMap { $0 as? ImpoHTMLComponent }.first)
        XCTAssertFalse(htmlComponent.pageActive, "The retained page activity must reach SDK-created HTML components")
        button.handleTap()
        try await Task.sleep(for: .milliseconds(100))
        XCTAssertNil(sent, "A retained inactive surface cannot dispatch page actions")
        host.pageActive = true
        XCTAssertTrue(htmlComponent.pageActive)
        button.handleTap()
        try await eventually { sent != nil }
        sent = nil; host.removeFromSuperview()
        button.handleTap()
        try await Task.sleep(for: .milliseconds(100))
        XCTAssertNil(sent, "A detached surface cannot dispatch page actions")
        controller.view.addSubview(host)
        if let web = descendants(host).compactMap({ $0 as? WKWebView }).first { try await eventually { !web.isLoading } }
        // Let SDK entrance animations and the WebKit compositor settle before the visual artifact.
        try await Task.sleep(for: .milliseconds(800))
        let renderer = UIGraphicsImageRenderer(bounds: window.bounds)
        let screenshot = renderer.image { _ in window.drawHierarchy(in: window.bounds, afterScreenUpdates: true) }
        let attachment = XCTAttachment(image: screenshot); attachment.name = "Generated UI native form"; attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testHTMLRunsInsideOpaqueSandboxWithoutNetworkOrStorage() async throws {
        let html = """
        <button id="score" onclick="this.textContent=Number(this.textContent)+1">0</button>
        <script>let storageBlocked=false,networkBlocked=false;
        try{localStorage.setItem('probe','1')}catch(e){storageBlocked=true}
        fetch('https://impo.invalid/probe').catch(()=>networkBlocked=true);
        setInterval(()=>parent.postMessage({storageBlocked,networkBlocked,scriptRan:true},'*'),100);</script>
        """
        let component = ImpoHTMLComponent(componentId: "game", properties: ["html": html])
        component.frame = CGRect(x: 0, y: 0, width: 350, height: 300); component.createView()
        let window = try show(component)
        defer { component.dispose(); window.isHidden = true }
        let web = try XCTUnwrap(descendants(component).compactMap { $0 as? WKWebView }.first)
        XCTAssertFalse(web.configuration.websiteDataStore.isPersistent)
        try await eventually { !web.isLoading }
        // Test-only result observer. Production has only a scoped visibility relay, no native bridge.
        _ = try await web.evaluateJavaScript("window.addEventListener('message', e => window.probe=e.data)")
        var result: [String: Any]?
        for _ in 0..<60 {
            result = try? await web.evaluateJavaScript("window.probe || null") as? [String: Any]
            if result?["networkBlocked"] as? Bool == true { break }
            try await Task.sleep(for: .milliseconds(100))
        }
        XCTAssertEqual(result?["scriptRan"] as? Bool, true)
        XCTAssertEqual(result?["storageBlocked"] as? Bool, true)
        XCTAssertEqual(result?["networkBlocked"] as? Bool, true)
        web.stopLoading()
    }

    func testHTMLRecoversAfterProcessExitWithoutReopeningTheApp() async throws {
        let component = ImpoHTMLComponent(componentId: "recovery", properties: ["html": "<p>Recovered chart</p>"])
        component.frame = CGRect(x: 0, y: 0, width: 350, height: 300)
        component.createView()
        let window = try show(component)
        defer { component.dispose(); window.isHidden = true }
        let web = try XCTUnwrap(descendants(component).compactMap { $0 as? WKWebView }.first)
        try await eventually { !web.isLoading && web.url != nil }
        _ = try await web.evaluateJavaScript("window.beforeRecovery = true")
        component.webViewWebContentProcessDidTerminate(web)
        // Local HTML may finish between polling ticks; observe the new document,
        // rather than requiring a transient isLoading value to be sampled.
        var reloaded = false
        for _ in 0..<100 {
            reloaded = (try? await web.evaluateJavaScript(
                "window.beforeRecovery !== true && !!document.querySelector('iframe')")) as? Bool == true
            if reloaded, !web.isLoading { break }
            try await Task.sleep(for: .milliseconds(100))
        }
        XCTAssertTrue(reloaded)
        let previous = try await web.evaluateJavaScript("window.beforeRecovery === true") as? Bool
        XCTAssertEqual(previous, false, "The saved HTML must be loaded into a new document")
        let iframe = try await web.evaluateJavaScript("document.querySelector('iframe').getAttribute('sandbox')") as? String
        XCTAssertEqual(iframe, "allow-scripts", "Recovery must preserve the opaque sandbox")
    }

    func testHTMLActivityIsLocalAndResumesWithoutReloadingForms() async throws {
        let html = """
        <style>@keyframes spin{to{transform:rotate(360deg)}}#css{animation:spin 1s linear infinite}div{width:24px;height:24px;background:green;margin:12px}</style>
        <input id="draft" value="initial"><div id="css"></div><div id="waapi"></div>
        <script>
        const identity=Math.random().toString(), field=document.querySelector('#draft');
        field.value='unsent synthetic form';
        let ticks=0,frames=0,once=0;
        setInterval(()=>ticks++,20);
        function draw(){frames++;requestAnimationFrame(draw)}requestAnimationFrame(draw);
        const animation=document.querySelector('#waapi').animate([{opacity:0.2},{opacity:1}],{duration:10000,iterations:Infinity});
        window.addEventListener('message',e=>{
          if(e.source!==parent||e.data?.type!=='fixture:probe')return;
          if(e.data.arm)setTimeout(()=>once++,150);
          const css=document.getAnimations().find(a=>a.animationName==='spin');
          parent.postMessage({type:'fixture:result',nonce:e.data.nonce,identity,ticks,frames,once,
            draft:field.value,paused:document.documentElement.hasAttribute('data-impo-paused'),
            animationTime:animation.currentTime,cssTime:css?.currentTime,playState:animation.playState,
            pending:animation.pending,cssPending:css?.pending,cssPlayState:css?.playState},'*');
        });
        </script>
        """
        let target = ImpoHTMLComponent(componentId: "activity.target", properties: ["html": html])
        target.frame = CGRect(x: 20, y: 60, width: 350, height: 250); target.createView()
        let window = try show(target)
        let control = ImpoHTMLComponent(componentId: "activity.control", properties: ["html": html])
        control.frame = CGRect(x: 20, y: 350, width: 350, height: 250); control.createView()
        window.rootViewController?.view.addSubview(control); control.layoutIfNeeded()
        defer {
            NotificationCenter.default.post(name: UIApplication.didBecomeActiveNotification, object: nil)
            target.dispose(); control.dispose(); window.isHidden = true
        }
        let web = try XCTUnwrap(descendants(target).compactMap { $0 as? WKWebView }.first)
        let otherWeb = try XCTUnwrap(descendants(control).compactMap { $0 as? WKWebView }.first)
        try await eventually { !web.isLoading && web.url != nil && !otherWeb.isLoading && otherWeb.url != nil }
        for view in [web, otherWeb] {
            _ = try await view.evaluateJavaScript("window.nativeDocumentMarker='original'; window.addEventListener('message',e=>{if(e.source===document.querySelector('iframe').contentWindow&&e.data?.type==='fixture:result')window.fixtureResult=e.data})")
        }
        try await Task.sleep(for: .milliseconds(200))
        let initial = try await htmlActivitySnapshot(web)
        XCTAssertGreaterThan(try XCTUnwrap(initial["ticks"] as? Int), 0)
        XCTAssertGreaterThan(try XCTUnwrap(initial["frames"] as? Int), 0)
        let identity = try XCTUnwrap(initial["identity"] as? String)
        let controlBefore = try await htmlActivitySnapshot(otherWeb)

        target.setPageActive(false)
        let hideRequested = try await htmlActivitySnapshot(web, arm: true)
        let hidden = try await settledHTMLActivity(web)
        XCTAssertEqual(hidden["ticks"] as? Int, hideRequested["ticks"] as? Int)
        XCTAssertEqual(hidden["frames"] as? Int, hideRequested["frames"] as? Int)
        XCTAssertEqual(hidden["paused"] as? Bool, true)
        XCTAssertEqual(hidden["playState"] as? String, "paused")
        XCTAssertEqual(hidden["cssPlayState"] as? String, "paused")
        try await Task.sleep(for: .milliseconds(300))
        let frozen = try await htmlActivitySnapshot(web)
        assertHTMLActivityFrozen(hidden, frozen)
        XCTAssertEqual(frozen["once"] as? Int, 0, "A timer scheduled while hidden must wait")
        let controlAfter = try await htmlActivitySnapshot(otherWeb)
        XCTAssertGreaterThan(try XCTUnwrap(controlAfter["ticks"] as? Int), try XCTUnwrap(controlBefore["ticks"] as? Int), "Pausing one widget must not pause another WKWebView")

        target.setPageActive(true)
        try await Task.sleep(for: .milliseconds(250))
        let resumed = try await htmlActivitySnapshot(web)
        XCTAssertEqual(resumed["paused"] as? Bool, false)
        XCTAssertEqual(resumed["once"] as? Int, 1)
        XCTAssertGreaterThan(try XCTUnwrap(resumed["ticks"] as? Int), try XCTUnwrap(frozen["ticks"] as? Int))
        XCTAssertGreaterThan(try XCTUnwrap(resumed["frames"] as? Int), try XCTUnwrap(frozen["frames"] as? Int))

        target.removeFromSuperview()
        let detached = try await settledHTMLActivity(web)
        XCTAssertEqual(detached["paused"] as? Bool, true)
        try await Task.sleep(for: .milliseconds(200))
        assertHTMLActivityFrozen(detached, try await htmlActivitySnapshot(web))
        window.rootViewController?.view.addSubview(target); target.layoutIfNeeded()
        try await Task.sleep(for: .milliseconds(150))
        let reattached = try await htmlActivitySnapshot(web)
        XCTAssertEqual(reattached["paused"] as? Bool, false)

        // Exercise the native notification adapter; this does not simulate OS background scheduling.
        NotificationCenter.default.post(name: UIApplication.willResignActiveNotification, object: nil)
        let inactive = try await settledHTMLActivity(web)
        XCTAssertEqual(inactive["paused"] as? Bool, true)
        try await Task.sleep(for: .milliseconds(200))
        assertHTMLActivityFrozen(inactive, try await htmlActivitySnapshot(web))
        NotificationCenter.default.post(name: UIApplication.didBecomeActiveNotification, object: nil)
        try await Task.sleep(for: .milliseconds(200))
        let foreground = try await htmlActivitySnapshot(web)
        XCTAssertGreaterThan(try XCTUnwrap(foreground["ticks"] as? Int), try XCTUnwrap(inactive["ticks"] as? Int))
        for state in [hidden, frozen, resumed, detached, inactive, foreground] {
            XCTAssertEqual(state["identity"] as? String, identity)
            XCTAssertEqual(state["draft"] as? String, "unsent synthetic form")
        }
        let marker = try await web.evaluateJavaScript("window.nativeDocumentMarker") as? String
        XCTAssertEqual(marker, "original"); XCTAssertFalse(web.isLoading)
        let data = try JSONSerialization.data(withJSONObject: ["initial": initial, "hideRequested": hideRequested, "hidden": hidden, "frozen": frozen, "controlBefore": controlBefore, "controlAfter": controlAfter, "resumed": resumed, "detached": detached, "inactive": inactive, "foreground": foreground], options: [.prettyPrinted, .sortedKeys])
        let attachment = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
        attachment.name = "Scoped HTML activity and preserved form state"; attachment.lifetime = .keepAlways; add(attachment)
    }

    private func htmlActivitySnapshot(_ web: WKWebView, arm: Bool = false) async throws -> [String: Any] {
        let nonce = UUID().uuidString
        _ = try await web.evaluateJavaScript("document.querySelector('iframe').contentWindow.postMessage({type:'fixture:probe',nonce:'\(nonce)',arm:\(arm ? "true" : "false")},'*')")
        for _ in 0..<100 {
            if let state = try await web.evaluateJavaScript("window.fixtureResult || null") as? [String: Any], state["nonce"] as? String == nonce { return state }
            try await Task.sleep(for: .milliseconds(20))
        }
        return try XCTUnwrap(nil as [String: Any]?, "The synthetic HTML did not answer its local probe")
    }

    private func settledHTMLActivity(_ web: WKWebView) async throws -> [String: Any] {
        // WebKit can complete/rebase a pending animation pause after the message callback.
        // Require paused play states and three unchanged observations before measuring a hidden interval.
        var previous = try await htmlActivitySnapshot(web)
        var stable = 0
        for _ in 0..<50 {
            try await Task.sleep(for: .milliseconds(20))
            let current = try await htmlActivitySnapshot(web)
            let same = ["ticks", "frames", "animationTime", "cssTime"].allSatisfy { key in
                guard let a = previous[key] as? Double, let b = current[key] as? Double else { return false }
                return abs(a - b) < 0.5
            }
            if same && current["paused"] as? Bool == true && current["playState"] as? String == "paused" && current["cssPlayState"] as? String == "paused" { stable += 1 }
            else { stable = 0 }
            if stable == 3 { return current }
            previous = current
        }
        return try XCTUnwrap(nil as [String: Any]?, "Hidden widget activity did not settle")
    }

    private func assertHTMLActivityFrozen(_ before: [String: Any], _ after: [String: Any], file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(after["ticks"] as? Int, before["ticks"] as? Int, file: file, line: line)
        XCTAssertEqual(after["frames"] as? Int, before["frames"] as? Int, file: file, line: line)
        for key in ["animationTime", "cssTime"] {
            guard let first = before[key] as? Double, let second = after[key] as? Double else { XCTFail("Missing animation time: \(key)", file: file, line: line); continue }
            XCTAssertEqual(second, first, accuracy: 0.5, file: file, line: line)
        }
    }

    func testReparentingKeepsTheLiveHTMLDocument() async throws {
        let component = ImpoHTMLComponent(componentId: "reparent", properties: ["html": "<p>Live chart</p>"])
        component.frame = CGRect(x: 0, y: 0, width: 350, height: 300)
        component.createView()
        let window = try show(component)
        defer { component.dispose(); window.isHidden = true }
        let web = try XCTUnwrap(descendants(component).compactMap { $0 as? WKWebView }.first)
        try await eventually { !web.isLoading && web.url != nil }
        _ = try await web.evaluateJavaScript("window.retainedState = 7")
        component.removeFromSuperview()
        window.rootViewController?.view.addSubview(component)
        component.layoutIfNeeded()
        let retained = try await web.evaluateJavaScript("window.retainedState") as? Int
        XCTAssertEqual(retained, 7)
        XCTAssertFalse(web.isLoading)
    }

    func testRepeatedProcessFailuresOfferAWorkingNativeRetry() async throws {
        let component = ImpoHTMLComponent(componentId: "retry", properties: ["html": "<p>Retry chart</p>"])
        component.frame = CGRect(x: 0, y: 0, width: 350, height: 300)
        component.createView()
        let window = try show(component)
        defer { component.dispose(); window.isHidden = true }
        let web = try XCTUnwrap(descendants(component).compactMap { $0 as? WKWebView }.first)
        try await eventually { !web.isLoading && web.url != nil }
        for _ in 0..<3 {
            component.webViewWebContentProcessDidTerminate(web)
            // Each recovery is queued outside the navigation delegate callback.
            try await Task.sleep(for: .milliseconds(250))
            try await eventually { !web.isLoading }
        }
        let retry = try XCTUnwrap(descendants(component).compactMap { $0 as? UIButton }
            .first { $0.accessibilityIdentifier == "generated-ui.html.retry" })
        retry.sendActions(for: .touchUpInside)
        try await eventually {
            !web.isLoading && !self.descendants(component).contains { $0.accessibilityIdentifier == "generated-ui.html.retry" }
        }
        XCTAssertFalse(web.configuration.websiteDataStore.isPersistent)
    }

    func testScrolledAwayWidgetsKeepTheirSurfaceWithinALimit() throws {
        GeneratedSurfaceSessions.configure(scope: "first-test-account")
        func card(_ id: String) throws -> GeneratedUI {
            let json = #"{"kind":"widget","schemaVersion":1,"catalog":"impo.mobile.v1","surfaceId":"\#(id)","summary":"Card","document":"{}"}"#
            return try XCTUnwrap(GeneratedUI(try JSONDecoder().decode(JSONValue.self, from: Data(json.utf8))))
        }
        // A released row builds its card again: the same live surface comes back.
        let away = GeneratedSurfaceSessions.session(for: try card("cache.away"), scope: "test")
        XCTAssertTrue(GeneratedSurfaceSessions.session(for: try card("cache.away"), scope: "test") === away)
        // The same widget in another message is another surface.
        XCTAssertFalse(GeneratedSurfaceSessions.session(for: try card("cache.away"), scope: "other") === away)
        // A card on screen is never disposed, however many cards come after it.
        let shown = GeneratedSurfaceSessions.session(for: try card("cache.shown"), scope: "test")
        let window = try show(shown.view)
        defer { window.isHidden = true }
        for index in 0...GeneratedSurfaceSessions.limit { _ = GeneratedSurfaceSessions.session(for: try card("cache.\(index)"), scope: "test") }
        XCTAssertTrue(GeneratedSurfaceSessions.session(for: try card("cache.shown"), scope: "test") === shown)
        XCTAssertFalse(GeneratedSurfaceSessions.session(for: try card("cache.away"), scope: "test") === away, "Off-screen cards past the limit must be disposed")
        GeneratedSurfaceSessions.configure(scope: "second-test-account")
        XCTAssertFalse(GeneratedSurfaceSessions.session(for: try card("cache.shown"), scope: "test") === shown,
                       "A new account must not inherit form state, even when widget IDs match")
    }

    private func show(_ component: UIView) throws -> UIWindow {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        let controller = UIViewController()
        window.rootViewController = controller
        window.windowLevel = .alert + 1
        window.makeKeyAndVisible()
        controller.view.addSubview(component)
        component.layoutIfNeeded()
        return window
    }
}
