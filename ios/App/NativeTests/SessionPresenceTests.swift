import Foundation
import InstantClient
import XCTest
@testable import Instant

@MainActor final class SessionPresenceTests: XCTestCase {
    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [PresenceServer.self]
        return URLSession(configuration: config)
    }()
    private var client: InstantClient!

    override func setUp() async throws {
        PresenceServer.reset()
        client = InstantClient(baseURL: URL(string: "http://presence.test")!, bearerToken: "alice", session: Self.session)
    }

    private func until(_ condition: () -> Bool) async throws {
        for _ in 0..<300 where !condition() { try await Task.sleep(for: .milliseconds(10)) }
    }

    func testTheFrontConversationIsTheSessionOnScreen() {
        let viewing = SessionViewing()
        XCTAssertNil(viewing.sessionId(mainChat: "main"))
        viewing.mainChatOnScreen = true
        XCTAssertEqual(viewing.sessionId(mainChat: "main"), "main")
        XCTAssertNil(viewing.sessionId(mainChat: nil), "Main Chat has no conversation yet")
        let gadget = UUID(), cover = UUID()
        viewing.show(gadget, sessionId: "s1")
        viewing.show(cover, sessionId: "s2")
        XCTAssertEqual(viewing.sessionId(mainChat: "main"), "s2", "a conversation over Main Chat is the one on screen")
        XCTAssertTrue(viewing.isFront(cover))
        XCTAssertFalse(viewing.isFront(gadget), "a covered conversation reads nothing")
        viewing.show(cover, sessionId: "s3")
        XCTAssertEqual(viewing.conversationOnScreen, "s3")
        viewing.hide(cover)
        XCTAssertEqual(viewing.conversationOnScreen, "s1")
        XCTAssertTrue(viewing.isFront(gadget))
        viewing.show(gadget, sessionId: nil)
        XCTAssertEqual(viewing.sessionId(mainChat: "main"), "main")
        viewing.mainChatOnScreen = false
        XCTAssertNil(viewing.sessionId(mainChat: "main"))
    }

    func testChatChangesSyncedBehindAnotherPageAreDrawnWhenChatComesBack() {
        let viewing = SessionViewing()
        XCTAssertFalse(viewing.showMainChat(true), "nothing was missed")
        XCTAssertTrue(viewing.mainChatSynced(running: false), "the chat is in front: draw now")
        XCTAssertFalse(viewing.showMainChat(false))
        XCTAssertFalse(viewing.mainChatSynced(running: false), "another page is in front")
        XCTAssertFalse(viewing.mainChatOnScreen)
        XCTAssertTrue(viewing.showMainChat(true), "the missed change is drawn when the chat comes back")
        XCTAssertTrue(viewing.mainChatOnScreen)
        XCTAssertFalse(viewing.showMainChat(true), "and only once")
        XCTAssertFalse(viewing.showMainChat(false))
        XCTAssertTrue(viewing.mainChatSynced(running: true), "a running reply is drawn wherever the person is")
        XCTAssertFalse(viewing.showMainChat(true))
    }

    func testPresenceIsReportedWhenTheStreamOpensAndWhenItChanges() {
        var input = PresenceInput(device: "d1", connected: false, connection: 0, active: true, viewing: "s1")
        XCTAssertNil(PresenceReport.next(input, last: nil), "no report before the stream is open")
        input.connected = true; input.connection = 1
        let first = PresenceReport(device: "d1", connection: 1, presence: DevicePresence(active: true, viewing: "s1"))
        XCTAssertEqual(PresenceReport.next(input, last: nil), first)
        XCTAssertEqual(PresenceReport.next(input, last: first), first, "the same state is the same report: it is not sent again")
        input.viewing = nil
        XCTAssertEqual(PresenceReport.next(input, last: first)?.presence, DevicePresence(active: true, viewing: nil))
        input.viewing = "s1"; input.connection = 2
        XCTAssertNotEqual(PresenceReport.next(input, last: first), first, "a new connection reports again")
        input.active = false; input.connected = false
        XCTAssertEqual(PresenceReport.next(input, last: first), PresenceReport(device: "d1", connection: 1, presence: .away),
                       "leaving the foreground is reported once, without the stream")
        XCTAssertNil(PresenceReport.next(input, last: PresenceReport(device: "d1", connection: 1, presence: .away)))
        XCTAssertNil(PresenceReport.next(input, last: nil), "a device that never reported active reports nothing")
        input.device = nil; input.active = true; input.connected = true
        XCTAssertNil(PresenceReport.next(input, last: first), "no device id, no presence")
    }

    func testOneReportAtATimeThenTheLatestState() async throws {
        let reporter = PresenceReporter(settleDelay: .milliseconds(50))
        PresenceServer.delay = 0.15
        var input = PresenceInput(device: "d1", connected: true, connection: 1, active: true, viewing: nil)
        reporter.update(input, client: client)
        try await until { PresenceServer.reports.count == 1 }
        input.viewing = "s1"; reporter.update(input, client: client)
        input.viewing = "s2"; reporter.update(input, client: client)
        XCTAssertEqual(PresenceServer.reports, ["d1 true -"], "the first report is still in flight")
        try await until { PresenceServer.reports.count == 2 }
        XCTAssertEqual(PresenceServer.reports, ["d1 true -", "d1 true s2"], "then the latest state, not each step")
        try await until { reporter.delivered?.presence.viewing == "s2" }
        reporter.update(input, client: client)
        input.active = false; input.connected = false
        reporter.update(input, client: client)
        try await until { PresenceServer.reports.count == 3 }
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(PresenceServer.reports, ["d1 true -", "d1 true s2", "d1 false -"])
    }

    func testListPassThroughSendsOnlyTheNextSettledSession() async throws {
        let reporter = PresenceReporter(settleDelay: .milliseconds(200))
        var input = PresenceInput(device: "d1", connected: true, connection: 1, active: true, viewing: "s1")
        reporter.update(input, client: client)
        try await until { reporter.delivered?.presence.viewing == "s1" }
        input.viewing = nil
        reporter.update(input, client: client)
        input.viewing = "s2"
        reporter.update(input, client: client)
        try await until { reporter.delivered?.presence.viewing == "s2" }
        XCTAssertEqual(PresenceServer.reports, ["d1 true s1", "d1 true s2"])

        input.viewing = nil
        reporter.update(input, client: client)
        try await until { PresenceServer.reports.count == 3 }
        XCTAssertEqual(PresenceServer.reports, ["d1 true s1", "d1 true s2", "d1 true -"])
    }

    func testAFailedReportWaitsForTheNextChangeAndAFormerAccountReportsNothing() async throws {
        let reporter = PresenceReporter()
        PresenceServer.failures = 1
        var input = PresenceInput(device: "d1", connected: true, connection: 1, active: true, viewing: "s1")
        reporter.update(input, client: client)
        try await until { PresenceServer.reports.count == 1 }
        try await Task.sleep(for: .milliseconds(100))
        XCTAssertEqual(PresenceServer.reports, ["d1 true s1"])
        input.viewing = "s2"
        reporter.update(input, client: client)
        try await until { reporter.delivered != nil }
        XCTAssertEqual(PresenceServer.reports, ["d1 true s1", "d1 true s2"])
        reporter.forget()
        XCTAssertNil(reporter.delivered)
        var away = input
        away.active = false
        reporter.update(away, client: client)
        try await Task.sleep(for: .milliseconds(100))
        XCTAssertEqual(PresenceServer.reports.count, 2)
    }

    private var delivered: [DeliveredAlert] {
        [DeliveredAlert(identifier: "a", threadIdentifier: "s1", data: ["category": "chat", "sessionId": "s1"]),
         DeliveredAlert(identifier: "b", threadIdentifier: "s2", data: ["category": "tasks", "sessionId": "s2"]),
         DeliveredAlert(identifier: "c", threadIdentifier: "impo-brief", data: ["category": "brief"]),
         DeliveredAlert(identifier: "d", threadIdentifier: "", data: ["localAlert": "rewind"])]
    }

    func testAClearPushRemovesThatSessionsDeliveredAlertsOnly() async {
        let center = FakeAlertCenter(delivered)
        let clearer = SessionAlertClearer(center: center)
        let handled = await clearer.received(remote: ["version": "1", "type": "clear", "sessionId": "S1", "registrationId": "r1",
                                                      "aps": ["content-available": 1]])
        XCTAssertTrue(handled)
        XCTAssertEqual(center.removed, ["a"])
        let badge = await clearer.received(remote: ["version": "1", "type": "badge", "appBadge": "0"])
        XCTAssertFalse(badge, "another background message clears nothing")
        let alert = await clearer.received(remote: ["category": "tasks", "sessionId": "s2", "eventId": "e"])
        XCTAssertFalse(alert)
        XCTAssertEqual(center.removed, ["a"])
        await clearer.clear(session: "s9")
        XCTAssertEqual(center.delivered.map(\.identifier), ["b", "c", "d"])
    }

    func testAForegroundRemovesTheAlertsOfSessionsAlreadyRead() async {
        let center = FakeAlertCenter(delivered)
        let clearer = SessionAlertClearer(center: center)
        await clearer.clearRead([SessionReadState(sessionId: "s1", lastReadSeq: 3, unreadCount: 1), SessionReadState(sessionId: "s2", lastReadSeq: 3, unread: false)])
        XCTAssertEqual(center.removed, ["b"], "s1 still holds unread items; Today's and local alerts are not a session's")
        await clearer.clearRead([])
        XCTAssertEqual(center.removed, ["b", "a"])
        XCTAssertEqual(center.delivered.map(\.identifier), ["c", "d"])
    }
}

