import AVFoundation
import InstantClient
import Observation

/// Auto read in Main Chat (contracts/message-actions.md, Auto read): the switch, its notices, which finished
/// replies are read on their own, and the retries while the speech link trails the finish.
@MainActor enum AutoRead {
    /// Remembered per device, default off; it survives sign-out and switching between Personal and a Family.
    static let key = "chat.autoRead"
    static let label = String(localized: "Read replies aloud")
    static func notice(on: Bool) -> String { on ? String(localized: "Replies will be read aloud") : String(localized: "Replies won't be read aloud") }
    /// After a `404 not_found` or `409 nothing_to_read`, ask again after 1 s and after 3 s, then give up.
    static let retryDelays: [Duration] = [.seconds(1), .seconds(3)]

    /// The reply to read on its own when a live stream ends: only a reply to a message this device sent, ending
    /// `completed` with text. Replies from history, already running at open, or to another device's or another Family
    /// member's message never get here as `own`.
    static func readable(own: Bool, messageID: String?, status: String?, failed: Bool, aborted: Bool, text: String) -> String? {
        guard own, status == "completed", !failed, !aborted,
              let messageID, !messageID.isEmpty,
              !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return messageID
    }

    /// What is in front when a reply ends. Main Chat must be on screen (its tab, nothing over it) with the app in the
    /// foreground; nothing is read while hold to talk or dictation records or during a Call.
    struct Screen: Equatable {
        var foreground: Bool
        /// Main Chat is the selected page and Settings is closed.
        var mainChat: Bool
        /// Another screen, sheet, Call or Live covers Main Chat.
        var covered: Bool
        /// The microphone listens for voice input.
        var listening: Bool
    }

    /// The reply to start reading now, or nil.
    static func message(for end: AppModel.ReplyEnd?, enabled: Bool, screen: Screen) -> String? {
        guard enabled, let id = end?.autoRead, screen.foreground, screen.mainChat, !screen.covered, !screen.listening else { return nil }
        return id
    }

    /// The speech link. While the server answers 404/409 it asks again after each pause in `delays` (none for a tap);
    /// any other error, or the last 404/409, ends it.
    static func speechURL(retryingAfter delays: [Duration],
                          sleep: (Duration) async throws -> Void = { try await Task.sleep(for: $0) },
                          request: () async throws -> URL) async throws -> URL {
        var pauses = delays[...]
        while true {
            do { return try await request() }
            catch let error as InstantAPIError where retries(error) && !pauses.isEmpty {
                try await sleep(pauses.removeFirst())
            }
        }
    }

    static func retries(_ error: InstantAPIError) -> Bool { error.statusCode == 404 || error.statusCode == 409 }
}

/// Speaks one reply at a time (contracts/message-actions.md). The server's
/// first play is a stream without Content-Length, so AVPlayer opens the link
/// directly instead of downloading it first.
@MainActor @Observable
final class ReadAloudPlayer {
    static let shared = ReadAloudPlayer()
    enum Phase { case idle, loading, playing }

    private(set) var messageID: String?
    private(set) var phase: Phase = .idle
    /// The reply whose last attempt failed, shown briefly under its row.
    private(set) var failedMessageID: String?
    /// The reply reading now was started by Auto read, not by a tap.
    private(set) var automatic = false
    /// Auto read's pauses before asking again; tests shorten them.
    @ObservationIgnored var retryDelays = AutoRead.retryDelays

    @ObservationIgnored private var player: AVPlayer?
    @ObservationIgnored private var loadTask: Task<Void, Never>?
    @ObservationIgnored private var observers: [NSObjectProtocol] = []
    @ObservationIgnored private var statusObservation: NSKeyValueObservation?
    @ObservationIgnored private var itemObservation: NSKeyValueObservation?
    @ObservationIgnored private var ownsSession = false
    @ObservationIgnored private var hasPlayed = false
    @ObservationIgnored private var generation = UUID()

    func phase(for id: String) -> Phase { messageID == id ? phase : .idle }

    /// Starts reading `id`, or stops it when it is already loading or playing.
    /// While Rewind records, the shared `.playAndRecord` session (speaker,
    /// mixing with others) already plays audio, so it is left untouched.
    func toggle(messageID id: String, client: InstantClient, keepRecordingSession: Bool) {
        if messageID == id, phase != .idle { stop(); return }
        start(id, automatic: false, keepRecordingSession: keepRecordingSession) { try await client.messageSpeech(messageID: id).url }
    }

    /// Auto read: reads `id` exactly as a tap on its Read aloud button would, except that a 404/409 asks again after
    /// 1 s and 3 s. A newer read, a tap in a reply's row, a send or the switch turned off cancels the waiting.
    func autoStart(messageID id: String, client: InstantClient, keepRecordingSession: Bool) {
        start(id, automatic: true, keepRecordingSession: keepRecordingSession) { try await client.messageSpeech(messageID: id).url }
    }

