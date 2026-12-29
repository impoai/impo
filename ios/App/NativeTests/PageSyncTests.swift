import XCTest
import InstantClient
@testable import Instant

@MainActor final class PageSyncTests: XCTestCase {
    func testInitialVersionSkipsResourcesReadOnOpenAndStillAppliesExplicitNotices() {
        let opened: Set = [SyncResource.family, SyncResource.gadgets, SyncResource.mainChat]
        let shown = opened.union([SyncResource.readState, SyncResource.tasks])
        var planner = SyncPlanner()
        planner.receive(.version(1))
        planner.receive(.changed(version: 2, resources: [SyncResource.gadgets], deviceId: nil))
        XCTAssertEqual(planner.flush(shown: shown, openedSeparately: opened),
                       [SyncResource.gadgets, SyncResource.readState, SyncResource.tasks])
        planner.receive(.version(3))
        XCTAssertEqual(planner.flush(shown: shown, openedSeparately: opened), shown)
    }

    func testAutomaticReadCooldownIsScopedAndExpiresWithoutARetryLoop() {
        let now = ContinuousClock.now
        var backoff = ReadBackoff()
        backoff.failed("Smiths", now: now)
        XCTAssertNotNil(backoff.deadline(for: "Smiths", now: now + .seconds(29)))
        XCTAssertNil(backoff.deadline(for: "Cedar", now: now))
        XCTAssertNil(backoff.deadline(for: "Smiths", now: now + .seconds(30)))
        backoff.succeeded("Smiths")
        XCTAssertNil(backoff.deadline(for: "Smiths", now: now))
    }

    func testSharedRefreshJoinsTheSameScopeAndLeavesOtherScopesIndependent() async throws {
        let refresh = SharedRefresh<Int>()
        var release: CheckedContinuation<Int, Never>?
        var secondEntered = false
        defer { release?.resume(returning: 0); refresh.cancelAll() }
        let first = Task {
            try await refresh.run("Personal") { await withCheckedContinuation { release = $0 } }
        }
        try await waitFor { release != nil }
        let second = Task {
            secondEntered = true
            return try await refresh.run("Personal") { XCTFail("The second caller must join"); return 0 }
        }
        try await waitFor { secondEntered }
        let separate = try await refresh.run("Group") { 2 }
        XCTAssertEqual(separate, 2)
        first.cancel()
        let continuation = release; release = nil
        continuation?.resume(returning: 1)
        let shared = try await second.value
        XCTAssertEqual(shared, 1)
        do { _ = try await first.value; XCTFail("The cancelled caller cannot apply the answer") }
        catch is CancellationError {}
        let next = try await refresh.run("Personal") { 3 }
        XCTAssertEqual(next, 3)
    }

    func testSharedRefreshCancellationCannotClearTheReplacementRead() async throws {
        let refresh = SharedRefresh<Int>()
        var releaseOld: CheckedContinuation<Int, Never>?
        var releaseNew: CheckedContinuation<Int, Never>?
        var joined = false
        defer { releaseOld?.resume(returning: 0); releaseNew?.resume(returning: 0); refresh.cancelAll() }
        let old = Task {
            try await refresh.run("Group") { await withCheckedContinuation { releaseOld = $0 } }
        }
        try await waitFor { releaseOld != nil }
        refresh.cancelAll()
        let replacement = Task {
            try await refresh.run("Group") { await withCheckedContinuation { releaseNew = $0 } }
        }
        try await waitFor { releaseNew != nil }
        let oldContinuation = releaseOld; releaseOld = nil
        oldContinuation?.resume(returning: 1)
        do { _ = try await old.value; XCTFail("The old scope read must be cancelled") }
        catch is CancellationError {}
        let waiter = Task {
            joined = true
            return try await refresh.run("Group") { XCTFail("The replacement must remain in flight"); return 0 }
        }
        try await waitFor { joined }
        let newContinuation = releaseNew; releaseNew = nil
        newContinuation?.resume(returning: 2)
        let values = try await (replacement.value, waiter.value)
        XCTAssertEqual(values.0, 2)
        XCTAssertEqual(values.1, 2)
    }

