package ai.impo.ui

import ai.impo.client.ApiException
import ai.impo.client.TokenProvider
import ai.impo.nativebridge.ComposerVoice
import ai.impo.nativebridge.VoiceTape
import ai.impo.nativebridge.VoiceWav
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import com.nomoat.voiceinput.VoiceEndpointError
import com.nomoat.voiceinput.VoiceGesture
import com.nomoat.voiceinput.VoiceMode
import com.nomoat.voiceinput.VoicePhase
import com.nomoat.voiceinput.VoiceSession
import com.nomoat.voiceinput.VoiceStop
import com.nomoat.voiceinput.ui.VoiceInputController
import com.nomoat.voiceinput.ui.VoiceInputView
import com.nomoat.voiceinput.ui.VoiceNotice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal suspend fun TokenProvider.voiceTicket(): String = try {
    token().value
} catch (error: ApiException) {
    when {
        error.retryable -> throw error
        error.statusCode == 401 -> throw VoiceEndpointError(VoiceEndpointError.Kind.Unauthorized)
        else -> throw VoiceEndpointError(VoiceEndpointError.Kind.Refused)
    }
}

internal enum class HoldZone { Send, Cancel, Text }

internal enum class HoldStage {
    Idle, Holding, Finishing, Editing, TooShort, Empty;

    val covers: Boolean get() = this == Holding || this == Finishing || this == Editing
}

internal object HoldRules {
    const val LIMIT_MS = 60_000
    const val SHORTEST_MS = 1_000
    const val COUNTDOWN_MS = 10_000
    const val TOO_SHORT_SHOWN_MS = 1_000L
    const val WATCH_MS = 60L
    const val OFFLINE_WAIT_MS = 4_000L
    const val LEVELS = 28
    private const val ARC_DP = 170f

    fun zone(x: Float, y: Float, originY: Float, width: Float, height: Float): HoldZone = when {
        y >= minOf(height - ARC_DP, originY - VoiceGesture.CANCEL) -> HoldZone.Send
        x < width / 2 -> HoldZone.Cancel
        else -> HoldZone.Text
    }

    fun secondsLeft(elapsedMs: Int): Int? {
        val left = LIMIT_MS - elapsedMs
        return if (left <= COUNTDOWN_MS) maxOf(1, (left + 999) / 1000) else null
    }
}

internal data class HoldView(
    val stage: HoldStage = HoldStage.Idle,
    val zone: HoldZone = HoldZone.Send,
    val levels: List<Float> = emptyList(),
    val elapsedMs: Int = 0,
    val heard: String = "",
    val settled: Boolean = false,
    val words: String = "",
    val sendsVoice: Boolean = false,
    val inserts: Boolean = false,
    val frame: Rect? = null,
) {
    val showsWords: Boolean get() = zone == HoldZone.Text || !sendsVoice
    val secondsLeft: Int? get() = if (stage == HoldStage.Holding) HoldRules.secondsLeft(elapsedMs) else null
}

internal interface HoldDictation {
    val view: VoiceInputView
    fun begin(): Boolean
    fun finish(stoppedBy: VoiceStop? = null)
    fun drop()
    fun close()
}

internal class ControllerDictation(private val controller: VoiceInputController) : HoldDictation {
    var spent by mutableStateOf<String?>(null)
        private set

    override val view: VoiceInputView get() = controller.view.value
    override fun begin(): Boolean = controller.begin(VoiceMode.Hold) != null
    override fun finish(stoppedBy: VoiceStop?) = controller.finish(stoppedBy)
    override fun close() = controller.close()

    override fun drop() {
        val session = controller.session ?: return
        spent = session.id
        if (session.state.value.phase == VoicePhase.Done) VoiceSession.defaultScope.launch { session.markInserted() }
        else session.cancel()
        controller.close()
    }
}

internal class RecordedVoice(val audio: ByteArray, val durationMs: Int, val text: String?)

internal fun interface HoldClip {
    fun keep(voice: RecordedVoice, sends: Boolean)
}

internal class ComposerClips(val holds: Boolean, val capture: () -> HoldClip?)

