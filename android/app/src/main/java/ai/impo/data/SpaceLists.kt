package ai.impo.data

import ai.impo.client.ApiException
import ai.impo.client.Brief
import ai.impo.client.DriveListing
import ai.impo.client.DriveSkills
import ai.impo.client.BriefSettings
import ai.impo.client.Gadget
import ai.impo.client.Memory
import ai.impo.client.MemoryPage
import ai.impo.client.MemorySummary
import ai.impo.client.ProtocolJson
import ai.impo.client.ScheduledTask
import ai.impo.client.ShareSpaces
import ai.impo.client.TaskSummary
import ai.impo.client.UserModel
import ai.impo.client.UserModelThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

@Serializable internal data class KeptMoments(val briefs: List<Brief>, val cursor: String?, val settings: BriefSettings?)

@Serializable internal data class KeptMemories(val summary: MemorySummary, val pages: Map<String, MemoryPage> = emptyMap())

@Serializable internal data class SpaceLists(
    val tasks: List<TaskSummary>? = null,
    val schedules: List<ScheduledTask>? = null,
    val gadgets: List<Gadget>? = null,
    val moments: KeptMoments? = null,
    val memories: KeptMemories? = null,
    val drive: Map<String, DriveListing>? = null,
    val driveSkills: DriveSkills? = null,
    val goals: List<UserModelThread>? = null,
) {
    companion object {
        fun of(state: AppState) = SpaceLists(
            tasks = state.tasks.takeIf { state.tasksLoaded },
            schedules = state.schedules.takeIf { state.schedulesLoaded },
            gadgets = state.gadgets.takeIf { state.gadgetsLoaded },
            moments = KeptMoments(state.briefs, state.briefCursor, state.briefSettings).takeIf { state.briefsLoaded && state.briefDate == null },
            memories = KeptMemories(state.memorySummary, state.memoryPages).takeIf { state.memoriesLoaded },
            drive = state.drivePages.takeIf { it.isNotEmpty() },
            driveSkills = state.driveSkills,
            goals = state.goals,
        )
    }
}

internal data class SpaceListKey(val account: String, val space: String) {
    companion object {
        fun accountTag(baseUrl: String, accountId: String) = "$baseUrl|$accountId"
        fun of(account: Account, ownerId: String? = account.context?.ownerId) = SpaceListKey(accountTag(account.baseUrl, account.id), ShareSpaces.key(ownerId))
    }
}

internal class SpaceListMemory(private val directory: File? = null) {
    private val spaces = ConcurrentHashMap<SpaceListKey, SpaceLists>()
    private val known = ConcurrentHashMap.newKeySet<SpaceListKey>()
    private val disk = Mutex()

    fun keep(key: SpaceListKey, lists: SpaceLists) {
        known.add(key)
        if (lists == SpaceLists()) spaces.remove(key) else spaces[key] = lists
    }

    fun forget(key: SpaceListKey) { known.add(key); spaces.remove(key) }

    fun clear() { spaces.clear(); known.clear() }

    fun restore(key: SpaceListKey?, state: AppState): AppState {
        val kept = key?.let(spaces::get) ?: return state
        var next = state
        kept.tasks?.let { next = next.copy(tasks = it, tasksLoaded = true) }
        kept.schedules?.let { next = next.copy(schedules = it, schedulesLoaded = true) }
        kept.gadgets?.let { next = next.copy(gadgets = it, gadgetsLoaded = true, gadgetsIncomplete = false) }
        kept.drive?.let { next = next.copy(drivePages = it) }
        kept.goals?.let { next = next.copy(goals = it) }
        kept.driveSkills?.let { next = next.copy(driveSkills = it) }
        kept.moments?.let { next = next.copy(briefs = it.briefs, briefCursor = it.cursor, briefSettings = it.settings ?: next.briefSettings, briefsLoaded = true) }
        kept.memories?.let { memories ->
            val page = memories.pages[memoryPageKey(next.memoryCategory)]
            next = next.copy(memorySummary = memories.summary, memoryPages = memories.pages, memoriesLoaded = true,
                memories = page?.memories.orEmpty(), memoryCursor = page?.nextCursor)
        }
        return next
    }

