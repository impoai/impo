import SwiftUI
import InstantClient

@MainActor @Observable
final class TodayModel {
    var briefs: [TodayBrief] = []
    var settings: TodaySettings?
    var error: String?
    var isLoading = false
    private(set) var loaded = false
    var hasMore = false
    /// Stored, not computed over the ignored client, so the screen updates when it changes (docs/ios-rendering.md rule 9).
    private(set) var isLive = false
    private var cursor: String?
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var scope: String?
    private var revision = UUID()
    /// Briefs deleted and cards hidden on this device, so a list read before the change cannot bring them back.
    @ObservationIgnored private var removed = TodayRemovals()
    /// Settings reads and saves overlap (launch, foreground, the settings screen); a read started before a save is stale.
    @ObservationIgnored private var settingsOrder = ResponseOrder()
    var contextID: UUID { revision }

    func configure(scope: String?, client: InstantClient?) {
        isLive = client != nil
        guard scope != self.scope else { self.client = client; return }
        self.scope = scope; self.client = client; revision = UUID()
        briefs = []; settings = nil; error = nil; cursor = nil; hasMore = false; isLoading = false; loaded = false; removed = TodayRemovals()
    }
    /// Reads whether suggestions reach Today and what appears there. The user's name and city live on the profile.
    func loadSettings() async {
        guard let client, !Task.isCancelled else { return }
        let token = revision, ticket = settingsOrder.start()
        do {
            let response = try await client.todaySettings()
            guard token == revision, settingsOrder.accept(ticket) else { return }
            settings = response.settings
            ListeningDiagnostics.shared.record("today.context_synced")
        } catch {
            guard token == revision else { return }
            if isCancellation(error) { ListeningDiagnostics.shared.record("today.context_cancelled"); return }
            self.error = "Couldn't sync your Moments preferences. Try again when you're connected."
            recordFailure("today.context_failed", error)
        }
    }
    func loadNotificationBrief(_ id: String) async {
        guard let client else { return }
        let captured = revision
        do {
            let fresh = try await client.todayBrief(id)
            guard captured == revision, !Task.isCancelled, let brief = TodayRules.merge(fresh, known: nil, removed: removed) else { return }
            if !briefs.contains(where: { $0.id == id }) { briefs.insert(brief, at: 0) }
        } catch { if captured == revision, !isCancellation(error) { self.error = "This post is unavailable. It may have been removed." } }
    }
    func refresh(more: Bool = false, preserveHistory: Bool = false) async {
        guard let client, !Task.isCancelled, !isLoading, !more || hasMore else { return }
        let token = revision; isLoading = true
        defer { if token == revision { isLoading = false } }
        do {
            let page = try await client.todayBriefs(cursor: more ? cursor : nil)
            guard token == revision, !Task.isCancelled else { return }
            // The answer may have been read before this device's tick, delete or hide landed.
            loaded = true
            let fresh = TodayRules.merge(page.briefs, known: briefs, removed: removed)
            if more {
                let known = Set(briefs.map(\.id)); briefs += fresh.filter { !known.contains($0.id) }
            } else if preserveHistory, page.nextCursor != nil, let last = page.briefs.last, briefs.count > page.briefs.count {
                let known = Set(page.briefs.map(\.id))
                briefs = fresh + briefs.filter { !known.contains($0.id) && ($0.scheduledAt < last.scheduledAt || ($0.scheduledAt == last.scheduledAt && $0.id < last.id)) }
                error = nil; return
            } else { briefs = fresh }
            cursor = page.nextCursor; hasMore = cursor != nil; error = nil
            ListeningDiagnostics.shared.record("today.loaded", ["briefs": String(page.briefs.count), "phase": more ? "older" : "latest"])
        } catch {
            guard token == revision else { return }
            // SwiftUI cancels view tasks when changing tabs or leaving the foreground.
            // URLSession reports this as -999; it is not a failed server request.
            if isCancellation(error) { ListeningDiagnostics.shared.record("today.load_cancelled"); return }
            self.error = "Couldn't load Moments. Pull down to try again."
            recordFailure("today.load_failed", error)
        }
    }
    private func isCancellation(_ error: Error) -> Bool {
        let ns = error as NSError
        return Task.isCancelled || error is CancellationError || (ns.domain == NSURLErrorDomain && ns.code == NSURLErrorCancelled)
    }
    private func recordFailure(_ event: String, _ error: Error) {
        if let api = error as? InstantAPIError {
            ListeningDiagnostics.shared.record(event, ["code": api.code, "status": String(api.statusCode), "requestId": api.requestId ?? ""])
        } else { ListeningDiagnostics.shared.error(event, error) }
    }
    func save(enabled: Bool? = nil) async throws {
        guard let client else { throw TodayError.offline }
        let token = revision, ticket = settingsOrder.start()
        let response = try await client.configureToday(enabled: enabled)
        guard token == revision else { throw CancellationError() }
        if settingsOrder.confirm(ticket) { settings = response.settings }
    }
    func action(brief: TodayBrief, card: TodayCard) async throws -> TodayAction {
        guard let client, let id = card.id else { throw TodayError.offline }
        let token = revision
        let response = try await client.todayCardAction(briefID: brief.id, cardID: id)
        guard token == revision else { throw CancellationError() }
        return response.action
    }
    func discuss(brief: TodayBrief, card: TodayCard) async throws -> TodayAction {
        guard let client, let id = card.id else { throw TodayError.offline }
        let token = revision
        let response = try await client.todayCardDiscuss(briefID: brief.id, cardID: id)
        guard token == revision else { throw CancellationError() }
        return response.action
    }
    /// Toggles the card's star at once; a failed save puts the old value back.
    func star(brief: TodayBrief, card: TodayCard) async throws {
        guard let client, let id = card.id else { throw TodayError.offline }
        let token = revision, wanted = card.starred != true
        setStarred(wanted, card: id, brief: brief.id)
        do {
            let saved = try await client.starTodayCard(briefID: brief.id, cardID: id, starred: wanted)
            guard token == revision else { return }
            setStarred(saved, card: id, brief: brief.id)
        } catch {
            guard token == revision else { return }
            setStarred(!wanted, card: id, brief: brief.id)
            throw error
        }
    }
    private func setStarred(_ starred: Bool, card id: String, brief briefID: String) {
        guard let index = briefs.firstIndex(where: { $0.id == briefID }), var content = briefs[index].content else { return }
        content.cards = content.cards.map { card in
            var card = card
            if card.id == id { card.starred = starred ? true : nil }
            return card
        }
        briefs[index].content = content
    }
    func complete(brief: TodayBrief, item: TodayCard, completed: Bool) async throws {
        guard let client, let id = item.id else { throw TodayError.offline }
        let token = revision
        do {
            let saved = try await client.completeTodayItem(briefID: brief.id, cardID: id, completed: completed, revision: item.revision ?? 0)
            guard token == revision else { throw CancellationError() }
            for index in briefs.indices {
                guard var content = briefs[index].content else { continue }
                content.cards = content.cards.map { card in
                    var card = card
                    if card.id == saved.id { card.completed = saved.completed; card.revision = saved.revision }
                    return card
                }
                briefs[index].content = content
            }
        } catch {
            guard token == revision, !Task.isCancelled else { throw CancellationError() }
            if let fresh = try? await client.todayBrief(brief.id), token == revision,
               let index = briefs.firstIndex(where: { $0.id == brief.id }),
               let updated = TodayRules.merge(fresh, known: briefs[index], removed: removed) { briefs[index] = updated }
            throw error
        }
    }
    func feedback(brief: TodayBrief, card: TodayCard, action: String) async throws {
        guard let client, let id = card.id else { throw TodayError.offline }
        let token = revision
        try await client.todayCardFeedback(briefID: brief.id, cardID: id, action: action)
        guard token == revision else { throw CancellationError() }
        // Both actions take the card off this post; keep it off whatever list lands next.
        removed.removeCard(id, of: brief.id)
        if let index = briefs.firstIndex(where: { $0.id == brief.id }),
           let local = TodayRules.merge(briefs[index], known: nil, removed: removed) { briefs[index] = local }
        let fresh = try await client.todayBrief(brief.id)
        guard token == revision else { throw CancellationError() }
        if let index = briefs.firstIndex(where: { $0.id == brief.id }),
           let updated = TodayRules.merge(fresh, known: briefs[index], removed: removed) { briefs[index] = updated }
    }
    func resetSuggestions() async throws {
        guard let client else { throw TodayError.offline }
        let token = revision; try await client.resetTodayTopics()
        guard token == revision else { throw CancellationError() }
        await refresh()
    }
    func source(for brief: TodayBrief, source: TodaySource) async throws -> TodaySource {
        guard let client else { throw TodayError.offline }
        let token = revision
        let value = try await client.todaySource(briefID: brief.id, recordID: source.recordId)
        guard token == revision else { throw CancellationError() }
        return value
    }
    func delete(_ brief: TodayBrief) async throws {
        guard let client else { throw TodayError.offline }
        let token = revision
        try await client.deleteTodayBrief(brief.id)
        guard token == revision else { throw CancellationError() }
        removed.briefs.insert(brief.id)
        briefs.removeAll { $0.id == brief.id }
    }
    /// Fetch the entire selected day, including editions not yet paged into the feed.
    func captureDay(_ date: String) async throws -> [TodayBrief] {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--today-preview") { return briefs.filter { $0.localDate == date && $0.status == "completed" } }
        #endif
        guard let client else { throw TodayError.offline }
        let token = revision
        var editions: [TodayBrief] = []; var next: String?
        repeat {
            let page = try await client.todayBriefs(cursor: next, date: date)
            guard token == revision else { throw CancellationError() }
            editions += page.briefs.filter { $0.status == "completed" && $0.content != nil }; next = page.nextCursor
        } while next != nil
        return editions
    }
}
enum TodayError: LocalizedError {
    case offline, exportFailed, empty
    var errorDescription: String? {
        switch self {
        case .offline: "Connect to your Impo account to use Moments."
        case .exportFailed: "Couldn't create the full-page capture. Please try again."
        case .empty: "There aren't any posts in Moments for this day yet."
        }
    }
}
