package ai.impo.nativebridge

import ai.impo.appString
import ai.impo.R
import ai.impo.photos.PhotoDeviceTools
import android.content.Context
import ai.impo.client.*
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable internal data class NativeDeviceReceipt(
    val accountId: String, val invocationId: String, val toolName: String, val inputHash: String,
    val result: DeviceResult,
)

/** A native read has one durable result for its account/device/invocation/execution identity. */
internal class NativeReceiptStore(root: File, private val accountId: String) {
    private val directory = accountDirectory(root, accountId)
    private fun file(id: String) = File(directory, "${sha256(id.toByteArray())}.json")
    @Synchronized fun load(invocation: DeviceInvocation, claim: ToolClaim): DeviceResult? {
        val file = file(invocation.invocationId)
        if (!file.exists()) return null
        val receipt = nativeJson.decodeFromString<NativeDeviceReceipt>(file.readText())
        require(receipt.accountId == accountId && receipt.invocationId == invocation.invocationId &&
            receipt.toolName == invocation.toolName && receipt.inputHash == inputHash(invocation) &&
            receipt.result.deviceId == invocation.deviceId && receipt.result.executionId == claim.executionId) { "native_receipt_conflict" }
        return receipt.result
    }
    @Synchronized fun save(invocation: DeviceInvocation, claim: ToolClaim, result: DeviceResult) {
        require(result.deviceId == invocation.deviceId && result.executionId == claim.executionId)
        val previous = load(invocation, claim)
        require(previous == null || previous == result) { "native_receipt_conflict" }
        if (previous == null) atomicWrite(file(invocation.invocationId), nativeJson.encodeToString(
            NativeDeviceReceipt(accountId, invocation.invocationId, invocation.toolName, inputHash(invocation), result)).toByteArray())
    }
    private fun inputHash(invocation: DeviceInvocation) = sha256(canonicalJson(invocation.input).toString().toByteArray())
}

/**
 * The photo tools of this phone (contracts/native-device-tools.md, Photos), where it has a photo index. Their results are
 * never saved to send later: each pass reads again under the account, owner, consent and Photos access of that moment.
 */
interface PhotoToolHost {
    /** The nine tool names this host answers. */
    val names: List<String>
    /** Offered for this account now: photo search is on and the photo index belongs to the signed-in person. */
    fun ready(account: NativeAccount): Boolean
    /** Before a call runs and again before its result is sent: the person's own chat, and their AI consent now. */
    fun allowed(invocation: DeviceInvocation): Boolean
    /** Runs one call: its output, or its error code. Null when the account changed: then nothing is sent. */
    suspend fun run(invocation: DeviceInvocation): Pair<kotlinx.serialization.json.JsonElement?, String?>?
}

internal data class DeviceReadProgress(val invocationId: String, val label: Int)

internal fun deviceReadLabel(tool: String): Int? = when (tool) {
    DeviceDataAdapter.CALENDAR_TOOL -> R.string.device_read_calendar
    DeviceDataAdapter.HEALTH_TOOL -> R.string.device_read_health
    DeviceDataAdapter.CONTACTS_TOOL -> R.string.device_read_contacts
    "impo_photos_get_details" -> R.string.my_photos_reading_photo_details
    in PhotoDeviceTools.names -> R.string.photo_life_model_looking_through_your_photos
    else -> null
}

