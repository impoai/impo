package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

interface GadgetSetupTransport : AutoCloseable {
    val writeLength: Int
    val packets: ReceiveChannel<ByteArray>
    suspend fun write(packet: ByteArray)
}

interface GadgetSetupAccount {
    suspend fun createPairing(name: String): GadgetPairingRecord
    suspend fun removePairing(id: String)
    suspend fun isOnline(id: String): Boolean
}

@Serializable
class GadgetPairingRecord(
    val pairingId: String,
    val accessToken: String,
    val refreshToken: String,
    val apiURL: String,
    val noiseHost: String,
) {
    internal fun provision(join: GadgetWifiRequest.Join) = buildJsonObject {
        put("action", "provision_v2")
        put("ssid", join.ssid)
        put("password", join.password)
        put("access_token", accessToken)
        put("refresh_token", refreshToken)
        put("token_type", "device")
        put("username", "")
        put("api_url_v2", apiURL)
        put("noise_host", noiseHost)
    }
}

@Serializable
data class GadgetWifiNetwork(val ssid: String, val rssi: Int, val secure: Boolean)

sealed interface GadgetWifiRequest {
    data object Scan : GadgetWifiRequest
    class Join(val ssid: String, val password: String) : GadgetWifiRequest
}

sealed interface GadgetSetupState {
    data object Confirm : GadgetSetupState
    data class Wifi(
        val networks: List<GadgetWifiNetwork>,
        val scanning: Boolean,
        val scanningFailed: Boolean = false,
        val issue: GadgetSetupIssue? = null,
    ) : GadgetSetupState
    data object Preparing : GadgetSetupState
    data object JoiningWifi : GadgetSetupState
    data object ConnectingToImpo : GadgetSetupState
    data object WaitingOnline : GadgetSetupState
    data object Done : GadgetSetupState
}

enum class GadgetSetupIssue {
    CONNECTION, NO_RESPONSE, UNSUPPORTED, VERIFICATION, CONFIRM_TIMEOUT, ALREADY_SETUP,
    WIFI_FAILED, MISSING_CREDENTIALS, PREPARATION, JOIN_TIMEOUT, GATEWAY, DEVICE, ONLINE_TIMEOUT, IDLE_TIMEOUT,
}

class GadgetSetupException(val issue: GadgetSetupIssue) : Exception()

suspend fun runGadgetSetup(
    connect: suspend () -> GadgetSetupTransport,
    account: GadgetSetupAccount,
    name: String,
    requests: ReceiveChannel<GadgetWifiRequest>,
    update: (GadgetSetupState) -> Unit,
) = runGadgetSetup(connect, account, name, requests, update, GadgetPairing::start)

internal suspend fun runGadgetSetup(
    connect: suspend () -> GadgetSetupTransport,
    account: GadgetSetupAccount,
    name: String,
    requests: ReceiveChannel<GadgetWifiRequest>,
    update: (GadgetSetupState) -> Unit,
    startPairing: (JsonObject) -> GadgetPairing,
) = coroutineScope {
    var transport: GadgetSetupTransport? = null
    var pending: GadgetPairingRecord? = null
    var creating: Deferred<Unit>? = null
    try {
        val (wire, needsButton) = within(20_000, GadgetSetupIssue.NO_RESPONSE) {
            val connected = connect()
            transport = connected
            val wire = GadgetSetupWire(connected)
            wire.handshake(startPairing)
            wire to wire.confirmation()
        }
        if (needsButton) {
            update(GadgetSetupState.Confirm)
            within(75_000, GadgetSetupIssue.CONFIRM_TIMEOUT) { wire.awaitConfirmation() }
        }
        var wifi = GadgetSetupState.Wifi(emptyList(), scanning = false)
        var scan = true
        while (true) {
            val join = within(300_000, GadgetSetupIssue.IDLE_TIMEOUT) {
                wire.chooseWifi(requests, wifi, scan) { next ->
                    wifi = next
                    update(next)
                }
            }
            scan = false
            update(GadgetSetupState.Preparing)
            if (pending == null) {
                creating = async(start = CoroutineStart.UNDISPATCHED) {
                    withContext(NonCancellable) {
                        pending = withTimeoutOrNull(15_000) { tryAccountRead { account.createPairing(name) } }
                    }
                }
                creating.join()
                currentCoroutineContext().ensureActive()
            }
            val record = pending
            if (record == null) {
                wifi = wifi.copy(issue = GadgetSetupIssue.PREPARATION)
                continue
            }
            update(GadgetSetupState.JoiningWifi)
            val result = within(90_000, GadgetSetupIssue.JOIN_TIMEOUT) { wire.join(record.provision(join), update) }
            val issue = result.issue
            if (issue != null) {
                wifi = wifi.copy(issue = issue)
                continue
            }
            pending = null
            transport?.close()
            transport = null
            update(GadgetSetupState.WaitingOnline)
            within(90_000, GadgetSetupIssue.ONLINE_TIMEOUT) {
                while (tryAccountRead { account.isOnline(record.pairingId) } != true) delay(3_000)
            }
            update(GadgetSetupState.Done)
            break
        }
    } finally {
        transport?.close()
        withContext(NonCancellable) {
            creating?.join()
            pending?.let { record ->
                withTimeoutOrNull(10_000) { tryAccountRead { account.removePairing(record.pairingId) } }
            }
        }
    }
}

private class JoinResult(val issue: GadgetSetupIssue?)

private class GadgetSetupWire(private val transport: GadgetSetupTransport) {
    private val assembler = GadgetBle.Assembler()
    private lateinit var pairing: GadgetPairing

