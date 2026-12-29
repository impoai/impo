#if os(iOS)
import AVFoundation
import UIKit

@MainActor final class FaceControl {
    private static weak var owner: FaceControl?
    private let key: Int
    private let action: String
    private weak var surface: UIView?
    private let reply: GameWebEngine.Reply
    private let send: @MainActor ([String: Any]) -> Void
    private let dismiss: @MainActor () -> Void
    private var loading: Task<Void, Never>?
    private var monitor: Task<Void, Never>?
    private var capture: GNMCapture?
    private var preview: FacePreview?
    private var insets = GameWebEngine.Insets()
    private var validSample: ContinuousClock.Instant?
    private var nextHit = ContinuousClock.now
    private var asking = true
    private var live = false
    private var ended = false
    private var last = ContinuousClock.now
    private var orientation = 0
    private var active: Bool {
        guard !ended, let surface, !surface.isHidden, surface.alpha > 0,
              let window = surface.window, window.isKeyWindow,
              surface.convert(surface.bounds, to: window).intersects(window.bounds),
              window.windowScene?.activationState == .foregroundActive,
              UIApplication.shared.applicationState == .active else { return false }
        return true
    }

    init?(key: Int, action: String, surface: UIView, reply: @escaping GameWebEngine.Reply,
          send: @escaping @MainActor ([String: Any]) -> Void, dismiss: @escaping @MainActor () -> Void) {
        guard Self.owner == nil else { return nil }
        self.key = key
        self.action = action
        self.surface = surface
        self.reply = reply
        self.send = send
        self.dismiss = dismiss
        Self.owner = self
    }

    func layout(_ insets: GameWebEngine.Insets) {
        self.insets = insets
        preview?.place(insets)
    }

    func hit(_ requested: Int) {
        guard active, live, requested == key, let validSample else { return }
        let now = ContinuousClock.now
        guard now >= nextHit, validSample.duration(to: now) <= .milliseconds(500) else { return }
        nextHit = now.advanced(by: .milliseconds(240))
        preview?.hit()
    }

    private func waiting(_ label: String?) {
        guard let surface else { return }
        let preview = FacePreview(frame: .zero)
        preview.accessibilityLabel = label
        surface.isAccessibilityElement = false
        surface.addSubview(preview)
        self.preview = preview
        preview.place(insets)
    }

    func ask(_ permission: @MainActor (String, @escaping @MainActor (Bool) -> Void) -> Void, label: String?) {
        guard active else { return stop() }
        let status = AVCaptureDevice.authorizationStatus(for: .video)
        guard status == .authorized || status == .notDetermined else { return stop(reason: "denied") }
        permission(action) { [weak self] agreed in
            guard let self, !self.ended, self.asking else { return }
            self.asking = false
            guard agreed else { return self.stop(reason: "denied") }
            self.loading = Task { @MainActor [weak self] in
                guard await AVCaptureDevice.requestAccess(for: .video) else {
                    self?.stop(reason: "denied")
                    return
                }
                do {
                    for _ in 0..<40 where self?.active != true {
                        try await Task.sleep(for: .milliseconds(50))
                    }
                    guard self?.active == true else { self?.stop(); return }
                    self?.waiting(label)
                    let material = try await GNMMaterial.prepare()
                    try Task.checkCancellation()
                    self?.run(material)
                } catch { self?.stop() }
            }
        }
    }

    private func run(_ material: GNMMaterial) {
        guard active, let scene = surface?.window?.windowScene else { return stop() }
        orientation = scene.interfaceOrientation.rawValue
        let input = GNMCapture { [weak self] event in
            Task { @MainActor [weak self] in self?.receive(event) }
        }
        capture = input
        preview?.attach(input.session)
        last = .now
        input.start(material, action: action, orientation: orientation)
        monitor = Task { @MainActor [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(200))
                guard !Task.isCancelled, let self, !self.ended else { return }
                guard self.active, AVCaptureDevice.authorizationStatus(for: .video) == .authorized, let scene = self.surface?.window?.windowScene,
                      self.last.duration(to: .now) < .seconds(self.live ? 2 : 10) else { return self.stop() }
                let direction = scene.interfaceOrientation
                if direction != .unknown && direction.rawValue != self.orientation {
                    self.orientation = direction.rawValue
                    input.orient(self.orientation)
                    self.preview?.orient(self.orientation)
                }
            }
        }
    }

    private func receive(_ event: GNMCapture.Event) {
        guard active else { return stop() }
        last = .now
        switch event {
        case .ready:
            preview?.orient(orientation)
            live = true
            reply(true, nil)
        case .motion(let value):
            validSample = value == nil ? nil : .now
            preview?.track(value != nil)
            if live { send(["t":"motion", "key":key, "value":value.map { $0 as Any } ?? NSNull()]) }
        case .stopped:
            stop()
        }
    }

    func deactivate() {
        if preview != nil || capture != nil { stop() }
    }

    func stop(_ requested: Int? = nil, reason: String = "unavailable") {
        guard !ended, requested == nil || requested == key else { return }
        ended = true
        if Self.owner === self { Self.owner = nil }
        monitor?.cancel()
        loading?.cancel()
        validSample = nil
        if preview != nil { surface?.isAccessibilityElement = true }
        preview?.removeFromSuperview()
        preview = nil
        capture?.stop()
        capture = nil
        if asking { dismiss() }
        if live { send(["t":"motionStop", "key":key]) }
        else { reply(nil,reason) }
    }

    deinit {
        if let preview { Task { @MainActor in preview.removeFromSuperview() } }
        capture?.stop()
        loading?.cancel()
        monitor?.cancel()
    }
}
#endif
