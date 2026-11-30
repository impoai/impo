package ai.impo.ui

import ai.impo.client.ApiException
import ai.impo.client.GadgetLiveState
import ai.impo.client.ProtocolJson
import android.content.Context
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * One Live as the phone takes part in it, a gadget's or the account's Call: it asks the API for a
 * ticket ([socket] returns its socket URL), holds the gateway socket, is the microphone and the
 * speaker, and folds every message into [state] (contracts/client-protocol.md, Gadget Live and Call).
 * Audio frames never reach the state.
 */
internal class GadgetLiveModel(context: Context, private val socket: suspend () -> String?,
    private val viewerNotice: String = "Microphone unavailable: you can type, and you will hear the gadget.",
    private val describe: (Exception?) -> String = ::describeLiveFailure) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(GadgetLiveState())
    val state: StateFlow<GadgetLiveState> = mutableState
    private val mutableError = MutableStateFlow<String?>(null)
    /** Why the Live could not start, in the person's terms. */
    val error: StateFlow<String?> = mutableError
    private val mutableMicError = MutableStateFlow<String?>(null)
    /** The phone is a viewer only: the person can type and will hear the gadget. */
    val micError: StateFlow<String?> = mutableMicError
    private val mutableMuted = MutableStateFlow(false)
    val muted: StateFlow<Boolean> = mutableMuted
    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var audio: GadgetLiveAudio? = null
    @Volatile private var stopped = false
    private var microphone: Boolean? = null
    private var opened = false
    private var starting: Job? = null
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).build()

    val micLevel: Float get() = audio?.micLevel ?: 0f
    val voiceLevel: Float get() = audio?.voiceLevel ?: 0f
    val isSpeaking: Boolean get() = audio?.isSpeaking ?: false

    /** Asks for the ticket and opens the socket. The microphone follows [microphone] once the permission is known. */
    fun start() {
        if (starting != null) return
        ReplySpeech.stop()
        starting = scope.launch {
            val url = try { socket() } catch (cancelled: CancellationException) { throw cancelled } catch (cause: Exception) {
                if (stopped) return@launch
                mutableError.value = describe(cause)
                mutableState.update { it.apply(GadgetLiveState.ended("unavailable")) }
                return@launch
            }
            if (stopped) return@launch
            if (url == null) { mutableError.value = describe(null); mutableState.update { it.apply(GadgetLiveState.ended("unavailable")) }; return@launch }
            open(url)
            opened = true
            if (microphone == true) startAudio()
        }
    }

    /** The RECORD_AUDIO decision: granted starts the microphone once the socket is open, denied leaves the phone a viewer. */
    fun microphone(granted: Boolean) {
        microphone = granted
        if (!granted) { mutableMicError.value = viewerNotice; return }
        if (opened) startAudio()
    }

    private fun startAudio() {
        if (audio != null || stopped || mutableState.value.phase == GadgetLiveState.Phase.ENDED) return
        val live = GadgetLiveAudio(app) { frame -> sendFrame(frame) }
        live.muted = mutableMuted.value
        try { live.start(); audio = live } catch (_: Exception) {
            live.stop()
            mutableMicError.value = viewerNotice
        }
    }

    private fun open(url: String) {
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = runCatching { ProtocolJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                receive(message)
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { lost(webSocket, if (code == 1000) "ended" else if (code == 1011) "live_lost" else "connection_lost") }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { lost(webSocket, "connection_lost") }
        }
        webSocket = http.newWebSocket(Request.Builder().url(url).build(), listener)
    }

    private fun lost(webSocket: WebSocket, reason: String) {
        if (this.webSocket !== webSocket || stopped) return
        scope.launch {
            if (mutableState.value.phase == GadgetLiveState.Phase.ENDED) return@launch
            mutableState.update { it.apply(GadgetLiveState.ended(reason)) }
            audio?.stop(); audio = null
        }
    }

    private fun receive(message: JsonObject) {
        when ((message["type"] as? JsonPrimitive)?.contentOrNull) {
            "audio" -> {
                val data = (message["data"] as? JsonPrimitive)?.contentOrNull ?: return
                val pcm = runCatching { Base64.decode(data, Base64.DEFAULT) }.getOrNull() ?: return
                audio?.play(pcm)
                return
            }
            "interrupted" -> audio?.interrupt()
        }
        scope.launch {
            val next = mutableState.updateAndGet { it.apply(message) }
            if (next.phase == GadgetLiveState.Phase.ENDED) { audio?.stop(); audio = null }
        }
    }

    private fun sendFrame(frame: ByteArray) {
        val live = webSocket ?: return
        if (stopped || mutableState.value.phase == GadgetLiveState.Phase.ENDED) return
        live.send("""{"type":"audio","data":"${Base64.encodeToString(frame, Base64.NO_WRAP)}"}""")
    }

    /** Typed to the gadget; at most 2,000 characters. */
    fun send(text: String) {
        val trimmed = text.trim().take(2000)
        if (trimmed.isEmpty() || mutableState.value.phase == GadgetLiveState.Phase.ENDED) return
        webSocket?.send(JsonObject(mapOf("type" to JsonPrimitive("text"), "text" to JsonPrimitive(trimmed))).toString())
    }

    /** Ends the Live for everyone. */
    fun end() { webSocket?.send("""{"type":"exit"}""") }

    fun setMuted(value: Boolean) { mutableMuted.value = value; audio?.muted = value }

    /** Leaves this phone's part: the Live itself ends by itself once no app is attached. */
    fun stop() {
        stopped = true
        webSocket?.close(1000, "left"); webSocket = null
        audio?.stop(); audio = null
        scope.cancel()
    }
}

private fun describeLiveFailure(cause: Exception?): String = when ((cause as? ApiException)?.code) {
    "gadget_offline", "gadget_not_connected" -> "This gadget is offline. Live needs it online."
    "live_unavailable", "live_not_configured" -> "Live is not available right now."
    else -> "Couldn't start Live. Check your connection and try again."
}

/** Why a Call could not start, in the person's terms. */
internal fun describeCallFailure(cause: Exception?): String = when ((cause as? ApiException)?.code) {
    "call_in_progress" -> "Another Call is already running. End it before starting this Call."
    "live_unavailable", "calls_unavailable" -> "Calls are not available right now."
    else -> "Couldn't start the call. Check your connection and try again."
}
