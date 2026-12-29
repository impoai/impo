import AVFoundation
import AVKit
import CoreTransferable
import InstantClient
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

final class MovieLoad: @unchecked Sendable {
    private let lock = NSLock()
    private var waiting: CheckedContinuation<URL, Error>?
    private var progress: Progress?
    private var cancelled = false

    var fraction: Double { lock.withLock { progress?.fractionCompleted ?? 0 } }

    func url(_ item: PhotosPickerItem) async throws -> URL {
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<URL, Error>) in
                let stopped = lock.withLock { () -> Bool in
                    if !cancelled { waiting = continuation }
                    return cancelled
                }
                if stopped { continuation.resume(throwing: CancellationError()); return }
                let started = item.loadTransferable(type: PickedMovie.self) { result in self.finish(result) }
                let late = lock.withLock { () -> Bool in progress = started; return cancelled }
                if late { started.cancel() }
            }
        } onCancel: { self.cancel() }
    }

    private func finish(_ result: Result<PickedMovie?, any Error>) {
        let continuation = take()
        switch result {
        case .success(let movie?):
            if let continuation { continuation.resume(returning: movie.url) } else { VideoWork.discard(movie.url) }
        case .success(nil): continuation?.resume(throwing: InstantClientError.invalidResponse)
        case .failure(let error): continuation?.resume(throwing: error)
        }
    }

    private func cancel() {
        let started = lock.withLock { () -> Progress? in cancelled = true; return progress }
        started?.cancel()
        take()?.resume(throwing: CancellationError())
    }

    private func take() -> CheckedContinuation<URL, Error>? {
        lock.withLock { () -> CheckedContinuation<URL, Error>? in defer { waiting = nil }; return waiting }
    }
}

struct PickedMovie: Transferable, Sendable {
    let url: URL

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .movie) { received in
            try PickedMovie(url: VideoWork.keep(received.file))
        }
    }
}

enum VideoWork {
    static var folder: URL { FileManager.default.temporaryDirectory.appendingPathComponent("ImpoVideo", isDirectory: true) }

    static func keep(_ source: URL) throws -> URL {
        let fileExtension = source.pathExtension.isEmpty ? "mov" : source.pathExtension.lowercased()
        let copy = try place(fileExtension)
        try FileManager.default.copyItem(at: source, to: copy)
        protect(copy)
        return copy
    }

    static func adopt(_ source: URL, name: String? = nil) throws -> URL {
        let given = ((name ?? source.lastPathComponent) as NSString).pathExtension.lowercased()
        let file = try place(given.isEmpty ? "mov" : given)
        do { try FileManager.default.moveItem(at: source, to: file) } catch { try FileManager.default.copyItem(at: source, to: file) }
        protect(file)
        return file
    }

    static func clone(_ source: URL, to destination: URL) throws {
        let staged = destination.deletingLastPathComponent().appendingPathComponent(".\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: staged) }
        try FileManager.default.copyItem(at: source, to: staged)
        protect(staged)
        try FileManager.default.moveItem(at: staged, to: destination)
    }

    static func place(_ fileExtension: String) throws -> URL {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder.appendingPathComponent(UUID().uuidString.lowercased()).appendingPathExtension(fileExtension)
    }

    static func protect(_ url: URL) {
        try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: url.path)
    }

    static func discard(_ url: URL?) {
        guard let url, url.path.hasPrefix(folder.path) else { return }
        try? FileManager.default.removeItem(at: url)
    }
}

final class TransferProgress: @unchecked Sendable {
    private let lock = NSLock()
    private var value = 0.0
    private var task: URLSessionTask?

    var fraction: Double {
        lock.withLock {
            guard let task, task.countOfBytesExpectedToSend > 0 else { return value }
            return min(1, max(value, Double(task.countOfBytesSent) / Double(task.countOfBytesExpectedToSend)))
        }
    }

