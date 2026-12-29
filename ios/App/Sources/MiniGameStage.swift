#if os(iOS) && !targetEnvironment(macCatalyst)
import SwiftUI
import InstantClient
import MiniGameCatalog
import MiniGameWeb

struct MiniGameStage: UIViewControllerRepresentable {
    let playable: PlayableGame
    let language: String
    var game: MiniGame { playable.game }
    let client: InstantClient
    let account: String
    let close: () -> Void
    let finish: (Int) -> Void
    let revoke: () -> Void
    let fail: (String, Bool) -> Void
    let shareRoom: Bool
    let source: String?
    var showsFrameRate = false

    func makeUIViewController(context: Context) -> Stage { Stage(configuration: self) }

    func updateUIViewController(_ controller: Stage, context: Context) { controller.showsFrameRate = showsFrameRate }

    static func dismantleUIViewController(_ controller: Stage, coordinator: ()) { controller.stop() }

    @MainActor final class Stage: UIViewController, GameHostDelegate {
        private let configuration: MiniGameStage
        private let appID: String
        private let session = UUID()
        private let device: UUID
        private let host: GameHost
        private var web: GameWebEngine?
        private let camera = CameraPrompt(.impo)
        private var opened = false
        private var stopped = false
        private var requests = [UUID: Task<Void, Never>]()
        private var startedJoin = false
        private var meter: UILabel?
        private var meterTimer: Timer?
        var showsFrameRate = false { didSet { if oldValue != showsFrameRate { updateMeter() } } }

        init(configuration: MiniGameStage) {
            self.configuration = configuration
            showsFrameRate = configuration.showsFrameRate
            appID = GameStorage.scope(game: configuration.game.id, account: configuration.account,
                                      owner: configuration.game.isSystem ? configuration.client.ownerID : nil)
            let key = "impo.miniGames.installation"
            if let value = UserDefaults.standard.string(forKey: key).flatMap(UUID.init(uuidString:)) {
                device = value
            } else {
                let value = UUID()
                UserDefaults.standard.set(value.uuidString, forKey: key)
                device = value
            }
            host = GameHost(configuration.game)
            super.init(nibName: nil, bundle: nil)
            host.delegate = self
        }

        required init?(coder: NSCoder) { nil }

        override var prefersStatusBarHidden: Bool { true }
        override var prefersHomeIndicatorAutoHidden: Bool { true }

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            guard !opened, !stopped else { return }
            opened = true
            let item = configuration.game
            let label = item.label(language: configuration.language)
            let options: [String: Any] = [
                "query": ["game": item.id],
                "language": configuration.language,
                "extConfig": ["language": configuration.language, "title": label.title, "hint": label.hint,
                              "minPlayers": item.minPlayers, "maxPlayers": item.maxPlayers],
                "envVersion": "release"
            ]
            openWeb(options, title: label.title)
            updateMeter()
        }

        private func openWeb(_ options: [String: Any], title: String) {
            let item = configuration.game
            let runtime = Bundle.main.url(forResource: "runtime", withExtension: "js", subdirectory: "minigames")
                .flatMap { try? Data(contentsOf: $0) }
            let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.1"
            let engine = GameWebEngine(game: configuration.playable, runtime: runtime, options: options,
                                       storage: GameStorage(file: GameStorage.file(scope: appID)), version: version,
                                       background: item.multiplayer ? UIColor(red: 0.964, green: 0.973, blue: 0.945, alpha: 1) : .black,
                                       room: item.multiplayer, label: title)
            web = engine
            attach(engine.view)
            engine.onExit = { [weak self] in self?.configuration.close() }
            engine.onFailure = { [weak self] code, _ in self?.showFailure(code) }
            engine.facePreviewLabel = String(localized: "Move camera preview to the other side")
            camera.connect(engine, game: title) { [weak self] in self.map { !$0.stopped } ?? false }
            engine.connect(host)
        }

        private func attach(_ stage: UIView) {
            stage.frame = view.bounds
            stage.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            stage.accessibilityIdentifier = "miniGame.canvas." + configuration.game.id
            view.addSubview(stage)
        }

        var gameHostRoom: GameHost.Room? {
            guard configuration.client.ownerID != nil else { return nil }
            return { [weak self] turn, reply in self?.request(turn, reply: reply) }
        }

