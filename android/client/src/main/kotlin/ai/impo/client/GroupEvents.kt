package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

const val SYSTEM_MESSAGES_HEADER = "Impo-System-Messages"

data class GroupEvent(val kind: Kind, val userId: String? = null, val name: String? = null) {
    enum class Kind(val value: String) { Joined("joined"), Renamed("renamed"), OwnerChanged("ownerChanged"), Boosted("boosted") }

    companion object {
        const val PART_TYPE = "data-impo-group-event"

        fun of(data: JsonElement?): GroupEvent? {
            val fields = data as? JsonObject ?: return null
            fun text(key: String) = (fields[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotEmpty() }
            val kind = Kind.entries.firstOrNull { it.value == text("kind") } ?: return null
            val userId = text("userId")
            val name = text("name")
            return when (kind) {
                Kind.Joined, Kind.OwnerChanged, Kind.Boosted -> userId?.let { GroupEvent(kind, it) }
                Kind.Renamed -> name?.let { GroupEvent(kind, userId, it) }
            }
        }

        fun from(parts: List<JsonElement>): GroupEvent? = parts.firstNotNullOfOrNull { part ->
            val value = part as? JsonObject ?: return@firstNotNullOfOrNull null
            if ((value["type"] as? JsonPrimitive)?.contentOrNull != PART_TYPE) null else of(value["data"])
        }
    }
}

val ConversationMessage.groupEvent: GroupEvent? get() = if (role == "system") GroupEvent.from(parts) else null

val ConversationMessage.unknownSystemRow: Boolean get() = role == "system" && groupEvent == null

enum class ContentReportReason(val value: String) { Harassment("harassment"), Illegal("illegal"), Spam("spam"), Other("other") }

@Serializable data class ContentReport(val id: String, val createdAt: String)
@Serializable data class ContentReportReceipt(val report: ContentReport)

const val REPORT_NOTE_LIMIT = 1000

fun contentReportBody(reason: ContentReportReason, note: String, messageId: String?): JsonObject = buildJsonObject {
    put("reason", reason.value)
    note.trim().take(REPORT_NOTE_LIMIT).takeIf { it.isNotEmpty() }?.let { put("note", it) }
    messageId?.let { put("messageId", it) }
}

fun reportableMessage(message: ConversationMessage): Boolean {
    if (message.sequence <= 0 || runCatching { java.util.UUID.fromString(message.id) }.isFailure) return false
    val gadget = message.gadget
    return when (message.role) {
        "assistant" -> gadget == null && message.author?.isGadget != true && message.status in TERMINAL_MESSAGE_STATUSES
        "user" -> message.call == null && message.author?.self == false && (gadget == null || gadget == GadgetOrigin.Voice)
        else -> false
    }
}
