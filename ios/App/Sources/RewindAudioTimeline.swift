import Foundation
import InstantClient

struct RewindAudioTimeline: Equatable {
    struct Position: Equatable {
        let segment: Int
        let offset: TimeInterval
    }

    let segments: [RewindAudioSegment]
    let starts: [TimeInterval]
    let duration: TimeInterval

    static let empty = RewindAudioTimeline([])

    init(_ segments: [RewindAudioSegment]) {
        var kept: [RewindAudioSegment] = [], starts: [TimeInterval] = [], total: TimeInterval = 0
        for segment in segments where segment.endedAt > segment.startedAt {
            kept.append(segment); starts.append(total); total += segment.endedAt.timeIntervalSince(segment.startedAt)
        }
        self.segments = kept; self.starts = starts; duration = total
    }

    var isEmpty: Bool { segments.isEmpty }

    func length(_ segment: Int) -> TimeInterval {
        segments.indices.contains(segment) ? segments[segment].endedAt.timeIntervalSince(segments[segment].startedAt) : 0
    }

    func elapsed(at position: Position) -> TimeInterval {
        guard segments.indices.contains(position.segment) else { return position.segment < 0 ? 0 : duration }
        return starts[position.segment] + min(max(position.offset, 0), length(position.segment))
    }

    func date(at position: Position) -> Date? {
        guard segments.indices.contains(position.segment) else { return nil }
        return segments[position.segment].startedAt.addingTimeInterval(min(max(position.offset, 0), length(position.segment)))
    }

    func date(elapsed: TimeInterval) -> Date? { position(elapsed: elapsed).flatMap(date(at:)) }

    func position(elapsed: TimeInterval) -> Position? {
        guard !segments.isEmpty else { return nil }
        let target = min(max(elapsed, 0), duration)
        let index = starts.lastIndex { $0 <= target } ?? 0
        return Position(segment: index, offset: target - starts[index])
    }

    func position(at date: Date) -> Position? {
        if let index = segments.firstIndex(where: { date >= $0.startedAt && date < $0.endedAt }) {
            return Position(segment: index, offset: date.timeIntervalSince(segments[index].startedAt))
        }
        return segments.firstIndex { $0.startedAt > date }.map { Position(segment: $0, offset: 0) }
    }

    func position(recording: String) -> Position? {
        segments.firstIndex { $0.recordingId == recording }.map { Position(segment: $0, offset: 0) }
    }

    func position(for paragraph: RewindParagraphTime) -> Position? {
        (paragraph.exact ? nil : position(recording: paragraph.recordingId)) ?? position(at: paragraph.start)
    }
}

struct RewindParagraphTime: Equatable, Identifiable {
    let id: String
    let start: Date
    let end: Date
    let recordingId: String
    let exact: Bool
    let weight: Int

    static func times(_ paragraphs: [RewindParagraph], sources: [EchoNoteSource]) -> [RewindParagraphTime] {
        var ends: [String: Date] = [:]
        for source in sources { if let end = ServerDate.parse(source.endedAt) { ends[source.id] = end } }
        return paragraphs.compactMap { paragraph in
            guard let start = ServerDate.parse(paragraph.source.startedAt) else { return nil }
            let end = paragraph.sourceIDs.compactMap { ends[$0] }.max() ?? start
            return RewindParagraphTime(id: paragraph.id, start: start, end: max(start, end), recordingId: paragraph.source.recordingId,
                                       exact: paragraph.source.timePrecision != "recording", weight: max(1, paragraph.text.count))
        }
    }

    static func current(_ times: [RewindParagraphTime], at date: Date, chosen: String? = nil) -> String? {
        guard let found = index(times, at: date) else { return nil }
        if let chosen, let kept = times.firstIndex(where: { $0.id == chosen }), found <= kept,
           times[kept].start <= date, date < times[kept].end { return chosen }
        return times[found].id
    }

    static func nearest(_ times: [RewindParagraphTime], to date: Date) -> String? {
        current(times, at: date) ?? times.first?.id
    }

    private static func index(_ times: [RewindParagraphTime], at date: Date) -> Int? {
        var group: [Int] = []
        for (index, time) in times.enumerated() where time.start <= date && date < time.end {
            if let first = group.first, time.start < times[first].start { continue }
            if let first = group.first, time.start > times[first].start { group = [] }
            group.append(index)
        }
        guard let first = group.first else { return times.lastIndex { $0.start <= date } }
        guard group.count > 1, let end = group.map({ times[$0].end }).max(), end > times[first].start else { return first }
        let passed = date.timeIntervalSince(times[first].start) / end.timeIntervalSince(times[first].start)
        let total = Double(group.reduce(0) { $0 + times[$1].weight })
        var read = 0.0
        for index in group {
            read += Double(times[index].weight)
            if read / total > passed { return index }
        }
        return group.last
    }
}
