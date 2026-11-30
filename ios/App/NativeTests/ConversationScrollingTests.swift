import XCTest
import SwiftUI
import ConversationUI
@testable import Instant

/// Native layout checks, without an XCUITest driver or a network account.
@MainActor final class ConversationScrollingTests: XCTestCase {
    func testHistoryPagingAndVisibleRowsResumeAfterInactiveInitialLayout() async throws {
        let fixture = try await PageEventFixture(active: false)
        defer { fixture.close() }
        XCTAssertEqual(fixture.state.reachedTop, 0)
        XCTAssertTrue(fixture.state.visibleRows.isEmpty)
        let scroll = try fixture.scrollView()
        fixture.state.active = true
        try await fixture.settle()
        XCTAssertEqual(fixture.state.reachedTop, 1, "Initial layout must not consume pagination while the retained page is inactive")
        XCTAssertEqual(fixture.state.visibleRows, ["0", "1"])
        XCTAssertTrue(try fixture.scrollView() === scroll, "Resuming callbacks must retain the viewport")
        try await fixture.settle()
        XCTAssertEqual(fixture.state.reachedTop, 1, "A pending pagination request is delivered only once")
    }

    func testHiddenHistoryChangesDeliverPagingOnlyOnReturn() async throws {
        let fixture = try await PageEventFixture(active: true)
        defer { fixture.close() }
        XCTAssertEqual(fixture.state.reachedTop, 1)
        fixture.state.active = false
        try await fixture.settle()
        fixture.state.entries.insert(-1, at: 0)
        try await fixture.settle()
        XCTAssertEqual(fixture.state.reachedTop, 1, "A hidden page must not fetch older history")
        fixture.state.active = true
        try await fixture.settle()
        XCTAssertEqual(fixture.state.reachedTop, 2, "Returning delivers the history demand suppressed while hidden")
        XCTAssertEqual(fixture.state.visibleRows, ["-1", "0", "1"])
        fixture.state.active = false
        try await fixture.settle()
        fixture.state.active = true
        try await fixture.settle()
        XCTAssertEqual(fixture.state.reachedTop, 2, "An unchanged return must not fetch another page")
    }

    func testAppendingAndResizingRichMessagesKeepsTheTailVisible() async throws {
        let fixture = try await ScrollFixture()
        defer { fixture.close() }
        try fixture.assertTailVisible()
        for index in 0..<6 {
            fixture.state.entries.append(fixture.state.entries.count)
            try await fixture.settle()
            fixture.state.expanded = index.isMultiple(of: 2)
            fixture.state.viewportHeight = index.isMultiple(of: 2) ? 380 : 620
            try await fixture.settle()
            try fixture.assertTailVisible()
        }
        fixture.attach(to: self, name: "Chat tail after message and layout changes")
    }

    func testReturningToChatShowsTheTailAfterHiddenUpdates() async throws {
        let fixture = try await ScrollFixture()
        defer { fixture.close() }
        for _ in 0..<3 {
            fixture.state.showChat = false
            try await fixture.settle()
            fixture.state.entries.append(fixture.state.entries.count)
            fixture.state.expanded.toggle()
            fixture.state.showChat = true
            try await fixture.settle()
            try fixture.assertTailVisible()
        }
        fixture.attach(to: self, name: "Chat tail after returning from another tab")
    }

    func testSelectingTextPausesFollowingUntilSelectionEnds() async throws {
        let fixture = try await ScrollFixture()
        defer { fixture.close() }
        fixture.state.selecting = true
        try await fixture.settle()
        let offset = try fixture.scrollView().contentOffset.y
        fixture.state.entries.append(contentsOf: 50..<56)
        try await fixture.settle()
        XCTAssertEqual(try fixture.scrollView().contentOffset.y, offset, accuracy: 1,
            "Incoming messages must not move text that the reader is selecting")
        fixture.state.selecting = false
        try await fixture.settle()
        try fixture.assertTailVisible()
    }

    func testMeasuredOffscreenRowsDoNotTriggerHistoryPaging() async throws {
        let fixture = try await ScrollFixture()
        defer { fixture.close() }
        XCTAssertEqual(fixture.state.firstRowVisibleCount, 0,
            "Eager measurement must not treat onAppear as a request for older history")
        XCTAssertEqual(fixture.state.reachedTop, 0, "Opening at the tail must not load older history")
        try fixture.assertTailVisible()
    }

