#if os(iOS) && !targetEnvironment(macCatalyst)
import SwiftUI
import InstantClient

struct ToymixView: View {
    @Environment(AppModel.self) private var model
    let owner: String

    private var space: MessageSyncSpace? {
        guard model.mainChatSync.scope == model.accountScope else { return nil }
        return model.mainChatSync.inventory.first { $0.ownerId == owner && $0.kind == "family" }
    }

    var body: some View {
        if let account = model.accountScope, owner == model.activeOwnerID,
           let client = model.familyClient(), client.ownerID == owner {
            CircleGames(owner: owner, account: account, client: client, space: space)
                .id([account, owner, space?.membershipId, space?.conversationId])
        }
    }
}

private struct CircleGames: View {
    @Environment(AppModel.self) private var model
    let owner: String
    let account: String
    let client: InstantClient
    let space: MessageSyncSpace?

    @State private var games: [ToymixShare] = []
    @State private var gap: MessageSyncGap?
    @State private var loaded = false
    @State private var loadFailed = false
    @State private var retry = 0
    @State private var pagesWithoutNewGames = 0
    private static let automaticPageLimit = 5

    private var sync: MainChatSyncEngine { model.mainChatSync }

    private var current: Bool {
        guard model.accountScope == account, model.activeOwnerID == owner else { return false }
        if sync.unsupported { return true }
        return sync.scope == account && sync.inventory.contains {
            $0.ownerId == owner && $0.kind == "family" && $0.membershipId == space?.membershipId && $0.conversationId == space?.conversationId
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: AppSpace.s2) {
                Text("Toymix").font(AppFont.h2).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
            }
            .frame(minHeight: 44).padding(.horizontal, AppLayout.pageInset)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    if !model.groupWorkAccess.allowsWork { GroupWorkNotice(access: model.groupWorkAccess) }
                    if !games.isEmpty {
                        LazyVStack(spacing: 0) {
                            ForEach(games) { game in
                                ToymixGameRow(share: game)
                                if game.id != games.last?.id { Divider().padding(.leading, 56 + AppSpace.s3) }
                            }
                        }
                        .padding(.horizontal, AppSpace.s3).paperSurface()
                    }
                    if loadFailed {
                        VStack(spacing: AppSpace.s2) {
                            Text("Couldn't load the games.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                            Button("Try again") { Task { await refresh() } }.buttonStyle(SecondaryButtonStyle())
                        }.padding(.vertical, AppSpace.s4).frame(maxWidth: .infinity)
                    } else if let gap {
                        if pagesWithoutNewGames >= Self.automaticPageLimit {
                            Button("Look for games in earlier messages") { pagesWithoutNewGames = 0 }
                                .buttonStyle(SecondaryButtonStyle()).padding(.vertical, AppSpace.s4)
                                .frame(maxWidth: .infinity)
                        } else {
                            ProgressView("Loading earlier games…")
                                .padding(.vertical, AppSpace.s4).frame(maxWidth: .infinity)
                                .primaryPageTask(id: gap) { await earlier(gap) }
                        }
                    } else if !loaded {
                        ProgressView().frame(maxWidth: .infinity).padding(.vertical, AppSpace.s6)
                    } else if games.isEmpty {
                        VStack(spacing: AppSpace.s3) {
                            ToymixMark(size: 60)
                            Text("No games shared yet").font(AppFont.h3)
                            Text("Share a Toymix link, a score, or a game invitation in this Circle to find it here.")
                                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                        }
                        .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity).padding(.horizontal, AppSpace.s5).padding(.vertical, AppSpace.s6)
                        .accessibilityElement(children: .combine).accessibilityIdentifier("toymix.empty")
                    }
                }
                .padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s5)
            }
            .scrollIndicators(.hidden)
            .refreshable { await refresh() }
        }
        .accessibilityElement(children: .contain).accessibilityIdentifier("group.toymix")
        .primaryPageTask(id: [sync.revision, retry, sync.unsupported ? 1 : 0, sync.failure == nil ? 0 : 1]) { await read() }
    }

    private func refresh() async {
        await model.syncAccountMessages(followUpIfRunning: true)?.value
        guard !Task.isCancelled else { return }
        pagesWithoutNewGames = 0
        retry += 1
    }

    private func read() async {
        do {
            let history: ToymixHistory
            if sync.unsupported, let scope = model.conversationScope {
                history = try await ToymixHistory.legacy(scope: scope)
            } else if let space, let database = sync.database, current {
                history = try await MainChatDatabase.toymixHistory(file: database.file, space: space)
            } else {
                games = []
                gap = nil
                loadFailed = sync.failure != nil
                loaded = sync.ready
                return
            }
            guard current, !Task.isCancelled else { return }
            let items = history.games
            if items.count > games.count { pagesWithoutNewGames = 0 }
            games = items
            gap = history.gap
            loaded = true
            loadFailed = false
        } catch {
            if !Task.isCancelled, current { loadFailed = true }
        }
    }

    private func earlier(_ gap: MessageSyncGap) async {
        guard current, !sync.unsupported else { return }
        do {
            try await sync.fill(owner: owner, gap: gap, using: client)
            if current, !Task.isCancelled { pagesWithoutNewGames += 1 }
        } catch {
            if !Task.isCancelled, current { loadFailed = true }
        }
    }
}

