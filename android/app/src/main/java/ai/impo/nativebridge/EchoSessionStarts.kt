package ai.impo.nativebridge

import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable internal data class PendingSessionStart(val sessionId: String, val startedAt: Long, val plannedEndAt: Long, val timeZone: String)

/**
 * Sessions this device has started and the server has not yet confirmed, per account
 * (contracts/echo-sessions.md, Starting). The server refuses audio of a session it does not
 * have, so the upload worker confirms the registration before a session's first part and
 * keeps the audio on the device until then. Safe to repeat: the server answers the same
 * session again.
 */
internal class PendingSessionStarts(private val load: () -> String?, private val save: (String?) -> Unit) {
    private val json = Json { ignoreUnknownKeys = true }
    private fun read(): List<PendingSessionStart> = load()?.let { runCatching { json.decodeFromString<List<PendingSessionStart>>(it) }.getOrNull() } ?: emptyList()
    private fun write(value: List<PendingSessionStart>) = save(if (value.isEmpty()) null else json.encodeToString(value))
    val pending: List<PendingSessionStart> get() = read()
    @Synchronized fun record(sessionId: String, startedAt: Instant, plannedEndAt: Instant, timeZone: String) {
        write(read().filter { it.sessionId != sessionId } + PendingSessionStart(sessionId, startedAt.toEpochMilli(), plannedEndAt.toEpochMilli(), timeZone))
    }
    fun isPending(sessionId: String): Boolean = read().any { it.sessionId == sessionId }
    /** Registers one session; true when the server has it (or never owed it). A failure keeps it pending. */
    suspend fun confirm(sessionId: String, send: suspend (PendingSessionStart) -> Unit): Boolean {
        val entry = read().firstOrNull { it.sessionId == sessionId } ?: return true
        return runCatching { send(entry) }.onSuccess { remove(sessionId) }.isSuccess
    }
    /** Registers every pending session once; a failure keeps it for next time. */
    suspend fun flush(send: suspend (PendingSessionStart) -> Unit) { for (entry in read()) confirm(entry.sessionId, send) }
    @Synchronized private fun remove(sessionId: String) = write(read().filter { it.sessionId != sessionId })
}
