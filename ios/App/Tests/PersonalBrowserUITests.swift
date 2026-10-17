import XCTest

@MainActor
final class PersonalBrowserUITests: XCTestCase {
    private func request(_ path: String, method: String = "GET") async throws -> Data {
        var request = URLRequest(url: URL(string: "http://127.0.0.1:3978/\(path)")!)
        request.httpMethod = method
        let (data, response) = try await URLSession.shared.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        return data
    }
    private func state() async throws -> [String: Any] { try JSONSerialization.jsonObject(with: await request("state")) as! [String: Any] }
    private func waitFor(_ predicate: ([String: Any]) -> Bool) async throws -> Bool {
        for _ in 0..<25 {
            if predicate(try await state()) { return true }
            try await Task.sleep(for: .milliseconds(300))
        }
        return false
    }
    func testOwnedBrowserOpensFromSidebar() async throws {
        continueAfterFailure = false
        guard (try? await request("health")) != nil else { throw XCTSkip("Start npm run dev:browser-native for explicit live acceptance.") }
        let app = XCUIApplication()
        app.launchArguments = ["--reset-demo", "--show-main", "--live-backend", "http://127.0.0.1:3029", "--permission-preview", "allowed"]
        app.launch()
        XCTAssertTrue(app.buttons["chat.sidebar"].waitForExistence(timeout: 15))
        try await Task.sleep(for: .seconds(2))
        app.buttons["chat.sidebar"].tap()
        if !app.buttons["sidebar.newTask"].waitForExistence(timeout: 4) { app.buttons["chat.sidebar"].tap() }
        XCTAssertTrue(app.buttons["sidebar.browser"].waitForExistence(timeout: 15))
        app.buttons["sidebar.browser"].tap()
        XCTAssertTrue(app.buttons["browser.keyboard"].waitForExistence(timeout: 60))
        _ = try await request("prepare", method: "POST")
        try await Task.sleep(for: .seconds(4))
        let screenshot = XCTAttachment(screenshot: app.screenshot()); screenshot.name = "Personal browser product viewer"; screenshot.lifetime = .keepAlways; add(screenshot)
        XCTAssertTrue(app.staticTexts["You're in control"].exists)
        let web = app.webViews.firstMatch
        let origin = web.coordinate(withNormalizedOffset: .zero)
        origin.withOffset(CGVector(dx: 190, dy: 280)).tap()
        let clicked = try await waitFor { $0["count"] as? Int == 1 }
        XCTAssertTrue(clicked)
        origin.withOffset(CGVector(dx: 190, dy: 190)).tap()
        let focused = try await waitFor { $0["focus"] as? String == "text" }
        XCTAssertTrue(focused)
        app.buttons["browser.keyboard"].tap()
        let text = app.textFields["browser.text"]
        XCTAssertTrue(text.waitForExistence(timeout: 5)); text.tap(); text.typeText("Native product input")
        app.buttons["browser.sendText"].tap()
        let typed = try await waitFor { $0["input"] as? String == "Native product input" }
        XCTAssertTrue(typed)
        app.buttons["browser.keyboard"].tap()
        origin.withOffset(CGVector(dx: 190, dy: 470)).press(forDuration: 0.2, thenDragTo: origin.withOffset(CGVector(dx: 190, dy: 280)))
        let scrolled = try await waitFor { ($0["scroll"] as? Int ?? 0) > 80 }
        XCTAssertTrue(scrolled)
        let final = XCTAttachment(screenshot: app.screenshot()); final.name = "Personal browser interaction"; final.lifetime = .keepAlways; add(final)
        app.buttons["browser.done"].tap()
        XCTAssertTrue(app.buttons["chat.sidebar"].waitForExistence(timeout: 5))
    }
}
