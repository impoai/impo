import CryptoKit
import Foundation
import InstantClient

struct RewindRemoval: Codable, Sendable, Equatable {
    let id: String
    let purpose: DeviceRewindPurpose
}

struct RewindGrant: Codable, Sendable, Identifiable {
    enum Phase: String, Codable, Sendable { case registering, ending, delivering, processing, done, failed, removing, cleared }
    struct Piece: Codable, Sendable {
        let clip: String
        let part: DeviceTranscriptPart
        let segment: String
        let digest: String?
        let transcript: DeviceTranscript?
    }
    let id: String
    let purpose: DeviceRewindPurpose
    let first: Date
    let last: Date
    let count: Int
    var phase: Phase = .registering
    var sent = 0
    var title: String?
    var summary: String?
    var summaryBatch: String?
    var summaryPartial: Bool?
    var savedSummary: String? {
        guard let summary, !summary.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return summary
    }
    var generating: Bool { purpose == .summary && active && phase != .removing }
    var retryAt: Date?
    var failures = 0
    var waitingForSupport: Bool?
    var waitingForResult: Bool?
    var removal: RewindRemoval { RewindRemoval(id: id, purpose: purpose) }
    var active: Bool { phase != .done && phase != .cleared && phase != .failed }

    static func seal(_ purpose: DeviceRewindPurpose, clips: [RewindClip], archive: RewindArchive, id: String) throws -> [Self] {
        let directory = archive.directory(id)
        let batch = purpose == .summary ? UUID().uuidString.lowercased() : nil
        let partial = purpose == .summary && clips.contains(where: \.failed)
        var jobs = [Self]()
        var completed = false
        defer {
            if !completed {
                for job in jobs {
                    try? FileManager.default.removeItem(at: directory.appendingPathComponent(job.id + ".parts"))
                }
            }
        }
        var pieces = [Piece]()
        var units = 0
        var first = Date.distantFuture
        var last = Date.distantPast
        func close() throws {
            guard !pieces.isEmpty else { return }
            var job = Self(id: UUID().uuidString.lowercased(), purpose: purpose, first: first, last: last, count: pieces.count)
            job.summaryBatch = batch
            if partial { job.summaryPartial = true }
            try archive.write(pieces, to: directory.appendingPathComponent(job.id + ".parts"))
            jobs.append(job)
            pieces.removeAll()
            first = .distantFuture
            last = .distantPast
            units = 0
        }
        for clip in clips {
            try Task.checkCancellation()
            let start = clip.audio.startedAt
            let end = max(clip.audio.endedAt, start.addingTimeInterval(0.002))
            guard clip.audio.ready, clip.seconds <= 301 else { throw InstantClientError.invalidResponse }
            let chunks: [[String]]
            var digest: String?
            switch purpose {
            case .audio:
                let bytes = try Data(contentsOf: archive.audio(id).audioURL(clip.id))
                guard !bytes.isEmpty, bytes.count <= 1_048_576 else { throw ListeningBatchError.recordingTooLarge }
                digest = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
                chunks = [[]]
            case .summary:
                guard !clip.pending else { throw InstantClientError.invalidResponse }
                guard let text = clip.visibleText else { continue }
                var parts = [[String]]()
                var strings = [String]()
                var line = ""
                var size = 0
                for scalar in text.unicodeScalars {
                    if size + scalar.utf16.count > 4_000 {
                        if !line.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { strings.append(line) }
                        if strings.count == 10 { parts.append(strings); strings = [] }
                        line = ""
                        size = 0
                    }
                    line.unicodeScalars.append(scalar)
                    size += scalar.utf16.count
                }
                if !line.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { strings.append(line) }
                if !strings.isEmpty { parts.append(strings) }
                chunks = parts
            }
            for strings in chunks {
                let length = strings.reduce(0) { $0 + $1.utf16.count }
                if pieces.count >= 2_000 || units + length > 900_000 || end.timeIntervalSince(first) > 86_400 { try close() }
                let part = DeviceTranscriptPart(partId: UUID().uuidString.lowercased(), sequence: pieces.count + 1, startedAt: start, endedAt: end)
                let segment = UUID().uuidString.lowercased()
                let text: DeviceTranscript?
                if purpose == .summary {
                    let ms = max(0, Int(clip.seconds * 1_000) - 1)
                    let utterances = strings.enumerated().map {
                        DeviceTranscript.Utterance(startMs: ms * $0.offset / strings.count, endMs: ms * ($0.offset + 1) / strings.count, text: $0.element)
                    }
                    text = DeviceTranscript(part: part, status: .transcribed, locale: clip.result?.language ?? "",
                                            segments: [.init(segmentId: segment, startedAt: start, endedAt: end)], utterances: utterances)
                } else { text = nil }
                pieces.append(Piece(clip: clip.id, part: part, segment: segment, digest: digest, transcript: text))
                units += length
                first = min(first, start)
                last = max(last, end)
            }
        }
        try close()
        guard !jobs.isEmpty else { throw InstantClientError.invalidResponse }
        completed = true
        return jobs
    }

