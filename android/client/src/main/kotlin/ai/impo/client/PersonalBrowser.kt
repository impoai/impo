package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.util.UUID

/** `request_login`: the agent asks for a login to this Vault host (contracts/personal-browser.md, Sign-in requests). */
data class BrowserSignIn(val website: String)

/** A browser card from an `impo_browser` tool result. Opening it resolves the live browser through the API, never an embedded URL. */
data class BrowserCard(val browserId: String, val title: String, val signIn: BrowserSignIn? = null) {
    companion object {
        fun from(value: JsonElement?): BrowserCard? {
            val obj = value as? JsonObject ?: return null
            if ((obj["kind"] as? JsonPrimitive)?.contentOrNull != "browser") return null
            val id = (obj["browserId"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val title = (obj["title"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            if (runCatching { UUID.fromString(id) }.isFailure) return null
            val website = ((obj["signIn"] as? JsonObject)?.get("website") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }
            return BrowserCard(id, title, website?.let(::BrowserSignIn))
        }
        fun fromPart(value: JsonElement): BrowserCard? {
            val part = value as? JsonObject ?: return null
            if ((part["type"] as? JsonPrimitive)?.contentOrNull != "dynamic-tool" || (part["toolName"] as? JsonPrimitive)?.contentOrNull != "impo_browser" ||
                (part["state"] as? JsonPrimitive)?.contentOrNull != "output-available") return null
            return from(part["output"])
        }
        /** One card per browser ID, at its first position, with its latest title and sign-in request. */
        fun unique(cards: List<BrowserCard>): List<BrowserCard> {
            val result = LinkedHashMap<String, BrowserCard>()
            // A later observe in the same reply keeps the sign-in request it follows.
            cards.forEach { result[it.browserId] = if (it.signIn == null) it.copy(signIn = result[it.browserId]?.signIn) else it }
            return result.values.toList()
        }
    }
}
@Serializable data class PersonalBrowserStatus(
    val enabled: Boolean, val status: String, val generation: String? = null, val controllerId: String? = null,
    val controlMode: String? = null, val title: String? = null, val submissionId: String? = null,
    val conversationId: String? = null, val expiresAt: String? = null, val error: String? = null,
) { val humanControl get() = status == "ready" && controlMode == "human" }
@Serializable data class BrowserPage(val id: String, val title: String, val url: String)
/** [url] is a sensitive interactive bearer capability; never log, persist or share it. */
@Serializable data class BrowserViewer(
    val url: String, val generation: String, val pageId: String? = null, val pages: List<BrowserPage>? = null, val refreshAfterSeconds: Int? = null,
) { override fun toString() = "BrowserViewer(url=<redacted>, generation=$generation, pageId=$pageId)" }
@Serializable data class BrowserPreview(val available: Boolean, val image: String? = null, val url: String? = null, val title: String? = null)
@Serializable internal data class BrowserInputReceipt(val ok: Boolean)

/** Committed native input. Pointer input stays inside the Live View. */
sealed class BrowserCommand {
    abstract fun json(): JsonObject
    data class Navigate(val url: String) : BrowserCommand() {
        override fun json() = buildJsonObject { put("type", "navigate"); put("url", url) }
    }
    data class Text(val text: String) : BrowserCommand() {
        init { require(text.length in 1..4096 && '\u0000' !in text) }
        override fun json() = buildJsonObject { put("type", "text"); put("text", text) }
        override fun toString() = "Text(<redacted>)"
    }
    data class Key(val key: String) : BrowserCommand() {
        init { require(key in KEYS) }
        override fun json() = buildJsonObject { put("type", "key"); put("key", key) }
    }
    object Back : BrowserCommand() { override fun json() = buildJsonObject { put("type", "back") } }
    object Forward : BrowserCommand() { override fun json() = buildJsonObject { put("type", "forward") } }
    object Reload : BrowserCommand() { override fun json() = buildJsonObject { put("type", "reload") } }
    companion object { val KEYS = setOf("Enter", "Backspace", "Tab", "Escape", "ArrowLeft", "ArrowRight") }
}
/** Controller commands that return the browser status. */
val BROWSER_CONTROLS = setOf("open", "heartbeat", "take", "resume", "stop", "detach", "close", "reset")
