package ai.impo.ui

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** The pairing selects the page; the entry point determines where Back returns. */
internal data class GadgetNavigation(val pairingId: String, val returnRoute: String = "gadgets") {
    val route: String get() = "family-gadget/${URLEncoder.encode(pairingId, StandardCharsets.UTF_8.name()).replace("+", "%20")}"

    companion object {
        fun fromFamilyHome(pairingId: String) = GadgetNavigation(pairingId, "location")
    }
}
