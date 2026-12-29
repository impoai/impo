// Rewind on this Mac: what plays on the machine (ScreenCaptureKit's audio stream, macOS 13 and
// later — the same Screen Recording grant the screenshots use) mixed with the microphone, written
// as numbered AAC parts the shell uploads as Rewind batches (contracts/echo-sessions.md, Sources:
// `desktop`). Headphones change nothing: the system stream is the mix sent to the output device,
// so a meeting heard in AirPods is recorded as it is heard, and the microphone adds the person.
//
// Routes (Service.swift): POST /audio/start { directory, part_seconds?, microphone? } starts a
// recording into `directory`; GET /audio/status lists the finished parts and the capture's health;
// POST /audio/stop finishes the last part. A part is `part-<sequence>-<startMs>-<endMs>.m4a`
// (16 kHz mono AAC at 24 kbit/s, as the iPhone writes them); the shell reads the capture range
// from the name, uploads the bytes and deletes the file, so the recorder keeps no list the shell
// depends on and a shell that restarts finds the parts on disk.
//
// Clocks: the microphone's hardware clock paces the mix when the microphone is on (system audio
// waits in a FIFO and is drained frame for frame; silence from ScreenCaptureKit may be no buffers
// at all, so the system stream cannot be the clock while a microphone runs). Without a microphone
// the system stream paces the mix. A FIFO that runs more than three seconds ahead (drift, a
// stalled source) is cut back to one second; a FIFO that runs dry contributes zeros.

import AVFoundation
import CoreAudio
import CoreMedia
import Foundation
import ScreenCaptureKit

final class AudioRecorder: NSObject {
    static let shared = AudioRecorder()
    /// The mix: Float32, 16 kHz, mono — what the parts are encoded from.
    static let format = AVAudioFormat(standardFormatWithSampleRate: 16_000, channels: 1)!
    static let sampleRate = 16_000.0

    enum Failure: Error, CustomStringConvertible {
        case message(String)
        var description: String {
            switch self { case .message(let text): return text }
        }
    }

    struct Part {
        let sequence: Int
        let url: URL
        let startedAt: Date
        let endedAt: Date
        let bytes: Int

        var json: [String: Any] {
            [
                "sequence": sequence,
                "file": url.path,
                "started_at": AudioRecorder.iso.string(from: startedAt),
                "ended_at": AudioRecorder.iso.string(from: endedAt),
                "bytes": bytes,
            ]
        }
    }

    private enum Clock { case microphone, system }

