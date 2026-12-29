package ai.impo.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class GroupTasksTest {
    private fun trigger(title: String, next: String? = null, enabled: Boolean = true) = ScheduledTask(
        id = title.lowercase(), title = title, goal = "Do $title", action = ScheduleAction.RUN, schedule = TaskSchedule(timeZone = "UTC"),
        enabled = enabled, revision = "1", nextRunAt = next, createdAt = "2026-12-01T09:00:00Z", updatedAt = "2026-12-01T09:00:00Z")

    private fun task(id: String, title: String, createdAt: String, updatedAt: String? = null, runStartedAt: String? = null, runCompletedAt: String? = null) =
        TaskSummary(taskId = id, conversationId = "conversation-$id", title = title, status = "idle", createdAt = createdAt, updatedAt = updatedAt,
            lastRunStartedAt = runStartedAt, lastRunCompletedAt = runCompletedAt)

    private val later = trigger("Later", "2026-12-07T09:00:00Z")
    private val paused = trigger("Paused", "2026-12-04T09:00:00Z", enabled = false)
    private val completed = trigger("Completed")
    private val next = trigger("Next", "2026-12-05T09:00:00.000Z")
    private val second = trigger("Second", "2026-12-06T09:00:00Z")
    private val third = trigger("Third", "2026-12-06T10:00:00Z")

    @Test fun onlyTriggersThatRunAgainAreActive() {
        assertTrue(GroupTasks.isActive(next))
        assertFalse("switched off", GroupTasks.isActive(paused))
        assertFalse("no next run: completed", GroupTasks.isActive(completed))
    }

    @Test fun pausedAndCompletedTriggersStayApartInTheServersOrder() {
        val list = GroupTriggerList(listOf(later, paused, completed, next))
        assertEquals(listOf("Next", "Later"), list.active.map { it.title })
        assertEquals(listOf("Paused", "Completed"), list.paused.map { it.title })
        assertEquals("the count names active Triggers only", 2, list.count)
    }

    @Test fun aMissedTriggerIsNeitherCompletedNorPaused() {
        val missed = trigger("Missed", enabled = false).copy(missedAt = "2026-12-05T09:00:00Z")
        val recurring = trigger("Back", "2026-12-09T09:00:00Z").copy(missedAt = "2026-12-05T09:00:00Z")
        val list = GroupTriggerList(listOf(missed, recurring, paused, completed))
        assertEquals(listOf("Missed"), list.missed.map { it.title })
        assertEquals(listOf("Back"), list.active.map { it.title })
        assertEquals(listOf("Paused", "Completed"), list.paused.map { it.title })
    }

    @Test fun threeActiveTriggersAllShowEvenWithPausedOnes() {
        val list = GroupTriggerList(listOf(later, paused, completed, next, second))
        assertFalse(list.canFold)
        assertEquals(listOf("Next", "Second", "Later"), list.rows(expanded = false).map { it.title })
    }

    @Test fun moreThanThreeActiveTriggersFoldToTheNextTwo() {
        val list = GroupTriggerList(listOf(later, third, paused, second, next))
        assertTrue(list.canFold)
        assertEquals(listOf("Next", "Second"), list.rows(expanded = false).map { it.title })
        assertEquals(listOf("Next", "Second", "Third", "Later"), list.rows(expanded = true).map { it.title })
    }

    @Test fun searchFiltersBothKindsBeforeTheFold() {
        val calendar = trigger("Review calendar", "2026-12-08T09:00:00Z")
        val pausedCalendar = trigger("Calendar cleanup", enabled = false)
        val list = GroupTriggerList(listOf(later, second, third, next, calendar, pausedCalendar), search = "  CALENDAR ")
        assertEquals(1, list.count)
        assertFalse(list.canFold)
        assertEquals(listOf("Review calendar"), list.rows(expanded = false).map { it.title })
        assertEquals(listOf("Calendar cleanup"), list.paused.map { it.title })
    }

    @Test fun taskSearchMatchesTitlesAndLeavesGadgetConversationsOut() {
        val tasks = listOf(task("a", "Plan the trip", "2026-12-01T09:00:00Z"), task("b", "Sort photos", "2026-12-02T09:00:00Z"),
            task("gadget", "Speaker", "2026-12-03T09:00:00Z"))
        val gadgets = listOf(Gadget(pairingId = "g", nodeId = "n", name = "Speaker", conversation = GadgetConversation("gadget")))
        assertEquals(listOf("b", "a"), GroupTasks.tasks(tasks, gadgets, "").map { it.taskId })
        assertEquals(listOf("a"), GroupTasks.tasks(tasks, gadgets, " trip ").map { it.taskId })
        assertEquals(emptyList<String>(), GroupTasks.tasks(tasks, gadgets, "speaker").map { it.taskId })
    }

    @Test fun aTaskRowsTimeIsItsLastChange() {
        assertEquals(Instant.parse("2026-12-02T09:00:00Z"), GroupTasks.activityAt(task("a", "A", "2026-12-01T09:00:00Z", "2026-12-02T09:00:00Z")))
        assertEquals(Instant.parse("2026-12-01T09:00:00Z"), GroupTasks.activityAt(task("a", "A", "2026-12-01T09:00:00Z")))
        assertEquals(Instant.parse("2026-12-03T09:05:00Z"), GroupTasks.activityAt(task("a", "A", "2026-12-01T09:00:00Z",
            runStartedAt = "2026-12-03T09:00:00Z", runCompletedAt = "2026-12-03T09:05:00Z")))
        assertEquals(Instant.parse("2026-12-03T09:00:00Z"), GroupTasks.activityAt(task("a", "A", "2026-12-01T09:00:00Z", runStartedAt = "2026-12-03T09:00:00Z")))
        assertNull(GroupTasks.activityAt(task("a", "A", "unknown")))
    }

    @Test fun tasksSortByTheirLastActivity() {
        val edited = task("edited", "Edited", "2026-12-01T09:00:00Z", "2026-12-02T09:00:00Z")
        val ran = task("ran", "Ran", "2026-11-30T09:00:00Z", runStartedAt = "2026-12-03T08:00:00Z", runCompletedAt = "2026-12-03T08:10:00.000Z")
        val created = task("created", "Created", "2026-12-02T12:00:00Z")
        assertEquals(listOf("ran", "created", "edited"), GroupTasks.tasks(listOf(edited, ran, created), emptyList(), "").map { it.taskId })
    }

    @Test fun theRowTimeReadsLikeAChatList() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = Instant.parse("2026-12-04T06:30:00Z")
        fun at(value: String) = TaskActivityTime.of(Instant.parse(value), now, zone)
        assertEquals(TaskActivityTime.JustNow, at("2026-12-04T06:29:30Z"))
        assertEquals("a time ahead of the clock", TaskActivityTime.JustNow, at("2026-12-04T06:45:00Z"))
        assertEquals(TaskActivityTime.Minutes(5), at("2026-12-04T06:25:00Z"))
        assertEquals(TaskActivityTime.Minutes(59), at("2026-12-04T05:30:01Z"))
        assertEquals(TaskActivityTime.Hours(2), at("2026-12-04T04:00:00Z"))
        assertEquals("after local midnight is still today", TaskActivityTime.Hours(14), at("2026-12-03T16:00:00Z"))
        assertEquals(TaskActivityTime.Yesterday, at("2026-12-03T15:59:00Z"))
        assertEquals(TaskActivityTime.Day(LocalDate.of(2026, 12, 2), showsYear = false), at("2026-12-02T08:00:00Z"))
        assertEquals(TaskActivityTime.Day(LocalDate.of(2025, 12, 31), showsYear = true), at("2025-12-31T08:00:00Z"))
    }
}
