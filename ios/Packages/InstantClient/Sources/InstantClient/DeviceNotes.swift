import Foundation

public struct DeviceNoteConsent: Decodable, Sendable {
    public let grantId: String?
    public let grantedAt: String?
}

public struct DeviceNote: Codable, Sendable, Identifiable, Equatable {
    public var id: String { sessionId }
    public let sessionId: String
    public let source: String
    public let startedAt: String
    public let endedAt: String?
    public let status: String
    public let title: String?
    public let summary: String?
    public let transcriptionIncomplete: Bool
    public let partCount: Int
    public let updatedAt: String
    public var finished: Bool { ["summarized", "failed", "empty", "stopped"].contains(status) }
}

public struct DeviceNotePage: Decodable, Sendable {
    public let sessions: [DeviceNote]
    public let nextCursor: String?
}

public struct DeviceNotePart: Codable, Sendable, Identifiable {
    public var id: String { partId }
    public let partId: String
    public let sequence: Int
    public let startedAt: String
    public let endedAt: String
    public let text: String
    public let failed: Bool

    public init(id: String, sequence: Int, start: Date, end: Date, text: String, failed: Bool) {
        self.partId = id
        self.sequence = sequence
        startedAt = isoTimestamp(start)
        endedAt = isoTimestamp(max(end, start.addingTimeInterval(0.002)))
        self.text = text
        self.failed = failed
    }
}

public struct DeviceNoteParts: Decodable, Sendable {
    public let parts: [DeviceNotePart]
    public let nextCursor: String?
}

public extension InstantClient {
    private var deviceNotesPath: [String] { ["listening", "device-notes"] }

    func deviceNoteConsent() async throws -> DeviceNoteConsent {
        guard ownerID == nil else { throw InstantClientError.invalidResponse }
        return try await send("GET", deviceNotesPath + ["consent"])
    }

    func enableDeviceNotes(grant: String) async throws -> DeviceNoteConsent {
        guard ownerID == nil else { throw InstantClientError.invalidResponse }
        let receipt: DeviceNoteConsent = try await send("POST", deviceNotesPath + ["consent"], body: .object(["grantId": .string(grant)]))
        guard receipt.grantId == grant, receipt.grantedAt != nil else { throw InstantClientError.invalidResponse }
        return receipt
    }

    func disableDeviceNotes(grant: String) async throws {
        guard ownerID == nil, UUID(uuidString: grant) != nil else { throw InstantClientError.invalidResponse }
        try await sendWithoutContent("DELETE", deviceNotesPath + ["consent", grant])
    }

    private struct NoteReceipt: Decodable {
        let sessionId: String
        let accepted: [String]?
    }

    func beginDeviceNote(id: String, grant: String, watch: Bool, start: Date, zone: String) async throws {
        guard ownerID == nil else { throw InstantClientError.invalidResponse }
        let receipt: NoteReceipt = try await send("POST", deviceNotesPath, body: .object([
            "sessionId": .string(id), "grantId": .string(grant), "source": .string(watch ? "watch" : "phone"),
            "startedAt": .string(isoTimestamp(start)), "timeZone": .string(zone)
        ]))
        guard receipt.sessionId == id else { throw InstantClientError.invalidResponse }
    }

    func appendDeviceNote(id: String, grant: String, parts: [DeviceNotePart]) async throws {
        struct Body: Encodable { let grantId: String; let parts: [DeviceNotePart] }
        guard ownerID == nil, UUID(uuidString: id) != nil, (1...64).contains(parts.count) else { throw InstantClientError.invalidResponse }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        let body = try encoder.encode(Body(grantId: grant, parts: parts))
        guard body.count <= 1_048_576 else { throw InstantClientError.invalidResponse }
        let receipt: NoteReceipt = try await sendEncoded(deviceNotesPath + [id, "parts"], body)
        guard receipt.sessionId == id, receipt.accepted == parts.map(\.partId) else { throw InstantClientError.invalidResponse }
    }

    func finishDeviceNote(id: String, grant: String, end: Date, count: Int) async throws {
        struct Body: Encodable { let grantId: String; let endedAt: String; let lastSequence: Int }
        guard ownerID == nil, UUID(uuidString: id) != nil else { throw InstantClientError.invalidResponse }
        let body = try JSONEncoder().encode(Body(grantId: grant, endedAt: isoTimestamp(end), lastSequence: count))
        let receipt: NoteReceipt = try await sendEncoded(deviceNotesPath + [id, "end"], body)
        guard receipt.sessionId == id else { throw InstantClientError.invalidResponse }
    }

    func deviceNotes(cursor: String? = nil) async throws -> DeviceNotePage {
        guard ownerID == nil else { throw InstantClientError.invalidResponse }
        return try await send("GET", deviceNotesPath, query: cursor.map { [URLQueryItem(name: "cursor", value: $0)] } ?? [])
    }

    func deviceNote(id: String) async throws -> DeviceNote {
        struct Envelope: Decodable { let session: DeviceNote }
        guard ownerID == nil, UUID(uuidString: id) != nil else { throw InstantClientError.invalidResponse }
        let envelope: Envelope = try await send("GET", deviceNotesPath + [id])
        guard envelope.session.id == id else { throw InstantClientError.invalidResponse }
        return envelope.session
    }

    func deviceNoteParts(id: String, cursor: String? = nil) async throws -> DeviceNoteParts {
        guard ownerID == nil, UUID(uuidString: id) != nil else { throw InstantClientError.invalidResponse }
        return try await send("GET", deviceNotesPath + [id, "parts"], query: cursor.map { [URLQueryItem(name: "cursor", value: $0)] } ?? [])
    }

    func deleteDeviceNote(id: String) async throws {
        guard ownerID == nil, UUID(uuidString: id) != nil else { throw InstantClientError.invalidResponse }
        try await sendWithoutContent("DELETE", deviceNotesPath + [id])
    }
}
