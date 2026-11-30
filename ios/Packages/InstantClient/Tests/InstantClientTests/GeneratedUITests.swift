import XCTest
@testable import InstantClient

final class GeneratedUITests: XCTestCase {
    func testAbsoluteDimensionsMatchSharedCases() throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let data = try Data(contentsOf: root.appendingPathComponent("contracts/fixtures/generated-ui-dimensions.json"))
        let cases = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [[String: Any]])
        for item in cases {
            let input = try XCTUnwrap(item["input"] as? [String: Any])
            let expected = try XCTUnwrap(item["expected"] as? [String: Any])
            XCTAssertEqual(GeneratedUIAppearance.resolvedDimensions(input) as NSDictionary, expected as NSDictionary, item["name"] as? String ?? "")
        }
    }
    func testChartDataPreservesNumbersAndRejectsMisleadingSeries() throws {
        let valid = #"{"xAxis":["A","B"],"series":[{"name":"Actual","data":[{"value":-3},{"value":1e12}]}]}"#
        let data = try XCTUnwrap(GeneratedChart.parse(type: "bar", data: Data(valid.utf8)))
        XCTAssertEqual(data.series[0].data[0].value, -3)
        XCTAssertEqual(data.label(1), "B")
        XCTAssertNil(GeneratedChart.parse(type: "pie", data: Data(valid.utf8)))
        for invalid in [valid.replacingOccurrences(of: #"["A","B"]"#, with: #"["A"]"#), valid.replacingOccurrences(of: "1e12", with: "1e13"), valid.replacingOccurrences(of: "-3", with: #""3""#)] {
            XCTAssertNil(GeneratedChart.parse(type: "line", data: Data(invalid.utf8)))
        }
        XCTAssertNotNil(GeneratedChart.parse(type: "line", data: Data(#"{"series":[]}"#.utf8)))
        XCTAssertNotNil(GeneratedChart.parse(type: "donut", data: Data(#"{"series":[{"data":[{"value":0}]}]}"#.utf8)))
        let card = try XCTUnwrap(GeneratedUI(JSONDecoder().decode(JSONValue.self, from: Data(#"{"kind":"widget","schemaVersion":4,"catalog":"impo.native.v4","surfaceId":"chart","summary":"Data","document":"{}"}"#.utf8))))
        XCTAssertTrue(card.isSupported)
    }
    func testHostAppearancePreservesDataAndLocalActionsWhileReplacingLegacyPaint() throws {
        let model = #"{"updateDataModel":{"value":{"expression":"2+2","color":"red"}}}"#
        let update = ##"{"updateComponents":{"components":[{"id":"root","component":"Column","styles":{"background-color":"#FFFFFF","padding":"16px"}},{"id":"key","component":"Button","child":"labelRow","action":{"functionCall":{"call":"setValue","args":{"targetPath":"/expression","value":"4"}}}},{"id":"labelRow","component":"Row","children":["label"]},{"id":"label","component":"Text","text":"=","styles":{"color":"#000000"}},{"id":"rich","component":"RichText","text":{"path":"/expression"}}]}}"##
        let lines = GeneratedUIAppearance.document(model + "\n" + update).split(separator: "\n")
        XCTAssertEqual(String(lines[0]), model)
        let normalized = try JSONDecoder().decode(JSONValue.self, from: Data(lines[1].utf8))
        let original = try JSONDecoder().decode(JSONValue.self, from: Data(update.utf8))
        guard case .array(let components) = normalized["updateComponents"]?["components"],
              case .array(let originals) = original["updateComponents"]?["components"] else { return XCTFail("Missing components") }
        XCTAssertNil(components[0]["styles"]?["background-color"])
        XCTAssertEqual(components[0]["styles"]?["padding"]?.string, "16px")
        XCTAssertEqual(components[1]["action"], originals[1]["action"])
        XCTAssertEqual(components[3]["styles"]?["color"]?["args"]?["name"]?.string, "Impo_onPrimary")
        XCTAssertEqual(components[4]["text"]?["args"]?["text"]?["path"]?.string, "/expression")
        XCTAssertEqual(GeneratedUIAppearance.richText("<font color='#000000'><b>Bold</b></font><a href='https://impo.ai'>Link</a>"), "<font><b>Bold</b></font><a href='https://impo.ai'>Link</a>")
    }
    func testCalendarDatesDoNotShiftAcrossTimeZones() throws {
        for zone in ["America/Los_Angeles", "Pacific/Kiritimati", "Europe/Berlin"] {
            let timeZone = try XCTUnwrap(TimeZone(identifier: zone))
            for value in ["2026-11-10", "2026-03-08", "2026-11-01"] {
                let date = try XCTUnwrap(GeneratedUIDate.parse(value, date: true, time: false, timeZone: timeZone))
                XCTAssertEqual(GeneratedUIDate.format(date, date: true, time: false, timeZone: timeZone), value)
            }
            let value = "2026-11-10T09:30"
            let date = try XCTUnwrap(GeneratedUIDate.parse(value, date: true, time: true, timeZone: timeZone))
            XCTAssertEqual(GeneratedUIDate.format(date, date: true, time: true, timeZone: timeZone), value)
        }
        XCTAssertNil(GeneratedUIDate.parse("", date: true, time: false))
    }
    func testNativeCatalogSeparatesUserMessagesFromHTTPSLinkActions() throws {
        let value = #"{"kind":"widget","schemaVersion":2,"catalog":"impo.native.v2","surfaceId":"surface-1","summary":"Native","document":"{}"}"#
        let card = try XCTUnwrap(GeneratedUI(JSONDecoder().decode(JSONValue.self, from: Data(value.utf8))))
        XCTAssertTrue(card.isSupported)
        let event = #"{"version":"v0.9","action":{"surfaceId":"surface-1","name":"impo.open_url","context":{"url":"https://impo.ai"}}}"#
        XCTAssertEqual(card.actionURL(event)?.absoluteString, "https://impo.ai")
        XCTAssertNil(card.actionMessage(event))
        XCTAssertNil(card.actionURL(event.replacingOccurrences(of: "https://impo.ai", with: "file:///private/data")))
        XCTAssertNil(card.actionURL(event.replacingOccurrences(of: "surface-1", with: "foreign")))
        XCTAssertNotNil(card.actionMessage(#"{"action":{"surfaceId":"surface-1","name":"Choose","context":{"values":["one","two"]}}}"#))
    }
    func testABlockLineDecodesTheWidgetAndOnlyActionsOnThisSurfaceSendInput() throws {
        let card = try XCTUnwrap(GeneratedUI(block: #"{"kind":"widget","schemaVersion":1,"catalog":"impo.mobile.v1","surfaceId":"surface-1","summary":"Choose a city.","document":"{}"}"#))
        XCTAssertTrue(card.isSupported)
        XCTAssertEqual(card.summary, "Choose a city.")
        XCTAssertEqual(card.actionMessage(#"{"version":"v0.9","action":{"surfaceId":"surface-1","name":"Plan this trip","context":{"city":"Paris"}}}"#), "Plan this trip\nForm values (user data): {\"city\":\"Paris\"}")
        XCTAssertNil(card.actionMessage(#"{"action":{"surfaceId":"other","name":"Plan this trip"}}"#))
        XCTAssertNil(card.actionMessage(String(repeating: "x", count: 8193)))
    }
    func testOnlyAWidgetLineDecodes() throws {
        XCTAssertNil(GeneratedUI(block: #"{"kind":"generated_ui","schemaVersion":4,"catalog":"impo.native.v4","surfaceId":"s","title":"T","summary":"S","height":320,"document":"{}"}"#))
        XCTAssertNil(GeneratedUI(block: #"{"kind":"widget","schemaVersion":4"#))
        XCTAssertNil(GeneratedUI(block: #"{"kind":"widget","schemaVersion":4,"catalog":"impo.native.v4","surfaceId":"","summary":"S","document":"{}"}"#))
        XCTAssertNil(GeneratedUI(block: "not json"))
    }
}
