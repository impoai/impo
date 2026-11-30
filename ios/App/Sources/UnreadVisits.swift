import SwiftUI
import InstantClient

/// One visit of Main Chat (contracts/read-state.md): the read position it opened with decides
/// where the "New messages" separator sits for the whole visit. Only an opening that permits
/// navigation reveals it; a retained tab visit takes a new snapshot without moving the list.
struct ChatUnreadVisit: Equatable {
    static let separatorID = "chat.unread"
    static let maximumOlderLoads = 3
    /// Changes on every visible visit; it does not itself authorize a scroll request.
    private(set) var number = 0
    /// Nil until known; `.max` when the visit opened with nothing unread.
    private(set) var lastRead: Int?
    var olderLoads = 0
    /// The separator has been on screen; reading starts from there.
    var revealed = false
    /// A new visible visit of a retained page takes a new snapshot without moving its viewport.
    private(set) var preservesViewport = false
    private(set) var follows = 0

    mutating func begin(_ chat: MainChatReadState?, preservingViewport: Bool = false) {
        let keeps = preservingViewport && ReadStateRules.returnKeepsViewport(lastRead: lastRead, separatorShown: revealed)
        number += 1; lastRead = nil; olderLoads = 0; revealed = keeps
        preservesViewport = keeps
        snapshot(chat)
    }

    mutating func sent() {
        follows += 1; revealed = true; preservesViewport = true
    }

    static func sending(in messages: [ChatMessage]) -> String? {
        messages.last { $0.delivery?.phase == .preparing || $0.delivery?.phase == .sending }?.delivery?.clientId
    }

    mutating func snapshot(_ chat: MainChatReadState?) {
        guard lastRead == nil, let chat else { return }
        lastRead = chat.hasUnread ? chat.lastReadSequence : .max
    }

    /// Whether the loaded history reaches the first unread message.
    func reaches(_ messages: [ChatMessage], hasOlder: Bool) -> Bool {
        guard let lastRead, lastRead != .max else { return true }
        return ReadStateRules.reachesFirstUnread(oldestLoaded: messages.compactMap(\.sequence).min(), lastRead: lastRead, reachedStart: !hasOlder)
    }

    /// The message the separator sits above, or nil: nothing unread, or not reached within three older pages.
    func firstUnread(in messages: [ChatMessage], hasOlder: Bool, othersCount: Bool = false) -> String? {
        guard let lastRead, lastRead != .max, reaches(messages, hasOlder: hasOlder) else { return nil }
        return ReadStateRules.firstUnread(messages.map { ($0.id, $0.unreadRole(othersCount: othersCount), $0.sequence, $0.status) }, after: lastRead)
    }

    func needsOlder(in messages: [ChatMessage], hasOlder: Bool, loading: Bool) -> Bool {
        guard !preservesViewport, let lastRead, lastRead != .max, hasOlder, !loading, olderLoads < Self.maximumOlderLoads,
              messages.contains(where: { $0.sequence != nil }) else { return false }
        return !reaches(messages, hasOlder: hasOlder)
    }
}

/// Sits above the first unread agent message for the visit; presentation only, like a day separator.
struct NewMessagesSeparator: View {
    var body: some View {
        HStack(spacing: AppSpace.s3) {
            Rectangle().fill(InstantStyle.accent.opacity(0.35)).frame(height: AppLayout.hairline)
            Text("New messages").font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.accent)
                .fixedSize().accessibilityAddTraits(.isHeader)
            Rectangle().fill(InstantStyle.accent.opacity(0.35)).frame(height: AppLayout.hairline)
        }
        .padding(.top, AppSpace.s4).padding(.bottom, AppSpace.s1)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("chat.unreadSeparator")
    }
}

/// One visit of Today: posts after the position it opened with show "New" until the next visit.
struct TodayUnreadVisit: Equatable {
    private(set) var snapshot: TodayReadState?
    private var taken = false

    mutating func begin(_ today: TodayReadState?) { snapshot = nil; taken = false; take(today) }
    mutating func take(_ today: TodayReadState?) {
        guard !taken, let today else { return }
        snapshot = today; taken = true
    }
    func isNew(_ brief: TodayBrief) -> Bool {
        ReadStateRules.isNew(brief, snapshot: snapshot)
    }
}

/// The "New" mark beside a post's day label: this visit's marker, in the accent, not an unread mark.
struct NewPostMark: View {
    var body: some View {
        HStack(spacing: AppSpace.s1) {
            Circle().fill(InstantStyle.accent).frame(width: 8, height: 8).accessibilityHidden(true)
            Text("New").font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.accent)
        }
        .accessibilityElement(children: .combine).accessibilityLabel("New")
    }
}
