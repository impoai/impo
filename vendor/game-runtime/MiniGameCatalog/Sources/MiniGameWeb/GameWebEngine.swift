#if os(iOS) || os(visionOS)
import AudioToolbox
import AVFoundation
import MiniGameCatalog
import UIKit
import WebKit

@MainActor public final class GameWebEngine: NSObject {
    public struct Insets: Equatable, Sendable {
        public var top = 0.0, left = 0.0, right = 0.0, bottom = 0.0
        public init(top: Double = 0, left: Double = 0, right: Double = 0, bottom: Double = 0) {
            self.top = top; self.left = left; self.right = right; self.bottom = bottom
        }
        var json: [String: Double] { ["top": top, "left": left, "right": right, "bottom": bottom] }
    }

    public typealias Reply = @MainActor (_ value: Any?, _ error: String?) -> Void
    /// `blocked`: the player turned the camera off for this app in Settings, so a yes cannot help here.
    public enum CameraQuestion: Sendable { case ask, blocked }

    /// Asks the player, with the name of the game, each time a game wants the camera. No game has a camera without it.
    public var onCamera: (@MainActor (_ question: CameraQuestion, _ answer: @escaping @MainActor (Bool) -> Void) -> Void)?
    /// Localized button label for moving the live camera preview.
    public var facePreviewLabel: String?
    public var onFaceMotion: (@MainActor (String, @escaping @MainActor (Bool) -> Void) -> Void)?
    /// The game left before the player answered.
    public var onCameraCancelled: (@MainActor () -> Void)?
    /// This page has had the camera, so no picture of it may be kept.
    public private(set) var usedCamera = false
    public var onService: (@MainActor (_ name: String, _ parameters: [String: Any], _ reply: @escaping Reply) -> Void)?
    public var onExit: (@MainActor () -> Void)?
    public var onStarted: (@MainActor () -> Void)?
    public var onFailure: (@MainActor (_ code: String, _ detail: String) -> Void)?
    public var view: UIView { surface }
    public private(set) var isRunning = false
    public private(set) var isStopped = false

    private let surface: Surface
    private let files: [String: Data]
    #if os(iOS)
    private var face: FaceControl?
    private var faceAction: String? {
        guard MiniGameRuntime.current.supportsFace, let verifiedGame, !verifiedGame.camera,
              verifiedGame.game.isSystem, !verifiedGame.game.multiplayer, !verifiedGame.game.agent,
              !verifiedGame.game.phoneTilt, verifiedGame.game.runtime == .sdk20,
              [12,14].contains(verifiedGame.game.minRuntime) else { return nil }
        return verifiedGame.game.faceMotion
    }
    private let tilt = TiltControl()
    private var offersTilt: Bool {
        guard MiniGameRuntime.current.supportsTilt, let verifiedGame else { return false }
        if verifiedGame.godotTilt { return true }
        return verifiedGame.game.isSystem && verifiedGame.game.phoneTilt && verifiedGame.game.minRuntime == MiniGameRuntime.tilt.rawValue &&
            verifiedGame.game.runtime == .sdk20 && !verifiedGame.camera && !verifiedGame.game.agent && !verifiedGame.game.multiplayer
    }
    /// The player sees this page now, in the active window of the active app.
    private var isInFront: Bool {
        guard web?.isHidden == false, let window = surface.window, window.isKeyWindow, !surface.isHidden, surface.alpha > 0,
              window.windowScene?.activationState == .foregroundActive, UIApplication.shared.applicationState == .active else { return false }
        return surface.convert(surface.bounds, to: window).intersects(window.bounds)
    }
    /// The tilt of a Godot toy ends as soon as its page is not in front. The page then needs a new tap.
    private func keepsGodotTilt(_ key: Int) -> Bool {
        if isInFront, !ended { return true }
        send(["t": "tiltStop", "key": key])
        return false
    }
    #else
    private var faceAction: String? { nil }
    #endif
    private var verifiedGame: PlayableGame?
    private let runtime: Data?
    private let options: [String: Any]
    private let storage: GameStorage
    private let version: String
    private let usesWindowSafeArea: Bool
    private let origin = GamePage.randomOrigin()
    private let inbox = Inbox()
    private var web: WKWebView?
    private var page: GamePage?
    private var insets = Insets()
    private var launched = Insets()
    private var loading = false
    private var navigated = false
    private var connected = false
    private var paused = false
    private var backgroundPaused = false
    private var inBackground = false
    private var failed = false
    private var speech: GameSpeech?
    private static var pulses: [ContinuousClock.Instant] = []
    private static var nextPulse = ContinuousClock.now
    private var ended = false
    private var watchdog: Timer?
    private var answered = Date()
    // Compiling the engine and its first shaders can keep a slow device busy.
    private var startLimit: TimeInterval { page?.usesEngine == true ? 30 : 0 }
    private var probing = false
    private var measuring = false
    private var observers = [NSObjectProtocol]()
    private enum Camera { case off, asking(Int, Reply), granted(Int, until: Date), on(Int) }
    private var camera = Camera.off
    private var capture: NSKeyValueObservation?

