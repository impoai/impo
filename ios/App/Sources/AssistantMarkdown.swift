import SwiftUI
import InstantClient
import ResponseText

/// One native text document keeps selection continuous across all rendered blocks.
/// Reply parts (contracts/reply-parts.md) add a Copy button on each outer quote and
/// show a trailing list of reply links as chips under the text.
struct AssistantMarkdown: View {
    let text: String
    var actions: MarkdownMessageActions? = nil
    var handle: MarkdownMessageHandle? = nil
    var selectable = true
    /// Sends a reply link's label; nil leaves reply links inactive.
    var onReplyLink: ((String) -> Void)? = nil
    /// Readable text after this block that whole-reply Copy and Share include (later blocks of a
    /// reply split around widgets).
    var readableSuffix: String? = nil
    /// Absent in fixtures that render Markdown without the app.
    @Environment(AppModel.self) private var app: AppModel?
    /// The photos of a photo link the person tapped (contracts/reply-parts.md, Photo links).
    @State private var photos: PhotoSheet?
    @State private var selecting = false
    @State private var layoutID = UUID().uuidString
    @State private var quoteFrames: [CGRect] = []
    @ScaledMetric(relativeTo: .body) private var bodySize: CGFloat = 16

    var body: some View {
        let parts = ReplyParts(text)
        // A photo link is a link only on the iPhone the server named as the source of its photos; everywhere else,
        // and for a link without photos, it reads as its label.
        let photoLinks = ReplyParts.photoLinks(in: parts.body, device: app?.sync.deviceID)
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            RenderedResponse(parts.body)
                .markdownMessageMenuStyle(selectable ? .actionsOverlay : .contextMenu)
                .markdownMessageActions(actions)
                .markdownMessageHandle(handle)
                .markdownSelectable(selectable)
                .markdownTheme(ResponseTypography.theme(bodySize: bodySize, replyLinks: onReplyLink != nil, photoLinks: Set(photoLinks.keys)))
                .markdownSelectionColor(InstantStyle.forest)
                .markdownTaskListItemToggleEnabled(false)
                .markdownReadableSuffix([parts.readableChoices, readableSuffix].compactMap { $0 }.joined(separator: "\n\n").nilIfEmpty)
                .onCustomLinkPress(onReplyLink == nil && photoLinks.isEmpty ? nil : { url, label in
                    if ReplyParts.isReplyLink(url.absoluteString) { if !label.isEmpty { onReplyLink?(label) } }
                    else if let link = photoLinks[url.absoluteString.lowercased()] { photos = PhotoSheet(title: link.label, lines: [], ids: link.ids, note: nil) }
                })
                .onMarkdownBlockquoteFrames { frames in if frames != quoteFrames { quoteFrames = frames } }
                .onMarkdownSelectionChanged { selecting = $0 }
                .overlay(alignment: .topLeading) { quoteCopyButtons(parts.quotes) }
            if !parts.choices.isEmpty, onReplyLink != nil { ReplyChips(labels: parts.choices, send: onReplyLink) }
        }
            .sheet(item: $photos) { sheet in PhotoEvidenceSheet(sheet: sheet).swipeToDismiss() }
            .preference(key: ResponseSelectionActiveKey.self, value: selecting)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background {
                GeometryReader { geometry in
                    Color.clear.preference(key: ConversationLayoutRevisionKey.self,
                        value: [layoutID: Int(geometry.size.height.rounded(.up))])
                }
            }
    }

    /// Each button sits on the quote's first line, in the room `ResponseTypography` keeps free.
    private func quoteCopyButtons(_ quotes: [String]) -> some View {
        let leading = ceil(bodySize * 1.65)
        return ForEach(Array(zip(quoteFrames.indices, quotes)), id: \.0) { index, quote in
            CopyActionButton(identifier: "reply.quote.copy") { UIPasteboard.general.string = quote }
                .position(x: quoteFrames[index].maxX - ResponseTypography.quoteTrailingInset / 2,
                          y: quoteFrames[index].minY + leading / 2)
        }
    }
}

