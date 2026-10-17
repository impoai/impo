import UIKit

/// Message actions precede native text selection. Both stages hold the same
/// rendered snapshot so streaming cannot move the content under a user's hand.
final class ResponseMessageMenu: NSObject, UIEditMenuInteractionDelegate, UIGestureRecognizerDelegate {
    enum Phase { case idle, messageMenu, selection }
    private(set) var phase: Phase = .idle
    private static weak var selectionOwner: ResponseMessageMenu?
    private weak var textView: ResponseMarkdownTextView?
    var source: RenderedSource?
    var actions: MarkdownMessageActions?
    private var overlay: ResponseActionsOverlay?
    private var feedbackRequests: [String: String] = [:]
    private var menuPoint = CGPoint.zero
    private lazy var editMenu = UIEditMenuInteraction(delegate: self)
    private lazy var dismissalTap: UITapGestureRecognizer = {
        let gesture = UITapGestureRecognizer(target: self, action: #selector(dismissSelectionAfterTap(_:)))
        gesture.cancelsTouchesInView = false
        gesture.delegate = self
        return gesture
    }()

    init(textView: ResponseMarkdownTextView) {
        self.textView = textView
        super.init()
        let press = UILongPressGestureRecognizer(target: self, action: #selector(showActions(_:)))
        press.delegate = self
        textView.addGestureRecognizer(press)
        textView.addInteraction(editMenu)
    }

    var isInteracting: Bool { phase != .idle }

    @objc private func showActions(_ gesture: UILongPressGestureRecognizer) {
        guard gesture.state == .began, let textView else { return }
        presentActions(at: gesture.location(in: textView))
    }

    func presentActions(at point: CGPoint) {
        guard let textView, let window = textView.window, let range = prepareMessage(at: point) else { return }
        var presenter = window.rootViewController
        while let presented = presenter?.presentedViewController { presenter = presented }
        guard let presenter, !presenter.isBeingDismissed else { return }
        let menu = ResponseActionsOverlay(textView: textView, actions: actions ?? MarkdownMessageActions(),
            sourceRect: textView.convert(textView.bounds, to: window))
        menu.view.tintColor = textView.tintColor
        menu.overrideUserInterfaceStyle = textView.traitCollection.userInterfaceStyle
        menu.onClose = { [weak self] selecting in
            self?.overlay = nil
            if !selecting { self?.finish() }
        }
        menu.onCopy = { [weak self] in self?.copyResponse() }
        menu.onSelect = { [weak self] in self?.beginSelection(in: range) }
        let frozenText = MarkdownTextView.plainText(of: textView.attributedText, in: NSRange(location: 0, length: textView.attributedText.length))
        menu.onShare = { [weak self, weak presenter] in
            guard let self, let textView = self.textView, let presenter else { return }
            let share = UIActivityViewController(activityItems: [frozenText], applicationActivities: nil)
            share.popoverPresentationController?.sourceView = textView
            share.popoverPresentationController?.sourceRect = CGRect(origin: self.menuPoint, size: CGSize(width: 1, height: 1))
            presenter.present(share, animated: true)
        }
        menu.requestID = { [weak self] rating in
            if let id = self?.feedbackRequests[rating] { return id }
            let id = UUID().uuidString; self?.feedbackRequests[rating] = id; return id
        }
        // A confirmed assessment supersedes uncertain earlier attempts of either rating.
        menu.completedRequest = { [weak self] _ in self?.feedbackRequests.removeAll() }
        beginMessageInteraction()
        overlay = menu
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        presenter.present(menu, animated: !UIAccessibility.isReduceMotionEnabled)
    }

    func prepareMessage(at point: CGPoint) -> NSRange? {
        guard let textView, textView.isSelectionEnabled, phase != .messageMenu,
              textView.attributedText.length > 0, !textView.isPointOnSelectionHandle(point) else { return nil }
        Self.selectionOwner?.finish()
        menuPoint = point
        return paragraphRange(at: point)
    }

    func beginMessageInteraction() {
        Self.selectionOwner = self
        phase = .messageMenu
        textView?.onInteractionChanged?(true)
    }

    func paragraphRange(at point: CGPoint) -> NSRange {
        guard let textView, let position = textView.closestPosition(to: point) else { return NSRange(location: 0, length: 0) }
        let text = textView.attributedText.string as NSString
        guard text.length > 0 else { return NSRange(location: 0, length: 0) }
        let index = min(text.length - 1, max(0, textView.offset(from: textView.beginningOfDocument, to: position)))
        var range = text.paragraphRange(for: NSRange(location: index, length: 0))
        while range.length > 0, CharacterSet.whitespacesAndNewlines.contains(UnicodeScalar(text.character(at: NSMaxRange(range) - 1)) ?? "\0") {
            range.length -= 1
        }
        return range
    }

    func copyResponse() {
        guard let textView else { return }
        textView.copyText(in: NSRange(location: 0, length: textView.attributedText.length))
    }

    func copyMarkdown() {
        guard let textView else { return }
        let text = textView.attributedText ?? NSAttributedString()
        textView.pasteboard.string = MarkdownExtractor.markdown(for: NSRange(location: 0, length: text.length),
            in: text, sourceMarkdown: source?.markdown, flags: source?.flags ?? .commonMark)
    }

    func beginSelection(in range: NSRange) {
        guard let textView, textView.isSelectionEnabled, textView.attributedText.length > 0 else { finish(); return }
        if Self.selectionOwner !== self { Self.selectionOwner?.finish() }
        Self.selectionOwner = self
        phase = .selection
        textView.onInteractionChanged?(true)
        guard textView.becomeFirstResponder() else { finish(); return }
        let length = textView.attributedText.length
        let start = min(max(0, range.location), length - 1)
        textView.selectedRange = NSRange(location: start, length: min(max(1, range.length), length - start))
        textView.layoutIfNeeded()
        // Observe taps in the app's content, not UIKit's menu overlay. This
        // dismisses abandoned selections without swallowing buttons or links.
        textView.window?.rootViewController?.view.addGestureRecognizer(dismissalTap)
        // Wait until the message menu has left the hierarchy and UIKit has
        // installed native selection handles before anchoring the edit menu.
        refreshSelectionMenu()
    }

    func refreshSelectionMenu() {
        DispatchQueue.main.async { [weak self] in self?.presentSelectionMenu() }
    }

    private func presentSelectionMenu() {
        guard phase == .selection, let textView, textView.isFirstResponder,
              let range = textView.selectedTextRange else { return }
        let caret = textView.caretRect(for: range.start)
        let configuration = UIEditMenuConfiguration(identifier: nil,
            sourcePoint: CGPoint(x: caret.midX, y: caret.minY))
        configuration.preferredArrowDirection = .down
        editMenu.presentEditMenu(with: configuration)
    }

    func finish() {
        guard isInteracting else { return }
        if let menu = overlay { overlay = nil; menu.dismiss(animated: false) }
        phase = .idle
        if Self.selectionOwner === self { Self.selectionOwner = nil }
        editMenu.dismissMenu()
        dismissalTap.view?.removeGestureRecognizer(dismissalTap)
        textView?.stopEdgeScrolling()
        textView?.resignFirstResponder()
        textView?.selectedTextRange = nil
        textView?.onInteractionChanged?(false)
    }

    @objc private func dismissSelectionAfterTap(_ gesture: UITapGestureRecognizer) {
        if gesture.state == .ended, phase == .selection { finish() }
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
        shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer) -> Bool { true }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        if gestureRecognizer !== dismissalTap {
            guard let textView else { return false }
            return textView.isSelectionEnabled && !textView.isPointOnSelectionHandle(touch.location(in: textView))
        }
        guard phase == .selection, let textView else { return false }
        return !textView.isPointOnSelectionHandle(touch.location(in: textView))
    }

    /// UIKit must avoid the selected lines, rather than anchor to a zero-size
    /// point that lets the menu cover the paragraph the user is selecting.
    func selectionMenuTargetRect() -> CGRect {
        guard let textView, let range = textView.selectedTextRange, let window = textView.window else { return .null }
        var visible = textView.convert(window.safeAreaLayoutGuide.layoutFrame, from: window)
        var ancestor = textView.superview
        while let view = ancestor {
            if view.clipsToBounds { visible = visible.intersection(textView.convert(view.bounds, from: view)) }
            ancestor = view.superview
        }
        let selected = textView.selectionRects(for: range).reduce(CGRect.null) { result, selection in
            let rect = selection.rect.intersection(visible)
            return rect.isEmpty || rect.isNull ? result : result.union(rect)
        }
        return selected.isNull ? textView.caretRect(for: range.start) : selected.insetBy(dx: 0, dy: -6)
    }

    func editMenuInteraction(_ interaction: UIEditMenuInteraction,
        targetRectFor configuration: UIEditMenuConfiguration) -> CGRect { selectionMenuTargetRect() }

    func editMenuInteraction(_ interaction: UIEditMenuInteraction, menuFor configuration: UIEditMenuConfiguration,
        suggestedActions: [UIMenuElement]) -> UIMenu? {
        guard phase == .selection, let textView else { return nil }
        return textView.delegate?.textView?(textView, editMenuForTextIn: textView.selectedRange,
            suggestedActions: suggestedActions)
    }
}

extension UIView {
    var enclosingResponseTextView: ResponseMarkdownTextView? {
        var ancestor: UIView? = self
        while let view = ancestor {
            if let response = view as? ResponseMarkdownTextView { return response }
            ancestor = view.superview
        }
        return nil
    }
}
