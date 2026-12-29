import AVFoundation
import InstantClient
import SwiftUI

@MainActor @Observable
final class VoiceNotePlayer: NSObject, AVAudioPlayerDelegate {
    static let shared = VoiceNotePlayer()
    private static let heardKey = "voice.heard"

    private(set) var playing: String?
    private(set) var loading: String?
    private(set) var failed: String?
    private(set) var heard = Set(UserDefaults.standard.stringArray(forKey: heardKey) ?? [])
    var transcripts: Set<String> = []
    @ObservationIgnored private var player: AVAudioPlayer?
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var next: (@MainActor () -> Void)?
    @ObservationIgnored private var ownsSession = false
    @ObservationIgnored private var scope: String?

    func toggle(_ message: ChatMessage, model: AppModel, keepRecordingSession: Bool) {
        if playing == message.id || loading == message.id { stop(); return }
        start(message, model: model, keepRecordingSession: keepRecordingSession, continues: message.othersAuthor != nil && !isHeard(message))
    }

    func isHeard(_ message: ChatMessage) -> Bool { message.othersAuthor == nil || message.voiceNote.map { heard.contains($0.fileId) } ?? true }

    func stop() {
        task?.cancel(); task = nil
        player?.delegate = nil
        player?.stop(); player = nil
        playing = nil; loading = nil; next = nil
        releaseSession()
    }

    func follow(_ scope: String?) {
        if playing != nil || loading != nil, self.scope != scope { stop() }
    }

    private func releaseSession() {
        guard ownsSession else { return }
        ownsSession = false
        AudioSessionQueue.queue.async {
            let session = AVAudioSession.sharedInstance()
            guard session.category == .playback else { return }
            try? session.setActive(false, options: .notifyOthersOnDeactivation)
        }
    }

    private func check(_ model: AppModel, _ scope: String?) throws {
        try Task.checkCancellation()
        guard model.listeningScope == scope else { throw CancellationError() }
    }

    static func following(_ id: String, in messages: [ChatMessage], heard: Set<String>) -> ChatMessage? {
        guard let index = messages.firstIndex(where: { $0.id == id }) else { return nil }
        return messages[(index + 1)...].first { $0.othersAuthor != nil && $0.voiceNote.map { !heard.contains($0.fileId) } == true }
    }

    private func start(_ message: ChatMessage, model: AppModel, keepRecordingSession: Bool, continues: Bool) {
        guard let note = message.voiceNote, !model.dictation.isActive else { return }
        stop()
        ReadAloudPlayer.shared.stop()
        loading = message.id
        failed = nil
        let scope = model.listeningScope
        self.scope = scope
        task = Task {
            do {
                let data = try await Self.clip(note, local: message.localVoice, model: model)
                try check(model, scope)
                if !keepRecordingSession {
                    try await AudioSessionQueue.run {
                        let session = AVAudioSession.sharedInstance()
                        try session.setCategory(.playback, mode: .spokenAudio)
                        try session.setActive(true)
                    }
                    ownsSession = true
                    guard !Task.isCancelled else {
                        if playing == nil, loading == nil { releaseSession() }
                        return
                    }
                }
                try check(model, scope)
                let player = try AVAudioPlayer(data: data)
                player.delegate = self
                guard player.play() else { throw CocoaError(.fileReadCorruptFile) }
                self.player = player
                loading = nil
                playing = message.id
                markHeard(note)
                if continues { playFollowing(message.id, model: model, scope: scope, keepRecordingSession: keepRecordingSession) }
            } catch {
                guard !Task.isCancelled else { return }
                stop()
                if !(error is CancellationError) { failed = message.id }
            }
        }
    }

    private func playFollowing(_ id: String, model: AppModel, scope: String?, keepRecordingSession: Bool) {
        next = { [weak self, weak model] in
            guard let self, let model, model.listeningScope == scope else { return }
            guard let following = Self.following(id, in: model.messages, heard: self.heard) else { return }
            self.start(following, model: model, keepRecordingSession: keepRecordingSession, continues: true)
        }
    }

    private static func clip(_ note: VoiceNote, local: URL?, model: AppModel) async throws -> Data {
        if let local, let data = try? Data(contentsOf: local) { return data }
        if let scope = model.listeningScope, let data = model.chatOutbox.unsavedVoice(note.fileId, scope: scope) { return data }
        let file = DeliveredFile(fileId: note.fileId, name: "voice.m4a", mediaType: note.mediaType, sizeBytes: note.sizeBytes)
        return try Data(contentsOf: try await model.downloadFile(file))
    }

