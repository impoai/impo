import SwiftUI
import InstantClient
import ResponseText

/// A reply's text with its widgets in place (contracts/reply-parts.md, Widgets), the cards delivered with it, then the action row at its end.
struct ConversationAssistantMessage<Attachments: View>: View {
    @Environment(AppModel.self) private var model
    let id: String
    let text: String
    /// Finished replies with text show the visible action row.
    var showsActions = false
    /// Main Chat replies offer Branch (contracts/branches.md).
    var branchable = false
    var usage: MessageUsage? = nil
    var identifier: String
    var spacing: CGFloat = 0
    /// Sends a reply link's label as the next message; set only on the newest
    /// completed reply while nothing runs (contracts/reply-parts.md).
    var onReplyLink: ((String) -> Void)? = nil
    var widgetsEnabled = false
    var onWidgetAction: (String) -> Void = { _ in }
    let reply: () -> Void
    @ViewBuilder var attachments: () -> Attachments
    @State private var handle = MarkdownMessageHandle()
    @State private var selection: String?
    /// The first tap disables every reply link of this reply.
    @State private var replied = false

    var body: some View {
        let scope = model.listeningScope
        let layout = ReplyLayout(text: text)
        let firstText = layout.segments.first { if case .text = $0 { true } else { false } }?.id
        let replyLink = replied ? nil : onReplyLink.map { send in { (label: String) in replied = true; send(label) } }
        let quote = { if model.listeningScope == scope { reply() } }
        MessageActionSurface(text: { layout.readableText }, reply: quote, copy: firstText == nil ? nil : { handle.copy() }, selection: $selection) {
            VStack(alignment: .leading, spacing: spacing) {
                ForEach(layout.segments) { segment in
                    let index = segment.id
                    switch segment {
                    case .text(let markdown, _):
                        // Whole-reply Copy, Share and the action row run on the first text block.
                        AssistantMarkdown(text: markdown, handle: index == firstText ? handle : nil, selectable: false,
                                          onReplyLink: replyLink, readableSuffix: index == firstText ? layout.readableAfterFirstText : nil)
                            .accessibilityIdentifier(index == firstText ? identifier : "\(identifier).continued")
                    case .widget(let widget, _):
                        // Surfaces are kept per message: the same widget in two replies keeps its own state.
                        GeneratedUIWidget(card: widget, scope: "\(id).\(index)", enabled: widgetsEnabled, send: onWidgetAction)
                    case .trail(let label, let link, _):
                        FamilyTrailCard(label: label, link: link)
                    case .photos(let label, let link, _):
                        FamilyPhotosCard(label: label, link: link)
                    }
                }
                attachments()
                if showsActions {
                    ReplyActionsRow(id: id, usage: model.debugMode ? usage : nil, handle: handle, branchable: branchable,
                                    select: { selection = layout.readableText }, reply: quote)
                }
            }
            // Each reply is a frosted card on the background, with room on its trailing side (the frosted-green Draft).
            .padding(.horizontal, 16).padding(.top, 14).padding(.bottom, showsActions ? 4 : 14)
            .paperSurface(cornerRadius: 24)
        }
        .padding(.trailing, 14)
    }
}

struct MessageActionSurface<Content: View>: View {
    let text: () -> String
    let reply: () -> Void
    var copy: (() -> Void)? = nil
    var selection: Binding<String?>? = nil
    @ViewBuilder let content: () -> Content
    @State private var localSelection: String?
    @State private var messageSize: CGSize = .zero

    var body: some View {
        let selected = selection ?? $localSelection
        content()
            .onGeometryChange(for: CGSize.self) { $0.size } action: { messageSize = $0 }
            .contextMenu {
                let value = text()
                if !value.isEmpty {
                    Button(action: reply) { ImpoLabel("Reply", icon: "quote") }
                    Button { if let copy { copy() } else { UIPasteboard.general.string = value } } label: {
                        ImpoLabel("Copy", icon: "copy")
                    }
                    Button { selected.wrappedValue = value } label: { ImpoLabel("Select text", icon: "text-cursor") }
                    ShareLink(item: value) { ImpoLabel("Share", icon: "share") }
                }
            } preview: {
                if messageSize.height > 240 {
                    Text(text().trimmingCharacters(in: .whitespacesAndNewlines).prefix(500))
                        .font(AppFont.body)
                        .foregroundStyle(InstantStyle.ink)
                        .lineLimit(6)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(16)
                        .frame(width: min(messageSize.width, 320))
                        .paperSurface(cornerRadius: 24)
                } else {
                    content().frame(width: messageSize.width, height: messageSize.height)
                }
            }
            .sheet(isPresented: Binding(get: { selected.wrappedValue != nil }, set: { if !$0 { selected.wrappedValue = nil } })) {
                NavigationStack {
                    ScrollView {
                        Text(selected.wrappedValue ?? "").textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading).padding()
                    }
                    .navigationTitle("Select text").navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Copy all") { UIPasteboard.general.string = selected.wrappedValue }
                        }
                        ToolbarItem(placement: .confirmationAction) { Button("Done") { selected.wrappedValue = nil } }
                    }
                }
            }
    }
}

/// Quoting prepares a draft; choosing Reply never starts an Agent turn.
func replyDraft(quote: String, draft: String) -> String {
    let excerpt = String(quote.prefix(1500)).components(separatedBy: .newlines).map { "> \($0)" }.joined(separator: "\n")
    return excerpt + (quote.count > 1500 ? "\n> …" : "") + "\n\n" + draft
}

/// A draft that starts with a Markdown quote, as Reply and Today's Discuss write it: one or more `>` lines, then an empty
/// line. The composer shows the quote in a bar above the field and edits only the text under it; the draft stays one
/// string, so what is sent is unchanged (contracts/brief.md, Discuss).
struct QuotedDraft: Equatable {
    /// The quote block exactly as written, with the empty line after it; empty without a quote.
    let prefix: String
    /// The quoted text without its `>` marks; nil without a quote.
    let quote: String?
    /// The text under the quote: what the field edits.
    let body: String

    init(_ draft: String) {
        guard draft.hasPrefix(">"), let end = draft.range(of: "\n\n"),
              draft[..<end.lowerBound].split(separator: "\n", omittingEmptySubsequences: false).allSatisfy({ $0.hasPrefix(">") }) else {
            prefix = ""; quote = nil; body = draft; return
        }
        prefix = String(draft[..<end.upperBound])
        quote = draft[..<end.lowerBound].split(separator: "\n", omittingEmptySubsequences: false)
            .map { String($0.dropFirst($0.hasPrefix("> ") ? 2 : 1)) }.joined(separator: "\n")
        body = String(draft[end.upperBound...])
    }

    /// The whole draft with new text under the same quote.
    func with(body: String) -> String { prefix + body }

    /// The quote for the bar: one line, without block Markdown marks (headings, list marks, nested quotes); bold and
    /// other inline marks stay for the bar to draw.
    static func preview(_ quote: String) -> String {
        quote.split(whereSeparator: \.isNewline)
            .map { $0.replacingOccurrences(of: #"^\s*(#{1,6}\s+|[-*+]\s+|\d+[.)]\s+|>\s?)+"#, with: "", options: .regularExpression) }
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty && !$0.hasPrefix("```") }
            .joined(separator: " ")
    }
}
