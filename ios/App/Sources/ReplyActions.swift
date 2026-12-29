import SwiftUI
import CryptoKit
import LinkPresentation
import InstantClient
import ResponseText

struct ReplyTrace: Equatable {
    let text: String
    let copied: String

    init(_ trace: MessageTrace, awaitingTurn: Bool = false, clientRequest: Bool = false) {
        if let turn = trace.turnId, !turn.isEmpty { text = turn; copied = turn }
        else if clientRequest { text = String(localized: "Message ID · \(trace.submissionId)"); copied = trace.submissionId }
        else if awaitingTurn { text = trace.submissionId; copied = trace.submissionId }
        else { text = String(localized: "Not sent to Rebyte · \(trace.submissionId)"); copied = trace.submissionId }
    }

    static func outgoing(for message: ChatMessage, debugMode: Bool) -> ReplyTrace? {
        guard debugMode else { return nil }
        if let trace = message.trace { return ReplyTrace(trace, awaitingTurn: !message.traceUnforwarded) }
        guard message.startsAgentTurn, let delivery = message.delivery else { return nil }
        return ReplyTrace(MessageTrace(turnId: nil, submissionId: delivery.clientId), clientRequest: true)
    }
}

enum ChatTraceLinks {
    static func record(scope: String, messageID: String, submissionID: String, defaults: UserDefaults = .standard) {
        var traces = load(scope, defaults: defaults)
        guard traces[messageID]?.submissionId != submissionID else { return }
        traces[messageID] = MessageTrace(turnId: nil, submissionId: submissionID)
        save(traces, scope: scope, defaults: defaults)
    }

    static func learn(_ messages: [ChatMessage], scope: String, defaults: UserDefaults = .standard) {
        let original = load(scope, defaults: defaults)
        let turns = replies(messages)
        let updated = original.mapValues { trace in
            if let reply = turns[trace.submissionId], reply.turnId != nil { return reply }
            return trace
        }
        if updated != original { save(updated, scope: scope, defaults: defaults) }
    }

    static func project(_ messages: [ChatMessage], scope: String, defaults: UserDefaults = .standard) -> [ChatMessage] {
        project(messages, receipts: load(scope, defaults: defaults))
    }

    static func project(_ messages: [ChatMessage], receipts: [String: MessageTrace]) -> [ChatMessage] {
        let turns = replies(messages)
        let finished = Set(messages.compactMap { message in
            message.role == "assistant" && ["completed", "failed", "cancelled"].contains(message.status ?? "") ? message.trace?.submissionId : nil
        })
        var started: Set<String> = []
        let annotated = messages.map { original in
            guard original.role == "user", original.othersAuthor == nil,
                  let trace = original.trace ?? receipts[original.id] else { return original }
            var row = original
            let reply = turns[trace.submissionId]
            row.trace = reply?.turnId != nil ? reply : trace
            row.traceUnforwarded = row.trace?.turnId == nil && finished.contains(trace.submissionId)
            started.insert(trace.submissionId)
            return row
        }
        return annotated.map { original in
            guard original.role == "assistant", let trace = original.trace, started.contains(trace.submissionId) else { return original }
            var row = original
            row.trace = nil
            return row
        }
    }

    private static func replies(_ messages: [ChatMessage]) -> [String: MessageTrace] {
        Dictionary(messages.compactMap { message in
            message.role == "assistant" ? message.trace.map { ($0.submissionId, $0) } : nil
        }, uniquingKeysWith: { first, second in second.turnId != nil ? second : first })
    }

    private static func key(_ scope: String) -> String {
        "instant.chatTrace." + SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private static func load(_ scope: String, defaults: UserDefaults) -> [String: MessageTrace] {
        guard let data = defaults.data(forKey: key(scope)) else { return [:] }
        return (try? JSONDecoder().decode([String: MessageTrace].self, from: data)) ?? [:]
    }

    private static func save(_ traces: [String: MessageTrace], scope: String, defaults: UserDefaults) {
        if let data = try? JSONEncoder().encode(traces) { defaults.set(data, forKey: key(scope)) }
    }
}

struct ReplyTraceLine: View {
    let line: ReplyTrace
    @State private var copied = false

