import Foundation
import XCTest
@testable import InstantClient

/// contracts/family-everyday.md, The sidebar's pages: the hints under Gadgets and Rewind, the Rewind row's control and
/// the More row's dot. contracts/conversations.md, Sidebar: which swipes the sidebar takes.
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

    func testTheRewindHintShowsTheRunningRewind() {
        XCTAssertEqual(SidebarHints.rewind(running: true, paused: false), "Recording")
        XCTAssertEqual(SidebarHints.rewind(running: true, paused: true), "Paused")
        XCTAssertEqual(SidebarHints.rewind(running: false, paused: false), "Record a conversation")
    }

    func testTheRewindRowsControlStartsStopsOrCancelsSetup() {
        XCTAssertEqual(SidebarRewindControl(starting: false, running: false), .start)
        XCTAssertEqual(SidebarRewindControl(starting: false, running: true), .stop)
        XCTAssertEqual(SidebarRewindControl(starting: true, running: false), .cancelSetup)
        XCTAssertEqual(SidebarRewindControl(starting: true, running: true), .cancelSetup, "a paused Rewind that is resuming")
        XCTAssertEqual(SidebarRewindControl.start.title, "Start")
        XCTAssertEqual(SidebarRewindControl.stop.title, "Stop")
        XCTAssertEqual(SidebarRewindControl.cancelSetup.title, "Cancel setup")
        XCTAssertEqual(SidebarRewindControl.start.accessibilityLabel, "Start Rewind")
        XCTAssertEqual(SidebarRewindControl.stop.accessibilityLabel, "Stop Rewind")
        XCTAssertEqual(SidebarRewindControl.cancelSetup.accessibilityLabel, "Cancel microphone setup")
    }

    func testTheMoreRowCarriesADotForMomentsAndConnections() {
        XCTAssertFalse(SidebarMore.dot(momentsNew: false, connectionsToReconnect: 0))
        XCTAssertTrue(SidebarMore.dot(momentsNew: true, connectionsToReconnect: 0))
        XCTAssertTrue(SidebarMore.dot(momentsNew: false, connectionsToReconnect: 2))
        XCTAssertEqual(SidebarMore.accessibilityLabel(momentsNew: false, connectionsToReconnect: 0), "More")
        XCTAssertEqual(SidebarMore.accessibilityLabel(momentsNew: true, connectionsToReconnect: 0), ["More", "New posts in Moments"].formatted(.list(type: .and)))
        XCTAssertEqual(SidebarMore.accessibilityLabel(momentsNew: false, connectionsToReconnect: 1), ["More", "1 connection needs reconnecting"].formatted(.list(type: .and)))
        XCTAssertEqual(SidebarMore.accessibilityLabel(momentsNew: true, connectionsToReconnect: 2),
                       ["More", "New posts in Moments", "2 connections need reconnecting"].formatted(.list(type: .and)))
    }

    func testATouchUnderTheThresholdIsStillATap() {
        XCTAssertEqual(SidebarSwipe.fromEdge.decision(startX: 12, dx: 0, dy: 0), .wait)
        XCTAssertEqual(SidebarSwipe.fromEdge.decision(startX: 12, dx: 9, dy: 3), .wait)
        XCTAssertEqual(SidebarSwipe.leftward.decision(startX: 200, dx: -9, dy: -9), .wait)
    }

    func testTheClosedSidebarTakesOnlyARightwardSwipeFromTheEdge() {
        XCTAssertEqual(SidebarSwipe.fromEdge.decision(startX: 12, dx: 10, dy: 2), .take)
        XCTAssertEqual(SidebarSwipe.fromEdge.decision(startX: 28, dx: 24, dy: -6), .take)
        XCTAssertEqual(SidebarSwipe.fromEdge.decision(startX: 29, dx: 0, dy: 0), .leave, "outside the edge it is left at once")
        XCTAssertEqual(SidebarSwipe.fromEdge.decision(startX: 200, dx: 40, dy: 0), .leave)
        XCTAssertEqual(SidebarSwipe.fromEdge.decision(startX: 12, dx: -10, dy: 0), .leave, "leftward")
        XCTAssertEqual(SidebarSwipe.fromEdge.decision(startX: 12, dx: 3, dy: 10), .leave, "a vertical drag scrolls the list")
        XCTAssertEqual(SidebarSwipe.fromEdge.decision(startX: 12, dx: 10, dy: 9), .leave, "a diagonal drag is not clearly horizontal")
    }

    func testTheOpenSidebarTakesALeftwardSwipeFromAnywhere() {
        XCTAssertEqual(SidebarSwipe.leftward.decision(startX: 300, dx: -10, dy: 1), .take)
        XCTAssertEqual(SidebarSwipe.leftward.decision(startX: 12, dx: -18, dy: 4), .take)
        XCTAssertEqual(SidebarSwipe.leftward.decision(startX: 12, dx: 14, dy: 0), .leave, "rightward is the More page's back swipe")
        XCTAssertEqual(SidebarSwipe.leftward.decision(startX: 300, dx: -4, dy: -12), .leave)
    }

    func testAReleasedDragSettlesPastHalfOfTheWidthOrWithAFlick() {
        XCTAssertFalse(SidebarSwipe.settlesOpen(open: false, width: 390, translation: 120, velocity: 0))
        XCTAssertTrue(SidebarSwipe.settlesOpen(open: false, width: 390, translation: 200, velocity: 0))
        XCTAssertTrue(SidebarSwipe.settlesOpen(open: false, width: 390, translation: 60, velocity: 800), "a flick opens it")
        XCTAssertTrue(SidebarSwipe.settlesOpen(open: true, width: 390, translation: -120, velocity: 0))
        XCTAssertFalse(SidebarSwipe.settlesOpen(open: true, width: 390, translation: -200, velocity: 0))
        XCTAssertFalse(SidebarSwipe.settlesOpen(open: true, width: 390, translation: -40, velocity: -900), "a flick closes it")
    }

    func testTheMorePagesBackSwipeNeedsDistanceOrAFlick() {
        XCTAssertFalse(SidebarSwipe.goesBack(translation: 80, velocity: 0))
        XCTAssertTrue(SidebarSwipe.goesBack(translation: 111, velocity: 0))
        XCTAssertTrue(SidebarSwipe.goesBack(translation: 60, velocity: 900))
        XCTAssertFalse(SidebarSwipe.goesBack(translation: 60, velocity: 400))
    }
}
