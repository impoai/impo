package ai.impo.client

import kotlinx.serialization.Serializable

@Serializable data class TaskSchedule(
    val frequency: String = "daily", val timeZone: String = java.time.ZoneId.systemDefault().id,
    val runAt: String? = null, val time: String? = "09:00", val weekdays: List<Int> = emptyList(),
)
/** `run` starts a Task that carries out `goal`; `notify` is a reminder whose push title is `title` and body is `goal`. */
object ScheduleAction { const val RUN = "run"; const val NOTIFY = "notify" }
@Serializable data class ScheduledTaskInput(val title: String, val goal: String, val action: String, val schedule: TaskSchedule, val enabled: Boolean = true)
@Serializable data class ScheduledTask(
    val id: String, val title: String, val goal: String, val action: String, val schedule: TaskSchedule, val enabled: Boolean,
    val revision: String, val nextRunAt: String?, val createdAt: String, val updatedAt: String,
    /** Who created it, in a Family context only (contracts/family.md). */
    val author: MessageAuthor? = null,
    /** When the newest occurrence did not run because the person was away; null from an older server. */
    val missedAt: String? = null,
) {
    val input get() = ScheduledTaskInput(title, goal, action, schedule, enabled)
    val isReminder get() = action == ScheduleAction.NOTIFY
}
@Serializable data class ScheduledTasksResponse(val schedules: List<ScheduledTask>)
/** `status` is `notified` for a reminder occurrence (no Task), `skipped_overlap` for a skipped run and `missed` for one that came due while the person was away. */
@Serializable data class ScheduledTaskRun(val id: String, val taskId: String?, val scheduledAt: String, val createdAt: String, val status: String)
@Serializable data class ScheduledTaskRunPage(val runs: List<ScheduledTaskRun>, val nextCursor: String?)
@Serializable internal data class ScheduleDeletionReceipt(val deleted: Boolean)
