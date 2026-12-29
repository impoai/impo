import AVFoundation
import InstantClient
import VoiceInputCore
import XCTest
@testable import Instant

@MainActor
final class VoiceHoldTests: XCTestCase {
    func testTheFingerPicksSendCancelOrText() {
        let size = CGSize(width: 390, height: 844), origin = CGPoint(x: 195, y: 800)
        func zone(_ x: CGFloat, _ y: CGFloat) -> VoiceHoldZone { .at(CGPoint(x: x, y: y), from: origin, in: size) }
        XCTAssertEqual(zone(195, 800), .send)
        XCTAssertEqual(zone(20, 700), .send)
        XCTAssertEqual(zone(100, 600), .cancel)
        XCTAssertEqual(zone(300, 600), .text)
        XCTAssertEqual(VoiceHoldZone.at(CGPoint(x: 300, y: 440), from: CGPoint(x: 195, y: 460), in: size), .send, "Above the keyboard a small move still sends")
    }

    func testTheWaveGrowsFromItsMiddleAndRestsInSilence() {
        XCTAssertEqual(VoiceWaveform.heights([], bars: 5), Array(repeating: VoiceWaveform.rest, count: 5))
        let wave = VoiceWaveform.heights([0.2, 0.5, 1], bars: 5)
        XCTAssertEqual(wave[2], VoiceWaveform.rest + VoiceWaveform.swing, accuracy: 0.001, "The newest sound is in the middle")
        XCTAssertEqual(wave, wave.reversed())
        XCTAssertTrue(wave[2] > wave[1] && wave[1] > wave[0])
    }

    func testAGroupHoldSendsTheClipAndNoWords() async throws {
        let fixture = Fixture()
        fixture.hold(sendsClip: true)
        try await fixture.record(ms: VoiceInput.shortestMs)
        fixture.voice.release()
        XCTAssertEqual(fixture.voice.stage, .idle)
        try await wait { !fixture.clips.isEmpty }
        let clip = try XCTUnwrap(fixture.clips.first), length = try XCTUnwrap(clip.durationMs)
        XCTAssertGreaterThanOrEqual(length, VoiceInput.shortestMs)
        XCTAssertEqual(try AVAudioPlayer(data: clip.data).duration * 1000, Double(length), accuracy: 200)
        XCTAssertEqual(fixture.sent, [])
    }

    func testAHoldToTheAgentSendsWords() async throws {
        let fixture = Fixture()
        fixture.hold(sendsClip: false)
        try await fixture.record(ms: VoiceInput.shortestMs)
        fixture.voice.release()
        try await wait { fixture.voice.stage == .idle }
        XCTAssertEqual(fixture.sent, ["Hello there"])
        XCTAssertTrue(fixture.clips.isEmpty)
    }

    func testToTextKeepsBothChoices() async throws {
        let fixture = Fixture()
        fixture.hold(sendsClip: true)
        try await fixture.record(ms: VoiceInput.shortestMs)
        fixture.voice.move(.text)
        fixture.voice.release()
        try await wait { fixture.voice.settled }
        XCTAssertEqual(fixture.voice.stage, .editing)
        XCTAssertEqual(fixture.voice.words, "Hello there")
        XCTAssertTrue(fixture.sent.isEmpty && fixture.clips.isEmpty)
        fixture.voice.sendVoice()
        try await wait { !fixture.clips.isEmpty }
        XCTAssertEqual(fixture.clips.first?.text, "Hello there")
        XCTAssertTrue(fixture.sent.isEmpty)
    }

    func testATapAndACancelSendNothing() async throws {
        let fixture = Fixture()
        fixture.hold(sendsClip: true)
        fixture.voice.release()
        XCTAssertEqual(fixture.voice.stage, .tooShort)
        try await wait { fixture.voice.stage == .idle }
        fixture.hold(sendsClip: true)
        try await fixture.record(ms: VoiceInput.shortestMs)
        fixture.voice.move(.cancel)
        fixture.voice.release()
        XCTAssertEqual(fixture.voice.stage, .idle)
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertTrue(fixture.sent.isEmpty && fixture.clips.isEmpty)
    }

