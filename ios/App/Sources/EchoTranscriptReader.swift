import SwiftUI
import InstantClient

/// Original words have their own reading surface, separate from the generated Note.
struct EchoTranscriptReader: View {
    let model: EchoNotesModel
    let id: String
    var moment: RewindMoment? = nil
    @Environment(\.dismiss) private var dismiss
    @Environment(AppModel.self) private var app
    @Environment(ListeningModel.self) private var listening: ListeningModel?
    @State private var copied = false
    @State private var player = RewindAudioPlayer()
    @State private var layouts = RewindTranscriptLayouts()
    @State private var cued = false
    var body: some View {
        let session = model.selectedSession.flatMap { $0.id == id ? $0 : nil }
        let layout = session.map(layouts.layout)
        ScrollViewReader { proxy in
            ScrollView {
                // The lazy stack is the scroll view's direct child so a day of speech keeps only the rows near the screen.
                LazyVStack(alignment: .leading, spacing: 0) {
                    if let session {
                        VStack(alignment: .leading, spacing: AppSpace.s6) {
                            VStack(alignment: .leading, spacing: AppSpace.s1) {
                                Text(model.selected?.title ?? session.title ?? String(localized: "Rewind")).font(AppFont.h1)
                                    .fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
                                Text(RewindReading.dayAndSpan(session.startedAt, session.endedAt, author: session.author))
                                    .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                                    .accessibilityIdentifier("echo.transcript.when")
                            }
                            EchoPeopleView(model: model)
                            if app.debugMode { Text(session.transcriptionUsage?.displayText ?? String(localized: "Transcription audio: unavailable for this Rewind.")).font(AppFont.meta).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("echo.transcription-usage") }
                            if !session.canPlayAudio, session.audioNotKept {
                                Text("Audio not kept for this Rewind").font(AppFont.meta).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("echo.audio.not-kept")
                            }
                        }.padding(.bottom, AppSpace.s6)
                        EchoTranscription(session: session, paragraphs: layout?.paragraphs, player: player, audible: session.canPlayAudio)
                    } else if model.loadingDetail {
                        RewindLoading(model: model, id: id)
                    }
                    if let error = model.detailError {
                        Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.top, AppSpace.s6)
                        Button("Try again") { Task { await model.open(id) } }.buttonStyle(TextButtonStyle())
                    }
                }.frame(maxWidth: 680, alignment: .leading).padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s4).padding(.bottom, AppSpace.s6).frame(maxWidth: .infinity)
            }
            .onScrollPhaseChange { _, phase in if phase == .interacting { player.stopFollowing() } }
            .background(RewindPlaybackFollower(player: player, proxy: proxy))
        }
        .scrollDismissesKeyboard(.interactively).scrollIndicators(.hidden)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if let session, session.canPlayAudio {
                RewindPlayerDock(player: player, zone: TimeZone(identifier: session.timeZone)) { Task { await model.open(id) } }
            }
        }
        .background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
        .navigationTitle("Transcript").navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden()
        .toolbar {
            ToolbarItem(placement: .topBarLeading) { Button { dismiss() } label: { ImpoIcon("arrow-left", size: 19) }.accessibilityLabel("Back").accessibilityIdentifier("echo.transcript.back") }
            ToolbarItem(placement: .topBarTrailing) {
                if let session {
                    Button {
                        UIPasteboard.general.string = RewindReading.plainText(session)
                        copied = true
                    } label: { HStack { ImpoIcon(copied ? "check" : "copy", size: 18); Text(copied ? String(localized: "Copied") : String(localized: "Copy")) } }.disabled((session.transcription ?? session.live?.transcription ?? []).isEmpty).accessibilityIdentifier("echo.transcript.copy")
                }
            }
        }
        .refreshable { await model.open(id) }
        .task(id: layout?.revision) { prepare(session, layout) }
        .onDisappear { player.close() }
        .accessibilityIdentifier("echo.transcript.reader")
    }

    private func prepare(_ session: EchoSession?, _ layout: RewindTranscriptLayouts.Layout?) {
        guard let session, let layout else { return }
        player.update(times: layout.times)
        if session.canPlayAudio {
            let listening = listening
            player.open(times: layout.times, recording: { listening?.isRecording == true }, load: model.audioLoader(id))
        }
        guard let moment, !cued, !layout.times.isEmpty || session.transcription != nil else { return }
        cued = true
        if session.canPlayAudio { player.play(at: moment.at) } else { player.show(at: moment.at) }
    }
}

@MainActor final class RewindTranscriptLayouts {
    struct Layout {
        let revision: Int
        let paragraphs: [RewindParagraph]
        let times: [RewindParagraphTime]
    }

    private var session: EchoSession?
    private var current = Layout(revision: 0, paragraphs: [], times: [])

