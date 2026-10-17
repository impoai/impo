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
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

@Serializable data class OutboxEntry(
    val pending: PendingMessage? = null, val receipt: MessageReceipt? = null, val taskReceipt: TaskReceipt? = null,
    val voice: PendingVoiceMessage? = null, val acceptedVoiceText: String? = null,
) {
    init {
        require((pending != null) != (voice != null)) { "An outbox must contain exactly one command" }
        require(voice == null || taskReceipt == null)
        require(voice == null || receipt == null || acceptedVoiceText != null)
        if (acceptedVoiceText != null) { require(voice != null && receipt != null); validateVoiceText(acceptedVoiceText) }
    }
    val accountId get() = pending?.accountId ?: voice!!.accountId
    val taskId get() = pending?.taskId
    val clientMessageId get() = pending?.command?.clientMessageId ?: voice!!.command.clientMessageId
    val clientContext get() = pending?.command?.clientContext ?: voice?.command?.clientContext
}
interface ConversationOutboxStore {
    suspend fun load(accountId: String, taskId: String?): OutboxEntry?
    suspend fun save(entry: OutboxEntry)
    suspend fun remove(accountId: String, taskId: String?)
}
/** Files contain message content, never authentication tokens; app supplies its private files directory. */
class FileConversationOutboxStore(private val directory: File) : ConversationOutboxStore {
    private val lock = Mutex()
    suspend fun deleteAccount(accountId: String) = lock.withLock {
        for (file in directory.listFiles().orEmpty().filter { it.name.endsWith(".json") || it.name.endsWith(".json.tmp") }) {
            val entry = runCatching { ProtocolJson.decodeFromString<OutboxEntry>(file.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
            if (entry.accountId == accountId && file.exists() && !file.delete()) throw java.io.IOException("Could not remove this account's pending messages")
        }
    }
    override suspend fun load(accountId: String, taskId: String?): OutboxEntry? = lock.withLock {
        val file = file(accountId, taskId)
        if (!file.exists()) return@withLock null
        val entry = ProtocolJson.decodeFromString<OutboxEntry>(file.readText(Charsets.UTF_8))
        if (entry.accountId != accountId || entry.taskId != taskId) throw ProtocolException("Outbox ownership mismatch")
        entry
    }
    override suspend fun save(entry: OutboxEntry) = lock.withLock {
        directory.mkdirs()
        val target = file(entry.accountId, entry.taskId)
        val temporary = File(directory, "${target.name}.tmp")
        FileOutputStream(temporary).use { it.write(ProtocolJson.encodeToString(entry).toByteArray(Charsets.UTF_8)); it.fd.sync() }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        Unit
    }
    override suspend fun remove(accountId: String, taskId: String?) = lock.withLock {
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
    private val entries = mutableMapOf<Pair<String, String?>, OutboxEntry>()
    override suspend fun load(accountId: String, taskId: String?) = synchronized(entries) { entries[accountId to taskId] }
    override suspend fun save(entry: OutboxEntry) { synchronized(entries) { entries[entry.accountId to entry.taskId] = entry } }
    override suspend fun remove(accountId: String, taskId: String?) { synchronized(entries) { entries.remove(accountId to taskId) } }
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
    /** History or a reply stream couldn't be read. Only a refresh clears it; it never resends. */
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
    private val taskId: String? = null,
    private val store: ConversationOutboxStore,
    scope: CoroutineScope,
    private val deviceId: suspend () -> String? = { null },
    cacheStore: ConversationCacheStore = MemoryConversationCacheStore(),
) {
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
    private var generation = 0
    private var foreground = true
    private var hydrationAttempts = 0
    private var hydrationJob: Job? = null

    fun setForeground(value: Boolean) {
        foreground = value
        if (!value) {
            hydrationJob?.cancel(); hydrationJob = null
            mutableState.update { it.copy(historyHydrating = false) }
        }
    }

    private class Page(val conversationId: String, val title: String?, val messages: List<ConversationMessage>,
        val activeSubmissions: List<ActiveSubmission>, val hasMore: Boolean, val nextAfterSequence: Int, val nextBeforeSequence: Int)
    private fun TaskConversationPage.page() = Page(conversationId, title, messages, activeSubmissions, hasMore, nextAfterSequence, nextBeforeSequence)
    private fun ConversationPage.page() = Page(conversationId, null, messages, activeSubmissions, hasMore, nextAfterSequence, nextBeforeSequence)
    private suspend fun after(sequence: Int) = if (taskId == null) client.conversation(sequence).page() else client.taskConversation(taskId, sequence).page()
    private suspend fun before(sequence: Long) = if (taskId == null) client.conversationBefore(sequence).page() else client.taskConversationBefore(taskId, sequence).page()
    /** Server pages win over what is shown; everything else stays. */
    private fun merge(current: List<ConversationMessage>, incoming: List<ConversationMessage>): List<ConversationMessage> {
        val byId = linkedMapOf<String, ConversationMessage>()
        current.forEach { byId[it.id] = it }; incoming.forEach { byId[it.id] = it }
        return byId.values.sortedWith(compareBy({ it.sequence }, { it.id }))
    }
    private suspend fun olderAvailable(messages: List<ConversationMessage>): Boolean {
        val oldest = messages.minOfOrNull { it.sequence } ?: return !(reachedStart || cache.reachedStart())
        return !(reachedStart || cache.reachedStart()) || cache.before(oldest, 1).isNotEmpty()
    }
    /** Shows the stored tail at once, reads only what this device has not seen, then follows any reply still running. */
    suspend fun refresh(): Unit = refreshHistory(resetHydration = true)
    private suspend fun refreshHistory(resetHydration: Boolean): Unit = inSession { operationMutex.withLock {
        if (resetHydration) { hydrationAttempts = 0; hydrationJob?.cancel(); hydrationJob = null }
        mutableState.update { it.copy(loading = true) }
        try {
            assertOwner()
            var pending = store.load(accountId, taskId)
            assertOwner()
            mutableState.update { it.copy(hasPendingMessage = pending != null,
                pendingVoice = pending?.voice?.takeIf { pending?.receipt == null }?.let { voice -> PendingVoiceState(voice.command.clientMessageId, false) }) }
            if (!hydrated) {
                val cached = cache.latest()
                assertOwner()
                if (cached.isNotEmpty()) {
                    hydrated = true
                    val shown = merge(mutableState.value.messages, cached)
                    val id = cache.conversationId(); val storedTitle = cache.title(); val hasOlder = olderAvailable(shown)
                    mutableState.update { it.copy(conversationId = id ?: it.conversationId, title = storedTitle ?: it.title, messages = shown, loading = false, hasOlder = hasOlder) }
                }
            }
            var fetched: List<ConversationMessage>
            var active: List<ActiveSubmission>
            var title: String?
            var conversationId: String
            while (true) {
                fetched = emptyList(); active = emptyList(); title = null; conversationId = cache.conversationId() ?: ""
                val newest = cache.newestSequence()
                var replaced = false
                if (newest != null) {
                    // Everything after the newest stored message, re-reading a reply that was still running.
                    val unfinished = mutableState.value.messages.filter { it.status !in TERMINAL_MESSAGE_STATUSES }.minOfOrNull { it.sequence - 1 }
                    var after = minOf(newest, unfinished ?: newest).coerceAtLeast(0)
                    while (true) {
                        val page = after(after)
                        assertOwner()
                        if (replacedBy(page)) { replaced = true; break }
                        cache.store(page.messages); page.title?.let { cache.setTitle(it) }
                        fetched = fetched + page.messages; active = page.activeSubmissions; title = page.title; conversationId = page.conversationId
                        if (!page.hasMore) break
                        if (page.nextAfterSequence <= after) throw ProtocolException("History pagination did not advance")
                        after = page.nextAfterSequence
                    }
                } else {
                    val page = before(NEWEST_SEQUENCE)
                    assertOwner()
                    if (replacedBy(page)) { replaced = true } else {
                        cache.store(page.messages); page.title?.let { cache.setTitle(it) }
                        if (!page.hasMore) markReachedStart()
                        fetched = page.messages; active = page.activeSubmissions; title = page.title; conversationId = page.conversationId
                    }
                }
                if (!replaced) break
            }
            assertOwner()
            if (pending?.receipt != null && (mutableState.value.messages + fetched).any { it.id == pending!!.receipt!!.messageId }) {
                store.remove(accountId, taskId); pending = null
            }
            // Accepted receipt remains recoverable even if a page predates the new server message.
            pending?.receipt?.let { receipt ->
                if (active.none { it.submissionId == receipt.submissionId }) {
                    val run = client.submission(receipt.submissionId)
                    assertOwner()
                    if (!run.isTerminal) active = active + ActiveSubmission(run.submissionId, run.messageId, run.status)
                }
            }
            val visibleMessages = merge(mutableState.value.messages, fetched).toMutableList()
            pending?.receipt?.let { receipt ->
                // A lagging history page must not erase text we already have an
                // acceptance receipt for, or authorize removal of its audio.
                if (visibleMessages.none { it.id == receipt.messageId }) visibleMessages += ConversationMessage(
                    receipt.messageId, "user", (visibleMessages.maxOfOrNull { it.sequence } ?: 0) + 1,
                    pending!!.acceptedVoiceText ?: pending!!.pending!!.command.text, "completed",
                    pending!!.clientContext?.currentDate ?: java.time.Instant.now().toString())
            }
            val hasOlder = olderAvailable(visibleMessages)
            val missingContent = active.isEmpty() && visibleMessages.isNotEmpty() &&
                visibleMessages.all { it.text.isBlank() && it.parts.isEmpty() } &&
                visibleMessages.any { it.role == "assistant" && it.status == "completed" }
            val retryContent = missingContent && foreground && hydrationAttempts < 3
            generation++
            subscriptions.values.forEach { it.cancel() }; subscriptions.clear()
            hydrated = true
            mutableState.value = ConversationState(conversationId, title ?: mutableState.value.title, visibleMessages,
                busy = active.isNotEmpty(), loading = false, hasPendingMessage = pending != null,
                activeSubmissionIds = active.map { it.submissionId }.toSet(),
                pendingVoice = pending?.voice?.takeIf { pending?.receipt == null }?.let { PendingVoiceState(it.command.clientMessageId, false) },
                hasOlder = hasOlder, historyHydrating = retryContent,
                connectionLost = missingContent && !retryContent, sendError = mutableState.value.sendError)
            active.forEach { observe(it) }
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
          catch (error: Exception) { mutableState.update { it.copy(loading = false, historyHydrating = false, connectionLost = true) } }
    } }
    /** The account's conversation was replaced; what this device stored is another conversation's. */
    private suspend fun replacedBy(page: Page): Boolean {
        val known = cache.conversationId()
        if (known == null) { cache.setConversationId(page.conversationId); return false }
        if (known == page.conversationId) return false
        cache.reset()
        hydrated = false
        reachedStart = false
        mutableState.update { it.copy(messages = emptyList(), hasOlder = false) }
        return true
    }
    /** Loads the page before the oldest shown message, from this device when it has it and from the server otherwise. */
    suspend fun loadOlder() = inSession { operationMutex.withLock {
        val current = mutableState.value
        val oldest = current.messages.minOfOrNull { it.sequence }
        if (!hydrated || !current.hasOlder || current.loadingOlder || oldest == null) return@withLock
        mutableState.update { it.copy(loadingOlder = true) }
        try {
            assertOwner()
            var older = cache.before(oldest)
            if (older.size < CONVERSATION_PAGE_SIZE && !reachedStart && !cache.reachedStart()) {
                val page = before((older.firstOrNull()?.sequence ?: oldest).toLong())
                assertOwner()
                cache.store(page.messages)
                if (!page.hasMore) markReachedStart()
                older = page.messages + older
            }
            assertOwner()
            val merged = merge(mutableState.value.messages, older)
            val hasOlder = olderAvailable(merged)
            mutableState.update { it.copy(messages = merged, hasOlder = hasOlder, loadingOlder = false) }
        } catch (cancelled: CancellationException) { mutableState.update { it.copy(loadingOlder = false) }; throw cancelled }
          catch (error: Exception) { mutableState.update { it.copy(loadingOlder = false, connectionLost = true) } }
    } }
    suspend fun send(text: String, attachmentIds: List<String> = emptyList()) = inSession { operationMutex.withLock {
        assertOwner()
        check(store.load(accountId, taskId) == null) { "Retry the pending message before sending another" }
        val command = MessageCommand.create(text, attachmentIds = attachmentIds).copy(steer = true)
        val pending = PendingMessage(accountId, command, taskId, if (taskId == null) deviceId() else null)
        assertOwner()
        store.save(OutboxEntry(pending))
        transmit(OutboxEntry(pending))
    } }
    /** True means this exact clip was durably admitted locally, even if its response is lost. */
    suspend fun sendVoice(clip: VoiceClip): Boolean = inSession {
        if (taskId != null || state.value.sending || state.value.loading) return@inSession false
        operationMutex.withLock {
            assertOwner()
            if (state.value.sending || state.value.loading || store.load(accountId, taskId) != null) return@withLock false
            val pending = PendingVoiceMessage(accountId, VoiceMessageCommand.create(clip).copy(steer = true), deviceId())
            assertOwner()
            val entry = OutboxEntry(voice = pending)
            store.save(entry)
            assertOwner()
            transmit(entry)
            true
        }
    }
    suspend fun retryPending() = inSession {
        val hadPending = operationMutex.withLock {
            assertOwner()
            val entry = store.load(accountId, taskId)
            if (entry == null) false else { transmit(entry); true }
        }
        // A history/stream error can occur after acceptance cleared the outbox.
        // Retry must reattach to the existing run, never submit its prompt again.
        if (!hadPending) refresh()
    }
    private suspend fun transmit(entry: OutboxEntry) {
        assertOwner()
        mutableState.update { it.copy(busy = true, sending = true, sendError = null, hasPendingMessage = true,
            pendingVoice = entry.voice?.takeIf { entry.receipt == null }?.let { voice -> PendingVoiceState(voice.command.clientMessageId, true) }) }
        var accepted = entry
        try {
            if (accepted.receipt == null) {
                accepted = if (entry.voice != null) {
                    val voice = entry.voice.send(client)
                    entry.copy(receipt = MessageReceipt(voice.messageId, voice.submissionId), acceptedVoiceText = voice.text)
                } else entry.copy(receipt = entry.pending!!.send(client))
                assertOwner()
                store.save(accepted)
            }
            assertOwner()
            val receipt = accepted.receipt!!
            // A legacy persisted command without a submission time stays undated.
            val createdAt = entry.clientContext?.currentDate
            val user = ConversationMessage(receipt.messageId, "user", (mutableState.value.messages.maxOfOrNull { it.sequence } ?: 0) + 1,
                accepted.acceptedVoiceText ?: entry.pending!!.command.text, "completed", createdAt)
            mutableState.update { old -> old.copy(messages = if (old.messages.any { it.id == user.id }) old.messages else old.messages + user,
                activeSubmissionIds = old.activeSubmissionIds + receipt.submissionId, pendingVoice = null, sending = false) }
            val run = client.submission(receipt.submissionId)
            assertOwner()
            if (run.isTerminal) {
                mutableState.update { it.copy(busy = false, activeSubmissionIds = it.activeSubmissionIds - run.submissionId) }
                sessionScope.launch { refresh() }
            } else {
                observe(ActiveSubmission(run.submissionId, run.messageId, run.status))
                // Confirm history and release the outbox while this reply is still running.
                sessionScope.launch { refresh() }
            }
        } catch (cancelled: CancellationException) {
            if (sessionJob.isActive) mutableState.update { it.copy(busy = it.activeSubmissionIds.isNotEmpty(), sending = false, pendingVoice = it.pendingVoice?.copy(transcribing = false)) }
            throw cancelled
        } catch (error: Exception) {
            assertOwner()
            val empty = entry.voice != null && accepted.receipt == null && error is ApiException && error.statusCode == 422 && error.code == "empty_transcript"
            if (empty) { store.remove(accountId, taskId); assertOwner() }
            // The saved message stays for an explicit Retry; only a server answer explains the failure.
            mutableState.update { it.copy(busy = it.activeSubmissionIds.isNotEmpty(), sending = false, sendError = (error as? ApiException)?.message, hasPendingMessage = !empty,
                pendingVoice = if (empty || accepted.receipt != null) null else entry.voice?.let { voice -> PendingVoiceState(voice.command.clientMessageId, false) }) }
        }
    }
    /** A device recovery admits a server-owned follow-up without resending the user's message. */
    suspend fun followSubmission(submissionId: String) = inSession {
        refresh()
        operationMutex.withLock {
            assertOwner()
            if (submissionId in mutableState.value.activeSubmissionIds) return@withLock
            val run = client.submission(submissionId)
            assertOwner()
            if (!run.isTerminal) {
                mutableState.update { it.copy(activeSubmissionIds = it.activeSubmissionIds + submissionId, busy = true) }
                observe(ActiveSubmission(run.submissionId, run.messageId, run.status))
            }
        }
    }
    private fun observe(active: ActiveSubmission) {
        subscriptions.remove(active.submissionId)?.cancel()
        val observedGeneration = generation
        subscriptions[active.submissionId] = sessionScope.launch {
            try {
                client.streamSubmission(active.submissionId).collect { stream ->
                    assertOwner()
                    if (generation != observedGeneration) return@collect
                    val messageId = stream.messageId ?: return@collect
                    mutableState.update { old ->
                        val existing = old.messages.firstOrNull { it.id == messageId }
                        val message = ConversationMessage(messageId, "assistant", existing?.sequence ?: ((old.messages.maxOfOrNull { it.sequence } ?: 0) + 1),
                            stream.text, stream.status ?: active.status, if (existing != null) existing.createdAt else java.time.Instant.now().toString(),
                            parts = if (stream.files.isEmpty() && stream.tools.isEmpty()) existing?.parts.orEmpty() else
                                stream.files.map { it.part() } + stream.tools.map { it.part() })
                        val terminal = stream.done || stream.status in setOf("completed", "failed", "cancelled")
                        val ids = if (terminal) old.activeSubmissionIds - active.submissionId else old.activeSubmissionIds
                        old.copy(messages = old.messages.filterNot { it.id == messageId } + message, steps = stream.steps, tools = stream.tools,
                            activeSubmissionIds = ids, busy = ids.isNotEmpty())
                    }
                }
                // Fetch persisted final text/status, and clear an outbox only after history proves acceptance.
                sessionScope.launch { refresh() }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (error: Exception) { if (generation == observedGeneration) mutableState.update { it.copy(busy = false, connectionLost = true) } }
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
