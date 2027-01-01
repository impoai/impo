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
    var footer: ReplyFooter? = nil
    var taskResult: TaskResultLink? = nil
    /// Main Chat replies offer Branch (contracts/branches.md).
    var branchable = false
    var usage: MessageUsage? = nil
    var trace: MessageTrace? = nil
    var identifier: String
    var spacing: CGFloat = 0
    var onReplyLink: ((String) -> Bool)? = nil
    var widgetsEnabled = false
    var delete: (() -> Void)? = nil
    var onWidgetAction: (String) -> Void = { _ in }
    let reply: () -> Void
    @ViewBuilder var attachments: () -> Attachments
    @State private var handle = MarkdownMessageHandle()
    @Environment(\.messageReport) private var report
    /// The first tap disables every reply link of this reply.
    @State private var replied = false
    @Environment(\.messageForward) private var forward

    var body: some View {
        let scope = model.listeningScope
        let allowsWork = model.groupWorkAccess.allowsWork
        let layout = ReplyLayout(text: text)
        let firstText = layout.segments.first { if case .text = $0 { true } else { false } }?.id
        let replyLink = replied ? nil : onReplyLink.map { send in { (label: String) in replied = send(label) } }
        let quote: (() -> Void)? = allowsWork ? { if model.listeningScope == scope, model.groupWorkAccess.allowsWork { reply() } } : nil
        let actions = MarkdownMessageActions(reply: quote, background: UIColor(InstantStyle.paperElevated), foreground: UIColor(InstantStyle.ink),
                                             selectTitle: MessageMenu.selectTitle, extraActions: MessageMenu.forwardActions(forward) + MessageMenu.reportAction(report) + MessageMenu.deleteAction(delete))
        let copy: (() -> Void)? = layout.mapBeforeFirstText ? { UIPasteboard.general.string = layout.readableText }
            : firstText == nil ? nil : { handle.copy() }
        let select: (() -> Void)? = firstText == nil ? nil : { handle.selectText() }
        VStack(alignment: .leading, spacing: spacing) {
            ForEach(layout.segments) { segment in
                let index = segment.id
                switch segment {
                case .text(let markdown, _):
                    // Whole-reply Copy, Share and the action row run on the first text block.
                    AssistantMarkdown(text: markdown, actions: actions, handle: index == firstText ? handle : nil,
                                      onReplyLink: replyLink, readableSuffix: index == firstText ? layout.readableAfterFirstText : nil,
                                      linksPhoneNumbers: showsActions)
                        .accessibilityIdentifier(index == firstText ? identifier : "\(identifier).continued")
                case .widget(let widget, _):
                    MessageActionSurface(text: { layout.readableText }, reply: quote, copy: copy, select: select, delete: delete, spacing: spacing) {
                        // Surfaces are kept per message: the same widget in two replies keeps its own state.
                        GeneratedUIWidget(card: widget, scope: "\(id).\(index)", enabled: widgetsEnabled && allowsWork, send: onWidgetAction)
                    }
                case .map(let places, _):
                    MessageActionSurface(text: { layout.readableText }, reply: quote, copy: copy, select: select, delete: delete, spacing: spacing) {
                        ReplyMapCard(places: places, messageID: showsActions ? id : nil)
                            .id([scope ?? "", id] + places)
                    }
                case .trail(let label, let link, _):
                    MessageActionSurface(text: { layout.readableText }, reply: quote, copy: copy, select: select, delete: delete, spacing: spacing) {
                        FamilyTrailCard(label: label, link: link)
                    }
                case .photos(let label, let link, _):
                    MessageActionSurface(text: { layout.readableText }, reply: quote, copy: copy, select: select, delete: delete, spacing: spacing) {
                        FamilyPhotosCard(label: label, link: link)
                    }
                case .sticker(let label, let sticker, _):
                    MessageActionSurface(text: { layout.readableText }, reply: quote, copy: copy, select: select, delete: delete, spacing: spacing, sticker: sticker) {
                        StickerReply(label: label, id: sticker)
                            .accessibilityIdentifier("\(identifier).sticker")
                    }
                case .game(let label, let link, _):
                    #if os(iOS) && !targetEnvironment(macCatalyst)
                    MessageActionSurface(text: { layout.readableText }, reply: quote, copy: copy, select: select, delete: delete, spacing: spacing) {
                        MiniGameLinkCard(label: label, link: link)
                            .accessibilityIdentifier("\(identifier).game")
                    }
                    #else
                    Text(verbatim: label)
                    #endif
                }
            }
            MessageActionSurface(text: { layout.readableText }, reply: quote, copy: copy, select: select, delete: delete, spacing: spacing) { attachments() }
            if let taskResult { TaskResultButton(link: taskResult, scope: scope) }
            if showsActions || footer != nil {
                ReplyActionsRow(id: id, usage: model.debugMode ? usage : nil, trace: model.debugMode ? trace : nil,
                                copy: copy ?? handle.copy, select: select, branchable: branchable, reply: quote,
                                footer: footer ?? .actions)
            }
        }
        // Each reply is a frosted card on the background, with room on its trailing side (the frosted-green Draft).
        .padding(.horizontal, AppSpace.s3).padding(.top, 14).padding(.bottom, showsActions || footer != nil ? 4 : 14)
        .paperSurface(cornerRadius: 24)
        .padding(.trailing, AppSpace.s2)
    }
}

