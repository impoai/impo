package ai.impo.photos

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

class PhotoAskCommandTest {
    @Test fun photoQuestionUsesAnInstantRatherThanALocalDate() {
        val now = Instant.parse("2026-03-14T23:59:00Z")
        val command = PhotoAskCommand.create("Where did I eat in March?", ZoneId.of("Asia/Shanghai"), now)
        assertEquals("Where did I eat in March?", command.text)
        assertEquals("Asia/Shanghai", command.clientContext!!.timeZone)
        assertEquals(now, Instant.parse(command.clientContext!!.currentDate))
        assertTrue(command.clientMessageId.startsWith("photos-ask:"))
        UUID.fromString(command.clientMessageId.removePrefix("photos-ask:"))
    }
}
