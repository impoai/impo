package ai.impo.nativebridge

import java.time.Duration
import java.time.Instant

/**
 * A session ends at the earlier of its chosen length and the user's stop
 * (contracts/echo-sessions.md). A resume or recorder replacement must never
 * advance the original session's anchor or planned end.
 */
internal class EchoStopDeadline {
    private var anchor: Instant? = null
    @Volatile var plannedEndAt: Instant? = null
        private set
    val startedAt: Instant? get() = anchor
    fun start(now: Instant, length: Duration? = null) {
        if (anchor == null) { anchor = now; plannedEndAt = length?.let(now::plus) }
    }
    fun expired(now: Instant = Instant.now()): Boolean = plannedEndAt?.let { now >= it } == true
    fun clear() { anchor = null; plannedEndAt = null }
}
