package ai.impo.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppReviewRulesTest {
    private val now = 2_000_000_000_000L
    private val version = "1.7.0"

    private fun allowed(days: Int = 3, messages: Int = 5, errorAge: Long? = null, requestAge: Long? = null,
        versions: Set<String> = emptySet(), goodMoment: Boolean = true, calm: Boolean = true, sameScreen: Boolean = true): Boolean {
        val state = AppReviewRules.State(days, messages, errorAge?.let { now - it }, requestAge?.let { now - it }, versions)
        return AppReviewRules.allows(state, now, version, goodMoment, calm, sameScreen)
    }

    @Test fun requiresGoodMomentAndMinimumUse() {
        assertTrue(allowed())
        assertFalse(allowed(goodMoment = false))
        assertFalse(allowed(days = 2))
        assertFalse(allowed(messages = 4))
    }

    @Test fun requiresCalmScreenThatHasNotChanged() {
        assertTrue(AppReviewRules.Screen().calm)
        val blocked = listOf(AppReviewRules.Screen(active = false), AppReviewRules.Screen(keyboard = true),
            AppReviewRules.Screen(recording = true), AppReviewRules.Screen(playing = true), AppReviewRules.Screen(covered = true))
        blocked.forEach { assertFalse(allowed(calm = it.calm)) }
        assertFalse(allowed(sameScreen = false))
    }

    @Test fun errorWindowAndCooldownBoundaries() {
        assertFalse(allowed(errorAge = 599_999))
        assertTrue(allowed(errorAge = 600_000))
        assertFalse(allowed(requestAge = 120 * 86_400_000L - 1, versions = setOf("1.6.0")))
        assertTrue(allowed(requestAge = 120 * 86_400_000L, versions = setOf("1.6.0")))
    }

    @Test fun previouslyRequestedVersionRemainsBlockedAfterCooldown() {
        assertFalse(allowed(requestAge = 121 * 86_400_000L, versions = setOf(version, "1.8.0")))
    }
}
