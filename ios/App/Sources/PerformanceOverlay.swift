import SwiftUI
import UIKit

/// Debug mode's live readout: frames per second, the app's memory footprint and its peak, what iOS
/// still allows the app before it is stopped, and the device's memory. It sits in its own window
/// above sheets and full-screen covers and never takes a touch.
struct PerformanceOverlay: UIViewRepresentable {
    let active: Bool

    func makeUIView(context: Context) -> Anchor { Anchor() }
    func updateUIView(_ anchor: Anchor, context: Context) { anchor.active = active }

    final class Anchor: UIView {
        var active = false { didSet { update() } }
        private var overlay: PerformanceWindow?
        override func didMoveToWindow() { super.didMoveToWindow(); update() }
        private func update() {
            if active, let scene = window?.windowScene {
                if overlay?.windowScene !== scene { overlay?.isHidden = true; overlay = PerformanceWindow(windowScene: scene) }
                overlay?.isHidden = false
            } else {
                overlay?.isHidden = true; overlay = nil
            }
        }
    }
}

private final class PassthroughWindow: UIWindow {
    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? { nil }
}

@MainActor private final class PerformanceWindow {
    private let window: PassthroughWindow
    private let label = UILabel()
    private var link: CADisplayLink?
    private var frames = 0
    private var since: CFTimeInterval = 0
    private var peak: UInt64 = 0

    weak var windowScene: UIWindowScene? { window.windowScene }
    var isHidden: Bool {
        get { window.isHidden }
        set {
            window.isHidden = newValue
            if newValue { link?.invalidate(); link = nil } else if link == nil { start() }
        }
    }

    init(windowScene: UIWindowScene) {
        window = PassthroughWindow(windowScene: windowScene)
        window.windowLevel = .statusBar + 1
        window.backgroundColor = .clear
        let controller = UIViewController()
        controller.view.backgroundColor = .clear
        window.rootViewController = controller
        label.numberOfLines = 0
        label.font = .monospacedDigitSystemFont(ofSize: 10, weight: .medium)
        label.textColor = .white
        label.backgroundColor = UIColor.black.withAlphaComponent(0.55)
        label.layer.cornerRadius = 8
        label.layer.masksToBounds = true
        label.isAccessibilityElement = false
        label.translatesAutoresizingMaskIntoConstraints = false
        controller.view.addSubview(label)
        NSLayoutConstraint.activate([
            // The left edge, halfway down, covers the least: no buttons, only the start of a few lines.
            label.leadingAnchor.constraint(equalTo: controller.view.safeAreaLayoutGuide.leadingAnchor, constant: 4),
            label.centerYAnchor.constraint(equalTo: controller.view.centerYAnchor),
        ])
    }

    private func start() {
        since = CACurrentMediaTime(); frames = 0
        let link = CADisplayLink(target: self, selector: #selector(tick))
        // Asks for ProMotion's full rate, so the readout shows what the screen can do.
        link.preferredFrameRateRange = CAFrameRateRange(minimum: 30, maximum: 120, preferred: 120)
        link.add(to: .main, forMode: .common)
        self.link = link
    }

    @objc private func tick(_ link: CADisplayLink) {
        frames += 1
        let elapsed = link.timestamp - since
        guard elapsed >= 0.5 else { return }
        let fps = Double(frames) / elapsed
        frames = 0; since = link.timestamp
        let footprint = AppMemory.footprint()
        peak = max(peak, footprint)
        let available = AppMemory.available()
        let lines = [
            String(format: "%.0f fps", fps),
            "mem \(AppMemory.text(footprint))",
            "peak \(AppMemory.text(peak))",
            "left \(available > 0 ? AppMemory.text(available) : "–")",
            "device \(AppMemory.text(ProcessInfo.processInfo.physicalMemory))",
        ]
        label.text = lines.map { " \($0) " }.joined(separator: "\n")
    }
}

enum AppMemory {
    /// What iOS counts against the app's limit (Xcode's memory gauge shows the same number).
    static func footprint() -> UInt64 {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
        let result = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) { task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count) }
        }
        return result == KERN_SUCCESS ? info.phys_footprint : 0
    }

    /// How much more the app may use before iOS stops it; 0 on the Simulator, which has no limit.
    static func available() -> UInt64 { UInt64(os_proc_available_memory()) }

    static func text(_ bytes: UInt64) -> String {
        let megabytes = Double(bytes) / 1_048_576
        return megabytes >= 1024 ? String(format: "%.2f GB", megabytes / 1024) : String(format: "%.0f MB", megabytes)
    }
}
