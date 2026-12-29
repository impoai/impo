package ai.impo.data

import ai.impo.client.GroupUsageRules
import ai.impo.client.MyBoosts
import ai.impo.client.SpentUsage
import ai.impo.client.Usage
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant

internal data class UsageNote(val submissionId: String, val spent: SpentUsage, val askedAt: Instant)

internal data class GroupUsageState(
    val scope: String? = null,
    val usage: Usage? = null,
    val readAt: Instant? = null,
    val changedAt: Instant? = null,
    val pending: UsageNote? = null,
    val drawn: Boolean = false,
    val noteBoosts: MyBoosts? = null,
) {
    fun usageIn(scope: String?): Usage? = usage.takeIf { scope != null && scope == this.scope }

    fun noteIn(scope: String?, now: Instant): UsageNote? = pending?.takeIf { scope != null && scope == this.scope && shows(it, now) }

    fun shows(note: UsageNote, now: Instant): Boolean =
        GroupUsageRules.noteShows(note.spent.resetsAt, usage, readAfter = readAt?.isAfter(note.askedAt) == true, now)

    fun freshIn(scope: String, now: Instant): Boolean {
        val read = readAt?.takeIf { scope == this.scope && changedAt?.isBefore(it) != false } ?: return false
        return !read.isAfter(now) && Duration.between(read, now) < GroupUsageRules.freshFor
    }

    fun withoutNote() = copy(pending = null, drawn = false, noteBoosts = null)
}

internal class GroupUsageModel(private val now: () -> Instant = Instant::now) {
    private val mutable = MutableStateFlow(GroupUsageState())
    val state = mutable.asStateFlow()

    fun close() { mutable.value = GroupUsageState() }

    fun changed() { mutable.update { it.copy(changedAt = now()) } }

    fun take(read: Usage, startedAt: Instant, scope: String) {
        mutable.update { shown ->
            val open = shown.opened(scope)
            if (open.readAt?.isAfter(startedAt) == true) return@update open
            val next = open.copy(usage = read, readAt = startedAt)
            if (next.pending != null && !next.shows(next.pending, now())) next.withoutNote() else next
        }
    }

    fun asked(submissionId: String, spent: SpentUsage?, shownFor: String?, scope: String): Boolean {
        val at = now()
        val due = spent?.takeIf { GroupUsageRules.noteDue(it, shownFor, at) }
        mutable.update { it.opened(scope).withoutNote().copy(pending = due?.let { UsageNote(submissionId, it, at) }) }
        return GroupUsageRules.receiptCallsForRead(mutable.value.usage, spent, at)
    }

    fun drawn(note: UsageNote): Boolean {
        val before = mutable.value
        if (before.pending != note || before.drawn) return false
        mutable.update { if (it.pending == note) it.copy(drawn = true) else it }
        return true
    }

    fun boosts(read: MyBoosts?, note: UsageNote) { mutable.update { if (it.pending == note) it.copy(noteBoosts = read) else it } }

    fun dismiss(note: UsageNote) { mutable.update { if (it.pending == note) it.withoutNote() else it } }

    private fun GroupUsageState.opened(scope: String) = if (this.scope == scope) this else GroupUsageState(scope)
}

internal object UsageNoteSeen {
    fun key(accountId: String, ownerId: String): String = "noteShownFor." +
        MessageDigest.getInstance("SHA-256").digest("$accountId|${ownerId.lowercase()}".toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
    fun shownFor(context: Context, accountId: String, ownerId: String): String? = prefs(context).getString(key(accountId, ownerId), null)
    fun keep(context: Context, accountId: String, ownerId: String, resetsAt: String) {
        prefs(context).edit().putString(key(accountId, ownerId), resetsAt).apply()
    }
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("impo.boost", Context.MODE_PRIVATE)
}
