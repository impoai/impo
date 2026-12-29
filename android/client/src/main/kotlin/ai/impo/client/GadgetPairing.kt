package ai.impo.client

import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object GadgetBle {
    const val service = "7FDD3D1C-38EA-46CF-8B46-314ECF5F240C"
    const val command = "4D593029-28A2-4A6E-A1F0-3C2D5E8F9B01"
    const val event = "D75DC4CA-7B2B-4E9C-8F0A-1D2E3F4A5B6C"
    private const val marker = 0xFE.toByte()
    private const val maxMessageBytes = 8192

    internal fun packets(message: ByteArray, writeLength: Int): List<ByteArray> {
        val payload = minOf(writeLength, 160) - 3
        require(payload > 0 && message.size <= maxMessageBytes)
        val count = maxOf(1, (message.size + payload - 1) / payload)
        require(count <= 255)
        return List(count) { index ->
            val start = index * payload
            byteArrayOf(marker, index.toByte(), count.toByte()) +
                message.copyOfRange(start, minOf(start + payload, message.size))
        }
    }

    internal class Assembler {
        private val buffer = ByteArrayOutputStream()
        private var total = 0
        private var next = 0

        fun receive(packet: ByteArray): ByteArray? {
            if (packet.firstOrNull() != marker) return packet.takeIf { it.size <= maxMessageBytes }
            if (packet.size < 3) {
                reset()
                return null
            }
            val index = packet[1].toUByte().toInt()
            val count = packet[2].toUByte().toInt()
            if (index == 0) {
                reset()
                total = count
            }
            if (count != total || index != next || index >= count || buffer.size() + packet.size - 3 > maxMessageBytes) {
                reset()
                return null
            }
            buffer.write(packet, 3, packet.size - 3)
            next++
            if (next < total) return null
            return buffer.toByteArray().also { reset() }
        }

        private fun reset() {
            buffer.reset()
            total = 0
            next = 0
        }
    }
}

