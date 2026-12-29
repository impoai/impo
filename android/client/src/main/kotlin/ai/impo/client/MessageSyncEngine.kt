package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/**
 * What the screens read from message sync. [syncStartedAt] (milliseconds of [MessageSyncEngine]'s clock) is set while
 * a batch runs; [ready] once one batch completed on this device; [unsupported] when the server has no message sync,
 * so Main Chat keeps reading history as before. [revision] grows with every committed change.
 */
data class MessageSyncState(
    val syncStartedAt: Long? = null,
    val ready: Boolean = false,
    val version: Long = 0,
    val unsupported: Boolean = false,
    val inventory: List<SyncSpace> = emptyList(),
    val revision: Int = 0,
    val failure: Throwable? = null,
    val catchUpStartedAt: Long? = null,
) {
    val syncing: Boolean get() = syncStartedAt != null
    val personal: SyncSpace? get() = inventory.firstOrNull { it.personal }
    /** The space of [ownerId], or Personal for null. */
    fun space(ownerId: String?): SyncSpace? = if (ownerId == null) personal else inventory.firstOrNull { it.ownerId.equals(ownerId, ignoreCase = true) }
}

object MessageSyncCatchUp {
    private const val STALE_AFTER_MS = 5 * 60_000L

    fun needed(now: Long, lastSuccessAt: Long?, afterFailureOrOffline: Boolean): Boolean =
        afterFailureOrOffline || lastSuccessAt == null || now - lastSuccessAt >= STALE_AFTER_MS
}

/** The older file cache of one space's Main Chat (`ConversationCacheStore`), for the import into the store. */
data class LegacyMainChat(val conversationId: String, val messages: List<ConversationMessage>, val reachedStart: Boolean)

/** Where the older Main Chat caches live; [remove] runs only once the store has the space's messages. */
interface LegacyMainChats {
    /** The newest [limit] messages of the space's older cache (all with null), or null when there is none. */
    suspend fun snapshot(ownerId: String?, limit: Int?): LegacyMainChat?
    suspend fun remove(ownerId: String?)
}

/** Downloaded Main Chat files of the account, by space ([scopeOwner] empty for Personal) and file id. */
interface SyncedFiles {
    /** Removes one file, or with an empty file id every file of the space. */
    fun purge(purge: MessageSyncDatabase.FilePurge)
    /** After a complete inventory: removes the folders of spaces no longer listed. */
    fun sweep(keeping: List<SyncSpace>)
}

/**
 * Message sync for one account (contracts/message-sync.md), the Android copy of iOS `MainChatSyncEngine`. It pages
 * `GET /sync` into [database], fills gaps, reads unavailable bodies again and keeps downloaded files in step. [client]
 * is the account's Personal connection. Create one per signed-in account and [close] it on sign-out or a switch.
 */
