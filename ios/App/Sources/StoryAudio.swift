#if IMPO_STORY_PREVIEW
import AVFAudio
import CryptoKit
import Foundation
import InstantClient

struct StoryTrack: Codable, Hashable, Sendable {
    var entryId: String?
    var part: Int?
    var target: String?
}

struct StoryPlayback: Encodable {
    var status = "idle"
    var track: StoryTrack?
    var current: Double = 0
    var duration: Double = 0
    var voice: String?
    var failure: String?
    var continuous = false
}

private struct StoryBookmark: Codable {
    let track: StoryTrack
    let offset: Double
    let reader: String
    let finished: Bool?
    let fullEntry: Bool?

    static func key(scope: String, room: StoryViewState) -> String {
        let id = Data("\(scope)|\(room.ownerId)|\(room.id)".utf8)
        return "story.voice.bookmark.v1." + SHA256.hash(data: id).map { String(format: "%02x", $0) }.joined()
    }

    static func load(_ key: String) -> Self? {
        guard let data = UserDefaults.standard.data(forKey: key) else { return nil }
        return try? JSONDecoder().decode(Self.self, from: data)
    }
}

private struct StoryRecording: Decodable, Sendable {
    let audioId, url, voice: String
    let rate: Int
}

private struct StorySample: Codable, Sendable {
    let bytes: Data
    let voice: String

    var valid: Bool {
        !bytes.isEmpty && bytes.count.isMultiple(of: 2) && bytes.count <= 12_000_000
    }

    func wave() -> Data {
        let rate = 24000
        var data = Data()
        func ascii(_ word: String) { data.append(contentsOf: word.utf8) }
        func add<T: FixedWidthInteger>(_ number: T) {
            var little = number.littleEndian
            withUnsafeBytes(of: &little) { data.append(contentsOf: $0) }
        }
        ascii("RIFF")
        add(UInt32(36 + bytes.count))
        ascii("WAVEfmt ")
        add(UInt32(16))
        add(UInt16(1))
        add(UInt16(1))
        add(UInt32(rate))
        add(UInt32(rate * 2))
        add(UInt16(2))
        add(UInt16(16))
        ascii("data")
        add(UInt32(bytes.count))
        data.append(bytes)
        return data
    }
}

private actor StoryAudioCache {
    static let shared = StoryAudioCache()
    private let directory = URL.cachesDirectory.appending(path: "StoryAudio-v1", directoryHint: .isDirectory)
    private let limit = 96 * 1024 * 1024
    private var remaining = 0

    private func file(_ id: String, scope: String) -> URL {
        let digest = SHA256.hash(data: Data("\(scope)|\(id)".utf8)).map { String(format: "%02x", $0) }.joined()
        return directory.appendingPathComponent(digest)
    }

    func read(_ id: String, scope: String) -> StorySample? {
        let url = file(id, scope: scope)
        guard let data = try? Data(contentsOf: url),
              let sample = try? PropertyListDecoder().decode(StorySample.self, from: data), sample.valid else { return nil }
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path)
        return sample
    }

    private func makeSpace(for count: Int) throws {
        guard remaining < count else { return }
        let files = FileManager.default
        let keys: Set<URLResourceKey> = [.fileSizeKey, .contentModificationDateKey]
        let urls = try files.contentsOfDirectory(at: directory, includingPropertiesForKeys: Array(keys))
        let items = try urls.map { url in
            let values = try url.resourceValues(forKeys: keys)
            return (url: url, size: values.fileSize ?? 0, lastUsed: values.contentModificationDate ?? .distantPast)
        }
        remaining = limit - items.reduce(0) { $0 + $1.size }
        guard remaining < count else { return }
        for item in items.sorted(by: { $0.lastUsed < $1.lastUsed }) {
            try files.removeItem(at: item.url)
            remaining += item.size
            if remaining >= max(limit / 6, count) { break }
        }
    }

    func store(_ sample: StorySample, id: String, scope: String) {
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
                                                    attributes: [.protectionKey: FileProtectionType.complete])
            let data = try PropertyListEncoder().encode(sample)
            guard data.count <= limit else { return }
            try makeSpace(for: data.count)
            try data.write(to: file(id, scope: scope), options: [.atomic, .completeFileProtection])
            remaining -= data.count
        } catch {
            remaining = 0
        }
    }
}

private extension StoryViewState {
    var spokenEntries: [StoryLogEntry] {
        entries.filter { $0.channel == "scene" || $0.channel == "arrival" }
    }
}

private struct StoryClip: Sendable {
    let track: StoryTrack
    let audioID: String?

