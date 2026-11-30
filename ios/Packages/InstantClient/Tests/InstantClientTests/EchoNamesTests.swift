import Foundation
import XCTest
@testable import InstantClient

final class EchoNamesTests: XCTestCase {
    func testOlderServersWithoutNamesStillDecode() throws {
        let json = #"{"id":"echo","startedAt":"now","status":"summarized","recordingCount":1,"timeZone":"UTC","transcription":[{"id":"source","recordingId":"recording","speaker":"S0","isSelf":false,"excludedFromMemory":false,"text":"Original words","startedAt":"now","endedAt":"later","timePrecision":"utterance"}]}"#
        let session = try JSONDecoder().decode(EchoSession.self, from: Data(json.utf8))
        XCTAssertNil(session.speakerLabels)
        XCTAssertNil(session.transcription?.first?.speakerName)
        XCTAssertEqual(session.transcription?.first?.speaker, "S0")
    }
    func testNamedSourcesPreserveRawLabelsAndSharingUsesTheProjectedDocument() throws {
        let json = #"{"id":"echo","status":"ready","title":"李明 and Alex","startedAt":"now","endedAt":"later","updatedAt":"now","document":{"title":"李明 and Alex","overview":[{"text":"李明 suggested a walk.","sourceIds":["source"]}],"sections":[{"heading":"Alex's plan","kind":"actions","items":[{"text":"Walk tomorrow.","sourceIds":["source"]}]}]},"sources":[{"id":"source","recordingId":"recording","speaker":"S0","speakerName":"李明","isSelf":false,"excludedFromMemory":false,"text":"Original words","startedAt":"now","endedAt":"later","timePrecision":"utterance"}]}"#
        let note = try JSONDecoder().decode(EchoNote.self, from: Data(json.utf8))
        XCTAssertEqual(note.sources?.first?.speaker, "S0")
        XCTAssertEqual(note.sources?.first?.speakerName, "李明")
        XCTAssertEqual(note.sources?.first?.isSelf, false)
        XCTAssertTrue(try XCTUnwrap(note.document?.plainText).contains("李明 suggested a walk."))
        XCTAssertTrue(try XCTUnwrap(note.document?.plainText).contains("Alex's plan"))
        XCTAssertEqual(note.document?.overview.first?.sourceIds, ["source"])
    }
    func testSuggestionsDecodeAndAreOptional() throws {
        let json = #"{"revision":2,"passRevision":5,"items":[{"speaker":"S0","displayName":"Speaker 1","sample":"Hi","suggestion":{"name":"凌凌","evidence":"凌凌，今天谢谢你给我拍照。"}},{"speaker":"S1","nameId":"n","name":"Alex","displayName":"Alex","sample":"Hello"}]}"#
        let labels = try JSONDecoder().decode(EchoSpeakerLabels.self, from: Data(json.utf8))
        XCTAssertEqual(labels.items[0].suggestion, EchoSpeakerSuggestion(name: "凌凌", evidence: "凌凌，今天谢谢你给我拍照。"))
        XCTAssertNil(labels.items[1].suggestion)
    }
    func testQuestionsDecodeAndAreOptional() throws {
        let json = #"{"revision":2,"passRevision":5,"items":[],"questions":[{"speaker":"S0","name":"jian","sample":"我正在刷抖音。","owner":true},{"speaker":"S2","name":"Zihao","sample":"I'm a graduate student."}]}"#
        let labels = try JSONDecoder().decode(EchoSpeakerLabels.self, from: Data(json.utf8))
        XCTAssertEqual(labels.questions, [EchoSpeakerQuestion(speaker: "S0", name: "jian", sample: "我正在刷抖音。", owner: true), EchoSpeakerQuestion(speaker: "S2", name: "Zihao", sample: "I'm a graduate student.")])
        XCTAssertNil(try JSONDecoder().decode(EchoSpeakerLabels.self, from: Data(#"{"revision":1,"passRevision":1,"items":[]}"#.utf8)).questions)
    }
}