struct TaskResultButton: View {
    @Environment(AppModel.self) private var model
    @Environment(ConversationsModel.self) private var tasks
    let link: TaskResultLink
    let scope: String?

    var body: some View {
        Button {
            guard let scope, scope == model.listeningScope else { return }
            tasks.route = .detail(link.taskId)
        } label: {
            HStack(spacing: 6) {
                ImpoIcon(link.scheduled ? "clock" : "square-check-big", size: 15)
                    .accessibilityLabel(link.scheduled ? Text("Trigger") : Text("Task"))
                Text(verbatim: link.title).font(AppFont.meta).lineLimit(1).truncationMode(.tail)
                ImpoIcon("chevron-right", size: 13).accessibilityHidden(true)
            }
            .foregroundStyle(InstantStyle.muted)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint("Open task")
        .accessibilityIdentifier("chat.message.openTask")
    }
}

struct PersonMessage<Extras: View>: View {
    let message: ChatMessage
    let identifier: String
    var spacing: CGFloat = 8
    let reply: (() -> Void)?
    var askAgent: MessageMenu.AskAgent? = nil
    var delete: (() -> Void)? = nil
    var gameLinks = false
    @ViewBuilder let extras: () -> Extras
    #if os(iOS) && !targetEnvironment(macCatalyst)
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openURL) private var openURL
    #if IMPO_STORY_PREVIEW
    @Environment(\.openStory) private var openStory
    #endif
    #endif
    @State private var handle = MarkdownMessageHandle()
    @Environment(\.deliveryFailure) private var failure

    var body: some View {
        if let sticker = message.sticker {
            let shown = MessageActionSurface(text: { message.actionText }, reply: reply, askAgent: askAgent, delete: delete, spacing: spacing, sticker: sticker) {
                StickerMessage(id: sticker, emoji: message.text, identifier: identifier)
                extras()
            }
            if let author = message.othersAuthor {
                OthersMessage(author: author, text: "", identifier: identifier, spacing: spacing) { shown }
            } else {
                HStack(spacing: 0) {
                    Spacer(minLength: ConversationStyle.senderInset)
                    shown.deliveryMark(.mark(message.delivery, failure: failure))
                }.frame(maxWidth: .infinity, alignment: .trailing).ownPicture(message.isOwn)
            }
        } else if let note = message.voiceNote {
            let shown = MessageActionSurface(text: { message.text }, reply: message.voiceWords.isEmpty ? nil : reply, askAgent: message.voiceWords.isEmpty ? nil : askAgent,
                                             delete: delete, spacing: spacing, voice: message.id) {
                VoiceNoteBubble(message: message, note: note, identifier: identifier)
                extras()
            }
            if let author = message.othersAuthor {
                OthersMessage(author: author, text: "", identifier: identifier, spacing: spacing) { shown }
            } else {
                HStack(spacing: 0) {
                    Spacer(minLength: ConversationStyle.senderInset)
                    shown.deliveryMark(.mark(message.delivery, failure: failure))
                }.frame(maxWidth: .infinity, alignment: .trailing).ownPicture(message.isOwn)
            }
        } else {
            #if os(iOS) && !targetEnvironment(macCatalyst)
            #if IMPO_STORY_PREVIEW
            if let openStory, let owner = model.activeOwnerID, let invitation = StoryInvitation(message: message) {
                gameCard(StoryTicket(invitation: invitation, own: message.isOwn) {
                    openStory.open(owner, invitation.instanceId)
                }.deliveryMark(.mark(message.delivery, failure: failure)))
            } else { linkBody }
            #else
            linkBody
            #endif
            #else
            textBody
            #endif
        }
    }

