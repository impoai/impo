import SwiftUI
import InstantClient
import UIKit

enum TodayPresentation {
    static func timestamp(_ value: String, timeZone: String, includeTime: Bool = false) -> String {
        let parser = ISO8601DateFormatter()
        parser.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        var date = parser.date(from: value)
        if date == nil { parser.formatOptions = [.withInternetDateTime]; date = parser.date(from: value) }
        guard let date else { return value }
        let formatter = DateFormatter(); formatter.timeZone = TimeZone(identifier: timeZone)
        formatter.dateStyle = .medium; formatter.timeStyle = includeTime ? .short : .none
        return formatter.string(from: date)
    }
    static func date(_ value: String) -> Date? {
        let formatter = DateFormatter(); formatter.locale = Locale(identifier: "en_US_POSIX"); formatter.timeZone = TimeZone(secondsFromGMT: 0); formatter.dateFormat = "yyyy-MM-dd"
        return formatter.date(from: value)
    }
    static func dateLabel(_ brief: TodayBrief) -> String {
        let formatter = DateFormatter(); formatter.locale = Locale(identifier: "en_US_POSIX"); formatter.dateFormat = "yyyy-MM-dd"
        formatter.timeZone = TimeZone(identifier: brief.timeZone)
        if brief.localDate == formatter.string(from: Date()) { return "Today" }
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = formatter.timeZone
        if let yesterday = calendar.date(byAdding: .day, value: -1, to: Date()), brief.localDate == formatter.string(from: yesterday) { return "Yesterday" }
        return brief.localDate
    }
    static func symbol(_ kind: String) -> String {
        switch kind { case "early": "sunrise"; case "morning": "sun.max"; case "midday": "sun.horizon"; case "evening": "moon.stars"; default: "sparkles" }
    }
    static func tint(_ style: String) -> Color {
        InstantStyle.secondary
    }
}

struct TodayView: View {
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
    @State private var positions: [String: CGFloat] = [:]
    @State private var screenshotOffer = false
    @State private var actionError: String?

