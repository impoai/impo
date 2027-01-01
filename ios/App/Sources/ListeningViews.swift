import SwiftUI
import RewindASR
import InstantClient

struct RewindStartHost: View {
    @Environment(ListeningModel.self) private var listening
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var seeAll: (() -> Void)?
    var body: some View {
        ZStack {
            if listening.showStartPage {
                RewindStartPage(firstTime: !listening.hasConsent, seeAll: seeAll)
                    .transition(reduceMotion ? .opacity : .move(edge: .trailing))
            }
        }
        .animation(.easeOut(duration: 0.2), value: listening.showStartPage)
    }
}

struct RewindMark: View {
    let size: CGFloat

    var body: some View {
        ImpoFeature.rewind.image.resizable().renderingMode(.original).scaledToFit()
            .frame(width: size * 0.78, height: size * 0.78)
            .frame(width: size, height: size).background(InstantStyle.rewindMarkSurface, in: Circle())
            .accessibilityHidden(true)
    }
}

struct RewindIndicator: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let state: ListeningModel.Microphone
    var size: CGFloat = 18

    var body: some View {
        Group {
            switch state {
            case .recording:
                ZStack {
                    if !reduceMotion {
                        Circle().fill(InstantStyle.record)
                            .phaseAnimator([false, true]) { halo, expanded in
                                halo.scaleEffect(expanded ? 1.55 : 1.05).opacity(expanded ? 0.12 : 0.55)
                            } animation: { _ in .easeInOut(duration: 1.35) }
                    }
                    Circle().fill(InstantStyle.record)
                        .overlay(Circle().strokeBorder(InstantStyle.paperElevated, lineWidth: 2))
                }
            case .preparing, .resuming, .saving:
                ProgressView().controlSize(.small)
                    .frame(width: size, height: size).background(InstantStyle.paperElevated, in: Circle())
            case .paused, .interrupted:
                ImpoIcon(state == .paused ? "circle-pause" : "circle-alert", size: size)
                    .foregroundStyle(state == .paused ? InstantStyle.muted : InstantStyle.attention)
                    .background(InstantStyle.paperElevated, in: Circle())
            case .idle:
                EmptyView()
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
        .allowsHitTesting(false)
    }
}

struct RewindStartPage: View {
    @Environment(AppModel.self) private var app
    @Environment(ListeningModel.self) private var listening
    let firstTime: Bool
    var seeAll: (() -> Void)?

    private var startTitle: String { firstTime ? String(localized: "Agree and start Rewind") : String(localized: "Start Rewind") }

    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                BackHeader(title: String(localized: "Start Rewind"), onBack: close)
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s5) {
                        if firstTime { introduction }
                        if let seeAll {
                            Button { close(); seeAll() } label: {
                                ListRowLabel(icon: "list", title: String(localized: "See all Rewinds"))
                            }.buttonStyle(RowPressStyle()).paperSurface().accessibilityIdentifier("rewind.start.seeAll")
                        }
                        if let blocker = listening.startBlocker {
                            VStack(alignment: .leading, spacing: AppSpace.s2) {
                                Text(blocker).font(AppFont.body)
                                if listening.local.restoreFailed {
                                    Button("Retry") { app.configurePersonalRewind(listening) }
                                        .buttonStyle(SecondaryButtonStyle())
                                } else if !listening.local.loaded && app.listeningAuthorizationID != nil {
                                    ProgressView()
                                }
                            }
                        } else {
                            RewindAudioSetting()
                        }
                        if firstTime {
                            VStack(alignment: .leading, spacing: AppSpace.s1) {
                                Text("Before you start a Rewind of a conversation, let everyone know and get their permission.")
                                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                                Link("Privacy policy", destination: URL(string: "https://impo.ai/privacy/")!)
                                    .font(AppFont.ui.weight(.medium)).foregroundStyle(InstantStyle.forest).frame(minHeight: 44)
                            }
                        }
                        VStack(spacing: AppSpace.s2) {
                            Button {
                                listening.startFromPage()
                            } label: {
                                ImpoLabel(startTitle, icon: "rewind")
                            }
                            .buttonStyle(PrimaryButtonStyle())
                            .disabled(listening.startBlocker != nil || listening.isStarting || listening.isListening)
                            .accessibilityLabel(startTitle)
                            .accessibilityIdentifier("listening.agree")
                            Button("Not now", action: close)
                                .buttonStyle(TextButtonStyle()).accessibilityIdentifier("listening.decline")
                        }
                    }.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s6)
                }.scrollIndicators(.hidden)
                    .overlay(alignment: .top) { ScrollTopFade() }
            }.readableColumn()
        }
        .foregroundStyle(InstantStyle.ink)
        .swipeBack { close() }
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(.isModal)
        .accessibilityIdentifier("rewind.start")
    }

    private var introduction: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            ImpoFeature.rewind.image.resizable().scaledToFit().frame(width: 42, height: 42).accessibilityHidden(true)
            Text("Keep the words that matter.").font(AppFont.h1).fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            Text("Tap Rewind to start, and tap again to stop. Rewind continues when you lock your iPhone.")
                .font(AppFont.body).fixedSize(horizontal: false, vertical: true)
        }
    }

    private func close() { listening.closeStartPage() }
}

