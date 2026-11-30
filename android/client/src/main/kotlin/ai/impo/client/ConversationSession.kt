package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

private const val deliveryStorageRecovery = "Some saved messages could not be read. The original data is kept. You can still read available history. Reload saved messages before sending a new message."

@Serializable data class OutboxEntry(
    val pending: PendingMessage? = null, val receipt: MessageReceipt? = null, val taskReceipt: TaskReceipt? = null,
    val voice: PendingVoiceMessage? = null, val acceptedVoiceText: String? = null,
    val feedSource: FeedTaskSource? = null,
    val route: MainChatRoute = MainChatRoute.Agent,
    val gadgetTarget: GadgetMentionTarget? = null,
    val groupFiles: List<DeliveredFile> = emptyList(),
    val delivery: OutgoingDelivery? = null,
    val devicePrepared: Boolean = true,
    val groupReceipt: GroupMessageReceipt? = null,
) {
    init {
        require((pending != null) != (voice != null)) { "An outbox must contain exactly one command" }
        require(voice == null || taskReceipt == null)
        require(voice == null || receipt == null || acceptedVoiceText != null)
        require(route == MainChatRoute.Agent || (pending?.taskId == null && taskReceipt == null))
        if (acceptedVoiceText != null) { require(voice != null && receipt != null); validateVoiceText(acceptedVoiceText) }
    }
    val hasAdmission get() = receipt != null || groupReceipt != null
    val accountId get() = pending?.accountId ?: voice!!.accountId
    val taskId get() = pending?.taskId
    val clientMessageId get() = pending?.command?.clientMessageId ?: voice!!.command.clientMessageId
    val clientContext get() = pending?.command?.clientContext ?: voice?.command?.clientContext
}
interface ConversationOutboxStore {
    suspend fun load(accountId: String, taskId: String?): OutboxEntry?
    suspend fun save(entry: OutboxEntry)
    suspend fun remove(accountId: String, taskId: String?)
    suspend fun loadDeliveries(accountId: String, taskId: String?): List<OutboxEntry> = emptyList()
    suspend fun saveDeliveries(accountId: String, taskId: String?, entries: List<OutboxEntry>) {}
    suspend fun recoveryNotice(accountId: String, taskId: String?): String? = null
}
/** Files contain message content, never authentication tokens; app supplies its private files directory. */
class FileConversationOutboxStore(private val directory: File) : ConversationOutboxStore {
    private val lock = Mutex()
    private val visibleDeliveries = mutableMapOf<Pair<String, String?>, List<OutboxEntry>>()
    private val opaqueDeliveries = mutableMapOf<Pair<String, String?>, List<JsonElement>>()
    private val unreadableDeliveries = mutableSetOf<Pair<String, String?>>()
    private val unreadablePending = mutableSetOf<Pair<String, String?>>()
    private fun readableEntry(row: OutboxEntry, accountId: String, taskId: String?) = row.accountId == accountId && row.taskId == taskId &&
        row.delivery?.let { it.clientId != row.clientMessageId || !it.scope.startsWith("$accountId/") || it.attempt < 0 } != true &&
        row.receipt?.let { it.messageId.isBlank() || it.submissionId.isBlank() } != true &&
        row.taskReceipt?.let { it.messageId.isBlank() || it.submissionId.isBlank() || it.taskId.isBlank() } != true &&
        row.groupReceipt?.let { it.messageId.isBlank() || it.sequence < 1 } != true &&
        (row.delivery?.phase != "accepted" || row.hasAdmission || row.taskReceipt != null)
    suspend fun deleteAccount(accountId: String) = lock.withLock {
        visibleDeliveries.keys.removeAll { it.first == accountId }
        opaqueDeliveries.keys.removeAll { it.first == accountId }
        unreadableDeliveries.removeAll { it.first == accountId }; unreadablePending.removeAll { it.first == accountId }
        for (target in directory.listFiles().orEmpty().filter { it.name.startsWith("delivery-") }) {
            val entries = runCatching { ProtocolJson.decodeFromString<List<OutboxEntry>>(target.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
            if (entries.all { it.accountId == accountId } && target.exists() && !target.delete()) throw java.io.IOException("Could not remove saved message delivery")
        }
        for (file in directory.listFiles().orEmpty().filter { it.name.endsWith(".json") || it.name.endsWith(".json.tmp") }) {
            val entry = runCatching { ProtocolJson.decodeFromString<OutboxEntry>(file.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
            if (entry.accountId == accountId && file.exists() && !file.delete()) throw java.io.IOException("Could not remove this account's pending messages")
        }
    }
    /** How many messages (and Task creations) of [accountId] wait to be accepted. */
    suspend fun count(accountId: String): Int = lock.withLock {
        directory.listFiles().orEmpty().filter { it.name.endsWith(".json") }
            .count { runCatching { ProtocolJson.decodeFromString<OutboxEntry>(it.readText(Charsets.UTF_8)) }.getOrNull()?.accountId == accountId }
    }
    override suspend fun loadDeliveries(accountId: String, taskId: String?): List<OutboxEntry> = lock.withLock { readDeliveries(accountId, taskId) }
    private fun readDeliveries(accountId: String, taskId: String?): List<OutboxEntry> {
        val key = accountId to taskId
        val target = File(directory, "delivery-" + file(accountId, taskId).name)
        val rows = mutableListOf<OutboxEntry>()
        val opaque = mutableListOf<JsonElement>()
        try {
            val values = if (target.exists()) ProtocolJson.parseToJsonElement(target.readText(Charsets.UTF_8)) as? JsonArray
                ?: throw java.io.IOException(deliveryStorageRecovery) else JsonArray(emptyList())
            for (value in values) {
                val row = runCatching { ProtocolJson.decodeFromJsonElement(OutboxEntry.serializer(), value)
                    .takeIf { it.hasAdmission && readableEntry(it, accountId, taskId) } }.getOrNull()
                if (row == null) opaque += value
                else rows += row
            }
            unreadableDeliveries.remove(key)
            opaqueDeliveries[key] = opaque
        } catch (_: Exception) { unreadableDeliveries += key }
        val merged = (rows + visibleDeliveries[key].orEmpty()).associateBy { it.clientMessageId }.values.toList()
        visibleDeliveries[key] = merged
        return merged
    }
    override suspend fun recoveryNotice(accountId: String, taskId: String?): String? = lock.withLock {
        val key = accountId to taskId
        if (key in unreadablePending || key in unreadableDeliveries || opaqueDeliveries[key].orEmpty().isNotEmpty()) deliveryStorageRecovery else null
    }
    override suspend fun saveDeliveries(accountId: String, taskId: String?, entries: List<OutboxEntry>) = lock.withLock {
        require(entries.all { it.accountId == accountId && it.taskId == taskId && it.hasAdmission })
        val key = accountId to taskId
        readDeliveries(accountId, taskId)
        visibleDeliveries[key] = entries
        if (key in unreadableDeliveries) throw java.io.IOException(deliveryStorageRecovery)
        directory.mkdirs()
        val target = File(directory, "delivery-" + file(accountId, taskId).name)
        val temporary = File(directory, target.name + ".tmp")
        FileOutputStream(temporary).use { it.write(JsonArray(opaqueDeliveries[key].orEmpty() + entries.map { row -> ProtocolJson.encodeToJsonElement(row) }).toString().toByteArray(Charsets.UTF_8)); it.fd.sync() }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        Unit
    }
    override suspend fun load(accountId: String, taskId: String?): OutboxEntry? = lock.withLock { readPending(accountId, taskId) }
    private fun readPending(accountId: String, taskId: String?): OutboxEntry? {
        val key = accountId to taskId
        try {
            val target = file(accountId, taskId)
            val entry = if (!target.exists()) null else ProtocolJson.decodeFromString<OutboxEntry>(target.readText(Charsets.UTF_8))
            if (entry != null && !readableEntry(entry, accountId, taskId)) throw ProtocolException(deliveryStorageRecovery)
            unreadablePending.remove(key)
            return entry
        } catch (error: Exception) {
            unreadablePending += key
            throw java.io.IOException(deliveryStorageRecovery, error)
        }
    }
    override suspend fun save(entry: OutboxEntry) = lock.withLock {
        readPending(entry.accountId, entry.taskId)
        directory.mkdirs()
        val target = file(entry.accountId, entry.taskId)
        val temporary = File(directory, "${target.name}.tmp")
        FileOutputStream(temporary).use { it.write(ProtocolJson.encodeToString(entry).toByteArray(Charsets.UTF_8)); it.fd.sync() }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        Unit
    }
    override suspend fun remove(accountId: String, taskId: String?) = lock.withLock {
        readPending(accountId, taskId)
        val file = file(accountId, taskId)
        if (file.exists() && !file.delete()) throw java.io.IOException("Could not clear accepted message")
        Unit
    }
    private fun file(accountId: String, taskId: String?): File {
        val key = ProtocolJson.encodeToString(listOf(accountId, taskId))
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(directory, "$hash.json")
    }
}
class MemoryConversationOutboxStore : ConversationOutboxStore {
    private val delivered = mutableMapOf<Pair<String, String?>, List<OutboxEntry>>()
    override suspend fun loadDeliveries(accountId: String, taskId: String?) = synchronized(delivered) { delivered[accountId to taskId].orEmpty() }
    override suspend fun saveDeliveries(accountId: String, taskId: String?, entries: List<OutboxEntry>) { synchronized(delivered) { delivered[accountId to taskId] = entries } }
    private val entries = mutableMapOf<Pair<String, String?>, OutboxEntry>()
    override suspend fun load(accountId: String, taskId: String?) = synchronized(entries) { entries[accountId to taskId] }
    override suspend fun save(entry: OutboxEntry) { synchronized(entries) { entries[entry.accountId to entry.taskId] = entry } }
    override suspend fun remove(accountId: String, taskId: String?) { synchronized(entries) { entries.remove(accountId to taskId) } }
}
/**
 * A reply whose live stream ended. [sentHere]: it answers a message this session sent, whose send the
 * server accepted while this session was open (`contracts/message-actions.md`, Auto read); a reply already
 * running when the conversation opened, one sent from another device or by another Family member, and a
 * device recovery's follow-up are not.
 */
data class ReplyEnd(val messageId: String, val failed: Boolean, val sentHere: Boolean = false)
/** A message the person sent from this device. [startsReply] is false for a Group member's message, which no agent answers. */
data class OutgoingMessage(val delivery: OutgoingDelivery, val createdAt: String?, val files: List<DeliveredFile> = emptyList(), val startsReply: Boolean = true)
/**
 * Whether Thinking… (or the run's current step) shows below the messages ([busy]: a run works or a send is under way).
 * It shows from the moment the person's message is on screen and still on its way, so acceptance only removes the
 * message's sending indicator and the rows below it do not move (contracts/outgoing-delivery.md, Impo rows keep their
 * height across a send). A Group member's message starts no reply.
 */
fun showsReplyActivity(busy: Boolean, outgoing: List<OutgoingMessage>): Boolean =
    busy || outgoing.any { it.startsReply && it.delivery.sending }
fun OutboxEntry.outgoing(scope: String): OutgoingMessage {
    var state = delivery ?: OutgoingDelivery(scope, clientMessageId, acceptedVoiceText ?: pending?.command?.text.orEmpty())
    if (acceptedVoiceText != null) state = state.copy(text = acceptedVoiceText)
    if (groupReceipt != null) state = state.copy(text = groupReceipt.text).event("receiptAccepted", receiptKey = groupReceipt.messageId, serverMessageId = groupReceipt.messageId)
    if (receipt != null) state = state.event("receiptAccepted", receiptKey = receipt.submissionId, serverMessageId = receipt.messageId)
    if (taskReceipt != null) state = state.event("receiptAccepted", receiptKey = taskReceipt.submissionId, serverMessageId = taskReceipt.messageId)
    return OutgoingMessage(state, clientContext?.currentDate, voice?.files ?: groupFiles, startsReply = route != MainChatRoute.Members)
}
private fun OutgoingMessage.representedBy(messages: List<ConversationMessage>) = messages.any { message ->
    message.author?.self != false && OutgoingDelivery.project(delivery.scope, delivery, listOf(OutgoingDelivery.Message(delivery.scope, message.id, message.role, message.clientMessageId))).matchedServerId == message.id &&
        (delivery.text.isEmpty() || message.text.isNotEmpty()) && files.all { file -> message.files.any { it.fileId == file.fileId } }
}
data class ConversationState(
    val conversationId: String? = null,
    val title: String? = null,
    val messages: List<ConversationMessage> = emptyList(),
    val steps: List<StreamStep> = emptyList(),
    val tools: List<ToolState> = emptyList(),
    val busy: Boolean = false,
    val sending: Boolean = false,
    val loading: Boolean = false,
    /** History or a reply stream couldn't be read. A successful read or live update clears it; it never resends. */
    val connectionLost: Boolean = false,
    /** Why the last send didn't go through, when the server said so. */
    val sendError: String? = null,
    val hasPendingMessage: Boolean = false,
    val activeSubmissionIds: Set<String> = emptySet(),
    val pendingVoice: PendingVoiceState? = null,
    /** Older messages exist on this device or the server; see [ConversationSession.loadOlder]. */
    val hasOlder: Boolean = false,
    val loadingOlder: Boolean = false,
    val historyHydrating: Boolean = false,
    /** The last reply that finished (not stopped) while this session streamed it; drives the completion haptic. */
    val replyEnded: ReplyEnd? = null,
    /** Set for a conversation branched from Main Chat; each read of the conversation replaces it. */
    val branch: ConversationBranch? = null,
    /** The reader's role in a shared gadget's conversation; each read of the conversation replaces it. */
    val access: ConversationAccess? = null,
    val hasSavedMessageReceipt: Boolean = false,
    val outgoing: List<OutgoingMessage> = emptyList(),
    /** For each row this session sent, by client id: the newest message sequence shown when it was sent; see [conversationRows]. */
    val outgoingAfter: Map<String, Int> = emptyMap(),
    val deliveryRecovery: String? = null,
    /**
     * The first read of the server's history since this session opened has ended, with an answer or a failure. Before
     * it the messages are this device's stored copy, which may end before the newest ones.
     */
    val historyChecked: Boolean = false,
) { val activeSubmissionId: String? get() = activeSubmissionIds.firstOrNull() }

/**
 * Non-UI conversation state. close() detaches subscriptions; cancel() explicitly cancels runs.
 *
 * Finished messages live in the device cache (`contracts/conversation-cache.md`): the chat
 * opens from it at once and the server is read only for what this device has not seen.
 */
class ConversationSession(
    private val client: ImpoClient,
    private val accountId: String,
    val taskId: String? = null,
    private val store: ConversationOutboxStore,
    scope: CoroutineScope,
    private val deviceId: suspend () -> String? = { null },
    cacheStore: ConversationCacheStore = MemoryConversationCacheStore(),
) {
    private val deliveryScope = accountId + "/" + (taskId ?: "main")
    private var knownAdmission: OutboxEntry? = null
    private val cache = RecoverableConversationCache(cacheStore.open(accountId, taskId))
    private var hydrated = false
    /** The server said there is nothing older. Kept here as well as in the cache, which may be unavailable. */
    private var reachedStart = false
    private suspend fun markReachedStart() { reachedStart = true; cache.setReachedStart(true) }
    private val sessionJob = Job(scope.coroutineContext[Job])
    private val sessionScope = CoroutineScope(scope.coroutineContext + sessionJob)
    private val mutableState = MutableStateFlow(ConversationState())
    val state: StateFlow<ConversationState> = mutableState.asStateFlow()
    private val operationMutex = Mutex()
    private val subscriptions = mutableMapOf<String, Job>()
    /** Messages, runs and the merge rules (contracts/message-store.md); used only under [storeLock]. */
    private var messageStore = MessageStore()
    private val storeLock = Any()
    private var reads = 0
    /** History couldn't be read or recovered for a reason the store doesn't track. */
    private var lost = false
    private var foreground = true
    private var hydrationAttempts = 0
    private var hydrationJob: Job? = null
    /** Submissions this session's own sends started or joined; see [ReplyEnd.sentHere]. */
    private val sentSubmissions = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun setForeground(value: Boolean) {
        foreground = value
        if (!value) {
            hydrationJob?.cancel(); hydrationJob = null
            mutableState.update { it.copy(historyHydrating = false) }
        }
    }

    private class Page(val conversationId: String, val title: String?, val messages: List<ConversationMessage>,
        val activeSubmissions: List<ActiveSubmission>, val hasMore: Boolean, val nextAfterSequence: Long, val nextBeforeSequence: Long,
        val branch: ConversationBranch? = null, val access: ConversationAccess? = null)
    private fun TaskConversationPage.page() = Page(conversationId, title, messages, activeSubmissions, hasMore, nextAfterSequence, nextBeforeSequence, branch, access)
    private fun ConversationPage.page() = Page(conversationId, null, messages, activeSubmissions, hasMore, nextAfterSequence, nextBeforeSequence)
    private suspend fun after(sequence: Int) = if (taskId == null) client.conversation(sequence).page() else client.taskConversation(taskId, sequence).page()
    private suspend fun before(sequence: Long) = if (taskId == null) client.conversationBefore(sequence).page() else client.taskConversationBefore(taskId, sequence).page()
    /** Applies [change] to the store and shows its messages, runs and connection with any other [patch]. */
    private fun <T> withStore(patch: (ConversationState) -> ConversationState = { it }, change: MessageStore.() -> T): T = synchronized(storeLock) {
        val result = messageStore.change()
        mutableState.update { old -> patch(old).let { it.copy(outgoing = it.outgoing.map { row ->
            val message = messageStore.messages.firstOrNull { value -> value.author?.self != false && row.delivery.matches(OutgoingDelivery.Message(row.delivery.scope, value.id, value.role, value.clientMessageId)) }
            if (message == null) row else row.copy(delivery = row.delivery.reduced(OutgoingDelivery.Event("messageObserved", row.delivery.scope, row.delivery.clientId,
                messageId = message.id, role = message.role, messageClientId = message.clientMessageId))!!)
        }, messages = messageStore.messages, activeSubmissionIds = messageStore.active.toSet(),
            busy = messageStore.working || it.sending, connectionLost = lost || messageStore.connection != null) } }
        result
    }
    private fun nextRead() = synchronized(storeLock) { "read-${++reads}" }
    /** Carries out what the store asks; a stream's own end passes its submission for backoff. */
    private fun perform(effects: List<StoreEffect>, submissionId: String? = null) {
        for (effect in effects) when (effect) {
            is StoreEffect.Subscribe -> observe(effect.submissionId)
            is StoreEffect.Refresh -> sessionScope.launch {
                if (effect.reason == "stream-broken" && submissionId != null) {
                    delay(minOf(1500L shl synchronized(storeLock) { messageStore.brokenCount(submissionId) }.coerceAtMost(5), 30_000L))
                    if (!foreground) return@launch
                } else if (effect.reason == "stream-finished") delay(1500)
                refresh()
            }
        }
    }
    private suspend fun olderAvailable(messages: List<ConversationMessage>): Boolean {
        val oldest = messages.minOfOrNull { it.sequence } ?: return !(reachedStart || cache.reachedStart())
        return !(reachedStart || cache.reachedStart()) || cache.before(oldest, 1).isNotEmpty()
    }
    /** Shows the stored tail at once, reads it again (authors can change) with what this device has not seen, then follows any reply still running. */
    suspend fun refresh(): Unit = refreshHistory(resetHydration = true)
    suspend fun refreshGroupChat(): Unit = refreshHistory(resetHydration = true, showLoading = false)
    private suspend fun refreshHistory(resetHydration: Boolean, showLoading: Boolean = true): Unit = inSession { operationMutex.withLock {
        if (resetHydration) { hydrationAttempts = 0; hydrationJob?.cancel(); hydrationJob = null }
        if (showLoading) mutableState.update { it.copy(loading = true) }
        try {
            assertOwner()
            var storageFailed = false
            var pending = try { store.load(accountId, taskId) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { storageFailed = true; null }
            pending = knownAdmission?.takeIf { it.clientMessageId == pending?.clientMessageId } ?: pending
            val accepted = try { store.loadDeliveries(accountId, taskId) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { storageFailed = true; emptyList() }
            val recovery = if (storageFailed) deliveryStorageRecovery else store.recoveryNotice(accountId, taskId)
            mutableState.update { it.copy(deliveryRecovery = recovery) }
            val restored = (accepted + listOfNotNull(pending)).map { entry ->
                val row = entry.outgoing(deliveryScope)
                row.copy(delivery = row.delivery.event("restored"))
            }
            assertOwner()
            mutableState.update { it.copy(outgoing = (it.outgoing + restored).distinctBy { row -> row.delivery.clientId }) }
            mutableState.update { it.copy(hasPendingMessage = pending != null && pending?.hasAdmission != true, hasSavedMessageReceipt = pending?.hasAdmission == true,
                pendingVoice = pending?.voice?.takeIf { pending?.hasAdmission != true }?.let { voice -> PendingVoiceState(voice.command.clientMessageId, false, files = voice.files) }) }
            if (!hydrated) {
                val cached = cache.latest()
                assertOwner()
                if (cached.isNotEmpty()) {
                    hydrated = true
                    val id = cache.conversationId(); val storedTitle = cache.title()
                    val shown = withStore({ it.copy(conversationId = id ?: it.conversationId, title = storedTitle ?: it.title, loading = false) }) { restored(cached); messages }
                    val hasOlder = olderAvailable(shown)
                    mutableState.update { it.copy(hasOlder = hasOlder) }
                }
            }
            var fetched: List<ConversationMessage>
            var title: String?
            var conversationId: String
            var branch: ConversationBranch? = null
            var access: ConversationAccess? = null
            val effects = mutableListOf<StoreEffect>()
            // Each page is one read of the store; a read that fails is reported before the error leaves.
            // Null means the account's conversation was replaced and reading starts over.
            suspend fun read(window: suspend () -> Page): Page? {
                val token = nextRead()
                synchronized(storeLock) { messageStore.readStarted(token) }
                val page = try { window() } catch (error: Exception) {
                    if (error !is CancellationException) withStore { readFailed(token) }
                    throw error
                }
                assertOwner()
                if (replacedBy(page)) return null
                cache.store(page.messages); page.title?.let { cache.setTitle(it) }
                effects += withStore { pageRead(token, page.messages, page.activeSubmissions) }
                return page
            }
            while (true) {
                fetched = emptyList(); title = null; conversationId = cache.conversationId() ?: ""
                effects.clear()
                // The newest stored page is read again: a message's author can change after it was sent (contracts/family.md).
                val shown = cache.latest().firstOrNull()?.sequence
                var replaced = false
                if (shown != null) {
                    // Everything from the newest stored page on, re-reading a reply still to recover.
                    var after = synchronized(storeLock) { messageStore.syncAfter(shown - 1) }.coerceAtLeast(0)
                    while (true) {
                        val page = read { after(after) }
                        if (page == null) { replaced = true; break }
                        fetched = fetched + page.messages; title = page.title; conversationId = page.conversationId; branch = page.branch; access = page.access
                        if (!page.hasMore) break
                        if (page.nextAfterSequence <= after) throw ProtocolException("History pagination did not advance")
                        after = Math.toIntExact(page.nextAfterSequence)
                    }
                } else {
                    val page = read { before(NEWEST_SEQUENCE) }
                    if (page == null) { replaced = true } else {
                        if (!page.hasMore) markReachedStart()
                        fetched = page.messages; title = page.title; conversationId = page.conversationId; branch = page.branch; access = page.access
                    }
                }
                if (!replaced) break
            }
            assertOwner()
            if (pending?.hasAdmission == true && pending!!.outgoing(deliveryScope).representedBy(mutableState.value.messages + fetched)) {
                store.remove(accountId, taskId); pending = null
            }
            // Accepted receipt remains recoverable even if a page predates the new server message.
            pending?.receipt?.let { receipt ->
                if (receipt.submissionId !in synchronized(storeLock) { messageStore.active }) {
                    val run = client.submission(receipt.submissionId)
                    assertOwner()
                    // A lagging history page must not erase text we already have an
                    // acceptance receipt for, or authorize removal of its audio.
                    if (!run.isTerminal) effects += withStore { followed(receipt.submissionId) }
                        .filterIsInstance<StoreEffect.Subscribe>()

                }
            }
            val (visibleMessages, working) = synchronized(storeLock) { messageStore.messages to messageStore.working }
            val hasOlder = olderAvailable(visibleMessages)
            val missingContent = !working && visibleMessages.isNotEmpty() &&
                visibleMessages.all { it.text.isBlank() && it.parts.isEmpty() } &&
                visibleMessages.any { it.role == "assistant" && it.status == "completed" }
            val retryContent = missingContent && foreground && hydrationAttempts < 3
            hydrated = true
            lost = missingContent && !retryContent
            withStore({ it.copy(conversationId = conversationId, title = title ?: it.title, branch = branch ?: it.branch, access = access, loading = false,
                hasPendingMessage = pending != null && pending?.hasAdmission != true, hasSavedMessageReceipt = pending?.hasAdmission == true,
                pendingVoice = pending?.voice?.takeIf { pending?.hasAdmission != true }?.let { voice -> PendingVoiceState(voice.command.clientMessageId, false, files = voice.files) },
                hasOlder = hasOlder, historyHydrating = retryContent, historyChecked = true) }) {}
            val complete = mutableState.value.outgoing.filter { it.delivery.phase == "accepted" && it.representedBy(mutableState.value.messages) }.map { it.delivery.clientId }.toSet()
            if (complete.isNotEmpty()) {
                try {
                    store.saveDeliveries(accountId, taskId, accepted.filterNot { it.clientMessageId in complete })
                    mutableState.update { it.copy(outgoing = it.outgoing.filterNot { row -> row.delivery.clientId in complete }, outgoingAfter = it.outgoingAfter - complete) }
                    knownAdmission?.let { if (it.clientMessageId in complete) knownAdmission = null }
                } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
            }
            perform(effects.distinct())
            if (retryContent && hydrationJob?.isActive != true) {
                hydrationAttempts++
                val attempt = hydrationAttempts
                hydrationJob = sessionScope.launch {
                    delay(500L * attempt)
                    hydrationJob = null
                    if (foreground) refreshHistory(resetHydration = false)
                }
            }
        } catch (cancelled: CancellationException) { mutableState.update { it.copy(loading = false) }; throw cancelled }
          catch (error: Exception) { lost = true; withStore({ it.copy(loading = false, historyHydrating = false, historyChecked = true) }) {} }
    } }
    /** The account's conversation was replaced; what this device stored is another conversation's. */
    private suspend fun replacedBy(page: Page): Boolean {
        val known = cache.conversationId()
        if (known == null) { cache.setConversationId(page.conversationId); return false }
        if (known == page.conversationId) return false
        cache.reset()
        hydrated = false
        reachedStart = false
        synchronized(subscriptions) { subscriptions.values.forEach { it.cancel() }; subscriptions.clear() }
        withStore({ it.copy(hasOlder = false) }) { messageStore = MessageStore() }
        return true
    }
    /** Loads the page before the oldest shown message, from this device when it has it and from the server otherwise. */
    suspend fun loadOlder() = inSession { operationMutex.withLock {
        val current = mutableState.value
        val oldest = current.messages.minOfOrNull { it.sequence }
        if (!hydrated || !current.hasOlder || current.loadingOlder || oldest == null) return@withLock
        mutableState.update { it.copy(loadingOlder = true) }
        val token = nextRead()
        synchronized(storeLock) { messageStore.readStarted(token) }
        try {
            assertOwner()
            var older = cache.before(oldest)
            val fromCache = older.isNotEmpty()
            if (older.size < CONVERSATION_PAGE_SIZE && !reachedStart && !cache.reachedStart()) {
                val page = before((older.firstOrNull()?.sequence ?: oldest).toLong())
                assertOwner()
                cache.store(page.messages)
                if (!page.hasMore) markReachedStart()
                older = page.messages + older
            }
            assertOwner()
            val merged = withStore { olderRead(token, older); messages }
            val hasOlder = olderAvailable(merged)
            mutableState.update { it.copy(hasOlder = hasOlder, loadingOlder = false) }
            if (fromCache) sessionScope.launch { runCatching { inSession { refreshAuthors(oldest) } } }
        } catch (cancelled: CancellationException) { mutableState.update { it.copy(loadingOlder = false) }; throw cancelled }
          catch (error: Exception) { lost = true; withStore({ it.copy(loadingOlder = false) }) { olderRead(token, emptyList()) } }
    } }
    /**
     * An older page shown from the device is read once from the server, so the authors on it are current
     * (contracts/conversation-cache.md, Older messages). The cache changes only `author`; a failed read keeps
     * the page as stored and is not retried.
     */
    private suspend fun refreshAuthors(below: Int) {
        val token = nextRead()
        synchronized(storeLock) { messageStore.readStarted(token) }
        val page = try { before(below.toLong()).also { assertOwner() } }
            catch (cancelled: CancellationException) { synchronized(storeLock) { messageStore.olderRead(token, emptyList()) }; throw cancelled }
            catch (_: Exception) { null }
        // Another conversation now: the next refresh resets the cache (contracts/conversation-cache.md, step 4).
        if (page == null || page.conversationId != cache.conversationId()) { withStore { olderRead(token, emptyList()) }; return }
        cache.store(page.messages)
        withStore { olderRead(token, page.messages) }
    }
    suspend fun send(text: String, attachmentIds: List<String> = emptyList(), route: MainChatRoute = MainChatRoute.Agent,
        target: GadgetMentionTarget? = null, groupFiles: List<DeliveredFile> = emptyList(), captured: () -> Unit = {}) {
        check(mutableState.value.deliveryRecovery == null) { deliveryStorageRecovery }
        val command = MessageCommand.create(text, attachmentIds = attachmentIds).copy(steer = true)
        val capturedFiles = groupFiles.toList()
        val delivery = OutgoingDelivery(deliveryScope, command.clientMessageId, command.text)
        mutableState.update { old -> check(!old.hasPendingMessage && !old.sending) { "Retry the pending message before sending another" }
            old.copy(outgoing = old.outgoing + OutgoingMessage(delivery, command.clientContext?.currentDate, capturedFiles, startsReply = route != MainChatRoute.Members), sending = true, hasPendingMessage = true,
                outgoingAfter = old.outgoingAfter + (delivery.clientId to (old.messages.maxOfOrNull { it.sequence } ?: 0))) }
        var persisted = false
        try {
            inSession { operationMutex.withLock {
                val stored = store.load(accountId, taskId)
                store.loadDeliveries(accountId, taskId)
                store.recoveryNotice(accountId, taskId)?.let { notice ->
                    mutableState.update { it.copy(deliveryRecovery = notice) }
                    throw java.io.IOException(notice)
                }
                val previous = knownAdmission?.takeIf { it.clientMessageId == stored?.clientMessageId } ?: stored
                check(previous == null || previous.hasAdmission) { "Retry the pending message before sending another" }
                if (previous?.hasAdmission == true) {
                    val saved = store.loadDeliveries(accountId, taskId)
                    store.saveDeliveries(accountId, taskId, (saved + previous).distinctBy { it.clientMessageId })
                }
                var entry = OutboxEntry(PendingMessage(accountId, command, taskId), route = route, gadgetTarget = target, groupFiles = capturedFiles, delivery = delivery, devicePrepared = false)
                store.save(entry); persisted = true
                captured()
                if (taskId == null && route != MainChatRoute.Members) {
                    val id = deviceId(); assertOwner()
                    entry = entry.copy(pending = entry.pending!!.copy(deviceId = id), devicePrepared = true)
                    store.save(entry)
                } else { entry = entry.copy(devicePrepared = true); store.save(entry) }
                transmit(entry)
            } }
        } catch (error: Exception) {
            mutableState.update { old -> old.copy(outgoing = old.outgoing.map { row -> if (row.delivery.clientId == delivery.clientId)
                row.copy(delivery = row.delivery.event("attemptFailed", attempt = row.delivery.attempt, code = if (persisted) "unconfirmed" else "storage", retryable = persisted)) else row },
                sending = false, hasPendingMessage = persisted && old.outgoing.none { it.delivery.clientId == delivery.clientId && it.delivery.phase == "accepted" }) }
            throw error
        }
    }
    suspend fun retryPending() = inSession {
        val hadPending = operationMutex.withLock {
            assertOwner()
            val saved = store.load(accountId, taskId)
            val entry = knownAdmission?.takeIf { it.clientMessageId == saved?.clientMessageId } ?: saved
            if (entry == null) false else { transmit(entry); true }
        }
        // A history/stream error can occur after acceptance cleared the outbox.
        // Retry must reattach to the existing run, never submit its prompt again.
        if (!hadPending) refresh()
    }
    private suspend fun transmit(original: OutboxEntry) {
        assertOwner()
        var prepared = original
        if (!prepared.hasAdmission && !prepared.devicePrepared) {
            val id = if (taskId == null && prepared.route != MainChatRoute.Members) deviceId() else null
            assertOwner()
            prepared = prepared.copy(pending = prepared.pending?.copy(deviceId = id), devicePrepared = true)
            store.save(prepared)
        }
        var delivery = prepared.outgoing(deliveryScope).delivery
        if (!prepared.hasAdmission) delivery = delivery.event("attemptStarted", attempt = delivery.attempt + 1)
        val entry = prepared.copy(delivery = delivery)
        if (entry.hasAdmission) {
            try { store.save(entry) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
        } else store.save(entry)
        mutableState.update { old -> old.copy(outgoing = old.outgoing.filterNot { it.delivery.clientId == entry.clientMessageId } + entry.outgoing(deliveryScope)) }
        var hasReceipt = entry.hasAdmission
        withStore({ it.copy(sending = true, sendError = null, hasPendingMessage = true, hasSavedMessageReceipt = hasReceipt,
            pendingVoice = entry.voice?.takeIf { entry.receipt == null }?.let { voice -> PendingVoiceState(voice.command.clientMessageId, true, files = voice.files) }) }) {}
        var accepted = entry
        try {
            if (entry.route == MainChatRoute.Members) {
                val saved = entry.groupReceipt ?: entry.voice?.let { client.sendGroupVoiceMessage(it.command) }
                    ?: client.sendGroupMessage(entry.pending!!.command)
                assertOwner()
                val files = entry.voice?.files ?: entry.groupFiles
                val message = ConversationMessage(saved.messageId, "user", saved.sequence, saved.text, "completed",
                    entry.clientContext?.currentDate, files.map { it.part() })
                accepted = entry.copy(groupReceipt = saved, delivery = delivery.event("receiptAccepted", receiptKey = saved.messageId, serverMessageId = saved.messageId))
                hasReceipt = true; knownAdmission = accepted
                val admitted = accepted.outgoing(deliveryScope)
                mutableState.update { old -> old.copy(outgoing = old.outgoing.filterNot { it.delivery.clientId == entry.clientMessageId } + admitted, hasPendingMessage = false) }
                try {
                    store.save(accepted)
                    store.saveDeliveries(accountId, taskId, (store.loadDeliveries(accountId, taskId).filterNot { it.clientMessageId == accepted.clientMessageId } + accepted))
                    store.remove(accountId, taskId)
                } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
                assertOwner()
                mutableState.update { old -> old.copy(outgoing = old.outgoing.filterNot { it.delivery.clientId == entry.clientMessageId } + admitted) }
                withStore({ it.copy(sending = false, hasPendingMessage = false, hasSavedMessageReceipt = false, pendingVoice = null) }) { restored(listOf(message)) }
                sessionScope.launch { refreshGroupChat() }
                return
            }
            if (accepted.receipt == null) {
                accepted = if (entry.voice != null) {
                    val voice = entry.voice.send(client, entry.route)
                    entry.copy(receipt = MessageReceipt(voice.messageId, voice.submissionId), acceptedVoiceText = voice.text)
                } else entry.copy(receipt = entry.pending!!.send(client, entry.route, entry.gadgetTarget))
                accepted = accepted.copy(delivery = accepted.outgoing(deliveryScope).delivery)
                knownAdmission = accepted
                hasReceipt = true
                sentSubmissions += accepted.receipt!!.submissionId
                assertOwner()
                mutableState.update { old -> old.copy(outgoing = old.outgoing.filterNot { it.delivery.clientId == accepted.clientMessageId } + accepted.outgoing(deliveryScope), hasPendingMessage = false) }
                try { store.save(accepted) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
            }
            assertOwner()
            val receipt = accepted.receipt!!
            // A legacy persisted command without a submission time stays undated.
            // The store follows the run and asks for the read that confirms history and releases the outbox.
            val admitted = accepted.outgoing(deliveryScope)
            mutableState.update { old -> old.copy(outgoing = old.outgoing.filterNot { it.delivery.clientId == entry.clientMessageId } + admitted) }
            perform(withStore({ it.copy(pendingVoice = null, sending = false, hasPendingMessage = false, hasSavedMessageReceipt = true) }) {
                followed(receipt.submissionId)
            })
        } catch (cancelled: CancellationException) {
            if (sessionJob.isActive) withStore({ it.copy(sending = false, hasSavedMessageReceipt = hasReceipt,
                pendingVoice = it.pendingVoice?.copy(transcribing = false)) }) {}
            throw cancelled
        } catch (error: Exception) {
            assertOwner()
            val empty = entry.voice != null && accepted.receipt == null && error is ApiException && error.statusCode == 422 && error.code == "empty_transcript"
            val unavailable = accepted.receipt == null && error is ApiException && error.statusCode == 404 &&
                (entry.route != MainChatRoute.Agent || entry.gadgetTarget != null)
            if (empty || unavailable) { store.remove(accountId, taskId); assertOwner() }
            val strongest = if (hasReceipt) accepted else entry
            val failed = strongest.copy(delivery = strongest.outgoing(deliveryScope).delivery.event("attemptFailed", attempt = delivery.attempt, code = (error as? ApiException)?.code ?: "unconfirmed", retryable = !empty && !unavailable))
            if (!empty && !unavailable) runCatching { store.save(failed) }
            mutableState.update { old -> old.copy(outgoing = old.outgoing.map { row -> if (row.delivery.clientId == entry.clientMessageId) failed.outgoing(deliveryScope) else row }) }
            withStore({ it.copy(sending = false, sendError = (error as? ApiException)?.message, hasPendingMessage = !empty && !unavailable && !hasReceipt,
                hasSavedMessageReceipt = hasReceipt,
                pendingVoice = if (empty || unavailable || hasReceipt) null else entry.voice?.let { voice -> PendingVoiceState(voice.command.clientMessageId, false, files = voice.files) }) }) {}
        }
    }
    /** A device recovery admits a server-owned follow-up without resending the user's message. */
    suspend fun followSubmission(submissionId: String) = inSession {
        assertOwner()
        perform(withStore { followed(submissionId) })
    }
    /** Follows one run's stream; the store decides what each event changes and what to do when it ends. */
    private fun observe(submissionId: String) {
        synchronized(subscriptions) {
            if (subscriptions[submissionId]?.isActive == true) return
            synchronized(storeLock) {
                if (messageStore.brokenCount(submissionId) >= 5) return
                messageStore.streamOpened(submissionId)
            }
            subscriptions[submissionId] = sessionScope.launch {
                var outcome = StreamOutcome.Finished
                try {
                    client.streamSubmission(submissionId).collect { stream ->
                        assertOwner()
                        val messageId = stream.messageId ?: return@collect
                        val snapshot = StreamSnapshot(messageId, stream.text, stream.files.map { it.part() } + stream.tools.map { it.part() },
                            stream.status ?: "running", stream.finished, stream.errors.firstOrNull())
                        withStore({ old ->
                            val status = old.messages.firstOrNull { it.id == messageId }?.status
                            val ended = if (snapshot.finished && status in TERMINAL_MESSAGE_STATUSES && status != "cancelled") ReplyEnd(messageId, status == "failed", submissionId in sentSubmissions) else old.replyEnded
                            old.copy(steps = stream.steps, tools = stream.tools, replyEnded = ended)
                        }) {
                            lost = false
                            streamUpdated(submissionId, java.time.Instant.now().toString(), snapshot)
                        }
                    }
                } catch (cancelled: CancellationException) { outcome = StreamOutcome.Aborted; throw cancelled }
                  catch (error: Exception) { outcome = StreamOutcome.Broken }
                finally {
                    synchronized(subscriptions) { if (subscriptions[submissionId] == coroutineContext[Job]) subscriptions.remove(submissionId) }
                    perform(withStore { streamEnded(submissionId, outcome) }, submissionId)
                }
            }
        }
    }
    suspend fun cancel() = inSession {
        assertOwner()
        try {
            state.value.activeSubmissionIds.forEach { client.cancelSubmission(it) }
            refresh() // cancelRequested may still be running: continue observing until terminal.
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (error: Exception) { mutableState.update { it.copy(connectionLost = true) } }
    }
    fun close() { sessionScope.cancel() }
    private suspend fun assertOwner() {
        currentCoroutineContext().ensureActive()
        sessionJob.ensureActive()
        if (client.currentAccountId() != accountId) throw AccountChangedException()
        currentCoroutineContext().ensureActive()
        sessionJob.ensureActive()
    }
    /** A closed login/session cancels callers too; cancelling a caller never closes the session. */
    private suspend fun <T> inSession(block: suspend () -> T): T = coroutineScope {
        assertOwner()
        val operation = currentCoroutineContext().job
        val closed = launch { sessionJob.join(); operation.cancel() }
        try { block() } finally { closed.cancel() }
    }
}

val ConversationState.canRetryPendingMessage: Boolean
    get() = hasPendingMessage && !hasSavedMessageReceipt && !sending
