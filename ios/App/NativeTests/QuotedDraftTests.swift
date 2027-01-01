import XCTest
import InstantClient
@testable import Instant

/// The composer shows a draft's leading quote in a bar and edits only the text under it; the draft it sends is unchanged.
final class QuotedDraftTests: XCTestCase {
    func testReplyDraftSplitsIntoQuoteAndText() {
        let draft = replyDraft(quote: "First line\n\nSecond line", draft: "What about Friday?")
        let quoted = QuotedDraft(draft)
        XCTAssertEqual(quoted.quote, "First line\n\nSecond line")
        XCTAssertEqual(quoted.body, "What about Friday?")
        XCTAssertEqual(quoted.with(body: quoted.body), draft, "The draft sent is the one Reply wrote")
    }

    func testDiscussPromptKeepsItsMarkdownQuote() {
        // contracts/brief.md, Discuss: the card's title in bold and its body, then an empty line.
        let prompt = "> **Sue's pitch list landed after the session started**\n> Sue wrote at 11:31 AM …\n\n"
        let quoted = QuotedDraft(prompt)
        XCTAssertEqual(quoted.quote, "**Sue's pitch list landed after the session started**\nSue wrote at 11:31 AM …")
        XCTAssertEqual(quoted.body, "")
        XCTAssertEqual(quoted.with(body: "Can you reply to her?"), prompt + "Can you reply to her?")
    }

    func testTextWithoutALeadingQuoteIsLeftAlone() {
        for draft in ["", "Hello", "> typed, no empty line yet", "Hi\n> not at the start\n\nok", ">a\nb\n\nc"] {
            let quoted = QuotedDraft(draft)
            XCTAssertNil(quoted.quote, draft)
            XCTAssertEqual(quoted.body, draft)
            XCTAssertEqual(quoted.with(body: "x"), "x")
        }
    }

    func testPreviewIsOneLineWithoutBlockMarks() {
        XCTAssertEqual(QuotedDraft.preview("Hello — connected.\n## A little room\n\n- Review the Brief\n2. Walk\n> nested\n```swift\nlet a = 1"),
                       "Hello — connected. A little room Review the Brief Walk nested let a = 1")
        XCTAssertEqual(QuotedDraft.preview("**Sue's pitch list**\nSue wrote at 11:31 AM"), "**Sue's pitch list** Sue wrote at 11:31 AM")
    }

    func testMessagePreviewKeepsOnlyTheQuotedWords() {
        XCTAssertEqual(QuotedDraft.messagePreview("## **Launch plan**\n- __Today__\n> *Open* [the guide](https://example.com) and run `check`."),
                       "Launch plan Today Open the guide and run check.")
    }

    func testReplyPhonesSkipCodeMathAndExistingLinks() {
        let source = "# 📞 +44 (20) 7946 0958\n\n> **(021) 6512-0008**\n\n`13900001111` $4008208820$ [13900001111](https://example.com)\n\n    13900001111\n\n热线 4008208820"
        let links = ReplyPhoneLinks(source)
        XCTAssertEqual(links.matches.map(\.link.text), ["+44 (20) 7946 0958", "(021) 6512-0008", "4008208820"])
        for match in links.matches {
            XCTAssertEqual((source as NSString).substring(with: match.range), match.link.text)
        }
        let augmented = links.markdown(source)
        XCTAssertEqual(augmented.contacts.count, 3)
        XCTAssertTrue(augmented.text.contains("`13900001111` $4008208820$ [13900001111](https://example.com)"))
        XCTAssertTrue(augmented.text.contains("\n    13900001111\n"))
    }

    func testBareReplyAddressesBecomeLinksOutsideCodeMathAndExistingLinks() {
        XCTAssertEqual(ReplyTextLinks.markdown("来源：\n\n- 博客：https://example.com/live/day-1.html\n- **日历：https://example.com/b**。\n\n> （https://example.com/c）"),
                       "来源：\n\n- 博客：<https://example.com/live/day-1.html>\n- **日历：<https://example.com/b>**。\n\n> （<https://example.com/c>）")
        XCTAssertEqual(ReplyTextLinks.markdown("| 来源 |\n| --- |\n| 博客：https://example.com/a |"), "| 来源 |\n| --- |\n| 博客：<https://example.com/a> |")
        XCTAssertEqual(ReplyTextLinks.markdown("见：https://example.com/?a=1&amp;b=2"), "见：<https://example.com/?a=1&b=2>")
        for source in ["`https://example.com/a`", "```\n：https://example.com/a\n```", "[：https://example.com/a](https://example.com)",
                       "<https://example.com/a>", "![：https://example.com/a](https://example.com/b.png)", "**见：https://example.com/a**这里",
                       "：https://example.com/_a_/b", "：https://example.com/a\\_b", "：https://example.com/?$filter=a"] {
            XCTAssertEqual(ReplyTextLinks.markdown(source), source)
        }
    }

    func testRemovingTheQuoteKeepsTheText() {
        let quoted = QuotedDraft(replyDraft(quote: "A reply", draft: "my note"))
        XCTAssertEqual(QuotedDraft(quoted.body).quote, nil)
        XCTAssertEqual(quoted.body, "my note")
    }

    func testSummonDraftKeepsTheQuotedMemberMessageSeparateFromTheQuestion() {
        let draft = QuotedDraft(replyDraft(quote: "Dinner is at seven.", draft: ""))
        let sent = draft.with(body: "What should we bring?")
        let bubble = MessageQuote.message(sent)
        XCTAssertEqual(bubble.quote, "Dinner is at seven.")
        XCTAssertEqual(bubble.body, "What should we bring?")
    }
}
