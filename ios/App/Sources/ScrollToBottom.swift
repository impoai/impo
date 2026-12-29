import SwiftUI
import ConversationUI

/// Renderer diagnostics also consume this preference outside conversations.
struct ConversationLayoutRevisionKey: PreferenceKey {
    static let defaultValue: [String: Int] = [:]
    static func reduce(value: inout [String: Int], nextValue: () -> [String: Int]) {
        value.merge(nextValue(), uniquingKeysWith: { _, new in new })
    }
}

/// Message identity and role stay separate from loading rows, day headings and token updates.
struct ConversationUnreadMessages: Equatable {
    let ids: [String]
    let agentReplies: Set<String>

    init(_ messages: [ChatMessage], othersCount: Bool = false) {
        ids = messages.map(\.id)
        agentReplies = Set(messages.filter { $0.unreadRole(othersCount: othersCount) == "assistant" }.map(\.id))
    }

    func count(in tracker: ConversationUnreadTracker) -> Int {
        tracker.unread.intersection(agentReplies).count
    }
}

enum ConversationJumpLog {
    static func record(_ jump: ConversationJump) {
        ListeningDiagnostics.shared.record("chat.jump", ["status": jump.kind.rawValue, "messageId": jump.row, "rows": String(jump.rows),
            jump.kind == .movedDown ? "points" : "seconds": String(format: "%.1f", jump.amount), "reason": jump.cause])
    }
}

/// Impo styling around the same measured conversation component used by Rebyte.
struct ImpoConversationScrollView: View {
    @Environment(\.primaryPageActive) private var pageActive
    let rows: [ConversationListRow]
    let unreadMessages: ConversationUnreadMessages
    var enabled = true
    let identifier: String
    var padding = EdgeInsets(top: 8, leading: ConversationStyle.pageInset,
                             bottom: 24, trailing: ConversationStyle.pageInset)
    /// Called when the reader reaches the oldest row, to load the page before it.
    var onReachTop: () -> Void = {}
    /// Opens the list at this row instead of the latest one (contracts/read-state.md).
    var reveal: ConversationListReveal?
    var followRequest = 0
    var onVisibleRows: ([String]) -> Void = { _ in }
    var jumpCause: String?
    @State private var selecting: Set<String> = []
    @State private var unread = ConversationUnreadTracker()
    @State private var pendingHistory: HistoryEdge?
    @State private var latestVisibleRows: [String] = []
    @State private var moments = RewindMomentRoute()
    @State private var files = DriveLinkRoute()

    private struct HistoryEdge: Equatable {
        let first: String?
        let count: Int
    }

    var body: some View {
        let historyEdge = HistoryEdge(first: rows.first?.id, count: rows.count)
        let onJump: ((ConversationJump) -> Void)? = jumpCause == nil ? nil : { ConversationJumpLog.record($0) }
        // Each row is hosted on its own, so selection reaches the list through this closure, not a preference.
        let rows = rows.map { row in
            ConversationListRow(id: row.id, revision: row.revision) {
                row.content.environment(moments).environment(files).onPreferenceChange(ResponseSelectionActiveKey.self) { active in
                    if active { selecting.insert(row.id) } else { selecting.remove(row.id) }
                }
            }
        }
        ConversationList(rows: rows, enabled: enabled, isInteracting: !pageActive || !selecting.isEmpty, scrollRequest: followRequest,
            spacing: ConversationStyle.rowGap, padding: padding, maximumWidth: ConversationStyle.readingWidth,
            // The shared list reports each history edge and visible range only once.
            // Keep those events while inactive, including initial UIKit appearance;
            // dropping them would prevent the retained list from reporting them again.
            onReachTop: { pendingHistory = historyEdge }, reveal: pageActive && !latestVisibleRows.isEmpty ? reveal : nil,
            onVisibleRows: { latestVisibleRows = $0 }, cause: jumpCause ?? "update", onJump: onJump) { status, followLatest in
                let unreadCount = unreadMessages.count(in: unread)
                Group {
                    if status.showsReturnToLatest {
                        Button { unread.markRead(); followLatest() } label: {
                            HStack(spacing: AppSpace.s2) {
                                ImpoIcon("arrow.down", size: 15)
                                if unreadCount > 0 {
                                    Text("\(unreadCount) new messages")
                                        .font(AppFont.ui.weight(.medium))
                                }
                            }.foregroundStyle(InstantStyle.ink)
                                .padding(.horizontal, unreadCount == 0 ? 0 : AppSpace.s3)
                                .frame(minWidth: 44, minHeight: 44)
                                .background(InstantStyle.paperElevated, in: Capsule())
                                .overlay(Capsule().strokeBorder(InstantStyle.border, lineWidth: 0.8))
                                .shadow(color: .black.opacity(0.12), radius: 6, y: 2)
                        }
                        .buttonStyle(.plain).padding(.bottom, 10)
                        .accessibilityLabel(unreadCount == 0 ? String(localized: "Scroll to bottom") : String(localized: "\(unreadCount) new messages. Scroll to bottom"))
                        .accessibilityValue(unreadCount.formatted()).accessibilityIdentifier(identifier)
                        .transition(.opacity.combined(with: .scale(scale: 0.85)))
                    }
                }
                .onChange(of: unreadMessages, initial: true) { _, messages in
                    unread.update(messages.ids, following: pageActive && (status.isFollowing || !enabled))
                }
                .onChange(of: pageActive && (status.isFollowing || !enabled)) { _, following in
                    unread.update(unreadMessages.ids, following: following)
                }
            }
            .onChange(of: pageActive ? pendingHistory : nil, initial: true) { _, pending in
                guard let pending else { return }
                pendingHistory = nil
                guard pending == historyEdge else { return }
                onReachTop()
            }
            .onChange(of: pageActive ? latestVisibleRows : nil, initial: true) { _, visible in
                if let visible { onVisibleRows(visible) }
            }
            .scrollIndicators(.hidden)
            .modifier(RewindMomentPresenter(route: moments))
            .modifier(DriveLinkPresenter(route: files))
    }
}
