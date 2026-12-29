package ai.impo.client

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class ToymixTest {
    private val id = "15a87e05-65e3-46a9-82c4-fddeacb84094"
    private val message = ConversationMessage(id, "user", 12, "https://games.toymix.app/orbit", "completed")

    @Test fun acceptsOnlyTrustedGamePathsAndKeepsTheAddressAsSent() {
        val work = "u-0123456789abcdef0123"
        assertEquals("xiangqi", ToymixLink.of("https://toymix.app/agents/xiangqi?lang=zh")?.game)
        assertEquals(work, ToymixLink.of("https://toymix.app/play/$work")?.game)
        val text = "https://games.toymix.app/orbit/?s=297, https://TOYMIX.APP:443/play/five! (https://impo.ai/fiddle/g/cat-1#top)"
        val items = ToymixShare.read(message.copy(text = text))
        assertEquals(listOf("orbit", "five", "cat-1"), items.map { it.id })
        assertEquals(ToymixLink("orbit", "https://games.toymix.app/orbit/?s=297", true), items.first().page)
        assertFalse(items[1].page!!.carriesScore)
        listOf("http://games.toymix.app/foo", "https://evil.toymix.app/foo", "https://games.toymix.app:8080/foo",
            "https://user@games.toymix.app/foo", "https://games.toymix.app/foo/bar", "https://games.toymix.app/foo%2Fbar",
            "https://toymix.app/play/../foo", "https://toymix.app/play/X", "https://impo.ai/fiddle/g/3", "https://toymix.app/play/" + "a".repeat(41),
            "https://games.toymix.app/u-other", "https://toymix.app/drafts/$work")
            .forEach { assertTrue(it, ToymixShare.read(message.copy(text = it)).isEmpty()) }
    }

    @Test fun onlyReadableMemberMessagesCountAndInvalidGameCardsCannotBecomeLinks() {
        val part = buildJsonObject {
            put("type", MiniGameMessage.PART)
            put("data", buildJsonObject {
                put("game", "orbit"); put("version", 1); put("kind", "score"); put("score", 1); put("title", "Orbit")
            })
        }
        val score = message.copy(parts = listOf(part))
        val share = ToymixShare.read(score).single()
        assertEquals(MiniGameLink.Kind.Score, share.link?.kind)
        assertEquals("Orbit", share.title)
        assertEquals(id, share.messageId)
        assertNull(share.page)
        for (row in listOf(message.copy(sequence = 0), message.copy(status = "running"), message.copy(role = "assistant"),
            message.copy(body = "unavailable"), message.copy(sticker = "cat"), score.copy(parts = listOf(part, part))))
            assertTrue(ToymixShare.read(row).isEmpty())
    }

    @Test fun confirmedSharesAreScopedAndRemovingTheLatestRestoresThePrevious() {
        MessageSyncDatabase(JdbcSqlDriver()).use { db ->
            val circle = groupSpace()
            val gap = SyncGap(0, 6)
            fun share(sequence: Int, game: String) = syncRow(sequence, "https://games.toymix.app/$game", role = "user")
            db.apply(MessageSyncPage(1, spaces = listOf(personalSpace(), circle), changes = listOf(
                SpaceChanges(PERSONAL_OWNER, "conversation-p", listOf(share(9, "secret"))),
                SpaceChanges(GROUP_OWNER, "conversation-g", listOf(share(8, "orbit"), share(7, "sketch"), share(6, "orbit")), gap = gap))))
            db.importHistory(GROUP_OWNER, "conversation-g", listOf(share(2, "unconfirmed")), null, false)
            val history = db.toymix(circle, emptySet())
            assertEquals(gap, history.gap)
            assertEquals(listOf("orbit", "sketch"), history.games.map { it.id })
            assertEquals(listOf(8, 7), history.games.map { it.sequence })
            assertEquals(listOf(7, 6), db.toymix(circle, setOf("m8")).games.map { it.sequence })
            db.deleteMessage(GROUP_OWNER, "m8", 8)
            assertEquals(listOf(7, 6), db.toymix(circle, emptySet()).games.map { it.sequence })
            for (stale in listOf(personalSpace(), groupSpace("next"), groupSpace(conversation = "other"), circle.copy(ownerId = "gone")))
                assertEquals(ToymixHistory(), db.toymix(stale, emptySet()))
        }
    }
}