    func set(_ fraction: Double) { lock.withLock { value = min(1, max(value, fraction)) } }
    func watch(_ task: URLSessionTask) { lock.withLock { self.task = task } }
}

@MainActor enum ScreenAwake {
    private static var holders: Set<String> = []

    static func hold(_ holder: String, _ on: Bool) {
        guard on != holders.contains(holder) else { return }
        if on { holders.insert(holder) } else { holders.remove(holder) }
        UIApplication.shared.isIdleTimerDisabled = !holders.isEmpty
    }
}

@MainActor final class VideoBackgroundWork {
    private var identifier = UIBackgroundTaskIdentifier.invalid

    init(_ name: String) {
        identifier = UIApplication.shared.beginBackgroundTask(withName: name) { [weak self] in
            Task { @MainActor in self?.end() }
        }
    }

    func end() {
        guard identifier != .invalid else { return }
        UIApplication.shared.endBackgroundTask(identifier)
        identifier = .invalid
    }
}

enum VideoSendCopy {
    struct Prepared: Sendable {
        let url: URL
        let video: AttachmentVideo?
        let poster: ImageEncoder.Encoded?
    }

    enum Failure: Error, Equatable { case unreadable, tooLarge(bytes: Int, expected: Bool) }

    static func asset(_ url: URL, mediaType: String? = nil) -> AVURLAsset {
        guard let mediaType else { return AVURLAsset(url: url) }
        return AVURLAsset(url: url, options: [AVURLAssetOverrideMIMETypeKey: mediaType])
    }

    static func interrupted(_ error: any Error) -> Bool {
        let error = error as NSError
        return error.domain == AVFoundationErrorDomain && error.code == AVError.Code.operationInterrupted.rawValue
    }

    static func make(from source: URL, progress: TransferProgress) async throws -> Prepared {
        let asset = AVURLAsset(url: source)
        let duration = try await asset.load(.duration)
        guard duration.isNumeric, duration.seconds > 0 else { throw Failure.unreadable }
        let durationMs = Int((duration.seconds * 1000).rounded())
        guard let track = try await asset.loadTracks(withMediaType: .video).first else { throw Failure.unreadable }
        let (natural, transform, frameRate, dataRate) = try await track.load(.naturalSize, .preferredTransform, .nominalFrameRate, .estimatedDataRate)
        let upright = VideoSendRules.upright(width: Double(natural.width), height: Double(natural.height), a: Double(transform.a), b: Double(transform.b),
                                             c: Double(transform.c), d: Double(transform.d))
        let target = VideoSendRules.target(upright)
        let fps = VideoSendRules.frameRate(source: Double(frameRate))
        guard let video = AttachmentVideo(durationMs: durationMs, width: target.width, height: target.height) else { throw Failure.unreadable }

        let composition = AVMutableVideoComposition()
        composition.renderSize = CGSize(width: target.width, height: target.height)
        composition.frameDuration = CMTime(value: 1, timescale: CMTimeScale(fps))
        composition.colorPrimaries = AVVideoColorPrimaries_ITU_R_709_2
        composition.colorTransferFunction = AVVideoTransferFunction_ITU_R_709_2
        composition.colorYCbCrMatrix = AVVideoYCbCrMatrix_ITU_R_709_2
        let instruction = AVMutableVideoCompositionInstruction()
        instruction.timeRange = CMTimeRange(start: .zero, duration: duration)
        let layer = AVMutableVideoCompositionLayerInstruction(assetTrack: track)
        let placed = CGRect(origin: .zero, size: natural).applying(transform)
        layer.setTransform(transform
            .concatenating(CGAffineTransform(translationX: -placed.minX, y: -placed.minY))
            .concatenating(CGAffineTransform(scaleX: CGFloat(target.width) / max(1, placed.width), y: CGFloat(target.height) / max(1, placed.height))), at: .zero)
        instruction.layerInstructions = [layer]
        composition.instructions = [instruction]

        let reader = try AVAssetReader(asset: asset)
        let videoOutput = AVAssetReaderVideoCompositionOutput(videoTracks: [track], videoSettings: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange,
        ])
        videoOutput.videoComposition = composition
        videoOutput.alwaysCopiesSampleData = false
        guard reader.canAdd(videoOutput) else { throw Failure.unreadable }
        reader.add(videoOutput)

