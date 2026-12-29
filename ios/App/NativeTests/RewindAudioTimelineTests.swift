import XCTest
import InstantClient
@testable import Instant

final class RewindAudioTimelineTests: XCTestCase {
    private typealias Position = RewindAudioTimeline.Position

    private static func time(_ clock: String) -> Date { ServerDate.parse("2026-12-01T\(clock)Z")! }

    private static func segment(_ id: String, _ start: String, _ end: String, recording: String = "part-1") -> RewindAudioSegment {
        RewindAudioSegment(id: id, recordingId: recording, startedAt: time(start), endedAt: time(end), mimeType: "audio/mp4",
                           url: URL(string: "https://api.test/api/v1/listening/audio/\(id)")!)
    }

    private let timeline = RewindAudioTimeline([
        segment("a", "10:00:00", "10:00:10"),
        segment("b", "10:00:30", "10:00:50"),
        segment("c", "10:05:00", "10:05:05", recording: "part-2")
    ])

    func testSegmentsPlayBackToBack() {
        XCTAssertEqual(timeline.duration, 35)
        XCTAssertEqual(timeline.starts, [0, 10, 30])
        XCTAssertEqual(timeline.position(elapsed: 0), Position(segment: 0, offset: 0))
        XCTAssertEqual(timeline.position(elapsed: 9.5), Position(segment: 0, offset: 9.5))
        XCTAssertEqual(timeline.position(elapsed: 10), Position(segment: 1, offset: 0))
        XCTAssertEqual(timeline.position(elapsed: 12), Position(segment: 1, offset: 2))
        XCTAssertEqual(timeline.position(elapsed: 35), Position(segment: 2, offset: 5))
        XCTAssertEqual(timeline.position(elapsed: -4), Position(segment: 0, offset: 0))
        XCTAssertEqual(timeline.position(elapsed: 99), Position(segment: 2, offset: 5))
        XCTAssertEqual(timeline.elapsed(at: Position(segment: 1, offset: 2)), 12)
        XCTAssertEqual(timeline.elapsed(at: Position(segment: 3, offset: 0)), 35)
        XCTAssertNil(RewindAudioTimeline.empty.position(elapsed: 0))
        XCTAssertEqual(RewindAudioTimeline.empty.duration, 0)
    }

    func testAPositionReadsAsItsCaptureTimeAndNeverSpillsIntoTheNextSegment() {
        XCTAssertEqual(timeline.date(at: Position(segment: 1, offset: 2)), Self.time("10:00:32"))
        XCTAssertEqual(timeline.date(at: Position(segment: 1, offset: 20.4)), Self.time("10:00:50"))
        XCTAssertEqual(timeline.elapsed(at: Position(segment: 1, offset: 20.4)), 30)
        XCTAssertEqual(timeline.date(at: Position(segment: 0, offset: -1)), Self.time("10:00:00"))
        XCTAssertEqual(timeline.date(elapsed: 31), Self.time("10:05:01"))
        XCTAssertNil(timeline.date(at: Position(segment: 3, offset: 0)))
    }

    func testSeekingToACaptureTime() {
        XCTAssertEqual(timeline.position(at: Self.time("10:00:35")), Position(segment: 1, offset: 5))
        XCTAssertEqual(timeline.position(at: Self.time("10:00:00")), Position(segment: 0, offset: 0))
        XCTAssertEqual(timeline.position(at: Self.time("10:00:15")), Position(segment: 1, offset: 0), "a time in removed silence starts the next segment")
        XCTAssertEqual(timeline.position(at: Self.time("10:00:10")), Position(segment: 1, offset: 0), "a segment's end belongs to the gap after it")
        XCTAssertEqual(timeline.position(at: Self.time("09:00:00")), Position(segment: 0, offset: 0))
        XCTAssertNil(timeline.position(at: Self.time("10:05:05")))
        XCTAssertNil(timeline.position(at: Self.time("11:00:00")))
    }

    func testSegmentsWithoutLengthAreLeftOut() {
        let timeline = RewindAudioTimeline([
            Self.segment("empty", "10:00:00", "10:00:00"),
            Self.segment("a", "10:00:01", "10:00:04"),
            Self.segment("reversed", "10:00:09", "10:00:05")
        ])
        XCTAssertEqual(timeline.segments.map(\.id), ["a"])
        XCTAssertEqual(timeline.duration, 3)
    }

    func testAParagraphWithOnlyItsPartsRangeSeeksToThatPartsFirstSegment() {
        let exact = RewindParagraphTime(id: "p", start: Self.time("10:00:35"), end: Self.time("10:00:40"), recordingId: "part-1", exact: true, weight: 10)
        XCTAssertEqual(timeline.position(for: exact), Position(segment: 1, offset: 5))
        let whole = RewindParagraphTime(id: "q", start: Self.time("10:04:00"), end: Self.time("10:06:00"), recordingId: "part-2", exact: false, weight: 10)
        XCTAssertEqual(timeline.position(for: whole), Position(segment: 2, offset: 0))
        let gone = RewindParagraphTime(id: "r", start: Self.time("10:00:31"), end: Self.time("10:06:00"), recordingId: "part-9", exact: false, weight: 10)
        XCTAssertEqual(timeline.position(for: gone), Position(segment: 1, offset: 1), "a part without audio falls back to the time")
        let late = RewindParagraphTime(id: "s", start: Self.time("10:30:00"), end: Self.time("10:31:00"), recordingId: "part-9", exact: true, weight: 10)
        XCTAssertNil(timeline.position(for: late))
    }

