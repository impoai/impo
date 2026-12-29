import Foundation
import XCTest
@testable import InstantClient

final class OutgoingQueueTests: XCTestCase {
    struct Fixture: Decodable {
        let contract: String
        let version: Int
        let events: [String: String]
        let cases: [Case]
    }
    struct Case: Decodable {
        let id: String
        let unconfirmedLimit: Int?
        let entries: [OutgoingQueue.Entry]
        let actions: [Action]
        let expected: Expected
    }
    struct Action: Decodable {
        enum Kind: String, Decodable, CaseIterable { case capture, start, fail, accept, retry, dismiss, restore }
        let type: Kind
        let clientId: String?
    }
    struct Expected: Decodable {
        let order: [String]
        let phases: [String: OutgoingDelivery.Phase]
        let next: String?
        let canSend: Bool
        let lastCaptureRefused: Bool?
    }

    func testEveryPortableCase() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("../../../../../contracts/outgoing-queue.v1.json").standardized
        let data = try Data(contentsOf: url)
        try Self.checkKnownFields(data)
        let fixture = try JSONDecoder().decode(Fixture.self, from: data)
        XCTAssertEqual(fixture.contract, "impo-outgoing-queue/v1")
        XCTAssertEqual(fixture.version, 1)
        XCTAssertEqual(Set(fixture.events.keys), Set(Action.Kind.allCases.map(\.rawValue)))
        let known = ["QUEUE-01-failed-does-not-block-send", "QUEUE-02-failed-stays-in-place", "QUEUE-03-one-in-flight",
                     "QUEUE-04-next-after-accept", "QUEUE-05-next-after-failure", "QUEUE-06-retry-moves-to-end",
                     "QUEUE-07-retry-waits-for-in-flight", "QUEUE-08-definitive-failure-has-no-retry", "QUEUE-09-dismiss-only-failed",
                     "QUEUE-10-several-failed", "QUEUE-11-cap-refuses", "QUEUE-12-accepted-do-not-count", "QUEUE-13-dismiss-frees-cap",
                     "QUEUE-14-restore", "QUEUE-15-capture-order", "QUEUE-16-late-acceptance-of-failed", "QUEUE-17-start-only-next"]
        XCTAssertEqual(fixture.cases.map(\.id), known)
        for item in fixture.cases {
            var queue = OutgoingQueue(item.entries, unconfirmedLimit: item.unconfirmedLimit ?? OutgoingQueue.unconfirmedLimit)
            var lastCaptureRefused: Bool?
            for action in item.actions {
                let id = action.clientId ?? ""
                switch action.type {
                case .capture: lastCaptureRefused = !queue.capture(id)
                case .start: queue.start(id)
                case .fail: queue.fail(id)
                case .accept: queue.accept(id)
                case .retry: queue.retry(id)
                case .dismiss: queue.dismiss(id)
                case .restore: queue.restore()
                }
            }
            XCTAssertEqual(queue.order, item.expected.order, item.id)
            XCTAssertEqual(Dictionary(uniqueKeysWithValues: queue.entries.map { ($0.clientId, $0.phase) }), item.expected.phases, item.id)
            XCTAssertEqual(queue.next, item.expected.next, item.id)
            XCTAssertEqual(queue.canSend, item.expected.canSend, item.id)
            if let refused = item.expected.lastCaptureRefused { XCTAssertEqual(lastCaptureRefused, refused, item.id) }
        }
    }

    func testUnknownEventOrFieldFails() throws {
        XCTAssertThrowsError(try JSONDecoder().decode(Action.self, from: Data(#"{"type":"jump","clientId":"a"}"#.utf8)))
        let extraField = Data(#"{"contract":"impo-outgoing-queue/v1","version":1,"events":{},"cases":[{"id":"x","entries":[],"actions":[],"expected":{"order":[],"phases":{},"next":null,"canSend":true},"surprise":1}]}"#.utf8)
        XCTAssertThrowsError(try Self.checkKnownFields(extraField))
        let extraEntryField = Data(#"{"contract":"impo-outgoing-queue/v1","version":1,"events":{},"cases":[{"id":"x","entries":[{"clientId":"a","phase":"failed","attempt":2}],"actions":[],"expected":{"order":["a"],"phases":{"a":"failed"},"next":null,"canSend":true}}]}"#.utf8)
        XCTAssertThrowsError(try Self.checkKnownFields(extraEntryField))
    }

    func testRestoreKeepsAnUnattemptedMessageThatWaitsForTheAccount() {
        var queue = OutgoingQueue([.init(clientId: "waiting"), .init(clientId: "sent", phase: .sending), .init(clientId: "other")])
        queue.restore(keeping: ["waiting"])
        XCTAssertEqual(queue.entries.map(\.phase), [.preparing, .failed, .failed])
        XCTAssertEqual(queue.next, "waiting")
    }

    func testSendWithoutTheFileMovesADefinitiveFailureToTheEnd() {
        var queue = OutgoingQueue([.init(clientId: "refused", phase: .failed), .init(clientId: "later", phase: .accepted)])
        XCTAssertFalse(queue.retry("refused"))
        XCTAssertTrue(queue.requeue("refused"))
        XCTAssertEqual(queue.order, ["later", "refused"])
        XCTAssertEqual(queue.next, "refused")
        XCTAssertFalse(queue.requeue("later"))
    }

    func testTheFiftyFirstUnconfirmedMessageIsRefused() {
        var queue = OutgoingQueue()
        for index in 0..<50 { XCTAssertTrue(queue.capture("m\(index)")) }
        XCTAssertFalse(queue.canSend)
        XCTAssertFalse(queue.capture("m50"))
        XCTAssertTrue(queue.start("m0"))
        XCTAssertTrue(queue.accept("m0"))
        XCTAssertTrue(queue.capture("m50"))
        XCTAssertFalse(queue.capture("m50"))
    }

    private struct UnknownField: Error { let path: String }

    private static func checkKnownFields(_ data: Data) throws {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw UnknownField(path: "$") }
        try only(root, ["contract", "version", "description", "events", "cases"], "$")
        for (index, value) in (root["cases"] as? [Any] ?? []).enumerated() {
            let path = "cases[\(index)]"
            guard let item = value as? [String: Any] else { throw UnknownField(path: path) }
            try only(item, ["id", "unconfirmedLimit", "entries", "actions", "expected"], path)
            for entry in item["entries"] as? [Any] ?? [] {
                guard let entry = entry as? [String: Any] else { throw UnknownField(path: path + ".entries") }
                try only(entry, ["clientId", "phase", "retryable"], path + ".entries")
            }
            for action in item["actions"] as? [Any] ?? [] {
                guard let action = action as? [String: Any] else { throw UnknownField(path: path + ".actions") }
                try only(action, ["type", "clientId"], path + ".actions")
            }
            guard let expected = item["expected"] as? [String: Any] else { throw UnknownField(path: path + ".expected") }
            try only(expected, ["order", "phases", "next", "canSend", "lastCaptureRefused"], path + ".expected")
        }
    }

    private static func only(_ object: [String: Any], _ known: Set<String>, _ path: String) throws {
        if let field = object.keys.first(where: { !known.contains($0) }) { throw UnknownField(path: path + "." + field) }
    }
}
