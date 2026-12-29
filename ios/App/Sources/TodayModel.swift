import SwiftUI
import InstantClient

@MainActor @Observable
final class TodayModel {
    var briefs: [TodayBrief] = []
    var settings: TodaySettings?
    var error: String?
    var isLoading = false
    private(set) var loaded = false
    private(set) var filterDate: String?
    var hasMore = false
    /// Stored, not computed over the ignored client, so the screen updates when it changes (docs/ios-rendering.md rule 9).
    private(set) var isLive = false
    private var cursor: String?
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var scope: String?
    private var revision = UUID()
    @ObservationIgnored private var feedRevision = UUID()
    @ObservationIgnored private var unfiltered: (feed: KeptFeed, loaded: Bool)?
    /// Briefs deleted and cards hidden on this device, so a list read before the change cannot bring them back.
    @ObservationIgnored private var removed = TodayRemovals()
    /// Settings reads and saves overlap (launch, foreground, the settings screen); a read started before a save is stale.
    @ObservationIgnored private var settingsOrder = ResponseOrder()
    var contextID: UUID { revision }

    struct KeptFeed: Codable {
        let briefs: [TodayBrief]
        let cursor: String?
    }

    func configure(scope: String?, client: InstantClient?) {
        if isLive != (client != nil) { isLive = client != nil }
        guard scope != self.scope else { self.client = client; return }
        self.scope = scope; self.client = client; revision = UUID()
        filterDate = nil; unfiltered = nil; feedRevision = UUID()
        let kept = ConversationStore.kept(KeptFeed.self, named: "moments", scope: scope)
        briefs = kept?.briefs ?? []; cursor = kept?.cursor; hasMore = cursor != nil; loaded = kept != nil
        settings = nil; error = nil; isLoading = false; removed = TodayRemovals()
    }

    private func keepFeed() {
        if let unfiltered {
            let current = Dictionary(briefs.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            let refreshed = TodayRules.merge(unfiltered.feed.briefs.map { current[$0.id] ?? $0 }, known: [], removed: removed)
            let feed = KeptFeed(briefs: refreshed, cursor: unfiltered.feed.cursor)
            self.unfiltered = (feed, unfiltered.loaded)
            if unfiltered.loaded { ConversationStore.keep(feed, named: "moments", scope: scope) }
        } else if loaded {
            ConversationStore.keep(KeptFeed(briefs: briefs, cursor: cursor), named: "moments", scope: scope)
        }
    }

    func filter(_ date: String?) async {
        guard date != filterDate else { return }
        if let date {
            if unfiltered == nil { unfiltered = (KeptFeed(briefs: briefs, cursor: cursor), loaded) }
            briefs = unfiltered?.feed.briefs.filter { $0.localDate == date } ?? []
            cursor = nil
            loaded = false
        } else {
            briefs = TodayRules.merge(unfiltered?.feed.briefs ?? [], known: [], removed: removed)
            cursor = unfiltered?.feed.cursor
            loaded = unfiltered?.loaded ?? false
            unfiltered = nil
        }
        filterDate = date
        feedRevision = UUID()
        let token = feedRevision
        hasMore = cursor != nil
        isLoading = false
        error = nil
        await refresh(preserveHistory: date == nil)
        if token == feedRevision, !isLive, !loaded, briefs.isEmpty { error = TodayError.offline.errorDescription }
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
            self.error = String(localized: "Couldn't sync your Moments preferences. Try again when you're connected.")
            recordFailure("today.context_failed", error)
        }
    }
    func loadNotificationBrief(_ id: String) async {
        guard let client else { return }
        let captured = feedRevision
        do {
            let fresh = try await client.todayBrief(id)
            guard captured == feedRevision, !Task.isCancelled, let brief = TodayRules.merge(fresh, known: nil, removed: removed) else { return }
            guard filterDate == nil || brief.localDate == filterDate else { return }
            if !briefs.contains(where: { $0.id == id }) { briefs.insert(brief, at: 0); keepFeed() }
        } catch { if captured == feedRevision, !isCancellation(error) { self.error = String(localized: "This post is unavailable. It may have been removed.") } }
    }
    func refresh(more: Bool = false, preserveHistory: Bool = false) async {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--today-preview") {
            briefs = TodayRules.merge(TodayPreview.briefs.filter { filterDate == nil || $0.localDate == filterDate },
                                      known: briefs, removed: removed)
            loaded = true
            return
        }
        #endif
        guard let client, !Task.isCancelled, !isLoading, !more || hasMore else { return }
        let token = feedRevision; isLoading = true
        defer { if token == feedRevision { isLoading = false } }
        do {
            let page = try await client.todayBriefs(cursor: more ? cursor : nil, date: filterDate)
            guard token == feedRevision, !Task.isCancelled else { return }
            // The answer may have been read before this device's tick, delete or hide landed.
            let wasLoaded = loaded
            if !loaded { loaded = true }
            let fresh = TodayRules.merge(page.briefs, known: briefs, removed: removed)
            let merged: [TodayBrief]
            let nextCursor: String?
            if more {
                let known = Set(briefs.map(\.id))
                merged = briefs + fresh.filter { !known.contains($0.id) }
                nextCursor = page.nextCursor
            } else if preserveHistory, page.nextCursor != nil, let last = page.briefs.last, briefs.count > page.briefs.count {
                let known = Set(page.briefs.map(\.id))
                merged = fresh + briefs.filter { !known.contains($0.id) && ($0.scheduledAt < last.scheduledAt || ($0.scheduledAt == last.scheduledAt && $0.id < last.id)) }
                nextCursor = cursor
            } else {
                merged = fresh
                nextCursor = page.nextCursor
            }
            let changed = briefs != merged || cursor != nextCursor
            if briefs != merged { briefs = merged }
            if cursor != nextCursor { cursor = nextCursor }
            if hasMore != (cursor != nil) { hasMore = cursor != nil }
            if error != nil { error = nil }
            if !wasLoaded || changed { keepFeed() }
            ListeningDiagnostics.shared.record("today.loaded", ["briefs": String(page.briefs.count), "phase": more ? "older" : "latest"])
        } catch {
            guard token == feedRevision else { return }
            // SwiftUI cancels view tasks when changing tabs or leaving the foreground.
            // URLSession reports this as -999; it is not a failed server request.
            if isCancellation(error) { ListeningDiagnostics.shared.record("today.load_cancelled"); return }
            self.error = String(localized: "Couldn't load Moments. Pull down to try again.")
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
            keepFeed()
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
            keepFeed()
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
        keepFeed()
        let fresh = try await client.todayBrief(brief.id)
        guard token == revision else { throw CancellationError() }
        if let index = briefs.firstIndex(where: { $0.id == brief.id }),
           let updated = TodayRules.merge(fresh, known: briefs[index], removed: removed) { briefs[index] = updated }
        keepFeed()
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
        keepFeed()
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
        case .offline: String(localized: "Connect to your Impo account to use Moments.")
        case .exportFailed: String(localized: "Couldn't create the full-page capture. Please try again.")
        case .empty: String(localized: "There aren't any posts in Moments for this day yet.")
        }
    }
}
