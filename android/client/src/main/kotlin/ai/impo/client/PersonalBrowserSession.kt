package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URI
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

data class PersonalBrowserState(
    val status: PersonalBrowserStatus? = null, val viewer: BrowserViewer? = null, val error: String? = null,
    val busy: Boolean = false, val domain: String = "", val pageId: String? = null, val touchMode: Boolean = true,
    val controllerId: String? = null,
) {
    val humanControl get() = status?.humanControl == true && status.controllerId == controllerId
    val canControl get() = humanControl && viewer != null && viewer.generation == status?.generation && !busy
}

/**
 * One viewer screen's controller: open or attach, read the status again on each `browser` notice
 * ([changes], contracts/sync.md), renew the viewer before it expires, heartbeat every 25 s while
 * starting or ready, and detach on leave. Callers run it from one (main) dispatcher; [detachScope]
 * outlives the screen so the detach request is still sent.
 */
class PersonalBrowserSession(
    private val client: ImpoClient, private val detachScope: CoroutineScope,
    private val changes: Flow<Unit> = emptyFlow(), private val now: () -> Long = System::currentTimeMillis,
) {
    val controllerId: String = UUID.randomUUID().toString()
    private val mutable = MutableStateFlow(PersonalBrowserState(controllerId = controllerId))
    val state = mutable.asStateFlow()
    private val operation = AtomicInteger()
    private val controlRevision = AtomicInteger()
    private var renewalAt = Long.MIN_VALUE
    private var resumeId = UUID.randomUUID().toString()

    suspend fun run() = coroutineScope {
        val current = operation.incrementAndGet()
        fun active() = operation.get() == current
        val changed = Channel<Unit>(Channel.CONFLATED)
        val listener = launch { changes.collect { changed.trySend(Unit) } }
        try {
            val opened = client.browserControl("open", controllerId)
            if (!active()) return@coroutineScope
            mutable.update { it.copy(status = opened) }
            var reopenAfterCleanup = opened.status == "closing"
            var heartbeat: Long? = null
            var read = true
            while (active()) {
                if (read) {
                    val revision = controlRevision.get()
                    val next = client.browserStatus()
                    currentCoroutineContext().ensureActive()
                    if (!active()) return@coroutineScope
                    if (revision != controlRevision.get()) continue
                    mutable.update { it.copy(status = next, viewer = if (next.status != "ready") null else it.viewer, pageId = if (next.status != "ready") null else it.pageId) }
                    if (next.status == "idle") {
                        if (reopenAfterCleanup) {
                            reopenAfterCleanup = false
                            val reopened = client.browserControl("open", controllerId)
                            if (active()) mutable.update { it.copy(status = reopened) }
                            continue
                        }
                        mutable.update { it.copy(viewer = null, error = SESSION_ENDED) }
                    }
                    if (next.status == "failed") mutable.update { it.copy(error = next.error ?: "Could not open your browser.") }
                    if (next.status == "ready") {
                        if (mutable.value.viewer?.generation != next.generation) refreshViewer()
                    }
                }
                val status = mutable.value.status
                val beating = status?.status in setOf("starting", "ready")
                // The heartbeat is the controller's lease, a write; the server announces no change for it.
                if (beating && (heartbeat == null || now() - heartbeat >= HEARTBEAT_MILLIS)) { client.browserControl("heartbeat", controllerId); heartbeat = now() }
                val viewing = status?.status == "ready" && mutable.value.viewer != null
                // The viewer URL is a short-lived credential; it is renewed before it expires.
                if (viewing && now() >= renewalAt) refreshViewer()
                val due = listOfNotNull(heartbeat?.takeIf { beating }?.let { it + HEARTBEAT_MILLIS - now() }, renewalAt.takeIf { viewing }?.let { it - now() })
                read = if (due.isEmpty()) { changed.receive(); true } else withTimeoutOrNull(due.min().coerceAtLeast(1)) { changed.receive(); true } ?: false
            }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (error: Exception) { if (active()) mutable.update { it.copy(viewer = null, pageId = null, error = message(error)) } }
        finally { listener.cancel() }
    }
    /** Fetches a viewer for the current generation, optionally for another tab. */
    suspend fun refreshViewer(selected: String? = null) {
        val status = mutable.value.status
        val generation = status?.generation
        if (generation == null || status.status != "ready") return
        val current = operation.get()
        val revision = controlRevision.get()
        val result = client.browserViewer(controllerId, generation, selected)
        currentCoroutineContext().ensureActive()
        if (current != operation.get() || revision != controlRevision.get() || mutable.value.status?.generation != generation || mutable.value.status?.status != "ready") return
        renewalAt = now() + (result.refreshAfterSeconds ?: 480) * 1_000L
        val location = result.pages?.firstOrNull { it.id == result.pageId }?.url
        mutable.update { it.copy(viewer = result, pageId = result.pageId, error = null, domain = location?.let(::domainOf) ?: it.domain) }
    }
    /** Menu actions report a failed refresh instead of dropping it. */
    suspend fun refreshConnection(selected: String? = null) {
        try { refreshViewer(selected) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { mutable.update { it.copy(error = message(error)) } }
    }
    fun setLocation(url: String) { mutable.update { it.copy(domain = domainOf(url)) } }
    fun disconnected() { mutable.update { it.copy(error = "Connection lost. Refresh the connection to continue.") } }
    fun toggleTouchMode() { mutable.update { it.copy(touchMode = !it.touchMode) } }
    suspend fun control(action: String): Boolean {
        if (mutable.value.busy) return false
        controlRevision.incrementAndGet()
        mutable.update { it.copy(busy = true) }
        return try {
            val status = client.browserControl(action, controllerId, if (action == "resume") resumeId else null)
            if (action == "resume") resumeId = UUID.randomUUID().toString()
            mutable.update { it.copy(status = status, error = null) }; true
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (error: Exception) { mutable.update { it.copy(error = message(error)) }; false }
          finally { mutable.update { it.copy(busy = false) } }
    }
    suspend fun input(command: BrowserCommand): Boolean {
        val value = mutable.value
        val generation = value.status?.generation
        val pageId = value.pageId
        if (!value.canControl || generation == null || pageId == null) return false
        controlRevision.incrementAndGet()
        mutable.update { it.copy(busy = true) }
        return try {
            client.browserInput(controllerId, generation, pageId, command)
            mutable.update { it.copy(error = null) }; true
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (error: Exception) { mutable.update { it.copy(error = message(error)) }; false }
          finally { mutable.update { it.copy(busy = false) } }
    }
    /** Leaves this view without closing other views; the provider timeout bounds session lifetime. */
    fun detach() {
        operation.incrementAndGet()
        mutable.update { it.copy(viewer = null) }
        detachScope.launch(NonCancellable) { runCatching { client.browserControl("detach", controllerId) } }
    }

    companion object {
        private const val HEARTBEAT_MILLIS = 25_000L
        const val SESSION_ENDED = "Your browser session ended. Reopen it to continue with your saved profile."
        fun domainOf(url: String): String = runCatching { URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Your browser"
        private fun message(error: Exception): String =
            if (error is ApiException) error.message else "Can't reach Impo. Check your connection and try again."
    }
}
