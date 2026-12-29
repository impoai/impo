package ai.impo.ui

import ai.impo.client.ConversationAccess
import ai.impo.client.ConversationMessage
import ai.impo.client.ConversationRow
import ai.impo.client.MissingOutgoingAttachment
import ai.impo.client.OutgoingMessage
import ai.impo.client.VoiceClip
import ai.impo.client.VoiceDelivery
import ai.impo.client.VoiceNote
import ai.impo.client.VoiceRecording
import ai.impo.client.otherAuthor
import ai.impo.nativebridge.VoiceMicrophone
import android.content.Context
import android.media.MediaDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class VoiceNoteItem(val key: String, val durationMs: Int, val note: VoiceNote?, val clip: VoiceClip?, val fromOthers: Boolean,
    val recording: VoiceRecording? = null, val unsaved: Boolean = false) {
    companion object {
        fun of(key: String, message: ConversationMessage, outgoing: OutgoingMessage?, access: ConversationAccess?): VoiceNoteItem? {
            if (message.role != "user") return null
            val note = message.voiceNote
            val clip = outgoing?.voice
            val recording = outgoing?.recording
            return VoiceNoteItem(key, note?.durationMs ?: clip?.durationMs ?: recording?.durationMs ?: return null, note, clip,
                message.otherAuthor(access) != null, recording, unsaved = outgoing?.delivery?.failureCode == VoiceDelivery.UNSAVED)
        }

        fun of(row: ConversationRow, access: ConversationAccess?) = of(row.key, row.message, row.outgoing, access)
    }
}

internal interface VoiceNoteSound {
    fun play(audio: ByteArray, started: () -> Unit, ended: () -> Unit, lost: () -> Unit, failed: () -> Unit): Boolean
    fun stop()
}

internal interface HeardVoices {
    fun load(): List<String>
    fun save(ids: List<String>)
}

internal data class VoiceNoteState(val loading: String? = null, val playing: String? = null, val failed: String? = null,
    val heard: Set<String> = emptySet(), val texts: Set<String> = emptySet()) {
    fun heard(item: VoiceNoteItem) = !item.fromOthers || item.note == null || item.note.fileId in heard
}

internal class VoiceNotePlayer(
    private val scope: CoroutineScope, private val sound: VoiceNoteSound, private val store: HeardVoices,
    private val microphone: StateFlow<Boolean> = VoiceMicrophone.inUse,
    val recorded: suspend (VoiceRecording) -> ByteArray = { throw MissingOutgoingAttachment() },
    private val place: () -> String? = { null }, private val quiet: () -> Unit = { ReplySpeech.stop() },
) {
    private val mutable = MutableStateFlow(VoiceNoteState(heard = store.load().toSet()))
    val state: StateFlow<VoiceNoteState> = mutable.asStateFlow()
    var items: List<VoiceNoteItem> = emptyList()
    private var job: Job? = null
    private var turn = 0

    init { scope.launch { microphone.collect { inUse -> if (inUse) stop() } } }

    fun toggle(item: VoiceNoteItem, load: suspend (VoiceNoteItem) -> ByteArray) {
        val shown = mutable.value
        if (shown.playing == item.key || shown.loading == item.key) stop() else start(item, continues = !shown.heard(item), place(), load)
    }

    fun toggleText(key: String) = mutable.update { it.copy(texts = if (key in it.texts) it.texts - key else it.texts + key) }

    fun stop() {
        turn++
        job?.cancel()
        job = null
        sound.stop()
        mutable.update { it.copy(loading = null, playing = null) }
    }

    private fun start(item: VoiceNoteItem, continues: Boolean, from: String?, load: suspend (VoiceNoteItem) -> ByteArray) {
        if (microphone.value) return
        stop()
        quiet()
        val current = turn
        fun isCurrent(): Boolean {
            if (current == turn && place() != from) stop()
            return current == turn
        }
        fun ifCurrent(act: () -> Unit): () -> Unit = { if (isCurrent()) act() }
        val failed = ifCurrent {
            stop()
            mutable.update { it.copy(failed = item.key) }
        }
        mutable.update { it.copy(loading = item.key, failed = null) }
        job = scope.launch {
            try {
                val audio = load(item)
                if (!isCurrent()) return@launch
                val playing = sound.play(audio, started = ifCurrent { begun(item) }, ended = ifCurrent {
                    stop()
                    if (continues) following(item.key)?.let { start(it, continues = true, from, load) }
                }, lost = ifCurrent { stop() }, failed = failed)
                if (!playing) failed()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed()
            }
        }
    }

    private fun following(key: String): VoiceNoteItem? = items.dropWhile { it.key != key }.drop(1).firstOrNull { !mutable.value.heard(it) }

    private fun begun(item: VoiceNoteItem) {
        val fileId = item.note?.fileId?.takeUnless { mutable.value.heard(item) }
        mutable.update { it.copy(loading = null, playing = item.key, heard = if (fileId == null) it.heard else it.heard + fileId) }
        if (fileId != null) store.save((store.load() + fileId).takeLast(HEARD_LIMIT))
    }

    companion object {
        const val HEARD_LIMIT = 3_000
    }
}

internal class MediaVoiceNoteSound(context: Context) : VoiceNoteSound {
    private val player = MediaReplyPlayer().also { it.context = context.applicationContext }

    override fun play(audio: ByteArray, started: () -> Unit, ended: () -> Unit, lost: () -> Unit, failed: () -> Unit): Boolean =
        player.open(started, stalled = {}, ended, lost, failed) { setDataSource(ClipSource(audio)) }

    override fun stop() = player.stop()
}

private class ClipSource(private val audio: ByteArray) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= audio.size) return -1
        val start = position.toInt()
        val count = minOf(size, audio.size - start)
        audio.copyInto(buffer, offset, start, start + count)
        return count
    }

    override fun getSize(): Long = audio.size.toLong()
    override fun close() = Unit
}

internal class PreferenceHeardVoices(context: Context) : HeardVoices {
    private val preferences = context.getSharedPreferences("impo.voice", Context.MODE_PRIVATE)
    override fun load(): List<String> = preferences.getString("heard", null)?.split('\n').orEmpty().filter { it.isNotEmpty() }
    override fun save(ids: List<String>) = preferences.edit().putString("heard", ids.joinToString("\n")).apply()
}
