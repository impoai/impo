import SwiftUI

struct PrimaryPageScope: Hashable {
    let account: String?
    let live: Bool
    let debug: Bool
    var backend = ""
}

private struct PrimaryPageActiveKey: EnvironmentKey { static let defaultValue = true }
private struct PrimaryPageSelectedKey: EnvironmentKey { static let defaultValue = true }
private struct PrimaryPageActivityKey: EnvironmentKey {
    static let defaultValue: RetainedTabController.Activity? = nil
}

extension EnvironmentValues {
    /// Page-local work must stop when its retained controller is hidden or the app is inactive.
    var primaryPageActive: Bool {
        get { self[PrimaryPageActiveKey.self] }
        set { self[PrimaryPageActiveKey.self] = newValue }
    }
    var primaryPageSelected: Bool {
        get { self[PrimaryPageSelectedKey.self] }
        set { self[PrimaryPageSelectedKey.self] = newValue }
    }
    fileprivate var primaryPageActivity: RetainedTabController.Activity? {
        get { self[PrimaryPageActivityKey.self] }
        set { self[PrimaryPageActivityKey.self] = newValue }
    }
}

private struct PrimaryPageTaskID<ID: Equatable>: Equatable {
    let active: Bool
    let value: ID
}

private struct PrimaryPageTask<ID: Equatable>: ViewModifier {
    @Environment(\.primaryPageActive) private var active
    let id: ID
    let action: @MainActor () async -> Void

    func body(content: Content) -> some View {
        content.task(id: PrimaryPageTaskID(active: active, value: id)) {
            guard active, !Task.isCancelled else { return }
            await action()
        }
    }
}

private struct PrimaryPagePresentation: ViewModifier {
    @Environment(\.primaryPageSelected) private var selected
    @Environment(\.scenePhase) private var phase
    @Environment(\.dismiss) private var dismiss
    @Environment(\.primaryPageActivity) private var activity
    @State private var id = UUID()
    var fullScreen: Bool
    func body(content: Content) -> some View {
        // A page's full-screen presentation is visible while its presenting page is hidden.
        content.environment(\.primaryPageActive, selected && phase == .active)
            .onAppear { if fullScreen { activity?.fullScreenPresentations.insert(id) } }
            .onDisappear { activity?.fullScreenPresentations.remove(id) }
            .onChange(of: selected, initial: true) { _, selected in
                guard !selected else { return }
                // Explicit navigation leaves this page. Dismiss through SwiftUI so its
                // presentation binding resets too; ordinary appearance changes do not dismiss.
                var transaction = Transaction(); transaction.disablesAnimations = true
                withTransaction(transaction) { dismiss() }
            }
    }
}

extension View {
    func primaryPageTask<ID: Equatable>(id: ID, _ action: @escaping @MainActor () async -> Void) -> some View {
        modifier(PrimaryPageTask(id: id, action: action))
    }
    func primaryPageTask(_ action: @escaping @MainActor () async -> Void) -> some View {
        primaryPageTask(id: true, action)
    }
    func primaryPagePresentation(fullScreen: Bool = false) -> some View {
        modifier(PrimaryPagePresentation(fullScreen: fullScreen))
    }
}

/// Retains visited hosting controllers while UIKit owns visible containment and appearance.
/// SwiftUI state belongs to those controllers. Nil selection suspends pages for Settings.
struct RetainedTabPages: UIViewControllerRepresentable {
    let selection: Int?
    let scope: PrimaryPageScope
    var count = 5
    var topInset: CGFloat = 0
    var resetPageCaches: () -> Void = {}
    let page: (Int) -> AnyView

    func makeUIViewController(context: Context) -> RetainedTabController {
        RetainedTabController(count: count)
    }

    func updateUIViewController(_ controller: RetainedTabController, context: Context) {
        controller.show(selection, scope: scope, environment: context.environment, topInset: topInset,
                        resetPageCaches: resetPageCaches, page: page)
    }
}

@MainActor final class RetainedTabController: UIPageViewController {
    /// Forward app state and public presentation values, not the parent's private layout environment.
    /// A hosting root owns its own safe-area and presentation geometry.
    @MainActor private struct PageEnvironment {
        let app: AppModel?
        let conversations: ConversationsModel?
        let gadgets: GadgetsModel?
        let listening: ListeningModel?
        let today: TodayModel?
        let memories: MemoriesModel?
        let permissions: ClientPermissions?
        let scenePhase: ScenePhase
        let colorScheme: ColorScheme
        let dynamicTypeSize: DynamicTypeSize
        let locale: Locale
        let timeZone: TimeZone
        let layoutDirection: LayoutDirection
        let openURL: OpenURLAction
        let isEnabled: Bool

        init(_ values: EnvironmentValues) {
            app = values[AppModel.self]; conversations = values[ConversationsModel.self]
            gadgets = values[GadgetsModel.self]; listening = values[ListeningModel.self]
            today = values[TodayModel.self]; memories = values[MemoriesModel.self]
            permissions = values[ClientPermissions.self]
            scenePhase = values.scenePhase; colorScheme = values.colorScheme
            dynamicTypeSize = values.dynamicTypeSize; locale = values.locale; timeZone = values.timeZone
            layoutDirection = values.layoutDirection; openURL = values.openURL
            isEnabled = values.isEnabled
        }
    }

