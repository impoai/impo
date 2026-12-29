import AVFoundation
import Foundation
import XCTest
@testable import Instant

@MainActor
final class ListeningVADTests: XCTestCase {
    func testLiveCaptureWritesNoPartForSilenceHumOrNoise() async throws {
        let root = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let hum: [Float] = (0..<(16_000 * 4)).map { (index: Int) -> Float in
            let phase: Double = 2 * Double.pi * 80 * Double(index) / 16_000
            return Float(0.1 * sin(phase))
        }
        let inputs: [(String, [Float])] = [
            ("silence", [Float](repeating: 0, count: 16_000 * 4)),
            ("hum", hum),
            ("noise", noise(count: 16_000 * 4)),
        ]
        for (name, samples) in inputs {
            let store = try ListeningStore(scope: "vad-" + name, root: root)
            let url = root.appendingPathComponent(name + ".wav")
            try write(samples, to: url)
            try await ListeningCapture(store: store) { _ in }.replay(url)
            XCTAssertTrue(try store.recordings().isEmpty, "\(name) must never become a part that is uploaded")
            XCTAssertTrue(try FileManager.default.contentsOfDirectory(atPath: store.directory.path).isEmpty, "\(name) never reaches disk")
        }
    }

    func testLiveCaptureWritesReadyPartsForSpeech() async throws {
        let root = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try ListeningStore(scope: "vad-speech", root: root)
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "speech-en", withExtension: "wav"))
        try await ListeningCapture(store: store) { _ in }.replay(fixture)
        let parts = try store.recordings()
        XCTAssertFalse(parts.isEmpty)
        XCTAssertTrue(parts.allSatisfy(\.ready))
        for part in parts { XCTAssertGreaterThan(try Data(contentsOf: store.audioURL(part.id)).count, 0) }
    }

    func testLiveCaptureKeepsSpeechInMetroNoise() async throws {
        let root = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        func read(_ name: String) throws -> [Float] {
            let file = try AVAudioFile(forReading: XCTUnwrap(Bundle(for: Self.self).url(forResource: name, withExtension: "wav")))
            let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: AVAudioFrameCount(file.length)))
            try file.read(into: buffer)
            return Array(UnsafeBufferPointer(start: buffer.floatChannelData![0], count: Int(buffer.frameLength)))
        }
        let speech = try read("speech-zh")
        let background = Array(try read("metro-30s").prefix(speech.count))
        let speechRMS = sqrt(speech.reduce(0.0) { $0 + Double($1 * $1) } / Double(speech.count))
        let noiseRMS = sqrt(background.reduce(0.0) { $0 + Double($1 * $1) } / Double(background.count))
        for snr in [10.0, 0.0, -5.0] {
            let scale = Float(speechRMS / (noiseRMS * pow(10, snr / 20)))
            let mixed = zip(speech, background).map { max(-1, min(1, $0 + $1 * scale)) }
            let store = try ListeningStore(scope: "vad-metro-\(snr)", root: root)
            let url = root.appendingPathComponent("metro-\(snr).wav")
            try write(mixed, to: url)
            try await ListeningCapture(store: store) { _ in }.replay(url)
            XCTAssertFalse(try store.recordings().isEmpty, "Chinese speech mixed with metro at \(snr) dB")
        }
    }

    private func temporaryDirectory() -> URL {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try! FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        return root
    }

    private func noise(count: Int) -> [Float] {
        var state: UInt64 = 42
        return (0..<count).map { _ in
            state = state &* 6364136223846793005 &+ 1
            return (Float(state >> 40) / Float(1 << 24) * 2 - 1) * 0.1
        }
    }

    private func write(_ samples: [Float], to url: URL) throws {
        let format = AVAudioFormat(standardFormatWithSampleRate: 16_000, channels: 1)!
        let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(samples.count))!
        buffer.frameLength = AVAudioFrameCount(samples.count)
        samples.withUnsafeBufferPointer { buffer.floatChannelData![0].update(from: $0.baseAddress!, count: samples.count) }
        let file = try AVAudioFile(forWriting: url, settings: format.settings)
        try file.write(from: buffer)
    }
}
