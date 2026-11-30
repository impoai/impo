package ai.impo.ui

import ai.impo.client.UserModelCommitment
import ai.impo.client.UserModelThread
import ai.impo.data.UserSettings
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The agent inside a sentence: its name, or Impo while it has none (web/src/personal-agent.ts). */
internal fun agentReference(profile: UserSettings): String = profile.assistantName
/** The agent's reference at the start of a sentence. */
internal fun capitalized(text: String): String = text.replaceFirstChar { it.uppercase() }

/** "Oct 30" in the device's zone, as the Web's month-short, day-numeric date. */
internal fun aboutYouDay(value: String, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String = runCatching {
    DateTimeFormatter.ofPattern("MMM d", locale).format(Instant.parse(value).atZone(zone))
}.getOrDefault(value)

/** "Due Oct 30", "Overdue since Oct 20" or "No due date". */
internal fun commitmentDue(commitment: UserModelCommitment, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val due = commitment.dueAt ?: return "No due date"
    val at = runCatching { Instant.parse(due) }.getOrNull() ?: return "Due $due"
    return if (at.isBefore(now)) "Overdue since ${aboutYouDay(due, zone)}" else "Due ${aboutYouDay(due, zone)}"
}

/** After the struck-through text of a closed commitment: " · Done Oct 23" or " · Won't happen". */
internal fun commitmentClosedLine(commitment: UserModelCommitment, zone: ZoneId = ZoneId.systemDefault()): String =
    " · " + (if (commitment.status == "done") "Done" else "Won't happen") + (commitment.closedAt?.let { " ${aboutYouDay(it, zone)}" } ?: "")

/** "Paused · Last mentioned Oct 24" or "Last mentioned Oct 24". */
internal fun threadActivity(thread: UserModelThread, zone: ZoneId = ZoneId.systemDefault()): String =
    (if (thread.status == "paused") "Paused · " else "") + "Last mentioned ${aboutYouDay(thread.lastActivityAt, zone)}"

/** Memory keeps only the overview and the existing facts list. */
internal fun aboutYouTabs(): List<Pair<String, String>> = listOf("overview" to "Overview", "memories" to "Memories")
