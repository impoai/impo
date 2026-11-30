import Foundation
import XCTest
@testable import InstantClient

final class VaultTests: XCTestCase {
    private func body(_ input: VaultLoginInput) throws -> [String: Any] {
        try JSONSerialization.jsonObject(with: JSONEncoder().encode(JSONValue.object(input.fields))) as! [String: Any]
    }

    func testDraftNeedsNamePasswordAndAWebsite() {
        var draft = VaultLoginDraft()
        XCTAssertFalse(draft.isValid)
        draft.name = "  Bank "; draft.password = "secret"
        XCTAssertFalse(draft.isValid)
        draft.websites = ["  ", " bank.com "]
        XCTAssertTrue(draft.isValid)
        XCTAssertEqual(draft.cleanWebsites, ["bank.com"])
        draft.name = String(repeating: "a", count: 121)
        XCTAssertFalse(draft.isValid)
    }

    func testUnchangedPasswordIsLeftOutOfUpdate() throws {
        let detail = try JSONDecoder().decode(VaultLoginDetail.self, from: Data(#"{"id":"1","name":"Bank","username":"me","password":"old","websites":["bank.com"],"updatedAt":"2026-10-21T00:00:00.000Z"}"#.utf8))
        var draft = VaultLoginDraft(detail)
        XCTAssertNil(try body(draft.input(savedPassword: detail.password))["password"])
        draft.password = "new"
        let changed = try body(draft.input(savedPassword: detail.password))
        XCTAssertEqual(changed["password"] as? String, "new")
        XCTAssertEqual(changed["websites"] as? [String], ["bank.com"])
        XCTAssertEqual(changed["name"] as? String, "Bank")
    }

    func testNewLoginSendsPassword() throws {
        var draft = VaultLoginDraft()
        draft.name = "Mail"; draft.password = "p"; draft.websites = ["mail.example.com"]
        XCTAssertEqual(try body(draft.input(savedPassword: nil))["password"] as? String, "p")
    }

    func testSignInFormUpdatesTheLoginThatCoversTheWebsite() throws {
        let logins = try JSONDecoder().decode([VaultLogin].self, from: Data(#"[{"id":"a","name":"A","username":"","websites":["example.com"],"updatedAt":""},{"id":"b","name":"X","username":"me","websites":["x.com"],"updatedAt":""}]"#.utf8))
        XCTAssertEqual(VaultSignIn.login(in: logins, for: "x.com")?.id, "b")
        XCTAssertEqual(VaultSignIn.login(in: logins, for: "accounts.example.com")?.id, "a")
        XCTAssertNil(VaultSignIn.login(in: logins, for: "notx.com"))
        XCTAssertEqual(VaultSignIn.message("x.com"), "I saved my login for x.com. Please sign in.")
    }

    func testSignInRequestStaysOnItsCardThroughLaterResults() throws {
        func card(_ json: String) throws -> BrowserCard? { BrowserCard(try JSONDecoder().decode(JSONValue.self, from: Data(json.utf8))) }
        let id = "6f1c2a4e-8b1d-4c3e-9f6a-0d2b7e5a1c90"
        let request = try XCTUnwrap(card(#"{"kind":"browser","schemaVersion":1,"browserId":"\#(id)","title":"X","signIn":{"website":"x.com"}}"#))
        let observe = try XCTUnwrap(card(#"{"kind":"browser","schemaVersion":1,"browserId":"\#(id)","title":"X"}"#))
        XCTAssertEqual(request.signIn?.website, "x.com")
        XCTAssertNil(observe.signIn)
        XCTAssertEqual(BrowserCard.unique([request, observe]).map(\.signIn?.website), ["x.com"])
        XCTAssertNil(try card(#"{"kind":"browser","browserId":"\#(id)","title":"X","signIn":{"website":3}}"#)?.signIn)
        // A card stored before sign-in requests decodes without one.
        XCTAssertNil(try JSONDecoder().decode(BrowserCard.self, from: Data(#"{"browserId":"\#(id)","title":"X"}"#.utf8)).signIn)
    }
}