    func testLongConversationKeepsOnlyRowsNearTheViewportAlive() async throws {
        let fixture = try await ScrollFixture(entries: 3000)
        defer { fixture.close() }
        try fixture.assertTailVisible()
        XCTAssertLessThan(try fixture.liveRows(), 60, "Rows far from the viewport must be released")
        let scroll = try fixture.scrollView()
        fixture.beginReading()
        for step in 1...20 {
            scroll.contentOffset.y = max(0, scroll.contentOffset.y - 3000)
            try await fixture.settle(milliseconds: 50)
            XCTAssertLessThan(try fixture.liveRows(), 60, "Step \(step): rows behind the reader must be released")
        }
        fixture.endReading()
    }

    func testPrependingHistoryKeepsTheReadRowStill() async throws {
        let fixture = try await ScrollFixture(entries: 200)
        defer { fixture.close() }
        let scroll = try fixture.scrollView()
        fixture.beginReading()
        scroll.contentOffset.y -= 4000
        fixture.endReading()
        try await fixture.settle()
        let (id, before) = try fixture.firstVisibleRow()
        fixture.state.entries.insert(contentsOf: -60 ..< 0, at: 0)
        try await fixture.settle()
        let after = try fixture.rowMinY(id)
        XCTAssertEqual(after, before, accuracy: 1, "Older messages must appear above the reader without moving \(id)")
    }

    func testRowsResizingAroundTheReaderKeepTheReadRowStill() async throws {
        let fixture = try await ScrollFixture(entries: 300)
        defer { fixture.close() }
        let scroll = try fixture.scrollView()
        fixture.beginReading()
        scroll.contentOffset.y -= 6000
        fixture.endReading()
        try await fixture.settle()
        for _ in 0..<4 {
            let (id, before) = try fixture.firstVisibleRow()
            fixture.state.expanded.toggle()
            try await fixture.settle()
            XCTAssertEqual(try fixture.rowMinY(id), before, accuracy: 1, "Resizing rows must not move \(id)")
        }
    }
}

@MainActor @Observable private final class PageEventState {
    var active: Bool
    var entries = [0, 1]
    var reveal: ConversationListReveal?
    var followRequest = 0
    var reachedTop = 0
    var visibleRows: [String] = []
    init(active: Bool) { self.active = active }
}

private struct PageEventView: View {
    @Bindable var state: PageEventState
    var body: some View {
        ImpoConversationScrollView(rows: state.entries.map { entry in
            ConversationListRow(id: String(entry)) { Text("Message \(entry)").frame(height: 50) }
        }, unreadMessages: ConversationUnreadMessages([]), identifier: "paging.return",
            onReachTop: { state.reachedTop += 1 }, reveal: state.reveal, followRequest: state.followRequest,
            onVisibleRows: { state.visibleRows = $0 })
            .environment(\.primaryPageActive, state.active)
            .frame(height: 500)
    }
}

@MainActor private final class PageEventFixture {
    let state: PageEventState
    let window: UIWindow
    private let previous: UIWindow?
    init(active: Bool) async throws {
        state = PageEventState(active: active)
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        previous = scene.windows.first { $0.isKeyWindow }
        window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        window.rootViewController = UIHostingController(rootView: PageEventView(state: state))
        window.windowLevel = .alert + 1
        window.makeKeyAndVisible()
        try await settle()
    }
    func settle() async throws {
        window.layoutIfNeeded()
        try await Task.sleep(for: .milliseconds(300))
        window.layoutIfNeeded()
    }
    func scrollView() throws -> UIScrollView {
        func descendants(_ view: UIView) -> [UIView] { [view] + view.subviews.flatMap(descendants) }
        return try XCTUnwrap(descendants(window).first { $0 is UIScrollView } as? UIScrollView)
    }
    func close() { window.isHidden = true; window.rootViewController = nil; previous?.makeKey() }
}

