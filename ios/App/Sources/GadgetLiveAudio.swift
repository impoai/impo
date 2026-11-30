import AVFoundation
import Foundation

/// Microphone in, voice out, for a gadget's Live. 16 kHz 16-bit frames of 40 ms
/// leave continuously (silence too, or the brain never hears a turn end) and
/// 24 kHz 16-bit audio from the brain is queued back to back on a player node.
/// The voice-chat session mode gives the system's own processing; echo towards the brain is gated on the gateway.
final class GadgetLiveAudio: @unchecked Sendable {
    static let captureRate = 16_000.0
    static let playbackRate = 24_000.0
    private static let frameSamples = 640   // 40 ms at 16 kHz

    private let engine = AVAudioEngine()
    private let player = AVAudioPlayerNode()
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
    private let onFrame: @Sendable (Data) -> Void

    init(onFrame: @escaping @Sendable (Data) -> Void) { self.onFrame = onFrame }

    var muted: Bool {
        get { gate.withLock { _muted } }
        set { gate.withLock { _muted = newValue } }
    }
    /// Microphone level 0...1 for the animation; 0 while muted.
    var micLevel: Float { gate.withLock { _micLevel } }
    /// Voice output level 0...1 while the brain's audio plays.
    var voiceLevel: Float { gate.withLock { scheduled > 0 ? _voiceLevel : 0 } }
    var isSpeaking: Bool { gate.withLock { scheduled > 0 } }

    func start() throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playAndRecord, mode: .voiceChat, options: [.defaultToSpeaker, .allowBluetoothA2DP, .allowBluetoothHFP])
        try session.setActive(true)
        // No engine voice processing here: build 151 enabled it and the phone went silent. Echo is handled
        // on the gateway instead, which mutes the microphone towards the brain while the voice plays.
        engine.attach(player)
        engine.connect(player, to: engine.mainMixerNode, format: playbackFormat)
        let input = engine.inputNode
        let inputFormat = input.outputFormat(forBus: 0)
        guard inputFormat.sampleRate > 0, inputFormat.channelCount > 0, let converter = AVAudioConverter(from: inputFormat, to: captureFormat) else {
            throw NSError(domain: "GadgetLiveAudio", code: 1, userInfo: [NSLocalizedDescriptionKey: "No microphone route"])
        }
        self.converter = converter
        gate.withLock { running = true }
        input.installTap(onBus: 0, bufferSize: 1_024, format: inputFormat) { [weak self] buffer, _ in
            guard let self, let copy = AVAudioPCMBuffer(pcmFormat: buffer.format, frameCapacity: buffer.frameLength) else { return }
            copy.frameLength = buffer.frameLength
            memcpy(copy.mutableAudioBufferList.pointee.mBuffers.mData, buffer.audioBufferList.pointee.mBuffers.mData, Int(buffer.audioBufferList.pointee.mBuffers.mDataByteSize))
            if buffer.format.channelCount > 1, let from = buffer.floatChannelData, let to = copy.floatChannelData {
                for channel in 1..<Int(buffer.format.channelCount) { memcpy(to[channel], from[channel], Int(buffer.frameLength) * MemoryLayout<Float>.size) }
            }
            self.queue.async { self.capture(copy) }
        }
        engine.prepare()
        try engine.start()
        player.play()
    }

    private func capture(_ buffer: AVAudioPCMBuffer) {
        guard gate.withLock({ running }), let converter else { return }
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
        for index in 0..<count { peak = max(peak, abs(samples[index])) }
        let muted = gate.withLock { () -> Bool in _micLevel = _muted ? 0 : Float(peak) / 32_767; return _muted }
        if muted { pending.append(Data(count: count * 2)) } else { pending.append(Data(bytes: samples, count: count * 2)) }
        let frameBytes = Self.frameSamples * 2
        while pending.count >= frameBytes {
            onFrame(pending.prefix(frameBytes))
            pending.removeFirst(frameBytes)
        }
    }

    /// Plays 24 kHz 16-bit mono PCM after whatever is already queued.
    func play(_ pcm16: Data) {
        let count = pcm16.count / 2
        guard count > 0, let buffer = AVAudioPCMBuffer(pcmFormat: playbackFormat, frameCapacity: AVAudioFrameCount(count)), let channel = buffer.floatChannelData?.pointee else { return }
        buffer.frameLength = AVAudioFrameCount(count)
        var peak: Float = 0
        pcm16.withUnsafeBytes { raw in
            let samples = raw.bindMemory(to: Int16.self)
            for index in 0..<count { let value = Float(samples[index]) / 32_768; channel[index] = value; peak = max(peak, abs(value)) }
        }
        gate.withLock { scheduled += 1; _voiceLevel = peak }
        player.scheduleBuffer(buffer) { [weak self] in self?.gate.withLock { self?.scheduled -= 1 } }
    }

    /// The person spoke over the voice: drop what was queued.
    func interrupt() {
        player.stop()
        gate.withLock { scheduled = 0 }
        if gate.withLock({ running }) { player.play() }
    }

    func stop() {
        gate.withLock { running = false; scheduled = 0 }
        player.stop()
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}
