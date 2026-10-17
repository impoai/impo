import SwiftUI
import InstantClient
import ImpoMarkdown

struct ConversationAssistantMessage: View {
    @Environment(AppModel.self) private var model
    let id: String
    let text: String
    let reply: () -> Void

    var body: some View {
        let scope = model.listeningScope
        let client = model.listeningClient()
        let actions = MarkdownMessageActions(reply: { if model.listeningScope == scope { reply() } },
            loadFeedback: client.map { api in { @MainActor in
                guard model.listeningScope == scope else { throw CancellationError() }
                let result = try await api.messageFeedback(messageID: id)
                guard model.listeningScope == scope else { throw CancellationError() }
                return result.feedback?.rating
            } }, submitFeedback: client.map { api in { @MainActor rating, requestID in
                guard model.listeningScope == scope else { throw CancellationError() }
                let result = try await api.submitMessageFeedback(messageID: id, rating: rating, clientRequestID: requestID)
                guard model.listeningScope == scope, let saved = result.feedback else { throw CancellationError() }
                return saved.rating
            } }, background: UIColor(InstantStyle.paperElevated), foreground: UIColor(InstantStyle.ink))
        AssistantMarkdown(text: text, actions: actions)
    }
}

/// Quoting prepares a draft; choosing Reply never starts an Agent turn.
func replyDraft(quote: String, draft: String) -> String {
    let excerpt = String(quote.prefix(1500)).components(separatedBy: .newlines).map { "> \($0)" }.joined(separator: "\n")
    return excerpt + (quote.count > 1500 ? "\n> …" : "") + "\n\n" + draft
}
