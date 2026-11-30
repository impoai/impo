import XCTest
import SwiftUI
@testable import Instant

/// Real UIKit/SwiftUI hosting, with synthetic content and no XCUITest driver or account.
@MainActor final class RetainedTabPagesTests: XCTestCase {
    func testConditionalBaselineRecreatesPagesButNativeTabsRetainStateAndScroll() async throws {
        let baseline = try await TabFixture(retained: false)
        for index in 1...12 { baseline.state.selection = index % 2; try await baseline.settle() }
        XCTAssertEqual(baseline.probe.created.values.reduce(0, +), 13)
        baseline.close()

        let fixture = try await TabFixture()
        defer { fixture.close() }
        XCTAssertEqual(fixture.probe.created, [0: 1], "Unvisited tabs must not have a SwiftUI state graph")
        let edit = try XCTUnwrap(fixture.probe.drafts[0])
        edit.wrappedValue = "Unsent draft"
        let scroll = try fixture.scrollView()
        scroll.setContentOffset(CGPoint(x: 0, y: 640), animated: false)
        try await fixture.settle()
        let offset = scroll.contentOffset.y
        fixture.state.selection = 1
        try await fixture.settle()
        XCTAssertNil(scroll.window, "Hidden page renderers must leave the visible UIKit hierarchy")
        for index in 1...12 { fixture.state.selection = index % 2; try await fixture.settle() }
        XCTAssertEqual(fixture.probe.created, [0: 1, 1: 1])
        XCTAssertTrue(try fixture.scrollView() === scroll)
        XCTAssertEqual(scroll.contentOffset.y, offset, accuracy: 1)
        XCTAssertEqual(fixture.probe.drafts[0]?.wrappedValue, "Unsent draft")
        XCTAssertEqual(fixture.probe.running, [0], "Only the visible page may keep a page task alive")
        XCTAssertEqual(fixture.probe.active, [0])
        fixture.attach(to: self, name: "Retained page after twelve switches")
        print("TAB_RETENTION baseline creations=13 retained creations=2 switches=12 draft=preserved scroll=\(offset) activeTasks=1")
    }

    func testSettingsBackgroundAndScopeResetDoNotLeavePageTasksAlive() async throws {
        let fixture = try await TabFixture()
        defer { fixture.close() }
        for index in 1..<4 { fixture.state.selection = index; try await fixture.settle() }
        XCTAssertEqual(fixture.probe.created, [0: 1, 1: 1, 2: 1, 3: 1])
        fixture.state.selection = nil
        try await fixture.settle()
        XCTAssertTrue(fixture.probe.running.isEmpty)
        XCTAssertTrue(fixture.probe.active.isEmpty)
        fixture.state.selection = 0
        try await fixture.settle()
        XCTAssertEqual(fixture.probe.created[0], 1)
        fixture.state.phase = .background
        try await fixture.settle()
        XCTAssertTrue(fixture.probe.running.isEmpty)
        fixture.state.phase = .active
        try await fixture.settle()
        XCTAssertEqual(fixture.probe.running, [0])
        let oldTasks = Set(fixture.probe.runningTasks.keys)
        let oldPages = Set(fixture.probe.activePages.keys)
        fixture.state.scope = PrimaryPageScope(account: "second", live: true, debug: false)
        try await fixture.settle()
        XCTAssertEqual(fixture.probe.created[0], 2)
        XCTAssertEqual(fixture.probe.destroyed.values.reduce(0, +), 4)
        XCTAssertEqual(fixture.probe.running, [0])
        XCTAssertEqual(fixture.probe.active, [0])
        XCTAssertTrue(oldTasks.isDisjoint(with: fixture.probe.runningTasks.keys))
        XCTAssertTrue(oldPages.isDisjoint(with: fixture.probe.activePages.keys))
        fixture.state.scope = PrimaryPageScope(account: "second", live: false, debug: true)
        try await fixture.settle()
        XCTAssertEqual(fixture.probe.created[0], 3, "Mode changes also destroy old page state")
    }

