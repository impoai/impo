#if IMPO_STORY_PREVIEW
import SwiftUI
import InstantClient

func storyText(_ key: String) -> String {
    Bundle.main.localizedString(forKey: key, value: key, table: "Stories")
}

struct StoryRole: Codable, Sendable {
    let id, name, role, voice, mode: String
    let face: Int?
    let about: String?
}

struct StoryBook: Codable, Sendable {
    let id, title, summary, chapter, opening, time: String
    let subtitle, coverKey: String?
    let places, tags: [String]
    let roles: [StoryRole]
}

struct StorySave: Codable, Sendable {
    let id, bookId, ownerId, title, phase: String
    let count: Int
    let role: String?
    let host: Bool
    let solo: Bool?
    let myTurn: Bool?
    let updated: String?
}

struct StoryLogEntry: Codable, Sendable {
    enum Place: Codable, Sendable {
        case index(Int), label(String)

        init(from decoder: Decoder) throws {
            let value = try decoder.singleValueContainer()
            if let number = try? value.decode(Int.self) { self = .index(number) }
            else { self = .label(try value.decode(String.self)) }
        }

        func encode(to encoder: Encoder) throws {
            var value = encoder.singleValueContainer()
            switch self {
            case let .index(number): try value.encode(number)
            case let .label(text): try value.encode(text)
            }
        }
    }

    struct Cue: Codable, Sendable {
        let speaker, text: String
        let audioIds: [String: String]?

        func encode(to encoder: Encoder) throws {
            var output = encoder.container(keyedBy: CodingKeys.self)
            try output.encode(speaker, forKey: .speaker)
            try output.encode(text, forKey: .text)
        }
    }
    let id, speaker, text, channel: String
    let round: Int?
    let target: String?
    let at: Place?
    let time, kind, illustrationId, illustrationStatus: String?
    let opening: Bool?
    let cues: [Cue]?
}

struct StoryViewState: Codable, Sendable {
    struct Voice: Codable, Sendable { let id, label, voice: String }
    struct Identity: Codable, Sendable {
        let name, role, brief: String
        let relationship, goal, personality, backstory: String?
    }
    let id, ownerId, phase: String
    let book: StoryBook
    let me, brief, result, hostRole: String?
    let waiting, turnId, time, description: String?
    let stagePlay, solo: Bool?
    let `self`: Identity?
    let scene, beat: Int?
    let players, here, available, pending, choices: [String]
    let reach: [String]?
    let names: [String: String]?
    let allowLate: Bool?
    let host: Bool
    let entries: [StoryLogEntry]
    let prologue: StoryLogEntry?
    let voices: [Voice]?
}

struct StoryRequest: Encodable, Sendable {
    var op: String
    var ownerId: String?
    var instanceId: String?
    var requestId: String?
    var book: String?
    var target: String?
    var text: String?
    var scene: Int?
    var beat: Int?
    var place: Int?
    var after: String?
    var allowLate: Bool?
    var score: Bool?
    var entryId: String?
    var part: Int?
    var narrator: String?
    var stagePlay: Bool?
    var solo: Bool?
    var illustrationId: String?
    var coverKey: String?
}

struct StoryIntent: Decodable, Sendable {
    let action: String
    let id, target, book, text, nonce, narrator, illustrationId, after: String?
    let scene, beat, place: Int?
    let allowLate, flag, resume: Bool?
    let rate: Float?
    let clips: [StoryTrack]?
    let settings: StoryVoiceSettings?
}

private let listeningTipKey = "story.voice.listeningTipSeen.v1"

struct StoryFrame: Encodable {
    var settings = StoryVoiceSettings.saved
    var showListeningTip = !UserDefaults.standard.bool(forKey: listeningTipKey)
    var ownerId = ""
    var ownerName = ""
    var language = "en"
    let dark = true
    var books: [StoryBook] = []
    var runs: [StorySave] = []
    var circles: [String: String] = [:]
    var room: StoryViewState?
    var showingPrologue = false
    var pilot = false
    var loading = true
    var busy = false
    var offline = false
    var waiting = false
    var retryable = false
    var issue, sent: String?
    var invited = false
}

private struct StoryResponse: Decodable, Sendable {
    var version, instanceId: String?
    var story: StoryViewState?
    var books: [StoryBook]?
    var runs: [StorySave]?
    var pilot: Bool?
    var image, cover: String?
}

