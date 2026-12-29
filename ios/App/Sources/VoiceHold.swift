import AVFoundation
import InstantClient
import SwiftUI
import VoiceInputCore
import VoiceInputUI

@MainActor
final class VoiceTape {
    static let rate = Double(VoiceProtocol.frameSamples * 1000 / VoiceProtocol.frameMs)
    private(set) var samples: [Int16] = []
    private(set) var level = 0.0
    var durationMs: Int { Int(Double(samples.count) * 1000 / Self.rate) }

    func reset() { samples = []; level = 0 }

    func append(_ recorded: [Int16]) {
        samples.append(contentsOf: recorded)
        guard !recorded.isEmpty else { return }
        level = voiceLevel(rms: (recorded.reduce(0.0) { $0 + Double($1) * Double($1) } / Double(recorded.count)).squareRoot())
    }

    func tapping(_ capture: @escaping VoiceCaptureFactory) -> VoiceCaptureFactory {
        { [self] sink in
            var tapped = sink
            tapped.samples = { [self] in append($0); sink.samples($0) }
            return try await capture(tapped)
        }
    }

    nonisolated static func wav(_ samples: [Int16]) -> Data {
        let bytes = UInt32(samples.count * 2), rate = UInt32(VoiceProtocol.sampleRate)
        var data = Data(capacity: 44 + samples.count * 2)
        func put(_ text: String) { data.append(contentsOf: text.utf8) }
        func put(_ value: some FixedWidthInteger) { withUnsafeBytes(of: value.littleEndian) { data.append(contentsOf: $0) } }
        put("RIFF"); put(36 + bytes); put("WAVEfmt "); put(UInt32(16)); put(UInt16(1)); put(UInt16(1))
        put(rate); put(rate * 2); put(UInt16(2)); put(UInt16(16)); put("data"); put(bytes)
        samples.withUnsafeBytes { data.append(contentsOf: $0) }
        return data
    }

    nonisolated static func samples(_ wav: Data) -> [Int16]? {
        guard wav.count > 44, wav.prefix(4).elementsEqual("RIFF".utf8) else { return nil }
        var samples = [Int16](repeating: 0, count: (wav.count - 44) / 2)
        let end = 44 + samples.count * 2
        _ = samples.withUnsafeMutableBytes { wav.copyBytes(to: $0, from: 44..<end) }
        return samples
    }

    nonisolated static func encode(_ samples: [Int16]) throws -> Data {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("voice-\(UUID().uuidString).m4a")
        defer { try? FileManager.default.removeItem(at: url) }
        try write(samples, to: url)
        return try Data(contentsOf: url)
    }

    private nonisolated static func write(_ samples: [Int16], to url: URL) throws {
        let rate = Double(VoiceProtocol.frameSamples * 1000 / VoiceProtocol.frameMs)
        let file = try AVAudioFile(forWriting: url, settings: [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: rate,
                                                              AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 32_000],
                                   commonFormat: .pcmFormatInt16, interleaved: true)
        guard !samples.isEmpty, let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: AVAudioFrameCount(samples.count)),
              let channel = buffer.int16ChannelData else { throw CocoaError(.fileWriteUnknown) }
        samples.withUnsafeBufferPointer { channel[0].update(from: $0.baseAddress!, count: samples.count) }
        buffer.frameLength = AVAudioFrameCount(samples.count)
        try file.write(from: buffer)
    }
}

enum VoiceNoteText {
    static let action = "Text"
    static let icon = "case-sensitive"
}

enum VoiceHoldZone: Equatable {
    case send, cancel, text

    static func at(_ point: CGPoint, from origin: CGPoint, in size: CGSize, bottom: CGFloat = 0) -> VoiceHoldZone {
        guard CGRect(origin: .zero, size: size).contains(point) else { return .cancel }
        let band = VoiceHoldLayout.sendHeight(in: size, origin: origin, bottom: bottom)
        guard point.y < size.height - band else { return .send }
        return point.x < size.width / 2 ? .cancel : .text
    }
}

@MainActor @Observable
final class VoiceInput {
    enum Stage: Equatable {
        case idle, holding, finishing, editing, tooShort, empty(String)