    func testFullScreenCoverSuspendsPresenterAndReturnReusesPage() async throws {
        let fixture = try await TabFixture()
        defer { fixture.close() }
        let page = try XCTUnwrap(fixture.tabController()?.selectedViewController)
        let controller = try XCTUnwrap(page.children.first, "Present from the hosting controller, like a SwiftUI cover")
        let cover = UIViewController()
        cover.modalPresentationStyle = .fullScreen
        controller.present(cover, animated: false)
        try await fixture.settle()
        XCTAssertTrue(fixture.probe.running.isEmpty)
        XCTAssertTrue(fixture.probe.active.isEmpty)
        cover.dismiss(animated: false)
        try await fixture.settle()
        XCTAssertEqual(fixture.probe.created, [0: 1])
        XCTAssertEqual(fixture.probe.running, [0])
    }

    func testExplicitNavigationDismissesDepartingSwiftUIPresentations() async throws {
        for fullScreen in [false, true] {
            for destination: Int? in [1, nil] {
                let destinationName = destination.map(String.init) ?? "Settings"
                print("TAB_PRESENTATION fullScreen=\(fullScreen) destination=\(destinationName)")
                let fixture = try await TabFixture()
                defer { fixture.close() }
                let binding = try XCTUnwrap(fullScreen ? fixture.probe.covers[0] : fixture.probe.sheets[0])
                binding.wrappedValue = true
                try await fixture.settle()
                let presentation = try XCTUnwrap(fixture.presentation(), "The selected page must present its own modal")
                try await fixture.settlePresentation(presentation)
                if fullScreen {
                    XCTAssertTrue(fixture.probe.running.isEmpty, "A completed full-screen presentation must suspend its presenter")
                    XCTAssertEqual(fixture.probe.presentationTasks.count, 1, "The selected cover must keep its own visible work")
                    fixture.state.phase = .inactive
                    try await fixture.settle()
                    XCTAssertNotNil(presentation.view.window, "Appearance/background changes must not dismiss the current page's cover")
                    XCTAssertTrue(fixture.probe.presentationTasks.isEmpty)
                    fixture.state.phase = .active
                    try await fixture.settle()
                    XCTAssertEqual(fixture.probe.presentationTasks.count, 1)
                }
                // The app's deep-link handler updates selection in the same way as the dock.
                fixture.state.selection = destination
                try await fixture.settle()
                XCTAssertNil(fixture.presentation(), "Explicit tab/Settings navigation must dismiss the departing modal")
                XCTAssertNil(presentation.view.window)
                XCTAssertFalse(binding.wrappedValue, "SwiftUI presentation state must also be cleared")
                XCTAssertTrue(fixture.probe.presentationTasks.isEmpty)
                if destination == nil { XCTAssertTrue(fixture.probe.running.isEmpty) }
                else { XCTAssertEqual(fixture.probe.running, [1]) }
                fixture.state.selection = 0
                try await fixture.settle()
                XCTAssertNil(fixture.presentation(), "Returning must not reopen the old modal")
                XCTAssertEqual(fixture.probe.created[0], 1)
            }
        }
    }
}

@MainActor @Observable private final class TabFixtureState {
    var selection: Int? = 0
    var scope = PrimaryPageScope(account: "first", live: true, debug: false)
    var phase = ScenePhase.active
}

@MainActor private final class TabProbe {
    var created: [Int: Int] = [:]
    var destroyed: [Int: Int] = [:]
    var drafts: [Int: Binding<String>] = [:]
    var sheets: [Int: Binding<Bool>] = [:]
    var covers: [Int: Binding<Bool>] = [:]
    var presentationTasks: Set<UUID> = []
    var activePages: [UUID: Int] = [:]
    var runningTasks: [UUID: Int] = [:]
    // Preserve multiplicity: two live instances of tab 0 must fail an expected [0].
    var active: [Int] { activePages.values.sorted() }
    var running: [Int] { runningTasks.values.sorted() }
}

private final class TabLifetime: ObservableObject {
    let id = UUID()
    let index: Int
    let probe: TabProbe
    @MainActor init(index: Int, probe: TabProbe) {
        self.index = index; self.probe = probe
        probe.created[index, default: 0] += 1
    }
    deinit {
        let index = index, probe = probe
        Task { @MainActor in probe.destroyed[index, default: 0] += 1 }
    }
}

private struct TabTestPage: View {
    @Environment(\.primaryPageActive) private var active
    @StateObject private var lifetime: TabLifetime
    @State private var draft = ""
    @State private var showSheet = false
    @State private var showCover = false
    let index: Int
    let probe: TabProbe