    static let iso: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter
    }()

    /// Everything below is read and written on this queue only (the HTTP routes hop on with `sync`).
    private let queue = DispatchQueue(label: "ai.impo.desktop.computer-use.audio", qos: .userInitiated)
    private var running = false
    private var directory: URL?
    private var pending: URL?
    private var partFrames: AVAudioFramePosition = 16_000 * 60
    private var clock: Clock = .system
    // sources
    private var stream: SCStream?
    private var systemState = "off"
    private var systemConverter: AVAudioConverter?
    private var engine: AVAudioEngine?
    private var microphoneState = "off"
    private var microphoneConverter: AVAudioConverter?
    private var microphoneWanted = false
    private var microphoneSince = Date()
    private var ticksWithoutSource = 0
    private var microphoneRetryAt = Date()
    private var microphoneAttempts = 0
    private var microphoneQuiet = false
    private var microphoneRestart: DispatchWorkItem?
    private var watch: DispatchSourceTimer?
    // the mix
    private var systemFIFO: [Float] = []
    private var level: Float = 0
    private var lastAudioAt: Date?
    private var lastSystemAt: Date?
    private var lastMicrophoneAt: Date?
    // the parts
    private var file: AVAudioFile?
    private var fileFrames: AVAudioFramePosition = 0
    private var fileStartedAt: Date?
    private var sequence = 0
    private var parts: [Part] = []
    private var error = ""

    private override init() {
        super.init()
        NotificationCenter.default.addObserver(forName: .AVAudioEngineConfigurationChange, object: nil, queue: nil) { [weak self] note in
            guard let self = self, let changed = note.object as? AVAudioEngine else { return }
            self.queue.async { self.engineChanged(changed) }
        }
        var defaultInput = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDefaultInputDevice,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain)
        AudioObjectAddPropertyListenerBlock(AudioObjectID(kAudioObjectSystemObject), &defaultInput, queue) { [weak self] _, _ in
            self?.restartMicrophone()
        }
    }


    /// Starts a recording into `directory` (made if needed, emptied of earlier parts); `microphone`
    /// false records the system stream alone. Throws when neither source could start.
    func start(directory: URL, partSeconds: Double, microphone: Bool) throws {
        try queue.sync {
            if running { throw Failure.message("a recording is already running; stop it first") }
            let manager = FileManager.default
            let pendingDirectory = directory.appendingPathComponent("pending", isDirectory: true)
            try manager.createDirectory(at: pendingDirectory, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
            for item in (try? manager.contentsOfDirectory(at: pendingDirectory, includingPropertiesForKeys: nil)) ?? [] {
                try? manager.removeItem(at: item)
            }
            self.directory = directory
            self.pending = pendingDirectory
            partFrames = AVAudioFramePosition((max(10, min(300, partSeconds)) * AudioRecorder.sampleRate).rounded())
            systemFIFO = []
            level = 0
            lastAudioAt = nil
            lastSystemAt = nil
            lastMicrophoneAt = nil
            file = nil
            fileFrames = 0
            fileStartedAt = nil
            sequence = 0
            parts = []
            error = ""
            running = true
            microphoneWanted = microphone
            ticksWithoutSource = 0
            microphoneAttempts = 0
            microphoneQuiet = false
            var microphoneFailure = ""
            if microphone {
                do {
                    try startMicrophone()
                    microphoneState = "on"
                } catch {
                    microphoneFailure = "\(error)"
                    loseMicrophone(microphoneFailure)
                }
            } else {
                microphoneState = "off"
            }
            var systemFailure = ""
            do {
                try startSystem()
                systemState = "on"
            } catch {
                systemFailure = "\(error)"
                systemState = "error: \(error)"
            }
            clock = microphoneState == "on" ? .microphone : .system
            if microphoneState != "on" && systemState != "on" {
                running = false
                stopSources()
                throw Failure.message("no audio source: system audio — \(systemFailure); microphone — \(microphone ? microphoneFailure : "off")")
            }
            if microphone { startWatch() }
        }
    }

    /// Ends the recording: the last part is finished and listed. Quiet when nothing runs.
    func stop() {
        queue.sync {
            guard running else { return }
            running = false
            stopSources()
            closePart()
            systemState = "off"
            microphoneState = "off"
        }
    }

    func status() -> [String: Any] {
        queue.sync {
            let manager = FileManager.default
            // only the parts still on disk: the shell deletes each one after its receipt
            parts = parts.filter { manager.fileExists(atPath: $0.url.path) }
            let heard = lastAudioAt.map { Date().timeIntervalSince($0) < 2 } ?? false
            var body: [String: Any] = [
                "recording": running,
                "parts": parts.map { $0.json },
                "sequence": sequence,
                "level": heard ? Double(level) : 0,
                "system_audio": systemState,
                "microphone": microphoneState,
                "error": error,
            ]
            if let directory = directory { body["directory"] = directory.path }
            if let at = lastAudioAt { body["last_audio_at"] = AudioRecorder.iso.string(from: at) }
            if let at = lastSystemAt { body["last_system_audio_at"] = AudioRecorder.iso.string(from: at) }
            if let at = lastMicrophoneAt { body["last_microphone_audio_at"] = AudioRecorder.iso.string(from: at) }
            return body
        }
    }


    private func startSystem() throws {
        guard #available(macOS 13.0, *) else {
            throw Failure.message("system audio capture needs macOS 13 or later")
        }
        if Permissions.screenState() == .denied {
            throw Failure.message("Screen Recording is off for Impo Computer Use")
        }
        let content = try AudioRecorder.shareableContent()
        guard let display = content.displays.first(where: { $0.displayID == CGMainDisplayID() }) ?? content.displays.first else {
            throw Failure.message("ScreenCaptureKit lists no display")
        }
        let filter = SCContentFilter(display: display, excludingWindows: [])
        let configuration = SCStreamConfiguration()
        configuration.capturesAudio = true
        configuration.excludesCurrentProcessAudio = true
        configuration.sampleRate = Int(AudioRecorder.sampleRate)
        configuration.channelCount = 1
        // the stream must carry a picture; the smallest and slowest one, with no output attached
        configuration.width = 2
        configuration.height = 2
        configuration.minimumFrameInterval = CMTime(value: 1, timescale: 1)
        configuration.showsCursor = false
        let stream = SCStream(filter: filter, configuration: configuration, delegate: self)
        try stream.addStreamOutput(self, type: .audio, sampleHandlerQueue: queue)
        let handoff = Handoff<Void>()
        let done = DispatchSemaphore(value: 0)
        stream.startCapture { error in
            handoff.result = error.map { .failure($0) } ?? .success(())
            done.signal()
        }
        guard done.wait(timeout: .now() + .seconds(10)) == .success, let result = handoff.result else {
            throw Failure.message("ScreenCaptureKit did not start the audio stream within 10 s")
        }
        do {
            try result.get()
        } catch {
            throw Failure.message(ScreenCapture.describe(error))
        }
        self.stream = stream
    }

    @available(macOS 13.0, *)
    private static func shareableContent() throws -> SCShareableContent {
        let handoff = Handoff<SCShareableContent>()
        let done = DispatchSemaphore(value: 0)
        SCShareableContent.getExcludingDesktopWindows(true, onScreenWindowsOnly: true) { content, error in
            if let content = content {
                handoff.result = .success(content)
            } else {
                handoff.result = .failure(error ?? Failure.message("ScreenCaptureKit returned neither content nor an error"))
            }
            done.signal()
        }
        guard done.wait(timeout: .now() + .seconds(10)) == .success, let result = handoff.result else {
            throw Failure.message("ScreenCaptureKit did not list the shareable content within 10 s")
        }
        do {
            return try result.get()
        } catch {
            throw Failure.message(ScreenCapture.describe(error))
        }
    }


    private func startMicrophone() throws {
        guard Permissions.microphoneState() == .granted else {
            throw Failure.message("the microphone is not granted to Impo Computer Use")
        }
        let engine = AVAudioEngine()
        let input = engine.inputNode
        let format = input.outputFormat(forBus: 0)
        guard format.sampleRate > 0, format.channelCount > 0 else {
            throw Failure.message("no microphone input device")
        }
        guard let converter = AVAudioConverter(from: format, to: AudioRecorder.format) else {
            throw Failure.message("the microphone format \(format) cannot be converted")
        }
        input.installTap(onBus: 0, bufferSize: 1_024, format: nil) { [weak self, weak engine] buffer, _ in
            guard let self = self, let engine = engine, let copy = AudioRecorder.copy(buffer) else { return }
            self.queue.async {
                if self.engine === engine { self.receiveMicrophone(copy) }
            }
        }
        engine.prepare()
        do {
            try engine.start()
        } catch {
            input.removeTap(onBus: 0)
            throw Failure.message("the microphone engine did not start: \(error.localizedDescription)")
        }
        microphoneConverter = converter
        microphoneSince = Date()
        self.engine = engine
    }

    private func closeMicrophone() {
        guard let engine = engine else { return }
        self.engine = nil
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        microphoneConverter = nil
    }

    private func engineChanged(_ changed: AVAudioEngine) {
        guard running, changed === engine else { return }
        if changed.isRunning && changed.inputNode.outputFormat(forBus: 0) == microphoneConverter?.inputFormat { return }
        restartMicrophone()
    }

    private func restartMicrophone() {
        guard running, microphoneWanted else { return }
        paceWithSystem()
        guard running else { return }
        if microphoneRestart == nil { microphoneAttempts += 1 }
        if microphoneAttempts > 3 { microphoneState = "error: the input device keeps changing" }
        microphoneRestart?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self = self else { return }
            self.microphoneRestart = nil
            self.reopenMicrophone()
        }
        microphoneRestart = work
        queue.asyncAfter(deadline: .now() + min(8, 0.125 * pow(2, Double(microphoneAttempts))), execute: work)
    }

    private func reopenMicrophone() {
        guard running, microphoneWanted else { return }
        closeMicrophone()
        do {
            try startMicrophone()
        } catch {
            loseMicrophone("\(error)")
        }
    }

    private func loseMicrophone(_ reason: String) {
        closeMicrophone()
        paceWithSystem()
        guard running else { return }
        microphoneState = "error: \(reason)"
        microphoneQuiet = false
        microphoneRetryAt = Date().addingTimeInterval(min(10, Double(microphoneAttempts * microphoneAttempts)))
        microphoneAttempts += 1
    }

    private func paceWithSystem() {
        clock = .system
        guard !systemFIFO.isEmpty else { return }
        let waiting = systemFIFO
        systemFIFO = []
        mix(waiting)
    }

    private func startWatch() {
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + .milliseconds(500), repeating: .milliseconds(500))
        timer.setEventHandler { [weak self] in self?.checkMicrophone() }
        watch = timer
        timer.resume()
    }

    private func checkMicrophone() {
        guard running, microphoneWanted, microphoneRestart == nil else { return }
        ticksWithoutSource = systemState == "on" || microphoneState == "on" ? 0 : ticksWithoutSource + 1
        if ticksWithoutSource > 20 { return endWithoutSource("no audio source is left: \(microphoneState)") }
        let now = Date()
        if engine == nil {
            if now >= microphoneRetryAt { reopenMicrophone() }
        } else if now.timeIntervalSince(max(microphoneSince, lastMicrophoneAt ?? microphoneSince)) > 1.5 {
            if microphoneQuiet { loseMicrophone("no audio arrives from the microphone") } else { microphoneQuiet = true }
        } else {
            microphoneQuiet = false
        }
    }

    private func closePartAfterGap() {
        if microphoneWanted, let at = lastAudioAt, Date().timeIntervalSince(at) > 4 { closePart() }
    }

    private func endWithoutSource(_ message: String) {
        closePart()
        if running { fail(message) }
    }

    private func stopSources() {
        watch?.cancel()
        watch = nil
        microphoneRestart?.cancel()
        microphoneRestart = nil
        microphoneWanted = false
        closeMicrophone()
        if let stream = stream {
            let done = DispatchSemaphore(value: 0)
            stream.stopCapture { _ in done.signal() }
            _ = done.wait(timeout: .now() + .seconds(5))
            self.stream = nil
        }
        systemConverter = nil
    }


    private func receiveMicrophone(_ buffer: AVAudioPCMBuffer) {
        guard running else { return }
        if microphoneConverter?.inputFormat != buffer.format {
            microphoneConverter = AVAudioConverter(from: buffer.format, to: AudioRecorder.format)
        }
        guard let converter = microphoneConverter else { return }
        let samples = AudioRecorder.convert(buffer, with: converter)
        guard !samples.isEmpty else { return }
        lastMicrophoneAt = Date()
        if microphoneRestart != nil { return }
        microphoneState = "on"
        if Date().timeIntervalSince(microphoneSince) > 3 { microphoneAttempts = 0 }
        clock = .microphone
        closePartAfterGap()
        mix(samples)
    }

    private func receiveSystem(_ buffer: AVAudioPCMBuffer) {
        guard running else { return }
        if systemConverter == nil || systemConverter?.inputFormat != buffer.format {
            systemConverter = AVAudioConverter(from: buffer.format, to: AudioRecorder.format)
        }
        guard let converter = systemConverter else { return }
        let samples = AudioRecorder.convert(buffer, with: converter)
        guard !samples.isEmpty else { return }
        lastSystemAt = Date()
        if clock == .system {
            closePartAfterGap()
            mix(samples)
        } else {
            systemFIFO.append(contentsOf: samples)
            let ceiling = Int(AudioRecorder.sampleRate * 3), floor = Int(AudioRecorder.sampleRate)
            if systemFIFO.count > ceiling { systemFIFO.removeFirst(systemFIFO.count - floor) }
        }
    }

    /// The pacing source's samples plus as many of the other's as are waiting; zeros where it ran dry.
    private func mix(_ pacing: [Float]) {
        var mixed = pacing
        let available = min(systemFIFO.count, mixed.count)
        if available > 0 {
            for index in 0..<available { mixed[index] += systemFIFO[index] }
            systemFIFO.removeFirst(available)
        }
        var energy: Float = 0
        for index in mixed.indices {
            let sample = max(-1, min(1, mixed[index]))
            mixed[index] = sample
            energy += sample * sample
        }
        level = min(1, (energy / Float(max(1, mixed.count))).squareRoot() * 4)
        lastAudioAt = Date()
        write(mixed)
    }


    private func write(_ samples: [Float]) {
        var offset = 0
        while offset < samples.count && running {
            if file == nil { openPart() }
            guard let file = file else { return }
            let room = Int(partFrames - fileFrames)
            let count = min(room, samples.count - offset)
            guard count > 0, let buffer = AVAudioPCMBuffer(pcmFormat: AudioRecorder.format, frameCapacity: AVAudioFrameCount(count)) else { return }
            buffer.frameLength = AVAudioFrameCount(count)
            samples.withUnsafeBufferPointer { source in
                buffer.floatChannelData![0].update(from: source.baseAddress! + offset, count: count)
            }
            do {
                try file.write(from: buffer)
            } catch {
                fail("could not write the audio part: \(error.localizedDescription)")
                return
            }
            fileFrames += AVAudioFramePosition(count)
            offset += count
            if fileFrames >= partFrames { closePart() }
        }
    }

    private func openPart() {
        guard let pending = pending else { return }
        let url = pending.appendingPathComponent("part-\(sequence + 1).m4a")
        try? FileManager.default.removeItem(at: url)
        do {
            // the iPhone's settings (ListeningSegmentWriter.swift): AAC, 16 kHz, mono, 24 kbit/s
            file = try AVAudioFile(forWriting: url, settings: [
                AVFormatIDKey: kAudioFormatMPEG4AAC,
                AVSampleRateKey: AudioRecorder.sampleRate,
                AVNumberOfChannelsKey: 1,
                AVEncoderBitRateKey: 24_000,
            ])
            fileFrames = 0
            // continuous parts: the next starts where the last ended, as the clock sees it
            let now = Date()
            fileStartedAt = parts.last.map { max($0.endedAt, now.addingTimeInterval(-1)) } ?? now
            sequence += 1
        } catch {
            fail("could not open an audio part: \(error.localizedDescription)")
        }
    }

    private func closePart() {
        guard let file = file, let directory = directory, let startedAt = fileStartedAt else { return }
        let source = file.url
        let frames = fileFrames
        self.file = nil  // closes and finalises the container
        fileFrames = 0
        fileStartedAt = nil
        guard frames > 0 else {
            try? FileManager.default.removeItem(at: source)
            return
        }
        let endedAt = startedAt.addingTimeInterval(Double(frames) / AudioRecorder.sampleRate)
        let name = "part-\(sequence)-\(Int(startedAt.timeIntervalSince1970 * 1000))-\(Int(endedAt.timeIntervalSince1970 * 1000)).m4a"
        let target = directory.appendingPathComponent(name)
        do {
            try? FileManager.default.removeItem(at: target)
            try FileManager.default.moveItem(at: source, to: target)
            let bytes = (try? target.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            parts.append(Part(sequence: sequence, url: target, startedAt: startedAt, endedAt: endedAt, bytes: bytes))
        } catch {
            fail("could not finish an audio part: \(error.localizedDescription)")
        }
    }

    private func fail(_ message: String) {
        error = message
        running = false
        stopSources()
        file = nil
        systemState = "off"
        microphoneState = "off"
    }


    /// The tap's buffer belongs to the engine; the mix works on a copy of it.
    private static func copy(_ buffer: AVAudioPCMBuffer) -> AVAudioPCMBuffer? {
        guard let copy = AVAudioPCMBuffer(pcmFormat: buffer.format, frameCapacity: buffer.frameLength) else { return nil }
        copy.frameLength = buffer.frameLength
        let source = UnsafeMutableAudioBufferListPointer(UnsafeMutablePointer(mutating: buffer.audioBufferList))
        let target = UnsafeMutableAudioBufferListPointer(copy.mutableAudioBufferList)
        for index in 0..<min(source.count, target.count) {
            guard let from = source[index].mData, let to = target[index].mData else { continue }
            memcpy(to, from, Int(source[index].mDataByteSize))
        }
        return copy
    }

    /// One buffer through a streaming converter (rate and channel count) to the mix format.
    private static func convert(_ buffer: AVAudioPCMBuffer, with converter: AVAudioConverter) -> [Float] {
        let ratio = AudioRecorder.sampleRate / buffer.format.sampleRate
        let capacity = AVAudioFrameCount((Double(buffer.frameLength) * ratio).rounded(.up)) + 64
        guard let output = AVAudioPCMBuffer(pcmFormat: AudioRecorder.format, frameCapacity: capacity) else { return [] }
        var consumed = false
        var error: NSError?
        let status = converter.convert(to: output, error: &error) { _, outStatus in
            if consumed {
                outStatus.pointee = .noDataNow
                return nil
            }
            consumed = true
            outStatus.pointee = .haveData
            return buffer
        }
        guard status != .error, let data = output.floatChannelData, output.frameLength > 0 else { return [] }
        return Array(UnsafeBufferPointer(start: data[0], count: Int(output.frameLength)))
    }
}

