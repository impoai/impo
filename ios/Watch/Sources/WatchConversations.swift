import InstantClient
import SwiftUI

enum WatchConversation: Hashable {
    case main
    case task(id: String, sessionID: String, title: String)

    var title: String {
        switch self {
        case .main: String(localized: "Main Chat")
        case .task(_, _, let title): title
        }
    }

    var taskID: String? {
        if case .task(let id, _, _) = self { return id }
        return nil
    }

    var sessionID: String? {
        if case .task(_, let id, _) = self { return id }
        return nil
    }

    func page(_ client: InstantClient, after: Int? = nil, before: Int? = nil, limit: Int = 12) async throws -> WatchConversationPage {
        // An empty backward page echoes this bound. Keep it representable on 32-bit watches.
        let before = before ?? Int(exactly: 9_007_199_254_740_991 as Int64) ?? Int.max
        if let taskID {
            let page = if let after { try await client.taskConversation(taskID, afterSequence: after, limit: limit) }
                else { try await client.taskConversation(taskID, beforeSequence: before, limit: limit) }
            guard page.conversationId == sessionID else { throw InstantClientError.invalidResponse }
            return .init(id: page.conversationId, title: page.title, messages: page.messages, hasMore: page.hasMore,
                         before: page.nextBeforeSequence, after: page.nextAfterSequence)
        }
        let page = if let after { try await client.conversation(afterSequence: after, limit: limit) }
            else { try await client.conversation(beforeSequence: before, limit: limit) }
        return .init(id: page.conversationId, title: title, messages: page.messages, hasMore: page.hasMore,
                     before: page.nextBeforeSequence, after: page.nextAfterSequence)
    }
}

struct WatchConversationAlert: Hashable {
    let conversation: WatchConversation
    let sessionID: String
    let sequence: Int?
    let registrationID: String

    init?(userInfo: [AnyHashable: Any]) {
        let data = userInfo.reduce(into: [String: String]()) {
            if let key = $1.key as? String, let value = $1.value as? String { $0[key] = value }
        }
        guard let route = PushRoute(data: data), let sessionID = route.sessionId,
              let expiresAt = ReadStateRules.date(route.expiresAt), expiresAt > Date() else { return nil }
        switch route.category {
        case .chat:
            conversation = .main
        case .tasks, .scheduledTasks:
            conversation = .task(id: route.targetId, sessionID: sessionID, title: String(localized: "Conversation"))
        default:
            return nil
        }
        self.sessionID = sessionID
        registrationID = route.registrationId
        sequence = data["sequence"].flatMap(Int.init).flatMap { WatchMessageHandoff.validSequence($0) ? $0 : nil }
    }
}

struct WatchConversationPage {
    let id: String
    let title: String
    let messages: [ConversationMessage]
    let hasMore: Bool
    let before: Int
    let after: Int
}

private extension ConversationMessage {
    var watchFinished: Bool {
        (role == "user" || role == "assistant") && (status == "completed" || status == "failed")
            && (role == "user" || hasPartContent || bodyUnavailable || status == "failed" || !text.isEmpty)
    }
}

private struct WatchMessageText {
    let body: String
    let hasText: Bool
    let hasPhoneContent: Bool

    init(_ message: ConversationMessage) {
        let layout = ReplyLayout(text: message.text, hostsGames: true)
        let fragments = layout.segments.compactMap { segment -> String? in
            guard case .text(let markdown, _) = segment else { return nil }
            // Keep the text of links. The watch offers Handoff for the original content.
            let rendered = try? AttributedString(markdown: markdown, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace))
            return rendered.map { String($0.characters) } ?? markdown
        }
        let plain = fragments.joined(separator: "\n\n").trimmingCharacters(in: .whitespacesAndNewlines)
        hasText = !plain.isEmpty
        hasPhoneContent = !message.files.isEmpty || !message.browserViews.isEmpty || !message.products.isEmpty
            || message.call != nil || message.driveFile != nil || layout.segments.count != fragments.count
            || message.text.contains("![") || (message.hasPartContent && plain.isEmpty)
        if hasText { body = plain }
        else if message.status == "failed" { body = String(localized: "Reply failed") }
        else if message.bodyUnavailable { body = String(localized: "Message unavailable") }
        else { body = String(localized: "View message on iPhone") }
    }
}

struct WatchConversationList {
    let main: WatchConversationPage
    let tasks: [TaskSummary]
    let reads: ReadState