        let output = try VideoWork.place("mp4")
        let writer = try AVAssetWriter(outputURL: output, fileType: .mp4)
        writer.shouldOptimizeForNetworkUse = true
        writer.metadata = []
        let videoInput = AVAssetWriterInput(mediaType: .video, outputSettings: [
            AVVideoCodecKey: AVVideoCodecType.h264,
            AVVideoWidthKey: target.width,
            AVVideoHeightKey: target.height,
            AVVideoCompressionPropertiesKey: [
                AVVideoAverageBitRateKey: VideoSendRules.videoBitrate(source: Double(dataRate)),
                AVVideoExpectedSourceFrameRateKey: fps,
                AVVideoMaxKeyFrameIntervalKey: fps * 2,
                AVVideoProfileLevelKey: AVVideoProfileLevelH264HighAutoLevel,
            ] as [String: Any],
            AVVideoColorPropertiesKey: [
                AVVideoColorPrimariesKey: AVVideoColorPrimaries_ITU_R_709_2,
                AVVideoTransferFunctionKey: AVVideoTransferFunction_ITU_R_709_2,
                AVVideoYCbCrMatrixKey: AVVideoYCbCrMatrix_ITU_R_709_2,
            ],
        ])
        videoInput.expectsMediaDataInRealTime = false
        guard writer.canAdd(videoInput) else { throw Failure.unreadable }
        writer.add(videoInput)
        var lanes: [VideoTranscode.Lane] = [VideoTranscode.Lane(output: videoOutput, input: videoInput)]

        if let audio = try await asset.loadTracks(withMediaType: .audio).first {
            let audioOutput = AVAssetReaderAudioMixOutput(audioTracks: [audio], audioSettings: [
                AVFormatIDKey: kAudioFormatLinearPCM,
                AVSampleRateKey: VideoSendRules.audioSampleRate,
                AVNumberOfChannelsKey: VideoSendRules.audioChannels,
                AVLinearPCMBitDepthKey: 16,
                AVLinearPCMIsFloatKey: false,
                AVLinearPCMIsBigEndianKey: false,
                AVLinearPCMIsNonInterleaved: false,
            ])
            audioOutput.alwaysCopiesSampleData = false
            let audioInput = AVAssetWriterInput(mediaType: .audio, outputSettings: [
                AVFormatIDKey: kAudioFormatMPEG4AAC,
                AVSampleRateKey: VideoSendRules.audioSampleRate,
                AVNumberOfChannelsKey: VideoSendRules.audioChannels,
                AVEncoderBitRateKey: VideoSendRules.audioBitrate,
            ])
            audioInput.expectsMediaDataInRealTime = false
            if reader.canAdd(audioOutput), writer.canAdd(audioInput) {
                reader.add(audioOutput)
                writer.add(audioInput)
                lanes.append(VideoTranscode.Lane(output: audioOutput, input: audioInput))
            }
        }

        do {
            try await VideoTranscode(reader: reader, writer: writer, lanes: lanes, seconds: duration.seconds, progress: progress).run()
            VideoWork.protect(output)
            let bytes = (try? output.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            guard bytes > 0 else { throw Failure.unreadable }
            guard bytes <= VideoSendRules.maxFileBytes else { throw Failure.tooLarge(bytes: bytes, expected: false) }
            let poster = await VideoPoster.make(output, mediaType: VideoSendRules.mediaType)
            try Task.checkCancellation()
            return Prepared(url: output, video: video, poster: poster)
        } catch {
            VideoWork.discard(output)
            throw error
        }
    }
}

