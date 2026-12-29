import Foundation
import Observation
import InstantClient

@MainActor @Observable
final class EchoSessionsModel {
    var items: [EchoSession] = []
    private(set) var reviewCompleted: UUID?
    var loading = false
    /// The running load asks for an earlier page; only that one shows progress under a full list.
    private(set) var loadingMore = false
    var error: String?
    /// True once the first page has loaded for this account; until then "no Rewinds" is unknown.
    private(set) var loaded = false
    var cursor: String?
    private var includeUsage = false
    private var client: InstantClient?
    private var scope: String?
    private var generation = UUID()
    @ObservationIgnored private var refreshRequest = UUID()
    func configure(scope: String?, client: InstantClient?) {
        if self.scope != scope { self.scope = scope; generation = UUID(); items = []; loading = false; loadingMore = false; loaded = false; cursor = nil; error = nil }
        self.client = client
    }
    func setUsage(_ enabled: Bool) async {
        guard includeUsage != enabled else { return }
        includeUsage = enabled; refreshRequest = UUID(); loading = false; loadingMore = false
        if loaded { await refresh() }
    }
    func refresh(more: Bool = false) async {
        // A completion notice must replace an in-flight snapshot, including the initial load
        // or an earlier page. Only pagination waits for the current request to finish.
        guard let client, !Task.isCancelled, !more || (!loading && cursor != nil) else { return }
        let token = generation, request = UUID(); refreshRequest = request
        loading = true; loadingMore = more
        defer { if token == generation, request == refreshRequest { loading = false; loadingMore = false } }
        do {
            RewindEnergyMonitor.shared.count("sessionReads")
            let page = try await client.echoSessions(cursor: more ? cursor : nil, usage: includeUsage)
            guard token == generation, request == refreshRequest, !Task.isCancelled else { return }
            let ids = Set(items.map(\.id))
            if more {
                items += page.sessions.filter { !ids.contains($0.id) }; cursor = page.nextCursor
            } else {
                let processing = Set(items.filter(\.isProcessing).map(\.id))
                if page.sessions.contains(where: { processing.contains($0.id) && $0.status == "summarized" && $0.noteId != nil }) {
                    reviewCompleted = UUID()
                }
                // A status refresh must not drop earlier pages while the user is reading them.
                let tail = page.sessions.last.map { boundary in items.filter {
                    $0.startedAt < boundary.startedAt || ($0.startedAt == boundary.startedAt && $0.id < boundary.id)
                } } ?? []
                items = page.sessions + tail
                if tail.isEmpty { cursor = page.nextCursor }
            }
            error = nil; loaded = true
        } catch { if token == generation, request == refreshRequest, !Task.isCancelled { self.error = String(localized: "Couldn't load Rewinds. Pull to retry.") } }
    }
}
