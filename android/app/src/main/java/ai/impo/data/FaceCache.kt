package ai.impo.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import ai.impo.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * People's pictures for the switch and the Family's member rows (contracts/family-everyday.md, The switch's look):
 * kept in memory and on this device, so a switch and a cold start draw a face that was seen before at once. A face
 * not kept yet shows its initial; the picture replaces it in place when it arrives.
 */
object FaceCache {
    private const val MAX_BYTES = 2 * 1024 * 1024
    private val memory = object : LruCache<String, Bitmap>(8 * 1024 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }
    private val loading = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http by lazy { ai.impo.client.NetworkTraffic.shared.install(OkHttpClient.Builder()).callTimeout(20, TimeUnit.SECONDS).followRedirects(true).build() }
    private val changes = MutableStateFlow(0L)
    /** Bumped when a face arrives; a picture reads it to draw that face in place of its initial. */
    val revision: StateFlow<Long> = changes.asStateFlow()

    fun face(url: String?): Bitmap? = url?.let { memory.get(it) }

    /** Reads the kept faces of [urls] from this device before the first frame of a space. */
    suspend fun loadKept(context: Context, urls: List<String>) = withContext(Dispatchers.IO) {
        var found = false
        urls.distinct().filter { memory.get(it) == null }.forEach { url -> decode(file(context, url))?.let { memory.put(url, it); found = true } }
        if (found) changes.update { it + 1 }
    }

    /** Keeps [urls] on this device and in memory, fetching those not kept yet. */
    fun preload(context: Context, urls: List<String>) = urls.distinct().forEach { load(context.applicationContext, it) }

    fun load(context: Context, url: String) {
        if (memory.get(url) != null || !allowed(url) || !loading.add(url)) return
        scope.launch {
            try {
                val file = file(context, url)
                val kept = decode(file)
                val bitmap = kept ?: fetch(url, file)
                if (bitmap != null) { memory.put(url, bitmap); changes.update { it + 1 } }
            } finally { loading.remove(url) }
        }
    }

    suspend fun original(context: Context, url: String): File = withContext(Dispatchers.IO) {
        val file = file(context, url)
        if (!allowed(url) || decode(file) == null && fetch(url, file) == null) throw IOException()
        file
    }

    /** Signing out drops what this device kept of the account's people. */
    fun clear(context: Context) {
        memory.evictAll()
        scope.launch { File(context.cacheDir, "faces").deleteRecursively() }
    }

    private fun allowed(url: String) = url.startsWith("https://") || (BuildConfig.DEBUG && url.startsWith("http://"))
    private fun file(context: Context, url: String) = File(File(context.cacheDir, "faces").apply { mkdirs() },
        MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) })
    private fun decode(file: File): Bitmap? = if (file.isFile) runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull() else null
    private fun fetch(url: String, file: File): Bitmap? = runCatching {
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val bytes = response.body?.bytes()?.takeIf { it.size in 1..MAX_BYTES } ?: return@use null
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@use null
            val partial = File(file.path + ".part")
            partial.writeBytes(bytes)
            partial.renameTo(file)
            bitmap
        }
    }.getOrNull()
}
