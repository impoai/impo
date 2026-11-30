package ai.impo.nativebridge

import ai.impo.client.MainChatMentions
import com.nomoat.voiceinput.VoiceMode
import com.nomoat.voiceinput.joinText
import com.nomoat.voiceinput.ui.VoiceStrings
import com.nomoat.voiceinput.ui.VoiceTextInfo
import com.nomoat.voiceinput.ui.englishVoiceStrings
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
        const val MICROPHONE_BUSY = "Another voice input is using the microphone."
    }
}

object ComposerVoice {
    const val EMPTY = "Didn’t catch that."
    const val CHANGED = "This conversation changed. Your dictation is saved on this device."

    val strings: VoiceStrings = englishVoiceStrings.copy(
        holdHint = "Release to send · Slide up to cancel",
        tapHint = "Tap Done when you finish",
        emptyResult = EMPTY,
    )
    val fieldStrings: VoiceStrings = strings.copy(holdHint = englishVoiceStrings.holdHint)

    fun panelStrings(fromField: Boolean): VoiceStrings = if (fromField) fieldStrings else strings

    private val extension = Regex("-[A-Za-z0-9](-.*)?$")
    private val language = Regex("^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*$")

    fun streamUrl(baseUrl: String): String? {
        val base = baseUrl.trim().trimEnd('/')
        val scheme = when {
            base.startsWith("https://", ignoreCase = true) -> "wss://"
            base.startsWith("http://", ignoreCase = true) -> "ws://"
            else -> return null
        }
        val rest = base.substringAfter("://")
        if (rest.isEmpty() || rest.startsWith("/")) return null
        return "$scheme$rest/api/v1/voice/stream"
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

    fun sends(info: VoiceTextInfo, fieldSession: String?): Boolean =
        info.session != fieldSession && info.mode == VoiceMode.Hold && info.stoppedBy == null

    fun addressed(text: String, agent: String?): String =
        if (agent != null && !MainChatMentions.mentionsAgent(text)) "@$agent $text" else text

    fun draft(current: String, spoken: String): String = joinText(current.trimEnd(), spoken.trim())
}