    func layout(_ session: EchoSession) -> Layout {
        guard session != self.session else { return current }
        self.session = session
        let paragraphs = RewindReading.paragraphs(session)
        current = Layout(revision: current.revision + 1, paragraphs: paragraphs,
                         times: RewindParagraphTime.times(paragraphs, sources: session.transcription ?? session.live?.transcription ?? []))
        return current
    }
}

private struct RewindPlaybackFollower: View {
    let player: RewindAudioPlayer
    let proxy: ScrollViewProxy
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        Color.clear.frame(width: 0, height: 0).accessibilityHidden(true)
            .onChange(of: player.paragraphID) { _, id in if player.following { show(id) } }
            .onChange(of: player.following) { _, following in if following { show(player.paragraphID) } }
    }

    private func show(_ id: String?) {
        guard let id else { return }
        if reduceMotion { proxy.scrollTo(id, anchor: .center) } else { withAnimation(.easeInOut(duration: 0.3)) { proxy.scrollTo(id, anchor: .center) } }
    }
}

private struct RewindPlayerDock: View {
    let player: RewindAudioPlayer
    let zone: TimeZone?
    let lost: () -> Void

    var body: some View {
        Group {
            if player.phase != .unavailable { RewindPlayerBar(player: player, zone: zone) }
        }
        .onChange(of: player.phase) { _, phase in if phase == .unavailable { lost() } }
    }
}

struct RewindParagraphRow: View, Equatable {
    let paragraph: RewindParagraph
    let speaker: String?
    let player: RewindAudioPlayer?
    let audible: Bool

    nonisolated static func == (a: Self, b: Self) -> Bool {
        a.paragraph.id == b.paragraph.id && a.paragraph.text == b.paragraph.text && a.speaker == b.speaker && a.player === b.player && a.audible == b.audible
    }

