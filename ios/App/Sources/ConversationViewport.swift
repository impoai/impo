import SwiftUI
import UIKit

/// Retains the actual visible row across a history prepend. Lazy-stack estimates
/// alone can move the reader even when SwiftUI retains the same scroll target ID.
@MainActor final class ConversationViewport {
    private struct Row {
        weak var view: UIView?
    }
    private struct Snapshot {
        let id: String
        let contentY: CGFloat
        let viewportY: CGFloat
        let panY: CGFloat
        let dragging: Bool
        weak var scroll: UIScrollView?
    }
    private var rows: [String: Row] = [:]
    private var pending: Snapshot?
    private var restoreTask: Task<Void, Never>?

    func register(_ view: UIView, id: String) { rows[id] = Row(view: view) }

    func captureBeforePrepending() {
        restoreTask?.cancel()
        pending = nil
        rows = rows.filter { $0.value.view?.window != nil }
        let visible = rows.compactMap { id, row -> (String, UIView, UIScrollView, CGRect)? in
            guard let view = row.view else { return nil }
            var ancestor = view.superview
            while ancestor != nil && !(ancestor is UIScrollView) { ancestor = ancestor?.superview }
            guard let scroll = ancestor as? UIScrollView else { return nil }
            let rect = view.convert(view.bounds, to: scroll)
            guard rect.intersection(scroll.bounds).height > 1 else { return nil }
            return (id, view, scroll, rect)
        }.sorted { $0.3.minY < $1.3.minY }
        guard let (id, _, scroll, rect) = visible.first else { return }
        pending = Snapshot(id: id, contentY: rect.minY, viewportY: rect.minY - scroll.contentOffset.y,
            panY: scroll.panGestureRecognizer.translation(in: scroll).y, dragging: scroll.isDragging, scroll: scroll)
    }

    func restoreAfterPrepending() {
        guard let snapshot = pending else { return }
        pending = nil
        restoreTask?.cancel()
        restoreTask = Task { @MainActor [weak self] in
            // The model captures before mutation; wait for SwiftUI to commit the new row frames.
            for _ in 0..<8 {
                await Task.yield()
                guard !Task.isCancelled, let self, let scroll = snapshot.scroll,
                      let row = rows[snapshot.id]?.view, row.window != nil else { return }
                scroll.layoutIfNeeded()
                let contentY = row.convert(row.bounds, to: scroll).minY
                if abs(contentY - snapshot.contentY) > 0.5 {
                    let fingerMovement = snapshot.dragging && scroll.isDragging
                        ? scroll.panGestureRecognizer.translation(in: scroll).y - snapshot.panY : 0
                    let expectedY = snapshot.viewportY + fingerMovement
                    let correction = contentY - scroll.contentOffset.y - expectedY
                    if abs(correction) > 0.5 {
                        UIView.performWithoutAnimation {
                            scroll.setContentOffset(CGPoint(x: scroll.contentOffset.x,
                                y: scroll.contentOffset.y + correction), animated: false)
                        }
                    }
                    return
                }
                try? await Task.sleep(for: .milliseconds(16))
            }
        }
    }
}

struct ConversationRowAnchor: UIViewRepresentable {
    let id: String
    let viewport: ConversationViewport

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.isUserInteractionEnabled = false
        view.isAccessibilityElement = false
        viewport.register(view, id: id)
        return view
    }

    func updateUIView(_ uiView: UIView, context: Context) { viewport.register(uiView, id: id) }
}