    #if os(iOS) && !targetEnvironment(macCatalyst)
    @ViewBuilder private var linkBody: some View {
        let shares = toymixLinks
        if gameLinks && !message.bodyUnavailable && (message.miniGameMessage?.link != nil && model.familyChatActive || !shares.isEmpty) {
            let games = toymixGames(shares)
            gameBody(shares)
                .task(id: ToymixWatch(games: games, active: scenePhase == .active, account: model.accountScope)) {
                    if scenePhase == .active { await model.miniGameChat.cards.watch(games, in: model) }
                }
        } else { textBody }
    }

    private var toymixLinks: [ToymixLink] {
        guard gameLinks, message.role == "user", message.status == "completed", (message.sequence ?? 0) > 0,
              !message.bodyUnavailable, message.miniGameMessage == nil, message.gadget == nil, message.call == nil,
              message.driveFile == nil, message.sticker == nil, message.author?.kind != "gadget" else { return [] }
        return ToymixShare.links(in: message.text)
    }

    private func toymixGames(_ links: [ToymixLink]) -> [String] {
        if let game = message.miniGameMessage?.link?.game { return [game] }
        var games: [String] = []
        for link in links where games.count < ToymixWatch.limit && !games.contains(link.game) { games.append(link.game) }
        return games
    }

    @ViewBuilder private func gameBody(_ shares: [ToymixLink]) -> some View {
        let chat = model.miniGameChat
        if let link = message.miniGameMessage?.link, model.familyChatActive, chat.canOpen(link, messageID: message.id) {
            gameCard(MiniGameMessageButton(game: link.game, link: link, text: message.text) {
                chat.open(link, messageID: message.id, in: model)
            })
        } else if shares.count == 1, let link = shares.first, chat.cards.card(link.game, in: model) != nil,
                  message.mentions.isEmpty, message.addressedTo == nil, let caption = ToymixShare.caption(in: message.text, game: link.game) {
            gameCard(MiniGameMessageButton(game: link.game, opensToymix: !chat.playsHere(link, in: model),
                                           text: caption.isEmpty ? String(localized: "Toymix") : caption) {
                if chat.playsHere(link, in: model) { chat.play(link, in: model) }
                else { openURL(chat.page(link, in: model)) }
            })
        } else if !shares.isEmpty {
            textBody.environment(\.openURL, OpenURLAction { url in
                guard let link = ToymixLink(url), shares.contains(where: { $0.game == link.game }) else { return .systemAction }
                guard chat.playsHere(link, in: model) else { return .systemAction(chat.page(link, in: model)) }
                chat.play(link, in: model)
                return .handled
            })
        } else { textBody }
    }

    @ViewBuilder private func gameCard(_ button: some View) -> some View {
        let card = MessageActionSurface(text: { message.actionText }, reply: reply, askAgent: askAgent,
                                        delete: delete, spacing: spacing) {
            button
            extras()
        }
        if let author = message.othersAuthor {
            OthersMessage(author: author, text: "", identifier: identifier, spacing: spacing) { card }
        } else {
            card.padding(.leading, ConversationStyle.senderInset).frame(maxWidth: .infinity, alignment: .trailing)
                .ownPicture(message.isOwn)
        }
    }
    #endif

