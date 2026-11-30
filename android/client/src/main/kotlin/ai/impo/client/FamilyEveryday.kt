package ai.impo.client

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
    /** The address an email invite went to; null for a code invite. A client never needs it to join. */
    val email: String? = null,
    val contact: String? = null,
    val expiresAt: String = "",
)
@Serializable data class CodeInviteFamily(val name: String, val people: List<CodeInvitePerson> = emptyList())
@Serializable data class CodeInvitePerson(val name: String, val imageUrl: String? = null)

/** A new invite's code, shown once. */
@Serializable data class InviteCode(val value: String, val expiresAt: String = "")

fun familyInstant(value: String?): Instant? = value?.let { runCatching { Instant.parse(it) }.getOrNull() }

/** `POST /family/members`: the invite, and its code when it is new (a lost answer's retry has none). */
@Serializable data class FamilyMemberWithCode(val member: FamilyMember, val code: InviteCode? = null)
@Serializable internal data class InviteCodeResponse(val code: InviteCode)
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

    /** The invite link for a code (contracts/family-everyday.md, Invite links). */
    fun inviteLink(code: String): String = "https://impo.ai/join/${normalizedCode(code) ?: code}"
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

    /** The person-facing message for a code error, else the Family one ([hasPersonal] as in [familyError]). */
    fun message(error: Throwable, hasPersonal: Boolean): String = when ((error as? ApiException)?.code) {
        "invalid_code" -> "That isn't an invite code. It has 8 letters and numbers, like ABCD-EF23."
        "code_not_found" -> "That code doesn't match an invite. Check it against your invite."
        "code_expired" -> "This code has expired. Ask the person who invited you for a new one."
        "code_used" -> "This code was already used. If you joined before, sign in with the same email."
        "already_in_this_family" -> "You're already in this group."
        "rate_limited" -> "Too many tries. Wait a few minutes, then try again."
        else -> familyError(error, hasPersonal)
    }
}

/** Checks a code before anyone signs in: no account and no token are sent. */
suspend fun checkInviteCode(baseUrl: String, code: String, http: okhttp3.OkHttpClient = okhttp3.OkHttpClient()): CodeInvite =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        require(apiBaseUrlAllowed(baseUrl, allowLocalHttp = true))
        val url = baseUrl.trimEnd('/') + "/api/v1/family/codes/check"
        val body = buildJsonObject { put("code", code) }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = okhttp3.Request.Builder().url(url).post(body).build()
        http.newBuilder().followRedirects(false).build().newCall(request).awaitResponse().use { response ->
            val raw = response.body?.string().orEmpty()
            if (response.code != 200) {
                val error = runCatching { ProtocolJson.parseToJsonElement(raw) as JsonObject }.getOrNull()?.get("error") as? JsonObject
                throw ApiException(response.code, (error?.get("code") as? JsonPrimitive)?.content ?: "http_error",
                    (error?.get("message") as? JsonPrimitive)?.content ?: "Request failed (HTTP ${response.code})")
            }
            ProtocolJson.decodeFromString<CodeInviteResponse>(raw).invite
        }
    }

/** First focus is the only automatic clipboard opportunity. Persist consumed before reading, including no invite. */
sealed interface WelcomeInviteAction {
    data object Skip : WelcomeInviteAction
    data object Referrer : WelcomeInviteAction
    data object Clipboard : WelcomeInviteAction
    data class Open(val code: String) : WelcomeInviteAction
}
fun welcomeInviteAction(focused: Boolean, consumed: Boolean, referrerChecked: Boolean, referrer: String?): WelcomeInviteAction = when {
    !focused || consumed -> WelcomeInviteAction.Skip
    !referrerChecked -> WelcomeInviteAction.Referrer
    referrer != null -> WelcomeInviteAction.Open(referrer)
    else -> WelcomeInviteAction.Clipboard
}
