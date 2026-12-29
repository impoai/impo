import AVFoundation
import InstantClient
import Observation
import VoiceInputCore
import VoiceInputUI

struct VoiceClip: Equatable, Sendable {
    let data: Data
    let mimeType: String
    /// UI tests: the text the server would return for this clip.
    var fixtureTranscript: String?
    var durationMs: Int?
    var text: String?
}

@MainActor @Observable
final class VoiceDictation {
    enum Ending: Equatable { case released, inserted, done }
    typealias Deliver = @MainActor (_ text: String, _ ending: Ending) async throws -> Void

    let controller: VoiceInputController
    let tape = VoiceTape()
    let strings: VoiceStrings
    private(set) var owner: UUID?
    private(set) var open = false
    private(set) var active = false
    private(set) var recordsAlone = false
    private(set) var aloneEnded = false
    @ObservationIgnored let store: any VoiceStore
    @ObservationIgnored let socket: VoiceSocketFactory
    @ObservationIgnored let fixture: String?
    @ObservationIgnored private let capture: VoiceCaptureFactory
    @ObservationIgnored private var alone: (any VoiceCapture)?
    @ObservationIgnored private var aloneTask: Task<Void, Never>?
    @ObservationIgnored private weak var model: AppModel?
    @ObservationIgnored private var delivery: (session: String, sendsOnRelease: Bool, deliver: Deliver)?
    @ObservationIgnored private var unsettled: VoiceSession?
    @ObservationIgnored private var settling: [CheckedContinuation<Void, Never>] = []

    private static var interfaceStrings: VoiceStrings {
        VoiceStrings(
            voiceInput: String(localized: "Voice input"),
            buttonHint: String(localized: "Tap to talk hands-free. Hold to talk while holding."),
            stop: String(localized: "Stop and insert"),
            listening: String(localized: "Listening"),
            connecting: String(localized: "Connecting… your voice is being recorded"),
            offline: String(localized: "Offline · still recording"),
            paused: String(localized: "Paused by another app · tap Done or continue later"),
            finishing: String(localized: "Finishing…"),
            tidying: String(localized: "Tidying…"),
            holdHint: "",
            releaseToCancel: String(localized: "Release to cancel"),
            tapHint: String(localized: "Tap Done when you finish"),
            done: String(localized: "Done"),
            cancel: String(localized: "Cancel"),
            close: String(localized: "Close"),
            latest: String(localized: "Latest"),
            stillListening: String(localized: "Still listening · tap Done when you finish"),
            minuteLeft: String(localized: "1 min left"),
            stoppedAtLimit: String(localized: "Stopped at 20 minutes. Your text is kept."),
            stoppedBySilence: String(localized: "Stopped after a long silence. Your text is kept."),
            savedOffline: String(localized: "Saved. The text appears when you are back online."),
            microphoneDenied: String(localized: "Allow microphone access to use voice input."),
            signInAgain: String(localized: "Sign in again to finish this dictation. It is saved on this device."),
            rejected: String(localized: "Voice input is not available right now. Your dictation is saved on this device."),
            emptyResult: String(localized: "Didn't catch that."),
            unfinished: { minutes in String(localized: "Unfinished dictation · \(minutes) min") },
            restore: String(localized: "Restore"),
            insert: String(localized: "Insert"),
            discard: String(localized: "Discard"),
            showOriginal: String(localized: "Show original"),
            showTidied: String(localized: "Show tidied")
        )
    }

    static var launchFixture: String? {
        #if DEBUG
        let arguments = ProcessInfo.processInfo.arguments
        guard let index = arguments.firstIndex(of: "--voice-fixture"), arguments.indices.contains(index + 1) else { return nil }
        return arguments[index + 1]
        #else
        return nil
        #endif
    }

    init(fixture: String? = VoiceDictation.launchFixture) {
        let strings = Self.interfaceStrings
        let (store, socket, capture) = Self.transport(fixture)
        #if DEBUG
        self.fixture = fixture
        #else
        self.fixture = nil
        #endif
        self.strings = strings
        self.store = store
        self.socket = socket
        self.capture = capture
        controller = VoiceInputController(configuration: .init(
            endpoint: { throw URLError(.notConnectedToInternet) },
            languages: VoiceInputController.preferredLanguages(),
            target: "",
            surface: "composer",
            onText: { _, _ in },
            store: store,
            capture: tape.tapping(capture),
            socket: socket))
        controller.configuration.endpoint = endpoint
        controller.configuration.onText = { [weak self] text, info in try await self?.deliver(text, info) }
        track()
    }

