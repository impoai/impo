#if IMPO_STORY_PREVIEW
import SwiftUI
import InstantClient

struct StoryPresentation: Identifiable {
    let id = UUID()
    let owner: String
    var instanceId: String?
}

struct StoryOpenAction {
    let open: (String, String?) -> Void
}

extension EnvironmentValues {
    @Entry var openStory: StoryOpenAction? = nil
}

struct StoryDoor: View {
    @Environment(AppModel.self) private var app
    @Environment(StoryTurnMonitor.self) private var turns: StoryTurnMonitor?
    let open: () -> Void

    var body: some View {
        let waiting = turns?.waiting(in: app) == true
        Button(action: open) {
            ImpoIcon("book-open", size: 18)
                .foregroundStyle(InstantStyle.iconStrong).frame(width: 44, height: 44)
                .instantGlass(cornerRadius: 22)
                .overlay(alignment: .topTrailing) {
                    if waiting {
                        Circle().fill(StoryPalette.gold).frame(width: 11, height: 11)
                            .overlay(Circle().strokeBorder(StoryPalette.bubble, lineWidth: 1.4))
                            .padding(2).accessibilityHidden(true)
                    }
                }
        }
        .buttonStyle(.plain).disabled(!app.useLiveBackend).accessibilityLabel(storyText("Play a story"))
        .accessibilityValue(waiting ? storyText("Your turn") : "")
        .accessibilityIdentifier("group.header.story")
    }
}

struct StoryPortal: View {
    @Environment(AppModel.self) private var app
    @Environment(ListeningModel.self) private var listening
    @Environment(StoryTurnMonitor.self) private var turns: StoryTurnMonitor?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var game = StorySession()
    @State private var unavailable = false
    let owner: String
    let instanceId: String?
    private var visible: Bool { phase == .active && !unavailable }

    private var frame: StoryFrame {
        var frame = game.state
        frame.language = InterfaceLanguage.current
        return frame
    }

