#if os(iOS) && !targetEnvironment(macCatalyst)
import SwiftUI
import InstantClient
import MiniGameCatalog

struct MiniGameLaunch: Identifiable {
    let id: String
    let link: MiniGameLink
    let owner: String
    let account: String
}

struct ToymixLaunch: Identifiable {
    let id: String
    let account: String
    let owner: String?
    let page: URL
}

struct MiniGameLinkPlay: Identifiable {
    let id = UUID()
    let playable: PlayableGame
    let account: String
}

@MainActor @Observable final class MiniGameChat {
    enum LinkState { case opening, unavailable }

    var launch: MiniGameLaunch?
    var linked: MiniGameLinkPlay?
    var toymix: ToymixLaunch?
    private var links: [GameLink: LinkState] = [:]
    private var expired = Set<String>()
    private var outdated = Set<String>()
    let cards = ToymixCards()
    @ObservationIgnored private var opening: Task<Void, Never>?

    func state(of link: GameLink) -> LinkState? { links[link] }

    func play(_ link: GameLink, in model: AppModel) {
        guard opening == nil, linked == nil, launch == nil, toymix == nil,
              let account = model.accountScope, let client = model.accountClient() else { return }
        guard MiniGame.isUserID(link.id) else {
            links[link] = .unavailable
            return
        }
        links[link] = .opening
        let source = GameSource(client: client, account: account)
        opening = Task { [weak self, weak model] in
            let playable = try? await GameStore.shared.play(id: link.id, version: link.version, from: source)
            guard let self, !Task.isCancelled else { return }
            self.opening = nil
            guard model?.accountScope == account else {
                self.links[link] = nil
                return
            }
            if let playable, !playable.game.isSystem {
                self.links[link] = nil
                self.linked = MiniGameLinkPlay(playable: playable, account: account)
            } else {
                self.links[link] = .unavailable
            }
        }
    }

    func leaveAccount() {
        opening?.cancel()
        opening = nil
        links.removeAll()
        linked = nil
        toymix = nil
        launch = nil
        cards.leaveAccount()
    }

    func needsUpdate(messageID: String) -> Bool {
        outdated.contains(messageID)
    }

    func canOpen(_ link: MiniGameLink, messageID: String) -> Bool {
        link.version == 1 && UUID(uuidString: messageID) != nil && !expired.contains(messageID) &&
            !outdated.contains(messageID) && !link.game.hasPrefix("u-")
    }

    func playsHere(_ link: ToymixLink, in model: AppModel) -> Bool {
        !link.carriesScore && model.groupWorkAccess.allowsWork && (!model.isFamilyContext || model.familyChatActive) &&
            cards.card(link.game, in: model)?.opensInImpo == true
    }

    func page(_ link: ToymixLink, in model: AppModel) -> URL {
        link.carriesScore ? link.url : cards.card(link.game, in: model)?.url ?? link.url
    }

    func play(_ link: ToymixLink, in model: AppModel) {
        guard opening == nil, linked == nil, launch == nil, toymix == nil, playsHere(link, in: model),
              let account = model.accountScope else { return }
        toymix = ToymixLaunch(id: link.game, account: account, owner: model.activeOwnerID, page: page(link, in: model))
    }

    func open(_ link: MiniGameLink, messageID: String, in model: AppModel) {
        guard launch == nil, linked == nil, toymix == nil, opening == nil, model.familyChatActive, model.groupWorkAccess.allowsWork,
              let owner = model.activeOwnerID, let account = model.accountScope,
              canOpen(link, messageID: messageID) else { return }
        launch = MiniGameLaunch(id: messageID, link: link, owner: owner, account: account)
    }

    func expire(_ messageID: String) {
        expired.insert(messageID)
    }

    func requireUpdate(_ messageID: String) {
        outdated.insert(messageID)
    }
}

struct MiniGameChatHost: ViewModifier {
    @Environment(AppModel.self) private var model

