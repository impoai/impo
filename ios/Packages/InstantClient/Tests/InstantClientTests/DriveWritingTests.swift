import Foundation
import XCTest
@testable import InstantClient

final class DriveWritingTests: XCTestCase {
    private let first = DriveWriting.Base(versionId: "v1", sha256: DriveWriting.hash("One\n"))
    private var shown: DriveVersion { version("v1", text: "One\n", number: 1) }

    private func ids() -> () -> String {
        var next = 0
        return { next += 1; return "id-\(next)" }
    }

    private func version(_ id: String, text: String, base: String? = nil, keptBoth: Int? = nil, from: String = "v1", number: Int = 2) -> DriveVersion {
        DriveVersion(id: id, number: number, baseVersionId: base, fileId: "upload-" + id, name: "Story.md", mediaType: "text/markdown",
                     sizeBytes: text.utf8.count, sha256: DriveWriting.hash(text), createdAt: "2026-12-08T10:00:00.000Z",
                     merged: keptBoth.map { DriveMerge(fromVersionId: from, keptBoth: $0) })
    }

    private func editing(_ text: String) -> DriveWriting {
        var writing = DriveWriting(itemId: "item-1", name: "Story.md", parentId: "folder-1", base: nil)
        writing.keep(draft: text, shown: shown)
        return writing
    }