@MainActor private final class FakeAlertCenter: DeliveredAlertCenter {
    var delivered: [DeliveredAlert]
    var removed: [String] = []
    init(_ delivered: [DeliveredAlert]) { self.delivered = delivered }
    func deliveredAlerts() async -> [DeliveredAlert] { delivered }
    func removeDelivered(_ identifiers: [String]) {
        removed += identifiers
        delivered.removeAll { identifiers.contains($0.identifier) }
    }
}

private final class PresenceServer: URLProtocol, @unchecked Sendable {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var state = State()

    private struct State {
        var reports: [String] = []
        var failures = 0
        var delay: TimeInterval = 0
    }

    static var reports: [String] { lock.withLock { state.reports } }
    static var failures: Int {
        get { lock.withLock { state.failures } }
        set { lock.withLock { state.failures = newValue } }
    }
    static var delay: TimeInterval {
        get { lock.withLock { state.delay } }
        set { lock.withLock { state.delay = newValue } }
    }
    static func reset() { lock.withLock { state = State() } }

    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "presence.test" }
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
        let path = request.url?.path ?? "", prefix = "/api/v1/presence/"
        let known = request.httpMethod == "PUT" && path.hasPrefix(prefix) && sent["active"] is Bool
        let viewing = (sent["viewing"] as? [String: Any])?["sessionId"] as? String ?? "-"
        let (fails, delay): (Bool, TimeInterval) = Self.lock.withLock {
            guard known else { return (false, 0) }
            Self.state.reports.append("\(path.dropFirst(prefix.count)) \(sent["active"] as? Bool ?? false) \(viewing)")
            let fails = Self.state.failures > 0
            if fails { Self.state.failures -= 1 }
            return (fails, Self.state.delay)
        }
        let status = !known ? 404 : fails ? 500 : 200
        let body = status == 200 ? "{}" : #"{"error":{"code":"internal","message":"Later.","retryable":false}}"#
        let answer: @Sendable () -> Void = { [self] in
            client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: Data(body.utf8))
            client?.urlProtocolDidFinishLoading(self)
        }
        if delay > 0 { DispatchQueue.global().asyncAfter(deadline: .now() + delay, execute: answer) } else { answer() }
    }
}