        var isFeedback: Bool {
            switch self {
            case .tooShort, .empty: true
            default: false
            }
        }
    }
    typealias SendClip = @MainActor (_ clip: VoiceClip, _ sends: Bool) -> Void
    struct Target {
        let dictation: VoiceDictation
        let isCurrent: @MainActor () -> Bool
        let sendClip: SendClip?
        let sendText: @MainActor (String) async throws -> Void
        let place: @MainActor (String) -> Void
        var inserts = false
        var window: VoiceHoldWindow?
    }

    static let limitMs = 60_000
    static let shortestMs = 1000
    static let countdownMs = 10_000

    var notice: String?
    private(set) var stage: Stage = .idle
    private(set) var zone: VoiceHoldZone = .send
    private(set) var layout: VoiceHoldLayout?
    private(set) var levels: [Double] = []
    private(set) var elapsedMs = 0
    private(set) var heard = ""
    private(set) var settled = false
    var words = ""
    @ObservationIgnored let id = UUID()
    @ObservationIgnored private var target: Target?
    @ObservationIgnored private var samples: [Int16] = []
    @ObservationIgnored private var recognition: VoiceSession?
    @ObservationIgnored private var transcribed = false
    @ObservationIgnored private var watching: Task<Void, Never>?
    @ObservationIgnored private let feedback = UISelectionFeedbackGenerator()

    static func joined(_ text: String, _ spoken: String) -> String { VoiceText.join(text, spoken) }

    var sendsVoice: Bool { target?.sendClip != nil }
    var inserts: Bool { target?.inserts == true }
    var isCurrent: Bool { target?.isCurrent() == true }
    var remainingSeconds: Int? {
        let left = Self.limitMs - elapsedMs
        return stage == .holding && left <= Self.countdownMs ? max(1, (left + 999) / 1000) : nil
    }

    func hold(_ target: Target, name: String, echoActive: Bool, assistantName: String, live: Bool) {
        if stage.isFeedback { close() }
        guard stage == .idle else { return }
        let dictation = target.dictation
        notice = nil
        if dictation.needsPermission, !dictation.isActive, !echoActive, live {
            Task {
                notice = await dictation.requestPermission()
                    ? String(localized: "You're all set. Hold the input field again to talk.")
                    : String(localized: "Allow Microphone access in Settings to talk to Impo.")
            }
            return
        }
        if dictation.isActive {
            if !dictation.isRecording(for: id) { notice = String(localized: "Voice input is in use in another conversation. Finish it there first.") }
            return
        }
        if echoActive {
            notice = String(localized: "Rewind is using the microphone. Stop Rewind to talk to \(assistantName).")
            return
        }
        if !live && dictation.fixture == nil {
            notice = VoiceTranscriptionError.needsServer.errorDescription
            return
        }
        guard dictation.begin(mode: .hold, sendsOnRelease: true, target: name, owner: id, deliver: { [weak self] in try await self?.delivered($0, $1) }) else { return }
        self.target = target
        recognition = dictation.controller.session
        transcribed = false
        zone = .send; levels = []; elapsedMs = 0; heard = ""; words = ""; settled = false; samples = []
        stage = .holding
        target.window?.show(self)
        updateLayout()
        feedback.prepare()
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        watch()
    }

    func move(_ zone: VoiceHoldZone) {
        guard stage == .holding, zone != self.zone else { return }
        self.zone = zone
        feedback.selectionChanged()
        feedback.prepare()
    }

    func follow(_ press: UILongPressGestureRecognizer) {
        guard stage == .holding, target?.window?.press === press else { return }
        switch press.state {
        case .changed, .ended:
            updateLayout()
            if press.state == .ended { release() }
        case .cancelled, .failed: interrupted()
        default: break
        }
    }

    func updateLayout() {
        guard let window = target?.window else { return }
        guard let next = window.measure() else {
            if stage == .holding { interrupted() }
            if stage == .editing, !window.attached, let target { leave(target.dictation) }
            return
        }
        let moved = layout.map { $0.column != next.column } ?? false
        if layout != next { layout = next }
        guard stage == .holding else { return }
        guard window.active else { interrupted(); return }
        guard let press = window.press else { return }
        guard let selection = window.zone(for: press, in: next) else { interrupted(); return }
        if moved, zone != .send, selection == .send { interrupted(); return }
        move(selection)
    }

