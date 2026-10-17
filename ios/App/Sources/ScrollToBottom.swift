import SwiftUI

/// Chat-style scrolling for a message list.
///
/// New content (a reply, streamed text, the user's own message) keeps the list at the latest
/// entry only while the reader is following the bottom. Once they scroll away, their position
/// never moves on its own and a "scroll to bottom" button appears. Following is decided by the
/// reader's scrolling alone: growing content must not count as "no longer at the bottom".
struct ConversationLayoutRevisionKey: PreferenceKey {
    static let defaultValue: [String: Int] = [:]
    static func reduce(value: inout [String: Int], nextValue: () -> [String: Int]) {
        value.merge(nextValue(), uniquingKeysWith: { _, new in new })
    }
}

/// Counts appended messages once; older pages and streamed text are not new messages.
struct ConversationUnreadTracker {
    private var previous: [String] = []
    private(set) var unread: Set<String> = []

    mutating func update(_ ids: [String], following: Bool) {
        defer { previous = ids }
        guard !following else { unread = []; return }
        guard let tail = previous.last, let index = ids.firstIndex(of: tail) else {
            unread = []; return
        }
        let known = Set(previous)
        unread.formIntersection(ids)
        unread.formUnion(ids.dropFirst(index + 1).filter { !known.contains($0) })
    }

    mutating func markRead() { unread = [] }
}

struct FollowsBottom: ViewModifier {
    let proxy: ScrollViewProxy
    /// ID of the view placed after the last entry.
    let bottomID: String
    /// Changes whenever entries are added or the last entry grows.
    let content: AnyHashable
    var messageIDs: [String] = []
    /// False while the list is filtered (search): nothing follows then.
    var enabled = true
    var identifier: String

    @State private var following = true
    @State private var atBottom = true
    @State private var selectingText = false
    @State private var layoutFollow: Task<Void, Never>?
    @State private var visibleEntry: String?
    @State private var unread = ConversationUnreadTracker()

    func body(content view: Content) -> some View {
        view
            .onPreferenceChange(ResponseSelectionActiveKey.self) { selectingText = $0 }
            // Initial placement and short conversations belong at the bottom. Size changes
            // while reading must preserve the visible entry instead of re-anchoring the list.
            .defaultScrollAnchor(.bottom, for: .initialOffset)
            .defaultScrollAnchor(.bottom, for: .alignment)
            .scrollPosition(id: $visibleEntry, anchor: .top)
            .onScrollGeometryChange(for: Bool.self) { geometry in
                geometry.contentOffset.y + geometry.containerSize.height >= geometry.contentSize.height - geometry.contentInsets.bottom - 40
            } action: { _, value in
                atBottom = value
                if value { unread.markRead() }
            }
            .onChange(of: messageIDs, initial: true) { _, ids in unread.update(ids, following: following || !enabled) }
            .onPreferenceChange(ConversationLayoutRevisionKey.self) { revision in
                guard revision.values.contains(where: { $0 > 0 }), enabled, following, !selectingText else { return }
                layoutFollow?.cancel()
                layoutFollow = Task { @MainActor in
                    // Let the native cards finish layout before resolving the bottom anchor.
                    try? await Task.sleep(for: .milliseconds(80))
                    guard !Task.isCancelled, enabled, following, !selectingText else { return }
                    withAnimation(.easeOut(duration: 0.2)) { proxy.scrollTo(bottomID, anchor: .bottom) }
                }
            }
            .onDisappear { layoutFollow?.cancel() }
            .onScrollPhaseChange { old, new in
                // A drag stops following; wherever the reader comes to rest decides whether to resume.
                if new == .tracking || new == .interacting { following = false; layoutFollow?.cancel() }
                if new == .idle, old == .tracking || old == .interacting || old == .decelerating {
                    following = atBottom
                    if following { unread.markRead() }
                }
            }
            .onChange(of: content) { _, _ in
                guard enabled, following, !selectingText else { return }
                withAnimation(.easeOut(duration: 0.2)) { proxy.scrollTo(bottomID, anchor: .bottom) }
            }
            .overlay(alignment: .bottom) {
                if !following && !atBottom {
                    Button {
                        following = true
                        unread.markRead()
                        withAnimation(.easeOut(duration: 0.25)) { proxy.scrollTo(bottomID, anchor: .bottom) }
                    } label: {
                        HStack(spacing: AppSpace.s2) {
                            ImpoIcon("arrow.down", size: 15)
                            if !unread.unread.isEmpty {
                                Text("\(unread.unread.count) new \(unread.unread.count == 1 ? "message" : "messages")")
                                    .font(AppFont.ui.weight(.medium))
                            }
                        }.foregroundStyle(InstantStyle.ink)
                            .padding(.horizontal, unread.unread.isEmpty ? 0 : AppSpace.s3)
                            .frame(minWidth: 44, minHeight: 44)
                            .background(InstantStyle.paperElevated, in: Capsule())
                            .overlay(Capsule().strokeBorder(InstantStyle.border, lineWidth: 0.8))
                            .shadow(color: .black.opacity(0.12), radius: 6, y: 2)
                    }
                    .buttonStyle(.plain).padding(.bottom, 10)
                    .accessibilityLabel(unread.unread.isEmpty ? "Scroll to bottom" : "\(unread.unread.count) new messages. Scroll to bottom")
                    .accessibilityValue(String(unread.unread.count)).accessibilityIdentifier(identifier)
                    .transition(.opacity.combined(with: .scale(scale: 0.85)))
                }
            }
    }
}

extension View {
    func followsBottom(_ proxy: ScrollViewProxy, bottomID: String = "bottom", content: AnyHashable, messageIDs: [String] = [], enabled: Bool = true, identifier: String) -> some View {
        modifier(FollowsBottom(proxy: proxy, bottomID: bottomID, content: content, messageIDs: messageIDs, enabled: enabled, identifier: identifier))
    }
}