    private static func transport(_ fixture: String?) -> (any VoiceStore, VoiceSocketFactory, VoiceCaptureFactory) {
        #if DEBUG
        if let fixture {
            return (MemoryVoiceStore(), { _ in FixtureVoiceSocket(transcript: fixture) }, { sink in FixtureVoiceCapture(sink: sink) })
        }
        #endif
        let socket: VoiceSocketFactory = { url in
            let configuration = URLSessionConfiguration.default
            configuration.httpAdditionalHeaders = [InterfaceLanguage.header: InterfaceLanguage.current]
            let call = InstantNetworkMeter.shared.start(URLRequest(url: url), template: "/voice/stream")
            let socket = URLSessionVoiceSocket(url: url, configuration: configuration)
            if let call { return MeteredVoiceSocket(socket, url: url, call: call) }
            return socket
        }
        return (FileVoiceStore.shared, socket, MicrophoneCapture.factory(queue: AudioSessionQueue.queue))
    }

    var endpoint: VoiceEndpointProvider {
        #if DEBUG
        if fixture != nil { return VoiceEndpoints.fixed(URL(string: "wss://voice-fixture.invalid/api/v1/voice/stream")!) }
        #endif
        return { [weak self] in
            guard let model = self?.model else { throw URLError(.notConnectedToInternet) }
            return try await model.voiceEndpoint()
        }
    }

    var recoverableStore: any VoiceStore { SettledVoiceStore(saved: store) { [weak self] in await self?.recordSettled() } }

    var isActive: Bool { active || recordsAlone }
    var needsPermission: Bool { fixture == nil && AVAudioApplication.shared.recordPermission == .undetermined }

    func connect(_ model: AppModel) {
        self.model = model
        trackAccount()
    }

    /// One socket stays signed in as the current account, so a press starts listening at once.
    /// Sign-out closes it; another account replaces it.
    private func trackAccount() {
        guard fixture == nil, let model else { return }
        let account = withObservationTracking { model.listeningScope } onChange: { [weak self] in
            Task { @MainActor in self?.trackAccount() }
        }
        guard controller.configuration.standbyAccount != account else { return }
        if account == nil { VoiceStandby.closeShared() }
        controller.configuration.standbyAccount = account
    }

    func isOpen(for owner: UUID) -> Bool { self.owner == owner && open }
    func isRecording(for owner: UUID) -> Bool { self.owner == owner && isActive }

    @discardableResult
    func begin(handsFree: Bool, sendsOnRelease: Bool, target: String, owner: UUID, deliver: @escaping Deliver) -> Bool {
        begin(mode: handsFree ? .handsFree : .hold, sendsOnRelease: sendsOnRelease, target: target, owner: owner, deliver: deliver)
    }

    @discardableResult
    func begin(mode: VoiceMode, sendsOnRelease: Bool, target: String, owner: UUID, deliver: @escaping Deliver) -> Bool {
        guard !controller.isActive, !recordsAlone else { return false }
        ReadAloudPlayer.shared.stop()
        VoiceNotePlayer.shared.stop()
        tape.reset()
        let previous = controller.session
        controller.configuration.target = target
        guard let session = controller.begin(mode: mode), session !== previous else { return false }
        delivery = (session.id, sendsOnRelease, deliver)
        unsettled = session
        self.owner = owner
        sync()
        return true
    }

    func finish(owner: UUID, stoppedBy: VoiceStop? = nil) {
        guard self.owner == owner else { return }
        stopRecordingAlone()
        controller.finish(stoppedBy: stoppedBy)
        sync()
    }

    func cancel(owner: UUID) {
        guard self.owner == owner else { return }
        stopRecordingAlone()
        controller.cancel()
        sync()
    }

    func recordAlone(owner: UUID) {
        guard self.owner == owner, !recordsAlone, !aloneEnded else { return }
        recordsAlone = true
        let sink = VoiceCaptureSink(samples: { [tape] in tape.append($0) },
                                    interrupted: { [weak self] in self?.aloneEnded = true }, resumed: {})
        aloneTask = Task { [weak self, capture] in
            let started = try? await capture(sink)
            guard let self, !Task.isCancelled else { started?.stop(); return }
            alone = started
            if started == nil { aloneEnded = true }
        }
    }

