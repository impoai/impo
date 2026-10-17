package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** Immutable server-validated AGenUI snapshot; unknown catalogs show their summary. */
@Serializable
data class GeneratedUI(val schemaVersion: Int, val catalog: String, val surfaceId: String,
                       val title: String, val summary: String, val height: Int, val document: String) {
    val isSupported get() = schemaVersion == 1 && catalog == "impo.mobile.v1"
    /** A user tap enters the normal message/outbox path, never the native tool dispatcher. */
    fun actionMessage(event: String): String? = runCatching {
        if (event.toByteArray().size > 8192) return null
        val value = Json.parseToJsonElement(event).jsonObject
        val action = (value["action"] ?: value["userAction"] ?: value).jsonObject
        if (action["surfaceId"]?.jsonPrimitive?.content != surfaceId) return null
        val name = action["name"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() && it.length <= 120 } ?: return null
        "$title: $name" + (action["context"]?.let { "\nForm values (user data): $it" } ?: "")
    }.getOrNull()
    companion object {
        private val decoder = Json { ignoreUnknownKeys = true }
        fun from(value: JsonElement?): GeneratedUI? = runCatching {
            val obj = value?.jsonObject ?: return null
            if (obj["kind"]?.jsonPrimitive?.content != "generated_ui") return null
            decoder.decodeFromJsonElement<GeneratedUI>(obj).takeIf {
                it.surfaceId.isNotBlank() && it.title.isNotBlank() && it.height in 160..720 && it.document.toByteArray().size <= 192_000
            }
        }.getOrNull()
        fun fromPart(value: JsonElement): GeneratedUI? {
            val part = value as? JsonObject ?: return null
            if (part["type"]?.jsonPrimitive?.content != "dynamic-tool" || part["toolName"]?.jsonPrimitive?.content != "impo_publish_ui" || part["state"]?.jsonPrimitive?.content != "output-available") return null
            return from(part["output"])
        }
    }
}
