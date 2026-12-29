package ai.impo.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Codes Impo texts to mainland China numbers itself (contracts/china-sms.md). */
object ChinaSms {
    private val mainland = Regex("""^\+861[3-9]\d{9}$""")

    /** Whether this E.164 number takes the China route instead of Clerk's own SMS. */
    fun isChinaMobile(phone: String): Boolean = mainland.matches(phone)

    /** The server has no China SMS (404 or 503 `china_sms_unavailable`): use Clerk's own SMS for this number. */
    class Unavailable : Exception()

    /** Texts a sign-in code. No session is sent. */
    suspend fun sendSignInCode(baseUrl: String, phone: String, http: OkHttpClient = NetworkTraffic.shared.okHttp, language: String = "en-US") {
        post(baseUrl, "/sign-in/china-sms/codes", mapOf("phone" to phone), null, http, language)
    }

    /** Checks a sign-in code and returns a one-time Clerk sign-in ticket. */
    suspend fun signInTicket(baseUrl: String, phone: String, code: String, http: OkHttpClient = NetworkTraffic.shared.okHttp, language: String = "en-US"): String =
        (post(baseUrl, "/sign-in/china-sms/tickets", mapOf("phone" to phone, "code" to code), null, http, language)["ticket"] as? JsonPrimitive)?.content
            ?: throw ClientNoticeException(ClientNotice.Local.SignInTicketMissing)

    /** Texts a code to a number the signed-in account adds. */
    suspend fun sendAddPhoneCode(baseUrl: String, phone: String, token: String, http: OkHttpClient = NetworkTraffic.shared.okHttp, language: String = "en-US") {
        post(baseUrl, "/account/china-phone/codes", mapOf("phone" to phone), token, http, language)
    }

    /** Checks the code and adds the number to the signed-in account as verified. */
    suspend fun addPhone(baseUrl: String, phone: String, code: String, token: String, http: OkHttpClient = NetworkTraffic.shared.okHttp, language: String = "en-US") {
        post(baseUrl, "/account/china-phone", mapOf("phone" to phone, "code" to code), token, http, language)
    }

    private suspend fun post(baseUrl: String, path: String, fields: Map<String, String>, token: String?, http: OkHttpClient, language: String): JsonObject =
        withContext(Dispatchers.IO) {
            require(apiBaseUrlAllowed(baseUrl, allowLocalHttp = true))
            val body = buildJsonObject { fields.forEach { (key, value) -> put(key, value) } }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = Request.Builder().url(baseUrl.trimEnd('/') + "/api/v1" + path).post(body).interfaceLanguage(language)
                .apply { if (token != null) header("Authorization", "Bearer $token") }.build()
            http.newBuilder().followRedirects(false).build().newCall(request).awaitResponse().use { response ->
                val parsed = runCatching { ProtocolJson.parseToJsonElement(response.body?.string().orEmpty()) as JsonObject }.getOrNull()
                if (response.isSuccessful) return@use parsed ?: JsonObject(emptyMap())
                val error = parsed?.get("error") as? JsonObject
                val code = (error?.get("code") as? JsonPrimitive)?.content ?: "http_error"
                if (response.code == 404 || code == "china_sms_unavailable") throw Unavailable()
                val message = (error?.get("message") as? JsonPrimitive)?.content
                throw ApiException(response.code, code, message ?: "HTTP ${response.code}",
                    retryAfter = response.header("Retry-After"), serverMessage = message)
            }
        }
}
