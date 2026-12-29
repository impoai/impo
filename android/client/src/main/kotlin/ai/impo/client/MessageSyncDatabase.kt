package ai.impo.client

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.Closeable

/**
 * The SQL the message sync store needs: the system SQLite on Android, JDBC in unit tests. Arguments are String, Int,
 * Long or null. Only SQLite 3.22 features are used (Android 9): no UPSERT, RETURNING or JSON functions.
 */
interface SqlDriver : Closeable {
    fun execute(sql: String, args: List<Any?> = emptyList())
    fun <T> query(sql: String, args: List<Any?> = emptyList(), read: (SqlRow) -> T): List<T>
    fun begin()
    fun commit()
    fun rollback()
}

/** One result row; columns count from 0. */
interface SqlRow {
    fun text(column: Int): String?
    fun long(column: Int): Long
    fun isNull(column: Int): Boolean
}

/**
 * The account's Main Chat store (contracts/message-sync.md, Local store and screen reads), the Android copy of iOS
 * `MainChatDatabase`: spaces, messages keyed by owner and sequence with their server JSON, tombstones, gaps, read
 * positions in the inventory, body retries and downloaded-file purges. One database per server and account; it holds
 * message content, never tokens. Every call is one step under one lock; a page applies in one transaction.
 */
class MessageSyncDatabase(private val sql: SqlDriver) : Closeable {
    data class Checkpoint(val version: Long, val cursor: String?, val ready: Boolean)
    /** A window of Main Chat in ascending sequence, the space's running replies, its gaps and whether anything is older. */
    data class History(val messages: List<ConversationMessage>, val activeSubmissions: List<ActiveSubmission>, val gaps: List<SyncGap>, val hasOlder: Boolean) {
        val gap: SyncGap? get() = gaps.lastOrNull()
    }
    /** A body to read again at [due] (seconds since 1970). */
    data class BodyRetry(val id: String, val sequence: Int, val attempt: Int, val due: Long)
    /** Downloaded files to remove: one file, or with an empty [fileId] the whole space. [scopeOwner] is empty for Personal. */
    data class FilePurge(val scopeOwner: String, val fileId: String)

    private val lock = Any()

    init {
        for (statement in SCHEMA) sql.execute(statement)
        sql.execute("INSERT OR IGNORE INTO sync (id, version) VALUES (1, 0)")
    }

    override fun close() = synchronized(lock) { sql.close() }

    fun checkpoint(): Checkpoint = synchronized(lock) {
        sql.query("SELECT version, cursor, ready FROM sync WHERE id = 1") { Checkpoint(it.long(0), it.text(1), it.long(2) != 0L) }.firstOrNull()
            ?: Checkpoint(0, null, false)
    }

    fun clearContinuation() = synchronized(lock) { sql.execute("UPDATE sync SET cursor = NULL WHERE id = 1") }

    fun restartFromZero() = synchronized(lock) { sql.execute("UPDATE sync SET version = 0, cursor = NULL WHERE id = 1") }

    fun inventory(): List<SyncSpace> = synchronized(lock) {
        sql.query("SELECT inventory FROM spaces WHERE inventory IS NOT NULL ORDER BY position") { row ->
            row.text(0)?.let { runCatching { ProtocolJson.decodeFromString(SyncSpace.serializer(), it) }.getOrNull() }
        }.filterNotNull()
    }

    fun conversation(owner: String): String? = synchronized(lock) {
        sql.query("SELECT conversation FROM spaces WHERE owner = ?", listOf(key(owner))) { it.text(0) }.firstOrNull()
    }

    fun toymix(space: SyncSpace, hidden: Set<String>): ToymixHistory = synchronized(lock) {
        val owner = key(space.ownerId)
        val current = sql.query("SELECT inventory FROM spaces WHERE owner = ?", listOf(owner)) { row ->
            row.text(0)?.let { ProtocolJson.decodeFromString(SyncSpace.serializer(), it) }
        }.firstOrNull()
        if (!space.sameCircle(current)) return@synchronized ToymixHistory()
        val gap = sql.query("SELECT lower, upper FROM gaps WHERE owner = ? ORDER BY upper DESC LIMIT 1", listOf(owner), ::readGap).firstOrNull()
        val rows = messages("""SELECT raw FROM messages WHERE owner = ? AND confirmed = 1 AND
            (instr(raw, 'data-impo-mini-game') OR raw LIKE '%toymix.app%' OR raw LIKE '%impo.ai%fiddle%') ORDER BY sequence DESC""", listOf(owner))
        ToymixHistory.from(rows, hidden, gap)
    }

