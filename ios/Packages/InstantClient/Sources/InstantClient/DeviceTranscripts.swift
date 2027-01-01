import Foundation

public struct DeviceTranscriptPart: Codable, Equatable, Sendable {
    public let partId: String
    public let sequence: Int
    public let startedAt: String
    public let endedAt: String

    public init(partId: String, sequence: Int, startedAt: Date, endedAt: Date) {
        self.partId = partId; self.sequence = sequence
        self.startedAt = isoTimestamp(startedAt); self.endedAt = isoTimestamp(endedAt)
    }
}

public struct DeviceTranscript: Codable, Equatable, Sendable {
    public enum Status: String, Codable, Sendable { case transcribed, failed }
    public struct Segment: Codable, Equatable, Sendable {
        public let segmentId: String
        public let startedAt: String
        public let endedAt: String

        public init(segmentId: String, startedAt: Date, endedAt: Date) {
            self.segmentId = segmentId; self.startedAt = isoTimestamp(startedAt); self.endedAt = isoTimestamp(endedAt)
        }
    }
    public struct Utterance: Codable, Equatable, Sendable {
        public let startMs: Int
        public let endMs: Int
        public let text: String

        public init(startMs: Int, endMs: Int, text: String) { self.startMs = startMs; self.endMs = endMs; self.text = text }
    }
    public let partId: String
    public let sequence: Int
    public let startedAt: String
    public let endedAt: String
    public let status: Status
    public let locale: String
    public let segments: [Segment]
    public let failedSegments: [String]?
    public let utterances: [Utterance]

    public init(part: DeviceTranscriptPart, status: Status, locale: String, segments: [Segment], failedSegments: [String]? = nil, utterances: [Utterance]) {
        partId = part.partId; sequence = part.sequence; startedAt = part.startedAt; endedAt = part.endedAt
        self.status = status; self.locale = locale; self.segments = segments; self.failedSegments = failedSegments; self.utterances = utterances
    }
}

public struct DeviceTranscriptReceipt: Codable, Equatable, Sendable {
    public let partId: String
    public let sequence: Int
    public let status: DeviceTranscript.Status
}

public enum DeviceRewindPurpose: String, Codable, Sendable {
    case summary, audio
}

public extension InstantClient {
    func startDeviceEchoSession(id: String, startedAt: Date, endedAt: Date, timeZone: String,
                                fromWatch: Bool, purpose: DeviceRewindPurpose) async throws -> EchoSession {
        guard ownerID == nil else { throw InstantClientError.invalidResponse }
        let response: EchoSessionEnvelope = try await send("POST", ["listening", "sessions"], body: .object([
            "sessionId": .string(id), "startedAt": .string(isoTimestamp(startedAt)),
            "plannedEndAt": .string(isoTimestamp(endedAt)), "timeZone": .string(timeZone),
            "source": .string(fromWatch ? "watch" : "phone"), "transcriptionRoute": .string("device"),
            "deviceSummary": .bool(purpose == .summary), "deviceAudio": .bool(purpose == .audio)
        ]))
        let session = response.session
        guard session.id == id, session.transcriptionRoute == "device",
              session.deviceSummary == (purpose == .summary), session.deviceAudio == (purpose == .audio)
        else { throw InstantClientError.invalidResponse }
        return session
    }

    func deleteDeviceCopy(id: String, purpose: DeviceRewindPurpose) async throws {
        guard ownerID == nil else { throw InstantClientError.invalidResponse }
        try await sendWithoutContent("DELETE", ["listening", "sessions", id, purpose == .audio ? "device-audio" : "device-summary"])
    }

    func endDeviceEchoSession(id: String, endedAt: Date, reason: EchoSessionEndReason, parts: [DeviceTranscriptPart]) async throws -> EchoSession {
        struct End: Encodable { let endedAt: String; let reason: String; let parts: [DeviceTranscriptPart] }
        let body = try JSONEncoder().encode(End(endedAt: isoTimestamp(endedAt), reason: reason.rawValue, parts: parts))
        let wrapper: EchoSessionEnvelope = try await sendEncoded(["listening", "sessions", id, "end"], body)
        return wrapper.session
    }

    func sendDeviceTranscript(sessionID: String, body: Data) async throws -> DeviceTranscriptReceipt {
        try await sendEncoded(["listening", "sessions", sessionID, "transcripts"], body)
    }

    func prepareDeviceAudio(_ manifest: Data) async throws -> ListeningUploadTicket {
        try await sendEncoded(["listening", "device-audio"], manifest)
    }

    func completeDeviceAudio(_ partID: String) async throws -> ListeningBatchReceipt {
        try await sendEncoded(["listening", "device-audio", partID, "complete"], Data("{}".utf8))
    }

    internal func sendEncoded<Response: Decodable>(_ path: [String], _ body: Data) async throws -> Response {
        guard ownerID == nil else { throw InstantClientError.invalidResponse }
        var request = try await makeRequest("POST", path)
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = body
        let (data, response) = try await authorizedData(for: request)
        guard let http = response as? HTTPURLResponse else { throw InstantClientError.invalidResponse }
        guard http.statusCode == 200 else { throw decodeError(data: data, statusCode: http.statusCode) }
        return try JSONDecoder().decode(Response.self, from: data)
    }
}

public struct SyncedRewindPage: Decodable, Sendable {
    public struct Recording: Decodable, Identifiable, Sendable {
        public var id: String { sessionId }
        public let sessionId: String
        public let source: String
        public let startedAt: String
        public let endedAt: String?
        public let complete: Bool
    }
    public let sessions: [Recording]
    public let nextCursor: String?
}

public extension InstantClient {
    func syncedRewinds(cursor: String? = nil) async throws -> SyncedRewindPage {
        guard ownerID == nil else { throw InstantClientError.invalidResponse }
        let query = cursor.map { [URLQueryItem(name: "cursor", value: $0)] } ?? []
        return try await send("GET", ["listening", "device-audio"], query: query)
    }
}
