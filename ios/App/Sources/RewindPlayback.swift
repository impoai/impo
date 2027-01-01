import AVFoundation
import Foundation
import Observation

@MainActor @Observable
final class RewindPlayback: NSObject, AVAudioPlayerDelegate {
    private(set) weak var record: LocalRewind?
    private(set) var clipID: String?
    private(set) var position: Double = 0
    private(set) var playing = false
    private(set) var error = false
    private var player: AVAudioPlayer?
    private var ticker: Task<Void, Never>?
    private var offset: Double = 0

    func stop() {
        ticker?.cancel()
        player?.stop()
        if player != nil { try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }
        player = nil
        playing = false
        position = 0
        clipID = nil
        record = nil
    }

    func toggle(_ record: LocalRewind) {
        if playing {
            player?.pause()
            playing = false
            ticker?.cancel()
        } else { play(record, at: position) }
    }

    func play(_ record: LocalRewind, at seconds: Double) {
        guard !record.deleted, !record.clips.isEmpty else { return }
        var start: Double = 0
        for clip in record.clips {
            if start + clip.seconds > seconds {
                play(record, clip: clip, at: seconds - start)
                return
            }
            start += clip.seconds
        }
        stop()
    }

    func play(_ record: LocalRewind, clip: RewindClip, at seconds: Double = 0) {
        guard !record.deleted else { return }
        ticker?.cancel()
        player?.stop()
        error = false
        do {
            ReadAloudPlayer.shared.stop()
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback, mode: .spokenAudio)
            try session.setActive(true)
            let next = try AVAudioPlayer(contentsOf: record.audio.audioURL(clip.id))
            player = next
            next.delegate = self
            next.currentTime = seconds
            guard next.play() else { throw CocoaError(.fileReadUnknown) }
            self.record = record
            clipID = clip.id
            offset = record.clips.prefix { $0.id != clip.id }.reduce(0) { $0 + $1.seconds }
            position = offset + seconds
            playing = true
            ticker = Task { [weak self] in
                while !Task.isCancelled {
                    try? await Task.sleep(for: .milliseconds(250))
                    guard let self, !Task.isCancelled, let player = self.player else { return }
                    if !player.isPlaying { self.playing = false; return }
                    self.position = self.offset + player.currentTime
                }
            }
        } catch {
            stop()
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            self.error = true
        }
    }

    nonisolated func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        let id = ObjectIdentifier(player)
        Task { @MainActor [weak self] in
            guard let self, let player = self.player, ObjectIdentifier(player) == id,
                  let record = self.record, let index = record.clips.firstIndex(where: { $0.id == self.clipID }) else { return }
            if flag, record.clips.indices.contains(index + 1) {
                self.play(record, clip: record.clips[index + 1])
            } else { self.stop(); self.error = !flag }
        }
    }
}