extension AudioRecorder: SCStreamOutput, SCStreamDelegate {
    func stream(_ stream: SCStream, didOutputSampleBuffer sampleBuffer: CMSampleBuffer, of type: SCStreamOutputType) {
        guard #available(macOS 13.0, *), type == .audio, sampleBuffer.isValid,
              let description = CMSampleBufferGetFormatDescription(sampleBuffer) else { return }
        let frames = CMSampleBufferGetNumSamples(sampleBuffer)
        guard frames > 0 else { return }
        let format = AVAudioFormat(cmAudioFormatDescription: description)
        guard let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(frames)) else { return }
        buffer.frameLength = AVAudioFrameCount(frames)
        let status = CMSampleBufferCopyPCMDataIntoAudioBufferList(sampleBuffer, at: 0, frameCount: Int32(frames), into: buffer.mutableAudioBufferList)
        guard status == noErr else { return }
        // already on `queue`: it is the sample handler queue
        receiveSystem(buffer)
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        queue.async {
            guard self.running else { return }
            self.systemState = "error: \(ScreenCapture.describe(error))"
            self.stream = nil
            if !self.microphoneWanted {
                self.endWithoutSource("the system audio stream stopped: \(ScreenCapture.describe(error))")
            }
        }
    }
}

/// A result handed from a framework's queue back to the waiting route.
private final class Handoff<T>: @unchecked Sendable {
    var result: Result<T, Error>?
}
