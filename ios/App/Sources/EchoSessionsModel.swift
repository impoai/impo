import Foundation
import Observation
import InstantClient

@MainActor @Observable
final class EchoSessionsModel {
    var items: [EchoSession] = []
    var loading = false
    var error: String?
    var cursor: String?
    private var client: InstantClient?
    private var scope: String?
    private var generation = UUID()
    func configure(scope: String?, client: InstantClient?) {
        if self.scope != scope { self.scope = scope; generation = UUID(); items = []; loading = false; cursor = nil; error = nil }
        self.client = client
    }
    func refresh(more: Bool = false) async {
        guard let client, !loading, !more || cursor != nil else { return }
        let token = generation; loading = true
        defer { if token == generation { loading = false } }
        do {
            RewindEnergyMonitor.shared.count("sessionReads")
            let page = try await client.echoSessions(cursor: more ? cursor : nil)
            guard token == generation, !Task.isCancelled else { return }
            let ids = Set(items.map(\.id))
            if more {
                items += page.sessions.filter { !ids.contains($0.id) }; cursor = page.nextCursor
            } else {
                // A status refresh must not drop earlier pages while the user is reading them.
                let tail = page.sessions.last.map { boundary in items.filter {
                    $0.startedAt < boundary.startedAt || ($0.startedAt == boundary.startedAt && $0.id < boundary.id)
                } } ?? []
                items = page.sessions + tail
                if tail.isEmpty { cursor = page.nextCursor }
            }
            error = nil
        } catch { if token == generation, !Task.isCancelled { self.error = "Couldn't load Rewinds. Pull to retry." } }
    }
}
