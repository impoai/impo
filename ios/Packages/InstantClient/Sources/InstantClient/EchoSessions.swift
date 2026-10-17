import Foundation

/// One Rewind recording from start to end; its id is also the id of its Note.
public struct EchoSession: Codable, Equatable, Identifiable, Sendable {
    public let id: String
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
    public var failedBatchIds: [String]? = nil
    public var transcriptionIncomplete: Bool? = nil
    /// While there is no Note: the chapters written so far and the speech up to the watermark (contracts/echo-notes.md, Reading while live).
    public var live: EchoSessionLive? = nil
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
}
public struct EchoSpeakerLabels: Codable, Equatable, Sendable {
    public let revision: Int
    public let passRevision: Int
    public let items: [EchoSpeakerLabel]
}

public enum EchoSessionEndReason: String, Codable, Sendable { case duration, manual }

public extension InstantClient {
    /// `source` says where the sound comes from (contracts/echo-sessions.md, Sources): `phone` or `watch`.
    func startEchoSession(id: String, startedAt: Date, plannedEndAt: Date, timeZone: String, source: String = "phone", batchIds: [String]? = nil) async throws -> EchoSession {
        var body: [String: JSONValue] = [
            "sessionId": .string(id), "startedAt": .string(isoTimestamp(startedAt)), "plannedEndAt": .string(isoTimestamp(plannedEndAt)), "timeZone": .string(timeZone), "source": .string(source),
        ]
        if let batchIds { body["batchIds"] = .array(batchIds.map { .string($0) }) }
        let wrapper: EchoSessionEnvelope = try await send("POST", ["listening", "sessions"], body: .object(body))
        return wrapper.session
    }
    func endEchoSession(id: String, endedAt: Date, reason: EchoSessionEndReason) async throws -> EchoSession {
        let wrapper: EchoSessionEnvelope = try await send("POST", ["listening", "sessions", id, "end"], body: .object([
            "endedAt": .string(isoTimestamp(endedAt)), "reason": .string(reason.rawValue),
        ]))
        return wrapper.session
    }
    func echoSessions(cursor: String? = nil) async throws -> EchoSessionPage {
        try await send("GET", ["listening", "sessions"], query: cursor.map { [URLQueryItem(name: "cursor", value: $0)] } ?? [])
    }
    func echoSession(id: String) async throws -> EchoSession {
        let wrapper: EchoSessionEnvelope = try await send("GET", ["listening", "sessions", id])
        return wrapper.session
    }
    func echoSpeakerNames(query: String = "") async throws -> [EchoSpeakerName] {
        let wrapper: EchoSpeakerNamesEnvelope = try await send("GET", ["listening", "speaker-names"], query: [URLQueryItem(name: "q", value: query)])
        return wrapper.names
    }
    func nameEchoSpeaker(sessionId: String, speaker: String, name: String?, revision: Int, passRevision: Int) async throws -> EchoSession {
        let wrapper: EchoSessionEnvelope = try await send("PATCH", ["listening", "sessions", sessionId, "speaker-names"], body: .object([
            "speaker": .string(speaker), "name": name.map(JSONValue.string) ?? .null,
            "revision": .number(Double(revision)), "passRevision": .number(Double(passRevision)),
        ]))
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
