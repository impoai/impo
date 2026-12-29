package ai.impo.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Below this many messages the chat scrolls fine; older ones load on demand. */
const val CONVERSATION_PAGE_SIZE = 10
val TERMINAL_MESSAGE_STATUSES = setOf("completed", "failed", "cancelled")
private fun ConversationMessage.historyMetadata(read: ConversationMessage): ConversationMessage {
    val sameUserMessage = role == "user" && read.role == "user" && id == read.id
    return copy(author = read.author, clientMessageId = clientMessageId ?: read.clientMessageId?.takeIf { sameUserMessage },
        addressedTo = addressedTo ?: read.addressedTo?.takeIf { sameUserMessage })
}

/** A finished message with content. An empty finished reply was not hydrated and may fill in later. */
fun ConversationMessage.isStorable(): Boolean =
    status in TERMINAL_MESSAGE_STATUSES && (role == "user" || text.isNotEmpty() || parts.isNotEmpty())

/**
 * Finished messages of one conversation kept on this device, so the chat opens
 * from local storage and only the newest stored page and new messages are fetched.
 * See `contracts/conversation-cache.md`. A stored message's content is never
 * rewritten; its `author` follows later reads (a rename, a deleted account).
 */
interface ConversationCache {
    suspend fun conversationId(): String?
    suspend fun setConversationId(id: String)
    suspend fun title(): String?
    suspend fun setTitle(title: String?)
    suspend fun newestSequence(): Int?
    /** The newest `limit` messages, oldest first. */
    suspend fun latest(limit: Int = CONVERSATION_PAGE_SIZE): List<ConversationMessage>
    /** Up to `limit` messages below `sequence`, oldest first. */
    suspend fun before(sequence: Int, limit: Int = CONVERSATION_PAGE_SIZE): List<ConversationMessage>
    suspend fun store(messages: List<ConversationMessage>)
    suspend fun remove(messages: Map<String, Int>)
    suspend fun reachedStart(): Boolean
    suspend fun setReachedStart(value: Boolean)
    /**
     * The last read of the server's history answered with no message at all, nothing older and nothing running. Only
     * then is an empty cache a known-empty conversation: one whose messages were all unfinished stores nothing either.
     */
    suspend fun knownEmpty(): Boolean
    suspend fun setKnownEmpty(value: Boolean)
    /** Drops this conversation; the next read starts from the server again. */
    suspend fun reset()
}
/** Opens the cache of one account's conversation; `taskId == null` is Main Chat. */
interface ConversationCacheStore {
    fun open(accountId: String, taskId: String?): ConversationCache
    suspend fun deleteAccount(accountId: String)
    suspend fun removeAll()
    /**
     * Settings → Storage → Reset chat storage (contracts/settings.md, Storage): every stored conversation leaves in one
     * step and a cache opened before it never writes again. Answers where the old files went, for the caller to delete
     * in the background, or null when nothing is left to delete.
     */
    suspend fun discard(): File? { removeAll(); return null }
}

/**
 * Mirrors the iOS layout: `<account hash>/<conversation hash>/messages/<zero-padded sequence>.json`,
 * plus `conversation`, `title`, `start` and (Android) `empty` marker files. Files contain message content, never tokens;
 * the app supplies its private files directory.
 */
