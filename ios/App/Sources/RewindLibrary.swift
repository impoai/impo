import AVFoundation
import Foundation
import InstantClient
import Observation
import UIKit

@MainActor @Observable
final class RewindLibrary {
    let automatic = RewindAutomatic()
    private(set) var archive: RewindArchive?
    private(set) var records: [LocalRewind] = []
    private(set) var loaded = false
    private(set) var restoreFailed = false
    private(set) var language = ""
    private(set) var languages: [String] = []
    private(set) var engine: RewindSpeech.Engine?
    private(set) var model: RewindSpeech.State = .checking
    private(set) var loadingModel = false
    private(set) var saving: String?
    var issue: String?
    var client: InstantClient?
    @ObservationIgnored var personalNotesAllowed: @MainActor () -> Bool = { false }
    @ObservationIgnored var aiConsent: @MainActor () -> Bool? = { nil }
    var current: @MainActor () -> Bool = { false }
    var pendingCleanup: [RewindRemoval] = []
    var freezing: Set<String> = []
    var cloudTask: Task<Void, Never>?
    var cloudToken = UUID()
    var generation = UUID()
    var playing: RewindPlayback?
    var failedCleanup = false
    var retryCleanup = Date.distantPast
    @ObservationIgnored private var speechLease = UIBackgroundTaskIdentifier.invalid
    @ObservationIgnored private var leaseToken = UUID()
    @ObservationIgnored private var speech: Task<Void, Never>?
    @ObservationIgnored private var drainingSpeech: Task<Void, Never>?
    @ObservationIgnored private var assets: Task<Void, Never>?
    @ObservationIgnored private var restore: Task<Void, Never>?
    @ObservationIgnored private var speechToken = UUID()
    @ObservationIgnored private var assetToken = UUID()
    @ObservationIgnored private var restoreDisk: Task<([RewindSnapshot], Bool), Error>?
    @ObservationIgnored private var scope: String?
    @ObservationIgnored private var authorization: String?

    func configure(scope: String?, base: URL?, client: InstantClient?, authorization: String?,
                   after stop: Task<Void, Never>?, current: @escaping @MainActor () -> Bool) {
        self.current = current
        self.client = client
        guard scope != self.scope || authorization != self.authorization || restoreFailed else { return }
        self.scope = scope
        self.authorization = authorization
        generation = UUID()
        automatic.reset()
        playing?.stop()
        playing = nil
        cancelSpeech()
        cancelCloud()
        assets?.cancel()
        assets = nil
        assetToken = UUID()
        let previous = restore
        restoreDisk?.cancel()
        restore?.cancel()
        archive = nil
        records = []
        pendingCleanup = []
        freezing = []
        saving = nil
        loaded = false
        restoreFailed = false
        issue = nil
        failedCleanup = false
        retryCleanup = .distantPast
        language = ""
        engine = nil
        model = .checking
        loadingModel = false
        let token = generation
        restore = Task { [weak self] in
            await previous?.value
            await stop?.value
            guard let self, !Task.isCancelled, self.generation == token, let scope, current() else { return }
            do {
                let archive = try RewindArchive(scope: scope, base: base)
                self.archive = archive
                self.language = UserDefaults.standard.string(forKey: archive.languageKey) ?? Locale.preferredLanguages.first ?? "en-US"
                self.refreshModel()
                let task = Task.detached(priority: .utility) { try archive.load() }
                self.restoreDisk = task
                let (snapshots, damaged) = try await task.value
                guard self.generation == token, current(), !Task.isCancelled else { return }
                self.restoreDisk = nil
                self.records = snapshots.map { snapshot in
                    let record = LocalRewind(snapshot, in: archive)
                    do { record.jobs = try archive.restoreJobs(record.id) }
                    catch { record.damaged = true; self.storageIssue() }
                    do { try record.restoreDelivery() }
                    catch { self.storageIssue() }
                    return record
                }
                self.loaded = true
                self.automatic.bind(self, archive: archive)
                if damaged { self.storageIssue() }
                self.transcribe()
                self.pendingCleanup = try archive.removals()
                if self.aiConsent() == false { self.withdrawSummaries() }
                self.sync()
            } catch {
                if !Task.isCancelled && self.generation == token {
                    self.restoreFailed = !self.loaded
                    self.storageIssue()
                }
            }
        }
    }

