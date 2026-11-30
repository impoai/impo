import SwiftUI
import InstantClient
import UIKit

enum TodayPresentation {
    static func publishedAt(_ brief: TodayBrief) -> Date? {
        brief.completedAt.flatMap(ServerDate.parse) ?? ServerDate.parse(brief.createdAt)
    }
    static func timestamp(_ value: String, timeZone: String, includeTime: Bool = false) -> String {
        guard let date = ServerDate.parse(value) else { return value }
        let formatter = CachedFormatter.date(includeTime ? "medium-short" : "medium", zone: TimeZone(identifier: timeZone)) {
            $0.dateStyle = .medium; $0.timeStyle = includeTime ? .short : .none
        }
        return formatter.string(from: date)
    }
    static func date(_ value: String) -> Date? {
        dayFormatter(TimeZone(secondsFromGMT: 0)).date(from: value)
    }
    static func dateLabel(_ brief: TodayBrief) -> String {
        let formatter = dayFormatter(TimeZone(identifier: brief.timeZone))
        if brief.localDate == formatter.string(from: Date()) { return "Today" }
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = formatter.timeZone
        if let yesterday = calendar.date(byAdding: .day, value: -1, to: Date()), brief.localDate == formatter.string(from: yesterday) { return "Yesterday" }
        return brief.localDate
    }
    private static func dayFormatter(_ zone: TimeZone?) -> DateFormatter {
        CachedFormatter.date("yyyy-MM-dd", zone: zone, locale: Locale(identifier: "en_US_POSIX")) { $0.dateFormat = "yyyy-MM-dd" }
    }
    /// The label's icon names who posted it (contracts/brief.md, Origin).
    static func symbol(_ brief: TodayBrief) -> String {
        switch brief.origin { case "rewind": "history"; case "trigger": "clock-3"; case "profile": "circle-user"; case "connection": "plug"; default: "sparkles" }
    }
    static func postTime(_ brief: TodayBrief, now: Date = Date()) -> String {
        guard let date = publishedAt(brief) else { return dateLabel(brief) }
        let zone = TimeZone(identifier: brief.timeZone) ?? .current
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = zone
        if calendar.isDate(date, inSameDayAs: now) {
            return CachedFormatter.date("time-short", zone: zone) { $0.dateStyle = .none; $0.timeStyle = .short }.string(from: date)
        }
        if let yesterday = calendar.date(byAdding: .day, value: -1, to: now), calendar.isDate(date, inSameDayAs: yesterday) { return "Yesterday" }
        let format = calendar.isDate(date, equalTo: now, toGranularity: .year) ? "MMM d" : "MMM d, yyyy"
        return CachedFormatter.date(format, zone: zone, locale: Locale(identifier: "en_US_POSIX")) { $0.dateFormat = format }.string(from: date)
    }
    static func postSource(_ brief: TodayBrief) -> String? {
        guard let origin = brief.origin, origin != "impo" else { return nil }
        let label = SettingsText.originLabel(origin: origin, label: brief.label).trimmingCharacters(in: .whitespacesAndNewlines)
        return label.isEmpty ? nil : label
    }
    static func hidesFeedback(_ brief: TodayBrief, _ card: TodayCard) -> Bool {
        card.action?.kind == "open_rewind" || brief.kind.hasPrefix("post-") || brief.kind.hasPrefix("moments-")
    }
}

struct TodayView: View {
    @Environment(\.primaryPageActive) private var pageActive
    @Environment(TodayModel.self) private var today
    @Environment(AppModel.self) private var app
    @Environment(ConversationsModel.self) private var tasks
    @Environment(ListeningModel.self) private var listening
    @Environment(\.scenePhase) private var scenePhase
    @State private var showSettings = false
    @State private var destination: BriefDestination?
    @State private var actionBusy = false
    @State private var capture: TodayCaptureRoute?
    @State private var source: TodaySourceRoute?
    @State private var deleting: TodayBrief?
    /// Which briefs have been laid out and which start above the capture line. Read only when the person
    /// captures, so neither a scroll frame nor a crossing renders the feed (docs/ios-rendering.md O8).
    @State private var captureLine = TodayCaptureLine()
    @State private var screenshotOffer = false
    @State private var actionError: String?
    /// This visit's Today read position (contracts/read-state.md).
    @State private var visit = TodayUnreadVisit()

