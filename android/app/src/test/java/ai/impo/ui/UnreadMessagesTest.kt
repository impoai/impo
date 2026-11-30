package ai.impo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class UnreadMessagesTest {
    @Test fun userMessagesDoNotCountAndTheFirstAgentReplyStillCounts() {
        val unread = UnreadMessages()
        val initial = listOf("user" to 10)
        assertEquals(0, unread.update(initial, true, emptySet(), emptySet()))
        val sent = initial + ("next-user" to 11)
        assertEquals(0, unread.update(sent, false, emptySet(), emptySet()))
        val replied = sent + ("reply" to 12)
        assertEquals(1, unread.update(replied, false, emptySet(), setOf("reply")))
        assertEquals(1, unread.update(replied, false, emptySet(), setOf("reply")))
        assertEquals(1, unread.update(listOf("older" to 9) + replied, false, emptySet(), setOf("older", "reply")))
        assertEquals(0, unread.update(replied, true, emptySet(), setOf("reply")))
    }

    @Test fun countsNewIdsWhileEarlierPagesAndStreamingUpdatesDoNotInflateTheBadge() {
        val unread = UnreadMessages()
        val initial = (11..20).map { "m$it" to it }
        assertEquals(0, unread.update(initial, true, emptySet()))
        assertEquals(0, unread.update(initial, false, setOf("m11", "m12")))
        val arrived = initial + ("m21" to 21) + ("m22" to 22)
        assertEquals(2, unread.update(arrived, false, setOf("m11", "m12")))
        assertEquals(2, unread.update(arrived, false, setOf("m11", "m12")))
        assertEquals(2, unread.update((1..10).map { "m$it" to it } + arrived, false, setOf("m1")))
        assertEquals(1, unread.update(arrived, false, setOf("m21")))
        assertEquals(0, unread.update(arrived, true, setOf("m22")))
    }
}