private final class VideoTranscode: @unchecked Sendable {
    struct Lane {
        let output: AVAssetReaderOutput
        let input: AVAssetWriterInput
    }

    private let queue = DispatchQueue(label: "ai.impo.video.send-copy")
    private let reader: AVAssetReader
    private let writer: AVAssetWriter
    private let lanes: [Lane]
    private let seconds: Double
    private let progress: TransferProgress
    private var finished: Set<Int> = []
    private var frames = 0
    private var started = false
    private var stopped = false
    private var done: (@Sendable (Error?) -> Void)?

    init(reader: AVAssetReader, writer: AVAssetWriter, lanes: [Lane], seconds: Double, progress: TransferProgress) {
        self.reader = reader; self.writer = writer; self.lanes = lanes; self.seconds = seconds; self.progress = progress
    }

    func run() async throws {
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                queue.async {
                    self.start { error in
                        if let error { continuation.resume(throwing: error) } else { continuation.resume() }
                    }
                }
            }
        } onCancel: {
            queue.async { self.stop(CancellationError()) }
        }
    }

    private func start(_ done: @escaping @Sendable (Error?) -> Void) {
        guard !stopped else { done(CancellationError()); return }
        self.done = done
        started = true
        guard reader.startReading() else { stop(reader.error ?? VideoSendCopy.Failure.unreadable); return }
        guard writer.startWriting() else { stop(writer.error ?? VideoSendCopy.Failure.unreadable); return }
        writer.startSession(atSourceTime: .zero)
        for index in lanes.indices {
            lanes[index].input.requestMediaDataWhenReady(on: queue) { self.pump(index) }
        }
    }

    private func pump(_ index: Int) {
        let lane = lanes[index]
        while !stopped, !finished.contains(index), lane.input.isReadyForMoreMediaData {
            guard let sample = lane.output.copyNextSampleBuffer() else {
                if reader.status == .failed { stop(reader.error ?? VideoSendCopy.Failure.unreadable); return }
                lane.input.markAsFinished()
                finished.insert(index)
                if finished.count == lanes.count { complete() }
                return
            }
            if index == 0, seconds > 0 {
                let time = CMSampleBufferGetPresentationTimeStamp(sample).seconds
                if time.isFinite { progress.set(time / seconds) }
                frames += 1
                if frames.isMultiple(of: 60), let written = written(), written > VideoSendRules.maxFileBytes {
                    stop(VideoSendCopy.Failure.tooLarge(bytes: VideoSendRules.expectedBytes(written: written, fraction: time / seconds), expected: true))
                    return
                }
            }
            guard lane.input.append(sample) else { stop(writer.error ?? reader.error ?? VideoSendCopy.Failure.unreadable); return }
        }
    }

    private func written() -> Int? {
        (try? FileManager.default.attributesOfItem(atPath: writer.outputURL.path)[.size] as? NSNumber)?.intValue
    }

    private func complete() {
        guard !stopped else { return }
        writer.finishWriting {
            self.queue.async {
                guard !self.stopped else { return }
                if self.writer.status == .completed { self.progress.set(1); self.end(nil) }
                else { self.stop(self.writer.error ?? VideoSendCopy.Failure.unreadable) }
            }
        }
    }

    private func stop(_ error: any Error) {
        guard !stopped else { return }
        stopped = true
        if started {
            if reader.status == .reading { reader.cancelReading() }
            if writer.status == .writing { writer.cancelWriting() }
        }
        end(error)
    }

    private func end(_ error: (any Error)?) {
        let done = done
        self.done = nil
        done?(error)
    }
}

enum VideoPoster {
    static func make(_ url: URL, mediaType: String?) async -> ImageEncoder.Encoded? {
        guard let picture = await frame(url, mediaType: mediaType, pixels: ImageEncoder.previewPixels) else { return nil }
        return ImageEncoder.jpeg(picture, bytes: ImageEncoder.previewBytes)
    }

