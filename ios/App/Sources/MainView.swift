import SwiftUI
import InstantClient
import ManusUI

struct MainView: View {
    @Environment(AppModel.self) private var model
    @Environment(ConversationsModel.self) private var tasks
    @Environment(GadgetsModel.self) private var gadgets
    @Environment(ListeningModel.self) private var listening
    @Environment(ClientPermissions.self) private var permissions
    @Environment(\.scenePhase) private var phase
    @State private var showSettings = false
    @State private var showSearch = false
    @State private var composer = ""
    @State private var attachments: [UploadedAttachment] = []
    @State private var search = ""
    @State private var voice = VoiceInput()
    @State private var composerFocused = false
    @State private var chooseBriefDraft = false
    @State private var showSidebar = false
    @State private var showSchedules = false
    @State private var showBrowser = false

    var body: some View {
        @Bindable var model = model
        @Bindable var listening = listening
        @Bindable var permissions = permissions
        @Bindable var tasks = tasks
        ChatDrawer(isOpen: $showSidebar, enabled: model.selectedTab == 0 && !showSettings && !voice.active) {
            ChatSidebarView(onSelectTab: { tab in
                model.selectedTab = tab; showSidebar = false
            }, onSettings: { showSidebar = false; showSettings = true }, onSchedules: {
                showSidebar = false; showSchedules = true
            }, onBrowser: { showSidebar = false; showBrowser = true }, onTask: { route in showSidebar = false; tasks.route = route })
        } content: {
            ZStack {
                InstantBackground()
                Group {
                    if showSettings {
                        SettingsView { withAnimation(.easeOut(duration: 0.2)) { showSettings = false } }
                            .swipeBack { withAnimation(.easeOut(duration: 0.2)) { showSettings = false } }
                    } else {
                        VStack(spacing: 0) {
                            if model.selectedTab == 0 { chatHeader }
                            Group {
                                switch model.selectedTab {
                                case 1: TodayView()
                                case 2: GadgetsView(isTab: true).id(model.listeningScope)
                                case 3: MemoriesView()
                                case 4: AssistantView()
                                default: ChatView(search: search) { quote in composer = replyDraft(quote: quote, draft: composer); composerFocused = true }
                                }
                            }.frame(maxWidth: .infinity, maxHeight: .infinity)
                        }
                        .safeAreaInset(edge: .bottom, spacing: 0) { bottomDock }
                    }
                }.readableColumn()
            }
            .safeAreaInset(edge: .top, spacing: 0) {
                if listening.isListening {
                    ListeningStatusView { composerFocused = false; model.selectedTab = 3; model.transcriptNavigationID = UUID() }
                        .padding(.horizontal, 16).padding(.top, 4).padding(.bottom, 10)
                }
            }
        }
        .overlay { VoiceOverlay(voice: voice) }
        .animation(.easeOut(duration: 0.18), value: voice.active)
        .fullScreenCover(item: $tasks.route, onDismiss: { Task { await tasks.refresh(using: model) } }) { route in
            Group {
                switch route {
                case .new(let prefill): NewConversationView(prefill: prefill)
                case .detail(let id): ConversationView(thread: tasks.thread(for: id, app: model))
                }
            }.readableColumn().swipeToDismiss()
        }
        .sheet(isPresented: $showBrowser) { PersonalBrowserView().id(model.listeningScope) }
        .sheet(item: $model.paywall) { reason in ProPaywallView(reason: reason) }
        .onChange(of: listening.paywallRequested) { _, requested in
            if requested { listening.paywallRequested = false; model.paywall = .rewind }
        }
        .sheet(isPresented: $showSchedules) { TriggersView().swipeToDismiss() }
        .onChange(of: tasks.route) { _, route in
            if route != nil { showSidebar = false }
            routeGadgetConversation()
        }
        .onChange(of: gadgets.gadgets) { _, _ in routeGadgetConversation() }
        .onChange(of: showSidebar) { _, open in
            if open {
                composerFocused = false
                UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
            }
        }
        .sheet(isPresented: $listening.showIntroduction) { ListeningIntroduction().swipeToDismiss() }
        .task(id: model.listeningScope) { permissions.enteredToday(model.selectedTab == 1); await model.restoreConversation() }
        .task(id: "\(model.listeningScope ?? "offline")|\(phase == .active)") {
            guard phase == .active, model.listeningScope != nil else { return }
            while !Task.isCancelled {
                if model.selectedTab == 0 || model.isThinking || model.deviceRecoveries.recoveries.contains(where: { $0.status == .running }) {
                    await model.refreshDeviceRecoveries()
                }
                do { try await Task.sleep(for: .seconds(5)) } catch { return }
            }
        }
        .onChange(of: model.selectedTab) { _, tab in showSidebar = false; composerFocused = false; permissions.enteredToday(tab == 1) }
        .onChange(of: model.listeningScope) { _, _ in composer = ""; attachments = []; showSidebar = false; showSchedules = false; showBrowser = false; chooseBriefDraft = false; model.pendingBriefDraft = nil }
        .onChange(of: model.pendingBriefDraft) { _, draft in
            guard let draft else { return }
            if composer.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                composer = draft; model.pendingBriefDraft = nil; composerFocused = true
            } else { chooseBriefDraft = true }
        }
        .alert("Use this Today suggestion?", isPresented: $chooseBriefDraft) {
            Button("Replace draft") { composer = model.pendingBriefDraft ?? composer; model.pendingBriefDraft = nil; composerFocused = true }
            Button("Keep current draft", role: .cancel) { model.pendingBriefDraft = nil }
        } message: { Text("You already have a message in progress. Nothing will be sent automatically.") }
        .sheet(item: $permissions.presentation, onDismiss: { permissions.offerNotificationsIfNeeded() }) { sheet in
            Group {
                switch sheet {
                case .notifications: NotificationPermissionView()
                case .city: ManualCityView()
                }
            }.swipeToDismiss()
        }
        .onChange(of: phase) { _, phase in
            if phase == .active { Task { await model.restoreConversation() } }
            else if phase == .background { model.suspendStream() }
        }
        .onChange(of: model.useLiveBackend) { _, _ in model.changeChatMode() }
        .onChange(of: showSettings) { old, new in
            if old && !new { model.persistProfile(); Task { await model.restoreConversation() } }
        }
    }

    private func routeGadgetConversation() {
        guard case .detail(let id) = tasks.route,
              let gadget = gadgets.gadgets.first(where: { $0.conversation?.taskId == id }) else { return }
        tasks.route = nil; gadgets.selectedID = gadget.id; model.selectedTab = 2
    }

    private var chatHeader: some View {
        VStack(spacing: AppSpace.s2) {
            ZStack {
                Button { model.selectedTab = 4 } label: {
                    HStack(spacing: AppSpace.s2) {
                        AssistantAvatar(index: model.avatarIndex, size: 26)
                        Text(model.assistantName).font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink).lineLimit(1).truncationMode(.tail)
                    }.frame(minHeight: 44).padding(.horizontal, 4).contentShape(Rectangle())
                }.buttonStyle(PressStyle()).accessibilityLabel("Your agent, \(model.assistantName)").accessibilityIdentifier("chat.assistant")
                    .padding(.horizontal, 104)
                HStack(spacing: AppSpace.s2) {
                    CircleButton(symbol: "menu", label: "Open sidebar") { showSidebar = true }
                        .accessibilityIdentifier("chat.sidebar")
                    Spacer()
                    NotificationPermissionButton()
                    CircleButton(symbol: "magnifyingglass", label: "Search conversation", selected: showSearch) { withAnimation { showSearch.toggle(); if !showSearch { search = "" } } }
                        .accessibilityIdentifier("chat.search")
                        .accessibilityAddTraits(showSearch ? .isSelected : [])
                    CircleButton(symbol: "sliders-horizontal", label: "Settings") { composerFocused = false; showSettings = true }
                        .accessibilityIdentifier("chat.settings")
                }
            }
            if showSearch {
                TextField(text: $search, prompt: Text("Search this conversation").foregroundStyle(InstantStyle.tertiary)) {
                    Text("Search this conversation")
                }.font(AppFont.ui).padding(.horizontal, AppSpace.s3).frame(minHeight: 44)
                    .fieldSurface()
                    .accessibilityIdentifier("chat.search.field")
            }
        }.padding(.horizontal, AppSpace.s4 + 2).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s1)
    }

    private var bottomDock: some View {
        VStack(spacing: 10) {
            if let notice = listening.notice {
                HStack(alignment: .top, spacing: 8) {
                    Text(notice).font(AppFont.meta).frame(maxWidth: .infinity, alignment: .leading)
                    Button { listening.notice = nil } label: { ImpoIcon("xmark").frame(width: 44, height: 44) }
                        .accessibilityLabel("Dismiss listening notice")
                }.foregroundStyle(InstantStyle.muted).padding(.leading, 14).padding(.trailing, 4)
                    .paperSurface(cornerRadius: AppRadii.lg, shadow: false)
            }
            if model.selectedTab == 0, let state = model.connection {
                ConversationConnectionLine(state: state) { model.retry() }
            }
            // The covered composer must not reclaim focus during the drawer transition.
            if model.selectedTab == 0 { ChatComposer(text: $composer, focused: Binding(
                         get: { composerFocused && !showSidebar },
                         set: { composerFocused = $0 && !showSidebar }), attachments: $attachments,
                         placeholder: "Chat or Hold to Speak",
                         sendDisabled: model.isSending || model.hasPendingChatInput, notice: composerNotice, voice: voice, onSend: send, onClip: deliverVoice).padding(.horizontal, 4) }

            if model.selectedTab != 0 || !composerFocused {
                HStack(spacing: 0) {
                    tab(0, title: "Main Chat", symbol: "message-circle")
                    tab(1, title: "Today", symbol: "newspaper")
                    // Rewind stays in the middle, as before: one tap starts or stops a recording.
                    Button { composerFocused = false; listening.toggle() } label: {
                        Group {
                            if listening.isStarting || listening.isListening {
                                ImpoIcon(listening.isStarting ? "x" : "square", size: 20)
                                    .foregroundStyle(InstantStyle.onForest)
                            } else {
                                ImpoFeature.rewind.image
                                    .resizable()
                                    .renderingMode(.original)
                                    .scaledToFit()
                                    .frame(width: 32, height: 32)
                                    .accessibilityHidden(true)
                            }
                        }
                        .frame(width: 44, height: 44)
                        .background(listening.isStarting || listening.isListening ? InstantStyle.forest : InstantStyle.rewindMarkSurface, in: Circle())
                        .frame(maxWidth: .infinity, minHeight: 50).contentShape(Rectangle())
                    }.buttonStyle(PressStyle())
                        .accessibilityLabel(listening.isStarting ? "Cancel microphone setup" : listening.isListening ? "Stop Rewind" : "Start Rewind")
                        .accessibilityIdentifier("listening.toggle")
                        .echoLengthDialog()
                    tab(2, title: "Gadgets", symbol: "waypoints")
                    tab(3, title: "Rewind", symbol: "history")
                }
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 8).padding(.vertical, 6)
                .instantGlass(cornerRadius: 32)
            }
        }
        .padding(.horizontal, 14).padding(.top, 8).padding(.bottom, 4)
        // The composer area sits on the page, as in the mockup; replies never show through the gaps.
        .background(InstantStyle.paper.ignoresSafeArea(edges: .bottom))
    }

    private func tab(_ index: Int, title: String, symbol: String) -> some View {
        let ids = ["chat", "today", "gadgets", "memories", "assistant"]
        let selected = model.selectedTab == index
        return Button {
            composerFocused = false
            withAnimation(.easeOut(duration: 0.16)) { model.selectedTab = index }
        } label: {
            ImpoIcon(symbol, size: 20)
                .foregroundStyle(selected ? InstantStyle.ink : InstantStyle.iconStrong)
                .frame(width: 44, height: 44)
                .background(selected ? InstantStyle.accentMuted : .clear, in: Circle())
            .frame(maxWidth: .infinity, minHeight: 50)
            .contentShape(Rectangle())
        }.buttonStyle(PressStyle()).accessibilityLabel(title).accessibilityIdentifier("tab.\(ids[index])")
            .accessibilityAddTraits(selected ? .isSelected : [])
            .accessibilityShowsLargeContentViewer {
                Label { Text(title) } icon: { ImpoIcon(symbol, size: 32) }
            }
    }

    /// An unconfirmed message keeps its Retry here until the server confirms it.
    private var composerNotice: ComposerNotice? {
        if model.hasPendingChatInput && !model.isSending {
            return ComposerNotice(text: "Couldn't confirm your message. Retry sends it once.",
                                  action: .init(title: "Retry") { model.retry() })
        }
        return model.composerNotice.map { ComposerNotice(text: $0) }
    }

    /// Released Chat clips keep their durable command; active replies receive a steering message.
    private func deliverVoice(_ clip: VoiceClip) async throws {
        model.selectedTab = 0
        if model.sendVoice(clip) { return }
        let text = try await model.transcribe(clip)
        composer = composer.isEmpty ? text : composer + " " + text
    }

    private func send() {
        guard !composer.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !attachments.isEmpty,
              !model.isSending else { return }
        model.selectedTab = 0
        if model.send(composer, attachments: attachments) { composer = ""; attachments = []; composerFocused = false }
    }

}

