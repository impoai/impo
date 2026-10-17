package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

@Serializable data class DeviceRecovery(
    val id: String, val conversationId: String, val messageId: String, val deviceId: String,
    val toolName: String, val title: String, val detail: String, val status: String,
    val createdAt: String, val expiresAt: String, val submissionId: String? = null,
)
@Serializable internal data class DeviceRecoveriesResponse(val recoveries: List<DeviceRecovery>)
@Serializable data class DeviceRecoveryResponse(val recovery: DeviceRecovery)
@Serializable data class DeviceRecoveryContinuation(val recovery: DeviceRecovery, val messageId: String, val submissionId: String)

interface DeviceRecoveryApi {
    suspend fun list(): List<DeviceRecovery>
    suspend fun continueReading(id: String, deviceId: String, clientMessageId: String): DeviceRecoveryContinuation
    suspend fun cancel(id: String): DeviceRecovery
}
class HttpDeviceRecoveryApi(private val client: ImpoClient) : DeviceRecoveryApi {
    override suspend fun list() = client.deviceRecoveries()
    override suspend fun continueReading(id: String, deviceId: String, clientMessageId: String) = client.continueDeviceRecovery(id, deviceId, clientMessageId)
    override suspend fun cancel(id: String) = client.cancelDeviceRecovery(id)
}

@Serializable data class UnconfirmedDeviceRecoveryCommand(val accountId: String, val recoveryId: String,
    val previousSubmissionId: String?, val clientMessageId: String)

interface DeviceRecoveryCommandStore {
    suspend fun requestId(accountId: String, recoveryId: String): String
    suspend fun unconfirmed(accountId: String, recoveryId: String): UnconfirmedDeviceRecoveryCommand?
    suspend fun saveUnconfirmed(command: UnconfirmedDeviceRecoveryCommand)
    suspend fun clearUnconfirmed(accountId: String, recoveryId: String)
}

class MemoryDeviceRecoveryCommandStore : DeviceRecoveryCommandStore {
    private val ids = mutableMapOf<Pair<String, String>, String>()
    private val pending = mutableMapOf<Pair<String, String>, UnconfirmedDeviceRecoveryCommand>()
    override suspend fun requestId(accountId: String, recoveryId: String) = ids.getOrPut(accountId to recoveryId) { UUID.randomUUID().toString() }
    override suspend fun unconfirmed(accountId: String, recoveryId: String) = pending[accountId to recoveryId]
    override suspend fun saveUnconfirmed(command: UnconfirmedDeviceRecoveryCommand) { pending[command.accountId to command.recoveryId] = command }
    override suspend fun clearUnconfirmed(accountId: String, recoveryId: String) { pending.remove(accountId to recoveryId) }
}

