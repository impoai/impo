import Foundation
import InstantClient
import XCTest
@testable import Instant

/// contracts/read-state.md, Spaces and App badge, as `ReadStateModel` keeps them: the list and the badge belong to the
/// signed-in account; a number is unread chat and a dot is Today; a Today read never moves the badge; a switch keeps
/// the last lists and shows the new space's marks from them until its read answers; one read runs at a time.
@MainActor final class ReadStateSpacesTests: XCTestCase {
    private let account = "http://127.0.0.1:39252|instant-dev-alice"
    private let family = "f1000000-0000-4000-8000-000000000001"
    /// Never invalidated: a write the model still holds after a test (Main Chat waits a second before it sends) must
    /// not start a task on an invalidated session, which throws.
    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [SpacesServer.self]
        return URLSession(configuration: config)
    }()
    private var client: InstantClient!

    override func setUp() async throws {
        SpacesServer.reset()
        client = InstantClient(baseURL: URL(string: "http://spaces.test")!, bearerToken: "alice", session: Self.session)
    }

    private func model(badges: @escaping (Int) -> Void = { _ in }) -> ReadStateModel {
        let model = ReadStateModel()
        model.badge = badges
        model.configure(scope: account, account: account, owner: nil, client: client)
        return model
    }

    private func brief(_ id: String, at: String) throws -> TodayBrief {
        let card = #"{"id":"c","type":"note","style":"plan","eyebrow":"","title":"Card","body":"","bullets":[],"sourceIds":[],"links":[]}"#
        let json = #"{"id":"\#(id)","localDate":"2026-11-19","timeZone":"UTC","kind":"post-x","label":"Post","scheduledAt":"\#(at)","createdAt":"\#(at)","status":"completed","inputTruncated":false,"sources":[],"content":{"cards":[\#(card)]}}"#
        return try JSONDecoder().decode(TodayBrief.self, from: Data(json.utf8))
    }

    private func until(_ condition: () -> Bool) async throws {
        for _ in 0..<200 where !condition() { try await Task.sleep(for: .milliseconds(10)) }
    }

    func testAReadSetsTheListAndTheBadgeFromChatOnly() async throws {
        var badges: [Int] = []
        let model = model { badges.append($0) }
        SpacesServer.personalChat = 2; SpacesServer.personalToday = true; SpacesServer.smithsChat = 3
        await model.refresh()
        XCTAssertEqual(model.spaces, [SpaceReadState(ownerId: "u1", chatUnread: 2, todayNew: true), SpaceReadState(ownerId: family, chatUnread: 3)])
        XCTAssertEqual(model.appBadge, 5)
        XCTAssertEqual(badges, [5], "the icon badge is every space's unread chat; Today never counts in it")
        XCTAssertEqual(model.mainChatCount, 2, "Main Chat's entry shows its session's count")
        XCTAssertTrue(model.todayUnread, "Today's entry shows a dot")
    }

    func testATodayReadClearsTheDotAndNeverMovesTheBadge() async throws {
        var badges: [Int] = []
        let model = model { badges.append($0) }
        SpacesServer.personalChat = 2; SpacesServer.personalToday = true; SpacesServer.smithsChat = 3
        SpacesServer.todayAfterRead = true
        await model.refresh()
        model.readToday(try brief("b1", at: "2026-11-19T08:00:00.000Z"))
        XCTAssertEqual(model.spaces.first?.todayNew, false, "the open entry's dot clears at once")
        XCTAssertFalse(model.todayUnread)
        XCTAssertEqual(model.appBadge, 5)
        // A post arrived after the one read: the answer's dot is the stable value.
        try await until { model.todayUnread }
        XCTAssertTrue(model.todayUnread)
        XCTAssertEqual(model.spaces.first?.todayNew, true)
        XCTAssertEqual(model.appBadge, 5)
        XCTAssertEqual(badges, [5], "a Today read never moves the badge")
        XCTAssertEqual(SpacesServer.todayReads, ["b1"])
    }

    func testAReadThatRacedATodayWriteNeverBringsTheDotBack() async throws {
        let model = model()
        SpacesServer.personalToday = true; SpacesServer.smithsToday = true
        await model.refresh()
        model.readToday(try brief("b1", at: "2026-11-19T08:00:00.000Z"))
        try await until { SpacesServer.todayReads == ["b1"] && model.state?.today.lastReadAt != nil }
        // This answer was read before the write landed: no position, Today still new.
        await model.refresh()
        XCTAssertEqual(model.state?.today.lastReadBriefId, "b1", "the known Today is kept")
        XCTAssertEqual(model.spaces.map(\.todayNew), [false, true], "and so is its entry's dot; the Family's is the answer's")
    }

    func testAFailedTodayWritePutsTheDotBack() async throws {
        let model = model()
        SpacesServer.personalToday = true
        await model.refresh()
        SpacesServer.failWrites = true
        model.readToday(try brief("b1", at: "2026-11-19T08:00:00.000Z"))
        XCTAssertFalse(model.todayUnread)
        try await until { model.todayUnread }
        XCTAssertTrue(model.todayUnread)
        XCTAssertEqual(model.spaces.first?.todayNew, true)
    }

    func testASwitchShowsTheNewSpacesMarksFromTheLastListsUntilItAnswers() async throws {
        let model = model()
        SpacesServer.personalChat = 2; SpacesServer.smithsChat = 3; SpacesServer.smithsToday = true
        await model.refresh()
        let kept = model.spaces
        model.configure(scope: account + "|owner:" + family, account: account, owner: family, client: client.owner(family))
        XCTAssertNil(model.state, "the open space's own state is the new space's, read again")
        XCTAssertEqual(model.spaces, kept, "the last list stays until the new space's read answers")
        XCTAssertEqual(model.mainChatCount, 3, "the switch never blanks Main Chat's count: the Family's listed session")
        XCTAssertTrue(model.todayUnread, "nor Today's dot: the Family's todayNew")
        XCTAssertEqual(model.appBadge, 5)
        SpacesServer.smithsChat = 0
        await model.refresh()
        XCTAssertEqual(SpacesServer.owners.last, family)
        XCTAssertEqual(model.spaces.map(\.chatUnread), [2, 0], "then the answer replaces them")
        XCTAssertEqual(model.mainChatCount, 0)
        XCTAssertEqual(model.appBadge, 2)
    }

    func testAFailedReadKeepsTheListAndAnotherAccountDropsIt() async throws {
        var badges: [Int] = []
        let model = model { badges.append($0) }
        SpacesServer.personalChat = 2; SpacesServer.smithsChat = 3
        await model.refresh()
        SpacesServer.failReads = true
        await model.refresh()
        XCTAssertEqual(model.spaces.count, 2, "a failed read never invents or drops a mark")
        XCTAssertEqual(model.appBadge, 5)
        model.configure(scope: nil, account: nil, owner: nil, client: nil)
        XCTAssertEqual(model.spaces, [], "signing out drops the list")
        XCTAssertNil(model.appBadge)
        XCTAssertEqual(badges, [5], "the drop sets no badge: signing out clears it with the notifications")
    }

    func testAMainChatReadTakesItsItemsOffTheMenuCountAndTheBadge() async throws {
        let model = model()
        SpacesServer.personalChat = 1; SpacesServer.smithsChat = 0
        await model.refresh()
        XCTAssertEqual(ReadStateRules.spaceMark(model.spaces.first), .count("1"))
        model.readMainChat(sequence: 9, messages: [ChatMessage(role: "assistant", text: "Done", sequence: 9, status: "completed")])
        XCTAssertEqual(ReadStateRules.spaceMark(model.spaces.first), .none, "the open space's menu row follows its Main Chat count")
        XCTAssertEqual(model.mainChatCount, 0)
        XCTAssertEqual(model.appBadge, 0, "the read items leave the badge at once")
        model.configure(scope: nil, account: nil, owner: nil, client: nil)  // drops the waiting write
    }

    func testOneReadRunsAtATime() async throws {
        let model = model()
        async let first: Void = model.refresh()
        async let second: Void = model.refresh()
        async let third: Void = model.refresh()
        _ = await (first, second, third)
        XCTAssertGreaterThanOrEqual(SpacesServer.owners.count, 1)
        XCTAssertLessThanOrEqual(SpacesServer.owners.count, 2, "refreshes while one is in flight join it and run once more at most")
        let before = SpacesServer.owners.count
        await model.refresh()
        XCTAssertEqual(SpacesServer.owners.count, before + 1, "a refresh after the answer reads again")
    }
}

