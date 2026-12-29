package ai.impo.nativebridge

import ai.impo.appString
import ai.impo.AppLocale
import com.nomoat.voiceinput.OkHttpVoiceSocket
import ai.impo.R
import com.nomoat.voiceinput.joinText
import com.nomoat.voiceinput.ui.VoiceStrings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Shared with Rewind's user-started service so two capture paths do not compete. */
object VoiceMicrophone {
    private var owner: Any? = null
    private val mutable = MutableStateFlow(false)
    val inUse: StateFlow<Boolean> = mutable.asStateFlow()
    @Synchronized internal fun acquire(token: Any): Boolean {
        if (owner != null) return false
        owner = token; mutable.value = true; return true
    }
    @Synchronized internal fun release(token: Any) {
        if (owner === token) { owner = null; mutable.value = false }
    }
}

/** [account] keeps one socket signed in as that account, so a press starts listening at once. */
data class ComposerVoiceSetup(val url: String, val target: String, val account: String? = null, val token: suspend () -> String?)

class ComposerVoiceGate(private val blocked: () -> String?, private val beforeCapture: () -> Unit) {
    private var lease: Any? = null
    val holding: Boolean get() = lease != null

    fun open(): String? {
        blocked()?.let { return it }
        if (lease == null) {
            val token = Any()
            if (!VoiceMicrophone.acquire(token)) return MICROPHONE_BUSY
            lease = token
        }
        beforeCapture()
        return null
    }

    fun close() {
        lease?.let(VoiceMicrophone::release)
        lease = null
    }

    companion object {
        val MICROPHONE_BUSY get() = appString(R.string.voice_input_controller_another_voice_input_is_using)
    }
}

object ComposerVoice {
    val EMPTY get() = appString(R.string.voice_input_controller_didnt_catch_that)
    val CHANGED get() = appString(R.string.voice_input_controller_this_conversation_changed_your_dictation)

    val socket: com.nomoat.voiceinput.VoiceSocketFactory = MeteredVoiceSockets(OkHttpVoiceSocket.Factory(headers = { mapOf("Accept-Language" to AppLocale.language()) }))
    val strings: VoiceStrings get() = VoiceStrings(
        voiceInput = appString(R.string.settings_voice_input),
        buttonHint = appString(R.string.voice_panel_button_hint),
        stop = appString(R.string.voice_panel_stop),
        listening = appString(R.string.voice_panel_listening),
        connecting = appString(R.string.notification_native_waiting_to_connect),
        offline = appString(R.string.voice_panel_offline),
        paused = appString(R.string.voice_panel_paused),
        finishing = appString(R.string.voice_panel_finishing),
        tidying = appString(R.string.voice_panel_tidying),
        holdHint = appString(R.string.voice_input_controller_release_to_send_slide_up),
        releaseToCancel = appString(R.string.voice_panel_release_to_cancel),
        tapHint = appString(R.string.voice_input_controller_tap_done_when_you_finish),
        done = appString(R.string.common_done),
        cancel = appString(R.string.common_cancel),
        close = appString(R.string.common_close),
        latest = appString(R.string.voice_panel_latest),
        stillListening = appString(R.string.voice_panel_still_listening),
        minuteLeft = appString(R.string.voice_panel_minute_left),
        stoppedAtLimit = appString(R.string.voice_panel_stopped_at_limit),
        stoppedBySilence = appString(R.string.voice_panel_stopped_by_silence),
        savedOffline = appString(R.string.voice_panel_saved_offline),
        microphoneDenied = appString(R.string.voice_panel_microphone_denied),
        signInAgain = appString(R.string.voice_panel_sign_in_again),
        rejected = appString(R.string.voice_panel_rejected),
        emptyResult = appString(R.string.voice_input_controller_didnt_catch_that),
        restore = appString(R.string.voice_panel_restore),
        insert = appString(R.string.voice_panel_insert),
        discard = appString(R.string.voice_panel_discard),
        showOriginal = appString(R.string.voice_panel_show_original),
        showTidied = appString(R.string.voice_panel_show_tidied),
        unfinished = { appString(R.string.voice_panel_unfinished, it) },
    )

    private val extension = Regex("-[A-Za-z0-9](-.*)?$")
    private val language = Regex("^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*$")

    fun streamUrl(baseUrl: String, owner: String? = null): String? {
        val base = baseUrl.trim().trimEnd('/')
        val scheme = when {
            base.startsWith("https://", ignoreCase = true) -> "wss://"
            base.startsWith("http://", ignoreCase = true) -> "ws://"
            else -> return null
        }
        val rest = base.substringAfter("://")
        if (rest.isEmpty() || rest.startsWith("/")) return null
        return "$scheme$rest/api/v1/voice/stream" + (owner?.let { "?owner=${java.net.URLEncoder.encode(it, "UTF-8")}" } ?: "")
    }

    fun languages(tags: List<String>): List<String> = tags.asSequence()
        .map { it.trim().replace('_', '-').replace(extension, "") }
        .filter { language.matches(it) && !it.substringBefore('-').equals("und", ignoreCase = true) }
        .distinctBy { it.lowercase() }
        .take(4)
        .toList()

    const val MAIN_CHAT = "main"
    const val NEW_TASK = "new"

    fun conversation(taskId: String?): String = taskId ?: MAIN_CHAT

    fun target(dataKey: String, prefix: String, key: String): String = "$dataKey/$prefix/$key"

    fun draft(current: String, spoken: String): String = joinText(current.trimEnd(), spoken.trim())
}
