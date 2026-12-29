package ai.impo.data

import ai.impo.client.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException

class SpaceListsTest {
    private val personal = Account("alice", "Alice", null, "https://api.impo.ai", false, "s1")
    private val smiths = personal.copy(context = ActiveContext("f1", "The Smiths"))
    private val chens = personal.copy(context = ActiveContext("f2", "The Chens"))
    private val bob = Account("bob", "Bob", null, "https://api.impo.ai", false, "s2")
    private fun task(id: String) = TaskSummary(id, "c-$id", "Task $id", "done", "2026-12-05T08:00:00Z")
    private fun trigger(id: String) = ScheduledTask(id, "Trigger $id", "goal", "task", TaskSchedule(timeZone = "UTC"), true, "r1", null,
        "2026-12-05T08:00:00Z", "2026-12-05T08:00:00Z")
    private fun moment(id: String) = Brief(id, "2026-12-05", "UTC", "daily", "Moment $id", "2026-12-05T08:00:00Z", "2026-12-05T08:00:00Z", "completed")
    private fun gadget(id: String) = Gadget("p-$id", "n-$id", "Lamp $id")
    private fun loaded(account: Account, tag: String) = AppState(account = account,
        tasks = listOf(task(tag)), tasksLoaded = true, schedules = listOf(trigger(tag)), schedulesLoaded = true,
        gadgets = listOf(gadget(tag)), gadgetsLoaded = true,
        briefs = listOf(moment(tag)), briefCursor = "next-$tag", briefSettings = BriefSettings(false), briefsLoaded = true)
    private fun memory(id: String, vararg categories: String) = Memory(id, "Memory $id", categories.toList(), emptyList(), "2026-12-05T08:00:00Z", "2026-12-05T08:00:00Z")
    private fun remembered(account: Account, tag: String) = loaded(account, tag).copy(memoriesLoaded = true,
        memorySummary = MemorySummary(2, mapOf("health" to 1)), memories = listOf(memory("all-$tag"), memory("health-$tag", "health")),
        memoryPages = mapOf("" to MemoryPage(listOf(memory("all-$tag"), memory("health-$tag", "health")), "more-$tag"), "health" to MemoryPage(listOf(memory("health-$tag", "health")))))
    private fun SpaceListMemory.keepShown(state: AppState) = keep(SpaceListKey.of(state.account!!), SpaceLists.of(state))
    private fun SpaceListMemory.open(account: Account) = restore(SpaceListKey.of(account), AppState(account = account))
    private fun AppState.knowsNothing() = !tasksLoaded && !schedulesLoaded && !gadgetsLoaded && !briefsLoaded && !memoriesLoaded &&
        tasks.isEmpty() && schedules.isEmpty() && gadgets.isEmpty() && briefs.isEmpty() && memories.isEmpty() && memoryPages.isEmpty()
    private fun directory(): File = kotlin.io.path.createTempDirectory("space-lists").toFile().also { it.deleteOnExit() }

    @Test fun aSwitchBackShowsTheSpacesKeptListsAtOnce() {
        val memory = SpaceListMemory()
        memory.keepShown(loaded(smiths, "smiths"))
        val back = memory.open(smiths)
        assertTrue("no loading row on any list", back.tasksLoaded && back.schedulesLoaded && back.gadgetsLoaded && back.briefsLoaded)
        assertEquals(listOf(task("smiths")), back.tasks)
        assertEquals(listOf(trigger("smiths")), back.schedules)
        assertEquals(listOf(gadget("smiths")), back.gadgets)
        assertEquals(listOf(moment("smiths")), back.briefs)
        assertEquals("next-smiths", back.briefCursor)
        assertEquals(BriefSettings(false), back.briefSettings)
        assertTrue("a space never read keeps nothing", memory.open(chens).knowsNothing())
    }

