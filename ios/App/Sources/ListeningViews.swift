import SwiftUI
import InstantClient

struct ListeningIntroduction: View {
    @Environment(ListeningModel.self) private var listening
    var body: some View {
        ScrollView {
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
            EchoLengthPicker()
            Text("Before you start a Rewind of a conversation, let everyone know and get their permission.")
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            Link("Privacy policy", destination: URL(string: "https://impo.ai/privacy/")!)
                .font(AppFont.ui.weight(.medium)).foregroundStyle(InstantStyle.forest).frame(minHeight: 44)
            VStack(spacing: AppSpace.s2) {
                Button { listening.agreeAndStart() } label: { ImpoLabel("Agree and start Rewind", icon: "rewind") }
                    .buttonStyle(PrimaryButtonStyle())
                    .accessibilityLabel("Agree and start Rewind")
                    .accessibilityIdentifier("listening.agree")
                Button("Not now") { listening.showIntroduction = false }
                    .buttonStyle(TextButtonStyle()).accessibilityIdentifier("listening.decline")
            }
        }.padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s8).padding(.bottom, AppSpace.s6).foregroundStyle(InstantStyle.ink)
        }
            .presentationDetents([.large]).presentationDragIndicator(.visible)
            .presentationBackground(InstantStyle.paper)
    }
}

/// The length chosen before a recording. Rewind stops on its own when it passes.
struct EchoLengthPicker: View {
    @Environment(ListeningModel.self) private var listening
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Text("Rewind for").font(AppFont.meta.weight(.semibold))
            // The same choice as a segmented picker, laid out as the mockup's chips.
            ViewThatFits(in: .horizontal) {
                HStack(spacing: AppSpace.s2) { lengthChips }
                VStack(alignment: .leading, spacing: AppSpace.s2) { lengthChips }
            }
            .accessibilityElement(children: .contain).accessibilityLabel("Rewind length")
            .accessibilityIdentifier("listening.length")
            Text(listening.isPro ? "Rewind stops by itself after this long, or earlier when you stop it." : "Rewind stops by itself after an hour, or earlier when you stop it. Impo Pro allows up to 8 hours.")
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
        }
    }
    @ViewBuilder private var lengthChips: some View {
        ForEach(ListeningModel.sessionLengths.filter(listening.allows), id: \.self) { length in
            Button(ListeningModel.lengthLabel(length)) { listening.sessionLength = length }
                .buttonStyle(ChoiceChipStyle(selected: listening.sessionLength == length))
                .fixedSize()
                .accessibilityAddTraits(listening.sessionLength == length ? .isSelected : [])
        }
    }
}

/// Asked once per recording from the Rewind button; each choice starts a session of that length.
struct EchoLengthDialog: ViewModifier {
    @Environment(ListeningModel.self) private var listening
    func body(content: Content) -> some View {
        @Bindable var listening = listening
        content.confirmationDialog("Rewind for", isPresented: $listening.showLengthPicker, titleVisibility: .visible) {
            ForEach(ListeningModel.sessionLengths, id: \.self) { length in
                Button(listening.lengthChoiceLabel(length)) { listening.start(length: length) }
                    .accessibilityIdentifier("listening.length.\(Int(length / 3600))h")
            }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Rewind stops by itself after this long, or earlier when you stop it.") }
    }
}
extension View { func echoLengthDialog() -> some View { modifier(EchoLengthDialog()) } }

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
        } message: { Text("Impo finishes the notes from what it heard so far.") }
    }
}
extension View { func echoStopAlert(enabled: Bool = true) -> some View { modifier(EchoStopAlert(enabled: enabled)) } }

struct FloatingRewind: View {
    @Environment(ListeningModel.self) private var listening
    @Binding var position: CGPoint?
    let openTranscripts: () -> Void
    @GestureState private var drag: CGSize = .zero

    var body: some View {
        if listening.isListening {
            GeometryReader { geometry in
                let size = geometry.size
                let width = min(310, max(0, size.width - 16))
                let origin = position ?? CGPoint(x: size.width - width - 8, y: 64)
                let anchor = bounded(origin, in: size, width: width)
                let current = moved(anchor, by: drag, in: size, width: width)
                HStack(spacing: 4) {
                    ImpoIcon("menu", size: 14)
                        .frame(width: 44, height: 48)
                        .contentShape(Rectangle())
                        .gesture(DragGesture(coordinateSpace: .named("rewindWindow"))
                            .updating($drag) { value, delta, _ in delta = value.translation }
                            .onEnded { position = moved(anchor, by: $0.translation, in: size, width: width) })
                        .accessibilityHidden(true)
                    Button(action: openTranscripts) { recordingLabel }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("listening.open-transcripts")
                        .accessibilityLabel(title)
                        .accessibilityHint("Opens live Rewind notes in Personal")
                        .accessibilityValue(listening.pauseReason ?? listening.activityNotice ?? status)
                    if !listening.isRecording && !starting {
                        Button(listening.isStarting ? "Resuming…" : "Resume") { listening.resume() }
                            .font(AppFont.scaled(13, weight: .medium)).frame(minHeight: 44)
                            .disabled(listening.isStarting).accessibilityIdentifier("listening.resume")
                    }
                    Button { listening.confirmingStop = true } label: {
                        ImpoIcon("square", size: 16).frame(width: 44, height: 44)
                            .background(EchoWaveform.paper, in: Circle()).foregroundStyle(.black)
                    }.accessibilityLabel("Stop Rewind").accessibilityIdentifier("listening.stop")
                }
                .padding(.trailing, 6)
                .frame(width: width, height: Self.height)
                .foregroundStyle(EchoWaveform.paper)
                .background(EchoWaveform.surface, in: RoundedRectangle(cornerRadius: 16))
                .shadow(color: .black.opacity(0.2), radius: 8, y: 3)
                .offset(x: current.x, y: current.y)
            }
            .coordinateSpace(name: "rewindWindow")
            .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        }
    }