    func testRapidReturnWaitsForCancelledRefreshCleanupBeforeRefetching() async throws {
        let sync = SyncModel(), token = UUID(), probe = DelayedRefreshProbe()
        defer { probe.releaseCleanup(); sync.forget() }
        sync.register(token, resources: [SyncResource.today]) { await probe.refresh() }
        sync.receive(.version(1))
        try await waitFor { probe.starts == 1 }
        sync.unregister(token)
        try await waitFor { probe.cleaningUp }
        sync.register(token, resources: [SyncResource.today]) { await probe.refresh() }
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(probe.rejectedWhileLoading, 0, "Return must wait for the cancelled model's loading guard to clear")
        sync.receive(.changed(version: 2, resources: [SyncResource.today], deviceId: nil))
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(probe.starts, 1)
        probe.releaseCleanup()
        try await Task.sleep(for: .milliseconds(50))
        XCTAssertEqual(probe.starts, 2, "The current registration must fetch after cancellation cleanup")
        XCTAssertEqual(probe.completed, 1)
        XCTAssertEqual(probe.rejectedWhileLoading, 0)
    }

    func testOldAccountCleanupCannotDrainTheNewAccountsQueuedRefresh() async throws {
        let sync = SyncModel(), token = UUID(), old = DelayedRefreshProbe()
        var newStarts = 0
        var finishNew: CheckedContinuation<Void, Never>?
        defer { old.releaseCleanup(); finishNew?.resume(); sync.forget() }
        sync.register(token, resources: [SyncResource.today]) { await old.refresh() }
        sync.receive(.version(1))
        try await waitFor { old.starts == 1 }
        sync.unregister(token)
        try await waitFor { old.cleaningUp }
        sync.register(token, resources: [SyncResource.today]) { await old.refresh() }
        sync.forget()
        sync.register(token, resources: [SyncResource.today]) {
            newStarts += 1
            if newStarts == 1 { await withCheckedContinuation { finishNew = $0 } }
        }
        sync.receive(.version(10))
        try await waitFor { newStarts == 1 }
        old.releaseCleanup()
        try await Task.sleep(for: .milliseconds(30))
        sync.receive(.changed(version: 11, resources: [SyncResource.today], deviceId: nil))
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(newStarts, 1, "An old account's completion must not remove the current run")
        let continuation = finishNew; finishNew = nil; continuation?.resume()
        try await waitFor { newStarts == 2 }
        XCTAssertEqual(old.completed, 0)
    }

    private func waitFor(_ condition: () -> Bool) async throws {
        for _ in 0..<200 {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        _ = try XCTUnwrap(condition() ? true : nil, "Refresh did not reach the expected lifecycle point")
    }

    func testReturningPageRefreshesHiddenNoticeOnceWithoutRepeatingOnUnchangedReturn() async throws {
        let sync = SyncModel(), token = UUID()
        var starts = 0
        let refresh: @MainActor () async -> Void = { starts += 1 }
        sync.register(token, resources: [SyncResource.today], refresh: refresh)
        sync.receive(.version(1))
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(starts, 1)
        sync.applied(SyncResource.today, version: 1)
        sync.unregister(token)

        sync.receive(.changed(version: 2, resources: [SyncResource.today], deviceId: nil))
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(starts, 1, "A previously visited hidden page must not refresh")
        sync.register(token, resources: [SyncResource.today], refresh: refresh)
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(starts, 2, "planner.show must consume the hidden invalidation on activation")
        sync.applied(SyncResource.today, version: 2)
        sync.unregister(token)
        sync.register(token, resources: [SyncResource.today], refresh: refresh)
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(starts, 2, "Returning without another invalidation does not duplicate the fetch")
        sync.forget()
    }

    func testHiddenPageDefersNoticesAndCancelsWorkWithoutLosingItsRefresh() async throws {
        let sync = SyncModel(), token = UUID()
        var starts = 0, running = 0
        let refresh: @MainActor () async -> Void = {
            starts += 1; running += 1
            defer { running -= 1 }
            do { try await Task.sleep(for: .seconds(30)) } catch {}
        }
        sync.receive(.version(1))
        try await Task.sleep(for: .milliseconds(300))
        sync.receive(.changed(version: 2, resources: [SyncResource.today], deviceId: nil))
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(starts, 0, "A hidden retained page must not fetch")
        sync.register(token, resources: [SyncResource.today], refresh: refresh)
        await Task.yield()
        XCTAssertEqual(starts, 1)
        XCTAssertEqual(running, 1)
        sync.unregister(token)
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(running, 0)
        sync.register(token, resources: [SyncResource.today], refresh: refresh)
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(starts, 2, "The cancelled refresh must resume once when shown again")
        // An old cancellation completion must not remove the new registration's task.
        sync.receive(.changed(version: 3, resources: [SyncResource.today], deviceId: nil))
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(running, 1)
        sync.forget()
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(running, 0)
    }
}

/// A model whose cancellation handler needs asynchronous cleanup before its loading guard clears.
@MainActor private final class DelayedRefreshProbe {
    private(set) var starts = 0
    private(set) var completed = 0
    private(set) var rejectedWhileLoading = 0
    private(set) var cleaningUp = false
    private var loading = false
    private var cleanup: CheckedContinuation<Void, Never>?

