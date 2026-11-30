package ai.impo.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiDisclosureTest {
    /** Every client shows the contract's `aiDisclosure` word for word (contracts/client-protocol.md, AI data consent). */
    @Test fun disclosureMatchesTheContract() {
        val contract = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "contracts/client-protocol.md") }.first { it.exists() }
            .readText().replace(Regex("""\s*\n>\s*-?\s*"""), " ").replace("**", "").replace(Regex("""\s+"""), " ")
        val lines = listOf(AiDisclosure.TITLE, AiDisclosure.INTRO, AiDisclosure.CLOSING) + AiDisclosure.sent + AiDisclosure.recipients.map { "${it.first} ${it.second}" }
        for (line in lines) assertTrue("Not in the contract: $line", line in contract)
    }
    @Test fun disclosureNamesMomentsAndKeepsItsImageLines() {
        val lines = listOf(AiDisclosure.TITLE, AiDisclosure.INTRO, AiDisclosure.CLOSING) + AiDisclosure.sent + AiDisclosure.recipients.map { "${it.first} ${it.second}" }
        assertTrue(lines.none { "Today" in it })
        assertTrue("to write your Moments posts, Rewind notes and memories" in AiDisclosure.INTRO)
        assertTrue(AiDisclosure.sent.any { it.startsWith("For Moments, about every four hours during the day") })
        assertEquals("answers and writes your Moments posts and memories in Balanced mode.", AiDisclosure.recipients.toMap()["DeepSeek"])
        assertEquals("makes images on the Free plan, through Rebyte.", AiDisclosure.recipients.toMap()["ByteDance (Seedream)"])
        assertTrue("makes images on Impo Pro" in AiDisclosure.recipients.toMap().getValue("Google (Gemini)"))
    }
}
