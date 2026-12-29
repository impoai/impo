package ai.impo.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The official gadgets of the Chinese interface (contracts/gadget-shop.md), read from impo.ai. */
data class GadgetShopProduct(
    val id: String, val languages: List<String>, val name: String, val summary: String, val price: String,
    val seller: String, val image: String, val url: String, val openlink: String? = null,
) {
    fun shows(language: String): Boolean {
        val tag = GadgetShopCatalog.tag(language)
        return languages.any { raw ->
            val prefix = GadgetShopCatalog.tag(raw)
            prefix.isNotEmpty() && (tag == prefix || tag.startsWith("$prefix-"))
        }
    }
}

data class GadgetShopCatalog(val version: Int, val products: List<GadgetShopProduct>) {
    fun products(language: String): List<GadgetShopProduct> = products.filter { it.shows(language) }

    companion object {
        const val ADDRESS = "https://impo.ai/gadgets/shop/v1.json"
        const val MAX_CATALOG_BYTES = 256 * 1024
        const val MAX_IMAGE_BYTES = 4 * 1024 * 1024

        /** Null when [raw] is not a good copy: no integer `version` or no `products` array. Bad products are skipped. */
        fun decode(raw: String): GadgetShopCatalog? {
            val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
            val version = (root["version"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
            val entries = root["products"] as? JsonArray ?: return null
            val seen = mutableSetOf<String>()
            return GadgetShopCatalog(version, entries.mapNotNull { product(it as? JsonObject) }.filter { seen.add(it.id) })
        }

        private fun product(fields: JsonObject?): GadgetShopProduct? {
            fields ?: return null
            fun text(key: String) = (fields[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
            fun address(key: String) = text(key).takeIf { value ->
                runCatching { URI(value) }.getOrNull()?.let { it.scheme.equals("https", ignoreCase = true) && !it.host.isNullOrEmpty() } == true
            }
            val name = text("name").takeIf { it.isNotEmpty() } ?: return null
            val image = address("image") ?: return null
            val url = address("url") ?: return null
            val languages = (fields["languages"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
                ?.takeIf { list -> list.all { it != null } }?.filterNotNull().orEmpty()
            return GadgetShopProduct(text("id").ifEmpty { name }, languages, name, text("summary"), text("price"), text("seller"), image, url,
                address("openlink")?.takeIf { URI(it).host == "impo.ai" })
        }

        internal fun openlink(raw: String): String? =
            ((runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject)?.get("openlink") as? JsonPrimitive)
                ?.takeIf { it.isString }?.content?.takeIf { it.startsWith("weixin://dl/business/?") }

        internal fun tag(language: String) = language.trim().replace('_', '-').lowercase(Locale.ROOT)

        /** A stable file name for a picture kept next to the catalog: a SHA-256 prefix of the address, with its extension. */
        fun keptName(url: String): String {
            val hash = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
            val last = runCatching { URI(url).path }.getOrNull().orEmpty().substringAfterLast('/')
            val ext = if ('.' in last) last.substringAfterLast('.').lowercase(Locale.ROOT) else ""
            return if (ext.isNotEmpty() && ext.length <= 5 && ext.all { it.isLetterOrDigit() }) "$hash.$ext" else hash
        }
    }
}

/** Public reads with no account token or cookie. Each answer is null when the read fails. */
class GadgetShopClient(private val address: String = GadgetShopCatalog.ADDRESS, private val http: OkHttpClient = NetworkTraffic.shared.install(OkHttpClient.Builder())
    .callTimeout(15, TimeUnit.SECONDS).connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()) {

    suspend fun catalog(): Pair<GadgetShopCatalog, String>? = withContext(Dispatchers.IO) {
        runCatching {
            read(address, GadgetShopCatalog.MAX_CATALOG_BYTES)?.let { bytes ->
                val raw = bytes.decodeToString()
                GadgetShopCatalog.decode(raw)?.let { it to raw }
            }
        }.getOrNull()
    }

    suspend fun image(url: String): ByteArray? = withContext(Dispatchers.IO) { runCatching { read(url, GadgetShopCatalog.MAX_IMAGE_BYTES) }.getOrNull() }

    /** A fresh WeChat link for one tap. It expires, so it is never kept. */
    suspend fun openlink(address: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(address).post(ByteArray(0).toRequestBody()).build()
            http.newBuilder().callTimeout(6, TimeUnit.SECONDS).build().newCall(request).execute().use { response ->
                if (response.code == 200) response.body?.string()?.let(GadgetShopCatalog::openlink) else null
            }
        }.getOrNull()
    }

    private fun read(url: String, limit: Int): ByteArray? {
        val request = Request.Builder().url(url).header("Cache-Control", "no-cache").build()
        return http.newCall(request).execute().use { response ->
            if (response.code != 200) return@use null
            val source = response.body?.source() ?: return@use null
            source.request(limit + 1L)
            if (source.buffer.size > limit) return@use null
            source.readByteArray().takeIf { it.isNotEmpty() }
        }
    }
}
