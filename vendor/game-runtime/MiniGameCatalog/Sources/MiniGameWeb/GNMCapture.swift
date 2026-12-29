#if os(iOS)
import AVFoundation
import Foundation
import os

final class GNMCapture: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate, @unchecked Sendable {
    enum Event: Sendable { case ready, motion(Double?), stopped }
    private let publish: @Sendable (Event) -> Void
    private static let frames = DispatchQueue(label: "MiniGame.GNM", qos: .userInitiated)
    private let cancelled = OSAllocatedUnfairLock(initialState: false)
    let session = AVCaptureSession()
    private var output: AVCaptureVideoDataOutput?
    private var network: GLRNetwork?
    private var lastTime = -Double.infinity
    private var running: Bool { !cancelled.withLock { $0 } }

    init(publish: @escaping @Sendable (Event) -> Void) { self.publish = publish }

    func start(_ material: GNMMaterial, action: String, orientation: Int) {
        Self.frames.async { [self] in
            do {
                guard running else { return }
                let graph = try GLRNetwork(material, action: action)
                guard running, AVCaptureDevice.authorizationStatus(for: .video) == .authorized,
                      let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .front)
                else { throw GNMError.unavailable }
                let input = try AVCaptureDeviceInput(device: device)
                let output = AVCaptureVideoDataOutput()
                output.alwaysDiscardsLateVideoFrames = true
                output.videoSettings = [
                    kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
                    kCVPixelBufferMetalCompatibilityKey as String: true
                ]
                guard session.canSetSessionPreset(.vga640x480), session.canAddInput(input) else { throw GNMError.unavailable }
                session.sessionPreset = .vga640x480
                session.addInput(input)
                guard session.canAddOutput(output) else { throw GNMError.unavailable }
                session.addOutput(output)
                guard let connection = output.connection(with: .video), connection.isVideoOrientationSupported,
                      let direction = AVCaptureVideoOrientation(rawValue: orientation) else { throw GNMError.unavailable }
                connection.videoOrientation = direction
                if connection.isVideoMirroringSupported {
                    connection.automaticallyAdjustsVideoMirroring = false
                    connection.isVideoMirrored = false
                }
                guard running else { return }
                self.output = output
                self.network = graph
                output.setSampleBufferDelegate(self, queue: Self.frames)
                session.startRunning()
                guard running, session.isRunning, !session.isInterrupted else { throw GNMError.unavailable }
                publish(.ready)
            } catch {
                finish()
            }
        }
    }

    func orient(_ orientation: Int) {
        Self.frames.async { [weak self] in
            guard let self, running, let connection = output?.connection(with: .video),
                  let direction = AVCaptureVideoOrientation(rawValue: orientation) else { return }
            connection.videoOrientation = direction
        }
    }

    func stop() {
        cancelled.withLock { $0 = true }
        Self.frames.async { [self] in finish() }
    }

    private func finish() {
        output?.setSampleBufferDelegate(nil, queue: nil)
        session.stopRunning()
        output = nil
        network = nil
        let notify = cancelled.withLock { state in
            let previous = state
            state = true
            return !previous
        }
        if notify { publish(.stopped) }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer,
                       from connection: AVCaptureConnection) {
        guard running, let network, let pixel = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let now = CMSampleBufferGetPresentationTimeStamp(sampleBuffer).seconds
        guard now - lastTime >= 0.059 else { return }
        lastTime = now
        do {
            let value = try network.read(pixel)
            if running { publish(.motion(value)) }
        } catch { finish() }
    }
}
#endif
