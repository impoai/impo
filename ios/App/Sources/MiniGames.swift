#if os(iOS) && !targetEnvironment(macCatalyst)
import SwiftUI
import InstantClient
import MiniGameCatalog
import MiniGameWeb

func miniGameAnswer(_ call: () async throws -> JSONValue) async throws -> JSONValue {
    do {
        return try await call()
    } catch let error as InstantAPIError where error.statusCode == 404 {
        throw CatalogError.missing
    } catch let error as InstantAPIError where error.statusCode >= 500 {
        throw CatalogError.unavailable
    } catch InstantClientError.unexpectedHTTPStatus(let status) where status >= 500 {
        throw CatalogError.unavailable
    }
}

func miniGameFailure(_ error: Error) -> String {
    (error as? CatalogError)?.code ?? "MG-N\((error as? InstantAPIError)?.statusCode ?? (error as NSError).code)"
}

extension MiniGameRuntime {
    static let impo = MiniGameRuntime.current
}

extension CameraPrompt.Words {
    @MainActor static let impo = CameraPrompt.Words(
        camera: { game in
            .init(title: String(localized: "“\(game)” wants to use the camera"),
                  message: String(localized: "The game sees the picture while you play. The picture stays on this device and is not saved. There is no sound."),
                  refuse: String(localized: "Not now"), accept: String(localized: "Use camera"))
        },
        blocked: { game in
            .init(title: String(localized: "The camera is off for Impo"),
                  message: String(localized: "“\(game)” wants to use the camera. You can turn it on for Impo in Settings."),
                  refuse: String(localized: "Not now"), accept: String(localized: "Open Settings"))
        },
        motion: { action, game in
            let received = action == "jaw"
                ? String(localized: "Center your face. The game receives only how far your mouth opens.")
                : String(localized: "Center your face. The game receives only your head tilt.")
            let preview = String(localized: "Tap the mirrored preview to move it to the other side.")
            let details = String(localized: "Google GNM uses the front camera on this device. No images are saved or sent. You can use touch instead.")
            return .init(title: String(localized: "“\(game)” wants to use the camera"), message: [received, preview, details].joined(separator: "\n\n"),
                         refuse: String(localized: "Use touch"), accept: String(localized: "Use camera"))
        })
}

extension GameSource {
    init(client: InstantClient, account: String) {
        let api = client.owner(nil)
        let runtime = MiniGameRuntime.impo
        self.init(scope: account, plainHTTP: api.usesPlainHTTP, runtime: runtime,
                  list: { _ in throw CatalogError.missing },
                  play: { id, version in
                      let encoder = JSONEncoder()
                      encoder.outputFormatting = .withoutEscapingSlashes
                      return try encoder.encode(try await miniGameAnswer { try await api.playMiniGame(id: id, version: version, sdkVersion: runtime.sdkVersion) })
                  })
    }
}

struct MiniGameCover: View {
    let icon: Data?
    let size: CGFloat
    let radius: CGFloat