    fun deletedMessages(owner: String): Set<String> = synchronized(lock) {
        sql.query("SELECT id FROM tombstones WHERE owner = ?", listOf(key(owner))) { it.text(0)!! }.toSet()
    }

    /** This device deleted a message for everyone and the server agreed: the same tombstone sync would bring. */
    fun deleteMessage(owner: String, id: String, sequence: Int) = transaction {
        applyDeletion(key(owner), scopeOwner(key(owner)), id, sequence)
    }

    /** Applies one sync page in one transaction (contracts/message-sync.md, Versions and paging; Deletion and access changes). */
    fun apply(page: MessageSyncPage) = transaction {
        val checkpoint = checkpoint()
        val base = checkpoint.version
        val initialImport = base == 0L && !checkpoint.ready
        val existing = sql.query("SELECT owner, conversation, membership, inventory IS NOT NULL, kind FROM spaces") { row ->
            StoredSpace(row.text(0)!!, row.text(1), row.text(2), row.long(3) != 0L, row.text(4))
        }
        val incoming = page.spaces.map { it.copy(ownerId = key(it.ownerId)) }.associateBy { it.ownerId }
        for (old in existing) {
            val space = incoming[old.owner]
            val accessChanged = space == null || (old.confirmed && space.membershipId != old.membership)
            if (accessChanged || space?.conversationId != old.conversation) {
                val scopeOwner = if ((old.kind ?: space?.kind) == "personal") "" else old.owner
                if (accessChanged) queueSpacePurge(scopeOwner)
                else if (old.conversation != null) {
                    val prior = sql.query("SELECT id, sequence FROM messages WHERE owner = ?", listOf(old.owner)) { it.text(0)!! to it.long(1).toInt() }
                    for ((id, sequence) in prior) queueMessagePurge(old.owner, scopeOwner, id, sequence)
                }
                deleteSpace(old.owner)
            }
        }
        page.spaces.forEachIndexed { position, original ->
            val space = original.copy(ownerId = key(original.ownerId))
            val inventory = ProtocolJson.encodeToString(SyncSpace.serializer(), space)
            sql.execute("INSERT OR IGNORE INTO spaces (owner, conversation, membership, kind, inventory, position) VALUES (?, ?, ?, ?, ?, ?)",
                listOf(space.ownerId, space.conversationId, space.membershipId, space.kind, inventory, position))
            sql.execute("UPDATE spaces SET inventory = ?, membership = ?, kind = ?, position = ? WHERE owner = ?",
                listOf(inventory, space.membershipId, space.kind, position, space.ownerId))
        }
        for (change in page.changes) {
            val owner = key(change.ownerId)
            val space = incoming[owner] ?: continue
            if (space.conversationId != change.conversationId) continue
            val scopeOwner = if (space.personal) "" else owner
            val covered = change.gap?.beforeSequence ?: 0
            val firstSnapshot = initialImport &&
                sql.query("SELECT covered_from IS NULL FROM spaces WHERE owner = ?", listOf(owner)) { it.long(0) != 0L }.firstOrNull() == true
            if (firstSnapshot) {
                sql.execute("DELETE FROM gaps WHERE owner = ?", listOf(owner))
                sql.execute("UPDATE spaces SET covered_from = ? WHERE owner = ?", listOf(covered, owner))
            }
            for (deleted in change.deleted) applyDeletion(owner, scopeOwner, deleted.id, deleted.sequence)
            for (raw in change.messages) {
                val message = syncedMessage(raw) ?: continue
                store(owner, message, keepingCachedBody(message, raw, owner), replaceConfirmed = true)
            }
            if (firstSnapshot) sql.execute("DELETE FROM messages WHERE owner = ? AND confirmed = 0 AND sequence >= ?", listOf(owner, covered))
            sql.execute("UPDATE spaces SET active = ? WHERE owner = ?",
                listOf(ProtocolJson.encodeToString(ListSerializer(ActiveSubmission.serializer()), change.activeSubmissions), owner))
            change.gap?.let { gap ->
                val older = if (checkpoint.ready && base == 0L && gap.afterSequence == 0)
                    sql.query("SELECT sequence FROM messages WHERE owner = ? AND sequence < ? ORDER BY sequence DESC LIMIT 1",
                        listOf(owner, gap.beforeSequence)) { it.long(0).toInt() }.firstOrNull() else null
                merge(SyncGap(older ?: gap.afterSequence, gap.beforeSequence), owner)
            }
        }
        val complete = page.nextCursor == null
        sql.execute("UPDATE sync SET version = ?, cursor = ?, ready = CASE WHEN ? = 1 THEN 1 ELSE ready END WHERE id = 1",
            listOf(if (complete) page.version else base, page.nextCursor, if (complete) 1 else 0))
    }

