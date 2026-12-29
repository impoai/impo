package ai.impo.client

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The group's Tasks tab (docs/plans/2026-12-04-group-list-navigation.md, Tasks; iOS `GroupTasksView`): one search
 * over the Triggers and the tasks, then the Triggers, then the tasks.
 */
object GroupTasks {
    /** A Trigger that runs again: switched on and with a next run. Paused and completed Triggers are not active. */
    fun isActive(schedule: ScheduledTask): Boolean = schedule.enabled && schedule.nextRunAt != null

    /** A Trigger that did not run at its time and has no next run. It is neither completed nor paused. */
    fun isMissed(schedule: ScheduledTask): Boolean = schedule.missedAt != null && schedule.nextRunAt == null

    /** Whether [title] contains [search] without its outer spaces, ignoring case. A blank search matches every title. */
    fun matches(title: String, search: String): Boolean = search.isBlank() || title.contains(search.trim(), ignoreCase = true)

    /** The task rows: every conversation but the gadgets' own that matches [search], the latest [activityAt] first. */
    fun tasks(tasks: List<TaskSummary>, gadgets: List<Gadget>, search: String): List<TaskSummary> =
        SidebarTasks.rows(tasks, gadgets).filter { matches(it.title, search) }.sortedByDescending { activityAt(it) ?: Instant.MIN }

    /**
     * When a task row last changed, as iOS `lastModifiedAt`: its update, else the end of its last run, else that run's
     * start, else its creation. Null when none can be read.
     */
    fun activityAt(task: TaskSummary): Instant? =
        listOfNotNull(task.updatedAt, task.lastRunCompletedAt, task.lastRunStartedAt, task.createdAt)
            .firstNotNullOfOrNull { runCatching { Instant.parse(it) }.getOrNull() }
}

/**
 * The Triggers section of the Tasks tab, for one search. Only active Triggers make the list and its count, the soonest
 * next run first. Up to [FOLD_ABOVE] always show; beyond that the folded list shows the next [FOLDED_ROWS]. Paused and
 * completed Triggers are kept apart in [paused], in the server's order, and those that did not run in [missed].
 */
class GroupTriggerList(schedules: List<ScheduledTask>, search: String = "") {
    val active: List<ScheduledTask>
    val missed: List<ScheduledTask>
    val paused: List<ScheduledTask>

    init {
        val matching = schedules.filter { GroupTasks.matches(it.title, search) }
        missed = matching.filter(GroupTasks::isMissed)
        paused = matching.filterNot { GroupTasks.isActive(it) || GroupTasks.isMissed(it) }
        active = matching.filter(GroupTasks::isActive)
            .sortedBy { schedule -> schedule.nextRunAt?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: Instant.MAX }
    }

    /** The number of active Triggers, shown beside the section's title. */
    val count: Int get() = active.size

    /** Whether the section has a fold: the header chevron and the Show all / Show less row. */
    val canFold: Boolean get() = count > FOLD_ABOVE

    /** The active rows to show for the account's fold choice on this device. */
    fun rows(expanded: Boolean): List<ScheduledTask> = if (canFold && !expanded) active.take(FOLDED_ROWS) else active

    companion object {
        const val FOLD_ABOVE = 3
        const val FOLDED_ROWS = 2
    }
}

/**
 * The muted time at the end of a task row, like a chat list (iOS `TaskActivityLabel`): minutes or hours today, then
 * Yesterday, then a date that names its year only when it is not this year. A time later than now reads as just now.
 */
sealed interface TaskActivityTime {
    data object JustNow : TaskActivityTime
    data class Minutes(val count: Int) : TaskActivityTime
    data class Hours(val count: Int) : TaskActivityTime
    data object Yesterday : TaskActivityTime
    data class Day(val date: LocalDate, val showsYear: Boolean) : TaskActivityTime

    companion object {
        /** The label for activity [at], read at [now] in [zone]. */
        fun of(at: Instant, now: Instant, zone: ZoneId): TaskActivityTime {
            val day = at.atZone(zone).toLocalDate()
            val today = now.atZone(zone).toLocalDate()
            if (day == today || at.isAfter(now)) {
                val minutes = Duration.between(at, now).toMinutes().coerceAtLeast(0)
                return when {
                    minutes == 0L -> JustNow
                    minutes < 60 -> Minutes(minutes.toInt())
                    else -> Hours((minutes / 60).toInt())
                }
            }
            if (day == today.minusDays(1)) return Yesterday
            return Day(day, day.year != today.year)
        }
    }
}
