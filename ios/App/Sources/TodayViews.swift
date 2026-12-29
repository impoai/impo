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
    static func date(_ value: String, zone: TimeZone? = TimeZone(secondsFromGMT: 0)) -> Date? {
        dayFormatter(zone).date(from: value)
    }
    static func dayKey(_ date: Date) -> String { dayFormatter(.current).string(from: date) }
    static func dateLabel(_ brief: TodayBrief) -> String {
        let formatter = dayFormatter(TimeZone(identifier: brief.timeZone))
        if brief.localDate == formatter.string(from: Date()) { return String(localized: "Today") }
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = formatter.timeZone
        if let yesterday = calendar.date(byAdding: .day, value: -1, to: Date()), brief.localDate == formatter.string(from: yesterday) { return String(localized: "Yesterday") }
        return formattedDay(brief.localDate)
    }
    static func formattedDay(_ value: String) -> String {
        guard let date = date(value) else { return value }
        return CachedFormatter.date("moments-day", zone: TimeZone(secondsFromGMT: 0)) {
            $0.setLocalizedDateFormatFromTemplate("yMMMd")
        }.string(from: date)
    }
    private static func dayFormatter(_ zone: TimeZone?) -> DateFormatter {
        CachedFormatter.date("yyyy-MM-dd", zone: zone, locale: Locale(identifier: "en_US_POSIX")) { $0.dateFormat = "yyyy-MM-dd" }
    }
    /// The label's icon names who posted it (contracts/brief.md, Origin).
    static func symbol(_ brief: TodayBrief) -> String {
        switch brief.origin { case "rewind": "history"; case "trigger": "clock-3"; case "profile": "circle-user"; case "connection": "plug"; case "game": "dice-5"; default: "sparkles" }
    }
    static func postTime(_ brief: TodayBrief, now: Date = Date()) -> String {
        guard let date = publishedAt(brief) else { return dateLabel(brief) }
        let zone = TimeZone(identifier: brief.timeZone) ?? .current
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = zone
        if calendar.isDate(date, inSameDayAs: now) {
            return CachedFormatter.date("time-short", zone: zone) { $0.dateStyle = .none; $0.timeStyle = .short }.string(from: date)
        }
        if let yesterday = calendar.date(byAdding: .day, value: -1, to: now), calendar.isDate(date, inSameDayAs: yesterday) { return String(localized: "Yesterday") }
        let format = calendar.isDate(date, equalTo: now, toGranularity: .year) ? "MMMd" : "yMMMd"
        return CachedFormatter.date(format, zone: zone) { $0.setLocalizedDateFormatFromTemplate(format) }.string(from: date)
    }
    static func postSource(_ brief: TodayBrief) -> String? {
        guard let origin = brief.origin, origin != "impo" else { return nil }
        let label = SettingsText.originLabel(origin: origin, label: brief.label).trimmingCharacters(in: .whitespacesAndNewlines)
        return label.isEmpty ? nil : label
    }
    static func isGame(_ card: TodayCard) -> Bool { card.action?.kind == "open_game" }
    static var playsGames: Bool {
        #if os(iOS) && !targetEnvironment(macCatalyst)
        true
        #else
        false
        #endif
    }
    static func hidesFeedback(_ brief: TodayBrief, _ card: TodayCard) -> Bool {
        card.action?.kind == "open_rewind" || brief.kind.hasPrefix("post-") || brief.kind.hasPrefix("moments-")
    }
}

