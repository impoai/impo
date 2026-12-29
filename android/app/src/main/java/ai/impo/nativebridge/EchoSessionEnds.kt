package ai.impo.nativebridge

import ai.impo.client.EchoSessionEndReason
import java.time.Instant
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable internal data class PendingSessionEnd(val sessionId: String, val endedAt: Long, val reason: String)

internal class PendingSessionEnds(private val load: () -> String?, private val save: (String?) -> Unit) {
    private val json = Json { ignoreUnknownKeys = true }
    private fun read(): List<PendingSessionEnd> = load()?.let { runCatching { json.decodeFromString<List<PendingSessionEnd>>(it) }.getOrNull() } ?: emptyList()
    private fun write(value: List<PendingSessionEnd>) = save(if (value.isEmpty()) null else json.encodeToString(value))
    val pending: List<PendingSessionEnd> get() = read()
    @Synchronized fun record(sessionId: String, endedAt: Instant, reason: EchoSessionEndReason) {
        write(read().filter { it.sessionId != sessionId } + PendingSessionEnd(sessionId, endedAt.toEpochMilli(), reason.wire))
    }
    suspend fun flush(refused: (Throwable) -> Boolean = { false }, held: (String) -> Boolean = { false },
        send: suspend (sessionId: String, endedAt: Instant, reason: EchoSessionEndReason) -> Unit): Boolean {
        for (entry in read()) {
            if (held(entry.sessionId)) continue
            val reason = EchoSessionEndReason.fromWire(entry.reason) ?: run { remove(entry.sessionId); continue }
            try { send(entry.sessionId, Instant.ofEpochMilli(entry.endedAt), reason); remove(entry.sessionId) }
            catch (failure: Throwable) {
                currentCoroutineContext().ensureActive()
                if (refused(failure)) remove(entry.sessionId)
            }
        }
        return read().none { !held(it.sessionId) }
    }
    @Synchronized fun remove(sessionId: String) = write(read().filter { it.sessionId != sessionId })
}
