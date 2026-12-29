package ai.impo.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class GadgetSetupTest {
    @Test fun pairsThroughTheFirmwareVectorAndReusesCredentialsAfterWifiFailure() = runTest {
        val states = mutableListOf<GadgetSetupState>()
        val requests = Channel<GadgetWifiRequest>(1)
        val account = FakeAccount()
        val transport = FakeGadget(listOf(
            listOf(status("wifi_connecting"), status("wifi_failed")),
            listOf(status("wifi_connecting"), status("wifi_connected"), status("auth_ok")),
        ))
        runGadgetSetup({ transport }, account, "ImpoGadget", requests, { step ->
            states += step
            if (step is GadgetSetupState.Wifi && !step.scanning) {
                assertEquals(listOf("Home", "Far"), step.networks.map { it.ssid })
                assertEquals(-40, step.networks.first().rssi)
                assertTrue(requests.trySend(GadgetWifiRequest.Join("Home", if (step.issue == null) "wrong" else "fixed")).isSuccess)
            }
        }, ::pairing)

        assertTrue(states.any { it == GadgetSetupState.Confirm })
        assertEquals(GadgetSetupIssue.WIFI_FAILED, states.filterIsInstance<GadgetSetupState.Wifi>().last().issue)
        assertEquals(listOf(GadgetSetupState.WaitingOnline, GadgetSetupState.Done), states.takeLast(2))
        assertEquals(listOf("wrong", "fixed"), transport.provisioning.map { it.gadgetText("password") })
        assertTrue(transport.provisioning.all {
            it.gadgetText("ssid") == "Home" && it.gadgetText("access_token") == "device-access" &&
                it.gadgetText("refresh_token") == "device-refresh" && it.gadgetText("token_type") == "device"
        })
        assertEquals(1, account.created)
        assertEquals(listOf("pairing", "pairing"), account.reads)
        assertTrue(account.removed.isEmpty())
        assertTrue(transport.closed)
    }

    @Test fun ignoresPlaintextProgressAndTimesOutBeforeIssuingCredentials() = runTest {
        val transport = FakeGadget(confirm = false)
        val account = FakeAccount()
        val states = mutableListOf<GadgetSetupState>()
        val failure = runCatching {
            runGadgetSetup({ transport }, account, "ImpoGadget", Channel(1), states::add, ::pairing)
        }.exceptionOrNull()
        assertEquals(GadgetSetupIssue.CONFIRM_TIMEOUT, (failure as GadgetSetupException).issue)
        assertEquals(listOf(GadgetSetupState.Confirm), states)
        assertEquals(0, account.created)
        assertTrue(transport.closed)
    }

    @Test fun cancellationClosesBluetoothAndRemovesCredentialsReturnedDuringCancellation() = runTest {
        val transport = FakeGadget()
        val account = FakeAccount()
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<Unit>()
        account.beforeCreate = { started.complete(Unit); response.await() }
        val requests = Channel<GadgetWifiRequest>(1)
        val job = launch {
            runGadgetSetup({ transport }, account, "ImpoGadget", requests, { step ->
                if (step is GadgetSetupState.Wifi && !step.scanning) requests.trySend(GadgetWifiRequest.Join("Home", "secret"))
            }, ::pairing)
        }
        started.await()
        job.cancel()
        transport.disconnected.await()
        response.complete(Unit)
        job.cancelAndJoin()

        assertTrue(transport.provisioning.isEmpty())
        assertEquals(listOf("pairing"), account.removed)
    }

    @Test fun keepsThePairingWhenTheGadgetHasStoredItButIsOffline() = runTest {
        val account = FakeAccount().apply { comesOnline = false }
        val transport = FakeGadget(listOf(listOf(status("auth_ok"))))
        val requests = Channel<GadgetWifiRequest>(1)
        val failure = runCatching {
            runGadgetSetup({ transport }, account, "ImpoGadget", requests, { step ->
                if (step is GadgetSetupState.Wifi && !step.scanning) requests.trySend(GadgetWifiRequest.Join("Home", "secret"))
            }, ::pairing)
        }.exceptionOrNull()

        assertEquals(GadgetSetupIssue.ONLINE_TIMEOUT, (failure as GadgetSetupException).issue)
        assertTrue(transport.closed)
        assertTrue(account.removed.isEmpty())
    }

    @Test fun rejectsReplayedAndTamperedRecords() {
        val pairing = pairing(info).also { it.accept(ready) }
        val first = sealed(status("pairing_confirmed"), 0, true)
        assertEquals("pairing_confirmed", pairing.open(first).gadgetText("status"))
        assertEquals(GadgetSetupIssue.VERIFICATION, assertThrows(GadgetSetupException::class.java) { pairing.open(first) }.issue)
        val second = sealed(status("auth_ok"), 1, true)
        val badTag = JsonObject(second + ("tag" to JsonPrimitive("AAAAAAAAAAAAAAAAAAAAAA")))
        assertEquals(GadgetSetupIssue.VERIFICATION, assertThrows(GadgetSetupException::class.java) {
            verifyGadgetExchange { pairing.open(badTag) }
        }.issue)
        assertEquals("auth_ok", pairing.open(second).gadgetText("status"))
    }

    @Test fun framesAtTheAttLimitAndDropsAnOutOfOrderMessage() {
        val message = ByteArray(500) { (it % 251).toByte() }
        val packets = GadgetBle.packets(message, 20)
        val assembler = GadgetBle.Assembler()
        assertTrue(packets.all { it.size <= 20 })
        assertNull(assembler.receive(packets[0]))
        assertNull(assembler.receive(packets[2]))
        assertNull(assembler.receive(packets[1]))
        for (packet in packets.dropLast(1)) assertNull(assembler.receive(packet))
        assertArrayEquals(message, assembler.receive(packets.last()))
    }

    private class FakeAccount : GadgetSetupAccount {
        var created = 0
        var comesOnline = true
        var beforeCreate: suspend () -> Unit = {}
        val removed = mutableListOf<String>()
        val reads = mutableListOf<String>()
        override suspend fun createPairing(name: String): GadgetPairingRecord {
            beforeCreate()
            created++
            return GadgetPairingRecord("pairing", "device-access", "device-refresh", "https://gateway.example", "gateway.example")
        }
        override suspend fun removePairing(id: String) { removed += id }
        override suspend fun isOnline(id: String): Boolean {
            reads += id
            return comesOnline && reads.size > 1
        }
    }

    private class FakeGadget(
        private val outcomes: List<List<JsonObject>> = emptyList(),
        private val confirm: Boolean = true,
    ) : GadgetSetupTransport {
        override val packets = Channel<ByteArray>(128)
        override val writeLength = 20
        private val assembler = GadgetBle.Assembler()
        private var outgoing = 0L
        private var incoming = 0L
        var closed = false
        val disconnected = CompletableDeferred<Unit>()
        val provisioning = mutableListOf<JsonObject>()

        override suspend fun write(packet: ByteArray) {
            val command = assembler.receive(packet)?.let(::parseGadgetMessage) ?: return
            when (command.gadgetText("action")) {
                "get_device_info" -> emit(info)
                "pairing_client_hello" -> {
                    assertEquals(mobilePub, command.gadgetText("mobile_pub"))
                    assertEquals(mobileNonce, command.gadgetText("mobile_nonce"))
                    emit(ready)
                }
                "pairing_encrypted" -> {
                    assertEquals(sessionId, command.gadgetText("session_id"))
                    assertEquals(incoming.toString(), command.gadgetText("counter"))
                    if (incoming == 0L) {
                        assertEquals("LO2pD7qlezotlO0Ouabt8DJxV9hOKXgbwZIOrDoxNh-MouF8", command.gadgetText("ciphertext"))
                        assertEquals("WLUUWnL6UoWRaJ5Wd5jXhw", command.gadgetText("tag"))
                    }
                    val body = parseGadgetMessage(
                        deviceCipher(Cipher.DECRYPT_MODE, incoming++, false).doFinal(
                            decode(command.gadgetText("ciphertext")) + decode(command.gadgetText("tag")),
                        ),
                    )!!
                    when (body.gadgetText("action")) {
                        "pairing_client_finished" -> {
                            event(status("confirm_required"))
                            emit(status("pairing_confirmed"))
                            if (confirm) event(status("pairing_confirmed"))
                        }
                        "wifi_scan" -> event(networks)
                        "provision_v2" -> {
                            val result = outcomes[provisioning.size]
                            provisioning += body
                            result.forEach { event(it) }
                        }
                        else -> error("Unexpected encrypted command")
                    }
                }
                else -> error("Unexpected plaintext command")
            }
        }

        private suspend fun event(event: JsonObject) = emit(sealed(event, outgoing++, true))
        private suspend fun emit(event: JsonObject) {
            for (packet in GadgetBle.packets(event.toString().encodeToByteArray(), 20)) packets.send(packet)
        }
        override fun close() {
            closed = true
            packets.close()
            disconnected.complete(Unit)
        }
    }

    companion object {
        private const val mobilePub = "BGsX0fLhLEJH-Lzm5WOkQPJ3A32BLeszoPShOUXYmMKWT-NC4v4af5uO5-tKfA-eFivOM1drMV7Oy7ZAaDe_UfU"
        private const val mobileNonce = "AAECAwQFBgcICQoLDA0ODw"
        private const val sessionId = "9ZhHd6Rbkqedw5ffaHFDBA"
        private val deviceToMobile = "2208c6d80caa35cd71a5d89ae5f1bf0856e01def5a5e23c82aba926847631e0c".hexToByteArray()
        private val mobileToDevice = "ffe58d50a78cec08b78e220128da2f80913d66f865f24c14a4b21c00e2a96152".hexToByteArray()
        private val info = json("""{"type":"device_info","node_id":"homelink-000001","device_id":"hatch-link:02:00:00:00:00:01","mac":"02:00:00:00:00:01","model":"hatch_link","version":"1.0.0","pairing_protocol":5,"pairing_auth":"none","pairing_policy":"confirm_press"}""")
        private val ready = json("""{"type":"pairing_ready","version":5,"node_id":"homelink-000001","device_id":"hatch-link:02:00:00:00:00:01","mac":"02:00:00:00:00:01","model":"hatch_link","firmware_version":"1.0.0","pairing_auth":"none","pairing_auth_epoch":0,"pairing_policy":"confirm_press","device_pub":"BHzyexiNA09-ilI4AwS1GsPAiWnid_IbNaYLSPxHZpl4B3dVENuO0EApPZrGn3Qw27p9reY86YIpngS3nSJ4c9E","device_nonce":"EBESExQVFhcYGRobHB0eHw","transcript_hash":"4JPG41T-py33iUwUikEuwGB9fRWtuCVZ487wR9rmf_0","session_id":"9ZhHd6Rbkqedw5ffaHFDBA"}""")
        private val networks = json("""{"type":"wifi_scan_result","networks":[{"ssid":"Far","rssi":-80,"secure":true},{"ssid":"Home","rssi":-70,"secure":true},{"ssid":"","rssi":-20,"secure":false},{"ssid":"Home","rssi":-40,"secure":true}]}""")

        private fun pairing(info: JsonObject): GadgetPairing {
            val params = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
                .getParameterSpec(ECParameterSpec::class.java)
            val keys = KeyFactory.getInstance("EC")
            val privateKey = keys.generatePrivate(ECPrivateKeySpec(BigInteger.ONE, params)) as ECPrivateKey
            val publicKey = keys.generatePublic(ECPublicKeySpec(params.generator, params)) as ECPublicKey
            return GadgetPairing(info, privateKey, publicKey, decode(mobileNonce))
        }

        private fun json(text: String) = ProtocolJson.parseToJsonElement(text).jsonObject
        private fun status(value: String) = json("""{"type":"status","status":"$value"}""")
        private fun decode(text: String) = Base64.getUrlDecoder().decode(text)
        private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        private fun sealed(event: JsonObject, counter: Long, fromDevice: Boolean): JsonObject {
            val sealed = deviceCipher(Cipher.ENCRYPT_MODE, counter, fromDevice).doFinal(event.toString().encodeToByteArray())
            return buildJsonObject {
                put("type", "pairing_encrypted")
                put("session_id", sessionId)
                put("counter", counter.toString())
                put("ciphertext", encode(sealed.copyOf(sealed.size - 16)))
                put("tag", encode(sealed.copyOfRange(sealed.size - 16, sealed.size)))
            }
        }

        private fun deviceCipher(mode: Int, counter: Long, fromDevice: Boolean) = Cipher.getInstance("AES/GCM/NoPadding").apply {
            val nonce = ByteBuffer.allocate(12).putInt(if (fromDevice) 0x01000000 else 0).putLong(counter).array()
            val arrow = if (fromDevice) "d2m" else "m2d"
            init(mode, SecretKeySpec(if (fromDevice) deviceToMobile else mobileToDevice, "AES"), GCMParameterSpec(128, nonce))
            updateAAD("hatch-link ble setup v1|$sessionId|$arrow|$counter".encodeToByteArray())
        }
    }
}
