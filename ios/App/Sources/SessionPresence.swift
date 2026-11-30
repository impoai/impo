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
    static let attempts = 3
    private var wanted: (report: PresenceReport, client: InstantClient)?
    private(set) var delivered: PresenceReport?
    private var sending: Task<Void, Never>?
    private var run = 0
    var retryDelay: Duration = .seconds(1)

    func update(_ input: PresenceInput, client: InstantClient?) {
        let last = wanted?.report ?? delivered
        guard let client, let report = PresenceReport.next(input, last: last), report != last else { return }
        wanted = (report, client)
        guard sending == nil else { return }
        let id = run
        sending = Task { [weak self] in await self?.send(id) }
    }

    func forget() {
        run += 1
        sending?.cancel(); sending = nil
        wanted = nil; delivered = nil
    }

    private func send(_ id: Int) async {
        defer { if run == id { sending = nil } }
        var failures = 0
        while let next = wanted, !Task.isCancelled {
            do {
                try await next.client.reportPresence(deviceId: next.report.device, next.report.presence)
                guard !Task.isCancelled else { return }
                delivered = next.report; failures = 0
                if wanted?.report == next.report { wanted = nil }
            } catch {
                guard !Task.isCancelled else { return }
                if wanted?.report != next.report { failures = 0; continue }
                failures += 1
                if failures >= Self.attempts { wanted = nil; delivered = nil; return }
                do { try await Task.sleep(for: retryDelay * (1 << (failures - 1))) } catch { return }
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
        let input = PresenceInput(device: push.presenceDevice, connected: model.sync.connected, connection: model.sync.connections,
                                  active: phase == .active, viewing: model.viewedSession)
        Color.clear
            .accessibilityHidden(true)
            .onChange(of: input, initial: true) { _, input in presence.update(input, client: model.accountClient()) }
            .onChange(of: model.accountScope) { _, _ in presence.forget() }
    }
}