    private var visibleDate: String? { captureLine.date(in: today.briefs) }
    var body: some View {
        VStack(spacing: 0) {
        topBar
        ScrollViewReader { proxy in
        ScrollView {
            // A plain VStack: a page holds about 10 posts. In a LazyVStack the estimated row heights moved on every
            // pass, so each post's capture-line check flipped, its action ran a new transaction, and the main
            // thread looped at 100 % on the first scroll (iOS 274; docs/ios-rendering.md O8).
            VStack(alignment: .leading, spacing: AppSpace.s6) {
                if let error = today.error {
                    Text(error).font(AppFont.body).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("today.error")
                }
                if today.briefs.isEmpty {
                    emptyState
                } else {
                    ForEach(today.briefs) { brief in
                        VStack(alignment: .leading, spacing: AppSpace.s4) {
                            TodayPostHeader(brief: brief, author: app.assistantName, avatar: app.avatarIndex, isNew: visit.isNew(brief)) {
                                Menu {
                                    Button { capture = TodayCaptureRoute(date: brief.localDate) } label: { ImpoLabel("Capture this day", icon: "printer") }.disabled(brief.content == nil)
                                    Button { share(brief) } label: { ImpoLabel("Share", icon: "share") }.disabled(brief.content == nil)
                                    Button(role: .destructive) { deleting = brief } label: { ImpoLabel("Delete post", icon: "trash-2") }
                                } label: { ImpoIcon("ellipsis").frame(width: 44, height: 44) }
                                .buttonStyle(ToolbarButtonStyle())
                                .accessibilityLabel("Post options")
                            }
                            TodayBriefBody(brief: brief, exporting: false, actionBusy: actionBusy,
                                onAction: { card in open(brief, card) },
                                onCompletion: { card, completed in
                                    guard !actionBusy else { return }
                                    actionBusy = true
                                    Task {
                                        defer { actionBusy = false }
                                        do { try await today.complete(brief: brief, item: card, completed: completed) }
                                        catch is CancellationError { }
                                        catch { actionError = error.localizedDescription }
                                    }
                                },
                                onFeedback: { card, action in
                                    Task { do { try await today.feedback(brief: brief, card: card, action: action) } catch { today.error = error.localizedDescription } }
                                }, onSource: { selected in source = TodaySourceRoute(brief: brief, source: selected) },
                                onDiscuss: { card in open(brief, card, discuss: true) },
                                onStar: { card in
                                    Task { do { try await today.star(brief: brief, card: card) } catch { today.error = error.localizedDescription } }
                                })
                        }
                        .padding(.bottom, AppSpace.s6)
                        .overlay(alignment: .bottom) {
                            Rectangle().fill(InstantStyle.border).frame(height: 1).accessibilityHidden(true)
                        }
                        .onGeometryChange(for: Bool.self) { $0.frame(in: .named("todayFeed")).minY <= 80 } action: { isAbove in
                            captureLine.mark(brief.id, above: isAbove)
                        }
                        .accessibilityElement(children: .contain)
                        .accessibilityIdentifier("today.brief.\(brief.id)")
                        .id(brief.id)
                    }
                    if today.hasMore {
                        Button { Task { await today.refresh(more: true) } } label: {
                            HStack(spacing: AppSpace.s2) { if today.isLoading { ProgressView() }; Text("Earlier posts") }
                        }.buttonStyle(TextButtonStyle()).disabled(today.isLoading).accessibilityIdentifier("today.load-more")
                    }
                }
            }.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s3).padding(.bottom, AppSpace.s8)
        }
        .coordinateSpace(name: "todayFeed").scrollIndicators(.hidden).foregroundStyle(InstantStyle.ink)
        .overlay(alignment: .top) { ScrollTopFade() }
        .primaryPageTask(id: app.notificationBriefID) {
            guard let id = app.notificationBriefID else { return }
            await today.loadNotificationBrief(id)
            guard !Task.isCancelled, app.notificationBriefID == id else { return }
            proxy.scrollTo(id, anchor: .top); app.notificationBriefID = nil
        }
        .refreshable { await today.refresh(); await app.readState.refresh() }
        .primaryPageTask {
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--today-preview") {
                today.briefs = TodayPreview.briefs
                if ProcessInfo.processInfo.arguments.contains("--today-screenshot-notification") {
                    try? await Task.sleep(for: .seconds(2))
                    NotificationCenter.default.post(name: UIApplication.userDidTakeScreenshotNotification, object: nil)
                }
                return
            }
            #endif
            if !today.loaded { await today.refresh() }
        }
        // New posts, check marks and withdrawals arrive as `today` notices (contracts/sync.md).
        .syncs([SyncResource.today]) { await today.refresh(preserveHistory: true) }
        .overlay(alignment: .bottom) {
            if screenshotOffer, visibleDate != nil {
                // The date is read on tap: the person may have scrolled since the offer appeared.
                Button { screenshotOffer = false; if let date = visibleDate { capture = TodayCaptureRoute(date: date) } } label: {
                    ImpoLabel("Capture full page?", icon: "square.on.square")
                        .font(AppFont.body.weight(.semibold)).padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4)
                        .background(InstantStyle.forest, in: Capsule()).foregroundStyle(InstantStyle.onForest)
                        .shadow(color: InstantStyle.floatShadow, radius: 7, y: 4)
                }.padding(.bottom, AppSpace.s4).accessibilityIdentifier("today.capture-offer")
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.userDidTakeScreenshotNotification)) { _ in
            guard pageActive, !showSettings, capture == nil, source == nil, visibleDate != nil else { return }
            screenshotOffer = true
        }
        .primaryPageTask(id: screenshotOffer) {
            guard screenshotOffer else { return }
            try? await Task.sleep(for: .seconds(9))
            if !Task.isCancelled { screenshotOffer = false }
        }
        .sheet(isPresented: $showSettings, onDismiss: { Task { await today.refresh() } }) { NotificationsTodayView().swipeToDismiss().primaryPagePresentation() }
        .sheet(item: $destination) { value in
            Group {
                switch value.kind {
                case "connect": ConnectorDetailSheet(toolkit: value.target)
                case "open_rewind": EchoNoteReader(model: listening.notes, id: value.target)
                default: TriggerEditor(initial: nil)
                }
            }.primaryPagePresentation()
        }
        .onChange(of: pageActive, initial: true) { _, active in
            if active { visit.begin(app.readState.state?.today) }
            else { screenshotOffer = false }
        }
        .onChange(of: scenePhase) { _, phase in if phase == .active && pageActive { visit.begin(nil) } }
        .onChange(of: app.readState.reads) { _, _ in if pageActive { visit.take(app.readState.state?.today) } }
        // The newest post has been on screen for about a second: everything up to it is read.
        .primaryPageTask(id: "\(scenePhase == .active)|\(readTarget?.id ?? "")") {
            guard scenePhase == .active, let target = readTarget else { return }
            do { try await Task.sleep(for: .seconds(1)) } catch { return }
            app.readState.readToday(target)
        }
        .onChange(of: app.listeningScope) { _, _ in capture = nil; source = nil; destination = nil; showSettings = false; captureLine = TodayCaptureLine() }
        .sheet(item: $source) { TodaySourceView(route: $0).swipeToDismiss().primaryPagePresentation() }
        .fullScreenCover(item: $capture) { TodayCaptureView(initialDate: $0.date).swipeToDismiss().primaryPagePresentation(fullScreen: true) }
        .confirmationDialog("Delete this post?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), titleVisibility: .visible) {
            if let brief = deleting {
                Button("Delete post", role: .destructive) { Task { do { try await today.delete(brief) } catch { actionError = error.localizedDescription }; deleting = nil } }
            }
        } message: { Text("This removes the post from Moments. Your original conversations and transcripts stay saved.") }
        .alert("Couldn't complete that", isPresented: Binding(get: { actionError != nil }, set: { if !$0 { actionError = nil } })) { Button("OK") { actionError = nil } } message: { Text(actionError ?? "") }
    }
        }
        }
    /// Only after this visit kept its position, so the marks it shows are not cleared by its own read.
    private var readTarget: TodayBrief? {
        guard pageActive, visit.snapshot != nil, let known = app.readState.state?.today else { return nil }
        return ReadStateRules.todayReadTarget(today.briefs, known: known)
    }
    /// Makes (or reuses) the post's public link, then opens the system share sheet with it (contracts/shares.md).
    private func share(_ brief: TodayBrief) {
        guard let client = app.listeningClient() else { return }
        let scope = app.listeningScope
        Task {
            do {
                let share = try await client.sharePost(briefID: brief.id)
                guard app.listeningScope == scope else { return }
                guard ShareLinkSheet.present(share) else { throw InstantClientError.invalidResponse }
            } catch {
                guard app.listeningScope == scope else { return }
                actionError = "Couldn't share this post"
            }
        }
    }

    private func open(_ brief: TodayBrief, _ card: TodayCard, discuss: Bool = false) {
        guard !actionBusy else { return }
        actionBusy = true
        Task {
            defer { actionBusy = false }
            do {
                let action = discuss ? try await today.discuss(brief: brief, card: card) : try await today.action(brief: brief, card: card)
                switch action.kind {
                case "chat_draft": app.selectedTab = 0; app.pendingBriefDraft = action.prompt
                case "task_draft":
                    guard let source = action.feedSource, let prompt = action.prompt else {
                        today.error = "Update Impo to open this suggestion."; return
                    }
                    app.selectedTab = 0
                    tasks.route = .new(prefill: prompt, feedSource: source)
                case "connect": destination = BriefDestination(kind: "connect", target: action.target)
                case "open_resource":
                    app.selectedTab = 0
                    tasks.pendingDraft = action.prompt.map { .init(taskId: action.target, text: $0) }
                    tasks.route = .detail(action.target)
                case "open_rewind": destination = BriefDestination(kind: action.kind, target: action.target)
                case "open_feature":
                    if action.target == "echo-speakers" { app.selectedTab = 3 }
                    else if action.target == "scheduled-tasks" { destination = BriefDestination(kind: action.target, target: action.target) }
                default: today.error = "Update Impo to open this suggestion."
                }
            } catch is CancellationError { }
            catch { today.error = error.localizedDescription }
        }
    }
    private var topBar: some View {
        TopBar(title: FeatureNames.moments, space: app.activeFamilyName, wrapsTitle: true) {
            NotificationPermissionButton()
            CircleButton(symbol: "square.on.square", label: "Capture full page") {
                if let date = visibleDate { capture = TodayCaptureRoute(date: date) }
            }.accessibilityIdentifier("today.capture").disabled(visibleDate == nil)
            CircleButton(symbol: "sliders-horizontal", label: "\(FeatureNames.moments) preferences") { showSettings = true }
                .accessibilityIdentifier("today.settings")
        }
    }
    private var emptyState: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            ImpoIcon("sun.horizon", size: 36).foregroundStyle(InstantStyle.icon).padding(.bottom, AppSpace.s2)
            Text(today.isLoading ? "Gathering Moments…" : "Start your day with a clear next step.").font(AppFont.h1)
                .fixedSize(horizontal: false, vertical: true)
            Text(today.isLive ? "Impo checks your calendar, mail, task apps, Rewinds and chats about every four hours during the day, and adds something here only when it is worth your attention." : "Sign in for useful next steps shaped by your conversations and Rewind.")
                .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            if let settings = today.settings, !settings.enabled {
                Text("Suggestions in Moments are off. Turn them on in Moments preferences.")
                    .font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.forest)
            }
        }.padding(.horizontal, AppSpace.s2).padding(.top, 60).padding(.bottom, 35).frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier("today.empty")
    }
}

