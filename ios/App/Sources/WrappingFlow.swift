import SwiftUI

/// Measurement and placement use the same width and local coordinates.
/// Shrinking to the widest row can rewrap children after reporting their height.
struct WrappingFlow: Layout {
    var spacing: CGFloat
    var trailing = false

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        plan(width: proposal.width, subviews: subviews).size
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let layout = plan(width: bounds.width, subviews: subviews)
        for (view, frame) in zip(subviews, layout.frames) {
            view.place(at: CGPoint(x: bounds.minX + frame.minX, y: bounds.minY + frame.minY),
                       anchor: .topLeading, proposal: ProposedViewSize(frame.size))
        }
    }

    private func plan(width: CGFloat?, subviews: Subviews) -> WrappingFlowPlan {
        let width = width.flatMap { $0.isFinite ? max(0, $0) : nil }
        let sizes = subviews.map { $0.sizeThatFits(ProposedViewSize(width: width, height: nil)) }
        return WrappingFlowPlan(sizes: sizes, width: width, spacing: spacing, trailing: trailing)
    }
}

struct WrappingFlowPlan {
    let size: CGSize
    let frames: [CGRect]

    init(sizes: [CGSize], width: CGFloat?, spacing: CGFloat, trailing: Bool = false) {
        let limit = width ?? .infinity
        var x: CGFloat = 0, y: CGFloat = 0, lineHeight: CGFloat = 0, widest: CGFloat = 0
        var frames: [CGRect] = []
        for size in sizes {
            let size = CGSize(width: min(size.width, limit), height: size.height)
            if x > 0, x + size.width > limit {
                y += lineHeight + spacing
                x = 0
                lineHeight = 0
            }
            frames.append(CGRect(origin: CGPoint(x: x, y: y), size: size))
            widest = max(widest, x + size.width)
            x += size.width + spacing
            lineHeight = max(lineHeight, size.height)
        }
        let layoutWidth = width ?? widest
        if trailing {
            var rowY: CGFloat?
            var offset: CGFloat = 0
            for index in frames.indices.reversed() {
                let frame = frames[index]
                if rowY != frame.minY {
                    rowY = frame.minY
                    offset = layoutWidth - frame.maxX
                }
                frames[index].origin.x += offset
            }
        }
        self.frames = frames
        self.size = CGSize(width: layoutWidth, height: y + lineHeight)
    }
}