    static func load(_ client: InstantClient) async throws -> Self {
        async let main = WatchConversation.main.page(client, limit: 8)
        async let tasks = client.tasks()
        async let reads = client.readState()
        return try await .init(main: main, tasks: Array(tasks.filter { $0.scheduleId == nil }.prefix(5)), reads: reads)
    }

    var lastMessage: ConversationMessage? {
        main.messages.last { $0.watchFinished }
    }
}

struct WatchConversationLink: View {
    let conversation: WatchConversation
    let preview: String?
    let date: String?
    let unread: Int
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 3) {
                HStack {
                    Text(verbatim: conversation.title).font(.headline).lineLimit(1)
                    Spacer(minLength: 4)
                    if unread > 0 {
                        Text(verbatim: unread > 99 ? "99+" : unread.formatted())
                            .font(.caption2.weight(.semibold)).padding(.horizontal, 5).padding(.vertical, 2)
                            .foregroundStyle(.white).background(.red, in: Capsule())
                    }
                }
                if let preview { Text(verbatim: preview).lineLimit(1).font(.footnote).foregroundStyle(.secondary) }
                if let date = date.flatMap(ReadStateRules.date) {
                    Text(date, style: .relative).lineLimit(1).font(.caption2).foregroundStyle(.secondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.vertical, 6).padding(.horizontal, 2)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(ReadStateRules.countLabel(conversation.title, count: unread))
        .accessibilityValue(preview ?? "")
    }

    static func main(_ list: WatchConversationList?, unread: Int, action: @escaping () -> Void) -> Self {
        let message = list?.lastMessage
        return .init(conversation: .main, preview: message.map { WatchMessageText($0).body }, date: message?.createdAt, unread: unread, action: action)
    }
}

struct WatchConversationReader: View {
    @Environment(WatchSessionModel.self) private var session
    @Environment(\.scenePhase) private var phase
    @Environment(\.isLuminanceReduced) private var dimmed
    let conversation: WatchConversation
    let credential: WatchCredential
    var alert: WatchConversationAlert?

    @State private var page: WatchConversationPage?
    @State private var messages: [ConversationMessage] = []
    @State private var cursor: Int?
    @State private var unreadStart: Int?
    @State private var opening: Int?
    @State private var visibleEnds: Set<Int> = []
    @State private var seen: Set<Int> = []
    @State private var handoff: WatchMessageHandoff?
    @State private var sentToPhone: String?
    @State private var loading = false
    @State private var failed = false
    @State private var earlier: Int?
    @State private var more = false
    @State private var earlierUnread = false

    var body: some View {
        Group {
            if available { reader }
            else { Text("Open Impo on your iPhone to connect.") }
        }
        .containerBackground(for: .navigation) { WatchFrostedBackground() }
        .navigationTitle(page?.title ?? conversation.title)
        .userActivity(WatchMessageHandoff.activityType, element: available ? handoff : nil) { item, activity in
            item.configure(activity)
        }
        .task(id: active) {
            guard available, active else { return }
            if page == nil { await open() }
            else { await loadMore() }
        }
        .onChange(of: active ? readCandidate : nil) { _, candidate in
            guard available, let candidate, let page else { return }
            session.recordConversationRead(candidate, sessionID: page.id, for: credential)
            cursor = candidate
        }
        .task(id: active ? visibleEnds : []) {
            guard active, !visibleEnds.isEmpty else { return }
            do { try await Task.sleep(for: .milliseconds(450)) } catch { return }
            if available, active { seen.formUnion(visibleEnds) }
        }
    }

