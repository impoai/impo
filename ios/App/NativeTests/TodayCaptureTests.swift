import XCTest
import UIKit
import Combine
import Observation
import Vision
import PDFKit
import InstantClient
@testable import Instant

@MainActor final class TodayCaptureTests: XCTestCase {
    func testCardPublicationUsesCompletionThenCreationAndIgnoresInvalidDates() throws {
        let base = try JSONSerialization.jsonObject(with: JSONEncoder().encode(TodayPreview.briefs[0])) as! [String: Any]
        func published(_ completed: String?, created: String = "2026-11-06T10:00:00Z") throws -> Date? {
            var value = base
            value["completedAt"] = completed
            value["createdAt"] = created
            let brief = try JSONDecoder().decode(TodayBrief.self, from: JSONSerialization.data(withJSONObject: value))
            return TodayPresentation.publishedAt(brief)
        }
        let now = try XCTUnwrap(ServerDate.parse("2026-11-06T17:00:00Z"))
        let completed = try XCTUnwrap(published("2026-11-06T11:00:00-05:00"))
        XCTAssertEqual(RelativeTimeLabel.text(for: completed, now: now), "1h ago")
        XCTAssertEqual(try published(nil), ServerDate.parse("2026-11-06T10:00:00Z"))
        XCTAssertEqual(try published("invalid"), try published(nil))
        XCTAssertNil(try published("invalid", created: "invalid"))
        XCTAssertEqual(RelativeTimeLabel.text(for: now.addingTimeInterval(-300), now: now), "5m ago")
        XCTAssertEqual(RelativeTimeLabel.text(for: now.addingTimeInterval(30), now: now), "Just now")
    }
    func testPostHeaderShowsTheAgentAndThePostTime() throws {
        let base = try JSONSerialization.jsonObject(with: JSONEncoder().encode(TodayPreview.briefs[0])) as! [String: Any]
        func brief(_ fields: [String: Any]) throws -> TodayBrief {
            var value = base
            for (key, field) in fields { value[key] = field }
            return try JSONDecoder().decode(TodayBrief.self, from: JSONSerialization.data(withJSONObject: value))
        }
        let evening = try brief(["timeZone": "Asia/Shanghai", "localDate": "2026-11-28", "createdAt": "2026-11-28T13:00:00Z", "completedAt": "2026-11-28T13:41:00Z"])
        let published = try XCTUnwrap(ServerDate.parse("2026-11-28T13:41:00Z"))
        let clock = DateFormatter(); clock.timeZone = TimeZone(identifier: "Asia/Shanghai"); clock.dateStyle = .none; clock.timeStyle = .short
        XCTAssertEqual(TodayPresentation.postTime(evening, now: try XCTUnwrap(ServerDate.parse("2026-11-28T15:00:00Z"))), clock.string(from: published))
        XCTAssertEqual(TodayPresentation.postTime(evening, now: try XCTUnwrap(ServerDate.parse("2026-11-29T02:00:00Z"))), "Yesterday")
        XCTAssertEqual(TodayPresentation.postTime(evening, now: try XCTUnwrap(ServerDate.parse("2026-12-05T02:00:00Z"))), "Nov 28", "an older date this year has no year")
        XCTAssertEqual(TodayPresentation.postTime(evening, now: try XCTUnwrap(ServerDate.parse("2027-01-05T02:00:00Z"))), "Nov 28, 2026", "another year shows the year")
        let newYear = try brief(["timeZone": "Asia/Shanghai", "createdAt": "2025-12-31T16:30:00Z", "completedAt": "2025-12-31T17:00:00Z"])
        XCTAssertEqual(TodayPresentation.postTime(newYear, now: try XCTUnwrap(ServerDate.parse("2026-01-05T02:00:00Z"))), "Jan 1",
                       "01:00 on Jan 1 in Shanghai is this year there, though it is 2025 in UTC")
        let lateNight = try brief(["timeZone": "Asia/Shanghai", "createdAt": "2026-11-28T17:00:00Z", "completedAt": "2026-11-28T17:30:00Z"])
        XCTAssertEqual(TodayPresentation.postTime(lateNight, now: try XCTUnwrap(ServerDate.parse("2026-11-29T03:00:00Z"))),
                       clock.string(from: try XCTUnwrap(ServerDate.parse("2026-11-28T17:30:00Z"))), "01:30 in Shanghai is the same local day as 11:00")
        XCTAssertNil(TodayPresentation.postSource(try brief(["origin": "impo", "label": "Morning plan"])))
        XCTAssertNil(TodayPresentation.postSource(try brief(["origin": NSNull()])))
        XCTAssertEqual(TodayPresentation.postSource(try brief(["origin": "rewind", "label": "Rewind"])), "Rewind")
        XCTAssertEqual(TodayPresentation.postSource(try brief(["origin": "profile", "label": "Profile research"])), "Memory")
        XCTAssertEqual(TodayPresentation.postSource(try brief(["origin": "trigger", "label": "Weekly review"])), "Weekly review")
    }
    func testPostTextSelectsRangesAndKeepsItsLookAndLinks() throws {
        let view = SelectablePostText.textView(.body)
        XCTAssertTrue(view.isSelectable, "a long press selects a word with handles")
        XCTAssertFalse(view.isEditable)
        XCTAssertFalse(view.isScrollEnabled, "the feed scrolls, not the text")
        XCTAssertTrue(view.dataDetectorTypes.contains(.link), "links in the text stay tappable")
        XCTAssertTrue(SelectablePostText.textView(.title).accessibilityTraits.contains(.header))
        let large = UITraitCollection(preferredContentSizeCategory: .large)
        let bullets = SelectablePostText.text(.bullets, ["Call the bank", "Book the dentist"], struck: false, traits: large)
        XCTAssertEqual(bullets.string, "•\tCall the bank\n•\tBook the dentist")
        let paragraph = try XCTUnwrap(bullets.attribute(.paragraphStyle, at: 0, effectiveRange: nil) as? NSParagraphStyle)
        XCTAssertGreaterThan(paragraph.headIndent, 0, "a wrapped bullet line hangs under its text")
        let done = SelectablePostText.text(.title, ["Renew the passport"], struck: true, traits: large)
        XCTAssertEqual(done.attribute(.strikethroughStyle, at: 0, effectiveRange: nil) as? Int, NSUnderlineStyle.single.rawValue)
        XCTAssertNil(SelectablePostText.text(.title, ["Renew the passport"], struck: false, traits: large).attribute(.strikethroughStyle, at: 0, effectiveRange: nil))
        func size(_ category: UIContentSizeCategory) throws -> CGFloat {
            try XCTUnwrap(SelectablePostText.text(.body, ["A day"], struck: false, traits: UITraitCollection(preferredContentSizeCategory: category))
                .attribute(.font, at: 0, effectiveRange: nil) as? UIFont).pointSize
        }
        XCTAssertEqual(try size(.large), 16, accuracy: 0.5, "the body size, 16 pt, at the default text size")
        XCTAssertGreaterThan(try size(.accessibilityExtraExtraExtraLarge), try size(.large), "the text follows Dynamic Type")
    }
    func testEveningPicturePreviewDecodesItsPictureAndHasNoSuggestionMenu() throws {
        let picture = try XCTUnwrap(TodayPreview.briefs.first { $0.kind.hasPrefix("moments-") })
        let card = try XCTUnwrap(picture.content?.cards.first)
        XCTAssertEqual(card.media.map(\.fileId), [TodayPreview.pictureFileID])
        XCTAssertEqual(card.media.first?.mediaType, "image/png")
        XCTAssertFalse(card.media.first?.alt.isEmpty ?? true)
        XCTAssertEqual(try XCTUnwrap(card.media.first?.aspectRatio), 0.8, accuracy: 0.001)
        XCTAssertTrue(TodayPresentation.hidesFeedback(picture, card))
        let suggestion = try XCTUnwrap(TodayPreview.briefs.first { $0.kind == "evening" })
        XCTAssertFalse(TodayPresentation.hidesFeedback(suggestion, try XCTUnwrap(suggestion.content?.cards.first)))
        XCTAssertTrue(TodayPreview.briefs.filter { !$0.kind.hasPrefix("moments-") }.allSatisfy { $0.content?.cards.allSatisfy(\.media.isEmpty) ?? true })
        let stored = try JSONDecoder().decode(TodayBrief.self, from: JSONEncoder().encode(picture))
        XCTAssertEqual(stored.content?.cards.first?.media, card.media, "the picture survives the capture's encode and decode")
    }
    func testSourceDatesUseTheBriefTimeZoneAcrossMidnight() {
        let timestamp = "2026-09-27T17:00:00.000Z"
        XCTAssertTrue(TodayPresentation.timestamp(timestamp, timeZone: "Asia/Shanghai").contains("28"))
        XCTAssertTrue(TodayPresentation.timestamp(timestamp, timeZone: "UTC").contains("27"))
    }
    func testFullDayCaptureIncludesBothEditionsAndOffscreenContent() throws {
        let editions = TodayPreview.briefs.filter { $0.localDate == "2026-09-28" }
        XCTAssertEqual(editions.count, 3)
        let url = try TodayCaptureRenderer.export(date: "2026-09-28", briefs: editions)
        defer { try? FileManager.default.removeItem(at: url) }
        XCTAssertEqual(url.pathExtension, "png")
        let image = try XCTUnwrap(UIImage(contentsOfFile: url.path))
        let cgImage = try XCTUnwrap(image.cgImage)
        XCTAssertGreaterThan(cgImage.height, 3000, "The export must include cards below the viewport, across every edition")
        let request = VNRecognizeTextRequest(); request.recognitionLevel = .accurate
        try VNImageRequestHandler(cgImage: cgImage).perform([request])
        let text = (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }.joined(separator: "\n")
        XCTAssertTrue(text.contains("Impo"), text)
        XCTAssertTrue(text.contains("throughout your day"), "The last footer must be captured too")
        XCTAssertTrue(text.contains("Moments"), text)
        let attachment = XCTAttachment(contentsOfFile: url); attachment.name = "Full-day Moments capture"; attachment.lifetime = .keepAlways; add(attachment)
    }
    func testLabelIconNamesWhoPosted() throws {
        func icon(_ origin: String?) throws -> String {
            var value = try JSONSerialization.jsonObject(with: JSONEncoder().encode(TodayPreview.briefs[0])) as! [String: Any]
            value["origin"] = origin
            return TodayPresentation.symbol(try JSONDecoder().decode(TodayBrief.self, from: JSONSerialization.data(withJSONObject: value)))
        }
        XCTAssertEqual(try ["impo", "rewind", "trigger", "profile", "connection", "later", nil].map(icon),
                       ["sparkles", "history", "clock-3", "circle-user", "plug", "sparkles", "sparkles"])
    }
    func testCaptureLineNamesThePostAtTheLineAndNeverPublishes() throws {
        let briefs = TodayPreview.briefs.filter { $0.content != nil }
        let later = try XCTUnwrap(briefs.firstIndex { $0.localDate != briefs[0].localDate }, "The fixture needs posts on two days")
        let line = TodayCaptureLine()
        XCTAssertEqual(line.date(in: briefs), briefs[0].localDate, "Before layout: the first post with content")
        line.mark(briefs[0].id, above: false)
        XCTAssertEqual(line.date(in: briefs), briefs[0].localDate, "Nothing above the line: the first post below it")
        for brief in briefs[..<later] { line.mark(brief.id, above: true) }
        line.mark(briefs[later].id, above: false)
        XCTAssertEqual(line.date(in: briefs), briefs[later - 1].localDate, "The last post above the line")
        line.mark(briefs[later].id, above: true)
        XCTAssertEqual(line.date(in: briefs), briefs[later].localDate)
        line.mark(briefs[later].id, above: false)
        XCTAssertEqual(line.date(in: briefs), briefs[later - 1].localDate, "A crossing back is undone")
        // A post that left the feed (deleted, withdrawn, another space) is never chosen, even if it was marked last.
        line.mark("gone", above: true)
        XCTAssertEqual(line.date(in: briefs), briefs[later - 1].localDate)
        XCTAssertEqual(line.date(in: Array(briefs[later...])), briefs[later].localDate, "Only posts still in the feed count")
        // Feed order decides, not the order of the marks.
        let reordered = Array(briefs[later...]) + Array(briefs[..<later])
        XCTAssertEqual(line.date(in: reordered), briefs[later - 1].localDate, "The last post above the line in feed order")
        // A space switch starts a new line: nothing measured, so the first post with content.
        XCTAssertEqual(TodayCaptureLine().date(in: Array(briefs[later...])), briefs[later].localDate)
        XCTAssertNil(TodayCaptureLine().date(in: []))
        // A plain reference SwiftUI cannot observe: marking a crossing never renders the feed (iOS 274 hang).
        XCTAssertFalse((line as AnyObject) is any Observable)
        XCTAssertFalse((line as AnyObject) is any ObservableObject)
    }
    func testNoCaptureForEmptyOrUnfinishedDay() {
        XCTAssertThrowsError(try TodayCaptureRenderer.export(date: "2026-09-28", briefs: []))
    }
    func testPostExportUsesTheExplicitFormat() throws {
        let brief = try XCTUnwrap(TodayPreview.briefs.first { $0.content != nil })
        let pdf = try TodayCaptureRenderer.export(date: brief.localDate, briefs: [brief], format: .pdf)
        defer { try? FileManager.default.removeItem(at: pdf) }
        let image = try TodayCaptureRenderer.export(date: brief.localDate, briefs: [brief], format: .image)
        defer { try? FileManager.default.removeItem(at: image) }
        XCTAssertEqual(pdf.pathExtension, "pdf")
        XCTAssertNotNil(PDFDocument(url: pdf))
        XCTAssertEqual(image.pathExtension, "png")
        XCTAssertNotNil(UIImage(contentsOfFile: image.path))
    }
    func testVeryLongDayExportsCompletePDFInsteadOfClipping() throws {
        let edition = try XCTUnwrap(TodayPreview.briefs.first { $0.kind == "evening" })
        let base = try JSONSerialization.jsonObject(with: JSONEncoder().encode(edition)) as! [String: Any]
        let rows = try (0..<30).map { index -> TodayBrief in
            var value = base; value["id"] = "long-\(index)"
            // The exported post heading uses the label; the legacy content title is not rendered.
            value["label"] = "Complete edition \(index + 1)"
            return try JSONDecoder().decode(TodayBrief.self, from: JSONSerialization.data(withJSONObject: value))
        }
        let url = try TodayCaptureRenderer.export(date: "2026-09-28", briefs: rows)
        defer { try? FileManager.default.removeItem(at: url) }
        XCTAssertEqual(url.pathExtension, "pdf")
        let document = try XCTUnwrap(CGPDFDocument(url as CFURL))
        XCTAssertGreaterThan(document.numberOfPages, 16)
        let pdf = try XCTUnwrap(PDFDocument(url: url))
        let text = try XCTUnwrap(pdf.string)
        for index in 1...30 { XCTAssertTrue(text.contains("Complete edition \(index)"), "Edition \(index) must appear in the PDF") }
        XCTAssertTrue(text.contains("throughout your day"), "The final footer must also survive PDF pagination")
        // Text extraction includes off-page glyphs. Rasterize the actual first/last pages
        // to catch reversed pagination or upside-down drawing in UIKit's PDF context.
        for (index, expected) in [(0, "Complete edition 1"), (pdf.pageCount - 1, "throughout your day")] {
            let pageImage = try XCTUnwrap(pdf.page(at: index)?.thumbnail(of: CGSize(width: 860, height: 2000), for: .mediaBox))
            let request = VNRecognizeTextRequest(); request.recognitionLevel = .accurate
            try VNImageRequestHandler(cgImage: XCTUnwrap(pageImage.cgImage)).perform([request])
            let visible = (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }.joined(separator: "\n")
            XCTAssertTrue(visible.contains(expected), "Page \(index + 1) must be upright and in order: \(visible)")
            let pageAttachment = XCTAttachment(image: pageImage); pageAttachment.name = "PDF page \(index + 1)"; pageAttachment.lifetime = .keepAlways; add(pageAttachment)
        }
        let attachment = XCTAttachment(contentsOfFile: url); attachment.name = "Complete long-day PDF"; attachment.lifetime = .keepAlways; add(attachment)
    }
}
