package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A Live session running on a gadget (contracts/client-protocol.md, Gadget Live). */
@Serializable data class GadgetLive(
    /** "app" or "gadget": who started it. */
    val by: String, val startedAt: String, val apps: Int = 0)

/** What a Live or Call ticket gives the screen that owns the socket. */
interface LiveTicket {
    /** The session already runs, so this socket joins it. */
    val running: Boolean
    /** [client] names this app process, so a new socket takes over from its own lost one. */
    fun socketUrl(client: String? = null): String?
}

/** Where to open the Live socket, within [expiresIn] seconds. */
@Serializable data class GadgetLiveTicket(val url: String, val ticket: String, val nodeId: String, val expiresIn: Int, val live: GadgetLive? = null) : LiveTicket {
    override val running: Boolean get() = live != null
    /** `{url}?ticket={ticket}`, with the ticket encoded for a query. OkHttp opens `ws` and `wss` URLs as given. */
    override fun socketUrl(client: String?): String? = liveSocketUrl(url, ticket, client)
}

/** `{url}?ticket={ticket}` for a Live or Call socket, or null for a URL that is not a socket. */
internal fun liveSocketUrl(url: String, ticket: String, client: String? = null): String? {
    val scheme = url.substringBefore("://", "")
    if (scheme !in setOf("ws", "wss", "http", "https")) return null
    val parsed = url.replaceFirst(scheme, if (scheme == "ws") "http" else if (scheme == "wss") "https" else scheme).toHttpUrlOrNull() ?: return null
    val withTicket = parsed.newBuilder().setQueryParameter("ticket", ticket)
        .apply { client?.let { setQueryParameter("client", it) } }.build().toString()
    return withTicket.replaceFirst(parsed.scheme, scheme)
}

/** One line of the Live transcript. */
@Serializable data class GadgetLiveEntry(val at: Double, /** "you", "live", "gadget" or "agent". */ val who: String, val text: String)

/** One action during the Live: a gadget command or the agent, updated in place. */
@Serializable data class GadgetLiveTool(val id: String, /** "gadget" or "agent". */ val lane: String, val name: String = "", val args: JsonObject? = null,
    /** "running", "done", "failed" or "cancelled". */ val state: String, val text: String? = null, val ms: Int? = null) {
    val task: String? get() = (args?.get("task") as? JsonPrimitive)?.contentOrNull
}

/**
 * The Live as the app shows it, folded from the gateway's socket messages. Pure, so it is
 * tested without a device: [apply] returns the next state and never touches audio.
 */