    func release() {
        guard stage == .holding, let target else { return }
        elapsedMs = target.dictation.tape.durationMs
        if zone == .cancel { discard(); return }
        guard elapsedMs >= Self.shortestMs else {
            showFeedback(.tooShort, for: .seconds(1))
            return
        }
        samples = target.dictation.tape.samples
        if zone == .text {
            stage = .editing
            if target.dictation.recordsAlone {
                words = heard
                settled = true
                target.dictation.cancel(owner: id)
            } else {
                target.dictation.finish(owner: id)
            }
            target.window?.interact()
        } else if target.sendClip != nil {
            sendVoice()
        } else {
            stage = .finishing
            target.dictation.finish(owner: id)
        }
    }

    func interrupted() {
        guard stage == .holding, let target else { return }
        if target.dictation.recordsAlone, let send = target.sendClip {
            elapsedMs = target.dictation.tape.durationMs
            samples = target.dictation.tape.samples
            if elapsedMs >= Self.shortestMs { send(recorded(""), false) }
            discard()
            return
        }
        stage = .finishing
        target.dictation.finish(owner: id, stoppedBy: .interrupted)
    }

    func discard() {
        forget()
        end()
    }

    private func end() {
        target?.dictation.cancel(owner: id)
        close()
    }

    private func forget() {
        guard let recognition else { return }
        recognition.cancel()
        if recognition.state.phase == .done, !transcribed { Task { await recognition.markInserted() } }
    }

    func sendVoice() {
        guard let send = target?.sendClip else { return }
        send(recorded(transcribed ? words : ""), true)
        discard()
    }

    private func recorded(_ words: String) -> VoiceClip {
        let text = words.trimmingCharacters(in: .whitespacesAndNewlines)
        return VoiceClip(data: VoiceTape.wav(samples), mimeType: "audio/wav", durationMs: min(elapsedMs, Self.limitMs), text: text.isEmpty ? nil : text)
    }

    func sendWords() {
        let text = words.trimmingCharacters(in: .whitespacesAndNewlines)
        guard settled, !text.isEmpty, let target, target.isCurrent() else { return }
        let clip = sendsVoice ? recorded(text) : nil
        discard()
        Task {
            do {
                guard target.isCurrent() else { throw CancellationError() }
                try await target.sendText(text)
            } catch {
                if target.isCurrent() { target.place(text) } else if let clip { target.sendClip?(clip, false) }
            }
        }
    }

    func leave(_ dictation: VoiceDictation) {
        if stage == .editing, let send = target?.sendClip {
            send(recorded(transcribed ? words : ""), false)
            forget()
        }
        dictation.detach(owner: id)
        if stage != .idle { close() }
    }

    private func delivered(_ text: String, _ ending: VoiceDictation.Ending) async throws {
        guard let target else { throw CancellationError() }
        if stage == .editing {
            words = text
            transcribed = true
            settled = true
            return
        }
        guard target.isCurrent() else { throw CancellationError() }
        if ending == .released {
            try await target.sendText(text)
            close()
        } else {
            target.place(text)
            close()
        }
    }

    private func watch() {
        watching?.cancel()
        watching = Task { [weak self] in
            while !Task.isCancelled {
                self?.observe()
                try? await Task.sleep(for: .milliseconds(60))
            }
        }
    }