/** The same explicit continuation keeps its identity across uncertain HTTP responses and app restarts. */
class FileDeviceRecoveryCommandStore(private val directory: File) : DeviceRecoveryCommandStore {
    private val lock = Mutex()
    @Serializable private data class Command(val accountId: String, val recoveryId: String, val clientMessageId: String)
    private fun unconfirmedFile(accountId: String, recoveryId: String): File {
        val key = ProtocolJson.encodeToString(listOf(accountId, recoveryId))
        val name = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(directory, "unconfirmed-$name.json")
    }
    override suspend fun unconfirmed(accountId: String, recoveryId: String): UnconfirmedDeviceRecoveryCommand? = lock.withLock {
        val file = unconfirmedFile(accountId, recoveryId)
        if (!file.exists()) return@withLock null
        ProtocolJson.decodeFromString<UnconfirmedDeviceRecoveryCommand>(file.readText()).also {
            if (it.accountId != accountId || it.recoveryId != recoveryId) throw ProtocolException("Device request ownership changed")
        }
    }
    override suspend fun saveUnconfirmed(command: UnconfirmedDeviceRecoveryCommand) = lock.withLock {
        check(directory.isDirectory || directory.mkdirs()) { "Couldn't save the device request. Try again." }
        val target = unconfirmedFile(command.accountId, command.recoveryId)
        val temporary = File(directory, "${target.name}.tmp")
        FileOutputStream(temporary).use { it.write(ProtocolJson.encodeToString(command).toByteArray()); it.fd.sync() }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        Unit
    }
    override suspend fun clearUnconfirmed(accountId: String, recoveryId: String) = lock.withLock {
        val file = unconfirmedFile(accountId, recoveryId)
        check(!file.exists() || file.delete()) { "Couldn't confirm the saved device request. Try again." }
    }
    override suspend fun requestId(accountId: String, recoveryId: String): String = lock.withLock {
        val key = ProtocolJson.encodeToString(listOf(accountId, recoveryId))
        val name = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val target = File(directory, "$name.json")
        if (target.exists()) {
            val saved = ProtocolJson.decodeFromString<Command>(target.readText())
            if (saved.accountId != accountId || saved.recoveryId != recoveryId) throw ProtocolException("Device request ownership changed")
            return@withLock saved.clientMessageId
        }
        check(directory.isDirectory || directory.mkdirs()) { "Couldn't save the device request. Try again." }
        val command = Command(accountId, recoveryId, UUID.randomUUID().toString())
        val temporary = File(directory, "$name.json.tmp")
        FileOutputStream(temporary).use { it.write(ProtocolJson.encodeToString(command).toByteArray()); it.fd.sync() }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        command.clientMessageId
    }
    suspend fun deleteAccount(accountId: String) = lock.withLock {
        directory.listFiles().orEmpty().forEach { file ->
            val command = runCatching { ProtocolJson.decodeFromString<Command>(file.readText()) }.getOrNull()
            if (command?.accountId == accountId) check(file.delete()) { "Couldn't remove saved device requests" }
        }
    }
}

data class DeviceRecoveryState(
    val recoveries: List<DeviceRecovery> = emptyList(), val loaded: Boolean = false, val loading: Boolean = false,
    val busy: Set<String> = emptySet(), val error: String? = null, val actionErrors: Map<String, String> = emptyMap(),
    val unconfirmed: Set<String> = emptySet(),
)