    init(trace: MessageTrace) { self.init(line: ReplyTrace(trace)) }

    init(line: ReplyTrace) { self.line = line }

    var body: some View {
        HStack(spacing: 0) {
            Text(line.text)
                .font(AppFont.scaled(11, design: .monospaced, relativeTo: .caption2))
                .foregroundStyle(InstantStyle.muted)
                .lineLimit(1).truncationMode(.middle)
                .accessibilityIdentifier("reply.trace")
            Button { UIPasteboard.general.string = line.copied; Haptics.tap(); copied = true } label: {
                ImpoIcon(copied ? "check" : "copy", size: 14).accessibilityHidden(true)
                    .foregroundStyle(InstantStyle.muted)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .padding(.vertical, -12)
            .accessibilityLabel("Copy trace ID")
            .accessibilityValue(copied ? String(localized: "Copied") : "")
            .accessibilityIdentifier("reply.trace.copy")
            .task(id: copied) {
                guard copied else { return }
                try? await Task.sleep(for: .seconds(2)); copied = false
            }
        }
    }
}

struct OutgoingTraceLine: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage

    var body: some View {
        if let line = ReplyTrace.outgoing(for: message, debugMode: model.debugMode) {
            ReplyTraceLine(line: line)
                .frame(maxWidth: .infinity, alignment: .trailing)
        }
    }
}

@MainActor final class ReplyFeedbackCache {
    private struct Entry {
        let rating: String?
        let date: Date
    }

    private let reads = SharedRefresh<String?>()
    private var entries: [String: Entry] = [:]

    func kept(_ key: String) -> String? { entries[key]?.rating }

    func load(_ key: String, client: InstantClient, messageID: String) async throws -> String? {
        if let entry = entries[key], Date().timeIntervalSince(entry.date) < 300 { return entry.rating }
        return try await reads.run(key) {
            let began = Date()
            let response = try await client.messageFeedback(messageID: messageID)
            try Task.checkCancellation()
            if let entry = self.entries[key], entry.date > began { return entry.rating }
            let rating = response.feedback?.rating
            self.keep(rating, for: key)
            return rating
        }
    }

    func keep(_ rating: String?, for key: String) {
        if entries.count >= 500, entries[key] == nil, let oldest = entries.min(by: { $0.value.date < $1.value.date }) {
            entries[oldest.key] = nil
        }
        entries[key] = Entry(rating: rating, date: .now)
    }

    func clear() {
        reads.cancelAll()
        entries.removeAll()
    }
}

enum ReplyFooter: Equatable {
    case reserved
    case activity
    case actions
    case ended(String)
}

struct ReplyFooterPlace: ViewModifier {
    let footer: ReplyFooter

    func body(content: Content) -> some View {
        ZStack(alignment: .leading) {
            content.opacity(footer == .actions ? 1 : 0).allowsHitTesting(footer == .actions).accessibilityHidden(footer != .actions)
                .frame(maxWidth: .infinity, alignment: .leading)
                .overlay(alignment: .leading) { if footer == .activity { ReplyActivityLine() } }
            if case .ended(let text) = footer { ReplyStatusLine(text: text) }
        }
    }
}

struct ReplyFooterLine: View {
    let footer: ReplyFooter

    var body: some View {
        LiveReplyActivity(steps: [], live: false).modifier(ReplyFooterPlace(footer: footer))
    }
}

struct ReplyActionsRow: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(ConversationsModel.self) private var conversations
    let id: String
    let usage: MessageUsage?
    var trace: MessageTrace? = nil
    let copy: () -> Void
    let select: (() -> Void)?
    /// Main Chat replies can start a branch (contracts/branches.md).
    var branchable = false
    let reply: (() -> Void)?
    var footer: ReplyFooter = .actions
    @State private var rating: String?
    @State private var showMore = false
    @State private var saving = false
    @State private var feedbackRequests: [String: String] = [:]
    @State private var branching = false
    /// One tap's request ID, kept until it succeeds so a retry gets the same branch.
    @State private var branchRequestID: String?
    @State private var sharing = false
    @State private var notice: String?
    private var speech: ReadAloudPlayer { .shared }
    private var canBranch: Bool { branchable && model.listeningScope != nil && model.groupWorkAccess.allowsWork }