@MainActor
@Observable
final class StorySession {
    var state = StoryFrame()
    var generation = 0
    var closing = false
    let voice = StoryAudio()
    private(set) var pending: StoryRequest?
    @ObservationIgnored private var pendingNonce: String?
    @ObservationIgnored private var createKey = UUID().uuidString.lowercased()
    @ObservationIgnored private var setup: (book: String, role: String, late: Bool, shared: Bool)?
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var login: String?
    @ObservationIgnored private weak var app: AppModel?
    @ObservationIgnored var visible = false

    private var foreground: Bool { visible && UIApplication.shared.applicationState == .active }
    var locked: Bool { state.busy || pending != nil || state.room?.pending.isEmpty == false }
    var valid: Bool {
        guard let app, let login, login == app.listeningAuthorizationID, !closing else { return false }
        return app.activeOwnerID?.lowercased() == state.ownerId
    }

    private func send(_ request: StoryRequest) async throws -> StoryResponse {
        guard let client, valid else { throw CancellationError() }
        let data = try await client.storyPreview(JSONEncoder().encode(request), image: request.op == "image")
        try Task.checkCancellation()
        guard valid else { throw CancellationError() }
        return try JSONDecoder().decode(StoryResponse.self, from: data)
    }

    func cover(_ key: String) async -> String? {
        guard valid, key.utf8.count == 64,
              state.room?.book.coverKey == key || state.books.contains(where: { $0.coverKey == key }) else { return nil }
        let request = StoryRequest(op: "cover", ownerId: state.ownerId, coverKey: key)
        return try? await send(request).cover
    }

    func start(_ app: AppModel, owner: String, instanceId: String?) async {
        self.app = app
        client = app.accountClient()
        login = app.listeningAuthorizationID
        state.ownerName = app.activeFamilyName ?? ""
        state.ownerId = owner.lowercased()
        state.circles = [state.ownerId: state.ownerName]
        await load(instanceId: instanceId)
    }

    private func load(instanceId: String? = nil) async {
        state.issue = nil
        state.loading = true
        defer { state.loading = false }
        guard valid, client != nil, !state.ownerId.isEmpty else { state.issue = problem("login"); return }
        do {
            let response = try await send(StoryRequest(op: "library", ownerId: state.ownerId, stagePlay: true))
            state.books = response.books ?? []
            state.runs = (response.runs ?? []).filter { $0.ownerId == state.ownerId }
            state.pilot = response.pilot == true
            if let instanceId { try await enter(instanceId) }
        } catch { report(error) }
    }

    private func enter(_ id: String) async throws {
        let response = try await send(StoryRequest(op: "read", ownerId: state.ownerId, instanceId: id, score: true))
        guard let story = response.story, story.id == id, story.ownerId == state.ownerId, state.room == nil else {
            throw InstantClientError.invalidResponse
        }
        display(story)
        state.offline = false
        state.invited = app?.messages.contains {
            $0.isOwn && StoryInvitation(message: $0)?.instanceId == story.id
        } == true
        setup = nil
        generation += 1
    }

    private func display(_ story: StoryViewState) {
        state.room = story
        guard story.stagePlay == true, story.me != nil, let intro = story.prologue else {
            state.showingPrologue = false
            return
        }
        let key = "story.prologue." + intro.id
        let defaults = UserDefaults.standard
        let status = defaults.string(forKey: key)
        if story.phase == "lobby" {
            if status == nil { defaults.set("waiting", forKey: key) }
        } else if story.phase == "playing", status != "read",
                  status == "waiting" || story.entries.allSatisfy({ $0.opening == true }) {
            if status == nil { defaults.set("waiting", forKey: key) }
            state.showingPrologue = true
        } else if story.phase == "ended", state.showingPrologue {
            voice.stop()
            state.showingPrologue = false
        }
    }

    private func create(_ action: StoryIntent) async throws {
        guard state.pilot, let book = state.books.first(where: { $0.id == action.book }),
              let role = action.target, book.roles.contains(where: { $0.id == role && $0.mode != "actor" }) else { return }
        let shared = action.flag == true
        let late = shared && action.allowLate != false
        if setup?.book != book.id || setup?.role != role || setup?.late != late || setup?.shared != shared {
            createKey = UUID().uuidString.lowercased()
            setup = (book.id, role, late, shared)
        }
        let result = try await send(StoryRequest(op: "create", ownerId: state.ownerId, requestId: createKey, book: book.id,
                                                 target: role, allowLate: late, stagePlay: true, solo: !shared))
        guard let id = result.instanceId else { throw InstantClientError.invalidResponse }
        try await enter(id)
        guard let room = state.room, room.phase == "lobby", room.host else { return }
        if shared {
            invite(room)
        } else if room.pending.isEmpty {
            let command = StoryRequest(op: "begin", ownerId: room.ownerId, instanceId: room.id,
                                       requestId: UUID().uuidString.lowercased(), scene: room.scene, beat: room.beat)
            pending = command
            await deliver(command)
        }
    }

