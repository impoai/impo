package ai.impo.nativebridge

import ai.impo.appQuantity
import ai.impo.appString
import ai.impo.R
import ai.impo.client.ApiException
import ai.impo.client.BatchReceipt
import ai.impo.client.EchoSessionEndReason
import ai.impo.client.ImpoClient
import ai.impo.client.ManifestBatch
import ai.impo.client.endEchoSession
import ai.impo.client.startEchoSession
import ai.impo.client.RewindAudio
import java.time.Instant
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

internal object RewindCopy {
    val PLAN get() = appString(R.string.rewind_session_impo_free_records_up_to)
    val CONSENT get() = appString(R.string.rewind_session_allow_ai_processing_in_impo)
    val QUEUED get() = appString(R.string.rewind_session_audio_queued_to_sync)
    val UNSYNCED get() = appString(R.string.rewind_session_this_rewind_couldnt_sync)
    val DROPPED get() = appString(R.string.rewind_session_some_audio_didnt_reach_impo)
    val RECORDING_PROBLEM get() = appString(R.string.rewind_session_rewind_stopped_because_of_a)
}

internal enum class RewindStop(val reason: EchoSessionEndReason, val code: String?, val message: String?) {
    USER(EchoSessionEndReason.MANUAL, null, null),
    LENGTH(EchoSessionEndReason.DURATION, null, null),
    PERMISSION(EchoSessionEndReason.MANUAL, "rewind_capture_permission", appString(R.string.rewind_session_rewind_stopped_because_microphone_access)),
    MICROPHONE(EchoSessionEndReason.MANUAL, "rewind_capture_microphone", appString(R.string.rewind_session_rewind_stopped_because_the_microphone)),
    VAD(EchoSessionEndReason.MANUAL, "rewind_capture_vad", RewindCopy.RECORDING_PROBLEM),
    ENCODER(EchoSessionEndReason.MANUAL, "rewind_capture_encoder", RewindCopy.RECORDING_PROBLEM),
    STORAGE(EchoSessionEndReason.MANUAL, "rewind_capture_storage", appString(R.string.rewind_session_rewind_stopped_because_this_phone)),
    CAPTURE(EchoSessionEndReason.MANUAL, "rewind_capture_failed", RewindCopy.RECORDING_PROBLEM),
    ACCOUNT(EchoSessionEndReason.MANUAL, "rewind_account_changed", appString(R.string.rewind_session_rewind_stopped_because_your_sign)),
    DESTROYED(EchoSessionEndReason.MANUAL, "rewind_service_destroyed", appString(R.string.rewind_session_rewind_stopped_because_android_closed)),
    PLAN(EchoSessionEndReason.MANUAL, "rewind_refused_plan", RewindCopy.PLAN),
    CONSENT(EchoSessionEndReason.MANUAL, "rewind_refused_consent", RewindCopy.CONSENT),
    UNSYNCED(EchoSessionEndReason.MANUAL, "rewind_refused_unsynced", RewindCopy.UNSYNCED),
}

internal class CaptureFailure(val stop: RewindStop, cause: Throwable? = null, val detail: String? = null) : Exception(stop.code, cause)

internal class RewindSignedOut : Exception("No signed-in account for this Rewind")

internal typealias RewindReport = (code: String, cause: Throwable?, detail: String?) -> Unit

internal fun rewindUnsaved(droppedParts: Int, droppedMs: Long): String? {
    val seconds = ((droppedMs + 500) / 1_000).toInt()
    return when {
        droppedParts <= 0 -> null
        seconds == 0 -> RewindCopy.DROPPED
        seconds < 60 -> appQuantity(R.plurals.rewind_unsaved_seconds, seconds, seconds)
        else -> ((seconds + 30) / 60).let { appQuantity(R.plurals.rewind_unsaved_minutes, it, it) }
    }
}

