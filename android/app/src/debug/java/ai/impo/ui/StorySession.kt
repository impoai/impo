package ai.impo.ui

import ai.impo.R
import ai.impo.client.GroupCode
import ai.impo.client.ImpoClient
import ai.impo.client.ProtocolJson
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import java.util.UUID

@Serializable
internal data class CastMember(val id: String, val name: String, val role: String, val mode: String, val voice: String)

@Serializable
internal data class StoryBook(
    val id: String, val title: String, val opening: String, val summary: String,
    val tags: List<String>, val places: List<String>, val roles: List<CastMember>, val cover: String? = null,
    val time: String = "",
) {
    fun actor(id: String?) = roles.firstOrNull { it.id == id }
    val seats get() = roles.filter { it.mode != "actor" }.map { it.id }
}

@Serializable
internal data class SavedStory(val id: String, val ownerId: String, val bookId: String, val title: String,
    val count: Int, val phase: String, val role: String? = null)

@Serializable
internal data class SpokenCue(val speaker: String, val text: String)

@Serializable
internal data class StoryVoice(val id: String, val label: String, val voice: String)

@Serializable
internal data class SpokenLine(val id: String, val text: String, val speaker: String, val channel: String,
    val at: Int, val target: String? = null, val cues: List<SpokenCue> = emptyList(), val opening: Boolean = false) {
    val shared get() = channel == "scene" || channel == "arrival"
    val confidential get() = channel == "private" || channel == "personal" || channel == "hint"
}

@Serializable
internal data class StoryRoom(val id: String, val ownerId: String, val phase: String, val book: StoryBook,
    val players: List<String>, val here: List<String>, val available: List<String>, val choices: List<String>,
    val entries: List<SpokenLine>, val host: Boolean, val pending: List<String>, val scene: Int? = null,
    val beat: Int? = null, val brief: String? = null, val me: String? = null, val result: String? = null,
    val voices: List<StoryVoice> = emptyList(), val names: Map<String,String> = emptyMap(), val allowLate: Boolean = true,
    val reach: List<String> = emptyList()) {
    fun near(id: String) = id in here || id in reach
    val playing get() = phase == "playing"
    val ended get() = phase == "ended"
    val present get() = book.roles.filter { it.id != me && near(it.id) }
    fun audible(line: SpokenLine) = line.shared && (line.opening || line.speaker !in players) && line.cues.isNotEmpty()
}

@Serializable
internal data class StoryCommand(val op: String, val ownerId: String? = null, val instanceId: String? = null,
    val requestId: String? = null, val target: String? = null, val text: String? = null, val place: Int? = null,
    val scene: Int? = null, val beat: Int? = null, val book: String? = null, val after: String? = null,
    val score: Boolean? = null, val entryId: String? = null, val part: Int? = null, val narrator: String? = null,
    val allowLate: Boolean? = null)

@Serializable
private data class StoryResult(val version: String? = null, val instanceId: String? = null, val story: StoryRoom? = null,
    val runs: List<SavedStory> = emptyList(), val books: List<StoryBook> = emptyList(), val pilot: Boolean = false, val error: String? = null)

@Serializable
private data class StoryRecording(val audioId: String, val url: String, val voice: String, val rate: Int)

private class StoryProblem(val code: String) : Exception()
private fun storyError(code: String?) = when (code) {
    "role" -> R.string.story_role_error
    "advanced" -> R.string.story_advanced
    "absent" -> R.string.story_absent
    "changed" -> R.string.story_changed
    "occupied" -> R.string.story_occupied
    "missing", "denied" -> R.string.story_denied
    "busy" -> R.string.story_busy
    "interrupted" -> R.string.story_interrupted
    "consent" -> R.string.story_consent
    "limit" -> R.string.story_limit
    "login" -> R.string.story_login
    else -> R.string.story_offline
}

internal class StorySession(private val api: ImpoClient, private val circle: String) {
    var library by mutableStateOf<List<StoryBook>>(emptyList())
    var plays by mutableStateOf<List<SavedStory>>(emptyList())
    var pilot by mutableStateOf(false)
    var loading by mutableStateOf(true)
    var busy by mutableStateOf(false)
    var offline by mutableStateOf(false)
    var room by mutableStateOf<StoryRoom?>(null)
    var issue by mutableStateOf<Int?>(null)
    var book by mutableStateOf<StoryBook?>(null)
    var allowLate by mutableStateOf(true)
    var role by mutableStateOf("")
    var code by mutableStateOf<GroupCode?>(null)
    var channel by mutableStateOf("act")
    var target by mutableStateOf<String?>(null)
    var ticket by mutableStateOf<StoryCommand?>(null)
    var retryable by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
    private var requestId = ""
    private val drafts = mutableStateMapOf<String, String>()
    private fun lane(scene: Int?, name: String, person: String?) = listOf(scene, name, person).joinToString("/")
    var draft: String
        get() = drafts[lane(room?.scene, channel, target)].orEmpty()
        set(value) { drafts[lane(room?.scene, channel, target)] = value }
    val locked get() = busy || ticket != null || offline || room?.pending?.isNotEmpty() == true