struct TodayView: View {
    var openConnections: () -> Void = {}
    @Environment(\.primaryPageActive) private var pageActive
    @Environment(TodayModel.self) private var today
    @Environment(AppModel.self) private var app
    @Environment(ConversationsModel.self) private var tasks
    @Environment(ListeningModel.self) private var listening
    @Environment(\.scenePhase) private var scenePhase
    @State private var showSettings = false
    @State private var showDateFilter = false
    @State private var filterChoice = Date()
    @State private var destination: BriefDestination?
    @State private var actionBusy = false
    @State private var capture: TodayCaptureRoute?
    @State private var shareExport: TodayCaptureRoute?
    @State private var source: TodaySourceRoute?
    @State private var deleting: TodayBrief?
    @State private var game: MomentGameLaunch?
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
        ScrollViewReader { proxy in
        ScrollView {
            // A plain VStack: a page holds about 10 posts. In a LazyVStack the estimated row heights moved on every
            // pass, so each post's capture-line check flipped, its action ran a new transaction, and the main
            // thread looped at 100 % on the first scroll (iOS 274; docs/ios-rendering.md O8).
            VStack(alignment: .leading, spacing: AppSpace.s6) {
                if !app.groupWorkAccess.allowsWork { GroupWorkNotice(access: app.groupWorkAccess) }
                if let error = today.error {
                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                        Text(error).font(AppFont.body).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("today.error")
                        Button("Try again") { Task { await today.refresh() } }
                            .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("today.error.retry")
                    }
                    .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading)
                    .paperSurface(cornerRadius: AppRadii.lg)
                }
                if let day = today.filterDate {
                    HStack {
                        Button(action: openDateFilter) {
                            ImpoLabel(TodayPresentation.formattedDay(day), icon: "calendar").font(AppFont.rowTitle)
                        }.buttonStyle(TextButtonStyle()).accessibilityLabel("Filter Moments by date")
                            .accessibilityValue(TodayPresentation.formattedDay(day))
                        Spacer()
                        Button("All dates") { filter(nil) }.buttonStyle(TextButtonStyle())
                    }.accessibilityIdentifier("today.active-filter")
                }
                if today.briefs.isEmpty {
                    if today.filterDate == nil { emptyState }
                    else if today.isLoading { ProgressView("Gathering Moments…") }
                    else if today.loaded, today.error == nil {
                        Text("There aren't any posts in Moments for this day yet.")
                            .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    }
                } else {
                    ForEach(today.briefs) { brief in
                        VStack(alignment: .leading, spacing: AppSpace.s4) {
                            TodayPostHeader(brief: brief, author: app.assistantName) {
                                momentMenu(label: brief.id == today.briefs.first?.id ? String(localized: "\(FeatureNames.moments) options") : String(localized: "Post options")) {
                                    if brief.id == today.briefs.first?.id { pageActions; Divider() }
                                    Button { capture = TodayCaptureRoute(date: brief.localDate, post: brief) } label: { ImpoLabel(String(localized: "Capture this post"), icon: "printer") }.disabled(brief.content == nil)
                                    Button { share(brief) } label: { ImpoLabel(String(localized: "Share"), icon: "share") }.disabled(brief.content == nil)
                                    Button { shareExport = TodayCaptureRoute(date: brief.localDate, post: brief, format: .pdf) } label: {
                                        ImpoLabel(String(localized: "Share as PDF"), icon: "file-text")
                                    }.disabled(brief.content == nil || shareExport != nil)
                                    Button { shareExport = TodayCaptureRoute(date: brief.localDate, post: brief, format: .image) } label: {
                                        ImpoLabel(String(localized: "Share as image"), icon: "image")
                                    }.disabled(brief.content == nil || shareExport != nil)
                                    Button(role: .destructive) { deleting = brief } label: { ImpoLabel(String(localized: "Delete post"), icon: "trash-2") }
                                }
                            }
                            if shareExport?.post?.id == brief.id { ProgressView("Preparing to share…") }
                            TodayBriefBody(brief: brief, exporting: false, actionBusy: actionBusy, workAccess: app.groupWorkAccess,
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
            }.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s5).padding(.bottom, AppSpace.s8)
                .id("today.feed-top")
        }
        .coordinateSpace(name: "todayFeed").scrollIndicators(.hidden).foregroundStyle(InstantStyle.ink)
        .overlay(alignment: .top) { ScrollTopFade() }
        .primaryPageTask(id: app.notificationBriefID) {
            guard let id = app.notificationBriefID else { return }
            if today.filterDate != nil { await today.filter(nil) }
            if !today.briefs.contains(where: { $0.id == id }) { await today.loadNotificationBrief(id) }
            guard !Task.isCancelled, app.notificationBriefID == id else { return }
            proxy.scrollTo(id, anchor: .top); app.notificationBriefID = nil
        }
        .refreshable { await today.refresh(); await app.readState.refresh() }
        .primaryPageTask {
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--today-preview") {
                await today.refresh()
                if ProcessInfo.processInfo.arguments.contains("--today-screenshot-notification") {
                    try? await Task.sleep(for: .seconds(2))
                    NotificationCenter.default.post(name: UIApplication.userDidTakeScreenshotNotification, object: nil)
                }
                return
            }
            #endif
            await today.refresh(preserveHistory: true)
        }
        // New posts, check marks and withdrawals arrive as `today` notices (contracts/sync.md).
        .syncs([SyncResource.today]) { await today.refresh(preserveHistory: true) }
        .overlay(alignment: .bottom) {
            if screenshotOffer, visibleDate != nil {
                // The date is read on tap: the person may have scrolled since the offer appeared.
                Button { screenshotOffer = false; if let date = visibleDate { capture = TodayCaptureRoute(date: date) } } label: {
                    ImpoLabel(String(localized: "Capture full page?"), icon: "square.on.square")
                        .font(AppFont.body.weight(.semibold)).padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4)
                        .background(InstantStyle.forest, in: Capsule()).foregroundStyle(InstantStyle.onForest)
                        .shadow(color: InstantStyle.floatShadow, radius: 7, y: 4)
                }.padding(.bottom, AppSpace.s4).accessibilityIdentifier("today.capture-offer")
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.userDidTakeScreenshotNotification)) { _ in
            guard pageActive, !showSettings, !showDateFilter, capture == nil, source == nil, visibleDate != nil else { return }
            screenshotOffer = true
        }
        .primaryPageTask(id: screenshotOffer) {
            guard screenshotOffer else { return }
            try? await Task.sleep(for: .seconds(9))
            if !Task.isCancelled { screenshotOffer = false }
        }
        .sheet(isPresented: $showSettings, onDismiss: { Task { await today.refresh() } }) { TodaySettingsView().swipeToDismiss().primaryPagePresentation() }
        .sheet(isPresented: $showDateFilter) {
            SettingsPage(title: String(localized: "Filter Moments by date")) {
                PanelScroll {
                    DatePicker("Filter Moments by date", selection: $filterChoice, in: ...Date(), displayedComponents: .date)
                        .datePickerStyle(.graphical)
                    Button("Apply") { filter(TodayPresentation.dayKey(filterChoice)) }.buttonStyle(PrimaryButtonStyle())
                    if today.filterDate != nil {
                        Button("All dates") { filter(nil) }.buttonStyle(TextButtonStyle())
                    }
                }
            }.swipeToDismiss().primaryPagePresentation()
        }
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
            else { screenshotOffer = false; shareExport = nil }
        }
        .onChange(of: scenePhase) { _, phase in if phase == .active && pageActive { visit.begin(nil) } }
        .onChange(of: app.readState.reads) { _, _ in if pageActive { visit.take(app.readState.state?.today) } }
        // The newest post has been on screen for about a second: everything up to it is read.
        .primaryPageTask(id: "\(scenePhase == .active)|\(readTarget?.id ?? "")") {
            guard scenePhase == .active, let target = readTarget else { return }
            do { try await Task.sleep(for: .seconds(1)) } catch { return }
            app.readState.readToday(target)
        }
        .onChange(of: app.listeningScope) { _, _ in capture = nil; shareExport = nil; source = nil; destination = nil; game = nil; showSettings = false; showDateFilter = false; captureLine = TodayCaptureLine() }
        .onChange(of: today.filterDate) { _, _ in
            captureLine = TodayCaptureLine()
            proxy.scrollTo("today.feed-top", anchor: .top)
        }
        .sheet(item: $source) { TodaySourceView(route: $0).swipeToDismiss().primaryPagePresentation() }
        .fullScreenCover(item: $capture) { TodayCaptureView(route: $0).swipeToDismiss().primaryPagePresentation(fullScreen: true) }
        .fullScreenCover(item: $game) { launch in
            #if os(iOS) && !targetEnvironment(macCatalyst)
            ToymixGameStage(gameID: launch.game, account: launch.account, moment: launch.moment, dismiss: { game = nil })
            #else
            Color.clear.onAppear { game = nil }
            #endif
        }
        .task(id: shareExport?.id) {
            guard let request = shareExport, let brief = request.post else { return }
            await export(brief, format: request.format)
            if shareExport?.id == request.id { shareExport = nil }
        }
        .confirmationDialog("Delete this post?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), titleVisibility: .visible) {
            if let brief = deleting {
                Button("Delete post", role: .destructive) { Task { do { try await today.delete(brief) } catch { actionError = error.localizedDescription }; deleting = nil } }
            }
        } message: { Text("This removes the post from Moments. Your chats, tasks and transcripts stay saved.") }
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
                actionError = String(localized: "Couldn't share this post")
            }
        }
    }

    private func export(_ brief: TodayBrief, format: TodayCaptureRenderer.Format) async {
        let scope = app.listeningScope
        let authorization = app.listeningAuthorizationID
        let pictures = await TodayCaptureRenderer.pictures(in: [brief], using: app)
        guard !Task.isCancelled, app.listeningScope == scope, app.listeningAuthorizationID == authorization, pageActive else { return }
        do {
            let url = try TodayCaptureRenderer.export(date: brief.localDate, briefs: [brief], pictures: pictures, format: format)
            guard ShareLinkSheet.present(file: url) else { throw TodayError.exportFailed }
        } catch { actionError = error.localizedDescription }
    }

    private func open(_ brief: TodayBrief, _ card: TodayCard, discuss: Bool = false) {
        guard !actionBusy, app.groupWorkAccess.allowsWork || (!discuss && !Self.startsWork(card.action?.kind)) else { return }
        actionBusy = true
        Task {
            defer { actionBusy = false }
            do {
                let action = discuss ? try await today.discuss(brief: brief, card: card) : try await today.action(brief: brief, card: card)
                guard app.groupWorkAccess.allowsWork || (!discuss && !Self.startsWork(action.kind)) else { return }
                switch action.kind {
                case "chat_draft": app.openGroupPage(); app.pendingBriefDraft = action.prompt
                case "task_draft":
                    guard let source = action.feedSource, let prompt = action.prompt else {
                        today.error = String(localized: "Update Impo to open this suggestion."); return
                    }
                    app.openGroupPage()
                    tasks.route = .new(prefill: prompt, feedSource: source)
                case "connect": destination = BriefDestination(kind: "connect", target: action.target)
                case "open_resource":
                    app.openGroupPage()
                    if app.groupWorkAccess.allowsWork { tasks.pendingDraft = action.prompt.map { .init(taskId: action.target, text: $0) } }
                    tasks.route = .detail(action.target)
                case "open_rewind": destination = BriefDestination(kind: action.kind, target: action.target)
                case "open_game":
                    guard TodayPresentation.playsGames, app.activeOwnerID == nil, let cardID = card.id, let account = app.accountScope else {
                        today.error = String(localized: "Update Impo to open this suggestion."); return
                    }
                    game = MomentGameLaunch(post: brief.id, card: cardID, game: action.target, account: account)
                case "open_feature":
                    if action.target == "echo-speakers" { app.openGroupPage(tab: .rewind) }
                    else if action.target == "scheduled-tasks" { destination = BriefDestination(kind: action.target, target: action.target) }
                default: today.error = String(localized: "Update Impo to open this suggestion.")
                }
            } catch is CancellationError { }
            catch { today.error = error.localizedDescription }
        }
    }
    fileprivate static func startsWork(_ kind: String?) -> Bool { kind == "chat_draft" || kind == "task_draft" }
    private func momentMenu<Actions: View>(label: String, @ViewBuilder actions: () -> Actions) -> some View {
        Menu(content: actions) {
            ImpoIcon("ellipsis").frame(width: 44, height: 44).accessibilityHidden(true)
        }.buttonStyle(GlassCircleButtonStyle()).accessibilityLabel(label)
    }

    @ViewBuilder private var pageActions: some View {
        Button(action: openDateFilter) { ImpoLabel(String(localized: "Filter Moments by date"), icon: "calendar") }
            .accessibilityIdentifier("today.filter")
        Button {
            if let date = visibleDate { capture = TodayCaptureRoute(date: date) }
        } label: { ImpoLabel(String(localized: "Capture full page"), icon: "square.on.square") }
            .accessibilityIdentifier("today.capture").disabled(!today.briefs.contains { $0.content != nil })
        Button { showSettings = true } label: { ImpoLabel(String(localized: "\(FeatureNames.moments) preferences"), icon: "sliders-horizontal") }
            .accessibilityIdentifier("today.settings")
    }
    private func openDateFilter() {
        filterChoice = today.filterDate.flatMap { TodayPresentation.date($0, zone: .current) } ?? Date()
        showDateFilter = true
    }
    private func filter(_ date: String?) {
        showDateFilter = false
        let context = today.contextID
        Task {
            guard today.contextID == context else { return }
            await today.filter(date)
        }
    }
    private var emptyState: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            HStack {
                ImpoIcon("sun.horizon", size: 36).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
                Spacer(minLength: 0)
                momentMenu(label: String(localized: "\(FeatureNames.moments) options")) { pageActions }
            }
            Text(emptyTitle).font(AppFont.h1)
                .fixedSize(horizontal: false, vertical: true)
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                if app.isFamilyContext {
                    Text(FamilyText.momentsEmpty)
                    Button(FamilyText.momentsConnect, action: openConnections)
                        .buttonStyle(TextButtonStyle(fills: false))
                } else {
                    Text(today.isLive ? String(localized: "Impo checks your calendar, mail, task apps, Rewinds and chats about every four hours during the day, and adds something here only when it is worth your attention.") : String(localized: "Sign in for useful next steps shaped by your conversations and Rewind."))
                }
            }
            .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            if let settings = today.settings, !settings.enabled {
                Text("Suggestions in Moments are off. Turn them on in Moments preferences.")
                    .font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.forest)
            }
        }.padding(.horizontal, AppSpace.s2).padding(.bottom, 35).frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier("today.empty")
    }

    private var emptyTitle: String {
        if today.isLoading && !today.loaded { return String(localized: "Gathering Moments…") }
        if app.isFamilyContext { return String(localized: "This group's Moments") }
        return String(localized: "Start your day with a clear next step.")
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
    @Environment(AppModel.self) private var app: AppModel?
    @State private var contact: MessageContact?
    let brief: TodayBrief
    var exporting = false
    var actionBusy = false
    var pictures: [String: UIImage] = [:]
    var workAccess: GroupWorkAccess = .available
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
                        ImpoLabel(completed ? String(localized: "Done") : String(localized: "Mark done"), icon: completed ? "circle-check" : "circle").font(AppFont.meta)
                            .foregroundStyle(completed ? InstantStyle.success : InstantStyle.icon)
                            .padding(.horizontal, AppSpace.s2).frame(minHeight: 44).contentShape(Rectangle())
                    }.buttonStyle(ToolbarButtonStyle()).disabled(actionBusy)
                        .accessibilityLabel("Done")
                        .accessibilityValue(completed ? String(localized: "Completed") : String(localized: "Not completed"))
                        .accessibilityHint(completed ? String(localized: "Mark as not completed") : String(localized: "Mark as completed"))
                        .accessibilityIdentifier("today.complete.\(id)")
                }
                Button { onDiscuss?(card) } label: {
                    ImpoLabel(String(localized: "Discuss"), icon: "message-circle").font(AppFont.meta)
                        .padding(.horizontal, AppSpace.s2).frame(minHeight: 44).contentShape(Rectangle())
                }.buttonStyle(ToolbarButtonStyle()).disabled(actionBusy || !workAccess.allowsWork)
                    .accessibilityIdentifier("today.discuss.\(id)")
                Button { onStar?(card) } label: {
                    ImpoIcon(starred ? "star.fill" : "star", size: 17)
                        .foregroundStyle(starred ? InstantStyle.accent : InstantStyle.icon)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }.buttonStyle(ToolbarButtonStyle())
                    .accessibilityLabel(starred ? String(localized: "Starred") : String(localized: "Star")).accessibilityAddTraits(starred ? .isSelected : [])
                    .accessibilityIdentifier("today.star.\(id)")
                if let action = card.action, !TodayPresentation.isGame(card) || TodayPresentation.playsGames {
                    Button { onAction?(card) } label: {
                        HStack(spacing: AppSpace.s1) {
                            if action.kind == "connect" {
                                let connector = app?.connectors.connector(action.target)
                                ConnectorLogo(toolkit: action.target, name: connector?.name ?? action.target, logoURL: connector?.logoURL, size: 22)
                                Text(action.label)
                            } else {
                                ImpoLabel(action.label, icon: action.kind == "chat_draft" ? "text.bubble" : action.kind == "open_game" ? "play" : "arrow.up.right")
                            }
                        }.font(AppFont.meta.weight(.medium))
                            .foregroundStyle(InstantStyle.forest)
                            .padding(.horizontal, AppSpace.s2).frame(minHeight: 44).contentShape(Rectangle())
                    }.buttonStyle(ToolbarButtonStyle()).disabled(actionBusy || (!workAccess.allowsWork && TodayView.startsWork(action.kind)))
                        .accessibilityIdentifier("today.action.\(id)")
                        .task(id: app?.listeningScope) {
                            if action.kind == "connect" { await app?.refreshConnectors(ifStale: true) }
                        }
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
                        if TodayPresentation.isGame(card), let cover = card.media.first {
                            TodayGameCover(media: cover, picture: pictures[cover.fileId], exporting: exporting, disabled: actionBusy,
                                           play: TodayPresentation.playsGames ? { onAction?(card) } : nil)
                        } else if !card.media.isEmpty {
                            if exporting { TodayCapturedPictures(media: card.media, pictures: pictures) }
                            else { TodayCardPictures(media: card.media, title: card.title) }
                        }
                        if exporting {
                            if !card.title.isEmpty {
                                Text(card.intent != nil ? "\(card.completed == true ? "☑" : "☐") \(card.title)" : card.title)
                                    .font(AppFont.body.weight(.semibold))
                                    .fixedSize(horizontal: false, vertical: true)
                                    .accessibilityAddTraits(.isHeader)
                            }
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
                            if !card.title.isEmpty {
                                SelectablePostText(kind: .title, paragraphs: [card.title], struck: card.completed == true, onPhone: { contact = $0 })
                                    .accessibilityIdentifier("today.title.\(item.key)")
                            }
                            if !card.body.isEmpty {
                                SelectablePostText(kind: .body, paragraphs: [card.body], onPhone: { contact = $0 }).accessibilityIdentifier("today.body.\(item.key)")
                            }
                            if !card.bullets.isEmpty {
                                SelectablePostText(kind: .bullets, paragraphs: card.bullets, onPhone: { contact = $0 }).accessibilityIdentifier("today.bullets.\(item.key)")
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
                    Text("Based on information available \(String(describing: TodayPresentation.timestamp(cutoff, timeZone: brief.timeZone, includeTime: true))) · \(brief.timeZone)")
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
            .modifier(MessageContactDialog(contact: $contact))
    }
    private var statusTitle: String { switch brief.status { case "withdrawn": String(localized: "This post is no longer available"); case "failed": String(localized: "This post couldn't be finished"); default: String(localized: "Your post is taking shape") } }
    private var statusDetail: String { switch brief.status { case "withdrawn": String(localized: "A source was removed or changed."); case "failed": String(localized: "Your earlier posts are still here. Impo will post again as usual."); default: String(localized: "You can close the app. It will appear here when it's ready.") } }
}

struct SelectablePostText: UIViewRepresentable {
    enum Kind { case title, body, bullets }
    let kind: Kind
    let paragraphs: [String]
    var struck = false
    var onPhone: ((MessageContact) -> Void)? = nil

    @MainActor final class Coordinator: NSObject, UITextViewDelegate {
        var key: String?
        var onPhone: ((MessageContact) -> Void)?

        func textView(_ textView: UITextView, primaryActionFor textItem: UITextItem, defaultAction: UIAction) -> UIAction? {
            guard let onPhone, case .link(let url) = textItem.content, url.scheme == "tel" else { return defaultAction }
            let text = textView.attributedText.attributedSubstring(from: textItem.range).string
            return UIAction { _ in onPhone(MessageContact(text: text, href: url.absoluteString, isPhone: true)) }
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> UITextView {
        let view = Self.textView(kind)
        view.delegate = context.coordinator
        return view
    }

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
        context.coordinator.onPhone = onPhone
        let key = "\(size)|\(struck)|\(onPhone != nil)|" + paragraphs.joined(separator: "\u{1F}")
        guard context.coordinator.key != key else { return }
        context.coordinator.key = key
        view.attributedText = Self.text(kind, paragraphs, struck: struck, traits: UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(size)),
                                        linksPhones: onPhone != nil)
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UITextView, context: Context) -> CGSize? {
        let width = proposal.width.flatMap { $0.isFinite ? max(0, $0) : nil }
        let fitted = uiView.sizeThatFits(CGSize(width: width ?? .greatestFiniteMagnitude, height: .greatestFiniteMagnitude))
        return CGSize(width: width ?? ceil(fitted.width), height: ceil(fitted.height))
    }

    static func text(_ kind: Kind, _ paragraphs: [String], struck: Bool, traits: UITraitCollection, linksPhones: Bool = false) -> NSAttributedString {
        let style = kind == .bullets ? AppFont.ui : AppFont.body
        let metrics = UIFontMetrics(forTextStyle: kind == .bullets ? .subheadline : .body)
        let font = UIFont.systemFont(ofSize: metrics.scaledValue(for: style.size, compatibleWith: traits), weight: kind == .title ? .semibold : .regular)
        let paragraph = NSMutableParagraphStyle()
        paragraph.lineSpacing = metrics.scaledValue(for: style.leading, compatibleWith: traits)
        var attributes: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: UIColor(InstantStyle.ink), .paragraphStyle: paragraph]
        if struck { attributes[.strikethroughStyle] = NSUnderlineStyle.single.rawValue }
        if kind == .bullets {
            let indent = ceil(("•" as NSString).size(withAttributes: [.font: font]).width) + AppSpace.s2
            paragraph.tabStops = [NSTextTab(textAlignment: .natural, location: indent)]
            paragraph.defaultTabInterval = indent
            paragraph.headIndent = indent
            paragraph.paragraphSpacing = AppSpace.s2
        }
        let content = (kind == .bullets ? paragraphs.map { "•\t" + $0 } : paragraphs).joined(separator: "\n")
        let rendered = NSMutableAttributedString(string: content, attributes: attributes)
        if linksPhones {
            for match in ReplyPhoneLinks(content).matches {
                if let url = URL(string: match.link.href) { rendered.addAttribute(.link, value: url, range: match.range) }
            }
        }
        return rendered
    }
}

