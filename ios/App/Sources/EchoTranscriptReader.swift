import SwiftUI
import InstantClient

/// Original words have their own reading surface, separate from the generated Note.
struct EchoTranscriptReader: View {
    let model: EchoNotesModel
    let id: String
    @Environment(\.dismiss) private var dismiss
    @Environment(AppModel.self) private var app
    @State private var copied = false
    var body: some View {
        ScrollView {
            // The lazy stack is the scroll view's direct child so a day of speech keeps only the rows near the screen.
            LazyVStack(alignment: .leading, spacing: 0) {
                if let session = model.selectedSession, session.id == id {
                    VStack(alignment: .leading, spacing: AppSpace.s6) {
                        Text(model.selected?.title ?? session.title ?? "Rewind").font(AppFont.h1)
                            .fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
                        EchoPeopleView(model: model)
                        if app.debugMode { Text(session.transcriptionUsage?.displayText ?? "Transcription audio: unavailable for this Rewind.").font(AppFont.meta).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("echo.transcription-usage") }
                        if !(session.failedBatchIds ?? []).isEmpty {
                            Button(model.retryingTranscription ? "Retrying…" : "Retry transcription") { Task { await model.retryTranscription() } }
                                .buttonStyle(SecondaryButtonStyle()).disabled(model.retryingTranscription)
                        }
                    }.padding(.bottom, AppSpace.s6)
                    EchoTranscription(session: session)
                }
                if let error = model.detailError { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).padding(.top, AppSpace.s6) }
            }.frame(maxWidth: 680, alignment: .leading).padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s4).padding(.bottom, AppSpace.s6).frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively).scrollIndicators(.hidden)
        .background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
        .navigationTitle("Transcript").navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden()
        .toolbar {
            ToolbarItem(placement: .topBarLeading) { Button { dismiss() } label: { ImpoIcon("arrow-left", size: 19) }.accessibilityLabel("Back").accessibilityIdentifier("echo.transcript.back") }
            ToolbarItem(placement: .topBarTrailing) {
                if let session = model.selectedSession, session.id == id {
                    Button {
                        UIPasteboard.general.string = RewindReading.plainText(session)
                        copied = true
                    } label: { HStack { ImpoIcon(copied ? "check" : "copy", size: 18); Text(copied ? "Copied" : "Copy") } }.disabled((session.transcription ?? session.live?.transcription ?? []).isEmpty).accessibilityIdentifier("echo.transcript.copy")
                }
            }
        }
        .refreshable { await model.open(id) }
        .accessibilityIdentifier("echo.transcript.reader")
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
    private static func timeSpan(_ startedAt: String, _ endedAt: String?) -> String {
        guard let start = ListeningSegment.parse(startedAt) else { return startedAt }
        let first = start.formatted(date: .omitted, time: .shortened)
        guard let end = endedAt.flatMap(ListeningSegment.parse) else { return first }
        return Calendar.current.isDate(start, inSameDayAs: end) ? "\(first) – \(end.formatted(date: .omitted, time: .shortened))"
            : "\(first) – \(end.formatted(date: .abbreviated, time: .shortened))"
    }
    static func duration(_ start: Date, _ end: Date?) -> String? {
        guard let end, end >= start else { return nil }
        let seconds = Int(end.timeIntervalSince(start)), hours = seconds / 3600, minutes = seconds / 60 % 60
        if hours > 0 { return "\(hours)h" + (minutes > 0 ? " \(minutes)m" : "") }
        if minutes > 0 { return "\(minutes)m" + (seconds % 60 > 0 ? " \(seconds % 60)s" : "") }
        return "\(seconds)s"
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
        if source.isSelf { return "You" }
        guard session.speakers?.status == "done", let speaker = source.speaker, speaker != "S?" else { return "Unknown speaker" }
        if speaker.hasPrefix("S"), Int(speaker.dropFirst()) != nil { return EchoSpeakerDisplay.placeholder(speaker) }
        if let number = Int(speaker.split(separator: ":").last ?? "") { return "Speaker \(number + 1)" }
        return "Speaker \(speaker)"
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
