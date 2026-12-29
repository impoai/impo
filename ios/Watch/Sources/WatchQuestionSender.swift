import Foundation
import InstantClient
#if !os(watchOS)
@testable import Instant
#endif

enum WatchQuestionSender {
    static func canSend(_ record: StoredWatchQuestion, credentialOwner: String?, phoneReachable: Bool, phoneStatus: WatchQuestionStatus?) -> Bool {
        guard record.needsDelivery, !phoneReachable, let owner = record.question.owner, owner == credentialOwner else { return false }
        guard let phoneStatus, phoneStatus.id == record.id else { return true }
        return phoneStatus.phase == .receiving
    }

    static func send(_ question: WatchQuestion, audio: Data, client: InstantClient) async throws {
        do {
            _ = try await client.sendVoiceMessage(clientMessageId: question.id, audio: audio, mimeType: "audio/mp4",
                clientContext: MessageClientContext(timeZone: question.timeZone,
                    currentDate: ISO8601DateFormatter().string(from: question.createdAt)), steer: true)
        } catch let error as InstantAPIError where error.code == "idempotency_conflict" {
            return
        }
    }

    static func failure(_ error: any Error) -> WatchQuestionFailure {
        if error is InstantAuthorizationError { return .signIn }
        if case InstantClientError.unexpectedHTTPStatus(401) = error { return .signIn }
        guard let error = error as? InstantAPIError else { return .connection }
        if error.code == "empty_transcript" { return .noSpeech }
        if error.statusCode == 401 { return .signIn }
        return error.retryable ? .connection : .rejected
    }
}
