package ai.impo.client

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable data class Gadget(val pairingId: String, val nodeId: String, val name: String, val platform: String? = null, val version: String? = null, val online: Boolean = false, val conversation: GadgetConversation? = null, val capabilities: JsonObject? = null, val instructions: String? = null,
    /** "official" or "custom" (contracts/gadget-identity.md). Older servers omit it: the gadget is not set up. */
    val origin: String? = null, val product: GadgetProduct? = null, val environment: String? = null,
    /** A Live running on the gadget now and who started it (contracts/client-protocol.md, Gadget Live). Older servers omit it. */
    val live: GadgetLive? = null,
    /** Who shares it (contracts/gadget-sharing.md). Older servers omit it: the account's own gadget. */
    val share: GadgetShare? = null, val location: GadgetLocation? = null,
    /** Every command the gadget accepts, in the gateway's order, each with the prototype the server made
     *  (contracts/client-protocol.md, Gadgets). Older servers omit it. */
    val commands: List<GadgetCommandInfo>? = null,
    /** The events the gadget reports, as it describes itself (iOS `GadgetEvent`). Older servers omit it. */
    val events: List<GadgetEventInfo>? = null) {
    val locationLabel: String? get() = location?.label
    /** Shared with this account by its owner: it uses the gadget but cannot rename, unpair, share or set it up. */
    val isMember: Boolean get() = share?.isMember == true
    /** "Shared by Ana", "Shared with 2 people" or null. */
    val isOfficial: Boolean get() = origin == "official"
    /** A gadget with a known origin and a bound product. Unknown origins and missing fields are not set up. */
    val isSetUp: Boolean get() = product != null && (origin == "official" || origin == "custom")

}
/** One command a gadget accepts. [prototype] is monospace text, often several lines, shown exactly as given. */
@Serializable data class GadgetCommandInfo(val name: String, val description: String = "", val prototype: String)
/** One event a gadget reports. [title] is the name as words, as iOS shows it: "button_pressed" reads "Button Pressed". */
@Serializable data class GadgetEventInfo(val name: String, val description: String = "") {
    val title: String get() = name.replace('_', ' ').split(' ').joinToString(" ") { word ->
        word.lowercase(java.util.Locale.ROOT).replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
    }
}
@Serializable data class GadgetProduct(val id: String, val name: String)
/** [incomplete]: a source of the list could not be read, so gadgets of that source are missing here but were not removed. */
@Serializable data class GadgetsResponse(val gadgets: List<Gadget>, val incomplete: Boolean = false) {
    /** The list to show: this answer, and when it is incomplete also the gadgets already [shown] that it does not name. */
    fun over(shown: List<Gadget>): List<Gadget> = if (!incomplete) gadgets else gadgets + shown.filter { old -> gadgets.none { it.pairingId == old.pairingId } }
}
@Serializable data class GadgetConversation(val taskId: String)

fun isValidGadgetName(name: String): Boolean {
    val value = name.trim()
    return value.isNotEmpty() && value.codePointCount(0, value.length) <= 80 && value.none { it.isISOControl() }
}

/** What the composer's Live tile does with the account's gadgets (docs/composer.md, Attachment panel). */
sealed interface LiveChoice {
    data object NonePaired : LiveChoice
    data object NoneOnline : LiveChoice
    /** One gadget online, or the gadget already in Live: start or join its Live. */
    data class Start(val gadget: Gadget) : LiveChoice
    data class Pick(val gadgets: List<Gadget>) : LiveChoice
}

fun liveChoice(gadgets: List<Gadget>): LiveChoice {
    if (gadgets.isEmpty()) return LiveChoice.NonePaired
    val online = gadgets.filter { it.online }
    return when (online.size) {
        0 -> LiveChoice.NoneOnline
        1 -> LiveChoice.Start(online.single())
        else -> LiveChoice.Pick(online)
    }
}

/** City inferred from the connection IP; the circle is a visual approximation, not measured accuracy. */
@Serializable data class GadgetLocation(val source: String, val city: String, val region: String? = null, val country: String,
    val latitude: Double, val longitude: Double, val at: String) {
    val label: String? get() = if (source == "ip" && city.isNotBlank() && country.length == 2) "Near $city, $country" else null
    val showsPin: Boolean get() = label != null && latitude.isFinite() && longitude.isFinite() && latitude in -90.0..90.0 && longitude in -180.0..180.0
    companion object { const val MapRadius = 25_000.0 }
}
