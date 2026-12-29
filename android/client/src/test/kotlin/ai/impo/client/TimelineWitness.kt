package ai.impo.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Every list a session published, in order. A row may come, and what a row draws may grow. A row never leaves,
 * never changes place and never loses a part it drew: each of those moves the rows above it down.
 */
internal class TimelineWitness {
    private val seen = CopyOnWriteArrayList<List<TimelineEntry<OutgoingMessage>>>()

    fun record(entries: List<TimelineEntry<OutgoingMessage>>) { if (seen.lastOrNull() !== entries) seen += entries }

    fun check() {
        assertTrue("the session published a list", seen.isNotEmpty())
        for ((before, after) in seen.zipWithNext()) {
            val keys = before.map { it.key }
            assertEquals("no row leaves or moves: $keys then ${after.map { it.key }}", keys, after.map { it.key }.filter { it in keys })
            val next = after.associateBy { it.key }
            for (entry in before) {
                val lost = drawn(entry) - drawn(next.getValue(entry.key))
                assertTrue("the row ${entry.key} lost $lost", lost.isEmpty())
            }
        }
    }

    companion object {
        /**
         * The parts of a row that take height. Thinking, the action row and the ending notice share the one footer
         * place, so they are not parts.
         */
        fun drawn(entry: TimelineEntry<OutgoingMessage>): Set<String> = buildSet {
            val local = entry.local
            if (local != null) {
                if (local.delivery.text.isNotBlank()) add("text")
                local.files.forEach { add("file:${it.fileId}") }
            }
            val message = entry.server ?: return@buildSet
            if (message.text.isNotBlank()) add("text")
            message.files.forEach { add("file:${it.fileId}") }
            message.actions.forEach { add("action:${it.id}") }
            if (message.browserCards.isNotEmpty()) add("cards")
            if (message.trace != null) add("trace")
            if (message.usage != null) add("usage")
            if (message.gadget != null) add("gadget")
            if (message.author != null) add("author")
        }
    }
}