    fun pendingFilePurges(): List<FilePurge> = synchronized(lock) {
        sql.query("SELECT scope_owner, file_id FROM delivered_purges WHERE pending = 1 ORDER BY scope_owner, file_id") { FilePurge(it.text(0)!!, it.text(1)!!) }
    }

    fun finishFilePurge(purge: FilePurge, stillReadable: Boolean) = synchronized(lock) {
        val args = listOf(purge.scopeOwner, purge.fileId)
        if (purge.fileId.isEmpty() || stillReadable) sql.execute("DELETE FROM delivered_purges WHERE scope_owner = ? AND file_id = ?", args)
        else sql.execute("UPDATE delivered_purges SET pending = 0 WHERE scope_owner = ? AND file_id = ?", args)
    }

    /** Whether a downloaded file may be kept or shown: not while its purge is pending, and after one only if a message still refers to it. */
    fun permitsDeliveredFile(scopeOwner: String, fileId: String): Boolean = synchronized(lock) {
        val scope = scopeKey(scopeOwner)
        val purges = sql.query("SELECT file_id, pending FROM delivered_purges WHERE scope_owner = ? AND file_id IN ('', ?)", listOf(scope, fileId)) {
            it.text(0)!! to (it.long(1) != 0L)
        }
        if (purges.isEmpty()) return true
        if (purges.any { (id, pending) -> id.isEmpty() || pending }) return false
        hasFileReference(scope, fileId)
    }

    fun hasFileReference(scopeOwner: String, fileId: String): Boolean = synchronized(lock) {
        val scope = scopeKey(scopeOwner)
        sql.query("""
            SELECT 1 FROM message_files f JOIN spaces s ON s.owner = f.owner
            WHERE f.file_id = ? AND (s.owner = ? OR (? = '' AND s.kind = 'personal')) LIMIT 1
            """.trimIndent(), listOf(fileId, scope, scope)) { true }.isNotEmpty()
    }

    /**
     * Main Chat as the screen shows it: with no [from], the newest [limit] rows above the newest gap (and up to [limit]
     * rows below it); with [from], every row from that sequence. Rows below [before] only.
     */
    fun history(owner: String, from: Int? = null, before: Int = Int.MAX_VALUE, limit: Int = 50, omitted: SyncGap? = null): History = synchronized(lock) {
        val id = key(owner)
        var gaps = sql.query("SELECT lower, upper FROM gaps WHERE owner = ? AND upper <= ? ORDER BY upper", listOf(id, before), ::readGap)
        val gap = gaps.lastOrNull()
        val first = from ?: gap?.beforeSequence ?: 0
        val readLimit = if (from == null) limit + 1 else -1
        fun read(lower: Int, upper: Int) = messages(
            "SELECT raw FROM messages WHERE owner = ? AND sequence < ? AND sequence >= ? ORDER BY sequence DESC LIMIT ?",
            listOf(id, upper, lower, readLimit))
        val rows = if (omitted == null || from == null) read(first, before) else {
            gaps = (gaps.filterNot { it.afterSequence >= omitted.afterSequence && it.beforeSequence <= omitted.beforeSequence } + omitted)
                .sortedBy { it.beforeSequence }
            read(maxOf(first, omitted.beforeSequence), before) + read(first, minOf(before, omitted.afterSequence + 1))
        }
        val active = sql.query("SELECT active FROM spaces WHERE owner = ? AND active IS NOT NULL", listOf(id)) { row ->
            row.text(0)?.let { runCatching { ProtocolJson.decodeFromString(ListSerializer(ActiveSubmission.serializer()), it) }.getOrNull() }
        }.firstOrNull().orEmpty()
        val visible = (if (from == null) rows.take(limit) else rows).asReversed().toMutableList()
        if (from == null && gap != null && gap.afterSequence > 0) {
            val earlier = messages("SELECT raw FROM messages WHERE owner = ? AND sequence <= ? ORDER BY sequence DESC LIMIT ?", listOf(id, gap.afterSequence, limit))
            visible.addAll(0, earlier.asReversed())
        }
        val older = sql.query("SELECT 1 FROM messages WHERE owner = ? AND sequence < ? LIMIT 1", listOf(id, visible.firstOrNull()?.sequence ?: before)) { true }.isNotEmpty()
        History(visible, active, gaps, older || gaps.isNotEmpty())
    }

