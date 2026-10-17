import XCTest
@testable import Instant

final class EchoSpeakerBadgeTests: XCTestCase {
    func testSpeakerPlaceholdersLeaveAdjacentMultilingualProseUntouched() {
        let text = "Speaker 1说可以，Speaker 12 disagreed."
        let segments = EchoSpeakerText.segments(text, speakers: [])
        XCTAssertEqual(segments.filter(\.isSpeaker).map(\.text), ["Speaker 1", "Speaker 12"])
        XCTAssertEqual(segments.filter { !$0.isSpeaker }.map(\.text), ["说可以，", " disagreed."])
        XCTAssertEqual(segments.map(\.text).joined(), text)
    }

    func testNamesDoNotMatchWordFragmentsOrOverlapLongerNames() {
        let text = "Annabelle and Anna met Ann and Alex Chen; Annual planning followed."
        let segments = EchoSpeakerText.segments(text, speakers: ["Ann", "Anna", "Alex", "Alex Chen", "Ann"])
        XCTAssertEqual(segments.filter(\.isSpeaker).map(\.text), ["Anna", "Ann", "Alex Chen"])
        XCTAssertEqual(segments.map(\.text).joined(), text)
        XCTAssertTrue(segments.contains(.init(text: "; Annual planning followed.", isSpeaker: false)))
    }

    func testEmojiAndChineseNamesKeepExactTextBoundaries() {
        let text = "🙂小明说：Speaker 2同意，Ada说再见。"
        let segments = EchoSpeakerText.segments(text, speakers: ["小明", "Ada"])
        XCTAssertEqual(segments.filter(\.isSpeaker).map(\.text), ["小明", "Speaker 2", "Ada"])
        XCTAssertEqual(segments.map(\.text).joined(), text)
        XCTAssertTrue(segments.contains(.init(text: "同意，", isSpeaker: false)))
    }

    func testNumberedLabelsDoNotLeakInternalSpeakerIDs() {
        XCTAssertEqual(EchoSpeakerDisplay.placeholder("S0"), "Speaker 1")
        XCTAssertEqual(EchoSpeakerDisplay.placeholder("S12"), "Speaker 13")
        XCTAssertEqual(EchoSpeakerDisplay.placeholder("spk:1"), "Speaker 2")
        XCTAssertEqual(EchoSpeakerDisplay.placeholder("S?"), "Unknown speaker")
        XCTAssertTrue(EchoSpeakerText.segments("LoudSpeaker 1 and Speaker 1st", speakers: []).allSatisfy { !$0.isSpeaker })
    }
}
