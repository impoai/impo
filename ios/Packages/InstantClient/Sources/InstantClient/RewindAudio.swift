import Foundation

/// One stored speech segment of a kept Rewind. The silence between segments is not stored.
public struct RewindAudioSegment: Equatable, Identifiable, Sendable {
    public let id: String
    /// The part the segment belongs to: the same value as `EchoNoteSource.recordingId`.
    public let recordingId: String
    /// Capture time of the segment's first and last sound.
    public let startedAt: Date
    public let endedAt: Date
    public let mimeType: String
    /// The segment's bytes on the API origin. A player opens it with a plain GET, without the Authorization header.
    public let url: URL

    public init(id: String, recordingId: String, startedAt: Date, endedAt: Date, mimeType: String, url: URL) {
        self.id = id; self.recordingId = recordingId; self.startedAt = startedAt; self.endedAt = endedAt; self.mimeType = mimeType; self.url = url
    }
}

/// The audio of a kept Rewind: its speech segments in capture order, played back to back.
public struct RewindAudioPlaylist: Equatable, Sendable {
    public let sessionId: String
    /// When the segment links stop working (about an hour). After it, or after a segment answers 403 or 404,
    /// read the playlist again and continue at the same time.
    public let expiresAt: Date?
    public let segments: [RewindAudioSegment]

    public init(sessionId: String, expiresAt: Date?, segments: [RewindAudioSegment]) {
        self.sessionId = sessionId; self.expiresAt = expiresAt; self.segments = segments
    }
}

public extension InstantClient {
    /// The playlist of a Rewind's kept audio (`GET /listening/sessions/:id/audio`), with each segment's link resolved
    /// against the API origin. A Rewind without playable audio answers `404 audio_unavailable`
    /// (`RewindAudioPlaylist.isUnavailable`).
    func rewindAudio(sessionID: String) async throws -> RewindAudioPlaylist {
        let wire: RewindAudioPlaylistWire = try await send("GET", ["listening", "sessions", sessionID, "audio"])
        return try wire.playlist { try resolve(apiPath: $0) }
    }
}

public extension RewindAudioPlaylist {
    /// Whether a failed read says the Rewind has no audio to play: it was not kept, or it has been deleted since.
    static func isUnavailable(_ error: any Error) -> Bool {
        if let refused = error as? InstantAPIError { return refused.statusCode == 404 }
        if case InstantClientError.unexpectedHTTPStatus(404) = error { return true }
        return false
    }
}

struct RewindAudioPlaylistWire: Decodable {
    struct Segment: Decodable {
        let id: String
        let recordingId: String
        let startedAt: String
        let endedAt: String
        let mimeType: String
        let url: String
    }
    let sessionId: String
    let expiresAt: String?
    let segments: [Segment]

    /// A segment whose times cannot be read, or that ends before it starts, cannot be placed on the timeline and is left out.
    func playlist(resolve: (String) throws -> URL) throws -> RewindAudioPlaylist {
        let placed = try segments.compactMap { segment -> RewindAudioSegment? in
            guard let start = AccountPlan.date(segment.startedAt), let end = AccountPlan.date(segment.endedAt), end >= start else { return nil }
            return RewindAudioSegment(id: segment.id, recordingId: segment.recordingId, startedAt: start, endedAt: end,
                                      mimeType: segment.mimeType, url: try resolve(segment.url))
        }
        return RewindAudioPlaylist(sessionId: sessionId, expiresAt: expiresAt.flatMap(AccountPlan.date),
                                   segments: placed.sorted { $0.startedAt < $1.startedAt })
    }
}