internal class HoldTarget(
    val dictation: HoldDictation,
    val isCurrent: () -> Boolean,
    val sendText: (String) -> Boolean,
    val place: (String) -> Unit,
    val clip: HoldClip? = null,
    val inserts: Boolean = false,
    val frame: Rect? = null,
)

internal class VoiceHold(private val scope: CoroutineScope, private val notify: (String) -> Unit) {
    val tape = VoiceTape(HoldRules.LIMIT_MS)
    private val mutable = MutableStateFlow(HoldView())
    val view: StateFlow<HoldView> = mutable.asStateFlow()
    private val stage get() = mutable.value.stage
    private var target: HoldTarget? = null
    private var watching: Job? = null
    private var choice: CompletableDeferred<Unit>? = null
    private var cut = false
    private var transcribed = false
    private var offlineMs = 0L

    fun begin(next: HoldTarget): Boolean {
        if (stage.covers) return false
        close()
        tape.start()
        if (!next.dictation.begin()) {
            tape.clear()
            return false
        }
        target = next
        cut = false
        transcribed = false
        offlineMs = 0
        mutable.value = HoldView(HoldStage.Holding, sendsVoice = next.clip != null, inserts = next.inserts, frame = next.frame)
        watching = scope.launch {
            while (true) {
                observe()
                delay(HoldRules.WATCH_MS)
            }
        }
        return true
    }

    fun move(zone: HoldZone): Boolean {
        val shown = mutable.value
        if (shown.stage != HoldStage.Holding || shown.zone == zone) return false
        mutable.value = shown.copy(zone = zone)
        return true
    }

    fun release() {
        val target = target ?: return
        if (stage != HoldStage.Holding) return
        tape.stop()
        val zone = mutable.value.zone
        when {
            zone == HoldZone.Cancel -> discard()
            tape.durationMs < HoldRules.SHORTEST_MS -> {
                target.dictation.drop()
                feedback(HoldStage.TooShort, HoldRules.TOO_SHORT_SHOWN_MS)
            }
            zone == HoldZone.Text -> finish(target, HoldStage.Editing)
            target.clip != null -> sendVoice()
            else -> finish(target, HoldStage.Finishing)
        }
    }

    fun interrupted() {
        val target = target ?: return
        if (stage != HoldStage.Holding) return
        tape.stop()
        cut = true
        if (tape.durationMs < HoldRules.SHORTEST_MS) discard()
        else finish(target, if (target.clip != null) HoldStage.Editing else HoldStage.Finishing, VoiceStop.Interrupted)
    }

    fun type(words: String) = mutable.update { if (it.settled) it.copy(words = words) else it }

    fun sendWords() {
        val target = target ?: return
        val shown = mutable.value
        val words = shown.words.trim()
        if (shown.stage != HoldStage.Editing || !shown.settled || words.isEmpty() || !target.isCurrent()) return
        deliver(target, words, sends = true)
        close()
    }

    fun sendVoice() {
        val target = target ?: return
        val clip = target.clip ?: return
        clip.keep(recorded(), sends = target.isCurrent())
        target.dictation.drop()
        close()
    }

    fun discard() {
        target?.dictation?.drop()
        close()
    }

    fun back() {
        when (stage) {
            HoldStage.Holding -> interrupted()
            HoldStage.Finishing -> leave()
            HoldStage.Editing -> discard()
            HoldStage.Idle, HoldStage.TooShort, HoldStage.Empty -> Unit
        }
    }

    fun leave() {
        tape.stop()
        val target = target ?: return close()
        val shown = mutable.value
        when {
            shown.stage == HoldStage.Holding && (shown.zone == HoldZone.Cancel || tape.durationMs < HoldRules.SHORTEST_MS) -> target.dictation.drop()
            target.clip != null -> {
                target.clip.keep(recorded(), sends = false)
                target.dictation.drop()
            }
            else -> {
                choice?.cancel()
                choice = null
            }
        }
        close()
    }

