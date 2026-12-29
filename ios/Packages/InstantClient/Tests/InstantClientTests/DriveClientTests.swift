import Foundation
import XCTest
@testable import InstantClient

final class DriveClientTests: XCTestCase {
    private func fixture() -> (InstantClient, String, URLSession) {
        let host = UUID().uuidString.lowercased() + ".drive-test.invalid"
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [DriveFixtureProtocol.self]
        let session = URLSession(configuration: config)
        let client = InstantClient(baseURL: URL(string: "https://\(host)")!, bearerToken: "swift-drive-test", session: session, ownerID: "family-1")
        return (client, host, session)
    }

    func testListSendsTheFolderAndFilterAndReadsItems() async throws {
        let (client, host, session) = fixture()
        defer { session.invalidateAndCancel() }
        let page = try await client.driveItems(DriveListQuery(parentId: "folder-1", kind: "photo"))
        let request = try XCTUnwrap(DriveRequests.shared.last(host))
        XCTAssertEqual(request.method, "GET")
        XCTAssertEqual(request.path, "/api/v1/drive/items")
        XCTAssertEqual(request.query, ["parentId": "folder-1", "kind": "photo"])
        XCTAssertEqual(request.owner, "family-1")
        XCTAssertEqual(page.nextCursor, "cursor-2")
        XCTAssertEqual(page.usage, DriveUsage(bytes: 4096))
        let item = try XCTUnwrap(page.items.first)
        XCTAssertEqual(item.createdBy?.isSelf, true)
        XCTAssertEqual(item.currentVersion?.number, 2)
        XCTAssertEqual(item.currentVersion?.preview?.fileId, "upload_preview")
        XCTAssertEqual(item.currentVersion?.requestedBy?.name, "Li")
        XCTAssertEqual(item.currentVersion?.deliveredFile.fileId, "upload_v2")
        XCTAssertTrue(page.items[1].isChatFiles)
        XCTAssertTrue(page.items[1].isFolder)
    }

    func testUndoSendsTheEarlierVersionOnTopOfTheCurrentOne() async throws {
        let (client, host, session) = fixture()
        defer { session.invalidateAndCancel() }
        let receipt = try await client.restoreDriveVersion(itemId: "item-1", id: "version-new", baseVersionId: "v3", fromVersionId: "v2")
        let request = try XCTUnwrap(DriveRequests.shared.last(host))
        XCTAssertEqual(request.method, "POST")
        XCTAssertEqual(request.path, "/api/v1/drive/items/item-1/versions")
        XCTAssertEqual(request.body as? [String: String], ["id": "version-new", "baseVersionId": "v3", "fromVersionId": "v2"])
        XCTAssertEqual(receipt.version.number, 2)
    }

    func testANewVersionNamesItsUpload() async throws {
        let (client, host, session) = fixture()
        defer { session.invalidateAndCancel() }
        _ = try await client.addDriveVersion(itemId: "item-1", id: "version-new", baseVersionId: "v3", attachmentId: "attachment-1")
        let request = try XCTUnwrap(DriveRequests.shared.last(host))
        XCTAssertEqual(request.body as? [String: String], ["id": "version-new", "baseVersionId": "v3", "attachmentId": "attachment-1"])
    }

    func testUploadsAndFoldersAreCreatedInTheChosenFolder() async throws {
        let (client, host, session) = fixture()
        defer { session.invalidateAndCancel() }
        _ = try await client.createDriveFile(id: "item-new", attachmentId: "attachment-1", parentId: "folder-1")
        XCTAssertEqual(DriveRequests.shared.last(host)?.body as? [String: String],
                       ["id": "item-new", "kind": "file", "attachmentId": "attachment-1", "parentId": "folder-1"])
        _ = try await client.createDriveFolder(id: "folder-new", name: "Trip 2027", parentId: nil)
        let request = try XCTUnwrap(DriveRequests.shared.last(host))
        XCTAssertEqual(request.method, "POST")
        XCTAssertEqual(request.path, "/api/v1/drive/items")
        XCTAssertEqual(request.body as? [String: String], ["id": "folder-new", "kind": "folder", "name": "Trip 2027"])
    }

