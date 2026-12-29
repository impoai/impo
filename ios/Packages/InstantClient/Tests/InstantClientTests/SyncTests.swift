import Foundation
import XCTest
@testable import InstantClient

final class SyncTests: XCTestCase {
    private func events(_ text: String) throws -> [SSEEvent] {
        var parser = SSEParser()
        return try Data(text.utf8).compactMap { try parser.feedEvent(byte: $0) }
    }

    func testParsesNamedEventsCommentsAndSplitBytes() throws {
        let stream = "event: version\ndata: {\"version\":124}\n\n: keepalive\n\nevent: changed\r\ndata: {\"version\":125,\"resources\":[\"today\",\"readState\"]}\r\n\r\ndata: plain\n\n"
        let parsed = try events(stream)
        XCTAssertEqual(parsed, [SSEEvent(name: "version", data: "{\"version\":124}"),
                                SSEEvent(name: "changed", data: "{\"version\":125,\"resources\":[\"today\",\"readState\"]}"),
                                SSEEvent(name: "message", data: "plain")])
        // The data-only API is unchanged.
        var parser = SSEParser()
        XCTAssertEqual(try parser.feed(Data(stream.utf8)).count, 3)
    }

    func testDecodesNotices() throws {
        XCTAssertEqual(try SyncNotice.decode(SSEEvent(name: "version", data: #"{"version":124}"#)), .version(124))
        XCTAssertEqual(try SyncNotice.decode(SSEEvent(name: "changed", data: #"{"version":126,"resources":["deviceInvocations"],"deviceId":"d1"}"#)),
                       .changed(version: 126, resources: ["deviceInvocations"], deviceId: "d1"))
        XCTAssertEqual(try SyncNotice.decode(SSEEvent(name: "changed", data: #"{"version":127}"#)), .changed(version: 127, resources: [], deviceId: nil))
        XCTAssertNil(try SyncNotice.decode(SSEEvent(name: "message", data: "{}")))
        XCTAssertThrowsError(try SyncNotice.decode(SSEEvent(name: "changed", data: "nope")))
    }

    func testDecodesPersonEvents() throws {
        XCTAssertEqual(try SyncNotice.decode(SSEEvent(name: "readState", data: #"{"sessionId":"s1","ownerId":"u1","lastReadSeq":41}"#)),
                       .readState(SessionReadChange(sessionId: "s1", ownerId: "u1", lastReadSeq: 41)))
        XCTAssertEqual(try SyncNotice.decode(SSEEvent(name: "readState", data: #"{"sessionId":"s1","ownerId":"u1"}"#)),
                       .readState(SessionReadChange(sessionId: "s1", ownerId: "u1")), "a new item or a new follow carries no cursor")
        let notice = #"{"eventId":"e1","sessionId":"s1","ownerId":"f1","category":"chat","targetId":"s1","title":"The Smiths","body":"Alice: Dinner is at seven.","failed":false}"#
        XCTAssertNil(try SyncNotice.decode(SSEEvent(name: "notice", data: notice)), "a notice is for Desktop only")
        XCTAssertThrowsError(try SyncNotice.decode(SSEEvent(name: "readState", data: "nope")))
        XCTAssertEqual(try SyncNotice.decode(SSEEvent(name: "presence", data: #"{"userId":"u2","online":true}"#)),
                       .presence(PresenceChange(userId: "u2", online: true)))
        XCTAssertThrowsError(try SyncNotice.decode(SSEEvent(name: "presence", data: #"{"userId":"u2"}"#)))
        var planner = SyncPlanner()
        planner.receive(.version(10))
        XCTAssertFalse(planner.receive(.presence(PresenceChange(userId: "u2", online: false))), "presence refetches nothing")
    }

    func testEveryConnectionAndPersonEventReadsTheReadStateAgain() {
        var planner = SyncPlanner()
        planner.receive(.version(10)); _ = planner.flush(shown: ["readState", "profile"])
        planner.applied("readState", version: 10); planner.applied("profile", version: 10)
        XCTAssertTrue(planner.receive(.version(10)), "person events carry no version and are not replayed")
        XCTAssertEqual(planner.flush(shown: ["readState", "profile"]), ["readState"])
        XCTAssertTrue(planner.receive(.readState(SessionReadChange(sessionId: "s1", lastReadSeq: 4))))
        planner.applied("readState", version: 10)
        XCTAssertEqual(planner.flush(shown: ["readState", "profile"]), ["readState"], "an answer already at the version is read again")
        XCTAssertFalse(planner.hasPending)
        XCTAssertEqual(planner.lastVersion, 10, "a person event moves no version")
        XCTAssertTrue(planner.receive(.readState(SessionReadChange(sessionId: "s1"))))
        XCTAssertEqual(planner.flush(shown: ["profile"]), [])
        XCTAssertTrue(planner.show("readState"), "hidden then: it is read when it is shown")
    }

    func testFirstVersionRefreshesShownWithoutMarkingHiddenStale() {
        var planner = SyncPlanner()
        XCTAssertTrue(planner.receive(.version(10)))
        XCTAssertEqual(planner.flush(shown: ["profile", "today"]), ["profile", "today"])
        XCTAssertFalse(planner.isStale("memories"))
        XCTAssertTrue(planner.receive(.version(10)))
        XCTAssertEqual(planner.flush(shown: ["profile", "today"]), [], "the same version on a reconnect refetches no versioned resource")
    }

    func testLaterVersionMarksHiddenStaleUntilShown() {
        var planner = SyncPlanner()
        planner.receive(.version(10)); _ = planner.flush(shown: ["profile"])
        XCTAssertTrue(planner.receive(.version(14)))
        XCTAssertEqual(planner.flush(shown: ["profile"]), ["profile"])
        XCTAssertFalse(planner.isStale("profile"))
        XCTAssertTrue(planner.show("memories"))
        XCTAssertFalse(planner.show("memories"))
        XCTAssertTrue(planner.isStale("rewind"))
    }

    func testChangedRefreshesOnlyListedShownResources() {
        var planner = SyncPlanner()
        planner.receive(.version(1)); _ = planner.flush(shown: [])
        XCTAssertTrue(planner.receive(.changed(version: 2, resources: ["today", "readState"], deviceId: nil)))
        XCTAssertTrue(planner.receive(.changed(version: 3, resources: ["memories"], deviceId: nil)))
        XCTAssertEqual(planner.flush(shown: ["readState", "profile"]), ["readState"])
        XCTAssertTrue(planner.isStale("today"))
        XCTAssertTrue(planner.isStale("memories"))
        XCTAssertFalse(planner.isStale("profile"))
        XCTAssertEqual(planner.lastVersion, 3)
    }

    func testOldAndEarlyNoticesAreIgnored() {
        var planner = SyncPlanner()
        XCTAssertFalse(planner.receive(.changed(version: 5, resources: ["today"], deviceId: nil)), "no version applied yet")
        planner.receive(.version(5)); _ = planner.flush(shown: [])
        XCTAssertFalse(planner.receive(.changed(version: 5, resources: ["today"], deviceId: nil)))
        XCTAssertFalse(planner.receive(.changed(version: 4, resources: ["today"], deviceId: nil)))
        XCTAssertFalse(planner.hasPending)
    }

    func testEmptyResourcesMeanEverything() {
        var planner = SyncPlanner()
        planner.receive(.version(1)); _ = planner.flush(shown: [])
        planner.receive(.changed(version: 2, resources: [], deviceId: nil))
        XCTAssertEqual(planner.flush(shown: ["tasks", "today"]), ["tasks", "today"])
        XCTAssertTrue(planner.isStale("vault"))
    }

    func testDeviceNoticesApplyOnlyToThisDevice() {
        var planner = SyncPlanner(deviceID: "mine")
        planner.receive(.version(1)); _ = planner.flush(shown: [])
        XCTAssertFalse(planner.receive(.changed(version: 2, resources: ["deviceInvocations"], deviceId: "other")))
        XCTAssertTrue(planner.receive(.changed(version: 3, resources: ["deviceRecoveries", "mainChat"], deviceId: "other")))
        XCTAssertEqual(planner.flush(shown: ["deviceRecoveries", "mainChat"]), ["mainChat"])
        XCTAssertTrue(planner.receive(.changed(version: 4, resources: ["deviceInvocations"], deviceId: "mine")))
        XCTAssertEqual(planner.flush(shown: ["deviceInvocations"]), ["deviceInvocations"])
        planner.deviceID = nil
        XCTAssertTrue(planner.receive(.changed(version: 5, resources: ["deviceInvocations"], deviceId: "other")), "unknown device id: refresh")
    }

    func testConversationNamesMatchInAnyCase() {
        var planner = SyncPlanner()
        planner.receive(.version(1)); _ = planner.flush(shown: [])
        planner.receive(.changed(version: 2, resources: ["conversation:abc-def"], deviceId: nil))
        XCTAssertEqual(planner.flush(shown: [SyncResource.conversation("ABC-DEF")]), ["conversation:abc-def"])
        var registry = SyncRegistry<Int>()
        registry.register(1, resources: ["conversation:ABC-DEF", "tasks"])
        registry.register(2, resources: ["today"])
        XCTAssertEqual(registry.shown, ["conversation:abc-def", "tasks", "today"])
        XCTAssertEqual(registry.matching(["conversation:abc-def"]), [1])
        XCTAssertEqual(Set(registry.matching(["tasks", "today"])), [1, 2])
        registry.unregister(1)
        XCTAssertEqual(registry.shown, ["today"])
    }

    func testAnswersAlreadyAtTheVersionAreNotFetchedAgain() {
        var planner = SyncPlanner()
        planner.applied("tasks", version: 12)
        planner.receive(.version(12))
        XCTAssertEqual(planner.flush(shown: ["tasks", "profile"]), ["profile"])
        planner.receive(.changed(version: 13, resources: ["tasks", "today"], deviceId: nil))
        planner.applied("today", version: 13)
        XCTAssertEqual(planner.flush(shown: ["tasks"]), ["tasks"])
        XCTAssertFalse(planner.isStale("today"), "a hidden resource read at the current version is not stale")
    }

    func testResetForgetsTheAccount() {
        var planner = SyncPlanner(deviceID: "d")
        planner.receive(.version(3)); _ = planner.flush(shown: [])
        planner.receive(.changed(version: 4, resources: ["vault"], deviceId: nil)); _ = planner.flush(shown: [])
        planner.reset()
        XCTAssertNil(planner.lastVersion)
        XCTAssertNil(planner.deviceID)
        XCTAssertFalse(planner.isStale("vault"))
    }

    func testBackoffDoublesToThirtyAndResets() {
        var backoff = SyncBackoff()
        XCTAssertEqual((0..<8).map { _ in backoff.next() }, [1, 2, 4, 8, 16, 30, 30, 30])
        backoff.reset()
        XCTAssertEqual(backoff.next(), 1)
    }

    func testDataVersionHeaderIsReadFromResponses() async throws {
        let response = HTTPURLResponse(url: URL(string: "https://x.invalid")!, statusCode: 200, httpVersion: nil, headerFields: ["Impo-Data-Version": "42"])!
        XCTAssertEqual(DataVersion.parse(response), 42)
        let session = URLSession(configuration: { let c = URLSessionConfiguration.ephemeral; c.protocolClasses = [SyncProtocol.self]; return c }())
        let client = InstantClient(baseURL: URL(string: "https://sync.invalid")!, bearerToken: "t", session: session)
        let (tasks, version) = try await DataVersion.read { try await client.tasks() }
        XCTAssertEqual(tasks.count, 0)
        XCTAssertEqual(version, 7)
    }

    func testEventsStreamSendsTheDeviceAndYieldsNotices() async throws {
        let session = URLSession(configuration: { let c = URLSessionConfiguration.ephemeral; c.protocolClasses = [SyncProtocol.self]; return c }())
        let client = InstantClient(baseURL: URL(string: "https://sync.invalid")!, bearerToken: "t", session: session)
        var notices: [SyncNotice] = []
        for try await notice in client.events(device: "install-1234") { notices.append(notice) }
        XCTAssertEqual(notices, [.version(124), .changed(version: 125, resources: ["today", "readState"], deviceId: nil),
                                 .changed(version: 126, resources: ["deviceInvocations"], deviceId: "dev"),
                                 .readState(SessionReadChange(sessionId: "s1", ownerId: "u1", lastReadSeq: 41))])
        let request = try XCTUnwrap(SyncProtocol.last)
        XCTAssertEqual(request.url?.path, "/api/v1/events")
        XCTAssertEqual(request.url?.query, "device=install-1234&client=ios")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Accept"), "text/event-stream")
    }

    func testAStreamWithoutADeviceSendsNoQuery() async throws {
        let session = URLSession(configuration: { let c = URLSessionConfiguration.ephemeral; c.protocolClasses = [SyncProtocol.self]; return c }())
        let client = InstantClient(baseURL: URL(string: "https://sync.invalid")!, bearerToken: "t", session: session)
        for try await _ in client.events() {}
        XCTAssertNil(try XCTUnwrap(SyncProtocol.last).url?.query)
    }

    func testPresenceReportsTheSessionOnScreenOnlyWhileActive() async throws {
        let session = URLSession(configuration: { let c = URLSessionConfiguration.ephemeral; c.protocolClasses = [SyncProtocol.self]; return c }())
        let client = InstantClient(baseURL: URL(string: "https://sync.invalid")!, bearerToken: "t", session: session)
        try await client.reportPresence(deviceId: "install-1234", DevicePresence(active: true, viewing: "s1"))
        var report = try XCTUnwrap(SyncProtocol.presence.last)
        XCTAssertEqual(report.method, "PUT")
        XCTAssertEqual(report.path, "/api/v1/presence/install-1234")
        XCTAssertEqual(report.body["active"] as? Bool, true)
        XCTAssertEqual((report.body["viewing"] as? [String: Any])?["sessionId"] as? String, "s1")
        try await client.reportPresence(deviceId: "install-1234", DevicePresence(active: true, viewing: nil))
        report = try XCTUnwrap(SyncProtocol.presence.last)
        XCTAssertTrue(report.body["viewing"] is NSNull)
        XCTAssertEqual(DevicePresence(active: false, viewing: "s1"), .away, "a device that is not active views nothing")
        try await client.reportPresence(deviceId: "install-1234", .away)
        report = try XCTUnwrap(SyncProtocol.presence.last)
        XCTAssertEqual(report.body["active"] as? Bool, false)
        XCTAssertTrue(report.body["viewing"] is NSNull)
    }
}

private final class SyncProtocol: URLProtocol, @unchecked Sendable {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var recorded: URLRequest?
    nonisolated(unsafe) private static var reports: [(method: String, path: String, body: [String: Any])] = []
    static var last: URLRequest? { lock.withLock { recorded } }
    static var presence: [(method: String, path: String, body: [String: Any])] { lock.withLock { reports } }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "sync.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        let events = request.url?.path.hasSuffix("/events") == true
        if events { Self.lock.withLock { Self.recorded = request } }
        if request.url?.path.contains("/presence/") == true {
            var bytes = request.httpBody ?? Data()
            if let stream = request.httpBodyStream {
                stream.open(); defer { stream.close() }
                var buffer = [UInt8](repeating: 0, count: 4096)
                while stream.hasBytesAvailable { let n = stream.read(&buffer, maxLength: buffer.count); if n <= 0 { break }; bytes.append(buffer, count: n) }
            }
            let sent = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any] ?? [:]
            Self.lock.withLock { Self.reports.append((request.httpMethod ?? "", request.url?.path ?? "", sent)) }
        }
        let body = events
            ? "event: version\ndata: {\"version\":124}\n\n: keepalive\n\nevent: changed\ndata: {\"version\":125,\"resources\":[\"today\",\"readState\"]}\n\nevent: changed\ndata: {\"version\":126,\"resources\":[\"deviceInvocations\"],\"deviceId\":\"dev\"}\n\nevent: readState\ndata: {\"sessionId\":\"s1\",\"ownerId\":\"u1\",\"lastReadSeq\":41}\n\nevent: notice\ndata: {\"eventId\":\"e1\",\"sessionId\":\"s1\",\"ownerId\":\"u1\",\"category\":\"tasks\",\"targetId\":\"t1\",\"title\":\"Done\",\"body\":\"Result\",\"failed\":false}\n\n"
            : #"{"tasks":[]}"#
        let headers = events ? ["Content-Type": "text/event-stream"] : ["Content-Type": "application/json", "Impo-Data-Version": "7"]
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: headers)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}