/// Where the Today feed sits against the capture line: which posts have been laid out and which start above it.
/// A plain reference, not observed state: marking a crossing never renders the feed; only a capture reads it.
@MainActor final class TodayCaptureLine {
    private var measured: Set<String> = []
    private var above: Set<String> = []
    func mark(_ id: String, above isAbove: Bool) {
        measured.insert(id)
        if isAbove { above.insert(id) } else { above.remove(id) }
    }
    /// The post at the capture line: the last laid-out one starting above it, else the first below it,
    /// else the first with content. Briefs are in feed order.
    func date(in briefs: [TodayBrief]) -> String? {
        let candidates = briefs.filter { $0.content != nil && measured.contains($0.id) }
        let preceding = candidates.last { above.contains($0.id) }
        let following = candidates.first { !above.contains($0.id) }
        return (preceding ?? following ?? briefs.first { $0.content != nil })?.localDate
    }
}

struct TodayBriefBody: View {
    let brief: TodayBrief
    var exporting = false
    var actionBusy = false
    var pictures: [String: UIImage] = [:]
    var onAction: ((TodayCard) -> Void)?
    var onCompletion: ((TodayCard, Bool) -> Void)?
    var onFeedback: ((TodayCard, String) -> Void)?
    var onSource: ((TodaySource) -> Void)?
    var onDiscuss: ((TodayCard) -> Void)?
    var onStar: ((TodayCard) -> Void)?
    private func cardFooter(_ card: TodayCard, id: String) -> some View {
        let starred = card.starred == true
        let completed = card.completed == true
        return HStack(alignment: .top, spacing: 0) {
            WrappingFlow(spacing: 0) {
                if card.intent != nil {
                    Button { onCompletion?(card, !completed) } label: {
                        ImpoLabel(completed ? "Done" : "Mark done", icon: completed ? "circle-check" : "circle").font(AppFont.meta)
                            .foregroundStyle(completed ? InstantStyle.success : InstantStyle.icon)
                            .padding(.horizontal, AppSpace.s2).frame(minHeight: 44).contentShape(Rectangle())
                    }.buttonStyle(ToolbarButtonStyle()).disabled(actionBusy)
                        .accessibilityLabel("Done")
                        .accessibilityValue(completed ? "Completed" : "Not completed")
                        .accessibilityHint(completed ? "Mark as not completed" : "Mark as completed")
                        .accessibilityIdentifier("today.complete.\(id)")
                }
                Button { onDiscuss?(card) } label: {
                    ImpoLabel("Discuss", icon: "message-circle").font(AppFont.meta)
                        .padding(.horizontal, AppSpace.s2).frame(minHeight: 44).contentShape(Rectangle())
                }.buttonStyle(ToolbarButtonStyle()).disabled(actionBusy)
                    .accessibilityIdentifier("today.discuss.\(id)")
                Button { onStar?(card) } label: {
                    ImpoIcon(starred ? "star.fill" : "star", size: 17)
                        .foregroundStyle(starred ? InstantStyle.accent : InstantStyle.icon)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }.buttonStyle(ToolbarButtonStyle())
                    .accessibilityLabel(starred ? "Starred" : "Star").accessibilityAddTraits(starred ? .isSelected : [])
                    .accessibilityIdentifier("today.star.\(id)")
                if let action = card.action {
                    Button { onAction?(card) } label: {
                        ImpoLabel(action.label, icon: action.kind == "chat_draft" ? "text.bubble" : "arrow.up.right").font(AppFont.meta.weight(.medium))
                            .foregroundStyle(InstantStyle.forest)
                            .padding(.horizontal, AppSpace.s2).frame(minHeight: 44).contentShape(Rectangle())
                    }.buttonStyle(ToolbarButtonStyle()).disabled(actionBusy)
                        .accessibilityIdentifier("today.action.\(id)")
                }
            }
            // Product-event posts (Rewind, profile research) have no feedback; deleting the post hides it.
            if !TodayPresentation.hidesFeedback(brief, card) { Menu {
                Button("Hide for a week") { onFeedback?(card, "snooze") }
                Button("Hide this suggestion") { onFeedback?(card, "dismiss") }
            } label: { ImpoIcon("ellipsis").frame(width: 44, height: 44) }
                .buttonStyle(ToolbarButtonStyle())
                .accessibilityLabel("Suggestion options").accessibilityIdentifier("today.card-options.\(id)")
            }
        }.padding(.leading, -AppSpace.s2)
    }
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s6) {
            if let content = brief.content, brief.status == "completed" {
                // A post is its cards and nothing else: one card, one thing (contracts/brief.md).
                // A card keeps its identity when a card above it is hidden; a card without an id falls back to its place.
                ForEach(Array(content.cards.enumerated()).map { (key: $0.element.id ?? "#\($0.offset)", card: $0.element) }, id: \.key) { item in
                    let card = item.card
                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                        if !card.eyebrow.isEmpty {
                            Text(card.eyebrow).font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.muted)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        if !card.media.isEmpty {
                            if exporting { TodayCapturedPictures(media: card.media, pictures: pictures) }
                            else { TodayCardPictures(media: card.media) }
                        }
                        if exporting {
                            Text(card.intent != nil ? "\(card.completed == true ? "☑" : "☐") \(card.title)" : card.title)
                                .font(AppFont.body.weight(.semibold))
                                .fixedSize(horizontal: false, vertical: true)
                                .accessibilityAddTraits(.isHeader)
                            if !card.body.isEmpty {
                                Text(card.body).font(AppFont.body).fixedSize(horizontal: false, vertical: true)
                            }
                            if !card.bullets.isEmpty {
                                VStack(alignment: .leading, spacing: AppSpace.s2) {
                                    ForEach(Array(card.bullets.enumerated()), id: \.offset) { _, bullet in
                                        HStack(alignment: .top, spacing: AppSpace.s2) { Text("•"); Text(bullet).fixedSize(horizontal: false, vertical: true) }
                                    }
                                }.font(AppFont.ui).frame(maxWidth: .infinity, alignment: .leading)
                            }
                        } else {
                            SelectablePostText(kind: .title, paragraphs: [card.title], struck: card.completed == true)
                                .accessibilityIdentifier("today.title.\(item.key)")
                            if !card.body.isEmpty {
                                SelectablePostText(kind: .body, paragraphs: [card.body]).accessibilityIdentifier("today.body.\(item.key)")
                            }
                            if !card.bullets.isEmpty {
                                SelectablePostText(kind: .bullets, paragraphs: card.bullets).accessibilityIdentifier("today.bullets.\(item.key)")
                            }
                        }
                        ForEach(brief.sources.filter { card.sourceIds.contains($0.id) }) { source in
                            if exporting {
                                Text("↗ \(source.title) · \(TodayPresentation.timestamp(source.occurredAt, timeZone: brief.timeZone))").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            } else {
                                Button { onSource?(source) } label: { ImpoLabel(source.title, icon: "text.quote").font(AppFont.meta).frame(minHeight: 32) }
                                    .foregroundStyle(InstantStyle.forest).accessibilityIdentifier("today.source.\(source.recordId)")
                            }
                        }
                        ForEach(Array(card.links.enumerated()), id: \.offset) { _, link in
                            if let url = URL(string: link.url), url.scheme == "https" {
                                if exporting { Text("\(link.title) · \(url.host ?? "")").font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                                else { Link(destination: url) { ImpoLabel(link.title, icon: "arrow.up.right").font(AppFont.meta).frame(minHeight: 32) }.foregroundStyle(InstantStyle.forest) }
                            }
                        }
                        if !exporting, let id = card.id { cardFooter(card, id: id) }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }
                if let cutoff = brief.inputCutoff {
                    Text("Based on information available \(TodayPresentation.timestamp(cutoff, timeZone: brief.timeZone, includeTime: true)) · \(brief.timeZone)")
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }
            } else {
                HStack(alignment: .top, spacing: AppSpace.s3) {
                    if ["pending", "generating"].contains(brief.status) { ProgressView().padding(.top, AppSpace.s1) }
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        Text(statusTitle).font(AppFont.body.weight(.semibold))
                        Text(statusDetail).font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
        }.foregroundStyle(InstantStyle.ink)
    }
    private var statusTitle: String { switch brief.status { case "withdrawn": "This post is no longer available"; case "failed": "This post couldn't be finished"; default: "Your post is taking shape" } }
    private var statusDetail: String { switch brief.status { case "withdrawn": "A source was removed or changed."; case "failed": "Your earlier posts are still here. Impo will post again as usual."; default: "You can close the app. It will appear here when it's ready." } }
}

struct SelectablePostText: UIViewRepresentable {
    enum Kind { case title, body, bullets }
    let kind: Kind
    let paragraphs: [String]
    var struck = false

    @MainActor final class Coordinator { var key: String? }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> UITextView { Self.textView(kind) }

    static func textView(_ kind: Kind) -> UITextView {
        let view = UITextView()
        view.isEditable = false
        view.isSelectable = true
        view.isScrollEnabled = false
        view.backgroundColor = .clear
        view.textContainerInset = .zero
        view.textContainer.lineFragmentPadding = 0
        view.dataDetectorTypes = [.link]
        view.tintColor = UIColor(InstantStyle.forest)
        view.linkTextAttributes = [.foregroundColor: UIColor(InstantStyle.forest), .underlineStyle: NSUnderlineStyle.single.rawValue]
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        view.accessibilityTraits = kind == .title ? [.staticText, .header] : .staticText
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        let size = context.environment.dynamicTypeSize
        let key = "\(size)|\(struck)|" + paragraphs.joined(separator: "\u{1F}")
        guard context.coordinator.key != key else { return }
        context.coordinator.key = key
        view.attributedText = Self.text(kind, paragraphs, struck: struck, traits: UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(size)))
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UITextView, context: Context) -> CGSize? {
        let width = proposal.width.flatMap { $0.isFinite ? max(0, $0) : nil }
        let fitted = uiView.sizeThatFits(CGSize(width: width ?? .greatestFiniteMagnitude, height: .greatestFiniteMagnitude))
        return CGSize(width: width ?? ceil(fitted.width), height: ceil(fitted.height))
    }

    static func text(_ kind: Kind, _ paragraphs: [String], struck: Bool, traits: UITraitCollection) -> NSAttributedString {
        let style = kind == .bullets ? AppFont.ui : AppFont.body
        let metrics = UIFontMetrics(forTextStyle: kind == .bullets ? .subheadline : .body)
        let font = UIFont.systemFont(ofSize: metrics.scaledValue(for: style.size, compatibleWith: traits), weight: kind == .title ? .semibold : .regular)
        let paragraph = NSMutableParagraphStyle()
        paragraph.lineSpacing = metrics.scaledValue(for: style.leading, compatibleWith: traits)
        var attributes: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: UIColor(InstantStyle.ink), .paragraphStyle: paragraph]
        if struck { attributes[.strikethroughStyle] = NSUnderlineStyle.single.rawValue }
        guard kind == .bullets else { return NSAttributedString(string: paragraphs.joined(separator: "\n"), attributes: attributes) }
        let indent = ceil(("•" as NSString).size(withAttributes: [.font: font]).width) + AppSpace.s2
        paragraph.tabStops = [NSTextTab(textAlignment: .natural, location: indent)]
        paragraph.defaultTabInterval = indent
        paragraph.headIndent = indent
        paragraph.paragraphSpacing = AppSpace.s2
        return NSAttributedString(string: paragraphs.map { "•\t" + $0 }.joined(separator: "\n"), attributes: attributes)
    }
}

