package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Where a [MiniGameStore] reads from: one signed-in account's API, and the pack addresses its tickets name. */
interface MiniGameSource {
    val runtime: MiniGameRuntime get() = MiniGameRuntime.Legacy

    /** A ticket of `POST /mini-games/games/<id>/play` for the current version, or for [version]. */
    suspend fun play(id: String, version: Int?): MiniGameTicket

    /** The bytes at a ticket's address, read without credentials; more than [limit] bytes is refused. */
    suspend fun pack(url: String, limit: Int): ByteArray
}

/**
 * The verified packs on this device (contracts/mini-games.md, Games from the API; docs/mini-games.md, Files and
 * failure behavior). Every opening asks the play route for one game, so the server decides each time. Packs are kept
 * by their SHA-256, up to 64 MiB, and every load checks size, hash and game ID again, cache hits included.
 */
class MiniGameStore(private val root: File, private val source: MiniGameSource) {
    private val runtime = source.runtime
    private val lock = Mutex()
    private fun packFile(game: MiniGame) = File(root, game.sha256 + ".pack")

    /**
     * Asks the play route for [id], at its current version or at [version], and answers the verified files of the
     * game the ticket names. Kept bytes are used only when they match the ticket; otherwise the pack is read from the
     * ticket's address. A game that was turned off fails here with MG-C5, whatever this device keeps.
     */
    suspend fun open(id: String, version: Int? = null): PlayableMiniGame {
        require(MiniGame.validId(id) && (version == null || version in 1..MiniGame.MAX_VERSION)) { "Invalid game" }
        currentCoroutineContext().ensureActive()
        val ticket = try {
            source.play(id, version)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw apiFailure(error)
        }
        val game = ticket.game
        if (game.id != id || game.runtime.value > runtime.value || (version != null && game.version != version))
            throw MiniGameCatalogException(MiniGameFailure.InvalidCatalog)
        kept(game)?.let { return it }
        val data = source.pack(ticket.url, game.bytes)
        currentCoroutineContext().ensureActive()
        val loaded = MiniGameVerifier.unpack(data, game)
        lock.withLock {
            withContext(Dispatchers.IO) {
                save(data, packFile(game))
                prune()
            }
        }
        return loaded
    }

    private suspend fun kept(game: MiniGame): PlayableMiniGame? = withContext(Dispatchers.IO) {
        val file = packFile(game)
        cached(file, game.bytes)?.let { data -> runCatching { MiniGameVerifier.unpack(data, game) }.getOrNull() }
            ?.also { file.setLastModified(System.currentTimeMillis()) }
    }

    private fun apiFailure(error: Exception): Exception = when {
        error !is ApiException -> error
        error.statusCode == 404 -> MiniGameCatalogException(MiniGameFailure.Missing)
        error.statusCode >= 500 -> MiniGameCatalogException(MiniGameFailure.Unavailable)
        else -> error
    }

    private fun cached(file: File, limit: Int): ByteArray? = runCatching {
        val path = file.toPath()
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) return null
        val size = Files.size(path)
        if (size <= 0 || size > limit) null else file.readBytes()
    }.getOrNull()

    private fun save(data: ByteArray, target: File) {
        runCatching {
            root.mkdirs()
            val temporary = File(root, target.name + ".tmp")
            temporary.writeBytes(data)
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    private fun prune() {
        val packs = root.listFiles { file -> file.name.endsWith(".pack") }.orEmpty().sortedByDescending { it.lastModified() }
        var remaining = CACHE_LIMIT
        for (pack in packs) {
            val size = pack.length()
            if (size <= remaining) remaining -= size else pack.delete()
        }
    }

    companion object {
        const val CACHE_LIMIT = 64L * 1024 * 1024

        /** Deletes the game lists that earlier versions kept under [root]. */
        fun removeSavedLists(root: File) {
            File(root, "catalog.json").delete()
            root.listFiles { file -> file.name.startsWith("list-") && file.name.contains(".json") }.orEmpty().forEach { it.delete() }
        }

        /**
         * Reads a pack from a ticket's address: no redirect, cookie, cache or credential; 12 s idle and 45 s in all.
         * The address must be HTTPS; [allowHttp] also takes plain HTTP, for an API base that is itself plain HTTP (a
         * local fixture). A 5xx answer is MG-C8 (service unavailable), any other refusal MG-C5, and more than the
         * limit MG-C4.
         */
        fun packFetch(allowHttp: Boolean, base: OkHttpClient = OkHttpClient()): suspend (String, Int) -> ByteArray {
            val http = base.newBuilder().followRedirects(false).followSslRedirects(false).cache(null)
                .cookieJar(okhttp3.CookieJar.NO_COOKIES).retryOnConnectionFailure(true)
                .connectTimeout(12, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).callTimeout(45, TimeUnit.SECONDS).build()
            return { address, limit ->
                val url = address.toHttpUrlOrNull()?.takeIf { (it.isHttps || allowHttp) && it.username.isEmpty() && it.password.isEmpty() }
                    ?: throw MiniGameCatalogException(MiniGameFailure.Missing)
                withContext(Dispatchers.IO) {
                    http.newCall(Request.Builder().url(url).header("Cache-Control", "no-cache").build()).awaitResponse().use { response ->
                        if (response.code != 200 || response.request.url != url)
                            throw MiniGameCatalogException(if (response.code >= 500) MiniGameFailure.Unavailable else MiniGameFailure.Missing)
                        val body = response.body ?: throw MiniGameCatalogException(MiniGameFailure.Missing)
                        if (body.contentLength() > limit) throw MiniGameCatalogException(MiniGameFailure.Size)
                        val out = ByteArrayOutputStream(maxOf(0L, minOf(body.contentLength(), limit.toLong())).toInt())
                        val buffer = ByteArray(16 * 1024)
                        body.byteStream().use { input ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (out.size() + read > limit) throw MiniGameCatalogException(MiniGameFailure.Size)
                                out.write(buffer, 0, read)
                            }
                        }
                        out.toByteArray()
                    }
                }
            }
        }
    }
}

/**
 * The code shown for a failed download or launch: MG-C2…MG-C8 for a refused game or pack, MG-N for
 * transport (MG-N1 no host, MG-N2 timeout, MG-N3 refused connection, MG-N4 TLS, MG-N0 other).
 */
fun miniGameDiagnostic(error: Throwable): String = (error as? MiniGameCatalogException)?.failure?.code ?: "MG-N" + when (error) {
    is UnknownHostException -> 1
    is SocketTimeoutException -> 2
    is ConnectException -> 3
    is SSLException -> 4
    else -> 0
}
