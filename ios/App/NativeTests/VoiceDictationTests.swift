import XCTest
import AVFoundation
import VoiceInputCore
import VoiceInputUI
@testable import Instant

@MainActor
final class VoiceDictationTests: XCTestCase {
    func testPhysicalMicrophoneStreamsLevelsAndCanRestart() async throws {
        guard ProcessInfo.processInfo.environment["IMPO_VOICE_HARDWARE_QA"] == "1",
              Bundle.main.bundleIdentifier == "ai.impo.voiceqa" else {
            throw XCTSkip("Opt-in real microphone test in the isolated QA app")
        }
        XCTAssertEqual(AVAudioApplication.shared.recordPermission, .granted)
        let dictation = VoiceDictation(fixture: nil)
        let owner = UUID()
        let previousHaptics = AVAudioSession.sharedInstance().allowHapticsAndSystemSoundsDuringRecording
        defer { dictation.cancel() }
        for _ in 0..<3 {
            XCTAssertTrue(dictation.begin(handsFree: false, sendsOnRelease: true, target: "qa", owner: owner) { _, _ in })
            var loudest = 0.0
            for _ in 0..<40 {
                try await Task.sleep(for: .milliseconds(100))
                loudest = max(loudest, dictation.controller.view.state?.level ?? 0)
            }
            XCTAssertEqual(dictation.controller.view.state?.phase, .recording)
            XCTAssertTrue(AVAudioSession.sharedInstance().allowHapticsAndSystemSoundsDuringRecording,
                          "Slide-to-cancel haptics must remain available while recording")
            XCTAssertGreaterThan(loudest, 0, "Real microphone samples must reach the UI")
            dictation.cancel(owner: owner)
            try await wait { !dictation.isActive }
            await dictation.settled()
            XCTAssertEqual(AVAudioSession.sharedInstance().allowHapticsAndSystemSoundsDuringRecording, previousHaptics)
        }
    }

    func testReleasedHoldShowsLiveWordsThenSendsTheTranscript() async throws {
        let dictation = VoiceDictation(fixture: "Hello there")
        let owner = UUID()
        var texts: [String] = []
        var endings: [VoiceDictation.Ending] = []
        XCTAssertTrue(dictation.begin(handsFree: false, sendsOnRelease: true, target: "test", owner: owner) { text, ending in
            texts.append(text)
            endings.append(ending)
        })
        try await wait { dictation.controller.view.state.map { ($0.committed + $0.interim).hasPrefix("Hello") } == true }
        XCTAssertTrue(dictation.isOpen(for: owner))
        XCTAssertEqual(dictation.controller.view.state?.mode, .hold)
        dictation.finish(owner: owner)
        try await wait { !texts.isEmpty }
        XCTAssertEqual(texts, ["Hello there"])
        XCTAssertEqual(endings, [.released])
        try await wait { !dictation.isOpen(for: owner) }
    }

    func testATextModeHoldInsertsTheTranscriptAndNeverSends() async throws {
        let dictation = VoiceDictation(fixture: "Hello there")
        let owner = UUID()
        var texts: [String] = []
        var endings: [VoiceDictation.Ending] = []
        XCTAssertTrue(dictation.begin(handsFree: false, sendsOnRelease: false, target: "test", owner: owner) { text, ending in
            texts.append(text)
            endings.append(ending)
        })
        try await wait { dictation.controller.view.state.map { ($0.committed + $0.interim).hasPrefix("Hello") } == true }
        XCTAssertEqual(dictation.controller.view.state?.mode, .hold)
        dictation.finish(owner: owner)
        try await wait { !texts.isEmpty }
        XCTAssertEqual(texts, ["Hello there"])
        XCTAssertEqual(endings, [.inserted])
        try await wait { !dictation.isOpen(for: owner) && !dictation.isActive }
        await dictation.settled()

        XCTAssertTrue(dictation.begin(handsFree: false, sendsOnRelease: true, target: "test", owner: owner) { _, _ in })
        dictation.cancel(owner: owner)
        try await wait { !dictation.isActive }
    }

    func testATextModeHoldTheSystemEndsStillGoesIntoTheField() async throws {
        let dictation = VoiceDictation(fixture: "Call me back")
        let owner = UUID()
        var endings: [VoiceDictation.Ending] = []
        XCTAssertTrue(dictation.begin(handsFree: false, sendsOnRelease: false, target: "test", owner: owner) { _, ending in endings.append(ending) })
        try await wait { dictation.controller.view.state.map { ($0.committed + $0.interim).hasPrefix("Call") } == true }
        dictation.finish(owner: owner, stoppedBy: .interrupted)
        try await wait { !endings.isEmpty }
        XCTAssertEqual(endings, [.done])
    }

    func testAnInterruptedHoldPutsTheWordsInTheField() async throws {
        let dictation = VoiceDictation(fixture: "Call me back")
        let owner = UUID()
        var texts: [String] = []
        var endings: [VoiceDictation.Ending] = []
        XCTAssertTrue(dictation.begin(handsFree: false, sendsOnRelease: true, target: "test", owner: owner) { text, ending in
            texts.append(text)
            endings.append(ending)
        })
        try await wait { dictation.controller.view.state.map { ($0.committed + $0.interim).hasPrefix("Call") } == true }
        dictation.finish(owner: owner, stoppedBy: .interrupted)
        try await wait { !texts.isEmpty }
        XCTAssertEqual(texts, ["Call me back"])
        XCTAssertEqual(endings, [.done])
        XCTAssertNil(dictation.controller.view.notice)
    }