/// Reply parts the apps render natively (contracts/reply-parts.md).
struct ReplyParts: Equatable {
    static let replyURL = "ai.impo://reply"
    /// The Markdown rendered as text: the reply without its trailing chip list.
    let body: String
    /// Labels of the trailing list made only of reply links, in list order.
    let choices: [String]
    /// The Copy text of each outer blockquote, in document order.
    let quotes: [String]

    init(_ markdown: String) {
        guard markdown.contains(">") || markdown.localizedCaseInsensitiveContains(Self.replyURL) else {
            body = markdown; choices = []; quotes = []; return
        }
        let document = ResponseDocument(markdown)
        body = document.replyBody; choices = document.replyChoices; quotes = document.quotes
    }

    /// Whole-reply Copy and Share keep the chips' labels, one per line.
    var readableChoices: String? { choices.isEmpty ? nil : choices.joined(separator: "\n") }

    static func isReplyLink(_ destination: String?) -> Bool {
        destination?.trimmingCharacters(in: .whitespaces).lowercased() == replyURL
    }

    /// The photo links of a reply that this iPhone may open, by their address in lower case: only links the server
    /// grounded to `device`, this iPhone's own registered device, with at least one photo. A link for another
    /// device is never opened because an identifier happens to match here (contracts/reply-parts.md, Photo links).
    static func photoLinks(in markdown: String, device: String?) -> [String: PhotoLifeRules.PhotoLink] {
        guard let device = device?.lowercased(), markdown.contains(PhotoLifeRules.photoLinkPrefix) else { return [:] }
        var links: [String: PhotoLifeRules.PhotoLink] = [:]
        for link in PhotoLifeRules.photoLinks(in: markdown) where link.deviceID == device && !link.ids.isEmpty {
            links[(PhotoLifeRules.photoLinkPrefix + device + "/" + link.ids.joined(separator: ",")).lowercased()] = link
        }
        return links
    }

    /// The one reply whose reply links can be tapped: the newest assistant message,
    /// once it is completed, while no submission is running.
    static func activeMessageID(in messages: [ChatMessage], running: Bool) -> String? {
        guard !running, let last = messages.last(where: { $0.role == "assistant" }), last.status == "completed" else { return nil }
        return last.id
    }
}

/// A trailing list of reply links: a wrapping row of quiet chips that send their label.
struct ReplyChips: View {
    let labels: [String]
    let send: ((String) -> Void)?

    var body: some View {
        WrappingFlow(spacing: AppSpace.s2) {
            ForEach(Array(labels.enumerated()), id: \.offset) { index, label in
                Button { Haptics.tap(); send?(label) } label: { Text(label).lineLimit(1).truncationMode(.tail) }
                    .buttonStyle(ChoiceChipStyle(selected: false))
                    .disabled(send == nil)
                    .accessibilityIdentifier("reply.choice.\(index)")
            }
        }
    }
}

/// Copy with the reply actions' feedback (contracts/message-actions.md): `copy`, then `check` for 2 s.
struct CopyActionButton: View {
    let identifier: String
    let copy: () -> Void
    @State private var copied = false

    var body: some View {
        Button { copy(); Haptics.tap(); copied = true } label: {
            ImpoIcon(copied ? "check" : "copy").accessibilityHidden(true)
                .foregroundStyle(InstantStyle.icon)
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(copied ? "Copied" : "Copy")
        .accessibilityIdentifier(identifier)
        .task(id: copied) {
            guard copied else { return }
            try? await Task.sleep(for: .seconds(2)); copied = false
        }
    }
}

/// Chat and tasks share a reading column and quiet, right-aligned user messages.
enum ConversationStyle {
    static let pageInset: CGFloat = AppLayout.pageInset
    static let readingWidth: CGFloat = 768
    static let senderInset: CGFloat = 40
    static let rowGap: CGFloat = AppSpace.s2
    static let replyGap: CGFloat = AppLayout.replyGap
    static let turnGap: CGFloat = AppLayout.turnGap
}

/// The side a user message sits on (contracts/family.md, Others' messages on the left): the reader's own on the right,
/// someone else's on the left. Both bubbles share text style, padding and 21 pt corners; the small 5 pt corner points
/// at the sender, bottom trailing for one's own and top leading (at the picture) for someone else's.
enum MessageSide: Equatable {
    case own, others

