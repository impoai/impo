import XCTest
import Foundation
import InstantClient
@testable import Instant

@MainActor final class EchoNamesModelTests: XCTestCase {
    private func setup(_ scenario: String) -> (EchoNotesModel, URLSession) {
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [EchoNamesProtocol.self]
        let session = URLSession(configuration: config), model = EchoNotesModel()
        model.configure(scope: "alice", client: InstantClient(baseURL: URL(string: "https://\(scenario).echo-names.invalid")!, bearerToken: "test", session: session))
        return (model, session)
    }
    func testNamingRefreshesTheWholeEchoAndKeepsTheServerRevisions() async throws {
        let (model, network) = setup("ok"); defer { network.invalidateAndCancel() }
        await model.open(EchoNamesProtocol.sessionID)
        let labels = try XCTUnwrap(model.selectedSession?.speakerLabels)
        XCTAssertEqual(labels.passRevision, 7)
        let saved = await model.nameSpeaker(sessionId: EchoNamesProtocol.sessionID, speaker: "S0", name: "Alice", labels: labels)
        XCTAssertTrue(saved); XCTAssertFalse(model.savingSpeaker)
        XCTAssertEqual(model.selectedSession?.speakerLabels?.items.first?.name, "Alice")
        XCTAssertEqual(model.selectedSession?.transcription?.first?.speakerName, "Alice")
        XCTAssertEqual(model.selected?.document?.overview.first?.text, "Alice proposes a walk.")
    }
    func testPollingWithoutTranscriptionKeepsTheSpeechAlreadyRead() async throws {
        let (model, network) = setup("ok"); defer { network.invalidateAndCancel() }
        await model.open(EchoNamesProtocol.sessionID)
        XCTAssertEqual(model.selectedSession?.transcription?.count, 1)
        await model.open(EchoNamesProtocol.sessionID, transcription: false)
        XCTAssertEqual(EchoNamesProtocol.lastQuery, "transcription=omit")
        XCTAssertEqual(model.selectedSession?.transcription?.first?.text, "A walk.", "the reader keeps the speech it already has")
        await model.open(EchoNamesProtocol.sessionID)
        XCTAssertNil(EchoNamesProtocol.lastQuery)
    }
    func testLateNameSearchCannotPopulateAnotherAccount() async throws {
        let (model, network) = setup("slow"); defer { network.invalidateAndCancel() }
        let search = Task { await model.findSpeakerNames("Alice") }
        try await Task.sleep(for: .milliseconds(300))
        model.configure(scope: "bob", client: nil)
        await search.value
        XCTAssertTrue(model.savedSpeakerNames.isEmpty)
        XCTAssertFalse(model.loadingSpeakerNames); XCTAssertNil(model.speakerNamesError)
    }
    func testLateSaveCannotPopulateAnotherAccount() async throws {
        let (model, network) = setup("slow"); defer { network.invalidateAndCancel() }
        await model.open(EchoNamesProtocol.sessionID)
        let labels = try XCTUnwrap(model.selectedSession?.speakerLabels)
        let save = Task { await model.nameSpeaker(sessionId: EchoNamesProtocol.sessionID, speaker: "S0", name: "Alice", labels: labels) }
        while !model.savingSpeaker { await Task.yield() }
        try await Task.sleep(for: .milliseconds(100))
        model.configure(scope: "bob", client: nil)
        let result = await save.value
        XCTAssertFalse(result); XCTAssertNil(model.selected); XCTAssertNil(model.selectedSession)
        XCTAssertFalse(model.savingSpeaker); XCTAssertNil(model.speakerSaveError)
    }
    func testConflictKeepsExistingContentAndOffersRefresh() async throws {
        let (model, network) = setup("conflict"); defer { network.invalidateAndCancel() }
        await model.open(EchoNamesProtocol.sessionID)
        let labels = try XCTUnwrap(model.selectedSession?.speakerLabels)
        let saved = await model.nameSpeaker(sessionId: EchoNamesProtocol.sessionID, speaker: "S0", name: "Alice", labels: labels)
        XCTAssertFalse(saved); XCTAssertFalse(model.savingSpeaker)
        XCTAssertNil(model.selectedSession?.speakerLabels?.items.first?.name)
        XCTAssertNotNil(model.speakerSaveError)
    }
    func testAnEditorFromAnotherEchoCannotRenameTheCurrentEcho() async throws {
        let (model, network) = setup("ok"); defer { network.invalidateAndCancel() }
        await model.open(EchoNamesProtocol.sessionID)
        let labels = try XCTUnwrap(model.selectedSession?.speakerLabels)
        let saved = await model.nameSpeaker(sessionId: "a0000000-0000-4000-a000-000000000002", speaker: "S0", name: "Alice", labels: labels)
        XCTAssertFalse(saved)
        XCTAssertNil(model.selectedSession?.speakerLabels?.items.first?.name)
        XCTAssertFalse(model.savingSpeaker)
    }
}