private struct TodayPostHeader<Options: View>: View {
    let brief: TodayBrief
    let author: String
    let avatar: Int
    let isNew: Bool
    @ViewBuilder var options: Options
    var body: some View {
        HStack(alignment: .center, spacing: AppSpace.s3) {
            AssistantAvatar(index: avatar, size: 40)
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: AppSpace.s2) {
                    Text(author).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
                    if isNew { NewPostMark().accessibilityIdentifier("today.brief.new") }
                }
                TodayPostTime(brief: brief)
            }
            Spacer(minLength: 0)
            options
        }
    }
}

private struct TodayPostTime: View {
    let brief: TodayBrief
    @Environment(\.primaryPageActive) private var pageActive
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        Group {
            if pageActive, scenePhase == .active {
                TimelineView(.periodic(from: .now, by: 60)) { context in label(now: context.date) }
            } else {
                label(now: .now)
            }
        }
        .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
        .accessibilityIdentifier("today.post.time")
    }
    private func label(now: Date) -> some View {
        let time = TodayPresentation.postTime(brief, now: now)
        let source = TodayPresentation.postSource(brief)
        return Text(source.map { "\(time) · \($0)" } ?? time)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityLabel(source.map { "Posted \(time), from \($0)" } ?? "Posted \(time)")
    }
}