    private var gameNeedsUpdate: Bool {
        guard gameLinks, !message.bodyUnavailable, let game = message.miniGameMessage else { return false }
        #if os(iOS) && !targetEnvironment(macCatalyst)
        guard model.familyChatActive else { return false }
        if game.link != nil { return model.miniGameChat.needsUpdate(messageID: message.id) }
        return game == .needsUpdate
        #else
        return game.link != nil || game == .needsUpdate
        #endif
    }

    @ViewBuilder private var textBody: some View {
        let select: (() -> Void)? = message.text.isEmpty ? nil : { handle.selectText() }
        let below = MessageActionSurface(text: { message.actionText }, reply: reply, askAgent: askAgent, select: select, delete: delete, spacing: spacing) {
            if gameNeedsUpdate { LinkUpdateNotice() }
            extras()
        }
        if let author = message.othersAuthor {
            OthersMessage(author: author, text: message.text, identifier: identifier, spacing: spacing,
                          reply: reply, askAgent: askAgent, delete: delete, handle: handle, mentions: message.mentions) { below }
        } else {
            VStack(alignment: .leading, spacing: spacing) {
                if !message.text.isEmpty {
                    ConversationUserMessage(text: message.text, mark: .mark(message.delivery, failure: failure),
                                            reply: reply, askAgent: askAgent, delete: delete, handle: handle, mentions: message.mentions)
                        .accessibilityIdentifier("\(identifier).user")
                }
                below
            }
            .ownPicture(message.isOwn)
        }
    }
}

struct MessageActionSurface<Content: View>: View {
    let text: () -> String
    let reply: (() -> Void)?
    var askAgent: MessageMenu.AskAgent? = nil
    var copy: (() -> Void)? = nil
    var select: (() -> Void)? = nil
    var delete: (() -> Void)? = nil
    var spacing: CGFloat = 8
    var sticker: String? = nil
    var voice: String? = nil
    @ViewBuilder let content: () -> Content
    @Environment(\.messageForward) private var forward
    @Environment(\.messageReport) private var report

    var body: some View {
        let menu = MessageMenu(text: text, reply: reply, askAgent: askAgent, copy: copy, select: select, delete: delete, forward: forward, report: report, sticker: sticker, voice: voice)
        Group(subviews: content()) { parts in
            if !parts.isEmpty {
                VStack(alignment: .leading, spacing: spacing) {
                    ForEach(parts) { part in
                        part.messageMenu(menu, in: RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
                    }
                }
            }
        }
        .environment(\.messageMenu, menu)
    }
}

struct MessageMenu {
    struct AskAgent {
        let title: String
        let perform: () -> Void
    }

    struct ImageActions {
        let copy: () -> Void
        let share: () -> Void
        var saveToPhotos: (() -> Void)? = nil
        var openCode: (() -> Void)? = nil
    }

    struct FileActions {
        var showInFiles: (() -> Void)?
        let download: () -> Void
    }

    struct VideoActions {
        let share: () -> Void
        let save: () -> Void
    }