private struct ToymixGameRow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    let share: ToymixShare

    var body: some View {
        let chat = model.miniGameChat
        let card = chat.cards.card(share.id, in: model)
        Group {
            switch share.source {
            case .message(let link, let id):
                let canOpen = model.familyChatActive && chat.canOpen(link, messageID: id)
                Button { chat.open(link, messageID: id, in: model) } label: {
                    row(title: card?.title ?? share.displayName, icon: card?.icon, action: canOpen ? link.playAction : nil,
                        symbol: "play", detail: detail(link, id: id, canOpen: canOpen))
                }
                .disabled(!canOpen || !model.groupWorkAccess.allowsWork)
            case .web(let link):
                if chat.playsHere(link, in: model) {
                    Button { chat.play(link, in: model) } label: {
                        row(title: card?.title ?? share.displayName, icon: card?.icon,
                            action: String(localized: "Start game"), symbol: "play")
                    }
                } else {
                    Link(destination: chat.page(link, in: model)) {
                        row(title: card?.title ?? share.displayName, icon: card?.icon,
                            action: String(localized: "Open in Toymix"), symbol: "arrow-up-right")
                    }
                }
            }
        }
        .buttonStyle(RowPressStyle())
        .accessibilityIdentifier("toymix.game." + share.id)
        .primaryPageTask(id: ToymixWatch(games: [share.id], active: scenePhase == .active, account: model.accountScope)) {
            if scenePhase == .active { await chat.cards.watch([share.id], in: model) }
        }
    }

    private func detail(_ link: MiniGameLink, id: String, canOpen: Bool) -> String? {
        if !model.familyChatActive || model.miniGameChat.needsUpdate(messageID: id) {
            return String(localized: "You may need to update Impo to open this link.")
        }
        guard canOpen else { return String(localized: "This game link is no longer available.") }
        return link.sharingNotice(group: model.activeFamilyName ?? FamilyText.family)
    }

    private func row(title: String, icon: Data?, action: String?, symbol: String, detail: String? = nil) -> some View {
        HStack(spacing: AppSpace.s3) {
            if case .web = share.source, icon == nil {
                ToymixMark(size: 56)
            } else {
                MiniGameCover(icon: icon, size: 56, radius: 14)
            }
            VStack(alignment: .leading, spacing: AppSpace.s1) {
                Text(verbatim: title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).lineLimit(2)
                if let detail { Text(verbatim: detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                if let action { Text(verbatim: action).font(AppFont.bodySmall).foregroundStyle(InstantStyle.forest) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if action != nil {
                ImpoIcon(symbol, size: 17).foregroundStyle(InstantStyle.forest)
                    .frame(width: 36, height: 36).background(InstantStyle.forest.opacity(0.1), in: Circle())
                    .accessibilityHidden(true)
            }
        }
        .multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
        .padding(.vertical, AppSpace.s3).contentShape(Rectangle())
    }
}
#endif
