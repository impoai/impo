import XCTest
@testable import InstantClient

final class SidebarSpacesTests: XCTestCase {
    private typealias S = SidebarSpaceRules.Space
    private let t0 = Date(timeIntervalSince1970: 1_000)

    func testPersonalFirstThenNewestActivityThenListedOrder() {
        let spaces = [S(ownerId: "a"), S(ownerId: nil), S(ownerId: "B"), S(ownerId: "c", unread: true),
                      S(ownerId: "d"), S(ownerId: "e"), S(ownerId: "F")]
        let activity = ["b": t0, "d": t0.addingTimeInterval(60), "e": t0]
        XCTAssertEqual(SidebarSpaceRules.rows(spaces, active: "f", activity: activity).owners, [nil, "d", "B", "e", "a", "c", "F"])
    }

    func testOpeningReadingAndLeavingDoNotMoveARow() {
        let spaces = [S(ownerId: "a", unread: true), S(ownerId: nil), S(ownerId: "b")]
        let read = [S(ownerId: "a"), S(ownerId: nil), S(ownerId: "b")]
        let activity = ["b": t0]
        let expected: [String?] = [nil, "b", "a"]
        XCTAssertEqual(SidebarSpaceRules.rows(spaces, active: nil, activity: activity).owners, expected)
        XCTAssertEqual(SidebarSpaceRules.rows(spaces, active: "a", activity: activity).owners, expected)
        XCTAssertEqual(SidebarSpaceRules.rows(read, active: nil, activity: activity).owners, expected)
    }

    func testEightRowsWithPersonalThenMoreGroups() {
        let spaces = [S(ownerId: nil)] + (1...10).map { S(ownerId: "g\($0)", unread: $0 == 10) }
        let rows = SidebarSpaceRules.rows(spaces, active: nil)
        XCTAssertEqual(rows.owners, [nil, "g1", "g2", "g3", "g4", "g5", "g6", "g7"])
        XCTAssertEqual(rows.more, 3)
        XCTAssertTrue(rows.moreUnread)
        let promoted = SidebarSpaceRules.rows(spaces, active: nil, activity: ["g10": t0])
        XCTAssertEqual(promoted.owners, [nil, "g10", "g1", "g2", "g3", "g4", "g5", "g6"])
        XCTAssertEqual(promoted.more, 3)
        XCTAssertFalse(promoted.moreUnread)
    }

    func testNoSectionWhenTheOpenSpaceIsTheOnlyOne() {
        XCTAssertEqual(SidebarSpaceRules.rows([S(ownerId: nil)], active: nil), .none)
        XCTAssertEqual(SidebarSpaceRules.rows([S(ownerId: "a")], active: "A"), .none)
        XCTAssertEqual(SidebarSpaceRules.rows([], active: nil), .none)
        XCTAssertEqual(SidebarSpaceRules.rows([S(ownerId: "a")], active: nil).owners, ["a"])
        XCTAssertEqual(SidebarSpaceRules.rows([S(ownerId: nil), S(ownerId: "a"), S(ownerId: "A")], active: "a").owners, [nil, "a"])
    }

    func testNewActivityMovesALowerGroupUpEvenWhenItHasNoUnreadMark() {
        let spaces = [S(ownerId: nil), S(ownerId: "a", unread: true), S(ownerId: "b")]
        XCTAssertEqual(SidebarSpaceRules.rows(spaces, active: "a").owners, [nil, "a", "b"])
        XCTAssertEqual(SidebarSpaceRules.rows(spaces, active: "a", activity: ["b": t0]).owners, [nil, "b", "a"])
    }
}