    suspend fun handshake(startPairing: (JsonObject) -> GadgetPairing) {
        write(buildJsonObject { put("action", "get_device_info") })
        pairing = verifyGadgetExchange { startPairing(awaitPlain("device_info")) }
        write(pairing.hello())
        verifyGadgetExchange { pairing.accept(awaitPlain("pairing_ready")) }
        send("pairing_client_finished")
    }

    suspend fun confirmation(): Boolean {
        while (true) {
            when (receive().wireStatus()) {
                "confirm_required" -> return true
                "pairing_confirmed" -> return false
            }
        }
    }

    suspend fun awaitConfirmation() {
        while (receive().wireStatus() != "pairing_confirmed") Unit
    }

    suspend fun chooseWifi(
        requests: ReceiveChannel<GadgetWifiRequest>,
        initial: GadgetSetupState.Wifi,
        scan: Boolean,
        update: (GadgetSetupState.Wifi) -> Unit,
    ): GadgetWifiRequest.Join {
        var wifi = initial
        var scanning = scan
        while (true) {
            if (scanning) {
                wifi = wifi.copy(scanning = true, scanningFailed = false)
                update(wifi)
                send("wifi_scan")
                val networks = withTimeoutOrNull(20_000) { receiveNetworks() }
                wifi = wifi.copy(networks = networks ?: wifi.networks, scanning = false, scanningFailed = networks == null)
            }
            update(wifi)
            val request = awaitRequest(requests)
            if (request is GadgetWifiRequest.Join) return request
            scanning = true
        }
    }

    suspend fun join(command: JsonObject, update: (GadgetSetupState) -> Unit): JoinResult {
        write(verifyGadgetExchange { pairing.seal(command) })
        while (true) {
            when (receive().wireStatus()) {
                "wifi_connecting" -> update(GadgetSetupState.JoiningWifi)
                "wifi_connected" -> update(GadgetSetupState.ConnectingToImpo)
                "wifi_failed" -> return JoinResult(GadgetSetupIssue.WIFI_FAILED)
                "error_missing_credentials" -> return JoinResult(GadgetSetupIssue.MISSING_CREDENTIALS)
                "auth_failed" -> throw GadgetSetupException(GadgetSetupIssue.GATEWAY)
                "auth_ok" -> return JoinResult(null)
            }
        }
    }

    private suspend fun awaitPlain(type: String): JsonObject {
        while (true) {
            val event = nextMessage() ?: continue
            if (event.gadgetText("type") == type) return event
            checkStatus(event)
        }
    }

    private suspend fun receive(): JsonObject {
        while (true) {
            val event = nextMessage() ?: continue
            open(event)?.let { return it }
        }
    }

    private suspend fun receiveNetworks(): List<GadgetWifiNetwork> {
        while (true) {
            val event = receive()
            if (event.gadgetText("type") != "wifi_scan_result") continue
            val networks = (event["networks"] as? JsonArray).orEmpty().mapNotNull {
                runCatching { ProtocolJson.decodeFromJsonElement<GadgetWifiNetwork>(it) }.getOrNull()
            }
            return networks.filter { it.ssid.isNotEmpty() }.sortedByDescending { it.rssi }.distinctBy { it.ssid }
        }
    }

    private suspend fun awaitRequest(requests: ReceiveChannel<GadgetWifiRequest>): GadgetWifiRequest {
        while (true) {
            val request = select<GadgetWifiRequest?> {
                transport.packets.onReceive { packet ->
                    message(packet)?.let(::open)
                    null
                }
                requests.onReceive { it }
            }
            if (request != null) return request
        }
    }

    private fun open(event: JsonObject): JsonObject? {
        if (event.gadgetText("type") != "pairing_encrypted") {
            checkStatus(event)
            return null
        }
        return verifyGadgetExchange { pairing.open(event) }.also(::checkStatus)
    }

    private suspend fun nextMessage(): JsonObject? = message(transport.packets.receive())

    private fun message(packet: ByteArray): JsonObject? {
        val bytes = assembler.receive(packet) ?: return null
        val event = parseGadgetMessage(bytes)
        if (event == null && bytes.decodeToString() == "error_pairing_unavailable")
            throw GadgetSetupException(GadgetSetupIssue.ALREADY_SETUP)
        return event
    }

    private fun checkStatus(event: JsonObject) {
        val status = event.wireStatus()
        val issue = when (status) {
            "pairing_confirm_timeout" -> GadgetSetupIssue.CONFIRM_TIMEOUT
            "error_pairing_unavailable" -> GadgetSetupIssue.ALREADY_SETUP
            "error_missing_credentials" -> return
            else -> if (status.startsWith("error_")) GadgetSetupIssue.DEVICE else return
        }
        throw GadgetSetupException(issue)
    }

    private suspend fun send(action: String) = write(verifyGadgetExchange { pairing.seal(buildJsonObject { put("action", action) }) })

    private suspend fun write(command: JsonObject) {
        val bytes = command.toString().encodeToByteArray()
        for (packet in GadgetBle.packets(bytes, transport.writeLength)) transport.write(packet)
    }
}

private fun JsonObject.wireStatus(): String =
    if (gadgetText("type") == "status") gadgetText("status") else ""

private suspend fun <T : Any> within(milliseconds: Long, issue: GadgetSetupIssue, work: suspend () -> T): T =
    withTimeoutOrNull(milliseconds) { work() } ?: throw GadgetSetupException(issue)

private suspend fun <T> tryAccountRead(work: suspend () -> T): T? = try {
    work()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