    func testMovingToTheTopLevelSendsNullAndRenameSendsTheName() async throws {
        let (client, host, session) = fixture()
        defer { session.invalidateAndCancel() }
        _ = try await client.moveDriveItem("item-1", to: nil)
        var request = try XCTUnwrap(DriveRequests.shared.last(host))
        XCTAssertEqual(request.method, "PATCH")
        XCTAssertEqual(request.path, "/api/v1/drive/items/item-1")
        XCTAssertEqual(request.body?.count, 1)
        XCTAssertTrue(request.body?["parentId"] is NSNull)
        _ = try await client.renameDriveItem("item-1", name: "Beach.jpg")
        request = try XCTUnwrap(DriveRequests.shared.last(host))
        XCTAssertEqual(request.body as? [String: String], ["name": "Beach.jpg"])
    }

    func testHideDeletesTheItem() async throws {
        let (client, host, session) = fixture()
        defer { session.invalidateAndCancel() }
        try await client.hideDriveItem("item-1")
        let request = try XCTUnwrap(DriveRequests.shared.last(host))
        XCTAssertEqual(request.method, "DELETE")
        XCTAssertEqual(request.path, "/api/v1/drive/items/item-1")
    }

    func testATextSaveNamesTheVersionAndTheTextItStartedFrom() async throws {
        let (client, host, session) = fixture()
        defer { session.invalidateAndCancel() }
        let receipt = try await client.saveDriveText(itemId: "item-merged", id: "version-new", baseVersionId: "v1",
                                                     baseSha256: String(repeating: "a", count: 64), text: "One\nMine\n")
        var request = try XCTUnwrap(DriveRequests.shared.last(host))
        XCTAssertEqual(request.method, "POST")
        XCTAssertEqual(request.path, "/api/v1/drive/items/item-merged/versions")
        XCTAssertEqual(request.body as? [String: String],
                       ["id": "version-new", "baseVersionId": "v1", "baseSha256": String(repeating: "a", count: 64), "text": "One\nMine\n"])
        XCTAssertEqual(receipt.text, "One\nTheirs\nMine\n")
        XCTAssertEqual(receipt.version.merged, DriveMerge(fromVersionId: "v1", keptBoth: 1))

        let plain = try await client.replaceDriveText(itemId: "item-1", id: "version-new", baseVersionId: "v3", text: "Mine\n")
        request = try XCTUnwrap(DriveRequests.shared.last(host))
        XCTAssertEqual(request.body?.count, 4)
        XCTAssertEqual(request.body?["replace"] as? Bool, true)
        XCTAssertEqual(request.body?["baseVersionId"] as? String, "v3")
        XCTAssertEqual(request.body?["text"] as? String, "Mine\n")
        XCTAssertNil(plain.text)
        XCTAssertNil(plain.version.merged)
    }

    func testANewDocumentIsOneRequestWithItsText() async throws {
        let (client, host, session) = fixture()
        defer { session.invalidateAndCancel() }
        _ = try await client.createDriveDocument(id: "item-new", name: "Story.md", text: "Once\n", parentId: "folder-1")
        let request = try XCTUnwrap(DriveRequests.shared.last(host))
        XCTAssertEqual(request.path, "/api/v1/drive/items")
        XCTAssertEqual(request.body as? [String: String],
                       ["id": "item-new", "kind": "file", "name": "Story.md", "text": "Once\n", "parentId": "folder-1"])
    }