struct RewindAudioSetting: View {
    var showNotes = true
    @Environment(\.openURL) private var openURL
    @Environment(ListeningModel.self) private var listening
    private var library: RewindLibrary { listening.local }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Text("On this device").font(AppFont.rowTitle).accessibilityAddTraits(.isHeader)
            Text("Record until you stop or storage runs low. Audio stays local unless you sync it. Your paired iPhone transcribes Watch recordings offline.")
                .font(AppFont.bodySmall).fixedSize(horizontal: false, vertical: true)
            if let engine = library.engine {
                let size = engine == .tiny && library.model == .install ? TinySpeech.size(library.language) : nil
                Text(verbatim: [engine.rawValue, size].compactMap { $0 }.joined(separator: " · ")).font(AppFont.meta)
            }
            if library.languages.isEmpty {
                Text(RewindSpeech.name(library.language)).font(AppFont.bodySmall)
            } else {
                Picker("Speech language", selection: Binding(get: { library.language }, set: { library.select($0) })) {
                    if !library.languages.contains(library.language) {
                        Text(RewindSpeech.name(library.language)).tag(library.language)
                    }
                    ForEach(library.languages, id: \.self) { language in
                        Text(RewindSpeech.name(language)).tag(language)
                    }
                }.pickerStyle(.menu).disabled(library.loadingModel)
            }
            Text(library.model.label).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            if library.model == .permission {
                Button("Allow speech recognition") {
                    Task { await RewindSpeech.requestPermission(); library.refreshModel() }
                }.buttonStyle(SecondaryButtonStyle())
            } else if library.model == .denied {
                Button("Open Settings") {
                    if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                }.buttonStyle(SecondaryButtonStyle())
            } else if library.model == .install || library.model == .failed {
                Button("Install speech model") { library.refreshModel(install: true) }.buttonStyle(SecondaryButtonStyle())
            } else if library.model == .downloading || library.model == .checking { ProgressView() }
            if library.engine != .tiny && (library.model == .permission || library.model == .failed)
                && TinySpeech.supports(library.language) {
                Button("Install TinyASR") { library.refreshModel(install: true, tiny: true) }
                    .buttonStyle(SecondaryButtonStyle())
            }
            if showNotes { AutomaticNotesSetting() }
        }
        .padding(AppSpace.s4).paperSurface()
        .onAppear { library.refreshModel() }
    }
}

/// "Stop Rewind?" before any stop from the app; the widget, Live Activity and watch stop at once.
struct EchoStopAlert: ViewModifier {
    @Environment(ListeningModel.self) private var listening
    var enabled: Bool
    func body(content: Content) -> some View {
        content.alert("Stop Rewind?", isPresented: Binding(
            get: { enabled && listening.confirmingStop },
            set: { if enabled { listening.confirmingStop = $0 } }
        )) {
            Button("Stop Rewind", role: .destructive) { listening.stop() }.accessibilityIdentifier("listening.stop.confirm")
            Button("Keep going", role: .cancel) {}
        } message: { Text("Audio and transcripts are saved on this device.") }
    }
}
extension View { func echoStopAlert(enabled: Bool = true) -> some View { modifier(EchoStopAlert(enabled: enabled)) } }

enum RewindWindowMode: String {
    case full, compact

