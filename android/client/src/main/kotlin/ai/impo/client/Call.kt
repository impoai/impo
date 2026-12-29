package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Duration
import java.time.Instant

/** A Call running for the account now (contracts/client-protocol.md, Call). */
@Serializable data class CallState(val startedAt: String, val apps: Int = 0)

/** Where to open the Call socket, within [expiresIn] seconds. The socket speaks the Gadget Live protocol without a gadget. */
@Serializable data class CallTicket(val url: String, val ticket: String, val expiresIn: Int, val call: CallState? = null) : LiveTicket {
    override val running: Boolean get() = call != null
    override fun socketUrl(client: String?): String? = liveSocketUrl(url, ticket, client)
}

/** The `data-impo-call` part of a conversation message: a Call that ended, with what was said. */
data class CallRecord(val startedAt: Instant, val endedAt: Instant, val transcript: List<Line>) {
    /** One line; [fromPerson] is false for the agent. */
    data class Line(val fromPerson: Boolean, val text: String)
    /** Whole minutes, at least one. */
    val minutes: Long get() = maxOf(1L, Math.round(Duration.between(startedAt, endedAt).toMillis() / 60_000.0))

    companion object {
        const val PartType = "data-impo-call"
        fun fromPart(value: JsonElement): CallRecord? {
            val part = value as? JsonObject ?: return null
            if ((part["type"] as? JsonPrimitive)?.contentOrNull != PartType) return null
            val data = part["data"] as? JsonObject ?: return null
            fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun instant(key: String) = data.text(key)?.let { runCatching { Instant.parse(it) }.getOrNull() }
            return CallRecord(instant("startedAt") ?: return null, instant("endedAt") ?: return null,
                (data["transcript"] as? JsonArray).orEmpty().mapNotNull { line ->
                    val item = line as? JsonObject ?: return@mapNotNull null
                    val text = item.text("text") ?: return@mapNotNull null
                    when (item.text("who")) { "person" -> Line(true, text); "agent" -> Line(false, text); else -> null }
                })
        }


    }
}

/** Only pages with an existing conversation offer Call; Family Calls remain unavailable. */
data class ConversationCallTarget(val taskId: String?, val name: String) {
    companion object {
        fun page(mainChat: Boolean = false, taskId: String? = null, name: String, family: Boolean = false): ConversationCallTarget? =
            if (family || (!mainChat && taskId.isNullOrBlank())) null else ConversationCallTarget(if (mainChat) null else taskId, name)
    }
}