    private static let height: CGFloat = 60
    private var starting: Bool { listening.isStarting && listening.pausedAt == nil }
    private var title: String { listening.isRecording || starting ? "Rewind" : "Rewind paused" }
    private var status: String {
        if starting { return "Starting…" }
        if listening.isRecording { return listening.isSpeaking ? "Speech detected" : "Waiting for speech" }
        return "Microphone paused"
    }

    private var recordingLabel: some View {
        HStack(spacing: 6) {
            ImpoFeature.rewind.image.resizable().scaledToFit().padding(3)
                .frame(width: 28, height: 28)
                .background(Color(red: 0xFA / 255, green: 0xF5 / 255, blue: 0xE9 / 255), in: Circle())
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(AppFont.scaled(14, weight: .medium)).lineLimit(1)
                if listening.isRecording, let start = listening.startedAt {
                    Text(start, style: .timer).monospacedDigit()
                } else {
                    Text(listening.pauseReason ?? listening.activityNotice ?? status).lineLimit(1)
                }
            }
            .font(AppFont.scaled(11))
            .layoutPriority(1)
            if listening.isRecording {
                EchoMeterView(meter: listening.meter, isRecording: true, isSpeaking: listening.isSpeaking)
                    .frame(maxWidth: 70).frame(height: 28)
            }
        }
        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        .contentShape(Rectangle())
    }

    private func bounded(_ point: CGPoint, in size: CGSize, width: CGFloat) -> CGPoint {
        CGPoint(x: min(max(point.x, 8), max(8, size.width - width - 8)),
                y: min(max(point.y, 8), max(8, size.height - Self.height - 8)))
    }

    private func moved(_ point: CGPoint, by delta: CGSize, in size: CGSize, width: CGFloat) -> CGPoint {
        bounded(CGPoint(x: point.x + delta.width, y: point.y + delta.height), in: size, width: width)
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
                DatePicker("Rewinds on", selection: $listening.selectedDate, in: ...Date(), displayedComponents: .date)
                    .labelsHidden().frame(maxWidth: .infinity).accessibilityIdentifier("listening.date")
                Button { moveDay(1) } label: { ImpoIcon("chevron.right").frame(width: 44, height: 44) }
                    .disabled(Calendar.current.isDateInToday(listening.selectedDate)).accessibilityLabel("Next day")
            }.instantGlass(cornerRadius: 24)
            if let error = listening.uploadError { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
            if let error = listening.loadError { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
            if !visiblePending.isEmpty {
                ImpoLabel("\(visiblePending.count) \(visiblePending.count == 1 ? "Rewind" : "Rewinds") waiting to upload", icon: "arrow.up.circle")
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("listening.pending")
            }
            if listening.segments.allSatisfy(\.isSilent) {
                VStack(spacing: 14) {
                    ImpoIcon("rewind", size: 38).foregroundStyle(InstantStyle.accent)
                    Text("A place for today's words.").font(AppFont.h1)
                    Text(app.useLiveBackend ? "Tap the center Rewind button to begin. Your transcripts will appear here, in time order." : "Sign in or connect your server in Settings to Rewind and transcribe conversations.")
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
                                Text(segment.transcript.isEmpty ? "No speech was detected." : segment.transcript)
                                    .font(AppFont.body).textSelection(.enabled)
                                    .accessibilityIdentifier("listening.transcript")
                            } else {
                                ImpoLabel(segment.status == "failed" ? "Couldn't transcribe this Rewind" : segment.status == "pending" ? "Queued for transcription…" : "Transcribing…",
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

    private var visiblePending: [PendingRecording] {
        listening.pending.filter { Calendar.current.isDate($0.startedAt, inSameDayAs: listening.selectedDate) }
    }
    private func moveDay(_ offset: Int) {
        if let date = Calendar.current.date(byAdding: .day, value: offset, to: listening.selectedDate) {
            listening.segments = []; listening.selectedDate = min(date, Date())
        }
    }
    private func timeRange(_ segment: ListeningSegment) -> String {
        let formatter = ISO8601DateFormatter(); formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        guard let start = formatter.date(from: segment.startedAt) ?? ISO8601DateFormatter().date(from: segment.startedAt),
              let end = formatter.date(from: segment.endedAt) ?? ISO8601DateFormatter().date(from: segment.endedAt) else { return "Rewind" }
        return start.formatted(date: .omitted, time: .shortened) + " – " + end.formatted(date: .omitted, time: .shortened)
    }
}
