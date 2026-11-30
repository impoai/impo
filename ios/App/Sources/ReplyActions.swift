import SwiftUI
import LinkPresentation
import InstantClient
import ResponseText

/// The visible row under a finished reply: Copy, Read aloud, Branch (Main Chat only), Share and More, which
/// holds the feedback (contracts/message-actions.md). The long-press menu stays as is.
struct ReplyActionsRow: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(ConversationsModel.self) private var conversations
    let id: String
    let usage: MessageUsage?
    let handle: MarkdownMessageHandle
    /// Main Chat replies can start a branch (contracts/branches.md).
    var branchable = false
    let select: () -> Void
    let reply: () -> Void
    @State private var rating: String?
    @State private var saving = false
    @State private var feedbackRequests: [String: String] = [:]
    @State private var branching = false
    /// One tap's request ID, kept until it succeeds so a retry gets the same branch.
    @State private var branchRequestID: String?
    @State private var sharing = false
    @State private var notice: String?
    private var speech: ReadAloudPlayer { .shared }

    var body: some View {
        let phase = speech.phase(for: id)
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            HStack(spacing: 0) {
                CopyActionButton(identifier: "reply.copy") { speech.cancelPendingRetries(); handle.copy() }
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
                .accessibilityLabel(phase == .idle ? "Read aloud" : "Stop reading")
                .accessibilityIdentifier("reply.readAloud")
                .accessibilityValue(phase == .loading ? "Loading" : phase == .playing ? "Playing" : "")
                if branchable && model.listeningScope != nil { branchButton }
                shareButton
                Menu {
                    Button { speech.cancelPendingRetries(); reply() } label: { ImpoLabel("Reply", icon: "quote") }
                    Button { speech.cancelPendingRetries(); select() } label: { ImpoLabel("Select text", icon: "text-cursor") }
                    Divider()
                    feedbackChoices
                } label: {
                    ImpoIcon("ellipsis").accessibilityHidden(true)
                        .foregroundStyle(InstantStyle.icon)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .accessibilityLabel("More")
                .accessibilityIdentifier("reply.more")
            }
            .padding(.leading, -13)
            if let message = notice ?? (speech.failedMessageID == id ? "Couldn't read this reply aloud" : nil) {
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
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .task(id: id) { await loadFeedback() }
        .onDisappear { speech.stop(messageID: id) }
    }

    private var branchButton: some View {
        Button(action: branch) {
            Group {
                if branching { ProgressView().controlSize(.small).tint(InstantStyle.ink) }
                else { ImpoIcon("git-branch").accessibilityHidden(true) }
            }
            .foregroundStyle(InstantStyle.icon)
            .frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(branching)
        .accessibilityLabel(branching ? "Branching" : "Branch")
        .accessibilityIdentifier("reply.branch")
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
        .accessibilityLabel(sharing ? "Sharing" : "Share")
        .accessibilityIdentifier("reply.share")
    }

    private var feedbackChoices: some View {
        ControlGroup {
            ForEach(Self.feedbackChoices, id: \.value) { choice in
                Toggle(isOn: Binding(get: { rating == choice.value }, set: { _ in submit(choice.value) })) {
                    ImpoLabel(choice.label, icon: choice.icon)
                }
                .disabled(saving)
                .accessibilityIdentifier("reply.feedback.\(choice.value)")
            }
        }
        .controlGroupStyle(.palette)
    }

    static let feedbackChoices: [(value: String, label: String, icon: String)] = [
        ("positive", "Good response", "thumbs-up"),
        ("negative", "Bad response", "thumbs-down"),
    ]

    /// Opens the new conversation the way a sidebar row does; a failure keeps the request ID for the next tap.
    private func branch() {
        speech.cancelPendingRetries()
        guard !branching, let client = model.listeningClient() else { return }
        Haptics.tap()
        let scope = model.listeningScope
        let requestID = branchRequestID ?? UUID().uuidString
        branchRequestID = requestID
        branching = true; notice = nil
        Task {
            defer { branching = false }
            do {
                let taskId = try await client.branchMessage(messageID: id, clientRequestID: requestID)
                guard model.listeningScope == scope else { return }
                branchRequestID = nil
                conversations.route = .detail(taskId)
            } catch {
                guard model.listeningScope == scope else { return }
                show("Couldn't branch this reply")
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
                let share = try await client.shareReply(messageID: id)
                guard model.listeningScope == scope else { return }
                guard let url = URL(string: share.url) else { throw InstantClientError.invalidResponse }
                ShareLinkSheet.present(url: url, title: share.title)
            } catch {
                guard model.listeningScope == scope else { return }
                show("Couldn't share this reply")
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
        let scope = model.listeningScope
        guard let client = model.listeningClient(),
              let result = try? await client.messageFeedback(messageID: id),
              model.listeningScope == scope, !saving else { return }
        rating = result.feedback?.rating
    }

    /// Choosing the saved rating again leaves it; a failed save restores the
    /// previous choice and keeps its request ID so a retry is the same request.
    private func submit(_ value: String) {
        speech.cancelPendingRetries()
        guard rating != value, !saving, let client = model.listeningClient() else { return }
        Haptics.tap()
        let scope = model.listeningScope, previous = rating
        let requestID = feedbackRequests[value] ?? UUID().uuidString
        feedbackRequests[value] = requestID
        rating = value; saving = true; notice = nil
        Task {
            defer { saving = false }
            do {
                let result = try await client.submitMessageFeedback(messageID: id, rating: value, clientRequestID: requestID)
                guard model.listeningScope == scope else { return }
                feedbackRequests.removeAll()
                rating = result.feedback?.rating ?? value
            } catch {
                guard model.listeningScope == scope else { return }
                rating = previous
                show("Could not save feedback")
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
        guard let root = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first?.rootViewController else { return }
        var top = root
        while let next = top.presentedViewController { top = next }
        let sheet = UIActivityViewController(activityItems: [ShareLinkItem(url: url, title: title)], applicationActivities: nil)
        // iPad shows the sheet as a popover; anchor it in the middle of the screen.
        if let popover = sheet.popoverPresentationController {
            popover.sourceView = top.view
            popover.sourceRect = CGRect(x: top.view.bounds.midX, y: top.view.bounds.midY, width: 0, height: 0)
            popover.permittedArrowDirections = []
        }
        top.present(sheet, animated: true)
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