    static func script(_ room: StoryViewState, settings: StoryVoiceSettings, from start: StoryTrack? = nil,
                       after: String? = nil, fullEntry: Bool = false) -> [Self] {
        var entries = room.spokenEntries[...]
        if let after {
            guard let index = entries.firstIndex(where: { $0.id == after }) else { return [] }
            entries = entries[(index + 1)...]
        } else if let start {
            guard let index = entries.firstIndex(where: { $0.id == start.entryId }), let part = start.part,
                  entries[index].cues?.indices.contains(part) == true else { return [] }
            entries = entries[index...]
        }
        var result: [Self] = []
        for entry in entries {
            guard let cues = entry.cues else { continue }
            for (part, cue) in cues.enumerated() {
                let first = entry.id == start?.entryId
                if first && part < (start?.part ?? 0) { continue }
                if !(first && fullEntry) {
                    guard cue.speaker == "story" ? settings.narrate : settings.talk else { continue }
                }
                let track = StoryTrack(entryId: entry.id, part: part)
                result.append(Self(track: track, audioID: cue.audioIds?[settings.reader]))
            }
        }
        return result
    }

    static func queue(_ requested: [StoryTrack], room: StoryViewState, reader: String) -> [Self] {
        guard let first = requested.first else { return [] }
        if requested.count == 1, let target = first.target, first.entryId == nil, first.part == nil,
           room.voices?.contains(where: { $0.id == target }) == true {
            return [Self(track: first, audioID: nil)]
        }
        if let intro = room.prologue, first.entryId == intro.id {
            return (intro.cues ?? []).enumerated().map { part, cue in
                Self(track: StoryTrack(entryId: intro.id, part: part), audioID: cue.audioIds?[reader])
            }
        }
        let entries = Dictionary(uniqueKeysWithValues: room.spokenEntries.map { ($0.id, $0.cues ?? []) })
        return requested.compactMap { track in
            guard track.target == nil, let id = track.entryId, let part = track.part,
                  let cues = entries[id], cues.indices.contains(part) else { return nil }
            return Self(track: track, audioID: cues[part].audioIds?[reader])
        }
    }
}

@MainActor
final class StoryAudio: NSObject, AVAudioPlayerDelegate {
    typealias Prepared = (data: Data, voice: String)
    var changed: ((StoryPlayback) -> Void)?
    var keepRecordingSession = false
    private var ownsSession = false
    private var state = StoryPlayback()
    private var player: AVAudioPlayer?
    private var loading: Task<Void, Never>?
    private var ticking: Task<Void, Never>?
    private var clips: ArraySlice<StoryClip> = []
    private var queued = Set<StoryTrack>()
    private var warm: Task<Prepared, Error>?
    private var narrator = "night"
    private var rate: Float = 1
    private var serial = UUID()
    private var instance = ""
    private var owner = ""
    private var scope = ""
    private var client: InstantClient?
    private var bookmarkKey: String?
    private var fullEntryID: String?
    private var savedTime: Double = 0

    private func saveProgress(finished: Bool = false, at anchor: StoryTrack? = nil) {
        guard let bookmarkKey, let track = anchor ?? state.track else { return }
        let offset = finished ? 0 : (player?.currentTime ?? state.current)
        let mark = StoryBookmark(track: track, offset: offset, reader: narrator, finished: finished,
                                 fullEntry: !finished && fullEntryID == track.entryId)
        if let data = try? JSONEncoder().encode(mark) {
            UserDefaults.standard.set(data, forKey: bookmarkKey)
            savedTime = offset
        }
    }