    func waitForRestore() async { await restore?.value }
    func storageIssue() { issue = String(localized: "Couldn’t save this Rewind. Check iPhone storage.") }

    func select(_ value: String) {
        guard let archive, !loadingModel, current() else { return }
        language = value
        UserDefaults.standard.set(value, forKey: archive.languageKey)
        refreshModel()
    }

    func refreshModel(install: Bool = false, tiny: Bool = false) {
        guard archive != nil, !loadingModel, current() else { return }
        assets?.cancel()
        assetToken = UUID()
        let token = assetToken
        let language = language
        loadingModel = install
        engine = nil
        model = install ? .downloading : .checking
        assets = Task { [weak self] in
            let options = await RewindSpeech.languages()
            guard let self, !Task.isCancelled, self.assetToken == token else { return }
            self.languages = options
            repeat {
                let plan = tiny
                    ? await RewindSpeech.tinyPlan(language, install: self.loadingModel)
                    : await RewindSpeech.plan(language, install: self.loadingModel)
                guard !Task.isCancelled, self.assetToken == token else { return }
                self.engine = plan.engine
                let state = plan.state
                self.model = state
                self.loadingModel = false
                if state == .ready {
                    for record in self.records where record.header.language == language { record.unavailable = nil }
                    self.transcribe()
                }
                if state != .downloading { break }
                try? await Task.sleep(for: .seconds(5))
            } while !Task.isCancelled
        }
    }

    func start(_ id: String, at date: Date, continuing: Bool, grant: String? = nil) throws -> LocalRewind {
        guard loaded, current(), let archive else { throw CocoaError(.fileWriteUnknown) }
        try RewindArchive.checkCapacity(archive.root)
        playing?.stop()
        if continuing {
            guard let record = entry(id), !record.header.watch, !record.header.frozen, record.header.noteGrant == nil, !freezing.contains(id),
                  record.jobs.isEmpty, record.header.complete else { throw CocoaError(.fileWriteNoPermission) }
            try record.change { $0.end = nil; $0.interrupted = false }
            return record
        }
        issue = nil
        let header = RewindHeader(id: id, start: date, timeZone: TimeZone.current.identifier, watch: false, language: language, noteGrant: grant == automatic.captureGrant ? grant : nil)
        try archive.create(header)
        let record = add(header, archive: archive)
        if header.noteGrant != nil { automatic.wake() }
        return record
    }

    func add(_ header: RewindHeader, archive: RewindArchive) -> LocalRewind {
        let record = LocalRewind(.init(header: header, clips: []), in: archive)
        records.insert(record, at: records.firstIndex { $0.header.start < header.start } ?? records.count)
        return record
    }

    func entry(_ id: String) -> LocalRewind? { records.first { $0.id == id } }

    func capture(_ id: String) throws -> ListeningStore {
        guard let record = entry(id), current(), !record.header.watch, record.header.end == nil else { throw CancellationError() }
        var store = record.audio
        store.sessionId = id
        store.onLocalPart = { [weak self, weak record] part in
            Task { @MainActor in
                guard let self, let record, self.current(), self.entry(id) === record else { return }
                record.insert(part)
                self.transcribe()
            }
        }
        return store
    }

    func finish(_ id: String, at date: Date, interrupted: Bool, after stop: Task<Void, Never>?) -> Task<Void, Never>? {
        guard let record = entry(id) else { return nil }
        saving = id
        if record.header.noteGrant != nil { automatic.wake(flushing: true) }
        return Task {
            await stop?.value
            guard !record.deleted else { return }
            do {
                let disk = record.audio
                let parts = try await Task.detached(priority: .utility) { try disk.recordings() }.value
                let known = Set(record.clips.map(\.id))
                for part in parts where part.ready && !known.contains(part.id) { record.insert(part) }
                if parts.contains(where: { !$0.ready }) { record.damaged = true }
                try record.change { $0.end = date; $0.interrupted = interrupted }
            } catch {
                if self.entry(id) === record { storageIssue() }
            }
            guard self.entry(id) === record else { return }
            saving = nil
            transcribe()
            if record.header.noteGrant != nil { automatic.wake(flushing: true) }
        }
    }