private struct TodayCardPictures: View {
    let media: [TodayMedia]
    @State private var selected: TodayMedia?
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            ForEach(media) { item in
                Button { selected = item } label: { CardPictureView(media: item) }
                    .buttonStyle(.plain)
                    .accessibilityLabel(item.alt.isEmpty ? "Picture" : item.alt)
                    .accessibilityHint("Opens the picture full screen")
                    .accessibilityAddTraits(.isImage)
                    .accessibilityIdentifier("today.media")
            }
        }
        .fullScreenCover(item: $selected) { item in
            DeliveredImageViewer(images: media.map(ViewedImage.card), selected: .card(item))
                .primaryPagePresentation(fullScreen: true)
        }
    }
}

private struct TodayCapturedPictures: View {
    let media: [TodayMedia]
    let pictures: [String: UIImage]
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            ForEach(media) { item in
                if let image = pictures[item.fileId] {
                    Image(uiImage: image).resizable().scaledToFit().frame(maxWidth: .infinity)
                        .clipShape(RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
                        .accessibilityLabel(item.alt.isEmpty ? "Picture" : item.alt)
                } else {
                    ImpoLabel(item.alt.isEmpty ? "Picture" : item.alt, icon: "image").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }
}

private struct BriefDestination: Identifiable {
    let id = UUID()
    let kind: String
    let target: String
}
struct TodayCaptureRoute: Identifiable { let id = UUID(); let date: String }
struct TodaySourceRoute: Identifiable { let id = UUID(); let brief: TodayBrief; let source: TodaySource }
private struct TodaySourceView: View {
    @Environment(TodayModel.self) private var today
    @Environment(\.dismiss) private var dismiss
    let route: TodaySourceRoute
    @State private var text: String?
    @State private var error: String?
    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s4) {
                    Text(route.source.title).font(AppFont.h1)
                    Text(TodayPresentation.timestamp(route.source.occurredAt, timeZone: route.brief.timeZone, includeTime: true)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    if let text { Text(text).textSelection(.enabled) }
                    else if let error { Text(error) } else { ProgressView() }
                }.padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading)
            }.background(InstantStyle.paper).toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }.task { do { text = try await today.source(for: route.brief, source: route.source).text } catch { self.error = "This source is unavailable. It may have been removed." } }
    }
}