    suspend fun delivered(text: String, stoppedBy: VoiceStop?) {
        if (stage == HoldStage.Holding) interrupted()
        val target = target ?: throw CancellationException("The hold ended")
        if (stage == HoldStage.Editing) {
            // A late result must not replace edits made while offline.
            if (!mutable.value.settled) {
                transcribed = true
                settle(text)
            }
            CompletableDeferred<Unit>().also { choice = it }.await()
            return
        }
        if (!target.isCurrent()) {
            notify(ComposerVoice.CHANGED)
            close()
            throw CancellationException("The conversation changed")
        }
        deliver(target, text, sends = !cut && stoppedBy == null)
        close()
    }

    private fun recorded() = RecordedVoice(VoiceWav.of(tape.pcm()), tape.durationMs.coerceIn(1, HoldRules.LIMIT_MS),
        mutable.value.words.trim().takeIf { transcribed && it.isNotEmpty() })

    private fun deliver(target: HoldTarget, text: String, sends: Boolean) {
        if (target.inserts || !sends || !target.sendText(text)) target.place(text)
        target.dictation.drop()
    }

    private fun finish(target: HoldTarget, next: HoldStage, stoppedBy: VoiceStop? = null) {
        mutable.update { it.copy(stage = next, zone = HoldZone.Send) }
        target.dictation.finish(stoppedBy)
    }

    private fun feedback(stage: HoldStage, durationMs: Long) {
        close()
        val shown = HoldView(stage)
        mutable.value = shown
        watching = scope.launch {
            delay(durationMs)
            mutable.update { if (it === shown) HoldView() else it }
        }
    }

    private fun settle(words: String) = mutable.update { it.copy(settled = true, words = words) }

    private fun observe() {
        val target = target ?: return
        val dictated = target.dictation.view
        val state = dictated.state
        if (state != null && !mutable.value.settled) mutable.update { it.copy(heard = state.committed + state.interim) }
        if (stage == HoldStage.Holding) {
            val elapsed = tape.durationMs
            mutable.update { it.copy(levels = (it.levels + tape.level).takeLast(HoldRules.LEVELS), elapsedMs = elapsed) }
            if (elapsed >= HoldRules.LIMIT_MS) return release()
            if (tape.interrupted || state == null || !state.phase.capturing && state.phase != VoicePhase.Failed) return interrupted()
        }
        offlineMs = if (dictated.notice == VoiceNotice.Pending) offlineMs + HoldRules.WATCH_MS else 0
        dictated.notice?.let { problem(target, it) }
    }

    private fun problem(target: HoldTarget, notice: VoiceNotice) {
        val shown = mutable.value
        val voice = target.clip != null
        val offline = notice == VoiceNotice.Pending
        when {
            shown.settled -> return
            shown.stage == HoldStage.Holding && (offline || voice && notice != VoiceNotice.Microphone) -> return
            offline && offlineMs < HoldRules.OFFLINE_WAIT_MS -> return
            shown.stage == HoldStage.Editing && (voice || notice == VoiceNotice.Empty || !offline && shown.heard.isNotBlank()) -> {
                // Only an explicit choice may consume an unfinished recording.
                settle(shown.heard.trim())
                return
            }
        }
        val strings = ComposerVoice.strings
        when (notice) {
            VoiceNotice.Empty -> if (!voice && target.isCurrent()) return feedback(HoldStage.Empty, VoiceInputController.EMPTY_NOTICE_MS)
            VoiceNotice.Microphone -> notify(strings.microphoneDenied)
            VoiceNotice.Unauthorized -> notify(strings.signInAgain)
            VoiceNotice.Rejected -> notify(strings.rejected)
            VoiceNotice.Limit -> notify(strings.stoppedAtLimit)
            VoiceNotice.Silence -> notify(strings.stoppedBySilence)
            VoiceNotice.Pending -> notify(strings.savedOffline)
        }
        close()
    }

    private fun close() {
        watching?.cancel()
        watching = null
        val ended = target
        target = null
        tape.clear()
        mutable.value = HoldView()
        choice?.complete(Unit)
        choice = null
        ended?.dictation?.close()
    }
}