    func body(content: Content) -> some View {
        @Bindable var chat = model.miniGameChat
        content.fullScreenCover(item: $chat.launch) { request in
            if request.owner == model.activeOwnerID, request.account == model.accountScope, model.familyChatActive,
               model.groupWorkAccess.allowsWork, let client = model.familyClient(), client.ownerID == request.owner {
                MiniGameMessageStage(client: client, account: request.account, group: model.activeFamilyName ?? FamilyText.family,
                                     dismiss: { chat.launch = nil }, launch: request)
                    .id(request.id)
            } else {
                Color.clear.onAppear { chat.launch = nil }
            }
        }
        .fullScreenCover(item: $chat.linked) { play in
            if play.account == model.accountScope, let client = model.accountClient() {
                MiniGameLinkStage(play: play, client: client, dismiss: { chat.linked = nil })
                    .id(play.id)
            } else {
                Color.clear.onAppear { chat.linked = nil }
            }
        }
        .fullScreenCover(item: $chat.toymix) { request in
            if request.account == model.accountScope, request.owner == model.activeOwnerID,
               model.groupWorkAccess.allowsWork, !model.isFamilyContext || model.familyChatActive {
                ToymixGameStage(gameID: request.id, account: request.account, owner: request.owner, page: request.page,
                                dismiss: { chat.toymix = nil })
            } else {
                Color.clear.onAppear { chat.toymix = nil }
            }
        }
        .onChange(of: model.activeOwnerID) { _, _ in
            chat.toymix = nil
            chat.launch = nil
            chat.linked = nil
        }
        .onChange(of: model.accountScope) { _, _ in chat.leaveAccount() }
        .task { await ToymixPacks.shared.removeSavedLists() }
    }
}

struct MiniGameLinkStage: View {
    let play: MiniGameLinkPlay
    let client: InstantClient
    let dismiss: () -> Void

    @Environment(\.locale) private var locale
    @State private var failure: String?
    @State private var round = UUID()

    var body: some View {
        ZStack {
            InstantBackground()
            if let failure {
                ContentUnavailableView {
                    VStack(spacing: AppSpace.s3) {
                        ImpoIcon("circle-alert", size: 31)
                        Text("Couldn't open this game.").font(AppFont.h3)
                    }
                } description: {
                    Text(verbatim: failure)
                } actions: {
                    Button("Try again") {
                        self.failure = nil
                        round = UUID()
                    }
                    .buttonStyle(.bordered)
                    Button("Close", action: dismiss).buttonStyle(.bordered)
                }
            } else {
                MiniGamePlay(playable: play.playable, language: MiniGame.language(locale), client: client, account: play.account,
                             group: "", shareRoom: false, source: nil, close: dismiss, revoke: dismiss,
                             fail: { code, _ in failure = code })
                    .id(round)
            }
        }
        .statusBarHidden(failure == nil)
        .persistentSystemOverlays(failure == nil ? .hidden : .automatic)
        .foregroundStyle(InstantStyle.ink)
    }
}

struct ToymixGameStage: View {
    let gameID: String
    let account: String
    var owner: String? = nil
    var page: URL? = nil
    var moment: MiniGameMoment? = nil
    let dismiss: () -> Void

    @Environment(AppModel.self) private var model
    @Environment(\.locale) private var locale
    @Environment(\.openURL) private var openURL
    @State private var playable: PlayableGame?
    @State private var failure: String?
    @State private var attempt = UUID()
    @State private var round = UUID()

    var body: some View {
        ZStack {
            InstantBackground()
            if let failure {
                ContentUnavailableView {
                    VStack(spacing: AppSpace.s3) {
                        ImpoIcon("circle-alert", size: 31)
                        Text("Couldn't open this game.").font(AppFont.h3)
                    }
                } description: {
                    Text(verbatim: failure)
                } actions: {
                    Button("Try again") {
                        self.failure = nil
                        round = UUID()
                        attempt = UUID()
                    }
                    .buttonStyle(.bordered)
                    if let page { Link("Open in Toymix", destination: page).buttonStyle(.bordered) }
                    Button("Close", action: dismiss).buttonStyle(.bordered)
                }
            } else if let playable, let client = model.accountClient()?.owner(owner) {
                MiniGamePlay(playable: playable, language: MiniGame.language(locale), client: client, account: account,
                             group: "", shareRoom: false, source: nil, moment: moment, close: dismiss, revoke: dismiss,
                             fail: { code, _ in failure = code })
                    .id(round)
            } else {
                VStack(spacing: AppSpace.s3) {
                    ProgressView()
                    Text("Downloading game…").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                }
            }
        }
        .statusBarHidden(playable != nil && failure == nil)
        .persistentSystemOverlays(playable != nil && failure == nil ? .hidden : .automatic)
        .foregroundStyle(InstantStyle.ink)
        .task(id: attempt) { await load() }
        .onChange(of: model.accountScope) { _, scope in if scope != account { dismiss() } }
    }

    private func load() async {
        guard playable == nil else { return }
        guard model.accountScope == account, let client = model.accountClient() else { dismiss(); return }
        do {
            guard let loaded = try await ToymixGames.open(gameID, client: client) else {
                failure = String(localized: "You may need to update Impo to open this link.")
                return
            }
            try Task.checkCancellation()
            guard model.accountScope == account, moment != nil || model.activeOwnerID == owner else { return }
            playable = loaded
        } catch is CancellationError {
        } catch CatalogError.missing {
            guard !Task.isCancelled else { return }
            model.miniGameChat.cards.forget(gameID, in: model)
            if let page {
                openURL(page)
                dismiss()
            } else {
                failure = String(localized: "This game is unavailable.")
            }
        } catch {
            if !Task.isCancelled { failure = miniGameFailure(error) }
        }
    }
}