    private func observe() {
        guard let target, stage != .idle, !stage.isFeedback else { return }
        guard target.dictation.owner == id else { leave(target.dictation); return }
        updateLayout()
        guard stage != .idle else { return }
        let view = target.dictation.controller.view
        if !settled, let state = view.state {
            let said = state.committed + state.interim
            if heard != said { heard = said }
        }
        if stage == .holding {
            let level = target.dictation.recordsAlone ? target.dictation.tape.level : view.state?.level ?? 0
            levels = Array((levels + [level]).suffix(28))
            elapsedMs = target.dictation.tape.durationMs
            if elapsedMs >= Self.limitMs { release(); return }
            if target.dictation.aloneEnded { interrupted(); return }
        }
        guard let problem = view.notice, target.dictation.isOpen(for: id) else { return }
        if stage == .editing {
            settled = true
            words = heard
            target.dictation.cancel(owner: id)
            return
        }
        if problem == .pending, stage == .holding { return }
        guard target.isCurrent() else { end(); return }
        if stage == .holding, sendsVoice, problem != .microphone { target.dictation.recordAlone(owner: id); return }
        let strings = target.dictation.strings
        switch problem {
        case .empty:
            if sendsVoice { end() }
            else { showFeedback(.empty(strings.emptyResult), for: .milliseconds(2500)) }
            return
        case .microphone: notice = strings.microphoneDenied
        case .unauthorized: notice = strings.signInAgain
        case .rejected: notice = strings.rejected
        case .limit: notice = strings.stoppedAtLimit
        case .silence: notice = strings.stoppedBySilence
        case .pending: notice = strings.savedOffline
        }
        end()
    }

    private func showFeedback(_ feedback: Stage, for duration: Duration) {
        target?.dictation.cancel(owner: id)
        target?.window?.ignoreTouches()
        stage = feedback
        watching?.cancel()
        watching = Task { [weak self] in
            try? await Task.sleep(for: duration)
            guard !Task.isCancelled, self?.stage == feedback else { return }
            self?.close()
        }
    }

    private func close() {
        watching?.cancel()
        watching = nil
        stage = .idle
        target?.window?.hide()
        layout = nil
        target = nil
        recognition = nil
        samples = []
    }
}

@MainActor
final class VoiceHoldWindow {
    private let window: UIWindow
    private weak var source: UIWindow?
    private weak var previous: UIWindow?
    private weak var composer: UIView?
    private weak var area: UIView?
    let press: UILongPressGestureRecognizer?
    private let startFraction: CGPoint

    init?(composer: UIView, dock: UIView? = nil, press: UILongPressGestureRecognizer?) {
        let area = dock ?? composer
        guard let source = composer.window, let scene = source.windowScene, scene.activationState == .foregroundActive,
              area.window === source, !source.bounds.isEmpty, !composer.bounds.isEmpty, !area.bounds.isEmpty,
              press == nil || press?.view?.window === source else { return nil }
        self.source = source
        self.composer = composer
        self.area = area
        self.press = press
        let origin = press?.location(in: source) ?? composer.convert(CGPoint(x: composer.bounds.midX, y: composer.bounds.midY), to: source)
        startFraction = CGPoint(x: (origin.x - source.bounds.minX) / source.bounds.width,
                                y: (origin.y - source.bounds.minY) / source.bounds.height)
        window = UIWindow(windowScene: scene)
    }

    var attached: Bool {
        guard let source, let scene = source.windowScene else { return false }
        return scene === window.windowScene && composer?.window === source && area?.window === source
    }

    var active: Bool { window.windowScene?.activationState == .foregroundActive }

    func measure() -> VoiceHoldLayout? {
        guard attached, let source, !source.isHidden, let composer, let area else { return nil }
        func frame(_ view: UIView) -> CGRect {
            window.convert(view.convert(view.bounds, to: source), from: source)
        }
        let safe = window.convert(source.bounds.inset(by: source.safeAreaInsets), from: source)
            .intersection(window.bounds.inset(by: window.safeAreaInsets))
        let start = CGPoint(x: source.bounds.minX + startFraction.x * source.bounds.width,
                            y: source.bounds.minY + startFraction.y * source.bounds.height)
        return VoiceHoldLayout(bounds: window.bounds, safe: safe, composer: frame(composer), area: frame(area),
                               origin: window.convert(start, from: source), phone: source.traitCollection.userInterfaceIdiom == .phone)
    }

    func zone(for press: UILongPressGestureRecognizer, in layout: VoiceHoldLayout) -> VoiceHoldZone? {
        guard let source, press.view?.window === source,
              press.state == .began || press.state == .changed || press.state == .ended else { return nil }
        let point = window.convert(press.location(in: source), from: source)
        return layout.zone(at: point)
    }