        func gameHostAI(game: String, sha256: String, input: String) async throws -> Data {
            let response = try await configuration.client.miniGameAI(game: game, sha256: sha256, input: input, sdkVersion: MiniGameRuntime.impo.sdkVersion)
            return try JSONEncoder().encode(response)
        }

        func gameHostModel(game: String, sha256: String, request: Data) async throws -> Data {
            try JSONEncoder().encode(try await configuration.client.miniGameModel(game: game, sha256: sha256, request: request))
        }

        func gameHostAgentSession(game: String) async throws -> Data {
            let response = try await configuration.client.miniGameAgent(game: game, source: configuration.source, sdkVersion: MiniGameRuntime.impo.sdkVersion)
            return try JSONEncoder().encode(response)
        }

        func gameHostFinished(score: Int) {
            web?.pause()
            configuration.finish(score)
        }

        private func request(_ turn: GameTurn, reply: @escaping GameHost.Reply) {
            guard requests.count < 4 else {
                reply(["status": "retry"])
                return
            }
            if turn.action == "join" { startedJoin = true }
            let key = UUID()
            let client = configuration.client
            let name = configuration.game.id
            let share = configuration.shareRoom
            let source = configuration.source
            requests[key] = Task { @MainActor [weak self, session, device] in
                defer { self?.requests[key] = nil }
                do {
                    let response = try await client.miniGameRoom(game: name, device: device, session: session,
                                                                  action: turn.action, revision: turn.revision, cursor: turn.cursor,
                                                                  data: turn.data, share: share, source: source)
                    guard let self, !self.stopped, !Task.isCancelled else { return }
                    let value = try JSONSerialization.jsonObject(with: JSONEncoder().encode(response))
                    reply(value)
                } catch let error as InstantAPIError where [401, 403, 404, 409, 410].contains(error.statusCode) {
                    guard let self, !self.stopped, !Task.isCancelled else { return }
                    self.stop()
                    if source != nil || error.statusCode == 409 {
                        self.configuration.fail(error.message, error.statusCode == 410)
                    } else {
                        self.configuration.revoke()
                    }
                } catch {
                    if !Task.isCancelled { reply(["status": "retry"]) }
                }
            }
        }

        private func showFailure(_ code: String) {
            Task { @MainActor [weak self] in
                guard let self, !self.stopped else { return }
                self.stop()
                self.configuration.fail(code, false)
            }
        }

        private func updateMeter() {
            meterTimer?.invalidate()
            meterTimer = nil
            guard showsFrameRate, opened, !stopped else {
                meter?.removeFromSuperview()
                meter = nil
                return
            }
            if meter == nil {
                let label = UILabel()
                label.font = .monospacedDigitSystemFont(ofSize: 10, weight: .medium)
                label.textColor = .white
                label.backgroundColor = UIColor.black.withAlphaComponent(0.55)
                label.layer.cornerRadius = 8
                label.layer.masksToBounds = true
                label.isAccessibilityElement = false
                label.isUserInteractionEnabled = false
                label.translatesAutoresizingMaskIntoConstraints = false
                view.addSubview(label)
                NSLayoutConstraint.activate([
                    label.leadingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.leadingAnchor, constant: 4),
                    label.centerYAnchor.constraint(equalTo: view.centerYAnchor, constant: 58)
                ])
                meter = label
            }
            let timer = Timer(timeInterval: 1, repeats: true) { [weak self] _ in
                MainActor.assumeIsolated { self?.sample() }
            }
            RunLoop.main.add(timer, forMode: .common)
            meterTimer = timer
        }

        private func sample() {
            guard let meter, !stopped else { return }
            view.bringSubviewToFront(meter)
            web?.metrics { [weak self] values in
                guard let rate = values?["fps"] as? Int else { return }
                self?.meter?.text = " WKWebView \(rate) fps "
            }
        }

        func stop() {
            guard !stopped else { return }
            stopped = true
            host.stop()
            meterTimer?.invalidate()
            meterTimer = nil
            requests.values.forEach { $0.cancel() }
            requests.removeAll()
            camera.cancel()
            web?.stop()
            web?.view.removeFromSuperview()
            web = nil
            if startedJoin {
                let client = configuration.client
                let name = configuration.game.id
                let share = configuration.shareRoom
                let source = configuration.source
                Task { [device, session] in
                    _ = try? await client.miniGameRoom(game: name, device: device, session: session,
                                                      action: "leave", revision: 0, cursor: 0, data: [], share: share, source: source)
                }
            }
        }
    }
}
#endif
