#if DEBUG
import SwiftUI
import UIKit

/// `--scroll-soak <path>`: scrolls the chat up through its whole history and back, writing the
/// app's memory footprint every half second. Measures that memory follows the screen, not the
/// conversation length. Debug builds only.
struct ScrollSoakProbe: UIViewRepresentable {
    let output: String

    func makeUIView(context: Context) -> ProbeView { ProbeView(output: output) }
    func updateUIView(_ uiView: ProbeView, context: Context) {}

    final class ProbeView: UIView {
        private let output: String
        private var link: CADisplayLink?
        private var started: CFTimeInterval = 0
        private var lastSample: CFTimeInterval = 0
        private var phase = "settle"
        private var lines: [String] = []
        private var peak: UInt64 = 0

        init(output: String) {
            self.output = output
            super.init(frame: .zero)
            isUserInteractionEnabled = false
        }
        required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            guard window != nil, link == nil else { return }
            started = CACurrentMediaTime()
            let link = CADisplayLink(target: self, selector: #selector(step))
            link.add(to: .main, forMode: .common)
            self.link = link
        }

        private var scroll: UIScrollView? {
            func find(_ view: UIView) -> UIScrollView? {
                if let scroll = view as? UIScrollView, scroll.bounds.height > 300, scroll.contentSize.height > scroll.bounds.height { return scroll }
                for child in view.subviews { if let found = find(child) { return found } }
                return nil
            }
            return window.flatMap(find)
        }

        @objc private func step() {
            let now = CACurrentMediaTime(), elapsed = now - started
            guard let scroll else { return }
            switch phase {
            case "settle" where elapsed > 5:
                phase = "up"
                scroll.delegate?.scrollViewWillBeginDragging?(scroll)
            case "up":
                // About 2,400 points a second, faster than reading, slower than a fling.
                scroll.contentOffset.y = max(-scroll.adjustedContentInset.top, scroll.contentOffset.y - 40)
                if elapsed > 95 { phase = "down" }
            case "down":
                let bottom = scroll.contentSize.height - scroll.bounds.height + scroll.adjustedContentInset.bottom
                scroll.contentOffset.y = min(bottom, scroll.contentOffset.y + 120)
                if scroll.contentOffset.y >= bottom - 1 { phase = "rest"; scroll.delegate?.scrollViewDidEndDragging?(scroll, willDecelerate: false) }
            case "rest" where elapsed > 140:
                phase = "done"
            default: break
            }
            if now - lastSample >= 0.5 || phase == "done" {
                lastSample = now
                let footprint = AppMemory.footprint()
                peak = max(peak, footprint)
                lines.append(String(format: "%.1f\t%@\t%.1f\t%.0f\t%.0f", elapsed, phase, Double(footprint) / 1_048_576,
                    scroll.contentOffset.y, scroll.contentSize.height))
                if phase == "done" {
                    lines.append(String(format: "peak\t%.1f", Double(peak) / 1_048_576))
                    link?.invalidate(); link = nil
                }
                try? lines.joined(separator: "\n").write(toFile: output, atomically: true, encoding: .utf8)
            }
        }

    }
}
#endif