    func refresh() async {
        guard !loading else { rejectedWhileLoading += 1; return }
        loading = true; starts += 1
        defer { loading = false }
        if starts == 1 {
            do { try await Task.sleep(for: .seconds(30)) }
            catch {
                cleaningUp = true
                await withCheckedContinuation { cleanup = $0 }
                return
            }
        }
        completed += 1
    }

    func releaseCleanup() { let continuation = cleanup; cleanup = nil; continuation?.resume() }
}

/// A delayed session read must not consume the notice that announces its finished summary.
@MainActor final class RewindRefreshTests: XCTestCase {
    func testCompletionNoticeReplacesInitialReadWithoutLeavingTheTab() async throws {
        let fixture = RewindRefreshFixture()
        defer { fixture.close() }
        let model = EchoSessionsModel()
        model.configure(scope: "rewind-refresh", client: fixture.client)
        let initial = Task { await model.refresh() }
        try await fixture.waitForFirstRequest()
        let sync = SyncModel(), token = UUID()
        defer { sync.forget() }
        sync.register(token, resources: [SyncResource.rewind]) { await model.refresh() }
        sync.receive(.version(1))
        sync.receive(.changed(version: 2, resources: [SyncResource.rewind], deviceId: nil))
        try await Task.sleep(for: .milliseconds(350))
        XCTAssertEqual(RewindRefreshProtocol.state.count, 2, "Completion must fetch again even while the initial snapshot is loading")
        XCTAssertEqual(model.items.first?.title, "The finished conversation")
        XCTAssertEqual(model.items.first?.status, "summarized")
        RewindRefreshProtocol.state.releaseFirst()
        await initial.value
        XCTAssertEqual(model.items.first?.title, "The finished conversation", "The older response must not roll the title back")
        XCTAssertEqual(model.items.first?.status, "summarized")
        XCTAssertFalse(model.loading)
    }

    func testCompletionRefreshDuringPaginationPreservesHistoryAndFencesOldPage() async throws {
        let fixture = RewindRefreshFixture()
        defer { fixture.close() }
        let model = EchoSessionsModel()
        model.configure(scope: "rewind-refresh", client: fixture.client)
        model.items = try [fixture.session(id: "rewind"), fixture.session(id: "older", startedAt: "2026-11-06T09:00:00Z")]
        model.cursor = "earlier"
        let page = Task { await model.refresh(more: true) }
        try await fixture.waitForFirstRequest()
        await model.refresh()
        XCTAssertEqual(model.items.first?.title, "The finished conversation")
        XCTAssertEqual(model.items.map(\.id), ["rewind", "older"])
        RewindRefreshProtocol.state.releaseFirst()
        await page.value
        XCTAssertEqual(model.items.map(\.id), ["rewind", "older"], "Obsolete pagination cannot replace the fresh rows")
        XCTAssertEqual(model.cursor, "earlier", "The loaded history still owns its earlier-page cursor")
    }

    func testCompletionNoticeAlsoReplacesInitialNotesRead() async throws {
        let fixture = RewindRefreshFixture()
        defer { fixture.close() }
        let model = EchoNotesModel()
        model.configure(scope: "rewind-refresh", client: fixture.client)
        let initial = Task { await model.refresh() }
        try await fixture.waitForFirstRequest()
        await model.refresh()
        XCTAssertEqual(model.notes.first?.title, "The finished conversation")
        RewindRefreshProtocol.state.releaseFirst()
        await initial.value
        XCTAssertEqual(model.notes.first?.title, "The finished conversation")
        XCTAssertFalse(model.loading)
    }