    func testTheCurrentParagraphSpansTheTimeOrStartedLastBeforeIt() {
        let times = [
            RewindParagraphTime(id: "one", start: Self.time("10:00:00"), end: Self.time("10:00:08"), recordingId: "part-1", exact: true, weight: 40),
            RewindParagraphTime(id: "two", start: Self.time("10:00:30"), end: Self.time("10:00:45"), recordingId: "part-1", exact: true, weight: 40),
            RewindParagraphTime(id: "three", start: Self.time("10:05:00"), end: Self.time("10:05:05"), recordingId: "part-2", exact: true, weight: 40)
        ]
        XCTAssertNil(RewindParagraphTime.current(times, at: Self.time("09:59:59")))
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:00:00")), "one")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:00:07")), "one")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:00:09")), "one", "between paragraphs the last one that started stays current")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:00:31")), "two")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:00:48")), "two")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:05:02")), "three")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("11:00:00")), "three")
        XCTAssertEqual(RewindParagraphTime.nearest(times, to: Self.time("09:00:00")), "one")
        XCTAssertEqual(RewindParagraphTime.nearest(times, to: Self.time("10:00:40")), "two")
        XCTAssertNil(RewindParagraphTime.nearest([], to: Self.time("10:00:40")))
    }

    func testAnOverlappingParagraphYieldsToTheOneThatStartedLater() {
        let times = [
            RewindParagraphTime(id: "long", start: Self.time("10:00:00"), end: Self.time("10:01:00"), recordingId: "part-1", exact: true, weight: 40),
            RewindParagraphTime(id: "reply", start: Self.time("10:00:20"), end: Self.time("10:00:25"), recordingId: "part-1", exact: true, weight: 10)
        ]
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:00:10")), "long")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:00:22")), "reply")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:00:30")), "long")
    }

    func testParagraphsCutFromOneStretchShareItByTheirLength() {
        let start = Self.time("10:00:00"), end = Self.time("10:01:40")
        let times = [
            RewindParagraphTime(id: "first", start: start, end: end, recordingId: "part-1", exact: false, weight: 100),
            RewindParagraphTime(id: "second", start: start, end: end, recordingId: "part-1", exact: false, weight: 200),
            RewindParagraphTime(id: "third", start: start, end: end, recordingId: "part-1", exact: false, weight: 100)
        ]
        XCTAssertEqual(RewindParagraphTime.current(times, at: start), "first")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:00:24")), "first")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:00:26")), "second")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:01:14")), "second")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:01:16")), "third")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:01:39")), "third")
        XCTAssertEqual(RewindParagraphTime.current(times, at: end), "third")
    }

    func testAChosenParagraphStaysCurrentUntilPlaybackPassesIt() {
        let start = Self.time("10:00:00"), end = Self.time("10:01:40")
        let times = [
            RewindParagraphTime(id: "first", start: start, end: end, recordingId: "part-1", exact: false, weight: 100),
            RewindParagraphTime(id: "second", start: start, end: end, recordingId: "part-1", exact: false, weight: 200),
            RewindParagraphTime(id: "third", start: start, end: end, recordingId: "part-1", exact: false, weight: 100),
            RewindParagraphTime(id: "next", start: Self.time("10:02:00"), end: Self.time("10:02:10"), recordingId: "part-1", exact: true, weight: 50)
        ]
        XCTAssertEqual(RewindParagraphTime.current(times, at: start, chosen: "second"), "second")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:01:00"), chosen: "second"), "second")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:01:20"), chosen: "second"), "third")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:00:10"), chosen: "next"), "first", "a paragraph that does not span the time is not kept")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:02:05"), chosen: "second"), "next")
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:00:10"), chosen: "missing"), "first")
    }

    func testParagraphTimesComeFromTheirSources() throws {
        func source(_ id: String, _ text: String, _ start: String, _ end: String, recording: String = "part-1", precision: String = "utterance", speaker: String = "S1") -> String {
            #"{"id":"\#(id)","recordingId":"\#(recording)","speaker":"\#(speaker)","isSelf":false,"excludedFromMemory":false,"text":"\#(text)","startedAt":"2026-12-01T\#(start)Z","endedAt":"2026-12-01T\#(end)Z","timePrecision":"\#(precision)"}"#
        }
        let sources = [
            source("u1", "Good morning.", "10:00:00", "10:00:03"),
            source("u2", "Shall we start?", "10:00:05", "10:00:08"),
            source("u3", "Yes, the budget first.", "10:00:30", "10:00:36", speaker: "S2"),
            source("u4", "Notes from the second part.", "10:05:00", "10:09:00", recording: "part-2", precision: "recording")
        ].joined(separator: ",")
        let session = try JSONDecoder().decode(EchoSession.self, from: Data(#"{"id":"s","startedAt":"2026-12-01T10:00:00Z","status":"summarized","recordingCount":2,"timeZone":"UTC","transcription":[\#(sources)]}"#.utf8))
        let paragraphs = RewindReading.paragraphs(session)
        let times = RewindParagraphTime.times(paragraphs, sources: session.transcription ?? [])
        XCTAssertEqual(times.map(\.id), paragraphs.map(\.id))
        XCTAssertEqual(times.count, 3, "two lines of one speaker a few seconds apart read as one paragraph")
        XCTAssertEqual(times[0].start, Self.time("10:00:00"))
        XCTAssertEqual(times[0].end, Self.time("10:00:08"), "a joined paragraph ends with its last source")
        XCTAssertTrue(times[0].exact)
        XCTAssertEqual(times[1].start, Self.time("10:00:30"))
        XCTAssertEqual(times[2].recordingId, "part-2")
        XCTAssertFalse(times[2].exact)
        XCTAssertEqual(RewindParagraphTime.current(times, at: Self.time("10:00:06")), paragraphs[0].id)
        XCTAssertEqual(timeline.position(for: times[2]), Position(segment: 2, offset: 0))
    }
}
