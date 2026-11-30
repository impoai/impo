import Foundation
import InstantClient
import XCTest
@testable import Instant

/// contracts/gadget-sharing.md as GadgetsModel carries it out: invites, members, leaving.
@MainActor final class GadgetSharingModelTests: XCTestCase {
    private func withModel(_ body: (AppModel, GadgetsModel) async throws -> Void) async throws {
        let suite = "GadgetSharingModelTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [GadgetSharingModelProtocol.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        let app = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await app.drain() }
        app.useLiveBackend = true; app.backendURL = "http://127.0.0.1:39241"
        GadgetSharingModelProtocol.reset()
        let gadgets = GadgetsModel()
        await gadgets.refresh(using: app)
        try await body(app, gadgets)
    }

    func testListCarriesOwnerAndMemberShares() async throws {
        try await withModel { _, gadgets in
            XCTAssertEqual(gadgets.gadgets.map(\.shareLabel), ["Shared with 2 people", "Shared by Ada"])
            XCTAssertEqual(gadgets.gadgets.map(\.canManage), [true, false])
            XCTAssertEqual(gadgets.conversationIDs, ["owned-task", "shared-task"], "A shared gadget's conversation is the owner's")
        }
    }

    func testRenameKeepsTheShareTheGatewayLeavesOut() async throws {
        try await withModel { app, gadgets in
            let owned = try XCTUnwrap(gadgets.gadgets.first)
            let renamed = await gadgets.rename(owned, name: "Studio desk", using: app)
            XCTAssertTrue(renamed)
            XCTAssertEqual(gadgets.gadgets.first?.name, "Studio desk")
            XCTAssertEqual(gadgets.gadgets.first?.shareLabel, "Shared with 2 people")
        }
    }

    func testMemberLeavesWithItsMembershipAndReturnsToTheList() async throws {
        try await withModel { app, gadgets in
            let owned = try XCTUnwrap(gadgets.gadgets.first)
            let leftOwned = await gadgets.leave(owned, using: app)
            XCTAssertFalse(leftOwned, "An owner has no membership to leave")
            let shared = try XCTUnwrap(gadgets.gadgets.last)
            gadgets.selectedID = shared.id
            let left = await gadgets.leave(shared, using: app)
            XCTAssertTrue(left)
            XCTAssertEqual(gadgets.gadgets.map(\.id), ["owned"])
            XCTAssertNil(gadgets.selectedID)
            XCTAssertTrue(GadgetSharingModelProtocol.seen.contains("DELETE /api/v1/gadgets/pairings/shared/members/membership-1"))
        }
    }

    func testInvitesLoadAndAnAnswerReadsGadgetsAndInvitesAgain() async throws {
        try await withModel { app, gadgets in
            await gadgets.refreshInvites(using: app)
            XCTAssertEqual(gadgets.invites.map(\.title), ["Grace shared Lamp with you"])
            GadgetSharingModelProtocol.seen = []
            let invite = try XCTUnwrap(gadgets.invites.first)
            let accepted = await gadgets.answer(invite, accept: true, using: app)
            XCTAssertTrue(accepted)
            XCTAssertTrue(gadgets.invites.isEmpty)
            XCTAssertNil(gadgets.answeringInviteID)
            XCTAssertEqual(GadgetSharingModelProtocol.seen, [
                "POST /api/v1/gadgets/invites/invite-1/accept", "GET /api/v1/gadgets/invites", "GET /api/v1/gadgets",
            ])
        }
    }

