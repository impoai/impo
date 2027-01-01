import XCTest
import ImageIO
import UIKit
@testable import ResponseText
@testable import Instant
import InstantClient

final class ResponseDocumentTests: XCTestCase {
    func testLogarithmicDifferentiationPreservesBackslashDelimitersAndCommands() {
        let source = #"""
        ## 对数求导

        比如 \(y=x^x\)，先取对数：

        \[
        \ln y=x\ln x
        \]

        两边求导：

        \[
        \frac{y'}{y}=\ln x+1
        \]

        所以 **结果** 是 $y'=x^x(\ln x+1)$。
        """#
        let result = ResponseDocument(source)
        XCTAssertEqual(result.blocks.count, 6)
        guard case .heading(2, let heading) = result.blocks[0] else { return XCTFail("Expected heading") }
        XCTAssertEqual(heading.plain, "对数求导")
        guard case .paragraph(let inline) = result.blocks[1], case .math(let formula) = result.blocks[2] else { return XCTFail("Expected inline and display equations") }
        XCTAssertTrue(inline.latex?.contains(#"\(y=x^x\)"#) == true)
        XCTAssertTrue(formula.contains(#"\ln y=x\ln x"#))
        XCTAssertTrue(result.plainText.contains(#"\frac{y'}{y}"#))
        XCTAssertFalse(result.plainText.contains("IMPOMATHTOKEN"))
        XCTAssertFalse(result.plainText.contains("**"))
    }

    func testGFMTableAndNestedListProduceReadableSelectableText() {
        let result = ResponseDocument(#"""
        | Item | Amount | Formula |
        | :--- | ---: | :---: |
        | **Tea** | 12 | $x^2$ |
        | A\|B | 8 | `a+b` |

        3. First
           - Nested item
        4. Next

        > A quoted **idea**.
        """#)
        guard case .table(let header, let columns, let rows) = result.blocks[0] else { return XCTFail("Expected table") }
        XCTAssertEqual(header.map(\.plain), ["Item", "Amount", "Formula"])
        XCTAssertEqual(columns, [.leading, .trailing, .center])
        XCTAssertEqual(rows[1][0].plain, "A|B")
        XCTAssertNotNil(rows[0][2].latex)
        XCTAssertTrue(result.plainText.contains("Tea\t12\t$x^2$"))
        guard case .list(let entries) = result.blocks[1] else { return XCTFail("Expected list") }
        XCTAssertEqual(entries.map(\.marker), ["3.", "4."])
        guard case .list = entries[0].blocks[1] else { return XCTFail("Nested list lost") }
        XCTAssertTrue(result.plainText.contains("A quoted idea."))
        guard case .quote(let quote) = result.blocks[2], case .paragraph(let value) = quote[0] else { return XCTFail("Expected quote") }
        XCTAssertFalse(value.markdown.hasPrefix(">"))
        XCTAssertEqual(ResponseDocument("How's your day?").plainText, "How's your day?")
    }

    func testCurrencyEscapesAndCodeNeverBecomeMath() {
        let source = #"""
        Pay $5 and $10. Escaped \$x\$ stays literal. Use `$y$` in code.

        ```latex
        \[x^2\]
        $ignored$
        ```

        ~~~~text
        ```
        $also_ignored$
        ~~~~
        """#
        let result = ResponseDocument(source)
        guard case .paragraph(let inline) = result.blocks[0] else { return XCTFail("Expected prose") }
        XCTAssertNil(inline.latex)
        XCTAssertTrue(inline.plain.contains("Pay $5 and $10"))
        guard case .code("latex", let code) = result.blocks[1] else { return XCTFail("Expected code") }
        XCTAssertEqual(code, "\\[x^2\\]\n$ignored$")
        XCTAssertTrue(result.plainText.contains("```\n$also_ignored$"))
    }

    func testStreamingIncompleteMarkupAndMathRecoverWithoutLosingSource() {
        let partial = ResponseDocument("```swift\nlet x = 1\n")
        XCTAssertEqual(partial.blocks, [.code("swift", "let x = 1")])
        let prefix = #"Before \[\frac{1}{2}"#
        XCTAssertTrue(ResponseDocument(prefix).plainText.contains(#"\[\frac{1}{2}"#))
        let complete = ResponseDocument(prefix + #"\] after"#)
        XCTAssertEqual(complete.blocks.count, 3)
        guard case .math = complete.blocks[1] else { return XCTFail("Display equation must stand alone") }
        XCTAssertTrue(complete.plainText.contains(#"\[\frac{1}{2}\]"#))
        XCTAssertTrue(complete.plainText.hasSuffix("after"))
        XCTAssertEqual(ResponseDocument("| A | B |\n| ---").blocks.count, 1)
    }

    func testCompoundExponentInTableReachesOfflineMathRenderer() throws {
        let document = ResponseDocument("| F | D |\n| --- | --- |\n| x | $nx^{n-1}$ |")
        guard case .table(_, _, let rows) = document.blocks[0] else { return XCTFail("Expected table") }
        XCTAssertEqual(rows[0][1].latex, "$nx^{n-1}$")
        for formula in ["nx^{n-1}", "x^{2}", "x^{-1}", "x^{n+1}", #"\frac{1}{2}"#, #"\sqrt{x+1}"#] {
            let result = NativeMathAttachmentRenderer.render(formula, display: false, fontSize: 17, color: .black)
            XCTAssertNotNil(result, formula)
            XCTAssertGreaterThan(result?.image.size.height ?? 0, 0)
        }
    }

    func testLongChineseResponseKeepsTheWholeSelectionSnapshot() {
        let source = (1...300).map { "## Section \($0)\n\n中文段落 \($0)，**important** details.\n\n\\[x_{\($0)}^2\\]" }.joined(separator: "\n\n")
        let document = ResponseDocument(source)
        XCTAssertEqual(document.blocks.count, 900)
        XCTAssertTrue(document.plainText.hasPrefix("Section 1"))
        XCTAssertTrue(document.plainText.contains("中文段落 300，important details."))
        XCTAssertTrue(document.plainText.hasSuffix(#"\[x_{300}^2\]"#))
    }
}

/// Copy blocks and reply links (contracts/reply-parts.md).
@MainActor final class ReplyPartsTests: XCTestCase {
    func testLinkUpdateNoticeRequiresAnUnrecognizedImpoAction() {
        let text = "[Play](ai.impo://arcade/go) and [Read](AI.IMPO://family/books/1)"
        let parts = ReplyParts(text + "\n\n- [Yes](ai.impo://reply)")
        XCTAssertTrue(parts.linkNeedsUpdate)
        XCTAssertEqual(parts.choices, ["Yes"])
        XCTAssertEqual(ResponseDocument(text).plainText, "Play and Read")
        XCTAssertTrue(ReplyParts("[Try](ai.impo://reply/v2)").linkNeedsUpdate)
        XCTAssertTrue(ReplyParts("[One][id]\n\n[id]: ai.impo://later/task").linkNeedsUpdate)
        for source in ["`[Go](ai.impo://new)`", "~~~\n[Go](ai.impo://new)\n~~~", "![Art](ai.impo://new)",
                       "[Web](https://example.org/ai.impo://new)", "[Unknown](custom://new)", "[Bad](ai.impo://user@new)",
                       "[Photo](ai.impo://photos/other/1)", "[Trail](ai.impo://family/trail/person)",
                       "[Photos](ai.impo://family/photos/1)", "[File](ai.impo://files/file?v=2)", "[Yes](AI.IMPO://reply)"] {
            XCTAssertFalse(ReplyParts(source).linkNeedsUpdate, source)
        }
        for host in ["callback", "share", "join", "triggers", "listening", "photos", "phone", "rewind", "sticker"] {
            XCTAssertFalse(ResponseDocument.needsUpdate("ai.impo://\(host)"))
        }
    }

    func testTrailingListOfReplyLinksBecomesChipsInListOrder() {
        let parts = ReplyParts("""
        Here is a draft.

        - [Make it more formal](ai.impo://reply)
        - [**Shorter**](AI.IMPO://reply)
        1. [Translate it](ai.impo://reply)
        """)
        XCTAssertEqual(parts.choices, ["Translate it"], "Only the last list is the trailing list")
        let chips = ReplyParts("Here is a draft.\n\n- [Make it more formal](ai.impo://reply)\n- [**Shorter**](AI.IMPO://reply)\n")
        XCTAssertEqual(chips.choices, ["Make it more formal", "Shorter"])
        XCTAssertEqual(chips.body, "Here is a draft.")
        XCTAssertEqual(chips.readableChoices, "Make it more formal\nShorter")
        XCTAssertEqual(ReplyParts("- [Yes](ai.impo://reply)\n- [No](ai.impo://reply)").body, "")
    }

    func testOtherListsStayInTheText() {
        for source in [
            "- [Yes](ai.impo://reply)\n- No",                          // an item that is not a reply link
            "- [Yes](ai.impo://reply) please\n- [No](ai.impo://reply)", // text beside the link
            "- [Docs](https://impo.ai)\n- [No](ai.impo://reply)",       // a web link
            "- [Yes](ai.impo://reply)\n\nThen tell me more.",           // not at the end
            "> - [Yes](ai.impo://reply)",                               // inside a quote
            "- [Yes](ai.impo://reply/extra)",                           // another ai.impo link
        ] {
            let parts = ReplyParts(source)
            XCTAssertEqual(parts.choices, [], source)
            XCTAssertEqual(parts.body, source, source)
        }
    }

    func testChipCutKeepsEquationsBeforeTheList() {
        let parts = ReplyParts(#"""
        The result is

        \[
        \frac{y'}{y}=\ln x+1
        \]

        - [Explain the steps](ai.impo://reply)
        """#)
        XCTAssertEqual(parts.choices, ["Explain the steps"])
        XCTAssertEqual(parts.body, "The result is\n\n\\[\n\\frac{y'}{y}=\\ln x+1\n\\]")
    }

    func testBlockquoteCopyTextIsReadableWithoutMarkdown() {
        let parts = ReplyParts("""
        Send this:

        > Hi **Sam**, see the [draft](https://impo.ai).
        > It is short.
        >
        > Thanks, $x^2$ and `code`.
        >
        > > A nested quote has no button of its own.

        - Point

          > A quote in a list item is still an outer quote.
        """)
        XCTAssertEqual(parts.quotes, [
            "Hi Sam, see the draft. It is short.\n\nThanks, $x^2$ and code.\n\nA nested quote has no button of its own.",
            "A quote in a list item is still an outer quote.",
        ])
        XCTAssertEqual(ReplyParts("No quotes here.").quotes, [])
    }

    func testMainChatKeepsReplyLinksWhileOneShotActionsRequireTheNewestReply() {
        let older = ChatMessage(id: "a1", role: "assistant", text: "Old", status: "completed")
        let user = ChatMessage(id: "u1", role: "user", text: "Hi", status: "completed")
        let newest = ChatMessage(id: "a2", role: "assistant", text: "New", status: "completed")
        XCTAssertEqual([older, user, newest].filter(ReplyParts.offersMainChatLinks).map(\.id), ["a1", "a2"])
        XCTAssertEqual(ReplyParts.oneShotMessageID(in: [older, user, newest], running: false), "a2")
        XCTAssertNil(ReplyParts.oneShotMessageID(in: [older, user, newest], running: true))
        var streaming = newest; streaming.status = "streaming"
        XCTAssertFalse(ReplyParts.offersMainChatLinks(streaming))
        XCTAssertNil(ReplyParts.oneShotMessageID(in: [older, user, streaming], running: false))
        var failed = newest; failed.status = "failed"
        XCTAssertFalse(ReplyParts.offersMainChatLinks(failed))
        XCTAssertNil(ReplyParts.oneShotMessageID(in: [older, user, failed], running: false), "An older reply never takes over")
        XCTAssertNil(ReplyParts.oneShotMessageID(in: [user], running: false))
    }

    func testReplyLinkRendersAsLinkOnlyWhenActive() {
        func links(active: Bool) -> [String] {
            let config = MarkdownStyleConfig.resolve(layers: [.default, ResponseTypography.theme(bodySize: 16, replyLinks: active)], traitCollection: .current)
            let text = MarkdownRenderer.render("Say [Yes](ai.impo://reply), see [docs](https://impo.ai) or [open](ai.impo://other).", config: config)
            var found: [String] = []
            text.enumerateAttribute(.link, in: NSRange(location: 0, length: text.length)) { value, range, _ in
                if value != nil { found.append((text.string as NSString).substring(with: range)) }
            }
            return found
        }
        XCTAssertEqual(links(active: true), ["Yes", "docs"])
        XCTAssertEqual(links(active: false), ["docs"])
    }

    func testDriveLinksRenderAsLinksOutsideCodeOnly() {
        let file = "ai.impo://files/1a671a91-ada4-4ab6-8ccf-ad0c3340494f"
        let version = file + "?v=c1da03dc-b4b1-4228-9683-25405c56550d"
        let markdown = "Open [Story.md](\(file)) or [Version 1](\(version)). ` [Code](\(file)) ` [Invalid](ai.impo://files/invalid)"
        let links = ResponseDocument.driveLinks(in: markdown)
        XCTAssertEqual(links.map(\.label), ["Story.md", "Version 1"])
        XCTAssertEqual(links.map { $0.url.absoluteString }, [file, version])

        let theme = ResponseTypography.theme(bodySize: 16, customURLs: Set(links.map { $0.url.absoluteString }))
        let config = MarkdownStyleConfig.resolve(layers: [.default, theme], traitCollection: .current)
        let text = MarkdownRenderer.render(markdown, config: config)
        var found: [String] = []
        text.enumerateAttribute(.link, in: NSRange(location: 0, length: text.length)) { value, range, _ in
            if value != nil { found.append((text.string as NSString).substring(with: range)) }
        }
        XCTAssertEqual(found, ["Story.md", "Version 1"])
    }

    func testOuterQuotesAreIndexedAndKeepRoomForTheirButton() throws {
        let config = MarkdownStyleConfig.resolve(layers: [.default, ResponseTypography.theme(bodySize: 16)], traitCollection: .current)
        let text = MarkdownRenderer.render("> First\n>\n> > Nested\n\nBetween\n\n> Second", config: config)
        var indexes: [Int] = []
        text.enumerateAttribute(MarkdownAttribute.blockquoteIndex, in: NSRange(location: 0, length: text.length)) { value, _, _ in
            if let index = value as? Int, indexes.last != index { indexes.append(index) }
        }
        XCTAssertEqual(indexes, [0, 1])
        let first = (text.string as NSString).range(of: "First")
        let style = try XCTUnwrap(text.attribute(.paragraphStyle, at: first.location, effectiveRange: nil) as? NSParagraphStyle)
        XCTAssertEqual(style.tailIndent, -ResponseTypography.quoteTrailingInset)

        let view = ResponseMarkdownTextView()
        view.frame = CGRect(x: 0, y: 0, width: 320, height: 600)
        view.setMarkdownAttributedText(text)
        view.layoutIfNeeded()
        let frames = view.blockquoteFrames()
        XCTAssertEqual(frames.count, 2)
        XCTAssertLessThan(frames[0].maxY, frames[1].minY)
        XCTAssertEqual(frames[0].width, 320)
    }

    func testWholeReplyCopyEndsWithTheChipLabels() {
        let parts = ReplyParts("Pick one, or [skip](ai.impo://reply).\n\n- [Yes](ai.impo://reply)\n- [No](ai.impo://reply)")
        let view = ResponseMarkdownTextView()
        view.setMarkdownAttributedText(MarkdownRenderer.render(parts.body, config: .baseline()))
        view.messageMenu.readableSuffix = parts.readableChoices
        view.pasteboard = .withUniqueName()
        defer { UIPasteboard.remove(withName: view.pasteboard.name) }
        view.messageMenu.copyResponse()
        XCTAssertEqual(view.pasteboard.string, "Pick one, or skip.\n\nYes\nNo")
        XCTAssertEqual(view.messageMenu.readableResponse(), "Pick one, or skip.\n\nYes\nNo")
        let html = String(data: view.pasteboard.data(forPasteboardType: "public.html") ?? Data(), encoding: .utf8) ?? ""
        XCTAssertTrue(html.hasSuffix("<p>Yes<br>No</p></html>"), html)
    }

    private func block(_ id: String, summary: String = "S") -> String {
        "```impo-widget\n" + #"{"kind":"widget","schemaVersion":4,"catalog":"impo.native.v4","surfaceId":"\#(id)","summary":"\#(summary)","document":"{}"}"# + "\n```"
    }

    func testWidgetBlocksShowInPlaceInReadingOrder() throws {
        let text = "Spending rose.\n\n\(block("chart", summary: "Spending by month"))\n\nDining doubled.\n\n```json\n{\"not\": \"a widget\"}\n```\n\n\(block("chart", summary: "Again"))\n\n```impo-widget\nnot json\n```\n\nDone, see [old](ai.impo://widget/gone)."
        let layout = ReplyLayout(text: text)
        XCTAssertEqual(layout.segments.map(\.id), ["text.0", "widget.1.chart", "text.2", "widget.3.chart", "text.4"])
        XCTAssertEqual(layout.segments[0], .text("Spending rose.", ordinal: 0))
        // Other code stays text; an unreadable widget block shows nothing; an old widget link is just a link.
        XCTAssertEqual(layout.segments[2], .text("Dining doubled.\n\n```json\n{\"not\": \"a widget\"}\n```", ordinal: 2))
        XCTAssertEqual(layout.segments[4], .text("Done, see [old](ai.impo://widget/gone).", ordinal: 4))
        // Copy and Share read each widget as its summary.
        XCTAssertEqual(layout.readableAfterFirstText, "Spending by month\n\nDining doubled.\n\n{\"not\": \"a widget\"}\n\nAgain\n\nDone, see old.")
    }

    func testMapFirstCopyIncludesAllLabelsEvenWithoutAMarkdownView() {
        let link = "[Space Needle, Seattle](ai.impo://map)"
        let only = ReplyLayout(text: link)
        XCTAssertTrue(only.mapBeforeFirstText)
        XCTAssertEqual(only.readableText, "Space Needle, Seattle")
        let first = ReplyLayout(text: link + "\n\nWalk here.")
        XCTAssertTrue(first.mapBeforeFirstText)
        XCTAssertEqual(first.readableText, "Space Needle, Seattle\n\nWalk here.")
        XCTAssertFalse(ReplyLayout(text: "Walk here.\n\n" + link).mapBeforeFirstText)
    }

    func testReplyMapGroupsOnlyExplicitPlaceLabelsAndOpensASafeSearch() throws {
        let names = ["Pike Place Market, Seattle", "Café A+B & Co, Seattle"]
        let links = names.map { "- [\($0)](ai.impo://map)" }.joined(separator: "\n")
        let layout = ReplyLayout(text: "Two stops.\n\n\(links)\n\nWalk between them.")
        XCTAssertEqual(layout.segments.map(\.id), ["text.0", "map.1", "text.2"])
        XCTAssertEqual(layout.segments[1], .map(places: names, ordinal: 1))
        XCTAssertEqual(layout.readableText, "Two stops.\n\n\(names.joined(separator: "\n"))\n\nWalk between them.")
        XCTAssertFalse(try XCTUnwrap(layout.readableAfterFirstText).contains("ai.impo"))
        let search = try XCTUnwrap(ReplyMapCard.searchURL(names[1]))
        XCTAssertEqual(search.absoluteString, "https://www.google.com/maps/search/?api=1&query=Caf%C3%A9%20A%2BB%20%26%20Co%2C%20Seattle")
        for invalid in ["Try \(links.components(separatedBy: "\n")[0])", "~~~\n\(links)\n~~~", "[A|B](ai.impo://map)", "[A](ai.impo://map?x)",
                        "[https://example.org](ai.impo://map)", "[37.1,-122.4](ai.impo://map)"] {
            XCTAssertEqual(ReplyLayout(text: invalid).segments, [.text(invalid, ordinal: 0)])
        }
    }

    func testATrailLinkAloneOnItsLineIsAMapCard() throws {
        let id = "6f9619ff-8b86-d011-b42d-00c04fc964ff"
        let link = "ai.impo://family/trail/\(id)?from=2026-11-18T07:00:00.000Z&to=2026-11-18T09:00:00.000Z"
        let text = "Leo left school at 3:40.\n\n[Leo, 3–5 pm](\(link))\n\nHe got home at 4:50. See [his route](\(link)) again.\n\n```\n[Leo](\(link))\n```\n\n- [Mei, today](ai.impo://family/trail/\(id)?from=2026-11-18T00:00:00Z&to=2026-11-18T09:00:00Z)\n\n[Bad](ai.impo://family/trail/leo?from=x&to=y)"
        let layout = ReplyLayout(text: text)
        XCTAssertEqual(layout.segments.map(\.id), ["text.0", "trail.1", "text.2", "trail.3", "text.4"])
        guard case .trail(let label, let parsed, _) = layout.segments[1] else { return XCTFail("a trail card") }
        XCTAssertEqual(label, "Leo, 3–5 pm")
        XCTAssertEqual(parsed.member, id)
        XCTAssertEqual(parsed.to, "2026-11-18T09:00:00.000Z")
        // In a sentence or in code it stays text; a list item alone on its line is a card; an unreadable link stays text.
        guard case .text(let middle, _) = layout.segments[2] else { return XCTFail("text") }
        XCTAssertTrue(middle.contains("See [his route]") && middle.contains("```\n[Leo]"))
        guard case .trail(let second, _, _) = layout.segments[3] else { return XCTFail("a list item card") }
        XCTAssertEqual(second, "Mei, today")
        XCTAssertEqual(layout.segments[4], .text("[Bad](ai.impo://family/trail/leo?from=x&to=y)", ordinal: 4))
        XCTAssertEqual(layout.readableAfterFirstText?.components(separatedBy: "\n\n").first, "Leo, 3–5 pm", "Copy reads the card as its label")
    }

    func testAFamilyPhotosLinkAloneOnItsLineIsAPhotoRow() throws {
        let a = "6f9619ff-8b86-d011-b42d-00c04fc964ff", b = "0e9a2b1c-1d2e-4f50-8a6b-7c8d9e0f1a2b"
        let text = "Mia took these at the park.\n\n[3 photos from the park](ai.impo://family/photos/\(a),\(b))\n\nSee [them](ai.impo://family/photos/\(a)) too.\n\n[Bad](ai.impo://family/photos/park)"
        let layout = ReplyLayout(text: text)
        XCTAssertEqual(layout.segments.map(\.id), ["text.0", "photos.1", "text.2"])
        guard case .photos(let label, let link, _) = layout.segments[1] else { return XCTFail("a photo row") }
        XCTAssertEqual(label, "3 photos from the park")
        XCTAssertEqual(link.ids, [a, b])
        guard case .text(let rest, _) = layout.segments[2] else { return XCTFail("text") }
        XCTAssertTrue(rest.contains("See [them]") && rest.contains("[Bad]"), "in a sentence or unreadable, it stays text")
        XCTAssertEqual(layout.readableAfterFirstText?.components(separatedBy: "\n\n").first, "3 photos from the park")
    }

    func testSharedPhotoThumbnailsAreUprightSmallAndCarryNoMetadata() throws {
        // A 3000 × 2000 picture shown rotated (as a phone held upright stores it): the thumbnail is 427 × 640.
        let base = UIGraphicsImageRenderer(size: CGSize(width: 3000, height: 2000), format: { let f = UIGraphicsImageRendererFormat(); f.scale = 1; return f }())
            .image { context in UIColor.systemGreen.setFill(); context.fill(CGRect(x: 0, y: 0, width: 3000, height: 2000)) }
        let rotated = UIImage(cgImage: try XCTUnwrap(base.cgImage), scale: 1, orientation: .right)
        let encoded = try XCTUnwrap(ImageEncoder.preview(of: rotated))
        XCTAssertEqual([encoded.width, encoded.height], [426, 640])
        XCTAssertLessThanOrEqual(encoded.data.count, ImageEncoder.previewBytes)
        let source = try XCTUnwrap(CGImageSourceCreateWithData(encoded.data as CFData, nil))
        let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any] ?? [:]
        XCTAssertNil(properties[kCGImagePropertyGPSDictionary], "no GPS")
        XCTAssertNil(properties[kCGImagePropertyExifDictionary].flatMap { ($0 as? [CFString: Any])?[kCGImagePropertyExifDateTimeOriginal] }, "no capture time")
        XCTAssertEqual((properties[kCGImagePropertyOrientation] as? Int) ?? 1, 1, "upright pixels, no orientation tag")
    }

    func testCameraPhotosUploadAsTheSendCopy() throws {
        let base = UIGraphicsImageRenderer(size: CGSize(width: 4032, height: 3024), format: { let f = UIGraphicsImageRendererFormat(); f.scale = 1; return f }())
            .image { context in UIColor.systemBlue.setFill(); context.fill(CGRect(x: 0, y: 0, width: 4032, height: 3024)) }
        let upright = UIImage(cgImage: try XCTUnwrap(base.cgImage), scale: 1, orientation: .right)
        let copy = try XCTUnwrap(ImageEncoder.sendCopy(of: upright))
        XCTAssertEqual([copy.width, copy.height], [1536, 2048])
        XCTAssertLessThanOrEqual(copy.data.count, ImageEncoder.sendBytes)
        let small = UIGraphicsImageRenderer(size: CGSize(width: 300, height: 200), format: { let f = UIGraphicsImageRendererFormat(); f.scale = 1; return f }())
            .image { context in UIColor.systemBlue.setFill(); context.fill(CGRect(x: 0, y: 0, width: 300, height: 200)) }
        XCTAssertEqual(ImageEncoder.sendCopy(of: small).map { [$0.width, $0.height] }, [300, 200])
    }

    func testTrailStopsJoinPointsAtTheSamePlace() {
        let leo = FamilyPerson(userId: "u", name: "Leo")
        func point(_ minute: Int, _ place: String?) -> FamilyLocation {
            FamilyLocation(latitude: 39.9, longitude: 116.3, accuracy: 10, at: "2026-11-18T07:\(String(format: "%02d", minute)):00Z", place: place)
        }
        let trail = FamilyTrail(person: leo, from: "2026-11-18T07:00:00Z", to: "2026-11-18T08:00:00Z",
                                points: [point(0, "School"), point(5, "School"), point(10, nil), point(20, "Main Street"), point(30, "Home"), point(40, "Home")])
        XCTAssertEqual(FamilyTrailStops.stops(trail).map(\.place), ["School", "Main Street", "Home"])
        XCTAssertEqual(FamilyTrailStops.stops(trail).first?.end, FamilyDates.parse("2026-11-18T07:10:00Z"), "an unnamed point joins the stop before it")
        XCTAssertTrue(FamilyTrailCard.summary(trail).hasPrefix("School → Home · "))
    }

    func testTextWithoutWidgetBlocksIsOneBlock() {
        XCTAssertEqual(ReplyLayout(text: "Plain answer.").segments, [.text("Plain answer.", ordinal: 0)])
        XCTAssertEqual(ReplyLayout(text: "").segments, [])
        XCTAssertEqual(ReplyLayout(text: "\(block("only"))").segments.map(\.id), ["widget.0.only"])
    }

    func testMadeStickerLinksPlayWhereverTheModelPutsThem() {
        let id = "made/0123456789abcdef01234567"
        let link = "[Boba cat](ai.impo://sticker/\(id))"
        XCTAssertEqual(ReplyLayout(text: "Here it is.\n\(link)").segments,
                       [.text("Here it is.", ordinal: 0), .sticker(label: "Boba cat", id: id, ordinal: 1)])
        XCTAssertEqual(ReplyLayout(text: "做好了：\(link)，喜欢吗？").segments,
                       [.text("做好了：Boba cat，喜欢吗？", ordinal: 0), .sticker(label: "Boba cat", id: id, ordinal: 1)], "a link in a sentence keeps its label and plays after the line")
        XCTAssertEqual(ReplyLayout(text: "!\(link)\n\n- **\(link)** 🎉").segments,
                       [.sticker(label: "Boba cat", id: id, ordinal: 0)], "image syntax, a bullet and emphasis are only the link; the same sticker plays once")
        XCTAssertEqual(ReplyLayout(text: "```\n\(link)\n```").segments.count, 1, "a code block stays text")
        XCTAssertEqual(ReplyLayout(text: "[Not made](ai.impo://sticker/impo/cat)").segments, [.text("[Not made](ai.impo://sticker/impo/cat)", ordinal: 0)])
    }

    func testGameLinksAreCardsOnlyWhereAGameHostRuns() {
        let id = "u-0123456789abcdef0123"
        let link = "[Star Hop](ai.impo://game/\(id)/2)"
        let game = GameLink(id: id, version: 2)
        XCTAssertEqual(ReplyLayout(text: "Here is Star Hop:\n\n\(link)", hostsGames: true).segments,
                       [.text("Here is Star Hop:", ordinal: 0), .game(label: "Star Hop", link: game, ordinal: 1)])
        XCTAssertEqual(ReplyLayout(text: "做好了：\(link)，试试看？", hostsGames: true).segments,
                       [.text("做好了：Star Hop，试试看？", ordinal: 0), .game(label: "Star Hop", link: game, ordinal: 1)],
                       "a link in a sentence keeps its label and the card follows the line")
        XCTAssertEqual(ReplyLayout(text: "- **\(link)**\n\n\(link)", hostsGames: true).segments,
                       [.game(label: "Star Hop", link: game, ordinal: 0)], "a bullet and emphasis are only the card; one card per link")
        XCTAssertEqual(ReplyLayout(text: "\(link)\n[Star Hop 1](ai.impo://game/\(id)/1)", hostsGames: true).segments.map(\.id),
                       ["game.0", "game.1"], "each version has its own card")
        let sticker = "[Boba cat](ai.impo://sticker/made/0123456789abcdef01234567)"
        XCTAssertEqual(ReplyLayout(text: "\(sticker) \(link)", hostsGames: true).segments.map(\.id), ["sticker.0", "game.1"])
        XCTAssertEqual(ReplyLayout(text: "```\n\(link)\n```", hostsGames: true).segments.count, 1, "a code block stays text")
        for address in ["game/\(id)/0", "game/\(id)/1000000", "game/\(id)", "game/Bad/1", "game/\(id)/1/more", "game/\(id)/1?x=1"] {
            let text = "[Star Hop](ai.impo://\(address))"
            XCTAssertEqual(ReplyLayout(text: text, hostsGames: true).segments, [.text(text, ordinal: 0)], address)
        }
        XCTAssertEqual(ReplyLayout(text: "Try \(link).", hostsGames: true).readableText, "Try Star Hop.\n\nStar Hop", "Copy drops the address")
        XCTAssertFalse(ResponseDocument.needsUpdate("ai.impo://game/\(id)/2", hostsGames: true))
        XCTAssertEqual(ReplyLayout(text: link, hostsGames: false).segments, [.text(link, ordinal: 0)], "without a game host the label stays")
        XCTAssertTrue(ResponseDocument.needsUpdate("ai.impo://game/\(id)/2", hostsGames: false))
        XCTAssertEqual(ResponseDocument(link).plainText, "Star Hop")
    }
}