    fun omittedHistory(owner: String, after: Int, before: Int, limit: Int = 50): SyncGap? = synchronized(lock) {
        val page = sql.query("SELECT sequence FROM messages WHERE owner = ? AND sequence > ? AND sequence < ? ORDER BY sequence LIMIT ?",
            listOf(key(owner), after, before, limit + 1)) { it.long(0).toInt() }
        if (limit <= 0 || page.size <= limit) null else SyncGap(page[limit - 1], before)
    }

    /** A history page read again for replies that finished without a body: fills only rows still empty with the same status. */
    fun recoverBodies(page: SyncedHistoryPage, owner: String, membership: String?) = transaction {
        val id = key(owner)
        val current = inventory().firstOrNull { it.ownerId == id }
        if (current?.conversationId != page.conversationId || current.membershipId != membership) return@transaction
        for (raw in page.messages) {
            val message = syncedMessage(raw) ?: continue
            if (message.bodyUnavailable || (!message.hasPartContent && message.text.isEmpty())) continue
            val previous = storedRaw(id, message.sequence, message.id) ?: continue
            val stored = syncedMessage(previous) ?: continue
            if (stored.status != message.status || stored.bodyUnavailable || stored.hasPartContent || stored.text.isNotEmpty()) continue
            store(id, message, mergedBody(raw, previous), replaceConfirmed = true)
        }
    }

    fun nextBodyRetry(owner: String): BodyRetry? = synchronized(lock) {
        sql.query("SELECT id, sequence, attempt, due FROM body_retries WHERE owner = ? ORDER BY due, sequence LIMIT 1", listOf(key(owner))) {
            BodyRetry(it.text(0)!!, it.long(1).toInt(), it.long(2).toInt(), it.long(3))
        }.firstOrNull()
    }

    /**
     * The answer of one body read again ([page] null when it failed): the body when it came back, else the next try
     * after 2^attempt seconds (at most 2^8). Answers whether a stored message changed.
     */
    fun applyBodyRetry(retry: BodyRetry, page: SyncedHistoryPage?, space: SyncSpace, nowSeconds: Long): Boolean = synchronized(lock) {
        var changed = false
        transaction {
            val owner = key(space.ownerId)
            val args = listOf(owner, retry.sequence, retry.id)
            if (inventory().none { it.ownerId == owner && it.conversationId == space.conversationId && it.membershipId == space.membershipId }) return@transaction
            val previous = storedRaw(owner, retry.sequence, retry.id) ?: return@transaction
            val attempt = sql.query("SELECT attempt FROM body_retries WHERE owner = ? AND sequence = ? AND id = ?", args) { it.long(0).toInt() }.firstOrNull()
            if (attempt != retry.attempt) return@transaction
            val stored = syncedMessage(previous) ?: return@transaction
            val returned = page?.takeIf { it.conversationId == space.conversationId }?.messages?.firstOrNull { raw ->
                syncedMessage(raw)?.let { it.id == retry.id && it.sequence == retry.sequence && it.status == stored.status } == true
            }
            val resolved = returned?.let(::syncedMessage)
            if (returned != null && resolved != null && !resolved.bodyRetryable) {
                val fields = previous.toMutableMap()
                for (name in listOf("body", "retryable")) {
                    val value = returned[name]
                    if (value != null) fields[name] = value else fields.remove(name)
                }
                store(owner, resolved, mergedBody(returned, JsonObject(fields)), replaceConfirmed = true)
                changed = true
            } else {
                val next = minOf(retry.attempt + 1, 8)
                sql.execute("UPDATE body_retries SET attempt = ?, due = ? WHERE owner = ? AND sequence = ? AND id = ?",
                    listOf(next, nowSeconds + (1L shl next)) + args)
            }
        }
        changed
    }