    func receive(_ command: StoryIntent, room: StoryViewState, client: InstantClient, scope: String) {
        if let speed = command.rate, speed.isFinite {
            rate = min(1.5, max(0.75, speed))
            player?.rate = rate
        }
        if command.target == "stop" { stop(); return }
        guard room.me != nil, let requested = command.clips else { return }
        let sameRoom = room.id == instance && room.ownerId == owner && self.scope == scope
        if command.target == "append" {
            guard sameRoom, state.continuous, state.status != "failed", requested.allSatisfy({ $0.target == nil }) else { return }
            append(StoryClip.queue(requested, room: room, reader: narrator))
            return
        }
        guard command.target == "play" else { return }
        var reader = command.narrator == "clear" ? "clear" : "night"
        var selected: [StoryClip] = []
        var offset: Double = 0
        var completed: StoryTrack?
        var key: String?
        var fullEntry: String?
        if command.flag == true {
            guard requested.count <= 1, let settings = command.settings, settings.valid else { return }
            if sameRoom, state.continuous, command.resume == true, state.status != "failed" { return }
            reader = settings.reader
            let id = StoryBookmark.key(scope: scope, room: room)
            key = id
            if command.resume != true {
                fullEntry = requested.first?.entryId
                selected = StoryClip.script(room, settings: settings, from: requested.first, fullEntry: fullEntry != nil)
                guard !selected.isEmpty else { return }
            } else if sameRoom, !state.continuous, state.status == "playing" || state.status == "loading",
                      let current = state.track?.entryId {
                bookmarkKey = id
                fullEntryID = current
                state.continuous = true
                saveProgress()
                append(StoryClip.script(room, settings: settings, after: current))
                changed?(state)
                return
            } else if let after = command.after, let entry = room.spokenEntries.first(where: { $0.id == after }),
                      let last = entry.cues?.indices.last {
                completed = StoryTrack(entryId: after, part: last)
                selected = StoryClip.script(room, settings: settings, after: after)
            } else {
                if let mark = StoryBookmark.load(id) {
                    if mark.finished == true {
                        selected = StoryClip.script(room, settings: settings, after: mark.track.entryId)
                    } else {
                        if mark.fullEntry == true { fullEntry = mark.track.entryId }
                        selected = StoryClip.script(room, settings: settings, from: mark.track, fullEntry: mark.fullEntry == true)
                        if selected.first?.track == mark.track, mark.reader == reader { offset = mark.offset }
                    }
                }
                if selected.isEmpty { selected = StoryClip.script(room, settings: settings) }
            }
        } else {
            selected = StoryClip.queue(requested, room: room, reader: reader)
            guard !selected.isEmpty else { return }
        }
        reset()
        ReadAloudPlayer.shared.stop()
        VoiceNotePlayer.shared.stop()
        instance = room.id
        owner = room.ownerId
        self.scope = scope
        self.client = client
        narrator = reader
        bookmarkKey = key
        fullEntryID = fullEntry
        if let completed, selected.isEmpty { saveProgress(finished: true, at: completed) }
        clips = selected[...]
        queued = Set(selected.map(\.track))
        next(offset: offset)
    }

    private func append(_ fresh: [StoryClip]) {
        clips.append(contentsOf: fresh.filter { queued.insert($0.track).inserted })
        if state.status == "idle", !clips.isEmpty { next() }
        else { prefetch() }
    }

    func updateFilters(_ settings: StoryVoiceSettings, room: StoryViewState) {
        guard state.continuous, room.id == instance, room.ownerId == owner, settings.reader == narrator,
              let current = state.track?.entryId else { return }
        let prepared = clips.first?.track
        let remaining = clips.prefix { $0.track.entryId == current }
        clips = (Array(remaining) + StoryClip.script(room, settings: settings, after: current))[...]
        queued.formUnion(clips.map(\.track))
        if prepared != clips.first?.track {
            warm?.cancel()
            warm = nil
            prefetch()
        }
    }

    private func prefetch() {
        if state.status == "playing", warm == nil, let next = clips.first { warm = prepare(next) }
    }

    private func prepare(_ clip: StoryClip) -> Task<Prepared, Error> {
        let track = clip.track
        let request = StoryRequest(op: "voice", ownerId: owner, instanceId: instance, target: track.target,
                                   entryId: track.entryId, part: track.part, narrator: narrator)
        let api = client
        return Task.detached(priority: .userInitiated) { [scope] in
            guard let api else { throw CancellationError() }
            let cache = StoryAudioCache.shared
            let knownID = clip.audioID.flatMap { InstantClient.validStoryAudioID($0) ? $0 : nil }
            if let knownID, let sample = await cache.read(knownID, scope: scope) {
                return (sample.wave(), sample.voice)
            }
            try Task.checkCancellation()
            let data = try JSONEncoder().encode(request)
            let answer = try await api.storyPreview(data, speech: true)
            try Task.checkCancellation()
            let recording = try JSONDecoder().decode(StoryRecording.self, from: answer)
            let id = recording.audioId
            guard recording.rate == 24000, InstantClient.validStoryAudioID(id) else {
                throw InstantClientError.invalidResponse
            }
            if id != knownID, let sample = await cache.read(id, scope: scope) { return (sample.wave(), sample.voice) }
            let bytes = try await api.storyVoice(url: recording.url, audioID: id)
            try Task.checkCancellation()
            let sample = StorySample(bytes: bytes, voice: recording.voice)
            guard sample.valid else { throw InstantClientError.invalidResponse }
            await cache.store(sample, id: id, scope: scope)
            return (sample.wave(), sample.voice)
        }
    }

