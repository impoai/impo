package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
import kotlinx.coroutines.withContext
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

private val deliveryStorageRecovery = ClientNotice.Local.SavedMessagesUnreadable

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
    /**
     * Main Chat only: saved with no request in flight, because the account was recovering or the last attempt had no
     * answer. It is sent once, under the same clientMessageId, when the account and connection are back
     * ([ConversationSession.deliverQueued]); it survives a restart. An attempt that started is restored as unconfirmed.
     */
    val queued: Boolean = false,
    val uploads: OutgoingAttachments? = null,
    val uploadsReady: Boolean = false,
    /** What a Group voice message sends; every retry sends these bytes again. */
    val clip: VoiceClip? = null,
    /** The same message before it is encoded, and until its staged file is gone. */
    val recording: VoiceRecording? = null,
) {
    init {
        require((pending != null) != (voice != null)) { "An outbox must contain exactly one command" }
        require(voice == null || taskReceipt == null)
        require(voice == null || receipt == null || acceptedVoiceText != null)
        require(route == MainChatRoute.Agent || (pending?.taskId == null && taskReceipt == null))
        require(uploads == null || pending != null && uploads.files.all { it.id in pending.command.attachmentIds })
        require(!isGroupVoice || pending != null && pending.taskId == null && route == MainChatRoute.Members)
        if (acceptedVoiceText != null) { require(voice != null && receipt != null); validateVoiceText(acceptedVoiceText) }
    }
    internal val isGroupVoice get() = clip != null || recording != null
    val hasAdmission get() = receipt != null || groupReceipt != null
    val fileRefused get() = !hasAdmission && delivery?.phase == "failed" && delivery.failureCode == DRIVE_FILE_UNAVAILABLE && clientContext?.file != null
    val unconfirmed get() = !hasAdmission && !fileRefused
    /** Waits on this device for [ConversationSession.deliverQueued]: queued, never answered, no attempt running. */
    val waiting get() = queued && !hasAdmission && delivery?.phase == "preparing"
    val accountId get() = pending?.accountId ?: voice!!.accountId
    val taskId get() = pending?.taskId
    val clientMessageId get() = pending?.command?.clientMessageId ?: voice!!.command.clientMessageId
    val clientContext get() = pending?.command?.clientContext ?: voice?.command?.clientContext
}
interface ConversationOutboxStore {
    fun admissionLock(accountId: String, taskId: String?): Mutex = Mutex()
    /** The first saved message of the conversation; a lane that holds one message has only this one. */
    suspend fun load(accountId: String, taskId: String?): OutboxEntry?
    /** Saves [entry] in its place among its conversation's saved messages, or last when it is new. */
    suspend fun save(entry: OutboxEntry)
    /** Removes the first saved message. */
    suspend fun remove(accountId: String, taskId: String?)
    /** Every saved message of the conversation, in the order they leave (contracts/outgoing-delivery.md, Several unsent messages). */
    suspend fun loadAll(accountId: String, taskId: String?): List<OutboxEntry> = listOfNotNull(load(accountId, taskId))
    /** Saves [entry] after every other saved message of its conversation, as Retry does. */
    suspend fun saveLast(entry: OutboxEntry) = save(entry)
    /** Removes only the saved message [clientMessageId]. */
    suspend fun removeMessage(accountId: String, taskId: String?, clientMessageId: String) {
        if (load(accountId, taskId)?.clientMessageId == clientMessageId) remove(accountId, taskId)
    }
    suspend fun loadDeliveries(accountId: String, taskId: String?): List<OutboxEntry> = emptyList()
    suspend fun saveDeliveries(accountId: String, taskId: String?, entries: List<OutboxEntry>) {}
    suspend fun recoveryNotice(accountId: String, taskId: String?): ClientNotice? = null
}
/** Files contain message content, never authentication tokens; app supplies its private files directory. */
class FileConversationOutboxStore(private val directory: File) : ConversationOutboxStore {
    private val lock = Mutex()
    private val admissions = java.util.concurrent.ConcurrentHashMap<Pair<String, String?>, Mutex>()
    override fun admissionLock(accountId: String, taskId: String?): Mutex = admissions.getOrPut(accountId to taskId) { Mutex() }

    suspend fun waitingUploads(origin: String): List<OutboxEntry> = lock.withLock {
        directory.listFiles().orEmpty().asSequence().filter { it.name.matches(pendingFile) }
            .flatMap { file ->
                savedEntries(file).filter { it.uploads?.origin == origin && it.waitingForUploads && readableEntry(it, it.accountId, it.taskId) &&
                    file == this.file(it.accountId, it.taskId) }
            }.toList()
    }
    private val pendingFile = Regex("[0-9a-f]{64}\\.json")
    /** A pending file's messages: an older version's one message, or the list; values this version cannot read are left out. */
    private fun savedEntries(file: File): List<OutboxEntry> = runCatching {
        when (val value = ProtocolJson.parseToJsonElement(file.readText(Charsets.UTF_8))) {
            is JsonArray -> value.mapNotNull { runCatching { ProtocolJson.decodeFromJsonElement(OutboxEntry.serializer(), it) }.getOrNull() }
            else -> listOf(ProtocolJson.decodeFromJsonElement(OutboxEntry.serializer(), value))
        }
    }.getOrDefault(emptyList())

