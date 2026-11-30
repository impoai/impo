package ai.impo.client

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException

class DurableTaskCreator(
    private val client: ImpoClient,
    private val accountId: String,
    private val store: ConversationOutboxStore,
    private val echoNoteId: String? = null,
) {
    private val mutex = Mutex()
    private val creationLane = echoNoteId?.let { "__echo_question__:$it" } ?: "__task_creation__"
    private val deliveryScope = accountId + "/" + creationLane
    private val mutableState = MutableStateFlow<OutboxEntry?>(null)
    val state = mutableState.asStateFlow()
    suspend fun pendingCommand(): MessageCommand? = mutex.withLock {
        assertOwner()
        val saved = store.load(accountId, creationLane)
        val entry = mutableState.value?.takeIf { it.taskReceipt != null && it.clientMessageId == saved?.clientMessageId } ?: saved
        if (entry != null) {
            val delivery = entry.outgoing(deliveryScope).delivery
            mutableState.value = entry.copy(delivery = delivery.event("restored"))
        }
        entry?.pending?.command
    }
    suspend fun create(text: String, attachmentIds: List<String> = emptyList(), feedSource: FeedTaskSource? = null,
        files: List<DeliveredFile> = emptyList(), captured: () -> Unit = {}): TaskReceipt {
        require(text.length <= 4000) { "Task descriptions must be at most 4,000 characters" }
        val command = MessageCommand.create(text, attachmentIds = attachmentIds)
        val provisional = OutboxEntry(PendingMessage(accountId, command, taskId = creationLane), feedSource = feedSource,
            groupFiles = files.toList(), delivery = OutgoingDelivery(deliveryScope, command.clientMessageId, text))
        if (mutableState.value?.taskReceipt == null && mutableState.value != null && (mutableState.value?.delivery?.phase != "failed" || mutableState.value?.delivery?.canRetry == true)) {
            throw IllegalStateException("Recover your pending task before creating another task")
        } else mutableState.value = provisional
        var savedLocally = false
        try { return mutex.withLock {
            assertOwner()
            val saved = store.load(accountId, creationLane)
            if (saved != null) {
                mutableState.value = saved.copy(delivery = saved.outgoing(deliveryScope).delivery.event("restored"))
                throw IllegalStateException("Recover your pending task before creating another task")
            }
            val entry = provisional.also { store.save(it) }
            savedLocally = true
            mutableState.value = entry
            captured()
            submit(entry)
        } } catch (error: Exception) {
            if (!savedLocally && mutableState.value?.clientMessageId == provisional.clientMessageId)
                mutableState.value = provisional.copy(delivery = provisional.delivery!!.event("attemptFailed", attempt = 0, code = "storage", retryable = false))
            throw error
        }
    }
    suspend fun retry(): TaskReceipt? = mutex.withLock {
        assertOwner()
        val saved = store.load(accountId, creationLane)
        val strongest = mutableState.value?.takeIf { it.clientMessageId == saved?.clientMessageId && it.taskReceipt != null } ?: saved
        strongest?.let { submit(it) }
    }
    suspend fun acknowledge(taskId: String) = mutex.withLock {
        assertOwner()
        val saved = store.load(accountId, creationLane) ?: return@withLock
        val entry = mutableState.value?.takeIf { it.taskReceipt != null && it.clientMessageId == saved.clientMessageId } ?: saved
        if (entry.taskReceipt?.taskId != taskId) throw ProtocolException("Task acknowledgment does not match the accepted task")
        try { store.save(entry); bindTarget(entry, entry.taskReceipt!!); store.remove(accountId, creationLane) }
        catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
    }
    private suspend fun submit(original: OutboxEntry): TaskReceipt {
        assertOwner()
        original.taskReceipt?.let { receipt ->
            mutableState.value = original
            try { store.save(original) }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
            try { bindTarget(original, receipt) }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
            return receipt
        }
        val before = original.delivery ?: OutgoingDelivery(deliveryScope, original.clientMessageId, original.pending!!.command.text)
        val entry = original.copy(delivery = before.event("attemptStarted", attempt = before.attempt + 1))
        store.save(entry); mutableState.value = entry
        val receipt = try {
            client.createTask(entry.pending!!.command, echoNoteId, entry.feedSource)
        } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
            assertOwner()
            val permanent = error is ApiException && error.statusCode in setOf(400, 403, 404, 409, 410, 413, 422)
            val failed = entry.copy(delivery = entry.delivery!!.event("attemptFailed", attempt = entry.delivery?.attempt,
                code = (error as? ApiException)?.code ?: "unconfirmed", retryable = !permanent))
            mutableState.value = failed
            if (permanent && (echoNoteId != null || entry.feedSource != null)) store.remove(accountId, creationLane) else runCatching { store.save(failed) }
            throw error
        }
        val accepted = entry.copy(taskReceipt = receipt, delivery = entry.delivery!!.event("receiptAccepted", receiptKey = receipt.submissionId, serverMessageId = receipt.messageId))
        mutableState.value = accepted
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
