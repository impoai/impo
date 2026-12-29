package ai.impo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ReplyFeedbackTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    @Test fun unratedShowsOutlineThumbs() {
        assertEquals(ReplyFeedbackIcon.THUMBS_UP, replyFeedbackIcon(null, "positive"))
        assertEquals(ReplyFeedbackIcon.THUMBS_DOWN, replyFeedbackIcon(null, "negative"))
    }

    @Test fun positiveFillsOnlyThumbsUp() {
        assertEquals(ReplyFeedbackIcon.THUMBS_UP_FILLED, replyFeedbackIcon("positive", "positive"))
        assertEquals(ReplyFeedbackIcon.THUMBS_DOWN, replyFeedbackIcon("positive", "negative"))
    }

    @Test fun negativeFillsOnlyThumbsDown() {
        assertEquals(ReplyFeedbackIcon.THUMBS_DOWN_FILLED, replyFeedbackIcon("negative", "negative"))
        assertEquals(ReplyFeedbackIcon.THUMBS_UP, replyFeedbackIcon("negative", "positive"))
    }

    @Test fun unknownRatingCountsAsUnrated() {
        assertEquals(ReplyFeedbackIcon.THUMBS_UP, replyFeedbackIcon("other", "positive"))
        assertEquals(ReplyFeedbackIcon.THUMBS_DOWN, replyFeedbackIcon("other", "negative"))
    }

    @Test fun menuListsGoodThenBad() {
        assertEquals(listOf("positive" to "Good response", "negative" to "Bad response"), ReplyFeedbackOptions.map { it.value to it.label })
    }
}
