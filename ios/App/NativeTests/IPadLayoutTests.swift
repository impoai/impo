import XCTest
@testable import Instant

final class IPadLayoutTests: XCTestCase {
    func testColumnsRequireWidthAndAnEligibleDevice() {
        XCTAssertEqual(IPadLayout.resolve(device: .phone, width: 900, regular: true), .phone)
        XCTAssertEqual(IPadLayout.resolve(device: .pad, width: 659, regular: true), .compact)
        XCTAssertEqual(IPadLayout.resolve(device: .pad, width: 740, regular: false), .compact)
        XCTAssertEqual(IPadLayout.resolve(device: .pad, width: 660, regular: true), .columns)
        XCTAssertEqual(IPadLayout.resolve(device: .pad, width: 768, regular: true), .columns)
        XCTAssertEqual(IPadLayout.resolve(device: .catalyst, width: 550, regular: true), .compact)
        XCTAssertEqual(IPadLayout.resolve(device: .catalyst, width: 1024, regular: false), .columns)
        XCTAssertEqual(IPadLayout.listWidth(for: 1024), 320)
        XCTAssertGreaterThanOrEqual(660 - IPadLayout.railWidth - IPadLayout.listWidth(for: 660), 320)
    }

    func testResizeKeepsTheGroupTabAndPushedPage() {
        let state = IPadNavigationState()
        let group = GroupRoute.path(owner: "smiths")
        let details = group + [.details]
        let pushed = details + [.instructions]
        for layout in [IPadLayout.columns, .compact, .columns] {
            XCTAssertEqual(state.visibleTab(.agent, owner: "smiths", path: group, layout: layout, hasTask: false), .chat)
            XCTAssertEqual(state.visibleTab(.agent, owner: "smiths", path: details, layout: layout, hasTask: false), .agent)
            XCTAssertEqual(state.detailPath(pushed, layout: layout, hasTask: false), pushed)
            XCTAssertNil(state.visibleTab(.agent, owner: "smiths", path: pushed, layout: layout, hasTask: false))
        }
    }

    func testTaskAndSettingKeepTheirRoutesWhenThePresentationChanges() {
        var state = IPadNavigationState()
        let group = GroupRoute.path(owner: "smiths")
        XCTAssertEqual(state.detailPath(group, layout: .columns, hasTask: true), group + [.conversation])
        XCTAssertEqual(state.detailPath(group, layout: .compact, hasTask: true), group)
        XCTAssertEqual(state.detailPath(group, layout: .columns, hasTask: true), group + [.conversation])

        XCTAssertEqual(state.detailPath([.me], layout: .columns, hasTask: false), [.me, .setting(.account)])
        XCTAssertEqual(state.detailPath([.me], layout: .compact, hasTask: false), [.me])
        state.settingsPage = .appearance
        XCTAssertEqual(state.detailPath([.me], layout: .columns, hasTask: false), [.me, .setting(.appearance)])
        XCTAssertEqual(state.detailPath([.me], layout: .compact, hasTask: false), [.me])
        XCTAssertEqual(state.settingsPage, .appearance)
        XCTAssertEqual(state.detailPath([.me], layout: .columns, hasTask: false), [.me, .setting(.appearance)])
        state.settingsPage = .storage
        XCTAssertEqual(state.detailPath([.me], layout: .columns, hasTask: false), [.me, .setting(.storage)])
    }

    func testRailRestoresThePreviousPageOnlyForTheSameGroup() {
        var state = IPadNavigationState()
        let path = GroupRoute.path(owner: "smiths", page: .memory)
        state.rememberGroup(path)
        state.rememberGroup([.me])
        XCTAssertEqual(state.restoreGroup(owner: "smiths"), path)
        XCTAssertEqual(state.restoreGroup(owner: "chens"), [])
    }

    func testPlanOpensInSettingsDetailAndRetainsItsSelectionWhenCompact() {
        var state = IPadNavigationState()
        state.settingsPage = .plan
        let settings: [GroupRoute] = [.me]
        let first = state.detailPath(settings, layout: .columns, hasTask: false)
        XCTAssertEqual(first, [.me, .setting(.plan)])
        XCTAssertEqual(state.detailPath(settings, layout: .compact, hasTask: false), settings)
        XCTAssertEqual(state.settingsPage, .plan)
        XCTAssertEqual(state.detailPath(settings, layout: .columns, hasTask: false), first)
        XCTAssertEqual(IPadNavigationState.pageBack(from: GroupBackState(path: first, split: true)), settings)
    }

    func testDetailBackPopsOnePageAndLeavesBothRootsAlone() {
        let group = GroupRoute.path(owner: "smiths")
        XCTAssertNil(IPadNavigationState.pageBack(from: GroupBackState(path: group, split: true)))
        XCTAssertNil(IPadNavigationState.pageBack(from: GroupBackState(path: [.me], split: true)))
        XCTAssertNil(IPadNavigationState.pageBack(from: GroupBackState(path: group + [.memory], split: false)))
        XCTAssertEqual(IPadNavigationState.pageBack(from: GroupBackState(path: group + [.memory], split: true)), group)
        XCTAssertEqual(IPadNavigationState.pageBack(from: GroupBackState(path: group + [.conversation], split: true)), group)
        XCTAssertEqual(IPadNavigationState.pageBack(from: GroupBackState(path: [.me, .setting(.appearance)], split: true)), [.me])
        XCTAssertNil(IPadNavigationState.pageBack(from: GroupBackState(path: group + [.memory], split: true, inPlace: .memory)))
        XCTAssertNil(IPadNavigationState.pageBack(from: GroupBackState(path: group + [.memory], split: true, showsRewindStart: true)))
    }
}
