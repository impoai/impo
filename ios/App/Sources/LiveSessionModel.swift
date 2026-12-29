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
    private(set) var micStopped = false
    private(set) var reconnecting = false
    var muted = false { didSet { audio?.muted = muted } }
    @ObservationIgnored private var audio: GadgetLiveAudio?
    @ObservationIgnored private var task: URLSessionWebSocketTask?
    @ObservationIgnored private var receiving: Task<Void, Never>?
    @ObservationIgnored private var networkCall: InstantNetworkCall?
    @ObservationIgnored private var stopped = false
    @ObservationIgnored private var joined = false
    @ObservationIgnored private var lostAt: Date?
    @ObservationIgnored private var attempts = 0
    @ObservationIgnored private var rejoining: Task<Void, Never>?
    @ObservationIgnored private var rejoin: (@MainActor () async throws -> URL?)?

    static let maxText = 2000
    private static let clientID = UUID().uuidString.lowercased()
    private static let rejoinWindow: TimeInterval = 45
    private static let replacedByThisApp = 4000

    func start(gadget: Gadget, app: AppModel) {
        start(app: app, signIn: String(localized: "Sign in to go live."), micUnavailable: String(localized: "Microphone unavailable: you can type, and you will hear the gadget."),
              describe: Self.describeLive) {
            let ticket = try await $0.gadgetLiveTicket(pairingId: gadget.pairingId)
            return (ticket.socketURL(client: Self.clientID), ticket.live != nil)
        }
    }

    /// A Call in the source conversation; it joins a running Call only for that same conversation.
    func startCall(app: AppModel, taskId: String? = nil, name: String? = nil) {
        let name = name ?? app.assistantName
        start(app: app, signIn: String(localized: "Sign in to call \(name)."), micUnavailable: String(localized: "Microphone unavailable: you can still hear \(name)."),
              describe: Self.describeCall) {
            let ticket = try await $0.callTicket(taskId: taskId)
            return (ticket.socketURL(client: Self.clientID), ticket.call != nil)
        }
    }

    private func start(app: AppModel, signIn: String, micUnavailable: String, describe: @escaping (Error) -> String,
                       ticket: @escaping (InstantClient) async throws -> (url: URL?, running: Bool)) {
        guard app.groupWorkAccess.allowsWork else { error = app.groupWorkAccess.errorDescription; fold(ended("unavailable")); return }
        // The microphone must never hear a reply: a reply reading, or Auto read waiting to retry, stops at once.
        ReadAloudPlayer.shared.stop()
        guard let client = app.listeningClient() else { error = signIn; fold(ended("unavailable")); return }
        let scope = app.listeningScope
        Task {
            guard !stopped, app.groupWorkAccess.allowsWork, scope == app.listeningScope else { return }
            let url: URL?
            do { url = try await ticket(client).url } catch {
                guard !stopped else { return }
                self.error = describe(error)
                fold(ended("unavailable"))
                return
            }
            guard !stopped, app.groupWorkAccess.allowsWork, scope == app.listeningScope, let url else { return }
            rejoin = { [weak app] in
                guard let app, app.groupWorkAccess.allowsWork, scope == app.listeningScope else { return nil }
                let again = try await ticket(client)
                return again.running ? again.url : nil
            }
            open(url)
            let audio = GadgetLiveAudio(onReceiving: { [weak self] in self?.microphone(receiving: $0) }) { [weak self] frame in self?.sendFrame(frame) }
            self.audio = audio
            audio.muted = muted
            ReadAloudPlayer.shared.stop()
            do { try audio.start() } catch { micError = micUnavailable }
        }
    }

    private func microphone(receiving: Bool) {
        guard state.phase != .ended else { return }
        micStopped = !receiving
        if receiving { micError = nil }
    }

    private func open(_ url: URL) {
        var request = URLRequest(url: url)
        request.setValue(InterfaceLanguage.current, forHTTPHeaderField: InterfaceLanguage.header)
        let socket = URLSession.shared.webSocketTask(with: request)
        let call = InstantNetworkMeter.shared.start(request)
        networkCall = call
        call?.attach(task: socket)
        if let call { socket.delegate = call }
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
                    call?.add(received: Int64(data.count))
                    guard let self else { return }
                    guard let decoded = try? JSONDecoder().decode(GadgetLiveMessage.self, from: data) else { continue }
                    self.receive(decoded)
                } catch {
                    call?.finish(error: socket.closeCode == .normalClosure ? nil : error)
                    self?.closed(socket)
                    return
                }
            }
        }
    }

    private func closed(_ socket: URLSessionWebSocketTask) {
        guard !stopped, state.phase != .ended, socket === task else { return }
        let code = socket.closeCode
        guard code.rawValue != Self.replacedByThisApp else { return }
        guard joined, code != .normalClosure else {
            finish(code == .normalClosure ? "ended" : code == .internalServerError ? "live_lost" : "connection_lost")
            return
        }
        task = nil
        if lostAt == nil { lostAt = Date(); attempts = 0 }
        reconnecting = true
        rejoinSoon()
    }

    private func rejoinSoon() {
        rejoining?.cancel()
        rejoining = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, !stopped, state.phase != .ended, let lostAt, let rejoin else { return }
                let left = Self.rejoinWindow - Date().timeIntervalSince(lostAt)
                guard left > 0 else { finish("connection_lost"); return }
                if attempts > 0 { try? await Task.sleep(for: .seconds(min(left, 8, pow(2, Double(attempts - 1))))) }
                attempts += 1
                guard !Task.isCancelled, !stopped, state.phase != .ended else { return }
                do {
                    let url = try await rejoin()
                    guard !Task.isCancelled, !stopped, state.phase != .ended else { return }
                    guard let url else { finish("ended"); return }
                    open(url)
                    return
                } catch let error as InstantAPIError where !error.retryable && (400..<500).contains(error.statusCode) {
                    finish("connection_lost")
                    return
                } catch {}
            }
        }
    }

    private func finish(_ reason: String) {
        reconnecting = false; micStopped = false
        rejoining?.cancel(); rejoining = nil
        fold(ended(reason))
        audio?.stop(); audio = nil
    }

    private func receive(_ message: GadgetLiveMessage) {
        guard !stopped else { return }
        switch message.type {
        case "snapshot":
            joined = true
            lostAt = nil
            if reconnecting { reconnecting = false }
        case "audio":
            if let base64 = message.data, let pcm = Data(base64Encoded: base64) { audio?.play(pcm) }
            return
        case "interrupted":
            audio?.interrupt()
        default:
            break
        }
        fold(message)
        if state.phase == .ended { finish(state.endedReason ?? "ended") }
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
            self.send(#"{"type":"audio","data":"\#(frame.base64EncodedString())"}"#, on: task)
        }
    }

    private func send(_ object: [String: Any]) {
        guard let task, let data = try? JSONSerialization.data(withJSONObject: object), let text = String(data: data, encoding: .utf8) else { return }
        send(text, on: task)
    }

    private func send(_ text: String, on task: URLSessionWebSocketTask) {
        let call = networkCall
        task.send(.string(text)) { error in
            if error == nil { call?.add(sent: Int64(text.utf8.count)) }
        }
    }

    func send(text: String) -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.utf16.count <= Self.maxText, state.phase != .ended, task != nil, !reconnecting else { return false }
        send(["type": "text", "text": trimmed])
        return true
    }

    func restartMicrophone() { audio?.restart() }

    func end() {
        guard state.phase != .ended else { return }
        stopped = true
        let socket = task
        task = nil
        receiving = nil
        let call = networkCall
        networkCall = nil
        finish("app")
        guard let socket else { call?.finish(error: CancellationError()); return }
        socket.send(.string(#"{"type":"exit"}"#)) { error in
            call?.finish(error: error)
            socket.cancel(with: .normalClosure, reason: nil)
        }
    }

    /// Leaves this phone's part: the Live itself ends by itself once no app is attached.
    func stop() {
        stopped = true
        networkCall?.finish(error: CancellationError())
        networkCall = nil
        rejoining?.cancel(); rejoining = nil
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
        case "call_in_progress": return String(localized: "Another Call is already running. End it before starting this Call.")
        case "live_unavailable", "calls_unavailable": return String(localized: "Calls are not available right now. Try again later.")
        default: return String(localized: "Couldn't start the call. Check your connection and try again.")
        }
    }

    private static func describeLive(_ error: Error) -> String {
        switch (error as? InstantAPIError)?.code {
        case "gadget_offline", "gadget_not_connected": return String(localized: "This gadget is offline. Live needs it online.")
        case "live_unavailable", "live_not_configured": return String(localized: "Live is not available right now.")
        default: return String(localized: "Couldn't start Live. Check your connection and try again.")
        }
    }
}
