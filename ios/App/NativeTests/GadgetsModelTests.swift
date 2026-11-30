import Foundation
import InstantClient
import XCTest
@testable import Instant

@MainActor final class GadgetsModelTests: XCTestCase {
    private func withModel(port: Int = 39231, _ body: (AppModel, GadgetsModel) async throws -> Void) async throws {
        let suite = "GadgetsModelTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [GadgetsModelProtocol.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        let app = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await app.drain() }
        app.useLiveBackend = true; app.backendURL = "http://127.0.0.1:\(port)"
        let gadgets = GadgetsModel()
        await gadgets.refresh(using: app)
        try await body(app, gadgets)
    }

    func testRenamePreservesConversationAndRemovalClearsSelection() async throws {
        try await withModel { app, gadgets in
            let gadget = try XCTUnwrap(gadgets.gadgets.first)
            gadgets.selectedID = gadget.id
            let renamed = await gadgets.rename(gadget, name: "  Studio desk  ", using: app)
            XCTAssertTrue(renamed)
            XCTAssertEqual(gadgets.gadgets.first?.name, "Studio desk")
            XCTAssertEqual(gadgets.conversationIDs, ["conversation-a"])
            XCTAssertEqual(gadgets.selectedID, gadget.id)
            let removed = await gadgets.remove(gadget, using: app)
            XCTAssertTrue(removed)
            XCTAssertTrue(gadgets.gadgets.isEmpty)
            XCTAssertTrue(gadgets.conversationIDs.isEmpty)
            XCTAssertNil(gadgets.selectedID)
        }
    }

    func testFailedEditsRetainNameConversationAndSelection() async throws {
        try await withModel(port: 39232) { app, gadgets in
            let gadget = try XCTUnwrap(gadgets.gadgets.first)
            gadgets.selectedID = gadget.id
            let renamed = await gadgets.rename(gadget, name: "Studio desk", using: app)
            XCTAssertFalse(renamed)
            XCTAssertEqual(gadgets.gadgets.first?.name, "Private desk")
            XCTAssertNotNil(gadgets.mutationError)
            XCTAssertNil(gadgets.error, "An edit failure must not turn a known connection into an unknown one")
            let removed = await gadgets.remove(gadget, using: app)
            XCTAssertFalse(removed)
            XCTAssertEqual(gadgets.conversationIDs, ["conversation-a"])
            XCTAssertEqual(gadgets.selectedID, gadget.id)
            XCTAssertNil(gadgets.changingID)
        }
    }

    func testLateEditCannotChangeStateAfterLeavingAndReturningToAnAccount() async throws {
        for removing in [false, true] {
            try await withModel(port: 39233) { app, gadgets in
                let gadget = try XCTUnwrap(gadgets.gadgets.first)
                let edit = Task { removing ? await gadgets.remove(gadget, using: app) : await gadgets.rename(gadget, name: "Studio desk", using: app) }
                let deadline = Date().addingTimeInterval(2)
                while gadgets.changingID == nil, Date() < deadline { await Task.yield() }
                XCTAssertNotNil(gadgets.changingID)
                gadgets.configure(scope: "https://api.example|clerk:user_B")
                await gadgets.refresh(using: app)
                let result = await edit.value
                XCTAssertFalse(result)
                XCTAssertEqual(gadgets.gadgets.first?.name, "Private desk")
                XCTAssertEqual(gadgets.conversationIDs, ["conversation-a"])
                XCTAssertNil(gadgets.mutationError)
                XCTAssertNil(gadgets.changingID)
            }
        }
    }

    func testInvalidNamesDoNotSendAnEdit() async throws {
        XCTAssertTrue(GadgetsModel.validName("Family 👨‍👩‍👧‍👦"), "Visible emoji sequences may contain joiners; the server only rejects control ranges")
        try await withModel { app, gadgets in
            let gadget = try XCTUnwrap(gadgets.gadgets.first)
            for name in [" \n", "Desk\nroom", String(repeating: "A", count: 81)] {
                let result = await gadgets.rename(gadget, name: name, using: app)
                XCTAssertFalse(result)
                XCTAssertEqual(gadgets.gadgets.first?.name, "Private desk")
                XCTAssertNil(gadgets.changingID)
            }
        }
    }

    func testAccountChangeClearsDeviceConversationsAndSelection() async throws {
        let suite = "GadgetsModelTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [GadgetsModelProtocol.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        let app = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await app.drain() }
        app.useLiveBackend = true; app.backendURL = "http://127.0.0.1:39231"
        let gadgets = GadgetsModel()
        await gadgets.refresh(using: app)
        XCTAssertTrue(gadgets.loaded)
        XCTAssertEqual(gadgets.conversationIDs, ["conversation-a"])
        gadgets.selectedID = "pairing-a"
        gadgets.error = "Old account error"
        gadgets.configure(scope: "https://api.example|clerk:user_B")
        XCTAssertTrue(gadgets.gadgets.isEmpty)
        XCTAssertTrue(gadgets.conversationIDs.isEmpty)
        XCTAssertNil(gadgets.selectedID)
        XCTAssertNil(gadgets.error)
        XCTAssertFalse(gadgets.loaded)
    }
}

private final class GadgetsModelProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        if request.url?.port == 39233, request.httpMethod != "GET" {
            DispatchQueue.global().asyncAfter(deadline: .now() + 0.2) { self.respond() }
        } else { respond() }
    }

    private func respond() {
        let editing = request.httpMethod != "GET"
        let failed = editing && request.url?.port == 39232
        var body = #"{"gadgets":[{"pairingId":"pairing-a","nodeId":"desk","name":"Private desk","online":true,"conversation":{"taskId":"conversation-a"}}]}"#
        if request.httpMethod == "PATCH" { body = #"{"pairingId":"pairing-a","nodeId":"desk","name":"Studio desk","online":true,"conversation":{"taskId":"conversation-a"}}"# }
        if request.httpMethod == "DELETE" { body = #"{"status":"unpaired"}"# }
        if failed { body = #"{"error":{"code":"not_found","message":"Gadget not found","retryable":false}}"# }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: failed ? 404 : 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