    private var visibleDate: String? {
        let candidates = today.briefs.filter { $0.content != nil && positions[$0.id] != nil }
        let preceding = candidates.filter { positions[$0.id]! <= 80 }.max { positions[$0.id]! < positions[$1.id]! }
        let following = candidates.filter { positions[$0.id]! > 80 }.min { positions[$0.id]! < positions[$1.id]! }
        return (preceding ?? following ?? today.briefs.first { $0.content != nil })?.localDate
    }
    var body: some View {
        VStack(spacing: 0) {
        topBar
        ScrollViewReader { proxy in
        ScrollView {
            LazyVStack(alignment: .leading, spacing: AppSpace.s6) {
                if let error = today.error {
                    Text(error).font(AppFont.body).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("today.error")
                }
                if today.briefs.isEmpty {
                    emptyState
                } else {
                    ForEach(today.briefs) { brief in
                        VStack(alignment: .leading, spacing: AppSpace.s3) {
                            HStack {
                                VStack(alignment: .leading, spacing: AppSpace.s1) {
                                    SectionEyebrow(text: TodayPresentation.dateLabel(brief))
                                    ImpoLabel(brief.label, icon: TodayPresentation.symbol(brief.kind)).font(AppFont.h3)
                                }
                                Spacer()
                                Menu {
                                    Button { capture = TodayCaptureRoute(date: brief.localDate) } label: { ImpoLabel("Capture this day", icon: "printer") }.disabled(brief.content == nil)
                                    Button(role: .destructive) { deleting = brief } label: { ImpoLabel("Delete brief", icon: "trash-2") }
                                } label: { ImpoIcon("ellipsis").frame(width: 44, height: 44) }
                                .buttonStyle(ToolbarButtonStyle())
                                .accessibilityLabel("Brief options")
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
                                }, onSource: { selected in source = TodaySourceRoute(brief: brief, source: selected) })
                        }
                        .onGeometryChange(for: CGFloat.self) { $0.frame(in: .named("todayFeed")).minY } action: { positions[brief.id] = $0 }
                        .accessibilityElement(children: .contain)
                        .accessibilityIdentifier("today.brief.\(brief.id)")
                        .id(brief.id)
                    }
                    if today.hasMore {
                        Button { Task { await today.refresh(more: true) } } label: {
                            HStack(spacing: AppSpace.s2) { if today.isLoading { ProgressView() }; Text("Earlier briefs") }
                        }.buttonStyle(TextButtonStyle()).disabled(today.isLoading).accessibilityIdentifier("today.load-more")
                    }
                }
            }.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s3).padding(.bottom, AppSpace.s8)
        }
        .coordinateSpace(name: "todayFeed").scrollIndicators(.hidden).foregroundStyle(InstantStyle.ink)
        .task(id: app.notificationBriefID) {
            guard let id = app.notificationBriefID else { return }
            await today.loadNotificationBrief(id)
            guard app.notificationBriefID == id else { return }
            proxy.scrollTo(id, anchor: .top); app.notificationBriefID = nil
        }
        .refreshable { await today.refresh() }
        .task(id: scenePhase) {
            guard scenePhase == .active else { return }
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
            await today.refresh()
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(30))
                if !Task.isCancelled { await today.refresh(preserveHistory: true) }
            }
        }
        .overlay(alignment: .bottom) {
            if screenshotOffer, let date = visibleDate {
                Button { screenshotOffer = false; capture = TodayCaptureRoute(date: date) } label: {
                    ImpoLabel("Capture full page?", icon: "square.on.square")
                        .font(AppFont.body.weight(.semibold)).padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4)
                        .background(InstantStyle.forest, in: Capsule()).foregroundStyle(InstantStyle.onForest)
                        .shadow(color: InstantStyle.floatShadow, radius: 7, y: 4)
                }.padding(.bottom, AppSpace.s4).accessibilityIdentifier("today.capture-offer")
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.userDidTakeScreenshotNotification)) { _ in
            guard !showSettings, capture == nil, source == nil, visibleDate != nil else { return }
            screenshotOffer = true
        }
        .task(id: screenshotOffer) {
            guard screenshotOffer else { return }
            try? await Task.sleep(for: .seconds(9))
            if !Task.isCancelled { screenshotOffer = false }
        }
        .sheet(isPresented: $showSettings, onDismiss: { Task { await today.refresh() } }) { TodaySettingsView().swipeToDismiss() }
        .sheet(item: $destination) { value in
            switch value.kind {
            case "connect": ConnectorDetailSheet(toolkit: value.target)
            case "open_rewind": EchoNoteReader(model: listening.notes, id: value.target)
            default: TriggerEditor(initial: nil)
            }
        }
        .onChange(of: app.listeningScope) { _, _ in capture = nil; source = nil; destination = nil; showSettings = false; positions = [:] }
        .sheet(item: $source) { TodaySourceView(route: $0).swipeToDismiss() }
        .fullScreenCover(item: $capture) { TodayCaptureView(initialDate: $0.date).swipeToDismiss() }
        .confirmationDialog("Delete this brief?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), titleVisibility: .visible) {
            if let brief = deleting {
                Button("Delete brief", role: .destructive) { Task { do { try await today.delete(brief) } catch { actionError = error.localizedDescription }; deleting = nil } }
            }
        } message: { Text("This removes the brief from your timeline. Your original conversations and transcripts stay saved.") }
        .alert("Couldn't complete that", isPresented: Binding(get: { actionError != nil }, set: { if !$0 { actionError = nil } })) { Button("OK") { actionError = nil } } message: { Text(actionError ?? "") }
    }
        }
        }
    private func open(_ brief: TodayBrief, _ card: TodayCard) {
        guard !actionBusy else { return }
        actionBusy = true
        Task {
            defer { actionBusy = false }
            do {
                let action = try await today.action(brief: brief, card: card)
                switch action.kind {
                case "chat_draft": app.selectedTab = 0; app.pendingBriefDraft = action.prompt
                case "connect": destination = BriefDestination(kind: "connect", target: action.target)
                case "open_resource": app.selectedTab = 0; tasks.route = .detail(action.target)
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
        TopBar(title: "Today") {
            NotificationPermissionButton()
            CircleButton(symbol: "square.on.square", label: "Capture full page") {
                if let date = visibleDate { capture = TodayCaptureRoute(date: date) }
            }.accessibilityIdentifier("today.capture").disabled(visibleDate == nil)
            CircleButton(symbol: "sliders-horizontal", label: "Today preferences") { showSettings = true }
                .accessibilityIdentifier("today.settings")
        }
    }
    private var emptyState: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            ImpoIcon("sun.horizon", size: 36).foregroundStyle(InstantStyle.icon).padding(.bottom, AppSpace.s2)
            Text(today.isLoading ? "Gathering your briefs…" : "Start your day with a clear next step.").font(AppFont.h1)
                .fixedSize(horizontal: false, vertical: true)
            Text(today.isLive ? "Morning action items from your connected mail and calendar, plus updates when your Rewinds are ready." : "Sign in for useful next steps shaped by your conversations and Rewind.")
                .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            if let settings = today.settings {
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    Text(settings.slots.filter { $0.id == "morning" && $0.enabled }.map { "\($0.label) · \(String(format: "%02d:00", $0.hour))" }.joined(separator: "\n"))
                        .font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.forest)
                    Text("Your local time · Checked once each morning.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }
            }
        }.padding(.horizontal, AppSpace.s2).padding(.top, 60).padding(.bottom, 35).frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier("today.empty")
    }
}

