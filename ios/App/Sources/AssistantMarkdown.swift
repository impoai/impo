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
    /// Sends a reply link's label; nil leaves reply links inactive.
    var onReplyLink: ((String) -> Void)? = nil
    /// Readable text after this block that whole-reply Copy and Share include (later blocks of a
    /// reply split around widgets).
    var readableSuffix: String? = nil
    var linksPhoneNumbers = false
    /// Absent in fixtures that render Markdown without the app.
    @Environment(AppModel.self) private var app: AppModel?
    @Environment(RewindMomentRoute.self) private var moments: RewindMomentRoute?
    @Environment(DriveLinkRoute.self) private var files: DriveLinkRoute?
    /// The photos of a photo link the person tapped (contracts/reply-parts.md, Photo links).
    @State private var photos: PhotoSheet?
    @State private var contact: MessageContact?
    @Environment(\.openURL) private var openURL
    @State private var selecting = false
    @State private var layoutID = UUID().uuidString
    @State private var quoteFrames: [CGRect] = []
    @ScaledMetric(relativeTo: ChatType.text.relativeTo) private var bodySize: CGFloat = ChatType.text.size

    var body: some View {
        let _ = ChatOpenMonitor.mark(.markdown, String(text.utf8.count))
        let parts = ReplyParts(text)
        let body = ReplyTextLinks.markdown(parts.body)
        let phones = linksPhoneNumbers ? ReplyPhoneLinks(body).markdown(body) : (text: body, contacts: [:])
        // A photo link is a link only on the iPhone the server named as the source of its photos; everywhere else,
        // and for a link without photos, it reads as its label.
        let photoLinks = ReplyParts.photoLinks(in: parts.body, device: app?.sync.deviceID)
        let rewindLinks = moments != nil && app?.rewindAvailable == true ? RewindMoment.links(in: parts.body) : [:]
        let fileContext = app?.driveLinkContext
        let fileLinks = files != nil && fileContext != nil ? ResponseDocument.driveLinks(in: parts.body) : []
        let customURLs = Set(photoLinks.keys).union(rewindLinks.keys).union(fileLinks.map { $0.url.absoluteString }).union(phones.contacts.keys)
        let menu = actions.map { actions in
            var menu = actions
            if !fileLinks.isEmpty, let files, let app, let fileContext {
                let show = MarkdownMessageActions.ExtraAction(id: "showInFiles", title: DriveText.showInFiles, systemImage: "folder", placement: .afterShare) {
                    files.showInFiles(fileLinks, from: fileContext, using: app)
                }
                menu.extraActions.insert(show, at: menu.extraActions.firstIndex { $0.placement == .afterShare } ?? menu.extraActions.endIndex)
            }
            return menu
        }
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            RenderedResponse(phones.text)
                .markdownMessageMenuStyle(.actionsOverlay)
                .markdownMessageActions(menu)
                .markdownMessageHandle(handle)
                .markdownAccessibilityLabels(MarkdownSpokenText.labels)
                .markdownTheme(ResponseTypography.theme(bodySize: bodySize, replyLinks: onReplyLink != nil, customURLs: customURLs))
                .markdownSelectionColor(InstantStyle.forest)
                .markdownTaskListItemToggleEnabled(false)
                .markdownReadableSuffix([parts.readableChoices, readableSuffix].compactMap { $0 }.joined(separator: "\n\n").nilIfEmpty)
                .markdownPlainText(phones.contacts.isEmpty ? nil : ResponseDocument(parts.body).plainText)
                .onLinkPress { url in
                    if let phone = phones.contacts[url.absoluteString] { contact = MessageContact(phone) }
                    else { openURL(url) }
                }
                .onCustomLinkPress(onReplyLink == nil && customURLs.isEmpty ? nil : { url, label in
                    if ReplyParts.isReplyLink(url.absoluteString) { if !label.isEmpty { onReplyLink?(label) } }
                    else if let link = photoLinks[url.absoluteString.lowercased()] { photos = PhotoSheet(title: link.label, lines: [], ids: link.ids, note: nil) }
                    else if let moment = rewindLinks[url.absoluteString.lowercased()] { moments?.open(moment) }
                    else if let link = DriveLink(url), let app, let fileContext { files?.open(link, from: fileContext, using: app) }
                    else if let phone = phones.contacts[url.absoluteString] { contact = MessageContact(phone) }
                })
                .onMarkdownBlockquoteFrames { frames in if frames != quoteFrames { quoteFrames = frames } }
                .onMarkdownSelectionChanged {
                    selecting = $0
                    if $0 { MarkdownSpokenText.localizeOverlay() }
                }
                .overlay(alignment: .topLeading) { quoteCopyButtons(parts.quotes) }
            if parts.linkNeedsUpdate { LinkUpdateNotice() }
            if !parts.choices.isEmpty, onReplyLink != nil { ReplyChips(labels: parts.choices, send: onReplyLink) }
        }
            .sheet(item: $photos) { sheet in PhotoEvidenceSheet(sheet: sheet).swipeToDismiss() }
            .modifier(MessageContactDialog(contact: $contact))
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
        let leading = ceil(bodySize * ChatType.replyLeading)
        return ForEach(Array(zip(quoteFrames.indices, quotes)), id: \.0) { index, quote in
            CopyActionButton(identifier: "reply.quote.copy") { UIPasteboard.general.string = quote }
                .position(x: quoteFrames[index].maxX - ResponseTypography.quoteTrailingInset / 2,
                          y: quoteFrames[index].minY + leading / 2)
        }
    }
}

