package ai.impo.ui

private val route = Regex("""^ai\.impo://([a-z][a-z0-9._-]*)(?:[/?#]|$)""", RegexOption.IGNORE_CASE)
private val familyRoute = Regex("""^ai\.impo://family/+([^/?#]+)""", RegexOption.IGNORE_CASE)
private val knownRoutes = setOf("rewind", "files", "sticker", "game", "photos", "phone", "join", "callback", "share", "triggers", "listening")

internal fun linkNeedsUpdate(address: String): Boolean {
    val host = route.find(address)?.groupValues?.get(1)?.lowercase() ?: return false
    if (host == "reply") return !address.equals("ai.impo://reply", ignoreCase = true)
    if (host != "family") return host !in knownRoutes
    val section = familyRoute.find(address)?.groupValues?.get(1)?.lowercase() ?: return false
    return section != "trail" && section != "photos"
}
