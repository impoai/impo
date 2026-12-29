package ai.impo.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@Serializable data class AppRelease(
    val version: String, val build: Int, val url: String, val minimumSystemVersion: String,
    val sha256: String? = null, val size: Long? = null, val downloadUrl: String? = null,
) {
    /** True when the feed names the immutable APK with its size and digest, so it can be downloaded and verified. */
    val downloadable: Boolean get() = sha256 != null && size != null && downloadUrl != null

    companion object {
        const val MAX_APK_BYTES = 1L shl 30
        private val json = Json { ignoreUnknownKeys = true }
        private val digest = Regex("[0-9a-f]{64}")
        @Serializable private data class Envelope(val schemaVersion: Int, val platform: String, val channel: String, val latest: Latest?)
        @Serializable private data class Latest(val version: String, val build: Int, val url: String, val minimumSystemVersion: String, val apk: JsonElement? = null)
        @Serializable private data class Apk(val sha256: String, val size: Long, val url: String)
        const val APK_ORIGIN = "https://impo.ai"

        /**
         * Null when the feed did not answer (malformed, wrong schema or channel); otherwise the newer compatible release, if any.
         * [apkOrigin] is where `latest.apk.url` must live; only a debug hand check passes a local origin.
         */
        fun answer(raw: String, installedBuild: Int, sdk: Int, apkOrigin: String = APK_ORIGIN): AppReleaseAnswer? = runCatching {
            require(raw.toByteArray().size <= 8192 && installedBuild > 0)
            val envelope = json.decodeFromString<Envelope>(raw)
            require(envelope.schemaVersion == 1 && envelope.platform == "android" && envelope.channel == "apk")
            AppReleaseAnswer(envelope.latest?.takeIf {
                it.build > installedBuild && it.version.length <= 32 && it.version.matches(Regex("[0-9]+(?:\\.[0-9]+){0,2}")) &&
                    it.minimumSystemVersion.toIntOrNull()?.let { minimum -> minimum in 28..sdk } == true &&
                    it.url == "https://impo.ai/android.apk"
            }?.let { release ->
                val apk = release.apk?.let { runCatching { json.decodeFromJsonElement<Apk>(it) }.getOrNull() }?.takeIf {
                    it.sha256.matches(digest) && it.size in 1..MAX_APK_BYTES &&
                        it.url == "${apkOrigin.trimEnd('/')}/android/releases/${release.version}-${release.build}/impo.apk"
                }
                AppRelease(release.version, release.build, release.url, release.minimumSystemVersion, apk?.sha256, apk?.size, apk?.url)
            })
        }.getOrNull()

    }
}

data class AppReleaseAnswer(val release: AppRelease?)

class AppReleaseClient(private val baseUrl: String = "https://impo.ai", private val http: OkHttpClient = NetworkTraffic.shared.install(OkHttpClient.Builder())
    .callTimeout(5, TimeUnit.SECONDS).connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
    .followRedirects(false).build()) {
    /** Public request: no account token, cookies or identifiers. Failure is silent and returns null. */
    suspend fun answer(installedBuild: Int, sdk: Int): AppReleaseAnswer? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url("${baseUrl.trimEnd('/')}/app-releases/android-apk.json").header("Accept", "application/json").header("Cache-Control", "no-cache").build()
            http.newCall(request).execute().use { response ->
                if (response.code != 200 || response.body?.contentType()?.let { it.type == "application" && it.subtype == "json" } != true) return@use null
                val source = response.body!!.source()
                source.request(8193)
                if (source.buffer.size > 8192) return@use null
                AppRelease.answer(source.readUtf8(), installedBuild, sdk)
            }
        }.getOrNull()
    }
}

/** Downloads a [AppRelease.downloadable] APK into a private file, resuming a partial one; the size and SHA-256 must match. */
class AppReleaseDownload(private val http: OkHttpClient = NetworkTraffic.shared.install(OkHttpClient.Builder())
    .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).followRedirects(false).build()) {
    enum class Outcome { DONE, RETRY, REJECTED }

    suspend fun fetch(release: AppRelease, part: File, progress: (Long) -> Unit = {}): Outcome = runInterruptible(Dispatchers.IO) {
        try { fetchNow(release, part, progress) } catch (_: IOException) { Outcome.RETRY }
    }

    private fun fetchNow(release: AppRelease, part: File, progress: (Long) -> Unit): Outcome {
        val size = release.size ?: return Outcome.REJECTED
        val expected = release.sha256 ?: return Outcome.REJECTED
        val url = release.downloadUrl ?: return Outcome.REJECTED
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        if (part.isFile && part.length() > size) part.delete()
        var have = if (part.isFile) part.length() else 0L
        if (have > 0) part.inputStream().use { input -> while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) } }
        progress(have)
        if (have < size) {
            val request = Request.Builder().url(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
            http.newCall(request).execute().use { response ->
                val resumed = have > 0 && response.code == 206 && response.header("Content-Range")?.startsWith("bytes $have-") == true
                if (!resumed && response.code != 200) return if (response.code == 408 || response.code == 429 || response.code >= 500) Outcome.RETRY else Outcome.REJECTED
                if (!resumed) { have = 0; digest.reset(); progress(have) }
                val source = response.body?.source() ?: return Outcome.RETRY
                FileOutputStream(part, resumed).use { output ->
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        have += read
                        if (have > size) { output.close(); part.delete(); return Outcome.REJECTED }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        progress(have)
                    }
                }
            }
        }
        if (have != size) return Outcome.RETRY
        if (digest.digest().joinToString("") { "%02x".format(it) } != expected) { part.delete(); return Outcome.REJECTED }
        return Outcome.DONE
    }
}
