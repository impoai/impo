package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.time.Instant

// Family everyday (contracts/family-everyday.md): invite codes and invite links. The Family uses the same screens
// as Personal (One app, one owner at a time); the albums and plans of the earlier layout are gone from this client.

/** A Family file (`upload_<id>`), such as a shared photo's thumbnail, read with `GET /files/{fileId}`. */
@Serializable data class FamilyImage(val fileId: String, val width: Int, val height: Int, val mediaType: String = "image/jpeg")

/** What a valid code shows before anyone signs in (`POST /family/codes/check`). */
@Serializable data class CodeInvite(
    val family: CodeInviteFamily,
    val from: FamilyPerson,
    val expiresAt: String,
)
@Serializable data class CodeInviteFamily(val name: String, val people: List<CodeInvitePerson> = emptyList(), val ownerId: String? = null)
@Serializable data class CodeInvitePerson(val name: String, val imageUrl: String? = null)

@Serializable data class GroupCode(val value: String, val link: String, val expiresAt: String) {
    fun isCurrent(now: Instant = Instant.now()): Boolean =
        FamilyEverydayRules.normalizedCode(value) == value && link == "https://impo.ai/join/$value" &&
            familyInstant(expiresAt)?.isAfter(now) == true
}

fun familyInstant(value: String?): Instant? = value?.let { runCatching { Instant.parse(it) }.getOrNull() }

@Serializable internal data class ActiveGroupCodeResponse(val code: GroupCode?)
@Serializable internal data class GroupCodeResponse(val code: GroupCode)
@Serializable internal data class CodeInviteResponse(val invite: CodeInvite)
@Serializable internal data class JoinedFamilyResponse(val family: Family)

/** Rules the screens share (contracts/family-everyday.md); the same on iOS and Web. */
object FamilyEverydayRules {
    const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

    /** The code a person typed or pasted, as `XXXX-XXXX`; null until it is 8 letters of the alphabet. */
    fun normalizedCode(raw: String): String? {
        val code = raw.uppercase().filter { !it.isWhitespace() && it != '-' }
        if (code.length != 8 || code.any { it !in ALPHABET }) return null
        return code.take(4) + "-" + code.takeLast(4)
    }
    /** What the field shows while typing: up to 8 letters, the dash after the fourth. */
    fun codeFieldText(raw: String): String {
        val letters = raw.uppercase().filter { it in ALPHABET }.take(8)
        return if (letters.length > 4) letters.take(4) + "-" + letters.drop(4) else letters
    }
    /** The letters of a code kept while typing: the alphabet only, uppercased, at most 8. The dash is only drawn. */
    fun codeLetters(raw: String): String = raw.uppercase().filter { it in ALPHABET }.take(8)

    /**
     * One edit of the code field, kept as letters only: [text] is the field after the edit and [start]..[end] its
     * selection. The cursor stays after the same letters it followed, so typing, deleting and pasting in the middle
     * keep their order. A paste of a whole message keeps the code found in it.
     */
    fun codeEdit(previous: String, text: String, start: Int, end: Int): CodeEdit {
        val pasted = if (text.length - previous.length > 1) (inviteIn(text) ?: codeIn(text)) else null
        if (pasted != null) { val letters = codeLetters(pasted); return CodeEdit(letters, letters.length, letters.length) }
        val letters = codeLetters(text)
        fun at(offset: Int) = text.take(offset.coerceIn(0, text.length)).uppercase().count { it in ALPHABET }.coerceAtMost(letters.length)
        return CodeEdit(letters, at(start), at(end))
    }
    data class CodeEdit(val letters: String, val start: Int, val end: Int)
    /** Where a letter offset is drawn in `XXXX-XXXX` with [length] letters, and back. */
    fun codeDrawnOffset(offset: Int, length: Int): Int = if (length > 4 && offset > 4) offset + 1 else offset
    fun codeLetterOffset(offset: Int, length: Int): Int = (if (length > 4 && offset > 4) offset - 1 else offset).coerceIn(0, length)

    /** The first code-shaped run in pasted text (an email or message), if any. */
    fun codeIn(text: String): String? =
        Regex("(?i)\\b([A-HJ-KM-NP-Z2-9]{4})[\\s-]?([A-HJ-KM-NP-Z2-9]{4})\\b").find(text)?.value?.let(::normalizedCode)