    @Test fun aDifferentAnswerReplacesTheKeptList() {
        val memory = SpaceListMemory()
        memory.keepShown(loaded(smiths, "old"))
        val answered = memory.open(smiths).copy(tasks = listOf(task("new")), gadgets = emptyList())
        memory.keepShown(answered)
        val back = memory.open(smiths)
        assertEquals(listOf(task("new")), back.tasks)
        assertTrue("an empty answer is an answer: the empty state, no loading row", back.gadgetsLoaded && back.gadgets.isEmpty())
        assertEquals(listOf(trigger("old")), back.schedules)
        assertEquals(SpaceLists.of(answered), SpaceLists.of(back))
    }

    @Test fun goalsAreKeptWithoutTheRestOfTheModelAndAFinishedGoalLeavesBoth() {
        val memory = SpaceListMemory()
        val run = UserModelThread("g1", "Run 10 km", lastActivityAt = "2026-12-05T08:00:00Z")
        val book = UserModelThread("g2", "Read a book", lastActivityAt = "2026-12-05T08:00:00Z")
        val topic = UserModelThread("t1", "Work", lastActivityAt = "2026-12-05T08:00:00Z", goal = false)
        val shown = loaded(personal, "p").withUserModel(UserModel(threads = listOf(run, topic, book), people = listOf(UserModelPerson("p1", "Jerry"))))
        memory.keepShown(shown)
        val back = memory.open(personal)
        assertEquals(listOf(run, book), back.goals)
        assertNull("only the goals stay on the device", back.userModel)
        val left = shown.copy(leavingGoals = setOf("g1")).withoutGoal("g1")
        assertEquals(listOf(book), left.goals)
        assertEquals(listOf(topic, book), left.userModel?.threads)
        assertTrue(left.leavingGoals.isEmpty())
    }

    @Test fun aRefusalClearsTheKeptListAndAConnectionFailureKeepsIt() {
        assertTrue(listRefused(ApiException(401, "unauthorized", "x")))
        assertTrue(listRefused(ApiException(403, "owner_unavailable", "x")))
        assertTrue(listRefused(ApiException(403, "forbidden", "x")))
        assertFalse(listRefused(IOException("offline")))
        assertFalse(listRefused(ApiException(503, "unavailable", "x", retryable = true)))
        assertFalse(listRefused(ApiException(500, "internal_error", "x")))

        val memory = SpaceListMemory()
        memory.keepShown(loaded(smiths, "s"))
        val refused = memory.open(smiths).withoutList("tasks")
        assertTrue(refused.tasks.isEmpty())
        assertFalse(refused.tasksLoaded)
        memory.keepShown(refused)
        val back = memory.open(smiths)
        assertFalse("the refused list shows its own state, not the old rows", back.tasksLoaded)
        assertTrue(back.tasks.isEmpty())
        assertTrue("the other lists stay", back.schedulesLoaded && back.gadgetsLoaded && back.briefsLoaded)
        val allRefused = listOf("schedules", "gadgets", "briefs").fold(back) { state, area -> state.withoutList(area) }
        assertNull(allRefused.briefCursor)
        memory.keepShown(allRefused)
        assertTrue(memory.open(smiths).knowsNothing())

        memory.keepShown(loaded(smiths, "s"))
        memory.forget(SpaceListKey.of(smiths))
        assertTrue("owner_unavailable: the lost Group's lists go with it", memory.open(smiths).knowsNothing())
    }