    var body: some View {
        let phase = speech.phase(for: id)
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            HStack(spacing: 0) {
                CopyActionButton(identifier: "reply.copy") { speech.cancelPendingRetries(); copy() }
                Button {
                    guard let client = model.listeningClient() else { return }
                    Haptics.tap()
                    speech.toggle(messageID: id, client: client, keepRecordingSession: listening.isRecording)
                } label: {
                    // Loading or playing, it is the one stop button on screen: the forest circle of a selected circle
                    // button with a white spinner or `square`; idle, the quiet `volume-2`.
                    ZStack {
                        if phase != .idle { Circle().fill(InstantStyle.forest).frame(width: 32, height: 32) }
                        // The app's brand loader is drawn in forest, so the filled circle takes the system spinner in white.
                        if phase == .loading { ProgressView().progressViewStyle(.circular).controlSize(.small).tint(InstantStyle.onForest) }
                        else { ImpoIcon(phase == .playing ? "square" : "volume-2", size: phase == .playing ? 14 : 18).accessibilityHidden(true) }
                    }
                    .foregroundStyle(phase == .idle ? InstantStyle.icon : InstantStyle.onForest)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(phase == .idle ? String(localized: "Read aloud") : String(localized: "Stop reading"))
                .accessibilityIdentifier("reply.readAloud")
                .accessibilityValue(phase == .loading ? String(localized: "Loading") : phase == .playing ? String(localized: "Playing") : "")
                if let reply { replyButton(reply) }
                shareButton
                Button {
                    rating = feedbackKey.flatMap { model.replyFeedback.kept($0) }
                    showMore = true
                } label: {
                    // Branch closes this menu, so its spinner shows here until the new conversation opens.
                    Group {
                        if branching { ProgressView().controlSize(.small).tint(InstantStyle.ink) }
                        else { ImpoIcon("ellipsis").accessibilityHidden(true) }
                    }
                    .foregroundStyle(InstantStyle.icon)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("More")
                .accessibilityValue(branching ? String(localized: "Branching") : "")
                .accessibilityIdentifier("reply.more")
                .popover(isPresented: $showMore, arrowEdge: .bottom) {
                    moreActions.presentationCompactAdaptation(.popover)
                }
            }
            .padding(.leading, -13)
            .modifier(ReplyFooterPlace(footer: footer))
            if let message = notice ?? (speech.failedMessageID == id ? String(localized: "Couldn't read this reply aloud") : nil) {
                Text(message).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    .accessibilityIdentifier("reply.notice")
            }
            if let usage {
                Text(usageLine(usage))
                    .font(AppFont.scaled(11, design: .monospaced, relativeTo: .caption2))
                    .monospacedDigit()
                    .foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .textSelection(.enabled)
                    .accessibilityIdentifier("reply.usage")
            }
            if let trace { ReplyTraceLine(trace: trace) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .onDisappear { speech.stop(messageID: id) }
    }

    private func replyButton(_ reply: @escaping () -> Void) -> some View {
        Button { speech.cancelPendingRetries(); Haptics.tap(); reply() } label: {
            ImpoIcon("quote").accessibilityHidden(true)
                .foregroundStyle(InstantStyle.icon)
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(String(localized: "Reply"))
        .accessibilityIdentifier("reply.reply")
    }

    private var shareButton: some View {
        Button(action: share) {
            Group {
                if sharing { ProgressView().controlSize(.small).tint(InstantStyle.ink) }
                else { ImpoIcon("share").accessibilityHidden(true) }
            }
            .foregroundStyle(InstantStyle.icon)
            .frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(sharing)
        .accessibilityLabel(sharing ? String(localized: "Sharing") : String(localized: "Share"))
        .accessibilityIdentifier("reply.share")
    }

    private var moreActions: some View {
        VStack(alignment: .leading, spacing: 0) {
            if canBranch {
                Button { showMore = false; branch() } label: {
                    ImpoLabel(branching ? String(localized: "Branching") : String(localized: "Branch"), icon: "git-branch").frame(minHeight: 44)
                }
                .disabled(branching)
                .accessibilityIdentifier("reply.branch")
            }
            if let select {
                Button {
                    showMore = false
                    speech.cancelPendingRetries()
                    selectAfterMenuCloses(select)
                } label: { ImpoLabel(MessageMenu.selectTitle, icon: "text-cursor").frame(minHeight: 44) }
            }
            if canBranch || select != nil { Divider() }
            HStack(spacing: 0) {
                ForEach(Self.feedbackChoices, id: \.value) { choice in
                    Button {
                        showMore = false
                        submit(choice.value)
                    } label: {
                        ImpoIcon(rating == choice.value ? choice.icon + ".fill" : choice.icon, size: 20)
                            .frame(maxWidth: .infinity, minHeight: 44).contentShape(Rectangle())
                    }
                    .disabled(saving)
                    .accessibilityLabel(choice.label)
                    .accessibilityAddTraits(rating == choice.value ? .isSelected : [])
                    .accessibilityIdentifier("reply.feedback.\(choice.value)")
                }
            }
        }
        .buttonStyle(.plain)
        .foregroundStyle(InstantStyle.ink)
        .padding(.horizontal, AppSpace.s3)
        .frame(idealWidth: 225)
        .task(id: id) { await loadFeedback() }
    }

    static let feedbackChoices: [(value: String, label: String, icon: String)] = [
        ("positive", String(localized: "Good response"), "thumbs-up"),
        ("negative", String(localized: "Bad response"), "thumbs-down"),
    ]

    /// Opens the new conversation the way a sidebar row does; a failure keeps the request ID for the next tap.
    private func branch() {
        speech.cancelPendingRetries()
        guard model.groupWorkAccess.allowsWork, !branching, let client = model.listeningClient() else { return }
        Haptics.tap()
        let scope = model.listeningScope
        let requestID = branchRequestID ?? UUID().uuidString
        branchRequestID = requestID
        branching = true; notice = nil
        Task {
            defer { branching = false }
            do {
                guard model.groupWorkAccess.allowsWork, model.listeningScope == scope else { return }
                let taskId = try await client.branchMessage(messageID: id, clientRequestID: requestID)
                guard model.listeningScope == scope else { return }
                branchRequestID = nil
                conversations.route = .detail(taskId)
            } catch {
                guard model.listeningScope == scope else { return }
                show(String(localized: "Couldn't branch this reply"))
            }
        }
    }

    /// Makes (or reuses) the reply's public link, then opens the system share sheet with it (contracts/shares.md).
    private func share() {
        speech.cancelPendingRetries()
        guard !sharing, let client = model.listeningClient() else { return }
        Haptics.tap()
        let scope = model.listeningScope
        sharing = true; notice = nil
        Task {
            defer { sharing = false }
            do {
                let (share, omittedFiles) = try await client.shareReply(messageID: id)
                guard model.listeningScope == scope else { return }
                guard let url = URL(string: share.url) else { throw InstantClientError.invalidResponse }
                ShareLinkSheet.present(url: url, title: share.title, omittedFiles: omittedFiles)
            } catch {
                guard model.listeningScope == scope else { return }
                show(String(localized: "Couldn't share this reply"))
            }
        }
    }

    private func show(_ message: String) {
        notice = message
        Task {
            try? await Task.sleep(for: .seconds(3))
            if notice == message { notice = nil }
        }
    }

    private func loadFeedback() async {
        guard let key = feedbackKey, let client = model.listeningClient() else { return }
        do {
            let result = try await model.replyFeedback.load(key, client: client, messageID: id)
            if feedbackKey == key && !saving { rating = result }
        } catch {}
    }

    private var feedbackKey: String? {
        model.listeningScope.map { $0 + "|" + id }
    }

    /// Choosing the saved rating again leaves it; a failed save restores the
    /// previous choice and keeps its request ID so a retry is the same request.
    private func submit(_ value: String) {
        speech.cancelPendingRetries()
        guard rating != value, !saving, let client = model.listeningClient() else { return }
        Haptics.tap()
        let key = feedbackKey, previous = rating
        let requestID = feedbackRequests[value] ?? UUID().uuidString
        feedbackRequests[value] = requestID
        rating = value; saving = true; notice = nil
        Task {
            defer { saving = false }
            do {
                let result = try await client.submitMessageFeedback(messageID: id, rating: value, clientRequestID: requestID)
                guard let key, feedbackKey == key else { return }
                feedbackRequests.removeAll()
                rating = result.feedback?.rating ?? value
                model.replyFeedback.keep(rating, for: key)
            } catch {
                guard feedbackKey == key else { return }
                rating = previous
                show(String(localized: "Could not save feedback"))
            }
        }
    }
}

/// The system share sheet for a reply's public link: the link, with the reply's title as the subject and the preview title.
/// The system share sheet with a public link (contracts/shares.md): replies, Rewind Notes, Today posts and Shared links.
@MainActor enum ShareLinkSheet {
    /// Opens the sheet for a share the server returned; false when its URL is unusable.
    @discardableResult static func present(_ share: Share) -> Bool {
        guard let url = URL(string: share.url) else { return false }
        present(url: url, title: share.title)
        return true
    }
    static func present(url: URL, title: String) {
        present(items: [ShareLinkItem(url: url, title: title)])
    }
    static func present(url: URL, title: String, omittedFiles: Int) {
        guard omittedFiles > 0, let top = topController else { present(url: url, title: title); return }
        let message = omittedFiles == 1
            ? String(localized: "1 file is not in this link. It is too large, there are too many files, or it couldn't be copied.")
            : String(localized: "\(omittedFiles) files are not in this link. They are too large, there are too many files, or they couldn't be copied.")
        let alert = UIAlertController(title: String(localized: "Some files are not in this link"), message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: String(localized: "Cancel"), style: .cancel))
        alert.addAction(UIAlertAction(title: String(localized: "Share"), style: .default) { _ in present(url: url, title: title) })
        top.present(alert, animated: true)
    }
    static func present(file: URL) -> Bool { present(items: [file]) }

    private static var topController: UIViewController? {
        var top = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first?.rootViewController
        while let next = top?.presentedViewController { top = next }
        return top
    }

    @discardableResult private static func present(items: [Any]) -> Bool {
        guard let top = topController else { return false }
        let sheet = UIActivityViewController(activityItems: items, applicationActivities: nil)
        // iPad shows the sheet as a popover; anchor it in the middle of the screen.
        if let popover = sheet.popoverPresentationController {
            popover.sourceView = top.view
            popover.sourceRect = CGRect(x: top.view.bounds.midX, y: top.view.bounds.midY, width: 0, height: 0)
            popover.permittedArrowDirections = []
        }
        top.present(sheet, animated: true)
        return true
    }
}

private final class ShareLinkItem: NSObject, UIActivityItemSource {
    let url: URL
    let title: String
    init(url: URL, title: String) { self.url = url; self.title = title }
    func activityViewControllerPlaceholderItem(_ activityViewController: UIActivityViewController) -> Any { url }
    func activityViewController(_ activityViewController: UIActivityViewController, itemForActivityType activityType: UIActivity.ActivityType?) -> Any? { url }
    func activityViewController(_ activityViewController: UIActivityViewController, subjectForActivityType activityType: UIActivity.ActivityType?) -> String { title }
    func activityViewControllerLinkMetadata(_ activityViewController: UIActivityViewController) -> LPLinkMetadata? {
        let metadata = LPLinkMetadata()
        metadata.originalURL = url; metadata.url = url; metadata.title = title
        return metadata
    }
}

extension ChatMessage {
    var traceRevision: Int {
        [trace?.submissionId ?? "", trace?.turnId ?? "", String(startsAgentTurn), String(traceUnforwarded)].hashValue
    }

    var localFileRevision: Int {
        localFiles.map { $0.id + String($0.waiting) }.hashValue
    }
}
