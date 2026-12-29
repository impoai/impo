package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import ai.impo.text
import ai.impo.AppLocale
import ai.impo.client.ApiException
import ai.impo.client.GadgetLiveState
import ai.impo.client.LiveTicket
import ai.impo.client.ProtocolJson
import ai.impo.nativebridge.LiveCallService
import android.content.Context
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
internal class GadgetLiveModel(context: Context, private val socket: suspend () -> LiveTicket, private val serviceName: String,
    private val viewerNotice: String = appString(R.string.gadget_live_model_microphone_unavailable_you_can_type),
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
    private val mutableMicStopped = MutableStateFlow(false)
    val micStopped: StateFlow<Boolean> = mutableMicStopped
    private val mutableMuted = MutableStateFlow(false)
    val muted: StateFlow<Boolean> = mutableMuted
    private val mutableReconnecting = MutableStateFlow(false)
    val reconnecting: StateFlow<Boolean> = mutableReconnecting
    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var audio: GadgetLiveAudio? = null
    @Volatile private var stopped = false
    private var microphone: Boolean? = null
    private var opened = false
    private var starting: Job? = null
    private var rejoining: Job? = null
    private var rejoinLimit: Job? = null
    private var rejoinAttempt = 0
    private var joined = false
    private var audioRestarts = 0
    private var heard = false
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(10, TimeUnit.SECONDS).build()

    val micLevel: Float get() = audio?.micLevel ?: 0f
    val voiceLevel: Float get() = audio?.voiceLevel ?: 0f
    val isSpeaking: Boolean get() = audio?.isSpeaking ?: false

    /** Asks for the ticket and opens the socket. The microphone follows [microphone] once the permission is known. */
    fun start() {
        if (starting != null) return
        ReplySpeech.stop()
        starting = scope.launch {
            val url = try { socket().socketUrl(processClient) } catch (cancelled: CancellationException) { throw cancelled } catch (cause: Exception) {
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
        lateinit var live: GadgetLiveAudio
        live = GadgetLiveAudio(app, onLost = { scope.launch { microphoneLost(live) } },
            onSilenced = { silenced -> scope.launch { if (audio === live) mutableMicStopped.value = silenced } }) { frame -> sendFrame(frame) }
        live.muted = mutableMuted.value
        audio = live
        mutableMicStopped.value = false
        try {
            live.start(); heard = true
            LiveCallService.start(app, this, state.value.name.ifEmpty { serviceName }) { scope.launch { end() } }
        } catch (_: Exception) {
            live.stop(); audio = null
            LiveCallService.stop(app, this)
            if (heard) mutableMicStopped.value = true else mutableMicError.value = viewerNotice
        }
    }

    private suspend fun microphoneLost(lost: GadgetLiveAudio) {
        if (audio !== lost) return
        lost.stop(); audio = null
        if (++audioRestarts > AUDIO_RESTARTS) {
            LiveCallService.stop(app, this)
            mutableMicStopped.value = true
            return
        }
        delay(500)
        startAudio()
    }

    fun restartMicrophone() {
        if (stopped || microphone != true) return
        audio?.stop(); audio = null
        audioRestarts = 0
        startAudio()
    }

    private fun stopAudio() {
        audio?.stop(); audio = null
        LiveCallService.stop(app, this)
    }

    private fun open(url: String) {
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = runCatching { ProtocolJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                receive(webSocket, message)
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                lost(webSocket, if (code == 1000) "ended" else if (code == 1011) "live_lost" else "connection_lost", replaced = code == REPLACED)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { lost(webSocket, "connection_lost") }
        }
        webSocket = ai.impo.client.NetworkTraffic.shared.webSocket(http, Request.Builder().url(url).header("Accept-Language", AppLocale.language(app)).build(), listener)
    }

    private fun lost(webSocket: WebSocket, reason: String, replaced: Boolean = false) {
        scope.launch {
            if (!live(webSocket)) return@launch
            this@GadgetLiveModel.webSocket = null
            if (joined && !replaced) rejoin(reason) else finish(reason)
        }
    }

    private fun live(webSocket: WebSocket): Boolean =
        this.webSocket === webSocket && !stopped && mutableState.value.phase != GadgetLiveState.Phase.ENDED

    private fun rejoin(reason: String) {
        mutableReconnecting.value = true
        if (rejoinLimit == null) rejoinLimit = scope.launch { delay(GadgetLiveState.REJOIN_MS); finish(reason) }
        rejoining?.cancel()
        rejoining = scope.launch {
            while (true) {
                delay(GadgetLiveState.rejoinPause(rejoinAttempt++))
                val next = try { socket() } catch (cancelled: CancellationException) { throw cancelled } catch (cause: Exception) {
                    if (GadgetLiveState.rejoinable(cause)) continue
                    finish(reason); return@launch
                }
                val url = next.socketUrl(processClient)
                if (!next.running || url == null) finish(reason) else open(url)
                return@launch
            }
        }
    }

    private fun rejoined() {
        joined = true
        rejoinLimit?.cancel(); rejoinLimit = null
        rejoinAttempt = 0
        mutableReconnecting.value = false
    }

    private fun finish(reason: String) {
        if (stopped || mutableState.value.phase == GadgetLiveState.Phase.ENDED) return
        mutableState.update { it.apply(GadgetLiveState.ended(reason)) }
        over()
    }

    private fun over() {
        mutableReconnecting.value = false
        stopAudio()
        starting?.cancel(); rejoinLimit?.cancel(); rejoinLimit = null
        val left = webSocket; webSocket = null
        left?.close(1000, "ended")
        rejoining?.cancel()
    }

    private fun receive(webSocket: WebSocket, message: JsonObject) {
        if (!live(webSocket)) return
        val type = (message["type"] as? JsonPrimitive)?.contentOrNull
        when (type) {
            "audio" -> {
                val data = (message["data"] as? JsonPrimitive)?.contentOrNull ?: return
                val pcm = runCatching { Base64.decode(data, Base64.DEFAULT) }.getOrNull() ?: return
                audio?.play(pcm)
                return
            }
            "interrupted" -> audio?.interrupt()
        }
        scope.launch {
            if (!live(webSocket)) return@launch
            if (type == "snapshot") rejoined()
            val next = mutableState.updateAndGet { it.apply(message) }
            if (next.phase == GadgetLiveState.Phase.ENDED) over()
        }
    }

    private fun sendFrame(frame: ByteArray) {
        val live = webSocket ?: return
        if (stopped || mutableState.value.phase == GadgetLiveState.Phase.ENDED) return
        live.send("""{"type":"audio","data":"${Base64.encodeToString(frame, Base64.NO_WRAP)}"}""")
    }

    fun send(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > TEXT_LIMIT || mutableState.value.phase == GadgetLiveState.Phase.ENDED) return false
        return webSocket?.send(JsonObject(mapOf("type" to JsonPrimitive("text"), "text" to JsonPrimitive(trimmed))).toString()) == true
    }

    /** Ends the Live for everyone. */
    fun end() {
        if (stopped || mutableState.value.phase == GadgetLiveState.Phase.ENDED) return
        stopAudio()
        webSocket?.send("""{"type":"exit"}""")
        finish("app")
    }

    fun setMuted(value: Boolean) { mutableMuted.value = value; audio?.muted = value }

    /** Leaves this phone's part: the Live itself ends by itself once no app is attached. */
    fun stop() {
        stopped = true
        webSocket?.close(1000, "left"); webSocket = null
        stopAudio()
        scope.cancel()
    }

    companion object {
        const val TEXT_LIMIT = 2_000
        private const val AUDIO_RESTARTS = 3
        private const val REPLACED = 4000
        private val processClient = java.util.UUID.randomUUID().toString()
    }
}

private fun describeLiveFailure(cause: Exception?): String = when ((cause as? ApiException)?.code) {
    "gadget_offline", "gadget_not_connected" -> appString(R.string.gadget_live_model_this_gadget_is_offline_live)
    "live_unavailable", "live_not_configured" -> appString(R.string.gadget_live_model_live_is_not_available_right)
    else -> appString(R.string.gadget_live_model_couldnt_start_live_check_your)
}

/** Why a Call could not start, in the person's terms. */
internal fun describeCallFailure(cause: Exception?): String = when ((cause as? ApiException)?.code) {
    "call_in_progress" -> appString(R.string.gadget_live_model_another_call_is_already_running)
    "live_unavailable", "calls_unavailable" -> appString(R.string.gadget_live_model_calls_are_not_available_right)
    else -> appString(R.string.gadget_live_model_couldnt_start_the_call_check)
}