struct LinkUpdateNotice: View {
    var body: some View {
        Text("You may need to update Impo to open this link.")
            .font(AppFont.bodySmall)
            .foregroundStyle(InstantStyle.muted)
            .fixedSize(horizontal: false, vertical: true)
    }
}

enum MarkdownSpokenText {
    static var labels: MarkdownAccessibilityLabels {
        MarkdownAccessibilityLabels(
            list: .init(top: .init(bulletPoint: String(localized: "Bullet point"),
                                   orderedItem: String(localized: "List item {n}"),
                                   checkedTask: String(localized: "Task, checked"),
                                   uncheckedTask: String(localized: "Task, not checked")),
                        nested: .init(bulletPoint: String(localized: "Nested bullet point"),
                                      orderedItem: String(localized: "Nested list item {n}"),
                                      checkedTask: String(localized: "Nested task, checked"),
                                      uncheckedTask: String(localized: "Nested task, not checked"))),
            blockquote: .init(quote: String(localized: "Blockquote"), nestedQuote: String(localized: "Nested blockquote")),
            table: .init(row: String(localized: "Row {n}: {content}")),
            image: .init(fallback: String(localized: "Image")),
            codeBlock: .init(copy: String(localized: "Copy code")),
            rotor: .init(headings: String(localized: "Headings"), links: String(localized: "Links"), images: String(localized: "Images"))
        )
    }

    @MainActor static func localizeOverlay() {
        Task { @MainActor in
            let titles = ["message.menu.reply": String(localized: "Reply"),
                          "message.menu.copy": String(localized: "Copy"),
                          "message.menu.share": String(localized: "Share")]
            for scene in UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }) {
                var controller = scene.keyWindow?.rootViewController?.presentedViewController
                while let presented = controller {
                    if let view = presented.viewIfLoaded { localizeButtons(in: view, titles: titles) }
                    controller = presented.presentedViewController
                }
            }
        }
    }

    @MainActor static func localizeButtons(in view: UIView, titles: [String: String]) {
        if let button = view as? UIButton, let id = button.accessibilityIdentifier {
            if let title = titles[id] {
                button.configuration?.title = title
                button.accessibilityLabel = title
            } else if id == "message.menu.dismiss" {
                button.accessibilityLabel = String(localized: "Dismiss message menu")
            }
        }
        for child in view.subviews { localizeButtons(in: child, titles: titles) }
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
    let linkNeedsUpdate: Bool

    init(_ markdown: String) {
        guard markdown.contains(">") || markdown.localizedCaseInsensitiveContains("ai.impo://") else {
            body = markdown; choices = []; quotes = []; linkNeedsUpdate = false; return
        }
        let document = ResponseDocument(markdown)
        body = document.replyBody; choices = document.replyChoices; quotes = document.quotes
        linkNeedsUpdate = document.linkNeedsUpdate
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
        guard !running, let last = messages.last(where: { $0.role == "assistant" }), offersLinks(last) else { return nil }
        return last.id
    }

    static func offersLinks(_ message: ChatMessage) -> Bool {
        message.role == "assistant" && message.status == "completed" && message.taskResult == nil
    }

    static func groupMessage(_ label: String, answering reply: String) -> String {
        let quote = ReplyLayout(text: reply).readableText.trimmingCharacters(in: .whitespacesAndNewlines)
        return quote.isEmpty ? label : replyDraft(quote: quote, draft: label)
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
        .accessibilityLabel(copied ? String(localized: "Copied") : String(localized: "Copy"))
        .accessibilityIdentifier(identifier)
        .task(id: copied) {
            guard copied else { return }
            try? await Task.sleep(for: .seconds(2)); copied = false
        }
    }
}