private struct ChatView: View {
    @Environment(AppModel.self) private var model
    var search: String
    var onReply: (String) -> Void
    @State private var scenarioPage = 0
    @State private var viewport = ConversationViewport()
    @State private var dayContext = ChatDayContext()
    private let scenarios: [(String, String, String)] = [
        ("Work & Projects", "Move your ideas and everyday projects forward", "folder"),
        ("Schedule & To-dos", "Make room for what matters in your day", "calendar.badge.clock"),
        ("Health & Fitness", "Build a routine for movement and recovery", "dumbbell"),
        ("Investing & Personal Finance", "Research options and organize your goals", "chart.xyaxis.line"),
        ("Travel Planning", "Compare options, plan your itinerary, and get ready", "airplane.ticket")
    ]
    var body: some View {
        let displayed = model.messages.filter { search.isEmpty || $0.text.localizedCaseInsensitiveContains(search) }
        let separators = dayContext.separators(for: displayed)
        let replyStarts = Set(displayed.indices.filter { index in
            displayed[index].role == "assistant" && (index == 0 || displayed[index - 1].role != "assistant")
        }.map { displayed[$0].id })
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: ConversationStyle.rowGap) {
                    if model.useLiveBackend && model.messages.isEmpty && (model.listeningScope == nil || model.isLoadingHistory) {
                        ProgressView(model.listeningScope == nil ? "Connecting your account…" : "Loading your conversation…")
                            .font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                            .frame(maxWidth: .infinity, minHeight: 60)
                            .accessibilityIdentifier("chat.history.loading")
                    }
                    if search.isEmpty {
                        greetingCard
                        if let selected = model.selectedScenario {
                            VStack(alignment: .leading, spacing: 8) {
                                Text("What should we start with?").font(AppFont.h3)
                                ImpoLabel("Answered: \(selected)", icon: "checkmark").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                            }.padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading).paperSurface()
                        } else { scenarioCard }
                    }
                    if search.isEmpty, model.hasOlderMessages || model.isLoadingOlder {
                        // Older messages load as the reader reaches the top; the first visible row triggers it.
                        HStack(spacing: 8) {
                            ProgressView().controlSize(.mini)
                            Text("Loading earlier messages…").font(AppFont.scaled(13))
                        }.foregroundStyle(InstantStyle.muted).frame(maxWidth: .infinity).padding(.vertical, 6)
                        .accessibilityIdentifier("chat.loadingOlder")
                    }
                    ForEach(displayed) { message in
                        VStack(alignment: .leading, spacing: 0) {
                            if let label = separators[message.id] { ChatDaySeparator(label: label) }
                            // A voice message shows "…" until the server returns its transcript.
                            Group {
                                if message.role == "user" && message.text.isEmpty && message.files.isEmpty { TranscribingBubble() }
                                else {
                                    VStack(alignment: .leading, spacing: 8) {
                                        if replyStarts.contains(message.id) { ConversationAssistantLabel().padding(.bottom, 4) }
                                        if !message.text.isEmpty { bubble(message.text, user: message.role == "user", id: message.id) }
                                        if !message.files.isEmpty { DeliveredFilesView(files: message.files) }
                                        if message.role == "assistant" && !message.actions.isEmpty { ClientActionsView(actions: message.actions) }
                                        if !message.browserViews.isEmpty { BrowserCards(cards: message.browserViews) }
                                        if !message.generatedUI.isEmpty { GeneratedUICards(cards: message.generatedUI, enabled: !model.isSending && !model.hasPendingChatInput) { [scope = model.listeningScope] text in
                                            if scope == model.listeningScope { _ = model.send(text) }
                                        } }
                                        if !message.products.isEmpty { ProductResultsView(messageID: message.id, selections: message.products) }
                                        if let notice = message.replyNotice { ReplyStatusLine(text: notice) }
                                        ForEach(model.deviceRecoveries.recoveries.filter { $0.messageId == message.id }) { DeviceRequestLine(recovery: $0) }
                                    }
                                }
                            }
                            .padding(.top, (message.role == "user" ? ConversationStyle.turnGap : ConversationStyle.replyGap) - ConversationStyle.rowGap)
                            .background { ConversationRowAnchor(id: message.id, viewport: viewport) }
                        }
                        .id(message.id)
                        .onAppear {
                            if search.isEmpty, message.id == model.messages.first?.id {
                                model.loadOlderMessages { viewport.captureBeforePrepending() }
                            }
                        }
                    }
                    if !search.isEmpty && !model.messages.contains(where: { $0.text.localizedCaseInsensitiveContains(search) }) {
                        Text("No messages found").foregroundStyle(.secondary).frame(maxWidth: .infinity).padding(.top, 50)
                    }
                    if model.isThinking && !model.awaitingTranscript {
                        LiveReplyActivity(steps: model.liveSteps, fallback: model.deviceToolStatus ?? "Thinking…")
                            .accessibilityIdentifier("chat.thinking")
                    }
                    Color.clear.frame(height: 1).id("bottom")
                }.scrollTargetLayout()
                .frame(maxWidth: ConversationStyle.readingWidth)
                .padding(.horizontal, ConversationStyle.pageInset).padding(.top, 8).padding(.bottom, 24)
                .frame(maxWidth: .infinity)
                #if DEBUG
                .background {
                    if ProcessInfo.processInfo.arguments.contains("--scroll-continuity-probe") { ConversationScrollProbe() }
                }
                #endif
            }
            .accessibilityIdentifier("chat.scroll")
            .scrollIndicators(.hidden).scrollDismissesKeyboard(.interactively)
            .onChange(of: model.messages.first?.id) { _, _ in viewport.restoreAfterPrepending() }
            .followsBottom(proxy, content: [AnyHashable(model.messages.count), AnyHashable(model.messages.last?.text.count ?? 0), AnyHashable(model.messages.last?.files.count ?? 0), AnyHashable(model.messages.last?.products.count ?? 0), AnyHashable(model.messages.last?.generatedUI.count ?? 0), AnyHashable(model.isThinking), AnyHashable(model.messages.last?.status), AnyHashable(model.deviceRecoveries.recoveries.count), AnyHashable(model.liveSteps.count), AnyHashable(model.awaitingTranscript)],
                           messageIDs: model.messages.map(\.id), enabled: search.isEmpty, identifier: "chat.scrollToBottom")
            #if DEBUG
            .overlay(alignment: .topTrailing) {
                if ProcessInfo.processInfo.arguments.contains("--history-page-control") {
                    Button("Load earlier") { model.loadOlderMessages { viewport.captureBeforePrepending() } }
                        .accessibilityIdentifier("chat.test.loadOlder")
                        .accessibilityValue(String(model.messages.count))
                        .padding(8).background(InstantStyle.paperElevated)
                }
            }
            #endif
        }.refreshChatDays($dayContext)
    }

    private var greetingCard: some View {
        HStack(alignment: .bottom, spacing: 10) {
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                Text("\(model.displayName.isEmpty ? "Hey" : "Hey \(model.displayName)") — \(model.assistantName), I like it. It feels both friendly and a little mysterious at the same time.")
                    .font(AppFont.body)
                    .foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("chat.message.assistant")
                Text("What's on your mind today?")
                    .font(AppFont.h1)
                    .foregroundStyle(InstantStyle.ink)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("chat.message.assistant")
            }.frame(maxWidth: .infinity, alignment: .leading)
                .textSelection(.enabled)
            Image("JournalRobin").resizable().scaledToFit()
                .frame(width: 96, height: 116).rotationEffect(.degrees(-5))
                .accessibilityHidden(true)
        }
        .padding(.top, AppSpace.s8).padding(.bottom, AppSpace.s2)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder private func bubble(_ text: String, user: Bool, id: String) -> some View {
        if user {
            ConversationUserMessage(text: text)
                .accessibilityIdentifier("chat.message.user")
        } else {
            ConversationAssistantMessage(id: id, text: text) { onReply(text) }
                .accessibilityIdentifier("chat.message.assistant")
        }
    }

    private var scenarioCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Button { scenarioPage = 0 } label: { ImpoIcon("chevron.left").frame(width: 44, height: 34) }.disabled(scenarioPage == 0)
                Spacer()
                Text("\(scenarioPage + 1) / 2").font(AppFont.meta).monospacedDigit().foregroundStyle(InstantStyle.muted)
                Spacer()
                Button { scenarioPage = 1 } label: { ImpoIcon("chevron.right").frame(width: 44, height: 34) }.disabled(scenarioPage == 1)
                    .accessibilityIdentifier("scenario.next")
            }.font(AppFont.meta).foregroundStyle(InstantStyle.icon)
            Text("What should we start with?").font(AppFont.h3).foregroundStyle(InstantStyle.ink).padding(.bottom, 2)
            // Both pages always occupy the taller page's height. The chat is anchored to the
            // bottom, so a shorter page would move the page arrows out from under the finger.
            ZStack(alignment: .top) {
                scenarioPageContent(0) {
                    ForEach(Array(scenarios.enumerated()), id: \.offset) { index, scenario in
                        scenarioRow(title: scenario.0, subtitle: scenario.1, icon: scenario.2, number: index + 1)
                            .accessibilityIdentifier("scenario.\(index)")
                    }
                }
                scenarioPageContent(1) {
                    scenarioRow(title: "Everyday Life", subtitle: "A little more space for the things you love", icon: "sun.max")
                    scenarioRow(title: "Learning & Ideas", subtitle: "Explore a question, a book, or something new", icon: "book")
                    scenarioRow(title: "Something else", subtitle: "I have something else in mind", icon: "bubble.left")
                        .accessibilityIdentifier("scenario.other")
                }
            }
        }.padding(.top, 2)
    }

    private func scenarioPageContent<Rows: View>(_ page: Int, @ViewBuilder rows: () -> Rows) -> some View {
        let visible = scenarioPage == page
        return VStack(alignment: .leading, spacing: 2) { rows() }
            .opacity(visible ? 1 : 0)
            .allowsHitTesting(visible)
            .accessibilityHidden(!visible)
    }

    private func scenarioRow(title: String, subtitle: String, icon: String, number: Int? = nil) -> some View {
        Button { model.chooseScenario(title) } label: {
            HStack(spacing: AppSpace.s3) {
                ScenarioIllustration(symbol: icon).frame(width: 40, height: 40)
                VStack(alignment: .leading, spacing: 3) {
                    Text(title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                    Text(subtitle).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }.multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                if let number {
                    Text(String(format: "%02d", number)).font(AppFont.meta).monospacedDigit()
                        .foregroundStyle(InstantStyle.tertiary).accessibilityHidden(true)
                }
                ImpoIcon("chevron.right", size: 14).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
            }.padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2).frame(minHeight: 60).contentShape(Rectangle())
        }.buttonStyle(RowPressStyle()).disabled(model.isSending)
    }
}