    private var reader: some View {
        GeometryReader { viewport in
            ScrollViewReader { scroll in
                ScrollView {
                    VStack(alignment: .leading, spacing: 10) {
                        if earlier != nil {
                            Button("Earlier messages") { Task { await loadEarlier() } }.disabled(loading)
                        }
                        ForEach(messages, id: \.id) { message in
                            VStack(alignment: .leading, spacing: 5) {
                                if message.sequence == unreadStart {
                                    Text("New messages").font(.caption).foregroundStyle(.secondary)
                                }
                                WatchMessageBody(message: message, handoff: handoff?.messageID == message.id,
                                                 sent: sentToPhone == message.id) {
                                    guard let page else { return }
                                    let item = WatchMessageHandoff(taskID: conversation.taskID, sessionID: page.id,
                                                                   messageID: message.id, sequence: message.sequence)
                                    handoff = item
                                    sentToPhone = nil
                                    Task { if await session.openOnPhone(item) { sentToPhone = item.messageID } }
                                } finished: {
                                    Color.clear.frame(height: 1).accessibilityHidden(true)
                                        .onGeometryChange(for: Bool.self) { geometry in
                                            let y = geometry.frame(in: .named("watch.messages")).midY
                                            return y >= 0 && y <= viewport.size.height
                                        } action: { visible in
                                            if visible && !message.bodyUnavailable { visibleEnds.insert(message.sequence) }
                                            else { visibleEnds.remove(message.sequence) }
                                        }
                                }
                            }
                            .id(message.sequence)
                        }
                        if page != nil && messages.isEmpty && !more { Text("No messages yet").foregroundStyle(.secondary) }
                        if loading { ProgressView() }
                        else if failed || more || page != nil {
                            Button(failed ? "Retry" : more ? "More messages" : "Refresh") {
                                Task { if page == nil { await open() } else { await loadMore() } }
                            }
                        }
                    }
                    .padding(.horizontal, 4)
                }
                .coordinateSpace(name: "watch.messages")
                .onChange(of: opening) { _, sequence in
                    if let sequence {
                        scroll.scrollTo(sequence, anchor: .top)
                        opening = nil
                    }
                }
            }
        }
    }

    private var available: Bool { session.conversationCredential == credential }
    private var active: Bool { phase == .active && !dimmed }

    private var readCandidate: Int? {
        guard available, !earlierUnread, let cursor else { return nil }
        var candidate = cursor
        // A shared cursor consumes everything before it. Stop at the first unseen item,
        // including a long message still collapsed to its preview.
        for message in messages where message.sequence > cursor {
            guard seen.contains(message.sequence) else { break }
            candidate = message.sequence
        }
        return candidate > cursor ? candidate : nil
    }

    private var client: InstantClient {
        InstantClient(baseURL: credential.api, bearerToken: credential.token)
    }

    private func open() async {
        guard available, !loading else { return }
        loading = true
        defer { loading = false }
        do {
            // Fetch the latest window first so the read state is at least as new as
            // that window. A newly unread conversation must start at its cursor.
            let latest = try await conversation.page(client)
            let reads = try await client.readState()
            let sessionID = conversation.sessionID ?? reads.mainChat.conversationId
            if let alert, alert.sessionID != sessionID || alert.sessionID != latest.id { throw InstantClientError.invalidIdentifier }
            let pending = session.conversationReadPosition(sessionID, for: credential)
            let listed = reads.sessions.first { $0.sessionId == sessionID && $0.unread }
            let unread = listed.flatMap { ReadStateRules.sessionAfterPending($0, pending: pending) }
            let known = listed?.lastReadSeq ?? (conversation == .main ? reads.mainChat.lastReadSequence : nil)
            let lastRead = [known, pending].compactMap { $0 }.max()
            var next = if let unread {
                try await conversation.page(client, after: unread.lastReadSeq)
            } else { latest }
            let opensAtUnread = unread != nil && !next.messages.isEmpty
            if !opensAtUnread { next = latest }
            var target = alert?.sequence
            var jumped = false
            if let sequence = target, !next.messages.contains(where: { $0.sequence == sequence && $0.watchFinished }) {
                let match = try await conversation.page(client, after: sequence - 1)
                if match.messages.contains(where: { $0.sequence == sequence && $0.watchFinished }) {
                    next = match
                    jumped = true
                } else { target = nil }
            }
            try Task.checkCancellation()
            guard available else { return }
            if let alert, alert.sessionID != next.id { throw InstantClientError.invalidIdentifier }
            page = next
            messages = next.messages.filter(\.watchFinished)
            // A task without a cursor in the response starts just before this window.
            cursor = lastRead ?? (messages.first.map { $0.sequence - 1 } ?? next.after)
            earlierUnread = jumped && unread.map { $0.lastReadSeq < next.before - 1 } == true
            earlier = (jumped || (opensAtUnread ? (unread?.lastReadSeq ?? 0) > 0 : next.hasMore)) ? next.before : nil
            more = (jumped || opensAtUnread) && next.hasMore
            if let unread {
                unreadStart = messages.first {
                    $0.sequence > unread.lastReadSeq && $0.taskResult?.countsAsUnread != false &&
                        ($0.role == "assistant" || $0.author?.isSelf == false)
                }?.sequence
            }
            opening = target ?? unreadStart ?? messages.last { $0.role == "user" }?.sequence ?? messages.first?.sequence
            failed = false
        } catch { handle(error) }
    }