    func show(_ voice: VoiceInput) {
        let host = UIHostingController(rootView: VoiceHoldOverlay(voice: voice))
        host.view.backgroundColor = .clear
        window.windowLevel = .alert
        window.backgroundColor = .clear
        window.rootViewController = host
        window.isUserInteractionEnabled = UIAccessibility.isVoiceOverRunning
        window.isHidden = false
    }

    func interact() {
        previous = window.windowScene?.keyWindow
        window.isUserInteractionEnabled = true
        window.makeKey()
    }

    func ignoreTouches() { window.isUserInteractionEnabled = false }

    func hide() {
        let wasKey = window.isKeyWindow
        window.isHidden = true
        if wasKey, let previous, previous.windowScene === window.windowScene, !previous.isHidden { previous.makeKey() }
    }
}

enum VoiceWaveform {
    static let bars = 25
    static let cancelBars = 11
    static let rest = 5.0
    static let swing = 28.0

    static func loudness(_ level: Double) -> Double { min(1, max(0, level * 1.3)) }

    static func heights(_ levels: [Double], bars: Int) -> [Double] {
        let middle = (bars - 1) / 2
        return (0..<bars).map { bar in
            let distance = abs(bar - middle), sample = levels.count - 1 - distance
            let taper = 1 - 0.55 * pow(Double(distance) / Double(max(1, middle)), 2)
            return rest + swing * loudness(sample >= 0 ? levels[sample] : 0) * taper
        }
    }
}

private struct VoiceWave: View {
    let levels: [Double]
    let cancelling: Bool

    var body: some View {
        let colors = cancelling ? [InstantStyle.voiceCancel] : [InstantStyle.voiceBlue, InstantStyle.voiceIndigo]
        let heights = VoiceWaveform.heights(levels, bars: cancelling ? VoiceWaveform.cancelBars : VoiceWaveform.bars)
        LinearGradient(colors: colors, startPoint: .leading, endPoint: .trailing)
            .frame(maxWidth: CGFloat(heights.count * 7 - 3))
            .frame(height: VoiceWaveform.rest + VoiceWaveform.swing)
            .mask {
                GeometryReader { geometry in
                    let spacing = geometry.size.width * 3 / CGFloat(heights.count * 7 - 3)
                    HStack(spacing: spacing) {
                        ForEach(heights.indices, id: \.self) { Capsule().frame(height: heights[$0]) }
                    }
                    .frame(maxHeight: .infinity)
                }
            }
            .animation(.linear(duration: 0.06), value: levels)
            .accessibilityHidden(true)
    }
}

struct VoiceHoldLayout: Equatable {
    let column: CGRect
    let bar: CGRect
    let send: CGRect
    let bottom: CGFloat
    private let origin: CGPoint

    init?(bounds: CGRect, safe: CGRect, composer: CGRect, area: CGRect, origin: CGPoint, phone: Bool) {
        let bar = composer.intersection(safe)
        let expands = phone && bounds.width < 640
        let available = expands ? safe : area.intersection(safe)
        guard !bar.isEmpty, available.width >= 88, !available.isEmpty else { return nil }
        column = CGRect(x: available.minX, y: safe.minY, width: available.width, height: bounds.maxY - safe.minY)
        self.bar = bar
        send = expands ? safe.insetBy(dx: 18, dy: 0) : bar
        let safeBottom = bounds.maxY - safe.maxY
        let gap = bounds.maxY - bar.maxY
        bottom = gap > safeBottom + 80 ? safeBottom + 4 : gap
        self.origin = CGPoint(x: origin.x - column.minX, y: origin.y - column.minY)
    }

    static func sendHeight(in size: CGSize, origin: CGPoint, bottom: CGFloat) -> CGFloat {
        let resting = max(bottom + 100, min(170, size.height * 0.36))
        let belowStart = size.height - origin.y + VoiceGesture.cancelDistance
        return max(resting, min(belowStart, size.height - 190))
    }

    var sendHeight: CGFloat { Self.sendHeight(in: column.size, origin: origin, bottom: bottom) }

    func zone(at point: CGPoint) -> VoiceHoldZone {
        let local = CGPoint(x: point.x - column.minX, y: point.y - column.minY)
        return VoiceHoldZone.at(local, from: origin, in: column.size, bottom: bottom)
    }
}