/// Chat and tasks share a reading column and quiet, right-aligned user messages.
enum ConversationStyle {
    static let pageInset: CGFloat = AppSpace.s4
    static let readingWidth: CGFloat = 768
    static let senderInset: CGFloat = 40
    static let pictureSize: CGFloat = 36
    static let pictureGap: CGFloat = 8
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

struct MessageContact {
    let text: String
    let href: String
    let isPhone: Bool

    init(text: String, href: String, isPhone: Bool) {
        self.text = text; self.href = href; self.isPhone = isPhone
    }

    init(_ link: MessageLink) {
        self.init(text: link.text, href: link.href, isPhone: link.kind == .phone)
    }
}

struct MessageContactDialog: ViewModifier {
    @Environment(\.openURL) private var openURL
    @Binding var contact: MessageContact?

    func body(content: Content) -> some View {
        content.confirmationDialog(contact?.text ?? "", isPresented: Binding(get: { contact != nil }, set: { if !$0 { contact = nil } }),
                                   titleVisibility: .visible, presenting: contact) { link in
            Button(link.isPhone ? String(localized: "Call") : String(localized: "Send email")) { if let url = URL(string: link.href) { openURL(url) } }
            Button(link.isPhone ? String(localized: "Copy number") : String(localized: "Copy address")) { UIPasteboard.general.string = link.text }
            Button("Cancel", role: .cancel) {}
        }
    }
}

/// A user message's text in its bubble, without the row around it.
struct MessageBubble: View {
    let text: String
    var side: MessageSide = .own
    var reply: (() -> Void)? = nil
    var askAgent: MessageMenu.AskAgent? = nil
    var delete: (() -> Void)? = nil
    var handle: MarkdownMessageHandle? = nil
    var mentions: [MessageMention] = []
    @ScaledMetric(relativeTo: ChatType.text.relativeTo) private var size: CGFloat = ChatType.text.size
    @ScaledMetric(relativeTo: ChatType.text.relativeTo) private var leading: CGFloat = ChatType.text.leading
    @State private var selecting = false
    @State private var contact: MessageContact?
    @State private var showsAll = false
    @Environment(\.openURL) private var openURL
    @Environment(\.messageForward) private var forward
    @Environment(\.messageReport) private var report

    var body: some View {
        let parts = MessageQuote.message(text)
        VStack(alignment: side == .own ? .trailing : .leading, spacing: 4) {
            bubble(parts.body)
            if let quote = parts.quote { MessageQuoteBox(quote: quote) }
        }
        .modifier(MessageContactDialog(contact: $contact))
        .sheet(isPresented: $showsAll) { FullMessageView(text: parts.body.trimmingCharacters(in: .newlines)) }
    }

