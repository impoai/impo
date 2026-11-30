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
    private(set) var deliveryRecovery: String?
    var sending = false
    var loading = false
    var hasPending: Bool { pending != nil && pending?.receipt == nil && !(pending?.delivery?.phase == .failed && pending?.delivery?.canRetry == false) }
    var outgoing: ChatMessage? {
        guard let pending else { return nil }
        var message = ChatMessage(id: pending.id, role: "user", text: pending.text, files: pending.attachments.map(\.deliveredFile), createdAt: ChatDayContext.parse(pending.context.currentDate))
        message.delivery = pending.delivery
        return message
    }
    var acceptedCreation: PendingTaskCreation? {
        guard let pending, let receipt = pending.receipt else { return nil }
        return PendingTaskCreation(id: pending.id, text: pending.text, attachments: pending.attachments, context: pending.context,
            source: nil, delivery: pending.delivery, receipt: receipt)
    }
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
        var delivery: OutgoingDelivery?
        var receipt: TaskReceipt?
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
        restoreSavedMessages()
    }
    private func restoreSavedMessages() {
        deliveryRecovery = nil
        guard let key, let raw = defaults.object(forKey: key) else { return }
        guard let data = raw as? Data, var value = try? JSONDecoder().decode(Pending.self, from: data) else {
            deliveryRecovery = OutgoingStoredJSON.recoveryMessage; return
        }
        value.delivery = value.delivery ?? OutgoingDelivery(scope: key, clientId: value.id, text: value.text)
        if let receipt = value.receipt { value.delivery?.apply(.receiptAccepted, receiptKey: receipt.submissionId, serverMessageId: receipt.messageId) }
        value.delivery?.apply(.restored)
        if pending?.receipt == nil { pending = value }
    }
    func reloadSavedMessages() { restoreSavedMessages() }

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
        restoreSavedMessages()
        guard deliveryRecovery == nil else { return nil }
        if !hasPending, !draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !attachments.isEmpty { pending = nil }
        if pending == nil {
            let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
            guard (!text.isEmpty || !attachments.isEmpty), text.utf16.count <= 4000 else {
                error = "Ask a question in 4,000 characters or fewer."; return nil
            }
            var value = Pending(id: UUID().uuidString, text: text, attachments: attachments, context: .current())
            value.delivery = OutgoingDelivery(scope: key, clientId: value.id, text: text)
            guard let data = try? JSONEncoder().encode(value) else { return nil }
            defaults.set(data, forKey: key); pending = value
            draft = ""; attachments = []
        }
        guard var request = pending else { return nil }
        if let receipt = request.receipt { return (receipt.taskId, request.text) }
        let attempt = (request.delivery?.attempt ?? 0) + 1
        request.delivery?.apply(.attemptStarted, attempt: attempt)
        pending = request
        defaults.set(try? JSONEncoder().encode(request), forKey: key)
        let token = contextID
        sending = true; error = nil
        defer { if token == contextID { sending = false } }
        do {
            let receipt = try await client.createTask(clientMessageId: request.id, text: request.text, clientContext: request.context,
                                                    attachmentIds: request.attachments.map(\.id), echoNoteId: noteID)
            request.receipt = receipt
            request.delivery?.apply(.receiptAccepted, receiptKey: receipt.submissionId, serverMessageId: receipt.messageId)
            if token == contextID { pending = request }
            if let original = defaults.data(forKey: key).flatMap({ try? JSONDecoder().decode(Pending.self, from: $0) }), original.id == request.id {
                defaults.set(try? JSONEncoder().encode(request), forKey: key)
            }
            guard token == contextID else { return nil }
            return (receipt.taskId, request.text.isEmpty ? "About this Rewind" : request.text)
        } catch {
            guard token == contextID else { return nil }
            let attempt = request.delivery?.attempt
            let failure = error as? InstantAPIError
            let permanent = failure.map { [400, 403, 404, 409, 410, 413, 422].contains($0.statusCode) } ?? false
            request.delivery?.apply(.attemptFailed, attempt: attempt, code: failure?.code ?? "unconfirmed", retryable: !permanent)
            if permanent { self.error = failure?.statusCode == 404 ? "This note is no longer available. Refresh the Rewind." : "Couldn't send this question." }
            pending = request
            defaults.set(try? JSONEncoder().encode(request), forKey: key)
            return nil
        }
    }
}
