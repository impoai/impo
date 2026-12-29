package ai.impo.client

import kotlin.math.abs
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

sealed interface ImageCodeAction {
    data class Invite(val code: String) : ImageCodeAction
    data class Link(val url: String) : ImageCodeAction
    data class Text(val text: String) : ImageCodeAction
}

data class FoundImageCode(val payload: String, val top: Double, val left: Double)

data class AddressParts(val before: String, val host: String, val after: String)

object ImageCodeRules {
    fun action(payloads: List<String>): ImageCodeAction? {
        val codes = payloads.map { it.trim() }.filter { it.isNotEmpty() }
        codes.firstNotNullOfOrNull(::inviteCode)?.let { return ImageCodeAction.Invite(it) }
        val first = codes.firstOrNull() ?: return null
        return webLink(first)?.let { ImageCodeAction.Link(it) } ?: ImageCodeAction.Text(first)
    }

    fun inReadingOrder(codes: List<FoundImageCode>): List<String> =
        codes.sortedWith { a, b ->
            if (abs(a.top - b.top) > 0.02) a.top.compareTo(b.top) else a.left.compareTo(b.left)
        }.map { it.payload }

    fun inviteCode(payload: String): String? = FamilyEverydayRules.inviteCode(payload)

    fun webLink(payload: String): String? {
        val url = payload.toHttpUrlOrNull() ?: return null
        return payload.takeIf { url.host.isNotEmpty() }
    }

    fun addressParts(url: String): AddressParts {
        val host = url.toHttpUrlOrNull()?.host?.takeIf { it.isNotEmpty() } ?: return AddressParts(url, "", "")
        val start = url.indexOf(host, ignoreCase = true)
        if (start < 0) return AddressParts(url, "", "")
        return AddressParts(url.substring(0, start), url.substring(start, start + host.length), url.substring(start + host.length))
    }
}