    /// A tap in a reply's action row or a new message: an automatic read that has not started playing stops quietly,
    /// with its pending retries. A reply already playing keeps playing.
    func cancelPendingRetries() {
        guard automatic, phase == .loading, !hasPlayed else { return }
        stop()
    }

    func start(_ id: String, automatic: Bool, keepRecordingSession: Bool, speech: @escaping @Sendable () async throws -> URL) {
        stop()
        let token = UUID()
        generation = token
        messageID = id
        phase = .loading
        self.automatic = automatic
        failedMessageID = nil
        let delays = automatic ? retryDelays : []
        loadTask = Task { [self] in
            do {
                let url = try await AutoRead.speechURL(retryingAfter: delays, request: speech)
                guard generation == token else { return }
                if !keepRecordingSession {
                    try await AudioSessionQueue.run {
                        let session = AVAudioSession.sharedInstance()
                        try session.setCategory(.playback, mode: .spokenAudio)
                        try session.setActive(true)
                    }
                    ownsSession = true
                    // Stopped during activation: release it, unless another reply is already loading into it.
                    guard generation == token else { if phase == .idle { releaseSession() }; return }
                }
                play(url, token: token)
            } catch {
                if generation == token, !(error is CancellationError) { fail() }
            }
        }
    }

    /// Stops playback; with `id`, only when that reply is the one reading.
    func stop(messageID id: String? = nil) {
        if let id, id != messageID { return }
        generation = UUID()
        loadTask?.cancel(); loadTask = nil
        player?.pause()
        player = nil
        statusObservation = nil; itemObservation = nil
        observers.forEach(NotificationCenter.default.removeObserver)
        observers = []
        messageID = nil
        phase = .idle
        automatic = false
        hasPlayed = false
        releaseSession()
    }

    private func play(_ url: URL, token: UUID) {
        let item = AVPlayerItem(url: url)
        let player = AVPlayer(playerItem: item)
        self.player = player
        statusObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in
                guard let self, self.generation == token, let player = self.player else { return }
                let playing = player.timeControlStatus == .playing
                if playing { self.hasPlayed = true }
                let phase: Phase = playing ? .playing : .loading
                if self.phase != phase { self.phase = phase }
            }
        }
        itemObservation = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            let failed = item.status == .failed
            Task { @MainActor in
                guard let self, self.generation == token, failed else { return }
                self.fail()
            }
        }
        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: item, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { if self?.generation == token { self?.stop() } }
        })
        observers.append(center.addObserver(forName: AVPlayerItem.failedToPlayToEndTimeNotification, object: item, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { if self?.generation == token { self?.fail() } }
        })
        player.play()
    }

    private func fail() {
        let id = messageID
        stop()
        failedMessageID = id
        Task { [self] in
            try? await Task.sleep(for: .seconds(3))
            if failedMessageID == id { failedMessageID = nil }
        }
    }

    /// Deactivates only the session this player configured. Rewind, dictation
    /// or Live may have taken it over since (another category), and then
    /// deactivating would stop their recording.
    private func releaseSession() {
        guard ownsSession else { return }
        ownsSession = false
        // On the audio session queue, before any recording queued after this stop activates it.
        AudioSessionQueue.queue.async {
            let session = AVAudioSession.sharedInstance()
            guard session.category == .playback else { return }
            try? session.setActive(false, options: .notifyOthersOnDeactivation)
        }
    }
}

/// One quiet line: `model · 12.4k in (10.1k cached) · 850 out (120 reasoning) · 3 credits · $0.03`.
func usageLine(_ usage: MessageUsage) -> String {
    func count(_ value: Int) -> String {
        // 999,950 rounds to "1000.0k", so it already reads as millions.
        if value >= 999_950 { return String(format: "%.1fM", Double(value) / 1_000_000) }
        if value >= 1_000 { return String(format: "%.1fk", Double(value) / 1_000) }
        return String(value)
    }
    var parts: [String] = []
    if !InterfaceLanguage.isChinese(InterfaceLanguage.current), let model = usage.model, !model.isEmpty { parts.append(model) }
    parts.append(String(localized: "\(String(describing: count(usage.inputTokens))) in") + (usage.cachedInputTokens > 0 ? String(localized: " (\(String(describing: count(usage.cachedInputTokens))) cached)") : ""))
    parts.append(String(localized: "\(String(describing: count(usage.outputTokens))) out") + (usage.reasoningTokens > 0 ? String(localized: " (\(String(describing: count(usage.reasoningTokens))) reasoning)") : ""))
    if let credits = usage.credits {
        parts.append(credits == 1 ? "1 credit" : String(localized: "\(credits) credits"))
        parts.append(String(format: "$%.2f", usage.costUsd ?? Double(credits) / 100))
    }
    return parts.joined(separator: " · ")
}
