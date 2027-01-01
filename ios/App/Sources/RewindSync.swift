import Foundation
import InstantClient

extension RewindLibrary {
    func grant(_ purpose: DeviceRewindPurpose, for record: LocalRewind) {
        guard purpose == .audio, current(), entry(record.id) === record, !record.damaged, record.header.complete, !record.clips.isEmpty,
              client != nil, client?.ownerID == nil, !record.deleted else { return }
        guard !record.jobs.contains(where: { $0.purpose == .audio && $0.phase != .cleared }) else { return }
        guard freezing.insert(record.id).inserted else { return }
        let id = record.id, archive = record.archive, clips = record.clips
        let token = generation
        Task {
            defer { if generation == token { freezing.remove(id) } }
            do {
                let next = try await Task.detached(priority: .utility) {
                    try RewindGrant.seal(purpose, clips: clips, archive: archive, id: id)
                }.value
                var saved = false
                defer {
                    if !saved {
                        for job in next {
                            try? FileManager.default.removeItem(at: archive.directory(id).appendingPathComponent(job.id + ".parts"))
                        }
                    }
                }
                guard current(), token == generation, entry(id) === record, !record.deleted else { return }
                let jobs = record.jobs
                try record.change { $0.frozen = true }
                try record.saveJobs(jobs + next)
                saved = true
                sync()
            } catch {
                if token == generation { storageIssue() }
            }
        }
    }

    func revoke(_ purpose: DeviceRewindPurpose, for record: LocalRewind) {
        guard current(), entry(record.id) === record else { return }
        cancelCloud()
        do {
            var jobs = record.jobs
            for i in jobs.indices where jobs[i].purpose == purpose && jobs[i].phase != .cleared {
                jobs[i].phase = .removing
                jobs[i].retryAt = nil
                jobs[i].failures = 0
            }
            try record.saveJobs(jobs)
            sync()
        } catch { storageIssue() }
    }

    func retryCloud(_ record: LocalRewind, purpose: DeviceRewindPurpose, removalOnly: Bool = false) {
        guard current(), entry(record.id) === record else { return }
        cancelCloud()
        do {
            var jobs = record.jobs
            for index in jobs.indices where jobs[index].purpose == purpose && jobs[index].active {
                if removalOnly && jobs[index].phase != .removing { continue }
                jobs[index].retryAt = nil
                jobs[index].failures = 0
            }
            try record.saveJobs(jobs)
            sync()
        } catch { storageIssue() }
    }

    func withdrawSummaries() {
        guard current() else { return }
        cancelCloud()
        for record in records {
            var jobs = record.jobs
            var changed = false
            for index in jobs.indices where jobs[index].purpose == .summary && jobs[index].phase != .cleared {
                jobs[index].phase = .removing
                jobs[index].retryAt = nil
                changed = true
            }
            if changed {
                do { try record.saveJobs(jobs) }
                catch { storageIssue() }
            }
        }
        sync()
    }

    func cancelCloud() {
        cloudToken = UUID()
        cloudTask?.cancel()
        cloudTask = nil
    }

