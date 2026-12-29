import SwiftUI
import InstantClient

struct RewindStartHost: View {
    @Environment(ListeningModel.self) private var listening
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var seeAll: (() -> Void)?
    var body: some View {
        ZStack {
            if listening.showStartPage {
                RewindStartPage(firstTime: !listening.hasConsent, defaults: listening.startDefaults, seeAll: seeAll)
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

struct RewindStartPage: View {
    @Environment(ListeningModel.self) private var listening
    @State private var firstTime: Bool
    @State private var length: TimeInterval
    @State private var audio: RewindAudioChoice
    @State private var lengthTouched = false
    @State private var audioTouched = false
    @State private var refreshedAudio = false
    private let seeAll: (() -> Void)?

    init(firstTime: Bool, defaults: (length: TimeInterval, audio: RewindAudioChoice), seeAll: (() -> Void)? = nil) {
        self.seeAll = seeAll
        _firstTime = State(initialValue: firstTime)
        _length = State(initialValue: defaults.length)
        _audio = State(initialValue: defaults.audio)
    }

    private var startTitle: String { firstTime ? String(localized: "Agree and start Rewind") : String(localized: "Start Rewind") }

    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                BackHeader(title: String(localized: "Start Rewind"), onBack: close)
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s5) {
                        if firstTime { introduction }
                        else if let seeAll {
                            Button { close(); seeAll() } label: {
                                ListRowLabel(icon: "list", title: String(localized: "See all Rewinds"))
                            }.buttonStyle(RowPressStyle()).paperSurface().accessibilityIdentifier("rewind.start.seeAll")
                        }
                        EchoLengthPicker(length: Binding(get: { length }, set: { length = $0; lengthTouched = true }))
                        VStack(alignment: .leading, spacing: AppSpace.s3) {
                            Text("Audio").font(AppFont.meta.weight(.semibold)).accessibilityAddTraits(.isHeader)
                            RewindAudioOptions(selected: audio, saving: nil, identifier: "rewind.audio") { choice in
                                audio = choice; audioTouched = true
                            }
                            Text(RewindAudioText.explanation).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                .fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("rewind.audio.explanation")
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
                                listening.startFromPage(length: length, audio: audio, confirmAudio: !refreshedAudio)
                            } label: {
                                ImpoLabel(startTitle, icon: "rewind")
                            }
                            .buttonStyle(PrimaryButtonStyle())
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
        .task {
            refreshedAudio = await listening.refreshAudioChoice()
            if !audioTouched { audio = listening.startDefaults.audio }
        }
        .onChange(of: listening.isPro) { _, _ in
            if !listening.allows(length) { length = ListeningModel.freeMaxLength }
            else if !lengthTouched { length = listening.startDefaults.length }
        }
    }

    private var introduction: some View {
        VStack(alignment: .leading, spacing: AppSpace.s5) {
            ImpoFeature.rewind.image.resizable().scaledToFit().frame(width: 42, height: 42).accessibilityHidden(true)
            Text("Keep the words that matter.").font(AppFont.h1).fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            Text("Tap Rewind to start, and tap again to stop. Rewind continues when you lock your iPhone.")
                .font(AppFont.body).fixedSize(horizontal: false, vertical: true)
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                ImpoIcon("shield-check", size: 20).foregroundStyle(InstantStyle.iconStrong).accessibilityHidden(true)
                Text("Audio is saved on your iPhone while Rewind is on and syncs to Impo for transcription, then your agent prepares a summary. Open Rewinds to read the summary and full transcription.")
                    .font(AppFont.body).lineSpacing(5).fixedSize(horizontal: false, vertical: true)
            }.padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading).paperSurface()
        }
    }

    private func close() { listening.closeStartPage() }
}

struct RewindAudioSetting: View {
    @Environment(ListeningModel.self) private var listening
    @State private var error: String?

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Text(RewindAudioText.setting).font(AppFont.rowTitle).accessibilityAddTraits(.isHeader)
            RewindAudioOptions(selected: listening.audioChoice, saving: listening.savingAudioChoice, identifier: "settings.rewindAudio", choose: save)
            if let error {
                Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.destructive).fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("settings.rewindAudio.error")
            }
            Text(RewindAudioText.footnote).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("settings.rewindAudio.note")
        }
        .task { await listening.refreshAudioChoice() }
    }

    private func save(_ choice: RewindAudioChoice) {
        guard choice != listening.audioChoice else { return }
        error = nil
        Task { if await !listening.saveAudioChoice(choice) { error = RewindCopy.audioChoiceNotSaved } }
    }
}