    private func stopRecordingAlone() {
        aloneTask?.cancel(); aloneTask = nil
        alone?.stop(); alone = nil
        if recordsAlone { recordsAlone = false }
        if aloneEnded { aloneEnded = false }
    }

    func detach(owner: UUID) {
        guard self.owner == owner else { return }
        stopRecordingAlone()
        delivery = nil
        self.owner = nil
        if controller.session != nil { controller.detach() }
        sync()
    }

    func cancel() {
        stopRecordingAlone()
        delivery = nil
        controller.cancel()
        sync()
    }

    func requestPermission() async -> Bool { await AVAudioApplication.requestRecordPermission() }

    func settled() async { try? await AudioSessionQueue.run { () } }

    func deleteLocal(scope: String) async {
        for item in await listDictations(store) where item.target.hasSuffix("|" + scope) || item.target.contains("|" + scope + "|owner:") {
            try? await store.remove(item.session)
        }
    }

    private func track() {
        withObservationTracking { _ = controller.view } onChange: { [weak self] in
            Task { @MainActor in
                self?.sync()
                self?.track()
            }
        }
    }

    private func sync() {
        let view = controller.view
        if open != view.open { open = view.open }
        if active != view.isActive { active = view.isActive }
        if !view.open { settleRecord() }
    }

    private func recordSettled() async {
        guard unsettled != nil else { return }
        await withCheckedContinuation { settling.append($0) }
    }

    private func settleRecord() {
        guard let session = unsettled else { return }
        Task {
            await session.flushed()
            guard unsettled === session else { return }
            unsettled = nil
            let waiting = settling
            settling = []
            waiting.forEach { $0.resume() }
        }
    }

    private func deliver(_ text: String, _ info: VoiceTextInfo) async throws {
        guard let delivery, delivery.session == info.session else { throw CancellationError() }
        self.delivery = nil
        try await delivery.deliver(text, Self.ending(info, sendsOnRelease: delivery.sendsOnRelease))
    }

    static func ending(_ info: VoiceTextInfo, sendsOnRelease: Bool) -> Ending {
        if info.mode == .handsFree && info.stoppedBy == nil { return .inserted }
        guard info.mode == .hold && info.stoppedBy == nil else { return .done }
        return sendsOnRelease ? .released : .inserted
    }
}

private struct SettledVoiceStore: VoiceStore {
    let saved: any VoiceStore
    let settled: @MainActor @Sendable () async -> Void

    func sessions() async throws -> [String] {
        await settled()
        return try await saved.sessions()
    }

    func append(_ session: String, _ record: JournalRecord) async throws { try await saved.append(session, record) }
    func read(_ session: String) async throws -> [JournalRecord] { try await saved.read(session) }
    func putFrames(_ session: String, first: Int, _ frames: [Data]) async throws { try await saved.putFrames(session, first: first, frames) }
    func getFrames(_ session: String, from: Int, to: Int) async throws -> [Data] { try await saved.getFrames(session, from: from, to: to) }
    func frameEnd(_ session: String) async throws -> Int { try await saved.frameEnd(session) }
    func dropFrames(_ session: String, below: Int) async throws { try await saved.dropFrames(session, below: below) }
    func remove(_ session: String) async throws { try await saved.remove(session) }
}

extension AppModel {
    func voiceEndpoint() async throws -> VoiceEndpoint {
        guard let client = accountClient(), let base = try? endpoint(),
              var parts = URLComponents(url: base.appendingPathComponent("api/v1/voice/stream"), resolvingAgainstBaseURL: false)
        else { throw URLError(.notConnectedToInternet) }
        parts.scheme = parts.scheme == "http" ? "ws" : "wss"
        if let owner = activeOwnerID { parts.queryItems = [URLQueryItem(name: "owner", value: owner)] }
        guard let url = parts.url else { throw URLError(.badURL) }
        do {
            return VoiceEndpoint(url: url, token: try await client.bearerToken())
        } catch ClerkTokenError.notSignedIn {
            throw VoiceEndpointError.unauthorized
        }
    }
}