struct MiniGameLinkCard: View {
    @Environment(AppModel.self) private var model
    let label: String
    let link: GameLink

    var body: some View {
        let state = model.miniGameChat.state(of: link)
        Button {
            model.miniGameChat.play(link, in: model)
        } label: {
            HStack(alignment: .top, spacing: AppSpace.s3) {
                MiniGameCover(icon: nil, size: 58, radius: 15)
                VStack(alignment: .leading, spacing: AppSpace.s2) {
                    Text(verbatim: label).font(AppFont.body.weight(.semibold)).foregroundStyle(InstantStyle.ink)
                    if state == .unavailable {
                        Text("This game is unavailable.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    }
                    HStack(spacing: AppSpace.s1) {
                        if state == .opening { ProgressView().controlSize(.small).tint(InstantStyle.onForest) }
                        else { ImpoIcon("play", size: 14).accessibilityHidden(true) }
                        Text("Play").font(AppFont.bodySmall.weight(.semibold))
                    }
                    .padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2)
                    .foregroundStyle(InstantStyle.onForest)
                    .background(InstantStyle.forest, in: Capsule())
                }
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(AppSpace.s3)
            .frame(maxWidth: 292, alignment: .leading)
            .background(InstantStyle.card, in: RoundedRectangle(cornerRadius: 21, style: .continuous))
            .overlay { RoundedRectangle(cornerRadius: 21, style: .continuous).stroke(InstantStyle.forest.opacity(0.16)) }
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .disabled(state == .opening)
        .accessibilityValue(state == .opening ? String(localized: "Downloading game…") : "")
    }
}

extension MiniGameLink {
    func sharingNotice(group: String) -> String {
        switch kind {
        case .score: return String(localized: "Your score won’t be shared automatically.")
        case .replay: return String(localized: "A new round invites “\(group)” and posts the result there automatically.")
        case .invite: return String(localized: "The final result is posted to “\(group)” automatically.")
        }
    }

    var playAction: String {
        switch kind {
        case .score: return String(localized: "Start game")
        case .replay: return String(localized: "Start a group round")
        case .invite: return String(localized: "Join game")
        }
    }
}

struct MiniGameMessageButton: View {
    @Environment(AppModel.self) private var model
    let game: String
    var link: MiniGameLink? = nil
    var opensToymix = false
    let text: String
    let play: () -> Void

    private var notice: String? {
        if opensToymix { return nil }
        return link?.sharingNotice(group: model.activeFamilyName ?? FamilyText.family) ??
            String(localized: "Your score won’t be shared automatically.")
    }

    var body: some View {
        let card = model.miniGameChat.cards.card(game, in: model)
        let title = card?.title
        Button(action: play) {
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                HStack(spacing: AppSpace.s3) {
                    MiniGameCover(icon: card?.icon, size: 48, radius: 12)
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        if let title, !text.localizedCaseInsensitiveContains(title) {
                            Text(verbatim: title).font(AppFont.body.weight(.semibold))
                        }
                        Text(verbatim: text).font(AppFont.body)
                        if let notice, link == nil || link?.kind == .score {
                            Text(verbatim: notice).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                        }
                    }
                    .foregroundStyle(InstantStyle.ink)
                }
                if let notice, let link, link.kind != .score {
                    Text(verbatim: notice).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                }
                HStack(spacing: AppSpace.s2) {
                    ImpoIcon(opensToymix ? "arrow-up-right" : "play", size: 17).accessibilityHidden(true)
                    Text(verbatim: opensToymix ? String(localized: "Open in Toymix") : link?.playAction ?? String(localized: "Start game"))
                        .font(AppFont.button)
                }
                .padding(.horizontal, AppSpace.s3)
                .frame(maxWidth: .infinity, minHeight: 44)
                .foregroundStyle(InstantStyle.onForest)
                .background(InstantStyle.forest, in: Capsule())
            }
            .multilineTextAlignment(.leading)
            .fixedSize(horizontal: false, vertical: true)
            .padding(AppSpace.s3)
            .frame(maxWidth: 292, alignment: .leading)
            .background(InstantStyle.paperElevated, in: RoundedRectangle(cornerRadius: 21, style: .continuous))
            .overlay { RoundedRectangle(cornerRadius: 21, style: .continuous).stroke(InstantStyle.forest.opacity(0.16)) }
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .accessibilityIdentifier("chat.message.miniGame." + game)
    }
}
#endif