    func testAccountSwitchFencesLateSessionRead() async throws {
        let fixture = RewindRefreshFixture()
        defer { fixture.close() }
        let model = EchoSessionsModel()
        model.configure(scope: "first-owner", client: fixture.client)
        let initial = Task { await model.refresh() }
        try await fixture.waitForFirstRequest()
        model.configure(scope: "second-owner", client: fixture.client)
        await model.refresh()
        RewindRefreshProtocol.state.releaseFirst()
        await initial.value
        XCTAssertEqual(model.items.first?.title, "The finished conversation")
        XCTAssertFalse(model.loading)
    }
}

@MainActor private final class RewindRefreshFixture {
    let http: URLSession
    let client: InstantClient
    init() {
        RewindRefreshProtocol.state.reset()
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [RewindRefreshProtocol.self]
        http = URLSession(configuration: config)
        client = InstantClient(baseURL: URL(string: "https://rewind-refresh.invalid")!, bearerToken: "synthetic", session: http)
    }
    func close() { RewindRefreshProtocol.state.releaseFirst(); http.invalidateAndCancel() }
    func waitForFirstRequest() async throws {
        for _ in 0..<200 {
            if RewindRefreshProtocol.state.holding { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("The initial request was not held")
        throw URLError(.timedOut)
    }
    func session(id: String, startedAt: String = "2026-11-07T09:00:00Z") throws -> EchoSession {
        let json: [String: Any] = ["id": id, "startedAt": startedAt, "status": "ended", "recordingCount": 1, "timeZone": "UTC"]
        return try JSONDecoder().decode(EchoSession.self, from: JSONSerialization.data(withJSONObject: json))
    }
}

private final class RewindRefreshProtocol: URLProtocol, @unchecked Sendable {
    final class State: @unchecked Sendable {
        private let lock = NSLock()
        private var requests = 0
        private var held: RewindRefreshProtocol?
        var count: Int { lock.withLock { requests } }
        var holding: Bool { lock.withLock { held != nil } }
        func reset() { lock.withLock { requests = 0; held = nil } }
        func holdFirst(_ request: RewindRefreshProtocol) -> Bool {
            lock.withLock {
                requests += 1
                guard requests == 1 else { return false }
                held = request; return true
            }
        }
        func releaseFirst() {
            let request = lock.withLock { let request = held; held = nil; return request }
            request?.reply(finished: false)
        }
    }
    static let state = State()
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "rewind-refresh.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() { if !Self.state.holdFirst(self) { reply(finished: true) } }
    override func stopLoading() {}
    func reply(finished: Bool) {
        let time = "2026-11-07T09:00:00Z"
        let session: [String: Any] = ["id": "rewind", "startedAt": time, "endedAt": time, "status": finished ? "summarized" : "ended", "recordingCount": 1, "timeZone": "UTC"].merging(finished ? ["title": "The finished conversation", "noteId": "rewind"] : [:]) { _, next in next }
        let body: [String: Any]
        if request.url?.path.hasSuffix("/echo/notes") == true {
            body = ["notes": finished ? [["id": "rewind", "status": "ready", "title": "The finished conversation", "startedAt": time, "endedAt": time, "updatedAt": time]] : [], "nextCursor": NSNull()]
        } else { body = ["sessions": [session], "nextCursor": NSNull()] }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "application/json", "Impo-Data-Version": finished ? "2" : "1"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: body))
        client?.urlProtocolDidFinishLoading(self)
    }
}

@MainActor final class RewindReadingTests: XCTestCase {
    private func session(_ texts: [(String, String, String)], done: Bool = true) throws -> EchoSession {
        let sources = texts.enumerated().map { index, item in
            ["id": "s\(index)", "recordingId": item.2, "speaker": item.1, "isSelf": false, "excludedFromMemory": false,
             "text": item.0, "startedAt": "2026-11-10T00:00:00Z", "endedAt": "2026-11-10T00:00:01Z", "timePrecision": "utterance"] as [String: Any]
        }
        let data = try JSONSerialization.data(withJSONObject: ["id": "s", "startedAt": "2026-11-10T00:00:00Z", "status": "summarized", "recordingCount": 1, "timeZone": "UTC", "speakers": ["status": done ? "done" : "pending"], "transcription": sources])
        return try JSONDecoder().decode(EchoSession.self, from: data)
    }
    func testListAndDetailNameWhoRecordedSomeoneElsesFamilyRewind() throws {
        let data = try JSONSerialization.data(withJSONObject: ["id": "r", "startedAt": "2026-11-10T07:35:00Z", "endedAt": "2026-11-10T07:39:46Z", "status": "summarized",
                                                               "recordingCount": 1, "timeZone": "UTC", "author": ["kind": "member", "userId": "u", "name": "jian cai", "imageUrl": NSNull(), "self": false]])
        var session = try JSONDecoder().decode(EchoSession.self, from: data)
        let time = ListeningSegment.parse(session.startedAt)!.formatted(date: .omitted, time: .shortened)
        let end = ListeningSegment.parse(session.endedAt!)!.formatted(date: .omitted, time: .shortened)
        let duration = Duration.seconds(286).formatted(.units(allowed: [.minutes, .seconds], width: .abbreviated)
            .locale(Locale(identifier: InterfaceLanguage.current)))
        XCTAssertEqual(RewindReading.caption(session), "\(time) · \(duration) · Recorded by jian cai")
        XCTAssertEqual(RewindReading.span(session.startedAt, session.endedAt, author: session.author), "\(time) – \(end) · Recorded by jian cai")
        XCTAssertEqual(RewindReading.span(session.startedAt, nil, author: session.author), "\(time) · Recorded by jian cai", "a session without its Note yet")
        // The reader's own Family Rewind and a Personal one: no label in either place.
        for author in [MessageAuthor(name: "Ada", isSelf: true, kind: "member", userId: "a"), nil] {
            session.author = author
            XCTAssertEqual(RewindReading.caption(session), "\(time) · \(duration)")
            XCTAssertEqual(RewindReading.span(session.startedAt, session.endedAt, author: author), "\(time) – \(end)")
        }
    }
    func testRecordingDurationIsElapsedAndMissingEndIsUnknown() {
        let locale = Locale(identifier: InterfaceLanguage.current)
        XCTAssertEqual(RewindReading.duration("2026-11-10T00:00:00Z", "2026-11-10T03:05:00Z"),
                       Duration.seconds(11_100).formatted(.units(allowed: [.hours, .minutes], width: .abbreviated).locale(locale)))
        XCTAssertEqual(RewindReading.duration("2026-11-10T00:00:00Z", "2026-11-10T00:01:02Z"),
                       Duration.seconds(62).formatted(.units(allowed: [.minutes, .seconds], width: .abbreviated).locale(locale)))
        XCTAssertNil(RewindReading.duration("invalid", "invalid"))
        XCTAssertNil(RewindReading.duration("2026-11-10T00:00:00Z", nil))
        XCTAssertNil(RewindReading.duration("2026-11-10T01:00:00Z", "2026-11-10T00:00:00Z"))
    }
    func testParagraphsCombineSpeechButKeepExplicitBreaksAndSpeakerChanges() throws {
        let value = try session([("Hello.", "S0", "r"), ("More words.\n\nAnother paragraph.", "S0", "r"), ("Reply.", "S1", "r")])
        XCTAssertEqual(RewindReading.paragraphs(value).map(\.text), ["Hello. More words.", "Another paragraph.", "Reply."])
        XCTAssertEqual(RewindReading.paragraphs(value).map(\.showSpeaker), [true, false, true])
        XCTAssertEqual(RewindReading.plainText(value), "Speaker 1:\nHello. More words.\n\nAnother paragraph.\n\nSpeaker 2:\nReply.")
    }
    func testBatchLocalLabelsNeverMergeAndLongUnicodeTextKeepsItsWords() throws {
        let value = try session([("Hello.", "A", "r1"), ("Next.", "A", "r2")], done: false)
        XCTAssertEqual(RewindReading.paragraphs(value).count, 2)
        let original = String(repeating: "这是原文🙂。", count: 100)
        let long = try session([(original, "S0", "r")])
        XCTAssertGreaterThan(RewindReading.paragraphs(long).count, 1)
        XCTAssertEqual(RewindReading.paragraphs(long).map(\.text).joined(), original)
    }
}
