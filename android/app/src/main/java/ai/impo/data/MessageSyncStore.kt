package ai.impo.data

import ai.impo.client.ConversationCacheStore
import ai.impo.client.LegacyMainChat
import ai.impo.client.LegacyMainChats
import ai.impo.client.MessageSyncDatabase
import ai.impo.client.SqlDriver
import ai.impo.client.SqlRow
import ai.impo.client.SyncSpace
import ai.impo.client.SyncedFiles
import android.database.Cursor
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.security.MessageDigest

internal class AndroidSqlDriver(private val db: SQLiteDatabase) : SqlDriver {
    override fun execute(sql: String, args: List<Any?>) {
        if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, args.map(::bound).toTypedArray())
    }

    override fun <T> query(sql: String, args: List<Any?>, read: (SqlRow) -> T): List<T> {
        val factory = SQLiteDatabase.CursorFactory { _, driver, table, query ->
            args.forEachIndexed { index, value ->
                when (val argument = bound(value)) {
                    null -> query.bindNull(index + 1)
                    is Long -> query.bindLong(index + 1, argument)
                    is String -> query.bindString(index + 1, argument)
                    else -> throw IllegalArgumentException("Unsupported SQL argument")
                }
            }
            SQLiteCursor(driver, table, query)
        }
        return db.rawQueryWithFactory(factory, sql, null, "").use { cursor ->
            val row = CursorRow(cursor)
            val rows = ArrayList<T>(cursor.count.coerceAtLeast(0))
            while (cursor.moveToNext()) rows += read(row)
            rows
        }
    }

    override fun begin() = db.beginTransaction()
    override fun commit() { db.setTransactionSuccessful(); db.endTransaction() }
    override fun rollback() = db.endTransaction()
    override fun close() = db.close()

    private fun bound(value: Any?): Any? = when (value) {
        is Int -> value.toLong()
        is Boolean -> if (value) 1L else 0L
        else -> value
    }

    private class CursorRow(private val cursor: Cursor) : SqlRow {
        override fun text(column: Int): String? = if (cursor.isNull(column)) null else cursor.getString(column)
        override fun long(column: Int): Long = cursor.getLong(column)
        override fun isNull(column: Int): Boolean = cursor.isNull(column)
    }
}

internal class MessageSyncFiles(val root: File) {
    fun open(accountTag: String): MessageSyncDatabase {
        val folder = folder(accountTag).apply { mkdirs() }
        val db = SQLiteDatabase.openDatabase(File(folder, DATABASE).path, null,
            SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING)
        return try { MessageSyncDatabase(AndroidSqlDriver(db)) } catch (failure: Exception) { db.close(); throw failure }
    }

    fun keepOnly(accountTag: String) {
        val kept = folder(accountTag).name
        root.listFiles().orEmpty().filter { it.name != kept }.forEach { it.deleteRecursively() }
    }

    fun remove(accountTag: String) { folder(accountTag).deleteRecursively() }

    fun clear() { root.deleteRecursively() }

    private fun folder(accountTag: String) =
        File(root, MessageDigest.getInstance("SHA-256").digest(accountTag.toByteArray()).joinToString("") { "%02x".format(it) })

    private companion object { const val DATABASE = "messages.db" }
}

internal class LegacyMainChatCaches(private val cache: ConversationCacheStore, private val accountId: String, private val ownerOf: (String) -> String) : LegacyMainChats {
    override suspend fun snapshot(ownerId: String?, limit: Int?): LegacyMainChat? {
        val opened = cache.open(familyDataKey(accountId, ownerId?.let(ownerOf)), null)
        val conversation = opened.conversationId()?.takeIf { it.isNotBlank() } ?: return null
        return LegacyMainChat(conversation, opened.latest(limit ?: Int.MAX_VALUE), opened.reachedStart())
    }

    override suspend fun remove(ownerId: String?) = cache.open(familyDataKey(accountId, ownerId?.let(ownerOf)), null).reset()
}

internal class SyncedDownloads(private val downloads: DownloadedFiles, private val accountTag: String) : SyncedFiles {
    override fun purge(purge: MessageSyncDatabase.FilePurge) = downloads.purge(accountTag, purge.scopeOwner.ifEmpty { null }, purge.fileId)

    override fun sweep(keeping: List<SyncSpace>) = downloads.keepOnlySpaces(accountTag, listOf(null) + keeping.filterNot { it.personal }.map { it.ownerId })
}
