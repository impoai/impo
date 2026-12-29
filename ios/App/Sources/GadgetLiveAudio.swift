import AVFoundation
import Foundation
import UIKit

/// Microphone in, voice out, for a gadget's Live. 16 kHz 16-bit frames of 40 ms
/// leave continuously (silence too, or the brain never hears a turn end) and
/// 24 kHz 16-bit audio from the brain is queued back to back on a player node.
/// The voice-chat session mode gives the system's own processing; echo towards the brain is gated on the gateway.
final class GadgetLiveAudio: @unchecked Sendable {
    static let captureRate = 16_000.0
    static let playbackRate = 24_000.0
    private static let frameSamples = 640   // 40 ms at 16 kHz

    @MainActor private var engine = AVAudioEngine()
    @MainActor private var player = AVAudioPlayerNode()
    private let queue = DispatchQueue(label: "ai.impo.gadget.live.audio", qos: .userInteractive)
    private let gate = NSLock()
    private let captureFormat = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: captureRate, channels: 1, interleaved: true)!
    private let playbackFormat = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: playbackRate, channels: 1, interleaved: false)!
    private var converter: AVAudioConverter?
    private var pending = Data()
    private var scheduled = 0
    private var running = false
    private var _micLevel: Float = 0
    private var _voiceLevel: Float = 0
    private var _muted = false
    private var playback = 0
    private var tapInstalled = false
    private var stopped = false
    private var observers: [NSObjectProtocol] = []
    private let onFrame: @Sendable (Data) -> Void
    private let onReceiving: @MainActor @Sendable (Bool) -> Void

    init(onReceiving: @escaping @MainActor @Sendable (Bool) -> Void = { _ in }, onFrame: @escaping @Sendable (Data) -> Void) {
        self.onReceiving = onReceiving
        self.onFrame = onFrame
    }

    var muted: Bool {
        get { gate.withLock { _muted } }
        set { gate.withLock { _muted = newValue } }
    }
    /// Microphone level 0...1 for the animation; 0 while muted.
    var micLevel: Float { gate.withLock { _micLevel } }
    /// Voice output level 0...1 while the brain's audio plays.
    var voiceLevel: Float { gate.withLock { scheduled > 0 ? _voiceLevel : 0 } }
    var isSpeaking: Bool { gate.withLock { scheduled > 0 } }

    @MainActor func start() throws {
        engine.attach(player)
        defer { observe() }
        try run()
    }

    @MainActor func restart() {
        guard !stopped else { return }
        halt()
        do { try run(); onReceiving(true) } catch { onReceiving(false) }
    }

    @MainActor private func rebuild() {
        guard !stopped else { return }
        halt()
        stopObserving()
        engine = AVAudioEngine()
        player = AVAudioPlayerNode()
        engine.attach(player)
        observe()
        restart()
    }

    @MainActor private func restartIfStopped() {
        guard !engine.isRunning else { return }
        restart()
    }

    @MainActor private func run() throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playAndRecord, mode: .voiceChat, options: [.defaultToSpeaker, .allowBluetoothA2DP, .allowBluetoothHFP])
        try session.setActive(true)
        // No engine voice processing here: build 151 enabled it and the phone went silent. Echo is handled
        // on the gateway instead, which mutes the microphone towards the brain while the voice plays.
        engine.connect(player, to: engine.mainMixerNode, format: playbackFormat)
        let input = engine.inputNode
        let inputFormat = input.inputFormat(forBus: 0)
        guard inputFormat.sampleRate > 0, inputFormat.channelCount > 0 else {
            throw NSError(domain: "GadgetLiveAudio", code: 1, userInfo: [NSLocalizedDescriptionKey: String(localized: "No microphone route")])
        }
        gate.withLock { running = true }
        input.installTap(onBus: 0, bufferSize: 1_024, format: nil) { [weak self] buffer, _ in
            guard let self, let copy = AVAudioPCMBuffer(pcmFormat: buffer.format, frameCapacity: buffer.frameLength) else { return }
            copy.frameLength = buffer.frameLength
            memcpy(copy.mutableAudioBufferList.pointee.mBuffers.mData, buffer.audioBufferList.pointee.mBuffers.mData, Int(buffer.audioBufferList.pointee.mBuffers.mDataByteSize))
            if buffer.format.channelCount > 1, let from = buffer.floatChannelData, let to = copy.floatChannelData {
                for channel in 1..<Int(buffer.format.channelCount) { memcpy(to[channel], from[channel], Int(buffer.frameLength) * MemoryLayout<Float>.size) }
            }
            self.queue.async { self.capture(copy) }
        }
        tapInstalled = true
        engine.prepare()
        try engine.start()
        player.play()
    }

    @MainActor private func halt() {
        gate.withLock { running = false; scheduled = 0; playback += 1; _micLevel = 0 }
        player.stop()
        if tapInstalled { engine.inputNode.removeTap(onBus: 0); tapInstalled = false }
        engine.stop()
    }

    @MainActor private func interrupted() {
        guard !stopped else { return }
        halt()
        onReceiving(false)
    }

    @MainActor private func observe() {
        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: .AVAudioEngineConfigurationChange, object: engine, queue: nil) { [weak self] _ in
            Task { @MainActor [weak self] in self?.restartIfStopped() }
        })
        observers.append(center.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: nil) { [weak self] _ in
            Task { @MainActor [weak self] in self?.rebuild() }
        })
        observers.append(center.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: nil) { [weak self] _ in
            Task { @MainActor [weak self] in self?.restartIfStopped() }
        })
        #if compiler(>=6.4) && !targetEnvironment(macCatalyst)
        if #available(iOS 27.0, *) {
            observers.append(center.addObserver(forName: AVAudioSession.didBecomeInactiveNotification, object: nil, queue: nil) { [weak self] notification in
                guard let context = notification.userInfo?[AVAudioSession.deactivationContextKey] as? AVAudioSession.DeactivationContext,
                      context.source == .system else { return }
                Task { @MainActor [weak self] in self?.interrupted() }
            })
            observers.append(center.addObserver(forName: AVAudioSession.resumptionRecommendationNotification, object: nil, queue: nil) { [weak self] notification in
                guard let context = notification.userInfo?[AVAudioSession.resumptionContextKey] as? AVAudioSession.ResumptionContext,
                      context.recommendation == .shouldResume else { return }
                Task { @MainActor [weak self] in self?.restart() }
            })
            return
        }
        #endif
        observers.append(center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: nil) { [weak self] notification in
            let type = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            let options = AVAudioSession.InterruptionOptions(rawValue: notification.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0)
            Task { @MainActor [weak self] in
                if type == AVAudioSession.InterruptionType.began.rawValue { self?.interrupted() }
                else if type == AVAudioSession.InterruptionType.ended.rawValue, options.contains(.shouldResume) { self?.restart() }
            }
        })
    }

    private func capture(_ buffer: AVAudioPCMBuffer) {
        guard gate.withLock({ running }) else { return }
        if converter?.inputFormat != buffer.format { converter = AVAudioConverter(from: buffer.format, to: captureFormat) }
        guard let converter else { return }
        let ratio = Self.captureRate / buffer.format.sampleRate
        guard let out = AVAudioPCMBuffer(pcmFormat: captureFormat, frameCapacity: AVAudioFrameCount(Double(buffer.frameLength) * ratio) + 16) else { return }
        var consumed = false
        var error: NSError?
        converter.convert(to: out, error: &error) { _, status in
            if consumed { status.pointee = .noDataNow; return nil }
            consumed = true; status.pointee = .haveData; return buffer
        }
        guard error == nil, out.frameLength > 0, let samples = out.int16ChannelData?.pointee else { return }
        let count = Int(out.frameLength)
        var peak: Int16 = 0
        for index in 0..<count { peak = max(peak, Int16(clamping: samples[index].magnitude)) }
        let muted = gate.withLock { () -> Bool in _micLevel = _muted ? 0 : Float(peak) / 32_767; return _muted }
        if muted { pending.append(Data(count: count * 2)) } else { pending.append(Data(bytes: samples, count: count * 2)) }
        let frameBytes = Self.frameSamples * 2
        while pending.count >= frameBytes {
            onFrame(pending.prefix(frameBytes))
            pending.removeFirst(frameBytes)
        }
    }

    /// Plays 24 kHz 16-bit mono PCM after whatever is already queued.
    @MainActor func play(_ pcm16: Data) {
        let count = pcm16.count / 2
        guard count > 0, let buffer = AVAudioPCMBuffer(pcmFormat: playbackFormat, frameCapacity: AVAudioFrameCount(count)), let channel = buffer.floatChannelData?.pointee else { return }
        buffer.frameLength = AVAudioFrameCount(count)
        var peak: Float = 0
        pcm16.withUnsafeBytes { raw in
            let samples = raw.bindMemory(to: Int16.self)
            for index in 0..<count { let value = Float(samples[index]) / 32_768; channel[index] = value; peak = max(peak, abs(value)) }
        }
        guard gate.withLock({ running }) else { return }
        let current = gate.withLock { () -> Int in scheduled += 1; _voiceLevel = peak; return playback }
        player.scheduleBuffer(buffer) { [weak self] in
            guard let self else { return }
            gate.withLock { if playback == current { scheduled -= 1 } }
        }
    }

    /// The person spoke over the voice: drop what was queued.
    @MainActor func interrupt() {
        player.stop()
        gate.withLock { scheduled = 0; playback += 1 }
        if gate.withLock({ running }), engine.isRunning { player.play() }
    }

    @MainActor private func stopObserving() {
        for observer in observers { NotificationCenter.default.removeObserver(observer) }
        observers = []
    }

    @MainActor func stop() {
        guard !stopped else { return }
        stopped = true
        stopObserving()
        halt()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}