    var body: some View {
        Group {
            if unavailable {
                VStack(spacing: 22) {
                    Text(storyText("Could not connect to the story. Try again."))
                    Button(storyText("Retry")) { unavailable = false }
                    Button(storyText("Close")) { dismiss() }
                }
                .multilineTextAlignment(.center).padding(30)
            } else {
                StoryStage(game: game, frame: frame, unavailable: $unavailable)
                    .ignoresSafeArea(.container)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(StoryPalette.background.ignoresSafeArea())
        .tint(StoryPalette.gold)
        .preferredColorScheme(.dark)
        .task {
            game.visible = visible
            await game.start(app, owner: owner, instanceId: instanceId)
        }
        .task(id: "\(game.generation)-\(visible)") {
            game.visible = visible
            if visible { await game.follow() }
            else { game.voice.stop() }
        }
        .onChange(of: listening.isRecording, initial: true) { game.voice.keepRecordingSession = listening.isRecording }
        .onChange(of: app.listeningAuthorizationID) { game.end() }
        .onChange(of: app.activeOwnerID) { game.end() }
        .onChange(of: StoryVisit(game.state.room), initial: true) { _, visit in
            if !game.closing { turns?.visit(visit, account: app.accountScope) }
        }
        .onChange(of: game.closing) { if game.closing { dismiss() } }
        .onDisappear {
            turns?.visit(nil, account: app.accountScope)
            game.end()
        }
        .interactiveDismissDisabled()
    }
}

private struct StoryVisit: Equatable {
    let instance, turn: String?
    let joined: Bool

    init(_ room: StoryViewState?) {
        instance = room?.id
        joined = room?.stagePlay == true && room?.solo != true && room?.me != nil
        turn = joined && room?.waiting == room?.me ? room?.turnId : nil
    }
}

private struct StoryTurn: Decodable, Sendable {
    let id, ownerId, title, roleName, turnId: String
    var key: String { id + "/" + turnId }
}

@MainActor
@Observable
private final class StoryTurnMonitor {
    private struct Updates: Decodable {
        let hasMultiplayer: Bool
        let turns: [StoryTurn]
    }

    private var current: StoryVisit?
    private var pending: [StoryTurn] = []
    private var unread: [StoryTurn] = []
    private var authorization: String?
    private var participating = false
    private(set) var refresh = 0

    func banner(in app: AppModel) -> StoryTurn? {
        guard current == nil, let authorization, authorization == app.listeningAuthorizationID else { return nil }
        return pending.first
    }

    func waiting(in app: AppModel) -> Bool {
        guard let owner = app.activeOwnerID, let authorization, authorization == app.listeningAuthorizationID else { return false }
        return unread.contains { $0.ownerId == owner }
    }

    func visit(_ visit: StoryVisit?, account: String?) {
        let previous = current
        current = visit
        guard let visit, visit.joined else { return }
        if let instance = visit.instance, let turn = visit.turn, let account {
            let key = instance + "/" + turn
            unread.removeAll { $0.key == key }
            remember(key, storage: "story.openedTurns." + account)
            dismiss(key, account: account)
        }
        if previous?.instance != visit.instance || previous?.joined != true {
            participating = true
            refresh += 1
        }
    }

    func dismiss(_ key: String, account: String) {
        pending.removeAll { $0.key == key }
        remember(key, storage: "story.seenTurns." + account)
    }

    private func remember(_ key: String, storage: String) {
        var seen = UserDefaults.standard.stringArray(forKey: storage) ?? []
        guard !seen.contains(key) else { return }
        seen.append(key)
        UserDefaults.standard.set(Array(seen.suffix(128)), forKey: storage)
    }

    func watch(_ app: AppModel, active: Bool) async {
        if authorization != app.listeningAuthorizationID {
            authorization = app.listeningAuthorizationID
            pending.removeAll()
            unread.removeAll()
            participating = current?.joined == true
        }
        guard active, let authorization, let account = app.accountScope, let client = app.accountClient(),
              let request = try? JSONEncoder().encode(StoryRequest(op: "turns")) else { return }
        repeat {
            do {
                let data = try await client.storyPreview(request)
                guard !Task.isCancelled, authorization == app.listeningAuthorizationID else { return }
                let updates = try JSONDecoder().decode(Updates.self, from: data)
                let seen = Set(UserDefaults.standard.stringArray(forKey: "story.seenTurns." + account) ?? [])
                let opened = Set(UserDefaults.standard.stringArray(forKey: "story.openedTurns." + account) ?? [])
                unread = updates.turns.filter { !opened.contains($0.key) }
                pending = unread.filter { $0.id != current?.instance && !seen.contains($0.key) }
                participating = updates.hasMultiplayer || !updates.turns.isEmpty
            } catch {
                guard !Task.isCancelled, authorization == app.listeningAuthorizationID else { return }
            }
            guard participating else { return }
            do { try await Task.sleep(for: .seconds(30)) } catch { return }
        } while !Task.isCancelled && authorization == app.listeningAuthorizationID
    }
}

struct StoryTurnAlerts: ViewModifier {
    private struct Watch: Equatable {
        let login: String?
        let active: Bool
        let refresh: Int
    }

    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var phase
    @State private var monitor = StoryTurnMonitor()
    @Binding var route: StoryPresentation?
    let covered: Bool
    let open: (String, String) -> Void

    func body(content: Content) -> some View {
        let watch = Watch(login: app.listeningAuthorizationID, active: phase == .active, refresh: monitor.refresh)
        content.environment(monitor)
            .fullScreenCover(item: $route) { presentation in
                StoryPortal(owner: presentation.owner, instanceId: presentation.instanceId)
                    .environment(monitor)
            }
            .task(id: watch) { await monitor.watch(app, active: watch.active) }
            .overlay(alignment: .top) {
                if watch.active, route == nil, !covered, let account = app.accountScope, let turn = monitor.banner(in: app) {
                    banner(turn, account: account).id(turn.key)
                }
            }
    }

    private func banner(_ turn: StoryTurn, account: String) -> some View {
        let group = app.family.contexts.first { $0.ownerId == turn.ownerId }?.name
        let subtitle = [turn.title, group].compactMap { $0 }.joined(separator: " · ")
        return HStack(spacing: 0) {
            Button {
                guard account == app.accountScope, monitor.banner(in: app)?.key == turn.key else { return }
                monitor.dismiss(turn.key, account: account)
                open(turn.ownerId, turn.id)
            } label: {
                HStack(spacing: 12) {
                    ImpoIcon("book-open", size: 21).foregroundStyle(StoryPalette.gold)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(storyText("Your turn") + " · " + turn.roleName).font(.subheadline.bold()).lineLimit(1)
                        Text(verbatim: subtitle).font(.caption).foregroundStyle(.white.opacity(0.76)).lineLimit(1)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    ImpoIcon("chevron-right", size: 15).foregroundStyle(StoryPalette.gold)
                }
                .padding(.leading, 16).padding(.vertical, 12).contentShape(Rectangle())
            }
            .accessibilityHint(Text(storyText("Return to story")))
            Button { monitor.dismiss(turn.key, account: account) } label: {
                ImpoIcon("x", size: 16).frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .accessibilityLabel(storyText("Close"))
        }
        .buttonStyle(.plain).foregroundStyle(.white)
        .background(StoryPalette.bubble, in: RoundedRectangle(cornerRadius: 18))
        .overlay(RoundedRectangle(cornerRadius: 18).strokeBorder(StoryPalette.gold.opacity(0.28), lineWidth: 1))
        .shadow(color: .black.opacity(0.16), radius: 12, y: 5)
        .frame(maxWidth: 460).padding(.horizontal, 14).padding(.top, 6)
        .task(id: turn.key) {
            do { try await Task.sleep(for: .seconds(12)) } catch { return }
            if app.accountScope == account { monitor.dismiss(turn.key, account: account) }
        }
    }
}
#endif
