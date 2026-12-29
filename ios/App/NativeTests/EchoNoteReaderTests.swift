import XCTest
import SwiftUI
import InstantClient
@testable import Instant

/// A long Rewind note must keep only the rows near the screen alive, like the chat.
@MainActor final class EchoNoteReaderTests: XCTestCase {
    func testIncompleteEmptyRemainsVisibleAndWarningsStayIndependent() throws {
        let json = #"{"id":"s","startedAt":"2026-11-06T10:00:00Z","status":"empty","recordingCount":0,"timeZone":"UTC","missingBatchCount":2,"transcriptionIncomplete":true,"chaptersIncomplete":true,"speakers":{"status":"fallback","fallbackReason":"empty_second_pass"}}"#
        let session = try JSONDecoder().decode(EchoSession.self, from: Data(json.utf8))
        XCTAssertTrue(session.isVisibleRewind)
        XCTAssertTrue(session.sourceIncomplete)
        XCTAssertEqual(session.completionMessages, ["Some audio didn't reach Impo and wasn't saved.",
            "Some chapters couldn't be completed. The available transcription is still shown."])
        XCTAssertEqual(session.emptyTranscriptionText, "No transcription is available yet.")
        var failedPart = session
        failedPart.missingBatchCount = nil
        XCTAssertEqual(failedPart.completionMessages.first, "Some audio couldn't be transcribed. This transcription is incomplete.")
        var derivedOnly = session
        derivedOnly.transcriptionIncomplete = false; derivedOnly.missingBatchCount = nil
        XCTAssertFalse(derivedOnly.sourceIncomplete)
        XCTAssertEqual(derivedOnly.completionMessages, ["Some chapters couldn't be completed. The available transcription is still shown."])
        let plain = try JSONDecoder().decode(EchoSession.self, from: Data(#"{"id":"s","startedAt":"2026-11-06T10:00:00Z","status":"summarized","recordingCount":1,"timeZone":"UTC"}"#.utf8))
        XCTAssertTrue(plain.completionMessages.isEmpty, "A session without the manifest and speaker fields decodes and shows no warning")
        XCTAssertNil(plain.speakers); XCTAssertNil(plain.speakerLabels); XCTAssertNil(plain.missingBatchCount)
    }

    func testLongTimelineKeepsOnlyRowsNearTheViewportAlive() async throws {
        // 8 h of live entries: 10 chapters of 100 bullets, so one chapter alone is far taller than the screen.
        let fixture = try await ReaderFixture(chapters: 10, bullets: 100)
        defer { fixture.close() }
        fixture.attach(to: self, name: "Rewind note reader")
        XCTAssertGreaterThan(fixture.textLayers(), 0, "The first bullets must be on screen")
        XCTAssertLessThan(fixture.textLayers(), 120, "Bullets far below the screen must not exist yet; a non-lazy reader draws over 1,000")
        for step in 1...16 {
            try fixture.scroll(by: 4000)
            try await fixture.settle(milliseconds: 80)
            XCTAssertLessThan(fixture.textLayers(), 120, "Step \(step): bullets behind the reader must be released")
        }
        XCTAssertGreaterThan(fixture.textLayers(), 0, "Scrolling must reach bullets further down")
    }

    func testShortNoteShowsEveryChapterAndBullet() async throws {
        let fixture = try await ReaderFixture(chapters: 3, bullets: 2, sections: true)
        defer { fixture.close() }
        fixture.attach(to: self, name: "Rewind note chapters and sections")
        XCTAssertGreaterThan(fixture.textLayers(), 0)
        let scroll = try fixture.scrollView()
        scroll.contentOffset.y = max(0, scroll.contentSize.height - scroll.bounds.height + scroll.adjustedContentInset.bottom)
        try await fixture.settle()
        fixture.attach(to: self, name: "Rewind note sections")
    }

    func testTranscriptKeepsOnlyRowsNearTheViewportAlive() async throws {
        let short = try await ReaderFixture(transcript: 4)
        short.attach(to: self, name: "Rewind transcript")
        XCTAssertGreaterThan(short.textLayers(), 0)
        short.close()
        let fixture = try await ReaderFixture(transcript: 1000)
        defer { fixture.close() }
        XCTAssertLessThan(fixture.textLayers(), 120)
        for step in 1...24 {
            try fixture.scroll(by: 4000)
            try await fixture.settle(milliseconds: 80)
            XCTAssertLessThan(fixture.textLayers(), 120, "Step \(step): rows behind the reader must be released")
        }
    }
}

@MainActor private final class ReaderFixture {
    let window: UIWindow
    private let previousWindow: UIWindow?

    init(chapters: Int = 0, bullets: Int = 0, sections: Bool = false, transcript: Int? = nil) async throws {
        let model = EchoNotesModel()
        let root: AnyView
        if let transcript {
            model.selectedSession = try Self.session(sources: transcript)
            root = AnyView(NavigationStack { EchoTranscriptReader(model: model, id: "note") })
        } else {
            model.selected = try Self.note(chapters: chapters, bullets: bullets, sections: sections)
            root = AnyView(EchoNoteReader(model: model, id: "note"))
        }
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        previousWindow = scene.windows.first { $0.isKeyWindow }
        window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        window.overrideUserInterfaceStyle = .light
        let defaults = try XCTUnwrap(UserDefaults(suiteName: "echo-reader-test-\(UUID().uuidString)"))
        window.rootViewController = UIHostingController(rootView: root
            .environment(AppModel(defaults: defaults)).environment(ConversationsModel())
            .environment(ListeningModel(storageRoot: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString),
                observeAudio: false, observeNetwork: false)))
        window.windowLevel = .alert + 1
        window.makeKeyAndVisible()
        try await settle()
    }

    private static func session(sources: Int) throws -> EchoSession {
        let time = "2026-10-20T08:00:00.000Z"
        let session: [String: Any] = [
            "id": "note", "startedAt": time, "endedAt": time, "status": "ready", "recordingCount": 1, "noteId": "note", "timeZone": "UTC", "title": "A long day",
            "speakers": ["status": "done", "count": 2],
            "transcription": (0..<sources).map { index in
                ["id": "s\(index)", "recordingId": "r", "utteranceId": "u\(index)", "speaker": "S\(index % 2)", "isSelf": false, "excludedFromMemory": false,
                 "text": "Fixture point \(index): what was said, in full, with enough words to wrap onto a second line.",
                 "startedAt": time, "endedAt": time, "timePrecision": "utterance"] as [String: Any]
            },
        ]
        return try JSONDecoder().decode(EchoSession.self, from: JSONSerialization.data(withJSONObject: session))
    }

    private static func note(chapters: Int, bullets: Int, sections: Bool) throws -> EchoNote {
        let time = "2026-10-20T08:00:00.000Z"
        let timeline: [[String: Any]] = (0..<chapters).map { chapter in
            ["heading": "Chapter \(chapter + 1)", "startedAt": time, "endedAt": time,
             "items": (0..<bullets).map { bullet in
                ["text": "Fixture point \(chapter)-\(bullet): a decision, its reason and who owns the next step.", "sourceIds": ["s\(bullet % 7)"],
                 "startedAt": time, "endedAt": time] as [String: Any]
             }]
        }
        let note: [String: Any] = [
            "id": "note", "status": "ready", "title": "A long day", "startedAt": time, "endedAt": "2026-10-20T16:00:00.000Z", "updatedAt": time,
            "document": ["title": "A long day", "overview": [["text": "The day in one paragraph.", "sourceIds": ["s0"]]],
                         "highlights": [["text": "One outcome worth remembering.", "sourceIds": ["s1"]]], "chapters": timeline,
                         "sections": sections ? [["heading": "Decisions", "kind": "topic", "items": [
                            ["lead": "Launch", "text": "Fixture point A: ship on Friday.", "sourceIds": ["s2"], "children": [["text": "Owner confirms the date.", "sourceIds": ["s3"]]]],
                            ["text": "Fixture point B: keep the beta open.", "sourceIds": ["s4"]]],
                            "table": ["columns": ["Option", "Cost"], "rows": [[["text": "A", "sourceIds": ["s5"]], ["text": "Low", "sourceIds": []]]]]]] : []],
        ]
        return try JSONDecoder().decode(EchoNote.self, from: JSONSerialization.data(withJSONObject: note))
    }

    func settle(milliseconds: Int = 500) async throws {
        window.layoutIfNeeded()
        try await Task.sleep(for: .milliseconds(milliseconds))
        window.layoutIfNeeded()
    }

    /// Drawn text layers in the scroll view: SwiftUI shows about two per row that exists and hides the layers of rows it released.
    func textLayers() -> Int {
        func count(_ layer: CALayer) -> Int {
            guard !layer.isHidden else { return 0 }
            return (String(describing: type(of: layer)).hasSuffix("DrawingLayer") ? 1 : 0) + (layer.sublayers ?? []).map(count).reduce(0, +)
        }
        return (try? scrollView()).map { count($0.layer) } ?? 0
    }

    /// Scrolls down by `distance`, stopping at the end of the content.
    func scroll(by distance: CGFloat) throws {
        let scroll = try scrollView()
        scroll.contentOffset.y = min(scroll.contentOffset.y + distance, max(0, scroll.contentSize.height - scroll.bounds.height + scroll.adjustedContentInset.bottom))
    }

    func scrollView(file: StaticString = #filePath, line: UInt = #line) throws -> UIScrollView {
        func descendants(_ view: UIView) -> [UIView] { [view] + view.subviews.flatMap(descendants) }
        return try XCTUnwrap(descendants(window).first { $0 is UIScrollView && $0.accessibilityIdentifier == "echo.note.reader" } as? UIScrollView
            ?? descendants(window).first { $0 is UIScrollView } as? UIScrollView, file: file, line: line)
    }

    func attach(to test: XCTestCase, name: String) {
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        let attachment = XCTAttachment(image: image)
        attachment.name = name
        attachment.lifetime = .keepAlways
        test.add(attachment)
    }

    func close() { window.isHidden = true; previousWindow?.makeKey() }
}