    public init(files: [String: Data], runtime: Data?, options: [String: Any], storage: GameStorage, version: String,
                background: UIColor = .black, room: Bool = false, label: String? = nil) {
        self.files = files
        self.runtime = runtime
        self.options = options
        self.storage = storage
        self.version = version
        usesWindowSafeArea = !room
        surface = Surface(frame: .zero)
        super.init()
        surface.backgroundColor = background
        surface.isAccessibilityElement = true
        surface.accessibilityTraits = .allowsDirectInteraction
        surface.accessibilityLabel = label
        surface.changed = { [weak self] in self?.surfaceChanged() }
        inbox.engine = self
    }

    public convenience init(game: PlayableGame, runtime: Data?, options: [String: Any], storage: GameStorage, version: String,
                            background: UIColor = .black, room: Bool = false, label: String? = nil) {
        self.init(files: game.files, runtime: runtime, options: options, storage: storage, version: version,
                  background: background, room: room, label: label)
        verifiedGame = game
    }

    public func pause() { pause(background: false) }
    public func resume() { resume(background: false) }

    private func stopMotion() {
        #if os(iOS)
        tilt.stop()
        face?.stop()
        #endif
    }

    public func stop() {
        guard !isStopped else { return }
        isStopped = true
        speech?.stop()
        speech = nil
        endCamera()
        stopMotion()
        capture = nil
        isRunning = false
        watchdog?.invalidate()
        watchdog = nil
        observers.forEach(NotificationCenter.default.removeObserver)
        observers.removeAll()
        surface.changed = nil
        onService = nil
        onCamera = nil
        onFaceMotion = nil
        onCameraCancelled = nil
        onExit = nil
        onStarted = nil
        onFailure = nil
        guard let web else { return }
        self.web = nil
        web.stopLoading()
        web.navigationDelegate = nil
        web.uiDelegate = nil
        web.configuration.userContentController.removeAllScriptMessageHandlers()
        web.configuration.userContentController.removeAllContentRuleLists()
        web.removeFromSuperview()
    }

    public func connect(_ host: GameHost) {
        onService = { [weak host] name, parameters, reply in
            guard let host, host.serve(name, parameters, reply: { reply($0, nil) }) else {
                reply(nil, Self.unavailable)
                return
            }
        }
    }

    public func metrics(_ done: @escaping @MainActor ([String: Any]?) -> Void) {
        guard let web, isRunning, !isStopped, !measuring else { return done(nil) }
        measuring = true
        web.evaluateJavaScript("typeof __igMetrics === 'function' ? __igMetrics() : null") { [weak self] value, _ in
            MainActor.assumeIsolated {
                self?.measuring = false
                done(value as? [String: Any])
            }
        }
    }

    private func surfaceChanged() {
        guard !isStopped else { return }
        let next = currentInsets()
        #if os(iOS)
        if surface.window == nil { face?.stop() }
        face?.layout(next)
        #endif
        if !loading {
            guard surface.window != nil, surface.bounds.width > 0, surface.bounds.height > 0 else { return }
            insets = next
            begin()
        } else if next != insets {
            insets = next
            send(["t": "insets", "insets": next.json])
        }
    }

    private func currentInsets() -> Insets {
        var area = surface.safeAreaInsets
        if usesWindowSafeArea, let safe = surface.window?.safeAreaInsets {
            area = UIEdgeInsets(top: max(area.top, safe.top), left: max(area.left, safe.left),
                                bottom: max(area.bottom, safe.bottom), right: max(area.right, safe.right))
        }
        return Insets(top: area.top, left: area.left, right: area.right, bottom: area.bottom)
    }