class MessageSyncEngine(
    private val database: MessageSyncDatabase,
    private val client: ImpoClient,
    scope: CoroutineScope,
    private val legacy: LegacyMainChats? = null,
    private val files: SyncedFiles? = null,
    private val usage: () -> Boolean = { false },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val engineScope = CoroutineScope(scope.coroutineContext + job + Dispatchers.IO)
    private val mutableState = MutableStateFlow(MessageSyncState())
    val state: StateFlow<MessageSyncState> = mutableState.asStateFlow()
    private val changes = MutableSharedFlow<Set<String>>(extraBufferCapacity = 64)
    /** The owners whose Main Chat or inventory entry changed in a committed step. */
    val applied: SharedFlow<Set<String>> = changes.asSharedFlow()
    /** Before each page is applied, with its inventory: a chance to import those spaces' older caches. */
    @Volatile var willApply: ((List<SyncSpace>) -> Unit)? = null

    private val guard = Any()
    private var task: Job? = null
    private var run = 0
    private var followUp = false
    private var closed = false
    private var lastSuccessAt: Long? = null
    private var needsCatchUp = false
    private var accessRevision = 0
    private var sweptFiles = false
    private val bodyRuns = mutableMapOf<String, Job>()
    private val migrations = mutableMapOf<String, Job>()
    private val legacyOwners = mutableMapOf<String, String?>()
    private val fileEpochs = mutableMapOf<String, Int>()
    private val revokedFileScopes = mutableSetOf<String>()
    /**
     * Older caches are removed only when Main Chat reads the store; until then they keep serving it. Set, a space
     * that leaves the inventory also loses its older cache.
     */
    @Volatile var removesLegacy = false

    init {
        val opened = runCatching { database.inventory() to database.checkpoint() }
        opened.onSuccess { (inventory, checkpoint) ->
            mutableState.value = MessageSyncState(ready = checkpoint.ready, version = checkpoint.version, inventory = inventory)
        }.onFailure { failure -> mutableState.value = MessageSyncState(failure = failure) }
        engineScope.launch { purgeDeliveredFiles() }
    }

    /** Stops every run and closes the database; the caller deletes its files on sign-out. */
    fun close() {
        synchronized(guard) { closed = true; task = null; followUp = false }
        job.cancel()
        runCatching { database.close() }
    }

    /** Stops a running batch; the next [synchronize] starts from the last committed page. */
    fun interrupt() {
        val previous = synchronized(guard) {
            followUp = false
            run++
            needsCatchUp = needsCatchUp || mutableState.value.catchUpStartedAt != null
            mutableState.update { it.copy(syncStartedAt = null, catchUpStartedAt = null) }
            task.also { task = null }
        }
        previous?.cancel()
    }

    fun wentOffline() = synchronized(guard) { needsCatchUp = true }

    /**
     * Runs a batch now, or with [followUpIfRunning] once more after the running one: a wake-up (launch, foreground,
     * `messageSync`, a `readState` notice, push) during a batch asks for another (contracts/message-sync.md).
     */
    fun synchronize(followUpIfRunning: Boolean = false): Job? = synchronized(guard) {
        if (closed || mutableState.value.unsupported) return null
        scheduleBodyRetries()
        task?.let { running ->
            if (followUpIfRunning) followUp = true
            return running
        }
        val identity = ++run
        startBatch()
        val operation = engineScope.launch {
            try {
                var next = true
                while (next) {
                    coroutineContext.ensureActive()
                    synchronized(guard) { followUp = false }
                    try {
                        pull(identity)
                        synchronized(guard) { if (!closed && run == identity) lastSuccessAt = clock() }
                    }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) {
                        val unsupported = synchronized(guard) {
                            if (closed || run != identity) return@launch
                            needsCatchUp = true
                            val unsupported = !mutableState.value.ready && failure is ApiException &&
                                (failure.statusCode == 404 || failure.code == "session_required")
                            mutableState.update { it.copy(failure = failure, unsupported = it.unsupported || unsupported) }
                            unsupported
                        }
                        if (unsupported) break
                    }
                    next = synchronized(guard) {
                        (followUp && run == identity).also { if (it) startBatch() }
                    }
                }
            } finally {
                synchronized(guard) {
                    if (run == identity) {
                        task = null
                        mutableState.update { it.copy(syncStartedAt = null, catchUpStartedAt = null) }
                    }
                }
            }
        }
        task = operation
        operation
    }

    private fun startBatch() {
        val startedAt = clock()
        val catchUp = MessageSyncCatchUp.needed(startedAt, lastSuccessAt, needsCatchUp)
        needsCatchUp = false
        mutableState.update { it.copy(syncStartedAt = startedAt, catchUpStartedAt = startedAt.takeIf { catchUp }, failure = null) }
    }

    /** Loads one gap's history (contracts/message-sync.md, Newest messages and gaps); keeps the gap on failure. */
    suspend fun fill(ownerId: String, gap: SyncGap, after: Int? = null) {
        val owner = ownerId.lowercase()
        val space = checkNotNull(mutableState.value.inventory.firstOrNull { it.ownerId == owner })
        val identity = synchronized(guard) { accessRevision }
        val delays = mutableListOf(250L, 1_000L)
        var page: SyncedHistoryPage
        while (true) {
            try {
                val api = client.forOwner(space.requestOwner)
                page = if (after != null) api.syncedHistoryAfter(after, 50) else api.syncedHistoryBefore(gap.beforeSequence.toLong(), 50, usage())
                break
            }
            catch (error: ApiException) {
                if (error.statusCode != 503 || !error.retryable || delays.isEmpty()) throw error
                wait(delays.removeAt(0))
            }
        }
        coroutineContext.ensureActive()
        if (synchronized(guard) { closed || accessRevision != identity }) throw CancellationException("Access changed")
        check(page.conversationId == space.conversationId)
        database.fill(gap, page, owner, space.membershipId, after)
        committed(setOf(owner))
        synchronized(guard) { scheduleBodyRetries() }
    }

    /** Reads the current author of the member messages of a Group page this device shows, and keeps them. */
    suspend fun refreshAuthors(ownerId: String, messages: List<ConversationMessage>) {
        val owner = ownerId.lowercase()
        val space = mutableState.value.inventory.firstOrNull { it.ownerId == owner && !it.personal } ?: return
        val sequences = messages.filter { it.role == "user" && it.author?.kind != "gadget" && it.sequence > 0 }.map { it.sequence }.takeLast(100)
        if (sequences.isEmpty()) return
        val page = try { client.forOwner(space.requestOwner).mainChatAuthors(sequences) }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return }
        if (synchronized(guard) { closed } || page.conversationId != space.conversationId) return
        if (database.updateAuthors(page, owner, space.membershipId)) committed(setOf(owner))
    }

    /** Reads again the page after [after] for finished replies that arrived without a body. */
    suspend fun recoverBodies(ownerId: String, after: Int) {
        val owner = ownerId.lowercase()
        val space = mutableState.value.inventory.firstOrNull { it.ownerId == owner } ?: return
        val page = client.forOwner(space.requestOwner).syncedHistoryAfter(after.coerceAtLeast(0), 50)
        coroutineContext.ensureActive()
        if (synchronized(guard) { closed }) throw CancellationException("Closed")
        database.recoverBodies(page, owner, space.membershipId)
        committed(setOf(owner))
    }

    /** This device deleted a message for everyone and the server agreed: the store forgets it as sync would. */
    fun noteMessageDeletion(space: SyncSpace, id: String, sequence: Int) {
        val owner = space.ownerId.lowercase()
        val current = mutableState.value.inventory.any { it.ownerId == owner && it.membershipId == space.membershipId && it.conversationId == space.conversationId }
        if (!current) throw CancellationException("Space changed")
        database.deleteMessage(owner, id, sequence)
        purgeDeliveredFiles()
        committed(setOf(owner))
    }

    /** Access to a Group ended on this device before sync saw it: its rows, gaps and downloads leave at once. */
    fun revoke(ownerId: String) {
        val owner = ownerId.lowercase()
        synchronized(guard) {
            accessRevision++
            bodyRuns.remove(owner)?.cancel()
            migrations.remove(owner)?.cancel()
            legacyOwners.remove(owner)
            fileEpochs[owner] = (fileEpochs[owner] ?: 0) + 1
            revokedFileScopes += owner
        }
        runCatching { database.revoke(owner) }
        purgeDeliveredFiles()
        mutableState.update { state -> state.copy(inventory = state.inventory.filterNot { it.ownerId == owner }, revision = state.revision + 1) }
        changes.tryEmit(setOf(owner))
    }

    /** Changes whenever a space's files are purged; a download started before must not be kept. */
    fun fileEpoch(ownerId: String): Int = synchronized(guard) { fileEpochs[ownerId.lowercase()] ?: 0 }

    /** Whether a download of [fileId] in [scopeOwner]'s space (empty for Personal) may be kept and shown. */
    fun permitsDeliveredFile(scopeOwner: String, fileId: String): Boolean {
        val scope = scopeOwner.lowercase()
        val state = mutableState.value
        if (synchronized(guard) { scope in revokedFileScopes }) return false
        if (state.ready && scope.isNotEmpty() && state.inventory.none { it.ownerId == scope }) return false
        return runCatching { database.permitsDeliveredFile(scope, fileId) }.getOrDefault(false)
    }

    /** The window of [ownerId]'s Main Chat from the store; see [MessageSyncDatabase.history]. */
    fun toymix(space: SyncSpace, hidden: Set<String>) = database.toymix(space, hidden)

    fun history(ownerId: String, from: Int? = null, before: Int = Int.MAX_VALUE, limit: Int = 50, omitted: SyncGap? = null) =
        database.history(ownerId, from, before, limit, omitted)

    fun omittedHistory(ownerId: String, after: Int, before: Int) = database.omittedHistory(ownerId, after, before)

    fun deletedMessages(ownerId: String): Set<String> = runCatching { database.deletedMessages(ownerId) }.getOrDefault(emptySet())

    fun conversation(ownerId: String): String? = runCatching { database.conversation(ownerId) }.getOrNull()

    fun <T> preview(ownerId: String, project: (ConversationMessage) -> T?): T? = runCatching { database.preview(ownerId, project) }.getOrNull()

    /**
     * Imports [ownerId]'s older cache (contracts/message-sync.md, iOS migration): the newest 50 at once when [seed] and
     * sync has not completed yet, then the whole cache. [personal] says whether it is the Personal space.
     */
    fun migrate(ownerId: String, personal: Boolean, seed: Boolean = false) {
        val owner = ownerId.lowercase()
        val source = legacy ?: return
        val requestOwner = if (personal) null else owner
        synchronized(guard) {
            if (closed || mutableState.value.unsupported || migrations.containsKey(owner)) return
            legacyOwners[owner] = requestOwner
            migrations[owner] = engineScope.launch {
                try {
                    val newest = source.snapshot(requestOwner, if (seed) 50 else 1) ?: return@launch
                    if (database.imported(owner, newest.conversationId)) { removeMigratedFiles(); return@launch }
                    if (seed && !mutableState.value.ready) {
                        database.importHistory(owner, newest.conversationId, newest.encoded(), newest.gap(), complete = false)
                        committed(setOf(owner))
                    }
                    val whole = source.snapshot(requestOwner, null) ?: return@launch
                    val state = mutableState.value
                    val listed = (!state.ready && state.inventory.isEmpty()) ||
                        state.inventory.any { it.ownerId == owner && it.conversationId == whole.conversationId }
                    if (!listed) return@launch
                    database.importHistory(owner, whole.conversationId, whole.encoded(), whole.gap(), complete = true)
                    committed(setOf(owner))
                    removeMigratedFiles()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { mutableState.update { it.copy(failure = failure) } }
                finally { synchronized(guard) { if (migrations[owner] === coroutineContext[Job]) migrations.remove(owner) } }
            }
        }
    }

    private fun LegacyMainChat.encoded() = messages.filter { it.sequence > 0 && it.isStorable() }
        .map { ProtocolJson.encodeToJsonElement(ConversationMessage.serializer(), it) as kotlinx.serialization.json.JsonObject }
    private fun LegacyMainChat.gap(): SyncGap? {
        val oldest = messages.filter { it.sequence > 0 }.minOfOrNull { it.sequence } ?: return null
        return if (!reachedStart && oldest > 1) SyncGap(0, oldest) else null
    }

    private fun current(identity: Int) = synchronized(guard) { !closed && run == identity }

    private fun committed(owners: Set<String>) {
        val inventory = runCatching { database.inventory() }.getOrNull()
        val checkpoint = runCatching { database.checkpoint() }.getOrNull()
        mutableState.update { state ->
            state.copy(inventory = inventory ?: state.inventory, ready = checkpoint?.ready ?: state.ready,
                version = checkpoint?.version ?: state.version, revision = state.revision + 1)
        }
        changes.tryEmit(owners)
    }

    private suspend fun pull(identity: Int) {
        var checkpoint = database.checkpoint()
        var clearedContinuation = false
        var restarted = false
        while (true) {
            val access = synchronized(guard) { accessRevision }
            val page = try { requestPage(checkpoint) } catch (error: ApiException) {
                if (error.statusCode != 400 || error.code != "invalid_sync_cursor") throw error
                if (!current(identity)) throw CancellationException("Sync run replaced")
                when {
                    checkpoint.cursor != null && !clearedContinuation -> { database.clearContinuation(); clearedContinuation = true }
                    checkpoint.cursor == null && checkpoint.version > 0 && !restarted -> {
                        database.restartFromZero()
                        mutableState.update { it.copy(version = 0) }
                        restarted = true; clearedContinuation = false
                    }
                    else -> throw error
                }
                checkpoint = database.checkpoint()
                continue
            }
            coroutineContext.ensureActive()
            if (!current(identity)) throw CancellationException("Sync run replaced")
            if (synchronized(guard) { accessRevision } != access) continue
            if (page.version < checkpoint.version || (page.nextCursor != null && page.nextCursor == checkpoint.cursor))
                throw ProtocolException("Message sync did not advance")
            val previous = mutableState.value.inventory
            willApply?.invoke(page.spaces)
            database.apply(page)
            val inventory = database.inventory()
            synchronized(guard) { revokedFileScopes -= inventory.map { it.ownerId }.toSet() }
            purgeDeliveredFiles()
            val kept = inventory.map { it.ownerId to it.membershipId }.toSet()
            for (retired in previous) if ((retired.ownerId to retired.membershipId) !in kept) {
                synchronized(guard) {
                    bodyRuns.remove(retired.ownerId)?.cancel()
                    migrations.remove(retired.ownerId)?.cancel()
                    legacyOwners.remove(retired.ownerId)
                }
                if (removesLegacy) runCatching { legacy?.remove(retired.requestOwner) }
            }
            checkpoint = database.checkpoint()
            val complete = checkpoint.cursor == null
            if (complete && !synchronized(guard) { sweptFiles }) {
                if (runCatching { files?.sweep(inventory) }.isSuccess) synchronized(guard) { sweptFiles = true }
            }
            mutableState.update {
                it.copy(inventory = inventory, version = checkpoint.version, ready = checkpoint.ready, revision = it.revision + 1, failure = null)
            }
            removeMigratedFiles()
            val changed = previous.filter { it !in inventory }.map { it.ownerId }.toSet() +
                inventory.filter { it !in previous }.map { it.ownerId } + page.changes.map { it.ownerId.lowercase() }
            changes.tryEmit(changed)
            synchronized(guard) { scheduleBodyRetries() }
            if (complete) return
        }
    }

    private suspend fun requestPage(checkpoint: MessageSyncDatabase.Checkpoint): MessageSyncPage {
        var includeUsage = usage()
        val delays = mutableListOf(250L, 1_000L)
        while (true) {
            try { return client.messageSync(checkpoint.version, checkpoint.cursor, includeUsage) }
            catch (error: ApiException) {
                when {
                    includeUsage && error.statusCode == 400 && error.code == "invalid_request" -> includeUsage = false
                    error.statusCode == 503 && error.retryable && delays.isNotEmpty() -> wait(delays.removeAt(0))
                    else -> throw error
                }
            }
        }
    }

    private suspend fun removeMigratedFiles() {
        if (!removesLegacy || !mutableState.value.ready) return
        val source = legacy ?: return
        val owners = synchronized(guard) { legacyOwners.toMap() }
        val inventory = mutableState.value.inventory
        for ((owner, requestOwner) in owners) {
            val conversation = runCatching { source.snapshot(requestOwner, 1) }.getOrNull()?.conversationId ?: continue
            if (inventory.none { it.ownerId == owner && it.conversationId == conversation }) continue
            if (!database.imported(owner, conversation)) continue
            runCatching { source.remove(requestOwner) }
        }
    }

    private fun purgeDeliveredFiles() {
        val target = files ?: return
        val requests = runCatching { database.pendingFilePurges() }.getOrNull() ?: return
        for (request in requests) {
            synchronized(guard) { fileEpochs[request.scopeOwner] = (fileEpochs[request.scopeOwner] ?: 0) + 1 }
            runCatching {
                val shared = request.fileId.isNotEmpty() && database.hasFileReference(request.scopeOwner, request.fileId)
                if (!shared) target.purge(request)
                database.finishFilePurge(request, shared)
            }
        }
    }

    /** Called under [guard]. */
    private fun scheduleBodyRetries() {
        if (closed) return
        for (space in mutableState.value.inventory) {
            if (bodyRuns[space.ownerId]?.isActive == true) continue
            if (runCatching { database.nextBodyRetry(space.ownerId) }.getOrNull() == null) continue
            bodyRuns[space.ownerId] = engineScope.launch {
                try { retryBodies(space) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
            }
        }
    }

    private suspend fun retryBodies(space: SyncSpace) {
        val identity = synchronized(guard) { accessRevision }
        while (true) {
            val candidate = database.nextBodyRetry(space.ownerId) ?: return
            wait(maxOf(500L, candidate.due * 1000 - clock()))
            if (synchronized(guard) { closed || accessRevision != identity }) return
            if (mutableState.value.inventory.none { it.ownerId == space.ownerId && it.conversationId == space.conversationId && it.membershipId == space.membershipId }) return
            val retry = database.nextBodyRetry(space.ownerId) ?: return
            if (retry.due * 1000 > clock()) continue
            val page = try { client.forOwner(space.requestOwner).syncedHistoryAfter(retry.sequence - 1, 1) }
                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            coroutineContext.ensureActive()
            if (synchronized(guard) { closed }) return
            if (database.applyBodyRetry(retry, page, space, clock() / 1000)) committed(setOf(space.ownerId))
        }
    }
}