/// UITextView keeps native multiline editing while its Send key submits rather
/// than inserting a newline. Pasted multiline text remains intact.
struct ComposerTextView: UIViewRepresentable {
    @Binding var text: String
    @Binding var focused: Bool
    var identifier = "chat.input"
    var onSend: () -> Void

    func makeUIView(context: Context) -> UITextView {
        let view = UITextView()
        view.delegate = context.coordinator
        view.font = UIFontMetrics(forTextStyle: .subheadline).scaledFont(for: .systemFont(ofSize: AppFont.ui.size))
        view.adjustsFontForContentSizeCategory = true
        view.backgroundColor = .clear
        view.textColor = UIColor(InstantStyle.ink)
        view.tintColor = UIColor(InstantStyle.forest)
        view.textContainerInset = UIEdgeInsets(top: 11, left: 0, bottom: 11, right: 0)
        view.textContainer.lineFragmentPadding = 0
        view.returnKeyType = .send
        view.enablesReturnKeyAutomatically = true
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        view.accessibilityIdentifier = identifier
        view.accessibilityLabel = "Message"
        view.text = text
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        let coordinator = context.coordinator
        coordinator.parent = self
        if text != coordinator.synchronizedText {
            // A screen-owned clear or replacement supersedes native composition.
            // Unmarking may call the delegate with the old text; do not restore it
            // into the binding after an accepted send or account change.
            coordinator.applyingText = true
            view.unmarkText()
            view.text = text
            coordinator.synchronizedText = text
            coordinator.applyingText = false
        } else if view.text != text && view.markedTextRange == nil && !view.isFirstResponder {
            view.text = text
        }
        // Ordinary renders keep the native buffer, marked text and selection.
        if !focused && view.isFirstResponder { view.resignFirstResponder() }
        // Focus requested by the screen, e.g. after choosing a suggestion to edit.
        if focused && !view.isFirstResponder && view.window != nil {
            DispatchQueue.main.async { [weak view, weak coordinator = context.coordinator] in
                if coordinator?.parent.focused == true { view?.becomeFirstResponder() }
            }
        }
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UITextView, context: Context) -> CGSize? {
        let width = proposal.width ?? 240
        let height = uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude)).height
        return CGSize(width: width, height: min(110, max(42, height)))
    }

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    final class Coordinator: NSObject, UITextViewDelegate {
        var parent: ComposerTextView
        var synchronizedText: String
        var applyingText = false
        init(_ parent: ComposerTextView) { self.parent = parent; synchronizedText = parent.text }
        func textViewDidBeginEditing(_ textView: UITextView) { if !parent.focused { parent.focused = true } }
        func textViewDidEndEditing(_ textView: UITextView) { if parent.focused { parent.focused = false } }
        func textViewDidChange(_ textView: UITextView) {
            guard !applyingText else { return }
            synchronizedText = textView.text
            if parent.text != textView.text { parent.text = textView.text }
        }
        func textView(_ textView: UITextView, shouldChangeTextIn range: NSRange, replacementText text: String) -> Bool {
            if text == "\n" { parent.onSend(); return false }
            return true
        }
    }
}

