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
        let web = try XCTUnwrap(descendants(component).compactMap { $0 as? WKWebView }.first)
        XCTAssertFalse(web.configuration.websiteDataStore.isPersistent)
        try await eventually { !web.isLoading }
        // Test-only observer. Production registers no postMessage/native bridge.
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
}
