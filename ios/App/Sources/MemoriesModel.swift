import SwiftUI
import InstantClient

/// Display order and names for Mem0's default categories. The server may add categories;
/// unknown ones still load under their raw name at the end.
struct MemoryCategoryInfo: Identifiable, Hashable {
    let id: String
    let title: String
    let symbol: String

    static let health = MemoryCategoryInfo(id: "health", title: String(localized: "Health"), symbol: "heart.fill")
    static let personal = MemoryCategoryInfo(id: "personal_details", title: String(localized: "About you"), symbol: "person.fill")
    static let preferences = MemoryCategoryInfo(id: "user_preferences", title: String(localized: "Preferences"), symbol: "star")
    /// Every category except Health, which has its own large card.
    static let folders: [MemoryCategoryInfo] = [
        personal, preferences,
        .init(id: "family", title: String(localized: "Family"), symbol: "figure.2.and.child.holdinghands"),
        .init(id: "professional_details", title: String(localized: "Work"), symbol: "briefcase.fill"),
        .init(id: "hobbies", title: String(localized: "Hobbies"), symbol: "paintpalette.fill"),
        .init(id: "travel", title: String(localized: "Travel"), symbol: "airplane"),
        .init(id: "food", title: String(localized: "Food"), symbol: "fork.knife"),
        .init(id: "sports", title: String(localized: "Sports"), symbol: "figure.run"),
        .init(id: "music", title: String(localized: "Music"), symbol: "music.note"),
        .init(id: "entertainment", title: String(localized: "Entertainment"), symbol: "film.fill"),
        .init(id: "technology", title: String(localized: "Technology"), symbol: "desktopcomputer"),
        .init(id: "fashion", title: String(localized: "Fashion"), symbol: "tshirt.fill"),
        .init(id: "milestones", title: String(localized: "Milestones"), symbol: "flag.fill"),
        .init(id: "misc", title: String(localized: "Other"), symbol: "square.grid.2x2.fill"),
    ]
    static func named(_ id: String) -> MemoryCategoryInfo {
        ([health] + folders).first { $0.id == id } ?? .init(id: id, title: id.replacingOccurrences(of: "_", with: " ").capitalized, symbol: "folder.fill")
    }
}

@MainActor @Observable
final class MemoriesModel {
    var summary: MemorySummary?
    /// Loaded pages per category, newest first.
    var pages: [String: [Memory]] = [:]
    var cursors: [String: String] = [:]
    var loading: Set<String> = []
    var error: String?
    /// Stored, not computed over the ignored client, so the screen updates when it changes (docs/ios-rendering.md rule 9).
    private(set) var isLive = false
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var scope: String?
    @ObservationIgnored private var revision = UUID()
    /// Memories forgotten on this device, so a page read before the delete landed cannot bring one back.
    @ObservationIgnored private var forgotten: Set<String> = []

    struct KeptMemories: Codable {
        let summary: MemorySummary?
        let pages: [String: [Memory]]
        let cursors: [String: String]
    }

    func configure(scope: String?, client: InstantClient?) {
        if isLive != (client != nil) { isLive = client != nil }
        guard scope != self.scope else { self.client = client; return }
        self.scope = scope; self.client = client; revision = UUID()
        let kept = ConversationStore.kept(KeptMemories.self, named: "memories", scope: scope)
        summary = kept?.summary; pages = kept?.pages ?? [:]; cursors = kept?.cursors ?? [:]
        loading = []; error = nil; forgotten = []
    }

    private func keepMemories() {
        ConversationStore.keep(KeptMemories(summary: summary, pages: pages, cursors: cursors), named: "memories", scope: scope)
    }

    func count(_ category: String) -> Int { summary?.categories[category] ?? 0 }
    func hasMore(_ category: String) -> Bool { cursors[category] != nil }

    /// Summary plus the first memories of the categories shown on the overview.
    func refresh() async {
        guard let client, !Task.isCancelled else { return }
        let token = revision
        do {
            let value = try await client.memorySummary()
            guard token == revision, !Task.isCancelled else { return }
            if summary != value {
                summary = value
                pages = pages.filter { value.categories[$0.key, default: 0] > 0 }
                cursors = cursors.filter { value.categories[$0.key, default: 0] > 0 }
                keepMemories()
            }
            if error != nil { error = nil }
            for category in [MemoryCategoryInfo.health, .personal, .preferences].map(\.id) where count(category) > 0 {
                await load(category)
            }
            ListeningDiagnostics.shared.record("memories.loaded", ["total": String(value.total)])
        } catch {
            guard token == revision, !isCancellation(error) else { return }
            self.error = String(localized: "Couldn't load your memories. Pull down to try again.")
            ListeningDiagnostics.shared.record("memories.load_failed", ["status": String((error as? InstantAPIError)?.statusCode ?? 0)])
        }
    }

    func load(_ category: String, more: Bool = false) async {
        guard let client, !loading.contains(category), !more || hasMore(category) else { return }
        let token = revision
        loading.insert(category)
        defer { if token == revision { loading.remove(category) } }
        do {
            let page = try await client.memories(category: category, cursor: more ? cursors[category] : nil)
            guard token == revision, !Task.isCancelled else { return }
            let fresh = page.memories.filter { !forgotten.contains($0.id) }
            let next: [Memory]
            if more {
                let known = Set((pages[category] ?? []).map(\.id))
                next = (pages[category] ?? []) + fresh.filter { !known.contains($0.id) }
            } else { next = fresh }
            if pages[category] != next || cursors[category] != page.nextCursor {
                if pages[category] != next { pages[category] = next }
                if cursors[category] != page.nextCursor { cursors[category] = page.nextCursor }
                keepMemories()
            }
            if error != nil { error = nil }
        } catch {
            guard token == revision, !isCancellation(error) else { return }
            self.error = String(localized: "Couldn't load these memories. Try again when you're connected.")
        }
    }

    /// Forget one memory everywhere it is shown, then refresh counts.
    func forget(_ memory: Memory) async {
        guard let client else { return }
        let token = revision
        do {
            try await client.deleteMemory(memory.id)
            guard token == revision else { return }
            forgotten.insert(memory.id)
            for key in pages.keys { pages[key]?.removeAll { $0.id == memory.id } }
            keepMemories()
            if let value = try? await client.memorySummary(), token == revision, summary != value {
                summary = value
                keepMemories()
            }
        } catch {
            guard token == revision, !isCancellation(error) else { return }
            self.error = String(localized: "Couldn't remove this memory. Try again.")
        }
    }

    private func isCancellation(_ error: Error) -> Bool {
        let ns = error as NSError
        return Task.isCancelled || error is CancellationError || (ns.domain == NSURLErrorDomain && ns.code == NSURLErrorCancelled)
    }
}
