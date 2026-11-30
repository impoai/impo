import Foundation
import InstantClient
import Observation

/// A gadget's Live or a conversation Call as the phone takes part in it: it asks the
/// API for a ticket, holds the gateway socket, is the microphone and the speaker,
/// and folds every message into `state` (contracts/client-protocol.md, Gadget Live and Call).
@MainActor @Observable
final class LiveSessionModel {
    private(set) var state = GadgetLiveState()
    private(set) var error: String?
    private(set) var micError: String?
    var muted = false { didSet { audio?.muted = muted } }
    @ObservationIgnored private var audio: GadgetLiveAudio?
    @ObservationIgnored private var task: URLSessionWebSocketTask?
    @ObservationIgnored private var receiving: Task<Void, Never>?
    @ObservationIgnored private var stopped = false

    func start(gadget: Gadget, app: AppModel) {
        start(app: app, signIn: "Sign in to go live.", micUnavailable: "Microphone unavailable: you can type, and you will hear the gadget.",
              describe: Self.describeLive) { try await $0.gadgetLiveTicket(pairingId: gadget.pairingId).socketURL }
    }

    /// A Call in the source conversation; it joins a running Call only for that same conversation.
    func startCall(app: AppModel, taskId: String? = nil, name: String? = nil) {
        let name = name ?? app.assistantName
        start(app: app, signIn: "Sign in to call \(name).", micUnavailable: "Microphone unavailable: you can still hear \(name).",
              describe: Self.describeCall) { try await $0.callTicket(taskId: taskId).socketURL }
    }

    private func start(app: AppModel, signIn: String, micUnavailable: String, describe: @escaping (Error) -> String,
                       ticket: @escaping (InstantClient) async throws -> URL?) {
        // The microphone must never hear a reply: a reply reading, or Auto read waiting to retry, stops at once.
        ReadAloudPlayer.shared.stop()
        guard let client = app.listeningClient() else { error = signIn; fold(ended("unavailable")); return }
        Task {
            let url: URL?
            do { url = try await ticket(client) } catch {
                guard !stopped else { return }
                self.error = describe(error)
                fold(ended("unavailable"))
                return
            }
            guard !stopped, let url else { return }
            open(url)
            let audio = GadgetLiveAudio { [weak self] frame in self?.sendFrame(frame) }
            self.audio = audio
            audio.muted = muted
            ReadAloudPlayer.shared.stop()
            do { try audio.start() } catch { micError = micUnavailable }
        }
    }

    private func open(_ url: URL) {
        let socket = URLSession.shared.webSocketTask(with: url)
        task = socket
        socket.resume()
        receiving = Task { [weak self] in
            while !Task.isCancelled {
                do {
                    let message = try await socket.receive()
                    let data: Data
                    switch message {
                    case .string(let text): data = Data(text.utf8)
                    case .data(let bytes): data = bytes
                    @unknown default: continue
                    }
                    guard let self else { return }
                    guard let decoded = try? JSONDecoder().decode(GadgetLiveMessage.self, from: data) else { continue }
                    self.receive(decoded)
                } catch {
                    guard let self, !self.stopped, self.state.phase != .ended else { return }
                    let code = socket.closeCode
                    self.fold(self.ended(code == .normalClosure ? "ended" : code == .internalServerError ? "live_lost" : "connection_lost"))
                    return
                }
            }
        }
    }

    private func receive(_ message: GadgetLiveMessage) {
        switch message.type {
        case "audio":
            if let base64 = message.data, let pcm = Data(base64Encoded: base64) { audio?.play(pcm) }
            return
        case "interrupted":
            audio?.interrupt()
        default:
            break
        }
        fold(message)
        if state.phase == .ended { audio?.stop(); audio = nil }
    }

    /// Applies a message as one assignment, so a message that changes nothing does not render the screen (docs/ios-rendering.md rule 4).
    private func fold(_ message: GadgetLiveMessage) {
        var next = state
        next.apply(message)
        state = next
    }

    private nonisolated func sendFrame(_ frame: Data) {
        Task { @MainActor [weak self] in
            guard let self, let task, self.state.phase != .ended else { return }
            task.send(.string(#"{"type":"audio","data":"\#(frame.base64EncodedString())"}"#)) { _ in }
        }
    }

    private func send(_ object: [String: Any]) {
        guard let task, let data = try? JSONSerialization.data(withJSONObject: object), let text = String(data: data, encoding: .utf8) else { return }
        task.send(.string(text)) { _ in }
    }

    /// Typed to the gadget; at most 2,000 characters.
    func send(text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, state.phase != .ended else { return }
        send(["type": "text", "text": String(trimmed.prefix(2000))])
    }

    /// Ends the Live for everyone.
    func end() { send(["type": "exit"]) }

    /// Leaves this phone's part: the Live itself ends by itself once no app is attached.
    func stop() {
        stopped = true
        receiving?.cancel()
        task?.cancel(with: .normalClosure, reason: nil)
        task = nil
        audio?.stop()
        audio = nil
    }

    /// Levels for the orb, read by the animation.
    var micLevel: Float { audio?.micLevel ?? 0 }
    var voiceLevel: Float { audio?.voiceLevel ?? 0 }
    var isSpeaking: Bool { audio?.isSpeaking ?? false }

    private func ended(_ reason: String) -> GadgetLiveMessage {
        try! JSONDecoder().decode(GadgetLiveMessage.self, from: Data(#"{"type":"live","on":false,"reason":"\#(reason)"}"#.utf8))
    }

    private static func describeCall(_ error: Error) -> String {
        switch (error as? InstantAPIError)?.code {
        case "call_in_progress": return "Another Call is already running. End it before starting this Call."
        case "live_unavailable", "calls_unavailable": return "Calls are not available right now. Try again later."
        default: return "Couldn't start the call. Check your connection and try again."
        }
    }

    private static func describeLive(_ error: Error) -> String {
        switch (error as? InstantAPIError)?.code {
        case "gadget_offline", "gadget_not_connected": return "This gadget is offline. Live needs it online."
        case "live_unavailable", "live_not_configured": return "Live is not available right now."
        default: return "Couldn't start Live. Check your connection and try again."
        }
    }
}
