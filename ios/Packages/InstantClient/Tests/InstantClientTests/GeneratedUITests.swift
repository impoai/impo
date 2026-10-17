import XCTest
@testable import InstantClient

final class GeneratedUITests: XCTestCase {
    private let output: JSONValue = .object([
        "kind": .string("generated_ui"), "schemaVersion": .number(1), "catalog": .string("impo.mobile.v1"),
        "surfaceId": .string("surface-1"), "title": .string("Trip planner"), "summary": .string("Choose a city."),
        "height": .number(240), "document": .string("{}")
    ])
    func testStreamAndHistoryUseTheSameCardAndOnlyActionsOnThisSurfaceSendInput() throws {
        var reducer = UIMessageReducer()
        _ = try reducer.consume(#"{"type":"start","messageId":"message-1"}"#)
        _ = try reducer.consume(#"{"type":"tool-input-available","toolCallId":"call-1","toolName":"impo_publish_ui","input":{}}"#)
        let chunk: JSONValue = .object(["type": .string("tool-output-available"), "toolCallId": .string("call-1"), "output": output])
        _ = try reducer.consume(String(decoding: JSONEncoder().encode(chunk), as: UTF8.self))
        let card = try XCTUnwrap(reducer.state.generatedUI.first)
        let part: JSONValue = .object(["type": .string("dynamic-tool"), "toolName": .string("impo_publish_ui"), "state": .string("output-available"), "output": output])
        XCTAssertEqual(GeneratedUI.from(part), card)
        XCTAssertTrue(card.isSupported)
        XCTAssertEqual(card.actionMessage(#"{"version":"v0.9","action":{"surfaceId":"surface-1","name":"Plan this trip","context":{"city":"Paris"}}}"#), "Trip planner: Plan this trip\nForm values (user data): {\"city\":\"Paris\"}")
        XCTAssertNil(card.actionMessage(#"{"action":{"surfaceId":"other","name":"Plan this trip"}}"#))
        XCTAssertNil(card.actionMessage(String(repeating: "x", count: 8193)))
    }
}
