import Foundation

/// One Rewind recording from start to end; its id is also the id of its Note.
public struct EchoSession: Codable, Equatable, Identifiable, Sendable {
    public let id: String
    public var transcriptionRoute: String? = nil
    public var deviceSummary: Bool? = nil
    public var deviceAudio: Bool? = nil
    public var transcriptionUsage: RewindTranscriptionUsage? = nil
    public let startedAt: String
    public let plannedEndAt: String?
    public let endedAt: String?
    public let endReason: String?
    public let status: String
    public let recordingCount: Int
    public let noteId: String?
    public let timeZone: String
    public var speakers: EchoSessionSpeakers? = nil
    public var speakerLabels: EchoSpeakerLabels? = nil
    public var title: String? = nil
    public var summary: String? = nil
    public var transcription: [EchoNoteSource]? = nil
    public var transcriptionIncomplete: Bool? = nil
    public var missingBatchCount: Int? = nil
    public var chaptersIncomplete: Bool? = nil
    /// While there is no Note: the chapters written so far and the speech up to the watermark (contracts/echo-notes.md, Reading while live).
    public var live: EchoSessionLive? = nil
    /// Who recorded it in a Family (contracts/family.md, Authorship); absent in Personal.
    public var author: MessageAuthor? = nil
    /// The person's audio choice when the Rewind started: `keep` or `delete`. Nil for a Rewind recorded before
    /// the choice existed, and from an older server.
    public var audioRetention: String? = nil
    /// The Rewind has audio to play: it was not recorded as `delete`, it is not discarded and at least one part
    /// still holds its audio. Absent from an older server; read `canPlayAudio`.
    public var audioAvailable: Bool? = nil
    public var canRetry: Bool? = nil
    /// Readers show the audio player only when this is true.
    public var canPlayAudio: Bool { audioAvailable == true }
    /// The audio was not kept by the person's choice, so there is nothing to play and nothing is missing.
    public var audioNotKept: Bool { audioRetention == RewindAudioChoice.delete.rawValue }
    /// Whether the session is still being recorded, uploaded, transcribed or summarized.
    public var isProcessing: Bool { ["recording", "ended", "summarizing"].contains(status) }
}
public struct EchoSessionLive: Codable, Equatable, Sendable {
    public let chapters: [EchoNoteChapter]
    public let transcription: [EchoNoteSource]
    public let coveredUntil: String?
    public let watermark: String?
    public init(chapters: [EchoNoteChapter], transcription: [EchoNoteSource], coveredUntil: String?, watermark: String?) {
        self.chapters = chapters; self.transcription = transcription; self.coveredUntil = coveredUntil; self.watermark = watermark
    }
}

public struct EchoSessionSpeakers: Codable, Equatable, Sendable { public let status: String; public let count: Int? }

public struct EchoSpeakerName: Codable, Equatable, Identifiable, Sendable {
    public let id: String
    public let name: String
}
public struct EchoSpeakerLabel: Codable, Equatable, Identifiable, Sendable {
    public var id: String { speaker }
    public let speaker: String
    public let nameId: String?
    public let name: String?
    /// What readers show: the assigned name, or "Speaker N" until one is assigned.
    public var displayName: String? = nil
    public let sample: String
    /// A name the model read in the conversation for an unnamed label; only a person's choice names it (contracts/echo-speaker-names.md, Suggestions).
    public var suggestion: EchoSpeakerSuggestion? = nil
}
public struct EchoSpeakerSuggestion: Codable, Equatable, Sendable {
    public let name: String
    /// The line that shows the name.
    public let evidence: String
}
/// A yes/no check under the Note: did the speaker who said `sample` go by `name` (or is it the person, when `owner`)? (contracts/echo-speaker-names.md, Questions)
public struct EchoSpeakerQuestion: Codable, Equatable, Identifiable, Sendable {
    public var id: String { speaker }
    public let speaker: String
    public let name: String
    public let sample: String
    public var owner: Bool? = nil
}
public struct EchoSpeakerLabels: Codable, Equatable, Sendable {
    public let revision: Int
    public let passRevision: Int
    public let items: [EchoSpeakerLabel]
    public var questions: [EchoSpeakerQuestion]? = nil
}

public enum EchoSessionEndReason: String, Codable, Sendable { case duration, manual }

