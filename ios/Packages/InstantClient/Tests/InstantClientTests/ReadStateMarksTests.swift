import Foundation
import XCTest
@testable import InstantClient

/// contracts/read-state.md, Marks: every client runs the cases in contracts/fixtures/read-state-marks.json.
final class ReadStateMarksTests: XCTestCase {
    private static let fixture = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().appendingPathComponent("../../../../../contracts/fixtures/read-state-marks.json").standardized

    /// A fixture session as the server lists it. `unreadCount` is set after the initializer, which keeps a listed
    /// session at 1 or more: the cases check that `marks` itself keeps each count within 0…100.
    private func session(_ value: [String: Any]) -> SessionReadState {
        var session = SessionReadState(sessionId: value["sessionId"] as! String, ownerId: value["ownerId"] as? String,
                                       taskId: value["taskId"] as? String, place: (value["place"] as? String).map { SessionPlace(rawValue: $0)! },
                                       lastReadSeq: 0)
        session.unreadCount = value["unreadCount"] as! Int
        return session
    }

    func testEveryFixtureCase() throws {
        let root = try JSONSerialization.jsonObject(with: Data(contentsOf: Self.fixture)) as! [String: Any]
        let cases = root["cases"] as! [[String: Any]]
        XCTAssertFalse(cases.isEmpty)
        for item in cases {
            let name = item["name"] as! String
            let todayNew = Set(item["todayNew"] as? [String] ?? [])
            let muted = Set(item["muted"] as? [String] ?? [])
            let spaces = (item["spaces"] as! [String]).map { SpaceReadState(ownerId: $0, todayNew: todayNew.contains($0), muted: muted.contains($0)) }
            let sessions = (item["sessions"] as! [[String: Any]]).map(session)
            let marks = ReadStateRules.marks(sessions: sessions, spaces: spaces, open: item["open"] as? String)
            let expect = item["expect"] as! [String: Any]
            XCTAssertEqual(marks.mainChat, expect["mainChat"] as? Int, "\(name): mainChat")
            XCTAssertEqual(marks.gadgets, expect["gadgets"] as? Int, "\(name): gadgets")
            XCTAssertEqual(marks.conversations, expect["conversations"] as? Int, "\(name): conversations")
            XCTAssertEqual(marks.otherSpaces, expect["otherSpaces"] as? Int, "\(name): otherSpaces")
            XCTAssertEqual(marks.otherSpacesNew, expect["otherSpacesNew"] as? Bool, "\(name): otherSpacesNew")
            XCTAssertEqual(marks.sidebar, expect["sidebar"] as? Int, "\(name): sidebar")
            XCTAssertEqual(marks.total, expect["total"] as? Int, "\(name): total")
            XCTAssertEqual(marks.spaces, expect["spaces"] as? [String: Int], "\(name): spaces")
            XCTAssertEqual(marks.sessions, expect["sessions"] as? [String: Int], "\(name): sessions")
            let opened = (item["open"] as? String)?.lowercased() ?? spaces.first?.ownerId.lowercased()
            let mutedOpen = spaces.first { $0.ownerId.lowercased() == opened && $0.muted }.map { marks.space($0.ownerId) } ?? 0
            XCTAssertEqual(marks.mainChat + marks.sidebar, marks.total + mutedOpen, "\(name): the Main Chat entry and the sidebar button make the badge")
            XCTAssertEqual(spaces.filter { !$0.muted }.map { marks.space($0.ownerId) }.reduce(0, +), marks.total,
                           "\(name): the menu's counts of spaces that are not muted make the badge")
            XCTAssertEqual(ReadStateRules.otherSpacesMark(marks), mark(expect["otherSpacesMark"]), "\(name): otherSpacesMark")
            XCTAssertEqual(ReadStateRules.sidebarButtonMark(marks, moreDot: false, sidebarOpen: false), mark(expect["sidebarButtonMark"]),
                           "\(name): sidebarButtonMark")
            assertPathsRule(marks, spaces: spaces, open: item["open"] as? String, name)
        }
    }

    /// A fixture mark: "none", "dot" or the count, drawn as its badge text.
    private func mark(_ value: Any?) -> ReadStateRules.SpaceMark? {
        switch value {
        case let text as String where text == "none": ReadStateRules.SpaceMark.none
        case let text as String where text == "dot": ReadStateRules.SpaceMark.dot
        case let count as Int: ReadStateRules.badgeText(count: count).map { .count($0) }
        default: nil
        }
    }