extension ConversationScrollingTests {
    func testAFollowRequestAfterARevealShowsTheSentMessageAndKeepsFollowing() async throws {
        let fixture = try await PageEventFixture(active: true)
        defer { fixture.close() }
        fixture.state.entries = Array(0..<60)
        try await fixture.settle()
        XCTAssertEqual(fixture.state.visibleRows.last, "59")
        fixture.state.reveal = ConversationListReveal(id: "20", request: 1)
        try await fixture.settle()
        XCTAssertEqual(fixture.state.visibleRows.first, "20", "the list opened at the revealed row")
        fixture.state.entries.append(60)
        try await fixture.settle()
        XCTAssertEqual(fixture.state.visibleRows.first, "20", "a new row alone does not move a reader")
        XCTAssertFalse(fixture.state.visibleRows.contains("60"))
        fixture.state.followRequest = 1
        try await fixture.settle()
        XCTAssertEqual(fixture.state.visibleRows.last, "60", "the follow request of a send shows the newest row")
        fixture.state.entries.append(61)
        try await fixture.settle()
        XCTAssertEqual(fixture.state.visibleRows.last, "61", "and the list keeps following, so the reply shows too")
        fixture.state.followRequest = 1
        fixture.state.reveal = ConversationListReveal(id: "20", request: 1)
        fixture.state.entries.append(62)
        try await fixture.settle()
        XCTAssertEqual(fixture.state.visibleRows.last, "62", "the same reveal request is not applied again")
    }

    /// Main Chat opens at its first unread message (contracts/read-state.md) and then reads from there.
    func testRevealOpensAtTheRowAndStopsFollowing() async throws {
        let fixture = try await ScrollFixture(entries: 200)
        defer { fixture.close() }
        XCTAssertEqual(fixture.state.visibleRows.last, "tail")
        fixture.state.reveal = ConversationListReveal(id: "120", request: 1)
        try await fixture.settle()
        XCTAssertEqual(try fixture.rowMinY("scroll.test.row.120"), 0, accuracy: 2, "the revealed row sits at the top")
        XCTAssertEqual(fixture.state.visibleRows.first, "120")
        fixture.state.entries.append(contentsOf: 200..<205)
        try await fixture.settle()
        XCTAssertEqual(try fixture.rowMinY("scroll.test.row.120"), 0, accuracy: 2, "new messages do not pull the reader down")
        fixture.state.reveal = ConversationListReveal(id: "120", request: 1)
        fixture.state.expanded.toggle()
        try await fixture.settle()
        XCTAssertEqual(try fixture.rowMinY("scroll.test.row.120"), 0, accuracy: 2, "the same request is not applied again")
    }
}

@MainActor @Observable private final class ScrollFixtureState {
    var entries = Array(0..<50)
    var reveal: ConversationListReveal?
    var visibleRows: [String] = []
    var expanded = false
    var showChat = true
    var selecting = false
    var firstRowVisibleCount = 0
    var reachedTop = 0
    var viewportHeight: CGFloat = 620
}

private struct ScrollFixtureView: View {
    @Bindable var state: ScrollFixtureState
    var body: some View {
        VStack {
            Text("Conversation layout regression")
            if state.showChat {
                ConversationList(rows: state.entries.map { entry in
                    ConversationListRow(id: String(entry), revision: state.expanded) {
                        Text("Message \(entry)\nA reply with a dynamically sized chart.")
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .frame(height: entry.isMultiple(of: 3) ? (state.expanded ? 1100 : 180) : 70)
                            .background(Color.green.opacity(0.1))
                            .background { ScrollMarker(identifier: "scroll.test.row.\(entry)") }
                            .onScrollVisibilityChange(threshold: 0.01) { visible in
                                if visible && entry == 0 { state.firstRowVisibleCount += 1 }
                            }
                    }
                } + [ConversationListRow(id: "tail") { ScrollMarker(identifier: "scroll.test.tail").frame(height: 1) }],
                    isInteracting: state.selecting, spacing: 8,
                    padding: EdgeInsets(top: 16, leading: 16, bottom: 16, trailing: 16),
                    onReachTop: { state.reachedTop += 1 }, reveal: state.reveal,
                    onVisibleRows: { state.visibleRows = $0 }) { _, _ in EmptyView() }
                .frame(height: state.viewportHeight)
            } else { Text("Another tab") }
            Text("Composer stays outside the scroll view")
        }
    }
}