    private func next(offset: Double = 0) {
        guard let clip = clips.popFirst() else {
            guard bookmarkKey != nil else { stop(); return }
            saveProgress(finished: true)
            loading = nil
            ticking = nil
            clips = []
            release()
            state = StoryPlayback(continuous: true)
            changed?(state)
            return
        }
        let item = clip.track
        let token = UUID()
        serial = token
        let work = warm ?? prepare(clip)
        warm = nil
        state = StoryPlayback(status: "loading", track: item, current: offset, continuous: bookmarkKey != nil)
        saveProgress()
        changed?(state)
        loading = Task { [weak self] in
            do {
                let recording = try await withTaskCancellationHandler {
                    try await work.value
                } onCancel: { work.cancel() }
                guard let self, serial == token, !Task.isCancelled else { return }
                if !ownsSession && !keepRecordingSession {
                    try await AudioSessionQueue.run {
                        let session = AVAudioSession.sharedInstance()
                        try session.setCategory(.playback, mode: .spokenAudio)
                        try session.setActive(true)
                    }
                    ownsSession = true
                    guard serial == token, !Task.isCancelled else {
                        if state.status == "idle" { release() }
                        return
                    }
                }
                let player = try AVAudioPlayer(data: recording.data)
                self.player = player
                player.delegate = self
                player.enableRate = true
                player.rate = rate
                if offset > 0 && offset < player.duration { player.currentTime = offset }
                guard player.prepareToPlay(), player.play() else { throw InstantClientError.invalidResponse }
                state.status = "playing"
                state.current = player.currentTime
                state.duration = player.duration
                state.voice = recording.voice
                changed?(state)
                prefetch()
                ticking = Task { [weak self] in
                    while !Task.isCancelled {
                        do { try await Task.sleep(for: .seconds(1)) } catch { return }
                        guard let self, serial == token, let active = self.player else { return }
                        if state.status == "playing" {
                            state.current = active.currentTime
                            if !active.isPlaying && active.currentTime > 0 {
                                state.status = "paused"
                                changed?(state)
                            }
                            if state.continuous && (state.status == "paused" || state.current - savedTime >= 5) { saveProgress() }
                        }
                    }
                }
            } catch {
                guard let self, serial == token else { return }
                let code = (error as? StoryPreviewError)?.code ?? "voice_offline"
                failed(code)
            }
        }
    }

    nonisolated func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        let identity = ObjectIdentifier(player)
        Task { @MainActor [weak self] in
            guard let self, let current = self.player, ObjectIdentifier(current) == identity else { return }
            self.ticking?.cancel()
            guard flag else { self.failed("voice_offline"); return }
            self.player = nil
            self.next()
        }
    }

    nonisolated func audioPlayerDecodeErrorDidOccur(_ player: AVAudioPlayer, error: (any Error)?) {
        audioPlayerDidFinishPlaying(player, successfully: false)
    }

    private func release() {
        guard ownsSession else { return }
        ownsSession = false
        guard !keepRecordingSession else { return }
        AudioSessionQueue.queue.async {
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        }
    }

    func stop() {
        reset()
        changed?(state)
    }

    private func failed(_ code: String) {
        let failure = StoryPlayback(status: "failed", track: state.track, failure: code, continuous: state.continuous)
        reset()
        state = failure
        changed?(state)
    }

    private func reset() {
        saveProgress()
        bookmarkKey = nil
        fullEntryID = nil
        serial = UUID()
        ticking?.cancel()
        ticking = nil
        loading?.cancel()
        loading = nil
        warm?.cancel()
        warm = nil
        player?.stop()
        player = nil
        clips.removeAll()
        queued.removeAll()
        client = nil
        instance = ""
        scope = ""
        release()
        state = StoryPlayback()
    }
}

struct StoryVoiceSettings: Codable {
    var narrate = true
    var talk = true
    var reader = "night"
    var speed = 1.0

    private static let key = "story.voice.settings.v1"
    var valid: Bool {
        ["night", "clear"].contains(reader) && (0.75...1.5).contains(speed)
    }
    static var saved: StoryVoiceSettings {
        if let bytes = UserDefaults.standard.data(forKey: key),
           let value = try? JSONDecoder().decode(Self.self, from: bytes), value.valid { return value }
        return Self()
    }

    func save() {
        if let data = try? JSONEncoder().encode(self) { UserDefaults.standard.set(data, forKey: Self.key) }
    }
}
#endif
