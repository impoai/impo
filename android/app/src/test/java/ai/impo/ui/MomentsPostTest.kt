package ai.impo.ui

import ai.impo.client.Brief
import ai.impo.client.BriefCard
import ai.impo.client.DeliveredFile
import ai.impo.client.ProtocolJson
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.Locale

class MomentsPostTest {
    private fun post(completedAt: String?, timeZone: String = "UTC", origin: String = "impo", label: String = "Moments", localDate: String = "2026-11-28") =
        ProtocolJson.decodeFromString<Brief>(
            """{"id":"p","localDate":"$localDate","timeZone":"$timeZone","kind":"moments-$localDate","label":"$label","origin":"$origin",""" +
                """"scheduledAt":"2026-11-28T21:00:00Z","createdAt":"invalid","status":"completed"""" +
                (completedAt?.let { ""","completedAt":"$it"""" } ?: "") + "}")

    private fun label(brief: Brief, now: String) = momentTimeLabel(brief, Instant.parse(now), Locale.US).replace(' ', ' ').replace(' ', ' ')

    @Test fun thePostTimeIsTheClockTodayThenYesterdayThenTheDate() {
        val now = "2026-11-28T23:30:00Z"
        assertEquals("9:41 PM", label(post("2026-11-28T21:41:00Z"), now))
        assertEquals("Yesterday", label(post("2026-11-27T08:00:00Z"), now))
        assertEquals("Nov 3", label(post("2026-11-03T08:00:00Z"), now))
        assertEquals("Dec 30, 2025", label(post("2025-12-30T08:00:00Z"), now))
    }

    @Test fun thePostTimeUsesThePostsOwnTimeZone() {
        val evening = post("2026-11-27T16:30:00Z", timeZone = "Asia/Shanghai")
        assertEquals("already the next day in Shanghai", "12:30 AM", label(evening, "2026-11-28T05:00:00Z"))
        assertEquals("Yesterday", label(evening, "2026-11-29T05:00:00Z"))
        assertEquals("Nov 28", label(evening, "2026-11-30T05:00:00Z"))
    }

    @Test fun aPostWithoutAValidTimeShowsItsDay() {
        assertEquals("Today", label(post(null), "2026-11-28T10:00:00Z"))
        assertEquals("Yesterday", label(post("invalid", localDate = "2026-11-27"), "2026-11-28T10:00:00Z"))
        assertEquals("2026-11-20", label(post(null, localDate = "2026-11-20"), "2026-11-28T10:00:00Z"))
    }

    @Test fun theAgentPostsAndOtherProducersNameThemselvesAfterTheTime() {
        assertNull("the agent's own posts need no source", momentSource(post(null)))
        assertEquals("Rewind", momentSource(post(null, origin = "rewind", label = "Rewind")))
        assertEquals("Memory", momentSource(post(null, origin = "profile", label = "Profile research")))
        assertEquals("Daily digest", momentSource(post(null, origin = "trigger", label = " Daily digest ")))
        assertNull(momentSource(post(null, origin = "trigger", label = "  ")))
    }

    @Test fun theAuthorIsTheAgentTheAppKnows() {
        assertEquals(MomentAuthor("impo", 3), momentAuthor("impo", 3))
        assertEquals(MomentAuthor("Impo", 5), momentAuthor("  ", 5))
        assertEquals(MomentAuthor("Nova", 0), momentAuthor(" Nova ", 0))
    }

    @Test fun theViewerCaptionsACardPictureWithTheTitleAndDescribesItWithItsAlt() {
        val card = ProtocolJson.decodeFromString<BriefCard>(
            """{"style":"reflection","eyebrow":"Ukiyo-e woodblock","title":"A harbor of small wins","body":"How it was made.",""" +
                """"media":[{"fileId":"run_med_0123456789abcdef0123456789abcdef","mediaType":"image/png","alt":" A fishing boat at dusk "},""" +
                """{"fileId":"run_med_fedcba9876543210fedcba9876543210","mediaType":"image/jpeg","alt":"  "},""" +
                """{"fileId":"run_med_00000000000000000000000000000000","mediaType":"image/webp"}]}""")
        val labels = momentImageLabels(card)
        assertEquals(3, labels.size)
        labels.forEach { assertEquals("the card title, never the file name", "A harbor of small wins", it.caption) }
        assertEquals("A fishing boat at dusk", labels[0].description)
        assertEquals("a blank alt falls back to the title", "A harbor of small wins", labels[1].description)
        assertEquals("a missing alt falls back to the title", "A harbor of small wins", labels[2].description)
        card.media.zip(labels).forEach { (media, label) -> assertNotEquals(media.file.name, label.caption); assertNotEquals(media.file.name, label.description) }
        assertTrue(momentImageLabels(card.copy(media = emptyList())).isEmpty())
        val files = card.media.map { it.file }
        assertEquals(labels[1], imageLabel(files, labels, 1))
    }

    @Test fun aChatImageInTheViewerKeepsItsFileName() {
        val files = listOf(DeliveredFile("ses_med_0123456789abcdef0123456789abcdef", "receipt.png", "image/png", 2048))
        assertEquals(ImageLabel("receipt.png", "receipt.png"), imageLabel(files, emptyList(), 0))
    }

    @Test fun aPictureKeepsItsOwnShapeWithinBounds() {
        assertEquals("the evening picture's 4:5 until the image is known", .8f, feedPictureRatio(null), 0f)
        assertEquals(.8f, feedPictureRatio(.8f), 0f)
        assertEquals(1.5f, feedPictureRatio(1.5f), 0f)
        assertEquals("a very wide image is letterboxed, never cropped", 2f, feedPictureRatio(6f), 0f)
        assertEquals("a very tall image is letterboxed, never cropped", .5f, feedPictureRatio(.1f), 0f)
        assertEquals(.8f, feedPictureRatio(0f), 0f)
        assertEquals(.8f, feedPictureRatio(Float.NaN), 0f)
        assertEquals(.8f, feedPictureRatio(Float.POSITIVE_INFINITY), 0f)
    }
}