    private func invite(_ room: StoryViewState) {
        guard let app, valid, foreground, room.solo != true, room.host, room.phase != "ended", app.useLiveBackend,
              app.activeOwnerID?.lowercased() == room.ownerId, !state.invited else { return }
        guard app.familyChatActive, app.send(StoryInvitation.text(for: room), toAgent: false) else {
            state.issue = storyText("Could not send the invitation to this chat.")
            return
        }
        state.issue = nil
        state.invited = true
    }

    func illustration(in instance: String, id: String) async -> String? {
        guard let room = state.room, room.id == instance,
              room.entries.contains(where: { $0.illustrationId == id && $0.illustrationStatus == "ready" }) else { return nil }
        let request = StoryRequest(op: "image", ownerId: room.ownerId, instanceId: room.id, illustrationId: id)
        guard let response = try? await send(request), state.room?.id == instance, let data = response.image,
              ["jpeg", "png", "webp"].contains(where: { data.hasPrefix("data:image/\($0);base64,") }) else { return nil }
        return data
    }

    func end() {
        guard !closing else { return }
        visible = false
        closing = true
        generation += 1
        voice.stop()
    }

    private func clearRoom() {
        generation += 1
        voice.stop()
        pending = nil
        pendingNonce = nil
        state.room = nil
        state.showingPrologue = false
        state.issue = nil
        state.waiting = false
        state.sent = nil
        state.offline = false
        state.retryable = false
        state.invited = false
        setup = nil
    }

    func receive(_ action: StoryIntent) async {
        guard app != nil, !closing else { return }
        if action.action == "close" { end(); return }
        if action.action == "dismissError" { state.issue = nil; return }
        if action.action == "listeningTipSeen" {
            UserDefaults.standard.set(true, forKey: listeningTipKey)
            state.showListeningTip = false
            return
        }
        if action.action == "settings", let settings = action.settings, settings.valid {
            if valid, let room = state.room, settings.narrate != state.settings.narrate || settings.talk != state.settings.talk {
                voice.updateFilters(settings, room: room)
            }
            state.settings = settings
            settings.save()
            return
        }
        if action.action == "sound" {
            guard valid, let room = state.room, action.id == room.id, let client, let scope = app?.listeningScope else { return }
            guard action.target == "stop" || UIApplication.shared.applicationState == .active else { return }
            if action.target != "stop" {
                let intro = room.prologue.map { prologue in
                    action.clips?.first?.entryId == prologue.id
                } ?? false
                guard intro == state.showingPrologue else { return }
            }
            voice.receive(action, room: room, client: client, scope: scope)
            return
        }
        if action.action == "enterStory" || action.action == "readPrologue" {
            guard valid, let room = state.room, action.id == room.id, let intro = room.prologue,
                  room.phase != "lobby", room.me != nil else { return }
            voice.stop()
            state.showingPrologue = action.action == "readPrologue"
            if !state.showingPrologue { UserDefaults.standard.set("read", forKey: "story.prologue." + intro.id) }
            return
        }
        guard !state.busy, !state.loading else { return }
        if action.action == "retry" {
            state.issue = nil
            if let pending, state.retryable { await deliver(pending) }
            else if state.room != nil { generation += 1 }
            else { await load() }
            return
        }
        if action.action == "library" {
            clearRoom()
            await load()
            return
        }
        guard valid else { state.issue = problem("login"); return }
        if action.action == "resetSetup" {
            setup = nil
            state.issue = nil
            return
        }
        if state.room == nil {
            state.busy = true
            state.issue = nil
            defer { state.busy = false }
            do {
                if action.action == "create" { try await create(action) }
                else if action.action == "open", let saved = state.runs.first(where: { $0.id == action.id }) {
                    try await enter(saved.id)
                }
            } catch { report(error) }
            return
        }
        guard let room = state.room, room.id == action.id else { return }
        switch action.action {
        case "invite":
            invite(room)
            return
        case "retryImage":
            guard let id = action.illustrationId, room.me != nil,
                  room.entries.contains(where: { $0.illustrationId == id && $0.illustrationStatus == "failed" }) else { return }
            state.busy = true
            state.issue = nil
            defer { state.busy = false }
            do {
                _ = try await send(StoryRequest(op: "retryImage", ownerId: room.ownerId, instanceId: room.id, illustrationId: id))
                generation += 1
            } catch { report(error) }
            return
        default: break
        }
        let allowed = ["join","begin","pause","resume","end","act","continue","address","private","hint","lounge","move","reveal","admission","handoff"]
        guard allowed.contains(action.action), !locked else { return }
        if ["act","continue","address","private","hint","move","reveal"].contains(action.action) {
            guard room.scene == action.scene else { state.issue = problem("changed"); return }
        }
        let command = StoryRequest(op: action.action, ownerId: room.ownerId, instanceId: room.id,
                                   requestId: UUID().uuidString.lowercased(), target: action.target, text: action.text,
                                   scene: room.scene, beat: action.beat ?? room.beat, place: action.place, allowLate: action.allowLate)
        pendingNonce = action.nonce
        pending = command
        await deliver(command)
    }

