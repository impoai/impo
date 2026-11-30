import Foundation
import XCTest
@testable import InstantClient

final class OutgoingDeliveryTests: XCTestCase {
    struct Fixture: Decodable {
        let contract: String
        let version: Int
        let lifecycleCases: [Lifecycle]
        let projectionCases: [Projection]
    }
    struct Lifecycle: Decodable {
        let id: String
        let initial: OutgoingDelivery
        let events: [OutgoingDelivery.Event]
        let expected: Expected?
    }
    struct Expected: Decodable, Equatable {
        let scope: String
        let clientId: String
        let text: String
        let phase: OutgoingDelivery.Phase
        let attempt: Int
        let receiptKey: String?
        let serverMessageId: String?
        let failureCode: String?
        let canRetry: Bool
        init(_ state: OutgoingDelivery) {
            scope = state.scope; clientId = state.clientId; text = state.text; phase = state.phase; attempt = state.attempt
            receiptKey = state.receiptKey; serverMessageId = state.serverMessageId; failureCode = state.failureCode; canRetry = state.canRetry
        }
    }
    struct Projection: Decodable {
        let id: String
        let activeScope: String
        let outgoing: OutgoingDelivery?
        let canonical: [OutgoingDelivery.Message]
        let expected: OutgoingDelivery.Projection
    }
    func testEveryPortableCase() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("../../../../../contracts/outgoing-delivery.v1.json").standardized
        let fixture = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: url))
        XCTAssertEqual(fixture.contract, "agent-outgoing-delivery/v1"); XCTAssertEqual(fixture.version, 1)
        XCTAssertEqual(fixture.lifecycleCases.count, 20); XCTAssertEqual(fixture.projectionCases.count, 10)
        let knownC = ["SEND-C01-preparing-visible", "SEND-C02-start-before-network", "SEND-C03-failure-retained", "SEND-C04-retry-same-intent", "SEND-C05-duplicate-retry-ignored", "SEND-C06-receipt-before-history", "SEND-C07-history-before-receipt", "SEND-C08-persistence-does-not-prove-admission", "SEND-C09-late-failure-after-receipt", "SEND-C10-old-attempt-failure-ignored", "SEND-C11-foreign-identity-ignored", "SEND-C12-same-text-is-not-correlation", "SEND-C13-assistant-is-not-user-echo", "SEND-C14-restore-unconfirmed", "SEND-C15-restore-accepted", "SEND-C16-dismiss-and-ignore-late-failure", "SEND-C17-permanent-failure-not-retried", "SEND-C18-accepted-cannot-retry", "SEND-C19-older-attempt-success-is-definitive", "SEND-C20-legacy-receipt-mapping"]
        for (index, item) in fixture.lifecycleCases.enumerated() {
            XCTAssertEqual(item.id, knownC[index], item.id)
            var state: OutgoingDelivery? = item.initial
            for event in item.events { state = state?.reduced(event) }
            XCTAssertEqual(state.map(Expected.init), item.expected, item.id)
        }
        let knownP = ["SEND-P01-immediate-local", "SEND-P02-failed-local", "SEND-P03-accepted-history-gap", "SEND-P04-echo-replaces-local", "SEND-P05-failed-admission-on-canonical", "SEND-P06-two-identical-messages", "SEND-P07-receipt-replaces-legacy-row", "SEND-P08-run-receipt-mapping", "SEND-P09-another-scope-not-visible", "SEND-P10-assistant-not-correlation"]
        for (index, item) in fixture.projectionCases.enumerated() {
            XCTAssertEqual(item.id, knownP[index], item.id)
            XCTAssertEqual(OutgoingDelivery.project(activeScope: item.activeScope, outgoing: item.outgoing, canonical: item.canonical), item.expected, item.id)
        }
    }
    func testOnlyAFailedRecordAddsALineUnderTheBubble() {
        var delivery = OutgoingDelivery(scope: "alice", clientId: "c1", text: "Hi")
        XCTAssertEqual(delivery.presentation, .indicator, "preparing adds no line")
        delivery.apply(.attemptStarted, attempt: 1)
        XCTAssertEqual(delivery.presentation, .indicator, "sending adds no line, so acceptance cannot change the row's height")
        delivery.apply(.attemptFailed, attempt: 1, code: "network", retryable: true)
        XCTAssertEqual(delivery.presentation, .line, "a failed record shows its reason and Retry under the bubble")
        delivery.apply(.attemptStarted, attempt: 2)
        XCTAssertEqual(delivery.presentation, .indicator, "a retry goes back to the indicator")
        delivery.apply(.receiptAccepted, receiptKey: "r1", serverMessageId: "m1")
        XCTAssertEqual(delivery.presentation, .none)
        var restored = OutgoingDelivery(scope: "alice", clientId: "c2", text: "Later")
        restored.apply(.restored)
        XCTAssertEqual(restored.presentation, .line, "an unconfirmed record after relaunch offers Retry")
    }

    func testThinkingShowsFromTheSendThroughAcceptanceWhileTheReplyRuns() {
        XCTAssertTrue(OutgoingDelivery.showsThinking(outgoing: .preparing, running: false), "the message was just captured")
        XCTAssertTrue(OutgoingDelivery.showsThinking(outgoing: .sending, running: false), "before acceptance, so acceptance adds no row")
        XCTAssertTrue(OutgoingDelivery.showsThinking(outgoing: .accepted, running: true), "acceptance keeps it while the reply runs")
        XCTAssertTrue(OutgoingDelivery.showsThinking(outgoing: nil, running: true))
        XCTAssertFalse(OutgoingDelivery.showsThinking(outgoing: .failed, running: false), "a failed send shows its reason, not Thinking")
        XCTAssertFalse(OutgoingDelivery.showsThinking(outgoing: .accepted, running: false))
        XCTAssertFalse(OutgoingDelivery.showsThinking(outgoing: nil, running: false))
    }

    func testUnknownEventFailsDecoding() {
        XCTAssertThrowsError(try JSONDecoder().decode(OutgoingDelivery.Event.self, from: Data("{\"type\":\"unknown\",\"scope\":\"a\",\"clientId\":\"b\"}".utf8)))
    }
}