    let text: () -> String
    let reply: (() -> Void)?
    var askAgent: AskAgent? = nil
    var copy: (() -> Void)? = nil
    var select: (() -> Void)? = nil
    var delete: (() -> Void)? = nil
    var image: ImageActions? = nil
    var file: FileActions? = nil
    var video: VideoActions? = nil
    var forward: MessageForwardMenu? = nil
    var report: (() -> Void)? = nil
    var sticker: String? = nil
    var voice: String? = nil
}

extension EnvironmentValues {
    @Entry var messageMenu: MessageMenu? = nil
}

extension View {
    func messageMenu(_ menu: MessageMenu?, in shape: some Shape) -> some View {
        contentShape(.contextMenuPreview, shape)
            .contextMenu {
                let value = menu?.text() ?? ""
                if let id = menu?.voice {
                    let shown = VoiceNotePlayer.shared.transcripts.contains(id)
                    Button {
                        if shown { VoiceNotePlayer.shared.transcripts.remove(id) } else { VoiceNotePlayer.shared.transcripts.insert(id) }
                    } label: {
                        ImpoLabel(shown ? String(localized: "Hide text") : VoiceNoteText.action, icon: VoiceNoteText.icon)
                    }
                    .accessibilityLabel(shown ? String(localized: "Hide text") : String(localized: "Convert to text"))
                }
                if let menu, !value.isEmpty {
                    if let reply = menu.reply { Button(action: reply) { ImpoLabel(String(localized: "Reply"), icon: "quote") } }
                    if let askAgent = menu.askAgent { Button(action: askAgent.perform) { ImpoLabel(askAgent.title, icon: "sparkles") } }
                    if menu.video == nil {
                        Button {
                            if let image = menu.image { image.copy() } else if let copy = menu.copy { copy() } else { UIPasteboard.general.string = value }
                        } label: {
                            ImpoLabel(String(localized: "Copy"), icon: "copy")
                        }
                    }
                    if let select = menu.select {
                        Button { selectAfterMenuCloses(select) } label: { ImpoLabel(MessageMenu.selectTitle, icon: "text-cursor") }
                    }
                    if let forward = menu.forward {
                        Button(action: forward.forward) { ImpoLabel(MessageMenu.forwardTitle, icon: "send") }
                    }
                    if let video = menu.video {
                        Button(action: video.share) { ImpoLabel(String(localized: "Share"), icon: "share") }
                        Button(action: video.save) { ImpoLabel(String(localized: "Save to Photos"), icon: "download") }
                    } else if let image = menu.image {
                        Button(action: image.share) { ImpoLabel(String(localized: "Share"), icon: "share") }
                    } else {
                        ShareLink(item: value) { ImpoLabel(String(localized: "Share"), icon: "share") }
                    }
                }
                if let sticker = menu?.sticker { StickerAddButton(id: sticker) }
                if let image = menu?.image {
                    if let save = image.saveToPhotos { Button(action: save) { ImpoLabel(SavedPhotoText.save, icon: "image") } }
                    if let openCode = image.openCode { Button(action: openCode) { ImpoLabel(ImageCodeText.open, icon: "maximize") } }
                }
                if let file = menu?.file {
                    if let showInFiles = file.showInFiles {
                        Button(action: showInFiles) { ImpoLabel(DriveText.showInFiles, icon: "folder") }
                    }
                    Button(action: file.download) { ImpoLabel(DriveText.download, icon: "download") }
                }
                if let forward = menu?.forward {
                    Button(action: forward.select) { ImpoLabel(MessageMenu.selectMessagesTitle, icon: "circle-check") }
                }
                if let report = menu?.report {
                    Button(action: report) { ImpoLabel(ContentReportText.title, icon: "flag") }
                }
                if let delete = menu?.delete {
                    Button(role: .destructive, action: delete) { ImpoLabel(String(localized: "Delete"), icon: "trash-2") }
                }
            }
    }
}

extension MessageMenu {
    static let selectTitle = String(localized: "Select text")

    @MainActor static func reportAction(_ report: (() -> Void)?) -> [MarkdownMessageActions.ExtraAction] {
        report.map { [MarkdownMessageActions.ExtraAction(id: "report", title: ContentReportText.title, systemImage: "flag", placement: .afterShare, perform: $0)] } ?? []
    }

    @MainActor static func deleteAction(_ delete: (() -> Void)?) -> [MarkdownMessageActions.ExtraAction] {
        delete.map { [MarkdownMessageActions.ExtraAction(id: "delete", title: String(localized: "Delete"), systemImage: "trash", placement: .afterShare, perform: $0)] } ?? []
    }
}

@MainActor func selectAfterMenuCloses(_ select: @escaping () -> Void) {
    Task { @MainActor in
        try? await Task.sleep(for: .milliseconds(350))
        select()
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
        let split = MessageQuote(draft)
        prefix = split.prefix; quote = split.quote; body = split.body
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

    static func messagePreview(_ quote: String) -> String {
        ResponseDocument(preview(quote)).plainText.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }
}