/** History only renders requests. Only continueReading, called by a tap, admits more work. */
class DeviceRecoverySession(
    private val api: DeviceRecoveryApi, private val accountId: String, private val commands: DeviceRecoveryCommandStore,
    private val isCurrent: () -> Boolean,
    private val prepareDevice: suspend (DeviceRecovery) -> String,
    private val accepted: suspend (String) -> Unit,
    private val reloadHistory: suspend () -> Unit,
) {
    private val lock = Mutex()
    private val terminal = setOf("completed", "cancelled", "expired", "failed")
    private val mutable = MutableStateFlow(DeviceRecoveryState())
    private val followed = mutableMapOf<String, String>()
    val state = mutable.asStateFlow()
    private suspend fun checkAccount() { currentCoroutineContext().ensureActive(); if (!isCurrent()) throw AccountChangedException() }
    suspend fun refresh() = lock.withLock {
        checkAccount()
        mutable.update { it.copy(loading = true) }
        try {
            val rows = api.list()
            checkAccount()
            // Only active requests are listed. One that left the list has ended, so its
            // uncertain attempt is settled and any reply it produced is in history.
            val listed = rows.map { it.id }.toSet()
            var endedUnconfirmed = false
            for (id in (mutable.value.recoveries.map { it.id } + mutable.value.unconfirmed).toSet() - listed)
                if (commands.unconfirmed(accountId, id) != null) { commands.clearUnconfirmed(accountId, id); endedUnconfirmed = true }
            checkAccount()
            val unconfirmed = rows.mapNotNull { row -> reconcileCommand(row)?.let { row.id } }.toSet()
            checkAccount()
            mutable.update { it.copy(recoveries = rows, loaded = true, loading = false, error = null, unconfirmed = unconfirmed,
                actionErrors = it.actionErrors.filterKeys { id -> id in listed }) }
            for (row in rows) if (row.submissionId != null && followed[row.submissionId] != row.status) {
                accepted(row.submissionId); checkAccount()
                followed[row.submissionId] = row.status
            }
            if (endedUnconfirmed) { reloadHistory(); checkAccount() }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (error: Exception) { checkAccount(); mutable.update { it.copy(error = message(error, "Device requests couldn't refresh. Try again.")) } }
        finally { mutable.update { it.copy(loading = false) } }
    }
    suspend fun continueReading(id: String) = action(id) {
        val row = mutable.value.recoveries.firstOrNull { it.id == id } ?: throw ProtocolException("Refresh this device request before continuing.")
        val unconfirmed = reconcileCommand(row)
        if (row.status == "running" && unconfirmed == null) return@action
        check(row.status == "pending" || (row.status == "running" && unconfirmed != null)) { "This request has already changed. Refresh its status." }
        val deviceId = prepareDevice(row)
        checkAccount()
        check(deviceId == row.deviceId) { "Open Impo on the device that received this request to continue." }
        // A reconciled timeout may return to pending after an accepted attempt.
        // Uncertain retries retain that attempt's key; the next explicit attempt gets a new one.
        val requestId = unconfirmed?.clientMessageId ?: commands.requestId(accountId, "$id/${row.submissionId ?: "initial"}")
        commands.saveUnconfirmed(unconfirmed ?: UnconfirmedDeviceRecoveryCommand(accountId, id, row.submissionId, requestId))
        mutable.update { it.copy(unconfirmed = it.unconfirmed + id) }
        checkAccount()
        val receipt = api.continueReading(id, deviceId, requestId)
        checkAccount()
        if (receipt.recovery.id != id || receipt.recovery.deviceId != deviceId) throw ProtocolException("Device request receipt did not match")
        commands.clearUnconfirmed(accountId, id)
        mutable.update { it.copy(unconfirmed = it.unconfirmed - id) }
        replace(receipt.recovery)
        accepted(receipt.submissionId)
        followed[receipt.submissionId] = receipt.recovery.status
    }
    suspend fun cancel(id: String) = action(id) {
        val row = api.cancel(id)
        checkAccount()
        if (row.id != id) throw ProtocolException("Device request receipt did not match")
        reconcileCommand(row)
        if (row.status in terminal) mutable.update { it.copy(recoveries = it.recoveries.filter { old -> old.id != id }) } else replace(row)
    }
    private suspend fun reconcileCommand(row: DeviceRecovery): UnconfirmedDeviceRecoveryCommand? {
        val command = commands.unconfirmed(accountId, row.id) ?: return null
        // Running state alone does not prove the workflow received its signal.
        // A terminal result or a new pending attempt proves the old attempt ended.
        if (row.status in terminal ||
            (row.status == "pending" && row.submissionId != command.previousSubmissionId)) {
            commands.clearUnconfirmed(accountId, row.id)
            mutable.update { it.copy(unconfirmed = it.unconfirmed - row.id) }
            return null
        }
        return command
    }
    private suspend fun action(id: String, operation: suspend () -> Unit) = lock.withLock {
        checkAccount()
        mutable.update { it.copy(busy = it.busy + id, actionErrors = it.actionErrors - id) }
        try { operation(); checkAccount() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { checkAccount(); mutable.update { it.copy(actionErrors = it.actionErrors + (id to message(error, "Couldn't update this request. Try again."))) } }
        finally { mutable.update { it.copy(busy = it.busy - id) } }
    }
    private fun replace(row: DeviceRecovery) { mutable.update { it.copy(recoveries = it.recoveries.map { old -> if (old.id == row.id) row else old }) } }
    private fun message(error: Exception, fallback: String) = when (error) {
        is ApiException, is IllegalStateException, is ProtocolException -> error.message ?: fallback
        else -> fallback
    }
}
