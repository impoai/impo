import Foundation
import InstantClient
import XCTest
@testable import Instant

final class GadgetConversationTests: XCTestCase {
    @MainActor func testHomeOpensTheTappedPairingAndBackReturnsHome() {
        let store = GadgetsModel()
        store.openFromFamilyHome("second-offline-gadget")
        XCTAssertEqual(store.selectedID, "second-offline-gadget")
        XCTAssertEqual(store.navigation?.backLabel, "Back to Home")
        XCTAssertEqual(store.closePage(), 4)
        XCTAssertNil(store.selectedID)
    }

    @MainActor func testListAndSidebarSelectionReplaceHomeReturnAndScopeResetsIt() {
        let store = GadgetsModel()
        store.openFromFamilyHome("first")
        store.selectedID = "second"
        XCTAssertEqual(store.selectedID, "second")
        XCTAssertEqual(store.navigation?.backLabel, "Back to Gadgets")
        XCTAssertEqual(store.closePage(), 2)
        store.openFromFamilyHome("family-gadget")
        store.configure(scope: "another-owner")
        XCTAssertNil(store.selectedID)
        XCTAssertEqual(store.closePage(), 2)
    }

    func testCaptionsAndTitlesNameTheGadgetOrFallBack() {
        XCTAssertEqual(GadgetConversationText.saidTo("Desk companion"), "Said to Desk companion")
        XCTAssertEqual(GadgetConversationText.spokenAloud, "Spoken aloud")
        XCTAssertEqual(GadgetConversationText.speaker("Desk companion"), "Desk companion")
        XCTAssertEqual(GadgetConversationText.speaker(nil), "Your gadget")
        XCTAssertEqual(GadgetConversationText.liveTitle("Desk companion"), "Live with Desk companion")
        XCTAssertEqual(GadgetConversationText.saidTo(nil), "Said to your gadget")
        XCTAssertEqual(GadgetConversationText.saidTo(" "), "Said to your gadget")
        XCTAssertEqual(GadgetConversationText.liveTitle(nil), "Live with your gadget")
        let person = GadgetTranscriptLine(fromGadget: false, text: "How long is left?")
        let gadget = GadgetTranscriptLine(fromGadget: true, text: "Nine minutes.")
        XCTAssertEqual(GadgetConversationText.transcriptLine(person, gadgetName: "Desk"), "You: How long is left?")
        XCTAssertEqual(GadgetConversationText.transcriptLine(gadget, gadgetName: "Desk"), "Desk: Nine minutes.")
        XCTAssertEqual(GadgetConversationText.transcriptLine(gadget, gadgetName: nil), "Your gadget: Nine minutes.")
    }

    func testEventRowShowsTimeAndLabel() throws {
        let date = try XCTUnwrap(ChatDayContext.parse("2026-10-24T15:40:00Z"))
        let time = GadgetConversationText.time(date, locale: Locale(identifier: "en_US"), timeZone: TimeZone(identifier: "UTC")!)
        XCTAssertEqual(time?.replacingOccurrences(of: "\u{202F}", with: " "), "3:40 PM")
        XCTAssertEqual(GadgetConversationText.eventRow(label: "Shaken", time: "3:40 PM"), "3:40 PM · Shaken")
        XCTAssertEqual(GadgetConversationText.eventRow(label: "Shaken", time: nil), "Shaken")
        XCTAssertEqual(GadgetConversationText.eventAccessibility(label: "Shaken", time: "3:40 PM", gadgetName: "Desk"), "Desk: Shaken, 3:40 PM")
        XCTAssertEqual(GadgetConversationText.eventAccessibility(label: "Shaken", time: "3:40 PM", gadgetName: nil), "Your gadget: Shaken, 3:40 PM")
    }

    func testLiveLengthRoundsToWholeMinutesOfAtLeastOne() {
        XCTAssertEqual(GadgetConversationText.liveMinutes(startedAt: "2026-10-24T08:00:00Z", endedAt: "2026-10-24T08:06:00Z"), 6)
        XCTAssertEqual(GadgetConversationText.liveMinutes(startedAt: "2026-10-24T08:00:00Z", endedAt: "2026-10-24T08:02:29Z"), 2)
        XCTAssertEqual(GadgetConversationText.liveMinutes(startedAt: "2026-10-24T08:00:00Z", endedAt: "2026-10-24T08:02:30Z"), 3)
        XCTAssertEqual(GadgetConversationText.liveMinutes(startedAt: "2026-10-24T08:00:00Z", endedAt: "2026-10-24T08:00:10Z"), 1)
        XCTAssertEqual(GadgetConversationText.liveMinutes(startedAt: "2026-10-24T08:00:00.500Z", endedAt: "2026-10-24T08:00:00.500Z"), 1)
        XCTAssertEqual(GadgetConversationText.liveRow(minutes: 6), "Live · 6 min")
    }