class FileConversationCacheStore(private val directory: File) : ConversationCacheStore {
    private val lock = Mutex()
    @Volatile private var generation = 0
    private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun accountDirectory(accountId: String) = File(directory, hash(accountId))
    override fun open(accountId: String, taskId: String?): ConversationCache {
        val opened = generation
        return FileConversationCache(File(accountDirectory(accountId), hash(taskId ?: "main")), lock) { opened == generation }
    }
    /** Moves the stored conversations beside [directory] under the lock, so a write that waited for it finds its cache closed. */
    override suspend fun discard(): File? = lock.withLock { withContext(Dispatchers.IO) {
        generation++
        if (!directory.exists()) return@withContext null
        val aside = File(directory.parentFile, "${directory.name}$DISCARDED${java.util.UUID.randomUUID()}")
        if (directory.renameTo(aside)) return@withContext aside
        if (!directory.deleteRecursively()) throw java.io.IOException("Could not reset stored conversations")
        null
    } }
    /** Deletes what an earlier [discard] moved aside and an app that stopped too early left behind. */
    suspend fun removeDiscarded() = withContext(Dispatchers.IO) {
        directory.parentFile?.listFiles { file -> file.name.startsWith(directory.name + DISCARDED) }.orEmpty().forEach { it.deleteRecursively() }
    }
    override suspend fun deleteAccount(accountId: String) = lock.withLock { withContext(Dispatchers.IO) {
        if (accountDirectory(accountId).exists() && !accountDirectory(accountId).deleteRecursively()) throw java.io.IOException("Could not remove this account's stored conversations")
    } }
    override suspend fun removeAll() = lock.withLock { withContext(Dispatchers.IO) {
        if (directory.exists() && !directory.deleteRecursively()) throw java.io.IOException("Could not remove stored conversations")
    } }
    private companion object { const val DISCARDED = ".discarded-" }
}
private class FileConversationCache(private val root: File, private val lock: Mutex, private val current: () -> Boolean) : ConversationCache {
    private val messages = File(root, "messages")
    private fun file(sequence: Int) = File(messages, "%012d.json".format(sequence))
    private fun sequences(): List<Int> = messages.list().orEmpty().mapNotNull { name -> name.removeSuffix(".json").takeIf { it != name }?.toIntOrNull() }.sorted()
    private fun read(sequence: Int): ConversationMessage? = runCatching {
        ProtocolJson.decodeFromString<ConversationMessage>(file(sequence).readText(Charsets.UTF_8))
            .takeIf { it.sequence == sequence && it.isStorable() }
    }.getOrNull()
    private fun readNewest(selected: List<Int>, limit: Int) = selected.asReversed().asSequence()
        .mapNotNull(::read).take(limit).toList().asReversed()
    private fun marker(name: String) = File(root, name)
    private suspend fun <T> io(block: () -> T): T = lock.withLock { withContext(Dispatchers.IO) {
        if (!current()) throw java.io.IOException("Stored conversations were reset")
        block()
    } }
    private fun write(target: File, content: String) {
        root.mkdirs()
        val temporary = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(temporary).use { it.write(content.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
    override suspend fun conversationId() = io { marker("conversation").takeIf { it.exists() }?.readText(Charsets.UTF_8) }
    override suspend fun setConversationId(id: String) = io { write(marker("conversation"), id) }
    override suspend fun title() = io { marker("title").takeIf { it.exists() }?.readText(Charsets.UTF_8) }
    override suspend fun setTitle(title: String?) = io { if (title == null) marker("title").delete() else write(marker("title"), title); Unit }
    // An undecodable file cannot advance the server cursor: doing so can hide all cold-start history.
    override suspend fun newestSequence() = io { readNewest(sequences(), 1).lastOrNull()?.sequence }
    override suspend fun latest(limit: Int) = io { readNewest(sequences(), limit) }
    override suspend fun before(sequence: Int, limit: Int) = io { readNewest(sequences().filter { it < sequence }, limit) }
    override suspend fun store(messages: List<ConversationMessage>) = io {
        this.messages.mkdirs()
        for (message in messages) {
            if (!message.isStorable()) continue
            val target = file(message.sequence)
            val stored = read(message.sequence)
            if (stored != null) { val enriched = stored.historyMetadata(message); if (enriched != stored) write(target, ProtocolJson.encodeToString(enriched)); continue }
            write(target, ProtocolJson.encodeToString(message))
        }
    }
    override suspend fun remove(messages: Map<String, Int>) = io {
        for ((id, sequence) in messages) if (read(sequence)?.id == id) file(sequence).delete()
    }
    override suspend fun reachedStart() = io { marker("start").exists() }
    override suspend fun setReachedStart(value: Boolean) = io { if (value) { root.mkdirs(); marker("start").createNewFile() } else marker("start").delete(); Unit }
    override suspend fun knownEmpty() = io { marker("empty").exists() }
    override suspend fun setKnownEmpty(value: Boolean) = io { if (value) { root.mkdirs(); marker("empty").createNewFile() } else marker("empty").delete(); Unit }
    override suspend fun reset() = io { if (root.exists() && !root.deleteRecursively()) throw java.io.IOException("Could not reset the stored conversation"); Unit }
}

/** Disk caching is optional; successful server reads must still render if local storage fails. */
internal class RecoverableConversationCache(private val disk: ConversationCache) : ConversationCache {
    private val memory = MemoryConversationCache()
    private var diskAvailable = true
    private suspend fun <T> read(fromDisk: suspend () -> T, fromMemory: suspend () -> T): T {
        if (diskAvailable) try { return fromDisk() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { diskAvailable = false }
        return fromMemory()
    }
    private suspend fun write(toDisk: suspend () -> Unit) {
        if (diskAvailable) try { toDisk() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { diskAvailable = false }
    }
    override suspend fun conversationId() = read({ disk.conversationId().also { it?.let { id -> memory.setConversationId(id) } } }, memory::conversationId)
    override suspend fun setConversationId(id: String) { memory.setConversationId(id); write { disk.setConversationId(id) } }
    override suspend fun title() = read({ disk.title().also { memory.setTitle(it) } }, memory::title)
    override suspend fun setTitle(title: String?) { memory.setTitle(title); write { disk.setTitle(title) } }
    override suspend fun newestSequence() = read(disk::newestSequence, memory::newestSequence)
    override suspend fun latest(limit: Int) = read({ disk.latest(limit).also { memory.store(it) } }, { memory.latest(limit) })
    override suspend fun before(sequence: Int, limit: Int) = read({ disk.before(sequence, limit).also { memory.store(it) } }, { memory.before(sequence, limit) })
    private val removed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    override suspend fun store(messages: List<ConversationMessage>) {
        val kept = if (removed.isEmpty()) messages else messages.filter { it.id !in removed }
        memory.store(kept); write { disk.store(kept) }
    }
    override suspend fun remove(messages: Map<String, Int>) { removed += messages.keys; memory.remove(messages); write { disk.remove(messages) } }
    override suspend fun reachedStart() = read({ disk.reachedStart().also { memory.setReachedStart(it) } }, memory::reachedStart)
    override suspend fun setReachedStart(value: Boolean) { memory.setReachedStart(value); write { disk.setReachedStart(value) } }
    override suspend fun knownEmpty() = read({ disk.knownEmpty().also { memory.setKnownEmpty(it) } }, memory::knownEmpty)
    override suspend fun setKnownEmpty(value: Boolean) { memory.setKnownEmpty(value); write { disk.setKnownEmpty(value) } }
    override suspend fun reset() { memory.reset(); write { disk.reset() } }
}

/** In-memory store for tests. */
class MemoryConversationCacheStore : ConversationCacheStore {
    private val caches = mutableMapOf<Pair<String, String?>, MemoryConversationCache>()
    override fun open(accountId: String, taskId: String?): ConversationCache = synchronized(caches) { caches.getOrPut(accountId to taskId) { MemoryConversationCache() } }
    override suspend fun deleteAccount(accountId: String) { synchronized(caches) { caches.keys.filter { it.first == accountId }.forEach { caches.remove(it) } } }
    override suspend fun removeAll() { synchronized(caches) { caches.clear() } }
}
class MemoryConversationCache : ConversationCache {
    private val messages = sortedMapOf<Int, ConversationMessage>()
    private var conversationId: String? = null
    private var title: String? = null
    private var reachedStart = false
    private var knownEmpty = false
    override suspend fun conversationId() = synchronized(messages) { conversationId }
    override suspend fun setConversationId(id: String) { synchronized(messages) { conversationId = id } }
    override suspend fun title() = synchronized(messages) { title }
    override suspend fun setTitle(title: String?) { synchronized(messages) { this.title = title } }
    override suspend fun newestSequence() = synchronized(messages) { messages.keys.lastOrNull() }
    override suspend fun latest(limit: Int) = synchronized(messages) { messages.values.toList().takeLast(limit) }
    override suspend fun before(sequence: Int, limit: Int) = synchronized(messages) { messages.headMap(sequence).values.toList().takeLast(limit) }
    override suspend fun store(messages: List<ConversationMessage>) { synchronized(this.messages) {
        for (message in messages) if (message.isStorable()) {
            val stored = this.messages[message.sequence]
            if (stored == null) this.messages[message.sequence] = message
            else this.messages[message.sequence] = stored.historyMetadata(message)
        }
    } }
    override suspend fun remove(messages: Map<String, Int>) { synchronized(this.messages) { this.messages.values.removeAll { it.id in messages } } }
    override suspend fun reachedStart() = synchronized(messages) { reachedStart }
    override suspend fun setReachedStart(value: Boolean) { synchronized(messages) { reachedStart = value } }
    override suspend fun knownEmpty() = synchronized(messages) { knownEmpty }
    override suspend fun setKnownEmpty(value: Boolean) { synchronized(messages) { knownEmpty = value } }
    override suspend fun reset() { synchronized(messages) { messages.clear(); conversationId = null; title = null; reachedStart = false; knownEmpty = false } }
}