    func retry(_ record: LocalRewind) {
        guard current(), entry(record.id) === record, record.recognizing == nil, !freezing.contains(record.id), record.failed || record.pending else { return }
        do {
            try record.retry(language: language)
            refreshModel()
            transcribe()
        } catch { storageIssue() }
    }

    func resume() {
        endSpeechLease()
        automatic.refresh()
        guard loaded && current() else { return }
        for record in records { record.unavailable = nil }
        refreshModel()
        transcribe()
        sync()
    }

    func protectPendingSpeech() {
        guard speech != nil, speechLease == .invalid else { return }
        let token = UUID()
        leaseToken = token
        speechLease = UIApplication.shared.beginBackgroundTask(withName: "Rewind transcription") { [weak self] in
            Task { @MainActor in
                guard let self, self.leaseToken == token else { return }
                self.cancelSpeech()
            }
        }
    }

    private func endSpeechLease() {
        leaseToken = UUID()
        if speechLease != .invalid { UIApplication.shared.endBackgroundTask(speechLease) }
        speechLease = .invalid
    }

    private func cancelSpeech() {
        endSpeechLease()
        speechToken = UUID()
        if let speech {
            speech.cancel()
            drainingSpeech = speech
            self.speech = nil
        }
        for record in records { record.recognizing = nil }
    }

    func transcribe() {
        guard speech == nil, loaded, current(), records.contains(where: { $0.pending && $0.unavailable == nil }) else { return }
        let token = speechToken
        let previous = drainingSpeech
        drainingSpeech = nil
        speech = Task { [weak self] in
            await previous?.value
            guard let self, self.speechToken == token else { return }
            defer {
                if self.speechToken == token {
                    self.speech = nil
                    self.endSpeechLease()
                }
            }
            if UIApplication.shared.applicationState == .background { self.protectPendingSpeech() }
            while !Task.isCancelled, self.current(), self.speechToken == token,
                  let record = self.records.first(where: { $0.unavailable == nil && $0.pending }),
                  let clip = record.clips.first(where: \.pending) {
                if ProcessInfo.processInfo.thermalState.rawValue >= ProcessInfo.ThermalState.serious.rawValue {
                    record.unavailable = .cooling
                    try? await Task.sleep(for: .seconds(30))
                    if record.unavailable == .cooling { record.unavailable = nil }
                    continue
                }
                let language = record.header.language
                record.recognizing = clip.id
                defer {
                    if self.speechToken == token {
                        record.recognizing = nil
                        if record.header.noteGrant != nil { self.automatic.wake(flushing: record.header.end != nil) }
                    }
                }
                let result: RewindText
                do {
                    result = try await RewindSpeech.recognize(record.audio.audioURL(clip.id), language: language)
                } catch let state as RewindSpeech.State {
                    guard !Task.isCancelled, self.speechToken == token else { break }
                    record.unavailable = state == .ready ? nil : state
                    continue
                } catch {
                    guard !Task.isCancelled else { break }
                    result = RewindText(language: clip.result?.language ?? language, text: clip.result?.text, failed: true)
                }
                guard !Task.isCancelled, self.current(), self.speechToken == token, !record.deleted else { break }
                do { try record.setText(result, for: clip.id) }
                catch { self.storageIssue(); break }
                await Task.yield()
            }
        }
    }

    func remove(_ record: LocalRewind, keepSyncedAudio: Bool = false) {
        guard current(), entry(record.id) === record, record.header.end != nil || record.header.watch,
              saving != record.id, !freezing.contains(record.id) else { return }
        let archive = record.archive
        let removals = record.jobs.filter {
            $0.phase != .cleared && !(keepSyncedAudio && $0.phase == .done && $0.purpose == .audio)
        }.map(\.removal)
        do {
            if record.header.noteGrant != nil { try automatic.remove(record.id) }
            try archive.write(removals, to: archive.marker(record.id))
            record.deleted = true
            if playing?.record === record { playing?.stop() }
            if record.recognizing != nil { cancelSpeech() }
            cancelCloud()
            pendingCleanup += removals
            records.removeAll { $0 === record }
            sync()
            transcribe()
            try FileManager.default.removeItem(at: archive.directory(record.id))
        } catch { storageIssue() }
    }
}