    func testQuietRepliesAreHiddenButStreamingAndFailedRepliesStay() {
        let messages = [
            ChatMessage(id: "event", role: "user", text: "Shaken", sequence: 1, status: "completed", gadget: .event(name: "shaken", label: "Shaken")),
            ChatMessage(id: "quiet", role: "assistant", text: "", sequence: 2, status: "completed"),
            ChatMessage(id: "live", role: "user", text: "", sequence: 3, status: "completed", gadget: .liveSession(startedAt: "a", endedAt: "b", transcript: [])),
            ChatMessage(id: "failed", role: "assistant", text: "", sequence: 4, status: "failed"),
            ChatMessage(id: "streaming", role: "assistant", text: "", status: nil),
            ChatMessage(id: "running", role: "assistant", text: "", sequence: 5, status: "in_progress"),
            ChatMessage(id: "file", role: "assistant", text: "", files: [DeliveredFile(fileId: "f", name: "a.txt", mediaType: "text/plain", sizeBytes: 1)], sequence: 6, status: "completed"),
        ]
        XCTAssertEqual(ConversationRowRules.visible(messages).map(\.id), ["event", "live", "failed", "streaming", "running", "file"])
        XCTAssertTrue(messages[2].isListed, "A Live session row has no text but is listed")
        XCTAssertFalse(messages[1].isListed)
        XCTAssertFalse(ChatMessage(role: "user", text: "", status: "completed").isListed)
    }

    func testAGadgetEventHasNoThinkingRowAndWordsSaidToTheGadgetHaveOne() throws {
        let running = try JSONDecoder().decode([ActiveSubmission].self, from: Data(#"[{"submissionId":"run","messageId":"reply","status":"running"}]"#.utf8))
        func rows(after origin: GadgetOrigin, words: String?) -> [String] {
            var question = StoreMessage(id: "question", role: "user", sequence: 1, text: "Shaken", status: "completed", createdAt: nil)
            question.gadget = origin
            var store = MessageStore()
            store.readStarted("read")
            _ = store.pageRead("read", messages: [question, StoreMessage(id: "reply", role: "assistant", sequence: 2, text: "", status: "accepted", createdAt: nil)],
                               activeSubmissions: running)
            if let words {
                store.streamOpened("run")
                store.streamUpdated("run", now: "2026-12-08T00:00:00Z", snapshot: StreamSnapshot(messageId: "reply", text: words, status: nil, finished: false, failed: false))
            }
            var feed = ChatTimelineFeed()
            _ = feed.read(store)
            let shown = feed.rows()
            return ChatRowIdentity.rowIDs(ChatTimelineRows.rows(shown.messages, slots: shown.slots))
        }
        let event = GadgetOrigin.event(name: "shaken", label: "Shaken")
        let live = GadgetOrigin.liveSession(startedAt: "2026-12-08T00:00:00Z", endedAt: "2026-12-08T00:05:00Z", transcript: [])
        XCTAssertEqual(rows(after: event, words: nil), ["question"], "The gadget may stay quiet after an event: no Thinking row")
        XCTAssertEqual(rows(after: live, words: nil), ["question"], "The same after a Live session")
        XCTAssertEqual(rows(after: event, words: "Stop that"), ["question", "reply"], "The reply's row comes with its first words")
        XCTAssertEqual(rows(after: .voice, words: nil), ["question", "reply"], "Words said to the gadget expect an answer: Thinking from the first sign")
    }

    func testEventAndLiveRowsRemainVisibleWhenRepliesAreQuiet() {
        let messages = ConversationRowRules.visible([
            ChatMessage(id: "u1", role: "user", text: "What can you do?", sequence: 1),
            ChatMessage(id: "a1", role: "assistant", text: "Talk.", sequence: 2, status: "completed"),
            ChatMessage(id: "e1", role: "user", text: "Lifted", sequence: 3, gadget: .event(name: "picked_up", label: "Lifted")),
            ChatMessage(id: "a2", role: "assistant", text: "Put me down!", sequence: 4, status: "completed", gadget: .spoken),
            ChatMessage(id: "e2", role: "user", text: "Shaken", sequence: 5, gadget: .event(name: "shaken", label: "Shaken")),
            ChatMessage(id: "a3", role: "assistant", text: "", sequence: 6, status: "completed"),
            ChatMessage(id: "l1", role: "user", text: "", sequence: 7, gadget: .liveSession(startedAt: "a", endedAt: "b", transcript: [])),
            ChatMessage(id: "a4", role: "assistant", text: "", sequence: 8, status: "completed"),
            ChatMessage(id: "u2", role: "user", text: "Dance", sequence: 9),
            ChatMessage(id: "a5", role: "assistant", text: "Dancing.", sequence: 10, status: "completed"),
            ChatMessage(id: "a6", role: "assistant", text: "Done.", sequence: 11, status: "completed"),
        ])
        XCTAssertEqual(messages.map(\.id), ["u1", "a1", "e1", "a2", "e2", "l1", "u2", "a5", "a6"])
    }
}
