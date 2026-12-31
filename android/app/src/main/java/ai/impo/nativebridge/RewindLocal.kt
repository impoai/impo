package ai.impo.nativebridge

import ai.impo.client.ApiException
import ai.impo.client.EchoSessionEndReason
import java.io.File
import java.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable internal enum class RewindDelivery {
    @SerialName("waiting") WAITING,
    @SerialName("registered") REGISTERED,
    @SerialName("unavailable") UNAVAILABLE,
}

@Serializable internal enum class RewindRefusal {
    PLAN, CONSENT, UNSYNCED;
    val message: String get() = when (this) { PLAN -> RewindCopy.PLAN; CONSENT -> RewindCopy.CONSENT; UNSYNCED -> RewindCopy.UNSYNCED }
    val stop: RewindStop get() = when (this) { PLAN -> RewindStop.PLAN; CONSENT -> RewindStop.CONSENT; UNSYNCED -> RewindStop.UNSYNCED }
}

@Serializable internal data class LocalRewind(
    val sessionId: String,
    val startedAt: Long,
    val plannedEndAt: Long,
    val timeZone: String,
    val audio: String? = null,
    val delivery: RewindDelivery = RewindDelivery.WAITING,
    val refusal: RewindRefusal? = null,
    val endedAt: Long? = null,
    val reason: String? = null,
    val aliveAt: Long = startedAt,
    val recovered: Boolean = false,
    val legacyApproved: Boolean = false,
) {
    val registered: Boolean get() = delivery == RewindDelivery.REGISTERED
    val unavailable: Boolean get() = delivery == RewindDelivery.UNAVAILABLE
    val stopped: Boolean get() = endedAt != null
    val endReason: EchoSessionEndReason get() = EchoSessionEndReason.fromWire(reason) ?: EchoSessionEndReason.MANUAL

    fun interruptedEnd(lastAudio: Instant?): Instant {
        val start = Instant.ofEpochMilli(startedAt)
        val latest = listOfNotNull(lastAudio, Instant.ofEpochMilli(aliveAt)).maxOrNull() ?: start
        return latest.coerceIn(start, maxOf(start, Instant.ofEpochMilli(plannedEndAt)))
    }
}

internal fun rewindRefusal(failure: Throwable): RewindRefusal? {
    if (!rewindRefused(failure)) return null
    val refused = failure as ApiException
    return when {
        refused.statusCode == 402 -> RewindRefusal.PLAN
        refused.statusCode == 403 && refused.code == "ai_consent_required" -> RewindRefusal.CONSENT
        else -> RewindRefusal.UNSYNCED
    }
}

internal fun rewindClosed(failure: Throwable): Boolean =
    failure is ApiException && failure.statusCode == 410 && failure.code == "batch_deleted"

internal class RewindRetry {
    private var failures = 0
    fun failed(): Long {
        val delay = minOf(MAX_MS, FIRST_MS shl failures)
        failures = minOf(4, failures + 1)
        return delay
    }
    fun reset() { failures = 0 }
    companion object {
        const val FIRST_MS = 30_000L
        const val MAX_MS = 300_000L
    }
}

internal enum class RewindDeliveryResult { DONE, MOVED, RETRY, UNAVAILABLE }

internal class RewindQueue(
    private val root: File,
    private val accountId: String,
    private val encoder: SpeechEncoder,
    private val transport: RewindTransport,
    private val ends: PendingSessionEnds,
    private val report: RewindReport,
) {
    fun records(): List<LocalRewind> = EchoBatchStore.records(root, accountId).map { row ->
        if (row.stopped && !row.legacyApproved && !row.unavailable &&
            (!row.registered || EchoBatchStore.pendingFiles(root, accountId, row.sessionId)))
            row.copy(delivery = RewindDelivery.UNAVAILABLE, refusal = RewindRefusal.UNSYNCED)
        else row
    }

    suspend fun recover(): Int = lock.withLock {
        var interrupted = 0
        for (record in records().filter { !it.stopped }) {
            val store = EchoBatchStore.openIdle(root, accountId, record.sessionId, encoder) ?: continue
            try {
                val recovered = store.sealInterrupted()
                val endedAt = record.interruptedEnd(store.lastAudioEnd())
                store.saveRecord(record.copy(endedAt = endedAt.toEpochMilli(), reason = EchoSessionEndReason.MANUAL.wire))
                interrupted++
                report("rewind_process_died", null, "ranSeconds=${(endedAt.toEpochMilli() - record.startedAt) / 1000} " +
                    "plannedSeconds=${(record.plannedEndAt - record.startedAt) / 1000} delivery=${record.delivery.name.lowercase()} " +
                    "parts=${recovered.sealed} lost=${recovered.lost}")
            } catch (failure: Exception) {
                report("rewind_recovery_failed", failure, failureDetail(failure))
            } finally {
                store.detach()
            }
        }
        interrupted
    }

    suspend fun deliver(): Boolean = lock.withLock {
        var settled = true
        val seen = mutableSetOf<String>()
        while (true) {
            val record = records().filter { it.stopped && !it.unavailable && it.sessionId !in seen }.minByOrNull { it.startedAt } ?: break
            seen += record.sessionId
            val store = EchoBatchStore.openIdle(root, accountId, record.sessionId, encoder) ?: continue
            val result = try { RewindSession(store, transport, ends, report).deliverStopped() }
                catch (failure: Exception) { report("rewind_delivery_failed", failure, failureDetail(failure)); RewindDeliveryResult.RETRY }
            if (result == RewindDeliveryResult.RETRY || result == RewindDeliveryResult.UNAVAILABLE) store.detach()
            if (result == RewindDeliveryResult.RETRY) settled = false
        }
        settled
    }

    fun holds(sessionId: String): Boolean = records().any { it.sessionId == sessionId && (!it.unavailable || !it.legacyApproved) }

    suspend fun retry(sessionId: String): Boolean = lock.withLock {
        val record = records().firstOrNull { it.sessionId == sessionId && it.unavailable && it.stopped } ?: return@withLock false
        val store = EchoBatchStore.openIdle(root, accountId, sessionId, encoder) ?: return@withLock false
        try {
            val delivery = if (store.record()?.registered == true) RewindDelivery.REGISTERED else RewindDelivery.WAITING
            store.saveRecord(record.copy(delivery = delivery, refusal = null, recovered = false, legacyApproved = true))
        } finally { store.detach() }
        true
    }

    suspend fun delete(sessionId: String): Boolean = lock.withLock {
        if (records().none { it.sessionId == sessionId && it.unavailable }) return@withLock false
        val store = EchoBatchStore.openIdle(root, accountId, sessionId, encoder) ?: return@withLock false
        store.close()
        true
    }

    companion object {
        private val lock = Mutex()
    }
}