private struct ScrollMarker: UIViewRepresentable {
    let identifier: String
    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.accessibilityIdentifier = identifier
        return view
    }
    func updateUIView(_ uiView: UIView, context: Context) {}
}

@MainActor private final class ScrollFixture {
    let state = ScrollFixtureState()
    let window: UIWindow
    private let previousWindow: UIWindow?

    init(entries: Int = 50) async throws {
        state.entries = Array(0..<entries)
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        previousWindow = scene.windows.first { $0.isKeyWindow }
        window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        window.overrideUserInterfaceStyle = .light
        window.rootViewController = UIHostingController(rootView: ScrollFixtureView(state: state))
        window.windowLevel = .alert + 1
        window.makeKeyAndVisible()
        try await settle()
    }

    func settle(milliseconds: Int = 500) async throws {
        window.layoutIfNeeded()
        try await Task.sleep(for: .milliseconds(milliseconds))
        window.layoutIfNeeded()
    }

    /// Stand-ins for a finger: the list stops following the tail while the reader drags.
    func beginReading() {
        guard let scroll = try? scrollView() else { return }
        scroll.delegate?.scrollViewWillBeginDragging?(scroll)
    }

    func endReading() {
        guard let scroll = try? scrollView() else { return }
        scroll.delegate?.scrollViewDidEndDragging?(scroll, willDecelerate: false)
    }

    /// Hosted rows currently alive in the list.
    func liveRows() throws -> Int {
        try scrollView().subviews.count
    }

    /// The first row whose marker is inside the viewport, with its distance from the viewport top.
    func firstVisibleRow(file: StaticString = #filePath, line: UInt = #line) throws -> (String, CGFloat) {
        let scroll = try scrollView()
        let rows = descendants(scroll).compactMap { view -> (String, CGFloat)? in
            guard let id = view.accessibilityIdentifier, id.hasPrefix("scroll.test.row.") else { return nil }
            let rect = view.convert(view.bounds, to: scroll)
            guard rect.maxY > scroll.bounds.minY + 1, rect.minY < scroll.bounds.maxY else { return nil }
            return (id, rect.minY - scroll.bounds.minY)
        }.sorted { $0.1 < $1.1 }
        return try XCTUnwrap(rows.first, "No row is visible", file: file, line: line)
    }

    func rowMinY(_ id: String, file: StaticString = #filePath, line: UInt = #line) throws -> CGFloat {
        let scroll = try scrollView()
        let view = try XCTUnwrap(descendants(scroll).first { $0.accessibilityIdentifier == id }, "\(id) was released", file: file, line: line)
        return view.convert(view.bounds, to: scroll).minY - scroll.bounds.minY
    }

    private func descendants(_ view: UIView) -> [UIView] { [view] + view.subviews.flatMap(descendants) }

    func scrollView(file: StaticString = #filePath, line: UInt = #line) throws -> UIScrollView {
        try XCTUnwrap(descendants(window).first { $0 is UIScrollView } as? UIScrollView, file: file, line: line)
    }

    func assertTailVisible(file: StaticString = #filePath, line: UInt = #line) throws {
        let scroll = try scrollView(file: file, line: line)
        let marker = try XCTUnwrap(descendants(scroll).first { $0.accessibilityIdentifier == "scroll.test.tail" }, file: file, line: line)
        let rect = marker.convert(marker.bounds, to: scroll)
        XCTAssertGreaterThan(rect.maxY, scroll.bounds.minY, "The tail must not sit above a blank viewport", file: file, line: line)
        XCTAssertLessThanOrEqual(rect.maxY, scroll.bounds.maxY + 1, "The tail must be visible without tapping Scroll to bottom", file: file, line: line)
        let maxOffset = max(-scroll.adjustedContentInset.top,
            scroll.contentSize.height - scroll.bounds.height + scroll.adjustedContentInset.bottom)
        XCTAssertLessThanOrEqual(scroll.contentOffset.y, maxOffset + 1, "Layout must not leave an offset beyond the content", file: file, line: line)
    }

    func attach(to test: XCTestCase, name: String) {
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        let attachment = XCTAttachment(image: image)
        attachment.name = name
        attachment.lifetime = .keepAlways
        test.add(attachment)
    }

    func close() { window.isHidden = true; previousWindow?.makeKey() }
}