    /**
     * Merges one history page read below [gap]'s upper bound (contracts/message-sync.md, Newest messages and gaps). It
     * checks the conversation and membership, never overwrites a confirmed row or brings back a deleted one, and keeps
     * what is still missing as a smaller gap.
     */
    fun fill(gap: SyncGap, page: SyncedHistoryPage, owner: String, membership: String?, after: Int? = null) = transaction {
        val id = key(owner)
        val current = inventory().firstOrNull { it.ownerId == id }
        if (current?.conversationId != page.conversationId || current.membershipId != membership) return@transaction
        val nextBefore = page.nextBeforeSequence.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val lower = after ?: if (page.hasMore) maxOf(gap.afterSequence, nextBefore - 1) else gap.afterSequence
        val upper = if (after != null && page.hasMore) minOf(gap.beforeSequence.toLong() - 1, page.nextAfterSequence).toInt() + 1 else gap.beforeSequence
        if (after == null && page.hasMore && nextBefore >= gap.beforeSequence) return@transaction
        require(lower >= gap.afterSequence && upper - 1 > lower &&
            (after == null || !page.hasMore || page.messages.lastOrNull()?.let(::syncedMessage)?.sequence?.toLong() == page.nextAfterSequence))
        val exists = sql.query("SELECT 1 FROM gaps WHERE owner = ? AND lower = ? AND upper = ?", listOf(id, gap.afterSequence, gap.beforeSequence)) { true }
        if (exists.isEmpty()) return@transaction
        sql.execute("UPDATE spaces SET covered_from = ? WHERE owner = ? AND covered_from = ?", listOf(lower + 1, id, upper))
        for (raw in page.messages) {
            val message = syncedMessage(raw) ?: continue
            if (message.sequence <= lower || message.sequence >= upper) continue
            store(id, message, keepingCachedBody(message, raw, id), replaceConfirmed = false)
        }
        sql.execute("DELETE FROM messages WHERE owner = ? AND confirmed = 0 AND sequence >= ? AND sequence < ?", listOf(id, lower + 1, upper))
        sql.execute("DELETE FROM gaps WHERE owner = ? AND lower = ? AND upper = ?", listOf(id, gap.afterSequence, gap.beforeSequence))
        merge(SyncGap(gap.afterSequence, lower + 1), id)
        merge(SyncGap(upper - 1, gap.beforeSequence), id)
    }

    fun imported(owner: String, conversation: String): Boolean = synchronized(lock) {
        sql.query("SELECT 1 FROM migrated WHERE owner = ? AND conversation = ?", listOf(key(owner), conversation)) { true }.isNotEmpty()
    }

    /** Updates the author of matching member messages in the current membership and conversation; answers whether any changed. */
    fun updateAuthors(page: MainChatAuthorsPage, owner: String, membership: String?): Boolean = synchronized(lock) {
        val id = key(owner)
        val conversation = page.conversationId ?: return false
        if (inventory().none { it.ownerId == id && it.conversationId == conversation && it.membershipId == membership }) return false
        var changed = false
        transaction {
            for (entry in page.messages) {
                val raw = storedRaw(id, entry.sequence, entry.id) ?: continue
                if (syncedMessage(raw)?.author == entry.author) continue
                val fields = raw.toMutableMap().apply { put("author", ProtocolJson.encodeToJsonElement(MessageAuthor.serializer(), entry.author)) }
                sql.execute("UPDATE messages SET raw = ? WHERE owner = ? AND sequence = ? AND id = ?",
                    listOf(JsonObject(fields).toString(), id, entry.sequence, entry.id))
                changed = true
            }
        }
        changed
    }

