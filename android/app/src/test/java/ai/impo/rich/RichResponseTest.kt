package ai.impo.rich

import ai.impo.ui.ResponseSnapshot
import ai.impo.ui.ResponseBlockKind
import ai.impo.ui.plainResponseText
import ai.impo.ui.protectResponseMath
import ai.impo.ui.responseBlocks
import ai.impo.ui.isSafeResponseLink
import ai.impo.ui.isReplyLink
import ai.impo.ui.trailingReplyLinks
import org.junit.Assert.*
import org.junit.Test

class RichResponseTest {
    @Test fun mathSupportsFourDelimitersWithoutEatingCurrencyCodeOrEscapes() {
        val source = "Price $5 and $10. Math ${'$'}x^2${'$'} or \\(a+b\\).\n\\[\\frac{a}{b}\\]\n$$\\sum_i x_i$$\n`${'$'}literal${'$'}` and \\${'$'}cash\n```kotlin\nval price = \"$50\"\n```"
        val parsed = protectResponseMath(source)
        assertEquals(4, parsed.equations.size)
        assertEquals(listOf(false, false, true, true), parsed.equations.values.map { it.display })
        assertTrue(parsed.text.contains("`${'$'}literal${'$'}`"))
        assertTrue(parsed.text.contains("val price = \"$50\""))
        val plain = plainResponseText(source)
        assertTrue(plain.contains("Price $5 and $10"))
        assertTrue(plain.contains("${'$'}literal${'$'}"))
        assertTrue(plain.contains("\\frac{a}{b}"))
    }

    @Test fun incompleteEquationsStayLiteralAndCanFinishWithLaterSnapshots() {
        val source = "First paragraph.\n\n\\[\\frac{a}{"
        val pending = protectResponseMath(source)
        assertFalse(pending.equations.values.single().complete)
        assertEquals(source, pending.restore(pending.text))
        assertEquals(listOf(ResponseBlockKind.MARKDOWN), responseBlocks(source).map { it.kind })
        assertTrue(protectResponseMath(source + "b}\\]").equations.values.single().complete)
        assertEquals(ResponseBlockKind.MATH, responseBlocks(source + "b}\\]").last().kind)
        assertTrue(protectResponseMath("Cost $20. Then ${'$'}x").equations.isEmpty())
    }

    @Test fun fenceRulesKeepMathInCodeAndPreserveDifferentFenceLengths() {
        val source = "~~~~text\n${'$'}${'$'}not math${'$'}${'$'}\n~~~\n\\(still code\\)\n~~~~\n\n\\(real math\\)"
        val math = protectResponseMath(source)
        assertEquals(1, math.equations.size)
        assertEquals("real math", math.equations.values.single().body)
        val blocks = responseBlocks(source)
        assertEquals(ResponseBlockKind.CODE, blocks.first().kind)
        assertTrue(blocks.first().text.contains("~~~\n\\(still code\\)"))
        assertTrue(protectResponseMath("    ${'$'}x${'$'}\n\t\\(x\\)").equations.isEmpty())
        assertEquals(ResponseBlockKind.CODE, responseBlocks("    ${'$'}x${'$'}").single().kind)
    }

    @Test fun parserSeparatesOverflowBlocksWithoutBreakingMarkdownLists() {
        val source = "## Heading\n\n- First\n- **Second**\n\n| Name | Value |\n| --- | ---: |\n| Sum | ${'$'}a+b${'$'} |\n\n```kotlin\nval x = 1\n```\n\n${'$'}${'$'}x^2${'$'}${'$'}\n\nFinal."
        assertEquals(listOf(ResponseBlockKind.MARKDOWN, ResponseBlockKind.TABLE, ResponseBlockKind.CODE, ResponseBlockKind.MATH, ResponseBlockKind.MARKDOWN), responseBlocks(source).map { it.kind })
        assertEquals(2, responseBlocks(source)[1].columns)
        val plain = plainResponseText(source)
        assertTrue(plain.contains("Heading")); assertFalse(plain.contains("##")); assertFalse(plain.contains("**"))
        assertTrue(plain.contains("Name\tValue")); assertTrue(plain.contains("val x = 1"))
        assertTrue(plain.contains("Final."))
    }

    @Test fun selectionRetainsOriginalSnapshotAcrossDeltasCompletionAndReplay() {
        val state = ResponseSnapshot("First paragraph")
        assertEquals("First paragraph", state.begin())
        assertEquals("First paragraph", state.receive("First paragraph\nSecond"))
        assertEquals("First paragraph", state.begin())
        assertEquals("First paragraph", state.receive("Recovered whole response 👋"))
        assertTrue(state.selecting)
        assertEquals("Recovered whole response 👋", state.end())
        assertFalse(state.selecting)
        assertEquals("Recovered whole response 👋", state.begin())
    }

    @Test fun untrustedLinksCannotLaunchPlatformIntentsOrLocalFiles() {
        assertTrue(isSafeResponseLink("https://impo.ai/docs?q=hello"))
        assertTrue(isSafeResponseLink("http://localhost:3011/fixture"))
        listOf("javascript:alert(1)", "file:///sdcard/secret", "intent://app/#Intent;end", "data:text/html,hello", "//impo.ai", "https://", "https://impo.ai/\nmalformed").forEach { assertFalse(it, isSafeResponseLink(it)) }
    }

    @Test fun generatedTokenCannotCollideWithUserText() {
        val value = protectResponseMath("IMPOMATHTOKEN0END ${'$'}x${'$'}")
        assertFalse(value.equations.containsKey("IMPOMATHTOKEN0END"))
        assertEquals("IMPOMATHTOKEN0END ${'$'}x${'$'}", value.restore(value.text))
    }

