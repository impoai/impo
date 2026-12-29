package ai.impo.ui

import ai.impo.shortMonthDay
import ai.impo.interfaceLocale
import ai.impo.appString
import ai.impo.R
import ai.impo.client.UserModelCommitment
import ai.impo.client.UserModelThread
import ai.impo.data.UserSettings
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The agent inside a sentence: its name, or Impo while it has none (web/src/personal-agent.ts). */
internal fun agentReference(profile: UserSettings): String = profile.agentName
/** The agent's reference at the start of a sentence. */
internal fun capitalized(text: String): String = text.replaceFirstChar { it.uppercase() }

/** "Oct 30" in the device's zone, as the Web's month-short, day-numeric date. */
internal fun aboutYouDay(value: String, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = interfaceLocale()): String = runCatching {
    shortMonthDay(locale).format(Instant.parse(value).atZone(zone))
}.getOrDefault(value)

/** "Due Oct 30", "Overdue since Oct 20" or "No due date". */
internal fun commitmentDue(commitment: UserModelCommitment, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val due = commitment.dueAt ?: return appString(R.string.about_you_text_no_due_date)
    val at = runCatching { Instant.parse(due) }.getOrNull() ?: return appString(R.string.about_you_text_due_1_s, due)
    return if (at.isBefore(now)) appString(R.string.about_you_text_overdue_since_1_s, aboutYouDay(due, zone)) else appString(R.string.about_you_text_due_1_s, aboutYouDay(due, zone))
}

/** After the struck-through text of a closed commitment: " · Done Oct 23" or " · Won't happen". */
internal fun commitmentClosedLine(commitment: UserModelCommitment, zone: ZoneId = ZoneId.systemDefault()): String =
    " · " + (if (commitment.status == "done") appString(R.string.common_done) else appString(R.string.about_you_text_wont_happen)) + (commitment.closedAt?.let { " ${aboutYouDay(it, zone)}" } ?: "")

/** "Paused · Last mentioned Oct 24" or "Last mentioned Oct 24". */
internal fun threadActivity(thread: UserModelThread, zone: ZoneId = ZoneId.systemDefault()): String =
    (if (thread.status == "paused") appString(R.string.about_you_text_paused) else "") + appString(R.string.about_you_text_last_mentioned_1_s, aboutYouDay(thread.lastActivityAt, zone))

/** Memory keeps only the overview and the existing facts list. */
internal fun aboutYouTabs(): List<Pair<String, String>> = listOf("overview" to appString(R.string.about_you_text_overview), "memories" to appString(R.string.common_memories))
