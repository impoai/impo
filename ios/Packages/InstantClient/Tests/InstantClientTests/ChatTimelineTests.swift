import Foundation
import XCTest
@testable import InstantClient

/// contracts/timeline.md: every client runs the cases in contracts/fixtures/timeline.json, in every order
/// their events allow.
final class ChatTimelineTests: XCTestCase {
    private static let fixture = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().appendingPathComponent("../../../../../contracts/fixtures/timeline.json").standardized

    private struct Shown: Equatable {
        var key: String
        var text: String
        var open: Bool
        var phase: String?
        var sequence: Int?
        var server: String?
        var ended: Bool
    }

    private func shown(_ timeline: ChatTimeline<String>) -> [Shown] {
        timeline.entries.map { entry in
            Shown(key: entry.key, text: entry.server?.text ?? entry.local ?? "", open: entry.open, phase: entry.phase?.rawValue,
                  sequence: entry.sequence, server: entry.server?.id,
                  ended: entry.server.map { $0.isTerminal || $0.bodyUnavailable } ?? false)
        }
    }

    private func apply(_ event: [String: Any], to timeline: inout ChatTimeline<String>) {
        switch event["event"] as? String {
        case "send":
            timeline.send(TimelineSend(clientId: event["clientId"] as! String, phase: TimelinePhase(rawValue: event["phase"] as! String)!,
                wantsReply: event["wantsReply"] as? Bool ?? false, local: event["local"] as? String ?? "",
                serverMessageId: event["serverMessageId"] as? String, sequence: event["sequence"] as? Int,
                submissionId: event["submissionId"] as? String, replyMessageId: event["replyMessageId"] as? String))
        case "rows":
            timeline.rows((event["rows"] as? [[String: Any]] ?? []).map { row in
                let sequence = row["sequence"] as? Int
                var message = StoreMessage(id: row["id"] as! String, role: row["role"] as! String, sequence: sequence ?? 1_000_000,
                    text: row["text"] as? String ?? "", status: row["status"] as? String ?? "completed", createdAt: nil)
                message.clientMessageId = row["clientMessageId"] as? String
                var copy = TimelineRow(message, placed: sequence != nil, submissionId: row["submissionId"] as? String)
                copy.quiet = row["quiet"] as? Bool ?? false
                return copy
            })
        case "runs": timeline.runs(Set(event["active"] as? [String] ?? []))
        case "settle": timeline.settle()
        case "delivered": timeline.delivered(event["clientId"] as! String)
        case "discard": timeline.discard(event["clientId"] as! String)
        case "remove": timeline.remove(Set(event["ids"] as? [String] ?? []))
        case "reset": timeline.reset()
        case let other: XCTFail("unknown event \(other ?? "nil")")
        }
    }

    /// The invariants every event must keep (contracts/timeline.md, Fixture format).
    private func check(_ before: [Shown], _ after: [Shown], event: [String: Any], _ at: String) {
        let keys = after.map(\.key)
        XCTAssertEqual(Set(keys).count, keys.count, "\(at): a key shows twice")
        let servers = after.compactMap(\.server)
        XCTAssertEqual(Set(servers).count, servers.count, "\(at): one server message shows twice")
        let name = event["event"] as? String ?? ""
        let mayRemove = ["discard", "remove", "reset", "settle"].contains(name)
        for entry in before where !keys.contains(entry.key) {
            XCTAssertTrue(mayRemove, "\(at): \(entry.key) left the list")
        }
        let kept = Set(keys)
        XCTAssertEqual(before.map(\.key).filter(kept.contains), keys.filter(Set(before.map(\.key)).contains), "\(at): entries changed order")
        let placed = after.compactMap(\.sequence)
        XCTAssertEqual(placed, placed.sorted(), "\(at): sequences are out of order")
        for (index, entry) in after.enumerated() where entry.key.hasPrefix("reply:") {
            XCTAssertTrue(index > 0 && after[index - 1].key == String(entry.key.dropFirst("reply:".count)), "\(at): \(entry.key) is not under its question")
        }
        for entry in after {
            guard let old = before.first(where: { $0.key == entry.key }), !entry.ended else { continue }
            XCTAssertGreaterThanOrEqual(entry.text.count, old.text.count, "\(at): \(entry.key) got shorter")
        }
    }

    /// Every order of `events` in which each one comes after the events it names.
    private func orders(_ events: [[String: Any]]) -> [[Int]] {
        let ids = events.map { $0["id"] as! String }
        let needs = events.map { Set(($0["after"] as? [String] ?? []).map { ids.firstIndex(of: $0)! }) }
        var result: [[Int]] = []
        func extend(_ order: [Int]) {
            if order.count == events.count { result.append(order); return }
            for index in events.indices where !order.contains(index) && needs[index].isSubset(of: order) { extend(order + [index]) }
        }
        extend([])
        return result
    }