    /** Access to [owner] ended on this device (a refusal before sync saw it): its rows go and its downloads are purged. */
    fun revoke(owner: String) = transaction {
        val id = key(owner)
        queueSpacePurge(scopeOwner(id))
        deleteSpace(id)
        sql.execute("DELETE FROM migrated WHERE owner = ?", listOf(id))
    }

    /**
     * Imports a space's Main Chat from the older file cache (contracts/message-sync.md, iOS migration) as unconfirmed
     * rows below what sync already covers. With [complete] the import is marked done, so it never runs again.
     */
    fun importHistory(owner: String, conversation: String, rows: List<JsonObject>, gap: SyncGap?, complete: Boolean) = transaction {
        val id = key(owner)
        if (sql.query("SELECT 1 FROM migrated WHERE owner = ? AND conversation = ?", listOf(id, conversation)) { true }.isNotEmpty()) return@transaction
        val current = sql.query("SELECT conversation FROM spaces WHERE owner = ?", listOf(id)) { it.text(0) }
        if (current.isNotEmpty() && current.first() != null && current.first() != conversation) return@transaction
        sql.execute("INSERT OR IGNORE INTO spaces (owner, conversation) VALUES (?, ?)", listOf(id, conversation))
        if (current.isNotEmpty() && current.first() == null) sql.execute("UPDATE spaces SET conversation = ? WHERE owner = ?", listOf(conversation, id))
        val covered = sql.query("SELECT covered_from FROM spaces WHERE owner = ? AND covered_from IS NOT NULL", listOf(id)) { it.long(0).toInt() }.firstOrNull()
        for (raw in rows) {
            val message = syncedMessage(raw) ?: continue
            if (covered != null && message.sequence >= covered) continue
            store(id, message, raw, replaceConfirmed = false, confirmed = false)
        }
        if (gap != null && covered == null) merge(gap, id)
        if (complete) sql.execute("INSERT OR REPLACE INTO migrated (owner, conversation) VALUES (?, ?)", listOf(id, conversation))
    }

    /** The newest row [project] accepts, read 12 at a time from the newest: the space's preview. */
    fun <T> preview(owner: String, project: (ConversationMessage) -> T?): T? = synchronized(lock) {
        val id = key(owner)
        var before = Int.MAX_VALUE
        var found: T? = null
        while (found == null) {
            val rows = messages("SELECT raw FROM messages WHERE owner = ? AND sequence < ? ORDER BY sequence DESC LIMIT 12", listOf(id, before))
            found = rows.firstNotNullOfOrNull(project)
            if (rows.size < 12) break
            before = rows.last().sequence
        }
        found
    }

    private class StoredSpace(val owner: String, val conversation: String?, val membership: String?, val confirmed: Boolean, val kind: String?)

    private fun key(owner: String) = owner.lowercase()
    private fun scopeKey(scopeOwner: String) = scopeOwner.lowercase()

    private fun scopeOwner(owner: String): String =
        if (sql.query("SELECT kind FROM spaces WHERE owner = ?", listOf(owner)) { it.text(0) }.firstOrNull() == "personal") "" else owner

    private fun deleteSpace(owner: String) {
        sql.execute("DELETE FROM message_files WHERE owner = ?", listOf(owner))
        sql.execute("DELETE FROM body_retries WHERE owner = ?", listOf(owner))
        sql.execute("DELETE FROM messages WHERE owner = ?", listOf(owner))
        sql.execute("DELETE FROM gaps WHERE owner = ?", listOf(owner))
        sql.execute("DELETE FROM tombstones WHERE owner = ?", listOf(owner))
        sql.execute("DELETE FROM spaces WHERE owner = ?", listOf(owner))
    }

    private fun applyDeletion(owner: String, scopeOwner: String, id: String, sequence: Int) {
        queueMessagePurge(owner, scopeOwner, id, sequence)
        sql.execute("INSERT OR REPLACE INTO tombstones (owner, sequence, id) VALUES (?, ?, ?)", listOf(owner, sequence, id))
        removeMessage(owner, sequence, id)
    }

