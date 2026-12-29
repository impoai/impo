import SwiftUI
import InstantClient
import ResponseText

struct MessageForwardMenu: Equatable {
    let id: String
    let forward: () -> Void
    let select: () -> Void

    static func == (a: Self, b: Self) -> Bool { a.id == b.id }
}

extension EnvironmentValues {
    @Entry var messageForward: MessageForwardMenu? = nil
}

extension MessageMenu {
    static let forwardTitle = String(localized: "Forward")
    static let selectMessagesTitle = String(localized: "Select")

    @MainActor static func forwardActions(_ menu: MessageForwardMenu?) -> [MarkdownMessageActions.ExtraAction] {
        guard let menu else { return [] }
        return [MarkdownMessageActions.ExtraAction(id: "forward", title: forwardTitle, systemImage: "send", placement: .afterSelect, perform: menu.forward),
                MarkdownMessageActions.ExtraAction(id: "selectMessages", title: selectMessagesTitle, systemImage: "checkmark.circle", placement: .afterShare, perform: menu.select)]
    }
}

extension AppModel {
    func forwardItem(_ message: ChatMessage, readable: Bool = true) -> ForwardRules.Item {
        let record: Bool = {
            guard message.role == "user" || message.role == "assistant" else { return true }
            if message.call != nil || message.driveFile?.change != nil { return true }
            switch message.gadget {
            case .event?, .liveSession?: return true
            default: return false
            }
        }()
        let kind: ForwardRules.Item.Kind
        if record { kind = .record }
        else if let sticker = message.sticker { kind = .sticker(sticker) }
        else if message.miniGameMessage?.canForwardResult == true { kind = .gameResult }
        else { kind = .message }
        let accepted = message.delivery == nil || message.delivery?.phase == .accepted
        let finished = message.role != "assistant" || (message.status == "completed" && !message.replyOpen)
        let placed = useLiveBackend && message.sequence != nil && accepted && finished && message.localFiles.isEmpty
            && !message.awaitsTranscript && !message.voiceFailed && !message.bodyUnavailable && !message.isReplyPlaceholder
        let text = !readable ? message.text
            : message.role == "assistant" ? ReplyLayout(text: message.text).readableText : MessageQuote.message(message.text).body
        let author = message.role == "assistant" ? assistantName : message.othersAuthor?.name ?? message.author.flatMap { $0.isSelf ? nil : $0.name } ?? accountName
        return ForwardRules.Item(id: message.id, kind: kind, text: text, author: author,
                                 attachmentIds: message.files.compactMap { ForwardRules.attachmentID(fileId: $0.fileId) },
                                 fileNames: message.files.map(\.name), placed: placed)
    }
}

struct ForwardDestination: Hashable {
    let owner: String?
    let name: String
}

@Observable @MainActor final class MessageForwarding {
    struct Pick: Identifiable, Equatable {
        let id: String
        let items: [ForwardRules.Item]
        let sourceOwner: String?
        let account: String?
    }

    struct Notice: Identifiable, Equatable {
        let id = UUID()
        let owner: String?
        let text: String
    }

    struct PersonalDraft: Identifiable, Equatable {
        let id = UUID()
        let account: String?
        let quote: String
        let attachments: [UploadedAttachment]
        let dropped: Int
    }

    private(set) var selection = ForwardRules.Selection()
    private(set) var limitReached = false
    var pick: Pick?
    private(set) var sending: String?
    private(set) var failed: String?
    var notice: Notice?
    var personalDraft: PersonalDraft?

    func menu(for message: ChatMessage, model: AppModel) -> MessageForwardMenu? {
        guard !selection.isActive, model.forwardItem(message, readable: false).isSelectable else { return nil }
        let id = message.id
        return MessageForwardMenu(id: id, forward: { [weak self, weak model] in
            guard let self, let model else { return }
            self.forward(id, model: model)
        }, select: { [weak self, weak model] in
            guard let self, let model else { return }
            self.select(id, model: model)
        })
    }

