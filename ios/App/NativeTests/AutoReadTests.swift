import Foundation
import InstantClient
import XCTest
@testable import Instant

/// Auto read in Main Chat and the automatic read's retries (contracts/message-actions.md, Auto read).
@MainActor final class AutoReadTests: XCTestCase {
    private let family = "7d0c2a8e-4a51-4d0e-9a55-0d7c7f1b2a10"
    private let front = AutoRead.Screen(foreground: true, mainChat: true, covered: false, listening: false)

    override func tearDown() async throws {
        ReadAloudPlayer.shared.stop()
        ReadAloudPlayer.shared.retryDelays = AutoRead.retryDelays
        try await super.tearDown()
    }


    func testSwitchIsOffByDefaultRememberedAndKeptBySignOutAndSwitches() throws {
        let suite = "auto-read-" + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        XCTAssertEqual(AutoRead.key, "chat.autoRead")
        XCTAssertFalse(defaults.bool(forKey: AutoRead.key), "Off until the person turns it on")
        defaults.set(true, forKey: AutoRead.key)
        let model = AppModel(defaults: defaults)
        model.switchContext(to: family)
        model.switchContext(to: nil)
        XCTAssertTrue(defaults.bool(forKey: AutoRead.key), "Switching between Personal and a Family keeps it")
        model.resetDemo()
        XCTAssertTrue(defaults.bool(forKey: AutoRead.key), "Sign-out (which resets the account's keys) keeps the device's choice")
        XCTAssertTrue(try XCTUnwrap(UserDefaults(suiteName: suite)).bool(forKey: AutoRead.key), "Remembered on this device")
    }

    func testSwitchLabelAndNotices() {
        XCTAssertEqual(AutoRead.label, "Read replies aloud")
        XCTAssertEqual(AutoRead.notice(on: true), "Replies will be read aloud")
        XCTAssertEqual(AutoRead.notice(on: false), "Replies won't be read aloud")
    }

    func testChatHeaderSpeechCueFollowsPlaybackAndReduceMotion() {
        for reduceMotion in [false, true] {
            XCTAssertEqual(ChatHeaderSpeechCue(phase: .idle, reduceMotion: reduceMotion), .hidden)
            XCTAssertEqual(ChatHeaderSpeechCue(phase: .loading, reduceMotion: reduceMotion), .hidden)
        }
        XCTAssertEqual(ChatHeaderSpeechCue(phase: .playing, reduceMotion: false), .animated)
        XCTAssertEqual(ChatHeaderSpeechCue(phase: .playing, reduceMotion: true), .still)
    }


    func testOnlyAnOwnReplyEndingCompletedWithTextIsReadable() {
        func readable(own: Bool = true, id: String? = "reply", status: String? = "completed", failed: Bool = false,
                      aborted: Bool = false, text: String = "The answer.") -> String? {
            AutoRead.readable(own: own, messageID: id, status: status, failed: failed, aborted: aborted, text: text)
        }
        XCTAssertEqual(readable(), "reply")
        XCTAssertNil(readable(own: false), "Another device's or Family member's message, or a reply running at open")
        XCTAssertNil(readable(status: "failed", failed: true))
        XCTAssertNil(readable(failed: true), "A reply with stream errors failed")
        XCTAssertNil(readable(status: "cancelled", aborted: true))
        XCTAssertNil(readable(aborted: true))
        XCTAssertNil(readable(status: nil))
        XCTAssertNil(readable(text: " \n"), "Nothing to read")
        XCTAssertNil(readable(id: nil))
    }

    func testAReadableEndIsReadOnlyWithTheSwitchOnAndMainChatInFront() {
        let end = AppModel.ReplyEnd(failed: false, autoRead: "reply")
        XCTAssertEqual(AutoRead.message(for: end, enabled: true, screen: front), "reply")
        XCTAssertNil(AutoRead.message(for: end, enabled: false, screen: front), "Switch off: nothing is read on its own")
        var background = front; background.foreground = false
        XCTAssertNil(AutoRead.message(for: end, enabled: true, screen: background), "The app is in the background")
        var otherTab = front; otherTab.mainChat = false
        XCTAssertNil(AutoRead.message(for: end, enabled: true, screen: otherTab), "Another tab or Settings is in front")
        var covered = front; covered.covered = true
        XCTAssertNil(AutoRead.message(for: end, enabled: true, screen: covered), "A Task, a Call or a sheet is in front")
        var listening = front; listening.listening = true
        XCTAssertNil(AutoRead.message(for: end, enabled: true, screen: listening), "Hold to talk records")
        XCTAssertNil(AutoRead.message(for: AppModel.ReplyEnd(failed: false), enabled: true, screen: front), "Not a readable end")
        XCTAssertNil(AutoRead.message(for: AppModel.ReplyEnd(failed: true), enabled: true, screen: front))
        XCTAssertNil(AutoRead.message(for: nil, enabled: true, screen: front))
    }