#if DEBUG
private final class FixtureVoiceCapture: VoiceCapture {
    private let task: Task<Void, Never>

    @MainActor init(sink: VoiceCaptureSink) {
        task = Task { @MainActor in
            var step = 0.0
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(VoiceProtocol.frameMs))
                guard !Task.isCancelled else { return }
                step += 1
                let amplitude = 1200 + 5000 * abs(sin(step * 0.6))
                sink.samples((0..<VoiceProtocol.frameSamples).map { Int16(amplitude * sin(Double($0) * 0.11)) })
            }
        }
    }

    func stop() { task.cancel() }
}

@MainActor
private final class FixtureVoiceSocket: VoiceSocket {
    var onOpen: (@MainActor () -> Void)?
    var onText: (@MainActor (String) -> Void)?
    var onClose: (@MainActor () -> Void)?
    let bufferedAmount = 0
    private let words: [Substring]
    private var frames = 0
    private var closed = false

    init(transcript: String) {
        words = transcript.split(separator: " ")
        Task { @MainActor [weak self] in self?.onOpen?() }
    }

    func send(text: String) throws {
        guard !closed else { throw VoiceSocketError.closed }
        guard let body = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any] else { return }
        switch body["type"] as? String {
        case "start":
            reply(.ready(maxMs: VoiceProtocol.maxSessionMs))
        case "finish":
            let end = body["endMs"] as? Int ?? frames * VoiceProtocol.frameMs
            reply(.commit(seg: 0, text: words.joined(separator: " "), startMs: 0, endMs: end))
            reply(.done(nextSeg: 1))
        default:
            break
        }
    }

    func send(data: Data) throws {
        guard !closed else { throw VoiceSocketError.closed }
        frames += 1
        reply(.ack(ms: frames * VoiceProtocol.frameMs))
        let heard = min(words.count, frames / 4)
        if heard > 0, frames % 4 == 0 { reply(.interim(seg: 0, text: words.prefix(heard).joined(separator: " "))) }
    }

    func close(code: Int) { closed = true }

    private func reply(_ event: ServerEvent) {
        let text = event.json()
        Task { @MainActor [weak self] in
            guard let self, !self.closed else { return }
            self.onText?(text)
        }
    }
}
#endif

/// Every hold-to-talk and read-aloud audio session call, in the order the main actor asks.
/// The calls block on the system audio server, so they never run on the main thread, and one
/// queue keeps a late deactivation from landing after the next activation.
enum AudioSessionQueue {
    static let queue = DispatchQueue(label: "ai.impo.audio-session", qos: .userInitiated)

    static func run<T: Sendable>(_ work: @escaping @Sendable () throws -> T) async throws -> T {
        try await withCheckedThrowingContinuation { continuation in queue.async { continuation.resume(with: Result { try work() }) } }
    }
}

@MainActor
private final class MeteredVoiceSocket: VoiceSocket {
    private let socket: any VoiceSocket
    private let call: InstantNetworkCall
    private var opened = false
    var onOpen: (@MainActor () -> Void)?
    var onText: (@MainActor (String) -> Void)?
    var onClose: (@MainActor () -> Void)?
    var bufferedAmount: Int { socket.bufferedAmount }

    init(_ socket: any VoiceSocket, url: URL, call: InstantNetworkCall) {
        self.socket = socket
        self.call = call
        socket.onOpen = { [weak self] in
            self?.opened = true
            self?.call.attach(response: HTTPURLResponse(url: url, statusCode: 101, httpVersion: nil, headerFields: nil))
            self?.onOpen?()
        }
        socket.onText = { [weak self] text in
            self?.call.add(received: Int64(text.utf8.count))
            self?.onText?(text)
        }
        socket.onClose = { [weak self] in
            guard let self else { return }
            call.finish(error: opened ? nil : URLError(.cannotConnectToHost))
            onClose?()
        }
    }

    deinit { call.finish(error: CancellationError()) }

    func send(text: String) throws {
        try socket.send(text: text)
        call.add(sent: Int64(text.utf8.count))
    }

    func send(data: Data) throws {
        try socket.send(data: data)
        call.add(sent: Int64(data.count))
    }

    func close(code: Int) {
        call.finish(error: code == 1000 && opened ? nil : CancellationError())
        socket.close(code: code)
    }
}
