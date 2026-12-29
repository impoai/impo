import SwiftUI

/// Left-edge swipe to go back, for screens that are not pushed on a NavigationStack
/// (full-screen covers, sheets and in-place pages have no system back gesture).
///
/// The page follows the finger from the left edge and goes back past a distance or a quick
/// flick; otherwise it springs back. Only drags that start at the edge count, so horizontal
/// scrollers inside the page (code blocks, date rails) keep working.
struct SwipeBack: ViewModifier {
    var enabled = true
    var coordinateSpace: CoordinateSpace = .global
    var handlesEscape = true
    let action: () -> Void

    @GestureState(resetTransaction: Transaction(animation: .spring(response: 0.3, dampingFraction: 0.85)))
    private var offset: CGFloat = 0
    private let edge: CGFloat = 28

    @ViewBuilder func body(content: Content) -> some View {
        if handlesEscape {
            tracking(content).accessibilityAction(.escape) { if enabled { action() } }
        } else {
            tracking(content)
        }
    }

    private func tracking(_ content: Content) -> some View {
        // Keep the gesture host stationary as the page moves. Gesture state also
        // resets when a nested scroll view interrupts a drag without onEnded.
        ZStack { content.offset(x: offset) }
            // Empty areas at the edge (between controls) must still receive the drag.
            .contentShape(Rectangle())
            .simultaneousGesture(
                DragGesture(minimumDistance: 12, coordinateSpace: coordinateSpace)
                    .updating($offset) { value, offset, _ in
                        guard enabled, value.startLocation.x <= edge else { return }
                        let horizontal = value.translation.width > abs(value.translation.height)
                        offset = horizontal ? max(0, value.translation.width) : 0
                    }
                    .onEnded { value in
                        guard enabled, value.startLocation.x <= edge else { return }
                        let horizontal = value.translation.width > abs(value.translation.height)
                        if horizontal && (value.translation.width > 110 || value.predictedEndTranslation.width > 260) {
                            action()
                        }
                    },
                including: enabled ? .all : .subviews
            )
    }
}

/// Swipe-back that dismisses the presented sheet or full-screen cover it is applied to.
private struct SwipeToDismiss: ViewModifier {
    @Environment(\.dismiss) private var dismiss
    var enabled: Bool
    func body(content: Content) -> some View { content.modifier(SwipeBack(enabled: enabled) { dismiss() }) }
}

extension View {
    func swipeBack(enabled: Bool = true, coordinateSpace: CoordinateSpace = .global, _ action: @escaping () -> Void) -> some View {
        modifier(SwipeBack(enabled: enabled, coordinateSpace: coordinateSpace, action: action))
    }
    /// Apply inside a `.sheet` / `.fullScreenCover` content closure.
    func swipeToDismiss(enabled: Bool = true) -> some View { modifier(SwipeToDismiss(enabled: enabled)) }
}

struct GroupInPlaceBack: PreferenceKey {
    static let defaultValue = false

    static func reduce(value: inout Bool, nextValue: () -> Bool) {
        value = value || nextValue()
    }
}

@MainActor
final class GroupBackGate: NSObject, UIGestureRecognizerDelegate {
    var state = GroupBackState()
    weak var blur: SwipeBackBlurView?
    private weak var navigation: UINavigationController?
    private weak var edge: UIGestureRecognizer?
    private weak var content: UIGestureRecognizer?
    private weak var systemEdgeDelegate: (any UIGestureRecognizerDelegate)?
    private weak var systemContentDelegate: (any UIGestureRecognizerDelegate)?
    private var swipeStart: CGFloat = 0
    private var watchesPop = false

