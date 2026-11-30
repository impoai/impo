import Foundation
import XCTest
@testable import InstantClient

/// contracts/family-everyday.md, The sidebar's pages: the hints under Gadgets and Rewind, and the one-time note.
final class SidebarTests: XCTestCase {
    func testTheGadgetsHintCountsOnlineGadgetsThenAllThenOffersSetup() {
        XCTAssertNil(SidebarHints.gadgets(total: 0, online: 0, loaded: false), "nothing until the list has loaded")
        XCTAssertNil(SidebarHints.gadgets(total: 3, online: 2, loaded: false))
        XCTAssertEqual(SidebarHints.gadgets(total: 3, online: 2, loaded: true), "2 online")
        XCTAssertEqual(SidebarHints.gadgets(total: 1, online: 1, loaded: true), "1 online")
        XCTAssertEqual(SidebarHints.gadgets(total: 3, online: 0, loaded: true), "3 gadgets")
        XCTAssertEqual(SidebarHints.gadgets(total: 1, online: 0, loaded: true), "1 gadget")
        XCTAssertEqual(SidebarHints.gadgets(total: 0, online: 0, loaded: true), "Set up a gadget")
    }

    func testTheRewindHintShowsTheRunningRewindThenWaitingRecordings() {
        XCTAssertEqual(SidebarHints.rewind(running: true, paused: false, waiting: 2), "Recording", "a running Rewind comes first")
        XCTAssertEqual(SidebarHints.rewind(running: true, paused: true, waiting: 0), "Paused")
        XCTAssertEqual(SidebarHints.rewind(running: false, paused: false, waiting: 1), "1 waiting to upload")
        XCTAssertEqual(SidebarHints.rewind(running: false, paused: false, waiting: 3), "3 waiting to upload")
        XCTAssertEqual(SidebarHints.rewind(running: false, paused: false, waiting: 0), "Record a conversation")
    }

    func testTheMoveNoteShowsInPersonalUntilDismissedOnThisDevice() throws {
        let suite = "SidebarTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        XCTAssertEqual(SidebarMoveNote.text, "Gadgets and Rewind moved here from the dock.")
        XCTAssertFalse(SidebarMoveNote.isDismissed(defaults))
        XCTAssertTrue(SidebarMoveNote.shows(inFamily: false, dismissed: SidebarMoveNote.isDismissed(defaults)))
        XCTAssertFalse(SidebarMoveNote.shows(inFamily: true, dismissed: false), "a Family's dock never had Gadgets or Rewind")
        SidebarMoveNote.dismiss(defaults)
        XCTAssertTrue(SidebarMoveNote.isDismissed(defaults))
        XCTAssertFalse(SidebarMoveNote.shows(inFamily: false, dismissed: SidebarMoveNote.isDismissed(defaults)), "dismissed stays dismissed")
        XCTAssertFalse(SidebarMoveNote.key.hasPrefix("instant."), "signing out clears instant. keys; the note is per device")
    }
}
