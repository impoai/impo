#if DEBUG
import SwiftUI
import UIKit

/// Measures visible text movement against the finger, without driving SwiftUI updates.
/// Available only in the synthetic scroll regression run; never bundled in Release.
struct ConversationScrollProbe: UIViewRepresentable {
    func makeUIView(context: Context) -> ProbeView { ProbeView() }
    func updateUIView(_ uiView: ProbeView, context: Context) {}

    final class ProbeView: UIView {
        private var link: CADisplayLink?
        private var previous: [ObjectIdentifier: CGFloat] = [:]
        private var previousText: [ObjectIdentifier: String] = [:]
        private var previousPan: CGFloat = 0
        private var wasDragging = false
        private var wasIdle = false
        private var wasDecelerating = false
        private var previousStep: CGFloat = 0
        private var previousTime: CFTimeInterval = 0
        private var previousDuration: CFTimeInterval = 0
        private var hasDragged = false
        private var wasInsideBounds = false
        private var samples = 0
        private var dragJump: CGFloat = 0
        private var idleJump: CGFloat = 0
        private var coastJump: CGFloat = 0
        private var jumpPan: CGFloat = 0
        private var jumpMovement: CGFloat = 0
        private var jumpOffset: CGFloat = 0

        override init(frame: CGRect) {
            super.init(frame: frame)
            isAccessibilityElement = true
            accessibilityIdentifier = "chat.scroll.probe"
            accessibilityLabel = "Scroll continuity diagnostics"
            isUserInteractionEnabled = false
        }
        required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }
        override func didMoveToWindow() {
            super.didMoveToWindow()
            link?.invalidate(); link = nil
            if window != nil {
                link = CADisplayLink(target: self, selector: #selector(sample))
                link?.add(to: .main, forMode: .common)
            }
        }
        @objc private func sample() {
            var ancestor = superview
            while ancestor != nil && !(ancestor is UIScrollView) { ancestor = ancestor?.superview }
            guard let scroll = ancestor as? UIScrollView, let window else { return }
            let viewport = scroll.convert(scroll.bounds, to: window)
            // Keep the diagnostic from covering the conversation in accessibility hit testing.
            accessibilityFrame = window.convert(CGRect(x: viewport.maxX - 1, y: viewport.minY, width: 1, height: 1), to: nil)
            var positions: [ObjectIdentifier: CGFloat] = [:]
            var texts: [ObjectIdentifier: String] = [:]
            func collect(_ view: UIView) {
                if let text = view as? UITextView, !text.isScrollEnabled {
                    let rect = text.convert(text.bounds, to: window)
                    if rect.intersection(viewport).height > 30 {
                        positions[ObjectIdentifier(text)] = rect.minY
                        texts[ObjectIdentifier(text)] = text.text
                    }
                    return
                }
                for child in view.subviews { collect(child) }
            }
            collect(scroll)
            let dragging = scroll.isDragging && scroll.panGestureRecognizer.state == .changed
            let idle = !scroll.isTracking && !dragging && !scroll.isDecelerating
            let pan = scroll.panGestureRecognizer.translation(in: window).y
            let insideBounds = scroll.contentOffset.y > -scroll.adjustedContentInset.top + 10
                && scroll.contentOffset.y < scroll.contentSize.height - scroll.bounds.height + scroll.adjustedContentInset.bottom - 10
            let now = CACurrentMediaTime()
            let duration = now - previousTime
            if dragging { hasDragged = true }
            for (id, y) in positions {
                guard let old = previous[id], previousText[id] == texts[id] else { continue }
                // Finger translation resets on release; rubber banding at either edge also
                // intentionally moves more slowly than the finger. Neither is a layout jump.
                if dragging && wasDragging && insideBounds && wasInsideBounds {
                    let jump = abs((y - old) - (pan - previousPan))
                    if jump > dragJump {
                        dragJump = jump; jumpPan = pan - previousPan; jumpMovement = y - old; jumpOffset = scroll.contentOffset.y
                    }
                    samples += 1
                } else if hasDragged && idle && wasIdle {
                    idleJump = max(idleJump, abs(y - old))
                } else if scroll.isDecelerating && wasDecelerating && previousDuration > 0 {
                    let expected = previousStep * duration / previousDuration
                    coastJump = max(coastJump, abs((y - old) - expected))
                }
            }
            previousStep = positions.compactMap { id, y in previous[id].map { y - $0 } }.first ?? 0
            previousDuration = duration; previousTime = now; wasDecelerating = scroll.isDecelerating
            previous = positions; previousPan = pan; wasDragging = dragging; wasIdle = idle
            previousText = texts
            wasInsideBounds = insideBounds
            let values: [String: Any] = ["dragJump": dragJump, "idleJump": idleJump, "coastJump": coastJump, "samples": samples,
                "jumpPan": jumpPan, "jumpMovement": jumpMovement, "jumpOffset": jumpOffset,
                "offset": scroll.contentOffset.y, "height": scroll.contentSize.height]
            if let data = try? JSONSerialization.data(withJSONObject: values) {
                accessibilityValue = String(decoding: data, as: UTF8.self)
            }
        }
    }
}
#endif
