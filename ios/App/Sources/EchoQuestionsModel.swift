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
    var outgoing: [ChatMessage] {
        pending.map { pending in
            var message = ChatMessage(id: pending.id, role: "user", text: pending.text, files: pending.attachments.map(\.deliveredFile), createdAt: ChatDayContext.parse(pending.context.currentDate))
            message.delivery = pending.delivery
            return message
        }
    }
    func acceptedCreation(_ taskId: String) -> PendingTaskCreation? {
        guard let pending = pending.first(where: { $0.receipt?.taskId == taskId }), let receipt = pending.receipt else { return nil }
        return PendingTaskCreation(id: pending.id, text: pending.text, attachments: pending.attachments, context: pending.context,
            source: nil, delivery: pending.delivery, receipt: receipt)
    }
    func acceptedTask(_ id: String) -> (id: String, title: String)? {
        guard let pending = pending.first(where: { $0.id == id }), let receipt = pending.receipt else { return nil }
        return (receipt.taskId, Self.title(pending.text))
    }
    private(set) var contextID = UUID()
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var key: String?
    @ObservationIgnored private var noteID: String?
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private var historyRequest = UUID()
    @ObservationIgnored private var opening: String?
    private var pending: [Pending] = []
    private var queue: OutgoingQueue {
        OutgoingQueue(deliveries: pending.map { $0.delivery ?? OutgoingDelivery(scope: key ?? "", clientId: $0.id, text: $0.text) })
    }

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
        error = nil; historyError = nil; pending = []; opening = nil
        restoreSavedMessages()
    }
    private func restoreSavedMessages() {
        deliveryRecovery = nil
        guard let key, let raw = defaults.object(forKey: key) else { return }
        guard let data = raw as? Data, var values = Self.decode(data) else {
            deliveryRecovery = OutgoingStoredJSON.recoveryMessage; return
        }
        for index in values.indices {
            var delivery = values[index].delivery ?? OutgoingDelivery(scope: key, clientId: values[index].id, text: values[index].text)
            if let receipt = values[index].receipt { delivery.apply(.receiptAccepted, receiptKey: receipt.submissionId, serverMessageId: receipt.messageId) }
            delivery.apply(.restored)
            values[index].delivery = delivery
        }
        let accepted = pending.filter { $0.receipt != nil }
        pending = values.map { value in accepted.first { $0.id == value.id } ?? value }
    }
    private static func decode(_ data: Data) -> [Pending]? {
        if let values = try? JSONDecoder().decode([Pending].self, from: data) { return values }
        return (try? JSONDecoder().decode(Pending.self, from: data)).map { [$0] }
    }
    @discardableResult private func save() -> Bool {
        guard let key, deliveryRecovery == nil, let data = try? JSONEncoder().encode(pending) else { return false }
        defaults.set(data, forKey: key)
        return true
    }
    private func update(_ value: Pending) {
        guard let index = pending.firstIndex(where: { $0.id == value.id }) else { return }
        pending[index] = value
        save()
    }
    private static func title(_ text: String) -> String { text.isEmpty ? String(localized: "About this Rewind") : text }
    func reloadSavedMessages() { if !sending { restoreSavedMessages() } }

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
            if token == contextID, request == historyRequest, !Task.isCancelled { historyError = String(localized: "Couldn't load this note's tasks.") }
        }
    }

    /// Persist the exact command before sending; uncertain retries retain its ID, clock and attachments.
    func send(captured: () -> Void = {}) async -> (id: String, title: String)? {
        guard client != nil, noteID != nil, let key else { return nil }
        if !sending { restoreSavedMessages() }
        guard deliveryRecovery == nil else { return nil }
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        if !text.isEmpty || !attachments.isEmpty {
            guard text.utf16.count <= 4000 else {
                error = String(localized: "Ask a question in 4,000 characters or fewer."); return nil
            }
            let previous = pending
            pending.removeAll { $0.receipt != nil }
            var value = Pending(id: UUID().uuidString, text: text, attachments: attachments, context: .current())
            value.delivery = OutgoingDelivery(scope: key, clientId: value.id, text: text)
            var queue = self.queue
            guard queue.capture(value.id) else {
                pending = previous
                error = ChatOutboxFull().errorDescription; return nil
            }
            pending.append(value)
            guard save() else { pending = previous; return nil }
            draft = ""; attachments = []; opening = value.id; error = nil
            captured()
        }
        guard !sending else { return nil }
        return await drain()
    }

    func retry(_ id: String) async -> (id: String, title: String)? {
        if let accepted = acceptedTask(id) { return accepted }
        var queue = self.queue
        guard deliveryRecovery == nil, queue.retry(id), let index = pending.firstIndex(where: { $0.id == id }) else { return nil }
        var value = pending.remove(at: index)
        value.delivery?.phase = .preparing
        value.delivery?.failureCode = nil
        value.delivery?.retryable = false
        pending.append(value)
        save()
        opening = id; error = nil
        guard !sending else { return nil }
        return await drain()
    }

    func delete(_ id: String) {
        var queue = self.queue
        guard queue.dismiss(id) else { return }
        pending.removeAll { $0.id == id }
        save()
    }

    private func drain() async -> (id: String, title: String)? {
        guard let client, let noteID else { return nil }
        let token = contextID
        sending = true
        defer { if token == contextID { sending = false } }
        var opened: (id: String, title: String)?
        while token == contextID, let id = queue.next, var request = pending.first(where: { $0.id == id }) {
            let attempt = (request.delivery?.attempt ?? 0) + 1
            request.delivery?.apply(.attemptStarted, attempt: attempt)
            update(request)
            do {
                let receipt = try await client.createTask(clientMessageId: request.id, text: request.text, clientContext: request.context,
                                                        attachmentIds: request.attachments.map(\.id), echoNoteId: noteID)
                guard token == contextID else { return nil }
                request.receipt = receipt
                request.delivery?.apply(.receiptAccepted, receiptKey: receipt.submissionId, serverMessageId: receipt.messageId)
                update(request)
                if request.id == opening { opened = (receipt.taskId, Self.title(request.text)) }
            } catch {
                guard token == contextID else { return nil }
                let attempt = request.delivery?.attempt
                let failure = error as? InstantAPIError
                let permanent = failure.map { [400, 403, 404, 409, 410, 413, 422].contains($0.statusCode) } ?? false
                request.delivery?.apply(.attemptFailed, attempt: attempt, code: failure?.code ?? "unconfirmed", retryable: !permanent)
                if permanent { self.error = failure?.statusCode == 404 ? String(localized: "This note is no longer available. Refresh the Rewind.") : String(localized: "Couldn't send this question.") }
                update(request)
            }
        }
        return opened
    }
}