    func mark(for message: ChatMessage, model: AppModel) -> ForwardRowMark? {
        guard selection.isActive else { return nil }
        guard model.forwardItem(message, readable: false).isSelectable else { return .unavailable }
        return selection.contains(message.id) ? .selected : .open
    }

    func forward(_ id: String, model: AppModel) {
        guard let message = model.visibleChatMessages.first(where: { $0.id == id }) else { return }
        let item = model.forwardItem(message)
        guard item.isSelectable else { return }
        open([item], model: model)
    }

    func select(_ id: String, model: AppModel) {
        guard let message = model.visibleChatMessages.first(where: { $0.id == id }) else { return }
        selection.start(with: model.forwardItem(message, readable: false))
        limitReached = false
    }

    func toggle(_ id: String, model: AppModel) {
        guard let message = model.visibleChatMessages.first(where: { $0.id == id }) else { return }
        let change = selection.toggle(model.forwardItem(message, readable: false))
        limitReached = change == .full
        if change == .added || change == .removed { Haptics.tap() }
    }

    func cancel() {
        guard selection.isActive || limitReached else { return }
        selection.end()
        limitReached = false
    }

    func forwardSelected(model: AppModel) {
        let chosen = Set(selection.ids)
        let items = ForwardRules.ordered(selection.ids, in: model.visibleChatMessages.filter { chosen.contains($0.id) }.map { model.forwardItem($0) })
        guard !items.isEmpty else { return }
        open(items, model: model)
    }

    func canDeleteSelected(model: AppModel) -> Bool {
        let chosen = Set(selection.ids)
        let messages = model.visibleChatMessages.filter { chosen.contains($0.id) }
        return messages.count == chosen.count && ForwardRules.canDelete(selection.ids) { id in
            messages.first { $0.id == id }.map { model.canDeleteChatMessage($0) } ?? false
        }
    }

    func deleteSelected(model: AppModel) {
        guard canDeleteSelected(model: model) else { return }
        let chosen = Set(selection.ids)
        for message in model.visibleChatMessages where chosen.contains(message.id) { model.deleteChatMessage(message) }
        cancel()
    }

    private func open(_ items: [ForwardRules.Item], model: AppModel) {
        failed = nil
        pick = Pick(id: UUID().uuidString.lowercased(), items: items, sourceOwner: model.activeOwnerID, account: model.accountScope)
    }

    func send(_ pick: Pick, to destination: ForwardDestination, model: AppModel) {
        guard sending == nil else { return }
        sending = pick.id
        failed = nil
        model.background { [weak self] model in
            guard let self else { return }
            do {
                guard model.accountScope == pick.account, let account = model.accountClient() else { throw CancellationError() }
                if let owner = destination.owner {
                    let client = account.owner(owner)
                    for message in ForwardRules.outgoing(pick.items, batch: pick.id) {
                        guard model.accountScope == pick.account else { throw CancellationError() }
                        if let messageID = message.gameMessageID {
                            guard let source = pick.sourceOwner else { throw InstantClientError.invalidIdentifier }
                            _ = try await client.forwardMiniGameResult(sourceOwnerID: source, messageID: messageID, clientMessageID: message.clientMessageId)
                            continue
                        }
                        var ids: [String] = []
                        if !message.attachmentIds.isEmpty {
                            ids = try await client.copyAttachments(message.attachmentIds, from: pick.sourceOwner).map(\.attachment.id)
                        }
                        _ = try await client.sendFamilyMessage(clientMessageId: message.clientMessageId, text: message.text, attachmentIds: ids, sticker: message.sticker)
                    }
                    self.notice = Notice(owner: owner, text: String(localized: "Sent to \(destination.name)"))
                    if model.activeOwnerID == owner { _ = model.syncAccountMessages(followUpIfRunning: true) }
                } else {
                    let files = ForwardRules.composerFiles(pick.items)
                    var copies: [CopiedAttachment] = []
                    if !files.ids.isEmpty { copies = try await account.copyAttachments(files.ids, from: pick.sourceOwner) }
                    let quote = ForwardRules.quote(pick.items) { author, text in String(localized: "\(author): \(text)") }
                    self.personalDraft = PersonalDraft(account: pick.account, quote: quote, attachments: copies.map(\.attachment), dropped: files.dropped)
                }
                self.sending = nil
                if self.pick?.id == pick.id { self.pick = nil }
                self.cancel()
                Haptics.success()
            } catch {
                self.sending = nil
                self.failed = pick.id
            }
        }
    }
}

