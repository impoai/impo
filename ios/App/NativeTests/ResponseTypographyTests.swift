import XCTest
import UIKit
@testable import Instant
@testable import ImpoMarkdown

@MainActor final class ResponseTypographyTests: XCTestCase {
    private func render(_ source: String, size: CGFloat = 17) -> NSAttributedString {
        let config = MarkdownStyleConfig.resolve(layers: [.default, .latexDefault, ResponseTypography.theme(bodySize: size)], traitCollection: .current)
        return MarkdownRenderer.renderLaTeX(ResponseMath(source).renderedMarkdown, config: config)
    }

    private func style(_ word: String, in text: NSAttributedString) throws -> NSParagraphStyle {
        let range = (text.string as NSString).range(of: word)
        XCTAssertNotEqual(range.location, NSNotFound, text.string)
        return try XCTUnwrap(text.attribute(.paragraphStyle, at: range.location, effectiveRange: nil) as? NSParagraphStyle)
    }

    func testListsKeepProseLeadingAndSpaceBetweenItemsAtBothTextSizes() throws {
        for size: CGFloat in [17, 34] {
            let text = render("Body paragraph.\n\n- First item with enough text to wrap across multiple lines.\n- Second item.\n  - Nested item.\n- Last item.", size: size)
            let body = try style("Body", in: text)
            let first = try style("First", in: text)
            let second = try style("Second", in: text)
            let nested = try style("Nested", in: text)
            XCTAssertEqual(first.minimumLineHeight, body.minimumLineHeight)
            XCTAssertGreaterThanOrEqual(first.paragraphSpacing, 6 * size / 17)
            XCTAssertGreaterThanOrEqual(second.paragraphSpacing, 6 * size / 17)
            XCTAssertEqual(nested.minimumLineHeight, first.minimumLineHeight)
            XCTAssertGreaterThan(nested.headIndent, first.headIndent)
        }
    }

    func testProseAndHeadingsFollowRebyteRhythmAtBothTextSizes() throws {
        for size: CGFloat in [16, 32] {
            let text = render("First paragraph.\n\nSecond paragraph.\n\n## Section heading\n\nLast paragraph.", size: size)
            let paragraph = try style("First", in: text)
            XCTAssertEqual(paragraph.minimumLineHeight, ceil(size * 1.65))
            XCTAssertEqual(paragraph.paragraphSpacing, size, accuracy: 0.1)
            let range = (text.string as NSString).range(of: "Section heading")
            let heading = try XCTUnwrap(text.attribute(.font, at: range.location, effectiveRange: nil) as? UIFont)
            // The materials redesign sets section headings at 19 pt (component study, h3).
            XCTAssertEqual(heading.pointSize, 19 * size / 16, accuracy: 0.1)
        }
    }

    func testLooseListParagraphsRemainSeparate() throws {
        let text = render("- First paragraph.\n\n  Continued paragraph.\n\n- Next item.")
        XCTAssertTrue(text.string.contains("First paragraph.\nContinued paragraph."), text.string)
        XCTAssertGreaterThanOrEqual(try style("First", in: text).paragraphSpacing, 10)
        let continued = (text.string as NSString).range(of: "Continued")
        // Only the first paragraph of an item receives a visible marker.
        XCTAssertEqual(text.attribute(MarkdownAttribute.listContinuation, at: continued.location, effectiveRange: nil) as? Bool, true)
    }

    func testNestedListRestoresItsEnclosingQuoteStyle() throws {
        let text = render("> Intro.\n>\n> - Nested list.\n>\n> Back in the quote.")
        let intro = (text.string as NSString).range(of: "Intro.").location
        let after = (text.string as NSString).range(of: "Back in the quote.").location
        XCTAssertEqual(text.attribute(.foregroundColor, at: intro, effectiveRange: nil) as? UIColor,
            text.attribute(.foregroundColor, at: after, effectiveRange: nil) as? UIColor)
        XCTAssertEqual(try style("Intro.", in: text).headIndent, try style("Back in the quote.", in: text).headIndent)
    }

    func testInlineStylesKeepWordsAndChineseBoundaries() {
        let text = render("Keep **these words** apart, with *gentle emphasis* and `inline code`.\n\n中文 **重点** 与 English text，以及 $x^2$ 后面的内容。")
        let plain = MarkdownTextView.plainText(of: text, in: NSRange(location: 0, length: text.length))
        XCTAssertTrue(plain.contains("Keep these words apart, with gentle emphasis and inline code."), plain)
        XCTAssertTrue(plain.contains("中文 重点 与 English text，以及 $x^2$ 后面的内容。"), plain)
    }

    func testRenderedWordSpacesKeepTheirWidthAtLargerTextSizes() throws {
        for size: CGFloat in [17, 26, 34] {
            let text = render("Clear **word spacing** keeps English readable. 中文与 English 混排时，也要保留自然的间隔、标点和换行。", size: size)
            let view = ResponseMarkdownTextView()
            view.frame = CGRect(x: 0, y: 0, width: 334, height: 1000)
            view.setMarkdownAttributedText(text)
            view.layoutIfNeeded()
            let string = text.string as NSString
            for index in 0..<string.length where string.character(at: index) == 32 {
                let start = try XCTUnwrap(view.position(from: view.beginningOfDocument, offset: index))
                let end = try XCTUnwrap(view.position(from: start, offset: 1))
                let before = view.caretRect(for: start)
                let after = view.caretRect(for: end)
                // A space at a wrapped line boundary has no visible advance.
                guard abs(before.minY - after.minY) < 1, after.minX >= before.minX else { continue }
                let font = try XCTUnwrap(text.attribute(.font, at: index, effectiveRange: nil) as? UIFont)
                let expected = (" " as NSString).size(withAttributes: [.font: font]).width
                // Caret rectangles round positions to screen coordinates.
                XCTAssertGreaterThanOrEqual(after.minX - before.minX, expected - 1,
                    "Space at \(index) is compressed at \(size)pt")
            }
        }
    }

    func testTallTableMathDoesNotUseAClippingFixedLineHeight() throws {
        let text = render(#"""
        | Formula | Meaning |
        | --- | --- |
        | $\frac{1}{\sqrt{x+1}}$ | A fraction |
        """#)
        var table: TableAttachment?
        text.enumerateAttribute(.attachment, in: NSRange(location: 0, length: text.length)) { value, _, _ in
            table = (value as? TableAttachment) ?? table
        }
        let attachment = try XCTUnwrap(table)
        let cell = attachment.model.rows[1][0].attributedText
        let paragraph = try XCTUnwrap(cell.attribute(.paragraphStyle, at: 0, effectiveRange: nil) as? NSParagraphStyle)
        XCTAssertEqual(paragraph.maximumLineHeight, 0)
        XCTAssertGreaterThan(attachment.layout.rowHeights[1], attachment.layout.rowHeights[0])
    }

    func testQuotesHaveParagraphGapsAndCodeHasReadableLeading() throws {
        let text = render("> First quoted paragraph.\n>\n> Second quoted paragraph.\n\n```swift\nlet x = 1\nlet y = 2\n```")
        XCTAssertGreaterThanOrEqual(try style("First quoted", in: text).paragraphSpacing, 10)
        XCTAssertGreaterThanOrEqual(try style("let x", in: text).minimumLineHeight, 20)
    }
}