/// `GET /read-state`, `PUT /read-state/today` and Main Chat's session write for Personal (u1) and one Family.
private final class SpacesServer: URLProtocol, @unchecked Sendable {
    nonisolated(unsafe) static var personalChat = 0
    nonisolated(unsafe) static var personalToday = false
    nonisolated(unsafe) static var smithsChat = 0
    nonisolated(unsafe) static var smithsToday = false
    /// Whether Today still has a new post after a Today read (one arrived meanwhile).
    nonisolated(unsafe) static var todayAfterRead = false
    nonisolated(unsafe) static var failReads = false
    nonisolated(unsafe) static var failWrites = false
    nonisolated(unsafe) static var owners: [String?] = []
    nonisolated(unsafe) static var todayReads: [String] = []
    static let family = "f1000000-0000-4000-8000-000000000001"
    static func reset() {
        personalChat = 0; personalToday = false; smithsChat = 0; smithsToday = false; todayAfterRead = false
        failReads = false; failWrites = false; owners = []; todayReads = []
    }

    private static func mainChat(_ id: String, owner: String, count: Int) -> String? {
        count > 0 ? #"{"sessionId":"\#(id)","ownerId":"\#(owner)","taskId":null,"lastReadSeq":2,"unread":true,"unreadCount":\#(count)}"# : nil
    }

    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "spaces.test" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        let owner = request.value(forHTTPHeaderField: "Impo-Owner")
        var status = 200, body = #"{"error":{"code":"not_found","message":"Not here.","retryable":false}}"#
        switch (request.httpMethod, request.url?.path) {
        case ("GET", "/api/v1/read-state"):
            Self.owners.append(owner)
            if Self.failReads { status = 500; body = #"{"error":{"code":"internal","message":"Later.","retryable":false}}"#; break }
            let personal = owner == nil
            let chat = personal ? Self.personalChat : Self.smithsChat, today = personal ? Self.personalToday : Self.smithsToday
            let open = #""mainChat":{"conversationId":"\#(personal ? "c1" : "c2")","lastReadSequence":2,"hasUnread":\#(chat > 0)},"today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":\#(today)}"#
            let spaces = #"[{"ownerId":"u1","chatUnread":\#(Self.personalChat),"todayNew":\#(Self.personalToday)},{"ownerId":"\#(Self.family)","chatUnread":\#(Self.smithsChat),"todayNew":\#(Self.smithsToday)}]"#
            let sessions = [Self.mainChat("c1", owner: "u1", count: Self.personalChat), Self.mainChat("c2", owner: Self.family, count: Self.smithsChat)].compactMap { $0 }
            body = #"{\#(open),"spaces":\#(spaces),"sessions":[\#(sessions.joined(separator: ","))],"appBadge":\#(Self.personalChat + Self.smithsChat)}"#
        case ("PUT", "/api/v1/read-state/today"):
            if Self.failWrites { status = 500; body = #"{"error":{"code":"internal","message":"Later.","retryable":false}}"#; break }
            Self.todayReads.append("b1")
            body = #"{"today":{"lastReadAt":"2026-11-19T08:00:00.000Z","lastReadBriefId":"b1","hasUnread":\#(Self.todayAfterRead)},"appBadge":\#(Self.personalChat + Self.smithsChat)}"#
        case ("PUT", "/api/v1/read-state/sessions/c1"):
            body = #"{"sessionId":"c1","lastReadSeq":9,"appBadge":\#(Self.smithsChat)}"#
        default: status = 404
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}