struct RewindAudioOptions: View {
    let selected: RewindAudioChoice?
    let saving: RewindAudioChoice?
    let identifier: String
    let choose: (RewindAudioChoice) -> Void
    @ScaledMetric(relativeTo: .body) private var checkSize: CGFloat = 18

    var body: some View {
        VStack(spacing: 0) {
            ForEach(RewindAudioChoice.allCases, id: \.self) { choice in
                if choice != RewindAudioChoice.allCases.first { Rectangle().fill(InstantStyle.border).frame(height: 1).accessibilityHidden(true) }
                Button { choose(choice) } label: {
                    HStack(spacing: AppSpace.s3) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(RewindAudioText.label(choice)).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                            Text(RewindAudioText.detail(choice)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                .multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
                        }.frame(maxWidth: .infinity, alignment: .leading)
                        if saving == choice { ProgressView().controlSize(.small) }
                        else if selected == choice { ImpoIcon("checkmark", size: checkSize).foregroundStyle(InstantStyle.forest).accessibilityHidden(true) }
                    }.padding(.vertical, AppSpace.s3).frame(minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected == choice ? .isSelected : [])
                .accessibilityIdentifier("\(identifier).\(choice.rawValue)")
            }
        }.padding(.horizontal, AppSpace.s5).paperSurface().disabled(saving != nil)
    }
}

enum RewindAudioText {
    static let explanation = String(localized: "Each Rewind becomes a transcript and a note. If you keep the audio, you can play it back with the transcript and jump to any line. You can change this later in Settings.")
    static let setting = String(localized: "Rewind audio")
    static let footnote = String(localized: "Applies to new Rewinds. Rewinds you already recorded keep their audio until you delete them or your account.")

    static func label(_ choice: RewindAudioChoice) -> String {
        switch choice {
        case .keep: String(localized: "Keep audio")
        case .delete: String(localized: "Transcript only")
        }
    }

    static func detail(_ choice: RewindAudioChoice) -> String {
        switch choice {
        case .keep: String(localized: "Play it back with the transcript")
        case .delete: String(localized: "Audio is deleted once the transcript and note are done")
        }
    }
}