    private fun removeMessage(owner: String, sequence: Int, id: String) {
        val args = listOf(owner, sequence, id)
        if (sql.query("SELECT 1 FROM messages WHERE owner = ? AND sequence = ? AND id = ?", args) { true }.isEmpty()) return
        sql.execute("DELETE FROM message_files WHERE owner = ? AND sequence = ?", listOf(owner, sequence))
        sql.execute("DELETE FROM body_retries WHERE owner = ? AND sequence = ?", listOf(owner, sequence))
        sql.execute("DELETE FROM messages WHERE owner = ? AND sequence = ? AND id = ?", args)
    }

    private fun queueSpacePurge(scopeOwner: String) {
        sql.execute("DELETE FROM delivered_purges WHERE scope_owner = ?", listOf(scopeOwner))
        sql.execute("INSERT OR REPLACE INTO delivered_purges (scope_owner, file_id, pending) VALUES (?, '', 1)", listOf(scopeOwner))
    }

    private fun queueMessagePurge(owner: String, scopeOwner: String, id: String, sequence: Int) {
        val files = sql.query("SELECT f.file_id FROM message_files f JOIN messages m ON m.owner = f.owner AND m.sequence = f.sequence WHERE m.owner = ? AND m.sequence = ? AND m.id = ?",
            listOf(owner, sequence, id)) { it.text(0)!! }
        for (fileId in files.toSet()) if (fileId.isNotEmpty())
            sql.execute("INSERT OR REPLACE INTO delivered_purges (scope_owner, file_id, pending) VALUES (?, ?, 1)", listOf(scopeOwner, fileId))
    }

    private fun keepingCachedBody(message: ConversationMessage, raw: JsonObject, owner: String): JsonObject {
        if (!message.bodyUnavailable && (message.text.isNotEmpty() || message.hasPartContent)) return raw
        val previous = storedRaw(owner, message.sequence, message.id) ?: return raw
        return mergedBody(previous, raw)
    }

    private fun storedRaw(owner: String, sequence: Int, id: String): JsonObject? =
        sql.query("SELECT raw FROM messages WHERE owner = ? AND sequence = ? AND id = ?", listOf(owner, sequence, id)) { it.text(0) }.firstOrNull()
            ?.let { runCatching { ProtocolJson.parseToJsonElement(it).jsonObject }.getOrNull() }

    private fun messages(query: String, args: List<Any?>): List<ConversationMessage> =
        sql.query(query, args) { it.text(0) }.mapNotNull { text ->
            text?.let { runCatching { ProtocolJson.parseToJsonElement(it).jsonObject }.getOrNull() }?.let(::syncedMessage)
        }

    /**
     * Saves one row unless a tombstone names it. An existing row at the same sequence is replaced only when
     * [replaceConfirmed] or it is still unconfirmed. Answers whether the row was written.
     */
    private fun store(owner: String, message: ConversationMessage, raw: JsonObject, replaceConfirmed: Boolean, confirmed: Boolean = true): Boolean {
        val tombstoned = sql.query("SELECT 1 FROM tombstones WHERE owner = ? AND sequence = ? AND id = ?", listOf(owner, message.sequence, message.id)) { true }
        if (tombstoned.isNotEmpty()) return false
        val existing = sql.query("SELECT confirmed FROM messages WHERE owner = ? AND sequence = ?", listOf(owner, message.sequence)) { it.long(0) != 0L }.firstOrNull()
        if (existing != null && !replaceConfirmed && existing) return false
        val others = sql.query("SELECT sequence FROM messages WHERE owner = ? AND id = ? AND sequence <> ?", listOf(owner, message.id, message.sequence)) { it.long(0).toInt() }
        for (sequence in others) removeMessage(owner, sequence, message.id)
        val text = raw.toString()
        if (existing == null) sql.execute("INSERT INTO messages (owner, sequence, id, raw, confirmed) VALUES (?, ?, ?, ?, ?)",
            listOf(owner, message.sequence, message.id, text, if (confirmed) 1 else 0))
        else sql.execute("UPDATE messages SET id = ?, raw = ?, confirmed = ? WHERE owner = ? AND sequence = ?",
            listOf(message.id, text, if (confirmed) 1 else 0, owner, message.sequence))
        sql.execute("DELETE FROM message_files WHERE owner = ? AND sequence = ?", listOf(owner, message.sequence))
        for (fileId in message.referencedFiles()) sql.execute("INSERT OR IGNORE INTO message_files (owner, sequence, file_id) VALUES (?, ?, ?)",
            listOf(owner, message.sequence, fileId))
        val key = listOf(owner, message.sequence)
        if (message.bodyRetryable) {
            val retrying = sql.query("SELECT id FROM body_retries WHERE owner = ? AND sequence = ?", key) { it.text(0) }
            if (retrying.isEmpty()) sql.execute("INSERT INTO body_retries (owner, sequence, id, attempt, due) VALUES (?, ?, ?, 0, 0)", key + message.id)
            else if (retrying.first() != message.id) sql.execute("UPDATE body_retries SET id = ?, attempt = 0, due = 0 WHERE owner = ? AND sequence = ?", listOf(message.id) + key)
        } else sql.execute("DELETE FROM body_retries WHERE owner = ? AND sequence = ?", key)
        return true
    }

