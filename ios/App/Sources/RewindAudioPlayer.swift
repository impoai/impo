import AVFoundation
import InstantClient
import Observation
import UIKit

@MainActor @Observable
final class RewindAudioPlayer {
    enum Phase: Equatable { case idle, loading, ready, failed, unavailable }
    enum Target { case elapsed(TimeInterval), date(Date), paragraph(RewindParagraphTime) }
    typealias Position = RewindAudioTimeline.Position
    typealias Loader = @Sendable () async throws -> RewindAudioPlaylist

    static let rates: [Float] = [1, 1.5, 2]
    static let skip: TimeInterval = 15
    static let noAudioHere = String(localized: "There is no audio for this part.")
    static let skippedPart = String(localized: "Skipped a part that couldn't be played.")
    static let cannotPlay = String(localized: "This audio couldn't be played.")

    private(set) var phase = Phase.idle
    private(set) var playing = false
    private(set) var waiting = false
    private(set) var rate: Float = 1
    private(set) var timeline = RewindAudioTimeline.empty
    private(set) var elapsed: TimeInterval = 0
    private(set) var paragraphID: String?
    private(set) var following = true
    private(set) var notice: String?

    @ObservationIgnored private var load: Loader?
    @ObservationIgnored private var recording: @MainActor () -> Bool = { false }
    @ObservationIgnored private var times: [RewindParagraphTime] = []
    @ObservationIgnored private var freshUntil = Date.distantPast
    @ObservationIgnored private var player: AVQueuePlayer?
    @ObservationIgnored private var queued: [Entry] = []
    @ObservationIgnored private var timeObserver: Any?
    @ObservationIgnored private var currentObservation: NSKeyValueObservation?
    @ObservationIgnored private var controlObservation: NSKeyValueObservation?
    @ObservationIgnored private var backgroundObserver: NSObjectProtocol?
    @ObservationIgnored private var work: Task<Void, Never>?
    @ObservationIgnored private var renewal: Task<Void, Never>?
    @ObservationIgnored private var generation = 0
    @ObservationIgnored private var placing = 0
    @ObservationIgnored private var seeking = false
    @ObservationIgnored private var starting = false
    @ObservationIgnored private var cue: CMTime?
    @ObservationIgnored private var pending: (target: Target?, autoplay: Bool)?
    @ObservationIgnored private var chosen: String?
    @ObservationIgnored private var retried: String?
    @ObservationIgnored private var failures = 0
    @ObservationIgnored private var ownsSession = false

    private struct Entry {
        let index: Int
        let url: URL
        let item: AVPlayerItem
        let status: NSKeyValueObservation
        let observers: [NSObjectProtocol]
        var key: ObjectIdentifier { ObjectIdentifier(item) }
    }

    var canSeek: Bool { phase == .ready && !timeline.isEmpty }

    func open(times: [RewindParagraphTime], autoplay: Bool = false, recording: @escaping @MainActor () -> Bool, load: @escaping Loader) {
        self.times = times; self.recording = recording; self.load = load
        if phase == .idle { begin(autoplay ? .elapsed(0) : nil, autoplay: autoplay) }
    }

    func update(times: [RewindParagraphTime]) {
        guard times != self.times else { return }
        self.times = times
        if let paragraphID, !times.contains(where: { $0.id == paragraphID }) { self.paragraphID = nil; chosen = nil }
    }

    func show(at date: Date) {
        chosen = nil
        following = true
        let id = RewindParagraphTime.nearest(times, to: date)
        if id != paragraphID { paragraphID = id }
    }

    func follow() { following = true }

    func stopFollowing() {
        if following, paragraphID != nil { following = false }
    }

    func toggle() { if playing { pause() } else { play() } }

    func play() {
        guard phase != .unavailable else { return }
        guard phase != .failed else { retry(playing: true); return }
        retried = nil; failures = 0; notice = nil
        if canSeek, elapsed >= timeline.duration - 0.05 { begin(.elapsed(0), autoplay: true); return }
        guard phase == .ready, !expired, !seeking, let player, let head = queued.first, head.item === player.currentItem, head.item.status != .failed else {
            begin(.elapsed(elapsed), autoplay: true); return
        }
        generation += 1
        let token = generation
        work?.cancel()
        playing = true; starting = true
        ReadAloudPlayer.shared.stop()
        work = Task { [self] in
            await activateSession()
            guard token == generation else { return }
            starting = false
            guard playing else { return }
            player.defaultRate = rate
            player.play()
        }
    }