    /** The code in an invite link: `https://impo.ai/join/ABCD-EF23`, or the join page's `ai.impo://join?code=ABCD-EF23`. */
    fun inviteCode(link: String): String? {
        val uri = runCatching { URI(link.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(); val host = uri.host?.lowercase()
        if (scheme == "ai.impo" && host == "join") {
            val code = uri.rawQuery?.split('&')?.firstNotNullOfOrNull { part ->
                part.split('=', limit = 2).takeIf { it.size == 2 && it[0] == "code" }?.get(1)
            } ?: return null
            return normalizedCode(java.net.URLDecoder.decode(code, "UTF-8"))
        }
        if (scheme != "https" || (host != "impo.ai" && host != "www.impo.ai")) return null
        val parts = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (parts.size != 2 || parts[0] != "join") return null
        return normalizedCode(parts[1])
    }
    /** The code of an invite link inside pasted text, if it holds one. */
    fun inviteIn(text: String): String? =
        Regex("(?i)https://(www\\.)?impo\\.ai/join/[A-Za-z0-9-]+").find(text)?.value?.let(::inviteCode)

    /** Automatic clipboard checks require an invite link or an explicit Impo share code, never ordinary text. */
    fun copiedInvite(text: String): String? = inviteIn(text) ?: if (Regex("(?i)\\bimpo\\b").containsMatchIn(text))
        Regex("\\b[A-HJKMNP-Z2-9]{4}-[A-HJKMNP-Z2-9]{4}\\b").find(text)?.value?.let(::normalizedCode) else null

    /** Play supplies a decoded query string; URL-decode its values once and ignore other campaigns. */
    fun installReferrerCode(referrer: String): String? = runCatching {
        val values = referrer.split('&').map { it.split('=', limit = 2) }
            .filter { it.size == 2 && java.net.URLDecoder.decode(it[0], "UTF-8") == "join" }
        if (values.size != 1) null else normalizedCode(java.net.URLDecoder.decode(values.single()[1], "UTF-8"))
    }.getOrNull()


}

/** Checks a code before anyone signs in: no account and no token are sent. */
suspend fun checkInviteCode(baseUrl: String, code: String, http: okhttp3.OkHttpClient = NetworkTraffic.shared.okHttp, language: String = "en-US"): CodeInvite =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        require(apiBaseUrlAllowed(baseUrl, allowLocalHttp = true))
        val url = baseUrl.trimEnd('/') + "/api/v1/family/codes/check"
        val body = buildJsonObject { put("code", code) }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = okhttp3.Request.Builder().url(url).post(body).interfaceLanguage(language).build()
        http.newBuilder().followRedirects(false).build().newCall(request).awaitResponse().use { response ->
            val raw = response.body?.string().orEmpty()
            if (response.code != 200) {
                val error = runCatching { ProtocolJson.parseToJsonElement(raw) as JsonObject }.getOrNull()?.get("error") as? JsonObject
                val message = (error?.get("message") as? JsonPrimitive)?.content
                throw ApiException(response.code, (error?.get("code") as? JsonPrimitive)?.content ?: "http_error",
                    message ?: "HTTP ${response.code}", serverMessage = message)
            }
            ProtocolJson.decodeFromString<CodeInviteResponse>(raw).invite
        }
    }

suspend fun checkedCopiedInvite(
    check: suspend () -> CodeInvite,
    contexts: (suspend () -> List<OwnerContext>)? = null,
): CodeInvite? {
    try {
        val invite = check()
        if (contexts != null) {
            val owner = invite.family.ownerId?.takeIf { it.isNotBlank() } ?: return null
            if (contexts().any { it.isFamily && it.ownerId.equals(owner, ignoreCase = true) }) return null
        }
        return invite
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return null
    }
}

/**
 * What the app does each time its window gets focus (contracts/family-everyday.md, Copied invites). The Play install
 * referrer is checked once per installation and its code waits until a join, link or typed code uses it up ([referrer]
 * is null then). Otherwise each clipboard copy, known by its [clipStamp] (`ClipDescription.getTimestamp`), is read at
 * most once: persist [clipStamp] as seen before reading, also when the text is no invite. [seenStamp] also holds copies
 * the app made itself.
 */
sealed interface CopiedInviteAction {
    data object Skip : CopiedInviteAction
    data object Referrer : CopiedInviteAction
    data class Clipboard(val stamp: Long) : CopiedInviteAction
    data class Open(val code: String) : CopiedInviteAction
}
fun copiedInviteAction(focused: Boolean, referrerChecked: Boolean, referrer: String?, clipStamp: Long?, seenStamp: Long?): CopiedInviteAction = when {
    !focused -> CopiedInviteAction.Skip
    !referrerChecked -> CopiedInviteAction.Referrer
    referrer != null -> CopiedInviteAction.Open(referrer)
    clipStamp != null && clipStamp != seenStamp -> CopiedInviteAction.Clipboard(clipStamp)
    else -> CopiedInviteAction.Skip
}
