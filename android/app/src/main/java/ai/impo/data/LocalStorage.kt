package ai.impo.data

import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

internal data class StorageUse(val chat: Long, val files: Long, val other: Long) {
    val total: Long get() = chat + files + other
}

internal class StoragePlaces(val app: File, val chat: List<File>, val files: List<File>)

internal object LocalStorage {
    const val CHAT_CACHE = "conversation_cache_v3"
    const val DOWNLOADS = "delivered"
    const val MESSAGE_SYNC = "message_sync_1"
    const val IN_USE_MS = 60_000L
    val olderChatCaches = listOf("conversation_cache", "conversation_cache_v2")
    val wholeCaches = setOf(DOWNLOADS, "stickers", "faces")

    fun places(context: Context) = StoragePlaces(context.dataDir, chatFolders(context.filesDir) + File(context.noBackupFilesDir, MESSAGE_SYNC), listOf(context.cacheDir))

    fun chatFolders(files: File): List<File> = (listOf(CHAT_CACHE) + olderChatCaches).map { File(files, it) } +
        files.listFiles { file -> file.name.startsWith("$CHAT_CACHE.discarded-") }.orEmpty()

    fun measure(places: StoragePlaces): StorageUse {
        val all = size(places.app)
        val chat = places.chat.sumOf { size(it) }
        val files = places.files.sumOf { size(it) }
        return StorageUse(chat, files, maxOf(0L, all - chat - files))
    }

    fun size(folder: File): Long {
        if (!Files.exists(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) return 0L
        var total = 0L
        runCatching {
            Files.walkFileTree(folder.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                    if (attributes.isRegularFile) total += attributes.size()
                    return FileVisitResult.CONTINUE
                }
                override fun visitFileFailed(file: Path, failure: IOException): FileVisitResult = FileVisitResult.CONTINUE
            })
        }
        return total
    }

    fun clearCache(cache: File, now: Long = System.currentTimeMillis()) {
        cache.listFiles().orEmpty().forEach { entry ->
            if (entry.name in wholeCaches) entry.deleteRecursively() else deleteUnused(entry, now - IN_USE_MS)
        }
    }

    private fun deleteUnused(entry: File, before: Long) {
        val path = entry.toPath()
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            entry.listFiles().orEmpty().forEach { deleteUnused(it, before) }
            if (entry.list()?.isEmpty() == true && entry.lastModified() < before) entry.delete()
        } else if (entry.lastModified() < before) entry.delete()
    }
}