    func testOwnerInvitesRemovesAndSeesRefusals() async throws {
        try await withModel { app, gadgets in
            let owned = try XCTUnwrap(gadgets.gadgets.first)
            await gadgets.loadMembers(of: owned, using: app)
            XCTAssertEqual(gadgets.membersFor, "owned")
            XCTAssertEqual(gadgets.members.map(\.title), ["Ada", "Invited · gr•••@example.com"])

            let invalid = await gadgets.invite("   ", to: owned, using: app)
            XCTAssertEqual(invalid, "Enter an email address or a phone number with its country code.")
            let unknown = await gadgets.invite("+1 415 555 0100", to: owned, using: app)
            XCTAssertEqual(unknown, "No Impo account uses this phone number yet.")
            let sent = await gadgets.invite("new@example.com", to: owned, using: app)
            XCTAssertNil(sent)
            XCTAssertTrue(GadgetSharingModelProtocol.seen.contains(#"POST /api/v1/gadgets/pairings/owned/members {"phone":"+14155550100"}"#))

            let member = try XCTUnwrap(gadgets.members.first)
            let removed = await gadgets.removeMember(member, of: owned, using: app)
            XCTAssertTrue(removed)
            XCTAssertNil(gadgets.removingMemberID)
            XCTAssertTrue(GadgetSharingModelProtocol.seen.contains("DELETE /api/v1/gadgets/pairings/owned/members/member-1"))

            let shared = try XCTUnwrap(gadgets.gadgets.last)
            GadgetSharingModelProtocol.seen = []
            await gadgets.loadMembers(of: shared, using: app)
            XCTAssertTrue(GadgetSharingModelProtocol.seen.isEmpty, "A member never reads the member list")
        }
    }

    func testSomeoneElsesMessageSitsOnTheLeft() {
        // contracts/family.md, Others' messages on the left: a shared gadget's author has only a name and `self`.
        let ada = MessageAuthor(name: "Ada", isSelf: false)
        XCTAssertEqual(ChatMessage(role: "user", text: "Lights on", author: ada).othersAuthor, ada)
        XCTAssertNil(ChatMessage(role: "user", text: "Thanks", author: MessageAuthor(name: "Me", isSelf: true)).othersAuthor, "Own messages stay on the right")
        XCTAssertNil(ChatMessage(role: "user", text: "Older").othersAuthor, "No author is one's own message")
        XCTAssertNil(ChatMessage(role: "assistant", text: "Done", author: ada).othersAuthor, "Agent replies are unchanged")
        XCTAssertEqual(ChatMessage(role: "user", text: "Said aloud", gadget: .voice, author: ada).othersAuthor, ada,
                       "Said to the gadget by someone else: on the left, its caption under the bubble")
    }

    func testAccountChangeClearsInvitesAndMembers() async throws {
        try await withModel { app, gadgets in
            await gadgets.refreshInvites(using: app)
            let owned = try XCTUnwrap(gadgets.gadgets.first)
            await gadgets.loadMembers(of: owned, using: app)
            gadgets.configure(scope: "https://api.example|clerk:user_B")
            XCTAssertTrue(gadgets.invites.isEmpty)
            XCTAssertTrue(gadgets.members.isEmpty)
            XCTAssertNil(gadgets.membersFor)
        }
    }
}

private final class GadgetSharingModelProtocol: URLProtocol, @unchecked Sendable {
    nonisolated(unsafe) static var seen: [String] = []
    nonisolated(unsafe) static var accepted = false
    static func reset() { seen = []; accepted = false }

    override class func canInit(with request: URLRequest) -> Bool { request.url?.port == 39241 }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        var data = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 1024)
            while stream.hasBytesAvailable {
                let count = stream.read(&buffer, maxLength: buffer.count)
                guard count > 0 else { break }
                data.append(buffer, count: count)
            }
        }
        let method = request.httpMethod ?? "GET", path = request.url?.path ?? ""
        let sent = String(decoding: data, as: UTF8.self)
        Self.seen.append(method == "POST" && path.hasSuffix("/members") ? "\(method) \(path) \(sent)" : "\(method) \(path)")
        var status = 200
        let body: String
        switch (method, path) {
        case ("GET", "/api/v1/gadgets"):
            body = #"""
            {"gadgets":[{"pairingId":"owned","nodeId":"desk","name":"Desk","online":true,"conversation":{"taskId":"owned-task"},"share":{"role":"owner","members":2,"pending":1}},
             {"pairingId":"shared","nodeId":"lamp","name":"Lamp","online":true,"conversation":{"taskId":"shared-task"},"share":{"role":"member","owner":{"name":"Ada"},"membershipId":"membership-1"}}]}
            """#
        case ("PATCH", "/api/v1/gadgets/pairings/owned"):
            body = #"{"pairingId":"owned","nodeId":"desk","name":"Studio desk","online":true,"conversation":{"taskId":"owned-task"}}"#
        case ("GET", "/api/v1/gadgets/invites") where Self.accepted: body = #"{"invites":[]}"#
        case ("GET", "/api/v1/gadgets/invites"):
            body = #"{"invites":[{"id":"invite-1","gadget":{"name":"Lamp"},"from":{"name":"Grace"},"invitedAt":"2026-11-03T00:00:00Z","expiresAt":"2026-11-17T00:00:00Z"}]}"#
        case ("POST", "/api/v1/gadgets/invites/invite-1/accept"): Self.accepted = true; body = #"{"status":"accepted"}"#
        case ("GET", "/api/v1/gadgets/pairings/owned/members"):
            body = #"""
            {"members":[{"id":"member-1","status":"active","name":"Ada","contact":"ad•••@example.com","invitedAt":"2026-11-01T00:00:00Z","acceptedAt":"2026-11-02T00:00:00Z"},
             {"id":"member-2","status":"pending","name":null,"contact":"gr•••@example.com","invitedAt":"2026-11-03T00:00:00Z","acceptedAt":null}]}
            """#
        case ("POST", "/api/v1/gadgets/pairings/owned/members") where sent.contains("phone"):
            status = 404; body = #"{"error":{"code":"account_not_found","message":"No Impo account uses this phone number yet.","retryable":false}}"#
        case ("POST", "/api/v1/gadgets/pairings/owned/members"):
            status = 201; body = #"{"member":{"id":"member-3","status":"pending","name":null,"contact":"ne•••@example.com","invitedAt":"2026-11-03T00:00:00Z","acceptedAt":null}}"#
        case ("DELETE", "/api/v1/gadgets/pairings/owned/members/member-1"), ("DELETE", "/api/v1/gadgets/pairings/shared/members/membership-1"):
            body = #"{"status":"removed"}"#
        default:
            status = 404; body = #"{"error":{"code":"not_found","message":"Not found","retryable":false}}"#
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