    var height: CGFloat { self == .compact ? 44 : 60 }

    func showsWindow(overGroupList: Bool) -> Bool {
        self == .full || !overGroupList
    }

    func width(in size: CGSize, split: Bool) -> CGFloat {
        min(self == .compact ? 112 : 310, max(0, size.width - leading(in: size, split: split) - 16))
    }

    func bounded(_ point: CGPoint, in size: CGSize, split: Bool, measuredHeight: CGFloat? = nil) -> CGPoint {
        let left = leading(in: size, split: split) + width(in: size, split: split) + 8
        let windowHeight = max(height, measuredHeight ?? height)
        return CGPoint(x: min(max(point.x, left), max(left, size.width - 8)),
                       y: min(max(point.y, 8), max(8, size.height - windowHeight - 8)))
    }

    private func leading(in size: CGSize, split: Bool) -> CGFloat {
        guard self == .compact, split else { return 0 }
        return IPadLayout.railWidth + IPadLayout.listWidth(for: size.width) + 2 * AppLayout.hairline
    }
}

struct FloatingRewind: View {
    @Environment(ListeningModel.self) private var listening
    @AppStorage("impo.echo.windowMode") private var mode = RewindWindowMode.full
    @Binding var position: CGPoint?
    let overGroupList: Bool
    let split: Bool
    let openTranscripts: () -> Void
    @GestureState private var drag: CGSize = .zero
    @State private var fullHeight = RewindWindowMode.full.height

    var body: some View {
        if listening.isListening, mode.showsWindow(overGroupList: overGroupList) {
            GeometryReader { geometry in
                let size = geometry.size
                let width = mode.width(in: size, split: split)
                let top = overGroupList && !split ? StarredGroupsStrip.height + AppSpace.s2 : 64
                let anchor = moved(position ?? CGPoint(x: size.width - 8, y: top), by: .zero, in: size)
                let current = moved(anchor, by: drag, in: size)
                let gesture = DragGesture(coordinateSpace: .named("rewindWindow"))
                    .updating($drag) { value, delta, _ in delta = value.translation }
                    .onEnded { position = moved(anchor, by: $0.translation, in: size) }
                Group {
                    if mode == .compact { compactBar(drag: gesture) }
                    else {
                        fullBar(drag: gesture).frame(minHeight: mode.height)
                            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { fullHeight = $0 }
                    }
                }
                .frame(width: width).fixedSize(horizontal: false, vertical: true)
                .foregroundStyle(EchoWaveform.paper)
                .background(EchoWaveform.surface, in: RoundedRectangle(cornerRadius: mode == .compact ? 22 : 16))
                .shadow(color: .black.opacity(0.2), radius: 8, y: 3)
                .offset(x: current.x - width, y: current.y)
            }
            .coordinateSpace(name: "rewindWindow")
            .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        }
    }

    private func compactBar(drag: some Gesture) -> some View {
        HStack(spacing: AppSpace.s2) {
            RewindIndicator(state: listening.microphone)
            timer.font(AppFont.scaled(14, weight: .semibold)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.65)
        }
        .padding(.horizontal, AppSpace.s2)
        .frame(maxWidth: .infinity, minHeight: 44)
        .contentShape(Capsule())
        .gesture(drag.exclusively(before: TapGesture().onEnded { mode = .full }))
        .accessibilityRepresentation {
            Button("Expand Rewind controls") { mode = .full }
                .accessibilityValue(listening.microphone.label)
                .accessibilityIdentifier("listening.expand")
        }
    }

    private var timer: Text {
        if listening.microphone != .recording { return Text(listening.microphone.label) }
        if let countdown = listening.activeRewind?.countdown { return Text(timerInterval: countdown, countsDown: true) }
        if let startedAt = listening.startedAt { return Text(startedAt, style: .timer) }
        return Text(verbatim: "0:00")
    }