    func sync() {
        guard current(), loaded, client?.ownerID == nil, client != nil, cloudTask == nil else { return }
        guard !pendingCleanup.isEmpty || records.contains(where: { $0.jobs.contains(where: \.active) }) else { return }
        let taskID = UUID()
        cloudToken = taskID
        cloudTask = Task { [weak self] in
            guard let self else { return }
            defer { if self.cloudToken == taskID { self.cloudTask = nil } }
            var verified = Date.distantPast
            var summaryConsent = false
            var cache = [RewindGrant.Piece]()
            var cachedID: String?
            while self.valid(taskID), let archive = self.archive, let client = self.client, client.ownerID == nil {
                if let removal = self.pendingCleanup.first, self.retryCleanup <= Date() {
                    do {
                        try await client.deleteDeviceCopy(id: removal.id, purpose: removal.purpose)
                        guard self.valid(taskID) else { return }
                        try archive.completeRemoval(removal)
                        self.pendingCleanup.removeFirst()
                        self.failedCleanup = false
                    } catch {
                        guard self.valid(taskID) else { return }
                        if let api = error as? InstantAPIError, api.statusCode == 410,
                           (try? archive.completeRemoval(removal)) != nil {
                            self.pendingCleanup.removeFirst()
                            continue
                        }
                        self.failedCleanup = true
                        self.retryCleanup = Date().addingTimeInterval(60)
                    }
                    continue
                }
                let queue = self.records.flatMap { record in
                    record.jobs.filter { $0.active && (!$0.generating || self.aiConsent() != nil) }.map { (record, $0) }
                }
                let due = queue.filter { ($0.1.retryAt ?? .distantPast) <= Date() }
                guard let (record, original) = due.first(where: { $0.1.phase == .removing }) ?? due.first else {
                    var times = queue.compactMap { $0.1.retryAt }
                    if !self.pendingCleanup.isEmpty { times.append(self.retryCleanup) }
                    guard let wake = times.min() else { break }
                    try? await Task.sleep(for: .seconds(max(0.2, min(3, wake.timeIntervalSinceNow))))
                    continue
                }
                var job = original
                job.retryAt = nil
                job.waitingForResult = nil
                do {
                    if job.phase != .removing && verified < Date() {
                        let profile = try await client.profile()
                        guard self.valid(taskID) else { return }
                        job.waitingForSupport = !profile.deviceTranscription
                        guard profile.deviceTranscription else { throw URLError(.resourceUnavailable) }
                        summaryConsent = profile.aiConsent == true
                        verified = Date().addingTimeInterval(300)
                    }
                    job.waitingForSupport = nil
                    if job.generating {
                        guard let allowed = self.aiConsent() else { continue }
                        if !summaryConsent || !allowed { job.phase = .removing }
                    }
                    if (job.phase == .ending || job.phase == .delivering) && cachedID != job.id {
                        let file = archive.directory(record.id).appendingPathComponent(job.id + ".parts")
                        cache = try await Task.detached(priority: .utility) {
                            try JSONDecoder().decode([RewindGrant.Piece].self, from: Data(contentsOf: file))
                        }.value
                        guard self.valid(taskID) else { return }
                        guard cache.count == job.count else { throw InstantClientError.invalidResponse }
                        cachedID = job.id
                    }
                    if job.generating && self.aiConsent() != true { continue }
                    switch job.phase {
                    case .registering:
                        _ = try await client.startDeviceEchoSession(id: job.id, startedAt: job.first, endedAt: job.last,
                            timeZone: record.header.timeZone, fromWatch: record.header.watch, purpose: job.purpose)
                        job.phase = .ending
                    case .ending:
                        let result = try await client.endDeviceEchoSession(id: job.id, endedAt: job.last, reason: .manual, parts: cache.map(\.part))
                        guard result.id == job.id else { throw InstantClientError.invalidResponse }
                        job.phase = .delivering
                    case .delivering:
                        guard cache.indices.contains(job.sent) else { throw InstantClientError.invalidResponse }
                        try await job.deliver(cache[job.sent], archive: archive, record: record.id, client: client)
                        job.sent += 1
                        if job.sent == job.count {
                            job.phase = .processing
                            job.retryAt = Date().addingTimeInterval(3)
                        }
                    case .processing:
                        let result = try await client.echoSession(id: job.id, transcription: false)
                        guard result.id == job.id, result.transcriptionRoute == "device" else { throw InstantClientError.invalidResponse }
                        switch result.status {
                        case "summarized" where job.purpose == .summary:
                            job.title = result.title
                            job.summary = result.summary
                            if result.transcriptionIncomplete == true || job.savedSummary == nil { job.summaryPartial = true }
                            job.phase = .removing
                        case "empty" where job.purpose == .audio && result.audioAvailable == true:
                            job.phase = .done
                        case "failed", "empty", "summarized": job.phase = .failed
                        default:
                            job.waitingForResult = true
                            job.backoff()
                        }
                    case .removing:
                        try await client.deleteDeviceCopy(id: job.id, purpose: job.purpose)
                        job.phase = .cleared
                    default: return
                    }
                    if job.retryAt == nil { job.failures = 0 }
                } catch {
                    guard self.valid(taskID) else { return }
                    let api = error as? InstantAPIError
                    var status = api?.statusCode ?? 0
                    if case InstantClientError.unexpectedHTTPStatus(let code) = error { status = code }
                    let terminal = [400, 403, 404, 409, 410, 413, 422].contains(status) && api?.code != "upload_incomplete"
                    if status == 410 { job.phase = .cleared }
                    else if api?.code == "ai_consent_required" && job.purpose == .summary {
                        job.phase = .removing
                        job.backoff()
                    }
                    else if job.phase != .removing && (terminal || error is DecodingError || error is CocoaError || job.invalidResponse(error)) {
                        job.phase = .failed
                    } else { job.backoff() }
                }
                if job.purpose == .summary && job.phase == .failed {
                    job.phase = .removing
                    job.summaryPartial = true
                    job.retryAt = nil
                }
                guard self.valid(taskID), self.entry(record.id) === record, !record.deleted else { return }
                do { try record.replace(job) }
                catch { self.storageIssue(); return }
                await Task.yield()
            }
        }
    }

    private func valid(_ id: UUID) -> Bool { cloudToken == id && current() && !Task.isCancelled }
}

private extension RewindGrant {
    func invalidResponse(_ error: Error) -> Bool {
        if case InstantClientError.invalidResponse = error { return purpose == .summary }
        return false
    }

    mutating func backoff() {
        failures = min(failures + 1, 8)
        retryAt = Date().addingTimeInterval(min(300, 3 * pow(2, Double(failures - 1))))
    }
}