    private val visibleDeliveries = mutableMapOf<Pair<String, String?>, List<OutboxEntry>>()
    private val opaqueDeliveries = mutableMapOf<Pair<String, String?>, List<JsonElement>>()
    private val unreadableDeliveries = mutableSetOf<Pair<String, String?>>()
    private val unreadablePending = mutableSetOf<Pair<String, String?>>()
    private val opaquePending = mutableMapOf<Pair<String, String?>, List<JsonElement>>()
    private fun readableEntry(row: OutboxEntry, accountId: String, taskId: String?) = row.accountId == accountId && row.taskId == taskId &&
        row.delivery?.let { it.clientId != row.clientMessageId || !it.scope.startsWith("$accountId/") || it.attempt < 0 } != true &&
        row.receipt?.let { it.messageId.isBlank() || it.submissionId.isBlank() } != true &&
        row.taskReceipt?.let { it.messageId.isBlank() || it.submissionId.isBlank() || it.taskId.isBlank() } != true &&
        row.groupReceipt?.let { it.messageId.isBlank() || it.sequence < 1 } != true &&
        (row.delivery?.phase != "accepted" || row.hasAdmission || row.taskReceipt != null)
    suspend fun deleteAccount(accountId: String) = deleteAccounts { it == accountId }
    /** Removes the messages of every account key [matches] names: a person's own and those of their Groups. */
    suspend fun deleteAccounts(matches: (String) -> Boolean) = lock.withLock {
        visibleDeliveries.keys.removeAll { matches(it.first) }
        opaqueDeliveries.keys.removeAll { matches(it.first) }
        unreadableDeliveries.removeAll { matches(it.first) }; unreadablePending.removeAll { matches(it.first) }
        opaquePending.keys.removeAll { matches(it.first) }
        for (target in directory.listFiles().orEmpty().filter { it.name.startsWith("delivery-") }) {
            val entries = runCatching { ProtocolJson.decodeFromString<List<OutboxEntry>>(target.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
            if (entries.all { matches(it.accountId) } && target.exists() && !target.delete()) throw java.io.IOException("Could not remove saved message delivery")
        }
        for (file in directory.listFiles().orEmpty().filter { !it.name.startsWith("delivery-") && (it.name.endsWith(".json") || it.name.endsWith(".json.tmp")) }) {
            if (savedEntries(file).any { matches(it.accountId) } && file.exists() && !file.delete()) throw java.io.IOException("Could not remove this account's pending messages")
        }
    }
    /** How many messages (and Task creations) of [accountId] wait to be accepted. */
    suspend fun count(accountId: String): Int = lock.withLock {
        directory.listFiles().orEmpty().filter { it.name.matches(pendingFile) }.sumOf { file -> savedEntries(file).count { it.accountId == accountId } }
    }
    override suspend fun loadDeliveries(accountId: String, taskId: String?): List<OutboxEntry> = lock.withLock { readDeliveries(accountId, taskId) }
    private fun readDeliveries(accountId: String, taskId: String?): List<OutboxEntry> {
        val key = accountId to taskId
        val target = File(directory, "delivery-" + file(accountId, taskId).name)
        val rows = mutableListOf<OutboxEntry>()
        val opaque = mutableListOf<JsonElement>()
        try {
            val values = if (target.exists()) ProtocolJson.parseToJsonElement(target.readText(Charsets.UTF_8)) as? JsonArray
                ?: throw java.io.IOException(deliveryStorageRecovery.name) else JsonArray(emptyList())
            for (value in values) {
                val row = runCatching { ProtocolJson.decodeFromJsonElement(OutboxEntry.serializer(), value)
                    .takeIf { (it.hasAdmission || it.fileRefused) && readableEntry(it, accountId, taskId) } }.getOrNull()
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
    override suspend fun recoveryNotice(accountId: String, taskId: String?): ClientNotice? = lock.withLock {
        val key = accountId to taskId
        if (key in unreadablePending || key in unreadableDeliveries || opaqueDeliveries[key].orEmpty().isNotEmpty() ||
            opaquePending[key].orEmpty().isNotEmpty()) deliveryStorageRecovery else null
    }
    override suspend fun saveDeliveries(accountId: String, taskId: String?, entries: List<OutboxEntry>) = lock.withLock {
        require(entries.all { it.accountId == accountId && it.taskId == taskId && (it.hasAdmission || it.fileRefused) })
        val key = accountId to taskId
        readDeliveries(accountId, taskId)
        visibleDeliveries[key] = entries
        if (key in unreadableDeliveries) throw java.io.IOException(deliveryStorageRecovery.name)
        directory.mkdirs()
        val target = File(directory, "delivery-" + file(accountId, taskId).name)
        val temporary = File(directory, target.name + ".tmp")
        FileOutputStream(temporary).use { it.write(JsonArray(opaqueDeliveries[key].orEmpty() + entries.map { row -> ProtocolJson.encodeToJsonElement(row) }).toString().toByteArray(Charsets.UTF_8)); it.fd.sync() }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        Unit
    }
    override suspend fun load(accountId: String, taskId: String?): OutboxEntry? = lock.withLock { readPending(accountId, taskId).firstOrNull() }
    override suspend fun loadAll(accountId: String, taskId: String?): List<OutboxEntry> = lock.withLock { readPending(accountId, taskId) }
    /**
     * The conversation's saved messages. A file an older version wrote holds one message; it becomes the first of the
     * list, and the file is written again as a list. Values this version cannot read stay in the file.
     */
    private fun readPending(accountId: String, taskId: String?): List<OutboxEntry> {
        val key = accountId to taskId
        try {
            val target = file(accountId, taskId)
            val value = if (target.exists()) ProtocolJson.parseToJsonElement(target.readText(Charsets.UTF_8)) else JsonArray(emptyList())
            val rows = mutableListOf<OutboxEntry>()
            val opaque = mutableListOf<JsonElement>()
            if (value is JsonArray) for (item in value) {
                val row = runCatching { ProtocolJson.decodeFromJsonElement(OutboxEntry.serializer(), item).takeIf { readableEntry(it, accountId, taskId) } }.getOrNull()
                if (row == null || rows.any { it.clientMessageId == row.clientMessageId }) opaque += item else rows += row
            } else {
                val entry = ProtocolJson.decodeFromJsonElement(OutboxEntry.serializer(), value)
                if (!readableEntry(entry, accountId, taskId)) throw ProtocolException(deliveryStorageRecovery.name)
                rows += entry
            }
            unreadablePending.remove(key)
            opaquePending[key] = opaque
            if (value !is JsonArray) runCatching { writePending(accountId, taskId, rows) }
            return rows
        } catch (error: Exception) {
            unreadablePending += key
            throw java.io.IOException(deliveryStorageRecovery.name, error)
        }
    }
    private fun writePending(accountId: String, taskId: String?, rows: List<OutboxEntry>) {
        val target = file(accountId, taskId)
        val values = opaquePending[accountId to taskId].orEmpty() + rows.map { ProtocolJson.encodeToJsonElement(OutboxEntry.serializer(), it) }
        if (values.isEmpty()) {
            if (target.exists() && !target.delete()) throw java.io.IOException("Could not clear accepted message")
            return
        }
        directory.mkdirs()
        val temporary = File(directory, "${target.name}.tmp")
        FileOutputStream(temporary).use { it.write(JsonArray(values).toString().toByteArray(Charsets.UTF_8)); it.fd.sync() }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
    override suspend fun save(entry: OutboxEntry) = lock.withLock {
        val rows = readPending(entry.accountId, entry.taskId)
        writePending(entry.accountId, entry.taskId, rows.replacing(entry))
    }
    override suspend fun saveLast(entry: OutboxEntry) = lock.withLock {
        val rows = readPending(entry.accountId, entry.taskId)
        writePending(entry.accountId, entry.taskId, rows.filterNot { it.clientMessageId == entry.clientMessageId } + entry)
    }
    override suspend fun remove(accountId: String, taskId: String?) = lock.withLock {
        writePending(accountId, taskId, readPending(accountId, taskId).drop(1))
    }
    override suspend fun removeMessage(accountId: String, taskId: String?, clientMessageId: String) = lock.withLock {
        writePending(accountId, taskId, readPending(accountId, taskId).filterNot { it.clientMessageId == clientMessageId })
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
    private val entries = mutableMapOf<Pair<String, String?>, List<OutboxEntry>>()
    private fun change(accountId: String, taskId: String?, transform: (List<OutboxEntry>) -> List<OutboxEntry>) = synchronized(entries) {
        val rows = transform(entries[accountId to taskId].orEmpty())
        if (rows.isEmpty()) entries.remove(accountId to taskId) else entries[accountId to taskId] = rows
        Unit
    }
    override suspend fun load(accountId: String, taskId: String?) = synchronized(entries) { entries[accountId to taskId]?.firstOrNull() }
    override suspend fun loadAll(accountId: String, taskId: String?) = synchronized(entries) { entries[accountId to taskId].orEmpty() }
    override suspend fun save(entry: OutboxEntry) = change(entry.accountId, entry.taskId) { it.replacing(entry) }
    override suspend fun saveLast(entry: OutboxEntry) = change(entry.accountId, entry.taskId) { rows -> rows.filterNot { it.clientMessageId == entry.clientMessageId } + entry }
    override suspend fun remove(accountId: String, taskId: String?) = change(accountId, taskId) { it.drop(1) }
    override suspend fun removeMessage(accountId: String, taskId: String?, clientMessageId: String) = change(accountId, taskId) { rows -> rows.filterNot { it.clientMessageId == clientMessageId } }
}
private fun List<OutboxEntry>.replacing(entry: OutboxEntry): List<OutboxEntry> {
    val index = indexOfFirst { it.clientMessageId == entry.clientMessageId }
    return if (index < 0) this + entry else toMutableList().also { it[index] = entry }
}
/**
 * A reply whose live stream ended. [sentHere]: it answers a message this session sent, whose send the
 * server accepted while this session was open (`contracts/message-actions.md`, Auto read); a reply already
 * running when the conversation opened, one sent from another device or by another Family member, and a
 * device recovery's follow-up are not.
 */
data class ReplyEnd(val messageId: String, val failed: Boolean, val sentHere: Boolean = false, val completed: Boolean = !failed)
/** A message the person sent from this device. [startsReply] is false for a Group member's message, which no agent answers. */
data class OutgoingMessage(val delivery: OutgoingDelivery, val createdAt: String?, val files: List<DeliveredFile> = emptyList(), val startsReply: Boolean = true,
    /** A Group member's sticker id (contracts/stickers.md); the delivery's text is its emoji. */
    val sticker: String? = null,
    /** The route's `addressedTo`, so a queued or unconfirmed Ask Impo message shows its tag before the server row. */
    val addressedTo: String? = null, val driveFile: DriveFileReference? = null, val spoken: Boolean = false, val voice: VoiceClip? = null,
    val recording: VoiceRecording? = null)
/**
 * A send that got no answer: no HTTP response, an answer that says to try again, a server error or a timeout. The
 * server never saw it or dedupes it by clientMessageId, so sending it again is safe. Any other answer is a refusal.
 */
fun sendWaitsForConnection(error: Throwable): Boolean = when (error) {
    is ApiException -> error.retryable || error.statusCode >= 500 || error.statusCode in setOf(408, 425, 429)
    is ProtocolException -> false
    else -> error is java.io.IOException
}
fun definitiveSendRefusal(error: Throwable): Boolean =
    error is ApiException && error.statusCode in 400..499 && error.statusCode != 401 && !sendWaitsForConnection(error)

fun OutboxEntry.outgoing(scope: String): OutgoingMessage {
    var state = delivery ?: OutgoingDelivery(scope, clientMessageId, acceptedVoiceText ?: pending?.command?.text.orEmpty())
    if (acceptedVoiceText != null) state = state.copy(text = acceptedVoiceText)
    if (groupReceipt != null) state = state.copy(text = groupReceipt.text).event("receiptAccepted", receiptKey = groupReceipt.messageId, serverMessageId = groupReceipt.messageId)
    if (receipt != null) state = state.event("receiptAccepted", receiptKey = receipt.submissionId, serverMessageId = receipt.messageId)
    if (taskReceipt != null) state = state.event("receiptAccepted", receiptKey = taskReceipt.submissionId, serverMessageId = taskReceipt.messageId)
    return OutgoingMessage(state, clientContext?.currentDate, voice?.files ?: groupFiles, startsReply = route != MainChatRoute.Members, sticker = pending?.command?.sticker,
        addressedTo = route.addressedTo, driveFile = clientContext?.file, spoken = voice != null || isGroupVoice, voice = clip,
        recording = recording)
}
/** The outgoing rows with [row] as the one row of its client id, in the place of the row it replaces, else last. */
private fun List<OutgoingMessage>.shows(row: OutgoingMessage): List<OutgoingMessage> =
    if (none { it.delivery.clientId == row.delivery.clientId }) this + row else map { if (it.delivery.clientId == row.delivery.clientId) row else it }
private fun OutgoingMessage.representedBy(messages: List<ConversationMessage>) = messages.any { message ->
    message.author?.self != false && OutgoingDelivery.project(delivery.scope, delivery, listOf(OutgoingDelivery.Message(delivery.scope, message.id, message.role, message.clientMessageId))).matchedServerId == message.id &&
        (delivery.text.isEmpty() || message.text.isNotEmpty()) && files.all { file -> message.files.any { it.fileId == file.fileId } } &&
        (driveFile == null || driveFile.itemId.equals(message.driveFile?.itemId, ignoreCase = true)) &&
        (voice == null || message.voiceNote != null)
}
data class ConversationState(
    val conversationId: String? = null,
    val title: String? = null,
    val messages: List<ConversationMessage> = emptyList(),
    val steps: List<StreamStep> = emptyList(),
    val tools: List<ToolState> = emptyList(),
    val busy: Boolean = false,
    val waitingForReplyContent: Boolean = false,
    val sending: Boolean = false,
    val loading: Boolean = false,
    /** History or a reply stream couldn't be read. A successful read or live update clears it; it never resends. */
    val connectionLost: Boolean = false,
    /** Why the last send didn't go through, when the server said so. */
    val sendError: String? = null,
    /** Why each failed message didn't go through, by client id, when the server said so. */
    val failureReasons: Map<String, String> = emptyMap(),
    /** A saved message the server has not accepted waits: failed, queued or on its way. It never disables Send. */
    val hasPendingMessage: Boolean = false,
    /** How many saved messages the server has not accepted; Send refuses a new one at [UNSENT_MESSAGE_LIMIT]. */
    val unsentMessages: Int = 0,
    val activeSubmissionIds: Set<String> = emptySet(),
    val waitingOnDevice: Set<String> = emptySet(),
    val deviceInvocations: Map<String, Set<String>> = emptyMap(),
    val pendingVoice: PendingVoiceState? = null,
    /** Older messages exist on this device or the server; see [ConversationSession.loadOlder]. */
    val hasOlder: Boolean = false,
    val loadingOlder: Boolean = false,
    val olderFailed: Boolean = false,
    val failedGaps: Set<Int> = emptySet(),
    val historyHydrating: Boolean = false,
    /** The last reply that finished (not stopped) while this session streamed it; drives the completion haptic. */
    val replyEnded: ReplyEnd? = null,
    /** The person's last question to the agent that the server took while this session was open; not one to a gadget. */
    val question: AcceptedQuestion? = null,
    /** Set for a conversation branched from Main Chat; each read of the conversation replaces it. */
    val branch: ConversationBranch? = null,
    /** The reader's role in a shared gadget's conversation; each read of the conversation replaces it. */
    val access: ConversationAccess? = null,
    val hasSavedMessageReceipt: Boolean = false,
    val outgoing: List<OutgoingMessage> = emptyList(),
    /** The rows of the list, top to bottom (contracts/timeline.md). The list draws them one to one, keyed by `key`. */
    val entries: List<TimelineEntry<OutgoingMessage>> = emptyList(),
    /** The session's name for the change that last changed [entries]; the jump log reports it as the reason. */
    val timelineEvent: String = "open",
    val deliveryRecovery: ClientNotice? = null,
    /**
     * The first read of the server's history since this session opened has ended, with an answer or a failure. Before
     * it the messages are this device's stored copy, which may end before the newest ones.
     */
    val historyChecked: Boolean = false,
    /**
     * Before [historyChecked]: this device's last read found the conversation empty ([ConversationCache.knownEmpty]),
     * so its opening shows at once. The read's answer replaces it; a failed read keeps it, a refusal clears it.
     */
    val keptEmpty: Boolean = false,
    /**
     * Main Chat read from the message sync store: the ranges whose messages this device does not have yet, oldest
     * first (contracts/message-sync.md, Newest messages and gaps). Each shows one Load earlier messages row.
     */
    val gaps: List<SyncGap> = emptyList(),
    /** The upper end of the gap being loaded; see [ConversationSession.loadGap]. */
    val loadingGap: Int? = null,
    val checkedUnreadAfter: Int? = null,
) {
    val activeSubmissionId: String? get() = activeSubmissionIds.firstOrNull()
    /** Send accepts another message (contracts/outgoing-delivery.md, Several unsent messages). */
    val canSendMore: Boolean get() = unsentMessages < UNSENT_MESSAGE_LIMIT
}

/**
 * Non-UI conversation state. close() detaches subscriptions; cancel() explicitly cancels runs.
 *
 * Finished messages live in the device cache (`contracts/conversation-cache.md`): the chat
 * opens from it at once and the server is read only for what this device has not seen. Main Chat
 * with message sync shows the account's message sync store instead (`contracts/message-sync.md`).
 */
class ConversationSession(
    private val client: ImpoClient,
    private val accountId: String,
    val taskId: String? = null,
    private val store: ConversationOutboxStore,
    scope: CoroutineScope,
    private val deviceId: suspend () -> String? = { null },
    private val cacheStore: ConversationCacheStore = MemoryConversationCacheStore(),
    /**
     * Main Chat only (contracts/client-protocol.md, Account recovery): whether the account is still recovering. Set, a
     * send waits on this device while it says true or while [online] says false, and [deliverQueued] sends it.
     * Unset (task conversations), a send that fails shows Retry.
     */
    private val accountRecovering: (() -> Boolean)? = null,
    /**
     * Main Chat only: the account's message sync engine, once it is open (contracts/message-sync.md). While it serves
     * the space, the chat shows the store's rows and the engine reads the server, as on iOS; with a server that has no
     * message sync this session reads history itself.
     */
    private val messageSync: (() -> MessageSyncEngine?)? = null,
    /** The space of [messageSync]: the Group's owner, or null for Personal. */
    private val spaceOwner: String? = null,
    private val attachmentUploader: OutgoingAttachmentUploader = OutgoingAttachmentUploader { throw MissingOutgoingAttachment() },
    private val releaseUploads: suspend (OutgoingAttachments) -> Unit = {},
    /** Main Chat: where Group recordings wait and how they are encoded. */
    private val voices: VoiceRecordings = NoVoiceRecordings,
    /** Main Chat: the recordings this device could not save, shared by the sessions of the app. */
    private val unsavedVoices: UnsavedVoices = UnsavedVoices(),
    /** Main Chat: whether the device reports a network. A send with no answer waits for the connection only while it says false. */
    private val online: () -> Boolean = { true },
    /** Main Chat: the pauses before each automatic try of a send with no answer while [online] (iOS: 1, 2 and 4 s). */
    private val sendRetryDelays: List<Long> = listOf(1_000L, 2_000L, 4_000L),
) {
    private val deliveryScope = accountId + "/" + (taskId ?: "main")
    /** Receipts of messages whose accepted copy could not be saved, by client id. */
    private val knownAdmissions = java.util.concurrent.ConcurrentHashMap<String, OutboxEntry>()
    /** Captures, Retry, Delete and the restore of saved rows change the saved messages one at a time. */
    private val queueLock = Mutex()
    /** Messages captured or retried here that may leave without a restore: they never started an attempt since. */
    private val armed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var inFlight: String? = null
    private val sendWork = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var cache = RecoverableConversationCache(cacheStore.open(accountId, taskId))
    private var hydrated = false
    /** The server said there is nothing older. Kept here as well as in the cache, which may be unavailable. */
    private var reachedStart = false
    private suspend fun markReachedStart() { reachedStart = true; cache.setReachedStart(true) }
    private val sessionJob = Job(scope.coroutineContext[Job])
    private val sessionScope = CoroutineScope(scope.coroutineContext + sessionJob)
    private val mutableState = MutableStateFlow(ConversationState())
    val state: StateFlow<ConversationState> = mutableState.asStateFlow()
    /** Sends, one at a time, with the other sessions of this conversation. No history read holds it, so a send never waits for one. */
    private val sendLock = store.admissionLock(accountId, taskId)
    /** History reads of this session, one at a time. */
    private val readLock = Mutex()
    /** Every read-change-write of the saved deliveries; nothing else is locked inside it. */
    private val deliveriesLock = Mutex()
    /** Messages whose attempt is going now: a read never restores or releases them. */
    private val transmitting = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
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
    /** The chat shows the message sync store's rows (iOS `showSyncedChat`). The fields after it are used under [storeLock]. */
    @Volatile private var fromStore = false
    /** The oldest sequence shown from the store: the window grows down as older pages load. */
    private var syncedFloor: Int? = null
    private var omittedHistory: SyncGap? = null
    private var unreadHistoryStart: Int? = null
    private var syncedConversation: String? = null
    private var syncedMembership: String? = null
    /** The store rows shown, by id, with their sequence. */
    private val recordedRows = mutableMapOf<String, Int>()
    /** Rows shown from the older file cache before the store had the space. */
    private val cachedRows = mutableSetOf<String>()
    /** Runs whose stream finished here, with the message each wrote: an older store page does not start them again. */
    private val finishedRuns = mutableMapOf<String, String>()
    private val syncedShow = Mutex()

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
    /** The rows of the list (contracts/timeline.md); used only under [storeLock]. */
    private val timeline = ChatTimeline<OutgoingMessage>()
    private var timelineSends = emptySet<String>()
    /**
     * Applies [change] to the store and shows its messages, runs and connection with any other [patch]. Every change
     * of the store and of `outgoing` comes through here, so the Timeline hears each one, in order, under one lock.
     * [event] names the change for the jump log.
     */
    private fun <T> withStore(patch: (ConversationState) -> ConversationState = { it }, event: String = "update", change: MessageStore.() -> T): T = synchronized(storeLock) {
        val result = messageStore.change()
        val planned = patch(mutableState.value).outgoing
        messageStore.correlateOutgoing(planned)
        val outgoing = planned.map { row ->
            val message = messageStore.messages.firstOrNull { it.represents(row) }
            if (message == null) row else row.copy(delivery = row.delivery.reduced(OutgoingDelivery.Event("messageObserved", row.delivery.scope, row.delivery.clientId,
                messageId = message.id, role = message.role, messageClientId = message.clientMessageId))!!)
        }
        val entries = feed(outgoing)
        mutableState.update { old ->
            val next = patch(old)
            next.copy(outgoing = outgoing, entries = entries, timelineEvent = if (entries === old.entries) old.timelineEvent else event,
                messages = messageStore.messages, activeSubmissionIds = messageStore.active.toSet(),
                waitingOnDevice = next.waitingOnDevice.intersect(messageStore.active),
                deviceInvocations = next.deviceInvocations.filterKeys { it in messageStore.active },
                busy = messageStore.working || next.sending, waitingForReplyContent = messageStore.waitingForReplyContent,
                connectionLost = lost || messageStore.connection != null)
        }
        result
    }
    /**
     * Reports the store and the outgoing rows to the Timeline (contracts/timeline.md, Events): the runs, every server
     * copy, each own send, then `delivered` and `discard` for a send that left `outgoing`. Reporting the same state
     * again changes nothing.
     */
    private fun feed(outgoing: List<OutgoingMessage>): List<TimelineEntry<OutgoingMessage>> {
        val messages = messageStore.messages
        timeline.runs(messageStore.active)
        timeline.rows(messages.map { TimelineRow(it, messageStore.isPlaced(it.id), messageStore.submissionOf(it.id)) })
        val sent = HashSet<String>()
        for (row in outgoing) {
            if (!sent.add(row.delivery.clientId)) continue
            val copy = messages.firstOrNull { it.represents(row) }
            timeline.send(row.timelineSend(messageStore.active, copy, copy != null && messageStore.isPlaced(copy.id)))
        }
        for (id in timelineSends) if (id !in sent) { timeline.delivered(id); timeline.discard(id) }
        timelineSends = sent
        return timeline.entries
    }
    /** A new conversation, or this one read again from nothing: the Timeline starts over with the store. */
    private fun startTimelineOver() { messageStore = MessageStore(); timeline.reset(); timelineSends = emptySet() }
    private fun forgetSynced() {
        fromStore = false; syncedFloor = null; syncedConversation = null; syncedMembership = null
        omittedHistory = null; unreadHistoryStart = null
        recordedRows.clear(); cachedRows.clear(); finishedRuns.clear()
    }
    /** True while this chat shows the message sync store's rows: the store's sync keeps it current, not this session's reads. */
    val readsStore: Boolean get() = fromStore && syncEngine() != null
    private fun syncEngine(): MessageSyncEngine? = if (taskId != null) null else messageSync?.invoke()?.takeIf { !it.state.value.unsupported }
    /** The space's owner in the store; Personal's is known once the store's inventory lists it. */
    private fun syncOwner(engine: MessageSyncEngine): String? = spaceOwner?.lowercase() ?: engine.state.value.personal?.ownerId
    private class SyncedRead(val conversationId: String?, val membershipId: String?, val history: MessageSyncDatabase.History,
        val deleted: Set<String>, val ready: Boolean)
    private suspend fun readSynced(engine: MessageSyncEngine, owner: String, floor: Int?, omitted: SyncGap? = null): SyncedRead? = withContext(Dispatchers.IO) {
        runCatching {
            val state = engine.state.value
            val identity = engine.conversation(owner)
            if (identity == null && !state.ready) null
            else SyncedRead(identity, state.space(owner)?.membershipId, engine.history(owner, from = floor, omitted = omitted), engine.deletedMessages(owner), state.ready)
        }.getOrNull()
    }
    /**
     * Shows the space's rows from the message sync store, as iOS `showSyncedChat`: the window from the oldest row shown,
     * its gaps, and the removal of what the store deleted or no longer has. Another conversation or membership starts
     * the list over. With [confirmActive] the store's runs replace the running ones, except a run whose stream finished
     * here. Null when the store cannot show the space yet.
     */
    private suspend fun showSynced(engine: MessageSyncEngine, confirmActive: Boolean, event: String): List<StoreEffect>? = syncedShow.withLock {
        val owner = syncOwner(engine) ?: return@withLock null
        val (floor, omitted) = synchronized(storeLock) { syncedFloor to omittedHistory }
        var read = readSynced(engine, owner, floor, omitted) ?: return@withLock null
        assertOwner()
        val replaced = synchronized(storeLock) {
            val previous = syncedConversation
            previous != null && (previous != read.conversationId || (syncedMembership != null && syncedMembership != read.membershipId))
        }
        if (replaced) {
            withStore({ it.copy(hasOlder = false, gaps = emptyList(), loadingGap = null, checkedUnreadAfter = null) }, "reset") { startTimelineOver(); forgetSynced() }
            read = readSynced(engine, owner, null) ?: return@withLock null
            assertOwner()
        }
        val history = read.history
        val empty = read.ready && history.messages.isEmpty() && !history.hasOlder
        if (history.messages.isNotEmpty() || empty) hydrated = true
        withStore({ it.copy(conversationId = read.conversationId ?: it.conversationId, hasOlder = history.hasOlder, gaps = history.gaps,
            loading = if (history.messages.isNotEmpty() || empty) false else it.loading, keptEmpty = if (it.historyChecked) it.keptEmpty else empty) }, event) {
            fromStore = true
            syncedConversation = read.conversationId
            syncedMembership = read.membershipId
            syncedFloor = history.messages.firstOrNull()?.sequence ?: syncedFloor
            val page = history.messages
            val recorded = LinkedHashMap<String, Int>()
            for (message in page) recorded.putIfAbsent(message.id, message.sequence)
            val oldest = page.firstOrNull()?.sequence ?: if (history.hasOlder) Int.MAX_VALUE else Int.MIN_VALUE
            val removed = read.deleted + recordedRows.filter { (id, sequence) -> id !in recorded && sequence >= oldest }.keys + cachedRows.filter { it !in recorded }
            cachedRows.clear()
            recordedRows.putAll(recorded)
            removed.forEach(recordedRows::remove)
            val finished = finishedRuns.toMap()
            val terminal = page.filter { it.status in TERMINAL_MESSAGE_STATUSES }.mapTo(HashSet()) { it.id }
            finishedRuns.values.removeAll { it in terminal || it in removed }
            val active = history.activeSubmissions.filter { it.submissionId !in finished && it.messageId !in removed }
            this.deleted(read.deleted)
            withdrawn(removed - read.deleted)
            timeline.remove(removed)
            localRead(page, active, confirmActive)
        }
    }
    /**
     * The message sync store committed a change for these owners (lowercase). Main Chat shows the space's rows again
     * and follows the runs the store lists, as iOS does after each applied page.
     */
    fun storeChanged(owners: Set<String>) {
        val engine = syncEngine() ?: return
        val owner = syncOwner(engine) ?: return
        if (owner !in owners) return
        sessionScope.launch {
            val effects = showSynced(engine, confirmActive = true, event = "record") ?: return@launch
            if (foreground) perform(effects)
        }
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
    suspend fun deleted(messages: Map<String, Int>) {
        if (messages.isEmpty()) return
        withStore(event = "deleted") { deleted(messages.keys); timeline.remove(messages.keys) }
        cache.remove(messages)
    }
    suspend fun refresh(): Unit = refreshHistory(resetHydration = true)
    suspend fun refreshGroupChat(): Unit = refreshHistory(resetHydration = true, showLoading = false)
    /**
     * contracts/timeline.md, rule 6: what one history read may decide. It settles the list only when no run was
     * followed when it started and no run gave a sign while it was going (a receipt, a stream that opened, wrote
     * or ended). A read that was already going says nothing about a reply whose run ended meanwhile: its page can be
     * older than that reply's content. The session then reads once more, and that read decides.
     */
    private class ReadWindow(private val store: MessageStore) {
        private val idle = store.active.isEmpty()
        private val signs = store.runSigns
        fun decides(now: MessageStore) = idle && now === store && now.runSigns == signs
    }
    private suspend fun refreshHistory(resetHydration: Boolean, showLoading: Boolean = true): Unit = inSession { readLock.withLock {
        if (resetHydration) { hydrationAttempts = 0; hydrationJob?.cancel(); hydrationJob = null }
        if (showLoading) mutableState.update { it.copy(loading = true) }
        val window = synchronized(storeLock) { ReadWindow(messageStore) }
        try {
            assertOwner()
            val pending = queueLock.withLock {
                var storageFailed = false
                val pending = try { savedQueue() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { storageFailed = true; emptyList() }
                val accepted = try { store.loadDeliveries(accountId, taskId) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { storageFailed = true; emptyList() }
                val recovery = if (storageFailed) deliveryStorageRecovery else store.recoveryNotice(accountId, taskId)
                mutableState.update { it.copy(deliveryRecovery = recovery) }
                val restored = (accepted + pending).map { entry ->
                    val row = entry.outgoing(deliveryScope)
                    if (entry.waiting || entry.waitingForUploads || entry.clientMessageId in armed || entry.clientMessageId == inFlight || entry.clientMessageId in transmitting) row
                    else row.copy(delivery = row.delivery.event("restored"))
                }
                val unsaved = if (taskId == null) unsavedVoices.of(accountId).map { it.entry.outgoing(deliveryScope) } else emptyList()
                assertOwner()
                withStore({ it.copy(outgoing = (it.outgoing + restored + unsaved).distinctBy { row -> row.delivery.clientId }).withSaved(pending) }, "restore") {}
                pending
            }
            val engine = syncEngine()
            if (engine != null && refreshSynced(engine, window, pending)) return@withLock
            if (!hydrated) showCached()
            var fetched: List<ConversationMessage>
            var title: String?
            var conversationId: String
            var branch: ConversationBranch? = null
            var access: ConversationAccess? = null
            val effects = mutableListOf<StoreEffect>()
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
                effects += withStore(event = "page") { pageRead(token, page.messages, page.activeSubmissions) }
                return page
            }
            while (true) {
                fetched = emptyList(); title = null; conversationId = cache.conversationId() ?: ""
                effects.clear()
                val shown = cache.latest().firstOrNull()?.sequence
                var replaced = false
                if (shown != null) {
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
            finishRead(window, pending, fetched, conversationId, title, branch, access, effects, legacy = true) { olderAvailable(it) }
        } catch (cancelled: CancellationException) { mutableState.update { it.copy(loading = false) }; throw cancelled }
          catch (error: Exception) {
            lost = true
            val refused = refusesKeptState(error)
            if (refused) cache.setKnownEmpty(false)
            withStore({ it.copy(loading = false, historyHydrating = false, historyChecked = true, keptEmpty = it.keptEmpty && !refused) }, "settle") {
                if (refused || hydrationAttempts >= 3) { stopWaitingForReplyHistory(); if (refused || window.decides(this)) timeline.settle() }
            }
            if (!refused && foreground && hydrationAttempts < 3 && synchronized(storeLock) { messageStore.awaitingReplyHistory }) {
                scheduleHistoryHydration()
            }
        }
    } }

    /** Shows this device's file cache of the conversation at once, before any read (contracts/conversation-cache.md). */
    private suspend fun showCached() {
        val cached = cache.latest()
        assertOwner()
        if (cached.isNotEmpty()) {
            hydrated = true
            val id = cache.conversationId(); val storedTitle = cache.title()
            val shown = withStore({ it.copy(conversationId = id ?: it.conversationId, title = storedTitle ?: it.title, loading = false) }, "restore") {
                restored(cached); cachedRows += cached.map { it.id }; messages
            }
            val hasOlder = olderAvailable(shown)
            mutableState.update { it.copy(hasOlder = hasOlder) }
        } else if (cache.knownEmpty()) {
            val id = cache.conversationId()
            assertOwner()
            mutableState.update { it.copy(conversationId = id ?: it.conversationId, loading = false, hasOlder = false, keptEmpty = true) }
        }
    }
    /**
     * [refreshHistory] for Main Chat in the message sync store (iOS `recover`): shows the store's rows at once (the
     * older file cache while the store does not have the space yet), runs a sync and waits for it, then shows the
     * result and follows the runs it lists. A failed sync with no run to follow fails the pass, which keeps what is
     * shown. False when the server turns out to have no message sync: the caller then reads history itself.
     */
    private suspend fun refreshSynced(engine: MessageSyncEngine, window: ReadWindow, pending: List<OutboxEntry>): Boolean {
        syncOwner(engine)?.let { owner -> engine.migrate(owner, personal = spaceOwner == null, seed = true) }
        if (!hydrated && showSynced(engine, confirmActive = false, event = "restore") == null && mutableState.value.messages.isEmpty()) showCached()
        engine.synchronize(followUpIfRunning = true)?.join()
        assertOwner()
        if (engine.state.value.unsupported) return false
        val owner = syncOwner(engine)
        if (hydrationAttempts > 0 && owner != null) {
            val shown = synchronized(storeLock) { messageStore.messages }
            val first = shown.firstOrNull()
            if (first != null && shown.all { it.text.isBlank() && it.parts.isEmpty() } && shown.any { it.role == "assistant" && it.status == "completed" && !it.bodyUnavailable }) {
                try { withContext(Dispatchers.IO) { engine.recoverBodies(owner, first.sequence - 1) } }
                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
                assertOwner()
            }
        }
        val effects = showSynced(engine, confirmActive = true, event = "page")
        val failure = engine.state.value.failure
        if (effects == null) { if (failure != null) throw failure; return false }
        if (failure != null && effects.none { it is StoreEffect.Subscribe }) throw failure
        val shown = synchronized(storeLock) { messageStore.messages }
        val conversationId = synchronized(storeLock) { syncedConversation } ?: mutableState.value.conversationId.orEmpty()
        finishRead(window, pending, shown, conversationId, null, null, null, effects.toMutableList(), legacy = false) { mutableState.value.hasOlder }
        if (spaceOwner != null && owner != null) sessionScope.launch {
            withContext(Dispatchers.IO) { runCatching { engine.refreshAuthors(owner, shown.takeLast(CONVERSATION_PAGE_SIZE)) } }
        }
        return true
    }
    /**
     * The end of one history pass, from the server or from the message sync store: releases an outbox entry the
     * history now shows, keeps following an accepted run, settles the list (contracts/timeline.md, rule 6) and drops
     * deliveries the history confirms. [older] says whether older messages exist; [legacy] marks this session's own reads.
     * An accepted receipt stays recoverable even when the page predates the new server message: a lagging page never
     * erases text a receipt covers, or allows the removal of its audio.
     */
    private suspend fun finishRead(window: ReadWindow, initialPending: List<OutboxEntry>, fetched: List<ConversationMessage>,
        conversationId: String, title: String?, branch: ConversationBranch?, access: ConversationAccess?, effects: MutableList<StoreEffect>,
        legacy: Boolean, older: suspend (List<ConversationMessage>) -> Boolean) {
        assertOwner()
        val seen = mutableState.value.messages + fetched
        val confirmed = initialPending.filter { it.hasAdmission && it.clientMessageId !in transmitting && it.outgoing(deliveryScope).representedBy(seen) }.map { it.clientMessageId }.toSet()
        for (id in confirmed) { store.removeMessage(accountId, taskId, id); knownAdmissions.remove(id) }
        val pending = initialPending.filterNot { it.clientMessageId in confirmed }
        for (receipt in pending.mapNotNull { it.receipt }) {
            if (receipt.submissionId !in synchronized(storeLock) { messageStore.active }) {
                val run = client.submission(receipt.submissionId)
                assertOwner()
                if (!run.isTerminal) effects += withStore(event = "runs") { followed(receipt.submissionId) }
                    .filterIsInstance<StoreEffect.Subscribe>()

            }
        }
        val (visibleMessages, working, awaitingReplyHistory) = synchronized(storeLock) {
            Triple(messageStore.messages, messageStore.working, messageStore.awaitingReplyHistory)
        }
        val hasOlder = older(visibleMessages)
        val missingContent = !working && visibleMessages.isNotEmpty() &&
            visibleMessages.all { it.text.isBlank() && it.parts.isEmpty() } &&
            visibleMessages.any { it.role == "assistant" && it.status == "completed" }
        val retryContent = (missingContent || awaitingReplyHistory) && foreground && hydrationAttempts < 3
        var again = false
        hydrated = true
        lost = missingContent && !retryContent
        if (legacy) cache.setKnownEmpty(visibleMessages.isEmpty() && !working && !hasOlder)
        withStore({ it.copy(conversationId = conversationId, title = title ?: it.title, branch = branch ?: it.branch, access = access, loading = false, keptEmpty = false,
            hasOlder = hasOlder, historyHydrating = retryContent, historyChecked = true) }, "settle") {
            if (!retryContent && foreground) {
                stopWaitingForReplyHistory()
                if (window.decides(this)) timeline.settle()
                else again = active.isEmpty() && timeline.entries.any { it.kind == TimelineKind.Reply && it.open }
            }
        }
        val complete = mutableState.value.outgoing.filter { it.delivery.phase == "accepted" && it.delivery.clientId !in transmitting &&
            it.representedBy(mutableState.value.messages) }.map { it.delivery.clientId }.toSet()
        if (complete.isNotEmpty()) {
            try {
                changeDeliveries { rows -> rows.filterNot { it.clientMessageId in complete } }
                withStore({ it.copy(outgoing = it.outgoing.filterNot { row -> row.delivery.clientId in complete }) }, "delivered") {}
                complete.forEach(knownAdmissions::remove)
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
        }
        publishSaved()
        perform(effects.distinct())
        if (retryContent) scheduleHistoryHydration()
        else if (again) sessionScope.launch { if (foreground) refreshHistory(resetHydration = false, showLoading = false) }
    }
    private fun scheduleHistoryHydration() {
        if (hydrationJob?.isActive == true) return
        val attempt = ++hydrationAttempts
        hydrationJob = sessionScope.launch {
            delay(500L * attempt)
            hydrationJob = null
            if (foreground) refreshHistory(resetHydration = false)
        }
    }
    /** The account's conversation was replaced; what this device stored is another conversation's. */
    private suspend fun replacedBy(page: Page): Boolean {
        val known = cache.conversationId()
        if (known == null) { cache.setConversationId(page.conversationId); return false }
        if (known == page.conversationId) return false
        cache.reset()
        hydrated = false
        reachedStart = false
        synchronized(subscriptions) { subscriptions.values.forEach { it.cancel() }; subscriptions.clear() }
        withStore({ it.copy(hasOlder = false) }, "reset") { startTimelineOver() }
        return true
    }
    /**
     * Settings → Storage → Reset chat storage (contracts/settings.md, Storage): stops following replies, runs [discard]
     * once no read of this conversation is running, then reads the newest page again as after a new install, older
     * messages as the person scrolls. Unsent messages stay in the outbox and show again.
     */
    suspend fun startOver(discard: suspend () -> Unit) {
        inSession {
            synchronized(subscriptions) { subscriptions.values.forEach { it.cancel() }; subscriptions.clear() }
            hydrationJob?.cancel(); hydrationJob = null
            readLock.withLock {
                discard()
                cache = RecoverableConversationCache(cacheStore.open(accountId, taskId))
                hydrated = false; reachedStart = false; lost = false; hydrationAttempts = 0
                withStore({ it.copy(conversationId = null, title = null, steps = emptyList(), tools = emptyList(), hasOlder = false, loadingOlder = false,
                    historyHydrating = false, keptEmpty = false, historyChecked = false, replyEnded = null, gaps = emptyList(), loadingGap = null,
                    olderFailed = false, failedGaps = emptySet(), checkedUnreadAfter = null) }, "reset") {
                    startTimelineOver(); forgetSynced()
                }
            }
        }
        refresh()
    }
    /** Loads the page before the oldest shown message, from this device when it has it and from the server otherwise. */
    suspend fun loadOlder() = inSession { readLock.withLock {
        syncEngine()?.takeIf { fromStore }?.let { engine -> loadOlderSynced(engine, null); return@withLock }
        val current = mutableState.value
        val oldest = current.messages.minOfOrNull { it.sequence }
        if (!hydrated || !current.hasOlder || current.loadingOlder || oldest == null) return@withLock
        mutableState.update { it.copy(loadingOlder = true, olderFailed = false) }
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
            val merged = withStore(event = "older") { olderRead(token, older); messages }
            val hasOlder = olderAvailable(merged)
            mutableState.update { it.copy(hasOlder = hasOlder, loadingOlder = false) }
            if (fromCache) sessionScope.launch { runCatching { inSession { refreshAuthors(oldest) } } }
        } catch (cancelled: CancellationException) { mutableState.update { it.copy(loadingOlder = false) }; throw cancelled }
          catch (_: Exception) { withStore({ it.copy(loadingOlder = false, olderFailed = true) }) { olderRead(token, emptyList()) } }
    } }
    /**
     * Loads the messages of the gap that ends at [beforeSequence] from the server into the message sync store
     * (contracts/message-sync.md, Newest messages and gaps). The gap stays when the read fails.
     */
    suspend fun loadGap(beforeSequence: Int) = inSession { readLock.withLock {
        val engine = syncEngine()?.takeIf { fromStore } ?: return@withLock
        loadOlderSynced(engine, beforeSequence)
    } }

    suspend fun openUnread(after: Int, gap: SyncGap?) = inSession { readLock.withLock {
        val engine = syncEngine()?.takeIf { fromStore } ?: return@withLock
        val owner = syncOwner(engine) ?: return@withLock
        val floor = synchronized(storeLock) { unreadHistoryStart = after; syncedFloor }
        if (gap != null) {
            if (gap in mutableState.value.gaps && gap.beforeSequence !in mutableState.value.failedGaps)
                loadOlderSynced(engine, gap.beforeSequence, after)
        } else if (floor != null && expandHistory(engine, owner, after, floor)) {
            mutableState.update { it.copy(checkedUnreadAfter = after) }
        }
    } }

    private suspend fun expandHistory(engine: MessageSyncEngine, owner: String, after: Int, before: Int): Boolean {
        val omitted = withContext(Dispatchers.IO) { engine.omittedHistory(owner, after, before) }
        syncedShow.withLock {
            assertOwner()
            synchronized(storeLock) {
                omittedHistory = omitted
                syncedFloor = minOf(syncedFloor ?: before, after + 1)
            }
        }
        return showSynced(engine, confirmActive = false, event = "older") != null
    }
    /**
     * Older messages from the message sync store (iOS `loadOlderSyncedMessages`): the gap at the top of the window, or
     * the one ending at [gapBoundary], is read from the server; with no such gap the window grows by the stored page
     * below it, and a Group's authors on that page are read again.
     */
    private suspend fun loadOlderSynced(engine: MessageSyncEngine, gapBoundary: Int?, after: Int? = null) {
        val current = mutableState.value
        if (!current.hasOlder || current.loadingOlder) return
        val owner = syncOwner(engine) ?: return
        val (floor, omitted) = synchronized(storeLock) { syncedFloor to omittedHistory }
        val history = withContext(Dispatchers.IO) { runCatching { engine.history(owner, from = floor, omitted = omitted) }.getOrNull() } ?: return
        assertOwner()
        val oldest = history.messages.firstOrNull()?.sequence ?: floor ?: Int.MAX_VALUE
        val gap = history.gaps.lastOrNull { it.beforeSequence == (gapBoundary ?: oldest) }
        if (gap != null) {
            val forward = after ?: synchronized(storeLock) { unreadHistoryStart }?.takeIf { it < gap.beforeSequence - 1 }
                ?.let { maxOf(it, gap.afterSequence) }
            mutableState.update { it.copy(loadingOlder = true, loadingGap = gap.beforeSequence, failedGaps = it.failedGaps - gap.beforeSequence) }
            try {
                if (gap == omitted) {
                    expandHistory(engine, owner, after ?: gap.afterSequence, gap.beforeSequence)
                    return
                }
                withContext(Dispatchers.IO) { engine.fill(owner, gap, forward) }
                assertOwner()
                if (forward != null) {
                    if (oldest > forward) expandHistory(engine, owner, forward, oldest)
                    else showSynced(engine, confirmActive = false, event = "older")
                    return
                }
                val older = if (gap.beforeSequence <= oldest) withContext(Dispatchers.IO) {
                    runCatching { engine.history(owner, before = gap.beforeSequence).messages.firstOrNull() }.getOrNull()
                } else null
                if (older != null) synchronized(storeLock) { syncedFloor = minOf(oldest, older.sequence) }
                showSynced(engine, confirmActive = false, event = "older")
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { mutableState.update { it.copy(failedGaps = it.failedGaps + gap.beforeSequence) } }
            finally { mutableState.update { it.copy(loadingOlder = false, loadingGap = null) } }
        } else if (gapBoundary == null) {
            val earlier = withContext(Dispatchers.IO) { runCatching { engine.history(owner, before = oldest) }.getOrNull() } ?: return
            val older = earlier.messages.firstOrNull() ?: return
            assertOwner()
            synchronized(storeLock) { syncedFloor = minOf(oldest, older.sequence) }
            showSynced(engine, confirmActive = false, event = "older")
            if (spaceOwner != null) sessionScope.launch { withContext(Dispatchers.IO) { runCatching { engine.refreshAuthors(owner, earlier.messages) } } }
        }
    }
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
        if (page == null || page.conversationId != cache.conversationId()) { withStore { olderRead(token, emptyList()) }; return }
        cache.store(page.messages)
        withStore(event = "older") { olderRead(token, page.messages) }
    }
    suspend fun send(text: String, attachmentIds: List<String> = emptyList(), route: MainChatRoute = MainChatRoute.Agent,
        target: GadgetMentionTarget? = null, groupFiles: List<DeliveredFile> = emptyList(), sticker: String? = null,
        driveFile: DriveFileReference? = null, replacingFileRefusal: String? = null,
        uploads: OutgoingAttachments? = null, mentions: List<String> = emptyList(), clip: VoiceClip? = null, stage: suspend () -> Unit = {}, captured: () -> Unit = {}) {
        if (mutableState.value.deliveryRecovery != null) throw ClientNoticeException(deliveryStorageRecovery)
        require(sticker == null || (route == MainChatRoute.Members && taskId == null))
        require(clip == null || (route == MainChatRoute.Members && taskId == null && sticker == null && target == null))
        if (!mutableState.value.canSendMore) throw ClientNoticeException(ClientNotice.Local.TooManyUnsentMessages)
        val words = MessageCommand.create(text, attachmentIds = attachmentIds)
        val command = words.copy(steer = true, sticker = sticker, clientContext = words.clientContext?.copy(file = driveFile),
            mentions = if (sticker == null && taskId == null && route != MainChatRoute.Agent) mentions.distinct() else emptyList())
        val capturedFiles = groupFiles.toList()
        val delivery = OutgoingDelivery(deliveryScope, command.clientMessageId, command.text)
        val id = command.clientMessageId
        sending {
            withStore({ old -> old.copy(outgoing = old.outgoing + OutgoingMessage(delivery, command.clientContext?.currentDate, capturedFiles,
                startsReply = route != MainChatRoute.Members, sticker = sticker, addressedTo = route.addressedTo, driveFile = driveFile, spoken = clip != null, voice = clip)) }, "send") {}
            var persisted = false
            val kept = try {
                inSession { queueLock.withLock {
                    val stored = savedQueue()
                    val deliveries = store.loadDeliveries(accountId, taskId)
                    store.recoveryNotice(accountId, taskId)?.let { notice ->
                        mutableState.update { it.copy(deliveryRecovery = notice) }
                        throw java.io.IOException(notice.toString())
                    }
                    if (replacingFileRefusal != null && (deliveries + stored).none {
                        it.clientMessageId == replacingFileRefusal && it.fileRefused
                    }) return@withLock false
                    if (queueOf(stored).capture(id) == null) throw ClientNoticeException(ClientNotice.Local.TooManyUnsentMessages)
                    val waitingForAccount = accountRecovering?.invoke() == true
                    val entry = OutboxEntry(PendingMessage(accountId, command, taskId), route = route, gadgetTarget = target, groupFiles = capturedFiles,
                        delivery = delivery, devicePrepared = false, uploads = uploads, clip = clip,
                        queued = waitingForAccount || uploads != null || (accountRecovering != null && stored.any { it.waiting }))
                    stage()
                    assertOwner()
                    store.save(entry); persisted = true
                    armed += id
                    if (replacingFileRefusal != null) {
                        try { removeFileRefusal(replacingFileRefusal) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) {}
                    }
                    mutableState.update { it.withSaved(stored.filterNot { row -> row.clientMessageId == replacingFileRefusal } + entry) }
                    captured()
                    true
                } }
            } catch (error: Exception) {
                if (error !is CancellationException) publishSaved()
                val refused = !persisted && (error as? ClientNoticeException)?.notice == ClientNotice.Local.TooManyUnsentMessages
                withStore({ old -> old.copy(outgoing = if (refused) old.outgoing.filterNot { it.delivery.clientId == id } else old.outgoing.map { row -> if (row.delivery.clientId == id)
                    row.copy(delivery = row.delivery.event("attemptFailed", attempt = row.delivery.attempt, code = if (persisted) "unconfirmed" else "storage", retryable = persisted)) else row }) },
                    if (refused) "discard" else "failure") {}
                throw error
            }
            if (!kept) {
                withStore({ old -> old.copy(outgoing = old.outgoing.filterNot { it.delivery.clientId == id }) }, "discard") {}
                return@sending
            }
            drainNow(setOf(id))
        }
    }
    /**
     * Shows a Group recording as one row at once and saves it before it is encoded. It belongs to this session's account
     * and Group, also after the session closed. True: it is saved and [deliverQueued] sends it. False: its failed row
     * waits for Retry, because the caller does not send it ([sends]), too many messages are unsent, or this device
     * cannot save it. Then only [unsavedVoices] has it, and the row says so.
     */
    suspend fun keepVoice(recording: VoiceRecording, audio: ByteArray, attachmentIds: List<String> = emptyList(),
        groupFiles: List<DeliveredFile> = emptyList(), driveFile: DriveFileReference? = null, sends: Boolean = true): Boolean {
        val words = MessageCommand.create(recording.text ?: VoiceNote.WORDLESS, attachmentIds = attachmentIds)
        val command = words.copy(steer = true, clientContext = words.clientContext?.copy(file = driveFile))
        val captured = OutboxEntry(PendingMessage(accountId, command, taskId), route = MainChatRoute.Members, groupFiles = groupFiles.toList(),
            delivery = OutgoingDelivery(deliveryScope, command.clientMessageId, command.text), devicePrepared = false, queued = true, recording = recording)
        val first = if (sends) captured else captured.held(VoiceDelivery.HELD)
        withStore({ it.copy(outgoing = it.outgoing + first.outgoing(deliveryScope)) }, "send") {}
        return withContext(NonCancellable) { queueLock.withLock {
            val kept = try {
                val entry = when {
                    !sends || mutableState.value.deliveryRecovery != null -> captured.held(VoiceDelivery.HELD)
                    !queueOf(savedQueue()).canSend -> captured.held(VoiceDelivery.OVER_LIMIT)
                    else -> captured
                }
                saveVoice(entry, recording, audio)
                entry
            } catch (_: Exception) {
                captured.held(VoiceDelivery.UNSAVED).also { unsavedVoices.add(it, audio) }
            }
            if (kept.delivery != first.delivery) withStore({ it.copy(outgoing = it.outgoing.shows(kept.outgoing(deliveryScope))) }, "failure") {}
            publishSaved()
            kept.waiting
        } }
    }
    private suspend fun saveVoice(entry: OutboxEntry, recording: VoiceRecording, audio: ByteArray) {
        voices.save(recording, audio)
        try { store.save(entry) } catch (error: Exception) { voices.release(recording); throw error }
    }
    /** Before a Retry: saves the recording if only memory has it. False: this device still cannot, and its row stays as it is. */
    private suspend fun savedVoice(clientId: String): Boolean {
        val unsaved = unsavedVoices.find(accountId, clientId) ?: return true
        val recording = unsaved.entry.recording ?: return false
        return withContext(NonCancellable) {
            try {
                saveVoice(unsaved.entry.held(VoiceDelivery.HELD), recording, unsaved.audio)
                unsavedVoices.remove(unsaved)
                true
            } catch (_: Exception) { false }
        }
    }
    suspend fun dismissFailed(clientId: String) = inSession {
        queueLock.withLock {
            assertOwner()
            if (mutableState.value.outgoing.none { it.delivery.clientId == clientId && it.delivery.phase == "failed" }) return@withLock
            unsavedVoices.find(accountId, clientId)?.let { unsaved ->
                unsavedVoices.remove(unsaved)
                withStore({ it.copy(outgoing = it.outgoing.filterNot { row -> row.delivery.clientId == clientId }) }, "dismiss") {}
                return@withLock
            }
            val saved = savedQueue()
            val entry = saved.firstOrNull { it.clientMessageId == clientId }
            if (entry != null) {
                if (entry.hasAdmission || knownAdmissions.containsKey(clientId)) return@withLock
                store.removeMessage(accountId, taskId, clientId)
                entry.uploads?.let { releaseUploads(it) }
                entry.recording?.let { voices.release(it) }
                assertOwner()
            }
            armed.remove(clientId)
            val left = saved.filterNot { it.clientMessageId == clientId }
            withStore({ current -> current.copy(
                outgoing = current.outgoing.filterNot { it.delivery.clientId == clientId },
                sendError = if (left.none { it.unconfirmed }) null else current.sendError,
                failureReasons = current.failureReasons - clientId,
            ).withSaved(left) }, "dismiss") {}
        }
    }

    /**
     * Retry of one failed message (contracts/outgoing-delivery.md, Several unsent messages): it leaves with the same
     * client message ID after every message captured before the tap, and its row moves to the end at once.
     */
    suspend fun retry(clientId: String) = inSession {
        sending {
            val moved = queueLock.withLock {
                assertOwner()
                if (!savedVoice(clientId)) return@withLock false
                val saved = savedQueue()
                saved.any { it.clientMessageId == clientId && it.waiting } || rearm(saved, clientId)
            }
            if (moved) drainNow(setOf(clientId))
        }
    }

    /** Retries every saved message that allows it, in their order, and follows the run of each accepted one again. */
    suspend fun retryPending() = inSession {
        val saved = queueLock.withLock {
            assertOwner()
            val entries = savedQueue().filterNot { it.fileRefused }
            entries.filter { rearm(entries, it.clientMessageId) }.map { it.clientMessageId }.toSet() to entries
        }
        if (saved.second.isEmpty()) { refresh(); return@inSession }
        sending {
            val failure = sendLock.withLock {
                for (entry in savedQueue().filter { it.hasAdmission }) transmit(entry)
                drain(saved.first).failure
            }
            publishSaved()
            if (failure != null) throw failure
        }
    }

    private suspend fun rearm(entries: List<OutboxEntry>, clientId: String): Boolean {
        val entry = entries.firstOrNull { it.clientMessageId == clientId } ?: return false
        if (!queueOf(entries).canRetry(clientId)) return false
        val delivery = entry.outgoing(deliveryScope).delivery
        val ready = entry.copy(queued = entry.queued || entry.uploads != null || (entry.voice == null && accountRecovering?.invoke() == true),
            delivery = delivery.copy(phase = "preparing", failureCode = null, retryable = false))
        try { store.saveLast(ready) } catch (error: java.io.IOException) { if (entry.isGroupVoice) return false; throw error }
        armed += clientId
        assertOwner()
        withStore({ it.copy(outgoing = it.outgoing.filterNot { row -> row.delivery.clientId == clientId } + ready.outgoing(deliveryScope),
            failureReasons = it.failureReasons - clientId) }, "retry") {}
        return true
    }

    suspend fun resolveFileRefusal(id: String, resend: Boolean) {
        val refused = inSession { queueLock.withLock {
            assertOwner()
            val row = savedQueue() + store.loadDeliveries(accountId, taskId)
            val found = row.firstOrNull { it.clientMessageId == id && it.fileRefused } ?: return@withLock null
            if (!resend) removeFileRefusal(id)
            found
        } } ?: return
        if (resend) refused.pending?.command?.let { command ->
            send(command.text, command.attachmentIds, refused.route, refused.gadgetTarget, refused.groupFiles, replacingFileRefusal = id, clip = refused.clip)
        }
    }

    private suspend fun changeDeliveries(change: (List<OutboxEntry>) -> List<OutboxEntry>) = deliveriesLock.withLock {
        store.saveDeliveries(accountId, taskId, change(store.loadDeliveries(accountId, taskId)))
    }

    private suspend fun removeFileRefusal(id: String) {
        if (savedQueue().any { it.clientMessageId == id && it.fileRefused }) store.removeMessage(accountId, taskId, id)
        changeDeliveries { rows -> rows.filterNot { it.clientMessageId == id && it.fileRefused } }
        withStore({ state -> state.copy(outgoing = state.outgoing.filterNot { it.delivery.clientId == id }) }, "discard") {}
    }

    /**
     * Sends the queued messages ([OutboxEntry.waiting]) in their order, when the account is no longer recovering. A
     * message on its way, accepted, or failed is left alone; a failed one waits for Retry. True when a send started.
     */
    suspend fun deliverQueued(): Boolean = inSession {
        val recovering = accountRecovering ?: return@inSession false
        sendLock.withLock {
            assertOwner()
            if (recovering()) return@withLock false
            val saved = try { savedQueue() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
            if (saved.none { it.waiting }) return@withLock false
            drain().tried.isNotEmpty()
        }
    }
    suspend fun resumeUploads(clientId: String): Boolean = inSession {
        sendLock.withLock {
            assertOwner()
            val saved = savedQueue()
            if (saved.firstOrNull { it.clientMessageId == clientId }?.waitingForUploads != true || accountRecovering?.invoke() == true ||
                queueOf(saved).next != clientId) return@withLock false
            clientId in drain().tried
        }
    }

    private suspend fun savedQueue(): List<OutboxEntry> = store.loadAll(accountId, taskId).map { knownAdmissions[it.clientMessageId] ?: it }
    /** The saved messages as the queue of contracts/outgoing-delivery.md, Several unsent messages. */
    private fun queueOf(entries: List<OutboxEntry>) = OutgoingQueue(entries.map { entry ->
        val phase = when {
            entry.hasAdmission -> "accepted"
            entry.clientMessageId == inFlight -> "sending"
            entry.waiting || entry.waitingForUploads || (entry.clientMessageId in armed && entry.delivery?.phase == "preparing") -> "preparing"
            else -> "failed"
        }
        OutgoingQueue.Entry(entry.clientMessageId, phase, phase == "failed" && !entry.fileRefused && entry.delivery?.let { it.phase != "failed" || it.retryable } != false)
    })
    private fun ConversationState.withSaved(saved: List<OutboxEntry>) = copy(
        hasPendingMessage = saved.any { it.unconfirmed }, hasSavedMessageReceipt = saved.any { it.hasAdmission },
        unsentMessages = queueOf(saved).unconfirmed,
        pendingVoice = saved.firstOrNull { it.unconfirmed && it.voice != null }?.voice?.let { voice ->
            val id = voice.command.clientMessageId
            PendingVoiceState(id, pendingVoice?.takeIf { it.clientMessageId == id }?.transcribing == true, files = voice.files)
        })
    private suspend fun publishSaved(): List<OutboxEntry>? {
        val saved = try { savedQueue() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return null }
        mutableState.update { it.withSaved(saved) }
        return saved
    }
    private suspend fun <T> sending(block: suspend () -> T): T {
        sendWork.incrementAndGet()
        withStore({ it.copy(sending = sendWork.get() > 0) }) {}
        try { return block() } finally {
            sendWork.decrementAndGet()
            withStore({ it.copy(sending = sendWork.get() > 0) }) {}
        }
    }
    private suspend fun drainNow(own: Set<String>) {
        val failure = inSession { sendLock.withLock { drain(own).failure } }
        if (failure != null) throw failure
    }
    private class Drained(val tried: Set<String>, val failure: Exception?)
    /**
     * Sends the saved messages that may leave now, one at a time in their order (contracts/outgoing-delivery.md,
     * Several unsent messages); a failed one is set aside. Main Chat stops at a message that waits for the connection
     * again, so later ones keep their order. [failure] is the first error of a message in [own]; a Group recording
     * shows its error only on its own row.
     */
    private suspend fun drain(own: Set<String> = emptySet()): Drained {
        val tried = HashSet<String>()
        var failure: Exception? = null
        while (true) {
            assertOwner()
            if (accountRecovering?.invoke() == true) break
            val entries = savedQueue()
            val next = queueOf(entries).next ?: break
            if (!tried.add(next)) break
            inFlight = next
            armed.remove(next)
            val entry = entries.first { it.clientMessageId == next }
            try { sending { transmit(entry) } }
            catch (cancelled: CancellationException) { armed += next; throw cancelled }
            catch (error: Exception) {
                withStore({ old -> old.copy(outgoing = old.outgoing.map { row -> if (row.delivery.clientId != next) row
                    else row.copy(delivery = row.delivery.event("attemptFailed", attempt = row.delivery.attempt, code = "unconfirmed", retryable = true)) }) }, "failure") {}
                if (failure == null && next in own && !entry.isGroupVoice) failure = error
            } finally { inFlight = null }
            val saved = publishSaved()
            if (saved?.firstOrNull { it.clientMessageId == next }?.waiting == true) break
        }
        return Drained(tried, failure)
    }

    private suspend fun transmit(original: OutboxEntry) {
        transmitting += original.clientMessageId
        try { attempt(original) } finally { transmitting -= original.clientMessageId }
    }

    /**
     * Main Chat while the device has a network: a send with no answer or a retryable refusal goes again with the same
     * command after each pause of [sendRetryDelays] (iOS `submit`). Offline, or after the last pause, its error ends the attempt.
     */
    private suspend fun <T> retried(request: suspend () -> T): T {
        var failures = 0
        while (true) {
            try { return request() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (accountRecovering == null || failures >= sendRetryDelays.size || !sendWaitsForConnection(error) || waitsForConnection()) throw error
                delay(sendRetryDelays[failures++])
                assertOwner()
            }
        }
    }
    private fun waitsForConnection() = !online() || accountRecovering?.invoke() == true

    /**
     * A Group recording is encoded once. Its clip is saved before the first request, because the server knows a retry by
     * the same bytes. Null when that failed: the recording stays on this device and its row offers Retry.
     */
    private suspend fun encoded(entry: OutboxEntry, recording: VoiceRecording): OutboxEntry? {
        withStore({ it.copy(outgoing = it.outgoing.shows(entry.outgoing(deliveryScope))) }, "upload") {}
        val ready = try {
            val clip = voices.encode(recording)
            assertOwner()
            entry.copy(clip = clip).also { store.save(it) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            assertOwner()
            val failed = if (error is MissingOutgoingAttachment) entry.held("local_upload_missing", retryable = false) else entry.held(VoiceDelivery.NOT_ENCODED)
            try { store.save(failed) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
            withStore({ it.copy(outgoing = it.outgoing.shows(failed.outgoing(deliveryScope))) }, "failure") {}
            return null
        }
        withContext(NonCancellable) { voices.release(recording) }
        return ready
    }

    private suspend fun attempt(saved: OutboxEntry) {
        assertOwner()
        val original = if (saved.recording == null || saved.clip != null || saved.hasAdmission) saved else encoded(saved, saved.recording) ?: return
        var prepared = if (original.uploads == null) original else {
            val row = original.outgoing(deliveryScope)
            withStore({ it.copy(outgoing = it.outgoing.shows(row)) }, "upload") {}
            try { original.prepareUploads(attachmentUploader) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                assertOwner()
                val failed = original.uploadFailed(deliveryScope, error)
                store.save(failed)
                val reason = (error as? ApiException)?.serverMessage
                withStore({ it.copy(outgoing = it.outgoing.shows(failed.outgoing(deliveryScope)), sendError = reason,
                    failureReasons = it.failureReasons.explaining(failed.clientMessageId, reason)) }, "failure") {}
                return
            }
        }
        if (!prepared.hasAdmission && !prepared.devicePrepared) {
            val id = if (taskId == null && prepared.route != MainChatRoute.Members) deviceId() else null
            assertOwner()
            prepared = prepared.copy(pending = prepared.pending?.copy(deviceId = id), devicePrepared = true)
        }
        var delivery = prepared.outgoing(deliveryScope).delivery
        if (!prepared.hasAdmission) delivery = delivery.beginPersistedAttempt()
        val entry = prepared.copy(delivery = delivery)
        if (entry.hasAdmission) {
            try { store.save(entry) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
        } else store.save(entry)
        if (!original.uploadsReady) original.uploads?.let { releaseUploads(it) }
        var hasReceipt = entry.hasAdmission
        withStore({ it.copy(outgoing = it.outgoing.shows(entry.outgoing(deliveryScope)), sendError = null, failureReasons = it.failureReasons - entry.clientMessageId,
            pendingVoice = entry.voice?.takeIf { entry.receipt == null }?.let { voice -> PendingVoiceState(voice.command.clientMessageId, true, files = voice.files) } ?: it.pendingVoice) }, "attempt") {}
        var accepted = entry
        try {
            if (entry.route == MainChatRoute.Members) {
                val saved = entry.groupReceipt ?: entry.voice?.let { client.sendGroupVoiceMessage(it.command) }
                    ?: retried {
                        val command = entry.pending!!.command
                        entry.clip?.let { client.sendGroupVoiceMessage(it.command(command)) } ?: client.sendGroupMessage(command)
                    }
                assertOwner()
                val files = entry.voice?.files ?: entry.groupFiles
                val message = ConversationMessage(saved.messageId, "user", saved.sequence, saved.text, "completed",
                    entry.clientContext?.currentDate, files.map { it.part() } + listOfNotNull(entry.clientContext?.file?.part()),
                    clientMessageId = entry.clientMessageId, sticker = entry.pending?.command?.sticker)
                accepted = entry.copy(groupReceipt = saved, delivery = delivery.event("receiptAccepted", receiptKey = saved.messageId, serverMessageId = saved.messageId), uploads = null, uploadsReady = false)
                hasReceipt = true; knownAdmissions[accepted.clientMessageId] = accepted
                val admitted = accepted.outgoing(deliveryScope)
                withStore({ it.copy(outgoing = it.outgoing.shows(admitted)) }, "receipt") {}
                val kept = accepted.copy(clip = null, recording = null)
                try {
                    store.save(kept)
                    changeDeliveries { rows -> rows.filterNot { it.clientMessageId == kept.clientMessageId } + kept }
                    store.removeMessage(accountId, taskId, accepted.clientMessageId)
                } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
                entry.recording?.let { withContext(NonCancellable) { voices.release(it) } }
                assertOwner()
                withStore({ it.copy(outgoing = it.outgoing.shows(admitted), pendingVoice = it.pendingVoice?.takeUnless { voice -> voice.clientMessageId == accepted.clientMessageId }) }, "receipt") { restored(listOf(message)) }
                sessionScope.launch { refreshGroupChat() }
                return
            }
            if (accepted.receipt == null) {
                accepted = if (entry.voice != null) {
                    val voice = entry.voice.send(client, entry.route)
                    entry.copy(receipt = MessageReceipt(voice.messageId, voice.submissionId, voice.spentUsage), acceptedVoiceText = voice.text)
                } else entry.copy(receipt = retried { entry.pending!!.send(client, entry.route, entry.gadgetTarget) })
                accepted = accepted.copy(delivery = accepted.outgoing(deliveryScope).delivery, uploads = null, uploadsReady = false)
                knownAdmissions[accepted.clientMessageId] = accepted
                hasReceipt = true
                sentSubmissions += accepted.receipt!!.submissionId
                assertOwner()
                val question = accepted.receipt?.takeIf { taskId == null && entry.gadgetTarget == null }?.let { AcceptedQuestion(it.submissionId, it.spentUsage) }
                withStore({ it.copy(outgoing = it.outgoing.shows(accepted.outgoing(deliveryScope)), question = question ?: it.question) }, "receipt") { followed(accepted.receipt!!.submissionId) }
                try { store.save(accepted) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
            }
            assertOwner()
            val receipt = accepted.receipt!!
            val admitted = accepted.outgoing(deliveryScope)
            perform(withStore({ it.copy(outgoing = it.outgoing.shows(admitted), pendingVoice = it.pendingVoice?.takeUnless { voice -> voice.clientMessageId == admitted.delivery.clientId }) }, "receipt") {
                followed(receipt.submissionId)
            })
        } catch (cancelled: CancellationException) {
            if (sessionJob.isActive) withStore({ it.copy(hasSavedMessageReceipt = it.hasSavedMessageReceipt || hasReceipt,
                pendingVoice = it.pendingVoice?.copy(transcribing = false)) }) {}
            throw cancelled
        } catch (error: Exception) {
            assertOwner()
            val empty = entry.voice != null && accepted.receipt == null && error is ApiException && error.statusCode == 422 && error.code == "empty_transcript"
            val fileGone = !hasReceipt && entry.clientContext?.file != null && error is ApiException && error.code == DRIVE_FILE_UNAVAILABLE
            val unavailable = !fileGone && accepted.receipt == null && error is ApiException && error.statusCode == 404 &&
                (entry.route != MainChatRoute.Agent || entry.gadgetTarget != null)
            val gone = empty || unavailable && !entry.isGroupVoice
            if (gone) { store.removeMessage(accountId, taskId, entry.clientMessageId); assertOwner() }
            if (accountRecovering != null && !hasReceipt && !empty && !unavailable && !fileGone && entry.voice == null && sendWaitsForConnection(error) && waitsForConnection()) {
                val waiting = entry.copy(queued = true, delivery = delivery.copy(phase = "preparing", failureCode = null, retryable = false))
                val kept = runCatching { store.save(waiting) }.isSuccess
                val row = if (kept) waiting else entry.copy(delivery = delivery.event("attemptFailed", attempt = delivery.attempt, code = "unconfirmed", retryable = true))
                withStore({ old -> old.copy(outgoing = old.outgoing.map { if (it.delivery.clientId == entry.clientMessageId) row.outgoing(deliveryScope) else it },
                    sendError = null) }, if (kept) "queued" else "failure") {}
                return
            }
            val strongest = if (hasReceipt) accepted else if (fileGone) entry.copy(uploads = null, uploadsReady = false) else entry
            val failed = strongest.copy(delivery = strongest.outgoing(deliveryScope).delivery.event("attemptFailed", attempt = delivery.attempt,
                code = (error as? ApiException)?.code ?: "unconfirmed", retryable = !empty && !unavailable && !fileGone && !definitiveSendRefusal(error)))
            if (fileGone) {
                store.save(failed)
                try {
                    changeDeliveries { rows -> (rows + failed).distinctBy { it.clientMessageId } }
                    store.removeMessage(accountId, taskId, failed.clientMessageId)
                } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
            } else if (!gone) runCatching { store.save(failed) }
            val reason = if (fileGone) null else (error as? ApiException)?.serverMessage
            withStore({ old -> old.copy(outgoing = old.outgoing.map { row -> if (row.delivery.clientId == entry.clientMessageId) failed.outgoing(deliveryScope) else row },
                sendError = reason, failureReasons = old.failureReasons.explaining(entry.clientMessageId, reason),
                hasSavedMessageReceipt = old.hasSavedMessageReceipt || hasReceipt,
                pendingVoice = old.pendingVoice?.let { voice -> if (voice.clientMessageId == entry.clientMessageId) voice.copy(transcribing = false) else voice }) }, "failure") {}
            if (taskId == null && foreground) sessionScope.launch { runCatching { refreshHistory(resetHydration = false, showLoading = false) } }
        }
    }
    /** A device recovery admits a server-owned follow-up without resending the user's message. */
    suspend fun followSubmission(submissionId: String) = inSession {
        assertOwner()
        perform(withStore(event = "runs") { followed(submissionId) })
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
                var written: String? = null
                try {
                    client.streamSubmission(submissionId).collect { stream ->
                        assertOwner()
                        val messageId = stream.messageId ?: return@collect
                        written = messageId
                        val snapshot = StreamSnapshot(messageId, stream.text, stream.files.map { it.part() } + stream.tools.map { it.part() },
                            stream.status ?: "running", stream.finished, stream.errors.firstOrNull())
                        withStore({ old ->
                            val status = old.messages.firstOrNull { it.id == messageId }?.status
                            val ended = if (snapshot.finished && status in TERMINAL_MESSAGE_STATUSES && status != "cancelled") {
                                ReplyEnd(messageId, status == "failed", submissionId in sentSubmissions,
                                    completed = status == "completed" && !stream.aborted && stream.errors.isEmpty())
                            } else old.replyEnded
                            val waiting = when {
                                stream.finished -> old.waitingOnDevice - submissionId
                                stream.status == "waiting_device" -> old.waitingOnDevice + submissionId
                                stream.status != null -> old.waitingOnDevice - submissionId
                                else -> old.waitingOnDevice
                            }
                            val invocations = if (stream.finished || stream.deviceRequests.isEmpty()) old.deviceInvocations - submissionId
                                else old.deviceInvocations + (submissionId to stream.deviceRequests.mapTo(mutableSetOf()) { it.invocationId })
                            old.copy(steps = stream.steps, tools = stream.tools, replyEnded = ended, waitingOnDevice = waiting, deviceInvocations = invocations)
                        }, "stream") {
                            lost = false
                            streamUpdated(submissionId, java.time.Instant.now().toString(), snapshot)
                        }
                    }
                } catch (cancelled: CancellationException) { outcome = StreamOutcome.Aborted; throw cancelled }
                  catch (error: Exception) { outcome = StreamOutcome.Broken }
                finally {
                    synchronized(subscriptions) { if (subscriptions[submissionId] == coroutineContext[Job]) subscriptions.remove(submissionId) }
                    val finished = written?.takeIf { outcome == StreamOutcome.Finished }
                    perform(withStore(event = "stream") { if (finished != null && fromStore) finishedRuns[submissionId] = finished; streamEnded(submissionId, outcome) }, submissionId)
                }
            }
        }
    }
    suspend fun cancel() = inSession {
        assertOwner()
        try {
            state.value.activeSubmissionIds.forEach { client.cancelSubmission(it) }
            refresh()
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
private fun Map<String, String>.explaining(clientId: String, reason: String?) = if (reason == null) this - clientId else this + (clientId to reason)