    func testOwnSendThatEndsCompletedWithTextIsReadable() async throws {
        let fixture = AutoReadFixture(self)
        XCTAssertTrue(fixture.model.send("Read me the answer"))
        try await wait { AutoReadProtocol.state(fixture.host).streams == 1 && fixture.model.mainChatSync.ready }
        XCTAssertNil(fixture.model.replyEnded)
        AutoReadProtocol.holdSync(fixture.host)
        AutoReadProtocol.finish(fixture.host, status: "completed", text: "Here is the answer.")
        try await wait { fixture.model.replyEnded != nil }
        XCTAssertEqual(fixture.model.replyEnded?.autoRead, "reply")
        XCTAssertEqual(AutoRead.message(for: fixture.model.replyEnded, enabled: true, screen: front), "reply")
        try await wait { !fixture.model.isThinking }
        XCTAssertEqual(fixture.model.messages.last?.id, "reply", "The read reply is the one on screen")
        AutoReadProtocol.releaseSync(fixture.host)
        await fixture.model.restoreConversation()
        XCTAssertEqual(fixture.model.messages.last?.text, "Here is the answer.")
    }

    func testTheThinkingRowStaysUntilAReplyStreamedWithoutTextIsListed() async throws {
        let fixture = AutoReadFixture(self)
        XCTAssertTrue(fixture.model.send("Cards only"))
        try await wait { AutoReadProtocol.state(fixture.host).streams == 1 && fixture.model.mainChatSync.ready }
        XCTAssertTrue(thinking(fixture.model))
        let replyRow = ChatRowIdentity.rowIDs(fixture.model.visibleChatMessages).last
        AutoReadProtocol.holdSync(fixture.host)
        AutoReadProtocol.finish(fixture.host, status: "completed", text: "")
        try await wait { fixture.model.replyEnded != nil }
        XCTAssertFalse(fixture.model.isThinking, "The run is over")
        XCTAssertFalse(fixture.model.messages.contains { $0.id == "reply" }, "The reply has nothing to show yet")
        XCTAssertTrue(thinking(fixture.model), "Thinking stays in the reply's row")
        XCTAssertEqual(ChatRowIdentity.rowIDs(fixture.model.visibleChatMessages).last, replyRow)
        AutoReadProtocol.finished(fixture.host, text: "Here are the cards.")
        AutoReadProtocol.releaseSync(fixture.host)
        try await wait { fixture.model.messages.last?.id == "reply" }
        XCTAssertEqual(fixture.model.messages.last?.text, "Here are the cards.")
        XCTAssertFalse(thinking(fixture.model), "The reply shows in the same row in the same update")
        XCTAssertEqual(ChatRowIdentity.rowIDs(fixture.model.visibleChatMessages).last, replyRow)
    }

    func testTheThinkingRowStaysBetweenTheFinishOfAReplyWithoutTextAndTheEndOfItsStream() async throws {
        let fixture = AutoReadFixture(self)
        XCTAssertTrue(fixture.model.send("Debug trace"))
        try await wait { AutoReadProtocol.state(fixture.host).streams == 1 && fixture.model.mainChatSync.ready }
        AutoReadProtocol.holdSync(fixture.host)
        AutoReadProtocol.finish(fixture.host, status: "completed", text: "", closes: false)
        try await wait { !fixture.model.isThinking }
        XCTAssertNil(fixture.model.replyEnded, "The stream has sent finish but not its end")
        XCTAssertFalse(fixture.model.messages.contains { $0.id == "reply" })
        XCTAssertTrue(thinking(fixture.model), "The run is over, but its reply has nothing to show yet")
        AutoReadProtocol.sendDone(fixture.host)
        try await wait { fixture.model.replyEnded != nil }
        XCTAssertTrue(thinking(fixture.model))
        AutoReadProtocol.finished(fixture.host, text: "Here it is.")
        AutoReadProtocol.releaseSync(fixture.host)
        try await wait { fixture.model.messages.last?.id == "reply" }
        XCTAssertFalse(thinking(fixture.model))
    }

