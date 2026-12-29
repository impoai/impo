package ai.impo.client

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

const val TASK_CREATION_LANE = "__task_creation__"

/**
 * New Tasks and Rewind note questions. Each lane keeps several creations (contracts/outgoing-delivery.md, Several
 * unsent messages): they leave one at a time in their order, a failed one is set aside until Retry or Delete, and a new
 * one is refused only at [UNSENT_MESSAGE_LIMIT].
 */
class DurableTaskCreator(
    private val client: ImpoClient,
    private val accountId: String,
    private val store: ConversationOutboxStore,
    private val echoNoteId: String? = null,
    private val attachmentUploader: OutgoingAttachmentUploader = OutgoingAttachmentUploader { throw MissingOutgoingAttachment() },
    private val releaseUploads: suspend (OutgoingAttachments) -> Unit = {},
) {
    private val creationLane = echoNoteId?.let { "__echo_question__:$it" } ?: TASK_CREATION_LANE
    private val mutex = store.admissionLock(accountId, creationLane)
    private val queueLock = Mutex()
    private val deliveryScope = accountId + "/" + creationLane
    private val mutableRows = MutableStateFlow<List<OutboxEntry>>(emptyList())
    /** The lane's creations as rows, in their order. */
    val rows = mutableRows.asStateFlow()
    private val mutableState = MutableStateFlow<OutboxEntry?>(null)
    /** The last of [rows]. */
    val state = mutableState.asStateFlow()
    private val known = ConcurrentHashMap<String, OutboxEntry>()
    private val armed = ConcurrentHashMap.newKeySet<String>()
    private val waiters = ConcurrentHashMap.newKeySet<String>()
    private val outcomes = ConcurrentHashMap<String, Result<TaskReceipt>>()
    @Volatile private var inFlight: String? = null

    /** Shows the saved creations again, as a restart does; returns the first saved one, accepted or not. */
    suspend fun pendingCommand(): MessageCommand? = queueLock.withLock {
        assertOwner()
        val saved = savedQueue()
        val ids = saved.map { it.clientMessageId }.toSet()
        val kept = mutableRows.value.filter { it.clientMessageId !in ids && (it.taskReceipt != null || it.delivery?.phase == "failed") }
        show(kept + saved.map { entry ->
            val shown = mutableRows.value.firstOrNull { it.clientMessageId == entry.clientMessageId }
            when {
                entry.clientMessageId == inFlight || entry.clientMessageId in armed -> shown ?: entry
                entry.waitingForUploads -> entry
                else -> entry.copy(delivery = entry.outgoing(deliveryScope).delivery.event("restored"))
            }
        })
        saved.firstOrNull()?.pending?.command
    }

    suspend fun create(text: String, attachmentIds: List<String> = emptyList(), feedSource: FeedTaskSource? = null,
        files: List<DeliveredFile> = emptyList(), uploads: OutgoingAttachments? = null,
        stage: suspend () -> Unit = {}, captured: () -> Unit = {}): TaskReceipt {
        require(text.length <= 32_768) { "Task descriptions must be at most 32,768 characters" }
        val command = MessageCommand.create(text, attachmentIds = attachmentIds)
        val provisional = OutboxEntry(PendingMessage(accountId, command, taskId = creationLane), feedSource = feedSource,
            groupFiles = files.toList(), delivery = OutgoingDelivery(deliveryScope, command.clientMessageId, text),
            uploads = uploads, queued = uploads != null)
        val id = provisional.clientMessageId
        var savedLocally = false
        try {
            queueLock.withLock {
                assertOwner()
                val saved = savedQueue()
                if (queueOf(saved).capture(id) == null) throw ClientNoticeException(ClientNotice.Local.TooManyUnsentMessages)
                val ids = saved.map { it.clientMessageId }.toSet()
                show(mutableRows.value.filterNot { it.taskReceipt != null && it.clientMessageId !in ids } + provisional)
                stage()
                assertOwner()
                store.save(provisional)
                savedLocally = true
                armed += id
                waiters += id
                captured()
            }
        } catch (error: Exception) {
            if (!savedLocally) {
                val refused = (error as? ClientNoticeException)?.notice == ClientNotice.Local.TooManyUnsentMessages
                if (refused) show(mutableRows.value.filterNot { it.clientMessageId == id })
                else if (mutableRows.value.any { it.clientMessageId == id })
                    showing(provisional.copy(delivery = provisional.delivery!!.event("attemptFailed", attempt = 0, code = "storage", retryable = false)))
            }
            throw error
        }
        return outcome(id)
    }

    /** Retries the first saved creation that allows it: an accepted one returns its receipt without another request. */
    suspend fun retry(): TaskReceipt? {
        val next = queueLock.withLock {
            assertOwner()
            val saved = savedQueue()
            val queue = queueOf(saved)
            saved.firstOrNull { it.taskReceipt != null || queue.canRetry(it.clientMessageId) }
        } ?: return null
        return if (next.taskReceipt != null) mutex.withLock { assertOwner(); submit(savedQueue().firstOrNull { it.clientMessageId == next.clientMessageId } ?: next) }
        else retry(next.clientMessageId)
    }

    /** Retry of one failed creation: the same client message ID leaves after the ones before the tap; its row moves to the end. */
    suspend fun retry(clientId: String): TaskReceipt? {
        val moved = queueLock.withLock {
            assertOwner()
            val saved = savedQueue()
            val entry = saved.firstOrNull { it.clientMessageId == clientId }
            if (entry == null || !queueOf(saved).canRetry(clientId)) return@withLock false
            val ready = entry.copy(queued = entry.uploads != null,
                delivery = entry.outgoing(deliveryScope).delivery.copy(phase = "preparing", failureCode = null, retryable = false))
            store.saveLast(ready)
            armed += clientId
            waiters += clientId
            show(mutableRows.value.filterNot { it.clientMessageId == clientId } + ready)
            true
        }
        return if (moved) outcome(clientId) else null
    }

    suspend fun dismissFailed(clientId: String) = queueLock.withLock {
        assertOwner()
        if (mutableRows.value.none { it.clientMessageId == clientId && it.delivery?.phase == "failed" }) return@withLock
        val saved = savedQueue().firstOrNull { it.clientMessageId == clientId }
        if (saved != null) {
            if (saved.taskReceipt != null || saved.hasAdmission) return@withLock
            store.removeMessage(accountId, creationLane, clientId)
            saved.uploads?.let { releaseUploads(it) }
            assertOwner()
        }
        armed.remove(clientId)
        show(mutableRows.value.filterNot { it.clientMessageId == clientId })
    }

    suspend fun acknowledge(taskId: String) = queueLock.withLock {
        assertOwner()
        val saved = savedQueue()
        if (saved.isEmpty()) return@withLock
        val entry = saved.firstOrNull { it.taskReceipt?.taskId == taskId }
            ?: throw ProtocolException("Task acknowledgment does not match the accepted task")
        try { store.save(entry); bindTarget(entry, entry.taskReceipt!!); store.removeMessage(accountId, creationLane, entry.clientMessageId); known.remove(entry.clientMessageId) }
        catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
    }

    suspend fun resumeUploads(clientId: String): TaskReceipt? {
        val ready = queueLock.withLock {
            assertOwner()
            val saved = savedQueue()
            if (saved.firstOrNull { it.clientMessageId == clientId }?.waitingForUploads != true || queueOf(saved).next != clientId) return@withLock false
            waiters += clientId
            true
        }
        return if (ready) outcome(clientId) else null
    }

    private suspend fun outcome(clientId: String): TaskReceipt {
        try {
            mutex.withLock { drain() }
            outcomes.remove(clientId)?.let { return it.getOrThrow() }
            return savedQueue().firstOrNull { it.clientMessageId == clientId }?.taskReceipt
                ?: throw java.io.IOException("This creation is not confirmed yet")
        } finally { waiters.remove(clientId); outcomes.remove(clientId) }
    }

    private suspend fun drain() {
        val tried = HashSet<String>()
        while (true) {
            assertOwner()
            val entries = savedQueue()
            val next = queueOf(entries).next ?: break
            if (!tried.add(next)) break
            armed.remove(next)
            inFlight = next
            val result = try { Result.success(submit(entries.first { it.clientMessageId == next })) }
                catch (cancelled: CancellationException) { armed += next; throw cancelled }
                catch (error: Exception) { Result.failure(error) }
                finally { inFlight = null }
            if (next in waiters) outcomes[next] = result
        }
    }

    private suspend fun savedQueue(): List<OutboxEntry> = store.loadAll(accountId, creationLane).map { known[it.clientMessageId] ?: it }
    private fun queueOf(entries: List<OutboxEntry>) = OutgoingQueue(entries.map { entry ->
        val phase = when {
            entry.taskReceipt != null || entry.hasAdmission -> "accepted"
            entry.clientMessageId == inFlight -> "sending"
            entry.waitingForUploads || (entry.clientMessageId in armed && entry.delivery?.phase == "preparing") -> "preparing"
            else -> "failed"
        }
        OutgoingQueue.Entry(entry.clientMessageId, phase, phase == "failed" && entry.delivery?.let { it.phase != "failed" || it.retryable } != false)
    })
    private fun show(rows: List<OutboxEntry>) { mutableRows.value = rows; mutableState.value = rows.lastOrNull() }
    private fun showing(entry: OutboxEntry) {
        val rows = mutableRows.value
        show(if (rows.any { it.clientMessageId == entry.clientMessageId }) rows.map { if (it.clientMessageId == entry.clientMessageId) entry else it } else rows + entry)
    }

    private suspend fun submit(original: OutboxEntry): TaskReceipt {
        assertOwner()
        original.taskReceipt?.let { receipt ->
            showing(original)
            try { store.save(original) }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
            try { bindTarget(original, receipt) }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
            return receipt
        }
        val prepared = try { original.prepareUploads(attachmentUploader) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            assertOwner()
            val failed = original.uploadFailed(deliveryScope, error)
            store.save(failed); showing(failed)
            throw error
        }
        assertOwner()
        val before = prepared.delivery ?: OutgoingDelivery(deliveryScope, prepared.clientMessageId, prepared.pending!!.command.text)
        val entry = prepared.copy(delivery = before.beginPersistedAttempt())
        store.save(entry); showing(entry)
        if (!original.uploadsReady) original.uploads?.let { releaseUploads(it) }
        val receipt = try {
            client.createTask(entry.pending!!.command, echoNoteId, entry.feedSource)
        } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
            assertOwner()
            val permanent = definitiveSendRefusal(error)
            val failed = entry.copy(delivery = entry.delivery!!.event("attemptFailed", attempt = entry.delivery.attempt,
                code = (error as? ApiException)?.code ?: "unconfirmed", retryable = !permanent))
            showing(failed)
            if (permanent && (echoNoteId != null || entry.feedSource != null)) store.removeMessage(accountId, creationLane, entry.clientMessageId)
            else runCatching { store.save(failed) }
            throw error
        }
        val accepted = entry.copy(taskReceipt = receipt, delivery = entry.delivery!!.event("receiptAccepted", receiptKey = receipt.submissionId, serverMessageId = receipt.messageId),
            uploads = null, uploadsReady = false)
        known[accepted.clientMessageId] = accepted
        showing(accepted)
        assertOwner()
        try { store.save(accepted) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
        try { bindTarget(accepted, receipt) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
        return receipt
    }
    private suspend fun bindTarget(accepted: OutboxEntry, receipt: TaskReceipt) {
        val target = accepted.copy(pending = accepted.pending!!.copy(taskId = receipt.taskId), taskReceipt = null,
            receipt = MessageReceipt(receipt.messageId, receipt.submissionId))
        val existing = store.loadDeliveries(accountId, receipt.taskId)
        store.saveDeliveries(accountId, receipt.taskId, (existing + target).distinctBy { it.clientMessageId })
    }
    private suspend fun assertOwner() {
        currentCoroutineContext().ensureActive()
        if (client.currentAccountId() != accountId) throw AccountChangedException()
        currentCoroutineContext().ensureActive()
    }
}
