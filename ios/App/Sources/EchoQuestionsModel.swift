import Foundation
import CryptoKit
import Observation
import InstantClient

@MainActor @Observable
final class EchoQuestionsModel {
    var draft = ""
    var attachments: [UploadedAttachment] = []
    var conversations: [TaskSummary] = []
    var error: String?
    var historyError: String?
    var sending = false
    var loading = false
    var hasPending: Bool { pending != nil }
    private(set) var contextID = UUID()
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var key: String?
    @ObservationIgnored private var noteID: String?
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private var historyRequest = UUID()
    private var pending: Pending?

    private struct Pending: Codable {
        let id: String
        let text: String
        let attachments: [UploadedAttachment]
        let context: MessageClientContext
    }
    init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    func configure(scope: String?, noteID: String, client: InstantClient?) {
        let nextKey = scope.map { scope in
            "instant.echoQuestion." + SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined() + "." + noteID
        }
        guard nextKey != key || self.noteID != noteID else { self.client = client; return }
        contextID = UUID(); historyRequest = UUID(); key = nextKey; self.noteID = noteID; self.client = client
        draft = ""; attachments = []; conversations = []; sending = false; loading = false
        error = nil; historyError = nil; pending = nil
        if let key, let data = defaults.data(forKey: key), let restored = try? JSONDecoder().decode(Pending.self, from: data) {
            pending = restored; draft = restored.text; attachments = restored.attachments
            error = "Your last question hasn't been confirmed. Retry to open its conversation."
        }
    }

    func refresh() async {
        guard let client, let noteID else { return }
        let token = contextID, request = UUID(); historyRequest = request
        loading = true; historyError = nil
        defer { if token == contextID, request == historyRequest { loading = false } }
        do {
            let values = try await client.tasks(echoNoteId: noteID)
            guard token == contextID, request == historyRequest, !Task.isCancelled else { return }
            conversations = values
        } catch {
            if token == contextID, request == historyRequest, !Task.isCancelled { historyError = "Couldn't load this note's conversations." }
        }
    }

    /// Persist the exact command before sending; uncertain retries retain its ID, clock and attachments.
    func send() async -> (id: String, title: String)? {
        guard !sending, let client, let noteID, let key else { return nil }
        if pending == nil {
            let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
            guard (!text.isEmpty || !attachments.isEmpty), text.utf16.count <= 4000 else {
                error = "Ask a question in 4,000 characters or fewer."; return nil
            }
            let value = Pending(id: UUID().uuidString, text: text, attachments: attachments, context: .current())
            guard let data = try? JSONEncoder().encode(value) else { return nil }
            defaults.set(data, forKey: key); pending = value
        }
        guard let request = pending else { return nil }
        let token = contextID
        sending = true; error = nil
        defer { if token == contextID { sending = false } }
        do {
            let receipt = try await client.createTask(clientMessageId: request.id, text: request.text, clientContext: request.context,
                                                    attachmentIds: request.attachments.map(\.id), echoNoteId: noteID)
            guard token == contextID else { return nil }
            defaults.removeObject(forKey: key); pending = nil
            if draft.trimmingCharacters(in: .whitespacesAndNewlines) == request.text { draft = "" }
            attachments.removeAll { file in request.attachments.contains { $0.id == file.id } }
            return (receipt.taskId, request.text.isEmpty ? "About this Rewind" : request.text)
        } catch {
            guard token == contextID else { return nil }
            if let failure = error as? InstantAPIError, [400, 403, 404, 409, 413, 422].contains(failure.statusCode) {
                defaults.removeObject(forKey: key); pending = nil
                self.error = failure.statusCode == 404 ? "This note is no longer available. Refresh the Rewind." : "Couldn't send this question. Check the note and try again."
            } else { self.error = "Couldn't confirm your question. Retry to continue the same conversation." }
            return nil
        }
    }
}