    func pause() {
        playing = false; waiting = false; starting = false
        player?.pause()
    }

    func play(paragraph id: String) {
        guard let time = times.first(where: { $0.id == id }) else { return }
        retried = nil; failures = 0; notice = nil
        chosen = id
        following = true
        if paragraphID != id { paragraphID = id }
        begin(.paragraph(time), autoplay: true)
    }

    func play(at date: Date) {
        retried = nil; failures = 0; notice = nil
        show(at: date)
        begin(.date(date), autoplay: true)
    }

    func seek(elapsed value: TimeInterval) {
        guard canSeek else { return }
        retried = nil; failures = 0; notice = nil; chosen = nil
        if value >= timeline.duration - 0.05 { finish(); return }
        begin(.elapsed(max(0, value)), autoplay: playing)
    }

    func skip(by seconds: TimeInterval) { seek(elapsed: elapsed + seconds) }

    func setRate(_ value: Float) {
        guard value != rate else { return }
        rate = value
        guard let player else { return }
        player.defaultRate = value
        if playing, player.timeControlStatus != .paused { player.rate = value }
    }

    func nextRate() {
        let index = Self.rates.firstIndex(of: rate) ?? 0
        setRate(Self.rates[(index + 1) % Self.rates.count])
    }

    func retry(playing wanted: Bool = false) {
        let kept = pending
        begin(kept?.target ?? (elapsed > 0 ? .elapsed(elapsed) : nil), autoplay: wanted || kept?.autoplay == true)
    }

    func close() {
        generation += 1; placing += 1
        work?.cancel(); work = nil
        renewal?.cancel(); renewal = nil
        playing = false; waiting = false; seeking = false; starting = false; cue = nil
        if phase == .loading { phase = .idle }
        clearQueue()
        if let player {
            player.pause()
            if let timeObserver { player.removeTimeObserver(timeObserver) }
        }
        timeObserver = nil
        currentObservation?.invalidate(); currentObservation = nil
        controlObservation?.invalidate(); controlObservation = nil
        if let backgroundObserver { NotificationCenter.default.removeObserver(backgroundObserver) }
        backgroundObserver = nil
        player = nil
        releaseSession()
    }

    private var expired: Bool { Date() >= freshUntil }

    private func begin(_ target: Target?, autoplay: Bool, refresh: Bool = false) {
        generation += 1
        let token = generation
        work?.cancel()
        pending = (target, autoplay)
        if autoplay {
            playing = true; starting = true
            ReadAloudPlayer.shared.stop()
        }
        let shape = timeline.segments.map(\.id)
        var anchor: Date?
        if case .elapsed(let value) = target { anchor = timeline.date(elapsed: value) }
        work = Task { [self] in
            if phase != .ready || refresh || expired {
                if phase != .ready { phase = .loading }
                let loaded = await fetch()
                guard token == generation else { return }
                guard loaded else { playing = false; waiting = false; starting = false; return }
            }
            pending = nil
            guard let target else { starting = false; return }
            var position = resolve(target)
            if case .elapsed = target, let anchor, shape != timeline.segments.map(\.id) { position = timeline.position(at: anchor) }
            guard let position else {
                playing = false; waiting = false; starting = false
                if case .elapsed = target { finish() } else { notice = Self.noAudioHere }
                return
            }
            if playing {
                await activateSession()
                guard token == generation else { return }
            }
            if playing || player != nil { place(position) } else { starting = false; settle(position) }
        }
    }

    private func resolve(_ target: Target) -> Position? {
        switch target {
        case .elapsed(let value): timeline.position(elapsed: value)
        case .date(let date): timeline.position(at: date)
        case .paragraph(let time): timeline.position(for: time)
        }
    }

    private func fetch(quiet: Bool = false) async -> Bool {
        guard let load else {
            if !quiet { phase = .failed }
            return false
        }
        let token = generation
        do {
            let playlist = try await load()
            guard token == generation, !Task.isCancelled else { return false }
            let next = RewindAudioTimeline(playlist.segments)
            guard !next.isEmpty else { lose(); return false }
            let now = Date()
            freshUntil = max((playlist.expiresAt ?? now.addingTimeInterval(3600)).addingTimeInterval(-60), now.addingTimeInterval(300))
            if next != timeline { timeline = next }
            if phase != .ready { phase = .ready }
            return true
        } catch {
            guard token == generation, !Task.isCancelled, !(error is CancellationError) else { return false }
            if RewindAudioPlaylist.isUnavailable(error) { lose() } else if !quiet { phase = .failed }
            return false
        }
    }

