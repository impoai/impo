package ai.impo.nativebridge

import android.content.Context
import androidx.annotation.Keep
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

@Keep
private object TinyLibrary {
    val available = try {
        System.loadLibrary("impotiny")
        true
    } catch (_: LinkageError) { false }

    external fun load(file: String, vad: String): Long
    external fun recognize(handle: Long, language: String, samples: ShortArray): ByteArray?
    external fun release(handle: Long)
}

/** Only model installation has a network path. All audio stays in the phone process. */
internal object TinySpeech {
    private data class Asset(val sha: String, val size: Long) {
        constructor(obj: JSONObject) : this(obj.getString("sha256"), obj.getLong("size"))
        val file: File get() = File(root, "$sha.bin")
        val present: Boolean get() = file.isFile && file.length() == size
    }
    private data class Choice(val code: String, val model: Asset, val vad: Asset)
    private lateinit var root: File
    @Volatile private var packs: Map<String, Choice> = emptyMap()
    private val download = Mutex()
    private val recognition = Mutex()
    private var active: Asset? = null
    private var handle = 0L
    private var owner = 0L
    private var idle: Job? = null

    fun attach(context: Context) {
        if (packs.isNotEmpty()) return
        root = File(context.noBackupFilesDir, "rewind-models")
        packs = runCatching {
            val catalog = JSONObject(context.assets.open("TinyModels.json").bufferedReader().use { it.readText() })
            val vad = Asset(catalog.getJSONObject("vad"))
            val all = catalog.getJSONArray("packs")
            val lookup = mutableMapOf<String, Asset>()
            for (index in 0 until all.length()) {
                val pack = all.getJSONObject(index)
                val names = pack.getJSONArray("languages")
                for (i in 0 until names.length()) lookup.putIfAbsent(names.getString(i), Asset(pack))
            }
            val options = catalog.getJSONObject("languages")
            options.keys().asSequence().associateWith { key ->
                val code = options.getString(key)
                Choice(code, lookup.getValue(code), vad)
            }
        }.getOrDefault(emptyMap())
    }

    private fun key(language: String): String {
        val parts = language.replace('_', '-').lowercase(Locale.ROOT).split('-')
        return when (val base = parts.first()) {
            "cmn", "zh" -> if ("hant" in parts || ("hans" !in parts && parts.any { it in setOf("tw", "hk", "mo") }))
                "zh-Hant" else "zh-Hans"
            "sr" -> if ("latn" in parts) "sr-Latn" else "sr"
            "uz" -> if ("cyrl" in parts) "uz-Cyrl" else "uz-Latn"
            "no" -> "nb"
            "iw" -> "he"
            "in" -> "id"
            else -> base
        }
    }

    fun addingLanguages(original: List<String>): List<String> {
        val seen = original.mapTo(mutableSetOf(), ::key)
        return original + packs.keys.filter { seen.add(it) }.sorted()
    }

    fun preferred(locale: Locale, languages: List<String>): String? =
        languages.firstOrNull { key(it) == key(locale.toLanguageTag()) }

    fun installed(language: String): Boolean {
        val item = packs[key(language)] ?: return false
        return item.vad.present && item.model.present && TinyLibrary.available
    }

    suspend fun model(language: String, install: Boolean): SpeechModel = withContext(Dispatchers.IO) {
        val item = packs[key(language)] ?: return@withContext SpeechModel.UNSUPPORTED
        if (!TinyLibrary.available) return@withContext SpeechModel.UNSUPPORTED
        if (installed(language)) return@withContext SpeechModel.READY
        if (!install) return@withContext SpeechModel.DOWNLOAD
        try {
            download.withLock {
                for (asset in listOf(item.vad, item.model)) {
                    if (!asset.present) fetch(asset)
                }
            }
            SpeechModel.READY
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            SpeechModel.ERROR
        }
    }

    private suspend fun valid(file: File, asset: Asset): Boolean {
        if (!file.isFile || file.length() != asset.size) return false
        val hash = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { stream ->
            val buffer = ByteArray(65536)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = stream.read(buffer)
                if (n < 0) break
                hash.update(buffer, 0, n)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) } == asset.sha
    }

    private suspend fun fetch(asset: Asset) {
        check(root.isDirectory || root.mkdirs())
        val file = File(root, asset.sha + ".partial")
        val connection = URL("https://deps.impo.ai/rewind/tinyasr/v1/" + asset.sha + ".bin")
            .openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            connection.useCaches = false
            check(connection.responseCode == 200)
            connection.inputStream.use { stream ->
                FileOutputStream(file).use { out ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = stream.read(buffer)
                        if (n < 0) break
                        total += n
                        check(total <= asset.size)
                        out.write(buffer, 0, n)
                    }
                    out.fd.sync()
                }
            }
            check(valid(file, asset) && file.renameTo(asset.file))
        } finally {
            connection.disconnect()
            file.delete()
        }
    }

    private fun release() {
        if (handle != 0L) TinyLibrary.release(handle)
        handle = 0
        active = null
    }

    suspend fun recognize(language: String, file: File): String = withContext(Dispatchers.IO) {
        val item = checkNotNull(packs[key(language)])
        recognition.withLock {
            idle?.cancel()
            val id = ++owner
            try {
                if (active != item.model) {
                    release()
                    for (asset in listOf(item.model, item.vad)) {
                        if (!valid(asset.file, asset)) {
                            asset.file.delete()
                            error("Invalid speech model")
                        }
                    }
                    handle = TinyLibrary.load(item.model.file.path, item.vad.file.path)
                    check(handle != 0L)
                    active = item.model
                }
                val pcm = TinyAudio.samples(file)
                currentCoroutineContext().ensureActive()
                val response = checkNotNull(TinyLibrary.recognize(handle, item.code, pcm))
                currentCoroutineContext().ensureActive()
                response.toString(Charsets.UTF_8).lineSequence().filter(String::isNotBlank).map { json ->
                    val words = JSONArray(json)
                    buildString {
                        for (i in 0 until words.length()) {
                            val word = words.getJSONObject(i)
                            if (isNotEmpty() && !word.optBoolean("join", false)) append(' ')
                            append(word.getString("text"))
                        }
                    }.trim()
                }.filter(String::isNotEmpty).joinToString("\n")
            } finally {
                idle = NativeBridge.scope.launch(Dispatchers.IO) {
                    delay(90_000)
                    recognition.withLock { if (owner == id) release() }
                }
            }
        }
    }
}
