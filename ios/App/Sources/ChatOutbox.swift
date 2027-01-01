import CryptoKit
import InstantClient
import SwiftUI

struct ChatUpload: Codable, Equatable, Sendable, Identifiable {
    let id: String
    let name: String
    let mediaType: String
    let previewID: String
    var video: AttachmentVideo? = nil
}

struct ComposerUpload {
    let scope: String
    let file: ChatUpload
    let bytes: Data
    var source: URL? = nil
    let job: Task<UploadedAttachment, Error>?
}

typealias UploadKeep = (Data, UploadedAttachment, ImageEncoder.Encoded?, URL?) -> Void

struct ChatLocalFile: Equatable, Identifiable {
    let file: ChatUpload
    let url: URL
    let waiting: Bool
    var id: String { file.id }
    var isImage: Bool { ComposerThumbnail.isImage(name: file.name, mediaType: file.mediaType) }
    var isVideo: Bool { VideoFiles.isVideo(name: file.name, mediaType: file.mediaType) }
}

struct ChatOutboxPosition: Equatable {
    let afterSequence: Int?
}

struct ChatSend: Codable, Equatable, Identifiable {
    enum File: Codable, Equatable {
        case ready(UploadedAttachment)
        case local(ChatUpload)
    }
    struct Receipt: Codable, Equatable {
        let messageID: String
        var submissionID: String?
        var task: TaskReceipt?
        var sequence: Int?
        var text: String?
        var spentUsage: SpentUsage?
    }
    struct Voice: Codable, Equatable {
        let mimeType: String
        var durationMs: Int?
        var text: String?
    }

    var delivery: OutgoingDelivery
    var context: MessageClientContext
    var files: [File]
    var mainRoute: MainChatRoute?
    var gadget: GadgetMentionTarget?
    var feedSource: FeedTaskSource?
    var deviceID: String?
    var receipt: Receipt?
    var afterSequence: Int?
    var waitsForAccount: Bool?
    var waitsForNetwork: Bool?
    var mentions: [MemberMention]?
    var sticker: String?
    var voice: Voice?
    var id: String { delivery.clientId }
    var startsTurn: Bool { mainRoute != .members }
    var readyFiles: [UploadedAttachment] { files.compactMap { if case .ready(let file) = $0 { file } else { nil } } }
}

struct ChatSendQueue: Codable, Equatable {
    var entries: [ChatSend] = []
    var model: OutgoingQueue { OutgoingQueue(deliveries: entries.map(\.delivery)) }
    var canSend: Bool { model.canSend }
    var hasUnsent: Bool { entries.contains { $0.delivery.phase != .accepted } }

    mutating func append(_ entry: ChatSend, scope: String) -> Bool {
        guard entry.delivery.scope == scope, !entries.contains(where: { $0.id == entry.id }) else { return false }
        if entry.delivery.phase != .accepted {
            var model = self.model
            guard model.capture(entry.id) else { return false }
        }
        entries.append(entry)
        return true
    }

    mutating func adopt(_ entry: ChatSend, scope: String) -> Bool {
        guard entry.delivery.scope == scope, !entries.contains(where: { $0.id == entry.id }) else { return false }
        entries.append(entry)
        return true
    }

    func next(scope: String) -> ChatSend? {
        guard let id = model.next else { return nil }
        return entries.first { $0.id == id && $0.delivery.scope == scope }
    }

    mutating func restore(scope: String) {
        entries = entries.filter { $0.delivery.scope == scope && UUID(uuidString: $0.id) != nil }.map { entry in
            var entry = entry
            if (entry.waitsForAccount != true && entry.waitsForNetwork != true) || entry.delivery.phase != .preparing {
                entry.delivery.apply(.restored)
            }
            return entry
        }
    }

    mutating func retry(_ id: String, scope: String, after sequence: Int? = nil) -> Bool {
        var model = self.model
        guard entries.contains(where: { $0.id == id && $0.delivery.scope == scope }), model.retry(id) else { return false }
        moveToEnd(id, after: sequence)
        return true
    }

    mutating func sendWithoutFile(_ id: String, scope: String, after sequence: Int? = nil) -> Bool {
        guard let index = entries.firstIndex(where: { $0.id == id && $0.delivery.scope == scope && $0.delivery.phase == .failed
            && $0.delivery.failureCode == DriveFileReference.unavailableCode }) else { return false }
        var model = self.model
        guard model.requeue(id) else { return false }
        entries[index].context.file = nil
        moveToEnd(id, after: sequence)
        return true
    }