/// The length chosen before a recording. Rewind stops on its own when it passes.
struct EchoLengthPicker: View {
    @Environment(ListeningModel.self) private var listening
    @Binding var length: TimeInterval
    var body: some View {
        let lengths = ListeningModel.sessionLengths
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Text("Rewind for").font(AppFont.meta.weight(.semibold)).accessibilityAddTraits(.isHeader)
            // The same choice as a segmented picker, laid out as the mockup's chips.
            ViewThatFits(in: .horizontal) {
                HStack(spacing: AppSpace.s2) { chips(lengths[...]) }
                VStack(alignment: .leading, spacing: AppSpace.s2) {
                    HStack(spacing: AppSpace.s2) { chips(lengths.prefix(2)) }
                    HStack(spacing: AppSpace.s2) { chips(lengths.dropFirst(2)) }
                }
                VStack(alignment: .leading, spacing: AppSpace.s2) { chips(lengths[...]) }
            }
            .accessibilityElement(children: .contain).accessibilityLabel("Rewind length")
            .accessibilityIdentifier("listening.length")
            Text(listening.isPro ? String(localized: "Rewind stops by itself after this long, or earlier when you stop it.") : String(localized: "Rewind stops by itself after an hour, or earlier when you stop it. Impo Pro allows up to 8 hours."))
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
        }
    }
    private func chips(_ options: ArraySlice<TimeInterval>) -> some View {
        ForEach(options, id: \.self) { option in
            Button(listening.lengthChoiceLabel(option)) {
                if listening.allows(option) { length = option } else { listening.paywallRequested = true }
            }
            .buttonStyle(ChoiceChipStyle(selected: length == option))
            .fixedSize()
            .accessibilityAddTraits(length == option ? .isSelected : [])
            .accessibilityIdentifier("listening.length.\(Int(option / 3600))h")
        }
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
        } message: { Text(listening.activeSyncStatus != nil ? RewindCopy.stopWhileWaiting : String(localized: "Impo finishes the notes from what it heard so far.")) }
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
                let anchor = moved(position ?? CGPoint(x: size.width - 8, y: 64), by: .zero, in: size)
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
            Circle().fill(InstantStyle.record).frame(width: 8, height: 8).accessibilityHidden(true)
            timer.font(AppFont.scaled(14, weight: .semibold)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.65)
        }
        .padding(.horizontal, AppSpace.s2)
        .frame(maxWidth: .infinity, minHeight: 44)
        .contentShape(Capsule())
        .gesture(drag.exclusively(before: TapGesture().onEnded { mode = .full }))
        .accessibilityRepresentation {
            Button("Expand Rewind controls") { mode = .full }
                .accessibilityValue(timer)
                .accessibilityIdentifier("listening.expand")
        }
    }

    private var timer: Text {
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
                .accessibilityHint("Opens live Rewind notes in Personal")
                .accessibilityValue(listening.activeSyncStatus ?? listening.pauseReason ?? listening.activityNotice ?? status)
            if listening.isRecording {
                Button { listening.pauseRecording() } label: {
                    ImpoIcon("pause", size: 16).frame(width: 44, height: 44).contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityLabel("Pause Rewind").accessibilityIdentifier("listening.pause")
            } else if !starting {
                Button(listening.isStarting ? String(localized: "Resuming…") : String(localized: "Resume")) { listening.resume() }
                    .font(AppFont.scaled(13, weight: .medium)).frame(minHeight: 44)
                    .lineLimit(2).minimumScaleFactor(0.8).multilineTextAlignment(.center)
                    .disabled(listening.isStarting).accessibilityIdentifier("listening.resume")
            }
            Button { mode = .compact } label: {
                ImpoIcon("chevron-down", size: 16).frame(width: 44, height: 44).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityLabel("Minimize Rewind controls").accessibilityIdentifier("listening.minimize")
            Button { listening.confirmingStop = true } label: {
                ImpoIcon("square", size: 16).frame(width: 44, height: 44)
                    .background(EchoWaveform.paper, in: Circle()).foregroundStyle(.black)
            }.accessibilityLabel("Stop Rewind").accessibilityIdentifier("listening.stop")
        }
        .padding(.trailing, 6).padding(.vertical, AppSpace.s1)
    }

    private var starting: Bool { listening.isStarting && listening.pausedAt == nil }
    private var title: String { listening.isRecording || starting ? String(localized: "Rewind") : String(localized: "Rewind paused") }
    private var status: String {
        if starting { return String(localized: "Starting…") }
        if listening.isRecording { return listening.isSpeaking ? String(localized: "Speech detected") : String(localized: "Waiting for speech") }
        return String(localized: "Microphone paused")
    }

    private var recordingLabel: some View {
        HStack(spacing: 6) {
            ImpoFeature.rewind.image.resizable().scaledToFit().padding(3)
                .frame(width: 28, height: 28)
                .background(Color(red: 0xFA / 255, green: 0xF5 / 255, blue: 0xE9 / 255), in: Circle())
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(AppFont.scaled(14, weight: .medium)).lineLimit(2).minimumScaleFactor(0.85)
                if let syncStatus = listening.activeSyncStatus {
                    Text(syncStatus).lineLimit(2).minimumScaleFactor(0.85)
                        .accessibilityIdentifier("listening.parts-failing")
                } else if listening.isRecording, let start = listening.startedAt {
                    Text(start, style: .timer).monospacedDigit()
                } else {
                    Text(listening.pauseReason ?? listening.activityNotice ?? status).lineLimit(2).minimumScaleFactor(0.85)
                }
            }
            .font(AppFont.scaled(11))
            .layoutPriority(1)
            if listening.isRecording, listening.activeSyncStatus == nil {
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
                                Text(segment.transcript.isEmpty ? String(localized: "No speech was detected.") : segment.transcript)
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