    /// contracts/read-state.md, Paths, The rule as a test: whatever hides a mark carries it, and a count wins.
    private func assertPathsRule(_ marks: ReadMarks, spaces: [SpaceReadState], open: String?, _ name: String) {
        let opened = open?.lowercased() ?? spaces.first?.ownerId.lowercased()
        let otherRowMarked = spaces.contains { space in
            guard space.ownerId.lowercased() != opened, !space.muted else { return false }
            let row = SpaceReadState(ownerId: space.ownerId, chatUnread: marks.space(space.ownerId), todayNew: space.todayNew)
            return ReadStateRules.spaceMark(row) != .none
        }
        let otherSpaces = ReadStateRules.otherSpacesMark(marks)
        if otherRowMarked { XCTAssertNotEqual(otherSpaces, .none, "\(name): a marked row in the menu marks Other spaces") }
        XCTAssertEqual(isCount(otherSpaces), marks.otherSpaces > 0, "\(name): Other spaces shows a count exactly when it has one")
        for moreDot in [false, true] {
            let button = ReadStateRules.sidebarButtonMark(marks, moreDot: moreDot, sidebarOpen: false)
            if otherSpaces != .none || moreDot || marks.sidebar > 0 {
                XCTAssertNotEqual(button, .none, "\(name), moreDot \(moreDot): what the sidebar hides marks its button")
            }
            XCTAssertEqual(isCount(button), marks.sidebar > 0, "\(name), moreDot \(moreDot): the button shows a count exactly when it has one")
            XCTAssertEqual(ReadStateRules.sidebarButtonMark(marks, moreDot: moreDot, sidebarOpen: true), .none, "\(name): nothing while the sidebar is open")
        }
    }

    private func isCount(_ mark: ReadStateRules.SpaceMark) -> Bool {
        if case .count = mark { return true }
        return false
    }

    /// The open space can be named by nil (Personal, the first space) as the app does.
    func testANilOpenSpaceIsPersonal() {
        let spaces = [SpaceReadState(ownerId: "personal"), SpaceReadState(ownerId: "family-a")]
        let sessions = [SessionReadState(sessionId: "main-p", ownerId: "personal", lastReadSeq: 0, unreadCount: 2),
                        SessionReadState(sessionId: "main-a", ownerId: "family-a", lastReadSeq: 0, unreadCount: 1)]
        XCTAssertEqual(ReadStateRules.marks(sessions: sessions, spaces: spaces, open: nil),
                       ReadStateRules.marks(sessions: sessions, spaces: spaces, open: "PERSONAL"))
        XCTAssertEqual(ReadStateRules.marks(sessions: sessions, spaces: spaces, open: nil).otherSpaces, 1)
    }

    /// A count wins over a dot; a dot inside puts a dot on "Other spaces" and on the sidebar button.
    func testADotInsideShowsOnWhateverOpensIt() {
        let spaces = [SpaceReadState(ownerId: "personal"), SpaceReadState(ownerId: "family-a", todayNew: true)]
        let onlyNew = ReadStateRules.marks(sessions: [], spaces: spaces, open: nil)
        XCTAssertTrue(onlyNew.otherSpacesNew); XCTAssertEqual(onlyNew.total, 0, "the badge stays 0")
        XCTAssertEqual(ReadStateRules.otherSpacesMark(onlyNew), .dot)
        XCTAssertEqual(ReadStateRules.otherSpacesLabel(count: onlyNew.otherSpaces, new: onlyNew.otherSpacesNew), "New posts in other spaces")
        XCTAssertEqual(ReadStateRules.sidebarButtonMark(onlyNew, moreDot: false, sidebarOpen: false), .dot)
        XCTAssertEqual(ReadStateRules.sidebarButtonLabel(onlyNew, moreDot: false, sidebarOpen: false), "Open sidebar, new items")
        XCTAssertEqual(ReadStateRules.sidebarButtonMark(onlyNew, moreDot: false, sidebarOpen: true), .none, "hidden while the sidebar is open")
        let nothing = ReadStateRules.marks(sessions: [], spaces: [SpaceReadState(ownerId: "personal", todayNew: true)], open: nil)
        XCTAssertFalse(nothing.otherSpacesNew, "the open space's own new posts are not another space's")
        XCTAssertEqual(ReadStateRules.otherSpacesMark(nothing), .none)
        XCTAssertEqual(ReadStateRules.sidebarButtonMark(nothing, moreDot: false, sidebarOpen: false), .none)
        XCTAssertEqual(ReadStateRules.sidebarButtonMark(nothing, moreDot: true, sidebarOpen: false), .dot, "More's dot reaches the sidebar button")
        XCTAssertEqual(ReadStateRules.sidebarButtonLabel(nothing, moreDot: false, sidebarOpen: false), "Open sidebar")
        let counted = ReadStateRules.marks(sessions: [SessionReadState(sessionId: "main-a", ownerId: "family-a", lastReadSeq: 0, unreadCount: 2)],
                                           spaces: spaces, open: nil)
        XCTAssertEqual(ReadStateRules.otherSpacesMark(counted), .count("2"), "a count wins over the dot")
        XCTAssertEqual(ReadStateRules.sidebarButtonMark(counted, moreDot: true, sidebarOpen: false), .count("2"))
        XCTAssertEqual(ReadStateRules.sidebarButtonLabel(counted, moreDot: true, sidebarOpen: false), "Open sidebar, 2 unread messages")
    }

    /// A session that is no longer unread counts nowhere, whatever count it still holds.
    func testASessionThatIsNotUnreadCountsNowhere() {
        var read = SessionReadState(sessionId: "main-p", ownerId: "personal", lastReadSeq: 3, unreadCount: 2)
        read.unread = false
        XCTAssertEqual(ReadStateRules.marks(sessions: [read], spaces: [SpaceReadState(ownerId: "personal")], open: nil).total, 0)
    }
}