    @Test fun keptListsNeverCrossSpacesOrAccounts() {
        val memory = SpaceListMemory()
        memory.keepShown(loaded(smiths, "smiths"))
        memory.keepShown(loaded(personal, "personal"))
        assertTrue(memory.open(chens).knowsNothing())
        assertEquals(listOf(task("personal")), memory.open(personal).tasks)
        assertEquals(listOf(task("smiths")), memory.open(smiths).tasks)
        assertEquals(listOf(gadget("smiths")), memory.open(smiths).gadgets)
        assertTrue("another account", memory.open(bob).knowsNothing())
        assertTrue("another account in the same Group", memory.open(bob.copy(context = smiths.context)).knowsNothing())
        assertEquals("another sign-in of the same person keeps the person's lists", listOf(task("personal")), memory.open(personal.copy(sessionId = "s3")).tasks)
        assertTrue("the same person on another server", memory.open(personal.copy(baseUrl = "http://10.0.2.2:8787")).knowsNothing())
        assertTrue(memory.restore(null, AppState()).knowsNothing())

        memory.keepShown(loaded(personal, "day").copy(briefDate = "2026-12-01"))
        val filtered = memory.open(personal)
        assertFalse("Moments filtered to one day are not the space's Moments", filtered.briefsLoaded)
        assertTrue(filtered.briefs.isEmpty())
        assertEquals(listOf(task("day")), filtered.tasks)

        memory.clear()
        assertTrue("sign-out drops every kept list", memory.open(smiths).knowsNothing() && memory.open(personal).knowsNothing())
    }

    @Test fun memoryReopensFromTheSpacesKeptPages() {
        val memory = SpaceListMemory()
        memory.keepShown(remembered(smiths, "smiths"))
        val back = memory.open(smiths)
        assertTrue("no empty About you while Memory is read", back.memoriesLoaded)
        assertEquals(MemorySummary(2, mapOf("health" to 1)), back.memorySummary)
        assertEquals(listOf("all-smiths", "health-smiths"), back.memories.map { it.id })
        assertEquals("more-smiths", back.memoryCursor)
        assertEquals(listOf("health-smiths"), back.openingMemories("health").memories.map { it.id })
        assertTrue("another Group never sees The Smiths' memories", memory.open(chens).knowsNothing())
        assertTrue("Personal neither", memory.open(personal).knowsNothing())
        assertFalse("Memory never read keeps nothing", SpaceLists.of(loaded(personal, "p")).memories != null)
    }

    @Test fun memoryPagesFollowEachAnswer() {
        val shown = remembered(personal, "p")
        val other = shown.openingMemories("work")
        assertEquals("a category never read starts empty, not with another category's rows", emptyList<Memory>(), other.memories)
        assertEquals("work", other.memoryCategory)
        assertSame("the same category keeps its rows during the read", shown, shown.openingMemories(null))

        val answered = shown.withMemories(null, MemoryPage(listOf(memory("new")), null), MemorySummary(1, emptyMap()), more = false)
        assertEquals(listOf("new"), answered.memories.map { it.id })
        assertNull(answered.memoryCursor)
        assertEquals("a category that holds nothing now drops its kept page", setOf(""), answered.memoryPages.keys)
        val next = shown.withMemories(null, MemoryPage(listOf(memory("health-p", "health"), memory("third")), null), MemorySummary(3, mapOf("health" to 1)), more = true)
        assertEquals(listOf("all-p", "health-p", "third"), next.memories.map { it.id })
        assertEquals(next.memories, next.memoryPages.getValue("").memories)

        val forgotten = shown.withoutMemory("health-p")
        assertEquals(listOf("all-p"), forgotten.memories.map { it.id })
        assertTrue("every kept page drops it at once", forgotten.memoryPages.values.none { page -> page.memories.any { it.id == "health-p" } })
    }

    @Test fun theDriveReopensFromItsKeptPagesInEachSpaceAndAfterAColdStart() = runBlocking {
        val folder = DriveItem("d1", kind = "folder", name = "Trip", createdAt = "2026-12-08T08:00:00Z", updatedAt = "2026-12-08T08:00:00Z", childCount = 2)
        val page = DriveListing(listOf(folder), "next")
        val shown = AppState(account = smiths, drivePages = DriveRules.keep(emptyMap(), DriveLocation().key, page))
        val root = directory()
        val before = SpaceListMemory(root)
        before.keepShown(shown)
        assertEquals(page, before.open(smiths).drivePages[DriveLocation().key])
        assertTrue("another space keeps no drive", before.open(chens).drivePages.isEmpty())
        before.persist(SpaceListKey.of(smiths))
        val launch = SpaceListMemory(root)
        launch.load(SpaceListKey.of(smiths))
        assertEquals("a cold start draws the kept first page", page, launch.open(smiths).drivePages[DriveLocation().key])
        assertNull("no drive page is kept while none was read", SpaceLists.of(AppState(account = smiths)).drive)
    }