    var body: some View {
        Group {
            if let image = icon.flatMap({ UIImage(data: $0, scale: 2) }) {
                Image(uiImage: image).resizable().scaledToFit()
            } else {
                ImpoIcon("dice-5", size: size * 0.42).foregroundStyle(InstantStyle.forest)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(InstantStyle.forest.opacity(0.09))
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
        .accessibilityHidden(true)
    }
}

struct MiniGamePlay: View {
    let playable: PlayableGame
    let language: String
    let client: InstantClient
    let account: String
    let group: String
    let shareRoom: Bool
    let source: String?
    var moment: MiniGameMoment? = nil
    let close: () -> Void
    let revoke: () -> Void
    let fail: (String, Bool) -> Void

    @Environment(AppModel.self) private var model
    @State private var score: Int?
    @State private var round = UUID()

    var body: some View {
        let game = playable.game
        ZStack(alignment: .topTrailing) {
            MiniGameStage(playable: playable, language: language, client: client, account: account,
                          close: close, finish: { score = $0 }, revoke: revoke, fail: fail,
                          shareRoom: shareRoom, source: source, showsFrameRate: model.debugMode && model.performanceOverlay)
            .id(round)
            .padding(.top, game.multiplayer ? 48 : 0)
            .background(game.multiplayer ? Color(red: 0.964, green: 0.973, blue: 0.945) : Color.black)
            .ignoresSafeArea(edges: game.multiplayer ? [] : .all)
            .allowsHitTesting(score == nil)
            .accessibilityHidden(score != nil)
            if let score {
                MiniGameFinish(game: game, language: language, score: score, group: group,
                               client: client, account: account, leave: close, again: {
                    round = UUID()
                    self.score = nil
                }, source: source, moment: moment, allowGroupShare: shareRoom)
            } else {
                Button(action: close) {
                    ImpoIcon("x", size: 19)
                        .foregroundStyle(.white)
                        .frame(width: 36, height: 36)
                        .background(Color.black.opacity(0.61), in: Circle())
                        .frame(width: 48, height: 48)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressStyle())
                .accessibilityLabel(String(localized: "Close"))
                .padding(.trailing, AppSpace.s2)
            }
        }
    }
}

struct MiniGameMessageStage: View {
    let client: InstantClient
    let account: String
    let group: String
    let dismiss: () -> Void
    let launch: MiniGameLaunch

    @Environment(AppModel.self) private var model
    @Environment(\.locale) private var locale
    @Environment(\.scenePhase) private var phase
    @State private var problem: String?
    @State private var playing: PlayableGame?
    @State private var round = UUID()
    @State private var loading = false
    @State private var closed = false

    private var language: String { MiniGame.language(locale) }

    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                BackHeader(title: String(localized: "Toymix"), onBack: dismiss, space: group, wrapsTitle: true) {}
                opening
            }
            .opacity(playing == nil ? 1 : 0)
            .allowsHitTesting(playing == nil).accessibilityHidden(playing != nil)
            if let playing {
                MiniGamePlay(playable: playing, language: language, client: client, account: account, group: group,
                             shareRoom: true, source: launch.id, close: dismiss, revoke: dismiss, fail: { code, ended in
                    self.playing = nil
                    if ended {
                        closed = true
                        model.miniGameChat.expire(launch.id)
                    }
                    problem = code
                })
                .id(round)
            }
        }
        .statusBarHidden(playing != nil)
        .persistentSystemOverlays(playing == nil ? .automatic : .hidden)
        .foregroundStyle(InstantStyle.ink)
        .task { await load() }
        .onChange(of: phase) { _, next in
            if next == .active && playing == nil { Task { await load() } }
        }
    }

    @ViewBuilder private var opening: some View {
        if let problem {
            ContentUnavailableView {
                VStack(spacing: AppSpace.s3) {
                    ImpoIcon("circle-alert", size: 31)
                    Text("Couldn't open this game.").font(AppFont.h3)
                }
            } description: {
                Text(verbatim: problem)
            } actions: {
                if !closed { Button("Try again") { Task { await load() } }.buttonStyle(.bordered) }
                Button("Close", action: dismiss).buttonStyle(.bordered)
            }
        } else {
            VStack(spacing: AppSpace.s3) {
                if let card = model.miniGameChat.cards.card(launch.link.game, in: model) {
                    MiniGameCover(icon: card.icon, size: 74, radius: 18)
                    Text(verbatim: card.title).font(AppFont.h3)
                }
                ProgressView()
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private func load() async {
        guard playing == nil, !loading, !closed else { return }
        loading = true
        problem = nil
        defer { loading = false }
        do {
            let runtime = MiniGameRuntime.impo
            let message = try await client.miniGameMessagePack(launch.link, messageID: launch.id, sdkVersion: runtime.sdkVersion)
            let loaded = try await GameStore.shared.openMessage(id: launch.link.game, room: launch.link.kind != .score,
                                                                listing: message.listing, pack: message.pack, runtime: runtime)
            try Task.checkCancellation()
            guard let loaded else { return needUpdate() }
            round = UUID()
            playing = loaded
        } catch is GameRuntimeUpdate {
            if !Task.isCancelled { needUpdate() }
        } catch let error as InstantAPIError {
            guard !Task.isCancelled else { return }
            if error.statusCode == 410 {
                closed = true
                model.miniGameChat.expire(launch.id)
            }
            problem = error.message
        } catch {
            if !Task.isCancelled { problem = miniGameFailure(error) }
        }
    }

    private func needUpdate() {
        closed = true
        model.miniGameChat.requireUpdate(launch.id)
        problem = String(localized: "You may need to update Impo to open this link.")
    }
}
#endif
