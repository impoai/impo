package ai.impo.data

import ai.impo.R
import ai.impo.appString
import ai.impo.chineseInterface
import ai.impo.client.GadgetShopCatalog
import ai.impo.client.GadgetShopClient
import ai.impo.client.GadgetShopProduct
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

object GadgetShopStore {
    private val client = GadgetShopClient()
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val catalog = MutableStateFlow<GadgetShopCatalog?>(null)
    private val reading = MutableStateFlow(false)
    private var readKept = false
    private var refreshedAt: Long? = null
    private val memory = object : LruCache<String, Bitmap>(8 * 1024 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }
    private val loading = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val checked = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val pictures = MutableStateFlow(0L)

    val kept: StateFlow<GadgetShopCatalog?> = catalog.asStateFlow()
    val refreshing: StateFlow<Boolean> = reading.asStateFlow()
    val revision: StateFlow<Long> = pictures.asStateFlow()

    fun products(catalog: GadgetShopCatalog?): List<GadgetShopProduct> =
        if (!chineseInterface()) emptyList() else catalog?.products(appString(R.string.interface_language)).orEmpty()

    suspend fun refresh(context: Context, olderThanSeconds: Long) {
        if (!chineseInterface()) return
        val folder = folder(context)
        mutex.withLock {
            if (!readKept) {
                readKept = true
                withContext(Dispatchers.IO) { keptCatalog(folder) }?.let { (copy, saved) ->
                    if (catalog.value == null) catalog.value = copy
                    if (refreshedAt == null) refreshedAt = saved
                }
            }
            val last = refreshedAt
            if (last != null && System.currentTimeMillis() - last < olderThanSeconds * 1000) return
            reading.value = true
            try {
                val (fresh, raw) = client.catalog() ?: return
                catalog.value = fresh
                refreshedAt = System.currentTimeMillis()
                withContext(Dispatchers.IO) { keep(folder, CATALOG, raw.toByteArray()) }
            } finally { reading.value = false }
        }
    }

    suspend fun openlink(address: String): String? = client.openlink(address)

    fun picture(url: String): Bitmap? = memory.get(url)

    fun loadPicture(context: Context, url: String) {
        if ((memory.get(url) != null && url in checked) || !loading.add(url)) return
        val folder = folder(context)
        scope.launch {
            try {
                val file = File(folder, GadgetShopCatalog.keptName(url))
                if (memory.get(url) == null) decode(file)?.let { memory.put(url, it); pictures.update { it + 1 } }
                val fetched = client.image(url)
                checked.add(url)
                val bitmap = fetched?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() } ?: return@launch
                memory.put(url, bitmap); pictures.update { it + 1 }
                keep(folder, file.name, fetched)
            } finally { loading.remove(url) }
        }
    }

    private const val CATALOG = "shop.v1.json"
    private fun folder(context: Context) = File(context.applicationContext.cacheDir, "GadgetShop")
    private fun decode(file: File): Bitmap? = if (file.isFile) runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull() else null

    private fun keptCatalog(folder: File): Pair<GadgetShopCatalog, Long>? {
        val file = File(folder, CATALOG)
        if (!file.isFile) return null
        val copy = runCatching { GadgetShopCatalog.decode(file.readText()) }.getOrNull() ?: return null
        return copy to file.lastModified()
    }

    private fun keep(folder: File, name: String, bytes: ByteArray) {
        runCatching {
            folder.mkdirs()
            val partial = File(folder, "$name.part")
            partial.writeBytes(bytes)
            partial.renameTo(File(folder, name))
        }
    }
}
