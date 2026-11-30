import Foundation
import InstantClient
import XCTest
@testable import Instant

@MainActor final class SessionReadTests: XCTestCase {
    private let account = "http://127.0.0.1:39252|instant-dev-alice"
    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [SessionsServer.self]
        return URLSession(configuration: config)
    }()
    private var client: InstantClient!

    override func setUp() async throws { openServer() }

    private func openServer() {
        client = InstantClient(baseURL: SessionsServer.open(), bearerToken: "alice", session: Self.session)
    }

    private func model(badges: @escaping (Int) -> Void = { _ in }) -> ReadStateModel {
        let model = ReadStateModel()
        model.badge = badges
        model.debounce = .milliseconds(40)
        model.configure(scope: account, account: account, owner: nil, client: client)
        return model
    }

    private func reply(_ sequence: Int) -> ChatMessage {
        ChatMessage(id: "m\(sequence)", role: "assistant", text: "\(sequence)", sequence: sequence, status: "completed")
    }

    private func listed(_ id: String, task: String? = nil, lastRead: Int, count: Int = 1) -> SessionReadState {
        SessionReadState(sessionId: id, ownerId: "u1", taskId: task, lastReadSeq: lastRead, unreadCount: count)
    }

    private func until(_ condition: () -> Bool) async throws {
        for _ in 0..<300 where !condition() { try await Task.sleep(for: .milliseconds(10)) }
    }

    private func settle() async throws { try await Task.sleep(for: .milliseconds(200)) }

    func testTheCursorWaitsAboutOneSecondByDefault() {
        XCTAssertEqual(ReadStateModel().debounce, .seconds(1))
    }

    func testReadsWithinTheDebounceSendOneWriteWithTheHighestSeq() async throws {
        var badges: [Int] = []
        let model = model { badges.append($0) }
        SessionsServer.sessions = [listed("s1", task: "t1", lastRead: 4, count: 3)]; SessionsServer.appBadge = 3
        await model.refresh()
        XCTAssertEqual(model.session("S1")?.unreadCount, 3)
        XCTAssertEqual(model.sessionsByTask["t1"]?.sessionId, "s1")
        let messages = [reply(5), reply(6), reply(7)]
        SessionsServer.appBadge = 0
        model.read(session: "s1", sequence: 5, messages: messages)
        model.read(session: "s1", sequence: 6, messages: messages)
        model.read(session: "s1", sequence: 7, messages: messages)
        XCTAssertNil(model.session("s1"), "the mark clears at once")
        XCTAssertEqual(model.appBadge, 0, "and the badge loses the session's unread items")
        XCTAssertEqual(SessionsServer.writes, [], "nothing is sent before the debounce ends")
        try await until { !SessionsServer.writes.isEmpty }
        try await settle()
        XCTAssertEqual(SessionsServer.writes, ["s1:7"])
        XCTAssertEqual(model.knownCursor("s1"), 7)
        XCTAssertEqual(badges, [3, 2, 1, 0, 0], "each local read lowers the badge by what it read; the write's answer sets it again")
    }

    func testACursorNeverMovesBack() async throws {
        let model = model()
        SessionsServer.sessions = [listed("s1", lastRead: 4, count: 3)]; SessionsServer.appBadge = 3
        await model.refresh()
        let messages = [reply(5), reply(6), reply(7)]
        model.read(session: "s1", sequence: 7, messages: messages)
        try await until { SessionsServer.writes.count == 1 }
        model.read(session: "s1", sequence: 6, messages: messages)
        model.read(session: "s1", sequence: 7, messages: messages)
        model.read(session: "s1", sequence: 4, messages: messages)
        try await settle()
        XCTAssertEqual(SessionsServer.writes, ["s1:7"], "an older or equal position is never sent")
        XCTAssertEqual(model.knownCursor("s1"), 7)
        await model.refresh()
        XCTAssertNil(model.session("s1"), "an answer read before the write landed does not bring the mark back")
        XCTAssertEqual(model.appBadge, 0, "nor its unread items to the badge")
        XCTAssertEqual(model.knownCursor("s1"), 7)
    }

    func testAReadBelowTheNewestItemKeepsTheMark() async throws {
        let model = model()
        SessionsServer.sessions = [listed("s1", lastRead: 4, count: 2)]; SessionsServer.appBadge = 2
        await model.refresh()
        model.read(session: "s1", sequence: 5, messages: [reply(5), reply(6)])
        XCTAssertEqual(model.session("s1"), SessionReadState(sessionId: "s1", ownerId: "u1", lastReadSeq: 5, unreadCount: 1),
                       "the mark stays with the count that remains")
        XCTAssertEqual(model.appBadge, 1, "the read item leaves the badge")
        try await until { !SessionsServer.writes.isEmpty }
        XCTAssertEqual(SessionsServer.writes, ["s1:5"])
    }

    func testAFailedWritePutsTheMarkTheCursorAndTheBadgeBack() async throws {
        let model = model()
        SessionsServer.sessions = [listed("s1", lastRead: 4, count: 2)]; SessionsServer.appBadge = 2
        await model.refresh()
        SessionsServer.failWrites = true
        model.read(session: "s1", sequence: 7, messages: [reply(7)])
        XCTAssertNil(model.session("s1"))
        try await until { model.session("s1") != nil }
        XCTAssertEqual(model.session("s1")?.lastReadSeq, 4)
        XCTAssertEqual(model.knownCursor("s1"), 4)
        XCTAssertEqual(model.appBadge, 2)
        SessionsServer.failWrites = false
        model.read(session: "s1", sequence: 7, messages: [reply(7)])
        try await until { SessionsServer.writes == ["s1:7"] }
        XCTAssertEqual(SessionsServer.writes, ["s1:7"], "the same position is sent again after a failure")
    }

    func testAnUnlistedSessionIsFollowedOnceWithItsNewestFinishedItem() async throws {
        let model = model()
        XCTAssertNil(model.follows("s9"), "unknown before the first read of the read state")
        model.follow(session: "s9", sequence: 0, messages: [])
        await model.refresh()
        XCTAssertEqual(model.follows("s9"), false)
        model.follow(session: "s9", sequence: 0, messages: [])
        model.follow(session: "s9", sequence: 0, messages: [])
        XCTAssertEqual(model.follows("s9"), true)
        try await until { !SessionsServer.writes.isEmpty }
        try await settle()
        XCTAssertEqual(SessionsServer.writes, ["s9:0"], "seq 0 follows an empty session, once")
        XCTAssertEqual(model.follows("c1"), true, "Main Chat is followed from the start")
    }

    func testMainChatIsReadThroughItsSession() async throws {
        let model = model()
        SessionsServer.mainChatUnread = true
        SessionsServer.sessions = [listed("c1", lastRead: 2, count: 1)]; SessionsServer.appBadge = 1
        await model.refresh()
        XCTAssertTrue(model.mainChatUnread)
        XCTAssertEqual(model.mainChatCount, 1)
        SessionsServer.appBadge = 0
        model.readMainChat(sequence: 9, messages: [reply(9)])
        XCTAssertFalse(model.mainChatUnread)
        XCTAssertEqual(model.mainChatCount, 0)
        XCTAssertEqual(model.state?.mainChat.lastReadSequence, 9)
        try await until { !SessionsServer.writes.isEmpty }
        XCTAssertEqual(SessionsServer.writes, ["c1:9"])
    }

    func testEveryCountFollowsTheHeldSessions() async throws {
        var badges: [Int] = []
        let model = model { badges.append($0) }
        SessionsServer.mainChatUnread = true
        SessionsServer.sessions = [listed("c1", lastRead: 2, count: 1), listed("t1", task: "task1", lastRead: 0, count: 2),
                                   SessionReadState(sessionId: "g1", ownerId: "u1", taskId: "task2", place: .gadget, lastReadSeq: 0, unreadCount: 1)]
        SessionsServer.appBadge = 4
        await model.refresh()
        XCTAssertEqual(model.marks.mainChat, 1)
        XCTAssertEqual(model.marks.conversations, 2, "a Conversation counts behind the sidebar button")
        XCTAssertEqual(model.marks.gadgets, 1)
        XCTAssertEqual(model.marks.sidebar, 3)
        XCTAssertEqual(model.appBadge, 4)
        model.readMainChat(sequence: 9, messages: [reply(9)])
        XCTAssertEqual(model.mainChatCount, 0)
        XCTAssertEqual(model.marks.sidebar, 3, "what remains in the badge stays on the sidebar button")
        XCTAssertEqual(model.appBadge, model.marks.total)
        XCTAssertEqual(model.appBadge, 3)
        XCTAssertEqual(model.spaces.first?.chatUnread, 3, "the menu's count follows the held sessions too")
        XCTAssertEqual(badges, [4, 3])
        try await until { !SessionsServer.writes.isEmpty }
        try await settle()
        XCTAssertEqual(model.appBadge, 3, "the write's answer never replaces the count of the held sessions")
        XCTAssertEqual(badges.last, 3)
    }

    func testAWriteStillWaitingWhenItsTestEndsNeverReachesTheNextTest() async throws {
        let earlier = model()
        earlier.read(session: "s1", sequence: 7, messages: [reply(7)])
        XCTAssertEqual(earlier.knownCursor("s1"), 7)
        openServer()
        try await until { earlier.knownCursor("s1") == nil }
        XCTAssertNil(earlier.knownCursor("s1"), "the earlier test's server is gone: its write was sent and failed")
        XCTAssertEqual(SessionsServer.writes, [], "and the next test's server never counts it")
        let model = model()
        model.read(session: "c1", sequence: 9, messages: [reply(9)])
        try await until { !SessionsServer.writes.isEmpty }
        XCTAssertEqual(SessionsServer.writes, ["c1:9"])
    }

    func testASessionOpensAtTheFirstUnreadItemTheReaderDidNotWrite() async throws {
        let model = model()
        SessionsServer.sessions = [listed("s1", task: "t1", lastRead: 4)]
        XCTAssertNil(model.position(of: "s1"), "no position before the read state is read")
        await model.refresh()
        var visit = ChatUnreadVisit()
        visit.begin(model.position(of: "S1"))
        XCTAssertEqual(visit.lastRead, 4)
        let mine = ChatMessage(id: "m5", role: "user", text: "Mine", sequence: 5, status: "completed", author: MessageAuthor(name: "Alice", isSelf: true))
        let theirs = ChatMessage(id: "m6", role: "user", text: "Theirs", sequence: 6, status: "completed", author: MessageAuthor(name: "Bob", isSelf: false))
        let messages = [reply(3), reply(4), mine, theirs, reply(7)]
        XCTAssertEqual(visit.firstUnread(in: messages, hasOlder: false, othersCount: true), "m6",
                       "the separator sits above another member's message, not the reader's own")
        XCTAssertEqual(visit.firstUnread(in: [reply(3), reply(4), mine, reply(7)], hasOlder: false, othersCount: true), "m7")
        model.read(session: "s1", sequence: 7, messages: messages)
        XCTAssertEqual(visit.firstUnread(in: messages, hasOlder: false, othersCount: true), "m6", "reading during the visit keeps the separator")
        let page = (51...60).map { reply($0) }
        XCTAssertNil(visit.firstUnread(in: page, hasOlder: true, othersCount: true))
        XCTAssertTrue(visit.needsOlder(in: page, hasOlder: true, loading: false))
        visit.olderLoads = ChatUnreadVisit.maximumOlderLoads
        XCTAssertFalse(visit.needsOlder(in: page, hasOlder: true, loading: false), "after three older pages it opens at the bottom")
        var read = ChatUnreadVisit()
        read.begin(model.position(of: "s2"))
        XCTAssertEqual(read.lastRead, .max)
        XCTAssertNil(read.firstUnread(in: messages, hasOlder: false, othersCount: true), "a session that is not listed opens at the bottom")
        model.suspend()
        XCTAssertNil(model.position(of: "s1"), "after the app left the foreground a visit waits for the next read")
        XCTAssertNil(model.follows("s2"))
        await model.refresh()
        XCTAssertNotNil(model.position(of: "s2"))
    }

    func testACursorMovedOnAnotherDeviceAdvancesTheKnownOneAndClearsItsAlerts() async throws {
        let model = model()
        var cleared: [String] = []
        model.sessionRead = { cleared.append($0) }
        SessionsServer.sessions = [listed("s1", lastRead: 4)]
        await model.refresh()
        model.moved(SessionReadChange(sessionId: "s1", ownerId: "u1"))
        XCTAssertEqual(cleared, [], "a new item moves no cursor")
        XCTAssertEqual(model.knownCursor("s1"), 4)
        model.moved(SessionReadChange(sessionId: "S1", ownerId: "u1", lastReadSeq: 9))
        XCTAssertEqual(model.knownCursor("s1"), 9)
        XCTAssertEqual(model.session("s1")?.lastReadSeq, 9)
        XCTAssertEqual(cleared, ["S1"])
        model.moved(SessionReadChange(sessionId: "s1", ownerId: "u1", lastReadSeq: 6))
        XCTAssertEqual(model.knownCursor("s1"), 9, "an older cursor from another device never moves it back")
        model.read(session: "s1", sequence: 8, messages: [reply(8)])
        try await settle()
        XCTAssertEqual(SessionsServer.writes, [])
    }

    func testThisDevicesReadAndEveryRefreshTellWhichAlertsToRemove() async throws {
        let model = model()
        var cleared: [String] = [], waiting: [[String]] = []
        model.sessionRead = { cleared.append($0) }
        model.refreshed = { sessions in waiting.append(sessions.filter(\.unread).map(\.sessionId).sorted()) }
        SessionsServer.sessions = [listed("s1", lastRead: 4), listed("s2", lastRead: 1)]
        await model.refresh()
        XCTAssertEqual(waiting, [["s1", "s2"]])
        model.read(session: "s2", sequence: 3, messages: [reply(3)])
        XCTAssertEqual(cleared, ["s2"])
        model.read(session: "s1", sequence: 5, messages: [reply(5), reply(6)])
        XCTAssertEqual(cleared, ["s2"], "a session with a later unread item keeps its alert")
        model.configure(scope: nil, account: nil, owner: nil, client: nil)
        XCTAssertEqual(model.sessions, [:], "signing out drops the sessions with their waiting writes")
        try await settle()
        XCTAssertEqual(SessionsServer.writes, [])
    }
}