    private func begin() {
        loading = true
        launched = insets
        answered = Date()
        guard let runtime, let bridge = Self.bridge else { return fail("MG-R7", "runtime resource missing") }
        var launch: [String: Any] = [
            "options": options,
            "language": options["language"] as? String ?? "en",
            "version": version,
            "nativeSpeech": true,
            "insets": insets.json,
            "storage": storage.snapshot(),
            "device": ["platform": "ios", "brand": "Apple", "model": "iOS", "system": "iOS"]
        ]
        if let game = verifiedGame {
            var verifiedOptions = options
            var config = options["extConfig"] as? [String: Any] ?? [:]
            config["sdkVersion"] = game.game.runtime.sdkVersion
            verifiedOptions["extConfig"] = config
            launch["options"] = verifiedOptions
            launch["packRuntime"] = game.game.runtime.rawValue
            if game.game.runtime.rawValue >= 4 {
                launch["packAssets"] = game.assets.mapValues { asset in ["bytes": asset.bytes, "type": asset.type] as [String: Any] }
                launch["packOrigin"] = origin
            }
        }
        #if os(visionOS)
        launch["device"] = ["platform": "visionos", "brand": "Apple", "model": "Apple Vision Pro", "system": "visionOS"]
        if let game = verifiedGame, game.camera || game.tracking != nil || game.game.phoneTilt || game.game.faceMotion != nil {
            return fail("MG-R7", "unsupported input")
        }
        #else
        if offersTilt { launch["tilt"] = true }
        #endif
        let offline = faceAction != nil
        if let action = faceAction, onFaceMotion != nil {
            launch["faceMotion"] = action
            launch["faceMotionHit"] = true
        }
        let camera = verifiedGame?.camera == true
        #if os(iOS)
        // No hardware or no question from the app: the game reads that from wx.canIUse and never asks.
        if camera, onCamera != nil, AVCaptureDevice.default(for: .video) != nil { launch["camera"] = "page" }
        #endif
        let tracking = verifiedGame?.tracking
        if let tracking { launch["tracking"] = tracking }
        guard JSONSerialization.isValidJSONObject(launch), let encoded = try? JSONSerialization.data(withJSONObject: launch) else {
            return fail("MG-R7", "launch options are not JSON")
        }
        var engine: (@Sendable (String) -> Data?)?
        if verifiedGame?.game.runtime == .godot {
            guard let folder = Self.godot else { return fail("MG-R7", "Godot resource missing") }
            engine = { try? Data(contentsOf: folder.appendingPathComponent($0), options: .mappedIfSafe) }
        } else if tracking != nil {
            guard let folder = MiniGameRuntime.resources("tracking") else { return fail("MG-R7", "Tracking resource missing") }
            engine = { try? Data(contentsOf: folder.appendingPathComponent($0), options: .mappedIfSafe) }
        }
        let page = GamePage(origin: origin, files: files, runtime: runtime, bridge: bridge, launch: String(decoding: encoded, as: UTF8.self), assetAccess: verifiedGame.map { $0.game.runtime.rawValue >= 4 } ?? false, camera: camera, offline: offline, engineKind: tracking == nil ? .godot : .tracking, engine: engine)
        self.page = page
        Task { [weak self] in
            let rules = await ((camera || offline) ? Self.cameraRules : Self.rules).value
            guard let self, !self.isStopped else { return }
            guard let rules else { return self.fail("MG-R7", "content rules unavailable") }
            self.load(page, rules: rules)
        }
    }