    @Test fun aColdStartDrawsTheListsKeptOnThisDevice() = runBlocking {
        val root = directory()
        val before = SpaceListMemory(root)
        before.keepShown(remembered(smiths, "smiths"))
        before.persist(SpaceListKey.of(smiths))
        before.keepShown(loaded(personal, "personal"))
        before.persist(SpaceListKey.of(personal))

        val launch = SpaceListMemory(root)
        assertTrue("nothing before the device copy is read", launch.open(smiths).knowsNothing())
        launch.load(SpaceListKey.of(smiths))
        val smithsBack = launch.open(smiths)
        assertEquals(listOf(task("smiths")), smithsBack.tasks)
        assertEquals(listOf(gadget("smiths")), smithsBack.gadgets)
        assertEquals(listOf(moment("smiths")), smithsBack.briefs)
        assertEquals(listOf("all-smiths", "health-smiths"), smithsBack.memories.map { it.id })
        assertTrue("a space is read only when it opens", launch.open(personal).knowsNothing())
        launch.load(SpaceListKey.of(chens))
        assertTrue(launch.open(chens).knowsNothing())
        launch.load(SpaceListKey.of(bob.copy(context = smiths.context)))
        assertTrue("another account's copy of the same Group is its own", launch.open(bob.copy(context = smiths.context)).knowsNothing())

        launch.keepShown(loaded(personal, "newer"))
        launch.load(SpaceListKey.of(personal))
        assertEquals("a list already answered in this process is never replaced by the older copy", listOf(task("newer")), launch.open(personal).tasks)
    }

    @Test fun aLostGroupOrASignOutDeletesTheDeviceCopy() = runBlocking {
        val root = directory()
        val memory = SpaceListMemory(root)
        memory.keepShown(loaded(smiths, "smiths"))
        memory.persist(SpaceListKey.of(smiths))
        memory.keepShown(loaded(personal, "personal"))
        memory.persist(SpaceListKey.of(personal))
        memory.forget(SpaceListKey.of(smiths))
        memory.persist(SpaceListKey.of(smiths))
        SpaceListMemory(root).let { next ->
            next.load(SpaceListKey.of(smiths))
            assertTrue("owner_unavailable or no longer listed: the Group's copy is gone", next.open(smiths).knowsNothing())
            next.load(SpaceListKey.of(personal))
            assertEquals(listOf(task("personal")), next.open(personal).tasks)
        }

        val refused = memory.open(personal).withoutList("tasks")
        memory.keepShown(refused)
        memory.persist(SpaceListKey.of(personal))
        SpaceListMemory(root).let { next ->
            next.load(SpaceListKey.of(personal))
            assertFalse("a refused list leaves the device copy too", next.open(personal).tasksLoaded)
            assertTrue(next.open(personal).gadgetsLoaded)
        }

        memory.removeAccount(SpaceListKey.accountTag(personal.baseUrl, personal.id))
        assertTrue(memory.open(personal).knowsNothing())
        SpaceListMemory(root).let { next ->
            next.load(SpaceListKey.of(personal))
            assertTrue("sign-out leaves nothing of the account on the device", next.open(personal).knowsNothing())
        }
    }

    @Test fun anUnreadableCopyIsNone() = runBlocking {
        val root = directory()
        val memory = SpaceListMemory(root)
        memory.keepShown(loaded(smiths, "smiths"))
        memory.persist(SpaceListKey.of(smiths))
        root.walkTopDown().filter { it.isFile }.forEach { it.writeText("{not json") }
        val next = SpaceListMemory(root)
        next.load(SpaceListKey.of(smiths))
        assertTrue(next.open(smiths).knowsNothing())
    }
}
