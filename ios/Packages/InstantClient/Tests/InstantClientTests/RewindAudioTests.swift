import Foundation
import XCTest
@testable import InstantClient

final class RewindAudioTests: XCTestCase {
    func testProfileCarriesTheChoiceAndKnowsAnOlderServer() throws {
        func profile(_ json: String) throws -> AccountProfile { try JSONDecoder().decode(AccountProfile.self, from: Data(json.utf8)) }
        let kept = try profile(#"{"onboarded":true,"rewindAudio":"keep"}"#)
        XCTAssertEqual(kept.rewindAudio, .keep); XCTAssertTrue(kept.rewindAudioSupported)
        XCTAssertEqual(try profile(#"{"onboarded":true,"rewindAudio":"delete"}"#).rewindAudio, .delete)
        let unchosen = try profile(#"{"onboarded":true,"rewindAudio":null}"#)
        XCTAssertNil(unchosen.rewindAudio); XCTAssertTrue(unchosen.rewindAudioSupported)
        let older = try profile(#"{"onboarded":true}"#)
        XCTAssertNil(older.rewindAudio); XCTAssertFalse(older.rewindAudioSupported)
        let unknown = try profile(#"{"onboarded":true,"rewindAudio":"archive"}"#)
        XCTAssertNil(unknown.rewindAudio); XCTAssertTrue(unknown.rewindAudioSupported)
        XCTAssertNil(try profile(#"{"onboarded":true,"rewindAudio":7}"#).rewindAudio)
    }

    func testPatchSendsTheChoiceOnlyWhenGiven() async throws {
        let client = makeClient()
        RewindAudioProtocol.reset()
        let saved = try await client.updateProfile(rewindAudio: .delete)
        _ = try await client.updateProfile(displayName: "Alex")
        XCTAssertEqual(saved.rewindAudio, .delete)
        XCTAssertEqual(RewindAudioProtocol.bodies[0] as NSDictionary, ["rewindAudio": "delete"] as NSDictionary)
        XCTAssertNil(RewindAudioProtocol.bodies[1]["rewindAudio"])
    }

    func testSessionAudioFieldsAreOptional() throws {
        let base: [String: Any] = ["id": "s", "startedAt": "2026-11-06T10:00:00Z", "status": "summarized", "recordingCount": 1, "timeZone": "UTC"]
        func decode(_ fields: [String: Any]) throws -> EchoSession {
            try JSONDecoder().decode(EchoSession.self, from: JSONSerialization.data(withJSONObject: base.merging(fields) { _, value in value }))
        }
        let older = try decode([:])
        XCTAssertNil(older.audioRetention); XCTAssertFalse(older.canPlayAudio); XCTAssertFalse(older.audioNotKept)
        let legacy = try decode(["audioRetention": NSNull(), "audioAvailable": true])
        XCTAssertNil(legacy.audioRetention); XCTAssertTrue(legacy.canPlayAudio); XCTAssertFalse(legacy.audioNotKept)
        let kept = try decode(["audioRetention": "keep", "audioAvailable": true])
        XCTAssertTrue(kept.canPlayAudio); XCTAssertFalse(kept.audioNotKept)
        let deleted = try decode(["audioRetention": "delete", "audioAvailable": false])
        XCTAssertFalse(deleted.canPlayAudio); XCTAssertTrue(deleted.audioNotKept)
    }

    func testPlaylistResolvesSegmentLinksOnTheAPIOrigin() async throws {
        let client = makeClient()
        RewindAudioProtocol.reset()
        let playlist = try await client.rewindAudio(sessionID: "0d9f2f43-52c5-4a35-9f0a-3f1f6f6f0001")
        XCTAssertEqual(RewindAudioProtocol.paths, ["/instant/api/v1/listening/sessions/0d9f2f43-52c5-4a35-9f0a-3f1f6f6f0001/audio"])
        XCTAssertEqual(playlist.sessionId, "0d9f2f43-52c5-4a35-9f0a-3f1f6f6f0001")
        XCTAssertEqual(playlist.expiresAt, AccountPlan.date("2026-12-01T11:00:00.000Z"))
        XCTAssertEqual(playlist.segments.map(\.id), ["first", "second"], "capture order, and the segment without readable times is left out")
        XCTAssertEqual(playlist.segments.map(\.url.absoluteString), ["https://rewind-audio.test/api/v1/listening/audio/token-1", "https://rewind-audio.test/api/v1/listening/audio/token-2"])
        XCTAssertEqual(playlist.segments[0].recordingId, "part-1")
        XCTAssertEqual(playlist.segments[0].mimeType, "audio/mp4")
        XCTAssertEqual(playlist.segments[0].endedAt.timeIntervalSince(playlist.segments[0].startedAt), 12.5, accuracy: 0.001)
    }

    func testPlaylistRefusesALinkToAnotherOrigin() throws {
        let wire = try JSONDecoder().decode(RewindAudioPlaylistWire.self, from: Data(#"""
        {"sessionId":"s","expiresAt":"2026-12-01T11:00:00Z","segments":[{"id":"a","recordingId":"p","startedAt":"2026-12-01T10:00:00Z","endedAt":"2026-12-01T10:00:05Z","mimeType":"audio/mp4","url":"https://elsewhere.test/audio"}]}
        """#.utf8))
        let client = makeClient()
        XCTAssertThrowsError(try wire.playlist { try client.resolve(apiPath: $0) })
    }

    func testAMissingPlaylistReadsAsUnavailable() async throws {
        let client = makeClient()
        RewindAudioProtocol.reset()
        do {
            _ = try await client.rewindAudio(sessionID: "missing")
            XCTFail("a Rewind without audio answers 404")
        } catch {
            XCTAssertTrue(RewindAudioPlaylist.isUnavailable(error))
            XCTAssertEqual((error as? InstantAPIError)?.code, "audio_unavailable")
        }
        XCTAssertTrue(RewindAudioPlaylist.isUnavailable(InstantClientError.unexpectedHTTPStatus(404)))
        XCTAssertFalse(RewindAudioPlaylist.isUnavailable(InstantClientError.unexpectedHTTPStatus(500)))
        XCTAssertFalse(RewindAudioPlaylist.isUnavailable(URLError(.notConnectedToInternet)))
    }

    private func makeClient() -> InstantClient {
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [RewindAudioProtocol.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        return InstantClient(baseURL: URL(string: "https://rewind-audio.test/instant")!, bearerToken: "alice", session: session)
    }
}

private final class RewindAudioProtocol: URLProtocol, @unchecked Sendable {
    nonisolated(unsafe) static var bodies: [[String: Any]] = []
    nonisolated(unsafe) static var paths: [String] = []
    static func reset() { bodies = []; paths = [] }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "rewind-audio.test" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        var bytes = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable { let n = stream.read(&buffer, maxLength: buffer.count); if n <= 0 { break }; bytes.append(buffer, count: n) }
        }
        let body = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any] ?? [:]
        let path = request.url?.path ?? ""
        var status = 200
        let response: String
        if path.hasSuffix("/profile") {
            Self.bodies.append(body)
            response = #"{"onboarded":true,"rewindAudio":\#((body["rewindAudio"] as? String).map { "\"\($0)\"" } ?? "null")}"#
        } else if path.hasSuffix("/missing/audio") {
            status = 404
            response = #"{"error":{"code":"audio_unavailable","message":"This Rewind has no audio to play.","retryable":false}}"#
        } else {
            Self.paths.append(path)
            response = #"""
            {"sessionId":"0d9f2f43-52c5-4a35-9f0a-3f1f6f6f0001","expiresAt":"2026-12-01T11:00:00.000Z","segments":[
            {"id":"second","recordingId":"part-2","startedAt":"2026-12-01T10:05:00.000Z","endedAt":"2026-12-01T10:05:30.000Z","mimeType":"audio/mp4","url":"/api/v1/listening/audio/token-2"},
            {"id":"unreadable","recordingId":"part-1","startedAt":"soon","endedAt":"later","mimeType":"audio/mp4","url":"/api/v1/listening/audio/token-0"},
            {"id":"first","recordingId":"part-1","startedAt":"2026-12-01T10:00:00.000Z","endedAt":"2026-12-01T10:00:12.500Z","mimeType":"audio/mp4","url":"/api/v1/listening/audio/token-1"}]}
            """#
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(response.utf8)); client?.urlProtocolDidFinishLoading(self)
    }
}