    var corners: RectangleCornerRadii {
        switch self {
        case .own: RectangleCornerRadii(topLeading: 21, bottomLeading: 21, bottomTrailing: 5, topTrailing: 21)
        case .others: RectangleCornerRadii(topLeading: 5, bottomLeading: 21, bottomTrailing: 21, topTrailing: 21)
        }
    }

    /// The own colour for one's own (contracts/family.md, Own message colour); the card surface (the composer's fill)
    /// for someone else's, so the two sides read apart.
    var fill: Color { self == .own ? InstantStyle.ownBubble : InstantStyle.card }
    var text: Color { self == .own ? InstantStyle.onOwnBubble : InstantStyle.ink }
}

/// A user message's text in its bubble, without the row around it.
struct MessageBubble: View {
    let text: String
    var side: MessageSide = .own
    var body: some View {
        Text(text).font(AppFont.bodySmall).foregroundStyle(side.text)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.horizontal, 17).padding(.vertical, 13)
            .background(side.fill, in: UnevenRoundedRectangle(cornerRadii: side.corners, style: .continuous))
    }
}

/// The reader's own message: its bubble on the right, at most the row width minus 40 pt.
struct ConversationUserMessage: View {
    let text: String
    var sending = false
    var body: some View {
        HStack(spacing: 0) {
            Spacer(minLength: ConversationStyle.senderInset)
            MessageBubble(text: text).sendingIndicator(sending)
        }.frame(maxWidth: .infinity, alignment: .trailing)
    }
}

struct SendingIndicator: ViewModifier {
    let active: Bool
    func body(content: Content) -> some View {
        content.overlay(alignment: .leading) {
            if active {
                ProgressView().controlSize(.small).tint(InstantStyle.muted)
                    .frame(width: 20, height: 20).offset(x: -28)
                    .accessibilityLabel("Sending").accessibilityIdentifier("message.sending")
            }
        }
    }
}

extension View {
    func sendingIndicator(_ active: Bool) -> some View { modifier(SendingIndicator(active: active)) }
}

/// Shared with renderer tests so acceptance checks exercise the production theme.
enum ResponseTypography {
    /// Room at the trailing edge of quote lines for the quote's Copy button.
    static let quoteTrailingInset: CGFloat = 32