    var body: some View {
        let current = player?.paragraphID == paragraph.id
        let content = VStack(alignment: .leading, spacing: AppSpace.s2) {
            if let speaker { EchoSpeakerBadge(label: speaker) }
            Text(paragraph.text).font(AppFont.body).lineSpacing(9).fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, AppSpace.s3).padding(.vertical, AppSpace.s2)
        .background(current ? InstantStyle.accentMuted : .clear, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
        .padding(.horizontal, -AppSpace.s3).padding(.top, -AppSpace.s2).padding(.bottom, AppSpace.s5 - AppSpace.s2)
        .accessibilityIdentifier("echo.transcription.\(paragraph.id)")
        if let player, audible {
            content.contentShape(Rectangle())
                .onTapGesture { player.play(paragraph: paragraph.id) }
                .accessibilityAddTraits(current ? [.isSelected] : [])
                .accessibilityAction(named: "Play from here") { player.play(paragraph: paragraph.id) }
        } else {
            content.accessibilityAddTraits(current ? [.isSelected] : [])
        }
    }
}


/// Presentation only: keep original words, existing paragraph breaks and changes of speaker.
struct RewindParagraph: Identifiable {
    let id: String
    var text: String
    let source: EchoNoteSource
    var sourceIDs: [String]
    let showSpeaker: Bool
}

enum RewindReading {
    /// A Rewind's list row: start time, length and, for someone else's Family Rewind, who recorded it.
    static func caption(_ session: EchoSession) -> String {
        [ListeningSegment.parse(session.startedAt)?.formatted(date: .omitted, time: .shortened) ?? session.startedAt,
         duration(session.startedAt, session.endedAt), FamilyText.recordedBy(session.author)].compactMap { $0 }.joined(separator: " · ")
    }
    /// A Rewind's detail header line: the time span and the same recorder label as its list row.
    static func span(_ startedAt: String, _ endedAt: String?, author: MessageAuthor?) -> String {
        [timeSpan(startedAt, endedAt), FamilyText.recordedBy(author)].compactMap { $0 }.joined(separator: " · ")
    }
    static func dayAndSpan(_ startedAt: String, _ endedAt: String?, author: MessageAuthor?) -> String {
        let day = ListeningSegment.parse(startedAt)?.formatted(.dateTime.month(.wide).day())
        return [day, span(startedAt, endedAt, author: author)].compactMap { $0 }.joined(separator: " · ")
    }
    private static func timeSpan(_ startedAt: String, _ endedAt: String?) -> String {
        guard let start = ListeningSegment.parse(startedAt) else { return startedAt }
        let first = start.formatted(date: .omitted, time: .shortened)
        guard let end = endedAt.flatMap(ListeningSegment.parse) else { return first }
        return Calendar.current.isDate(start, inSameDayAs: end) ? "\(first) – \(end.formatted(date: .omitted, time: .shortened))"
            : "\(first) – \(end.formatted(date: .abbreviated, time: .shortened))"
    }
    static func duration(_ start: Date, _ end: Date?, locale: Locale = Locale(identifier: InterfaceLanguage.current)) -> String? {
        guard let end, end >= start else { return nil }
        let seconds = Int(end.timeIntervalSince(start))
        if seconds >= 3600 {
            return Duration.seconds(seconds / 60 * 60).formatted(.units(allowed: [.hours, .minutes], width: .abbreviated).locale(locale))
        }
        return Duration.seconds(seconds).formatted(.units(allowed: [.minutes, .seconds], width: .abbreviated).locale(locale))
    }
    static func duration(_ start: String, _ end: String?) -> String? {
        guard let start = ListeningSegment.parse(start) else { return nil }
        return duration(start, end.flatMap(ListeningSegment.parse))
    }
    private static func blocks(_ text: String) -> [String] {
        var result: [String] = []
        var rest = text.trimmingCharacters(in: .whitespacesAndNewlines)
        while rest.count > 320 {
            let chars = Array(rest)
            var split: Int?
            for i in 0..<min(320, chars.count) {
                if chars[i].isWhitespace || "。！？；;".contains(chars[i]) || (".!?".contains(chars[i]) && (i + 1 == chars.count || chars[i + 1].isWhitespace || "”’\"')".contains(chars[i + 1]))) { split = i + 1 }
            }
            guard let split else { break }
            result.append(String(chars.prefix(split)).trimmingCharacters(in: .whitespacesAndNewlines))
            rest = String(chars.dropFirst(split)).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        if !rest.isEmpty { result.append(rest) }
        return result.filter { !$0.isEmpty }
    }
    private static func cjk(_ character: Character?) -> Bool {
        guard let character else { return false }
        return character.unicodeScalars.contains { (0x3400...0x9fff).contains($0.value) || (0x3040...0x30ff).contains($0.value) || (0x20000...0x323af).contains($0.value) || "，。！？；：、".unicodeScalars.contains($0) }
    }
    static func paragraphs(_ session: EchoSession) -> [RewindParagraph] {
        let sources = session.transcription ?? session.live?.transcription ?? []
        let done = session.speakers?.status == "done"
        func key(_ s: EchoNoteSource) -> String { "\(done ? "" : s.recordingId):\(s.speaker ?? "unknown"):\(s.isSelf):\(s.speakerName ?? "")" }
        let known = sources.filter { $0.isSelf || $0.speakerName != nil || (done && $0.speaker != nil && $0.speaker != "S?") }
        let showSpeakers = Set(known.map(key)).count > 1 || (!known.isEmpty && known.count < sources.count)
        var result: [RewindParagraph] = []
        var previous: EchoNoteSource?
        var previousKey: String?
        for source in sources {
            let identity = key(source)
            let gap = previous.flatMap { ListeningSegment.parse($0.endedAt) }.flatMap { end in ListeningSegment.parse(source.startedAt).map { $0.timeIntervalSince(end) } }
            var canJoin = previousKey == identity && gap != nil && gap! <= 20
            var part = 0
            let explicit = source.text.components(separatedBy: try! NSRegularExpression(pattern: "\\n\\s*\\n"))
            for (index, block) in explicit.enumerated() {
                if index > 0 { canJoin = false }
                for text in blocks(block) {
                    let separator = cjk(result.last?.text.last) && cjk(text.first) ? "" : " "
                    if canJoin, let last = result.last, last.text.count + separator.count + text.count <= 320 {
                        result[result.count - 1].text += separator + text
                        if !last.sourceIDs.contains(source.id) { result[result.count - 1].sourceIDs.append(source.id) }
                    } else {
                        result.append(RewindParagraph(id: "\(source.id):\(part)", text: text, source: source, sourceIDs: [source.id], showSpeaker: showSpeakers && previousKey != identity)); part += 1
                    }
                    previousKey = identity; canJoin = true
                }
            }
            if !source.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { previous = source }
        }
        return result
    }
    static func speaker(_ source: EchoNoteSource, _ session: EchoSession) -> String {
        if let name = source.speakerName { return name }
        if source.isSelf { return String(localized: "You") }
        guard session.speakers?.status == "done", let speaker = source.speaker, speaker != "S?" else { return String(localized: "Unknown speaker") }
        if speaker.hasPrefix("S"), Int(speaker.dropFirst()) != nil { return EchoSpeakerDisplay.placeholder(speaker) }
        if let number = Int(speaker.split(separator: ":").last ?? "") { return String(localized: "Speaker \(String(describing: number + 1))") }
        return String(localized: "Speaker \(speaker)")
    }
    static func plainText(_ session: EchoSession) -> String {
        paragraphs(session).map { ($0.showSpeaker ? speaker($0.source, session) + ":\n" : "") + $0.text }.joined(separator: "\n\n")
    }
}

private extension String {
    func components(separatedBy regex: NSRegularExpression) -> [String] {
        let range = NSRange(startIndex..., in: self)
        var cursor = startIndex
        var pieces: [String] = []
        for match in regex.matches(in: self, range: range) {
            guard let part = Range(match.range, in: self) else { continue }
            pieces.append(String(self[cursor..<part.lowerBound])); cursor = part.upperBound
        }
        pieces.append(String(self[cursor...])); return pieces
    }
}