enum ForwardRowMark: Equatable {
    case open, selected, unavailable

    var revision: Int {
        switch self {
        case .open: 1
        case .selected: 2
        case .unavailable: 3
        }
    }
}

extension View {
    func forwardSelection(_ mark: ForwardRowMark?, label: String, identifier: String, toggle: @escaping () -> Void) -> some View {
        modifier(ForwardSelectionRow(mark: mark, label: label, identifier: identifier, toggle: toggle))
    }
}

private struct ForwardSelectionRow: ViewModifier {
    let mark: ForwardRowMark?
    let label: String
    let identifier: String
    let toggle: () -> Void

    func body(content: Content) -> some View {
        let active = mark != nil
        let choosable = active && mark != .unavailable
        HStack(alignment: .center, spacing: active ? AppSpace.s2 : 0) {
            if let mark {
                ForwardCheckMark(selected: mark == .selected).opacity(mark == .unavailable ? 0 : 1).accessibilityHidden(true)
            }
            content.allowsHitTesting(!active).accessibilityHidden(choosable)
        }
        .overlay {
            if choosable {
                Button(action: toggle) { Color.clear.contentShape(Rectangle()) }
                    .buttonStyle(.plain)
                    .accessibilityLabel(label)
                    .accessibilityAddTraits(mark == .selected ? .isSelected : [])
                    .accessibilityIdentifier(identifier)
            }
        }
    }
}

private struct ForwardCheckMark: View {
    let selected: Bool

    var body: some View {
        ZStack {
            Circle().fill(selected ? InstantStyle.forest : Color.clear)
            Circle().strokeBorder(selected ? Color.clear : InstantStyle.borderStrong, lineWidth: 1.5)
            if selected { ImpoIcon("check", size: 13).foregroundStyle(InstantStyle.onForest) }
        }
        .frame(width: 22, height: 22)
        .frame(width: 28)
    }
}

struct ForwardSelectionHeader: View {
    let count: Int
    let cancel: () -> Void

    var body: some View {
        ZStack {
            Text("\(count) selected").font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink)
                .lineLimit(1).accessibilityAddTraits(.isHeader).accessibilityIdentifier("chat.forward.selection.count")
            HStack {
                Button(String(localized: "Cancel"), action: cancel).buttonStyle(TextButtonStyle(fills: false))
                    .accessibilityIdentifier("chat.forward.selection.cancel")
                Spacer(minLength: 0)
            }
        }
        .frame(minHeight: 44)
        .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s2)
    }
}

struct ForwardSelectionBar: View {
    let count: Int
    let canDelete: Bool
    let limitReached: Bool
    let forward: () -> Void
    let delete: () -> Void
    @State private var confirming = false