    private func lose() {
        playing = false; waiting = false; seeking = false; starting = false
        player?.pause()
        clearQueue()
        phase = .unavailable
    }

    private func makePlayer() -> AVQueuePlayer {
        if let player { return player }
        let player = AVQueuePlayer()
        player.automaticallyWaitsToMinimizeStalling = true
        player.defaultRate = rate
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 4), queue: .main) { [weak self] time in
            MainActor.assumeIsolated { self?.tick(time) }
        }
        currentObservation = player.observe(\.currentItem, options: [.new]) { [weak self] player, _ in
            let key = player.currentItem.map { ObjectIdentifier($0) }
            Task { @MainActor in self?.advanced(to: key) }
        }
        controlObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in self?.controlChanged() }
        }
        backgroundObserver = NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.pause() }
        }
        self.player = player
        return player
    }

    private func entry(_ index: Int) -> Entry {
        let segment = timeline.segments[index]
        let item = AVPlayerItem(asset: AVURLAsset(url: segment.url, options: [AVURLAssetOverrideMIMETypeKey: Self.mime(segment.mimeType)]))
        item.audioTimePitchAlgorithm = .timeDomain
        let key = ObjectIdentifier(item)
        let status = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            let status = item.status
            Task { @MainActor in self?.statusChanged(key, status) }
        }
        let center = NotificationCenter.default
        let ended = center.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: item, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.ended(key) }
        }
        let broke = center.addObserver(forName: AVPlayerItem.failedToPlayToEndTimeNotification, object: item, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.failed(key) }
        }
        return Entry(index: index, url: segment.url, item: item, status: status, observers: [ended, broke])
    }

    static func mime(_ type: String) -> String {
        switch type.lowercased() {
        case "audio/m4a", "audio/x-m4a": "audio/mp4"
        case "audio/x-wav", "audio/wave": "audio/wav"
        default: type.lowercased()
        }
    }

    private func release(_ entry: Entry) {
        entry.status.invalidate()
        entry.observers.forEach(NotificationCenter.default.removeObserver)
    }

    private func clearQueue() {
        queued.forEach(release)
        queued = []
        cue = nil
        player?.removeAllItems()
    }

    private func place(_ position: Position) {
        guard timeline.segments.indices.contains(position.segment) else { return }
        let player = makePlayer()
        let segment = timeline.segments[position.segment]
        placing += 1
        let token = placing
        seeking = true
        waiting = playing
        let time = CMTime(seconds: max(0, position.offset), preferredTimescale: 600)
        if let head = queued.first, head.index == position.segment, head.url == segment.url, head.item === player.currentItem, head.item.status == .readyToPlay {
            cue = nil
            if let next = queued.dropFirst().first, !(timeline.segments.indices.contains(next.index) && timeline.segments[next.index].url == next.url) {
                player.remove(next.item); release(next)
                queued = [head]
            }
            player.seek(to: time, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
                Task { @MainActor in self?.sought(token) }
            }
            enqueueNext()
        } else {
            player.pause()
            clearQueue()
            let head = entry(position.segment)
            queued = [head]
            cue = position.offset > 0.05 ? time : nil
            player.insert(head.item, after: nil)
            enqueueNext()
            if cue == nil { sought(token) }
        }
        settle(position)
    }

    private func settle(_ position: Position) {
        let value = timeline.elapsed(at: position)
        if value != elapsed { elapsed = value }
        mark(timeline.date(at: position))
    }

    private func sought(_ token: Int) {
        guard token == placing else { return }
        seeking = false; starting = false
        guard let player else { return }
        guard playing else { waiting = false; return }
        player.defaultRate = rate
        player.play()
        if player.timeControlStatus == .playing { waiting = false }
    }

    private func enqueueNext() {
        guard player != nil, let last = queued.last, queued.count < 2, last.index + 1 < timeline.segments.count else { return }
        guard !expired else { renew(); return }
        append(last.index + 1)
    }

    private func append(_ index: Int) {
        guard let player, let last = queued.last, queued.count < 2, timeline.segments.indices.contains(index) else { return }
        let next = entry(index)
        queued.append(next)
        player.insert(next.item, after: last.item)
    }

    private func renew() {
        guard renewal == nil else { return }
        let token = generation
        let old = timeline
        renewal = Task { [self] in
            let loaded = await fetch(quiet: true)
            renewal = nil
            guard loaded, token == generation, let head = queued.first else { return }
            guard old.segments.map(\.id) == timeline.segments.map(\.id) else {
                let offset = head.item.currentTime()
                let date = old.date(at: Position(segment: head.index, offset: offset.isNumeric ? offset.seconds : 0))
                clearQueue()
                if let date { begin(.date(date), autoplay: playing) }
                return
            }
            append(head.index + 1)
        }
    }

    private func tick(_ time: CMTime) {
        guard !seeking, let player, let head = queued.first, head.item === player.currentItem, time.isNumeric else { return }
        if waiting, player.timeControlStatus == .playing { waiting = false }
        settle(Position(segment: head.index, offset: time.seconds))
    }

    private func mark(_ date: Date?) {
        guard let date else { return }
        let id = RewindParagraphTime.current(times, at: date, chosen: chosen)
        if id != chosen { chosen = nil }
        if id != paragraphID { paragraphID = id }
    }

    private func advanced(to key: ObjectIdentifier?) {
        guard let key, let at = queued.firstIndex(where: { $0.key == key }), at > 0 else { return }
        if queued[0].item.status == .failed { failed(queued[0].key); return }
        queued[..<at].forEach(release)
        queued.removeFirst(at)
        enqueueNext()
    }

    private func controlChanged() {
        guard let player else { return }
        switch player.timeControlStatus {
        case .playing: if waiting { waiting = false }
        case .waitingToPlayAtSpecifiedRate: if playing, !waiting { waiting = true }
        case .paused:
            guard playing, !seeking, !starting, let head = queued.first, head.item === player.currentItem, head.item.status == .readyToPlay else { return }
            playing = false; waiting = false
        @unknown default: break
        }
    }

    private func statusChanged(_ key: ObjectIdentifier, _ status: AVPlayerItem.Status) {
        if status == .failed { failed(key); return }
        guard status == .readyToPlay, let player, let head = queued.first, head.key == key, let time = cue else { return }
        cue = nil
        let token = placing
        player.seek(to: time, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
            Task { @MainActor in self?.sought(token) }
        }
    }

    private func ended(_ key: ObjectIdentifier) {
        guard let head = queued.first, head.key == key else { return }
        retried = nil; failures = 0
        guard queued.count == 1 else { return }
        if head.index + 1 < timeline.segments.count {
            place(Position(segment: head.index + 1, offset: 0))
        } else {
            finish()
        }
    }

    private func failed(_ key: ObjectIdentifier) {
        guard let at = queued.firstIndex(where: { $0.key == key }) else { return }
        let entry = queued[at]
        guard at == 0 else {
            player?.remove(entry.item)
            release(entry)
            queued.remove(at: at)
            if player?.currentItem == nil, queued.first?.item.status != .failed { place(Position(segment: entry.index, offset: 0)) }
            return
        }
        let time = entry.item.currentTime()
        let position = Position(segment: entry.index, offset: time.isNumeric ? max(0, time.seconds) : 0)
        guard timeline.segments.indices.contains(entry.index) else { return }
        let segment = timeline.segments[entry.index]
        clearQueue()
        guard retried == segment.id else {
            retried = segment.id
            if let date = timeline.date(at: position) { begin(.date(date), autoplay: playing, refresh: true) }
            return
        }
        retried = nil; failures += 1
        guard failures < 3, entry.index + 1 < timeline.segments.count else {
            playing = false; waiting = false; seeking = false; starting = false
            player?.pause()
            notice = Self.cannotPlay
            return
        }
        notice = Self.skippedPart
        place(Position(segment: entry.index + 1, offset: 0))
    }

    private func finish() {
        playing = false; waiting = false; seeking = false; starting = false
        player?.pause()
        clearQueue()
        if elapsed != timeline.duration { elapsed = timeline.duration }
    }

    private func activateSession() async {
        guard !ownsSession, !recording() else { return }
        do {
            try await AudioSessionQueue.run {
                let session = AVAudioSession.sharedInstance()
                try session.setCategory(.playback, mode: .spokenAudio)
                try session.setActive(true)
            }
            ownsSession = true
        } catch {}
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
}