private final class EchoNamesProtocol: URLProtocol, @unchecked Sendable {
    static let sessionID = "a0000000-0000-4000-a000-000000000001"
    nonisolated(unsafe) static var lastQuery: String?
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasSuffix(".echo-names.invalid") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        if request.url?.host?.hasPrefix("slow.") == true && (request.url!.path.hasSuffix("speaker-names")) {
            DispatchQueue.global().asyncAfter(deadline: .now() + 0.6) { self.respond() }
        } else { respond() }
    }
    private func respond() {
        let patch = request.httpMethod == "PATCH"
        let conflict = patch && request.url?.host?.hasPrefix("conflict.") == true
        let source: [String: Any] = ["id": "s1", "recordingId": Self.sessionID, "utteranceId": "s1", "speaker": "S0", "speakerName": "Alice", "isSelf": false, "excludedFromMemory": false, "text": "A walk.", "startedAt": "2026-10-14T10:00:00Z", "endedAt": "2026-10-14T10:01:00Z", "timePrecision": "utterance"]
        var person: [String: Any] = ["speaker": "S0", "sample": "A walk."]
        if patch { person["name"] = "Alice"; person["nameId"] = Self.sessionID }
        var session: [String: Any] = ["id": Self.sessionID, "startedAt": "2026-10-14T10:00:00Z", "status": "summarized", "recordingCount": 1, "noteId": Self.sessionID, "timeZone": "UTC", "speakerLabels": ["revision": patch ? 3 : 2, "passRevision": 7, "items": [person]], "transcription": [source]]
        if request.url!.path.contains("/listening/sessions/") && !request.url!.path.hasSuffix("speaker-names") {
            Self.lastQuery = request.url!.query
            if request.url!.query == "transcription=omit" { session["transcription"] = nil }
        }
        let body: [String: Any]
        if conflict { body = ["error": ["code": "speaker_names_changed", "message": "Refresh this Rewind.", "retryable": false]] }
        else if request.url!.path.contains("/echo/notes/") {
            body = ["note": ["id": Self.sessionID, "status": "ready", "title": "A walk", "startedAt": "now", "endedAt": "now", "updatedAt": "now", "document": ["title": "A walk", "overview": [["text": "Alice proposes a walk.", "sourceIds": ["s1"]]], "sections": []]]]
        } else if !patch && request.url!.path.hasSuffix("speaker-names") { body = ["names": [["id": Self.sessionID, "name": "Alice"]]] }
        else { body = ["session": session] }
        if patch {
            var bytes = request.httpBody
            if bytes == nil, let stream = request.httpBodyStream {
                stream.open(); defer { stream.close() }; var data = Data(), buffer = [UInt8](repeating: 0, count: 4096)
                while stream.hasBytesAvailable { let count = stream.read(&buffer, maxLength: buffer.count); if count <= 0 { break }; data.append(buffer, count: count) }
                bytes = data
            }
            let json = bytes.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] }
            XCTAssertEqual(json?["revision"] as? Int, 2); XCTAssertEqual(json?["passRevision"] as? Int, 7)
            XCTAssertEqual(json?["speaker"] as? String, "S0"); XCTAssertEqual(json?["name"] as? String, "Alice")
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: conflict ? 409 : 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: body)); client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