internal fun rewindStopMessage(stop: RewindStop, lengthLabel: String?, droppedParts: Int, droppedMs: Long = 0): String? = listOfNotNull(
    if (stop == RewindStop.LENGTH) lengthLabel?.let { appString(R.string.rewind_session_rewind_stopped_after_1_s, it) } else stop.message,
    rewindUnsaved(droppedParts, droppedMs),
).joinToString(" ").ifEmpty { null }

private val transientStatuses = setOf(401, 408, 425, 429)

internal fun rewindRefused(failure: Throwable): Boolean =
    failure is ApiException && failure.code != "upload_http_error" && failure.statusCode in 400..499 && failure.statusCode !in transientStatuses

internal fun failureDetail(failure: Throwable?): String? = when (failure) {
    null -> null
    is ApiException -> "status=${failure.statusCode} code=${failure.code.filter { it.isLetterOrDigit() || it == '_' }.take(48)}"
    else -> "cause=${failure.javaClass.name}"
}

internal fun requireMatchingRewindReceipt(receipt: BatchReceipt, requested: ManifestBatch) {
    require(receipt.status == "accepted" && receipt.batchId == requested.batchId &&
        receipt.streamId == requested.streamId && receipt.sequence == requested.sequence) { "Mismatched upload receipt" }
}

internal suspend fun uploadRewindBatch(api: ImpoClient, pending: PendingAudio): BatchReceipt {
    val ticket = api.prepareAudioUpload(pending.manifest)
    val receipt = when (ticket.status) {
        "accepted" -> checkNotNull(ticket.receipt)
        "upload" -> {
            api.uploadAudio(ticket, pending.bytes)
            api.completeAudioUpload(pending.manifest.batch.batchId)
        }
        "uploaded" -> api.completeAudioUpload(pending.manifest.batch.batchId)
        else -> error("Unknown upload status")
    }
    requireMatchingRewindReceipt(receipt, pending.manifest.batch)
    return receipt
}

internal interface RewindTransport {
    suspend fun saveAudio(value: String)
    suspend fun start(sessionId: String, startedAt: Instant, plannedEndAt: Instant, timeZone: String): Boolean
    suspend fun upload(part: PendingAudio): BatchReceipt
    suspend fun end(sessionId: String, endedAt: Instant, reason: EchoSessionEndReason)
    suspend fun abandoned(sessionId: String): AbandonedRewind? = null
}

internal data class AbandonedRewind(val audioRetention: String?)

internal class ApiRewindTransport(private val api: () -> ImpoClient?) : RewindTransport {
    private fun client() = api() ?: throw RewindSignedOut()
    override suspend fun saveAudio(value: String) {
        check(client().setRewindAudio(value).rewindAudio == value) { "Rewind audio choice not saved" }
    }
    override suspend fun start(sessionId: String, startedAt: Instant, plannedEndAt: Instant, timeZone: String): Boolean =
        client().startEchoSession(sessionId, startedAt, plannedEndAt, timeZone).let { it.status == "recording" && it.endedAt == null }
    override suspend fun upload(part: PendingAudio): BatchReceipt = uploadRewindBatch(client(), part)
    override suspend fun end(sessionId: String, endedAt: Instant, reason: EchoSessionEndReason) {
        client().endEchoSession(sessionId, endedAt, reason)
    }
    override suspend fun abandoned(sessionId: String): AbandonedRewind? =
        client().echoSession(sessionId).takeIf { it.endReason == "abandoned" }?.let { AbandonedRewind(it.audioRetention) }
}

internal data class RewindFinish(val endSent: Boolean, val endPending: Boolean, val droppedParts: Int, val kept: Boolean = false)

internal sealed interface RewindRegistration {
    data object Registered : RewindRegistration
    data class Refused(val refusal: RewindRefusal) : RewindRegistration
    data object Closed : RewindRegistration
    data class Retry(val failure: Throwable) : RewindRegistration
}

private sealed interface PartResult {
    data object Sent : PartResult
    data object Dropped : PartResult
    data object Unreadable : PartResult
    data class Failed(val failure: Throwable) : PartResult
    data class Refused(val refusal: RewindRefusal) : PartResult
}