/** Reads owned pending work only while the UI is active, when told it changed; SSE replay never authorizes a native read. */
class DeviceCoordinator internal constructor(context: Context, private val lock: Mutex) {
    constructor(context: Context) : this(context, Mutex())
    private val app = context.applicationContext
    private val adapter = DeviceDataAdapter(app)
    private val preferences = app.getSharedPreferences("native_devices", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var registeredAccount: NativeAccount? = null
    private var registeredTools: List<String>? = null
    @Volatile private var identity: Pair<NativeAccount, String>? = null
    private val mutableDeviceId = MutableStateFlow<String?>(null)
    val deviceId: StateFlow<String?> = mutableDeviceId
    fun deviceIdFor(accountId: String): String? = identity?.takeIf {
        it.first.accountId == accountId && NativeBridge.account() === it.first
    }?.second
    private val mutableError = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = mutableError
    private val mutableReadProgress = MutableStateFlow<DeviceReadProgress?>(null)
    internal val readProgress: StateFlow<DeviceReadProgress?> = mutableReadProgress
    /** The photo index's tools, where this build has one (AppViewModel sets it). */
    @Volatile var photos: PhotoToolHost? = null
    private val installationId: String = preferences.getString("installationId", null) ?: UUID.randomUUID().toString().also {
        check(preferences.edit().putString("installationId", it).commit())
    }

    suspend fun configure(calendarEnabled: Boolean, healthEnabled: Boolean, contactsEnabled: Boolean = false) {
        currentCoroutineContext().ensureActive()
        val account = NativeBridge.account() ?: run {
            lock.withLock { if (NativeBridge.account() == null) clearIdentity() }
            return
        }
        val key = sha256(account.accountId.toByteArray())
        val changed = preferences.getBoolean("calendar_$key", false) != calendarEnabled || preferences.getBoolean("health_$key", false) != healthEnabled ||
            preferences.getBoolean("contacts_$key", false) != contactsEnabled
        // A pending invocation holds lock across network and provider reads. Publish
        // revocation before waiting for it so its pre-submit recheck sees the new opt-in.
        check(preferences.edit().putBoolean("calendar_$key", calendarEnabled).putBoolean("health_$key", healthEnabled)
            .putBoolean("contacts_$key", contactsEnabled).commit())
        lock.withLock {
            requireCurrent(account)
            synchronizeRegistration(account, force = changed)
        }
    }

    /**
     * While the UI is active, pending work is read when the account's event stream says some is
     * waiting for this device (`deviceInvocations`, contracts/sync.md) and once when the stream connects.
     */
    @Volatile private var active = false
    private var reading: Job? = null
    @Volatile private var again = false
    fun start() { active = true }
    fun stop() { active = false; reading?.cancel(); reading = null; mutableReadProgress.value = null }
    /** Reads pending work now; a request while a read runs makes it read once more after. */
    fun poll() {
        if (!active) return
        again = true
        if (reading?.isActive == true) return
        reading = scope.launch {
            while (again && active) {
                again = false
                try { pollOnce() }
                catch (_: AccountChangedException) { clearIdentity() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { mutableError.value = appString(R.string.device_coordinator_device_connections_couldnt_refresh_they) }
            }
        }
    }

    /**
     * Photo search turned on or off, or the index changed account: register again when that changes the tools, as a
     * Calendar or Health toggle does.
     */
    suspend fun refreshTools() {
        val account = NativeBridge.account() ?: return
        lock.withLock { requireCurrent(account); synchronizeRegistration(account) }
    }

    /** Explicit continuation checks this installation and current grants before admitting a new read. */
    suspend fun prepareRecovery(recovery: DeviceRecovery): String = lock.withLock {
        val account = NativeBridge.account() ?: throw AccountChangedException()
        if (!active) throw ClientNoticeException(ClientNotice.Local.DeviceKeepOpen)
        synchronizeRegistration(account, force = true)
        val id = deviceIdFor(account.accountId)
        if (id != recovery.deviceId) throw ClientNoticeException(ClientNotice.Local.DeviceOpenRequired)
        if (recovery.toolName !in currentTools(account)) throw ClientNoticeException(ClientNotice.Local.DeviceAccessRequired)
        requireNotNull(id)
    }

    suspend fun pollOnce() = lock.withLock {
        val account = NativeBridge.account() ?: run { clearIdentity(); return@withLock }
        synchronizeRegistration(account)
        val id = mutableDeviceId.value ?: return@withLock
        if (registeredTools.isNullOrEmpty()) return@withLock
        val receipts = NativeReceiptStore(File(app.filesDir, "native_receipts"), account.accountId)
        val pending = account.api.pendingDeviceInvocations(id)
        for (invocation in pending) {
            currentCoroutineContext().ensureActive()
            requireCurrent(account)
            if (invocation.deviceId != id || Instant.parse(invocation.expiresAt) <= Instant.now()) continue
            val tools = currentTools(account)
            if (invocation.toolName !in tools) continue
            val photoHost = photos?.takeIf { invocation.toolName in it.names }
            if (photoHost != null && !photoHost.allowed(invocation)) continue
            val claim = account.api.claimDeviceInvocation(invocation.invocationId, id)
            requireCurrent(account)
            if (Instant.parse(claim.expiresAt) <= Instant.now()) continue
            if (invocation.toolName !in currentTools(account)) continue
            if (photoHost != null) {
                // Volatile: no receipt; read again on the next pass rather than send a kept result.
                val (output, error) = showRead(invocation) { photoHost.run(invocation) } ?: continue
                requireCurrent(account)
                if (invocation.toolName !in currentTools(account) || !photoHost.allowed(invocation)) continue
                check(account.api.submitDeviceResult(invocation.invocationId, DeviceResult(id, claim.executionId, error == null, output = output, error = error)).accepted)
                continue
            }
            var result = receipts.load(invocation, claim)
            if (result == null) {
                result = try {
                    val output = showRead(invocation) {
                        adapter.execute(invocation.toolName, invocation.input) { fileId, name, mediaType, bytes ->
                            account.api.forOwner(invocation.ownerId).uploadAttachment(fileId, name, mediaType, bytes)
                        }
                    }
                    DeviceResult(id, claim.executionId, true, output = output)
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (failure: Exception) {
                    val code = failure.message?.takeIf { it.matches(Regex("[a-z_]{1,80}")) } ?: "native_read_failed"
                    DeviceResult(id, claim.executionId, false, error = code)
                }
                requireCurrent(account)
                receipts.save(invocation, claim, result)
            }
            // Saved receipts never grant access after the user revokes the capability.
            requireCurrent(account)
            if (invocation.toolName !in currentTools(account)) continue
            check(account.api.submitDeviceResult(invocation.invocationId, result).accepted)
        }
        mutableError.value = null
    }

    private suspend fun <T> showRead(invocation: DeviceInvocation, execute: suspend () -> T): T {
        val progress = deviceReadLabel(invocation.toolName)?.let { DeviceReadProgress(invocation.invocationId, it) }
        mutableReadProgress.value = progress
        try { return execute() }
        finally { mutableReadProgress.compareAndSet(progress, null) }
    }

    private suspend fun synchronizeRegistration(account: NativeAccount, force: Boolean = false) {
        if (registeredAccount !== account) clearIdentity()
        val tools = currentTools(account)
        if (!force && registeredAccount === account && registeredTools == tools && mutableDeviceId.value != null) return
        val registered = account.api.registerDevice(installationId, tools)
        requireCurrent(account)
        registeredAccount = account; registeredTools = tools; mutableDeviceId.value = registered.deviceId
        identity = account to registered.deviceId
        mutableError.value = null
    }
    private suspend fun currentTools(account: NativeAccount): List<String> {
        requireCurrent(account)
        val key = sha256(account.accountId.toByteArray())
        val tools = adapter.enabledTools(preferences.getBoolean("calendar_$key", false), preferences.getBoolean("health_$key", false),
            preferences.getBoolean("contacts_$key", false))
        requireCurrent(account)
        val photoTools = photos?.takeIf { it.ready(account) }?.names ?: emptyList()
        return tools + ClientAction.capabilities + photoTools
    }
    private fun requireCurrent(account: NativeAccount) { if (NativeBridge.account() !== account) throw AccountChangedException() }
    private fun clearIdentity() { identity = null; registeredAccount = null; registeredTools = null; mutableDeviceId.value = null }
}