    private func deliver(_ command: StoryRequest) async {
        state.busy = true
        state.issue = nil
        state.waiting = true
        state.retryable = false
        defer { state.busy = false; generation += 1 }
        do {
            _ = try await send(command)
        } catch {
            guard state.room?.id == command.instanceId else { return }
            if let error = error as? StoryPreviewError, !["offline","retry"].contains(error.code) {
                pending = nil
                state.waiting = false
            } else { state.retryable = true }
            report(error)
        }
    }

    func follow() async {
        guard let opened = state.room else { return }
        let mark = generation
        var cursor: String?
        var failures = 0
        while !Task.isCancelled && visible && valid && state.room?.id == opened.id && mark == generation {
            do {
                let watched = pending?.requestId
                let result = try await send(StoryRequest(op: "read", ownerId: opened.ownerId, instanceId: opened.id,
                                                           requestId: watched, after: cursor, score: true))
                guard mark == generation, !Task.isCancelled, state.room?.id == opened.id else { return }
                cursor = result.version
                failures = 0
                state.offline = false
                guard let next = result.story else { continue }
                guard next.ownerId == opened.ownerId, next.id == opened.id else { throw InstantClientError.invalidResponse }
                if next.phase != state.room?.phase && next.phase != "playing" && next.phase != "ended" { voice.stop() }
                display(next)
                if let watched, pending?.requestId == watched, let decision = next.result {
                    if decision == "pending" { state.retryable = false }
                    else if decision != "unknown" {
                        pending = nil
                        state.retryable = false
                        state.waiting = false
                        if decision == "done" {
                            state.sent = pendingNonce
                            state.issue = nil
                        } else { state.issue = problem(decision) }
                        pendingNonce = nil
                    }
                }
                if next.phase == "ended" && next.result != "pending" && !next.entries.contains(where: { $0.illustrationStatus == "pending" }) {
                    pending = nil
                    state.waiting = false
                    state.retryable = false
                    return
                }
            } catch is CancellationError { return }
            catch {
                guard !Task.isCancelled, mark == generation else { return }
                if let error = error as? StoryPreviewError, ["denied","missing","login"].contains(error.code) {
                    clearRoom()
                    state.runs.removeAll { $0.ownerId == opened.ownerId }
                    report(error)
                    return
                }
                state.offline = true
                failures = min(failures + 1, 4)
                do { try await Task.sleep(for: .seconds(1 << failures)) } catch { return }
                cursor = nil
            }
        }
    }

    private func report(_ error: Error) {
        if error is CancellationError { return }
        if let story = error as? StoryPreviewError { state.issue = problem(story.code) }
        else if let api = error as? InstantAPIError { state.issue = api.message }
        else { state.issue = problem("offline") }
    }

    private func problem(_ code: String) -> String {
        switch code {
        case "role": storyText("That role is taken. Choose another.")
        case "advanced": storyText("Someone already continued this scene.")
        case "waiting": storyText("The turn changed. Check who is playing.")
        case "absent": storyText("They left the scene. Your message was not sent.")
        case "changed": storyText("The scene has changed. Review it before sending.")
        case "occupied": storyText("This Circle already has a story. Open it from your library.")
        case "denied", "missing": storyText("You no longer have access to this story.")
        case "busy": storyText("Wait for your previous action to finish.")
        case "interrupted": storyText("The reply was interrupted. Your progress is safe.")
        case "consent": storyText("Allow AI in Impo settings to play.")
        case "limit": storyText("This play reached its preview limit. You can still read it.")
        case "login": storyText("Sign in to join a story.")
        default: storyText("Could not connect to the story. Try again.")
        }
    }
}
#endif
