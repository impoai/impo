import Foundation

public struct VoiceNote: Codable, Hashable, Sendable {
    public static let wordless = "🎤"
    public let fileId: String
    public let durationMs: Int
    public let mediaType: String
    public let sizeBytes: Int

    public init(fileId: String, durationMs: Int, mediaType: String = "audio/mp4", sizeBytes: Int) {
        self.fileId = fileId; self.durationMs = durationMs; self.mediaType = mediaType; self.sizeBytes = sizeBytes
    }

    init?(_ value: JSONValue?) {
        guard let value, let id = value["fileId"]?.string, id.hasPrefix("upload_"), let data = try? JSONEncoder().encode(value),
              let note = try? JSONDecoder().decode(VoiceNote.self, from: data), note.durationMs > 0, note.sizeBytes > 0 else { return nil }
        self = note
    }
}
