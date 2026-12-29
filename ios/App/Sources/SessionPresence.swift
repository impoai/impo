import SwiftUI
import InstantClient

@MainActor @Observable
final class SessionViewing {
    private struct Entry: Equatable {
        let token: UUID
        let sessionId: String
    }

    private var conversations: [Entry] = []
    var mainChatOnScreen = false
    @ObservationIgnored private var mainChatUnshown = false

    func mainChatSynced(running: Bool) -> Bool {
        mainChatUnshown = !(running || mainChatOnScreen)
        return !mainChatUnshown
    }

    func showMainChat(_ shown: Bool) -> Bool {
        let missed = shown && !mainChatOnScreen && mainChatUnshown
        mainChatOnScreen = shown
        if missed { mainChatUnshown = false }
        return missed
    }

    var conversationOnScreen: String? { conversations.last?.sessionId }

    func show(_ token: UUID, sessionId: String?) {
        guard let sessionId else { hide(token); return }
        let entry = Entry(token: token, sessionId: sessionId)
        if let index = conversations.firstIndex(where: { $0.token == token }) {
            if conversations[index] != entry { conversations[index] = entry }
        } else {
            conversations.append(entry)
        }
    }

    func hide(_ token: UUID) {
        if conversations.contains(where: { $0.token == token }) { conversations.removeAll { $0.token == token } }
    }

    func isFront(_ token: UUID) -> Bool { conversations.last?.token == token }

    func sessionId(mainChat: String?) -> String? {
        conversationOnScreen ?? (mainChatOnScreen ? mainChat : nil)
    }
}

struct PresenceInput: Equatable {
    var device: String?
    var connected: Bool
    var connection: Int
    var active: Bool
    var viewing: String?
    var scope: String? = nil
}

struct PresenceReport: Equatable {
    let device: String
    let connection: Int
    let presence: DevicePresence

    static func next(_ input: PresenceInput, last: PresenceReport?) -> PresenceReport? {
        guard let device = input.device else { return nil }
        if input.active {
            guard input.connected else { return nil }
            return PresenceReport(device: device, connection: input.connection, presence: DevicePresence(active: true, viewing: input.viewing))
        }
        guard let last, last.device == device, last.presence.active else { return nil }
        return PresenceReport(device: device, connection: last.connection, presence: .away)
    }
}

@MainActor
final class PresenceReporter {
    private var latest: (report: PresenceReport, client: InstantClient)?
    private(set) var delivered: PresenceReport?
    private var sending: Task<Void, Never>?
    private var settling: Task<Void, Never>?
    private var inFlight: PresenceReport?
    private var run = 0
    private var scope: String?
    private let settleDelay: Duration

    init(settleDelay: Duration = .seconds(2)) { self.settleDelay = settleDelay }

    func update(_ input: PresenceInput, client: InstantClient?) {
        if scope != input.scope { forget(); scope = input.scope }
        let lastActive = inFlight ?? delivered
        let report = client.flatMap { _ in PresenceReport.next(input, last: lastActive) }
        guard report != latest?.report else { return }
        settling?.cancel(); settling = nil
        latest = nil
        guard let client, let report else { return }
        latest = (report, client)
        guard report != delivered || inFlight != nil else { return }
        if report.presence.active && report.presence.viewing == nil {
            settling = Task { [weak self, settleDelay] in
                do { try await Task.sleep(for: settleDelay) } catch { return }
                self?.settling = nil
                self?.flush()
            }
        } else { flush() }
    }

    func forget() {
        run += 1
        sending?.cancel(); sending = nil
        settling?.cancel(); settling = nil
        latest = nil; delivered = nil; inFlight = nil
    }

    private func flush() {
        guard sending == nil, settling == nil, let latest, latest.report != delivered else { return }
        let id = run
        sending = Task { [weak self] in await self?.send(id) }
    }

    private func send(_ id: Int) async {
        defer { if run == id { sending = nil; inFlight = nil } }
        while settling == nil, let next = latest, next.report != delivered, !Task.isCancelled {
            inFlight = next.report
            do {
                try await next.client.reportPresence(deviceId: next.report.device, next.report.presence)
                guard run == id, !Task.isCancelled else { return }
                delivered = next.report
            } catch {
                guard run == id, !Task.isCancelled else { return }
                delivered = nil
                if latest?.report == next.report { return }
            }
        }
    }
}

struct SessionPresenceHost: View {
    let model: AppModel
    let push: PushNotifications
    @Environment(\.scenePhase) private var phase
    @State private var presence = PresenceReporter()

    var body: some View {
        let input = PresenceInput(device: push.presenceDevice, connected: model.sync.accountConnected, connection: model.sync.accountConnections,
                                  active: phase == .active, viewing: model.viewedSession, scope: model.accountScope)
        Color.clear
            .accessibilityHidden(true)
            .onChange(of: input, initial: true) { _, input in presence.update(input, client: model.accountClient()) }
    }
}
