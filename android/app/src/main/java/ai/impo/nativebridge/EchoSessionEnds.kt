package ai.impo.nativebridge

import ai.impo.client.EchoSessionEndReason
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable internal data class PendingSessionEnd(val sessionId: String, val endedAt: Long, val reason: String)

/**
 * Ends this device still owes the server, per account. One attempt at stop time; the rest
 * is retried on the next foreground refresh. The server closes an unended session on its
 * own ten minutes after the planned end, so a lost end only delays the Note.
 */
internal class PendingSessionEnds(private val load: () -> String?, private val save: (String?) -> Unit) {
    private val json = Json { ignoreUnknownKeys = true }
    private fun read(): List<PendingSessionEnd> = load()?.let { runCatching { json.decodeFromString<List<PendingSessionEnd>>(it) }.getOrNull() } ?: emptyList()
    private fun write(value: List<PendingSessionEnd>) = save(if (value.isEmpty()) null else json.encodeToString(value))
    val pending: List<PendingSessionEnd> get() = read()
    @Synchronized fun record(sessionId: String, endedAt: Instant, reason: EchoSessionEndReason) {
        write(read().filter { it.sessionId != sessionId } + PendingSessionEnd(sessionId, endedAt.toEpochMilli(), reason.wire))
    }
    /** Sends each pending end once; a failure keeps it for next time. Safe to repeat: the server ignores a second end. */
    suspend fun flush(send: suspend (sessionId: String, endedAt: Instant, reason: EchoSessionEndReason) -> Unit) {
        for (entry in read()) {
            val reason = EchoSessionEndReason.fromWire(entry.reason) ?: run { remove(entry.sessionId); continue }
            runCatching { send(entry.sessionId, Instant.ofEpochMilli(entry.endedAt), reason) }.onSuccess { remove(entry.sessionId) }
        }
    }
    @Synchronized private fun remove(sessionId: String) = write(read().filter { it.sessionId != sessionId })
}