private struct TodayPostHeader<Options: View>: View {
    let brief: TodayBrief
    let author: String
    @ViewBuilder var options: Options
    var body: some View {
        HStack(alignment: .center, spacing: AppSpace.s3) {
            AssistantAvatar(size: 40)
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: AppSpace.s2) {
                    Text(author).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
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
            .accessibilityLabel(source.map { String(localized: "Posted \(time), from \($0)") } ?? String(localized: "Posted \(time)"))
    }
}

private struct TodayPictureLayout<Picture: View>: View {
    let media: [TodayMedia]
    @ViewBuilder let picture: (TodayMedia, Bool) -> Picture

    var body: some View {
        if media.count == 1, let item = media.first {
            picture(item, false)
        } else if !media.isEmpty {
            let columns = media.count == 2 || media.count == 4 ? 2 : 3
            let rows = (media.count + columns - 1) / columns
            VStack(spacing: AppSpace.s2) {
                ForEach(0..<rows, id: \.self) { row in
                    HStack(alignment: .top, spacing: AppSpace.s2) {
                        ForEach(0..<columns, id: \.self) { column in
                            let index = row * columns + column
                            if index < media.count {
                                let item = media[index]
                                picture(item, true).frame(maxWidth: .infinity).id(item.fileId)
                            } else {
                                Color.clear.frame(height: 0).frame(maxWidth: .infinity)
                            }
                        }
                    }
                }
            }
        }
    }
}

private struct TodayCardPictures: View {
    let media: [TodayMedia]
    var title = ""
    @State private var selected: TodayMedia?
    var body: some View {
        TodayPictureLayout(media: media) { item, square in
            Button { selected = item } label: { CardPictureView(media: item, square: square) }
                .buttonStyle(.plain)
                .accessibilityLabel(item.alt.isEmpty ? String(localized: "Picture") : item.alt)
                .accessibilityHint("Opens the picture full screen")
                .accessibilityAddTraits(.isImage)
                .accessibilityIdentifier("today.media")
        }
        .fullScreenCover(item: $selected) { item in
            DeliveredImageViewer(images: media.map(ViewedImage.card), selected: .card(item), caption: title.isEmpty ? nil : title)
                .primaryPagePresentation(fullScreen: true)
        }
    }
}

private struct TodayCapturedPictures: View {
    let media: [TodayMedia]
    let pictures: [String: UIImage]
    var body: some View {
        TodayPictureLayout(media: media) { item, square in
            let label = item.alt.isEmpty ? String(localized: "Picture") : item.alt
            if square {
                InstantStyle.secondary.aspectRatio(1, contentMode: .fit)
                    .overlay {
                        if let image = pictures[item.fileId] { Image(uiImage: image).resizable().scaledToFill() }
                        else { ImpoIcon("photo").foregroundStyle(InstantStyle.muted) }
                    }
                    .clipShape(RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
                    .accessibilityLabel(label)
            } else if let image = pictures[item.fileId] {
                Image(uiImage: image).resizable().scaledToFit().frame(maxWidth: .infinity)
                    .clipShape(RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
                    .accessibilityLabel(label)
            } else {
                ImpoLabel(label, icon: "image").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }
}

private struct TodayGameCover: View {
    let media: TodayMedia
    var picture: UIImage?
    var exporting = false
    var disabled = false
    var play: (() -> Void)?

    var body: some View {
        if exporting {
            Group {
                if let picture { Image(uiImage: picture).resizable().scaledToFill() } else { InstantStyle.secondary }
            }
            .frame(width: 72, height: 72).clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous)).accessibilityHidden(true)
        } else if let play {
            Button(action: play) { cover }.buttonStyle(PressStyle()).disabled(disabled).accessibilityHidden(true)
                .accessibilityIdentifier("today.game.cover")
        } else {
            cover.accessibilityHidden(true)
        }
    }

    private var cover: some View {
        CardPictureView(media: media, square: true).frame(width: 72, height: 72)
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
    }
}

struct MomentGameLaunch: Identifiable {
    let id = UUID()
    let post: String
    let card: String
    let game: String
    let account: String
    var moment: MiniGameMoment { MiniGameMoment(post: post, card: card) }
}

private struct BriefDestination: Identifiable {
    let id = UUID()
    let kind: String
    let target: String
}
struct TodayCaptureRoute: Identifiable {
    let id = UUID()
    let date: String
    var post: TodayBrief? = nil
    var format: TodayCaptureRenderer.Format = .automatic
}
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
        }.task { do { text = try await today.source(for: route.brief, source: route.source).text } catch { self.error = String(localized: "This source is unavailable. It may have been removed.") } }
    }
}