    static func image(_ url: URL, mediaType: String?, pixels: Int) async -> UIImage? {
        await frame(url, mediaType: mediaType, pixels: pixels).map { UIImage(cgImage: $0) }
    }

    static func frame(_ url: URL, mediaType: String?, pixels: Int) async -> CGImage? {
        let generator = AVAssetImageGenerator(asset: VideoSendCopy.asset(url, mediaType: mediaType))
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: pixels, height: pixels)
        generator.requestedTimeToleranceBefore = .zero
        generator.requestedTimeToleranceAfter = CMTime(value: 1, timescale: 2)
        return try? await generator.image(at: .zero).image
    }
}

extension AppModel {
    func keptVideo(_ file: DeliveredFile) -> URL? {
        guard let access = try? deliveredFileAccess(file.fileId) else { return nil }
        let url = InstantClient.downloadLocation(in: access.folder, fileId: file.fileId, name: file.localName)
        guard let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize, size == file.sizeBytes else { return nil }
        return url
    }

    func videoStream(_ file: DeliveredFile) async throws -> VideoStreamLink {
        guard let api = listeningClient() else { throw CancellationError() }
        let access = try deliveredFileAccess(file.fileId)
        let link = try await api.videoStream(fileId: file.fileId)
        try access.validate()
        return link
    }
}

struct VideoMark: View {
    let durationMs: Int?
    var compact = false