    private func load(_ page: GamePage, rules: WKContentRuleList) {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.setURLSchemeHandler(inbox, forURLScheme: GamePage.scheme)
        configuration.userContentController.add(inbox, name: Self.port)
        configuration.userContentController.add(rules)
        configuration.mediaTypesRequiringUserActionForPlayback = []
        configuration.allowsInlineMediaPlayback = true
        configuration.allowsAirPlayForMediaPlayback = false
        configuration.allowsPictureInPictureMediaPlayback = false
        configuration.dataDetectorTypes = []
        configuration.ignoresViewportScaleLimits = false
        configuration.limitsNavigationsToAppBoundDomains = false
        configuration.preferences.javaScriptCanOpenWindowsAutomatically = false
        configuration.preferences.isFraudulentWebsiteWarningEnabled = false
        configuration.preferences.isTextInteractionEnabled = false
        configuration.preferences.isElementFullscreenEnabled = false
        configuration.defaultWebpagePreferences.allowsContentJavaScript = true
        configuration.defaultWebpagePreferences.preferredContentMode = .mobile
        let web = WKWebView(frame: surface.bounds, configuration: configuration)
        web.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        web.isOpaque = false
        web.backgroundColor = .clear
        web.underPageBackgroundColor = .clear
        web.scrollView.backgroundColor = .clear
        web.scrollView.isScrollEnabled = false
        web.scrollView.bounces = false
        web.scrollView.contentInsetAdjustmentBehavior = .never
        web.scrollView.pinchGestureRecognizer?.isEnabled = false
        web.scrollView.delaysContentTouches = false
        web.scrollView.showsVerticalScrollIndicator = false
        web.scrollView.showsHorizontalScrollIndicator = false
        web.allowsLinkPreview = false
        web.allowsBackForwardNavigationGestures = false
        web.isAccessibilityElement = false
        #if DEBUG
        if #available(iOS 16.4, *) { web.isInspectable = true }
        #endif
        web.navigationDelegate = inbox
        web.uiDelegate = inbox
        self.web = web
        surface.addSubview(web)
        if page.camera {
            capture = web.observe(\.cameraCaptureState) { [weak self] _, _ in
                MainActor.assumeIsolated { self?.captureChanged() }
            }
        }
        let center = NotificationCenter.default
        observers = [
            center.addObserver(forName: UIApplication.willResignActiveNotification, object: nil, queue: .main) { [weak self] _ in
                #if os(iOS)
                MainActor.assumeIsolated { self?.face?.deactivate() }
                #endif
            },
            center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.pause(background: true) }
            },
            center.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.resume(background: true) }
            },
            center.addObserver(forName: UIApplication.didReceiveMemoryWarningNotification, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.send(["t": "memory"]) }
            }
        ]
        let timer = Timer(timeInterval: Self.probeInterval, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.probe() }
        }
        RunLoop.main.add(timer, forMode: .common)
        watchdog = timer
        web.load(URLRequest(url: page.entry, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData))
    }

    private func pause(background: Bool) {
        guard !isStopped else { return }
        if background {
            backgroundPaused = !paused
            inBackground = true
            // The system photographs the app for the app switcher.
            if usedCamera { web?.isHidden = true }
        }
        guard !paused else { return }
        paused = true
        speech?.stop()
        send(["t": "pause"])
        endCamera()
        stopMotion()
    }

    private func resume(background: Bool) {
        guard !isStopped else { return }
        if background {
            inBackground = false
            answered = Date()
            web?.isHidden = false
            guard backgroundPaused else { return }
            backgroundPaused = false
        }
        guard paused else { return }
        paused = false
        send(["t": "resume"])
    }

    private func probe() {
        guard let web, !isStopped, !failed, !inBackground, surface.window != nil,
              UIApplication.shared.applicationState == .active else {
            answered = Date()
            return
        }
        if Date().timeIntervalSince(answered) > (isRunning ? Self.silenceLimit : max(Self.silenceLimit, startLimit)) {
            return fail("MG-R9", "game stopped responding")
        }
        guard !probing else { return }
        probing = true
        web.evaluateJavaScript("0") { [weak self] _, _ in
            MainActor.assumeIsolated {
                self?.probing = false
                self?.answered = Date()
            }
        }
    }

    private func send(_ message: [String: Any]) {
        guard let web, connected, !isStopped, let data = try? JSONSerialization.data(withJSONObject: message),
              let text = try? JSONSerialization.data(withJSONObject: String(decoding: data, as: UTF8.self), options: .fragmentsAllowed)
        else { return }
        web.evaluateJavaScript("window.__igHost(" + String(decoding: text, as: UTF8.self) + ")", completionHandler: nil)
    }

    private func fail(_ code: String, _ detail: String) {
        guard !failed, !isStopped else { return }
        failed = true
        speech?.stop()
        endCamera()
        stopMotion()
        Task { @MainActor [weak self] in
            guard let self, !self.isStopped else { return }
            self.onFailure?(code, self.faceAction == nil ? detail : "")
        }
    }

    fileprivate func serve(_ task: any WKURLSchemeTask) {
        let request = task.request
        guard let url = request.url else { return task.didFailWithError(URLError(.badURL)) }
        let served = page?.serve(url.absoluteString, method: request.httpMethod) ?? GamePage.refused
        var headers = served.headers
        headers["Content-Type"] = served.mime.hasPrefix("text/") ? served.mime + "; charset=utf-8" : served.mime
        headers["Content-Length"] = String(served.body.count)
        guard let response = HTTPURLResponse(url: url, statusCode: served.status, httpVersion: "HTTP/1.1", headerFields: headers) else {
            return task.didFailWithError(URLError(.badServerResponse))
        }
        task.didReceive(response)
        task.didReceive(served.body)
        task.didFinish()
    }

    fileprivate func allows(_ action: WKNavigationAction) -> Bool {
        guard !navigated, !isStopped, action.targetFrame?.isMainFrame == true, action.navigationType == .other,
              action.request.url == page?.entry else { return false }
        navigated = true
        return true
    }

    fileprivate func allows(_ response: WKNavigationResponse) -> Bool {
        response.isForMainFrame && response.response.url == page?.entry && response.response.mimeType == "text/html"
    }

    private func openCamera(_ key: Int, _ reply: @escaping Reply) {
        #if os(iOS)
        guard case .off = camera else { return reply(nil, "busy") }
        guard page?.camera == true, let onCamera, isRunning, !paused, !inBackground, !failed, surface.window != nil,
              UIApplication.shared.applicationState == .active else { return reply(nil, "unavailable") }
        camera = .asking(key, reply)
        let status = AVCaptureDevice.authorizationStatus(for: .video)
        let blocked = status == .denied || status == .restricted
        onCamera(blocked ? .blocked : .ask) { [weak self] agreed in
            guard let self, self.isAsking(key) else { return }
            guard agreed, !blocked else { return self.answerCamera(key, "denied") }
            Task { [weak self] in
                // Asks the system only the first time. Its question makes the app inactive for a moment.
                let allowed = await AVCaptureDevice.requestAccess(for: .video)
                var waits = 0
                while waits < 40, UIApplication.shared.applicationState != .active {
                    waits += 1
                    try? await Task.sleep(for: .milliseconds(50))
                }
                self?.answerCamera(key, allowed ? nil : "denied")
            }
        }
        #else
        reply(nil, "unavailable")
        #endif
    }

    private func isAsking(_ key: Int) -> Bool {
        if case .asking(key, _) = camera { true } else { false }
    }

    private func answerCamera(_ key: Int, _ refusal: String?) {
        guard case .asking(key, let reply) = camera else { return }
        if let refusal {
            camera = .off
            return reply(nil, refusal)
        }
        camera = .granted(key, until: Date(timeIntervalSinceNow: 10))
        usedCamera = true
        reply(true, nil)
    }

    /// Takes the camera back. WebKit ends the capture, also when the page does not answer.
    private func endCamera() {
        let last = camera
        camera = .off
        switch last {
        case .off: break
        case .asking(_, let reply):
            onCameraCancelled?()
            reply(nil, "cancelled")
        case .granted, .on: web?.setCameraCaptureState(WKMediaCaptureState.none, completionHandler: nil)
        }
    }

    private func cameraChanged(_ key: Int, on: Bool) {
        switch camera {
        case .granted(key, _) where on: camera = .on(key)
        case .asking(key, _) where !on, .granted(key, _) where !on, .on(key) where !on: endCamera()
        default: captureChanged()
        }
    }

    private func captureChanged() {
        guard case .off = camera, let web, web.cameraCaptureState != WKMediaCaptureState.none else { return }
        web.setCameraCaptureState(WKMediaCaptureState.none, completionHandler: nil)
    }

    fileprivate func allowsCamera(_ frame: WKFrameInfo, _ type: WKMediaCaptureType) -> Bool {
        guard type == .camera, frame.isMainFrame, case .granted(_, let until) = camera else { return false }
        return until > Date() && !paused && !failed && !isStopped
    }

    fileprivate func ended(_ detail: String) {
        fail("MG-R8", detail)
    }

    fileprivate func loadFailed(_ detail: String) {
        guard !connected else { return }
        fail("MG-R7", detail)
    }

    fileprivate func receive(_ message: WKScriptMessage) {
        guard !isStopped, message.webView === web, message.frameInfo.isMainFrame, message.name == Self.port,
              let text = message.body as? String, text.utf8.count <= Self.messageLimit,
              let value = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any] else { return }
        answered = Date()
        switch value["t"] as? String {
        case "hello":
            connected = true
            if insets != launched { send(["t": "insets", "insets": insets.json]) }
            if paused { send(["t": "pause"]) }
        case "started":
            guard !isRunning else { return }
            isRunning = true
            if paused { send(["t": "pause"]) }
            onStarted?()
        case "service":
            guard let key = value["key"] as? Int, let name = value["name"] as? String, !name.isEmpty else { return }
            let parameters = value["params"] as? [String: Any] ?? [:]
            var replied = false
            let reply: Reply = { [weak self] result, error in
                guard let self, !replied, !self.isStopped else { return }
                replied = true
                var answer: [String: Any] = ["t": "reply", "key": key, "value": NSNull()]
                if let result, JSONSerialization.isValidJSONObject([result]) { answer["value"] = result }
                if let error { answer["error"] = error }
                self.send(answer)
            }
            if name == "plugin:finish" {
                ended = true
                stopMotion()
            }
            #if os(iOS)
            if name == "createFaceMotion" {
                guard let action = faceAction, let onFaceMotion, isRunning, !ended, !paused, !inBackground, !failed,
                      let request = FaceControl(key: key, action: action, surface: surface, reply: reply,
                          send: { [weak self] in self?.send($0) }, dismiss: { [weak self] in self?.onCameraCancelled?() })
                else { return reply(nil, "unavailable") }
                face = request
                usedCamera = true
                request.layout(currentInsets())
                return request.ask(onFaceMotion, label: facePreviewLabel)
            } else if name == "createTiltControl" {
                let keep: (@MainActor () -> Bool)?
                if verifiedGame?.godotTilt == true {
                    guard isInFront, !ended else { return reply(nil, "unavailable") }
                    keep = { [weak self] in self?.keepsGodotTilt(key) == true }
                } else {
                    keep = nil
                }
                guard offersTilt, isRunning, !paused, !inBackground, !failed, surface.window != nil,
                      tilt.start(key, on: surface, keep: keep, send: { [weak self] value in self?.send(value) }) else {
                    return reply(nil, "unavailable")
                }
                return reply(true, nil)
            }
            #else
            if name == "createFaceMotion" || name == "createTiltControl" { return reply(nil, "unavailable") }
            #endif
            if name == "speakText" {
                guard isRunning, !paused, !inBackground, !failed, surface.window != nil,
                      let request = GameSpeechRequest(parameters) else { return reply(nil, "unavailable") }
                if speech == nil { speech = GameSpeech() }
                speech?.speak(request) { reply(nil, $0) }
            } else if name == "createCamera" {
                openCamera(key, reply)
            } else if let onService { onService(name, parameters, reply) } else { reply(nil, Self.unavailable) }
        #if os(iOS)
        case "motionHit":
            if let key = value["key"] as? Int { face?.hit(key) }
        case "motionClose":
            if let key = value["key"] as? Int { face?.stop(key) }
        case "tiltClose":
            if let key = value["key"] as? Int { tilt.stop(key) }
        case "tiltCenter":
            if let key = value["key"] as? Int { tilt.center(key) }
        #endif
        case "stopSpeaking":
            speech?.stop()
        case "camera":
            guard let key = value["key"] as? Int else { return }
            cameraChanged(key, on: value["on"] as? Bool == true)
        #if os(iOS)
        case "vibrate":
            guard let type = value["type"] as? String, ["light","medium","heavy","long"].contains(type),
                  isRunning, !ended, !paused, !inBackground, !failed, isInFront else { return }
            let now = ContinuousClock.now
            guard now >= Self.nextPulse else { return }
            Self.pulses.removeAll { $0.duration(to: now) >= .seconds(2) }
            guard Self.pulses.count < 6 else { return }
            Self.pulses.append(now)
            Self.nextPulse = now.advanced(by: .milliseconds(type == "long" ? 600 : 100))
            switch type {
            case "long": AudioServicesPlaySystemSound(kSystemSoundID_Vibrate)
            case "heavy": UIImpactFeedbackGenerator(style: .heavy).impactOccurred()
            case "light": UIImpactFeedbackGenerator(style: .light).impactOccurred()
            default: UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            }
        #endif
        case "store":
            storage.apply(value["op"] as? String ?? "", key: value["key"] as? String, value: value["value"] as? String)
        case "exit":
            ended = true
            speech?.stop()
            endCamera()
            stopMotion()
            Task { @MainActor [weak self] in
                guard let self, !self.isStopped else { return }
                self.onExit?()
            }
        case "error":
            fail("MG-R6", String((value["message"] as? String ?? "").prefix(4000)))
        default:
            break
        }
    }

    public static let unavailable = "Service unavailable for this game"
    private static let port = "impoGameHost"
    private static let godot = MiniGameRuntime.resources("godot")
    private static let messageLimit = 2 * 1024 * 1024
    private static let probeInterval: TimeInterval = 2
    private static let silenceLimit: TimeInterval = 12
    private static let bridge: Data? = Bundle.module.url(forResource: "bridge", withExtension: "js").flatMap { try? Data(contentsOf: $0) }
    private static let rules = compile("ai.impo.mini-games.v2", GamePage.contentRules)
    private static let cameraRules = compile("ai.impo.mini-games.camera.v1", GamePage.cameraRules)
    private static func compile(_ name: String, _ rules: String) -> Task<WKContentRuleList?, Never> {
        Task { @MainActor in
            try? await WKContentRuleListStore.default().compileContentRuleList(forIdentifier: name, encodedContentRuleList: rules)
        }
    }
}