private struct VoiceHoldOverlay: View {
    @Bindable var voice: VoiceInput
    @FocusState private var typing: Bool
    @State private var spread = false
    @AppStorage("impo.appearance") private var appearance = ImpoAppearance.system
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack {
            if voice.stage != .idle && !voice.stage.isFeedback { veil }
            GeometryReader { geometry in
                if let layout = voice.layout {
                    let column = layout.column
                    let height = max(0, min(geometry.size.height, column.maxY) - column.minY)
                    Group {
                        switch voice.stage {
                        case .idle: EmptyView()
                        case .tooShort: feedback(String(localized: "Message too short"), id: "voice.hold.tooShort")
                        case .empty(let message):
                            if voice.isCurrent { feedback(message, id: "voice.hold.empty") }
                        case .editing: editor(width: column.width)
                        case .holding, .finishing: holding(layout)
                        }
                    }
                    .frame(width: column.width, height: height)
                    .position(x: column.midX, y: column.minY + height / 2)
                }
            }
            .ignoresSafeArea(.container)
            .ignoresSafeArea(.keyboard, edges: voice.stage == .editing ? [] : .bottom)
            .onGeometryChange(for: CGSize.self) { $0.size } action: { _ in voice.updateLayout() }
        }
        .preferredColorScheme(appearance.colorScheme)
        .accessibilityElement(children: .contain).accessibilityAddTraits(voice.stage.isFeedback ? [] : .isModal)
        .accessibilityIdentifier("voice.hold")
    }

    private var veil: some View {
        LinearGradient(colors: [InstantStyle.voiceVeilTop, InstantStyle.voiceVeilMiddle, InstantStyle.voiceVeilBottom], startPoint: .top, endPoint: .bottom)
            .background(.ultraThinMaterial).ignoresSafeArea()
    }

    private func card(_ radius: CGFloat, cancelling: Bool = false) -> some View {
        RoundedRectangle(cornerRadius: radius, style: .continuous)
            .fill(cancelling ? InstantStyle.voiceCancelCard : InstantStyle.voiceCard)
            .strokeBorder(cancelling ? InstantStyle.voiceCancel.opacity(0.35) : InstantStyle.voiceCardEdge, lineWidth: 1)
            .shadow(color: (cancelling ? InstantStyle.voiceCancel : InstantStyle.voiceIndigo).opacity(0.2), radius: 24, y: 10)
    }

    private func fill(_ colors: [Color]) -> LinearGradient {
        LinearGradient(colors: colors, startPoint: .topLeading, endPoint: .bottomTrailing)
    }

    private func feedback(_ message: String, id: String) -> some View {
        VStack(spacing: 10) {
            ImpoIcon("mic", size: 34).foregroundStyle(InstantStyle.voiceIndigo)
            Text(message).font(AppFont.ui).foregroundStyle(InstantStyle.voiceInk).multilineTextAlignment(.center)
        }
        .padding(24).background { card(24) }
        .accessibilityElement(children: .combine).accessibilityIdentifier(id)
        .onAppear { UIAccessibility.post(notification: .announcement, argument: message) }
    }

    private func holding(_ layout: VoiceHoldLayout) -> some View {
        let room = layout.column.height - layout.sendHeight
        let compact = room < 320
        let width = min(180, layout.column.width / 2)
        let diameter = min(compact ? 56 : 72, max(44, width - 16))
        return VStack(spacing: 0) {
            Spacer(minLength: 0)
            bubble(compact: compact).background { halo }
                .padding(.horizontal, min(28, layout.column.width * 0.05))
            if voice.stage == .holding {
                Spacer().frame(height: compact ? 8 : min(90, room * 0.15))
                HStack(alignment: .bottom, spacing: 0) {
                    target(.cancel, diameter: diameter, caption: voice.zone == .cancel ? String(localized: "Release to cancel") : String(localized: "Cancel"), icon: "x")
                        .frame(width: width)
                    target(.text, diameter: diameter, caption: VoiceNoteText.action, icon: VoiceNoteText.icon,
                           label: voice.zone == .text ? String(localized: "Release to edit the text") : String(localized: "To text"))
                        .frame(width: width)
                }
                .environment(\.layoutDirection, .leftToRight)
                .padding(.bottom, 8)
                .layoutPriority(1)
                sendPill(layout)
            } else {
                Spacer().frame(height: min(220, layout.column.height * 0.35))
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
        .clipped()
        .animation(reduceMotion ? nil : .easeOut(duration: 0.15), value: voice.zone)
        .onAppear { spread = true }
        .onDisappear { spread = false }
    }

    private var halo: some View {
        let color = voice.zone == .cancel ? InstantStyle.voiceCancel : InstantStyle.voiceIndigo
        let level = voice.stage == .holding && !reduceMotion ? VoiceWaveform.loudness(voice.levels.last ?? 0) : 0
        return Circle().fill(RadialGradient(colors: [color.opacity(0.42), color.opacity(0.14), .clear], center: .center, startRadius: 0, endRadius: 190))
            .frame(width: 380, height: 380).scaleEffect(0.82 + 0.4 * level)
            .animation(.easeOut(duration: 0.18), value: level)
            .allowsHitTesting(false).accessibilityHidden(true)
    }

    private func bubble(compact: Bool) -> some View {
        let cancelling = voice.zone == .cancel
        let showsWords = voice.zone == .text || !voice.sendsVoice
        return VStack(spacing: 10) {
            if showsWords && !cancelling && !voice.heard.isEmpty {
                Text(voice.heard).font(AppFont.scaled(17, relativeTo: .body)).lineLimit(compact ? 2 : 8).truncationMode(.head)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            if voice.stage == .finishing {
                ProgressView().tint(InstantStyle.voiceIndigo)
            } else if let left = voice.remainingSeconds {
                Text("Recording ends in \(left) s").font(AppFont.ui.weight(.medium)).monospacedDigit()
            } else {
                VoiceWave(levels: voice.levels, cancelling: cancelling)
            }
        }
        .foregroundStyle(cancelling ? InstantStyle.voiceCancel : InstantStyle.voiceInk)
        .padding(.horizontal, 16).padding(.vertical, compact ? 10 : 22)
        .frame(maxWidth: cancelling ? 132 : showsWords ? 340 : 232)
        .background { card(28, cancelling: cancelling) }
        .accessibilityElement(children: .combine)
    }

    private func target(_ zone: VoiceHoldZone, diameter: CGFloat, caption: String, icon: String, label: String? = nil) -> some View {
        let active = voice.zone == zone
        return Button { voice.move(zone); voice.release() } label: {
            VStack(spacing: 8) {
                Text(caption).font(AppFont.meta).foregroundStyle(active ? InstantStyle.voiceInk : InstantStyle.voiceQuiet)
                    .multilineTextAlignment(.center).lineLimit(2).minimumScaleFactor(0.75)
                ImpoIcon(icon, size: 28).foregroundStyle(active ? InstantStyle.onVoiceFill : InstantStyle.voiceInk)
                    .frame(width: diameter, height: diameter)
                    .background {
                        Circle().fill(InstantStyle.voiceQuietFill)
                        Circle().fill(fill(zone == .cancel ? InstantStyle.voiceCancelFill : InstantStyle.voiceFill)).opacity(active ? 1 : 0)
                    }
                    .scaleEffect(active && !reduceMotion ? 1.15 : 1)
            }
            .frame(maxWidth: .infinity).contentShape(Rectangle())
        }
        .buttonStyle(.plain).accessibilityLabel(label ?? caption)
    }

    private func sendPill(_ layout: VoiceHoldLayout) -> some View {
        let active = voice.zone == .send
        let pill = spread || reduceMotion ? layout.send : layout.bar
        return Button { voice.move(.send); voice.release() } label: {
            VStack(spacing: 10) {
                Text(voice.inserts ? "Release to insert" : "Release to send").font(AppFont.meta).foregroundStyle(InstantStyle.voiceInk.opacity(active ? 1 : 0))
                    .multilineTextAlignment(.center).lineLimit(2).minimumScaleFactor(0.75)
                ImpoIcon("audio-lines", size: 26).foregroundStyle(active ? InstantStyle.onVoiceFill : InstantStyle.voiceQuiet)
                    .frame(width: pill.width, height: 60)
                    .background {
                        Capsule().fill(InstantStyle.voiceQuietFill)
                        Capsule().fill(fill(InstantStyle.voiceFill)).opacity(active ? 1 : 0)
                            .shadow(color: InstantStyle.voiceIndigo.opacity(active ? 0.35 : 0), radius: 18, y: 8)
                    }
                    .offset(x: pill.midX - layout.column.midX)
                    .animation(reduceMotion ? nil : .snappy(duration: 0.24), value: spread)
            }
            .padding(.bottom, layout.bottom)
            .frame(maxWidth: .infinity, alignment: .bottom)
            .frame(height: layout.sendHeight, alignment: .bottom).contentShape(Rectangle())
        }
        .buttonStyle(.plain).accessibilityLabel(voice.inserts ? "Release to insert" : "Release to send")
    }

    private func editor(width: CGFloat) -> some View {
        let count: CGFloat = voice.sendsVoice ? 3 : 2
        let stacked = width < 44 * count
        let actions = stacked ? AnyLayout(VStackLayout(spacing: 12)) : AnyLayout(HStackLayout(alignment: .top, spacing: 0))
        let slot = min(120, stacked ? width : width / count)
        let diameter = min(78, max(44, slot - 12))
        return ScrollView {
            VStack(spacing: 24) {
                VStack(alignment: .trailing, spacing: 8) {
                    if voice.settled {
                        TextField("No words recognized", text: $voice.words, axis: .vertical).lineLimit(1...8).focused($typing)
                            .accessibilityIdentifier("voice.hold.words")
                    } else {
                        Text(voice.heard.isEmpty ? " " : voice.heard).lineLimit(8).truncationMode(.head).frame(maxWidth: .infinity, alignment: .leading)
                        ProgressView().tint(InstantStyle.voiceIndigo)
                    }
                }
                .font(AppFont.scaled(18, relativeTo: .body)).foregroundStyle(InstantStyle.voiceInk).tint(InstantStyle.voiceIndigo)
                .padding(20).background { card(24) }
                .padding(.horizontal, min(28, width * 0.05))
                actions {
                    action("x", String(localized: "Cancel"), diameter: diameter) { voice.discard() }
                        .frame(width: slot)
                    if voice.sendsVoice {
                        action("audio-lines", String(localized: "Send original voice"), diameter: diameter) { voice.sendVoice() }
                            .frame(width: slot)
                    }
                    Button { voice.sendWords() } label: {
                        VStack(spacing: 8) {
                            ImpoIcon("check", size: 30).foregroundStyle(canSend ? InstantStyle.onVoiceFill : InstantStyle.voiceQuiet.opacity(0.6))
                                .frame(width: diameter, height: diameter)
                                .background {
                                    Circle().fill(InstantStyle.voiceQuietFill)
                                    Circle().fill(fill(InstantStyle.voiceFill)).opacity(canSend ? 1 : 0)
                                }
                            Text(voice.inserts ? "Insert" : "Send").font(AppFont.meta).foregroundStyle(InstantStyle.voiceQuiet)
                        }.frame(width: slot)
                    }
                    .buttonStyle(.plain).disabled(!canSend).accessibilityIdentifier("voice.hold.sendText")
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.top, 12).padding(.bottom, typing ? 12 : 60)
        }
        .defaultScrollAnchor(.bottom, for: .alignment)
        .scrollBounceBehavior(.basedOnSize)
    }

    private var canSend: Bool { voice.settled && voice.isCurrent && !voice.words.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    private func action(_ icon: String, _ title: String, diameter: CGFloat, perform: @escaping () -> Void) -> some View {
        let size = min(60, diameter)
        return Button(action: perform) {
            VStack(spacing: 8) {
                ImpoIcon(icon, size: 24).foregroundStyle(InstantStyle.voiceInk).frame(width: size, height: size).background(InstantStyle.voiceQuietFill, in: Circle())
                Text(title).font(AppFont.meta).foregroundStyle(InstantStyle.voiceQuiet).multilineTextAlignment(.center)
            }.padding(.top, (diameter - size) / 2)
        }
        .buttonStyle(.plain)
    }
}
