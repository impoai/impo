import Foundation
import XCTest
@testable import InstantClient

/// contracts/family-everyday.md: albums, plans and invite codes on the wire, and the code rules the join screen uses.
final class FamilyEverydayTests: XCTestCase {
    override func tearDown() { EverydayProtocol.reset(); super.tearDown() }

    private func client(owner: String? = nil) -> (InstantClient, URLSession) {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [EverydayProtocol.self]
        let session = URLSession(configuration: config)
        return (InstantClient(baseURL: URL(string: "https://everyday.invalid")!, bearerToken: "fixture", session: session, ownerID: owner), session)
    }

    private let photoJSON = #"{"id":"p1","albumId":"a1","author":{"kind":"member","userId":"u2","name":"Lin","imageUrl":null,"self":false},"image":{"fileId":"upload_i1","width":2048,"height":1536,"mediaType":"image/jpeg"},"thumbnail":{"fileId":"upload_t1","width":640,"height":480,"mediaType":"image/jpeg"},"takenAt":"2026-11-01T10:00:00.000Z","createdAt":"2026-11-02T10:00:00.000Z","loves":1,"lovedBy":[{"userId":"u1","name":"Me","imageUrl":null,"self":true}],"comments":2}"#

    func testAlbumsDecodeAuthorsPhotosAndLoves() async throws {
        let (api, session) = client()
        defer { session.invalidateAndCancel() }
        EverydayProtocol.respond(#"{"albums":[{"id":"a1","title":"Garden","note":null,"author":{"kind":"former"},"createdAt":"x","updatedAt":"y","photoCount":1,"cover":\#(photoJSON),"previews":[\#(photoJSON)],"loves":1,"comments":2,"lovedBySelf":1,"commentedBySelf":0}]}"#)
        let albums = try await api.familyAlbums()
        XCTAssertEqual(EverydayProtocol.requests.last?.path, "/api/v1/family/albums")
        XCTAssertNil(EverydayProtocol.requests.last?.owner, "Family content routes need no Impo-Owner")
        XCTAssertEqual(albums.first?.author.name, FamilyText.formerMember, "a deleted account shows as Former member")
        XCTAssertEqual(albums.first?.cover?.author.name, "Lin")
        XCTAssertTrue(albums.first?.cover?.lovedBySelf == true)
        XCTAssertEqual(albums.first?.cover?.thumbnail.width, 640)
    }

    func testSharingSendsEveryPhotoFieldAndTheRetryIsTheSameBody() async throws {
        let (api, session) = client()
        defer { session.invalidateAndCancel() }
        EverydayProtocol.respond(#"{"album":{"id":"a1","title":"Garden","author":{"kind":"member","name":"Me","self":true},"createdAt":"x","updatedAt":"y","photoCount":1,"previews":[],"loves":0,"comments":0,"lovedBySelf":0,"commentedBySelf":0}}"#, status: 201)
        let taken = Date(timeIntervalSince1970: 1_762_000_000)
        let photo = FamilyPhotoInput(id: "p1", imageId: "i1", thumbnailId: "t1", width: 2048, height: 1536, thumbnailWidth: 640, thumbnailHeight: 480, takenAt: taken)
        _ = try await api.createFamilyAlbum(id: "a1", title: "Garden", note: nil, photos: [photo])
        _ = try await api.createFamilyAlbum(id: "a1", title: "Garden", note: nil, photos: [photo])
        let first = EverydayProtocol.requests[0], second = EverydayProtocol.requests[1]
        XCTAssertEqual(first.method, "POST"); XCTAssertEqual(first.path, "/api/v1/family/albums")
        XCTAssertEqual(first.body, second.body, "a retry repeats the same ids and fields")
        let sent = (first.body?["photos"] as? [NSDictionary])?.first
        XCTAssertEqual(sent?["thumbnailWidth"] as? Int, 640); XCTAssertEqual(sent?["thumbnailHeight"] as? Int, 480)
        XCTAssertEqual(sent?["takenAt"] as? String, FamilyDates.string(taken))
        XCTAssertNil(first.body?["note"], "an empty note is not sent")
        XCTAssertNil(first.body?["authorUserId"], "the server takes the author from the session")
    }

    func testLovesCommentsAndPlansUseTheirRoutes() async throws {
        let (api, session) = client()
        defer { session.invalidateAndCancel() }
        EverydayProtocol.respond(#"{"photo":\#(photoJSON)}"#)
        _ = try await api.setFamilyPhotoLove("p1", loved: true)
        XCTAssertEqual(EverydayProtocol.requests.last.map { "\($0.method) \($0.path)" }, "PUT /api/v1/family/photos/p1/love")
        _ = try await api.setFamilyPhotoLove("p1", loved: false)
        XCTAssertEqual(EverydayProtocol.requests.last.map { "\($0.method) \($0.path)" }, "DELETE /api/v1/family/photos/p1/love")

        EverydayProtocol.respond(#"{"comment":{"id":"c1","photoId":"p1","author":{"kind":"member","name":"Me","self":true},"text":"Lovely","createdAt":"x"}}"#, status: 201)
        let comment = try await api.postFamilyComment(photoId: "p1", id: "c1", text: "Lovely")
        XCTAssertTrue(comment.author.isSelf)
        XCTAssertEqual(EverydayProtocol.requests.last?.body?["id"] as? String, "c1")

        EverydayProtocol.respond(#"{"plan":{"id":"pl1","title":"Dinner","startsAt":"2026-11-16T10:00:00.000Z","allDay":false,"timeZone":"Asia/Shanghai","place":null,"note":null,"author":{"kind":"member","name":"Me","self":true},"createdAt":"x","updatedAt":"y","answers":[{"person":{"userId":"u2","name":"Lin","self":false},"answer":"going","at":"z"}],"selfAnswer":null}}"#)
        let plan = try await api.answerFamilyPlan("pl1", answer: .notGoing)
        XCTAssertEqual(EverydayProtocol.requests.last?.body?["answer"] as? String, "not_going")
        XCTAssertEqual(plan.going.map(\.name), ["Lin"])
        XCTAssertNotNil(plan.startDate)
        _ = try await api.answerFamilyPlan("pl1", answer: nil)
        XCTAssertEqual(EverydayProtocol.requests.last?.method, "DELETE")
        _ = try await api.createFamilyPlan(FamilyPlanInput(id: "pl2", title: "Walk", startsAt: Date(), timeZone: "UTC", place: ""))
        XCTAssertNil(EverydayProtocol.requests.last?.body?["place"], "an empty place is not sent")
        XCTAssertEqual(EverydayProtocol.requests.last?.body?["allDay"] as? Bool, false)
    }

    func testOwnerReadsCreatesAndResetsTheGroupCode() async throws {
        let (api, session) = client(owner: "f1")
        defer { session.invalidateAndCancel() }
        let code = GroupCode(value: "ABCD-EF23", link: "https://impo.ai/join/ABCD-EF23", expiresAt: "2026-12-10T10:00:00Z")
        let reply = #"{"code":{"value":"\#(code.value)","link":"\#(code.link)","expiresAt":"\#(code.expiresAt)"}}"#
        EverydayProtocol.script = [.reply(200, #"{"code":null}"#), .reply(200, reply), .reply(200, reply), .reply(200, reply),
                                   .reply(200, #"{"code":{"value":"WXYZ-2345","link":"https://impo.ai/join/WXYZ-2345","expiresAt":"2026-12-11T10:00:00Z"}}"#)]

        let missing = try await api.familyCode()
        let created = try await api.createFamilyCode()
        let reopened = try await api.createFamilyCode()
        let read = try await api.familyCode()
        let reset = try await api.resetFamilyCode()

        XCTAssertNil(missing)
        XCTAssertEqual(created, code)
        XCTAssertEqual(reopened, code)
        XCTAssertEqual(read, code)
        XCTAssertEqual(reset.value, "WXYZ-2345")
        XCTAssertEqual(reset.link, "https://impo.ai/join/WXYZ-2345")
        XCTAssertEqual(EverydayProtocol.requests.map { "\($0.method) \($0.path)" }, [
            "GET /api/v1/family/code", "POST /api/v1/family/code", "POST /api/v1/family/code",
            "GET /api/v1/family/code", "POST /api/v1/family/code/reset"
        ])
        for request in EverydayProtocol.requests {
            XCTAssertEqual(request.owner, "f1")
            XCTAssertEqual(request.authorization, "Bearer fixture")
            if request.method == "POST" { XCTAssertEqual(request.body, NSDictionary()) }
            else { XCTAssertNil(request.body) }
        }

        EverydayProtocol.respond(#"{"error":{"code":"family_owner_only","message":"Owner only.","retryable":false}}"#, status: 403)
        do {
            _ = try await api.createFamilyCode()
            XCTFail("Expected 403")
        } catch let error as InstantAPIError {
            XCTAssertEqual(error.code, "family_owner_only")
            XCTAssertEqual(FamilyText.message(for: error), "Owner only.")
        }
    }

    func testTheCodeCheckSendsNoAccountAndRedeemDoes() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [EverydayProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        EverydayProtocol.respond(#"{"invite":{"family":{"name":"The Lins","people":[{"name":"Mei","imageUrl":null}]},"from":{"userId":"u1","name":"Mei","self":false},"expiresAt":"2026-11-28T00:00:00.000Z"}}"#)
        let invite = try await InstantClient.checkInviteCode("ABCD-EF23", baseURL: URL(string: "https://everyday.invalid")!, session: session)
        XCTAssertEqual(invite.family.name, "The Lins")
        XCTAssertEqual(invite.family.people.map(\.name), ["Mei"])
        XCTAssertEqual(invite.from.name, "Mei")
        XCTAssertEqual(invite.expiresAt, "2026-11-28T00:00:00.000Z")
        XCTAssertNil(EverydayProtocol.requests.last?.authorization, "a check before sign-in carries no token")
        XCTAssertEqual(EverydayProtocol.requests.last?.body?["code"] as? String, "ABCD-EF23")

        EverydayProtocol.respond(#"{"error":{"code":"code_not_found","message":"No.","retryable":false}}"#, status: 404)
        do { _ = try await InstantClient.checkInviteCode("ABCD-EF23", baseURL: URL(string: "https://everyday.invalid")!, session: session); XCTFail("Expected 404") }
        catch let error as InstantAPIError { XCTAssertEqual(error.code, "code_not_found"); XCTAssertTrue(FamilyEverydayRules.message(for: error).contains("doesn't match")) }

        let (api, signedIn) = client()
        defer { signedIn.invalidateAndCancel() }
        EverydayProtocol.respond(#"{"family":{"id":"f1","name":"The Lins","role":"member","owner":{"userId":"u1","name":"Mei","self":false},"members":2,"pending":0}}"#)
        let family = try await api.redeemInviteCode("ABCD-EF23")
        XCTAssertEqual(family.name, "The Lins")
        XCTAssertEqual(EverydayProtocol.requests.last?.authorization, "Bearer fixture")

        XCTAssertFalse(family.sharesLocation)
        EverydayProtocol.respond(#"{"error":{"code":"member_limit","message":"The group is full.","retryable":false}}"#, status: 409)
        do {
            _ = try await api.redeemInviteCode("ABCD-EF23")
            XCTFail("Expected 409")
        } catch let error as InstantAPIError {
            XCTAssertEqual(error.statusCode, 409)
            XCTAssertEqual(FamilyEverydayRules.message(for: error, invite: invite), "The Lins is full. Ask Mei to make room.")
        }
    }

    func testCopiedInviteHintDetectsEachChangeWithoutReadingText() {
        var hint = CopiedInviteLinkHint()
        XCTAssertTrue(hint.begin(change: 7))
        hint.detected(change: 7, hasLink: true)
        XCTAssertTrue(hint.hasLink)
        XCTAssertFalse(hint.begin(change: 7))
        XCTAssertTrue(hint.begin(change: 8))
        hint.detected(change: 7, hasLink: true)
        XCTAssertFalse(hint.hasLink, "stale detection cannot restore an old hint")
        hint.detected(change: 8, hasLink: false)
        XCTAssertFalse(hint.hasLink)
        XCTAssertTrue(hint.begin(change: 9))
        hint.detected(change: 9, hasLink: true)
        XCTAssertTrue(hint.hasLink)
        XCTAssertTrue(hint.offers)
    }

    func testCopiedInviteHintIsOfferedUntilClosedAndSkipsTheAppsOwnCopies() {
        var hint = CopiedInviteLinkHint()
        XCTAssertFalse(hint.offers)
        hint.close()
        XCTAssertNil(hint.handled, "nothing detected yet, nothing to close")

        XCTAssertTrue(hint.begin(change: 3))
        hint.detected(change: 3, hasLink: true)
        XCTAssertTrue(hint.offers)
        hint.leaving(change: 3)
        XCTAssertTrue(hint.offers, "leaving with the same clipboard keeps the offer for the next return")
        hint.close()
        XCTAssertFalse(hint.offers)
        XCTAssertEqual(hint.handled, 3)
        XCTAssertFalse(hint.begin(change: 3))

        var relaunched = CopiedInviteLinkHint(handled: 3)
        XCTAssertFalse(relaunched.begin(change: 3), "a closed copy is not offered after a relaunch")
        relaunched.detected(change: 3, hasLink: true)
        XCTAssertFalse(relaunched.offers)

        XCTAssertTrue(relaunched.begin(change: 4))
        relaunched.detected(change: 4, hasLink: true)
        XCTAssertTrue(relaunched.offers, "a new copy from another app is offered")

        var own = CopiedInviteLinkHint()
        XCTAssertTrue(own.begin(change: 10))
        own.detected(change: 10, hasLink: false)
        own.leaving(change: 11)
        XCTAssertEqual(own.handled, 11, "a copy made while the app was in front is the app's own")
        XCTAssertFalse(own.begin(change: 11))
        own.detected(change: 11, hasLink: true)
        XCTAssertFalse(own.offers)
        XCTAssertTrue(own.begin(change: 12))
        own.detected(change: 12, hasLink: true)
        XCTAssertTrue(own.offers)
    }

    func testInviteLinksAndCopiedInvites() throws {
        XCTAssertEqual(FamilyEverydayRules.inviteLink("abcdef23"), "https://impo.ai/join/ABCD-EF23")
        for (link, code) in [("https://impo.ai/join/ABCD-EF23", "ABCD-EF23"), ("https://impo.ai/join/abcdef23/", "ABCD-EF23"),
                             ("https://www.impo.ai/join/ABCD-EF23?x=1", "ABCD-EF23"), ("ai.impo://join?code=abcd-ef23", "ABCD-EF23")] {
            XCTAssertEqual(FamilyEverydayRules.inviteCode(in: try XCTUnwrap(URL(string: link))), code, link)
        }
        for link in ["https://impo.ai/join/ABCD-EF21", "https://impo.ai/app/join/ABCD-EF23", "http://impo.ai/join/ABCD-EF23",
                     "https://evil.example/join/ABCD-EF23", "ai.impo://share?code=ABCD-EF23", "ai.impo://join"] {
            XCTAssertNil(FamilyEverydayRules.inviteCode(in: try XCTUnwrap(URL(string: link))), link)
        }
        let code = GroupCode(value: "WXYZ-2345", link: "https://impo.ai/join/WXYZ-2345", expiresAt: "2026-12-10T10:00:00Z")
        let message = FamilyText.inviteMessage(family: "The Smiths", code: code)
        XCTAssertEqual(message, "Download or open Impo\nhttps://impo.ai/join/WXYZ-2345\nJoin “The Smiths” with code WXYZ-2345")
        XCTAssertEqual(FamilyEverydayRules.copiedInvite(message), "WXYZ-2345", "the shared message")
        XCTAssertEqual(FamilyEverydayRules.copiedInvite("Impo 邀请码 WXYZ-2345 https://impo.ai/join/WXYZ-2345"), "WXYZ-2345", "the page's Copy invite")
        XCTAssertEqual(FamilyEverydayRules.copiedInvite("Impo invite code WXYZ-2345"), "WXYZ-2345", "a code with Impo and no link")
        XCTAssertNil(FamilyEverydayRules.copiedInvite("WXYZ-2345"), "a bare code needs the join screen's Paste")
        XCTAssertNil(FamilyEverydayRules.copiedInvite("Impo: buy a BACKPACK today https://shop.example/x"), "ordinary words are no code")
        XCTAssertNil(FamilyEverydayRules.copiedInvite("impo wxyz-2345"), "a copied code is written in capitals")
    }

    func testCodeRules() {
        XCTAssertEqual(FamilyEverydayRules.normalizedCode(" abcd ef23 "), "ABCD-EF23")
        XCTAssertEqual(FamilyEverydayRules.normalizedCode("ABCDEF23"), "ABCD-EF23")
        XCTAssertNil(FamilyEverydayRules.normalizedCode("ABCD-EF2"), "too short")
        XCTAssertNil(FamilyEverydayRules.normalizedCode("ABCD-EF21"), "1 is not in the alphabet")
        XCTAssertNil(FamilyEverydayRules.normalizedCode("ABCD-EFO3"), "O is not in the alphabet")
        XCTAssertEqual(FamilyEverydayRules.codeFieldText("abcde"), "ABCD-E")
        XCTAssertEqual(FamilyEverydayRules.codeFieldText("ab-cd-ef-23-99"), "ABCD-EF23")
        XCTAssertEqual(FamilyEverydayRules.codeFieldEdit(previous: "", "Join my group on Impo with code ABCD-EF23 at impo.ai"), "ABCD-EF23")
        XCTAssertEqual(FamilyEverydayRules.codeFieldEdit(previous: "", "Join me: https://impo.ai/join/WXYZ-2345"), "WXYZ-2345")
        XCTAssertEqual(FamilyEverydayRules.codeFieldEdit(previous: "ABCD-EF2", "ABCD-EF23"), "ABCD-EF23")
        XCTAssertEqual(FamilyEverydayRules.codeFieldEdit(previous: "", "MPNV"), "MPNV")
        XCTAssertEqual(FamilyEverydayRules.codeIn("Mei invited you. Your code: ABCD-EF23."), "ABCD-EF23")
        XCTAssertNil(FamilyEverydayRules.codeIn("No code here, just words."))
        XCTAssertFalse(FamilyEverydayRules.showsOwnTools(onboarded: false), "joining a Family alone never shows own tools")
        XCTAssertTrue(FamilyEverydayRules.showsOwnTools(onboarded: true))
        XCTAssertNil(FamilyEverydayRules.validTitle("  "))
        XCTAssertEqual(FamilyEverydayRules.validTitle(" Garden "), "Garden")
        XCTAssertNil(FamilyEverydayRules.validTitle(String(repeating: "x", count: 81)))
    }


    private let albumJSON = #"{"id":"a1","title":"Garden","author":{"kind":"member","name":"Me","self":true},"createdAt":"x","updatedAt":"y","photoCount":1,"previews":[],"loves":0,"comments":0,"lovedBySelf":0,"commentedBySelf":0}"#
    private var payload: FamilySharePayload {
        FamilySharePayload(target: .newAlbum(id: "a1", title: "Garden", note: nil),
                           photos: [FamilyPhotoInput(id: "p1", imageId: "i1", thumbnailId: "t1", width: 2048, height: 1536, thumbnailWidth: 640, thumbnailHeight: 480, takenAt: nil)])
    }

    /// The server made the album but its answer was lost: the client must not say nothing was shared. A check
    /// finds the album, and a retry sends the very same request, which the server answers with that album.
    func testAPublishWhoseAnswerWasLostIsUnknownThenConfirmedAndRetriedOnce() async throws {
        let (api, session) = client(owner: "f1")
        defer { session.invalidateAndCancel() }
        EverydayProtocol.script = [.drop, .reply(200, #"{"album":\#(albumJSON),"photos":[\#(photoJSON)]}"#), .reply(200, #"{"album":\#(albumJSON)}"#)]
        var history = FamilySharePublishHistory(payload: payload)
        history.record(await FamilySharePublisher.publish(payload, api: api))
        XCTAssertEqual(history.state, .unconfirmed(lastRefusal: nil), "no answer: the photos may already be shared")
        let sent = EverydayProtocol.requests[0]
        XCTAssertEqual(sent.owner, "f1", "every Family request is pinned to the Family it was made for")

        let check = await FamilySharePublisher.confirm(payload, api: api)
        guard case .shared(let album, let photos) = check else { return XCTFail("the check finds every photo") }
        XCTAssertEqual(album.id, "a1"); XCTAssertEqual(photos?.map(\.id), ["p1"])
        XCTAssertEqual(EverydayProtocol.requests[1].path, "/api/v1/family/albums/a1")

        guard case .shared = await FamilySharePublisher.publish(payload, api: api) else { return XCTFail("the retry returns the same album") }
        XCTAssertEqual(EverydayProtocol.requests[2].body, sent.body, "the retry sends exactly the first request")
        XCTAssertEqual(EverydayProtocol.requests[2].path, sent.path)
        history.record(check)
        guard case .shared = history.state else { return XCTFail("settled as shared") }
    }

    /// The original publish is still in the server's transaction when the check reads: the check sees no album
    /// (404), then the original commits. The check must not settle the share as not shared.
    func testACheckThatFindsNothingBeforeADelayedCommitStaysUnknown() async throws {
        let (api, session) = client(owner: "f1")
        defer { session.invalidateAndCancel() }
        EverydayProtocol.script = [.drop,
                                   .reply(404, #"{"error":{"code":"not_found","message":"No.","retryable":false}}"#),
                                   .reply(200, #"{"album":\#(albumJSON),"photos":[]}"#),
                                   .reply(200, #"{"album":\#(albumJSON),"photos":[\#(photoJSON)]}"#)]
        var history = FamilySharePublishHistory(payload: payload)
        history.record(await FamilySharePublisher.publish(payload, api: api))
        let early = await FamilySharePublisher.confirm(payload, api: api)
        XCTAssertEqual(early, .unknown, "a 404 before the commit proves nothing")
        history.record(early)
        let partial = await FamilySharePublisher.confirm(payload, api: api)
        XCTAssertEqual(partial, .unknown, "an album without the photos proves nothing either")
        history.record(partial)
        XCTAssertEqual(history.state, .unconfirmed(lastRefusal: nil))
        history.record(await FamilySharePublisher.confirm(payload, api: api))
        guard case .shared = history.state else { return XCTFail("the delayed commit is found") }
    }

    /// After an unanswered attempt, a retry refused with 403 (the person lost the Family) says nothing about
    /// the first attempt: the share stays unconfirmed and never shows "Nothing was shared".
    func testARefusedRetryAfterAnUnansweredAttemptStaysUnconfirmed() async throws {
        let (api, session) = client(owner: "f1")
        defer { session.invalidateAndCancel() }
        EverydayProtocol.script = [.drop, .reply(403, #"{"error":{"code":"owner_unavailable","message":"No.","retryable":false}}"#)]
        var history = FamilySharePublishHistory(payload: payload)
        history.record(await FamilySharePublisher.publish(payload, api: api))
        let retry = await FamilySharePublisher.publish(payload, api: api)
        guard case .refused(let error) = retry else { return XCTFail("this attempt was refused") }
        XCTAssertEqual(error.code, "owner_unavailable")
        history.record(retry)
        XCTAssertEqual(history.state, .unconfirmed(lastRefusal: error), "the first attempt may still have shared the photos")
        XCTAssertFalse(history.isSettled)
    }

    /// Only a refusal of the very first attempt settles a share as not shared; a server error never does.
    func testOnlyARefusalOfTheFirstAttemptSettlesNotShared() async throws {
        let (api, session) = client(owner: "f1")
        defer { session.invalidateAndCancel() }
        EverydayProtocol.script = [.reply(409, #"{"error":{"code":"album_full","message":"Full.","retryable":false}}"#),
                                   .reply(503, #"{"error":{"code":"unavailable","message":"Later.","retryable":true}}"#)]
        var refused = FamilySharePublishHistory(payload: payload)
        refused.record(await FamilySharePublisher.publish(payload, api: api))
        guard case .notShared(let error) = refused.state else { return XCTFail("the only attempt was refused") }
        XCTAssertEqual(error.code, "album_full")
        var failed = FamilySharePublishHistory(payload: payload)
        failed.record(await FamilySharePublisher.publish(payload, api: api))
        XCTAssertEqual(failed.state, .unconfirmed(lastRefusal: nil), "a server error may come after the write")
    }

    func testSyncNames() {
        XCTAssertEqual(SyncResource.familyAlbums, "familyAlbums")
        XCTAssertEqual(SyncResource.familyPlans, "familyPlans")
    }
}

private final class EverydayProtocol: URLProtocol, @unchecked Sendable {
    struct Seen { let method: String; let path: String; let owner: String?; let authorization: String?; let body: NSDictionary?; var query: String? = nil }
    nonisolated(unsafe) static var requests: [Seen] = []
    nonisolated(unsafe) static var next: (status: Int, body: String) = (200, "{}")
    /// Answers in order before `next`; `.drop` loses the answer after the request arrived.
    enum Scripted { case reply(Int, String), drop }
    nonisolated(unsafe) static var script: [Scripted] = []
    static func respond(_ body: String, status: Int = 200) { next = (status, body) }
    static func reset() { requests = []; next = (200, "{}"); script = [] }

    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "everyday.invalid" }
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
        Self.requests.append(Seen(method: request.httpMethod ?? "GET", path: request.url?.path ?? "", owner: request.value(forHTTPHeaderField: "Impo-Owner"),
                                  authorization: request.value(forHTTPHeaderField: "Authorization"), body: body, query: request.url?.query))
        var answer = Self.next
        if !Self.script.isEmpty {
            switch Self.script.removeFirst() {
            case .drop: client?.urlProtocol(self, didFailWithError: URLError(.networkConnectionLost)); return
            case .reply(let status, let body): answer = (status, body)
            }
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: answer.status, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(answer.body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

/// contracts/family-everyday.md, Map: the routes, when a phone reports, and where a point shows on the map.
final class FamilyLocationsTests: XCTestCase {
    override func tearDown() { EverydayProtocol.reset(); super.tearDown() }

    private func client() -> (InstantClient, URLSession) {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [EverydayProtocol.self]
        let session = URLSession(configuration: config)
        return (InstantClient(baseURL: URL(string: "https://everyday.invalid")!, bearerToken: "fixture", session: session), session)
    }

    func testManualGroupLocationIsSeparateFromDeviceReports() async throws {
        let (api, session) = client()
        defer { session.invalidateAndCancel() }
        let owner = "7b0f4d36-5b8a-4f53-9d1e-0c4c2b8b9a11"
        EverydayProtocol.respond(#"{"members":[{"person":{"userId":"u1","name":"Lin","self":true},"role":"owner","sharing":false,"locationControl":{"point":null}},{"person":{"userId":"u2","name":"Leo","self":false},"role":"member","sharing":false}]}"#)
        let members = try await api.owner(owner).familyLocations()
        XCTAssertNotNil(members[0].locationControl)
        XCTAssertNil(members[0].location)
        XCTAssertNil(members[1].locationControl)
        let point = try XCTUnwrap(GroupCoordinate("0, -73.1"))
        EverydayProtocol.respond(#"{"point":{"latitude":0,"longitude":-73.1,"at":"2026-12-19T10:00:00.000Z"}}"#)
        let saved = try await api.owner(owner).setFixedGroupLocation(point)
        XCTAssertEqual(saved.point, point)
        let request = try XCTUnwrap(EverydayProtocol.requests.last)
        XCTAssertEqual(request.owner, owner)
        XCTAssertEqual(request.method, "PUT")
        XCTAssertEqual(request.path, "/api/v1/family/locations/fixed")
        XCTAssertEqual(request.body?["point"] as? [String: Double], ["latitude": 0, "longitude": -73.1])
    }

    func testManualGroupCoordinatesRoundTripFromTheDisplayedMap() {
        for (lat, lon) in [(39.99, 116.39), (37.77, -122.42), (-33.87, 151.21)] {
            let shown = FamilyGeo.display(lat, lon)
            let point = GroupCoordinate(displayLatitude: shown.latitude, displayLongitude: shown.longitude)
            XCTAssertEqual(point.latitude, lat, accuracy: 0.000001)
            XCTAssertEqual(point.longitude, lon, accuracy: 0.000001)
            XCTAssertNotNil(GroupCoordinate(point.text))
        }
        for invalid in ["", "1,", "-90.1,0", "0,181", "NaN,0", "0,1,2"] { XCTAssertNil(GroupCoordinate(invalid)) }
    }

    func testLocationsDecodeAndReportsSendEveryField() async throws {
        let (api, session) = client()
        defer { session.invalidateAndCancel() }
        EverydayProtocol.respond(#"{"members":[{"person":{"userId":"u1","name":"Lin","imageUrl":null,"self":true},"role":"owner","sharing":true,"location":{"latitude":39.99,"longitude":116.39,"accuracy":12.5,"at":"2026-11-17T10:00:00.000Z"}},{"person":{"userId":"u2","name":"Dave","imageUrl":null,"self":false},"role":"member","location":null}]}"#)
        let members = try await api.familyLocations()
        XCTAssertEqual(EverydayProtocol.requests.last.map { "\($0.method) \($0.path)" }, "GET /api/v1/family/locations")
        XCTAssertNil(EverydayProtocol.requests.last?.owner, "Family routes need no Impo-Owner")
        XCTAssertEqual(members.map(\.id), ["u1", "u2"])
        XCTAssertTrue(members[0].person.isSelf)
        XCTAssertEqual(members[0].location?.accuracy, 12.5)
        XCTAssertNotNil(members[0].location?.date)
        XCTAssertFalse(members[1].sharing)
        XCTAssertNil(members[1].location)

        EverydayProtocol.respond(#"{"stored":1}"#)
        let at = Date(timeIntervalSince1970: 1_763_000_000)
        let stored = try await api.reportFamilyLocations([FamilyLocationPoint(id: "p1", latitude: 39.99, longitude: 116.39, accuracy: -1, at: at)])
        XCTAssertEqual(stored, 1)
        let sent = (EverydayProtocol.requests.last?.body?["points"] as? [NSDictionary])?.first
        XCTAssertEqual(EverydayProtocol.requests.last?.method, "POST")
        XCTAssertEqual(sent?["id"] as? String, "p1")
        XCTAssertEqual(sent?["latitude"] as? Double, 39.99)
        XCTAssertEqual(sent?["accuracy"] as? Double, 0, "an invalid accuracy is sent as 0, never negative")
        XCTAssertEqual(sent?["at"] as? String, FamilyDates.string(at))
    }

    func testTheQueueReportsOnStartAMoveOnceAMinuteAndEveryFiveMinutes() {
        var queue = FamilyLocationQueue()
        let start = Date(timeIntervalSince1970: 1_763_000_000)
        func point(_ seconds: TimeInterval, north metres: Double = 0, accuracy: Double = 10) -> FamilyLocationPoint {
            FamilyLocationPoint(latitude: 39.99 + metres / 111_195, longitude: 116.39, accuracy: accuracy, at: start.addingTimeInterval(seconds), named: true)
        }
        XCTAssertTrue(queue.offer(point(0)), "the first point")
        XCTAssertFalse(queue.offer(point(30, north: 200)), "a move within a minute waits")
        XCTAssertFalse(queue.offer(point(90, north: 20)), "a small move is not reported")
        XCTAssertTrue(queue.offer(point(120, north: 80)), "a move of 50 m after a minute")
        XCTAssertFalse(queue.offer(point(400, north: 80)), "standing still: less than 5 minutes since the last")
        XCTAssertTrue(queue.offer(point(421, north: 80)), "every 5 minutes, also standing still")
        XCTAssertEqual(queue.pending.count, 3)

        let batch = queue.next
        queue.sent(Array(batch.prefix(2)))
        XCTAssertEqual(queue.pending.map(\.id), [batch[2].id], "only answered points leave")
        for i in 0..<600 { queue.offer(point(1_000 + Double(i) * 300)) }
        XCTAssertEqual(queue.pending.count, FamilyLocationQueue.kept, "the oldest go when sending keeps failing")
        XCTAssertEqual(queue.next.count, FamilyLocationQueue.batch)
        queue.reset()
        XCTAssertTrue(queue.pending.isEmpty)
        XCTAssertTrue(queue.offer(point(0, accuracy: 4000)), "after a reset the next point is a first point again")
        XCTAssertTrue(queue.offer(point(2, north: 30, accuracy: 65)), "a coarse first fix is replaced by the precise one at once")
        XCTAssertFalse(queue.offer(point(3, north: 30, accuracy: 40)), "not much sharper")
    }

    func testAPointIsSentOnlyAfterItsPlaceWasTried() {
        var queue = FamilyLocationQueue()
        let start = Date(timeIntervalSince1970: 1_763_000_000)
        queue.offer(FamilyLocationPoint(id: "a", latitude: 39.99, longitude: 116.39, accuracy: 10, at: start))
        queue.offer(FamilyLocationPoint(id: "b", latitude: 39.99, longitude: 116.39, accuracy: 10, at: start.addingTimeInterval(400)))
        XCTAssertEqual(queue.next, [], "nothing goes before its place was tried")
        XCTAssertEqual(queue.unnamed?.id, "a", "the oldest first")
        queue.name("a", place: "Olympic Park, Chaoyang")
        XCTAssertEqual(queue.next.map(\.id), ["a"], "up to the first that still waits")
        XCTAssertEqual(queue.next.first?.place, "Olympic Park, Chaoyang")
        queue.name("b", place: nil)
        XCTAssertEqual(queue.next.map(\.id), ["a", "b"], "a place that could not be found does not hold a point")
        XCTAssertNil(queue.unnamed)
        queue.name("gone", place: "x")
        XCTAssertEqual(queue.pending.count, 2)
    }

    func testACheckInIsDueTwoHoursAfterThisPhoneLastSentAPoint() {
        let sent = Date(timeIntervalSince1970: 1_763_000_000)
        XCTAssertTrue(FamilyLocationCheckIn.isDue(lastSent: nil, now: sent), "a phone that never sent a point checks in")
        XCTAssertFalse(FamilyLocationCheckIn.isDue(lastSent: sent, now: sent))
        XCTAssertFalse(FamilyLocationCheckIn.isDue(lastSent: sent, now: sent.addingTimeInterval(7199)), "1 h 59 m 59 s is not yet")
        XCTAssertTrue(FamilyLocationCheckIn.isDue(lastSent: sent, now: sent.addingTimeInterval(7200)), "2 hours exactly is due")
        XCTAssertTrue(FamilyLocationCheckIn.isDue(lastSent: sent, now: sent.addingTimeInterval(86_400)))
        XCTAssertTrue(FamilyLocationCheckIn.isDue(lastSent: sent, now: sent.addingTimeInterval(-60)), "a clock that went back does not stop check-ins")
    }

    func testACheckInSendsTheFirstFixOf100MetresElseTheBest() {
        func point(_ id: String, _ accuracy: Double) -> FamilyLocationPoint {
            FamilyLocationPoint(id: id, latitude: 39.99, longitude: 116.39, accuracy: accuracy, at: Date(timeIntervalSince1970: 1_763_000_000))
        }
        var fix = FamilyLocationCheckIn()
        XCTAssertNil(fix.offer(point("cell", 1200)))
        XCTAssertNil(fix.offer(point("wifi", 300)))
        XCTAssertNil(fix.offer(point("worse", 800)))
        XCTAssertNil(fix.offer(point("invalid", -1)), "a fix without accuracy is never taken")
        XCTAssertEqual(fix.best?.id, "wifi", "the best so far waits for the end of the 30 s")
        XCTAssertEqual(fix.offer(point("gps", 100))?.id, "gps", "100 m is good enough to send at once")
        XCTAssertEqual(FamilyLocationCheckIn.window, 30)
    }

    func testTheLastSentTimeIsPerAccountAndFamilyAndKeepsTheNewestPoint() throws {
        let suite = "FamilyLocationSentTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let now = Date(timeIntervalSince1970: 1_763_010_000)
        func point(_ seconds: TimeInterval) -> FamilyLocationPoint {
            FamilyLocationPoint(latitude: 39.99, longitude: 116.39, accuracy: 10, at: Date(timeIntervalSince1970: seconds))
        }
        XCTAssertNil(FamilyLocationSent.last("acct|fam", defaults: defaults))
        FamilyLocationSent.record([], key: "acct|fam", now: now, defaults: defaults)
        XCTAssertNil(FamilyLocationSent.last("acct|fam", defaults: defaults), "nothing sent, nothing recorded")
        FamilyLocationSent.record([point(1_763_000_000), point(1_763_000_300)], key: "acct|fam", now: now, defaults: defaults)
        XCTAssertEqual(FamilyLocationSent.last("acct|fam", defaults: defaults), Date(timeIntervalSince1970: 1_763_000_300), "the newest point of the batch")
        XCTAssertNil(FamilyLocationSent.last("acct|other", defaults: defaults), "another Family has its own time")
        FamilyLocationSent.record([point(1_762_990_000)], key: "acct|fam", now: now, defaults: defaults)
        XCTAssertEqual(FamilyLocationSent.last("acct|fam", defaults: defaults), Date(timeIntervalSince1970: 1_763_000_300), "an older batch sent later")
        FamilyLocationSent.record([point(1_763_020_000)], key: "acct|fam", now: Date(timeIntervalSince1970: 1_763_030_000), defaults: defaults)
        FamilyLocationSent.record([point(1_763_005_000)], key: "acct|fam", now: now, defaults: defaults)
        XCTAssertEqual(FamilyLocationSent.last("acct|fam", defaults: defaults), Date(timeIntervalSince1970: 1_763_005_000),
                       "a time ahead of the clock (the clock went back) is replaced")
    }

    func testSharingTrailsAndPlaces() async throws {
        let (api, session) = client()
        defer { session.invalidateAndCancel() }
        EverydayProtocol.respond(#"{"members":[{"person":{"userId":"u1","name":"Lin","imageUrl":null,"self":true},"role":"owner","sharing":true,"location":{"latitude":39.99,"longitude":116.39,"accuracy":12.5,"at":"2026-11-17T10:00:00.000Z","place":"Olympic Park, Chaoyang"}},{"person":{"userId":"u2","name":"Leo","imageUrl":null,"self":false},"role":"member","sharing":false,"location":null}]}"#)
        let members = try await api.familyLocations()
        XCTAssertEqual(members.map(\.sharing), [true, false])
        XCTAssertEqual(members[0].location?.place, "Olympic Park, Chaoyang")

        EverydayProtocol.respond(#"{"sharing":false}"#)
        let sharing = try await api.setFamilyLocationSharing(false)
        XCTAssertFalse(sharing)
        XCTAssertEqual(EverydayProtocol.requests.last.map { "\($0.method) \($0.path)" }, "PUT /api/v1/family/locations/sharing")
        XCTAssertEqual(EverydayProtocol.requests.last?.body?["sharing"] as? Bool, false)

        EverydayProtocol.respond(#"{"stored":1}"#)
        try await api.reportFamilyLocations([FamilyLocationPoint(id: "p1", latitude: 39.99, longitude: 116.39, accuracy: 5, at: Date(), place: "Home", named: true),
                                             FamilyLocationPoint(id: "p2", latitude: 39.99, longitude: 116.39, accuracy: 5, at: Date(), named: true)])
        let sent = EverydayProtocol.requests.last?.body?["points"] as? [NSDictionary]
        XCTAssertEqual(sent?.first?["place"] as? String, "Home")
        XCTAssertNil(sent?.last?["place"], "no place, no field")

        let link = try XCTUnwrap(FamilyTrailLink("ai.impo://family/trail/6F9619FF-8B86-D011-B42D-00C04FC964FF?from=2026-11-18T15:00:00%2B08:00&to=2026-11-18T09:00:00Z"))
        XCTAssertEqual(link.member, "6f9619ff-8b86-d011-b42d-00c04fc964ff")
        XCTAssertEqual(link.from, "2026-11-18T07:00:00.000Z", "sent as UTC")
        EverydayProtocol.respond(#"{"trail":{"person":{"userId":"6f9619ff-8b86-d011-b42d-00c04fc964ff","name":"Leo","imageUrl":null,"self":false},"sharing":true,"from":"2026-11-18T07:00:00.000Z","to":"2026-11-18T09:00:00.000Z","points":[{"latitude":39.9,"longitude":116.3,"accuracy":10,"at":"2026-11-18T07:05:00.000Z","place":"School"},{"latitude":39.95,"longitude":116.35,"accuracy":8,"at":"2026-11-18T08:10:00.000Z","place":null}],"truncated":false}}"#)
        let trail = try await api.familyTrail(link)
        XCTAssertEqual(EverydayProtocol.requests.last.map { "\($0.method) \($0.path)" }, "GET /api/v1/family/locations/trail")
        let query = URLComponents(string: "x:?\(EverydayProtocol.requests.last?.query ?? "")")?.queryItems ?? []
        XCTAssertEqual(query.map(\.name), ["member", "from", "to"])
        XCTAssertEqual(query.first { $0.name == "to" }?.value, "2026-11-18T09:00:00.000Z")
        XCTAssertEqual(trail.points.map(\.place), ["School", nil])
        XCTAssertEqual(trail.person.name, "Leo")
    }

    func testSharedPhotosRoutesAndSetting() async throws {
        let (api, session) = client()
        defer { session.invalidateAndCancel() }
        EverydayProtocol.respond(#"{"range":"recent","removed":0}"#)
        let range = try await api.setFamilyPhotoSharing(.recent)
        XCTAssertEqual(range, .recent)
        XCTAssertEqual(EverydayProtocol.requests.last.map { "\($0.method) \($0.path)" }, "PUT /api/v1/family/library/sharing")
        XCTAssertEqual(EverydayProtocol.requests.last?.body?["range"] as? String, "recent")

        EverydayProtocol.respond(#"{"range":"recent","from":"2026-08-18T00:00:00.000Z","assets":[{"assetId":"A/1","id":"p1"},{"assetId":"A/2","id":"p2"}]}"#)
        let mine = try await api.myFamilyLibrary(library: "lib-1")
        XCTAssertEqual(EverydayProtocol.requests.last?.query, "library=lib-1", "only this iPhone's library")
        XCTAssertEqual(mine.range, .recent); XCTAssertEqual(mine.assetIds, ["A/1", "A/2"])
        XCTAssertEqual(mine.from, FamilyDates.parse("2026-08-18T00:00:00Z"))
        EverydayProtocol.respond(#"{"range":"all","from":null,"assets":[]}"#)
        let all = try await api.myFamilyLibrary(library: "lib-1")
        XCTAssertEqual(all.range, .all); XCTAssertNil(all.from)
        EverydayProtocol.respond(#"{"range":"chosen","from":null,"assets":[{"assetId":"A/9","id":"p9"}]}"#)
        let chosen = try await api.myFamilyLibrary(library: "lib-1")
        XCTAssertEqual(chosen.range, .chosen); XCTAssertFalse(chosen.range.followsLibrary)

        EverydayProtocol.respond(#"{"stored":2}"#)
        let taken = Date(timeIntervalSince1970: 1_763_400_000)
        try await api.addFamilyLibraryPhotos([
            FamilyLibraryUpload(id: "p3", assetId: "A/3", thumbnailId: "t3", thumbnailWidth: 640, thumbnailHeight: 480, takenAt: taken, latitude: 39.99, longitude: 116.39, place: "Olympic Park"),
            FamilyLibraryUpload(id: "p4", assetId: "A/4", thumbnailId: "t4", thumbnailWidth: 480, thumbnailHeight: 640, takenAt: nil, latitude: nil, longitude: nil, place: nil),
        ], library: "lib-1")
        XCTAssertEqual(EverydayProtocol.requests.last?.body?["library"] as? String, "lib-1")
        XCTAssertEqual(EverydayProtocol.requests.last.map { "\($0.method) \($0.path)" }, "POST /api/v1/family/library")
        let sent = EverydayProtocol.requests.last?.body?["photos"] as? [NSDictionary]
        XCTAssertEqual(sent?.first?["place"] as? String, "Olympic Park")
        XCTAssertEqual(sent?.first?["takenAt"] as? String, FamilyDates.string(taken))
        XCTAssertEqual(sent?.last?.allKeys.count, 5, "no time, place or coordinates, no fields")

        EverydayProtocol.respond(#"{"removed":1}"#)
        try await api.removeFamilyLibraryPhotos(["A/1"], library: "lib-1")
        XCTAssertEqual(EverydayProtocol.requests.last?.body?["assetIds"] as? [String], ["A/1"])
        XCTAssertEqual(EverydayProtocol.requests.last?.body?["library"] as? String, "lib-1")
        EverydayProtocol.respond(#"{"removed":1}"#)
        try await api.removeFamilyLibraryPhoto("p9")
        XCTAssertEqual(EverydayProtocol.requests.last.map { "\($0.method) \($0.path)" }, "DELETE /api/v1/family/library/p9")

        EverydayProtocol.respond(#"{"photos":[{"id":"p3","person":{"userId":"u2","name":"Mia","imageUrl":null,"self":false},"takenAt":"2025-11-17T17:20:00.000Z","latitude":39.99,"longitude":116.39,"place":"Olympic Park","thumbnail":{"fileId":"upload_t3","width":640,"height":480,"mediaType":"image/jpeg"}},{"id":"p4","person":{"userId":"u2","name":"Mia","imageUrl":null,"self":false},"takenAt":null,"latitude":null,"longitude":null,"place":null,"thumbnail":{"fileId":"upload_t4","width":480,"height":640,"mediaType":"image/jpeg"}}],"truncated":false}"#)
        let photos = try await api.familyLibrary(ids: ["p3", "p4"])
        XCTAssertEqual(EverydayProtocol.requests.last?.query, "ids=p3,p4")
        XCTAssertEqual(photos.map(\.located), [true, false])
        XCTAssertEqual(photos.first?.thumbnail.fileId, "upload_t3")
        XCTAssertNotNil(photos.first?.date)
        let everything = try await api.familyLibrary()
        XCTAssertEqual(EverydayProtocol.requests.last.map { "\($0.method) \($0.path)" }, "GET /api/v1/family/library")
        XCTAssertNil(EverydayProtocol.requests.last?.query)
        XCTAssertEqual([everything.photos.count, everything.truncated ? 1 : 0], [2, 0])
    }

    func testFamilyPhotosLinksAndThePlan() throws {
        let a = "6f9619ff-8b86-d011-b42d-00c04fc964ff", b = "0e9a2b1c-1d2e-4f50-8a6b-7c8d9e0f1a2b"
        XCTAssertEqual(FamilyPhotosLink("ai.impo://family/photos/\(a.uppercased()),\(b),\(a)")?.ids, [a, b], "lower case, each once, in order")
        let many = (0..<13).map { _ in UUID().uuidString }.joined(separator: ",")
        for bad in ["ai.impo://family/photos/", "ai.impo://family/photos/park", "ai.impo://family/photos/\(a)?x=1", "ai.impo://family/trail/\(a)",
                    "https://impo.ai/family/photos/\(a)", "ai.impo://family/photos/\(many)"] {
            XCTAssertNil(FamilyPhotosLink(bad), bad)
        }

        let day = 86_400.0, now = Date(timeIntervalSince1970: 1_763_400_000)
        let plan = FamilyLibraryPlan.plan(local: [.init(id: "old", date: now.addingTimeInterval(-9 * day)), .init(id: "new", date: now),
                                                  .init(id: "kept", date: now.addingTimeInterval(-day)), .init(id: "undated", date: nil)],
                                          shared: ["kept", "gone"])
        XCTAssertEqual(plan.remove, ["gone"])
        XCTAssertEqual(plan.add.map(\.id), ["new", "old", "undated"], "newest first")

        // Chosen photos: Done queues what is newly picked (in order, once), removes shared ones no longer picked, and
        // drops queued ones no longer picked; the queue uploads what is not shared yet.
        let done = FamilyChosenPhotos.apply(picked: ["s1", "q1", "n1", "n2", "n1"], shared: ["s1", "s2"], queued: ["q1", "q2"])
        XCTAssertEqual(done, .init(queue: ["q1", "n1", "n2"], remove: ["s2"]))
        XCTAssertEqual(FamilyChosenPhotos.apply(picked: [], shared: ["s1"], queued: ["q1"]), .init(queue: [], remove: ["s1"]), "nothing picked removes everything")
        let pending = FamilyChosenPhotos.pending(queued: ["q1", "s1", "n1"], shared: ["s1"])
        XCTAssertEqual(pending.upload, ["q1", "n1"]); XCTAssertEqual(pending.done, ["s1"])

        let family = try JSONDecoder().decode(Family.self, from: Data(#"{"id":"f","name":"Lins","role":"member","owner":{"userId":"u","name":"Lin","imageUrl":null,"self":false},"members":2,"pending":0,"photoSharing":"year"}"#.utf8))
        XCTAssertEqual(family.photoSharing, .year)
        XCTAssertTrue(family.photoSharing.followsLibrary)
        let chosenFamily = try JSONDecoder().decode(Family.self, from: Data(#"{"id":"f","name":"Lins","role":"member","owner":{"userId":"u","name":"Lin","imageUrl":null,"self":false},"members":2,"pending":0,"photoSharing":"chosen"}"#.utf8))
        XCTAssertEqual(chosenFamily.photoSharing, .chosen)
        let older = try JSONDecoder().decode(Family.self, from: Data(#"{"id":"f","name":"Lins","role":"member","owner":{"userId":"u","name":"Lin","imageUrl":null,"self":false},"members":2,"pending":0}"#.utf8))
        XCTAssertEqual(older.photoSharing, .off)
    }

    func testTrailLinks() {
        let id = "6f9619ff-8b86-d011-b42d-00c04fc964ff"
        XCTAssertNotNil(FamilyTrailLink("ai.impo://family/trail/\(id)?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z"))
        for bad in ["ai.impo://family/trail/\(id)?from=2026-11-18T09:00:00Z&to=2026-11-18T07:00:00Z", "ai.impo://family/trail/leo?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z",
                    "ai.impo://family/trail/\(id)?from=yesterday&to=2026-11-18T09:00:00Z", "ai.impo://family/trail/\(id)", "ai.impo://photos/\(id)",
                    "https://impo.ai/family/trail/\(id)?from=2026-11-18T07:00:00Z&to=2026-11-18T09:00:00Z"] {
            XCTAssertNil(FamilyTrailLink(bad), bad)
        }
    }

    func testMapPointsShiftOnlyInMainlandChina() {
        // Beijing, Olympic Sports Center: the published GCJ-02 offset there is a few hundred metres.
        let beijing = FamilyGeo.display(39.9900, 116.3900)
        let shift = FamilyGeo.distance(39.99, 116.39, beijing.latitude, beijing.longitude)
        XCTAssertTrue((200...700).contains(shift), "shifted \(shift) m")
        for (lat, lon) in [(37.7749, -122.4194), (22.3193, 114.1694), (25.0330, 121.5654), (22.1987, 113.5439), (51.5, -0.12)] {
            let shown = FamilyGeo.display(lat, lon)
            XCTAssertEqual(shown.latitude, lat); XCTAssertEqual(shown.longitude, lon)
        }
        XCTAssertTrue(FamilyGeo.inMainlandChina(31.23, 121.47), "Shanghai")
        XCTAssertFalse(FamilyGeo.inMainlandChina(25.03, 121.56), "Taipei")
    }

    func testAgo() {
        let now = Date(timeIntervalSince1970: 1_763_000_000)
        XCTAssertEqual(FamilyGeo.ago(now.addingTimeInterval(-20), now: now), "Now")
        XCTAssertEqual(FamilyGeo.ago(now.addingTimeInterval(20), now: now), "Now", "a clock slightly ahead")
        XCTAssertEqual(FamilyGeo.ago(now.addingTimeInterval(-4 * 60 - 5), now: now), "4 min ago")
        XCTAssertEqual(FamilyGeo.ago(now.addingTimeInterval(-2 * 3600 - 5), now: now), "2 h ago")
        XCTAssertEqual(FamilyGeo.ago(now.addingTimeInterval(-30 * 3600), now: now), "Yesterday")
        XCTAssertEqual(FamilyGeo.ago(now.addingTimeInterval(-3 * 86_400 - 5), now: now), "3 days ago")
    }

    func testAStayStartsAtTheFirstPointOfTheLatestRunAtThePlace() {
        let now = Date(timeIntervalSince1970: 1_763_000_000)
        func point(_ minutesAgo: Double, north metres: Double, accuracy: Double = 10) -> FamilyLocation {
            FamilyLocation(latitude: 39.99 + metres / 111_195, longitude: 116.39, accuracy: accuracy, at: FamilyDates.string(now.addingTimeInterval(-minutesAgo * 60)))
        }
        let latest = point(1, north: 0)
        let trail = [point(300, north: 0), point(200, north: 3_000), point(120, north: 60), point(90, north: 2_000, accuracy: 3_000),
                     point(60, north: -40), point(1, north: 0)]
        XCTAssertEqual(FamilyStays.since(trail, latest: latest), now.addingTimeInterval(-120 * 60),
                       "from the first point back at the place; the earlier visit and a rough fix in between do not count")
        XCTAssertEqual(FamilyStays.since([point(30, north: 280, accuracy: 300), latest], latest: latest), now.addingTimeInterval(-30 * 60),
                       "two rough points that overlap are the same place")
        XCTAssertEqual(FamilyStays.since([], latest: latest), latest.date, "no trail: since the latest point")
        XCTAssertEqual(FamilyStays.since([point(-10, north: 0), latest], latest: latest), latest.date, "a point after the latest is ignored")

        XCTAssertEqual(FamilyStays.duration(20), "1 min")
        XCTAssertEqual(FamilyStays.duration(4 * 60 + 5), "4 min")
        XCTAssertEqual(FamilyStays.duration(2 * 3600 + 5 * 60), "2 h 5 min")
        XCTAssertEqual(FamilyStays.duration(17 * 3600 + 60), "17 h", "minutes stop counting from 10 h")
        XCTAssertEqual(FamilyStays.duration(3 * 3600), "3 h")
        XCTAssertEqual(FamilyStays.duration(3 * 86_400), "3 days")
    }
}
