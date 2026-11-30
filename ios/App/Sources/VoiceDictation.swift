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
}

@MainActor @Observable
final class VoiceDictation {
    enum Ending: Equatable { case released, inserted, done }
    typealias Deliver = @MainActor (_ text: String, _ ending: Ending) async throws -> Void

    let controller: VoiceInputController
    private(set) var strings: VoiceStrings
    private(set) var owner: UUID?
    private(set) var open = false
    private(set) var active = false
    @ObservationIgnored let store: any VoiceStore
    @ObservationIgnored let socket: VoiceSocketFactory
    @ObservationIgnored let fixture: String?
    @ObservationIgnored private weak var model: AppModel?
    @ObservationIgnored private var delivery: (session: String, sendsOnRelease: Bool, deliver: Deliver)?
    static let sendHint = "Release to send · Slide up to cancel"
    static let insertHint = englishVoiceStrings.holdHint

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
        var strings = englishVoiceStrings
        strings.holdHint = Self.sendHint
        strings.tapHint = "Tap Done when you finish"
        strings.emptyResult = "Didn't catch that."
        let (store, socket, capture) = Self.transport(fixture)
        #if DEBUG
        self.fixture = fixture
        #else
        self.fixture = nil
        #endif
        self.strings = strings
        self.store = store
        self.socket = socket
        controller = VoiceInputController(configuration: .init(
            endpoint: { throw URLError(.notConnectedToInternet) },
            languages: VoiceInputController.preferredLanguages(),
            target: "",
            surface: "composer",
            onText: { _, _ in },
            store: store,
            capture: capture,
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
        return (FileVoiceStore.shared, URLSessionVoiceSocket.factory, MicrophoneCapture.factory(queue: AudioSessionQueue.queue))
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

    var isActive: Bool { active }
    var needsPermission: Bool { fixture == nil && AVAudioApplication.shared.recordPermission == .undetermined }

    func connect(_ model: AppModel) {
        self.model = model
        trackAccount()
    }

    /// One socket stays signed in as the current account, so a press starts listening at once.
    /// Sign-out closes it; another account replaces it.
    private func trackAccount() {
        guard fixture == nil, let model else { return }
        let account = withObservationTracking { model.accountScope } onChange: { [weak self] in
            Task { @MainActor in self?.trackAccount() }
        }
        guard controller.configuration.standbyAccount != account else { return }
        if account == nil { VoiceStandby.closeShared() }
        controller.configuration.standbyAccount = account
    }

    func isOpen(for owner: UUID) -> Bool { self.owner == owner && open }
    func isRecording(for owner: UUID) -> Bool { self.owner == owner && active }

    @discardableResult
    func begin(handsFree: Bool, sendsOnRelease: Bool, target: String, owner: UUID, deliver: @escaping Deliver) -> Bool {
        guard !controller.isActive else { return false }
        ReadAloudPlayer.shared.stop()
        let hint = sendsOnRelease ? Self.sendHint : Self.insertHint
        if strings.holdHint != hint { strings.holdHint = hint }
        let previous = controller.session
        controller.configuration.target = target
        guard let session = controller.begin(mode: handsFree ? .handsFree : .hold), session !== previous else { return false }
        delivery = (session.id, sendsOnRelease, deliver)
        self.owner = owner
        sync()
        return true
    }

    func armCancel(_ armed: Bool, owner: UUID) {
        guard self.owner == owner, controller.isActive else { return }
        controller.armCancel(armed)
    }

    func finish(owner: UUID, stoppedBy: VoiceStop? = nil) {
        guard self.owner == owner else { return }
        controller.armCancel(false)
        controller.finish(stoppedBy: stoppedBy)
        sync()
    }

    func cancel(owner: UUID) {
        guard self.owner == owner else { return }
        controller.armCancel(false)
        controller.cancel()
        sync()
    }

    func detach(owner: UUID) {
        guard self.owner == owner else { return }
        delivery = nil
        self.owner = nil
        if controller.session != nil { controller.detach() }
        sync()
    }

    func cancel() {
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
    }

    private func deliver(_ text: String, _ info: VoiceTextInfo) async throws {
        guard let delivery, delivery.session == info.session else { throw CancellationError() }
        self.delivery = nil
        try await delivery.deliver(text, Self.ending(info, sendsOnRelease: delivery.sendsOnRelease))
    }

    static func ending(_ info: VoiceTextInfo, sendsOnRelease: Bool) -> Ending {
        guard info.mode == .hold && info.stoppedBy == nil else { return .done }
        return sendsOnRelease ? .released : .inserted
    }
}

extension AppModel {
    func voiceEndpoint() async throws -> VoiceEndpoint {
        guard let client = accountClient(), let base = try? endpoint(),
              var parts = URLComponents(url: base.appendingPathComponent("api/v1/voice/stream"), resolvingAgainstBaseURL: false)
        else { throw URLError(.notConnectedToInternet) }
        parts.scheme = parts.scheme == "http" ? "ws" : "wss"
        guard let url = parts.url else { throw URLError(.badURL) }
        do {
            return VoiceEndpoint(url: url, token: try await client.bearerToken())
        } catch is ClerkTokenError {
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
