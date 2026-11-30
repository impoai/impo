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
            let spaces = (item["spaces"] as! [String]).map { SpaceReadState(ownerId: $0) }
            let sessions = (item["sessions"] as! [[String: Any]]).map(session)
            let marks = ReadStateRules.marks(sessions: sessions, spaces: spaces, open: item["open"] as? String)
            let expect = item["expect"] as! [String: Any]
            XCTAssertEqual(marks.mainChat, expect["mainChat"] as? Int, "\(name): mainChat")
            XCTAssertEqual(marks.gadgets, expect["gadgets"] as? Int, "\(name): gadgets")
            XCTAssertEqual(marks.conversations, expect["conversations"] as? Int, "\(name): conversations")
            XCTAssertEqual(marks.otherSpaces, expect["otherSpaces"] as? Int, "\(name): otherSpaces")
            XCTAssertEqual(marks.sidebar, expect["sidebar"] as? Int, "\(name): sidebar")
            XCTAssertEqual(marks.total, expect["total"] as? Int, "\(name): total")
            XCTAssertEqual(marks.spaces, expect["spaces"] as? [String: Int], "\(name): spaces")
            XCTAssertEqual(marks.sessions, expect["sessions"] as? [String: Int], "\(name): sessions")
            XCTAssertEqual(marks.mainChat + marks.sidebar, marks.total, "\(name): the Main Chat entry and the sidebar button make the badge")
            XCTAssertEqual(marks.spaces.values.reduce(0, +), marks.total, "\(name): the menu's counts make the badge")
        }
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

    /// A session that is no longer unread counts nowhere, whatever count it still holds.
    func testASessionThatIsNotUnreadCountsNowhere() {
        var read = SessionReadState(sessionId: "main-p", ownerId: "personal", lastReadSeq: 3, unreadCount: 2)
        read.unread = false
        XCTAssertEqual(ReadStateRules.marks(sessions: [read], spaces: [SpaceReadState(ownerId: "personal")], open: nil).total, 0)
    }
}
