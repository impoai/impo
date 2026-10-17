import XCTest
@testable import InstantClient

final class EchoNotesTests: XCTestCase {
    func testSectionTableDecodesAndFlattensIntoPlainText() throws {
        let json = """
        {"title":"Round","overview":[{"text":"o","sourceIds":["a:u1"]}],"sections":[{"heading":"Progress","kind":"topics","items":[],
        "table":{"caption":"By project","columns":["Item","Progress","Expected"],"rows":[
        [{"text":"Gateway","sourceIds":["a:u1"]},{"text":"Ada leads it","sourceIds":["a:u1"]},{"text":"Today","sourceIds":["a:u1"]}],
        [{"text":"Menu","sourceIds":["a:u1"]},{"text":"Nearly done","sourceIds":["a:u1"]},{"text":"","sourceIds":[]}]]},
        "paragraphs":[{"text":"Gateway — Progress: Ada leads it · Expected: Today","sourceIds":["a:u1"]}]}]}
        """
        let document = try JSONDecoder().decode(EchoNoteDocument.self, from: Data(json.utf8))
        let table = try XCTUnwrap(document.sections[0].table)
        XCTAssertEqual(table.columns, ["Item", "Progress", "Expected"])
        XCTAssertEqual(table.rowText(table.rows[1]), "Menu — Progress: Nearly done")
        // The flattened rows are for readers without tables; this reader draws the table instead.
        XCTAssertTrue(document.sections[0].bulletItems.isEmpty)
        XCTAssertEqual(document.plainText, "Round\n\no\n\nProgress\n\nBy project\n\n• Gateway — Progress: Ada leads it · Expected: Today\n\n• Menu — Progress: Nearly done")
    }
}
