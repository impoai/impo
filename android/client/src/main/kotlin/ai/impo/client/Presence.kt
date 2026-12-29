package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * What this device tells the server about itself (contracts/sync.md, Presence): whether the app is in the foreground,
 * and the session whose messages are on screen. A device that is not active views nothing.
 */
data class Presence(val active: Boolean = false, val viewing: String? = null) {
    companion object {
        fun of(active: Boolean, viewing: String?) = Presence(active, viewing?.takeIf { active })
    }
}

/**
 * How long the app waits before it reports that no session is on screen: long enough to go back to the group list,
 * find the next Group and open it. The account stream that keeps the presence stays open across the switch
 * ([AccountStream]), so only the session opened is reported: one report for one move (contracts/sync.md, Presence).
 */
const val PRESENCE_SETTLE_MILLIS = 5_000L

/**
 * Reports [Presence] when it changes, never on a timer, one report at a time: a state that changed while a report was
 * in flight is sent when that one answers. Opening the stream does not make the device active, and closing it ends the
 * device's presence at once, so after either the server holds "not active": an active state is sent again when the
 * stream opens, and only while it is open; the one report that the device stopped being active is sent either way. A
 * failed report is not repeated; the next change or the next stream sends the state.
 *
 * A session that comes on screen is reported at once. That no session is on screen any more is reported only when it
 * still holds after [settleMillis]: a move from one session to another passes through "none" while the next page
 * loads, and then only the session opened is reported. A stream that opens while no session is on screen waits the
 * same time, since a return to the foreground opens the stream as the chat comes on screen: one report then carries
 * both. The stream is the account stream ([AccountStream]); a Group's own stream does not touch presence. Not
 * thread-safe: use it from the one thread [scope] dispatches on.
 */
class PresenceReporter(private val scope: CoroutineScope, private val settleMillis: Long = 300, private val send: suspend (Presence) -> Unit) {
    private var state = Presence()
    private var answered: Presence? = Presence()
    private var open = false
    private var sending: Job? = null
    private var settle: Job? = null
    private var settling = false

    /** The stream delivered its first event. */
    fun streamOpened() {
        open = true; answered = Presence()
        if (!settling && state.active && state.viewing == null) settleThenFlush() else flush()
    }
    /** The stream broke or was closed. */
    fun streamClosed() { open = false; answered = Presence() }
    fun update(active: Boolean, viewing: String?) {
        val next = Presence.of(active, viewing)
        if (next == state) return
        val left = next.active && next.viewing == null && state.viewing != null
        state = next
        settle?.cancel()
        settling = false
        if (left) settleThenFlush() else flush()
    }

    private fun settleThenFlush() {
        settle?.cancel()
        settling = true
        settle = scope.launch { delay(settleMillis); settling = false; flush() }
    }

    private fun flush() {
        if (sending?.isActive == true || !due(state)) return
        sending = scope.launch {
            while (true) {
                val next = state
                if (!due(next)) break
                try { send(next); answered = next }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { answered = null; if (state == next) break }
            }
        }
    }
    private fun due(next: Presence) = !settling && next != answered && (open || !next.active)
}