data class GadgetLiveState(
    val phase: Phase = Phase.CONNECTING,
    val name: String = "",
    val by: String? = null,
    val startedAt: Double? = null,
    val maxMs: Int = 15 * 60_000,
    val readings: Map<String, JsonElement> = emptyMap(),
    val transcript: List<GadgetLiveEntry> = emptyList(),
    val tools: List<GadgetLiveTool> = emptyList(),
    /** What the person is saying, so far this turn. */
    val heard: String = "",
    /** What the live voice is saying, so far this turn. */
    val said: String = "",
    val mic: Mic = Mic.FREE,
    val latencyMs: Int? = null,
    val endedReason: String? = null,
) {
    enum class Phase(val wire: String) { CONNECTING("connecting"), LISTENING("listening"), THINKING("thinking"), SPEAKING("speaking"), ENDED("ended") }
    enum class Mic { MINE, TAKEN, FREE }

    fun runningTools(lane: String): List<GadgetLiveTool> = tools.filter { it.lane == lane && it.state == "running" }

    private fun pushed(who: String, text: String, now: Double): List<GadgetLiveEntry> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return transcript
        return (transcript + GadgetLiveEntry(now, who, trimmed)).takeLast(TRANSCRIPT_KEEP)
    }

    /** Folds one message in. Unknown messages change nothing; nothing reopens an ended Live. */
    fun apply(message: JsonObject, now: Double = System.currentTimeMillis().toDouble()): GadgetLiveState {
        val text = message.string("text")
        return when (message.string("type")) {
            "snapshot" -> if (phase == Phase.ENDED) this else {
                val live = message["live"] as? JsonObject
                val wire = message.string("phase")
                copy(
                    phase = Phase.entries.firstOrNull { it.wire == wire && wire != "starting" } ?: Phase.CONNECTING,
                    name = message.string("name") ?: name,
                    by = live?.string("by"), startedAt = live?.number("started_at"),
                    maxMs = message.int("max_ms") ?: maxMs,
                    readings = (message["readings"] as? JsonObject)?.toMap() ?: emptyMap(),
                    transcript = (message["transcript"] as? JsonArray)?.mapNotNull { entry -> runCatching { ProtocolJson.decodeFromJsonElement(GadgetLiveEntry.serializer(), entry) }.getOrNull() } ?: emptyList(),
                    tools = (message["tools"] as? JsonArray)?.mapNotNull { tool -> runCatching { ProtocolJson.decodeFromJsonElement(GadgetLiveTool.serializer(), tool) }.getOrNull() } ?: emptyList(),
                    mic = if (message.bool("mic") == true) Mic.MINE else Mic.FREE,
                    heard = "", said = "",
                )
            }
            "phase" -> if (phase == Phase.ENDED) this else copy(phase = Phase.entries.firstOrNull { it.wire == message.string("phase") } ?: phase)
            "heard" -> copy(heard = heard + (text ?: ""), said = "")
            "said" -> copy(transcript = pushed("you", heard, now), heard = "", said = said + (text ?: ""))
            "turn" -> {
                var next = pushed("you", heard, now)
                if (said.isNotBlank()) next = (next + GadgetLiveEntry(now, "live", said.trim())).takeLast(TRANSCRIPT_KEEP)
                copy(transcript = next, heard = "", said = "", phase = if (phase == Phase.ENDED) phase else Phase.LISTENING)
            }
            "interrupted" -> copy(transcript = if (said.isBlank()) transcript else pushed("live", "${said.trim()} …", now), said = "",
                phase = if (phase == Phase.ENDED) phase else Phase.LISTENING)
            "typed" -> copy(transcript = pushed("you", text ?: "", now))
            "stream" -> {
                val key = message.string("name"); val value = message["value"]
                if (key == null || value == null) this else copy(readings = readings + (key to value))
            }
            "event" -> {
                val data = message["data"] as? JsonObject
                val details = data?.takeIf { it.isNotEmpty() }?.let(::describe)
                copy(transcript = pushed("gadget", listOfNotNull(message.string("name")?.takeIf { it.isNotEmpty() }, details).joinToString(" "), now))
            }
            "tool" -> {
                val id = message.string("id") ?: return this
                val lane = message.string("lane") ?: return this
                val state = message.string("state") ?: return this
                val index = tools.indexOfFirst { it.id == id }
                val tools = if (index >= 0) tools.mapIndexed { position, tool ->
                    if (position != index) tool else tool.copy(state = state, name = message.string("name") ?: tool.name,
                        args = (message["args"] as? JsonObject) ?: tool.args, text = text ?: tool.text, ms = message.int("ms") ?: tool.ms)
                } else (tools + GadgetLiveTool(id, lane, message.string("name") ?: "", message["args"] as? JsonObject, state, text, message.int("ms"))).takeLast(TOOLS_KEEP)
                copy(tools = tools, transcript = if (lane == "agent" && state == "done" && text != null) pushed("agent", text, now) else transcript)
            }
            "mic" -> copy(mic = if (message.bool("yours") == true) Mic.MINE else if (message.bool("free") == true) Mic.FREE else Mic.TAKEN)
            "latency" -> copy(latencyMs = message.int("ms") ?: latencyMs)
            "live" -> if (message.bool("on") == false) copy(phase = Phase.ENDED, endedReason = message.string("reason") ?: "ended") else this
            else -> this
        }
    }

    companion object {
        private const val TRANSCRIPT_KEEP = 100
        private const val TOOLS_KEEP = 40

        /** A reading or a value, as a short label. */
        fun describe(value: JsonElement): String = when (value) {
            is JsonNull -> "—"
            is JsonPrimitive -> when {
                value.isString -> value.content
                value.booleanOrNull != null -> if (value.boolean) "yes" else "no"
                else -> value.doubleOrNull?.let { number -> if (number == Math.rint(number) && Math.abs(number) < 1e15) number.toLong().toString() else number.toString() } ?: value.content
            }
            is JsonArray -> value.jsonArray.joinToString(", ", "[", "]", transform = ::describe)
            is JsonObject -> value.jsonObject.keys.sorted().joinToString(", ") { key -> "$key ${describe(value.jsonObject[key]!!)}" }
        }

        /** A lost socket is tried again for this long; the gateway keeps the session that long. */
        const val REJOIN_MS = 45_000L
        /** The pause before each try to rejoin. */
        fun rejoinPause(attempt: Int): Long = minOf(500L shl attempt.coerceIn(0, 4), 5_000L)
        /** False when the server's answer to a ticket request will stay the same. */
        fun rejoinable(cause: Throwable): Boolean = cause !is ApiException || cause.retryable || cause.statusCode in setOf(408, 425, 429) || cause.statusCode >= 500

        /** The message that ends a Live from the app's side: a lost socket, a refused ticket. */
        fun ended(reason: String): JsonObject = JsonObject(mapOf("type" to JsonPrimitive("live"), "on" to JsonPrimitive(false), "reason" to JsonPrimitive(reason)))
    }
}

private val JsonPrimitive.boolean: Boolean get() = booleanOrNull == true
private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
