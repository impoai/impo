import XCTest
import SwiftUI
@testable import Instant

/// Real MainView, dock and four pages, hosted with isolated synthetic models. No microphone or backend.
@MainActor final class MainTabHostingTests: XCTestCase {
    func testMainChatKeepsReadingPositionAndDraftAcrossAllTabs() async throws {
        print("TAB_HOSTING reduceMotion=\(UIAccessibility.isReduceMotionEnabled)")
        let suite = "MainTabHostingTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        let storage = FileManager.default.temporaryDirectory.appendingPathComponent(suite)
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: storage) }
        let app = AppModel(defaults: defaults)
        app.useLiveBackend = false; app.isOnboarded = true
        app.messages = (0..<100).map { ChatMessage(id: "fixture.\($0)", role: $0.isMultiple(of: 2) ? "user" : "assistant",
            text: "Synthetic message \($0). A saved reading position should stay here when changing tabs.") }
        let today = TodayModel(); today.briefs = TodayPreview.briefs
        let listening = ListeningModel(storageRoot: storage, requestPermission: { false }, observeAudio: false, observeNetwork: false)
        let root = MainView().environment(app).environment(ConversationsModel()).environment(GadgetsModel())
            .environment(today).environment(listening).environment(MemoriesModel()).environment(ClientPermissions(defaults: defaults))
            .environment(\.scenePhase, .active)
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let previous = scene.windows.first { $0.isKeyWindow }
        let window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        window.overrideUserInterfaceStyle = .light
        window.rootViewController = UIHostingController(rootView: root)
        window.windowLevel = .alert + 1
        window.makeKeyAndVisible()
        defer { window.isHidden = true; window.rootViewController = nil; previous?.makeKey() }
        try await settle(window)
        let tabs = try XCTUnwrap(controllers(window.rootViewController!).first { $0 is RetainedTabController } as? RetainedTabController)
        let chat = try XCTUnwrap(tabs.selectedViewController)
        let scroll = try XCTUnwrap(views(chat.view).first { $0 is UIScrollView } as? UIScrollView)
        let editor = try XCTUnwrap(views(window).compactMap { $0 as? UITextView }.first { $0.isEditable })
        editor.text = "Unsent synthetic draft"
        editor.delegate?.textViewDidChange?(editor)
        editor.becomeFirstResponder()
        try await settle(window)
        scroll.delegate?.scrollViewWillBeginDragging?(scroll)
        scroll.contentOffset.y = max(0, scroll.contentOffset.y - 1600)
        scroll.delegate?.scrollViewDidEndDragging?(scroll, willDecelerate: false)
        editor.resignFirstResponder()
        try await settle(window)
        let offset = scroll.contentOffset.y
        attach(window, name: "Main Chat before tab switches")
        var todayScroll: UIScrollView?
        var todayOffset: CGFloat = 0
        for tab in 1..<4 {
            app.selectedTab = tab
            try await settle(window)
            XCTAssertEqual(tabs.selectedIndex, tab)
            XCTAssertTrue(tabs.selectedViewController?.parent === tabs)
            XCTAssertEqual(tabs.selectedViewController?.view.convert(.zero, to: window).y,
                           tabs.view.convert(.zero, to: window).y)
            XCTAssertFalse(editor.isFirstResponder)
            attach(window, name: ["", "Today retained tab", "Gadgets retained tab", "Rewind retained tab"][tab])
            if tab == 1 {
                todayScroll = views(try XCTUnwrap(tabs.selectedViewController).view).first { $0 is UIScrollView } as? UIScrollView
                todayScroll?.setContentOffset(CGPoint(x: 0, y: 220), animated: false)
                try await settle(window)
                todayOffset = todayScroll?.contentOffset.y ?? 0
            }
        }
        let pages = tabs.retainedControllers
        app.messages.append(ChatMessage(id: "fixture.hidden", role: "assistant", text: "A synthetic reply while Chat is hidden."))
        for index in 0..<12 {
            app.selectedTab = index % 4
            try await Task.sleep(for: .milliseconds(60))
        }
        app.selectedTab = 0
        try await settle(window)
        XCTAssertTrue(tabs.selectedViewController === chat)
        for index in 0..<4 { XCTAssertTrue(tabs.retainedControllers[index] === pages[index]) }
        XCTAssertTrue(views(chat.view).contains { $0 === scroll })
        XCTAssertEqual(scroll.contentOffset.y, offset, accuracy: 2)
        let returnedEditor = try XCTUnwrap(views(window).compactMap { $0 as? UITextView }.first { $0.isEditable })
        XCTAssertEqual(returnedEditor.text, "Unsent synthetic draft")
        XCTAssertFalse(returnedEditor.isFirstResponder)
        attach(window, name: "Main Chat after returning with draft and reading position")
        app.echoNavigationPending = true; app.transcriptNavigationID = UUID()
        let briefID = try XCTUnwrap(today.briefs.last?.id)
        app.notificationBriefID = briefID
        try await settle(window)
        XCTAssertTrue(app.echoNavigationPending, "Hidden Rewind must not consume navigation")
        XCTAssertEqual(app.notificationBriefID, briefID, "Hidden Today must not consume a notification")
        // Check the saved position before delivering the explicit notification scroll request.
        app.notificationBriefID = nil; app.selectedTab = 1
        try await settle(window)
        XCTAssertEqual(try XCTUnwrap(todayScroll).contentOffset.y, todayOffset, accuracy: 2)
        app.notificationBriefID = briefID
        try await settle(window)
        XCTAssertNil(app.notificationBriefID)
        app.selectedTab = 3
        try await settle(window)
        XCTAssertFalse(app.echoNavigationPending)
        window.overrideUserInterfaceStyle = .dark
        app.selectedTab = 0
        try await settle(window)
        attach(window, name: "Retained Main Chat in dark appearance")
    }

    private func settle(_ window: UIWindow) async throws {
        window.layoutIfNeeded()
        try await Task.sleep(for: .milliseconds(700))
        window.layoutIfNeeded()
    }
    private func views(_ view: UIView) -> [UIView] { [view] + view.subviews.flatMap(views) }
    private func controllers(_ controller: UIViewController) -> [UIViewController] { [controller] + controller.children.flatMap(controllers) }
    private func attach(_ window: UIWindow, name: String) {
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in window.drawHierarchy(in: window.bounds, afterScreenUpdates: true) }
        let attachment = XCTAttachment(image: image)
        attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }
}
