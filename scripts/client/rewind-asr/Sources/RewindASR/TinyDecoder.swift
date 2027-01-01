import AVFoundation
import CTinyASR
import Foundation

/// Serial use by TinySpeech. A file decoder runs a single full-context pass.
final class TinyDecoder {
    typealias Failure = TinySpeech.Failure
    let key: String
    private let model: OpaquePointer

    init(key: String, file: URL, vad: URL) throws {
        var error = [CChar](repeating: 0, count: 512)
        guard let model = tinyasr_load_file(file.path, vad.path, &error, error.count) else { throw Failure.invalid }
        self.model = model
        self.key = key
    }

    deinit { tinyasr_free(model) }

    private struct Word: Decodable {
        let text: String
        let start: Double
        let end: Double
        let join: Bool?
    }

    private func drain(_ decoder: OpaquePointer, into lines: inout [TinySpeech.Line]) throws {
        while let json = tinyasr_file_next(decoder) {
            try Task.checkCancellation()
            let bytes = Data(bytes: json, count: strlen(json))
            let words = try JSONDecoder().decode([Word].self, from: bytes)
            guard let first = words.first, let last = words.last else { continue }
            guard first.start.isFinite, last.end.isFinite, first.start >= 0,
                  last.end >= first.start, last.end < 86_400 else { throw Failure.decode }
            var text = ""
            for word in words {
                if !text.isEmpty && word.join != true && !text.hasSuffix("\n") { text += " " }
                text += word.text
            }
            text = text.trimmingCharacters(in: .whitespacesAndNewlines)
            if !text.isEmpty {
                lines.append(TinySpeech.Line(startMs: Int(first.start * 1000),
                                             endMs: Int(last.end * 1000), text: text))
            }
        }
    }

    // AVAudioConverter calls its input block synchronously on this decoder's thread.
    private final class Reader: @unchecked Sendable {
        let file: AVAudioFile
        var failure: Error?

        init(_ url: URL) throws { file = try AVAudioFile(forReading: url) }

        func read(_ requested: AVAudioPacketCount, _ status: UnsafeMutablePointer<AVAudioConverterInputStatus>) -> AVAudioBuffer? {
            status.pointee = .endOfStream
            guard failure == nil else { return nil }
            do {
                let position = file.framePosition
                let length = file.length
                guard position >= 0, position <= length else { throw Failure.decode }
                guard position < length else { return nil }
                let count = min(8192, requested, AVAudioFrameCount(clamping: length - position))
                guard count > 0,
                      let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: count)
                else { throw Failure.decode }
                try file.read(into: buffer, frameCount: count)
                guard buffer.frameLength > 0 else { throw Failure.decode }
                status.pointee = .haveData
                return buffer
            } catch {
                failure = error
                return nil
            }
        }
    }

    func decode(_ url: URL, language: String) throws -> [TinySpeech.Line] {
        let source = try Reader(url)
        guard source.file.length > 0,
              let target = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 16000, channels: 1, interleaved: false),
              let converter = AVAudioConverter(from: source.file.processingFormat, to: target),
              let pcm = AVAudioPCMBuffer(pcmFormat: target, frameCapacity: 8192) else { throw Failure.decode }
        var error = [CChar](repeating: 0, count: 512)
        guard let decoder = tinyasr_file_new(model, language, 0, &error, error.count) else { throw Failure.decode }
        defer { tinyasr_file_free(decoder) }
        var lines = [TinySpeech.Line]()
        var samples = 0
        while true {
            try Task.checkCancellation()
            var issue: NSError?
            pcm.frameLength = 0
            let status = converter.convert(to: pcm, error: &issue) { n, state in source.read(n, state) }
            if let failure = source.failure { throw failure }
            if let issue { throw issue }
            guard status != .error, let data = pcm.floatChannelData else { throw Failure.decode }
            let n = Int(pcm.frameLength)
            if n > 0 {
                samples += n
                tinyasr_file_push(decoder, data[0], n)
                try drain(decoder, into: &lines)
            }
            if status == .endOfStream { break }
            guard n > 0 else { throw Failure.decode }
        }
        guard samples > 0 else { throw Failure.decode }
        tinyasr_file_finish(decoder)
        try drain(decoder, into: &lines)
        return lines
    }
}