    func testASecondSendWhileAReplyStreamsKeepsThatReplyBetweenTheTwoQuestions() async throws {
        let fixture = AutoReadFixture(self)
        await fixture.model.restoreConversation()
        XCTAssertTrue(fixture.model.mainChatSync.ready, "Each send then replaces the chat from the device's synced history")
        AutoReadProtocol.holdSync(fixture.host)
        XCTAssertTrue(fixture.model.send("First question"))
        try await wait { AutoReadProtocol.state(fixture.host).streams == 1 }
        let first = try XCTUnwrap(fixture.model.messages.last).id
        AutoReadProtocol.stream(fixture.host, run: "run", [#"{"type":"start","messageId":"reply"}"#, #"{"type":"text-start","id":"t"}"#,
                                                          #"{"type":"text-delta","id":"t","delta":"First words"}"#], closes: false)
        try await wait { fixture.model.messages.last?.id == "reply" }
        XCTAssertTrue(fixture.model.send("Second question"))
        try await wait { AutoReadProtocol.state(fixture.host).streams == 2 }
        let second = try XCTUnwrap(fixture.model.messages.last).id
        XCTAssertEqual(fixture.model.messages.suffix(3).map(\.id), [first, "reply", second], "The first reply stays on screen")
        XCTAssertEqual(fixture.model.messages.first { $0.id == "reply" }?.text, "First words")
        AutoReadProtocol.stream(fixture.host, run: "run2", [#"{"type":"start","messageId":"reply2"}"#, #"{"type":"text-start","id":"t"}"#,
                                                           #"{"type":"text-delta","id":"t","delta":"Second answer"}"#, #"{"type":"text-end","id":"t"}"#,
                                                           #"{"type":"finish"}"#, "[DONE]"], closes: true)
        try await wait { fixture.model.messages.last?.id == "reply2" }
        XCTAssertEqual(fixture.model.messages.suffix(4).map(\.id), [first, "reply", second, "reply2"])
        XCTAssertEqual(fixture.model.messages.first { $0.id == "reply" }?.text, "First words")
    }

    func testAReplyThatStreamsBeforeHistoryHasTheQuestionShowsBelowIt() async throws {
        let fixture = AutoReadFixture(self)
        await fixture.model.restoreConversation()
        AutoReadProtocol.holdSync(fixture.host)
        XCTAssertTrue(fixture.model.send("Question"))
        try await wait { AutoReadProtocol.state(fixture.host).streams == 1 }
        let question = try XCTUnwrap(fixture.model.messages.last)
        XCTAssertEqual(question.role, "user")
        AutoReadProtocol.finish(fixture.host, status: "completed", text: "Answer")
        try await wait { fixture.model.replyEnded != nil }
        XCTAssertEqual(fixture.model.messages.suffix(2).map(\.id), [question.id, "reply"], "The reply of this send's run shows below it")
        let rows = Array(ChatRowIdentity.rowIDs(fixture.model.messages).suffix(2))
        XCTAssertEqual(rows, [question.id, "reply:" + question.id], "The reply is in the row that showed Thinking")
        AutoReadProtocol.releaseSync(fixture.host)
        try await wait { fixture.model.messages.contains { $0.id == "user" } }
        XCTAssertEqual(fixture.model.messages.suffix(2).map(\.id), ["user", "reply"])
        XCTAssertEqual(Array(ChatRowIdentity.rowIDs(fixture.model.messages).suffix(2)), rows, "Synced history fills the same two rows")
    }

    func testOwnVoiceSendIsReadableToo() async throws {
        let fixture = AutoReadFixture(self)
        XCTAssertTrue(fixture.model.sendVoice(VoiceClip(data: Data("clip".utf8), mimeType: "audio/mp4")))
        try await wait { AutoReadProtocol.state(fixture.host).streams == 1 }
        AutoReadProtocol.finish(fixture.host, status: "completed", text: "Spoken answer.")
        try await wait { fixture.model.replyEnded != nil }
        XCTAssertEqual(fixture.model.replyEnded?.autoRead, "reply")
    }

    func testFailedCancelledAndEmptyOwnRepliesAreNotRead() async throws {
        let failed = AutoReadFixture(self)
        XCTAssertTrue(failed.model.send("Fail please"))
        try await wait { AutoReadProtocol.state(failed.host).streams == 1 }
        AutoReadProtocol.finish(failed.host, status: "failed", text: "")
        try await wait { failed.model.replyEnded != nil }
        XCTAssertEqual(failed.model.replyEnded?.failed, true)
        XCTAssertNil(failed.model.replyEnded?.autoRead)

        let cancelled = AutoReadFixture(self)
        XCTAssertTrue(cancelled.model.send("Stop please"))
        try await wait { AutoReadProtocol.state(cancelled.host).streams == 1 }
        AutoReadProtocol.finish(cancelled.host, status: "cancelled", text: "")
        try await wait { AutoReadProtocol.state(cancelled.host).reads >= 2 && !cancelled.model.isThinking }
        XCTAssertNil(cancelled.model.replyEnded, "A stopped reply is not an end at all")

        let empty = AutoReadFixture(self)
        XCTAssertTrue(empty.model.send("Cards only"))
        try await wait { AutoReadProtocol.state(empty.host).streams == 1 }
        AutoReadProtocol.finish(empty.host, status: "completed", text: "")
        try await wait { empty.model.replyEnded != nil }
        XCTAssertNil(empty.model.replyEnded?.autoRead, "Nothing to read")
    }

    func testAReplyAlreadyRunningAtOpenIsFollowedButNotRead() async throws {
        let fixture = AutoReadFixture(self)
        AutoReadProtocol.running(fixture.host)
        let restore = Task { await fixture.model.restoreConversation() }
        try await wait { AutoReadProtocol.state(fixture.host).streams == 1 }
        AutoReadProtocol.finish(fixture.host, status: "completed", text: "Started on another device.")
        await restore.value
        XCTAssertNotNil(fixture.model.replyEnded, "The finish still taps")
        XCTAssertNil(fixture.model.replyEnded?.autoRead, "Another device's message, or a reply running at open")
        XCTAssertEqual(AutoReadProtocol.state(fixture.host).posts, 0)
    }

    func testAFamilyMembersReplyIsFollowedButNotRead() async throws {
        let fixture = AutoReadFixture(self)
        AutoReadProtocol.running(fixture.host, owner: family)
        fixture.model.switchContext(to: family)
        try await wait { AutoReadProtocol.state(fixture.host).streams == 1 }
        XCTAssertEqual(AutoReadProtocol.state(fixture.host).owners.last, family)
        AutoReadProtocol.finish(fixture.host, status: "completed", text: "A reply to another member.")
        try await wait { fixture.model.replyEnded != nil }
        XCTAssertNil(fixture.model.replyEnded?.autoRead)
    }

    func testHistoryCacheAndReopenLoadsNeverEndAReply() async throws {
        let fixture = AutoReadFixture(self)
        AutoReadProtocol.finished(fixture.host, text: "An old answer.")
        await fixture.model.restoreConversation()
        XCTAssertEqual(fixture.model.messages.last?.text, "An old answer.")
        fixture.model.suspendStream()
        await fixture.model.restoreConversation()
        let reopened = fixture.reopen()
        let reads = AutoReadProtocol.state(fixture.host).reads
        AutoReadProtocol.holdSync(fixture.host)
        let restore = Task { await reopened.restoreConversation() }
        try await wait { AutoReadProtocol.state(fixture.host).reads > reads }
        XCTAssertEqual(reopened.messages.last?.text, "An old answer.", "The SQLite answer is visible while sync is held")
        AutoReadProtocol.releaseSync(fixture.host)
        await restore.value
        fixture.model.switchContext(to: family)
        fixture.model.switchContext(to: nil)
        try await wait { !fixture.model.isLoadingHistory && !fixture.model.isThinking }
        XCTAssertNil(fixture.model.replyEnded)
        XCTAssertNil(reopened.replyEnded)
        XCTAssertEqual(AutoReadProtocol.state(fixture.host).streams, 0)
    }

    // MARK: The automatic read's retries

    func testAutomaticSpeechLinkAsksAgainAfterOneAndThreeSecondsOn404And409() async throws {
        var sleeps: [Duration] = []
        var answers: [Error?] = [api(404, "not_found"), api(409, "nothing_to_read"), nil]
        let url = URL(string: "https://api.example/api/v1/speech/token")!
        let got = try await AutoRead.speechURL(retryingAfter: AutoRead.retryDelays, sleep: { sleeps.append($0) }) {
            if let error = answers.removeFirst() { throw error }
            return url
        }
        XCTAssertEqual(got, url)
        XCTAssertEqual(sleeps, [.seconds(1), .seconds(3)])

        sleeps = []
        var attempts = 0
        do {
            _ = try await AutoRead.speechURL(retryingAfter: AutoRead.retryDelays, sleep: { sleeps.append($0) }) {
                attempts += 1; throw api(404, "not_found")
            }
            XCTFail("Gives up after the last retry")
        } catch let error as InstantAPIError { XCTAssertEqual(error.statusCode, 404) }
        XCTAssertEqual(attempts, 3)
        XCTAssertEqual(sleeps, [.seconds(1), .seconds(3)])
    }

    func testATapAndOtherErrorsNeverRetry() async throws {
        var attempts = 0
        do {
            _ = try await AutoRead.speechURL(retryingAfter: [], sleep: { _ in XCTFail("A tap never waits") }) {
                attempts += 1; throw api(404, "not_found")
            }
            XCTFail("A tap's 404 fails at once")
        } catch {}
        XCTAssertEqual(attempts, 1)
        attempts = 0
        do {
            _ = try await AutoRead.speechURL(retryingAfter: AutoRead.retryDelays, sleep: { _ in XCTFail("Only 404/409 wait") }) {
                attempts += 1; throw api(503, "voice_unavailable")
            }
            XCTFail("A 503 fails at once")
        } catch {}
        XCTAssertEqual(attempts, 1)
    }

    func testAutomaticReadShowsLoadingThroughItsRetriesThenTheFailureNotice() async throws {
        let speech = SpeechFixture(self)
        let player = ReadAloudPlayer.shared
        player.retryDelays = [.milliseconds(30), .milliseconds(30)]
        player.autoStart(messageID: "reply", client: speech.client, keepRecordingSession: false)
        XCTAssertEqual(player.phase(for: "reply"), .loading, "The filled button with a spinner while it waits")
        XCTAssertTrue(player.automatic)
        try await wait { player.failedMessageID == "reply" }
        XCTAssertEqual(SpeechProtocol.attempts(speech.host, "reply"), 3)
        XCTAssertEqual(player.phase(for: "reply"), .idle)
        XCTAssertFalse(player.automatic)
    }

    func testPendingRetriesEndAtARowTapASendTheSwitchOffAndANewRead() async throws {
        let speech = SpeechFixture(self)
        let player = ReadAloudPlayer.shared
        player.retryDelays = [.milliseconds(200), .milliseconds(200)]

        // A tap in a reply's action row.
        player.autoStart(messageID: "reply", client: speech.client, keepRecordingSession: false)
        try await wait { SpeechProtocol.attempts(speech.host, "reply") == 1 }
        player.cancelPendingRetries()
        XCTAssertEqual(player.phase(for: "reply"), .idle)
        try await Task.sleep(for: .milliseconds(500))
        XCTAssertEqual(SpeechProtocol.attempts(speech.host, "reply"), 1, "No retry after the tap")
        XCTAssertNil(player.failedMessageID, "Cancelled quietly, without the failure notice")

        // Sending another message.
        player.autoStart(messageID: "second", client: speech.client, keepRecordingSession: false)
        try await wait { SpeechProtocol.attempts(speech.host, "second") == 1 }
        let chat = AppModel(defaults: speech.defaults)
        XCTAssertTrue(chat.send("Another question"))
        XCTAssertEqual(player.phase(for: "second"), .idle)
        try await Task.sleep(for: .milliseconds(500))
        XCTAssertEqual(SpeechProtocol.attempts(speech.host, "second"), 1)

        // Turning the switch off stops it.
        player.autoStart(messageID: "third", client: speech.client, keepRecordingSession: false)
        try await wait { SpeechProtocol.attempts(speech.host, "third") == 1 }
        player.stop()
        try await Task.sleep(for: .milliseconds(500))
        XCTAssertEqual(SpeechProtocol.attempts(speech.host, "third"), 1)

        // A newer reply starting to read (here a tap on another reply, whose own 404 fails at once).
        player.autoStart(messageID: "fourth", client: speech.client, keepRecordingSession: false)
        try await wait { SpeechProtocol.attempts(speech.host, "fourth") == 1 }
        player.toggle(messageID: "tapped", client: speech.client, keepRecordingSession: false)
        try await wait { player.failedMessageID == "tapped" }
        try await Task.sleep(for: .milliseconds(500))
        XCTAssertEqual(SpeechProtocol.attempts(speech.host, "fourth"), 1)
        XCTAssertEqual(SpeechProtocol.attempts(speech.host, "tapped"), 1, "A tap does not retry")
    }

    func testARowTapOrSendNeverStopsATappedRead() async throws {
        let speech = SpeechFixture(self)
        let player = ReadAloudPlayer.shared
        // The tapped reply's request is held, so it stays loading.
        player.toggle(messageID: "held", client: speech.client, keepRecordingSession: false)
        try await wait { SpeechProtocol.attempts(speech.host, "held") == 1 }
        player.cancelPendingRetries()
        XCTAssertEqual(player.phase(for: "held"), .loading)
        XCTAssertFalse(player.automatic)
    }

    func testVoiceInputAndCallStopReadAloud() async throws {
        let speech = SpeechFixture(self)
        let player = ReadAloudPlayer.shared
        player.retryDelays = [.seconds(5), .seconds(5)]

        player.autoStart(messageID: "reply", client: speech.client, keepRecordingSession: false)
        try await wait { SpeechProtocol.attempts(speech.host, "reply") == 1 }
        let dictation = VoiceDictation(fixture: "hello")
        XCTAssertTrue(dictation.begin(handsFree: false, sendsOnRelease: true, target: "test", owner: UUID()) { _, _ in })
        XCTAssertEqual(player.phase(for: "reply"), .idle, "Hold to talk stops it before the microphone starts")
        dictation.cancel()
        await dictation.settled()

        player.autoStart(messageID: "reply", client: speech.client, keepRecordingSession: false)
        try await wait { SpeechProtocol.attempts(speech.host, "reply") == 2 }
        let call = LiveSessionModel()
        call.startCall(app: AppModel(defaults: speech.defaults))
        XCTAssertEqual(player.phase(for: "reply"), .idle, "A Call stops it before it asks for its ticket")
        call.stop()
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(SpeechProtocol.attempts(speech.host, "reply"), 2, "Nothing is asked again after either stop")
    }

    /// The error the client throws for an API answer (its initializer is internal to InstantClient).
    private func api(_ status: Int, _ code: String) -> InstantAPIError {
        let json = #"{"statusCode":\#(status),"code":"\#(code)","message":"\#(code)","retryable":false}"#
        return try! JSONDecoder().decode(InstantAPIError.self, from: Data(json.utf8))
    }

    private func thinking(_ model: AppModel) -> Bool { model.visibleChatMessages.contains(where: \.replyOpen) }

    private func wait(timeout: Int = 5, _ condition: () -> Bool) async throws {
        for _ in 0..<(timeout * 100) {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Timed out")
        throw CancellationError()
    }
}

/// Main Chat against a scripted server: a send starts the run `run` whose reply is `reply`, held until the test ends it.
@MainActor private final class AutoReadFixture {
    let host = "autoread-" + UUID().uuidString.lowercased() + ".local"
    let suite = "auto-read-chat-" + UUID().uuidString
    let defaults: UserDefaults
    let session: URLSession
    let model: AppModel
    private var models: [AppModel] = []
    init(_ test: XCTestCase) {
        defaults = UserDefaults(suiteName: suite)!
        defaults.set(true, forKey: "instant.live")
        defaults.set("http://\(host)", forKey: "instant.backend")
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [AutoReadProtocol.self]
        session = URLSession(configuration: config)
        AutoReadProtocol.prepare(host)
        model = AppModel(defaults: defaults, session: session, appliesLaunchServerOverrides: false)
        models = [model]
        test.addTeardownBlock { [self] in await close() }
    }
    /// The same account opened again, as after a relaunch: it shows the stored conversation first.
    func reopen() -> AppModel {
        let reopened = AppModel(defaults: defaults, session: session, appliesLaunchServerOverrides: false)
        models.append(reopened)
        return reopened
    }
    private func close() async {
        AutoReadProtocol.finish(host, status: "cancelled", text: "")
        for model in models { await model.drain() }
        session.invalidateAndCancel()
        AutoReadProtocol.remove(host)
        ConversationStore(scope: "http://\(host)|instant-dev-alice").reset()
        defaults.removePersistentDomain(forName: suite)
    }
}

private final class AutoReadProtocol: URLProtocol, @unchecked Sendable {
    struct State {
        var reads = 0, posts = 0, streams = 0
        /// The conversation has the user's message and the reply; `active` while the run is running.
        var started = false, active = false
        var status = "running", text = ""
        var owner: String?
        var owners: [String?] = []
        var syncHeld = false
        var pendingSync: [AutoReadProtocol] = []
        var subscriptions: [AutoReadProtocol] = []
        var unclosed: [AutoReadProtocol] = []
    }
    private final class Storage: @unchecked Sendable { let lock = NSLock(); var hosts: [String: State] = [:] }
    private static let storage = Storage()
    private let lock = NSLock()
    private var stopped = false
    private var answered = false
    static func prepare(_ host: String) { storage.lock.withLock { storage.hosts[host] = State() } }
    static func state(_ host: String) -> State { storage.lock.withLock { storage.hosts[host] ?? State() } }
    static func remove(_ host: String) { _ = storage.lock.withLock { storage.hosts.removeValue(forKey: host) } }
    /// A run started elsewhere (another device or Family member) is running when the chat opens.
    static func running(_ host: String, owner: String? = nil) {
        storage.lock.withLock { storage.hosts[host]?.started = true; storage.hosts[host]?.active = true; storage.hosts[host]?.owner = owner }
    }
    static func holdSync(_ host: String) { storage.lock.withLock { storage.hosts[host]?.syncHeld = true } }
    static func releaseSync(_ host: String) {
        let state = storage.lock.withLock {
            let state = storage.hosts[host] ?? State()
            storage.hosts[host]?.syncHeld = false
            storage.hosts[host]?.pendingSync = []
            return state
        }
        for request in state.pendingSync { request.sync(state) }
    }
    /// A finished exchange in history only.
    static func finished(_ host: String, text: String) {
        storage.lock.withLock { storage.hosts[host]?.started = true; storage.hosts[host]?.status = "completed"; storage.hosts[host]?.text = text }
    }
    /// Ends the run: the held streams answer, and later history reads show the final reply.
    static func finish(_ host: String, status: String, text: String, closes: Bool = true) {
        let requests = storage.lock.withLock {
            let value = storage.hosts[host]?.subscriptions ?? []
            storage.hosts[host]?.subscriptions = []
            if !closes { storage.hosts[host]?.unclosed += value }
            storage.hosts[host]?.active = false; storage.hosts[host]?.status = status; storage.hosts[host]?.text = text
            return value
        }
        var chunks = [#"{"type":"start","messageId":"reply"}"#]
        if !text.isEmpty {
            let delta = String(data: try! JSONSerialization.data(withJSONObject: text, options: .fragmentsAllowed), encoding: .utf8)!
            chunks += [#"{"type":"text-start","id":"t"}"#, #"{"type":"text-delta","id":"t","delta":"# + delta + "}", #"{"type":"text-end","id":"t"}"#]
        }
        if status == "failed" { chunks.append(#"{"type":"error","errorText":"The reply failed"}"#) }
        if status == "cancelled" { chunks.append(#"{"type":"abort"}"#) }
        chunks += [#"{"type":"data-instant-submission","data":{"schemaVersion":1,"submissionId":"run","status":""# + status + #""}}"#,
                   #"{"type":"finish"}"#] + (closes ? ["[DONE]"] : [])
        for request in requests { request.respond(Data(chunks.map { "data: \($0)\n\n" }.joined().utf8), type: "text/event-stream", ends: closes) }
    }
    static func stream(_ host: String, run: String, _ chunks: [String], closes: Bool) {
        let requests = storage.lock.withLock {
            (storage.hosts[host]?.subscriptions ?? []).filter { $0.request.url?.path == "/api/v1/submissions/\(run)/stream" }
        }
        for request in requests { request.respond(Data(chunks.map { "data: \($0)\n\n" }.joined().utf8), type: "text/event-stream", ends: closes) }
    }
    static func sendDone(_ host: String) {
        let requests = storage.lock.withLock {
            let value = storage.hosts[host]?.unclosed ?? []
            storage.hosts[host]?.unclosed = []
            return value
        }
        for request in requests { request.respond(Data("data: [DONE]\n\n".utf8), type: "text/event-stream") }
    }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasPrefix("autoread-") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() { lock.withLock { stopped = true } }
    override func startLoading() {
        let host = request.url!.host!, path = request.url!.path
        let owner = request.value(forHTTPHeaderField: "Impo-Owner")
        if path == "/api/v1/sync" {
            let state = Self.storage.lock.withLock {
                Self.storage.hosts[host]?.reads += 1
                if Self.storage.hosts[host]?.syncHeld == true { Self.storage.hosts[host]?.pendingSync.append(self) }
                return Self.storage.hosts[host] ?? State()
            }
            if !state.syncHeld { sync(state) }
        } else if path == "/api/v1/submissions/run/stream" || path == "/api/v1/submissions/run2/stream" {
            Self.storage.lock.withLock {
                Self.storage.hosts[host]?.streams += 1; Self.storage.hosts[host]?.owners.append(owner)
                Self.storage.hosts[host]?.subscriptions.append(self)
            }
        } else if path == "/api/v1/conversation/messages" || path == "/api/v1/conversation/voice-messages" {
            let posts = Self.storage.lock.withLock {
                Self.storage.hosts[host]?.posts += 1; Self.storage.hosts[host]?.started = true; Self.storage.hosts[host]?.active = true
                Self.storage.hosts[host]?.status = "running"
                return Self.storage.hosts[host]?.posts ?? 1
            }
            if posts > 1 { json(["messageId": "user\(posts)", "submissionId": "run\(posts)"]); return }
            json(path.hasSuffix("voice-messages") ? ["messageId": "user", "submissionId": "run", "text": "Question"]
                 : ["messageId": "user", "submissionId": "run"])
        } else if path == "/api/v1/devices/register" { json(["deviceId": "device"]) }
        else if path.contains("tool-invocations") { json(["invocations": []]) }
        else if path == "/api/v1/connectors" { json(["connectors": []]) }
        else { client?.urlProtocol(self, didFailWithError: URLError(.unsupportedURL)) }
    }
    private func sync(_ state: State) {
        func history(_ owner: String?) -> [String: Any] {
            let started = state.started && state.owner == owner
            let messages: [[String: Any]] = !started ? [] : [
                ["id": "user", "role": "user", "sequence": 1, "text": "Question", "status": "completed", "createdAt": "2026-11-19T00:00:00Z"],
                ["id": "reply", "role": "assistant", "sequence": 2, "text": state.active ? "" : state.text,
                 "status": state.active ? "streaming" : state.status, "createdAt": "2026-11-19T00:00:01Z"],
            ]
            return ["conversationId": owner == nil ? "conversation" : "group-conversation", "messages": messages,
                    "activeSubmissions": started && state.active ? [["submissionId": "run", "messageId": "reply", "status": "running"]] : []]
        }
        json(MainChatSyncFixture.page(request, personal: history(nil), group: history(MainChatSyncFixture.group)))
    }
    private func json(_ value: [String: Any]) { respond(try! JSONSerialization.data(withJSONObject: value), type: "application/json") }
    func respond(_ data: Data, type: String, ends: Bool = true) {
        lock.withLock {
            guard !stopped else { return }
            if !answered {
                client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil,
                    headerFields: ["Content-Type": type, "x-vercel-ai-ui-message-stream": "v1"])!, cacheStoragePolicy: .notAllowed)
                answered = true
            }
            client?.urlProtocol(self, didLoad: data)
            guard ends else { return }
            client?.urlProtocolDidFinishLoading(self)
            stopped = true
        }
    }
}

/// `POST /messages/{id}/speech` answering 404 `not_found` for every reply except `held`, which never answers.
@MainActor private final class SpeechFixture {
    let host = "speech-" + UUID().uuidString.lowercased() + ".local"
    let suite = "auto-read-speech-" + UUID().uuidString
    let defaults: UserDefaults
    let session: URLSession
    let client: InstantClient
    init(_ test: XCTestCase) {
        defaults = UserDefaults(suiteName: suite)!
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [SpeechProtocol.self]
        session = URLSession(configuration: config)
        client = InstantClient(baseURL: URL(string: "http://\(host)")!, bearerToken: "test", session: session)
        test.addTeardownBlock { [self] in
            ReadAloudPlayer.shared.stop()
            session.invalidateAndCancel()
            SpeechProtocol.remove(host)
            defaults.removePersistentDomain(forName: suite)
        }
    }
}

private final class SpeechProtocol: URLProtocol, @unchecked Sendable {
    private final class Storage: @unchecked Sendable { let lock = NSLock(); var attempts: [String: [String: Int]] = [:] }
    private static let storage = Storage()
    static func attempts(_ host: String, _ id: String) -> Int { storage.lock.withLock { storage.attempts[host]?[id] ?? 0 } }
    static func remove(_ host: String) { _ = storage.lock.withLock { storage.attempts.removeValue(forKey: host) } }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasPrefix("speech-") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        let url = request.url!, host = url.host!
        let parts = url.path.split(separator: "/").map(String.init)
        guard request.httpMethod == "POST", parts.count == 5, parts[2] == "messages", parts[4] == "speech" else {
            client?.urlProtocol(self, didFailWithError: URLError(.unsupportedURL)); return
        }
        let id = parts[3]
        Self.storage.lock.withLock { Self.storage.attempts[host, default: [:]][id, default: 0] += 1 }
        if id == "held" { return }
        let body = try! JSONSerialization.data(withJSONObject: ["error": ["code": "not_found", "message": "Not found", "retryable": false]])
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: url, statusCode: 404, httpVersion: nil,
            headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: body)
        client?.urlProtocolDidFinishLoading(self)
    }
}