    private func fullBar(drag: some Gesture) -> some View {
        HStack(spacing: 4) {
            ImpoIcon("menu", size: 14)
                .frame(width: 44, height: 48)
                .contentShape(Rectangle())
                .gesture(drag)
                .accessibilityHidden(true)
            Button(action: openTranscripts) { recordingLabel }
                .buttonStyle(.plain)
                .accessibilityIdentifier("listening.open-transcripts")
                .accessibilityLabel(title)
                .accessibilityHint("Open Rewind")
                .accessibilityValue(listening.activeSyncStatus ?? listening.pauseReason ?? listening.activityNotice ?? status)
            if listening.isRecording {
                Button { listening.pauseRecording() } label: {
                    ImpoIcon("pause", size: 23).frame(width: 44, height: 48).contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityLabel("Pause Rewind").accessibilityIdentifier("listening.pause")
            } else if !starting {
                Button(listening.isStarting ? String(localized: "Resuming…") : String(localized: "Resume")) { listening.resume() }
                    .font(AppFont.scaled(13, weight: .medium)).frame(minHeight: 44)
                    .lineLimit(2).minimumScaleFactor(0.8).multilineTextAlignment(.center)
                    .disabled(listening.isStarting).accessibilityIdentifier("listening.resume")
            }
            Button { mode = .compact } label: {
                ImpoIcon("chevron-down", size: 22).frame(width: 44, height: 48).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityLabel("Minimize Rewind controls").accessibilityIdentifier("listening.minimize")
            Button { listening.confirmingStop = true } label: {
                ImpoIcon("square", size: 16).frame(width: 44, height: 44)
                    .background(EchoWaveform.paper, in: Circle()).foregroundStyle(.black)
            }.accessibilityLabel("Stop Rewind").accessibilityIdentifier("listening.stop")
        }
        .padding(.trailing, 6).padding(.vertical, AppSpace.s1)
    }

    private var starting: Bool { listening.isStarting && listening.pausedAt == nil }
    private var title: String { listening.microphone == .recording ? String(localized: "Rewind") : listening.microphone.label }
    private var status: String {
        guard listening.microphone == .recording else { return listening.microphone.label }
        return listening.isSpeaking ? String(localized: "Speech detected") : String(localized: "Waiting for speech")
    }

    private var recordingLabel: some View {
        HStack(spacing: 6) {
            RewindIndicator(state: listening.microphone, size: 19)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(AppFont.scaled(14, weight: .medium)).lineLimit(2).minimumScaleFactor(0.85)
                if let syncStatus = listening.activeSyncStatus {
                    Text(syncStatus).lineLimit(2).minimumScaleFactor(0.85)
                        .accessibilityIdentifier("listening.parts-failing")
                } else if listening.microphone == .recording, let start = listening.startedAt {
                    Text(start, style: .timer).monospacedDigit()
                } else if let reason = listening.pauseReason ?? listening.activityNotice {
                    Text(reason).lineLimit(2).minimumScaleFactor(0.85)
                }
            }
            .font(AppFont.scaled(11))
            .layoutPriority(1)
            if listening.microphone == .recording, listening.activeSyncStatus == nil {
                EchoMeterView(meter: listening.meter, isRecording: true, isSpeaking: listening.isSpeaking)
                    .frame(maxWidth: 70).frame(height: 28)
            }
        }
        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        .contentShape(Rectangle())
    }

    private func moved(_ point: CGPoint, by delta: CGSize, in size: CGSize) -> CGPoint {
        mode.bounded(CGPoint(x: point.x + delta.width, y: point.y + delta.height), in: size, split: split,
                     measuredHeight: mode == .full ? fullHeight : nil)
    }
}

private struct EchoMeterView: View {
    let meter: EchoMeterPresentation
    let isRecording: Bool
    let isSpeaking: Bool
    var body: some View {
        EchoWaveform(levels: meter.levels, isRecording: isRecording, isSpeaking: isSpeaking)
    }
}

struct ListeningTimeline: View {
    @Environment(ListeningModel.self) private var listening
    @Environment(AppModel.self) private var app
    @State private var deleting: ListeningSegment?

