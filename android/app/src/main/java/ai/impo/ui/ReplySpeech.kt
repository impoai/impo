package ai.impo.ui

import ai.impo.AppLocale
import ai.impo.client.ApiException
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Plays one read-aloud link. Callbacks arrive on the main thread and only for the clip playing now. */
internal interface ReplyPlayer {
    /** False when the clip cannot start (audio focus refused). [ended]: it finished, or another sound took focus. */
    fun play(url: String, started: () -> Unit, stalled: () -> Unit, ended: () -> Unit, failed: () -> Unit): Boolean
    fun stop()
}

/**
 * Read aloud (`contracts/message-actions.md`): one reply plays at a time across the app. A tap reads a
 * reply ([toggle]); Main Chat's Auto read starts one on its own ([autoRead]). An automatic read asks
 * again for the speech link after 1 s and 3 s while the server answers 404 or 409, because the link can
 * trail the finished reply; then it fails like a tap. Main thread only.
 */
internal class ReplyReader(private val scope: CoroutineScope, private val player: ReplyPlayer) {
    enum class Phase { LOADING, PLAYING }
    data class Reading(val messageId: String, val phase: Phase)

    private val mutableState = MutableStateFlow<Reading?>(null)
    val state: StateFlow<Reading?> = mutableState
    private val mutableFailures = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** The message ID of a reply that could not be read aloud. */
    val failures: SharedFlow<String> = mutableFailures
    private var job: Job? = null
    /** Each read has its own number; a late answer or callback for an older read changes nothing. */
    private var generation = 0
    /** The automatic read may still ask again for its link. */
    private var retries = false
    /** The automatic read waits before asking again. */
    private var waiting = false

    /** Starts reading [messageId], or stops it when it is already loading or playing. */
    fun toggle(messageId: String, link: suspend () -> String) {
        if (mutableState.value?.messageId == messageId) { stop(); return }
        start(messageId, link, automatic = false)
    }

    /** Auto read: starts [messageId] exactly as a tap would, replacing any reply that reads now. */
    fun autoRead(messageId: String, link: suspend () -> String) = start(messageId, link, automatic = true)

    /** Something else happened (a tap in an action row, a new send): an automatic read asks no more. */
    fun cancelRetries() {
        if (!retries) return
        retries = false
        if (waiting) stop()
    }

    /** Stops reading only if [messageId] is the reply being read. */
    fun stop(messageId: String) { if (mutableState.value?.messageId == messageId) stop() }

    fun stop() {
        generation++
        job?.cancel(); job = null
        retries = false; waiting = false
        player.stop()
        mutableState.value = null
    }

    private fun start(messageId: String, link: suspend () -> String, automatic: Boolean) {
        stop()
        val read = generation
        retries = automatic
        mutableState.value = Reading(messageId, Phase.LOADING)
        job = scope.launch {
            try {
                val url = speechLink(link, automatic)
                if (read != generation) return@launch
                retries = false
                // A cancelled automatic read ends quietly: the person moved on.
                if (url == null) { stop(); return@launch }
                val playing = player.play(url,
                    started = { if (read == generation) mutableState.value = Reading(messageId, Phase.PLAYING) },
                    stalled = { if (read == generation) mutableState.value = Reading(messageId, Phase.LOADING) },
                    ended = { if (read == generation) stop() },
                    failed = { fail(read, messageId) })
                if (!playing) fail(read, messageId)
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { fail(read, messageId) }
        }
    }

    /** The speech link; null when the automatic read's retries were cancelled before one came. */
    private suspend fun speechLink(link: suspend () -> String, automatic: Boolean): String? {
        var attempt = 0
        while (true) {
            try { return link() }
            catch (error: ApiException) {
                if (!automatic || error.statusCode !in TrailingLinkStatuses || attempt == AutoReadRetryDelays.size) throw error
                if (!retries) return null
                waiting = true
                try { delay(AutoReadRetryDelays[attempt++]) } finally { waiting = false }
            }
        }
    }

    private fun fail(read: Int, messageId: String) {
        if (read != generation) return
        stop(); mutableFailures.tryEmit(messageId)
    }

    companion object {
        /** Asked again after 1 s, then after 3 s (contracts/message-actions.md, Auto read, Timing). */
        val AutoReadRetryDelays = listOf(1_000L, 3_000L)
        private val TrailingLinkStatuses = setOf(404, 409)
    }
}

/** The app's one reader. The first play of a reply is a stream without a length, so MediaPlayer prepares it asynchronously. */
internal object ReplySpeech {
    private val player = MediaReplyPlayer()
    private val reader = ReplyReader(MainScope(), player)
    val state: StateFlow<ReplyReader.Reading?> get() = reader.state
    val failures: SharedFlow<String> get() = reader.failures

    fun toggle(context: Context, messageId: String, link: suspend () -> String) { player.context = context.applicationContext; reader.toggle(messageId, link) }
    fun autoRead(context: Context, messageId: String, link: suspend () -> String) { player.context = context.applicationContext; reader.autoRead(messageId, link) }
    fun cancelRetries() = reader.cancelRetries()
    fun stop(messageId: String) = reader.stop(messageId)
    fun stop() = reader.stop()
}

/**
 * Playback holds transient audio focus, so other audio pauses and resumes afterwards; losing focus
 * stops reading. Rewind's microphone is unaffected.
 */
internal class MediaReplyPlayer : ReplyPlayer {
    var context: Context? = null
    private var media: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var audio: AudioManager? = null
    private val attributes by lazy { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build() }

    override fun play(url: String, started: () -> Unit, stalled: () -> Unit, ended: () -> Unit, failed: () -> Unit): Boolean =
        open(started, stalled, ended, lost = ended, failed) { setDataSource(it, android.net.Uri.parse(url), mapOf("Accept-Language" to AppLocale.language(it))) }

    fun open(started: () -> Unit, stalled: () -> Unit, ended: () -> Unit, lost: () -> Unit, failed: () -> Unit, source: MediaPlayer.(Context) -> Unit): Boolean {
        val sourceContext = context ?: return false
        val manager = sourceContext.getSystemService(AudioManager::class.java) ?: return false
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change ->
                // A short ducking request (a notification) is ducked by the system; anything longer stops reading.
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) lost()
            }.build()
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        audio = manager; focus = request
        val player = MediaPlayer()
        media = player
        player.setAudioAttributes(attributes)
        var begun = false
        player.setOnPreparedListener { if (media === it) { it.start(); begun = true; started() } }
        player.setOnInfoListener { it, what, _ ->
            if (media === it && begun) when (what) {
                MediaPlayer.MEDIA_INFO_BUFFERING_START -> stalled()
                MediaPlayer.MEDIA_INFO_BUFFERING_END -> started()
            }
            false
        }
        player.setOnCompletionListener { if (media === it) ended() }
        player.setOnErrorListener { it, _, _ -> if (media === it) failed(); true }
        player.source(sourceContext)
        player.prepareAsync()
        return true
    }

    override fun stop() {
        media?.let { runCatching { it.stop() }; it.release() }; media = null
        focus?.let { audio?.abandonAudioFocusRequest(it) }; focus = null; audio = null
    }
}
