import Foundation
import InstantClient
import UIKit

/// Uses an account-bound client. An HTTP disconnect preserves the same immutable request for retry.
@MainActor final class WatchQuestionDelivery {
    private let store: WatchQuestionStore
    private var draining = false
    init(store: WatchQuestionStore) { self.store = store }

    func drain(owner: String, client: InstantClient, isCurrent: () -> Bool,
               registerDevice: (() async throws -> String)? = nil,
               acknowledge: (WatchQuestion) -> Void, didSend: () -> Void,
               progress: (WatchQuestion) -> Void = { _ in }) async throws {
        guard !draining else { return }
        draining = true
        defer { draining = false }
        guard try store.records(owner: owner).contains(where: \.needsDelivery) else { return }
        let background = WatchQuestionBackgroundTask()
        defer { background.end() }
        while var record = try store.records(owner: owner).first(where: \.needsDelivery) {
            guard isCurrent() else { return }
            let question = record.question
            do {
                try store.setFailure(id: question.id, owner: owner, failure: nil)
                progress(question)
                if record.deviceID == nil, let registerDevice {
                    let deviceID = try await registerDevice()
                    guard isCurrent() else { return }
                    guard try store.bindDevice(id: question.id, owner: owner, deviceID: deviceID) else { continue }
                    record.deviceID = deviceID
                }
                guard let audio = try store.audioData(id: question.id, owner: owner) else { continue }
                _ = try await client.sendVoiceMessage(clientMessageId: question.id, audio: audio, mimeType: "audio/mp4",
                    deviceId: record.deviceID,
                    clientContext: MessageClientContext(timeZone: question.timeZone,
                        currentDate: ISO8601DateFormatter().string(from: question.createdAt)), steer: true)
            } catch {
                // A newer recording may arrive while HTTP is suspended. Its send must not be
                // stranded behind a failed request whose local audio has already been replaced.
                if try store.records(owner: owner).first?.id != question.id { continue }
                let failure: WatchQuestionFailure
                if error is ClerkTokenError { failure = .signIn }
                else if let error = error as? InstantAPIError {
                    if error.code == "empty_transcript" { failure = .noSpeech }
                    else if error.statusCode == 401 { failure = .signIn }
                    else { failure = error.retryable ? .connection : .rejected }
                } else { failure = .connection }
                try store.setFailure(id: question.id, owner: owner, failure: failure)
                progress(question)
                throw error
            }
            // A receipt belongs to this immutable owner even if sign-out happened during HTTP.
            try store.accept(id: question.id, owner: owner)
            if isCurrent() { didSend() }
            acknowledge(question)
        }
    }
}

/// WatchConnectivity can wake a background phone; keep admission alive within the OS time limit.
@MainActor private final class WatchQuestionBackgroundTask {
    private var identifier = UIBackgroundTaskIdentifier.invalid
    init() {
        identifier = UIApplication.shared.beginBackgroundTask(withName: String(localized: "Send Watch question")) { [weak self] in
            Task { @MainActor in self?.end() }
        }
    }
    func end() {
        guard identifier != .invalid else { return }
        UIApplication.shared.endBackgroundTask(identifier)
        identifier = .invalid
    }
}
