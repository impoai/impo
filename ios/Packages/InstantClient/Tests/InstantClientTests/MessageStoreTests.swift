import Foundation
import XCTest
@testable import InstantClient

/// contracts/message-store.md: every client runs the cases in contracts/fixtures/message-store.json.
final class MessageStoreTests: XCTestCase {
    private static let fixture = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().appendingPathComponent("../../../../../contracts/fixtures/message-store.json").standardized

    private func messages(_ value: Any?) throws -> [StoreMessage] {
        let data = try JSONSerialization.data(withJSONObject: value ?? [])
        return try JSONDecoder().decode([ConversationMessage].self, from: data).map(StoreMessage.init)
    }

    private func runs(_ value: Any?) throws -> [ActiveSubmission] {
        try JSONDecoder().decode([ActiveSubmission].self, from: JSONSerialization.data(withJSONObject: value ?? []))
    }

    private func effects(_ value: Any?) -> [StoreEffect] {
        (value as? [[String: Any]] ?? []).map { effect in
            effect["type"] as? String == "subscribe"
                ? .subscribe(effect["submissionId"] as! String)
                : .refresh(RefreshReason(rawValue: effect["reason"] as! String)!)
        }
    }

    /// Part types the store keeps for a message; iOS holds parts decoded, so only the history-only ones are listed.
    private func partTypes(_ message: StoreMessage) -> [String] {
        (message.gadget != nil ? ["data-impo-gadget"] : []) + (message.call != nil ? ["data-impo-call"] : [])
    }

    /// A held message that a read returns again takes the read's `author` (contracts/family.md, Authorship): the merge
    /// replaces the whole message, so a renamed member's newer name is never discarded once the server is asked again.
    func testAReReadReplacesAHeldMessagesAuthor() throws {
        func message(_ name: String, image: String?) throws -> [StoreMessage] {
            try messages([["id": "m1", "role": "user", "sequence": 3, "text": "QA family test 1", "status": "completed", "createdAt": "2026-11-12T22:54:00Z",
                           "parts": [["type": "text", "text": "QA family test 1"]],
                           "author": ["kind": "member", "userId": "u1", "name": name, "imageUrl": image.map { $0 as Any } ?? NSNull(), "self": false]]])
        }
        var store = MessageStore()
        store.restored(try message("Impo user", image: nil))
        XCTAssertEqual(store.messages.first?.author?.name, "Impo user", "the device cache's copy")
        store.readStarted("r1")
        _ = store.pageRead("r1", messages: try message("jian cai", image: "https://img.clerk.com/jian"), activeSubmissions: [])
        XCTAssertEqual(store.messages.map(\.author?.name), ["jian cai"])
        XCTAssertEqual(store.messages.first?.author?.imageUrl, "https://img.clerk.com/jian")
    }

    /// The server names an accepted message with its own id, not the client's (QA: client 3e279ead… answered
    /// messageId 9ef0f381…). The receipt's id holds the message, so history that returns it shows it once,
    /// and no message is ever kept under the client's id.
    func testAReceiptWhoseMessageIdIsNotTheClientIdShowsTheMessageOnce() throws {
        let clientID = "3e279ead-7a7a-4c24-8220-931b678563eb", messageID = "9ef0f381-bdd8-4012-86dc-af70c33bc0ae"
        var store = MessageStore()
        let effects = store.accepted(submissionId: "s1", messageId: messageID, text: "Lunch on Saturday?", createdAt: "2026-11-14T11:00:00Z")
        XCTAssertEqual(effects, [.subscribe("s1"), .refresh(.accepted)])
        XCTAssertEqual(store.messages.map(\.id), [messageID])
        XCTAssertTrue(store.working)
        store.readStarted("r1")
        let history = try messages([
            ["id": messageID, "role": "user", "sequence": 7, "text": "Lunch on Saturday?", "status": "completed", "createdAt": "2026-11-14T11:00:00Z",
             "parts": [["type": "text", "text": "Lunch on Saturday?"]]],
            ["id": "a1", "role": "assistant", "sequence": 8, "text": "**Yes**, see [plans](ai.impo://reply?text=Plans)", "status": "completed", "createdAt": "2026-11-14T11:00:05Z",
             "parts": [["type": "text", "text": "**Yes**, see [plans](ai.impo://reply?text=Plans)"]]],
        ])
        _ = store.pageRead("r1", messages: history, activeSubmissions: try runs([["submissionId": "s1", "messageId": "a1", "status": "completed"]]))
        XCTAssertEqual(store.messages.map(\.id), [messageID, "a1"], "one copy of the sent message, under the server's id")
        XCTAssertFalse(store.messages.contains { $0.id == clientID })
        XCTAssertEqual(store.messages.first?.sequence, 7)
        XCTAssertFalse(store.working, "the finished run is no longer followed")
    }