    mutating func removeFailure(_ id: String, scope: String) -> Bool {
        var model = self.model
        guard let index = entries.firstIndex(where: { $0.id == id && $0.delivery.scope == scope }), model.dismiss(id) else { return false }
        entries.remove(at: index)
        return true
    }

    private mutating func moveToEnd(_ id: String, after sequence: Int?) {
        guard let index = entries.firstIndex(where: { $0.id == id }) else { return }
        var entry = entries.remove(at: index)
        entry.delivery.requeue()
        if let sequence { entry.afterSequence = sequence }
        entries.append(entry)
    }
}

extension OutgoingDelivery {
    var heldVoice: Bool { failureCode == ChatOutbox.voiceUnsaved || failureCode == ChatOutbox.voiceOverLimit || failureCode == ChatOutbox.voiceHeld }

    mutating func hold(_ code: String) {
        phase = .failed; failureCode = code; retryable = true
    }

    fileprivate mutating func requeue() {
        phase = .preparing; failureCode = nil; retryable = false
    }
}

struct ChatOutboxFull: LocalizedError {
    var errorDescription: String? { String(localized: "Too many unsent messages here. Retry or delete one first.") }
}

@MainActor @Observable
final class ChatOutbox {
    typealias Check = @MainActor () throws -> Void
    typealias Prepare = @MainActor (ChatSend, InstantClient, Check) async throws -> ChatSend
    typealias Submit = @MainActor (ChatSend, InstantClient, Check) async throws -> ChatSend.Receipt
    typealias Accepted = @MainActor (ChatSend) -> Void
    typealias Failed = @MainActor (ChatSend, any Error) -> Void

    private struct Unsaved {
        var entry: ChatSend
        let audio: Data
    }

    nonisolated static let voiceUnsaved = "voice_unsaved"
    nonisolated static let voiceOverLimit = "voice_over_limit"
    nonisolated static let voiceHeld = "voice_held"

    private var queues: [String: ChatSendQueue] = [:]
    private var unsaved: [String: [Unsaved]] = [:]
    private var unavailable: Set<String> = []
    @ObservationIgnored private var workers: [String: Task<Void, Never>] = [:]
    @ObservationIgnored private var uploads: [String: [String: Task<UploadedAttachment, Error>]] = [:]
    @ObservationIgnored private let root: URL
    @ObservationIgnored private let encode: @Sendable ([Int16]) throws -> Data

    init(root: URL = URL.applicationSupportDirectory.appendingPathComponent("ChatOutbox", isDirectory: true),
         encode: @escaping @Sendable ([Int16]) throws -> Data = { try VoiceTape.encode($0) }) {
        self.root = root
        self.encode = encode
    }

    func entries(_ scope: String) -> [ChatSend] { (queues[scope]?.entries ?? []) + (unsaved[scope] ?? []).map(\.entry) }
    func unsavedVoice(_ id: String, scope: String) -> Data? { unsaved[scope]?.first { $0.entry.id == id }?.audio }
    func hasUnsent(_ scope: String) -> Bool {
        restore(scope)
        return queues[scope]?.hasUnsent == true || unsaved[scope]?.isEmpty == false
    }

    func restore(_ scope: String, retry: Bool = false) {
        if retry { unavailable.remove(scope) }
        guard queues[scope] == nil, !unavailable.contains(scope) else { return }
        let url = index(scope)
        guard FileManager.default.fileExists(atPath: url.path) else { queues[scope] = ChatSendQueue(); return }
        do {
            var queue = try JSONDecoder().decode(ChatSendQueue.self, from: Data(contentsOf: url))
            queue.restore(scope: scope)
            queues[scope] = queue
        } catch { unavailable.insert(scope) }
    }

    func recovery(_ scope: String) -> String? {
        unavailable.contains(scope) ? OutgoingStoredJSON.recoveryMessage : nil
    }

