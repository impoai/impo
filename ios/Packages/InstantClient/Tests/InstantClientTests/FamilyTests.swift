import Foundation
import XCTest
@testable import InstantClient

/// contracts/family.md: the gate, the `Impo-Owner` header, Family routes, roles, authorship and push routing.
final class FamilyTests: XCTestCase {
    private let familyID = "7d0c2a8e-4a51-4d0e-9a55-0d7c7f1b2a10"

    override func tearDown() { FamilyProtocol.reset(); super.tearDown() }

    private func client(owner: String? = nil) -> (InstantClient, URLSession) {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [FamilyProtocol.self]
        let session = URLSession(configuration: config)
        return (InstantClient(baseURL: URL(string: "https://family.invalid")!, bearerToken: "fixture", session: session, ownerID: owner), session)
    }


    func testProfileGateIsFalseUnlessTheServerSaysTrue() throws {
        func profile(_ extra: String) throws -> AccountProfile {
            try JSONDecoder().decode(AccountProfile.self, from: Data(#"{"onboarded":true\#(extra)}"#.utf8))
        }
        XCTAssertFalse(try profile("").family, "Absent means the app looks exactly as today")
        XCTAssertFalse(try profile(#","family":false"#).family)
        XCTAssertFalse(try profile(#","family":"yes""#).family, "A malformed flag never opens Family")
        XCTAssertTrue(try profile(#","family":true"#).family)
        // contracts/photo-intelligence.md, Turning search on: the same rule, independent of Family.
        XCTAssertFalse(try profile("").photoModels, "An older server or one without the models")
        XCTAssertFalse(try profile(#","photoModels":"yes""#).photoModels)
        XCTAssertTrue(try profile(#","photoModels":true"#).photoModels)
        XCTAssertFalse(try profile(#","photoModels":true"#).family)
        // contracts/client-protocol.md, Photo Recap consent: nil (no prompt) from an older server or a malformed value.
        XCTAssertNil(try profile("").photoConsent)
        XCTAssertNil(try profile(#","photoConsent":"yes""#).photoConsent)
        XCTAssertEqual(try profile(#","photoConsent":false"#).photoConsent, false)
        XCTAssertEqual(try profile(#","photoConsent":true"#).photoConsent, true)
    }

    func testPersonalSendsNoHeaderAndAFamilySendsItsOwner() async throws {
        FamilyProtocol.respond(#"{"contexts":[{"ownerId":"u1","kind":"personal","name":"Personal","role":null},{"ownerId":"\#(familyID)","kind":"family","name":"The Smiths","role":"member"}]}"#)
        let (personal, session) = client()
        defer { session.invalidateAndCancel() }
        let contexts = try await personal.contexts()
        XCTAssertNil(FamilyProtocol.requests.last?.owner, "Released behavior: Personal has no header")
        XCTAssertEqual(contexts.map(\.name), ["Personal", "The Smiths"])
        XCTAssertEqual(FamilyRules.familyContext(contexts)?.role, "member")

        FamilyProtocol.respond(#"{"tasks":[]}"#)
        _ = try await personal.owner(familyID).tasks()
        XCTAssertEqual(FamilyProtocol.requests.last?.owner, familyID)
        XCTAssertEqual(FamilyProtocol.requests.last?.path, "/api/v1/tasks")
        XCTAssertNil(personal.owner(familyID).owner(nil).ownerID)
    }

    func testSubscriptionsAlwaysActOnThePerson() async throws {
        let (family, session) = client(owner: familyID)
        defer { session.invalidateAndCancel() }
        FamilyProtocol.respond(#"{"plan":{"tier":"pro"}}"#)
        _ = try await family.submitAppleTransaction("jws")
        XCTAssertEqual(FamilyProtocol.requests.last?.path, "/api/v1/subscription/apple")
        XCTAssertNil(FamilyProtocol.requests.last?.owner, "A purchase never binds to a Family")
    }

    func testOwnerUnavailablePostsTheOwnerItNamed() async throws {
        let (family, session) = client(owner: familyID)
        defer { session.invalidateAndCancel() }
        FamilyProtocol.respond(#"{"error":{"code":"owner_unavailable","message":"No.","retryable":false}}"#, status: 403)
        let posted = expectation(forNotification: .instantOwnerUnavailable, object: nil) { [familyID] note in note.object as? String == familyID }
        do { _ = try await family.tasks(); XCTFail("Expected 403") } catch let error as InstantAPIError {
            XCTAssertEqual(error.code, "owner_unavailable")
            XCTAssertEqual(FamilyText.message(for: error), FamilyText.unavailable)
        }
        await fulfillment(of: [posted], timeout: 1)
    }

    func testASuperAdminListsEveryFamilyAndMayJoinMore() throws {
        let contexts = try JSONDecoder().decode([OwnerContext].self, from: Data(#"""
        [{"ownerId":"u1","kind":"personal","name":"Personal","role":null},
         {"ownerId":"f1","kind":"family","name":"The Smiths","role":"owner"},
         {"ownerId":"f2","kind":"family","name":"Grandma's","role":"member"}]
        """#.utf8))
        XCTAssertEqual(FamilyRules.familyContexts(contexts).map(\.name), ["The Smiths", "Grandma's"], "In the server's order, oldest first")
        XCTAssertEqual(FamilyRules.familyContext(contexts)?.ownerId, "f1", "The first: the one Family routes act on without Impo-Owner")
        XCTAssertEqual(FamilyRules.restoredOwner(saved: "f2", contexts: contexts), "f2")
        XCTAssertTrue(FamilyRules.mayJoin(inFamily: false, canCreate: false))
        XCTAssertFalse(FamilyRules.mayJoin(inFamily: true, canCreate: false), "Everyone else is in one Family")
        XCTAssertTrue(FamilyRules.mayJoin(inFamily: true, canCreate: true), "A super admin may be in several")
    }

    func testRestoredOwnerNeedsTheServersList() {
        let contexts = [OwnerContext(ownerId: "u1", kind: "personal", name: "Personal"),
                        OwnerContext(ownerId: familyID, kind: "family", name: "The Smiths", role: "owner")]
        XCTAssertEqual(FamilyRules.restoredOwner(saved: familyID.uppercased(), contexts: contexts), familyID)
        XCTAssertNil(FamilyRules.restoredOwner(saved: familyID, contexts: [contexts[0]]), "A Family no longer listed falls back to Personal")
        XCTAssertNil(FamilyRules.restoredOwner(saved: "u1", contexts: contexts), "Personal is nil: no header")
        XCTAssertNil(FamilyRules.restoredOwner(saved: nil, contexts: contexts))
    }

    func testATappedAlertSwitchesToItsContextFirst() {
        let contexts = [OwnerContext(ownerId: "u1", kind: "personal", name: "Personal"),
                        OwnerContext(ownerId: familyID, kind: "family", name: "The Smiths", role: "member")]
        XCTAssertEqual(FamilyRules.pushContext(routeOwner: nil, activeOwner: familyID, contexts: nil), .current, "An older server's alert opens where the app is")
        XCTAssertEqual(FamilyRules.pushContext(routeOwner: familyID.uppercased(), activeOwner: familyID, contexts: nil), .current)
        XCTAssertEqual(FamilyRules.pushContext(routeOwner: familyID, activeOwner: nil, contexts: nil), .waiting)
        XCTAssertEqual(FamilyRules.pushContext(routeOwner: familyID, activeOwner: nil, contexts: contexts), .switchTo(familyID))
        XCTAssertEqual(FamilyRules.pushContext(routeOwner: "u1", activeOwner: familyID, contexts: contexts), .switchTo(nil))
        XCTAssertEqual(FamilyRules.pushContext(routeOwner: "u1", activeOwner: nil, contexts: contexts), .current)
        XCTAssertEqual(FamilyRules.pushContext(routeOwner: familyID, activeOwner: nil, contexts: [contexts[0]]), .unavailable,
                       "A Family alert that is no longer available opens nothing")
    }


    func testFamilyRoutesUseTheContractShapes() async throws {
        let (api, session) = client()
        defer { session.invalidateAndCancel() }
        let family = #"{"id":"\#(familyID)","name":"The Smiths","role":"owner","owner":{"userId":"u1","name":"Ada","imageUrl":null,"self":true},"members":1,"pending":0,"createdAt":"2026-11-11T10:00:00Z"}"#

        FamilyProtocol.respond(#"{"family":null,"canCreate":true}"#)
        let none = try await api.familyState()
        XCTAssertEqual(none, FamilyState(family: nil, canCreate: true))
        FamilyProtocol.respond(#"{"family":null}"#)
        let invitee = try await api.familyState()
        XCTAssertFalse(invitee.canCreate, "Only a super admin sees Create (absent means no)")
        FamilyProtocol.respond(#"{"family":\#(family),"canCreate":true}"#)
        let admin = try await api.owner(familyID).familyState()
        XCTAssertTrue(admin.canCreate, "A super admin may create another Family while in one")
        XCTAssertEqual(FamilyProtocol.requests.last?.owner, familyID, "A Family read names the Family it is for")

        FamilyProtocol.respond(#"{"family":\#(family)}"#, status: 201)
        let created = try await api.createFamily(name: "The Smiths")
        XCTAssertEqual(FamilyProtocol.requests.last?.method, "POST")
        XCTAssertEqual(FamilyProtocol.requests.last?.body, ["name": "The Smiths"])
        XCTAssertTrue(created.isFamilyOwner)
        XCTAssertTrue(created.sharesLocation, "absent: a server from before the sharing switch")
        let notSharing = try JSONDecoder().decode(Family.self, from: Data((String(family.dropLast()) + #","sharesLocation":false}"#).utf8))
        XCTAssertFalse(notSharing.sharesLocation)
        XCTAssertTrue(created.owner.isSelf)

        FamilyProtocol.respond(#"{"family":\#(family)}"#)
        _ = try await api.renameFamily(name: "Smiths")
        XCTAssertEqual(FamilyProtocol.requests.last?.method, "PATCH")

        FamilyProtocol.respond(#"{"status":"dissolving"}"#, status: 202)
        try await api.dissolveFamily()
        XCTAssertEqual(FamilyProtocol.requests.last?.method, "DELETE")
        XCTAssertEqual(FamilyProtocol.requests.last?.body, ["confirm": true], "Dissolve always carries the explicit confirmation")
        FamilyProtocol.respond(#"{"error":{"code":"not_found","message":"No Family.","retryable":false}}"#, status: 404)
        try await api.dissolveFamily()  // a repeat after the dissolve finished is done, not an error

        FamilyProtocol.respond(#"{"status":"left"}"#)
        try await api.leaveFamily()
        XCTAssertEqual(FamilyProtocol.requests.last?.path, "/api/v1/family/leave")

        FamilyProtocol.respond(#"{"member":{"id":"i1","status":"pending","role":"member","person":null,"contact":null,"invitedAt":"2026-11-11T10:00:00Z","joinedAt":null,"expiresAt":"2026-11-25T10:00:00Z"},"code":{"value":"ABCD-EF23","expiresAt":"2026-11-25T10:00:00Z"}}"#, status: 201)
        let made = try await api.createFamilyInvite()
        let invited = made.member
        XCTAssertEqual(FamilyProtocol.requests.last?.body, [:], "An invite is only a code: no email is sent")
        XCTAssertEqual(made.code?.value, "ABCD-EF23")
        XCTAssertTrue(invited.isPending)
        XCTAssertEqual(invited.title, "Invite with a code")
        XCTAssertEqual(FamilyText.roleLabel(invited), "Invited")

        FamilyProtocol.respond(#"{"status":"removed"}"#)
        try await api.removeFamilyMember(id: "i1")
        XCTAssertEqual(FamilyProtocol.requests.last?.path, "/api/v1/family/members/i1")
        XCTAssertEqual(FamilyProtocol.requests.last?.method, "DELETE")

        FamilyProtocol.respond(#"{"invites":[{"id":"inv1","family":{"name":"The Smiths"},"from":{"userId":"u1","name":"Ada","imageUrl":null,"self":false},"invitedAt":"2026-11-11T10:00:00Z","expiresAt":"2026-11-25T10:00:00Z"}]}"#)
        let invites = try await api.familyInvites()
        XCTAssertEqual(invites.map(FamilyText.invitedBy), ["Ada invited you to The Smiths"])

        FamilyProtocol.respond(#"{"family":\#(family)}"#)
        _ = try await api.acceptFamilyInvite(id: "inv1")
        XCTAssertEqual(FamilyProtocol.requests.last?.path, "/api/v1/family/invites/inv1/accept")
        FamilyProtocol.respond(#"{"status":"declined"}"#)
        try await api.declineFamilyInvite(id: "inv1")
        XCTAssertEqual(FamilyProtocol.requests.last?.path, "/api/v1/family/invites/inv1/decline")

        FamilyProtocol.respond(#"{"gadget":{"pairingId":"p1","nodeId":"desk","name":"Desk","online":true}}"#)
        let moved = try await api.moveGadget(pairingId: "p1", toOwner: familyID)
        XCTAssertEqual(moved.pairingId, "p1")
        XCTAssertEqual(FamilyProtocol.requests.last?.body, ["ownerId": familyID])
        XCTAssertNil(FamilyProtocol.requests.last?.owner, "Move to Family is called from Personal")
    }

    func testMembersDecodeTolerantly() throws {
        let members = try JSONDecoder().decode([FamilyMember].self, from: Data(#"""
        [{"id":"o","status":"active","role":"owner","person":{"userId":"u1","name":"","self":true},"contact":null,"invitedAt":null,"joinedAt":"2026-11-11T10:00:00Z"},
         {"id":"m","status":"active","role":"member","person":{"userId":"u2","name":"Bob","imageUrl":"https://img.invalid/b.png","self":false}},
         {"id":"p","status":"pending","contact":"ca•••@example.com"}]
        """#.utf8))
        XCTAssertEqual(members.map(\.title), ["Impo user", "Bob", "ca•••@example.com"])
        XCTAssertEqual(members.map(FamilyText.roleLabel), ["Group owner", "Member", "Invited"])
        XCTAssertEqual(members[1].person?.imageUrl, "https://img.invalid/b.png")
    }


    func testOnlyTheFamilyOwnerManagesMembershipAndOnlyMembersLeave() throws {
        let ada = FamilyPerson(userId: "u1", name: "Ada", isSelf: true)
        let owner = Family(id: familyID, name: "The Smiths", role: "owner", owner: ada)
        let member = Family(id: familyID, name: "The Smiths", role: "member", owner: FamilyPerson(userId: "u1", name: "Ada"))
        let ownerRow = FamilyMember(id: "o", status: "active", role: "owner", person: ada)
        let bob = FamilyMember(id: "m", status: "active", person: FamilyPerson(userId: "u2", name: "Bob"))
        let invite = FamilyMember(id: "i", status: "pending", contact: "c•••@example.com")

        XCTAssertTrue(FamilyRules.canInvite(owner), "Only the Family owner invites"); XCTAssertFalse(FamilyRules.canInvite(member)); XCTAssertFalse(FamilyRules.canInvite(nil))
        XCTAssertTrue(FamilyRules.canRemove(bob, in: owner)); XCTAssertTrue(FamilyRules.canRemove(invite, in: owner))
        XCTAssertFalse(FamilyRules.canRemove(ownerRow, in: owner), "Nobody removes the Family owner")
        XCTAssertFalse(FamilyRules.canRemove(bob, in: member))
        XCTAssertFalse(FamilyRules.canLeave(owner), "The Family owner dissolves instead")
        XCTAssertTrue(FamilyRules.canLeave(member))
        XCTAssertTrue(FamilyRules.canDissolve(owner)); XCTAssertFalse(FamilyRules.canDissolve(member))
        XCTAssertEqual(FamilyRules.seatsLeft([ownerRow, bob, invite]), 8, "The Family owner is not counted")
    }

    func testNameAndEmailValidationMatchesTheServer() {
        XCTAssertEqual(FamilyRules.validName("  The Smiths "), "The Smiths")
        XCTAssertNil(FamilyRules.validName("   "))
        XCTAssertNil(FamilyRules.validName(String(repeating: "a", count: 61)))
        XCTAssertNotNil(FamilyRules.validName(String(repeating: "a", count: 60)))
        XCTAssertNil(FamilyRules.validName("a\u{0}b"))
    }

    func testErrorsUseFamilyCopy() {
        func api(_ code: String, _ status: Int = 409) -> InstantAPIError {
            InstantAPIError(statusCode: status, code: code, message: "", retryable: false, requestId: nil)
        }
        XCTAssertEqual(FamilyText.message(for: api("member_limit")), "A group can have up to 10 members and invites.")
        XCTAssertEqual(FamilyText.message(for: api("already_in_family")), "You're already in a group. Leave it before you join another.")
        XCTAssertEqual(FamilyText.message(for: api("family_owner")), "You own a group. Delete it in Settings > Group before you delete your account.")
        XCTAssertEqual(FamilyText.message(for: URLError(.notConnectedToInternet)), "Couldn't reach Impo. Check your connection and try again.")
        XCTAssertEqual(FamilyText.message(for: api("something_new")), "Something went wrong. Please try again.")
    }

    // MARK: Authorship, push, sync

    func testARewindNamesWhoRecordedItOnlyForSomeoneElse() {
        XCTAssertEqual(FamilyText.recordedBy(MessageAuthor(name: "Bob", isSelf: false, kind: "member", userId: "u")), "Recorded by Bob")
        XCTAssertEqual(FamilyText.recordedBy(MessageAuthor(name: "Kitchen", isSelf: false, kind: "gadget", pairingId: "p")), "Recorded by Kitchen")
        XCTAssertNil(FamilyText.recordedBy(MessageAuthor(name: "Ada", isSelf: true, kind: "member", userId: "a")), "the reader's own Rewind")
        XCTAssertNil(FamilyText.recordedBy(nil), "Personal has no author")
    }

    func testAuthorsDecodeForMembersGadgetsAndFormerMembers() throws {
        let member = try JSONDecoder().decode(MessageAuthor.self, from: Data(#"{"kind":"member","userId":"u2","name":"Bob","imageUrl":"https://img.invalid/b.png","self":false}"#.utf8))
        XCTAssertFalse(member.isSelf); XCTAssertFalse(member.isGadget); XCTAssertEqual(member.userId, "u2")
        let gadget = try JSONDecoder().decode(MessageAuthor.self, from: Data(#"{"kind":"gadget","pairingId":"p1","name":"Kitchen","self":false}"#.utf8))
        XCTAssertTrue(gadget.isGadget); XCTAssertEqual(gadget.pairingId, "p1")
        let former = try JSONDecoder().decode(MessageAuthor.self, from: Data(#"{"kind":"member","userId":null,"name":"Former member","imageUrl":null,"self":false}"#.utf8))
        XCTAssertNil(former.userId); XCTAssertEqual(former.name, FamilyText.formerMember)
        // Cached messages keep their author.
        XCTAssertEqual(try JSONDecoder().decode(MessageAuthor.self, from: JSONEncoder().encode(member)), member)

        let task = try JSONDecoder().decode(TaskSummary.self, from: Data(#"{"taskId":"t","conversationId":"c","title":"Plan","status":"completed","createdAt":"2026-11-11T10:00:00Z","author":{"kind":"member","userId":"u2","name":"Bob","self":false}}"#.utf8))
        XCTAssertEqual(task.author?.name, "Bob")
        let personal = try JSONDecoder().decode(TaskSummary.self, from: Data(#"{"taskId":"t","conversationId":"c","title":"Plan","status":"completed","createdAt":"2026-11-11T10:00:00Z"}"#.utf8))
        XCTAssertNil(personal.author, "Personal has no author labels")
    }

    func testPushCarriesItsOwnerAndTheFamilyCategory() {
        let base = ["version": "1", "eventId": UUID().uuidString, "registrationId": UUID().uuidString, "targetId": UUID().uuidString,
                    "expiresAt": "2099-01-01T00:00:00.000Z"]
        var family = base; family["category"] = "family"; family["ownerId"] = familyID
        let route = PushRoute(data: family)
        XCTAssertEqual(route?.category, .family)
        XCTAssertEqual(route?.ownerId, familyID)
        XCTAssertTrue(NotificationCategory.family.showsInForeground)
        var older = base; older["category"] = "chat"
        XCTAssertNil(PushRoute(data: older)?.ownerId)
        var bad = older; bad["ownerId"] = "not-a-uuid"
        XCTAssertNil(PushRoute(data: bad)?.ownerId)
        let preferences = try? JSONDecoder().decode(NotificationPreferences.self, from: Data(#"{"chat":true,"tasks":true,"brief":true}"#.utf8))
        XCTAssertEqual(preferences?.family, true, "An older server's settings keep Family alerts on")
    }
}

private final class FamilyProtocol: URLProtocol, @unchecked Sendable {
    struct Seen { let method: String; let path: String; let owner: String?; let body: NSDictionary? }
    nonisolated(unsafe) static var requests: [Seen] = []
    nonisolated(unsafe) static var next: (status: Int, body: String) = (200, "{}")
    static func respond(_ body: String, status: Int = 200) { next = (status, body) }
    static func reset() { requests = []; next = (200, "{}") }

    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "family.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        var data = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable {
                let count = stream.read(&buffer, maxLength: buffer.count)
                guard count > 0 else { break }
                data.append(buffer, count: count)
            }
        }
        let body = (try? JSONSerialization.jsonObject(with: data)) as? NSDictionary
        Self.requests.append(Seen(method: request.httpMethod ?? "GET", path: request.url?.path ?? "",
                                  owner: request.value(forHTTPHeaderField: "Impo-Owner"), body: body))
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: Self.next.status, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(Self.next.body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