    func deliver(_ piece: Piece, archive: RewindArchive, record: String, client: InstantClient) async throws {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        let part = piece.part
        try Task.checkCancellation()
        switch purpose {
        case .summary:
            guard let text = piece.transcript else { throw InstantClientError.invalidResponse }
            let receipt = try await client.sendDeviceTranscript(sessionID: id, body: encoder.encode(text))
            guard receipt.partId == part.partId, receipt.sequence == part.sequence, receipt.status == text.status
            else { throw InstantClientError.invalidResponse }
        case .audio:
            let bytes = try Data(contentsOf: archive.audio(record).audioURL(piece.clip))
            guard SHA256.hash(data: bytes).map({ String(format: "%02x", $0) }).joined() == piece.digest else {
                throw InstantClientError.invalidResponse
            }
            let item = ListeningBatchPayload.Item(segmentId: piece.segment, startedAt: part.startedAt,
                                                  endedAt: part.endedAt, mimeType: "audio/mp4", audio: bytes.base64EncodedString())
            let data = try encoder.encode(ListeningBatchPayload(batchId: part.partId, streamId: id, sequence: part.sequence,
                                                               sessionId: id, items: [item]))
            guard data.count <= 1_500_000 else { throw ListeningBatchError.recordingTooLarge }
            try Task.checkCancellation()
            let ticket = try await client.prepareDeviceAudio(ListeningBatchStore.uploadManifest(data))
            try Task.checkCancellation()
            let receipt: ListeningBatchReceipt
            if ticket.status == "accepted", let accepted = ticket.receipt { receipt = accepted }
            else {
                if ticket.status == "upload" {
                    let file = archive.directory(record).appendingPathComponent(part.partId + ".upload")
                    try data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                    defer { try? FileManager.default.removeItem(at: file) }
                    try Task.checkCancellation()
                    do { try await ListeningObjectUpload.upload(ListeningObjectUpload.request(ticket), file: file) }
                    catch InstantClientError.unexpectedHTTPStatus(403) { throw URLError(.userAuthenticationRequired) }
                } else if ticket.status != "uploaded" { throw InstantClientError.invalidResponse }
                try Task.checkCancellation()
                receipt = try await client.completeDeviceAudio(part.partId)
            }
            guard receipt.batchId == part.partId, receipt.streamId == id, receipt.sequence == part.sequence,
                  receipt.status == "accepted" else { throw InstantClientError.invalidResponse }
        }
    }
}

extension LocalRewind {
    func saveJobs(_ next: [RewindGrant]) throws {
        guard !deleted else { throw CancellationError() }
        try archive.write(next, to: archive.directory(id).appendingPathComponent("grants"))
        jobs = next
    }

    func replace(_ grant: RewindGrant) throws {
        guard let index = jobs.firstIndex(where: { $0.id == grant.id }) else { throw CancellationError() }
        var next = jobs
        next[index] = grant
        try saveJobs(next)
        if grant.phase == .cleared || grant.phase == .done {
            try? FileManager.default.removeItem(at: archive.directory(id).appendingPathComponent(grant.id + ".parts"))
        }
    }
}

extension RewindArchive {
    func restoreJobs(_ id: String) throws -> [RewindGrant] {
        let file = directory(id).appendingPathComponent("grants")
        guard FileManager.default.fileExists(atPath: file.path) else { return [] }
        return try JSONDecoder().decode([RewindGrant].self, from: Data(contentsOf: file))
    }
    func removals() throws -> [RewindRemoval] {
        let files = try FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)
        return try files.filter { $0.pathExtension == "removed" }.flatMap {
            try JSONDecoder().decode([RewindRemoval].self, from: Data(contentsOf: $0))
        }
    }
    func completeRemoval(_ removal: RewindRemoval) throws {
        for file in try FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil) where file.pathExtension == "removed" {
            let values = try JSONDecoder().decode([RewindRemoval].self, from: Data(contentsOf: file))
            if values.contains(removal) { try write(values.filter { $0 != removal }, to: file); return }
        }
    }
}