    func enqueue(_ entry: ChatSend, uploads pending: [ComposerUpload], voice: Data? = nil, scope: String, uploadScope: String) throws {
        restore(scope)
        guard pending.allSatisfy({ $0.scope == uploadScope }), var queue = queues[scope] else { throw InstantClientError.invalidResponse }
        guard entry.delivery.phase == .accepted || queue.canSend else { throw ChatOutboxFull() }
        guard queue.append(entry, scope: scope) else { throw InstantClientError.invalidResponse }
        try persist(entry, queue: queue, uploads: pending, voice: voice, scope: scope)
    }

    func adopt(_ entry: ChatSend, voice: Data?, scope: String) throws {
        restore(scope)
        guard var queue = queues[scope] else { throw InstantClientError.invalidResponse }
        guard queue.adopt(entry, scope: scope) else {
            guard queue.entries.contains(where: { $0.id == entry.id }) else { throw InstantClientError.invalidResponse }
            return
        }
        try persist(entry, queue: queue, uploads: [], voice: voice, scope: scope)
    }

    private func persist(_ entry: ChatSend, queue: ChatSendQueue, uploads pending: [ComposerUpload], voice: Data?, scope: String) throws {
        let folder = messageDirectory(scope: scope, id: entry.id)
        do {
            if !pending.isEmpty || voice != nil {
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                for upload in pending {
                    guard UUID(uuidString: upload.file.id) != nil else { throw InstantClientError.invalidResponse }
                    let kept = folder.appendingPathComponent(upload.file.id)
                    if let source = upload.source, (try? VideoWork.clone(source, to: kept)) != nil { continue }
                    try upload.bytes.write(to: kept, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                }
                if let voice { try voice.write(to: folder.appendingPathComponent(Self.voiceFile), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
            }
            try save(queue, scope: scope)
        } catch {
            try? FileManager.default.removeItem(at: folder)
            throw error
        }
        uploads[entry.id] = Dictionary(uniqueKeysWithValues: pending.compactMap { item in item.job.map { (item.file.id, $0) } })
    }

    func keepVoice(_ entry: ChatSend, audio: Data, scope: String) {
        restore(scope)
        var entry = entry
        if queues[scope]?.canSend == false, entry.delivery.phase == .preparing { entry.delivery.hold(Self.voiceOverLimit) }
        do { try adopt(entry, voice: audio, scope: scope) }
        catch {
            entry.delivery.hold(Self.voiceUnsaved)
            unsaved[scope, default: []].append(Unsaved(entry: entry, audio: audio))
        }
    }

    func voiceClip(_ entry: ChatSend) async throws -> Data {
        let url = messageDirectory(scope: entry.delivery.scope, id: entry.id).appendingPathComponent(Self.voiceFile), encode = encode
        return try await Task.detached(priority: .userInitiated) {
            guard FileManager.default.fileExists(atPath: url.path) else { throw MissingChatUpload() }
            let kept = try Data(contentsOf: url, options: .mappedIfSafe)
            guard let samples = VoiceTape.samples(kept) else { return kept }
            let clip = try encode(samples)
            try clip.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            return clip
        }.value
    }

    func retry(_ id: String, scope: String, after sequence: Int? = nil) -> Bool {
        if let held = unsaved[scope]?.first(where: { $0.entry.id == id }) {
            var entry = held.entry
            entry.delivery.requeue()
            entry.afterSequence = sequence ?? entry.afterSequence
            guard (try? adopt(entry, voice: held.audio, scope: scope)) != nil else { return false }
            unsaved[scope]?.removeAll { $0.entry.id == id }
            return true
        }
        guard var queue = queues[scope], queue.retry(id, scope: scope, after: sequence) else { return false }
        return (try? save(queue, scope: scope)) != nil
    }

    func sendWithoutFile(_ id: String, scope: String, after sequence: Int? = nil) -> Bool {
        guard var queue = queues[scope], queue.sendWithoutFile(id, scope: scope, after: sequence) else { return false }
        return (try? save(queue, scope: scope)) != nil
    }

    func delete(_ id: String, scope: String) -> Bool {
        if unsavedVoice(id, scope: scope) != nil {
            unsaved[scope]?.removeAll { $0.entry.id == id }
            return true
        }
        guard var queue = queues[scope], queue.removeFailure(id, scope: scope), (try? save(queue, scope: scope)) != nil else { return false }
        discardBytes(id, scope: scope)
        return true
    }

    func removeDeleted(_ messageIDs: Set<String>, scope: String) {
        guard var queue = queues[scope], !messageIDs.isEmpty else { return }
        let removed = queue.entries.filter { entry in
            entry.delivery.phase != .sending && (entry.receipt.map { messageIDs.contains($0.messageID) } == true
                || entry.delivery.serverMessageId.map(messageIDs.contains) == true)
        }.map(\.id)
        guard !removed.isEmpty else { return }
        queue.entries.removeAll { removed.contains($0.id) }
        guard (try? save(queue, scope: scope)) != nil else { return }
        for id in removed { discardBytes(id, scope: scope) }
    }

    func discardAll(_ scope: String) throws {
        guard workers[scope] == nil else { throw CancellationError() }
        let folder = index(scope).deletingLastPathComponent()
        if FileManager.default.fileExists(atPath: folder.path) { try FileManager.default.removeItem(at: folder) }
        for entry in queues[scope]?.entries ?? [] { for job in uploads.removeValue(forKey: entry.id)?.values ?? [:].values { job.cancel() } }
        queues[scope] = nil
        unsaved[scope] = nil
        unavailable.remove(scope)
    }

    func erase(_ scope: String) async throws {
        workers[scope]?.cancel()
        await workers[scope]?.value
        try discardAll(scope)
    }

    func drain(_ scope: String, client: InstantClient, check: @escaping Check,
               keep: UploadKeep? = nil, prepare: Prepare? = nil, queuesOffline: Bool = false,
               submit: @escaping Submit, accepted: @escaping Accepted, failed: Failed? = nil) {
        guard workers[scope] == nil, queues[scope]?.next(scope: scope) != nil else { return }
        workers[scope] = Task { [self] in
            defer { workers[scope] = nil }
            while var entry = queues[scope]?.next(scope: scope) {
                let checkEntry = check
                do {
                    try checkEntry()
                    entry.delivery.apply(.attemptStarted, attempt: entry.delivery.attempt + 1)
                    try store(entry)
                    for (position, file) in entry.files.enumerated() {
                        guard case .local(let attachment) = file else { continue }
                        try checkEntry()
                        let job = uploads[entry.id]?[attachment.id]
                        uploads[entry.id]?[attachment.id] = nil
                        let uploaded: UploadedAttachment
                        if let job { uploaded = try await job.value }
                        else {
                            let url = messageDirectory(scope: scope, id: entry.id).appendingPathComponent(attachment.id)
                            guard UUID(uuidString: attachment.id) != nil, FileManager.default.fileExists(atPath: url.path) else { throw MissingChatUpload() }
                            uploaded = try await attachment.upload(Data(contentsOf: url, options: .alwaysMapped), using: client, check: checkEntry, keep: keep, source: url)
                        }
                        try checkEntry()
                        entry.files[position] = .ready(uploaded)
                        try store(entry)
                    }
                    if let prepare {
                        entry = try await prepare(entry, client, checkEntry)
                        try store(entry)
                    }
                    let receipt = try await submit(entry, client, checkEntry)
                    entry.receipt = receipt
                    if let text = receipt.text { entry.delivery.text = text }
                    entry.delivery.apply(.receiptAccepted, receiptKey: receipt.submissionID ?? receipt.messageID, serverMessageId: receipt.messageID)
                    do { try store(entry) }
                    catch { updateInMemory(entry); accepted(entry); return }
                    discardBytes(entry.id, scope: scope)
                    accepted(entry)
                } catch {
                    if queuesOffline, entry.receipt == nil, Self.isOffline(error) {
                        entry.delivery.phase = .preparing
                        entry.waitsForNetwork = true
                        if (try? store(entry)) == nil { updateInMemory(entry) }
                        for task in uploads.removeValue(forKey: entry.id)?.values ?? [:].values { task.cancel() }
                        return
                    }
                    if entry.delivery.phase == .preparing { entry.delivery.apply(.attemptStarted, attempt: entry.delivery.attempt + 1) }
                    let failure = OutgoingAdmissionFailure(error)
                    entry.delivery.apply(.attemptFailed, attempt: entry.delivery.attempt, code: failure.code, retryable: failure.retryable)
                    if (try? store(entry)) == nil { updateInMemory(entry) }
                    for task in uploads.removeValue(forKey: entry.id)?.values ?? [:].values { task.cancel() }
                    if Self.isCancellation(error) { return }
                    failed?(entry, error)
                }
            }
        }
    }

    func stop() async {
        let running = Array(workers.values)
        for worker in running { worker.cancel() }
        for worker in running { await worker.value }
    }

    nonisolated static func isCancellation(_ error: any Error) -> Bool {
        error is CancellationError || (error as? URLError)?.code == .cancelled
    }

    nonisolated static func isOffline(_ error: any Error) -> Bool {
        guard let error = error as? URLError else { return false }
        return [.notConnectedToInternet, .dataNotAllowed, .internationalRoamingOff].contains(error.code)
    }

    func messages(_ scope: String) -> [ChatMessage] {
        entries(scope).map { entry in
            var row = ChatMessage(id: entry.id, role: "user", text: entry.delivery.text, files: entry.readyFiles.map(\.deliveredFile),
                                  createdAt: ChatDayContext.parse(entry.context.currentDate))
            row.delivery = entry.delivery
            row.outboxPosition = ChatOutboxPosition(afterSequence: entry.afterSequence)
            row.startsAgentTurn = entry.startsTurn
            row.addressedTo = entry.mainRoute?.addressedTo
            row.mentions = (entry.mentions ?? []).map { MessageMention(userId: $0.userId, name: $0.name, isSelf: false) }
            row.driveFile = entry.context.file
            row.sticker = entry.sticker
            row.spoken = entry.voice != nil
            if let voice = entry.voice, let length = voice.durationMs {
                row.voiceNote = VoiceNote(fileId: entry.id, durationMs: length, mediaType: voice.mimeType, sizeBytes: 1)
                row.localVoice = messageDirectory(scope: scope, id: entry.id).appendingPathComponent(Self.voiceFile)
                if row.text.isEmpty { row.text = voice.text ?? "" }
            }
            if let id = entry.receipt?.submissionID { row.trace = MessageTrace(turnId: nil, submissionId: id) }
            row.localFiles = entry.files.compactMap { file in
                guard case .local(let attachment) = file, UUID(uuidString: attachment.id) != nil else { return nil }
                let url = messageDirectory(scope: scope, id: entry.id).appendingPathComponent(attachment.id)
                return ChatLocalFile(file: attachment, url: url, waiting: entry.delivery.phase != .failed)
            }
            return row
        }
    }

    func reconcile(_ canonical: [ChatMessage], scope: String, defaults: UserDefaults = .standard) {
        guard var queue = queues[scope] else { return }
        let previous = queue.entries.count
        queue.entries.removeAll { entry in
            guard entry.delivery.phase == .accepted, let receipt = entry.receipt,
                  let message = canonical.first(where: { ChatDeliveryProjection.matches($0, delivery: entry.delivery) }),
                  entry.delivery.text.isEmpty || !message.text.isEmpty else { return false }
            guard entry.readyFiles.allSatisfy({ file in message.files.contains { $0.id == file.deliveredFile.id } }) else { return false }
            if let id = receipt.submissionID { ChatTraceLinks.record(scope: scope, messageID: message.id, submissionID: id, defaults: defaults) }
            return true
        }
        if previous != queue.entries.count { try? save(queue, scope: scope) }
    }

    func removeAccepted(_ id: String, scope: String) {
        guard var queue = queues[scope], let index = queue.entries.firstIndex(where: { $0.id == id && $0.delivery.phase == .accepted }) else { return }
        queue.entries.remove(at: index)
        try? save(queue, scope: scope)
    }

    private func updateInMemory(_ entry: ChatSend) {
        let scope = entry.delivery.scope
        guard let index = queues[scope]?.entries.firstIndex(where: { $0.id == entry.id }) else { return }
        queues[scope]?.entries[index] = entry
    }

    private func store(_ entry: ChatSend) throws {
        let scope = entry.delivery.scope
        guard var queue = queues[scope], let index = queue.entries.firstIndex(where: { $0.id == entry.id }) else { throw CancellationError() }
        queue.entries[index] = entry
        try save(queue, scope: scope)
    }

    private func save(_ queue: ChatSendQueue, scope: String) throws {
        let url = index(scope)
        let folder = url.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var protectedRoot = root
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try protectedRoot.setResourceValues(values)
        try JSONEncoder().encode(queue).write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        queues[scope] = queue
    }

    private static let voiceFile = "voice"

    private func index(_ scope: String) -> URL {
        let hash = SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
        return root.appendingPathComponent(hash, isDirectory: true).appendingPathComponent("queue.json")
    }

    private func messageDirectory(scope: String, id: String) -> URL {
        index(scope).deletingLastPathComponent().appendingPathComponent(id, isDirectory: true)
    }

    private func discardBytes(_ id: String, scope: String) {
        for job in uploads.removeValue(forKey: id)?.values ?? [:].values { job.cancel() }
        try? FileManager.default.removeItem(at: messageDirectory(scope: scope, id: id))
    }
}

private struct MissingChatUpload: Error {}

struct OutgoingAdmissionFailure {
    let code: String
    let retryable: Bool

    init(_ error: any Error) {
        let api = error as? InstantAPIError
        let missingFile = error is MissingChatUpload
        code = missingFile ? "local_upload_missing" : api?.code ?? "unconfirmed"
        if missingFile || DriveFileReference.isUnavailable(error) {
            retryable = false
        } else if let api, (400..<500).contains(api.statusCode), ![401, 408, 425, 429].contains(api.statusCode) {
            retryable = api.retryable
        } else {
            retryable = true
        }
    }
}

struct ChatLocalFilesView: View {
    let files: [ChatLocalFile]
    var failed = false

    var body: some View {
        let images = files.filter { $0.isImage || $0.isVideo }
        VStack(alignment: .trailing, spacing: AppSpace.s2) {
            if !images.isEmpty {
                ScrollView(.horizontal) {
                    HStack(spacing: AppSpace.s2) {
                        if failed { DeliveryFailedMark() }
                        ForEach(images) { file in ChatLocalImageTile(item: file) }
                    }
                }
                .scrollIndicators(.hidden)
                .defaultScrollAnchor(.trailing)
            }
            ForEach(Array(files.filter { !$0.isImage && !$0.isVideo }.enumerated()), id: \.element.id) { index, file in
                ChatLocalFileCard(item: file)
                    .deliveryMark(failed && images.isEmpty && index == 0 ? .failed : .none)
                    .padding(.leading, ConversationStyle.senderInset)
            }
        }
        .frame(maxWidth: .infinity, alignment: .trailing)
    }
}

private struct ChatLocalFileCard: View {
    let item: ChatLocalFile
    @State private var size: String?

    var body: some View {
        ChatFileCard(name: item.file.name, mediaType: item.file.mediaType, size: size, loading: item.waiting,
                     still: FileStillRules.hasPage(name: item.file.name, mediaType: item.file.mediaType) ? .local(item.url) : nil)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(verbatim: size.map { "\(item.file.name), \($0)" } ?? item.file.name))
            .accessibilityValue(item.waiting ? String(localized: "Uploading") : String(localized: "Not sent"))
            .task(id: item.url) {
                let values = try? item.url.resourceValues(forKeys: [.fileSizeKey])
                size = values?.fileSize.map { DeliveredFilesView.size($0) }
            }
    }
}

private struct ChatLocalImageTile: View {
    let item: ChatLocalFile
    @Environment(\.displayScale) private var scale
    @State private var image: UIImage?

    var body: some View {
        Color.clear
            .frame(width: ComposerThumbnail.side, height: ComposerThumbnail.side)
            .background(InstantStyle.secondary)
            .overlay {
                if let image { Image(uiImage: image).resizable().scaledToFill() }
                else { ImpoIcon(item.isVideo ? "file-video" : "photo", size: 20) }
            }
            .overlay {
                if item.waiting {
                    Color.black.opacity(0.38)
                    ProgressView().progressViewStyle(.circular).tint(.white)
                } else if item.isVideo { VideoMark(durationMs: item.file.video?.durationMs, compact: true) }
            }
            .clipShape(RoundedRectangle(cornerRadius: ComposerThumbnail.cornerRadius))
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(verbatim: item.file.name))
            .accessibilityValue(item.waiting ? String(localized: "Uploading") : String(localized: "Not sent"))
            .task(id: item.url) {
                if item.isVideo { image = await VideoPoster.image(item.url, mediaType: FileStillRules.systemMediaType(item.file.mediaType), pixels: Int(ComposerThumbnail.side * scale * 2)) }
                else { image = await ComposerThumbnail.decode(item.url, scale: scale) }
            }
    }
}