    var body: some View {
        ZStack {
            if !compact {
                ImpoIcon("play", size: 18).foregroundStyle(.white)
                    .frame(width: 38, height: 38).background(Color.black.opacity(0.45), in: Circle())
            }
            HStack(spacing: 3) {
                if compact { ImpoIcon("play", size: 9) }
                if let durationMs { Text(verbatim: VideoSendRules.durationLabel(milliseconds: durationMs)).monospacedDigit() }
            }
            .font(AppFont.meta).foregroundStyle(.white)
            .padding(.horizontal, 5).padding(.vertical, 1)
            .background(Color.black.opacity(0.55), in: Capsule())
            .padding(compact ? 3 : 6)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    static func spoken(_ durationMs: Int?) -> String {
        guard let durationMs else { return "" }
        return Duration.milliseconds(max(1000, durationMs)).formatted(.units(allowed: [.hours, .minutes, .seconds], width: .wide))
    }

    static func label(index: Int, count: Int, file: DeliveredFile) -> String {
        let detail = file.video.map { spoken($0.durationMs) } ?? file.name
        return String(localized: "Play video \(String(describing: index + 1)) of \(String(describing: count)), \(detail)")
    }
}

struct VideoTransferRing: View {
    let fraction: Double

    var body: some View {
        ZStack {
            Circle().stroke(Color.white.opacity(0.35), lineWidth: 3)
            Circle().trim(from: 0, to: max(0.03, min(1, fraction)))
                .stroke(Color.white, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                .rotationEffect(.degrees(-90))
        }
        .frame(width: 26, height: 26)
        .animation(.linear(duration: 0.25), value: fraction)
        .accessibilityHidden(true)
    }
}

struct DeliveredMediaPage: View {
    let image: ViewedImage
    var distance = 0
    var loaded: (URL) -> Void

    var body: some View {
        if case .delivered(let file) = image, file.isVideo {
            ChatVideoPage(file: file, distance: distance)
        } else {
            DeliveredImagePage(image: image, distance: distance, loaded: loaded)
        }
    }
}

@MainActor final class VideoAudio {
    static let shared = VideoAudio()
    private var page: UUID?
    private var ownsSession = false

    func begin(_ page: UUID, keepRecordingSession: Bool) async {
        self.page = page
        ReadAloudPlayer.shared.stop()
        guard !keepRecordingSession, !ownsSession else { return }
        ownsSession = true
        do {
            try await AudioSessionQueue.run {
                let session = AVAudioSession.sharedInstance()
                try session.setCategory(.playback, mode: .moviePlayback)
                try session.setActive(true)
            }
        } catch {
            ownsSession = false
            return
        }
        if self.page == nil { release() }
    }

    func end(_ page: UUID) {
        guard self.page == page else { return }
        self.page = nil
        release()
    }

    private func release() {
        guard ownsSession else { return }
        ownsSession = false
        AudioSessionQueue.queue.async {
            let session = AVAudioSession.sharedInstance()
            guard session.category == .playback, session.mode == .moviePlayback else { return }
            try? session.setActive(false, options: .notifyOthersOnDeactivation)
        }
    }
}

struct ChatVideoPage: View {
    let file: DeliveredFile
    var distance = 0
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening: ListeningModel?
    @State private var audio = UUID()
    @State private var player: AVPlayer?
    @State private var firstFrame = false
    @State private var streaming = false
    @State private var poster: UIImage?
    @State private var failed = false
    @State private var attempt = 0
    @State private var notice: String?

    private struct Load: Equatable {
        let shown: Bool
        let attempt: Int
    }

    var body: some View {
        ZStack {
            ChatVideoPlayer(player: player) { ready in if ready === player { firstFrame = true } }
                .accessibilityLabel(Text(verbatim: file.name))
                .accessibilityIdentifier("video.player")
            if failed, player == nil {
                VStack(spacing: AppSpace.s3) {
                    ImpoIcon("file-video", size: 32)
                    Text("Couldn't play this video.").font(AppFont.body)
                    Text("Check your connection and try again.").font(AppFont.bodySmall)
                        .foregroundStyle(InstantStyle.muted).multilineTextAlignment(.center)
                    HStack(spacing: AppSpace.s3) {
                        Button("Try again") { attempt += 1 }.accessibilityIdentifier("video.retry")
                        VideoShareButton(file: file, notice: $notice) { Text("Share") }
                    }.buttonStyle(.bordered)
                    if let notice { Text(notice).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
                }
                .padding()
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(InstantStyle.paper)
            } else if !firstFrame {
                ZStack {
                    if let poster { Image(uiImage: poster).resizable().scaledToFit().accessibilityHidden(true) }
                    ProgressView("Loading video…")
                        .padding(AppSpace.s3).background(InstantStyle.paperElevated.opacity(0.9), in: RoundedRectangle(cornerRadius: AppRadii.md))
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(InstantStyle.paper)
                .allowsHitTesting(false)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task(id: file.fileId) {
            guard poster == nil else { return }
            var still: URL?
            if let preview = file.preview { still = try? await model.downloadPreview(preview) }
            guard let url = still ?? model.keptStill(file) else { return }
            poster = try? await DeliveredImageDecoder.load(url, maximumPixels: ImageEncoder.previewPixels, priority: .userInitiated)
        }
        .task(id: Load(shown: distance == 0, attempt: attempt)) {
            guard distance == 0 else { player?.pause(); VideoAudio.shared.end(audio); return }
            await VideoAudio.shared.begin(audio, keepRecordingSession: listening?.isRecording == true)
            guard !Task.isCancelled else { return }
            await play()
        }
        .onChange(of: distance) { _, now in
            if now != 0 { player?.pause(); VideoAudio.shared.end(audio) }
            if now > 2 { player = nil; firstFrame = false }
        }
        .onDisappear { player?.pause(); player = nil; firstFrame = false; VideoAudio.shared.end(audio) }
    }

    private func play() async {
        if let player { await keepPlaying(player); return }
        failed = false
        do {
            let asset: AVURLAsset
            if model.keptVideo(file) == nil, FileStillRules.streams(file) {
                asset = AVURLAsset(url: try await model.videoStream(file).url)
                streaming = true
            } else {
                let url = try await model.downloadFile(file)
                asset = VideoSendCopy.asset(url, mediaType: FileStillRules.systemMediaType(file.mediaType))
                streaming = false
            }
            try Task.checkCancellation()
            let player = AVPlayer(playerItem: AVPlayerItem(asset: asset))
            firstFrame = false
            self.player = player
            player.play()
            await keepPlaying(player)
        } catch is CancellationError { }
        catch { if !Task.isCancelled { failed = true } }
    }

    private func keepPlaying(_ player: AVPlayer) async {
        var refreshes = 0
        while !Task.isCancelled {
            try? await Task.sleep(for: .seconds(1))
            guard !Task.isCancelled, self.player === player, let item = player.currentItem, item.status == .failed else { continue }
            guard streaming, refreshes < 3 else { self.player = nil; firstFrame = false; failed = true; return }
            refreshes += 1
            let time = item.currentTime()
            do {
                let link = try await model.videoStream(file)
                try Task.checkCancellation()
                player.replaceCurrentItem(with: AVPlayerItem(url: link.url))
                player.seek(to: time) { _ in }
                player.play()
            } catch is CancellationError { return }
            catch { self.player = nil; firstFrame = false; failed = true; return }
        }
    }
}

private struct ChatVideoPlayer: UIViewControllerRepresentable {
    let player: AVPlayer?
    let shown: @MainActor (AVPlayer) -> Void

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let controller = AVPlayerViewController()
        controller.videoGravity = .resizeAspect
        controller.allowsPictureInPicturePlayback = false
        controller.view.backgroundColor = .clear
        context.coordinator.shown = shown
        context.coordinator.watch(controller)
        attach(controller)
        return controller
    }

    func updateUIViewController(_ controller: AVPlayerViewController, context: Context) {
        context.coordinator.shown = shown
        attach(controller)
    }

    private func attach(_ controller: AVPlayerViewController) {
        if controller.player !== player { controller.player = player }
        if controller.showsPlaybackControls != (player != nil) { controller.showsPlaybackControls = player != nil }
    }

    static func dismantleUIViewController(_ controller: AVPlayerViewController, coordinator: Coordinator) {
        coordinator.ready = nil
        controller.player = nil
    }

    @MainActor final class Coordinator {
        var shown: @MainActor (AVPlayer) -> Void = { _ in }
        var ready: NSKeyValueObservation?

        func watch(_ controller: AVPlayerViewController) {
            ready = controller.observe(\.isReadyForDisplay, options: [.initial, .new]) { [weak self, weak controller] _, change in
                guard change.newValue == true else { return }
                Task { @MainActor in
                    guard let controller, controller.isReadyForDisplay, let player = controller.player else { return }
                    self?.shown(player)
                }
            }
        }
    }
}

struct VideoShareButton<Label: View>: View {
    let file: DeliveredFile
    @Binding var notice: String?
    @ViewBuilder let label: () -> Label
    @Environment(AppModel.self) private var model
    @State private var working = false
    @State private var sharing: SharedVideo?
    @State private var job: Task<Void, Never>?

    private struct SharedVideo: Identifiable {
        let id = UUID()
        let url: URL
    }

    var body: some View {
        Button(action: share) {
            label().opacity(working ? 0 : 1).overlay { if working { ProgressView().controlSize(.small) } }
        }
        .disabled(working)
        .accessibilityIdentifier("video.share")
        .sheet(item: $sharing) { InviteActivityView(items: [$0.url]) }
        .onChange(of: file.fileId) { _, _ in job?.cancel(); working = false }
        .onDisappear { job?.cancel() }
    }

    private func share() {
        guard !working else { return }
        working = true
        job = Task {
            defer { working = false }
            do {
                let url = try await model.downloadFile(file)
                try Task.checkCancellation()
                sharing = SharedVideo(url: url)
            } catch is CancellationError {
            } catch {
                show(String(localized: "Couldn't download this video. Check your connection and try again."))
            }
        }
    }

    private func show(_ text: String) {
        notice = text
        UIAccessibility.post(notification: .announcement, argument: text)
        Task {
            try? await Task.sleep(for: .seconds(3))
            if notice == text { notice = nil }
        }
    }
}