internal class GadgetPairing(
    private val info: JsonObject,
    private val privateKey: ECPrivateKey,
    publicKey: ECPublicKey,
    private val mobileNonce: ByteArray,
) {
    private val policy = info.gadgetText("pairing_policy")
    private val mobilePoint = (byteArrayOf(4) + coordinate(publicKey.w.affineX) + coordinate(publicKey.w.affineY)).base64()
    private lateinit var sessionId: String
    private lateinit var sendKey: ByteArray
    private lateinit var receiveKey: ByteArray
    private var sendCounter = 0uL
    private var receiveCounter = 0uL

    init {
        if (info.number("pairing_protocol") != 5 || info.gadgetText("model") != "hatch_link" ||
            info.gadgetText("pairing_auth") != "none" || policy !in setOf("confirm_press", "confirm_app")
        ) throw GadgetSetupException(GadgetSetupIssue.UNSUPPORTED)
    }

    fun hello() = buildJsonObject {
        put("action", "pairing_client_hello")
        put("version", 5)
        put("pairing_auth", "none")
        put("pairing_policy", policy)
        put("mobile_pub", mobilePoint)
        put("mobile_nonce", mobileNonce.base64())
    }

    fun accept(ready: JsonObject) {
        val point = ready.gadgetText("device_pub").unbase64()
        val nonce = ready.gadgetText("device_nonce").unbase64()
        if (ready.number("version") != 5 || ready.gadgetText("pairing_auth") != "none" ||
            ready.number("pairing_auth_epoch") != 0 || ready.gadgetText("pairing_policy") != policy ||
            ready.gadgetText("model") != "hatch_link" || point.size != 65 || point[0] != 4.toByte() || nonce.size != 16
        ) throw GadgetSetupException(GadgetSetupIssue.UNSUPPORTED)
        for (field in listOf("device_id", "node_id", "mac")) {
            if (ready.gadgetText(field).isEmpty() || info.gadgetText(field) != ready.gadgetText(field)) rejectRecord()
        }
        if (ready.gadgetText("firmware_version").isEmpty() || ready.gadgetText("firmware_version") != info.gadgetText("version")) rejectRecord()
        val secret = KeyAgreement.getInstance("ECDH").run {
            init(privateKey)
            doPhase(decodePoint(point), true)
            generateSecret()
        }
        val transcript = listOf(
            "hatch-link-pairing-v5",
            "version=5",
            "initiator_role=mobile",
            "responder_role=link",
            "device_id=${ready.gadgetText("device_id")}",
            "node_id=${ready.gadgetText("node_id")}",
            "mac=${ready.gadgetText("mac")}",
            "model=hatch_link",
            "firmware_version=${ready.gadgetText("firmware_version")}",
            "selected_cipher_suite=p256-hkdf-sha256-aes-gcm-v1",
            "pairing_auth=none",
            "pairing_auth_epoch=0",
            "pairing_policy=$policy",
            "confirm_timeout_seconds=${if (policy == "confirm_press") 60 else 0}",
            "mobile_pub=$mobilePoint",
            "device_pub=${ready.gadgetText("device_pub")}",
            "mobile_nonce=${mobileNonce.base64()}",
            "device_nonce=${ready.gadgetText("device_nonce")}",
        ).joinToString("\n").encodeToByteArray().sha256()
        val id = ("hatch-link session id v1".encodeToByteArray() + transcript + secret).sha256().copyOf(16).base64()
        if (ready.gadgetText("transcript_hash") != transcript.base64() || ready.gadgetText("session_id") != id) rejectRecord()
        val salt = (mobileNonce + nonce + transcript).sha256()
        val sessionKey = expand(hmac(salt, secret), recordLabel)
        sendKey = expand(sessionKey, "mobile->device")
        receiveKey = expand(sessionKey, "device->mobile")
        sessionId = id
    }

    fun seal(command: JsonObject): JsonObject {
        val counter = sendCounter
        val sealed = cipher(Cipher.ENCRYPT_MODE, sendKey, 0, "m2d", counter).doFinal(command.toString().encodeToByteArray())
        sendCounter++
        return buildJsonObject {
            put("action", "pairing_encrypted")
            put("session_id", sessionId)
            put("counter", counter.toString())
            put("ciphertext", sealed.copyOf(sealed.size - 16).base64())
            put("tag", sealed.copyOfRange(sealed.size - 16, sealed.size).base64())
        }
    }

    fun open(message: JsonObject): JsonObject {
        val counter = receiveCounter
        if (message.gadgetText("type") != "pairing_encrypted" || message.gadgetText("session_id") != sessionId ||
            message.gadgetText("counter") != counter.toString()
        ) rejectRecord()
        val ciphertext = message.gadgetText("ciphertext").unbase64()
        val tag = message.gadgetText("tag").unbase64()
        if (ciphertext.isEmpty() || tag.size != 16) rejectRecord()
        val plain = cipher(Cipher.DECRYPT_MODE, receiveKey, 1, "d2m", counter).doFinal(ciphertext + tag)
        receiveCounter++
        return parseGadgetMessage(plain) ?: rejectRecord()
    }

    private fun cipher(mode: Int, key: ByteArray, direction: Byte, arrow: String, counter: ULong): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            val nonce = ByteBuffer.allocate(12).put(direction).put(ByteArray(3)).putLong(counter.toLong()).array()
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD("$recordLabel|$sessionId|$arrow|$counter".encodeToByteArray())
        }

    companion object {
        private const val recordLabel = "hatch-link ble setup v1"
        private val curve = ECGenParameterSpec("secp256r1")
        private val base64Pattern = Regex("[A-Za-z0-9_-]+")

        fun start(info: JsonObject): GadgetPairing {
            val keys = KeyPairGenerator.getInstance("EC").apply { initialize(curve) }.generateKeyPair()
            val nonce = ByteArray(16).also(SecureRandom()::nextBytes)
            return GadgetPairing(info, keys.private as ECPrivateKey, keys.public as ECPublicKey, nonce)
        }

        private fun coordinate(value: BigInteger): ByteArray {
            val raw = value.toByteArray()
            val start = maxOf(0, raw.size - 32)
            return ByteArray(32).also { raw.copyInto(it, 32 - (raw.size - start), start) }
        }

        private fun decodePoint(encoded: ByteArray): ECPublicKey {
            val parameters = AlgorithmParameters.getInstance("EC").apply { init(curve) }.getParameterSpec(ECParameterSpec::class.java)
            val point = ECPoint(BigInteger(1, encoded.copyOfRange(1, 33)), BigInteger(1, encoded.copyOfRange(33, 65)))
            return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, parameters)) as ECPublicKey
        }

        private fun ByteArray.base64() = Base64.getUrlEncoder().withoutPadding().encodeToString(this)
        private fun String.unbase64() = if (base64Pattern.matches(this) && length % 4 != 1)
            Base64.getUrlDecoder().decode(this) else rejectRecord()
        private fun ByteArray.sha256() = MessageDigest.getInstance("SHA-256").digest(this)
        private fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }
        private fun expand(key: ByteArray, label: String) = hmac(key, label.encodeToByteArray() + byteArrayOf(1))
        private fun rejectRecord(): Nothing = throw GadgetSetupException(GadgetSetupIssue.VERIFICATION)
    }
}

internal fun JsonObject.gadgetText(key: String): String =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

private fun JsonObject.number(key: String): Int? =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

internal fun parseGadgetMessage(bytes: ByteArray): JsonObject? =
    runCatching { ProtocolJson.parseToJsonElement(bytes.decodeToString()) as? JsonObject }.getOrNull()

internal inline fun <T> verifyGadgetExchange(exchange: () -> T): T = try {
    exchange()
} catch (_: GeneralSecurityException) {
    throw GadgetSetupException(GadgetSetupIssue.VERIFICATION)
} catch (_: IllegalArgumentException) {
    throw GadgetSetupException(GadgetSetupIssue.VERIFICATION)
}
