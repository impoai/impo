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

    func testTaskResultsKeepTheirOwnTaskWhenRestored() throws {
        let task = UUID().uuidString, run = UUID().uuidString, schedule = UUID().uuidString
        func result(_ id: String, _ sequence: Int, scheduled: Bool = false) -> [String: Any] {
            var data = ["taskId": id, "messageId": UUID().uuidString, "title": "  Report  "]
            if scheduled { data["scheduleId"] = schedule }
            return ["id": "result-\(sequence)", "sequence": sequence, "role": "assistant", "status": "completed", "text": "",
                    "parts": [["type": "data-impo-task-result", "data": data]]]
        }
        var store = MessageStore()
        store.restored(try messages([result(task, 1), result(run, 2, scheduled: true)]))
        XCTAssertEqual(store.messages.compactMap { $0.taskResult?.taskId }, [task, run])
        XCTAssertEqual(store.messages.compactMap { $0.taskResult?.scheduled }, [false, true])
        XCTAssertTrue(store.messages.allSatisfy { $0.isListed && $0.taskResult?.title == "Report" && $0.text.isEmpty })
        let posted = try XCTUnwrap(store.messages.last)
        for deliveredFirst in [false, true] {
            var timeline = ChatTimeline<String>()
            if deliveredFirst { timeline.rows([TimelineRow(posted)]) }
            timeline.send(TimelineSend(clientId: "ask", phase: .sent, wantsReply: true, local: "Question", sequence: 1, submissionId: "pending"))
            timeline.rows([TimelineRow(posted)])
            XCTAssertEqual(timeline.entries.map(\.key), ["ask", "reply:ask", posted.id])
            XCTAssertNil(timeline.entries.last?.clientId)
        }
        var missing = result(task, 3), user = result(task, 4)
        missing["body"] = "unavailable"
        user["role"] = "user"
        XCTAssertTrue(try messages([missing, user, result("../tasks", 5)]).allSatisfy { $0.taskResult == nil })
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

    /// Part types the store keeps for a message. iOS holds parts decoded: one `dynamic-tool` for each card or action,
    /// then the parts a stream never sends.
    private func partTypes(_ message: StoreMessage) -> [String] {
        Array(repeating: "dynamic-tool", count: message.browserViews.count + message.actions.count)
            + (message.gadget != nil ? ["data-impo-gadget"] : []) + (message.call != nil ? ["data-impo-call"] : [])
    }

    /// A fixture snapshot carries wire parts; the store takes them decoded, as the stream reducer gives them.
    private func snapshot(_ value: [String: Any]) throws -> StreamSnapshot {
        var snapshot = StreamSnapshot(messageId: value["messageId"] as? String, text: value["text"] as! String, status: value["status"] as? String,
            finished: value["finished"] as! Bool, failed: value["error"] != nil)
        let decoded = try messages([["id": "snapshot", "role": "assistant", "sequence": 0, "text": "", "status": "streaming", "parts": value["parts"] ?? []]])[0]
        snapshot.files = decoded.files; snapshot.actions = decoded.actions; snapshot.products = decoded.products
        snapshot.browserViews = decoded.browserViews
        return snapshot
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

    func testAFailedReplyKeepsTheCodesThatHaveTheirOwnNotice() throws {
        for code in ["max_steps", "content_policy_violation", "rebyte_turn_failed"] {
            var reducer = UIMessageReducer()
            for event in [
                #"{"type":"start","messageId":"reply"}"#,
                #"{"type":"text-start","id":"t1"}"#,
                #"{"type":"text-delta","id":"t1","delta":"Partial answer"}"#,
                #"{"type":"text-end","id":"t1"}"#,
                #"{"type":"error","errorText":"\#(code)"}"#,
                #"{"type":"finish"}"#,
            ] { try reducer.consume(event) }
            var store = MessageStore()
            store.streamOpened("s1")
            store.streamUpdated("s1", now: "2026-12-02T00:00:00Z", snapshot: StreamSnapshot(reducer.state))
            let message = try XCTUnwrap(store.messages.first)
            XCTAssertEqual(message.status, "failed")
            XCTAssertEqual(message.text, "Partial answer")
            XCTAssertEqual(message.replyError, code == "rebyte_turn_failed" ? nil : code)
        }
        XCTAssertEqual(ReplyError.notice("max_steps"), "This reply reached its step limit. Send a message to continue.")
        XCTAssertEqual(ReplyError.notice("content_policy_violation"), "The model blocked this reply after a content safety check.")
        XCTAssertNil(ReplyError.notice("rebyte_turn_failed"))
        XCTAssertNil(ReplyError.notice(nil))
    }

    /// The device record is a page of the sync feed: it adds and updates, it never takes a message away, and only
    /// `deleted` removes one (contracts/timeline.md, Existence).
    func testADeviceRecordPageNeverRemovesAMessageAndDeletedDoes() throws {
        func row(_ id: String, _ sequence: Int, _ text: String, _ status: String, role: String = "assistant") -> [String: Any] {
            ["id": id, "role": role, "sequence": sequence, "text": text, "status": status, "createdAt": "2026-12-07T10:00:00Z"]
        }
        let older = [row("q0", 1, "Earlier", "completed", role: "user"), row("a0", 2, "Earlier answer", "completed")]
        var store = MessageStore()
        XCTAssertEqual(store.localRead(try messages(older), activeSubmissions: [], confirmsActive: false), [])
        _ = store.followed("s1")
        store.streamOpened("s1")
        store.streamUpdated("s1", now: "2026-12-07T10:00:01Z", snapshot: StreamSnapshot(messageId: "r1", text: "First words", status: nil, finished: false, failed: false))
        XCTAssertEqual(store.openStreams, ["s1"])
        XCTAssertEqual(store.submission(of: "r1"), "s1")
        XCTAssertEqual(store.reply(to: "s1"), "r1")
        XCTAssertNil(store.reply(to: "s9"))
        XCTAssertFalse(store.isPlaced("r1"), "no read has said where the reply is")
        _ = store.localRead(try messages(older), activeSubmissions: [], confirmsActive: true)
        XCTAssertEqual(store.messages.map(\.id), ["q0", "a0", "r1"], "a page without the reply does not remove it")
        XCTAssertEqual(store.active, ["s1"], "a page that does not know the run does not end it while its stream is open")
        store.stopFollowing()
        XCTAssertEqual(store.openStreams, [])
        XCTAssertFalse(store.working, "nothing is followed until a read or a receipt names a run again")
        XCTAssertEqual(store.messages.last?.text, "First words", "the reply stays")
        _ = store.localRead(try messages(older + [row("q1", 3, "Question", "completed", role: "user"), row("r1", 4, "", "running")]),
                            activeSubmissions: try runs([["submissionId": "s1", "messageId": "r1", "status": "running"]]), confirmsActive: true)
        XCTAssertEqual(store.messages.map(\.id), ["q0", "a0", "q1", "r1"])
        XCTAssertEqual(store.messages.last?.sequence, 4)
        XCTAssertTrue(store.isPlaced("r1"))
        _ = store.localRead(try messages(older), activeSubmissions: [], confirmsActive: true)
        XCTAssertEqual(store.messages.map(\.id), ["q0", "a0", "q1", "r1"], "a shorter page removes nothing")
        XCTAssertFalse(store.working)
        store.streamOpened("s2")
        store.streamUpdated("s2", now: "2026-12-07T10:00:02Z", snapshot: StreamSnapshot(messageId: "r2", text: "Second", status: nil, finished: false, failed: false))
        store.deleted(["r1", "r2"])
        XCTAssertEqual(store.messages.map(\.id), ["q0", "a0", "q1"], "deleted messages go")
        XCTAssertEqual(store.openStreams, [], "and the stream that wrote one ends")
        XCTAssertNil(store.submission(of: "r2"))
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
                    for (id, names) in expect["fields"] as? [String: [String]] ?? [:] {
                        let message = store.messages.first { $0.id == id }
                        let held = [("author", message?.author != nil), ("trace", message?.trace != nil), ("usage", message?.usage != nil)]
                        XCTAssertEqual(held.filter { $0.1 }.map { $0.0 }, names, at)
                    }
                    for (id, cards) in expect["cards"] as? [String: [String]] ?? [:] {
                        XCTAssertEqual(store.messages.first { $0.id == id }?.browserViews.map(\.browserId), cards, at)
                    }
                    for (id, names) in expect["files"] as? [String: [String]] ?? [:] {
                        XCTAssertEqual(store.messages.first { $0.id == id }?.files.map(\.name), names, at)
                    }
                    for (id, sets) in expect["products"] as? [String: [String]] ?? [:] {
                        XCTAssertEqual(store.messages.first { $0.id == id }?.products.map(\.selectionId), sets, at)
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
                    store.streamUpdated(submission, now: step["now"] as! String, snapshot: try snapshot(step["snapshot"] as! [String: Any]))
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