private final class SessionsServer: URLProtocol, @unchecked Sendable {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var state = State()
    nonisolated(unsafe) private static var host = ""
    nonisolated(unsafe) private static var opened = 0

    private struct State {
        var sessions: [SessionReadState] = []
        var appBadge = 0
        var mainChatUnread = false
        var failWrites = false
        var writes: [String] = []
    }

    static var sessions: [SessionReadState] {
        get { lock.withLock { state.sessions } }
        set { lock.withLock { state.sessions = newValue } }
    }
    static var appBadge: Int {
        get { lock.withLock { state.appBadge } }
        set { lock.withLock { state.appBadge = newValue } }
    }
    static var mainChatUnread: Bool {
        get { lock.withLock { state.mainChatUnread } }
        set { lock.withLock { state.mainChatUnread = newValue } }
    }
    static var failWrites: Bool {
        get { lock.withLock { state.failWrites } }
        set { lock.withLock { state.failWrites = newValue } }
    }
    static var writes: [String] { lock.withLock { state.writes } }
    static func open() -> URL {
        lock.withLock { () -> URL in
            opened += 1
            host = "test\(opened).sessions.test"
            state = State()
            return URL(string: "http://\(host)")!
        }
    }

    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasSuffix(".sessions.test") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        var bytes = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable { let n = stream.read(&buffer, maxLength: buffer.count); if n <= 0 { break }; bytes.append(buffer, count: n) }
        }
        let sent = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any] ?? [:]
        let path = request.url?.path ?? "", prefix = "/api/v1/read-state/sessions/"
        var status = 200, body = #"{"error":{"code":"not_found","message":"Not here.","retryable":false}}"#
        Self.lock.withLock {
            guard request.url?.host == Self.host else { status = 404; return }
            if request.httpMethod == "GET", path == "/api/v1/read-state" {
                let sessions = String(decoding: (try? JSONEncoder().encode(Self.state.sessions)) ?? Data("[]".utf8), as: UTF8.self)
                body = #"{"mainChat":{"conversationId":"c1","lastReadSequence":2,"hasUnread":\#(Self.state.mainChatUnread)},"today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":false},"spaces":[{"ownerId":"u1","chatUnread":\#(Self.state.appBadge),"todayNew":false}],"sessions":\#(sessions),"appBadge":\#(Self.state.appBadge)}"#
            } else if request.httpMethod == "PUT", path.hasPrefix(prefix), let seq = sent["seq"] as? Int, sent.count == 1 {
                if Self.state.failWrites { status = 500; body = #"{"error":{"code":"internal","message":"Later.","retryable":false}}"#; return }
                let session = String(path.dropFirst(prefix.count))
                Self.state.writes.append("\(session):\(seq)")
                body = #"{"sessionId":"\#(session)","lastReadSeq":\#(seq),"appBadge":\#(Self.state.appBadge)}"#
            } else { status = 404 }
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}
