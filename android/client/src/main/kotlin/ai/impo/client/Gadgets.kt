package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable data class Gadget(val pairingId: String, val nodeId: String, val name: String, val platform: String? = null, val version: String? = null, val online: Boolean = false, val conversation: GadgetConversation? = null, val capabilities: JsonObject? = null, val instructions: String? = null,
    /** "official" or "custom" (contracts/gadget-identity.md). Older servers omit it: the gadget is not set up. */
    val origin: String? = null, val product: GadgetProduct? = null, val environment: String? = null) {
    val isOfficial: Boolean get() = origin == "official"
    /** A gadget with a known origin and a bound product. Unknown origins and missing fields are not set up. */
    val isSetUp: Boolean get() = product != null && (origin == "official" || origin == "custom")
    /** "Impo Desk · Official · Dev", "Impo Desk · Official", "Lamp · Custom" or "Custom · Not set up". */
    val originLabel: String get() = when {
        !isSetUp || product == null -> "Custom · Not set up"
        !isOfficial -> "${product.name} · Custom"
        else -> listOfNotNull(product.name, "Official", "Dev".takeIf { environment == "dev" }).joinToString(" · ")
    }
}
@Serializable data class GadgetProduct(val id: String, val name: String)
@Serializable data class GadgetsResponse(val gadgets: List<Gadget>)
@Serializable data class GadgetConversation(val taskId: String)

fun isValidGadgetName(name: String): Boolean {
    val value = name.trim()
    return value.isNotEmpty() && value.codePointCount(0, value.length) <= 80 && value.none { it.isISOControl() }
}
