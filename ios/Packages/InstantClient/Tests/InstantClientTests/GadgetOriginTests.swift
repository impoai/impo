import Foundation
import XCTest
@testable import InstantClient

final class GadgetOriginTests: XCTestCase {
    private func message(role: String, text: String = "", origin: String) throws -> ConversationMessage {
        let json = #"{"id":"m","role":"\#(role)","sequence":1,"text":"\#(text)","status":"completed","createdAt":"2026-10-24T08:00:00Z","parts":[{"type":"text","text":"\#(text)"},{"type":"data-impo-gadget","data":\#(origin)}]}"#
        return try JSONDecoder().decode(ConversationMessage.self, from: Data(json.utf8))
    }

    func testEachOriginDecodesOnItsRole() throws {
        XCTAssertEqual(try message(role: "user", text: "Set a timer", origin: #"{"origin":"voice"}"#).gadget, .voice)
        XCTAssertEqual(try message(role: "user", text: "Lifted from the desk.", origin: #"{"origin":"event","name":"picked_up","label":"Lifted from the desk."}"#).gadget,
                       .event(name: "picked_up", label: "Lifted from the desk."))
        XCTAssertEqual(try message(role: "assistant", text: "Hey!", origin: #"{"origin":"spoken"}"#).gadget, .spoken)
        let live = try message(role: "user", origin: #"{"origin":"live_session","startedAt":"2026-10-24T08:00:00Z","endedAt":"2026-10-24T08:06:00Z","transcript":[{"who":"person","text":"How long is left?"},{"who":"gadget","text":"Nine minutes."},{"who":"robot","text":"skipped"}]}"#)
        XCTAssertEqual(live.gadget, .liveSession(startedAt: "2026-10-24T08:00:00Z", endedAt: "2026-10-24T08:06:00Z", transcript: [
            GadgetTranscriptLine(fromGadget: false, text: "How long is left?"), GadgetTranscriptLine(fromGadget: true, text: "Nine minutes."),
        ]))
        XCTAssertEqual(live.text, "")
    }

    func testUnknownOrMisplacedOriginsShowAsOrdinaryMessages() throws {
        XCTAssertNil(try message(role: "user", text: "hi", origin: #"{"origin":"live_request"}"#).gadget)
        XCTAssertNil(try message(role: "user", text: "hi", origin: #"{"origin":"spoken"}"#).gadget)
        XCTAssertNil(try message(role: "assistant", text: "hi", origin: #"{"origin":"voice"}"#).gadget)
        XCTAssertNil(try message(role: "user", text: "hi", origin: #"{"origin":"event","name":"shaken"}"#).gadget)
        XCTAssertNil(try message(role: "user", origin: #"{"origin":"live_session","startedAt":"2026-10-24T08:00:00Z"}"#).gadget)
        XCTAssertNil(try message(role: "user", text: "hi", origin: #""voice""#).gadget)
        let plain = try JSONDecoder().decode(ConversationMessage.self, from: Data(#"{"id":"u","role":"user","sequence":1,"text":"hi","status":"completed"}"#.utf8))
        XCTAssertNil(plain.gadget)
    }
}
