#if os(iOS)
import AVFoundation
import UIKit

/// What iOS lets the app do with the camera. A game still asks the player each time.
public enum CameraAccess: Sendable {
    case ask, on, off

    /// Nil on a device without a camera.
    public static var now: CameraAccess? {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .denied, .restricted: return .off
        case .authorized: return AVCaptureDevice.default(for: .video) == nil ? nil : .on
        default: return AVCaptureDevice.default(for: .video) == nil ? nil : .ask
        }
    }
}

/// Asks the player for the camera, with the name of the game, each time a game wants it. The game waits behind the question
/// and keeps running. The app supplies every word.
@MainActor public final class CameraPrompt {
    public struct Question: Sendable {
        let title: String, message: String, refuse: String, accept: String

        public init(title: String, message: String, refuse: String, accept: String) {
            self.title = title
            self.message = message
            self.refuse = refuse
            self.accept = accept
        }
    }

    public struct Words {
        let camera: @MainActor (_ game: String) -> Question
        let blocked: @MainActor (_ game: String) -> Question
        let motion: @MainActor (_ action: String, _ game: String) -> Question

        /// `blocked` leads to Settings. `motion` gets the action `tilt` or `jaw`.
        public init(camera: @escaping @MainActor (_ game: String) -> Question, blocked: @escaping @MainActor (_ game: String) -> Question,
                    motion: @escaping @MainActor (_ action: String, _ game: String) -> Question) {
            self.camera = camera
            self.blocked = blocked
            self.motion = motion
        }
    }

    private let words: Words
    private weak var alert: UIAlertController?

    public init(_ words: Words) { self.words = words }

    /// Answers every camera question of this engine. `isActive` tells whether the player still sees the round.
    public func connect(_ engine: GameWebEngine, game: String, isActive: @escaping @MainActor () -> Bool) {
        engine.onCamera = { [weak self, weak engine] question, answer in
            guard let self, let engine else { return answer(false) }
            self.ask(question, game: game, over: engine.view) { [weak self, weak engine] agreed in
                guard agreed, CameraAccess.now == .ask else { return answer(agreed) }
                // iOS asks only once. After a no only Settings can turn the camera on, so the way there follows at once.
                Task {
                    let allowed = await AVCaptureDevice.requestAccess(for: .video)
                    answer(allowed)
                    guard !allowed, let self, let engine, isActive() else { return }
                    self.ask(.blocked, game: game, over: engine.view) { _ in }
                }
            }
        }
        engine.onFaceMotion = { [weak self, weak engine] action, answer in
            guard let self, let engine, isActive() else { return answer(false) }
            self.present(self.words.motion(action, game), over: engine.view, answer: answer)
        }
        engine.onCameraCancelled = { [weak self] in self?.cancel() }
    }

    public func ask(_ question: GameWebEngine.CameraQuestion, game: String, over view: UIView, answer: @escaping @MainActor (Bool) -> Void) {
        switch question {
        case .ask: present(words.camera(game), over: view, answer: answer)
        case .blocked:
            present(words.blocked(game), over: view) { agreed in
                answer(false)
                if agreed, let settings = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(settings) }
            }
        }
    }

    /// The game left before the player answered.
    public func cancel() {
        alert?.dismiss(animated: false)
        alert = nil
    }

    private func present(_ question: Question, over view: UIView, answer: @escaping @MainActor (Bool) -> Void) {
        guard var top = view.window?.rootViewController else { return answer(false) }
        while let next = top.presentedViewController, !next.isBeingDismissed { top = next }
        guard !(top is UIAlertController) else { return answer(false) }
        let alert = UIAlertController(title: question.title, message: question.message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: question.refuse, style: .cancel) { _ in answer(false) })
        alert.addAction(UIAlertAction(title: question.accept, style: .default) { _ in answer(true) })
        self.alert = alert
        top.present(alert, animated: true)
    }
}
#endif