    init(index: Int, probe: TabProbe) {
        self.index = index; self.probe = probe
        _lifetime = StateObject(wrappedValue: TabLifetime(index: index, probe: probe))
    }
    var body: some View {
        let _ = lifetime
        ScrollView {
            VStack {
                Text("Page \(index)")
                TextField("Draft", text: $draft)
                ForEach(0..<80) { Text("Row \($0)").frame(height: 40) }
            }
        }
        .onAppear { probe.drafts[index] = $draft; probe.sheets[index] = $showSheet; probe.covers[index] = $showCover }
        .sheet(isPresented: $showSheet) { TabTestPresentation(probe: probe).primaryPagePresentation() }
        .fullScreenCover(isPresented: $showCover) { TabTestPresentation(probe: probe).primaryPagePresentation(fullScreen: true) }
        .onChange(of: active, initial: true) { _, value in
            if value { probe.activePages[lifetime.id] = index } else { probe.activePages[lifetime.id] = nil }
        }
        .onDisappear { probe.activePages[lifetime.id] = nil }
        .primaryPageTask {
            let id = UUID()
            probe.runningTasks[id] = index
            defer { probe.runningTasks[id] = nil }
            do { try await Task.sleep(for: .seconds(3600)) } catch {}
        }
    }
}

private struct TabTestPresentation: View {
    let probe: TabProbe
    var body: some View {
        Text("Synthetic presentation").primaryPageTask {
            let id = UUID()
            probe.presentationTasks.insert(id)
            defer { probe.presentationTasks.remove(id) }
            do { try await Task.sleep(for: .seconds(3600)) } catch {}
        }
    }
}

private struct TabTestRoot: View {
    let state: TabFixtureState
    let probe: TabProbe
    let retained: Bool
    var body: some View {
        Group {
            if retained {
                RetainedTabPages(selection: state.selection, scope: state.scope) { AnyView(TabTestPage(index: $0, probe: probe)) }
            } else {
                if state.selection == 0 { TabTestPage(index: 0, probe: probe) }
                else { TabTestPage(index: 1, probe: probe) }
            }
        }.environment(\.scenePhase, state.phase)
    }
}

@MainActor private final class TabFixture {
    let state = TabFixtureState()
    let probe = TabProbe()
    let window: UIWindow
    private let previous: UIWindow?

    init(retained: Bool = true) async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        previous = scene.windows.first { $0.isKeyWindow }
        window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        window.rootViewController = UIHostingController(rootView: TabTestRoot(state: state, probe: probe, retained: retained))
        window.windowLevel = .alert + 1
        window.makeKeyAndVisible()
        try await settle()
    }
    func settle() async throws {
        window.layoutIfNeeded()
        try await Task.sleep(for: .milliseconds(500))
        window.layoutIfNeeded()
    }
    private func descendants(_ view: UIView) -> [UIView] { [view] + view.subviews.flatMap(descendants) }
    func scrollView() throws -> UIScrollView {
        try XCTUnwrap(descendants(tabController()?.selectedViewController?.view ?? window).first { $0 is UIScrollView } as? UIScrollView)
    }
    func tabController() -> RetainedTabController? {
        func find(_ controller: UIViewController) -> RetainedTabController? {
            if let tabs = controller as? RetainedTabController { return tabs }
            return controller.children.compactMap(find).first
        }
        return window.rootViewController.flatMap(find)
    }
    func presentation() -> UIViewController? {
        func find(_ controller: UIViewController) -> UIViewController? {
            controller.presentedViewController ?? controller.children.compactMap(find).first
        }
        return window.rootViewController.flatMap(find)
    }
    func settlePresentation(_ controller: UIViewController) async throws {
        for _ in 0..<100 {
            if !controller.isBeingPresented && controller.transitionCoordinator == nil {
                // SwiftUI appearance work follows UIKit's transition completion on the main actor.
                try await Task.sleep(for: .milliseconds(100))
                return
            }
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTFail("The native presentation transition did not finish")
    }
    func attach(to test: XCTestCase, name: String) {
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        let attachment = XCTAttachment(image: image)
        attachment.name = name; attachment.lifetime = .keepAlways
        test.add(attachment)
    }
    func close() {
        probe.drafts = [:]; probe.sheets = [:]; probe.covers = [:]
        window.isHidden = true; window.rootViewController = nil; previous?.makeKey()
    }
}