    private func bubble(_ words: String) -> some View {
        let font = UIFont.systemFont(ofSize: size)
        let line = ceil(font.lineHeight + leading)
        let whole = words.trimmingCharacters(in: .newlines)
        let preview = MessageFold.preview(whole)
        let shown = preview ?? whole
        let links = MessageLinks.find(shown).filter { preview == nil || $0.end < shown.utf16.count - 1 }
        let named = MainChatMentions.mentionRanges(shown, names: mentions.map(\.name))
        let fill = side == .others && mentions.contains(where: \.isSelf) ? InstantStyle.accentMuted : side.fill
        let vertical = max(0, ChatType.bubbleEdge - (line - font.lineHeight) / 2)
        let corners = side.corners
        let bubble = MarkdownMessageBubble(insets: NSDirectionalEdgeInsets(top: vertical, leading: ChatType.bubbleSide, bottom: vertical, trailing: ChatType.bubbleSide),
                                           topLeading: corners.topLeading, bottomLeading: corners.bottomLeading,
                                           bottomTrailing: corners.bottomTrailing, topTrailing: corners.topTrailing)
        let extraActions = askAgent.map {
            [MarkdownMessageActions.ExtraAction(id: "askAgent", title: $0.title, systemImage: "sparkles", perform: $0.perform)]
        } ?? []
        let actions = extraActions + MessageMenu.forwardActions(forward) + MessageMenu.reportAction(report) + MessageMenu.deleteAction(delete)
        let menu = reply != nil || !actions.isEmpty
        return VStack(alignment: .leading, spacing: 0) {
            HuggingTextLayout(text: shown, font: font) {
                EnrichedMarkdownText(PlainMarkdown.linked(shown, links: links, mentions: named), flags: PlainMarkdown.flags(for: shown))
                    .markdownMessageMenuStyle(.actionsOverlay)
                    .markdownMessageActions(menu ? MarkdownMessageActions(reply: reply, background: UIColor(fill), foreground: UIColor(side.text),
                                                                           selectTitle: MessageMenu.selectTitle, bubble: bubble,
                                                                           extraActions: actions) : nil)
                    .markdownMessageHandle(handle)
                    .markdownSelectable(menu)
                    .markdownAccessibilityLabels(MarkdownSpokenText.labels)
                    .markdownTheme(PlainMarkdown.theme(size: size, lineHeight: line, color: side.text, link: side == .own ? side.text : InstantStyle.link,
                                                       mention: side == .own ? side.text : InstantStyle.accent))
                    .markdownSelectionColor(side == .own ? side.text : InstantStyle.forest)
                    .markdownSelectionMenu(MarkdownSelectionMenuConfig(copyAsMarkdown: false, copyImageUrl: false))
                    .markdownPlainText(words)
                    .onLinkPress { url in
                        if let link = links.first(where: { $0.href == url.absoluteString }), link.kind != .url { contact = MessageContact(link) } else { openURL(url) }
                    }
                    .onMarkdownSelectionChanged {
                        selecting = $0
                        if $0 { MarkdownSpokenText.localizeOverlay() }
                    }
            }
            .fixedSize(horizontal: false, vertical: true)
            if preview != nil {
                Button { showsAll = true } label: {
                    Text("Show all").font(AppFont.scaled(15, relativeTo: .subheadline).weight(.semibold))
                        .foregroundStyle(side == .own ? side.text : InstantStyle.link)
                        .frame(minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("chat.message.showAll")
            }
        }
            .padding(.horizontal, ChatType.bubbleSide).padding(.vertical, vertical)
            .background(fill, in: UnevenRoundedRectangle(cornerRadii: side.corners, style: .continuous))
            .preference(key: ResponseSelectionActiveKey.self, value: selecting)
    }
}

struct MessageQuoteBox: View {
    let quote: String
    var body: some View {
        let preview = QuotedDraft.messagePreview(quote)
        Text(preview)
            .font(AppFont.scaled(14, relativeTo: .footnote)).foregroundStyle(InstantStyle.muted)
            .lineLimit(2).truncationMode(.tail)
            .padding(.horizontal, 10).padding(.vertical, 6)
            .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
            .accessibilityLabel("Quoted: \(String(describing: preview))")
            .accessibilityIdentifier("message.quote")
    }
}

enum PlainMarkdown {
    static let flags = Md4cFlags(hardSoftBreaks: true, permissiveAutolinks: false, preserveBlankLines: true)
    static let joinedLineLimit = 20

    static func flags(for text: String) -> Md4cFlags {
        var flags = flags
        flags.lineBreaksEndParagraphs = text.utf8.lazy.filter { $0 == 0x0A }.prefix(joinedLineLimit + 1).count > joinedLineLimit
        return flags
    }

    static func theme(size: CGFloat, lineHeight: CGFloat, color: Color, link: Color? = nil, mention: Color? = nil) -> MarkdownTheme {
        MarkdownTheme {
            Paragraph().fontSize(size).lineHeight(lineHeight).marginTop(0).marginBottom(0).foregroundStyle(color)
            ResponseText.Link().foregroundStyle(link ?? color).underline()
            ResponseText.Strong().foregroundStyle(mention ?? color)
        }
    }

    private static let punctuation = Set("!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~")

    static func escaped(_ text: String) -> String { linked(text, links: []) }

    static func linked(_ text: String, links: [MessageLink], mentions: [MentionRange] = []) -> String {
        var output = ""
        var lineStart = true
        func put(_ part: Substring) {
            for character in part {
                if character.isNewline { output.append("\n"); lineStart = true; continue }
                if lineStart && (character == " " || character == "\t") { output.append("\u{200B}") }
                lineStart = false
                if punctuation.contains(character) { output.append("\\") }
                output.append(character)
            }
        }
        var cursor = text.startIndex
        let named = mentions.filter { mention in !links.contains { $0.start < mention.end && mention.start < $0.end } }
        let spans = (links.map { (start: $0.start, end: $0.end, href: Optional($0.href)) } + named.map { (start: $0.start, end: $0.end, href: String?.none) })
            .sorted { $0.start < $1.start }
        for span in spans {
            let start = String.Index(utf16Offset: span.start, in: text), end = String.Index(utf16Offset: span.end, in: text)
            guard start >= cursor else { continue }
            put(text[cursor..<start])
            if let href = span.href {
                output.append("[")
                put(text[start..<end])
                output.append("](<\(href)>)")
            } else {
                if !strongOpens(after: start > text.startIndex ? text[text.index(before: start)] : nil) { output.append("\u{200A}") }
                output.append("**")
                put(text[start..<end])
                output.append("**")
                if !strongCloses(before: text[start..<end].last, next: text[end...].first) { output.append("\u{200A}") }
            }
            cursor = end
        }
        put(text[cursor...])
        return output
    }

    private static func flanks(_ character: Character?) -> Bool {
        guard let character else { return true }
        return character.isWhitespace || punctuation.contains(character) || character.unicodeScalars.allSatisfy {
            switch $0.properties.generalCategory {
            case .connectorPunctuation, .dashPunctuation, .openPunctuation, .closePunctuation, .initialPunctuation, .finalPunctuation, .otherPunctuation: true
            default: false
            }
        }
    }

    private static func strongOpens(after previous: Character?) -> Bool { flanks(previous) }

    private static func strongCloses(before last: Character?, next: Character?) -> Bool { !flanks(last) || flanks(next) }
}

struct HuggingTextLayout: Layout {
    let text: String
    let font: UIFont

    struct Cache {
        var text = ""
        var font: UIFont?
        var widths: [CGFloat: CGFloat] = [:]
    }

    func makeCache(subviews: Subviews) -> Cache { Cache(text: text, font: font) }

    func updateCache(_ cache: inout Cache, subviews: Subviews) {
        if cache.text != text || cache.font != font { cache = makeCache(subviews: subviews) }
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Cache) -> CGSize {
        guard let content = subviews.first else { return .zero }
        let limit = max(1, proposal.width ?? .greatestFiniteMagnitude)
        let used = cache.widths[limit] ?? Self.width(of: text, font: font, limit: limit)
        cache.widths[limit] = used
        let width = min(limit, used)
        return CGSize(width: width, height: content.sizeThatFits(ProposedViewSize(width: width, height: nil)).height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Cache) {
        subviews.first?.place(at: bounds.origin, proposal: ProposedViewSize(width: bounds.width, height: bounds.height))
    }

    static func width(of text: String, font: UIFont, limit: CGFloat) -> CGFloat {
        var used: CGFloat = 0
        for line in text.split(whereSeparator: \.isNewline) {
            used = max(used, (String(line) as NSString).boundingRect(with: CGSize(width: limit, height: .greatestFiniteMagnitude),
                options: [.usesLineFragmentOrigin], attributes: [.font: font], context: nil).width)
            if ceil(used) + 2 >= limit { break }
        }
        return ceil(used) + 2
    }
}

/// The reader's own message: its bubble on the right, at most the row width minus 40 pt.
struct ConversationUserMessage: View {
    let text: String
    var mark: OutgoingDelivery.Presentation = .none
    var reply: (() -> Void)? = nil
    var askAgent: MessageMenu.AskAgent? = nil
    var delete: (() -> Void)? = nil
    var handle: MarkdownMessageHandle? = nil
    var mentions: [MessageMention] = []
    var body: some View {
        HStack(spacing: 0) {
            Spacer(minLength: ConversationStyle.senderInset)
            MessageBubble(text: text, reply: reply, askAgent: askAgent, delete: delete, handle: handle, mentions: mentions).deliveryMark(mark)
        }.frame(maxWidth: .infinity, alignment: .trailing)
    }
}

struct DeliveryFailure {
    let reason: String
    var retryTitle = String(localized: "Retry message")
    var retryIcon = "refresh-cw"
    var retry: (() -> Void)? = nil
    var delete: (() -> Void)? = nil
    var uncertain = false
}

extension DeliveryFailure {
    init?(_ delivery: OutgoingDelivery?, allowsRetry: Bool = true, retry: @escaping () -> Void, delete: (() -> Void)? = nil) {
        guard let delivery, delivery.presentation == .failed else { return nil }
        let reason = delivery.failureCode == ChatOutbox.voiceUnsaved ? String(localized: "This recording is not saved. Free up space and retry before you close Impo.")
            : delivery.failureCode == ChatOutbox.voiceOverLimit ? String(localized: "Too many unsent messages here. Retry or delete one first.")
            : delivery.failureCode == "empty_transcript" ? String(localized: "No speech detected.")
            : delivery.failureCode == "local_upload_missing" ? String(localized: "Not sent. The file is no longer on this device.")
            : delivery.retryable && !delivery.heldVoice ? String(localized: "Couldn't confirm this message.")
            : String(localized: "Not sent")
        self.init(reason: reason, retry: delivery.canRetry && allowsRetry ? retry : nil, delete: delete,
                  uncertain: delivery.retryable && !delivery.heldVoice || delivery.serverMessageId != nil)
    }
}

extension OutgoingDelivery.Presentation {
    static func mark(_ delivery: OutgoingDelivery?, failure: DeliveryFailure?) -> Self {
        failure == nil ? delivery?.presentation ?? .none : .failed
    }
}

extension EnvironmentValues {
    @Entry var deliveryFailure: DeliveryFailure? = nil
}

struct DeliveryFailedMark: View {
    @Environment(\.deliveryFailure) private var failure
    @State private var shown = false
    @State private var confirmingDelete = false

    var body: some View {
        let reason = failure?.reason ?? String(localized: "Not sent")
        Button { shown = true } label: {
            Text(verbatim: "!").font(.system(size: 14, weight: .bold)).foregroundStyle(.white)
                .frame(width: 20, height: 20).background(InstantStyle.unreadRed, in: Circle())
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .frame(width: 20, height: 20)
        .accessibilityLabel(reason)
        .accessibilityIdentifier("message.failed")
        .accessibilityActions {
            if let failure, let retry = failure.retry { Button(failure.retryTitle, action: retry) }
            if failure?.delete != nil { Button("Delete", role: .destructive) { confirmingDelete = true; shown = true } }
        }
        .popover(isPresented: $shown, arrowEdge: .bottom) {
            VStack(alignment: .leading, spacing: 0) {
                Text(reason).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true).frame(minHeight: 44)
                    .accessibilityIdentifier("message.failed.reason")
                if confirmingDelete, let delete = failure?.delete {
                    Text("Delete this unsent message?").font(AppFont.meta).padding(.top, AppSpace.s2)
                    Text(failure?.uncertain == true ? String(localized: "The message may already have reached Impo. Deleting it here does not cancel server work.")
                         : String(localized: "This removes the unsent message from this device."))
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                        .padding(.vertical, AppSpace.s2)
                    Button("Delete", role: .destructive) { shown = false; delete() }.frame(minHeight: 44)
                    Button("Cancel", role: .cancel) { confirmingDelete = false }.frame(minHeight: 44)
                } else {
                    failureActions
                }
            }
            .buttonStyle(.plain)
            .foregroundStyle(InstantStyle.ink)
            .padding(.horizontal, AppSpace.s3)
            .frame(idealWidth: 225)
            .presentationCompactAdaptation(.popover)
        }
        .onChange(of: shown) { _, open in if !open { confirmingDelete = false } }
    }

    @ViewBuilder private var failureActions: some View {
        if let failure, let retry = failure.retry {
            Button { shown = false; retry() } label: { ImpoLabel(failure.retryTitle, icon: failure.retryIcon).frame(minHeight: 44) }
                .accessibilityIdentifier("message.failed.retry")
        }
        if failure?.delete != nil {
            Button(role: .destructive) { confirmingDelete = true } label: { ImpoLabel(String(localized: "Delete"), icon: "trash-2").frame(minHeight: 44) }
                .accessibilityIdentifier("message.failed.delete")
        }
    }
}

struct DeliveryMark: ViewModifier {
    private static let centeredHeight: CGFloat = 400
    let presentation: OutgoingDelivery.Presentation

    func body(content: Content) -> some View {
        content.overlay(alignment: .bottomLeading) {
            Group {
                switch presentation {
                case .none: EmptyView()
                case .indicator:
                    ProgressView().controlSize(.small).tint(InstantStyle.muted)
                        .frame(width: 20, height: 20).offset(x: -28)
                        .accessibilityLabel("Sending").accessibilityIdentifier("message.sending")
                case .failed:
                    DeliveryFailedMark().offset(x: -28)
                }
            }
            .frame(minHeight: 0, maxHeight: Self.centeredHeight)
        }
    }
}

extension View {
    func deliveryMark(_ presentation: OutgoingDelivery.Presentation) -> some View { modifier(DeliveryMark(presentation: presentation)) }
}

/// Shared with renderer tests so acceptance checks exercise the production theme.
enum ResponseTypography {
    /// Room at the trailing edge of quote lines for the quote's Copy button.
    static let quoteTrailingInset: CGFloat = 32

    static func theme(bodySize: CGFloat, replyLinks: Bool = false, customURLs: Set<String> = []) -> MarkdownTheme {
        let scale = bodySize / 16
        let leading = ceil(bodySize * ChatType.replyLeading)
        return MarkdownTheme {
            Paragraph().fontSize(bodySize).lineHeight(leading).marginBottom(16 * scale).foregroundStyle(InstantStyle.ink)
            Heading(1).fontSize(21 * scale, weight: .medium).lineHeight(28 * scale).marginTop(8 * scale).marginBottom(12 * scale).foregroundStyle(InstantStyle.ink)
            Heading(2).fontSize(19 * scale, weight: .medium).lineHeight(26 * scale).marginTop(8 * scale).marginBottom(12 * scale).foregroundStyle(InstantStyle.ink)
            Heading(3).fontSize(17 * scale, weight: .medium).lineHeight(23 * scale).marginTop(8 * scale).marginBottom(10 * scale).foregroundStyle(InstantStyle.ink)
            Heading(4).fontSize(17 * scale, weight: .medium).lineHeight(23 * scale).marginTop(8 * scale).marginBottom(10 * scale).foregroundStyle(InstantStyle.ink)
            Heading(5).fontSize(17 * scale, weight: .medium).lineHeight(23 * scale).marginTop(8 * scale).marginBottom(10 * scale).foregroundStyle(InstantStyle.ink)
            Heading(6).fontSize(17 * scale, weight: .medium).lineHeight(23 * scale).marginTop(8 * scale).marginBottom(10 * scale).foregroundStyle(InstantStyle.muted)
            ResponseText.Link().foregroundStyle(InstantStyle.link).customURLs(customURLs.union(replyLinks ? [ReplyParts.replyURL] : []))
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
        case .map(let places, _): places.joined(separator: "\n")
        case .trail(let label, _, _), .photos(let label, _, _), .sticker(let label, _, _), .game(let label, _, _): label
        }
    }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}