/// Live progress replaces one summary in place; completed replies keep only their content.
struct LiveReplyActivity: View {
    let steps: [StreamStep]
    var fallback = "Thinking…"

    var body: some View {
        let activity = ReplyActivity(steps: steps, fallback: fallback)
        HStack(spacing: AppSpace.s2) {
            Circle().fill(InstantStyle.forest).frame(width: 6, height: 6)
                .accessibilityHidden(true)
            Text(activity.summary).font(AppFont.meta.weight(.medium)).foregroundStyle(InstantStyle.forest)
                .lineLimit(1).truncationMode(.middle)
                .accessibilityIdentifier("reply.activity.summary")
            Spacer(minLength: 0)
        }
        .frame(minHeight: 32)
        .accessibilityElement(children: .combine).accessibilityLabel(activity.summary)
    }
}

struct ReplyActivity: Equatable {
    let summary: String
    let kind: String
    init(steps: [StreamStep], fallback: String = "Thinking…") {
        let current = steps.last(where: { $0.status == "in_progress" }) ?? steps.last
        let label = current?.activitySummary ?? ""
        summary = label.isEmpty ? fallback : label
        kind = current?.kind ?? "reasoning"
    }
}

/// The user's voice message while its transcript is being finalized.
struct TranscribingBubble: View {
    var body: some View {
        HStack {
            Spacer(minLength: 55)
            ImpoLoadingMark(size: 24)
            .padding(.horizontal, 16).padding(.vertical, 15)
            .background(InstantStyle.peach, in: RoundedRectangle(cornerRadius: 16))
            .overlay(RoundedRectangle(cornerRadius: 16).strokeBorder(InstantStyle.border.opacity(0.8), lineWidth: 0.7))
        }
        .frame(maxWidth: .infinity, alignment: .trailing)
        .accessibilityElement().accessibilityLabel("Transcribing your message")
        .accessibilityIdentifier("chat.voice.transcribing")
    }
}
