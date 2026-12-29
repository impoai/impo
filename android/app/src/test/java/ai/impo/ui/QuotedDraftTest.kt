package ai.impo.ui

import ai.impo.client.messageReplyDraft
import org.junit.Assert.*
import org.junit.Test

class QuotedDraftTest {
    @Test fun replyKeepsExactMarkdownIncludingEmptyQuoteLines() {
        val draft = "> First line\n>\n> Second line\n\nWhat about Friday?"
        val split = QuotedDraft(draft)
        assertEquals("First line\n\nSecond line", split.quote)
        assertEquals("What about Friday?", split.body)
        assertEquals(draft, split.withBody(split.body))
    }
    @Test fun discussKeepsBoldTitleAndQuoteOnlyCanBeSent() {
        val prompt = "> **Sue's pitch list landed after the session started**\n> Sue wrote at 11:31 AM …\n\n"
        val split = QuotedDraft(prompt)
        assertEquals("**Sue's pitch list landed after the session started**\nSue wrote at 11:31 AM …", split.quote)
        assertEquals("", split.body)
        assertEquals(prompt, split.withBody(""))
        assertEquals(prompt + "Can you reply to her?", split.withBody("Can you reply to her?"))
    }
    @Test fun ordinaryTextAndIncompleteQuotesStayUnchanged() {
        listOf("", "Hello", "> typed, no empty line yet", "Hi\n> not at the start\n\nok", ">a\nb\n\nc").forEach {
            val split = QuotedDraft(it)
            assertNull(it, split.quote)
            assertEquals(it, split.body)
            assertEquals("x", split.withBody("x"))
        }
    }
    @Test fun previewRemovesBlockAndInlineMarks() {
        assertEquals("Hello — connected. A little room Review the Brief Walk nested let a = 1",
            QuotedDraft.preview("Hello — connected.\n## A little room\n\n- Review the Brief\n2. Walk\n> nested\n```swift\nlet a = 1"))
        assertEquals("Sue's pitch list Sue wrote at 11:31 AM", QuotedDraft.preview("**Sue's pitch list**\nSue wrote at `11:31 AM`"))
        assertEquals("Bold then the link.", QuotedDraft.preview("__Bold__ *then* [the link](https://example.com)."))
    }
    @Test fun removingQuoteKeepsBody() {
        val split = QuotedDraft("> A reply\n\nmy note")
        assertEquals("my note", split.body)
        assertNull(QuotedDraft(split.body).quote)
    }
    @Test fun summonDraftKeepsTheQuotedMemberMessageSeparateFromTheQuestion() {
        val draft = QuotedDraft(messageReplyDraft("Dinner is at seven.", ""))
        val sent = draft.withBody("What should we bring?")
        assertEquals("Dinner is at seven." to "What should we bring?", messageQuote(sent))
    }
}