    func testARefusedRecordingIsKeptAndSentOnce() async throws {
        let root = temporaryRoot(), clip = spoken("Hello there"), message = voiceMessage(clip)
        try Data().write(to: root)
        let outbox = ChatOutbox(root: root)
        outbox.keepVoice(message, audio: clip.data, scope: scope)
        XCTAssertEqual(outbox.entries(scope).map(\.delivery.failureCode), [ChatOutbox.voiceUnsaved])
        XCTAssertEqual(outbox.messages(scope).first?.delivery?.canRetry, true, "The Group shows it with Retry")
        XCTAssertEqual(outbox.unsavedVoice(message.id, scope: scope), clip.data)
        XCTAssertTrue(outbox.hasUnsent(scope))
        XCTAssertTrue(outbox.messages("account|owner:b").isEmpty, "Another Group does not show it")
        XCTAssertFalse(outbox.retry(message.id, scope: scope))
        XCTAssertEqual(outbox.unsavedVoice(message.id, scope: scope), clip.data, "A Retry without space keeps it")

        try FileManager.default.removeItem(at: root)
        XCTAssertTrue(outbox.retry(message.id, scope: scope))
        XCTAssertNil(outbox.unsavedVoice(message.id, scope: scope))
        XCTAssertFalse(outbox.retry(message.id, scope: scope), "A recording on its way offers no second Retry")
        XCTAssertFalse(outbox.delete(message.id, scope: scope), "A recording on its way cannot be discarded")
        let file = try XCTUnwrap(outbox.messages(scope).first?.localVoice)
        var posted: [Data] = []
        let submit: ChatOutbox.Submit = { entry, _, _ in
            posted.append(try await outbox.voiceClip(entry))
            return ChatSend.Receipt(messageID: "m1")
        }
        outbox.drain(scope, client: try api(), check: {}, submit: submit, accepted: { _ in })
        try await wait { outbox.entries(scope).first?.delivery.phase == .accepted }
        XCTAssertFalse(outbox.retry(message.id, scope: scope), "A sent recording is not sent again")
        outbox.drain(scope, client: try api(), check: {}, submit: submit, accepted: { _ in })
        try await Task.sleep(for: .milliseconds(100))
        XCTAssertEqual(posted.count, 1)
        XCTAssertEqual(try AVAudioPlayer(data: XCTUnwrap(posted.first)).duration * 1000, 1000, accuracy: 200)
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path), "A delivered recording leaves no copy")
    }

    func testAnEncodingFailureKeepsTheRecording() async throws {
        let root = temporaryRoot(), clip = spoken("Hello there"), message = voiceMessage(clip)
        let samples = try XCTUnwrap(VoiceTape.samples(clip.data))
        XCTAssertEqual(VoiceTape.wav(samples), clip.data)
        XCTAssertNil(VoiceTape.samples(Data("an encoded clip stays as it is, whatever its length is".utf8)))
        var posted: [Data] = [], loses = true
        let broken = ChatOutbox(root: root, encode: { _ in throw CocoaError(.fileWriteUnknown) })
        broken.keepVoice(message, audio: clip.data, scope: scope)
        broken.drain(scope, client: try api(), check: {}, submit: { entry, _, _ in
            posted.append(try await broken.voiceClip(entry))
            return ChatSend.Receipt(messageID: "m1")
        }, accepted: { _ in })
        try await wait { broken.entries(scope).first?.delivery.canRetry == true }
        XCTAssertTrue(posted.isEmpty)
        let file = try XCTUnwrap(broken.messages(scope).first?.localVoice)
        XCTAssertEqual(try Data(contentsOf: file), clip.data)

        let reopened = ChatOutbox(root: root)
        reopened.restore(scope)
        XCTAssertEqual(reopened.entries(scope).map(\.id), [message.id], "The recording outlives the app")
        let submit: ChatOutbox.Submit = { entry, _, _ in
            posted.append(try await reopened.voiceClip(entry))
            if loses { loses = false; throw URLError(.networkConnectionLost) }
            return ChatSend.Receipt(messageID: "m1")
        }
        XCTAssertTrue(reopened.retry(message.id, scope: scope))
        reopened.drain(scope, client: try api(), check: {}, submit: submit, accepted: { _ in })
        try await wait { reopened.entries(scope).first?.delivery.canRetry == true }
        XCTAssertTrue(reopened.retry(message.id, scope: scope))
        reopened.drain(scope, client: try api(), check: {}, submit: submit, accepted: { _ in })
        try await wait { reopened.entries(scope).first?.delivery.phase == .accepted }
        XCTAssertEqual(posted.count, 2)
        XCTAssertEqual(posted.first, posted.last, "The server knows a retry by its audio")
        XCTAssertNotEqual(posted.first, clip.data)
    }

    func testARefusedOriginalVoiceKeepsTheEditedWords() async throws {
        let fixture = Fixture()
        fixture.hold(sendsClip: true)
        try await fixture.record(ms: VoiceInput.shortestMs)
        fixture.voice.move(.text)
        fixture.voice.release()
        try await wait { fixture.voice.settled }
        fixture.voice.words = "Hello there, Ada"
        fixture.voice.sendVoice()
        XCTAssertEqual(fixture.clips.map(\.text), ["Hello there, Ada"])
        XCTAssertTrue(fixture.sent.isEmpty)

        let root = temporaryRoot(), outbox = ChatOutbox(root: root)
        for index in 0..<50 {
            try outbox.enqueue(ChatSend(delivery: .init(scope: scope, clientId: UUID().uuidString, text: "Message \(index)"), context: .current(), files: []),
                               uploads: [], scope: scope, uploadScope: scope)
        }
        let clip = try XCTUnwrap(fixture.clips.first), message = voiceMessage(clip)
        outbox.keepVoice(message, audio: clip.data, scope: scope)
        XCTAssertEqual(outbox.entries(scope).last?.delivery.failureCode, ChatOutbox.voiceOverLimit)
        let reopened = ChatOutbox(root: root)
        reopened.restore(scope)
        let kept = try XCTUnwrap(reopened.entries(scope).last)
        XCTAssertEqual(kept.id, message.id)
        XCTAssertEqual(kept.voice?.text, "Hello there, Ada")
        XCTAssertTrue(reopened.retry(message.id, scope: scope))
    }

    func testTheLastRecordingNeverTouchesTheNextHold() async throws {
        let fixture = Fixture()
        fixture.hold(sendsClip: true)
        try await fixture.record(ms: VoiceInput.shortestMs)
        fixture.voice.release()
        XCTAssertEqual(fixture.clips.count, 1)
        fixture.hold(sendsClip: true)
        XCTAssertEqual(fixture.voice.stage, .holding, "The end of one send does not end the next hold")
        XCTAssertTrue(fixture.dictation.isRecording(for: fixture.voice.id))
        fixture.voice.discard()
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(fixture.clips.count, 1)
        XCTAssertTrue(fixture.held.isEmpty, "A cancelled recording is not kept")

        let outbox = ChatOutbox(root: temporaryRoot()), clip = spoken("Hello there")
        var first = voiceMessage(clip)
        first.delivery.hold(ChatOutbox.voiceHeld)
        let second = voiceMessage(clip)
        outbox.keepVoice(first, audio: clip.data, scope: scope)
        outbox.keepVoice(second, audio: clip.data, scope: scope)
        XCTAssertTrue(outbox.delete(first.id, scope: scope))
        XCTAssertEqual(outbox.messages(scope).map(\.id), [second.id])
        XCTAssertEqual(try Data(contentsOf: XCTUnwrap(outbox.messages(scope).first?.localVoice)), clip.data)
    }

    func testErasingAnAccountRemovesItsRecordings() async throws {
        let root = temporaryRoot(), outbox = ChatOutbox(root: root), clip = spoken("Hello there"), message = voiceMessage(clip)
        outbox.keepVoice(message, audio: clip.data, scope: scope)
        let file = try XCTUnwrap(outbox.messages(scope).first?.localVoice)
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
        try await outbox.erase(scope)
        XCTAssertTrue(outbox.messages(scope).isEmpty)
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
    }

    func testWordsStayInTheGroupTheyWereSaidIn() async throws {
        for interrupted in [false, true] {
            let fixture = Fixture()
            fixture.hold(sendsClip: false)
            try await fixture.record(ms: VoiceInput.shortestMs)
            if interrupted { fixture.voice.interrupted() } else { fixture.voice.release() }
            XCTAssertEqual(fixture.voice.stage, .finishing)
            fixture.group = "b"
            try await wait { fixture.voice.stage == .idle }
            XCTAssertTrue(fixture.sent.isEmpty && fixture.placed.isEmpty)
            XCTAssertNil(fixture.voice.notice)
            let saved = await listDictations(fixture.dictation.store)
            XCTAssertEqual(saved.map(\.target), ["a"])
            XCTAssertEqual(saved.map(\.status), [.complete], "The first group can still recover the words")
        }
    }

    func testASwitchWhileEditingSendsNothingAndKeepsTheRecording() async throws {
        let fixture = Fixture()
        fixture.hold(sendsClip: true)
        try await fixture.record(ms: VoiceInput.shortestMs)
        fixture.voice.move(.text)
        fixture.voice.release()
        try await wait { fixture.voice.settled }
        XCTAssertTrue(fixture.voice.isCurrent)
        fixture.group = "b"
        XCTAssertFalse(fixture.voice.isCurrent)
        fixture.voice.sendWords()
        XCTAssertEqual(fixture.voice.stage, .editing, "The words stay on screen")
        fixture.voice.leave(fixture.dictation)
        XCTAssertEqual(fixture.voice.stage, .idle)
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertTrue(fixture.sent.isEmpty && fixture.placed.isEmpty && fixture.clips.isEmpty)
        XCTAssertEqual(fixture.held.map(\.text), ["Hello there"], "The first group keeps it, and does not send it by itself")
    }

    func testAFailedRecognitionLeavesTheTranscriptToTheServer() async throws {
        let fixture = Fixture(.refused)
        for sendsWords in [false, true] {
            fixture.hold(sendsClip: true)
            try await fixture.record(ms: VoiceInput.shortestMs)
            fixture.voice.move(.text)
            fixture.voice.release()
            try await wait { fixture.voice.settled }
            XCTAssertEqual(fixture.voice.words, "Hello", "What was heard before the failure can be edited")
            fixture.voice.words = "Hello Ada"
            if sendsWords { fixture.voice.sendWords() } else { fixture.voice.sendVoice() }
            XCTAssertEqual(fixture.voice.stage, .idle)
        }
        try await wait { !fixture.sent.isEmpty }
        XCTAssertEqual(fixture.sent, ["Hello Ada"], "The person can still send the words")
        XCTAssertEqual(fixture.clips.map(\.text), [nil], "The recording goes without a partial transcript")
        XCTAssertTrue(fixture.held.isEmpty)
    }

    func testAHoldThatEndedOfflineNeverComesBackAboveTheComposer() async throws {
        for ending in ["cancel", "send", "leave"] {
            let fixture = Fixture(.offline)
            fixture.hold(sendsClip: true)
            try await fixture.record(ms: VoiceInput.shortestMs)
            fixture.voice.move(.text)
            fixture.voice.release()
            try await wait { fixture.voice.settled }
            switch ending {
            case "cancel": fixture.voice.discard()
            case "send": fixture.voice.sendVoice()
            default: fixture.voice.leave(fixture.dictation)
            }
            XCTAssertEqual(fixture.voice.stage, .idle)
            try await Task.sleep(for: .milliseconds(700))
            let saved = await listDictations(fixture.dictation.store)
            XCTAssertFalse(saved.contains { $0.status == .unfinished || $0.status == .complete }, ending)
            XCTAssertEqual(fixture.clips.map(\.text), ending == "send" ? [nil] : [], ending)
            XCTAssertEqual(fixture.held.map(\.text), ending == "leave" ? [nil] : [], ending)
            XCTAssertTrue(fixture.sent.isEmpty && fixture.placed.isEmpty, ending)
            XCTAssertNil(fixture.voice.notice, ending)
        }
    }

    func testTheLimitEndsTheHoldWhereTheFingerIs() async throws {
        for zone in [VoiceHoldZone.cancel, .send, .text] {
            let fixture = Fixture()
            fixture.hold(sendsClip: true)
            fixture.voice.move(zone)
            try await fixture.fill(ms: VoiceInput.limitMs)
            try await wait { fixture.voice.stage != .holding }
            XCTAssertEqual(fixture.voice.stage, zone == .text ? .editing : .idle)
            if zone == .send { try await wait { !fixture.clips.isEmpty } }
            fixture.voice.move(.send)
            fixture.voice.release()
            try await Task.sleep(for: .milliseconds(300))
            XCTAssertEqual(fixture.clips.map(\.durationMs), zone == .send ? [VoiceInput.limitMs] : [], "\(zone)")
            XCTAssertTrue(fixture.sent.isEmpty && fixture.held.isEmpty, "\(zone)")
            fixture.voice.discard()
        }
    }

    func testPlaybackContinuesWithTheNextUnheardMessageFromOthers() {
        func message(_ id: String, own: Bool = false) -> ChatMessage {
            var row = ChatMessage(id: id, role: "user", text: "words")
            row.voiceNote = VoiceNote(fileId: "upload_\(id)", durationMs: 1000, sizeBytes: 10)
            if !own { row.author = MessageAuthor(name: "Ada", isSelf: false, kind: "member") }
            return row
        }
        let rows = [message("a"), message("mine", own: true), message("b"), message("c")]
        XCTAssertNotNil(rows[0].othersAuthor)
        XCTAssertEqual(VoiceNotePlayer.following("a", in: rows, heard: [])?.id, "b")
        XCTAssertEqual(VoiceNotePlayer.following("a", in: rows, heard: ["upload_b"])?.id, "c")
        XCTAssertNil(VoiceNotePlayer.following("c", in: rows, heard: []))
    }

    func testBubbleGrowsWithLength() {
        XCTAssertLessThan(VoiceNoteBubble.width(1000), VoiceNoteBubble.width(10_000))
        XCTAssertEqual(VoiceNoteBubble.width(60_000), VoiceNoteBubble.width(90_000))
        XCTAssertEqual(VoiceNoteBubble.seconds(400), 1)
    }

    private let scope = "account|owner:a"

    private func temporaryRoot() -> URL {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        addTeardownBlock { try? FileManager.default.removeItem(at: root) }
        return root
    }

    private func spoken(_ text: String) -> VoiceClip {
        VoiceClip(data: VoiceTape.wav(Array(repeating: 900, count: VoiceProtocol.sampleRate)), mimeType: "audio/wav", durationMs: 1000, text: text)
    }

    private func voiceMessage(_ clip: VoiceClip) -> ChatSend {
        ChatSend(delivery: .init(scope: scope, clientId: UUID().uuidString, text: ""), context: .current(), files: [], mainRoute: .members,
                 voice: .init(mimeType: "audio/mp4", durationMs: clip.durationMs, text: clip.text))
    }

    private func api() throws -> InstantClient {
        InstantClient(baseURL: try XCTUnwrap(URL(string: "https://chat.invalid")), bearerToken: "fixture", ownerID: "a")
    }

    private func wait(_ condition: () -> Bool) async throws {
        for _ in 0..<500 {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Timed out")
        throw CancellationError()
    }

    @MainActor
    private final class Fixture {
        enum Recognition { case works, refused, offline }
        let dictation = VoiceDictation(fixture: "Hello there")
        let voice = VoiceInput()
        var clips: [VoiceClip] = []
        var held: [VoiceClip] = []
        var sent: [String] = []
        var placed: [String] = []
        var group = "a"

        init(_ recognition: Recognition = .works) {
            guard recognition != .works else { return }
            let refuses = recognition == .refused
            dictation.controller.configuration.socket = { _ in BrokenSocket(refuses: refuses) }
        }

        func hold(sendsClip: Bool) {
            let name = group
            var send: VoiceInput.SendClip?
            if sendsClip { send = { clip, sends in if sends { self.clips.append(clip) } else { self.held.append(clip) } } }
            voice.hold(.init(dictation: dictation, isCurrent: { self.group == name }, sendClip: send,
                             sendText: { self.sent.append($0) }, place: { self.placed.append($0) }),
                       name: name, echoActive: false, assistantName: "Impo", live: true)
            XCTAssertEqual(voice.stage, .holding)
        }

        func fill(ms: Int) async throws {
            let capture = dictation.tape.tapping { sink in
                sink.samples(Array(repeating: 900, count: ms * VoiceProtocol.sampleRate / 1000))
                return StillCapture()
            }
            _ = try await capture(VoiceCaptureSink(samples: { _ in }, interrupted: {}, resumed: {}))
        }

        func record(ms: Int) async throws {
            for _ in 0..<500 where dictation.tape.durationMs < ms { try await Task.sleep(for: .milliseconds(10)) }
            XCTAssertGreaterThanOrEqual(dictation.tape.durationMs, ms)
        }
    }
}

private final class StillCapture: VoiceCapture {
    func stop() {}
}

@MainActor
private final class BrokenSocket: VoiceSocket {
    var onOpen: (@MainActor () -> Void)?
    var onText: (@MainActor (String) -> Void)?
    var onClose: (@MainActor () -> Void)?
    let bufferedAmount = 0
    private let refuses: Bool

    init(refuses: Bool) {
        self.refuses = refuses
        Task { @MainActor [weak self] in self?.onOpen?() }
    }

    func send(text: String) throws {
        let body = try JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any]
        switch body?["type"] as? String {
        case "start": reply([.ready(maxMs: VoiceProtocol.maxSessionMs), .interim(seg: 0, text: "Hello")])
        case "finish" where refuses: reply([.error(code: .providersUnavailable, retryable: false)])
        case "finish": Task { @MainActor [weak self] in self?.onClose?() }
        default: break
        }
    }

    func send(data: Data) throws {}
    func close(code: Int) {}

    private func reply(_ events: [ServerEvent]) {
        Task { @MainActor [weak self] in for event in events { self?.onText?(event.json()) } }
    }
}