    func testTheHashIsTheServersNameForAText() {
        XCTAssertEqual(DriveWriting.hash("abc"), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        XCTAssertEqual(DriveWriting.hash("故事\n"), DriveWriting.hash(String(decoding: Data("故事\n".utf8), as: UTF8.self)))
        XCTAssertTrue(DriveWriting.accepts("One"))
        XCTAssertFalse(DriveWriting.accepts(""))
        XCTAssertFalse(DriveWriting.accepts("a\u{0}b"))
        XCTAssertFalse(DriveWriting.accepts(String(repeating: "a", count: DriveWriting.maximumTextBytes + 1)))
        XCTAssertTrue(DriveWriting.accepts(String(repeating: "a", count: DriveWriting.maximumTextBytes)))
    }

    func testDoneSendsOneSaveFromTheTextTheEditorStartedFrom() {
        var writing = editing("One\nTwo\n")
        XCTAssertNil(writing.request)
        XCTAssertTrue(writing.hasUnsaved)
        writing.finish("One\nTwo\n", id: "s1")
        XCTAssertNil(writing.draft)
        XCTAssertEqual(writing.request, .save(itemId: "item-1", id: "s1", base: first, text: "One\nTwo\n"))
        XCTAssertEqual(writing.text(shown: 1), "One\nTwo\n")

        writing.answer(.saved(version("s1", text: "One\nTwo\n", base: "v1"), text: nil), newId: ids())
        XCTAssertNil(writing.request)
        XCTAssertFalse(writing.hasUnsaved)
        XCTAssertNil(writing.notice)
        XCTAssertEqual(writing.base, DriveWriting.Base(versionId: "s1", sha256: DriveWriting.hash("One\nTwo\n")))
        XCTAssertEqual(writing.text(shown: 2), "One\nTwo\n")
        XCTAssertNil(writing.text(shown: 3))
        XCTAssertEqual(writing.text(shown: nil), "One\nTwo\n")
        writing.acknowledge()
        XCTAssertTrue(writing.isEmpty)
    }

    func testATextEqualToTheBaseStartsNoSave() {
        var writing = editing("One\n")
        writing.finish("One\n", id: "s1")
        XCTAssertNil(writing.request)
        XCTAssertTrue(writing.isEmpty)
    }

    func testACombinedSaveShowsTheCombinedTextAndSaysSo() {
        var writing = editing("One\nMine\n")
        writing.finish("One\nMine\n", id: "s1")
        writing.answer(.saved(version("s1", text: "One\nTheirs\nMine\n", base: "v2", keptBoth: 0), text: "One\nTheirs\nMine\n"), newId: ids())
        XCTAssertEqual(writing.notice, .combined(onto: "v2", keptBoth: 0))
        XCTAssertEqual(writing.text(shown: 2), "One\nTheirs\nMine\n")
        XCTAssertEqual(writing.base, DriveWriting.Base(versionId: "s1", sha256: DriveWriting.hash("One\nTheirs\nMine\n")))
        XCTAssertFalse(writing.isEmpty)
        writing.acknowledge()
        XCTAssertTrue(writing.isEmpty)
    }

    func testATextFinishedBeforeTheAnswerWaitsAndThenNamesTheTextThatWasSent() {
        var writing = editing("One\nMine\n")
        writing.finish("One\nMine\n", id: "s1")
        writing.keep(draft: "One\nMine\nMore\n", shown: version("v9", text: "Other\n", number: 9))
        XCTAssertEqual(writing.base, first)
        writing.finish("One\nMine\nMore\n", id: "unused")
        XCTAssertEqual(writing.waiting, "One\nMine\nMore\n")
        XCTAssertEqual(writing.request, .save(itemId: "item-1", id: "s1", base: first, text: "One\nMine\n"))
        XCTAssertEqual(writing.text(shown: 1), "One\nMine\nMore\n")

        writing.answer(.saved(version("s1", text: "One\nTheirs\nMine\n", base: "v2", keptBoth: 0), text: "One\nTheirs\nMine\n"), newId: ids())
        let own = DriveWriting.Base(versionId: "s1", sha256: DriveWriting.hash("One\nMine\n"))
        XCTAssertEqual(writing.request, .save(itemId: "item-1", id: "id-1", base: own, text: "One\nMine\nMore\n"))
        XCTAssertNil(writing.waiting)
        XCTAssertEqual(writing.text(shown: 2), "One\nMine\nMore\n")
    }

    func testAnOpenEditorKeepsItsOwnTextAsTheBaseUntilItIsGivenUp() {
        var writing = editing("One\nMine\n")
        writing.finish("One\nMine\n", id: "s1")
        writing.keep(draft: "One\nMine\nM", shown: shown)
        writing.answer(.saved(version("s1", text: "One\nTheirs\nMine\n", base: "v2", keptBoth: 0), text: "One\nTheirs\nMine\n"), newId: ids())
        XCTAssertEqual(writing.draft, "One\nMine\nM")
        XCTAssertEqual(writing.base, DriveWriting.Base(versionId: "s1", sha256: DriveWriting.hash("One\nMine\n")))
        XCTAssertNil(writing.request)

        var given = writing
        given.closeEditor()
        XCTAssertEqual(given.base, DriveWriting.Base(versionId: "s1", sha256: DriveWriting.hash("One\nTheirs\nMine\n")))
        XCTAssertEqual(given.text(shown: 2), "One\nTheirs\nMine\n")

        writing.finish("One\nMine\n", id: "s2")
        XCTAssertNil(writing.request)
        XCTAssertEqual(writing.base?.sha256, DriveWriting.hash("One\nMine\n"))
        writing.keep(draft: "One\nTheirs\nMine\nNext\n", shown: shown)
        XCTAssertEqual(writing.base, DriveWriting.Base(versionId: "s1", sha256: DriveWriting.hash("One\nTheirs\nMine\n")))
    }

    func testANewerVersionThanTheAnsweredSaveIsTheNextBase() {
        var writing = editing("One\nMine\n")
        writing.finish("One\nMine\n", id: "s1")
        writing.answer(.saved(version("s1", text: "One\nMine\n", base: "v1"), text: nil), newId: ids())
        let newer = version("v3", text: "One\nMine\nTheirs\n", number: 3)
        XCTAssertNil(writing.text(shown: newer.number))
        writing.keep(draft: "One\nMine\nTheirs\nMore\n", shown: newer)
        XCTAssertEqual(writing.base, DriveWriting.Base(versionId: "v3", sha256: newer.sha256))
        XCTAssertNil(writing.saved)
    }

    func testNoAnswerKeepsTheSameSave() {
        var writing = editing("One\nTwo\n")
        writing.finish("One\nTwo\n", id: "s1")
        let request = writing.request
        writing.answer(.unanswered, newId: ids())
        XCTAssertEqual(writing.request, request)
        XCTAssertNil(writing.refusal)
        let stored = try? JSONDecoder().decode(DriveWriting.self, from: JSONEncoder().encode(writing))
        XCTAssertEqual(stored, writing)
        XCTAssertEqual(stored?.request, request)
    }

    func testAConflictKeepsTheTextAndUseMyTextPutsItOnTop() {
        var writing = editing("{\"a\":2}\n")
        writing.finish("{\"a\":2}\n", id: "s1")
        writing.answer(.conflict, newId: ids())
        XCTAssertEqual(writing.refusal, .conflict)
        XCTAssertNil(writing.request)
        XCTAssertEqual(writing.text(shown: 1), "{\"a\":2}\n")

        writing.useMyText()
        XCTAssertEqual(writing.request, .replace(itemId: "item-1", id: "s1", text: "{\"a\":2}\n"))
        writing.answer(.conflict, newId: ids())
        XCTAssertEqual(writing.refusal, .conflict)
        writing.useMyText()
        writing.answer(.saved(version("s1", text: "{\"a\":2}\n", base: "v3"), text: nil), newId: ids())
        XCTAssertNil(writing.notice)
        XCTAssertFalse(writing.hasUnsaved)
        XCTAssertEqual(writing.base?.versionId, "s1")
    }

    func testAConflictHoldsTheNewestTextAndANewDoneTriesAgain() {
        var writing = editing("A\n")
        writing.finish("A\n", id: "s1")
        writing.keep(draft: "A\nB\n", shown: shown)
        writing.finish("A\nB\n", id: "unused")
        writing.answer(.conflict, newId: ids())
        XCTAssertEqual(writing.sending, DriveWriting.Save(id: "id-1", text: "A\nB\n", replace: false))
        XCTAssertNil(writing.waiting)
        XCTAssertEqual(writing.base, first)

        writing.keep(draft: "A\nB\nC\n", shown: shown)
        writing.finish("A\nB\nC\n", id: "s3")
        XCTAssertNil(writing.refusal)
        XCTAssertEqual(writing.request, .save(itemId: "item-1", id: "s3", base: first, text: "A\nB\nC\n"))

        writing.answer(.rejected("Too long"), newId: ids())
        XCTAssertEqual(writing.refusal, .rejected("Too long"))
        writing.useMyText()
        XCTAssertNil(writing.request)
        writing.retry(id: "s4")
        XCTAssertEqual(writing.request, .save(itemId: "item-1", id: "s4", base: first, text: "A\nB\nC\n"))
        writing.retry(id: "s5")
        XCTAssertEqual(writing.sending?.id, "s4")
        writing.answer(.rejected(nil), newId: ids())
        writing.keep(draft: "A\nB\nC\nD\n", shown: shown)
        writing.closeEditor()
        XCTAssertEqual(writing.refusal, .rejected(nil))
        XCTAssertEqual(writing.unsaved, "A\nB\nC\n")
        writing.discard()
        XCTAssertTrue(writing.isEmpty)
        XCTAssertEqual(writing.base, first)
    }

    func testAHiddenFileBecomesANewDocumentInTheSameFolder() {
        var writing = editing("One\nTwo\n")
        writing.finish("One\nTwo\n", id: "s1")
        writing.answer(.gone, newId: ids())
        XCTAssertEqual(writing.itemId, "id-1")
        XCTAssertEqual(writing.notice, .savedAsNew)
        XCTAssertTrue(writing.isNew)
        XCTAssertEqual(writing.request, .create(itemId: "id-1", name: "Story.md", parentId: "folder-1", text: "One\nTwo\n"))

        writing.answer(.gone, newId: ids())
        XCTAssertEqual(writing.request, .create(itemId: "id-1", name: "Story.md", parentId: nil, text: "One\nTwo\n"))
        writing.answer(.gone, newId: ids())
        XCTAssertEqual(writing.refusal, .rejected(nil))
        XCTAssertEqual(writing.text(shown: nil), "One\nTwo\n")
    }

    func testOnlyARefusalTheServerWillRepeatStopsTheSave() {
        func api(_ status: Int, _ code: String, retryable: Bool = false) -> InstantAPIError {
            InstantAPIError(statusCode: status, code: code, message: "Words", retryable: retryable, requestId: nil)
        }
        XCTAssertEqual(DriveWriting.answer(to: api(409, "drive_version_conflict")), .conflict)
        XCTAssertEqual(DriveWriting.answer(to: api(409, "idempotency_conflict")), .rejected("Words"))
        XCTAssertEqual(DriveWriting.answer(to: api(404, "not_found")), .gone)
        XCTAssertEqual(DriveWriting.answer(to: api(422, "attachment_too_large")), .rejected("Words"))
        XCTAssertEqual(DriveWriting.answer(to: api(403, "forbidden")), .rejected("Words"))
        for status in [401, 408, 429, 500, 503] { XCTAssertEqual(DriveWriting.answer(to: api(status, "x")), .unanswered) }
        XCTAssertEqual(DriveWriting.answer(to: api(400, "x", retryable: true)), .unanswered)
        XCTAssertEqual(DriveWriting.answer(to: InstantClientError.unexpectedHTTPStatus(404)), .gone)
        XCTAssertEqual(DriveWriting.answer(to: InstantClientError.unexpectedHTTPStatus(502)), .unanswered)
        XCTAssertEqual(DriveWriting.answer(to: InstantClientError.invalidResponse), .unanswered)
        XCTAssertEqual(DriveWriting.answer(to: URLError(.notConnectedToInternet)), .unanswered)
    }

    func testANewDocumentIsCreatedAtTheFirstDoneAndAnEmptyOneIsNot() {
        var empty = DriveWriting(itemId: "item-2", name: "Notes.md", parentId: nil, base: nil)
        empty.keep(draft: "", shown: nil)
        empty.finish("", id: "s1")
        XCTAssertTrue(empty.isEmpty)

        var writing = DriveWriting(itemId: "item-2", name: "Notes.md", parentId: nil, base: nil)
        writing.keep(draft: "Hello\n", shown: nil)
        writing.finish("Hello\n", id: "s1")
        XCTAssertEqual(writing.request, .create(itemId: "item-2", name: "Notes.md", parentId: nil, text: "Hello\n"))
        writing.keep(draft: "Hello\nAgain\n", shown: nil)
        writing.finish("Hello\nAgain\n", id: "unused")
        writing.answer(.saved(version("v1", text: "Hello\n"), text: nil), newId: ids())
        XCTAssertFalse(writing.isNew)
        XCTAssertEqual(writing.request, .save(itemId: "item-2", id: "id-1",
                                              base: DriveWriting.Base(versionId: "v1", sha256: DriveWriting.hash("Hello\n")), text: "Hello\nAgain\n"))
    }

    func testADocumentTheServerDoesNotHaveYetCanBeGivenUpAndASaveOnItsWayCanNot() {
        var fresh = DriveWriting(itemId: "item-2", name: "Notes.md", parentId: nil, base: nil)
        fresh.keep(draft: "Hello\n", shown: nil)
        fresh.finish("Hello\n", id: "s1")
        fresh.discard()
        XCTAssertNil(fresh.request)
        XCTAssertTrue(fresh.isEmpty)

        var writing = editing("One\nTwo\n")
        writing.finish("One\nTwo\n", id: "s1")
        writing.keep(draft: "One\nTwo\nThree\n", shown: shown)
        writing.discard()
        XCTAssertNil(writing.draft)
        XCTAssertEqual(writing.request, .save(itemId: "item-1", id: "s1", base: first, text: "One\nTwo\n"))
    }

    func testAnAnswerWithNothingInFlightChangesNothing() {
        var writing = editing("One\nTwo\n")
        let before = writing
        writing.answer(.conflict, newId: ids())
        XCTAssertEqual(writing, before)
    }
}
