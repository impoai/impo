#if os(iOS)
import CoreMotion
import UIKit

@MainActor final class TiltControl {
    private var task: Task<Void, Never>?
    private var sensors: CMMotionManager?
    private var active: Int?
    private var orientation: UIInterfaceOrientation?
    private var base = SIMD2<Double>.zero
    private var previous = SIMD2<Double>.zero
    private var last = 0.0
    private var cooldown = 0.0

    func center(_ key: Int) {
        if key == active { orientation = nil }
    }

    func stop(_ key: Int? = nil) {
        guard key == nil || key == active else { return }
        task?.cancel()
        task = nil
        sensors?.stopDeviceMotionUpdates()
        sensors = nil
        active = nil
        orientation = nil
        base = .zero
        previous = .zero
        last = 0
        cooldown = 0
    }

    /// `keep` is asked before every sample. The first no ends the control.
    func start(_ key: Int, on view: UIView, keep: (@MainActor () -> Bool)? = nil, send: @escaping @MainActor ([String: Any]) -> Void) -> Bool {
        guard task == nil else { return false }
        let manager = CMMotionManager()
        guard manager.isGyroAvailable, manager.isDeviceMotionAvailable else { return false }
        sensors = manager
        active = key
        manager.deviceMotionUpdateInterval = 1.0 / 30
        manager.startDeviceMotionUpdates(using: .xArbitraryZVertical)
        task = Task { @MainActor [weak self, weak view] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(33))
                guard !Task.isCancelled, let self, self.active == key else { return }
                if let keep, !keep() { return self.stop(key) }
                guard let frame = self.sensors?.deviceMotion, frame.timestamp - self.last >= 0.029,
                      let window = view?.window, window.isKeyWindow, let scene = window.windowScene else { continue }
                let a = frame.gravity.x, b = -frame.gravity.y
                guard a.isFinite, b.isFinite else { continue }
                let orientation = scene.interfaceOrientation
                let point: SIMD2<Double>
                switch orientation {
                case .landscapeRight: point = .init(-b, a)
                case .landscapeLeft: point = .init(b, -a)
                case .portraitUpsideDown: point = .init(-a, -b)
                default: point = .init(a, b)
                }
                if self.orientation != orientation {
                    self.orientation = orientation
                    self.base = point
                    self.last = 0
                }
                let delta = point - self.previous
                let dt = frame.timestamp - self.last
                let shake = frame.timestamp >= self.cooldown && (0.025...0.12).contains(dt)
                    && delta.x * delta.x + delta.y * delta.y > 6.25 * dt * dt
                if shake { self.cooldown = frame.timestamp + 0.52 }
                self.previous = point
                self.last = frame.timestamp
                let value = point - self.base
                func axis(_ n: Double) -> Double { (max(-1, min(1, n / 0.4)) * 32).rounded() / 32 }
                send(["t": "tilt", "key": key, "x": axis(value.x), "y": axis(value.y), "shake": shake])
            }
        }
        return true
    }
}
#endif
