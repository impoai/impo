import XCTest
import InstantClient
@testable import Instant

/// About you → Overview copy (contracts/user-model.md), identical to web/src/AboutYou.tsx.
final class AboutYouTextTests: XCTestCase {
    func testCommitmentTitlesNameWhoOwesWhom() {
        XCTAssertEqual(AboutYouText.commitmentTitle(.init(id: "1", direction: "mine", counterpart: "Jerry", what: "Send")), "You owe Jerry")
        XCTAssertEqual(AboutYouText.commitmentTitle(.init(id: "2", direction: "theirs", counterpart: "Jerry", what: "Send")), "Jerry owes you")
        XCTAssertEqual(AboutYouText.commitmentTitle(.init(id: "3", direction: "mine", what: "Send")), "You owe someone")
        XCTAssertEqual(AboutYouText.commitmentTitle(.init(id: "4", direction: "theirs", what: "Send")), "Someone owes you")
    }

    func testDueDatesSayDueOverdueOrNone() throws {
        let now = try XCTUnwrap(AboutYouText.date("2026-10-25T12:00:00Z"))
        XCTAssertEqual(AboutYouText.due(nil, now: now), "No due date")
        XCTAssertTrue(AboutYouText.due("2026-10-30T12:00:00.000Z", now: now).hasPrefix("Due "))
        XCTAssertTrue(AboutYouText.due("2026-10-20T12:00:00Z", now: now).hasPrefix("Overdue since "))
    }

    func testClosedCommitmentsAndThreadsDescribeTheirState() {
        let done = UserModel.Commitment(id: "1", direction: "mine", what: "Send", status: "done", closedAt: "2026-10-25T00:00:00Z")
        XCTAssertTrue(AboutYouText.closed(done).hasPrefix(" · Done "))
        XCTAssertEqual(AboutYouText.closed(.init(id: "2", direction: "mine", what: "Send", status: "dropped")), " · Won't happen")
        let paused = UserModel.Thread(id: "t", title: "Partnership", status: "paused", lastActivityAt: "2026-10-24T00:00:00Z")
        XCTAssertTrue(AboutYouText.threadMeta(paused).hasPrefix("Paused · Last mentioned "))
        XCTAssertFalse(AboutYouText.threadMeta(.init(id: "t", title: "A", lastActivityAt: "2026-10-24T00:00:00Z")).hasPrefix("Paused"))
    }

    @MainActor func testTheAgentIsImpoAndAvatarsPutImpoFirst() {
        let model = AppModel(defaults: UserDefaults(suiteName: "AboutYouTextTests.\(UUID().uuidString)")!)
        XCTAssertEqual(model.agentReference, "impo")
        XCTAssertEqual(model.agentTitle, "impo")
        XCTAssertEqual(AboutYouText.capital(model.agentReference), "Impo")
        XCTAssertEqual(AboutYouText.empty("Momo"), "As you talk with Momo and record Rewinds, what you are working on, what you promised people and who they are appear here.")
        // Display order only: the stored indexes stay fox 0 … otter 5, with Impo at 3.
        XCTAssertEqual(AssistantLook.choices.map(\.rawValue), [3, 0, 1, 2, 4, 5])
    }
}
