import XCTest

@MainActor
final class BrowserProbeUITests: XCTestCase {
    private func state() async throws -> [String: Any] {
        let (data, response) = try await URLSession.shared.data(from: URL(string: "http://127.0.0.1:3977/state")!)
        guard (response as? HTTPURLResponse)?.statusCode == 200,
              let value = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw URLError(.badServerResponse) }
        return value
    }
    private func waitFor(_ predicate: ([String: Any]) -> Bool) async throws -> Bool {
        for _ in 0..<30 {
            if predicate(try await state()) { return true }
            try await Task.sleep(for: .milliseconds(300))
        }
        return false
    }
    private func command(_ path: String) async throws {
        var request = URLRequest(url: URL(string: "http://127.0.0.1:3977/\(path)")!)
        request.httpMethod = "POST"
        let (_, response) = try await URLSession.shared.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
    }
    func testLiveViewTouchAndNativeKeyboard() async throws {
        guard (try? await state()) != nil else { throw XCTSkip("Start the explicit Browserbase loopback probe before native acceptance.") }
        try await command("reset")
        let app = XCUIApplication()
        app.launchArguments = ["--browser-probe"]
        app.launch()
        let web = app.webViews.firstMatch
        XCTAssertTrue(web.waitForExistence(timeout: 30))
        // Allow the remote viewer to establish its own connection inside WKWebView.
        try await Task.sleep(for: .seconds(4))
        let initialCount = try await state()["count"] as? Int ?? 0
        let origin = web.coordinate(withNormalizedOffset: .zero)
        origin.withOffset(CGVector(dx: 190, dy: 490)).tap()
        let clicked = try await waitFor { ($0["count"] as? Int ?? 0) > initialCount }
        let first = XCTAttachment(screenshot: app.screenshot()); first.name = "Browserbase native Live View"; first.lifetime = .keepAlways; add(first)
        XCTAssertTrue(clicked, "Live View tap must reach the remote button")
        origin.withOffset(CGVector(dx: 190, dy: 300)).tap()
        let focused = try await waitFor { $0["focus"] as? String == "text" }
        XCTAssertTrue(focused)
        XCTAssertFalse(app.keyboards.firstMatch.exists, "The remote canvas does not open the native keyboard by itself")
        app.buttons["browser.probe.keyboard"].tap()
        let text = app.textFields["browser.probe.text"]
        XCTAssertTrue(text.waitForExistence(timeout: 5))
        text.tap(); text.typeText("iPhone native input")
        app.buttons["browser.probe.send"].tap()
        let typed = try await waitFor { $0["input"] as? String == "iPhone native input" }
        XCTAssertTrue(typed, "Native input must reach the focused field over server CDP")
        let second = XCTAttachment(screenshot: app.screenshot()); second.name = "Native keyboard bridge"; second.lifetime = .keepAlways; add(second)
        app.buttons["browser.probe.keyboard"].tap()
        origin.withOffset(CGVector(dx: 190, dy: 410)).tap()
        let passwordFocused = try await waitFor { $0["focus"] as? String == "password" }
        XCTAssertTrue(passwordFocused)
        app.buttons["browser.probe.keyboard"].tap()
        text.tap(); text.typeText("Probe123")
        app.buttons["browser.probe.send"].tap()
        let passwordTyped = try await waitFor { $0["passwordLength"] as? Int == 8 }
        XCTAssertTrue(passwordTyped)
        app.buttons["browser.probe.keyboard"].tap()
        origin.withOffset(CGVector(dx: 380, dy: 80)).tap()
        origin.withOffset(CGVector(dx: 190, dy: 610)).press(forDuration: 0.2, thenDragTo: origin.withOffset(CGVector(dx: 190, dy: 330)))
        let scrolled = try await waitFor { ($0["scroll"] as? Int ?? 0) > 100 }
        XCTAssertTrue(scrolled, "Touch scrolling must change the remote page offset")
        let third = XCTAttachment(screenshot: app.screenshot()); third.name = "Native touch scrolling"; third.lifetime = .keepAlways; add(third)
        // A server action still reaches the same page and preserves the user's form state.
        // This checks the transport only; it does not claim production controller arbitration.
        try await command("agent-click")
        let final = try await state()
        XCTAssertEqual(final["count"] as? Int, initialCount + 2)
        XCTAssertEqual(final["input"] as? String, "iPhone native input")
        XCTAssertEqual(final["passwordLength"] as? Int, 8)
    }
}