internal class RewindSession(
    val store: EchoBatchStore,
    private val transport: RewindTransport,
    private val ends: PendingSessionEnds,
    private val report: RewindReport,
    private val uploadsFailing: (Boolean) -> Unit = {},
    private val changed: (LocalRewind) -> Unit = {},
) {
    val sessionId: String get() = store.sessionId
    @Volatile var record: LocalRewind = checkNotNull(store.record()) { "This Rewind has no local record" }
        private set
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val online = Channel<Unit>(Channel.CONFLATED)
    private val uploading = Mutex()
    private val retry = RewindRetry()
    @Volatile var sealedParts = 0
        private set
    @Volatile var uploadedParts = 0
        private set
    @Volatile private var refusedParts = 0
    @Volatile var droppedMs = 0L
        private set
    @Volatile private var failing = false
    @Volatile private var finished = false
    private var registerFailures = 0

    suspend fun register(): RewindRegistration {
        val current = record
        if (current.registered) return RewindRegistration.Registered
        if (current.unavailable) return RewindRegistration.Refused(current.refusal ?: RewindRefusal.UNSYNCED)
        current.audio?.let { audio ->
            try {
                withTimeout(START_TIMEOUT_MS) { transport.saveAudio(audio) }
                update { it.copy(audio = null) }
            } catch (failure: Throwable) {
                currentCoroutineContext().ensureActive()
                return retryLater("rewind_audio_save_failed", failure)
            }
        }
        val failure = try {
            val open = withTimeout(START_TIMEOUT_MS) {
                transport.start(sessionId, Instant.ofEpochMilli(current.startedAt), Instant.ofEpochMilli(current.plannedEndAt), current.timeZone)
            }
            if (!open) return RewindRegistration.Closed
            update { it.copy(delivery = RewindDelivery.REGISTERED) }
            registerFailures = 0
            return RewindRegistration.Registered
        } catch (error: Throwable) {
            currentCoroutineContext().ensureActive()
            error
        }
        val refusal = rewindRefusal(failure) ?: return retryLater("rewind_start_failed", failure)
        return refuse(refusal, failure)
    }

    private fun retryLater(code: String, failure: Throwable): RewindRegistration {
        if (++registerFailures == 1) report(code, failure, failureDetail(failure))
        return RewindRegistration.Retry(failure)
    }

    private fun refuse(refusal: RewindRefusal, cause: Throwable?): RewindRegistration.Refused {
        report("rewind_start_refused", cause, failureDetail(cause) ?: "status=closed")
        markUnavailable(refusal)
        return RewindRegistration.Refused(refusal)
    }

    private fun markUnavailable(refusal: RewindRefusal) {
        try { update { it.copy(delivery = RewindDelivery.UNAVAILABLE, refusal = refusal) } }
        catch (failure: Exception) { report("rewind_record_failed", failure, failureDetail(failure)) }
    }

    fun partSealed() {
        sealedParts++
        wake.trySend(Unit)
    }

    fun nudge() {
        online.trySend(Unit)
        wake.trySend(Unit)
    }

    fun alive(now: Instant) {
        if (finished) return
        try { update(notify = false) { it.copy(aliveAt = now.toEpochMilli()) } }
        catch (failure: Exception) { report("rewind_record_failed", failure, failureDetail(failure)) }
    }

    suspend fun deliverWhileRecording(refused: (RewindRefusal) -> Unit) {
        while (true) {
            when (val answer = register()) {
                RewindRegistration.Registered -> break
                is RewindRegistration.Refused -> { refused(answer.refusal); return }
                RewindRegistration.Closed -> { refused(refuse(RewindRefusal.UNSYNCED, null).refusal); return }
                is RewindRegistration.Retry -> if (withTimeoutOrNull(retry.failed()) { online.receive() } != null) retry.reset()
            }
        }
        retry.reset()
        uploadWhileRecording(refused)
    }

    suspend fun uploadWhileRecording(refused: (RewindRefusal) -> Unit = {}) {
        while (true) {
            val pass = uploading.withLock { uploadPending(whileRecording = true) }
            pass.refusal?.let { refused(it); return }
            if (pass.left > 0) withTimeoutOrNull(RETRY_MS) { wake.receive() } else wake.receive()
        }
    }

    fun recordStop(reason: EchoSessionEndReason, endedAt: Instant) {
        check(!finished) { "This Rewind has already ended" }
        finished = true
        try { update { it.copy(endedAt = endedAt.toEpochMilli(), reason = reason.wire) } }
        catch (failure: Exception) { report("rewind_stop_save_failed", failure, failureDetail(failure)) }
    }

    suspend fun finish(reason: EchoSessionEndReason, endedAt: Instant, keepCapture: Boolean = true): RewindFinish {
        recordStop(reason, endedAt)
        if (!record.registered) {
            store.detach()
            if (failing) { failing = false; uploadsFailing(false) }
            return RewindFinish(endSent = false, endPending = false, droppedParts = 0, kept = true)
        }
        val pass = withTimeoutOrNull(DRAIN_MS) { uploading.withLock { uploadPending(whileRecording = false) } }
        if (store.hasPendingAudio(includeCaptures = keepCapture && pass?.refusal == null)) {
            report("rewind_parts_kept", null, "parts=${store.pendingCount()} sealed=$sealedParts uploaded=$uploadedParts")
            store.detach()
            if (failing) { failing = false; uploadsFailing(false) }
            return RewindFinish(endSent = false, endPending = false, droppedParts = refusedParts, kept = true)
        }
        ends.record(sessionId, endedAt, reason)
        val failure: Throwable? = try {
            withTimeout(END_TIMEOUT_MS) { transport.end(sessionId, endedAt, reason) }
            null
        } catch (error: Throwable) {
            currentCoroutineContext().ensureActive()
            error
        }
        val refused = failure != null && rewindRefused(failure)
        if (failure == null || refused) ends.remove(sessionId)
        if (failure != null) report(if (refused) "rewind_end_refused" else "rewind_end_failed", failure, failureDetail(failure))
        droppedMs += store.unsentMs()
        val dropped = store.close() + refusedParts
        if (dropped > 0) report("rewind_parts_dropped", null, "parts=$dropped sealed=$sealedParts uploaded=$uploadedParts")
        if (failing) { failing = false; uploadsFailing(false) }
        return RewindFinish(endSent = failure == null, endPending = failure != null && !refused, droppedParts = dropped)
    }

    private fun unavailable(): RewindDeliveryResult {
        markUnavailable(RewindRefusal.UNSYNCED)
        return RewindDeliveryResult.UNAVAILABLE
    }

    suspend fun deliverStopped(): RewindDeliveryResult {
        finished = true
        val stopped = record
        val endedAt = Instant.ofEpochMilli(checkNotNull(stopped.endedAt) { "This Rewind has not stopped" })
        if (store.hasCaptures()) {
            store.sealInterrupted()
            if (store.hasCaptures()) return unavailable()
        }
        when (register()) {
            is RewindRegistration.Retry -> return RewindDeliveryResult.RETRY
            is RewindRegistration.Refused -> return RewindDeliveryResult.UNAVAILABLE
            RewindRegistration.Closed -> return settleClosed()
            RewindRegistration.Registered -> Unit
        }
        for (batchId in store.pendingBatchIds()) {
            when (val result = uploadPart(batchId, keepIfClosed = true)) {
                is PartResult.Failed -> return RewindDeliveryResult.RETRY
                PartResult.Unreadable -> return unavailable()
                is PartResult.Refused -> {
                    if (result.refusal == RewindRefusal.UNSYNCED) return settleClosed()
                    markUnavailable(result.refusal); return RewindDeliveryResult.UNAVAILABLE
                }
                PartResult.Sent, PartResult.Dropped -> Unit
            }
        }
        if (store.hasPendingAudio()) return unavailable()
        val failure: Throwable? = try {
            withTimeout(END_TIMEOUT_MS) { transport.end(sessionId, endedAt, stopped.endReason) }
            null
        } catch (error: Throwable) {
            currentCoroutineContext().ensureActive()
            error
        }
        if (failure != null && !rewindRefused(failure)) {
            report("rewind_end_failed", failure, failureDetail(failure))
            return RewindDeliveryResult.RETRY
        }
        if (failure != null) report("rewind_end_refused", failure, failureDetail(failure))
        ends.remove(sessionId)
        val dropped = store.close() + refusedParts
        if (dropped > 0) report("rewind_parts_dropped", null, "parts=$dropped uploaded=$uploadedParts")
        return RewindDeliveryResult.DONE
    }

    private suspend fun settleClosed(): RewindDeliveryResult {
        val abandoned = try { withTimeout(END_TIMEOUT_MS) { transport.abandoned(sessionId) } } catch (failure: Throwable) {
            currentCoroutineContext().ensureActive()
            if (!rewindRefused(failure)) { report("rewind_closed_unknown", failure, failureDetail(failure)); return RewindDeliveryResult.RETRY }
            null
        }
        if (abandoned != null && store.splitUnsent(abandoned.audioRetention.takeIf { it == RewindAudio.DELETE }) != null) {
            ends.remove(sessionId)
            return RewindDeliveryResult.MOVED
        }
        report("rewind_closed", null, "abandoned=${abandoned != null}")
        return unavailable()
    }

    fun discard() {
        finished = true
        store.close()
    }

    @Synchronized private fun update(notify: Boolean = true, change: (LocalRewind) -> LocalRewind) {
        val next = change(record)
        store.saveRecord(next)
        record = next
        if (notify) changed(next)
    }

    private data class Pass(val left: Int, val refusal: RewindRefusal? = null)

    private suspend fun uploadPending(whileRecording: Boolean): Pass {
        var refusal: RewindRefusal? = null
        for (batchId in store.pendingBatchIds()) {
            when (val result = uploadPart(batchId, keepIfClosed = !whileRecording)) {
                is PartResult.Failed -> if (whileRecording) break
                PartResult.Unreadable -> break
                is PartResult.Refused -> when {
                    whileRecording -> return Pass(store.pendingCount(), result.refusal)
                    result.refusal == RewindRefusal.UNSYNCED -> break
                    else -> { refusal = result.refusal; dropPart(batchId) }
                }
                PartResult.Sent, PartResult.Dropped -> Unit
            }
        }
        return Pass(store.pendingCount(), refusal)
    }

    private suspend fun uploadPart(batchId: String, keepIfClosed: Boolean): PartResult {
        val part = try { store.loadPending(batchId) } catch (failure: Exception) {
            report("rewind_part_unreadable", failure, failureDetail(failure))
            return PartResult.Unreadable
        }
        return try {
            store.acknowledge(transport.upload(part))
            uploadedParts++
            markFailing(false, null)
            PartResult.Sent
        } catch (failure: Throwable) {
            currentCoroutineContext().ensureActive()
            val refusal = rewindRefusal(failure)
            when {
                refusal == null -> { markFailing(true, failure); PartResult.Failed(failure) }
                refusal != RewindRefusal.UNSYNCED || keepIfClosed && rewindClosed(failure) -> {
                    report("rewind_part_refused", failure, failureDetail(failure))
                    PartResult.Refused(refusal)
                }
                else -> {
                    dropPart(batchId)
                    report("rewind_part_refused", failure, failureDetail(failure))
                    PartResult.Dropped
                }
            }
        }
    }

    private fun dropPart(batchId: String) {
        droppedMs += store.audioMs(batchId)
        store.drop(batchId); refusedParts++
    }

    private fun markFailing(value: Boolean, cause: Throwable?) {
        if (failing == value) return
        failing = value
        if (value) report("rewind_upload_failed", cause, failureDetail(cause))
        if (!finished) uploadsFailing(value)
    }

    companion object {
        const val START_TIMEOUT_MS = 15_000L
        const val DRAIN_MS = 20_000L
        const val END_TIMEOUT_MS = 10_000L
        const val RETRY_MS = 15_000L
    }
}
