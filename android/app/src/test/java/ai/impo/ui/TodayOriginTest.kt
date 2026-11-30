package ai.impo.ui

import ai.impo.client.Brief
import ai.impo.client.ProtocolJson
import org.junit.Assert.*
import org.junit.Test

class TodayOriginTest {
    @Test fun cardTimeUsesPublicationInsteadOfCreationOrEventTime() {
        val post = brief(null).copy(createdAt = "2026-11-06T10:00:00Z", completedAt = "2026-11-06T11:00:00-05:00")
        val now = java.time.Instant.parse("2026-11-06T17:00:00Z")
        assertEquals("1h ago", sidebarModifiedLabel(briefPublishedAt(post).toString(), now))
        assertEquals(java.time.Instant.parse(post.createdAt), briefPublishedAt(post.copy(completedAt = null)))
        assertEquals(java.time.Instant.parse(post.createdAt), briefPublishedAt(post.copy(completedAt = "invalid")))
        assertNull(briefPublishedAt(post.copy(completedAt = "invalid", createdAt = "invalid")))
        assertEquals("5m ago", sidebarModifiedLabel(now.minusSeconds(300).toString(), now))
        assertEquals("Just now", sidebarModifiedLabel(now.plusSeconds(30).toString(), now))
    }
    private fun brief(origin: String?) = ProtocolJson.decodeFromString<Brief>(
        """{"id":"p","localDate":"2026-10-30","timeZone":"UTC","kind":"post-x","label":"Rewind","scheduledAt":"2026-10-30T00:00:00Z","createdAt":"2026-10-30T00:00:00Z","status":"completed"""" +
            (origin?.let { ""","origin":"$it"""" } ?: "") + "}")

    @Test fun eachProducerHasItsOwnIcon() {
        assertEquals("impo", brief(null).origin)
        val icons = listOf("impo", "rewind", "trigger", "profile", "connection").map { originIcon(brief(it).origin) }
        assertEquals(icons.size, icons.toSet().size)
        assertSame(ImpoIcons.History, originIcon("rewind"))
        assertSame(ImpoIcons.Clock3, originIcon("trigger"))
        assertSame(ImpoIcons.Sparkles, originIcon("something-new"))
    }
}