    @MainActor @Observable final class Activity {
        var selected = false
        var visible = false
        // SwiftUI covers can keep the native presenting controller appeared.
        var fullScreenPresentations: Set<UUID> = []
    }

    private struct Root: View {
        let content: AnyView
        let activity: Activity
        var environment: PageEnvironment
        var body: some View {
            content
                .environment(\.primaryPageActive, activity.selected && activity.visible && activity.fullScreenPresentations.isEmpty && environment.scenePhase == .active)
                .environment(\.primaryPageSelected, activity.selected)
                .environment(\.primaryPageActivity, activity)
                .environment(environment.app).environment(environment.conversations).environment(environment.gadgets)
                .environment(environment.listening).environment(environment.today).environment(environment.memories)
                .environment(environment.permissions)
                .environment(\.scenePhase, environment.scenePhase).environment(\.colorScheme, environment.colorScheme)
                .environment(\.dynamicTypeSize, environment.dynamicTypeSize).environment(\.locale, environment.locale)
                .environment(\.timeZone, environment.timeZone).environment(\.layoutDirection, environment.layoutDirection)
                .environment(\.openURL, environment.openURL)
                .environment(\.isEnabled, environment.isEnabled)
        }
    }

    private final class Page: UIViewController {
        let activity = Activity()
        private(set) var host: UIHostingController<Root>?

        func load(content: () -> AnyView, environment: PageEnvironment) {
            guard host == nil else { return }
            let host = UIHostingController(rootView: Root(content: content(), activity: activity, environment: environment))
            host.safeAreaRegions = [.container]
            self.host = host
            if isViewLoaded { attach(host) }
        }

        func unload() {
            guard let host else { return }
            host.willMove(toParent: nil)
            host.viewIfLoaded?.removeFromSuperview()
            host.removeFromParent()
            self.host = nil
            activity.fullScreenPresentations = []
        }

        func dismissPresentation() {
            if let host, host.presentedViewController != nil { host.dismiss(animated: false) }
            else if presentedViewController != nil { dismiss(animated: false) }
        }

        override func viewDidLoad() {
            super.viewDidLoad()
            view.backgroundColor = .clear
            if let host { attach(host) }
        }

        private func attach(_ host: UIHostingController<Root>) {
            addChild(host)
            host.view.backgroundColor = .clear
            host.view.translatesAutoresizingMaskIntoConstraints = false
            view.addSubview(host.view)
            NSLayoutConstraint.activate([
                host.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
                host.view.trailingAnchor.constraint(equalTo: view.trailingAnchor),
                host.view.topAnchor.constraint(equalTo: view.topAnchor),
                host.view.bottomAnchor.constraint(equalTo: view.bottomAnchor)
            ])
            host.didMove(toParent: self)
        }

        override func viewWillAppear(_ animated: Bool) {
            super.viewWillAppear(animated)
            activity.visible = true
        }
        override func viewWillDisappear(_ animated: Bool) {
            activity.visible = false
            view.endEditing(true)
            super.viewWillDisappear(animated)
        }
    }

    private let pageCount: Int
    private var scope: PrimaryPageScope?
    private var pages: [Page] = []
    private let suspended = UIViewController()
    private(set) var selectedIndex: Int
    var selectedViewController: UIViewController? { viewControllers?.first }
    var retainedControllers: [UIViewController] { pages }

    init(count: Int) {
        pageCount = count
        selectedIndex = count
        super.init(transitionStyle: .scroll, navigationOrientation: .horizontal, options: nil)
        // No data source: navigation belongs to the existing dock, not a competing swipe gesture.
        pages = (0..<count).map { _ in Page() }
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .clear
    }

    func show(_ selection: Int?, scope: PrimaryPageScope, environment: EnvironmentValues, topInset: CGFloat = 0,
              resetPageCaches: () -> Void, page: (Int) -> AnyView) {
        let environment = PageEnvironment(environment)
        if self.scope != scope {
            // Clear before forwarding the new account's environment into any existing page graph.
            for host in pages {
                host.activity.selected = false
                host.dismissPresentation()
            }
            display(suspended)
            for host in pages { host.unload() }
            resetPageCaches()
            self.scope = scope
        }
        let selection = selection.flatMap { (0..<pageCount).contains($0) ? $0 : nil }
        selectedIndex = selection ?? pageCount
        for (index, host) in pages.enumerated() {
            host.activity.selected = index == selection
            if index != selection { host.dismissPresentation() }
            host.host?.rootView.environment = environment
        }
        guard let selection else {
            display(suspended)
            return
        }
        pages[selection].load(content: { page(selection) }, environment: environment)
        if let host = pages[selection].host, host.additionalSafeAreaInsets.top != topInset {
            host.additionalSafeAreaInsets.top = topInset
        }
        display(pages[selection])
    }

    private func display(_ page: UIViewController) {
        guard selectedViewController !== page else { return }
        setViewControllers([page], direction: .forward, animated: false)
    }
}
