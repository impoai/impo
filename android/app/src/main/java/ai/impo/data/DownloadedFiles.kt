package ai.impo.data

import ai.impo.client.DeliveredFile
import ai.impo.client.ShareSpaces
import ai.impo.client.deliveredCacheFile
import ai.impo.client.storeDeliveredFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

internal class DownloadedFiles(val root: File) {
    private val trimming = AtomicBoolean(false)

    fun folder(key: SpaceListKey): File = File(File(root, hash(key.account)), hash(key.space))

    fun folder(account: Account, ownerId: String? = account.context?.ownerId): File = folder(SpaceListKey.of(account, ownerId))

    suspend fun keepOnlyAccount(account: String) = withContext(Dispatchers.IO) {
        val kept = hash(account)
        root.listFiles().orEmpty().filter { it.name != kept }.forEach { it.deleteRecursively() }
    }

    suspend fun forget(key: SpaceListKey) = withContext(Dispatchers.IO) { folder(key).deleteRecursively(); Unit }

    suspend fun removeAccount(account: String) = withContext(Dispatchers.IO) { File(root, hash(account)).deleteRecursively(); Unit }

    suspend fun clear() = withContext(Dispatchers.IO) { root.deleteRecursively(); Unit }

    fun purge(account: String, ownerId: String?, fileId: String) {
        val folder = folder(SpaceListKey(account, ShareSpaces.key(ownerId)))
        if (fileId.isEmpty()) folder.deleteRecursively()
        else if (FILE_ID.matches(fileId)) File(folder, fileId).deleteRecursively()
    }

    fun keepOnlySpaces(account: String, ownerIds: List<String?>) {
        val kept = ownerIds.map { hash(ShareSpaces.key(it)) }.toSet()
        File(root, hash(account)).listFiles().orEmpty().filter { it.name !in kept && HASH.matches(it.name) }.forEach { it.deleteRecursively() }
    }

    fun trim(limit: Long = LIMIT) {
        if (!trimming.compareAndSet(false, true)) return
        try {
            val files = root.walkTopDown().filter { it.isFile }.map { Triple(it, it.length(), it.lastModified()) }.toList()
            var total = files.sumOf { it.second }
            for ((file, bytes, _) in files.sortedBy { it.third }) {
                if (total <= limit) break
                if (!file.delete()) continue
                total -= bytes
                file.parentFile?.takeIf { it != root && it.list()?.isEmpty() == true }?.delete()
            }
        } finally { trimming.set(false) }
    }

    companion object {
        const val LIMIT = 1_000_000_000L
        private val FILE_ID = Regex("[A-Za-z0-9_-]{1,256}")
        private val HASH = Regex("[a-f0-9]{64}")

        fun markUsed(file: File) { file.setLastModified(System.currentTimeMillis()) }

        suspend fun bytes(folder: File?, fileId: String, download: suspend () -> ByteArray): ByteArray {
            if (folder == null) return download()
            val file = thumbnail(fileId)
            val kept = withContext(Dispatchers.IO) {
                deliveredCacheFile(folder, file).takeIf { it.isFile && it.length() > 0 }?.let { stored ->
                    runCatching { stored.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() }?.also { markUsed(stored) }
                }
            }
            if (kept != null) return kept
            val bytes = download()
            withContext(Dispatchers.IO) { runCatching { storeDeliveredFile(folder, file, bytes) } }
            return bytes
        }

        private fun thumbnail(fileId: String) = DeliveredFile(fileId, DeliveredFile.PREVIEW_NAME, "image/jpeg", DeliveredFile.UNKNOWN_SIZE)

        private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