    func testARecoveryRowThatOpensDuringTheHandoverWaitsForItsEnd() async throws {
        for accepted in [true, false] {
            let dictation = VoiceDictation(fixture: "Hello there")
            let owner = UUID()
            var row: Task<[StoredDictation], Never>?
            XCTAssertTrue(dictation.begin(handsFree: false, sendsOnRelease: true, target: "test", owner: owner) { _, _ in
                row = Task { await listDictations(dictation.recoverableStore, target: "test") }
                try await Task.sleep(for: .milliseconds(100))
                if !accepted { throw CancellationError() }
            })
            try await wait { dictation.controller.view.state.map { ($0.committed + $0.interim).hasPrefix("Hello") } == true }
            dictation.finish(owner: owner)
            if !accepted {
                try await wait { dictation.controller.view.notice == .rejected }
                dictation.cancel(owner: owner)
            }
            try await wait { row != nil && !dictation.isOpen(for: owner) }
            let listed = await row?.value
            XCTAssertEqual(listed?.map(\.status), [accepted ? .inserted : .complete], "Only words that nobody took are offered again")
        }
    }

    func testOnlyAReleasedVoiceModeHoldSends() {
        func ending(_ mode: VoiceMode, _ stoppedBy: VoiceStop?, sends: Bool) -> VoiceDictation.Ending {
            VoiceDictation.ending(VoiceTextInfo(raw: "a", tidied: false, session: "s", mode: mode, stoppedBy: stoppedBy), sendsOnRelease: sends)
        }
        XCTAssertEqual(ending(.hold, nil, sends: true), .released)
        XCTAssertEqual(ending(.hold, nil, sends: false), .inserted)
        for sends in [true, false] {
            XCTAssertEqual(ending(.hold, .interrupted, sends: sends), .done)
            XCTAssertEqual(ending(.hold, .limit, sends: sends), .done)
            XCTAssertEqual(ending(.undecided, .interrupted, sends: sends), .done)
            XCTAssertEqual(ending(.handsFree, nil, sends: sends), .inserted)
            XCTAssertEqual(ending(.handsFree, .silence, sends: sends), .done)
            XCTAssertEqual(ending(.restore, nil, sends: sends), .done)
        }
    }

    func testHandsFreeDonePutsTheWordsInTheField() async throws {
        let dictation = VoiceDictation(fixture: "Buy milk")
        let owner = UUID()
        var endings: [VoiceDictation.Ending] = []
        XCTAssertTrue(dictation.begin(handsFree: true, sendsOnRelease: false, target: "test", owner: owner) { _, ending in endings.append(ending) })
        try await wait { dictation.controller.view.state?.phase == .recording }
        XCTAssertEqual(dictation.controller.view.state?.mode, .handsFree)
        try await Task.sleep(for: .milliseconds(300))
        dictation.finish(owner: owner)
        try await wait { !endings.isEmpty }
        XCTAssertEqual(endings, [.inserted])
    }

    func testACancelledHoldSendsNothing() async throws {
        let dictation = VoiceDictation(fixture: "Hello")
        let owner = UUID()
        var texts: [String] = []
        XCTAssertTrue(dictation.begin(handsFree: false, sendsOnRelease: true, target: "test", owner: owner) { text, _ in texts.append(text) })
        try await wait { dictation.controller.view.state?.phase == .recording }
        dictation.cancel(owner: owner)
        try await wait { !dictation.isOpen(for: owner) }
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertTrue(texts.isEmpty, "Cancelled dictation must not send a message")
    }

    func testSilentHoldSaysItDidNotCatchThat() async throws {
        let dictation = VoiceDictation(fixture: "")
        let owner = UUID()
        var texts: [String] = []
        XCTAssertTrue(dictation.begin(handsFree: false, sendsOnRelease: true, target: "test", owner: owner) { text, _ in texts.append(text) })
        try await wait { dictation.controller.view.state?.phase == .recording }
        try await Task.sleep(for: .milliseconds(300))
        dictation.finish(owner: owner)
        try await wait { dictation.controller.view.notice == .empty }
        XCTAssertEqual(dictation.strings.emptyResult, "Didn't catch that.")
        XCTAssertTrue(texts.isEmpty)
    }

    func testAnotherComposerCannotTakeOrStopTheMicrophone() async throws {
        let dictation = VoiceDictation(fixture: "Hello")
        let first = UUID(), second = UUID()
        XCTAssertTrue(dictation.begin(handsFree: true, sendsOnRelease: false, target: "a", owner: first) { _, _ in })
        XCTAssertFalse(dictation.begin(handsFree: false, sendsOnRelease: true, target: "b", owner: second) { _, _ in })
        dictation.finish(owner: second)
        dictation.cancel(owner: second)
        dictation.detach(owner: second)
        XCTAssertTrue(dictation.isRecording(for: first))
        XCTAssertFalse(dictation.isOpen(for: second))
        dictation.cancel(owner: first)
        try await wait { !dictation.isActive }
    }

    private func wait(timeout: Int = 5, _ condition: () -> Bool) async throws {
        for _ in 0..<(timeout * 100) {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Timed out")
        throw CancellationError()
    }
}
