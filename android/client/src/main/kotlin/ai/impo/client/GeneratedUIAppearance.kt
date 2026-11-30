package ai.impo.client

import kotlinx.serialization.json.*

/** Adapt immutable history to the host theme without changing form data or actions. */
object GeneratedUIAppearance {
    private fun token(name: String) = buildJsonObject {
        put("call", "token"); putJsonObject("args") { put("name", "Impo_$name") }
    }
    fun document(document: String): String = document.lineSequence().filter { it.isNotBlank() }.joinToString("\n") { line ->
        runCatching {
            val message = Json.parseToJsonElement(line).jsonObject
            val update = message["updateComponents"]?.jsonObject ?: return@runCatching line
            val components = update["components"]?.jsonArray ?: return@runCatching line
            val byId = components.map { it.jsonObject }.associateBy { it["id"]?.jsonPrimitive?.content }
            val labels = mutableMapOf<String, String>()
            for (button in byId.values.filter { it["component"]?.jsonPrimitive?.content == "Button" }) {
                val queue = ArrayDeque(listOfNotNull(button["child"]?.jsonPrimitive?.content))
                val seen = mutableSetOf<String>()
                while (queue.isNotEmpty()) {
                    val id = queue.removeLast()
                    if (!seen.add(id)) continue
                    labels[id] = if (button["variant"]?.jsonPrimitive?.content == "borderless") "link" else "onPrimary"
                    byId[id]?.get("child")?.jsonPrimitive?.content?.let { queue.add(it) }
                    (byId[id]?.get("children") as? JsonArray)?.forEach { queue.add(it.jsonPrimitive.content) }
                }
            }
            val themed = components.map { value ->
                val component = value.jsonObject
                val styles = resolvedDimensions(JsonObject((component["styles"]?.jsonObject ?: JsonObject(emptyMap())).filterKeys {
                    !it.contains("color", ignoreCase = true) && it !in listOf("background-image", "filter")
                })).toMutableMap()
                val kind = component["component"]?.jsonPrimitive?.content
                if (kind in listOf("Text", "RichText", "Icon")) styles["color"] = token(labels[component["id"]?.jsonPrimitive?.content] ?: if (component["variant"]?.jsonPrimitive?.content == "caption") "muted" else "text")
                if (kind == "Button" && component["variant"]?.jsonPrimitive?.content == "borderless") styles["background-color"] = token("clear")
                val result = component.toMutableMap()
                if (kind == "RichText") component["text"]?.let { text -> result["text"] = buildJsonObject {
                    put("call", "impoRichText"); putJsonObject("args") { put("text", text) }
                } }
                result["styles"] = JsonObject(styles)
                JsonObject(result)
            }
            JsonObject(message + ("updateComponents" to JsonObject(update + ("components" to JsonArray(themed))))).toString()
        }.getOrDefault(line)
    }
    /** Match CSS absolute min/max constraints before AGenUI sizes the parent. */
    fun resolvedDimensions(input: JsonObject): JsonObject {
        val styles = input.toMutableMap()
        fun length(value: JsonElement?): Double? {
            val text = (value as? JsonPrimitive)?.content ?: return null
            if (!Regex("^\\d+(\\.\\d+)?(px)?$").matches(text)) return null
            return text.removeSuffix("px").toDoubleOrNull()?.takeIf { it.isFinite() }
        }
        for (axis in listOf("width", "height")) {
            val value = length(styles[axis]) ?: continue
            val resolved = maxOf(length(styles["min-$axis"]) ?: 0.0, minOf(length(styles["max-$axis"]) ?: Double.POSITIVE_INFINITY, value))
            if (resolved != value) styles[axis] = JsonPrimitive(java.math.BigDecimal.valueOf(resolved).stripTrailingZeros().toPlainString() + "px")
        }
        return JsonObject(styles)
    }
    fun richText(text: String): String = text.replace(Regex("""(<[^>]+?)\s+color\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)""", RegexOption.IGNORE_CASE), "$1")
}
