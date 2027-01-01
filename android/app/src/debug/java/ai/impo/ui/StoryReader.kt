package ai.impo.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import kotlinx.coroutines.*

internal data class VoiceLine(
    val speaker: String, val text: String = "", val entryId: String? = null, val part: Int? = null, val target: String? = null
)

internal data class StorySettings(
    val narrate: Boolean = true, val talk: Boolean = true, val narrator: String = "night", val speed: Float = 1f
)

internal val storyRates = listOf(0.85f, 1f, 1.15f, 1.35f)

internal class StoryReader(context: Context, private val game: StorySession, private val scope: CoroutineScope, private val accountId: String) {
    private val preferences = context.getSharedPreferences("impo.story.voices", Context.MODE_PRIVATE)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private var focus: AudioFocusRequest? = null
    private var active: AudioTrack? = null
    private var job: Job? = null
    private val queue = ArrayDeque<VoiceLine>()
    private var progressKey by mutableStateOf<String?>(null)
    private var frame = 0
    val continuous get() = progressKey != null
    val single get() = !continuous && current?.entryId != null
    var hintEntry by mutableStateOf<String?>(null)
        private set
    var quiet by mutableStateOf(false)
    var instance = ""
        private set
    private var scene: Int? = null
    var settings by mutableStateOf(StorySettings(
        preferences.getBoolean("narrate", true), preferences.getBoolean("talk", true) || !preferences.getBoolean("narrate", true),
        if (preferences.getString("narrator", "night") == "clear") "clear" else "night",
        preferences.getFloat("speed", 1f).takeIf { it in storyRates } ?: 1f,
    ))
        private set
    var current by mutableStateOf<VoiceLine?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    private fun enabled(cue: SpokenCue) = if (cue.speaker == "story") settings.narrate else settings.talk

    fun canReadFrom(room: StoryRoom, entry: SpokenLine) = room.audible(entry) && entry.cues.any(::enabled)

    private fun tracks(room: StoryRoom, entries: List<SpokenLine>, explicit: Boolean = false): List<VoiceLine> =
        entries.filter(room::audible).flatMap { line ->
            line.cues.mapIndexedNotNull { index, cue ->
                if (explicit || enabled(cue)) VoiceLine(cue.speaker, cue.text, line.id, index) else null
            }
        }

    private fun bookmark(room: StoryRoom) = "reading.$accountId.${room.ownerId}.${room.id}"
    private fun after(room: StoryRoom, id: String) = tracks(room, room.entries.dropWhile { it.id != id }.drop(1))

    private fun savePosition() {
        val key = progressKey ?: return
        val clip = current ?: return
        if (clip.entryId != null) preferences.edit().putString(key, "${clip.entryId}:${clip.part}:${settings.narrator}:$frame").apply()
    }

    private fun completed(id: String) {
        progressKey?.let { preferences.edit().putString(it, "done:$id").apply() }
    }

    private fun firstListen(id: String) {
        val key = "headphonesHint.$accountId"
        if (quiet || preferences.getBoolean(key, false)) return
        preferences.edit().putBoolean(key, true).apply()
        hintEntry = id
        scope.launch { delay(4000); hintEntry = null }
    }

    fun toggle(room: StoryRoom) {
        if (continuous) return stop()
        if (quiet || room.me == null || room.id != game.room?.id) return
        val speaking = current?.entryId
        if (speaking != null && !failed && job?.isActive == true) {
            progressKey = bookmark(room)
            hintEntry = null
            savePosition()
            queue.addAll(after(room, speaking))
            return
        }
        val saved = preferences.getString(bookmark(room), null)?.split(':').orEmpty()
        val finished = hintEntry ?: saved.getOrNull(1)?.takeIf { saved.firstOrNull() == "done" }
        if (finished != null) {
            val fresh = after(room, finished)
            if (fresh.isNotEmpty() || hintEntry != null) {
                play(room, fresh, onward = true)
                if (fresh.isEmpty()) completed(finished)
                return
            }
        }
        val entry = room.entries.firstOrNull { it.id == saved.firstOrNull() && room.audible(it) }
        val part = saved.getOrNull(1)?.toIntOrNull()
        if (entry == null || part == null || part !in entry.cues.indices) return beginning(room)
        val offset = if (saved.getOrNull(2) == settings.narrator) saved.getOrNull(3)?.toIntOrNull() ?: 0 else 0
        val clips = tracks(room, listOf(entry), explicit = true).drop(part)
        play(room, clips + after(room, entry.id), onward = true, startFrame = offset)
    }

    fun beginning(room: StoryRoom) {
        if (!quiet) play(room, tracks(room, room.entries), onward = true)
    }

    fun line(room: StoryRoom, entry: SpokenLine) {
        if (!room.audible(entry)) return
        if (single && current?.entryId == entry.id && !failed) return stop()
        val clips = tracks(room, listOf(entry), explicit = true)
        if (continuous) play(room, clips + after(room, entry.id), onward = true) else play(room, clips)
    }