    func testAMemberMessageAndAQuestionCarryTheFileTheyAreAbout() throws {
        let file = DriveFileReference(itemId: "0f8fad5b-d9cb-469f-a165-70867728950e", versionId: "7c9e6679-7425-40de-944b-e07fc1f90ae7", name: "Story.md")
        XCTAssertEqual(file.json, .object(["itemId": .string("0f8fad5b-d9cb-469f-a165-70867728950e"),
                                           "versionId": .string("7c9e6679-7425-40de-944b-e07fc1f90ae7")]))
        let context = MessageClientContext(timeZone: "Asia/Shanghai", currentDate: "2026-12-08T08:00:00Z", file: file)
        XCTAssertEqual(context.json["file"], file.json)
        XCTAssertNil(MessageClientContext(timeZone: "Asia/Shanghai", currentDate: "2026-12-08T08:00:00Z").json["file"])
        let stored = try JSONDecoder().decode(MessageClientContext.self, from: Data(#"{"timeZone":"UTC","currentDate":"2026-12-08T08:00:00Z"}"#.utf8))
        XCTAssertNil(stored.file)

        let card = #"{"id":"m","role":"user","sequence":4,"text":"✏️ Story.md","status":"completed","parts":[{"type":"data-impo-drive-file","data":{"itemId":"0F8FAD5B-D9CB-469F-A165-70867728950E","versionId":"7c9e6679-7425-40de-944b-e07fc1f90ae7","name":"Story.md","change":"edited"}}]}"#
        let message = try JSONDecoder().decode(ConversationMessage.self, from: Data(card.utf8))
        XCTAssertEqual(message.driveFile, DriveFileReference(itemId: "0f8fad5b-d9cb-469f-a165-70867728950e",
                                                             versionId: "7c9e6679-7425-40de-944b-e07fc1f90ae7", name: "Story.md", change: "edited"))
        XCTAssertEqual(StoreMessage(message).driveFile?.change, "edited")
        let reply = card.replacingOccurrences(of: #""role":"user""#, with: #""role":"assistant""#)
        XCTAssertNil(try JSONDecoder().decode(ConversationMessage.self, from: Data(reply.utf8)).driveFile)
        let broken = card.replacingOccurrences(of: "0F8FAD5B-D9CB-469F-A165-70867728950E", with: "not-an-id")
        XCTAssertNil(try JSONDecoder().decode(ConversationMessage.self, from: Data(broken.utf8)).driveFile)
    }

    func testASpokenMessageCarriesTheFileOnBothRoutes() async throws {
        let (client, host, session) = fixture()
        defer { session.invalidateAndCancel() }
        let file = DriveFileReference(itemId: "0f8fad5b-d9cb-469f-a165-70867728950e", versionId: nil, name: "Story.md")
        let clip = Data("clip".utf8)
        let saved = try await client.sendFamilyVoiceMessage(clientMessageId: "v-1", audio: clip, mimeType: "audio/mp4", driveFile: file)
        XCTAssertEqual(saved, FamilyChatReceipt(messageId: "m-voice", sequence: 7, text: "spoken words"))
        var request = try XCTUnwrap(DriveRequests.shared.last(host))
        XCTAssertEqual(request.path, "/api/v1/family/main-chat/voice-messages")
        XCTAssertEqual(request.body?["driveFile"] as? [String: String], ["itemId": "0f8fad5b-d9cb-469f-a165-70867728950e"])
        XCTAssertEqual(request.body?["audio"] as? String, clip.base64EncodedString())

        _ = try await client.sendFamilyVoiceMessage(clientMessageId: "v-2", audio: clip, mimeType: "audio/mp4")
        request = try XCTUnwrap(DriveRequests.shared.last(host))
        XCTAssertNil(request.body?["driveFile"])

        let context = MessageClientContext(timeZone: "Asia/Shanghai", currentDate: "2026-12-09T08:00:00Z", file: file)
        let asked = try await client.sendVoiceMessage(clientMessageId: "v-3", audio: clip, mimeType: "audio/mp4", clientContext: context, route: .familyAskAgent)
        XCTAssertEqual(asked.text, "spoken words")
        request = try XCTUnwrap(DriveRequests.shared.last(host))
        XCTAssertEqual(request.path, "/api/v1/family/main-chat/agent/voice-messages")
        XCTAssertEqual((request.body?["clientContext"] as? [String: Any])?["file"] as? [String: String], ["itemId": "0f8fad5b-d9cb-469f-a165-70867728950e"])
    }

    func testAVoiceMessageKeepsItsSound() async throws {
        let (client, host, session) = fixture()
        defer { session.invalidateAndCancel() }
        _ = try await client.sendFamilyVoiceMessage(clientMessageId: "v-4", audio: Data("clip".utf8), mimeType: "audio/mp4", durationMs: 2300)
        let body = try XCTUnwrap(DriveRequests.shared.last(host)?.body)
        XCTAssertEqual(body["keepAudio"] as? Bool, true)
        XCTAssertEqual(body["durationMs"] as? Int, 2300)
        XCTAssertNil(body["text"])

        let message = try JSONDecoder().decode(ConversationMessage.self, from: Data(#"{"id":"m1","sequence":4,"role":"user","status":"completed","text":"see you at three","createdAt":"2026-12-25T08:00:00Z","updatedAt":"2026-12-25T08:00:00Z","parts":[{"type":"text","text":"see you at three"},{"type":"data-impo-voice","data":{"fileId":"upload_1","durationMs":2300,"mediaType":"audio/mp4","sizeBytes":4}}]}"#.utf8))
        XCTAssertEqual(message.voiceNote, VoiceNote(fileId: "upload_1", durationMs: 2300, sizeBytes: 4))
        XCTAssertEqual(message.text, "see you at three")
        XCTAssertEqual(StoreMessage(message).voiceNote, message.voiceNote)
    }

    func testARefusalForAFileThatIsGoneIsToldFromOtherFailures() async throws {
        let (client, host, session) = fixture()
        defer { session.invalidateAndCancel() }
        let file = DriveFileReference(itemId: "0f8fad5b-d9cb-469f-a165-70867728950e", name: "Story.md")
        do {
            _ = try await client.sendFamilyMessage(clientMessageId: "c-gone", text: "Blue is better.", driveFile: file)
            XCTFail("the message names a file that is no longer in Files")
        } catch {
            XCTAssertTrue(DriveFileReference.isUnavailable(error))
            XCTAssertEqual((error as? InstantAPIError)?.statusCode, 404)
        }
        XCTAssertEqual(DriveRequests.shared.last(host)?.path, "/api/v1/family/main-chat/messages")
        do {
            _ = try await client.saveDriveText(itemId: "item-stale", id: "v-new", baseVersionId: "v2", baseSha256: String(repeating: "a", count: 64), text: "Mine")
            XCTFail("the base version is stale")
        } catch {
            XCTAssertFalse(DriveFileReference.isUnavailable(error), "another refusal keeps its own handling")
        }
        XCTAssertFalse(DriveFileReference.isUnavailable(URLError(.timedOut)))
    }

    func testAStaleBaseVersionAnswersTheConflict() async throws {
        let (client, _, session) = fixture()
        defer { session.invalidateAndCancel() }
        do {
            _ = try await client.restoreDriveVersion(itemId: "item-stale", id: "version-new", baseVersionId: "v2", fromVersionId: "v1")
            XCTFail("Expected a conflict")
        } catch let error as InstantAPIError {
            XCTAssertEqual(error.statusCode, 409)
            XCTAssertEqual(error.code, "drive_version_conflict")
        }
    }
}

private struct DriveRequest {
    let method: String
    let path: String
    let query: [String: String]
    let owner: String?
    let body: [String: Any]?
}

private final class DriveRequests: @unchecked Sendable {
    static let shared = DriveRequests()
    private let lock = NSLock()
    private var requests: [String: [DriveRequest]] = [:]

    func record(_ request: DriveRequest, host: String) { lock.withLock { requests[host, default: []].append(request) } }
    func last(_ host: String) -> DriveRequest? { lock.withLock { requests[host]?.last } }
}

private final class DriveFixtureProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasSuffix(".drive-test.invalid") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        let url = request.url!
        let components = URLComponents(url: url, resolvingAgainstBaseURL: false)
        let query = Dictionary((components?.queryItems ?? []).map { ($0.name, $0.value ?? "") }, uniquingKeysWith: { first, _ in first })
        let data = requestData()
        let body = data.flatMap { try? JSONSerialization.jsonObject(with: $0, options: [.fragmentsAllowed]) as? [String: Any] }
        let method = request.httpMethod ?? "GET"
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer swift-drive-test")
        DriveRequests.shared.record(DriveRequest(method: method, path: url.path, query: query,
                                                 owner: request.value(forHTTPHeaderField: "Impo-Owner"), body: body), host: url.host!)
        let (status, answer) = Self.answer(method: method, path: url.path)
        let response = HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: try! JSONSerialization.data(withJSONObject: answer))
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}

    private func requestData() -> Data? {
        if let data = request.httpBody { return data }
        guard let stream = request.httpBodyStream else { return nil }
        stream.open()
        defer { stream.close() }
        var data = Data()
        var bytes = [UInt8](repeating: 0, count: 1024)
        while stream.hasBytesAvailable {
            let count = stream.read(&bytes, maxLength: bytes.count)
            if count <= 0 { break }
            data.append(contentsOf: bytes.prefix(count))
        }
        return data.isEmpty ? nil : data
    }

    private static func version(_ number: Int) -> [String: Any] {
        ["id": "v\(number)", "number": number, "baseVersionId": number > 1 ? "v\(number - 1)" : NSNull(), "fileId": "upload_v\(number)",
         "name": "beach.jpg", "mediaType": "image/jpeg", "sizeBytes": 2048, "sha256": String(repeating: "b", count: 64),
         "preview": ["fileId": "upload_preview", "width": 640, "height": 480],
         "author": NSNull(), "impo": true,
         "requestedBy": ["kind": "member", "userId": "u-li", "name": "Li", "imageUrl": NSNull(), "self": false],
         "createdAt": "2026-12-06T10:00:00.000Z"]
    }

    private static func item(_ id: String) -> [String: Any] {
        ["id": id, "parentId": NSNull(), "kind": "file", "name": "beach.jpg", "source": "chat", "sourceMessageId": "message-1",
         "createdBy": ["kind": "member", "userId": "u-me", "name": "Me", "imageUrl": NSNull(), "self": true],
         "createdAt": "2026-12-05T10:00:00.000Z", "updatedAt": "2026-12-06T10:00:00.000Z", "canHide": true,
         "fileId": "upload_v2", "currentVersion": version(2), "versionCount": 2]
    }

    private static func answer(method: String, path: String) -> (Int, [String: Any]) {
        if path.hasSuffix("/item-stale/versions") {
            return (409, ["error": ["code": "drive_version_conflict", "message": "Someone changed this file.", "retryable": false],
                          "currentVersion": version(3)])
        }
        if method == "DELETE" { return (200, ["hidden": true]) }
        if path.hasSuffix("/family/main-chat/voice-messages") { return (201, ["messageId": "m-voice", "sequence": 7, "text": "spoken words"]) }
        if path.hasSuffix("/family/main-chat/messages") {
            return (404, ["error": ["code": "drive_file_unavailable", "message": "This item is no longer in Files.", "retryable": false]])
        }
        if path.hasSuffix("/agent/voice-messages") { return (202, ["messageId": "m-asked", "submissionId": "s-asked", "text": "spoken words"]) }
        if path.hasSuffix("/item-merged/versions") {
            var merged = version(3)
            merged["merged"] = ["fromVersionId": "v1", "keptBoth": 1]
            return (201, ["item": item("item-merged"), "version": merged, "text": "One\nTheirs\nMine\n"])
        }
        if path.hasSuffix("/versions") { return (201, ["item": item("item-1"), "version": version(2)]) }
        if method == "GET" {
            let chatFiles: [String: Any] = ["id": "chat", "parentId": NSNull(), "kind": "folder", "name": "Chat files", "system": "chatFiles",
                                            "source": "chat", "sourceMessageId": NSNull(), "createdBy": NSNull(),
                                            "createdAt": "2026-12-01T10:00:00.000Z", "updatedAt": "2026-12-06T10:00:00.000Z",
                                            "canHide": false, "childCount": 12]
            return (200, ["items": [item("item-1"), chatFiles], "nextCursor": "cursor-2", "usage": ["bytes": 4096]])
        }
        return (method == "POST" ? 201 : 200, ["item": item("item-1")])
    }
}
