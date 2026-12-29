import SwiftUI
import UIKit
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
    var checkedLocalHistory = false
    /// The separator has been on screen; reading starts from there.
    var revealed = false
    /// A new visible visit of a retained page takes a new snapshot without moving its viewport.
    private(set) var preservesViewport = false
    private(set) var follows = 0

    var canInterruptOpening: Bool { !revealed && !preservesViewport && lastRead != .max }

    mutating func begin(_ chat: MainChatReadState?, preservingViewport: Bool = false) {
        let keeps = preservingViewport && ReadStateRules.returnKeepsViewport(lastRead: lastRead, separatorShown: revealed)
        number += 1; lastRead = nil; olderLoads = 0; revealed = keeps; checkedLocalHistory = false
        preservesViewport = keeps
        snapshot(chat)
    }

    mutating func sent() {
        follows += 1; revealed = true; preservesViewport = true
    }

    mutating func keepReadingPosition() {
        preservesViewport = true
        revealed = true
    }

    static func sending(in messages: [ChatMessage]) -> String? {
        messages.last { $0.delivery?.phase == .preparing || $0.delivery?.phase == .sending }?.delivery?.clientId
    }

    mutating func snapshot(_ chat: MainChatReadState?) {
        guard lastRead == nil, let chat else { return }
        lastRead = chat.hasUnread ? chat.lastReadSequence : .max
    }

    enum Opening: Equatable {
        case none
        case message(String)
        case history(after: Int, gap: MessageSyncGap?)

        var messageID: String? {
            if case .message(let id) = self { return id }
            return nil
        }
    }

    func opening(in messages: [ChatMessage], hasOlder: Bool, gaps: [MessageSyncGap], othersCount: Bool) -> Opening {
        guard let lastRead, lastRead != .max else { return .none }
        let candidate = messages.first {
            ($0.sequence ?? 0) > lastRead && $0.unreadRole(othersCount: othersCount) == "assistant" && ReadStateRules.isFinished($0.status)
        }
        let until = candidate?.sequence ?? Int.max
        let gap = gaps.first { $0.beforeSequence > lastRead + 1 && $0.afterSequence < until - 1 }
        let oldest = messages.lazy.compactMap(\.sequence).min()
        if !checkedLocalHistory, hasOlder, let oldest, oldest > lastRead + 1, (gap?.afterSequence ?? .max) > lastRead {
            return .history(after: lastRead, gap: nil)
        }
        if let gap { return .history(after: max(lastRead, gap.afterSequence), gap: gap) }
        return candidate.map { .message($0.id) } ?? .none
    }

    func firstUnread(in messages: [ChatMessage], hasOlder: Bool, othersCount: Bool = false) -> String? {
        opening(in: messages, hasOlder: hasOlder, gaps: [], othersCount: othersCount).messageID
    }

    func needsOlder(in messages: [ChatMessage], hasOlder: Bool, loading: Bool) -> Bool {
        guard !preservesViewport, let lastRead, lastRead != .max, hasOlder, !loading, olderLoads < Self.maximumOlderLoads,
              messages.contains(where: { $0.sequence != nil }) else { return false }
        return !ReadStateRules.reachesFirstUnread(oldestLoaded: messages.compactMap(\.sequence).min(), lastRead: lastRead, reachedStart: !hasOlder)
    }
}

struct UnreadScrollGesture: UIGestureRecognizerRepresentable {
    let enabled: Bool
    let began: () -> Void

    func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator() }

    func makeUIGestureRecognizer(context: Context) -> UIPanGestureRecognizer {
        let pan = UIPanGestureRecognizer()
        pan.isEnabled = enabled
        pan.cancelsTouchesInView = false
        pan.delaysTouchesEnded = false
        pan.delegate = context.coordinator
        return pan
    }

    func updateUIGestureRecognizer(_ pan: UIPanGestureRecognizer, context: Context) {
        if pan.isEnabled != enabled { pan.isEnabled = enabled }
    }

    func handleUIGestureRecognizerAction(_ pan: UIPanGestureRecognizer, context: Context) {
        if enabled && pan.state == .began { began() }
    }

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            guard let pan = gestureRecognizer as? UIPanGestureRecognizer else { return false }
            let velocity = pan.velocity(in: pan.view)
            return abs(velocity.y) > abs(velocity.x)
        }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                               shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }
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