    var body: some View {
        @Bindable var listening = listening
        VStack(alignment: .leading, spacing: 18) {
            HStack {
                Button { moveDay(-1) } label: { ImpoIcon("chevron.left").frame(width: 44, height: 44) }
                    .accessibilityLabel("Previous day").accessibilityIdentifier("listening.previous-day")
                DatePicker(String(localized: "Rewinds on"), selection: $listening.selectedDate, in: ...Date(), displayedComponents: .date)
                    .labelsHidden().frame(maxWidth: .infinity).accessibilityIdentifier("listening.date")
                Button { moveDay(1) } label: { ImpoIcon("chevron.right").frame(width: 44, height: 44) }
                    .disabled(Calendar.current.isDateInToday(listening.selectedDate)).accessibilityLabel("Next day")
            }.instantGlass(cornerRadius: 24)
            if let error = listening.loadError { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
            if listening.segments.allSatisfy(\.isSilent) {
                VStack(spacing: 14) {
                    ImpoIcon("rewind", size: 38).foregroundStyle(InstantStyle.accent)
                    Text("A place for today's words.").font(AppFont.h1)
                    Text(app.useLiveBackend ? String(localized: "Tap the center Rewind button to begin. Your transcripts will appear here, in time order.") : String(localized: "Sign in or connect your server in Settings to Rewind and transcribe conversations."))
                        .font(AppFont.ui).foregroundStyle(InstantStyle.muted).multilineTextAlignment(.center)
                    Text("No Rewinds on this day").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }.frame(maxWidth: .infinity).padding(.horizontal, 22).padding(.vertical, 36)
                    .paperSurface(cornerRadius: 20).accessibilityIdentifier("listening.empty")
            } else {
                ForEach(listening.segments.filter { !$0.isSilent }) { segment in
                    HStack(alignment: .top, spacing: 13) {
                        VStack(spacing: 7) {
                            Circle().fill(InstantStyle.accent).frame(width: 8, height: 8)
                            Rectangle().fill(InstantStyle.border).frame(width: 1).frame(maxHeight: .infinity)
                        }.frame(width: 12).padding(.top, 10)
                        VStack(alignment: .leading, spacing: 12) {
                            HStack {
                                Text(timeRange(segment)).font(AppFont.scaled(13, weight: .medium)).monospacedDigit()
                                Spacer()
                                Menu {
                                    Button("Delete Rewind", role: .destructive) { deleting = segment }
                                } label: { ImpoIcon("ellipsis").frame(width: 44, height: 44) }
                                    .accessibilityLabel("Rewind options").accessibilityIdentifier("listening.options.\(segment.id)")
                            }
                            if let place = segment.location?.displayLabel {
                                ImpoLabel(place, icon: "mappin.and.ellipse").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            }
                            if segment.status == "transcribed" {
                                Text(segment.displayTranscript)
                                    .font(AppFont.body).textSelection(.enabled)
                                    .accessibilityIdentifier("listening.transcript")
                            } else {
                                ImpoLabel(segment.status == "failed" ? String(localized: "Couldn't transcribe this Rewind") : segment.status == "pending" ? String(localized: "Queued for transcription…") : String(localized: "Transcribing…"),
                                      icon: segment.status == "failed" ? "exclamationmark.circle" : "clock")
                                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                            }
                        }.padding(.horizontal, 16).padding(.bottom, 18).paperSurface(cornerRadius: 17)
                    }.fixedSize(horizontal: false, vertical: true)
                }
            }
            Text("Rewinds keep your original conversations. Read summaries in Notes.")
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).padding(.horizontal, 4)
        }.foregroundStyle(InstantStyle.ink)
            .onChange(of: listening.selectedDate) { _, _ in listening.segments = [] }
            .task(id: Calendar.current.startOfDay(for: listening.selectedDate)) { await listening.refresh() }
            .confirmationDialog("Delete this Rewind and its transcript?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), titleVisibility: .visible) {
                Button("Delete Rewind", role: .destructive) {
                    if let segment = deleting { Task { await listening.delete(segment) } }
                    deleting = nil
                }
            }
    }

    private func moveDay(_ offset: Int) {
        if let date = Calendar.current.date(byAdding: .day, value: offset, to: listening.selectedDate) {
            listening.segments = []; listening.selectedDate = min(date, Date())
        }
    }
    private func timeRange(_ segment: ListeningSegment) -> String {
        let formatter = ISO8601DateFormatter(); formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        guard let start = formatter.date(from: segment.startedAt) ?? ISO8601DateFormatter().date(from: segment.startedAt),
              let end = formatter.date(from: segment.endedAt) ?? ISO8601DateFormatter().date(from: segment.endedAt) else { return String(localized: "Rewind") }
        return start.formatted(date: .omitted, time: .shortened) + " – " + end.formatted(date: .omitted, time: .shortened)
    }
}