    var body: some View {
        VStack(spacing: AppSpace.s2) {
            if limitReached {
                Text("You can forward up to 30 messages at a time.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    .frame(maxWidth: .infinity, alignment: .center).accessibilityIdentifier("chat.forward.limit")
            }
            HStack(spacing: AppSpace.s2) {
                Button(action: forward) { ImpoLabel(MessageMenu.forwardTitle, icon: "send") }
                    .buttonStyle(SecondaryButtonStyle()).disabled(count == 0)
                    .accessibilityIdentifier("chat.forward.bar.forward")
                Button(role: .destructive) { confirming = true } label: { ImpoLabel(String(localized: "Delete"), icon: "trash-2") }
                    .buttonStyle(SecondaryButtonStyle()).disabled(!canDelete)
                    .accessibilityIdentifier("chat.forward.bar.delete")
            }
        }
        .padding(.horizontal, 4)
        .confirmationDialog(count == 1 ? String(localized: "Delete this message?") : String(localized: "Delete \(count) messages?"),
                            isPresented: $confirming, titleVisibility: .visible) {
            Button(String(localized: "Delete"), role: .destructive, action: delete)
            Button(String(localized: "Cancel"), role: .cancel) {}
        } message: {
            Text(count == 1 ? String(localized: "After deletion, no one will be able to see this message.")
                 : String(localized: "After deletion, no one will be able to see these messages."))
        }
    }
}

struct ForwardNoticePill: View {
    let notice: MessageForwarding.Notice
    let open: () -> Void
    let dismiss: () -> Void

    var body: some View {
        Button(action: open) {
            HStack(spacing: AppSpace.s2) {
                ImpoIcon("circle-check", size: 16).foregroundStyle(InstantStyle.success).accessibilityHidden(true)
                Text(notice.text).font(AppFont.meta).foregroundStyle(InstantStyle.ink).lineLimit(1)
                ImpoIcon("chevron-right", size: 14).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
            }
            .padding(.vertical, 8).padding(.horizontal, 14)
            .frame(minHeight: 44)
            .paperSurface(cornerRadius: AppRadii.lg)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .accessibilityIdentifier("chat.forward.notice")
        .task(id: notice.id) {
            try? await Task.sleep(for: .seconds(5))
            if !Task.isCancelled { dismiss() }
        }
    }
}

struct ForwardSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(MessageForwarding.self) private var forwarding
    let pick: MessageForwarding.Pick
    @State private var chosen: ForwardDestination?

    var body: some View {
        Group {
            if let chosen { confirmation(chosen) } else { destinations }
        }
        .padding(.horizontal, AppSpace.s2).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .accessibilityElement(children: .contain).accessibilityIdentifier("chat.forward.sheet")
    }

    private var mine: ForwardDestination { ForwardDestination(owner: nil, name: String(localized: "My Impo")) }