private final class Surface: UIView {
    var changed: (() -> Void)?

    override func layoutSubviews() {
        super.layoutSubviews()
        changed?()
    }

    override func safeAreaInsetsDidChange() {
        super.safeAreaInsetsDidChange()
        changed?()
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        changed?()
    }
}

@MainActor private final class Inbox: NSObject, WKScriptMessageHandler, WKURLSchemeHandler, WKNavigationDelegate, WKUIDelegate {
    weak var engine: GameWebEngine?

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        engine?.receive(message)
    }

    func webView(_ webView: WKWebView, start task: any WKURLSchemeTask) {
        if let engine { engine.serve(task) } else { task.didFailWithError(URLError(.cancelled)) }
    }

    func webView(_ webView: WKWebView, stop task: any WKURLSchemeTask) {}

    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction, preferences: WKWebpagePreferences,
                 decisionHandler: @escaping @MainActor (WKNavigationActionPolicy, WKWebpagePreferences) -> Void) {
        decisionHandler(engine?.allows(action) == true ? .allow : .cancel, preferences)
    }

    func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse,
                 decisionHandler: @escaping @MainActor (WKNavigationResponsePolicy) -> Void) {
        decisionHandler(engine?.allows(response) == true ? .allow : .cancel)
    }

    func webView(_ webView: WKWebView, didReceive challenge: URLAuthenticationChallenge,
                 completionHandler: @escaping @MainActor (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        let serverTrust = challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust
        completionHandler(serverTrust ? .performDefaultHandling : .cancelAuthenticationChallenge, nil)
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: any Error) {
        engine?.loadFailed("page load failed, \((error as NSError).domain) \((error as NSError).code)")
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: any Error) {
        engine?.loadFailed("page load failed, \((error as NSError).domain) \((error as NSError).code)")
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        engine?.ended("web content process ended")
    }

    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for action: WKNavigationAction,
                 windowFeatures: WKWindowFeatures) -> WKWebView? {
        nil
    }

    func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo,
                 completionHandler: @escaping @MainActor () -> Void) {
        completionHandler()
    }

    func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo,
                 completionHandler: @escaping @MainActor (Bool) -> Void) {
        completionHandler(false)
    }

    func webView(_ webView: WKWebView, runJavaScriptTextInputPanelWithPrompt prompt: String, defaultText: String?,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping @MainActor (String?) -> Void) {
        completionHandler(nil)
    }

    func webView(_ webView: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin, initiatedByFrame frame: WKFrameInfo,
                 type: WKMediaCaptureType, decisionHandler: @escaping @MainActor (WKPermissionDecision) -> Void) {
        decisionHandler(engine?.allowsCamera(frame, type) == true ? .grant : .deny)
    }

    func webView(_ webView: WKWebView, requestDeviceOrientationAndMotionPermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo, decisionHandler: @escaping @MainActor (WKPermissionDecision) -> Void) {
        decisionHandler(.deny)
    }

    func webView(_ webView: WKWebView, contextMenuConfigurationForElement elementInfo: WKContextMenuElementInfo,
                 completionHandler: @escaping @MainActor (UIContextMenuConfiguration?) -> Void) {
        completionHandler(nil)
    }
}
#endif
