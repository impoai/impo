import Foundation

public enum SpaceActivityRules {
    public static func merging(_ known: [String: Date], with updates: [(ownerId: String, lastActivityAt: String?)]) -> [String: Date] {
        updates.reduce(into: known) { activity, update in
            guard let date = update.lastActivityAt.flatMap(ReadStateRules.date) else { return }
            let key = ShareSpaceRules.key(update.ownerId)
            if activity[key].map({ date > $0 }) ?? true { activity[key] = date }
        }
    }

    public static func ordered<Space>(_ spaces: [Space], owner: KeyPath<Space, String?>, activity: [String: Date]) -> [Space] {
        spaces.enumerated().sorted { a, b in
            let x = a.element[keyPath: owner], y = b.element[keyPath: owner]
            if (x == nil) != (y == nil) { return x == nil }
            switch (x.flatMap { activity[ShareSpaceRules.key($0)] }, y.flatMap { activity[ShareSpaceRules.key($0)] }) {
            case let (p?, q?) where p != q: return p > q
            case (.some, nil): return true
            case (nil, .some): return false
            default: return a.offset < b.offset
            }
        }.map(\.element)
    }
}

public enum SidebarSpaceRules {
    /// How many rows the sidebar shows, Personal included; the other groups are behind "More groups".
    public static let limit = 8

    /// One space the person has, as this device knows it.
    public struct Space: Equatable, Sendable {
        /// Nil is Personal.
        public let ownerId: String?
        /// Its chat has unread items or its Moments has new posts (`SpaceReadState.isUnread`).
        public let unread: Bool
        public init(ownerId: String?, unread: Bool = false) {
            self.ownerId = ownerId; self.unread = unread
        }
    }

    /// What the section draws: the rows in order (nil is Personal), and how many groups wait behind "More groups".
    public struct Rows: Equatable, Sendable {
        public let owners: [String?]
        public let more: Int
        /// A group behind "More groups" has something unread, so that row carries a dot.
        public let moreUnread: Bool
        public static let none = Rows(owners: [], more: 0, moreUnread: false)
    }

    /// The first `limit` are rows; the open one has a check. No section shows when every row would be the open space:
    /// there is nothing to switch to.
    public static func rows(_ spaces: [Space], active: String?, activity: [String: Date] = [:], limit: Int = limit) -> Rows {
        let active = ShareSpaceRules.key(active)
        var seen = Set<String>()
        let unique = spaces.filter { seen.insert(ShareSpaceRules.key($0.ownerId)).inserted }
        let ranked = SpaceActivityRules.ordered(unique, owner: \.ownerId, activity: activity)
        let shown = ranked.prefix(max(0, limit)), hidden = ranked.dropFirst(max(0, limit))
        guard shown.contains(where: { ShareSpaceRules.key($0.ownerId) != active }) else { return .none }
        return Rows(owners: shown.map(\.ownerId), more: hidden.count, moreUnread: hidden.contains(where: \.unread))
    }
}