    func testSharedCasesInEveryOrder() throws {
        let root = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: Self.fixture)) as? [String: Any])
        let cases = try XCTUnwrap(root["cases"] as? [[String: Any]])
        XCTAssertFalse(cases.isEmpty)
        for testCase in cases {
            let name = testCase["name"] as! String
            let events = testCase["events"] as! [[String: Any]]
            let expected = (testCase["expect"] as! [[String: Any]]).map { $0 }
            let all = orders(events)
            XCTAssertFalse(all.isEmpty, "\(name): no order satisfies the constraints")
            for order in all {
                let path = order.map { events[$0]["id"] as! String }.joined(separator: " → ")
                var timeline = ChatTimeline<String>()
                for event in testCase["setup"] as? [[String: Any]] ?? [] { apply(event, to: &timeline) }
                for index in order {
                    let before = shown(timeline)
                    apply(events[index], to: &timeline)
                    check(before, shown(timeline), event: events[index], "\(name) [\(path)] at \(events[index]["id"] as! String)")
                }
                let result = shown(timeline)
                XCTAssertEqual(result.map(\.key), expected.map { $0["key"] as! String }, "\(name) [\(path)]: keys")
                for (entry, want) in zip(result, expected) {
                    XCTAssertEqual(entry.text, want["text"] as? String ?? "", "\(name) [\(path)]: text of \(entry.key)")
                    XCTAssertEqual(entry.open, want["open"] as? Bool ?? false, "\(name) [\(path)]: open of \(entry.key)")
                    if let phase = want["phase"] as? String { XCTAssertEqual(entry.phase, phase, "\(name) [\(path)]: phase of \(entry.key)") }
                }
            }
        }
    }

    /// T1 (nav/verify-jump-r1.md): a plain Group message. The receipt comes first, then a page of the device record
    /// that does not have the message yet, then the sync. The row is there after every step, under one key.
    func testAPlainGroupMessageStaysBetweenTheReceiptAndTheSync() {
        func row(_ id: String, _ sequence: Int, _ text: String, client: String? = nil) -> TimelineRow {
            var message = StoreMessage(id: id, role: "user", sequence: sequence, text: text, status: "completed", createdAt: "2026-12-08T00:20:00Z")
            message.clientMessageId = client
            return TimelineRow(message)
        }
        var timeline = ChatTimeline<String>()
        timeline.rows([row("m1", 1, "Earlier")])
        timeline.send(TimelineSend(clientId: "c1", phase: .sending, wantsReply: false, local: "Hello"))
        XCTAssertEqual(timeline.entries.map(\.key), ["m1", "c1"])
        timeline.send(TimelineSend(clientId: "c1", phase: .sent, wantsReply: false, local: "Hello", serverMessageId: "m2", sequence: 2))
        XCTAssertEqual(timeline.entries.map(\.key), ["m1", "c1"], "the receipt changes no row")
        timeline.delivered("c1")
        XCTAssertEqual(timeline.entries.last?.local, "Hello", "the saved input stays the row's content until the server copy is here")
        timeline.rows([row("m1", 1, "Earlier")])
        XCTAssertEqual(timeline.entries.map(\.key), ["m1", "c1"], "a page without the message does not remove it")
        timeline.rows([])
        XCTAssertEqual(timeline.entries.map(\.key), ["m1", "c1"], "nor does an empty page")
        timeline.rows([row("m1", 1, "Earlier"), row("m2", 2, "Hello", client: "c1")])
        XCTAssertEqual(timeline.entries.map(\.key), ["m1", "c1"], "the sync fills the same row")
        XCTAssertEqual(timeline.entries.last?.server?.id, "m2")
        XCTAssertEqual(timeline.entries.last?.sequence, 2)
        timeline.delivered("c1")
        XCTAssertNil(timeline.entries.last?.local)
        XCTAssertEqual(timeline.entries.last?.phase, .sent)
    }

    /// An empty Group (R2): the list is never empty again after the tap, so the empty state cannot come back.
    func testTheFirstMessageOfAnEmptyChatNeverLeaves() {
        var timeline = ChatTimeline<String>()
        timeline.send(TimelineSend(clientId: "c1", phase: .sending, wantsReply: false, local: "First"))
        timeline.send(TimelineSend(clientId: "c1", phase: .sent, wantsReply: false, local: "First", serverMessageId: "m1", sequence: 1))
        timeline.rows([])
        XCTAssertEqual(timeline.entries.map(\.key), ["c1"])
        var message = StoreMessage(id: "m1", role: "user", sequence: 1, text: "First", status: "completed", createdAt: nil)
        message.clientMessageId = "c1"
        timeline.rows([TimelineRow(message)])
        XCTAssertEqual(timeline.entries.map(\.key), ["c1"])
    }

    /// A reply is one row: Thinking, text and the end are states of the entry under the question.
    func testThinkingIsAStateOfTheReplyRow() {
        func reply(_ text: String, _ status: String, sequence: Int? = nil) -> TimelineRow {
            TimelineRow(StoreMessage(id: "a1", role: "assistant", sequence: sequence ?? 9, text: text, status: status, createdAt: nil),
                        placed: sequence != nil, submissionId: "s1")
        }
        var timeline = ChatTimeline<String>()
        timeline.send(TimelineSend(clientId: "c1", phase: .sending, wantsReply: true, local: "Ask"))
        XCTAssertEqual(timeline.entries.map(\.key), ["c1"], "Thinking does not show before the receipt")
        timeline.send(TimelineSend(clientId: "c1", phase: .sent, wantsReply: true, local: "Ask", serverMessageId: "u1", submissionId: "s1"))
        XCTAssertEqual(timeline.entries.map(\.key), ["c1", "reply:c1"])
        XCTAssertEqual(timeline.entries.last?.open, true, "Thinking shows from the receipt")
        XCTAssertEqual(timeline.entries.last?.shows, false)
        timeline.runs(["s1"])
        timeline.rows([reply("Hel", "streaming")])
        timeline.rows([reply("Hello", "streaming")])
        XCTAssertEqual(timeline.entries.map(\.key), ["c1", "reply:c1"])
        XCTAssertEqual(timeline.entries.last?.server?.text, "Hello")
        timeline.rows([reply("", "streaming", sequence: 2)])
        XCTAssertEqual(timeline.entries.last?.server?.text, "Hello", "the device record's empty copy does not empty the row")
        XCTAssertEqual(timeline.entries.last?.sequence, 2)
        timeline.runs([])
        timeline.settle()
        XCTAssertEqual(timeline.entries.last?.open, false, "after the last read nothing more will come")
        XCTAssertEqual(timeline.entries.map(\.key), ["c1", "reply:c1"], "a reply with text stays")
        timeline.rows([reply("Hello.", "completed", sequence: 2)])
        XCTAssertEqual(timeline.entries.last?.server?.text, "Hello.")
        timeline.runs(["s1"])
        XCTAssertEqual(timeline.entries.last?.open, false, "a reply that ended never opens again")
    }

    /// A gadget event or a Live session may get no answer, so its reply has no row before its first content.
    /// A voice message expects an answer: its reply shows Thinking from the first sign.
    func testTheAnswerToAGadgetEventHasNoRowBeforeItsFirstContent() {
        func question(_ origin: GadgetOrigin) -> TimelineRow {
            var message = StoreMessage(id: "q1", role: "user", sequence: 1, text: "Door opened", status: "completed", createdAt: nil)
            message.gadget = origin
            return TimelineRow(message)
        }
        func reply(_ text: String, _ status: String) -> TimelineRow {
            TimelineRow(StoreMessage(id: "a1", role: "assistant", sequence: 2, text: text, status: status, createdAt: nil), submissionId: "s1")
        }
        let live = GadgetOrigin.liveSession(startedAt: "2026-12-08T00:00:00Z", endedAt: "2026-12-08T00:05:00Z", transcript: [])
        for origin in [GadgetOrigin.event(name: "door_opened", label: "Door opened"), live] {
            var timeline = ChatTimeline<String>()
            timeline.runs(["s1"])
            timeline.rows([question(origin), reply("", "accepted")])
            timeline.rows([reply("", "streaming")])
            XCTAssertEqual(timeline.entries.map(\.key), ["q1"], "a run that may stay quiet draws no Thinking row")
            var quiet = timeline
            quiet.rows([reply("", "completed")])
            quiet.runs([])
            quiet.settle()
            XCTAssertEqual(quiet.entries.map(\.key), ["q1"], "a quiet run never had a row, so nothing leaves")
            timeline.rows([reply("Welcome", "streaming")])
            XCTAssertEqual(timeline.entries.map(\.key), ["q1", "a1"], "the row comes with the first words")
            XCTAssertEqual(timeline.entries.last?.open, true)
            timeline.rows([reply("Welcome home.", "completed")])
            timeline.runs([])
            timeline.settle()
            XCTAssertEqual(timeline.entries.map(\.key), ["q1", "a1"])
            XCTAssertEqual(timeline.entries.last?.open, false)
        }
        var voice = ChatTimeline<String>()
        voice.runs(["s1"])
        voice.rows([question(.voice), reply("", "accepted")])
        XCTAssertEqual(voice.entries.map(\.key), ["q1", "a1"], "words said to the gadget expect an answer")
        XCTAssertEqual(voice.entries.last?.open, true)
    }

    /// Round 4 (nav/verify-timeline-4.md): a Personal send the server rejected once. The reply slot comes with the
    /// receipt, so the failure has no row to take back, and Retry and Delete touch only what their names say.
    func testASendThatFailsNeverHasAReplySlot() {
        func send(_ phase: TimelinePhase, run: String? = nil) -> TimelineSend<String> {
            TimelineSend(clientId: "c1", phase: phase, wantsReply: true, local: "Ask", serverMessageId: run.map { _ in "u1" }, submissionId: run)
        }
        func earlier() -> ChatTimeline<String> {
            var timeline = ChatTimeline<String>()
            timeline.rows([TimelineRow(StoreMessage(id: "u0", role: "user", sequence: 1, text: "Earlier", status: "completed", createdAt: nil)),
                           TimelineRow(StoreMessage(id: "a0", role: "assistant", sequence: 2, text: "Earlier answer", status: "completed", createdAt: nil))])
            return timeline
        }
        var timeline = earlier()
        for phase in [TimelinePhase.sending, .failed, .sending, .failed, .sending] {
            timeline.send(send(phase))
            XCTAssertEqual(timeline.entries.map(\.key), ["u0", "a0", "c1"], "\(phase.rawValue): no row comes or leaves before the receipt")
            XCTAssertEqual(timeline.entries.last?.phase, phase)
        }
        timeline.runs(["s1"])
        timeline.send(send(.sent, run: "s1"))
        XCTAssertEqual(timeline.entries.map(\.key), ["u0", "a0", "c1", "reply:c1"], "the receipt adds the reply's row")
        XCTAssertEqual(timeline.entries.last?.open, true)
        timeline.send(send(.failed))
        XCTAssertEqual(timeline.entries.map(\.key), ["u0", "a0", "c1", "reply:c1"], "no later send takes the slot back")
        XCTAssertEqual(timeline.entries[2].phase, .sent, "sent never goes back")

        var deleted = earlier()
        deleted.send(send(.sending))
        deleted.send(send(.failed))
        deleted.discard("c1")
        XCTAssertEqual(deleted.entries.map(\.key), ["u0", "a0"], "Delete removes the failed message and nothing else")
    }

    func testRetryMovesAFailedSendWithoutAServerCopyOrSequenceToTheEnd() {
        func send(_ id: String, _ phase: TimelinePhase, server: String? = nil, sequence: Int? = nil) -> TimelineSend<String> {
            TimelineSend(clientId: id, phase: phase, wantsReply: false, local: id, serverMessageId: server, sequence: sequence)
        }
        var timeline = ChatTimeline<String>()
        timeline.rows([TimelineRow(StoreMessage(id: "u0", role: "user", sequence: 1, text: "Earlier", status: "completed", createdAt: nil))])
        timeline.send(send("a", .sending))
        timeline.send(send("a", .failed))
        timeline.send(send("b", .sending))
        timeline.send(send("b", .sent, server: "u-b"))
        timeline.send(send("c", .sending))
        timeline.send(send("a", .failed))
        XCTAssertEqual(timeline.entries.map(\.key), ["u0", "a", "b", "c"], "a failed message keeps its place")
        timeline.send(send("a", .sending))
        XCTAssertEqual(timeline.entries.map(\.key), ["u0", "b", "c", "a"], "Retry moves it to the end at once")
        XCTAssertEqual(timeline.entries.last?.phase, .sending)
        timeline.send(send("a", .sending))
        timeline.send(send("c", .sending))
        XCTAssertEqual(timeline.entries.map(\.key), ["u0", "b", "c", "a"], "no other send moves an entry")
        timeline.send(send("a", .sent, server: "u-a"))
        timeline.rows([TimelineRow(StoreMessage(id: "u-b", role: "user", sequence: 2, text: "b", status: "completed", createdAt: nil)),
                       TimelineRow(StoreMessage(id: "u-a", role: "user", sequence: 3, text: "a", status: "completed", createdAt: nil))])
        XCTAssertEqual(timeline.entries.map(\.key), ["u0", "b", "c", "a"], "the server copies take the rows where they are")

        var placed = ChatTimeline<String>()
        placed.rows([TimelineRow(StoreMessage(id: "u0", role: "user", sequence: 1, text: "Earlier", status: "completed", createdAt: nil))])
        placed.send(send("d", .failed, sequence: 2))
        placed.send(send("e", .sending))
        placed.send(send("d", .sending, sequence: 2))
        XCTAssertEqual(placed.entries.map(\.key), ["u0", "d", "e"], "a send the server placed keeps its sequence order")
    }
}