struct TodayBriefBody: View {
    let brief: TodayBrief
    var exporting = false
    var actionBusy = false
    var onAction: ((TodayCard) -> Void)?
    var onCompletion: ((TodayCard, Bool) -> Void)?
    var onFeedback: ((TodayCard, String) -> Void)?
    var onSource: ((TodaySource) -> Void)?
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            if let content = brief.content, brief.status == "completed" {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    HStack(spacing: AppSpace.s2) {
                        ImpoIcon(TodayPresentation.symbol(brief.kind), size: 15).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
                        Text("\(brief.localDate) · \(brief.label)".uppercased()).font(AppFont.eyebrow).foregroundStyle(InstantStyle.muted)
                    }.accessibilityElement(children: .combine)
                    Text(content.title).font(AppFont.h2).fixedSize(horizontal: false, vertical: true)
                    Text(content.summary).font(AppFont.body).fixedSize(horizontal: false, vertical: true)
                }.frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s5)
                    .paperSurface()
                ForEach(Array(content.cards.enumerated()), id: \.offset) { _, card in
                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                        StatusLine(text: card.eyebrow)
                        Text(card.title).font(AppFont.h2).fixedSize(horizontal: false, vertical: true)
                        if card.kind == "action_list", let items = card.items {
                            Text("\(items.filter { $0.completed == true }.count) of \(items.count) completed")
                                .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                                VStack(alignment: .leading, spacing: AppSpace.s2) {
                                    if exporting {
                                        Text("\(item.completed == true ? "☑" : "☐") \(item.title)").font(AppFont.h3)
                                    } else {
                                        Button { onCompletion?(item, item.completed != true) } label: {
                                            HStack(alignment: .top, spacing: AppSpace.s3) {
                                                ImpoIcon(item.completed == true ? "circle-check" : "circle")
                                                Text(item.title).strikethrough(item.completed == true)
                                                    .fixedSize(horizontal: false, vertical: true)
                                                Spacer(minLength: 0)
                                            }.font(AppFont.h3).frame(minHeight: 44, alignment: .leading).contentShape(Rectangle())
                                        }.buttonStyle(.plain).disabled(actionBusy)
                                            .accessibilityLabel(item.title)
                                            .accessibilityValue(item.completed == true ? "Completed" : "Not completed")
                                            .accessibilityHint(item.completed == true ? "Mark as not completed" : "Mark as completed")
                                            .accessibilityIdentifier("today.complete.\(item.id ?? "")")
                                    }
                                    Text(item.body).font(AppFont.body).fixedSize(horizontal: false, vertical: true)
                                    if !exporting, let action = item.action {
                                        Button { onAction?(item) } label: {
                                            ImpoLabel(action.label, icon: "arrow.up.right")
                                        }.buttonStyle(SecondaryButtonStyle()).fixedSize().disabled(actionBusy)
                                            .accessibilityIdentifier("today.action.\(item.id ?? "")")
                                    }
                                    ForEach(Array(item.links.enumerated()), id: \.offset) { _, link in
                                        if let url = URL(string: link.url), url.scheme == "https" {
                                            if exporting { Text("\(link.title) · \(url.host ?? "")").font(AppFont.meta) }
                                            else { Link(link.title, destination: url).font(AppFont.meta).frame(minHeight: 44) }
                                        }
                                    }
                                }.padding(.vertical, AppSpace.s2)
                            }
                        }
                        Text(card.body).font(AppFont.body).fixedSize(horizontal: false, vertical: true)
                        if !card.bullets.isEmpty {
                            VStack(alignment: .leading, spacing: AppSpace.s2) {
                                ForEach(Array(card.bullets.enumerated()), id: \.offset) { _, bullet in
                                    HStack(alignment: .top, spacing: AppSpace.s2) { Text("•"); Text(bullet).fixedSize(horizontal: false, vertical: true) }
                                }
                            }.font(AppFont.ui).padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading)
                                .background(TodayPresentation.tint(card.style), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                        }
                        if !exporting, card.id != nil, card.kind != "action_list" {
                            HStack(spacing: AppSpace.s2) {
                                if let action = card.action {
                                    Button { onAction?(card) } label: {
                                        ImpoLabel(action.label, icon: action.kind == "chat_draft" ? "text.bubble" : "arrow.up.right")
                                    }.buttonStyle(PrimaryButtonStyle()).disabled(actionBusy)
                                        .accessibilityIdentifier("today.action.\(card.id!)")
                                } else { Spacer(minLength: 8) }
                                if card.action?.kind != "open_rewind" { Menu {
                                    Button("Hide for a week") { onFeedback?(card, "snooze") }
                                    Button("Hide this suggestion") { onFeedback?(card, "dismiss") }
                                } label: { ImpoIcon("ellipsis").frame(width: 44, height: 44) }
                                    .buttonStyle(ToolbarButtonStyle())
                                    .accessibilityLabel("Suggestion options").accessibilityIdentifier("today.card-options.\(card.id!)")
                                }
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
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s5)
                        .paperSurface()
                }
                if let cutoff = brief.inputCutoff {
                    Text("Based on information available \(TodayPresentation.timestamp(cutoff, timeZone: brief.timeZone, includeTime: true)) · \(brief.timeZone)")
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted).padding(.horizontal, AppSpace.s1)
                }
            } else {
                HStack(alignment: .top, spacing: AppSpace.s3) {
                    if ["pending", "generating"].contains(brief.status) { ProgressView().padding(.top, AppSpace.s1) }
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        Text(statusTitle).font(AppFont.h2)
                        Text(statusDetail).font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    }
                }.frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s5).paperSurface()
            }
        }.foregroundStyle(InstantStyle.ink)
    }
    private var statusTitle: String { switch brief.status { case "withdrawn": "This brief is no longer available"; case "failed": "This brief couldn't be finished"; default: "Your brief is taking shape" } }
    private var statusDetail: String { switch brief.status { case "withdrawn": "A source was removed or changed."; case "failed": "Your earlier briefs are still here. The next scheduled brief will run as usual."; default: "You can close the app. It will appear here when it's ready." } }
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