    /// `replyLinks` makes `ai.impo://reply` links tappable, `photoLinks` the photo links of this iPhone (their
    /// addresses); every other non-web link reads as plain text.
    static func theme(bodySize: CGFloat, replyLinks: Bool = false, photoLinks: Set<String> = []) -> MarkdownTheme {
        let scale = bodySize / 16
        let leading = ceil(bodySize * 1.65)
        return MarkdownTheme {
            Paragraph().fontSize(bodySize).lineHeight(leading).marginBottom(16 * scale).foregroundStyle(InstantStyle.ink)
            Heading(1).fontSize(21 * scale, weight: .medium).lineHeight(28 * scale).marginTop(8 * scale).marginBottom(12 * scale).foregroundStyle(InstantStyle.ink)
            Heading(2).fontSize(19 * scale, weight: .medium).lineHeight(26 * scale).marginTop(8 * scale).marginBottom(12 * scale).foregroundStyle(InstantStyle.ink)
            Heading(3).fontSize(17 * scale, weight: .medium).lineHeight(23 * scale).marginTop(8 * scale).marginBottom(10 * scale).foregroundStyle(InstantStyle.ink)
            Heading(4).fontSize(17 * scale, weight: .medium).lineHeight(23 * scale).marginTop(8 * scale).marginBottom(10 * scale).foregroundStyle(InstantStyle.ink)
            Heading(5).fontSize(17 * scale, weight: .medium).lineHeight(23 * scale).marginTop(8 * scale).marginBottom(10 * scale).foregroundStyle(InstantStyle.ink)
            Heading(6).fontSize(17 * scale, weight: .medium).lineHeight(23 * scale).marginTop(8 * scale).marginBottom(10 * scale).foregroundStyle(InstantStyle.muted)
            ResponseText.Link().foregroundStyle(InstantStyle.link).customURLs(photoLinks.union(replyLinks ? [ReplyParts.replyURL] : []))
            ResponseText.List().fontSize(bodySize).foregroundStyle(InstantStyle.ink)
                .bulletColor(InstantStyle.muted).markerColor(InstantStyle.muted)
                .lineHeight(leading).itemSpacing(8 * scale).marginBottom(16 * scale)
                .marginLeft(22 * scale).gapWidth(8 * scale).markerMinWidth(18 * scale)
            Blockquote().fontSize(bodySize).foregroundStyle(InstantStyle.muted).borderColor(InstantStyle.borderStrong)
                .gapWidth(12 * scale).background(.clear).lineHeight(leading).marginBottom(16 * scale)
                .trailingInset(quoteTrailingInset)
            Code().foregroundStyle(InstantStyle.ink).background(InstantStyle.secondary)
            CodeBlock().fontSize(14 * scale).lineHeight(21 * scale).marginBottom(16 * scale).foregroundStyle(InstantStyle.ink)
                .background(InstantStyle.paperElevated).borderColor(InstantStyle.border).borderWidth(1).padding(12).cornerRadius(10)
            ResponseText.Table().fontSize(14 * scale).lineHeight(21 * scale).foregroundStyle(InstantStyle.ink).headerTextColor(InstantStyle.ink)
                .headerBackground(InstantStyle.secondary).rowOddBackground(InstantStyle.secondary.opacity(0.35))
                .borderColor(InstantStyle.border).borderWidth(0.7).cornerRadius(8).cellPaddingVertical(8 * scale).marginBottom(16 * scale)
            MathBlock().fontSize(bodySize).foregroundStyle(InstantStyle.ink).background(.clear).padding(8).textAlignment(.leading)
            ThematicBreak().color(InstantStyle.border)
        }
    }
}

extension AttributedString {
    /// A link to a Sandbox path or another non-web destination cannot open on the device
    /// (delivered files appear as cards instead), so it keeps only its text.
    func webLinksOnly() -> AttributedString {
        var copy = self
        let local = copy.runs.compactMap { run -> Range<AttributedString.Index>? in
            guard let url = run.link else { return nil }
            return ["http", "https", "mailto", "tel"].contains(url.scheme?.lowercased() ?? "") ? nil : run.range
        }
        for range in local { copy[range].link = nil }
        return copy
    }
}

extension ReplyLayout {
    /// Copy and Share of the whole reply run on its first text block; this is the readable rest after
    /// it: later text and each later widget's summary.
    var readableAfterFirstText: String? {
        guard let first = segments.firstIndex(where: { if case .text = $0 { true } else { false } }) else { return nil }
        let rest = segments[(first + 1)...].map(Self.readable)
        return rest.isEmpty ? nil : rest.joined(separator: "\n\n")
    }

    var readableText: String { segments.map(Self.readable).joined(separator: "\n\n") }

    private static func readable(_ segment: Segment) -> String {
        switch segment {
        case .text(let markdown, _): ResponseDocument(markdown).plainText
        case .widget(let widget, _): widget.summary
        case .trail(let label, _, _), .photos(let label, _, _): label
        }
    }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}
