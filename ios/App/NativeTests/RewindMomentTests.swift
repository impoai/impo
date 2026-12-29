import XCTest
@testable import Instant

final class RewindMomentTests: XCTestCase {
    private let note = "0d9f2f43-52c5-4a35-9f0a-3f1f6f6f0001"

    private func moment(_ address: String) -> RewindMoment? { URL(string: address).flatMap(RewindMoment.init) }

    func testAReadableLinkNamesTheRewindAndTheTime() {
        let expected = RewindMoment(noteID: note, at: ServerDate.parse("2026-12-01T07:12:05Z")!)
        XCTAssertEqual(moment("ai.impo://rewind/\(note)?at=2026-12-01T15%3A12%3A05%2B08%3A00"), expected)
        XCTAssertEqual(moment("ai.impo://rewind/\(note)?at=2026-12-01T15:12:05+08:00"), expected)
        XCTAssertEqual(moment("ai.impo://rewind/\(note)?at=2026-12-01T07:12:05.000Z"), expected)
        XCTAssertEqual(moment("AI.IMPO://Rewind/\(note.uppercased())/?AT=2026-12-01t07%3a12%3a05z"), expected)
        XCTAssertEqual(moment("ai.impo://rewind/\(note)?at=2026-12-01T15:12:05%2008:00"), expected, "a plus sign that arrived as a space still reads as the offset")
        XCTAssertEqual(moment("ai.impo://rewind/\(note)?source=chat&at=2026-12-01T07:12:05Z"), expected)
    }

    func testOtherAddressesAreNotRewindLinks() {
        XCTAssertNil(moment("ai.impo://rewind/\(note)"))
        XCTAssertNil(moment("ai.impo://rewind/\(note)?at=yesterday"))
        XCTAssertNil(moment("ai.impo://rewind/\(note)?at=2026-12-01T07:12:05"), "a time without an offset names no moment")
        XCTAssertNil(moment("ai.impo://rewind/not-a-note?at=2026-12-01T07:12:05Z"))
        XCTAssertNil(moment("ai.impo://rewind/\(note)/audio?at=2026-12-01T07:12:05Z"))
        XCTAssertNil(moment("ai.impo://rewind?at=2026-12-01T07:12:05Z"))
        XCTAssertNil(moment("ai.impo://reply"))
        XCTAssertNil(moment("ai.impo://photos/\(note)?at=2026-12-01T07:12:05Z"))
        XCTAssertNil(moment("https://impo.ai/rewind/\(note)?at=2026-12-01T07:12:05Z"))
    }

    func testAReplysLinksAreFoundByTheAddressTheRendererReports() throws {
        let first = "ai.impo://rewind/\(note)?at=2026-12-01T15%3A12%3A05%2B08%3A00"
        let second = "ai.impo://rewind/\(note)?at=2026-12-01T07:20:00Z"
        let markdown = """
        You agreed on the budget [yesterday, 3:12 pm](\(first)) and came back to it [at 3:20 pm]( \(second) ).
        A [broken one](ai.impo://rewind/\(note)) and [a page](https://impo.ai) stay as they are. [Yes](ai.impo://reply)
        """
        let links = RewindMoment.links(in: markdown)
        XCTAssertEqual(links.count, 2)
        XCTAssertEqual(links[try XCTUnwrap(URL(string: first)).absoluteString.lowercased()]?.at, ServerDate.parse("2026-12-01T07:12:05Z"))
        XCTAssertEqual(links[second.lowercased()]?.at, ServerDate.parse("2026-12-01T07:20:00Z"))
        XCTAssertEqual(links[second.lowercased()]?.noteID, note)
        XCTAssertTrue(RewindMoment.links(in: "No links here.").isEmpty)
        XCTAssertTrue(RewindMoment.links(in: "Unfinished [link](ai.impo://rewind/\(note)?at=2026-12-01T07:20:00Z").isEmpty)
    }
}