    private fun merge(gap: SyncGap, owner: String) {
        if (gap.afterSequence < 0 || gap.beforeSequence - gap.afterSequence <= 1) return
        val bounds = listOf(owner, gap.beforeSequence, gap.afterSequence)
        val intersections = sql.query("SELECT lower, upper FROM gaps WHERE owner = ? AND lower < ? AND upper > ?", bounds, ::readGap)
        val lower = minOf(gap.afterSequence, intersections.minOfOrNull { it.afterSequence } ?: gap.afterSequence)
        val upper = maxOf(gap.beforeSequence, intersections.maxOfOrNull { it.beforeSequence } ?: gap.beforeSequence)
        sql.execute("DELETE FROM gaps WHERE owner = ? AND lower < ? AND upper > ?", bounds)
        sql.execute("INSERT OR REPLACE INTO gaps (owner, lower, upper) VALUES (?, ?, ?)", listOf(owner, lower, upper))
    }

    private fun readGap(row: SqlRow) = SyncGap(row.long(0).toInt(), row.long(1).toInt())

    private fun <T> transaction(body: () -> T): T = synchronized(lock) {
        sql.begin()
        val result = try { body() } catch (error: Throwable) { runCatching { sql.rollback() }; throw error }
        sql.commit()
        result
    }

    private companion object {
        val SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS sync (id INTEGER PRIMARY KEY CHECK(id = 1), version INTEGER NOT NULL, cursor TEXT, ready INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS spaces (owner TEXT PRIMARY KEY, conversation TEXT, membership TEXT, kind TEXT, inventory TEXT, active TEXT, position INTEGER, covered_from INTEGER)",
            """CREATE TABLE IF NOT EXISTS messages (owner TEXT NOT NULL, sequence INTEGER NOT NULL, id TEXT NOT NULL, raw TEXT NOT NULL,
                confirmed INTEGER NOT NULL, PRIMARY KEY(owner, sequence), UNIQUE(owner, id))""",
            "CREATE TABLE IF NOT EXISTS message_files (owner TEXT NOT NULL, sequence INTEGER NOT NULL, file_id TEXT NOT NULL, PRIMARY KEY(owner, sequence, file_id))",
            "CREATE INDEX IF NOT EXISTS message_files_file ON message_files(file_id, owner)",
            "CREATE TABLE IF NOT EXISTS gaps (owner TEXT NOT NULL, lower INTEGER NOT NULL, upper INTEGER NOT NULL, PRIMARY KEY(owner, upper), CHECK(lower < upper))",
            "CREATE TABLE IF NOT EXISTS tombstones (owner TEXT NOT NULL, sequence INTEGER NOT NULL, id TEXT NOT NULL, PRIMARY KEY(owner, sequence))",
            "CREATE TABLE IF NOT EXISTS migrated (owner TEXT PRIMARY KEY, conversation TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS body_retries (owner TEXT NOT NULL, sequence INTEGER NOT NULL, id TEXT NOT NULL, attempt INTEGER NOT NULL, due INTEGER NOT NULL, PRIMARY KEY(owner, sequence))",
            "CREATE INDEX IF NOT EXISTS body_retries_due ON body_retries(owner, due, sequence)",
            "CREATE TABLE IF NOT EXISTS delivered_purges (scope_owner TEXT NOT NULL, file_id TEXT NOT NULL, pending INTEGER NOT NULL, PRIMARY KEY(scope_owner, file_id))",
        )
    }
}
