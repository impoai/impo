import AVFoundation
import Foundation

enum RewindFiles {
    enum Failure: Error { case invalid, space }

    static func directory(_ path: String) throws -> URL {
        guard let token = argument("--token-file") else { throw Failure.invalid }
        let root = URL(fileURLWithPath: token).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("rewind/v2", isDirectory: true)
        let url = URL(fileURLWithPath: path, isDirectory: true)
        let owner = url.deletingLastPathComponent()
        guard url.path == path, url.resolvingSymlinksInPath().path == path,
              owner.deletingLastPathComponent().path == root.path,
              owner.lastPathComponent.range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil,
              UUID(uuidString: url.lastPathComponent)?.uuidString.lowercased() == url.lastPathComponent,
              try url.resourceValues(forKeys: [.isDirectoryKey]).isDirectory == true else { throw Failure.invalid }
        return url
    }

    static func audio(_ path: String) throws -> URL {
        let url = URL(fileURLWithPath: path)
        _ = try directory(url.deletingLastPathComponent().path)
        guard url.path == path, url.lastPathComponent.range(of: "^part-[0-9]+-[0-9]+-[0-9]+\\.m4a$", options: .regularExpression) != nil,
              url.resolvingSymlinksInPath().path == path,
              try url.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile == true,
              try url.resourceValues(forKeys: [.linkCountKey]).linkCount == 1 else { throw Failure.invalid }
        return url
    }

    static func pending(_ directory: URL) throws -> URL {
        let url = directory.appendingPathComponent("pending", isDirectory: true)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
        guard url.resolvingSymlinksInPath().path == url.path else { throw Failure.invalid }
        return url
    }

    static func checkSpace(_ directory: URL) throws {
        let free = try FileManager.default.attributesOfFileSystem(forPath: directory.path)[.systemFreeSize] as? NSNumber
        guard let free, free.int64Value > 128 * 1024 * 1024 else { throw Failure.space }
    }

    static func recover(_ directory: URL) throws {
        let pending = directory.appendingPathComponent("pending", isDirectory: true)
        guard FileManager.default.fileExists(atPath: pending.path) else { return }
        guard pending.resolvingSymlinksInPath().path == pending.path else { throw Failure.invalid }
        let files = try FileManager.default.contentsOfDirectory(at: pending, includingPropertiesForKeys: nil)
        for url in files where url.pathExtension == "pcm" {
            _ = try seal(url)
        }
        for url in files where url.pathExtension == "m4a" && UUID(uuidString: url.deletingPathExtension().lastPathComponent) != nil {
            try? FileManager.default.removeItem(at: url)
        }
    }

    static func seal(_ source: URL) throws -> Date? {
        let fields = source.deletingPathExtension().lastPathComponent.split(separator: "-")
        guard fields.count == 2, let sequence = Int(fields[0]), sequence > 0, let start = Int64(fields[1]), start > 0, start < 8_640_000_000_000_000,
              source.resolvingSymlinksInPath().path == source.path,
              try source.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile == true,
              try source.resourceValues(forKeys: [.linkCountKey]).linkCount == 1,
              let bytes = try source.resourceValues(forKeys: [.fileSizeKey]).fileSize, bytes <= 300 * 16_000 * 4 else { throw Failure.invalid }
        let manager = FileManager.default
        let frames = bytes / MemoryLayout<Float>.size
        guard frames > 0 else { try manager.removeItem(at: source); return nil }
        let end = start + max(1, Int64(frames) / 16)
        let directory = source.deletingLastPathComponent().deletingLastPathComponent()
        let target = directory.appendingPathComponent("part-\(sequence)-\(start)-\(end).m4a")
        if !manager.fileExists(atPath: target.path) {
            let data = try Data(contentsOf: source)
            guard let buffer = AVAudioPCMBuffer(pcmFormat: AudioRecorder.format, frameCapacity: AVAudioFrameCount(frames)),
                  let channel = buffer.floatChannelData?[0], data.count == bytes else { throw Failure.invalid }
            buffer.frameLength = AVAudioFrameCount(frames)
            _ = data.copyBytes(to: UnsafeMutableRawBufferPointer(start: channel, count: frames * 4))
            let temporary = source.deletingLastPathComponent().appendingPathComponent(UUID().uuidString + ".m4a")
            defer { try? manager.removeItem(at: temporary) }
            try autoreleasepool {
                let file = try AVAudioFile(forWriting: temporary, settings: [
                    AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: AudioRecorder.sampleRate,
                    AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 24_000,
                ])
                try file.write(from: buffer)
            }
            let handle = try FileHandle(forWritingTo: temporary)
            try handle.synchronize()
            try handle.close()
            let encoded = try AVAudioFile(forReading: temporary)
            guard encoded.length >= AVAudioFramePosition(frames) else { throw Failure.invalid }
            try manager.moveItem(at: temporary, to: target)
        }
        guard try AVAudioFile(forReading: audio(target.path)).length >= AVAudioFramePosition(frames) else { throw Failure.invalid }
        try manager.removeItem(at: source)
        return Date(timeIntervalSince1970: Double(end) / 1000)
    }
}
