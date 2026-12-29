package ai.impo.data

import ai.impo.R
import ai.impo.appString
import ai.impo.client.ApiException
import ai.impo.client.ImpoClient
import ai.impo.client.SavedStickerList
import ai.impo.client.StickerCatalog
import ai.impo.client.StickerRules
import android.content.Context
import android.util.LruCache
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.LottieCompositionFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class StickerContext(val client: ImpoClient?, val account: String?, val owner: String?)

enum class StickerPrompt { Full, Manage }

object StickerStore {
    private const val REFRESH_MS = 600_000L
    private const val MISSING_MS = 300_000L
    private lateinit var app: Context
    private var context: () -> StickerContext = { StickerContext(null, null, null) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val http by lazy { ai.impo.client.NetworkTraffic.shared.install(OkHttpClient.Builder()).callTimeout(30, TimeUnit.SECONDS).build() }
    private val catalogState = MutableStateFlow<StickerCatalog?>(null)
    private val failedState = MutableStateFlow(false)
    private val savedState = MutableStateFlow<List<StickerCatalog.Sticker>>(emptyList())
    private val limitState = MutableStateFlow(300)
    private val promptState = MutableStateFlow<StickerPrompt?>(null)
    val catalog: StateFlow<StickerCatalog?> = catalogState.asStateFlow()
    val catalogFailed: StateFlow<Boolean> = failedState.asStateFlow()
    val saved: StateFlow<List<StickerCatalog.Sticker>> = savedState.asStateFlow()
    val limit: StateFlow<Int> = limitState.asStateFlow()
    val prompt: StateFlow<StickerPrompt?> = promptState.asStateFlow()
    private val addedEvents = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val added: kotlinx.coroutines.flow.SharedFlow<Unit> = addedEvents
    private var index: Map<String, StickerCatalog.Sticker> = emptyMap()
    private var savedKey: String? = null
    private val savedEmoji = mutableMapOf<String, String>()
    private val missing = mutableMapOf<String, Long>()
    private var refreshedAt: Long? = null
    private var forcedAt: Long? = null
    private val catalogLock = Mutex()
    private val loads = mutableMapOf<String, Deferred<LottieComposition?>>()
    private val compositions = LruCache<String, LottieComposition>(120)

    fun attach(context: Context, current: () -> StickerContext) {
        app = context.applicationContext
        this.context = current
    }

    private val folder: File get() = File(app.cacheDir, "stickers")
    private val catalogFile: File get() = File(folder, "catalog.json")

    suspend fun loadCatalog(force: Boolean = false) = catalogLock.withLock {
        val now = System.currentTimeMillis()
        if (catalogState.value != null) {
            if (force) {
                if (forcedAt?.let { now - it < REFRESH_MS } == true) return@withLock
                forcedAt = now
            } else if (refreshedAt?.let { now - it < REFRESH_MS } == true) return@withLock
        }
        if (catalogState.value == null) {
            val kept = withContext(Dispatchers.IO) {
                runCatching { catalogFile.takeIf { it.isFile }?.let { StickerCatalog.parse(it.readText()) to it.lastModified() } }.getOrNull()
            }
            if (kept != null) {
                use(kept.first)
                if (!force && now - kept.second < REFRESH_MS) { refreshedAt = kept.second; return@withLock }
            }
        }
        try {
            val text = withContext(Dispatchers.IO) {
                http.newCall(Request.Builder().url(StickerCatalog.ADDRESS).build()).execute().use { response ->
                    if (response.code != 200) throw java.io.IOException("catalog ${response.code}")
                    response.body?.string() ?: throw java.io.IOException("empty catalog")
                }
            }
            use(StickerCatalog.parse(text))
            refreshedAt = System.currentTimeMillis()
            withContext(Dispatchers.IO) { runCatching { folder.mkdirs(); File(folder, "catalog.json.part").apply { writeText(text) }.renameTo(catalogFile) } }
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {
            if (catalogState.value == null) failedState.value = true
        }
    }

    private fun use(fresh: StickerCatalog) {
        index = fresh.index()
        catalogState.value = fresh
        failedState.value = false
    }

    private fun showKept() {
        val key = context().account?.let(::accountScope) ?: "local"
        if (savedKey == key) return
        savedKey = key
        val kept = preferences.getString("saved.$key", null)?.let { runCatching { SavedStickerList.parse(it) }.getOrNull() }
        useSaved(kept ?: SavedStickerList(emptyList(), limitState.value))
    }

    private fun useSaved(list: SavedStickerList) {
        limitState.value = list.limit
        savedState.value = list.stickers.map { index[it.id] ?: StickerCatalog.Sticker(it.id, it.emoji, it.title, "tgs", it.id, it.sha256.orEmpty(), it.bytes ?: 0) }
        list.stickers.forEach { savedEmoji[it.id] = it.emoji }
    }

    suspend fun loadSaved() {
        val client = context().client ?: run { savedState.value = emptyList(); savedKey = null; return }
        showKept()
        val key = savedKey
        val list = try { client.savedStickers() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return }
        if (savedKey != key) return
        useSaved(list)
        preferences.edit().putString("saved.$key", list.encode()).apply()
    }

    fun isSaved(id: String): Boolean = savedState.value.any { it.id == id }

    fun add(id: String) {
        val client = context().client ?: return
        scope.launch {
            try {
                client.saveSticker(id)
                addedEvents.tryEmit(Unit)
                tell(R.string.stickers_added)
                loadSaved()
            } catch (cancelled: CancellationException) { throw cancelled } catch (error: ApiException) {
                if (error.code == "sticker_list_full") promptState.value = StickerPrompt.Full else tell(R.string.stickers_couldnt_add)
            } catch (_: Exception) { tell(R.string.stickers_couldnt_add) }
        }
    }

    suspend fun remove(ids: Collection<String>): Boolean {
        val client = context().client ?: return false
        val removed = coroutineScope {
            ids.map { id ->
                async { try { client.removeSavedSticker(id); id } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null } }
            }.awaitAll().filterNotNull().toSet()
        }
        savedState.value = savedState.value.filterNot { it.id in removed }
        if (removed.size < ids.size) tell(R.string.stickers_couldnt_remove)
        loadSaved()
        return removed.isNotEmpty()
    }

    fun manage() { promptState.value = StickerPrompt.Manage }

    fun dismissPrompt() { promptState.value = null }

    private fun tell(text: Int) = android.widget.Toast.makeText(app, appString(text), android.widget.Toast.LENGTH_SHORT).show()

    fun sticker(id: String): StickerCatalog.Sticker? = index[id] ?: savedState.value.firstOrNull { it.id == id }

    fun emoji(id: String): String? = sticker(id)?.emoji ?: savedEmoji[id]

    private fun cacheKey(id: String) = if (StickerRules.isMade(id)) (context().account ?: "local") + "|" + id else id

    fun cached(id: String): LottieComposition? = compositions.get(cacheKey(id))

    suspend fun composition(id: String): LottieComposition? {
        showKept()
        cached(id)?.let { return it }
        if (StickerRules.isMade(id)) return madeComposition(id)
        loads[id]?.let { return it.await() }
        if (index[id] == null) loadCatalog()
        if (index[id] == null) loadCatalog(force = true)
        val sticker = index[id]?.takeIf { it.format == "tgs" } ?: return null
        val url = catalogState.value?.url(sticker) ?: return null
        return load(id) { catalogFile(sticker, url) }
    }

    private suspend fun madeComposition(id: String): LottieComposition? {
        val current = context()
        val client = current.client ?: return null
        val key = cacheKey(id)
        loads[key]?.let { return it.await() }
        if (missing[key]?.let { System.currentTimeMillis() - it < MISSING_MS } == true) return null
        val directory = File(folder, "made-" + StickerRules.sha256((current.account ?: "local").toByteArray()).take(16))
        return load(key) { madeFile(id, client, directory) }.also { if (it == null) missing[key] = System.currentTimeMillis() }
    }

    private suspend fun load(key: String, read: suspend () -> ByteArray?): LottieComposition? {
        loads[key]?.let { return it.await() }
        val job = scope.async(Dispatchers.IO) {
            runCatching {
                val json = StickerRules.lottieJson(read() ?: return@runCatching null)
                LottieCompositionFactory.fromJsonStringSync(String(json, Charsets.UTF_8), null).value
            }.getOrNull()
        }
        loads[key] = job
        val composition = try { job.await() } finally { loads.remove(key) }
        if (composition != null) compositions.put(key, composition)
        return composition
    }

    private fun fileName(id: String) = id.replace('/', '_') + ".tgs"

    private fun catalogFile(sticker: StickerCatalog.Sticker, url: String): ByteArray? {
        val path = File(folder, fileName(sticker.id))
        path.takeIf { it.isFile }?.readBytes()?.let { kept -> if (StickerRules.matches(kept, sticker)) return kept else path.delete() }
        val fetched = http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (response.code != 200) return null
            response.body?.bytes()
        }?.takeIf { StickerRules.matches(it, sticker) } ?: return null
        keep(path, fetched)
        return fetched
    }

    private suspend fun madeFile(id: String, client: ImpoClient, directory: File): ByteArray? {
        val path = File(directory, fileName(id))
        path.takeIf { it.isFile }?.readBytes()?.let { return it }
        val fetched = client.madeStickerFile(id)
        keep(path, fetched)
        return fetched
    }

    private fun keep(path: File, bytes: ByteArray) {
        runCatching {
            path.parentFile?.mkdirs()
            val partial = File(path.path + ".part")
            partial.writeBytes(bytes)
            partial.renameTo(path)
        }
    }

    private fun recentKey(account: String?) = "recent." + (account?.let(::accountScope) ?: "local")
    private val preferences get() = app.getSharedPreferences("impo.stickers", Context.MODE_PRIVATE)

    fun recent(account: String?): List<String> =
        preferences.getString(recentKey(account), null)?.split('\n')?.filter { it.isNotBlank() }.orEmpty()

    fun sent(id: String, account: String?) {
        preferences.edit().putString(recentKey(account), StickerRules.recent(recent(account), id).joinToString("\n")).apply()
    }
}