public extension InstantClient {
    /// `source` says where the sound comes from (contracts/echo-sessions.md, Sources): `phone` or `watch`.
    func startEchoSession(id: String, startedAt: Date, plannedEndAt: Date, timeZone: String, source: String = "phone") async throws -> EchoSession {
        let wrapper: EchoSessionEnvelope = try await send("POST", ["listening", "sessions"], body: .object([
            "sessionId": .string(id), "startedAt": .string(isoTimestamp(startedAt)), "plannedEndAt": .string(isoTimestamp(plannedEndAt)), "timeZone": .string(timeZone), "source": .string(source),
        ]))
        return wrapper.session
    }
    func endEchoSession(id: String, endedAt: Date, reason: EchoSessionEndReason) async throws -> EchoSession {
        let wrapper: EchoSessionEnvelope = try await send("POST", ["listening", "sessions", id, "end"], body: .object([
            "endedAt": .string(isoTimestamp(endedAt)), "reason": .string(reason.rawValue),
        ]))
        return wrapper.session
    }
    func echoSessions(cursor: String? = nil, usage: Bool = false) async throws -> EchoSessionPage {
        var query = cursor.map { [URLQueryItem(name: "cursor", value: $0)] } ?? []
        if usage { query.append(URLQueryItem(name: "usage", value: "true")) }
        return try await send("GET", ["listening", "sessions"], query: query)
    }
    /// Without `transcription`, the session comes without its speech: no `transcription` and an empty `live.transcription`.
    func echoSession(id: String, transcription: Bool = true, usage: Bool = false) async throws -> EchoSession {
        var query = transcription ? [] : [URLQueryItem(name: "transcription", value: "omit")]
        if usage { query.append(URLQueryItem(name: "usage", value: "true")) }
        let wrapper: EchoSessionEnvelope = try await send("GET", ["listening", "sessions", id], query: query)
        return wrapper.session
    }
    func retryEchoSession(id: String) async throws -> EchoSession {
        let wrapper: EchoSessionEnvelope = try await send("POST", ["listening", "sessions", id, "retry"], body: .object([:]))
        return wrapper.session
    }
    func echoSpeakerNames(query: String = "") async throws -> [EchoSpeakerName] {
        let wrapper: EchoSpeakerNamesEnvelope = try await send("GET", ["listening", "speaker-names"], query: [URLQueryItem(name: "q", value: query)])
        return wrapper.names
    }
    /// `reject` answers "no" to the label's suggestion instead of naming it.
    func nameEchoSpeaker(sessionId: String, speaker: String, name: String?, reject: Bool = false, revision: Int, passRevision: Int) async throws -> EchoSession {
        var body: [String: JSONValue] = ["speaker": .string(speaker), "revision": .number(Double(revision)), "passRevision": .number(Double(passRevision))]
        if reject { body["reject"] = .bool(true) } else { body["name"] = name.map(JSONValue.string) ?? .null }
        let wrapper: EchoSessionEnvelope = try await send("PATCH", ["listening", "sessions", sessionId, "speaker-names"], body: .object(body))
        return wrapper.session
    }
}

public struct EchoSessionPage: Codable, Sendable { public let sessions: [EchoSession]; public let nextCursor: String? }

struct EchoSessionEnvelope: Decodable { let session: EchoSession }
private struct EchoSpeakerNamesEnvelope: Decodable { let names: [EchoSpeakerName] }

func isoTimestamp(_ date: Date) -> String {
    let formatter = ISO8601DateFormatter()
    formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    return formatter.string(from: date)
}


/// Model input audio, returned only for an owned Rewind read with usage=true.
public struct RewindTranscriptionUsage: Codable, Equatable, Sendable {
    public let version: Int
    public let coverage: String
    public let confirmedMilliseconds: Int64
    public let realtimeMilliseconds: Int64
    public let speakerMilliseconds: Int64
    public let confirmedRequests: Int
    public let unconfirmedMilliseconds: Int64
    public let unconfirmedRequests: Int
    public let rejectedRequests: Int
    public let unmeasuredRequests: Int
    public let models: [String]
    public var displayText: String {
        guard coverage != "unavailable" else { return String(localized: "Transcription audio: unavailable for this Rewind.", bundle: .module) }
        func minutes(_ value: Int64) -> String { String(format: "%.2f", locale: Locale(identifier: "en_US_POSIX"), Double(value) / 60_000) }
        let earlier = speakerMilliseconds > 0 ? String(localized: "\(String(describing: minutes(realtimeMilliseconds))) transcription + \(String(describing: minutes(speakerMilliseconds))) earlier speaker pass; ", bundle: .module) : ""
        var parts = [String(localized: "Transcription audio: \(String(describing: minutes(confirmedMilliseconds))) min confirmed (\(String(describing: earlier))\(String(describing: confirmedRequests)) requests, including retries)", bundle: .module)]
        if coverage == "partial" { parts.append(String(localized: "Partial history", bundle: .module)) }
        if unconfirmedRequests > 0 { parts.append(String(localized: "\(String(describing: minutes(unconfirmedMilliseconds))) min unconfirmed (\(String(describing: unconfirmedRequests)) requests)", bundle: .module)) }
        if unmeasuredRequests > 0 { parts.append(String(localized: "\(String(describing: unmeasuredRequests)) requests with unknown audio length", bundle: .module)) }
        if rejectedRequests > 0 { parts.append(String(localized: "\(String(describing: rejectedRequests)) rejected requests", bundle: .module)) }
        if !models.isEmpty { parts.append(models.joined(separator: ", ")) }
        return parts.joined(separator: " · ")
    }
}