    private func markHeard(_ note: VoiceNote) {
        guard heard.insert(note.fileId).inserted else { return }
        let kept = (UserDefaults.standard.stringArray(forKey: Self.heardKey) ?? []) + [note.fileId]
        UserDefaults.standard.set(Array(kept.suffix(3000)), forKey: Self.heardKey)
    }

    nonisolated func audioPlayerDidFinishPlaying(_ finished: AVAudioPlayer, successfully flag: Bool) {
        let id = ObjectIdentifier(finished)
        Task { @MainActor in
            guard let player, ObjectIdentifier(player) == id else { return }
            let next = next
            stop()
            next?()
        }
    }
}

struct VoiceNoteBubble: View {
    let message: ChatMessage
    let note: VoiceNote
    let identifier: String
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    private var player: VoiceNotePlayer { .shared }
    private var side: MessageSide { message.othersAuthor == nil ? .own : .others }

    static func width(_ durationMs: Int) -> CGFloat {
        let seconds = min(60, max(1, Double(durationMs) / 1000))
        return 76 + 134 * CGFloat(log(seconds) / log(60))
    }

    static func seconds(_ durationMs: Int) -> Int { max(1, Int((Double(durationMs) / 1000).rounded())) }

    var body: some View {
        let active = player.playing == message.id
        let seconds = Self.seconds(note.durationMs)
        let unsaved = message.delivery?.failureCode == ChatOutbox.voiceUnsaved
        VStack(alignment: side == .own ? .trailing : .leading, spacing: 4) {
            HStack(spacing: 8) {
                Button { player.toggle(message, model: model, keepRecordingSession: listening.isListening) } label: {
                    HStack(spacing: 8) {
                        if unsaved { Text("Not saved yet").font(AppFont.meta).lineLimit(1).minimumScaleFactor(0.7) }
                        if side == .own { Spacer(minLength: 0); length(seconds); wave(active).scaleEffect(x: -1) }
                        else { wave(active); length(seconds); Spacer(minLength: 0) }
                    }
                    .foregroundStyle(side.text)
                    .padding(.horizontal, ChatType.bubbleSide)
                    .frame(width: unsaved ? 230 : Self.width(note.durationMs)).frame(minHeight: 44)
                    .background(side.fill, in: UnevenRoundedRectangle(cornerRadii: side.corners, style: .continuous))
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressStyle())
                .accessibilityLabel("Voice message, \(seconds) seconds")
                .accessibilityValue(unsaved ? Text("Not saved yet") : player.isHeard(message) ? Text(verbatim: "") : Text("Not played"))
                .accessibilityIdentifier("\(identifier).voice")
                if !player.isHeard(message) {
                    Circle().fill(InstantStyle.unreadRed).frame(width: 8, height: 8).accessibilityHidden(true)
                }
            }
            if player.failed == message.id {
                Text("Couldn't play this voice message.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
            if player.transcripts.contains(message.id) {
                Text(message.voiceWords.isEmpty ? String(localized: "No words recognized") : message.voiceWords)
                    .font(AppFont.scaled(15, relativeTo: .subheadline)).foregroundStyle(InstantStyle.ink)
                    .padding(.horizontal, 12).padding(.vertical, 8)
                    .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("\(identifier).voice.text")
            }
        }
    }

    private func length(_ seconds: Int) -> some View {
        Text(verbatim: "\(seconds)″").font(AppFont.scaled(16, relativeTo: .body)).monospacedDigit().fixedSize()
    }

    private func wave(_ active: Bool) -> some View {
        Group {
            if player.loading == message.id { ProgressView().controlSize(.mini).tint(side.text) } else { VoiceWave(active: active) }
        }.frame(width: 18, height: 18)
    }
}

private struct VoiceWave: View {
    let active: Bool

    var body: some View {
        TimelineView(.periodic(from: .now, by: 0.35)) { context in
            let step = active ? Int(context.date.timeIntervalSinceReferenceDate / 0.35) % 3 : 2
            Canvas { canvas, size in
                let center = CGPoint(x: 2, y: size.height / 2)
                canvas.fill(Path(ellipseIn: CGRect(x: center.x - 1.5, y: center.y - 1.5, width: 3, height: 3)), with: .foreground)
                for ring in 1...2 where ring <= step {
                    var arc = Path()
                    arc.addArc(center: center, radius: CGFloat(ring) * 6, startAngle: .degrees(-42), endAngle: .degrees(42), clockwise: false)
                    canvas.stroke(arc, with: .foreground, style: StrokeStyle(lineWidth: 2, lineCap: .round))
                }
            }
        }
    }
}

extension ChatMessage {
    var voiceWords: String { text == VoiceNote.wordless ? "" : text }
}
