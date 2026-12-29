import Foundation
import InstantClient
import XCTest
@testable import Instant

@MainActor
final class RewindAudioChoiceTests: XCTestCase {
    private static let scope = "audio-choice-test"
    private var root: URL!
    private var model: ListeningModel!
    private var http: URLSession!

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        clearDefaults()
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [AudioChoiceProtocol.self]
        http = URLSession(configuration: config); AudioChoiceProtocol.reset()
        model = ListeningModel(storageRoot: root, captureFactory: { _, _ in QuietCapture() }, requestPermission: { true }, isAppActive: { true },
                               observeAudio: false, observeNetwork: false)
        model.configure(scope: Self.scope, client: InstantClient(baseURL: URL(string: "https://audio-choice.invalid")!, bearerToken: "test", session: http))
    }

    override func tearDown() async throws {
        model.stop()
        try await eventually { !self.model.isFinishing }
        await model.drain()
        model = nil
        http.invalidateAndCancel(); http = nil
        try? FileManager.default.removeItem(at: root)
        clearDefaults()
    }

    func testTheStartPageDefaultsToTheLastChoicesOrOneHourAndKeepAudio() {
        XCTAssertEqual(RewindStartDefaults.length(saved: nil, isPro: false), 3600)
        XCTAssertEqual(RewindStartDefaults.length(saved: 0, isPro: true), 3600)
        XCTAssertEqual(RewindStartDefaults.length(saved: 99, isPro: true), 3600, "an unknown saved length falls back to an hour")
        XCTAssertEqual(RewindStartDefaults.length(saved: 10800, isPro: true), 10800)
        XCTAssertEqual(RewindStartDefaults.length(saved: 28800, isPro: false), 3600, "a Free plan never defaults above an hour")
        XCTAssertEqual(RewindStartDefaults.audio(saved: nil), .keep)
        XCTAssertEqual(RewindStartDefaults.audio(saved: .delete), .delete)
        XCTAssertEqual(model.startDefaults.length, 3600); XCTAssertEqual(model.startDefaults.audio, .keep)
    }

    func testEveryInAppStartOpensThePageAndStartsNothing() async throws {
        model.toggle()
        XCTAssertTrue(model.showStartPage)
        XCTAssertFalse(model.isListening); XCTAssertFalse(model.isStarting)
        model.closeStartPage()
        XCTAssertFalse(model.showStartPage)
        model.startFromPage(length: 3600, audio: .keep)
        XCTAssertFalse(model.isStarting, "a closed page never starts")
        XCTAssertEqual(AudioChoiceProtocol.starts, 0); XCTAssertTrue(AudioChoiceProtocol.patches.isEmpty)
    }

    func testStartSavesTheChosenAudioFirstThenStartsAndRemembersBoth() async throws {
        model.isPro = true
        model.toggle()
        model.startFromPage(length: 7200, audio: .delete)
        XCTAssertFalse(model.showStartPage)
        try await eventually { self.model.isRecording && self.model.localSessions.first?.isRegistered == true }
        XCTAssertEqual(AudioChoiceProtocol.patches, ["delete"])
        XCTAssertEqual(AudioChoiceProtocol.startChoices, ["delete"])
        XCTAssertEqual(model.audioChoice, .delete); XCTAssertTrue(model.hasConsent)
        XCTAssertEqual(UserDefaults.standard.string(forKey: ListeningModel.audioChoiceKey + Self.scope), "delete")
        XCTAssertEqual(UserDefaults.standard.double(forKey: "impo.echo.sessionLength." + Self.scope), 7200)
        XCTAssertEqual(model.startDefaults.length, 7200); XCTAssertEqual(model.startDefaults.audio, .delete)
    }

    func testAnUnchangedAudioChoiceStartsWithoutSavingAgain() async throws {
        let saved = await model.saveAudioChoice(.keep)
        XCTAssertTrue(saved)
        model.toggle()
        model.startFromPage(length: 3600, audio: .keep)
        try await eventually { self.model.isListening }
        XCTAssertEqual(AudioChoiceProtocol.patches, ["keep"])
    }

    func testAFailedSaveLeavesCaptureRunningAndDefersRegistration() async throws {
        AudioChoiceProtocol.failPatch = true
        model.toggle()
        model.startFromPage(length: 3600, audio: .delete)
        try await eventually { self.model.isRecording && AudioChoiceProtocol.patchAttempts == 1 && self.model.savingAudioChoice == nil }
        XCTAssertFalse(model.showStartPage)
        XCTAssertNil(model.audioChoice)
        XCTAssertTrue(model.hasConsent)
        XCTAssertEqual(AudioChoiceProtocol.starts, 0)
        XCTAssertEqual(model.localSessions.first?.delivery?.audioChoice, .delete)
        AudioChoiceProtocol.failPatch = false
        model.networkChanged(.wifi)
        try await eventually { self.model.localSessions.first?.isRegistered == true }
        XCTAssertEqual(model.audioChoice, .delete)
        XCTAssertEqual(AudioChoiceProtocol.startChoices, ["delete"])
    }

    func testAProLengthOnAFreePlanOpensThePaywallInsteadOfStarting() async throws {
        model.isPro = false
        model.toggle()
        model.startFromPage(length: 7200, audio: .keep)
        XCTAssertTrue(model.paywallRequested); XCTAssertTrue(model.showStartPage)
        XCTAssertFalse(model.isStarting); XCTAssertTrue(AudioChoiceProtocol.patches.isEmpty)
    }

    func testStartPageStartsPersonalRewindWithTheChosenAudio() async throws {
        XCTAssertNil(model.activeRewind)
        model.openStartPage()
        XCTAssertTrue(model.showStartPage)
        model.startFromPage(length: 3600, audio: .delete)
        XCTAssertTrue(model.isStarting)
        XCTAssertFalse(model.showStartPage)
        try await eventually { self.model.isRecording && self.model.localSessions.first?.isRegistered == true }
        let active = try XCTUnwrap(model.activeRewind)
        XCTAssertNil(active.ownerID)
        let range = try XCTUnwrap(active.countdown)
        XCTAssertEqual(range.upperBound.timeIntervalSince(range.lowerBound), 3600, accuracy: 0.01)
        XCTAssertEqual(AudioChoiceProtocol.startChoices, ["delete"])
        model.stop()
        XCTAssertNil(model.activeRewind)
    }

    func testStartPageBeforeProfileRefreshConfirmsTheDisplayedAudioChoice() async throws {
        AudioChoiceProtocol.choice = "keep"
        await model.refreshAudioChoice()
        let displayed = model.startDefaults.audio
        XCTAssertEqual(displayed, .keep)
        AudioChoiceProtocol.choice = "delete"

        model.openStartPage()
        model.startFromPage(length: 3600, audio: displayed, confirmAudio: true)
        XCTAssertTrue(model.isStarting)
        try await eventually { self.model.localSessions.first?.isRegistered == true }
        XCTAssertEqual(AudioChoiceProtocol.patches, ["keep"])
        XCTAssertEqual(AudioChoiceProtocol.startChoices, ["keep"])
    }

    func testAnActiveRecordingKeepsItsOwnGroupForTheShortcut() async throws {
        let client = InstantClient(baseURL: URL(string: "https://audio-choice.invalid")!, bearerToken: "test", session: http)
        model.configure(scope: Self.scope, client: client.owner("group"))
        model.openStartPage()
        model.startFromPage(length: 3600, audio: .keep)
        try await eventually { self.model.isRecording }
        XCTAssertEqual(model.activeRewind?.ownerID, "group")
    }

    func testAStartFromOutsideTheAppNeedsConsentAndAChoiceAndNeverAsks() async throws {
        XCTAssertFalse(model.canRecord)
        UserDefaults.standard.set(true, forKey: "instant.listening.consent." + Self.scope)
        XCTAssertFalse(model.canRecord, "without a known audio choice the page opens instead")
        _ = await model.saveAudioChoice(.delete)
        XCTAssertTrue(model.canRecord)
        model.start(length: 3600)
        try await eventually { self.model.isListening }
        XCTAssertFalse(model.showStartPage)
        XCTAssertEqual(AudioChoiceProtocol.profileReads, 0); XCTAssertEqual(AudioChoiceProtocol.patches, ["delete"])
    }

    func testSettingsReadAndSaveTheChoice() async throws {
        let loaded = await model.refreshAudioChoice()
        XCTAssertTrue(loaded); XCTAssertNil(model.audioChoice)
        let saved = await model.saveAudioChoice(.keep)
        XCTAssertTrue(saved); XCTAssertEqual(model.audioChoice, .keep)
        AudioChoiceProtocol.failPatch = true
        let refused = await model.saveAudioChoice(.delete)
        XCTAssertFalse(refused); XCTAssertEqual(model.audioChoice, .keep, "a failed save keeps the saved choice")
        XCTAssertNil(model.savingAudioChoice)
        AudioChoiceProtocol.choice = "delete"
        await model.refreshAudioChoice()
        XCTAssertEqual(model.audioChoice, .delete)
    }

    private func clearDefaults() {
        for prefix in [ListeningModel.audioChoiceKey, "instant.listening.consent.", "impo.echo.sessionLength.", "impo.echo.pendingEnds."] {
            UserDefaults.standard.removeObject(forKey: prefix + Self.scope)
        }
    }

    private func eventually(_ predicate: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async throws {
        for _ in 0..<300 {
            if predicate() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Timed out waiting for the Rewind start", file: file, line: line)
    }
}

private final class QuietCapture: ListeningCaptureSession, @unchecked Sendable {
    var isReceivingAudio: Bool { true }
    func start() async throws {}
    func stop(deactivateSession: Bool) async -> String? { nil }
}

private final class AudioChoiceProtocol: URLProtocol, @unchecked Sendable {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var state = State()
    private struct State {
        var choice: String?
        var supported = true
        var failProfile = false
        var failPatch = false
        var patches: [String] = []
        var starts = 0
        var startChoices: [String] = []
        var patchAttempts = 0
        var profileReads = 0
    }
    static func reset() { lock.withLock { state = State() } }
    static var choice: String? { get { lock.withLock { state.choice } } set { lock.withLock { state.choice = newValue } } }
    static var supported: Bool { get { lock.withLock { state.supported } } set { lock.withLock { state.supported = newValue } } }
    static var failProfile: Bool { get { lock.withLock { state.failProfile } } set { lock.withLock { state.failProfile = newValue } } }
    static var failPatch: Bool { get { lock.withLock { state.failPatch } } set { lock.withLock { state.failPatch = newValue } } }
    static var patches: [String] { lock.withLock { state.patches } }
    static var starts: Int { lock.withLock { state.starts } }
    static var startChoices: [String] { lock.withLock { state.startChoices } }
    static var patchAttempts: Int { lock.withLock { state.patchAttempts } }
    static var profileReads: Int { lock.withLock { state.profileReads } }

    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "audio-choice.invalid" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        guard let url = request.url else { return }
        if url.path.hasSuffix("/profile") {
            let patch = request.httpMethod == "PATCH" ? listeningTestRequestBody(request)["rewindAudio"] as? String : nil
            let reply: String? = Self.lock.withLock {
                if request.httpMethod == "PATCH" {
                    Self.state.patchAttempts += 1
                    guard !Self.state.failPatch, let patch else { return nil }
                    Self.state.patches.append(patch); Self.state.choice = patch
                } else {
                    guard !Self.state.failProfile else { return nil }
                    Self.state.profileReads += 1
                }
                guard Self.state.supported else { return #"{"onboarded":true}"# }
                return #"{"onboarded":true,"rewindAudio":\#(Self.state.choice.map { "\"\($0)\"" } ?? "null")}"#
            }
            guard let reply else { client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet)); return }
            client?.urlProtocol(self, didReceive: HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: Data(reply.utf8)); client?.urlProtocolDidFinishLoading(self)
            return
        }
        if request.httpMethod == "POST", url.lastPathComponent == "sessions" {
            Self.lock.withLock {
                Self.state.starts += 1
                Self.state.startChoices.append(Self.state.choice ?? "")
            }
        }
        if replyEchoLifecycleIfNeeded() { return }
        client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
    }
}