    func testSharedCases() throws {
        let root = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: Self.fixture)) as? [String: Any])
        let cases = try XCTUnwrap(root["cases"] as? [[String: Any]])
        XCTAssertFalse(cases.isEmpty)
        for testCase in cases {
            let name = testCase["name"] as! String
            var store = MessageStore()
            for (index, step) in (testCase["steps"] as! [[String: Any]]).enumerated() {
                let at = "\(name), step \(index + 1)"
                if let expect = step["expect"] as? [String: Any] {
                    if let expected = expect["messages"] as? [[String: String]] {
                        XCTAssertEqual(store.messages.map { ["id": $0.id, "status": $0.status, "text": $0.text] }, expected, at)
                    }
                    if let expected = expect["active"] as? [String] { XCTAssertEqual(store.active.sorted(), expected, at) }
                    if let expected = expect["working"] as? Bool { XCTAssertEqual(store.working, expected, at) }
                    if expect.keys.contains("connection") {
                        XCTAssertEqual(store.connection?.rawValue, expect["connection"] as? String, at)
                    }
                    if let sync = expect["syncAfter"] as? [String: Int] {
                        XCTAssertEqual(store.syncAfter(sync["latest"]!), sync["value"]!, at)
                    }
                    if let parts = expect["parts"] as? [String: [String]] {
                        for (id, types) in parts {
                            XCTAssertEqual(store.messages.first { $0.id == id }.map(partTypes), types, at)
                        }
                    }
                    continue
                }
                var returned: [StoreEffect] = []
                let read = step["read"] as? String ?? ""
                let submission = step["submissionId"] as? String ?? ""
                switch step["event"] as? String {
                case "restored": store.restored(try messages(step["messages"]))
                case "readStarted": store.readStarted(read)
                case "pageRead":
                    returned = store.pageRead(read, messages: try messages(step["messages"]), activeSubmissions: try runs(step["activeSubmissions"]))
                case "olderRead": store.olderRead(read, messages: try messages(step["messages"]))
                case "readFailed": store.readFailed(read)
                case "accepted":
                    returned = store.accepted(submissionId: submission, messageId: step["messageId"] as! String,
                        text: step["text"] as! String, createdAt: step["createdAt"] as? String)
                case "followed": returned = store.followed(submission)
                case "streamOpened": store.streamOpened(submission)
                case "streamUpdated":
                    let snapshot = step["snapshot"] as! [String: Any]
                    store.streamUpdated(submission, now: step["now"] as! String, snapshot: StreamSnapshot(
                        messageId: snapshot["messageId"] as? String, text: snapshot["text"] as! String, status: snapshot["status"] as? String,
                        finished: snapshot["finished"] as! Bool, failed: snapshot["error"] != nil))
                case "streamEnded":
                    returned = store.streamEnded(submission, outcome: StreamOutcome(rawValue: step["outcome"] as! String)!)
                case "reconnect": returned = store.reconnect()
                case let event: XCTFail("\(at): unknown event \(event ?? "nil")")
                }
                if step.keys.contains("effects") { XCTAssertEqual(returned, effects(step["effects"]), at) }
            }
        }
    }
}
