import Foundation
import InstantClient
import XCTest
@testable import Instant

final class ConversationStoreTests: XCTestCase {
    func testCorruptAndMismatchedCacheFilesCannotAdvanceTheHistoryCursor() throws {
        let store = ConversationStore(scope: "cache-test-\(UUID().uuidString)")
        defer { store.reset() }
        store.store(try page(sequence: 1, text: "Saved reply"))
        let directory = store.directory.appendingPathComponent("messages")
        try Data("partial json".utf8).write(to: directory.appendingPathComponent("000000000003.json"))
        let mismatched = try page(sequence: 2, text: "Wrong filename").rawMessages[0]
        try mismatched.write(to: directory.appendingPathComponent("000000000004.json"))
        XCTAssertEqual(store.newestSequence, 1)
        XCTAssertEqual(store.latest(1).map(\.text), ["Saved reply"])
        XCTAssertEqual(store.before(5, limit: 1).map(\.sequence), [1])
        store.store(try page(sequence: 3, text: "Recovered from server"))
        XCTAssertEqual(store.newestSequence, 3)
        XCTAssertEqual(store.latest(1).map(\.text), ["Recovered from server"])
    }

    func testBlankTerminalRowsStayRefetchableAndCardOnlyRowsAreStored() throws {
        let store = ConversationStore(scope: "cache-test-\(UUID().uuidString)")
        defer { store.reset() }
        store.store(try page(sequence: 1, text: "", role: "user"))
        store.store(try page(sequence: 2, text: ""))
        XCTAssertNil(store.newestSequence)
        let part: [String: Any] = ["type": "data-instant-file", "data": [
            "schemaVersion": 1, "fileId": "file-a", "name": "Report.pdf", "mediaType": "application/pdf", "sizeBytes": 42,
        ]]
        let card = try page(sequence: 3, text: "", parts: [part])
        XCTAssertFalse(card.messages[0].files.isEmpty)
        store.store(card)
        XCTAssertEqual(store.newestSequence, 3)
        XCTAssertEqual(store.latest().first?.files.first?.fileId, "file-a")
    }

    private func page(sequence: Int, text: String, role: String = "assistant", parts: [[String: Any]] = []) throws -> ConversationPage {
        let message: [String: Any] = ["id": "message-\(sequence)", "role": role, "sequence": sequence,
            "text": text, "status": "completed", "createdAt": "2026-10-16T00:00:00Z", "parts": parts]
        let data = try JSONSerialization.data(withJSONObject: ["conversationId": "main", "messages": [message],
            "activeSubmissions": [], "hasMore": false, "nextAfterSequence": sequence])
        return try JSONDecoder().decode(ConversationPage.self, from: data)
    }
}