    suspend fun audio(command: StoryCommand): ByteArray {
        fun active() = room?.id == command.instanceId && room?.ownerId == command.ownerId && room?.me != null
        require(command.op == "voice" && active())
        val result = api.storyPreview(ProtocolJson.encodeToString(command), speech = true)
        currentCoroutineContext().ensureActive()
        val clip = ProtocolJson.decodeFromString<StoryRecording>(result)
        require(active() && clip.rate == 24000 && clip.voice.isNotBlank())
        return api.storyVoice(clip.url, clip.audioId).also { require(active()) }
    }

    private suspend fun request(command: StoryCommand): StoryResult {
        val response = ProtocolJson.decodeFromString<StoryResult>(api.storyPreview(ProtocolJson.encodeToString(command)))
        currentCoroutineContext().ensureActive()
        response.error?.let { throw StoryProblem(it) }
        return response
    }

    private suspend fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        issue = null
        try { action() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failed: StoryProblem) { issue = storyError(failed.code) }
        catch (_: Exception) { issue = R.string.story_offline }
        finally { busy = false }
    }

    suspend fun load() {
        loading = true
        try {
            perform {
                val page = request(StoryCommand("library", ownerId = circle))
                library = page.books
                plays = page.runs.filter { it.ownerId.equals(circle, ignoreCase = true) }
                pilot = page.pilot
            }
        } finally { loading = false }
    }

    fun reset() {
        room = null
        book = null
        code = null
        role = ""
        issue = null
        drafts.clear()
        offline = false
        ticket = null
        retryable = false
        mode("act")
        revision++
    }

    fun choose(value: StoryBook) {
        reset()
        book = value
        allowLate = true
        requestId = UUID.randomUUID().toString()
        role = value.seats.firstOrNull().orEmpty()
    }

    suspend fun create() = perform {
        val story = book ?: return@perform
        val response = request(StoryCommand("create", ownerId = circle, requestId = requestId, target = role, book = story.id, allowLate = allowLate))
        enter(requireNotNull(response.instanceId))
    }

    suspend fun open(play: SavedStory) = perform { enter(play.id) }
    private suspend fun enter(id: String) {
        val view = requireNotNull(request(StoryCommand("read", circle, id, score = true)).story)
        room = view
        book = null
        role = view.available.firstOrNull().orEmpty()
        revision++
    }

    suspend fun invite() = perform {
        val view = room?.takeIf { it.host } ?: return@perform
        val circle = api.forOwner(view.ownerId)
        code = circle.familyCode() ?: circle.ensureFamilyCode()
    }

    fun mode(value: String, person: String? = null) {
        channel = value
        target = person
    }

    suspend fun submit(op: String, to: String? = null, text: String? = null, place: Int? = null, admit: Boolean? = null) {
        val view = room ?: return
        if (locked) return
        send(StoryCommand(op, view.ownerId, view.id, UUID.randomUUID().toString(), to, text, place, view.scene, view.beat, allowLate = admit))
    }

    private suspend fun send(command: StoryCommand) = perform {
        ticket = command
        retryable = false
        try { request(command) }
        catch (failed: Exception) {
            if (failed is StoryProblem && failed.code != "retry" && failed.code != "offline") ticket = null
            else retryable = true
            throw failed
        } finally { revision++ }
    }

    suspend fun retry() {
        val command = ticket
        when {
            command != null && retryable -> send(command)
            room != null -> { issue = null; revision++ }
            book == null -> load()
            else -> issue = null
        }
    }

    suspend fun follow(speak: (StoryRoom, List<SpokenLine>) -> Unit) {
        val start = room ?: return
        val generation = revision
        var after: String? = null
        while (currentCoroutineContext().isActive && generation == revision) {
            val waiting = ticket
            try {
                val page = request(StoryCommand("read", start.ownerId, start.id, waiting?.requestId, after = after, score = true))
                if (room?.id != start.id || revision != generation) return
                offline = false
                after = page.version
                val next = page.story ?: continue
                val previous = room
                if (next.scene != previous?.scene) mode("act")
                room = next
                if (!next.host) code = null
                if (next.me == null && role !in next.available) role = next.available.firstOrNull().orEmpty()
                if (waiting != null && waiting == ticket && next.result != null && next.result !in setOf("pending", "unknown")) {
                    ticket = null
                    retryable = false
                    issue = if (next.result == "done") null else storyError(next.result)
                    if (next.result == "done" && waiting.text != null) {
                        val key = lane(waiting.scene, waiting.op, waiting.target)
                        if (drafts[key]?.trim() == waiting.text) drafts.remove(key)
                        if (waiting.op == "reveal" && channel == "reveal") mode("act")
                    }
                }
                if (next.me != null && channel in setOf("act", "address")) {
                    val seen = previous?.entries?.map { it.id }.orEmpty().toSet()
                    speak(next, next.entries.filter { it.id !in seen && next.audible(it) })
                }
                if (next.ended) { ticket = null; return }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failed: Exception) {
                if (failed is StoryProblem && failed.code in setOf("missing","denied","login")) {
                    reset()
                    plays = emptyList()
                    library = emptyList()
                    issue = storyError(failed.code)
                    return
                }
                offline = true
                after = null
                delay(3500)
            }
        }
    }
}