    func install(in navigation: UINavigationController) {
        if self.navigation !== navigation {
            restore()
            self.navigation = navigation
        }
        if let recognizer = navigation.interactivePopGestureRecognizer, recognizer.delegate !== self {
            edge?.removeTarget(self, action: #selector(followPop))
            edge = recognizer
            systemEdgeDelegate = recognizer.delegate
            recognizer.delegate = self
            recognizer.addTarget(self, action: #selector(followPop))
        }
        if #available(iOS 26.0, *), let recognizer = navigation.interactiveContentPopGestureRecognizer, recognizer.delegate !== self {
            content?.removeTarget(self, action: #selector(followPop))
            content = recognizer
            systemContentDelegate = recognizer.delegate
            recognizer.delegate = self
            recognizer.addTarget(self, action: #selector(followPop))
        }
    }

    func restore() {
        if edge?.delegate === self { edge?.delegate = systemEdgeDelegate }
        if content?.delegate === self { content?.delegate = systemContentDelegate }
        edge?.removeTarget(self, action: #selector(followPop))
        content?.removeTarget(self, action: #selector(followPop))
        blur?.clear()
        watchesPop = false
        navigation = nil
        edge = nil
        content = nil
        systemEdgeDelegate = nil
        systemContentDelegate = nil
    }

    func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        guard !state.split, allowsPop else { return false }
        let begins = gestureRecognizer === content
            ? systemContentDelegate?.gestureRecognizerShouldBegin?(gestureRecognizer) ?? true
            : gestureRecognizer === edge
        if begins, state.leavesChat, let page = navigation?.topViewController?.view { blur?.capture(page) }
        return begins
    }

    @objc private func followPop(_ recognizer: UIGestureRecognizer) {
        guard state.leavesChat || watchesPop, let navigation, let blur else { return }
        let x = recognizer.location(in: navigation.view).x
        switch recognizer.state {
        case .began:
            swipeStart = x
            watchesPop = false
            blur.begin()
            watchPop(of: navigation, blurring: blur)
        case .changed:
            watchPop(of: navigation, blurring: blur)
            blur.follow(travel: x - swipeStart, width: navigation.view.bounds.width)
        case .ended, .cancelled, .failed:
            watchesPop = false
            blur.release()
        default: break
        }
    }

    private func watchPop(of navigation: UINavigationController, blurring blur: SwipeBackBlurView) {
        guard !watchesPop, let pop = navigation.transitionCoordinator else { return }
        watchesPop = true
        let swipe = blur.swipe
        pop.notifyWhenInteractionChanges { [weak blur] context in
            blur?.settle(leaving: !context.isCancelled, swipe: swipe)
        }
        pop.animate(alongsideTransition: nil) { [weak blur] context in
            if context.isCancelled { blur?.settle(leaving: false, swipe: swipe) } else { blur?.clear(swipe: swipe) }
        }
    }

    var allowsPop: Bool {
        guard let navigation else { return false }
        return state.allowsPop(stackDepth: navigation.viewControllers.count,
                               transitioning: navigation.transitionCoordinator != nil,
                               presenting: navigation.presentedViewController != nil || navigation.topViewController?.presentedViewController != nil)
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        if gestureRecognizer === content {
            var view = touch.view
            while let current = view {
                if let scroll = current as? UIScrollView, scroll.isScrollEnabled,
                   scroll.alwaysBounceHorizontal ||
                   scroll.contentSize.width + scroll.adjustedContentInset.left + scroll.adjustedContentInset.right > scroll.bounds.width + 1 {
                    return false
                }
                view = current.superview
            }
        }
        return systemDelegate(for: gestureRecognizer)?.gestureRecognizer?(gestureRecognizer, shouldReceive: touch) ?? true
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive event: UIEvent) -> Bool {
        systemDelegate(for: gestureRecognizer)?.gestureRecognizer?(gestureRecognizer, shouldReceive: event) ?? true
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive press: UIPress) -> Bool {
        systemDelegate(for: gestureRecognizer)?.gestureRecognizer?(gestureRecognizer, shouldReceive: press) ?? true
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
        systemDelegate(for: gestureRecognizer)?.gestureRecognizer?(gestureRecognizer, shouldRecognizeSimultaneouslyWith: other) ?? false
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldRequireFailureOf other: UIGestureRecognizer) -> Bool {
        systemDelegate(for: gestureRecognizer)?.gestureRecognizer?(gestureRecognizer, shouldRequireFailureOf: other) ?? false
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldBeRequiredToFailBy other: UIGestureRecognizer) -> Bool {
        systemDelegate(for: gestureRecognizer)?.gestureRecognizer?(gestureRecognizer, shouldBeRequiredToFailBy: other) ?? false
    }

    private func systemDelegate(for recognizer: UIGestureRecognizer) -> (any UIGestureRecognizerDelegate)? {
        recognizer === content ? systemContentDelegate : systemEdgeDelegate
    }
}

struct GroupBackGesture: UIViewControllerRepresentable {
    let gate: GroupBackGate

    func makeUIViewController(context: Context) -> Controller { Controller(gate: gate) }

    func updateUIViewController(_ controller: Controller, context: Context) {}

    final class Controller: UIViewController {
        private let gate: GroupBackGate

        init(gate: GroupBackGate) {
            self.gate = gate
            super.init(nibName: nil, bundle: nil)
        }

        required init?(coder: NSCoder) { fatalError("init(coder:) is unavailable") }

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            install()
            Task { @MainActor [weak self] in
                if let self, viewIfLoaded?.window != nil { install() }
            }
        }

        private func install() {
            if let navigationController { gate.install(in: navigationController) }
        }
    }
}
