package ai.impo.client

/**
 * One read per resource at a time (iOS SharedRefresh): a caller that comes while a read of the same key runs joins
 * it instead of starting another request. A caller that says the data changed after that read started ([begin]'s
 * `changed`, a sync notice that names the resource, a pull to refresh or a write) makes it run once more when it ends,
 * so the last answer is never older than the last change. Not thread-safe: use it from one thread.
 */
class RefreshGate {
    private val running = mutableSetOf<String>()
    private val again = mutableSetOf<String>()

    /** True: start the read now. False: one is running, and this call joined it. */
    fun begin(key: String, changed: Boolean): Boolean {
        if (key in running) {
            if (changed) again += key
            return false
        }
        running += key
        return true
    }

    /** The read of [key] answered. True: a change came while it ran, so read once more; false: it is done. */
    fun end(key: String): Boolean {
        if (again.remove(key)) return true
        running -= key
        return false
    }

    /** The read of [key] stopped early (failed or cancelled): the next caller starts a new one. */
    fun release(key: String) {
        running -= key
        again -= key
    }

    fun isRunning(key: String): Boolean = key in running
}

/** Why an account-level read is asked for, which decides whether a kept answer is enough. */
enum class ReadNeed {
    /** A notice that names it, a write, a pull to refresh, Try again or the screen that shows it: always read. */
    Always,
    /** A Group switch or a stream's first `version`: read only when this login never read it. */
    OncePerLogin,
    /** A return to the foreground: read when the last read is older than the freshness window. */
    WhenStale,
}

/**
 * When account-level reads (the context list, incoming invites, the model catalog, notification settings, the store
 * status) were last made. They are the login's, the same in every space, so a Group switch reads them only once per
 * login and a foreground return only when older than [maxAgeMillis] (contracts/sync.md). Keys name the login and the
 * read; times are any monotonic clock in milliseconds.
 */
class FreshReads(private val maxAgeMillis: Long = 60_000) {
    private val readAt = mutableMapOf<String, Long>()

    fun fresh(key: String, now: Long): Boolean = readAt[key]?.let { now - it in 0 until maxAgeMillis } == true

    fun needed(key: String, need: ReadNeed, now: Long): Boolean = when (need) {
        ReadNeed.Always -> true
        ReadNeed.OncePerLogin -> key !in readAt
        ReadNeed.WhenStale -> !fresh(key, now)
    }

    fun read(key: String, now: Long) { readAt[key] = now }

    fun forget(key: String) { readAt.remove(key) }
}

/**
 * After a read fails (a server error or no network, not a refusal), callers that only want the list shown wait
 * [firstMillis], doubling after each further failure up to [maxMillis]: a switch, a screen and a stream's first
 * `version` then show the kept list and its error instead of asking again. An explicit Retry or a write reads at
 * once; a success ends the wait. Keys name the login and the list; times are any monotonic clock in milliseconds.
 */
class ReadBackoff(private val firstMillis: Long = 30_000, private val maxMillis: Long = 300_000) {
    private val until = mutableMapOf<String, Long>()
    private val failures = mutableMapOf<String, Int>()

    fun waiting(key: String, now: Long): Boolean = until[key]?.let { now < it } == true

    fun failed(key: String, now: Long) {
        val count = (failures[key] ?: 0) + 1
        failures[key] = count
        until[key] = now + minOf(maxMillis, firstMillis shl (count - 1).coerceAtMost(10))
    }

    fun succeeded(key: String) { failures.remove(key); until.remove(key) }
}