    private func loadEarlier() async {
        guard available, !loading, let earlier, let page else { return }
        loading = true
        defer { loading = false }
        do {
            let next = try await conversation.page(client, before: earlier)
            try Task.checkCancellation()
            guard available, next.id == page.id else { return }
            opening = messages.first?.sequence
            messages = next.messages.filter { $0.watchFinished && $0.sequence < earlier } + messages
            self.earlier = next.hasMore && next.before < earlier ? next.before : nil
            if self.earlier == nil || next.before <= (cursor ?? 0) + 1 { earlierUnread = false }
            failed = false
        } catch { handle(error) }
    }

    private func loadMore() async {
        guard available, !loading, let page else { return }
        loading = true
        defer { loading = false }
        do {
            // Include unfinished tail rows again: a reply can finish at the same sequence.
            let after = more ? page.after : max(messages.last?.sequence ?? 0, (page.messages.first?.sequence ?? 1) - 1)
            let next = try await conversation.page(client, after: after)
            try Task.checkCancellation()
            guard available, next.id == page.id else { return }
            let end = messages.last?.sequence ?? 0
            messages += next.messages.filter { $0.watchFinished && $0.sequence > end }
            self.page = next
            more = next.hasMore
            failed = false
        } catch { handle(error) }
    }

    private func handle(_ error: any Error) {
        guard available, !Task.isCancelled else { return }
        session.conversationError(error, for: credential)
        failed = true
    }
}

struct WatchQuestionReply: View {
    @Environment(WatchSessionModel.self) private var session
    @Environment(\.scenePhase) private var phase
    let questionID: String
    let credential: WatchCredential
    @State private var reply: String?
    @State private var waiting = true

    var body: some View {
        Group {
            if let reply {
                Text(verbatim: reply.count > 600 ? String(reply.prefix(600)) + "…" : reply)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(7)
                    .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 12))
                    .accessibilityIdentifier("watch.question.reply")
            } else if waiting {
                ProgressView("Waiting for the reply…").font(.footnote)
            }
        }
        .task(id: phase == .active) {
            if phase == .active, reply == nil { await load() }
        }
    }

    private func load() async {
        let client = InstantClient(baseURL: credential.api, bearerToken: credential.token)
        let deadline = Date().addingTimeInterval(120)
        waiting = true
        while Date() < deadline {
            do {
                let messages = try await WatchConversation.main.page(client, limit: 8).messages
                guard session.conversationCredential == credential else { return }
                if let question = messages.first(where: { $0.clientMessageId == questionID }),
                   let answer = messages.first(where: { $0.sequence > question.sequence && $0.role == "assistant" && $0.watchFinished }) {
                    reply = WatchMessageText(answer).body
                    WKInterfaceDevice.current().play(.notification)
                    return
                }
            } catch {
                if Task.isCancelled { return }
                session.conversationError(error, for: credential)
            }
            do { try await Task.sleep(for: .seconds(3)) } catch { return }
        }
        waiting = false
    }
}

private struct WatchMessageBody<Finished: View>: View {
    let message: ConversationMessage
    let handoff: Bool
    let sent: Bool
    let openOnPhone: () -> Void
    @ViewBuilder let finished: () -> Finished
    @State private var expanded = false

    var body: some View {
        let content = WatchMessageText(message)
        let text = content.body
        let long = text.count > 360
        let shown = long && !expanded ? String(text.prefix(300)) + "…" : text
        VStack(alignment: .leading, spacing: 5) {
            HStack {
                Group {
                    if let author = message.author, !author.isSelf { Text(verbatim: author.name) }
                    else if message.role == "user" { Text("You") }
                    else { Text(verbatim: ProductName.current) }
                }.font(.caption.weight(.semibold))
                Spacer(minLength: 4)
                if let date = message.createdAt.flatMap(ReadStateRules.date) {
                    Text(date, style: .time).font(.caption2).foregroundStyle(.secondary)
                }
            }
            Text(verbatim: shown).font(.body).fixedSize(horizontal: false, vertical: true)
            if long && !expanded { Button("Read more") { expanded = true }.buttonStyle(.borderless) }
            if long || content.hasPhoneContent || message.bodyUnavailable {
                Button("Continue on iPhone", action: openOnPhone).buttonStyle(.borderless)
                if sent {
                    Text("Check your iPhone.")
                        .font(.caption2).foregroundStyle(.secondary)
                } else if handoff {
                    Text("Open Impo from the App Switcher on your iPhone.")
                        .font(.caption2).foregroundStyle(.secondary)
                }
            }
            if (!long || expanded) && (!content.hasPhoneContent || content.hasText) { finished() }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(7)
        .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 12))
    }
}
