#if os(iOS) && !targetEnvironment(macCatalyst)
import SwiftUI
import InstantClient
import MiniGameCatalog

struct MiniGameFinish: View {
    let game: MiniGame
    let language: String
    let score: Int
    let group: String
    let client: InstantClient
    let account: String
    let leave: () -> Void
    let again: () -> Void
    var source: String? = nil
    var moment: MiniGameMoment? = nil
    let allowGroupShare: Bool

    @Environment(AppModel.self) private var model
    @State private var messageID = UUID().uuidString
    @State private var sending = false
    @State private var shared = false
    @State private var failed = false
    @State private var momentIDs: [String: String] = [:]
    @State private var sentTo: String?

    private var title: String { game.label(language: language).title }
    private var canSend: Bool {
        allowGroupShare && model.accountScope == account && client.ownerID != nil && client.ownerID == model.activeOwnerID &&
        model.groupWorkAccess.allowsWork && model.familyChatActive && !game.multiplayer && game.isSystem
    }
    private var groups: [ShareSpaceRules.Space] {
        guard moment != nil, model.accountScope == account, !game.multiplayer, game.isSystem else { return [] }
        return model.shareSpaces.filter { $0.ownerId != nil && model.groupWorkAccess(for: $0.ownerId).allowsWork }
    }
    private var momentTitle: String {
        if let sentTo { return String(localized: "Sent to \(sentTo)") }
        if groups.count == 1, let only = groups.first { return String(localized: "Send score to \(only.name)") }
        return String(localized: "Send score to a group")
    }

    var body: some View {
        GeometryReader { frame in
            ScrollView {
                VStack(spacing: AppSpace.s3) {
                    MiniGameCover(icon: game.icon, size: 74, radius: 18)
                    Text(verbatim: title).font(AppFont.h3)
                    Text("Score").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    Text(verbatim: String(score))
                        .font(.system(size: 66, weight: .bold, design: .rounded))
                        .lineLimit(1).minimumScaleFactor(0.5)
                    Button("Play again", action: again).buttonStyle(PrimaryButtonStyle()).disabled(sending)
                    if let moment, sentTo != nil || !groups.isEmpty {
                        if sentTo != nil || groups.count == 1 {
                            Button { if let only = groups.first { Task { await send(moment, to: only) } } } label: { momentLabel }
                                .buttonStyle(PressStyle()).disabled(sentTo != nil || sending)
                                .accessibilityIdentifier("miniGame.moment.send")
                        } else {
                            Menu {
                                ForEach(groups, id: \.key) { space in
                                    Button(space.name) { Task { await send(moment, to: space) } }
                                }
                            } label: { momentLabel }
                            .disabled(sending)
                            .accessibilityIdentifier("miniGame.moment.send")
                        }
                    } else if canSend || shared {
                        Button { Task { await send() } } label: {
                            HStack(spacing: AppSpace.s2) {
                                if sending { ProgressView() }
                                else { ImpoIcon(shared ? "check" : "send", size: 17) }
                                Text(shared ? String(localized: "Sent to \(group)") : String(localized: "Send score to \(group)"))
                                    .font(AppFont.button)
                            }
                            .foregroundStyle(InstantStyle.forest)
                            .padding(.horizontal, AppSpace.s3)
                            .frame(maxWidth: .infinity, minHeight: 46)
                            .background(InstantStyle.forest.opacity(0.09), in: Capsule())
                        }
                        .buttonStyle(PressStyle())
                        .disabled(shared || sending)
                    }
                    if failed {
                        Text("Couldn't send the score. Try again.").font(AppFont.bodySmall)
                            .foregroundStyle(InstantStyle.muted)
                    }
                    Button(action: leave) {
                        Text(!shared && sentTo == nil && (canSend || !groups.isEmpty) ? String(localized: "Don’t share") : String(localized: "Close"))
                            .frame(minWidth: 100, minHeight: 44).contentShape(Rectangle())
                    }.font(AppFont.body).buttonStyle(PressStyle()).disabled(sending)
                }
                .multilineTextAlignment(.center)
                .padding(AppSpace.s5)
                .background(InstantStyle.card, in: RoundedRectangle(cornerRadius: 30, style: .continuous))
                .frame(maxWidth: 360)
                .padding(AppSpace.s4)
                .frame(maxWidth: .infinity, minHeight: frame.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .background(Color.black.opacity(0.46).ignoresSafeArea())
    }

    private var momentLabel: some View {
        HStack(spacing: AppSpace.s2) {
            if sending { ProgressView() }
            else { ImpoIcon(sentTo != nil ? "check" : "send", size: 17) }
            Text(verbatim: momentTitle).font(AppFont.button)
        }
        .foregroundStyle(InstantStyle.forest)
        .padding(.horizontal, AppSpace.s3)
        .frame(maxWidth: .infinity, minHeight: 46)
        .background(InstantStyle.forest.opacity(0.09), in: Capsule())
    }

    private func send(_ moment: MiniGameMoment, to space: ShareSpaceRules.Space) async {
        guard let owner = space.ownerId, sentTo == nil, !sending, model.accountScope == account else { return }
        sending = true
        failed = false
        defer { sending = false }
        let id = momentIDs[owner] ?? UUID().uuidString
        momentIDs[owner] = id
        do {
            _ = try await client.owner(owner).shareMomentGame(game: game.id, score: score, clientMessageID: id, moment: moment)
            sentTo = space.name
            Haptics.success()
            if model.activeOwnerID == owner { model.syncAccountMessages(followUpIfRunning: true) }
        } catch {
            failed = true
        }
    }

    private func send() async {
        guard canSend, !sending, !shared else { return }
        sending = true
        failed = false
        defer { sending = false }
        do {
            _ = try await client.shareMiniGame(game: game.id, title: title, score: score, clientMessageID: messageID, source: source)
            shared = true
            if canSend { model.syncAccountMessages(followUpIfRunning: true) }
        } catch {
            failed = true
        }
    }
}
#endif