    @Test fun trailingListOfReplyLinksBecomesChipsInOrder() {
        val marked = trailingReplyLinks("Text\n- [Add \\*stars\\* **bold**](<ai.impo://reply>)\n")!!
        assertEquals(listOf("Add *stars* bold"), marked.labels)
        val bullets = trailingReplyLinks("Here is a draft.\n\n- [Make it more formal](ai.impo://reply)\n\n- [Shorter, *please*](ai.impo://reply)\n")!!
        assertEquals("Here is a draft.", bullets.body)
        assertEquals(listOf("Make it more formal", "Shorter, please"), bullets.labels)
        val ordered = trailingReplyLinks("Pick one:\n1. [Yes](ai.impo://reply)\n2. [No](AI.IMPO://reply)")!!
        assertEquals("Pick one:", ordered.body)
        assertEquals(listOf("Yes", "No"), ordered.labels)
        assertEquals("", trailingReplyLinks("- [Only](ai.impo://reply)")!!.body)
    }

    @Test fun mixedListsMidReplyListsAndCodeAreNotChips() {
        assertNull(trailingReplyLinks("- Plain item\n- [Yes](ai.impo://reply)"))
        assertNull(trailingReplyLinks("- [Yes](ai.impo://reply) and more\n"))
        assertNull(trailingReplyLinks("- [Yes](ai.impo://reply)\n\nThen a closing line."))
        assertNull(trailingReplyLinks("- [Open](https://impo.ai)\n- [Yes](ai.impo://reply)"))
        assertNull(trailingReplyLinks("- [Yes](ai.impo://reply)\n  continuation\n- [No](ai.impo://reply)"))
        assertNull(trailingReplyLinks("```\n- [Yes](ai.impo://reply)"))
        assertNotNull(trailingReplyLinks("```\ncode\n```\n- [Yes](ai.impo://reply)"))
        assertTrue(isReplyLink("ai.impo://reply")); assertFalse(isReplyLink("ai.impo://other")); assertFalse(isReplyLink("https://impo.ai/reply"))
    }

    @Test fun topLevelBlockquotesAreCopyBlocksWithReadableText() {
        val source = "Send this:\n\n> Hi **Sam**,\n> see [the doc](https://impo.ai/doc).\n>\n> > A nested quote.\n>\n> Thanks\n\nAnd this:\n\n> Second\nlazy line\n\n- An item\n\n  > Inside the item"
        val quotes = responseBlocks(source).filter { it.kind == ResponseBlockKind.QUOTE }
        assertEquals(2, quotes.size)
        assertEquals("Hi Sam,\nsee the doc.\n\nA nested quote.\n\nThanks", quotes[0].copy)
        assertEquals("Second\nlazy line", quotes[1].copy)
        assertFalse(quotes[0].copy.contains(">"))
        assertTrue(responseBlocks("> One\n\n> Two").count { it.kind == ResponseBlockKind.QUOTE } == 2)
        assertEquals(listOf(ResponseBlockKind.QUOTE, ResponseBlockKind.MARKDOWN), responseBlocks("> Quote\n- list after").map { it.kind })
    }

    @Test fun phoneLinksKeepTheTextAndLeaveCodeAndExistingLinksAlone() {
        val markdown = "# Call (021) 6512-0008\n\n- **+1 (415) 555-1234**\n- `13900001111`\n" +
            "- [4008208820](https://example.com)\n\n> 02165120008\n\n" +
            "| Phone |\n| --- |\n| 13900001111 |"
        val parser = org.commonmark.parser.Parser.builder()
            .extensions(listOf(org.commonmark.ext.gfm.tables.TablesExtension.create())).build()
        val root = parser.parse(markdown)
        ai.impo.ui.linkResponsePhones(root)
        fun numbers(node: org.commonmark.node.Node): List<String> =
            if (node is ai.impo.ui.ResponsePhone) listOf(node.link.text)
            else generateSequence(node.firstChild) { it.next }.flatMap { numbers(it).asSequence() }.toList()
        assertEquals(listOf("(021) 6512-0008", "+1 (415) 555-1234", "02165120008", "13900001111"), numbers(root))
        assertTrue(plainResponseText(markdown).contains("4008208820"))
    }

    @Test fun bareAddressesBecomeLinksOutsideCodeAndExistingLinks() {
        val markdown = "- 博客：https://example.com/live/day-1.html\n- **日历：https://example.com/b**这里\n- `https://example.com/code`\n" +
            "- [：https://example.com/label](https://example.com/c)\n- https://example.com/_d_/e\n\n| 来源 |\n| --- |\n| 博客：https://example.com/f |"
        val root = org.commonmark.parser.Parser.builder()
            .extensions(listOf(org.commonmark.ext.gfm.tables.TablesExtension.create())).build().parse(markdown)
        ai.impo.ui.linkResponseAddresses(root)
        fun addresses(node: org.commonmark.node.Node): List<String> =
            if (node is org.commonmark.node.Link) listOf(node.destination)
            else generateSequence(node.firstChild) { it.next }.flatMap { addresses(it).asSequence() }.toList()
        assertEquals(listOf("https://example.com/live/day-1.html", "https://example.com/b", "https://example.com/c", "https://example.com/f"), addresses(root))
    }

    @Test fun wholeReplyCopyKeepsReplyLinkLabelsAndDropsUrls() {
        val plain = plainResponseText("Try [Make it formal](ai.impo://reply).\n\n- [Yes](ai.impo://reply)")
        assertEquals("Try Make it formal.\n\n• Yes", plain)
    }
}
