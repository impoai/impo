package ai.impo.minigames

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull
import java.util.Locale

internal data class GameSpeechRequest(val text: String, val language: Locale, val gender: String, val rate: Float, val pitch: Float) {
    companion object {
        private val tag = Regex("[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8}){0,3}")
        private val hint = Regex("(?:^|[^a-z])(male|female)(?:[^a-z]|$)", RegexOption.IGNORE_CASE)

        fun parse(params: JsonObject): GameSpeechRequest? {
            fun string(field: String) = (params[field] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun number(field: String) = (params[field] as? JsonPrimitive)?.takeUnless { it.isString }?.floatOrNull?.takeIf { it in 0.5f..2f }
            val text = string("text")?.takeIf { it.isNotBlank() && it.length <= 512 } ?: return null
            val lang = string("lang")?.takeIf { tag.matches(it) } ?: return null
            val gender = string("gender")?.takeIf { it == "any" || it == "male" || it == "female" } ?: return null
            return GameSpeechRequest(text, Locale.forLanguageTag(lang), gender, number("rate") ?: return null, number("pitch") ?: return null)
        }
    }

    fun rank(locale: Locale, name: String, local: Boolean, preferred: Boolean): Int {
        if (!local || language.language.isBlank() || language.language != locale.language) return -1
        val match = hint.find(name)?.groupValues?.get(1)?.equals(gender, ignoreCase = true) == true
        return (if (locale == language) 8 else 0) + (if (match) 4 else 0) + (if (preferred) 1 else 0)
    }
}

internal class GameSpeech(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var initialized = false
    private var active: String? = null
    private var serial = 0L
    private var completion: ((String?) -> Unit)? = null

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}
        override fun onDone(utteranceId: String?) = complete(utteranceId, null)
        @Deprecated("Required by UtteranceProgressListener")
        override fun onError(utteranceId: String?) = complete(utteranceId, "unavailable")
        override fun onError(utteranceId: String?, errorCode: Int) = complete(utteranceId, "unavailable")
        override fun onStop(utteranceId: String?, interrupted: Boolean) = complete(utteranceId, "cancelled")
        private fun complete(id: String?, error: String?) {
            if (id != null) main.post { finish(id, error) }
        }
    }

    fun speak(request: GameSpeechRequest, reply: (String?) -> Unit) {
        if (active != null) return reply("busy")
        val id = (++serial).toString()
        active = id
        completion = reply
        if (initialized) return play(id, request)
        try {
            engine = TextToSpeech(context) { status ->
                main.post {
                    if (active != id) return@post
                    initialized = status == TextToSpeech.SUCCESS &&
                        runCatching { engine?.setOnUtteranceProgressListener(listener) }.getOrNull() == TextToSpeech.SUCCESS
                    if (initialized) play(id, request) else {
                        release()
                        finish(id, "unavailable")
                    }
                }
            }
        } catch (_: RuntimeException) {
            finish(id, "unavailable")
        }
    }

    private fun Voice.local() = !isNetworkConnectionRequired && features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true

    private fun play(id: String, request: GameSpeechRequest, retry: Boolean = true) {
        val tts = engine ?: return finish(id, "unavailable")
        val started = runCatching {
            val preferred = tts.defaultVoice?.name
            val voice = tts.voices.orEmpty().mapNotNull { candidate ->
                val rank = request.rank(candidate.locale, candidate.name, candidate.local(), candidate.name == preferred)
                if (rank < 0) null else candidate to rank
            }.maxWithOrNull(compareBy({ it.second }, { it.first.quality }, { it.first.name }))?.first
            voice != null && tts.setVoice(voice) == TextToSpeech.SUCCESS &&
                tts.voice?.let { it.name == voice.name && it.local() } == true &&
                tts.setSpeechRate(request.rate) == TextToSpeech.SUCCESS &&
                tts.setPitch(request.pitch) == TextToSpeech.SUCCESS &&
                tts.speak(request.text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.SUCCESS
        }.getOrDefault(false)
        if (started) return
        if (!retry) return finish(id, "unavailable")
        main.postDelayed({ if (active == id) play(id, request, retry = false) }, 500)
    }

    private fun finish(id: String, error: String?) {
        if (active != id) return
        val callback = completion
        active = null
        completion = null
        callback?.invoke(error)
    }

    fun stop() {
        val id = active ?: return
        if (initialized) runCatching { engine?.stop() } else release()
        finish(id, "cancelled")
    }

    private fun release() {
        initialized = false
        runCatching { engine?.shutdown() }
        engine = null
    }

    fun close() {
        stop()
        release()
    }
}
