import Foundation
import XCTest
@testable import InstantClient

/// contracts/gadget-sharing.md: the list's share, members, invites and the shared conversation.
final class GadgetSharingTests: XCTestCase {
    private func gadget(_ share: String?) throws -> Gadget {
        let field = share.map { #","share":\#($0)"# } ?? ""
        return try JSONDecoder().decode(Gadget.self, from: Data(#"{"pairingId":"p","nodeId":"desk","name":"Desk","online":true\#(field)}"#.utf8))
    }

    func testGadgetsWithoutShareReadAsTheAccountsOwn() throws {
        let gadget = try gadget(nil)
        XCTAssertNil(gadget.share)
        XCTAssertFalse(gadget.isShared)
        XCTAssertTrue(gadget.canManage)
        XCTAssertNil(gadget.shareLabel)
    }

    func testOwnerLabelCountsActiveMembersOnly() throws {
        XCTAssertNil(try gadget(#"{"role":"owner","members":0,"pending":2}"#).shareLabel, "Pending invites are not people it is shared with")
        XCTAssertEqual(try gadget(#"{"role":"owner","members":1,"pending":0}"#).shareLabel, "Shared with 1 person")
        let owner = try gadget(#"{"role":"owner","members":3,"pending":1}"#)
        XCTAssertEqual(owner.shareLabel, "Shared with 3 people")
        XCTAssertEqual(owner.share?.pending, 1)
        XCTAssertTrue(owner.canManage)
    }

    func testMemberIsLabelledWithTheOwnerAndCannotManage() throws {
        let member = try gadget(#"{"role":"member","owner":{"name":"Ada"},"membershipId":"m-1"}"#)
        XCTAssertTrue(member.isShared)
        XCTAssertFalse(member.canManage)
        XCTAssertEqual(member.shareLabel, "Shared by Ada")
        XCTAssertEqual(member.share?.membershipId, "m-1")
    }

    func testPartialOrUnknownShareStillDecodes() throws {
        let partial = try gadget(#"{"role":"member"}"#)
        XCTAssertTrue(partial.isShared)
        XCTAssertNil(partial.share?.membershipId)
        XCTAssertEqual(partial.shareLabel, "Shared by An Impo user")
        let wrongTypes = try gadget(#"{"role":"owner","members":"two","pending":null}"#)
        XCTAssertEqual(wrongTypes.share?.members, 0)
        XCTAssertNil(wrongTypes.shareLabel)
        let unknown = try gadget(#"{"role":"admin","members":4}"#)
        XCTAssertTrue(unknown.canManage)
        XCTAssertNil(unknown.shareLabel)
        XCTAssertNil(try gadget("null").share)
    }

    func testAnEditKeepsTheListsShare() throws {
        let listed = try gadget(#"{"role":"owner","members":2,"pending":0}"#)
        let renamed = try gadget(nil).keepingShare(of: listed)
        XCTAssertEqual(renamed.shareLabel, "Shared with 2 people")
        let answered = try gadget(#"{"role":"owner","members":1,"pending":0}"#).keepingShare(of: listed)
        XCTAssertEqual(answered.share?.members, 1, "A share in the answer wins")
    }

    func testInviteContactIsEmailWithAtSignElsePhoneWithoutSpaces() {
        XCTAssertEqual(GadgetInviteContact("  ada@example.com "), .email("ada@example.com"))
        XCTAssertEqual(GadgetInviteContact("+1 415 555 0100"), .phone("+14155550100"))
        XCTAssertEqual(GadgetInviteContact("4155550100"), .phone("4155550100"), "The server checks E.164")
        XCTAssertNil(GadgetInviteContact("   "))
        XCTAssertEqual(GadgetInviteContact("ada@example.com")?.body, .object(["email": .string("ada@example.com")]))
        XCTAssertEqual(GadgetInviteContact("+44 20 7946 0000")?.body, .object(["phone": .string("+442079460000")]))
    }

    func testInviteErrorsUseTheSharedCopy() {
        func api(_ code: String, _ message: String = "Server says so.") -> InstantAPIError {
            InstantAPIError(statusCode: 400, code: code, message: message, retryable: false, requestId: nil)
        }
        XCTAssertEqual(GadgetSharingText.inviteError(api("invalid_contact")), "Enter an email address or a phone number with its country code.")
        XCTAssertEqual(GadgetSharingText.inviteError(api("account_not_found")), "No Impo account uses this phone number yet.")
        XCTAssertEqual(GadgetSharingText.inviteError(api("already_member")), "They already use this gadget or have an invite.")
        XCTAssertEqual(GadgetSharingText.inviteError(api("member_limit")), "A gadget can be shared with at most 10 people.")
        XCTAssertEqual(GadgetSharingText.inviteError(api("cannot_invite_self")), "You already own this gadget.")
        XCTAssertEqual(GadgetSharingText.inviteError(api("owner_only", "Only the owner can do this.")), "Only the owner can do this.")
        XCTAssertEqual(GadgetSharingText.inviteError(URLError(.notConnectedToInternet)), "Couldn't send the invite. Check your connection and try again.")
    }

    func testMemberRowsAndConfirmation() throws {
        let members = try JSONDecoder().decode([GadgetMember].self, from: Data(#"""
        [{"id":"a","status":"active","name":"Ada","contact":"ad•••@example.com","invitedAt":"2026-11-01T00:00:00Z","acceptedAt":"2026-11-02T00:00:00Z"},
         {"id":"b","status":"active","name":null,"contact":"the phone number ending in 1995","invitedAt":"2026-11-01T00:00:00Z","acceptedAt":null},
         {"id":"c","status":"pending","name":"  ","contact":"gr•••@example.com","invitedAt":"2026-11-03T00:00:00Z","acceptedAt":null},
         {"id":"d"}]
        """#.utf8))
        XCTAssertEqual(members.map(\.title), ["Ada", "the phone number ending in 1995", "Invited · gr•••@example.com", "Invited · "])
        XCTAssertEqual(members.map(\.removeAction), ["Remove", "Remove", "Cancel invite", "Cancel invite"])
        XCTAssertEqual(GadgetSharingText.removeTitle(members[0]), "Remove Ada?")
        XCTAssertEqual(GadgetSharingText.removeTitle(members[2]), "Remove gr•••@example.com?")
        XCTAssertEqual(GadgetSharingText.removeMessage(gadget: "Desk"), "They lose access to Desk and its conversation.")
        XCTAssertEqual(GadgetSharingText.shareTitle("Desk"), "Share Desk")
        XCTAssertEqual(GadgetSharingText.shareHelp("Desk"), "They can talk to Desk, use Live and control it. Only you can rename, share or remove it.")
        XCTAssertEqual(GadgetSharingText.leaveTitle("Desk"), "Leave Desk?")
    }

    func testInvitesNameWhoSharedWhichGadget() throws {
        let invites = try JSONDecoder().decode([GadgetInvite].self, from: Data(#"""
        [{"id":"i-1","gadget":{"name":"Desk"},"from":{"name":"Ada"},"invitedAt":"2026-11-03T00:00:00Z","expiresAt":"2026-11-17T00:00:00Z"},
         {"id":"i-2"}]
        """#.utf8))
        XCTAssertEqual(invites.map(\.title), ["Ada shared Desk with you", "An Impo user shared a gadget with you"])
        XCTAssertEqual(invites[0].expiresAt, "2026-11-17T00:00:00Z")
    }

    func testSharedConversationCarriesAuthorsAndAccess() throws {
        let messages = try JSONDecoder().decode([ConversationMessage].self, from: Data(#"""
        [{"id":"1","role":"user","sequence":1,"text":"Lights on","status":"completed","author":{"name":"Ada","self":false}},
         {"id":"2","role":"user","sequence":2,"text":"Thanks","status":"completed","author":{"name":"Me","self":true}},
         {"id":"3","role":"assistant","sequence":3,"text":"Done","status":"completed","author":{"name":"Ada","self":false}},
         {"id":"4","role":"user","sequence":4,"text":"Older","status":"completed"},
         {"id":"5","role":"user","sequence":5,"text":"Odd","status":"completed","author":{"name":""}},
         {"id":"6","role":"user","sequence":6,"text":"Bad","status":"completed","author":"Ada"}]
        """#.utf8))
        XCTAssertEqual(messages.map(\.author), [MessageAuthor(name: "Ada", isSelf: false), MessageAuthor(name: "Me", isSelf: true), nil, nil,
                                                MessageAuthor(name: "Someone", isSelf: true), nil])
        XCTAssertEqual(StoreMessage(messages[0]).author, MessageAuthor(name: "Ada", isSelf: false), "The store keeps the author")

        func page(_ access: String?) throws -> TaskConversationPage {
            let field = access.map { #","access":\#($0)"# } ?? ""
            return try JSONDecoder().decode(TaskConversationPage.self, from: Data(#"{"taskId":"t","title":"Desk","conversationId":"c","messages":[],"activeSubmissions":[],"hasMore":false,"nextAfterSequence":0\#(field)}"#.utf8))
        }
        XCTAssertNil(try page(nil).access, "A gadget without members has no access")
        XCTAssertEqual(try page(#"{"role":"member"}"#).access?.isMember, true)
        XCTAssertEqual(try page(#"{"role":"owner"}"#).access?.isMember, false)
        XCTAssertNil(try page(#""member""#).access, "A malformed access is ignored, not a failed read")
    }

    func testSharingRoutes() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [GadgetSharingProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let client = InstantClient(baseURL: URL(string: "https://gadget-sharing.invalid")!, bearerToken: "fixture-owner", session: session)
        GadgetSharingProtocol.reset()

        let members = try await client.gadgetMembers(pairingId: "pairing-1")
        XCTAssertEqual(members.map(\.id), ["m-1"])
        let invited = try await client.inviteGadgetMember(pairingId: "pairing-1", contact: .phone("+14155550100"))
        XCTAssertEqual(invited.status, "pending")
        try await client.removeGadgetMember(pairingId: "pairing-1", memberId: "m-1")
        let invites = try await client.gadgetInvites()
        XCTAssertEqual(invites.map(\.title), ["Ada shared Desk with you"])
        try await client.answerGadgetInvite("i-1", accept: true)
        try await client.answerGadgetInvite("i-1", accept: false)
        do {
            _ = try await client.inviteGadgetMember(pairingId: "pairing-1", contact: .email("taken@example.com"))
            XCTFail("A refused invite throws")
        } catch let error as InstantAPIError {
            XCTAssertEqual(error.code, "already_member")
            XCTAssertEqual(GadgetSharingText.inviteError(error), "They already use this gadget or have an invite.")
        }

        XCTAssertEqual(GadgetSharingProtocol.seen, [
            "GET /api/v1/gadgets/pairings/pairing-1/members",
            #"POST /api/v1/gadgets/pairings/pairing-1/members {"phone":"+14155550100"}"#,
            "DELETE /api/v1/gadgets/pairings/pairing-1/members/m-1",
            "GET /api/v1/gadgets/invites",
            "POST /api/v1/gadgets/invites/i-1/accept {}",
            "POST /api/v1/gadgets/invites/i-1/decline {}",
            #"POST /api/v1/gadgets/pairings/pairing-1/members {"email":"taken@example.com"}"#,
        ])
    }
}

private final class GadgetSharingProtocol: URLProtocol, @unchecked Sendable {
    nonisolated(unsafe) static var seen: [String] = []
    static func reset() { seen = [] }

    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "gadget-sharing.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer fixture-owner")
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
        Self.seen.append([method, path, data.isEmpty ? nil : String(decoding: data, as: UTF8.self)].compactMap { $0 }.joined(separator: " "))
        var status = 200
        let body: String
        switch (method, path) {
        case ("GET", "/api/v1/gadgets/pairings/pairing-1/members"):
            body = #"{"members":[{"id":"m-1","status":"active","name":"Ada","contact":"ad•••@example.com","invitedAt":"2026-11-01T00:00:00Z","acceptedAt":"2026-11-02T00:00:00Z"}]}"#
        case ("POST", "/api/v1/gadgets/pairings/pairing-1/members") where String(decoding: data, as: UTF8.self).contains("taken"):
            status = 409; body = #"{"error":{"code":"already_member","message":"Already a member.","retryable":false},"requestId":"r"}"#
        case ("POST", "/api/v1/gadgets/pairings/pairing-1/members"):
            status = 201; body = #"{"member":{"id":"m-2","status":"pending","name":null,"contact":"the phone number ending in 0100","invitedAt":"2026-11-03T00:00:00Z","acceptedAt":null}}"#
        case ("DELETE", _): body = #"{"status":"removed"}"#
        case ("GET", "/api/v1/gadgets/invites"):
            body = #"{"invites":[{"id":"i-1","gadget":{"name":"Desk"},"from":{"name":"Ada"},"invitedAt":"2026-11-03T00:00:00Z","expiresAt":"2026-11-17T00:00:00Z"}]}"#
        case ("POST", "/api/v1/gadgets/invites/i-1/accept"): body = #"{"status":"accepted"}"#
        case ("POST", "/api/v1/gadgets/invites/i-1/decline"): body = #"{"status":"declined"}"#
        default: status = 404; body = #"{"error":{"code":"not_found","message":"Not found","retryable":false}}"#
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