    private var destinations: some View {
        let groups = model.shareSpaces.filter { $0.ownerId != nil }
        let showsMine = !model.familyOnly
        return VStack(alignment: .leading, spacing: AppSpace.s2) {
            HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
                Text("Forward to").font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).accessibilityAddTraits(.isHeader)
                Spacer(minLength: AppSpace.s2)
                Button(String(localized: "Cancel")) { forwarding.pick = nil }.buttonStyle(TextButtonStyle(fills: false)).fixedSize()
                    .accessibilityIdentifier("chat.forward.cancel")
            }
            .padding(.horizontal, AppSpace.s3).padding(.top, AppSpace.s5)
            ScrollView {
                LazyVStack(spacing: 0) {
                    if showsMine { row(mine) }
                    ForEach(groups, id: \.key) { space in row(ForwardDestination(owner: space.ownerId, name: space.name)) }
                    if !showsMine && groups.isEmpty {
                        Text("No circles available").font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                            .frame(maxWidth: .infinity, minHeight: 64)
                    }
                }
            }
        }
    }

    private func row(_ destination: ForwardDestination) -> some View {
        let look = model.spaceLook(destination.owner)
        let access = model.groupWorkAccess(for: destination.owner)
        let reason = destination.owner == nil ? nil : access.errorDescription
        let detail = destination.owner == nil ? String(localized: "Just you and \(model.assistantName)") : nil
        return Button {
            Haptics.action()
            chosen = destination
        } label: {
            HStack(spacing: AppSpace.s3) {
                GroupListPicture(picture: look.picture, personal: destination.owner == nil, size: 40)
                    .frame(width: 48, alignment: .leading)
                VStack(alignment: .leading, spacing: 1) {
                    Text(destination.name).font(AppFont.scaled(17)).foregroundStyle(InstantStyle.ink).lineLimit(1).truncationMode(.tail)
                    if let line = reason ?? detail { Text(line).font(AppFont.ui).foregroundStyle(InstantStyle.muted).lineLimit(2) }
                }
                Spacer(minLength: AppSpace.s2)
            }
            .padding(.horizontal, AppSpace.s3).frame(minHeight: 64).contentShape(Rectangle())
        }
        .buttonStyle(RowPressStyle(cornerRadius: AppRadii.lg))
        .disabled(destination.owner != nil && !access.allowsWork)
        .accessibilityHint(reason ?? "")
        .accessibilityIdentifier(destination.owner.map { "chat.forward.destination.\($0.lowercased())" } ?? "chat.forward.destination.personal")
    }

    private func confirmation(_ destination: ForwardDestination) -> some View {
        let sending = forwarding.sending == pick.id
        let failed = forwarding.failed == pick.id
        return VStack(alignment: .leading, spacing: AppSpace.s3) {
            HStack(spacing: AppSpace.s2) {
                Button { chosen = nil } label: { ImpoIcon("chevron-left", size: 18).frame(width: 44, height: 44) }
                    .buttonStyle(ToolbarButtonStyle()).disabled(sending)
                    .accessibilityLabel(String(localized: "Back")).accessibilityIdentifier("chat.forward.back")
                Text(destination.name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).lineLimit(1)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
            }
            .padding(.top, AppSpace.s4)
            ForwardPreview(items: pick.items)
            if failed {
                Text("Couldn't forward. Try again.").font(AppFont.meta).foregroundStyle(InstantStyle.destructive)
                    .accessibilityIdentifier("chat.forward.failed")
            }
            Button {
                forwarding.send(pick, to: destination, model: model)
            } label: {
                Text(sending ? (destination.owner == nil ? String(localized: "Opening…") : String(localized: "Forwarding…"))
                     : destination.owner == nil ? String(localized: "Continue in My Impo") : String(localized: "Send"))
            }
            .buttonStyle(PrimaryButtonStyle()).disabled(sending)
            .accessibilityIdentifier("chat.forward.send")
            Spacer(minLength: 0)
        }
        .padding(.horizontal, AppSpace.s3)
    }
}

private struct ForwardPreview: View {
    let items: [ForwardRules.Item]

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            if items.count > 1 {
                Text("\(items.count) messages").font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.muted)
            }
            ForEach(items.prefix(3), id: \.id) { item in
                let shown = Self.shown(item)
                Text(items.count > 1 ? String(localized: "\(item.author): \(shown)") : shown)
                    .font(AppFont.ui).foregroundStyle(InstantStyle.ink).lineLimit(items.count > 1 ? 1 : 4)
            }
            if items.count > 3 {
                Text(verbatim: "…").font(AppFont.ui).foregroundStyle(InstantStyle.muted)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(AppSpace.s3)
        .paperSurface(cornerRadius: AppRadii.lg)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("chat.forward.preview")
    }

    private static func shown(_ item: ForwardRules.Item) -> String {
        let words = item.text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        return [words, item.fileNames.joined(separator: ", ")].filter { !$0.isEmpty }.joined(separator: " · ")
    }
}

extension View {
    func forwardSheet(_ forwarding: MessageForwarding, model: AppModel) -> some View {
        @Bindable var bindable = forwarding
        return sheet(item: $bindable.pick) { pick in
            ForwardSheet(pick: pick)
                .environment(model).environment(forwarding)
                .presentationDetents([.medium, .large]).presentationDragIndicator(.visible).presentationBackground(InstantStyle.paper)
                .interactiveDismissDisabled(forwarding.sending == pick.id)
        }
    }
}