    suspend fun load(key: SpaceListKey) {
        val root = directory ?: return
        if (!known.add(key)) return
        val lists = disk.withLock {
            withContext(Dispatchers.IO) { runCatching { ProtocolJson.decodeFromString<SpaceLists>(file(root, key).readText(Charsets.UTF_8)) }.getOrNull() }
        }
        if (lists != null) spaces.putIfAbsent(key, lists)
    }

    suspend fun persist(key: SpaceListKey) {
        val root = directory ?: return
        disk.withLock {
            withContext(Dispatchers.IO) {
                val target = file(root, key)
                val lists = spaces[key]
                if (lists == null) { target.delete(); return@withContext }
                target.parentFile?.mkdirs()
                val temporary = File(target.parentFile, "${target.name}.tmp")
                FileOutputStream(temporary).use { it.write(ProtocolJson.encodeToString(lists).toByteArray(Charsets.UTF_8)); it.fd.sync() }
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }
        }
    }

    suspend fun removeAccount(account: String) {
        spaces.keys.filter { it.account == account }.forEach { spaces.remove(it); known.remove(it) }
        known.removeIf { it.account == account }
        val root = directory ?: return
        disk.withLock { withContext(Dispatchers.IO) { File(root, hash(account)).deleteRecursively() } }
    }

    private fun file(root: File, key: SpaceListKey) = File(File(root, hash(key.account)), hash(key.space) + ".json")
    private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}

internal fun AppState.withoutList(area: String): AppState = when (area) {
    "tasks" -> copy(tasks = emptyList(), tasksLoaded = false)
    "schedules" -> copy(schedules = emptyList(), schedulesLoaded = false)
    "gadgets" -> copy(gadgets = emptyList(), gadgetsLoaded = false, gadgetsIncomplete = false)
    "userModel" -> copy(userModel = null, goals = null)
    "briefs" -> copy(briefs = emptyList(), briefCursor = null, briefsLoaded = false)
    else -> this
}

internal fun AppState.withUserModel(model: UserModel): AppState =
    copy(userModel = model, goals = model.threads.filter(UserModelThread::goal), errors = errors - "goals")

internal fun AppState.withoutGoal(id: String): AppState = copy(
    userModel = userModel?.let { model -> model.copy(threads = model.threads.filter { it.id != id }) },
    goals = goals?.filter { it.id != id }, leavingGoals = leavingGoals - id)

internal fun listRefused(failure: Throwable): Boolean = failure is ApiException && (failure.statusCode == 401 || failure.statusCode == 403)

internal fun memoryPageKey(category: String?): String = category.orEmpty()

internal fun AppState.openingMemories(category: String?): AppState {
    if (category == memoryCategory) return this
    val page = memoryPages[memoryPageKey(category)]
    return copy(memoryCategory = category, memories = page?.memories.orEmpty(), memoryCursor = page?.nextCursor)
}

internal fun AppState.withMemories(category: String?, page: MemoryPage, summary: MemorySummary, more: Boolean): AppState {
    val key = memoryPageKey(category)
    val rows = (if (more) memories + page.memories else page.memories).distinctBy(Memory::id)
    fun holds(name: String) = (if (name.isEmpty()) summary.total else summary.categories[name] ?: 0) > 0
    val pages = memoryPages.filterKeys { it != key && holds(it) } + (key to MemoryPage(rows, page.nextCursor))
    return copy(memories = rows, memoryCursor = page.nextCursor, memorySummary = summary, memoriesLoaded = true, memoryPages = pages)
}

internal fun AppState.withoutMemory(id: String): AppState = copy(memories = memories.filter { it.id != id },
    memoryPages = memoryPages.mapValues { (_, page) -> page.copy(memories = page.memories.filter { it.id != id }) })
