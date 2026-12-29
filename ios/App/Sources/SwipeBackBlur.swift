import CoreImage.CIFilterBuiltins
import SwiftUI
import UIKit

enum SwipeBackBlurRules {
    static let recognized: CGFloat = 0.5

    static func strength(travel: CGFloat, width: CGFloat) -> CGFloat {
        guard width > 0 else { return 0 }
        let moved = travel / width
        return moved < 0 ? max(0, recognized + moved / 0.06) : min(1, recognized + moved)
    }
}

struct SwipeBackBlur: UIViewRepresentable {
    let gate: GroupBackGate

    func makeUIView(context: Context) -> SwipeBackBlurView { SwipeBackBlurView(gate: gate) }

    func updateUIView(_ view: SwipeBackBlurView, context: Context) {}

    static func dismantleUIView(_ view: SwipeBackBlurView, coordinator: ()) { view.clear() }
}

@MainActor
final class SwipeBackBlurView: UIView {
    private weak var gate: GroupBackGate?
    private let near = UIImageView()
    private let far = UIImageView()
    private var strength: CGFloat = 0
    private var following = false
    private(set) var swipe = 0

    init(gate: GroupBackGate) {
        self.gate = gate
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        accessibilityElementsHidden = true
        isHidden = true
        for picture in [near, far] {
            picture.alpha = 0
            addSubview(picture)
        }
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) is unavailable") }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        guard let window else { return clear() }
        gate?.blur = self
        SwipeBackBlurRenderer.prepare(window.bounds.size)
    }

    func capture(_ page: UIView) {
        clear()
        guard !UIAccessibility.isReduceMotionEnabled, isDescendant(of: page), !page.bounds.isEmpty else { return }
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        format.preferredRange = .standard
        var drawn = false
        let picture = UIGraphicsImageRenderer(bounds: page.bounds, format: format).image { _ in
            drawn = page.drawHierarchy(in: page.bounds, afterScreenUpdates: false)
        }
        guard drawn, let source = picture.cgImage else { return }
        let area = convert(page.bounds, from: page)
        near.frame = area
        far.frame = area
        if SwipeBackBlurRenderer.ready { place(SwipeBackBlurRenderer.picture(of: source, radius: .near), in: near) }
        let needsNear = near.image == nil
        let current = swipe
        Task { [weak self] in
            if needsNear {
                let picture = await SwipeBackBlurRenderer.later(source, radius: .near)
                guard let self, swipe == current else { return }
                place(picture, in: near)
            }
            let picture = await SwipeBackBlurRenderer.later(source, radius: .far)
            guard let self, swipe == current else { return }
            place(picture, in: far)
        }
    }

    func begin() {
        following = true
        strength = SwipeBackBlurRules.recognized
        show()
    }

    func follow(travel: CGFloat, width: CGFloat) {
        guard following else { return }
        strength = SwipeBackBlurRules.strength(travel: travel, width: width)
        show()
    }

    func release() {
        let current = swipe
        Task { [weak self] in
            try? await Task.sleep(for: .seconds(1))
            self?.settle(leaving: false, swipe: current)
        }
    }

    func settle(leaving: Bool, swipe current: Int) {
        guard following, swipe == current else { return }
        strength = leaving ? 1 : 0
        UIView.animate(withDuration: 0.2, delay: 0, options: [.beginFromCurrentState, .curveEaseOut]) { self.show() }
        guard !leaving else { return }
        following = false
        Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(220))
            self?.clear(swipe: current)
        }
    }

    func clear(swipe current: Int) {
        if swipe == current { clear() }
    }

    func clear() {
        swipe += 1
        following = false
        strength = 0
        isHidden = true
        for picture in [near, far] {
            picture.layer.removeAllAnimations()
            picture.alpha = 0
            picture.image = nil
        }
    }

    private func place(_ picture: CGImage?, in view: UIImageView) {
        view.image = picture.map { UIImage(cgImage: $0) }
        if following { show() }
    }

    private func show() {
        guard near.image != nil else { return }
        isHidden = false
        near.alpha = min(1, strength / SwipeBackBlurRules.recognized)
        far.alpha = max(0, (strength - SwipeBackBlurRules.recognized) / (1 - SwipeBackBlurRules.recognized))
    }
}

private enum SwipeBackBlurRenderer {
    enum Radius: Float {
        case near = 10
        case far = 22
    }

    @MainActor private(set) static var ready = false
    @MainActor private static var preparing = false
    private static let context = CIContext(options: [.workingColorSpace: NSNull(), .cacheIntermediates: false])

    @MainActor static func prepare(_ size: CGSize) {
        guard !preparing, size.width > 0, size.height > 0 else { return }
        preparing = true
        Task {
            await warm(CGRect(origin: .zero, size: size).integral)
            ready = true
        }
    }

    @concurrent private static func warm(_ area: CGRect) async {
        guard let sample = CIFilter.checkerboardGenerator().outputImage else { return }
        _ = blurred(sample.cropped(to: area), radius: .near, colorSpace: nil)
    }

    @concurrent static func later(_ page: CGImage, radius: Radius) async -> CGImage? { picture(of: page, radius: radius) }

    static func picture(of page: CGImage, radius: Radius) -> CGImage? {
        blurred(CIImage(cgImage: page), radius: radius, colorSpace: page.colorSpace)
    }

    private static func blurred(_ source: CIImage, radius: Radius, colorSpace: CGColorSpace?) -> CGImage? {
        let area = source.extent
        let sides = CIFilter.linearGradient()
        sides.point0 = CGPoint(x: area.minX, y: area.minY)
        sides.point1 = CGPoint(x: area.maxX, y: area.minY)
        sides.color0 = CIColor(red: 1, green: 1, blue: 1)
        sides.color1 = CIColor(red: 0.3, green: 0.3, blue: 0.3)
        let blur = CIFilter.maskedVariableBlur()
        blur.inputImage = source.clampedToExtent()
        blur.mask = sides.outputImage?.cropped(to: area)
        blur.radius = radius.rawValue
        guard let output = blur.outputImage?.cropped(to: area) else { return nil }
        return context.createCGImage(output, from: area, format: .RGBA8,
                                     colorSpace: colorSpace ?? CGColorSpace(name: CGColorSpace.sRGB))
    }
}