    fun audition(room: StoryRoom, id: String) {
        if (room.voices.none { it.id == id }) return
        stop()
        if (id == "night" || id == "clear") update(room, settings.copy(narrator = id))
        play(room, listOf(VoiceLine(id, target = id)))
    }

    fun arrive(room: StoryRoom, items: List<SpokenLine>) {
        if (instance != room.id || (!continuous && scene != room.scene)) stop()
        if (!continuous || quiet || room.me == null || items.isEmpty()) return
        val lines = tracks(room, items)
        if (lines.isEmpty()) return
        if (job?.isActive == true || failed) queue.addAll(lines) else play(room, lines, onward = true)
    }

    fun update(room: StoryRoom, change: StorySettings) {
        if (!change.narrate && !change.talk) return
        val speedOnly = settings.copy(speed = change.speed) == change
        settings = change
        preferences.edit().putBoolean("narrate", settings.narrate).putBoolean("talk", settings.talk)
            .putString("narrator", settings.narrator).putFloat("speed", settings.speed).apply()
        if (speedOnly) {
            runCatching { active?.playbackParams = PlaybackParams().setSpeed(settings.speed).setPitch(1f) }
            return
        }
        val anchor = current ?: return
        if (!continuous) return
        val rest = tracks(room, room.entries.dropWhile { it.id != anchor.entryId })
            .dropWhile { it.entryId == anchor.entryId && (it.part ?: 0) < (anchor.part ?: 0) }
        play(room, rest, onward = true, startFrame = if (rest.firstOrNull() == anchor) frame else 0)
        if (rest.isEmpty()) anchor.entryId?.let(::completed)
    }

    fun retry(room: StoryRoom) { current?.let { play(room, listOf(it) + queue, continuous, frame) } }

    fun stop() {
        savePosition()
        progressKey = null
        hintEntry = null
        job?.cancel()
        job = null
        release()
        queue.clear()
        current = null
        failed = false
    }

    private fun release() {
        active?.release()
        active = null
        focus?.let { audio?.abandonAudioFocusRequest(it) }
        focus = null
    }

    private fun acquire() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener({ if (it < 0) stop() }, Handler(Looper.getMainLooper())).build()
        check(audio?.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        focus = request
    }

    private suspend fun prepare(room: StoryRoom, item: VoiceLine, narrator: String): ByteArray =
        game.audio(StoryCommand("voice", room.ownerId, room.id, target = item.target,
            entryId = item.entryId, part = item.part, narrator = narrator))

    private fun play(room: StoryRoom, items: List<VoiceLine>, onward: Boolean = false, startFrame: Int = 0) {
        if (room.me == null || game.room?.id != room.id || (onward && quiet)) return
        stop()
        progressKey = if (onward) bookmark(room) else null
        instance = room.id
        scene = room.scene
        if (items.isEmpty()) return
        queue.addAll(items)
        job = scope.launch {
            var warm: Deferred<Result<ByteArray>>? = null
            var resumeAt = startFrame
            try {
                while (queue.isNotEmpty()) {
                    val item = queue.removeFirst()
                    current = item
                    frame = resumeAt
                    resumeAt = 0
                    savePosition()
                    val data = warm?.await()?.getOrThrow() ?: prepare(room, item, settings.narrator)
                    warm = null
                    ensureActive()
                    check(game.room?.id == instance && (continuous || game.room?.scene == scene))
                    if (focus == null) acquire()
                    val frames = data.size / 2
                    val start = frame.takeIf { it in 0 until (frames - 1) } ?: 0
                    frame = start
                    val bytes = data.size - start * 2
                    val sound = AudioTrack.Builder().setAudioAttributes(attributes)
                        .setAudioFormat(AudioFormat.Builder().setSampleRate(24000).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setBufferSizeInBytes(bytes).setTransferMode(AudioTrack.MODE_STATIC).build()
                    active = sound
                    check(sound.write(data, start * 2, bytes) == bytes)
                    sound.playbackParams = PlaybackParams().setSpeed(settings.speed).setPitch(1f)
                    sound.play()
                    if (single && item.entryId != null) firstListen(item.entryId)
                    var elapsed = 0
                    var savedAt = start
                    while (frame < frames - 1) {
                        if (warm == null && queue.isNotEmpty()) {
                            val next = queue.first()
                            warm = async { runCatching { prepare(room, next, settings.narrator) } }
                        }
                        delay(45)
                        frame = start + sound.playbackHeadPosition
                        if (continuous && frame - savedAt >= 5 * 24000) {
                            savePosition()
                            savedAt = frame
                        }
                        elapsed += 45
                        check(elapsed <= (frames - start) / 12 + 1200)
                    }
                    sound.release()
                    active = null
                }
                release()
                current?.entryId?.let(::completed)
                current = null
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                warm?.cancel()
                release()
                hintEntry = null
                failed = true
            }
        }
    }
}
