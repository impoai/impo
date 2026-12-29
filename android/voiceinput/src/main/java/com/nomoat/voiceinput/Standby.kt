package com.nomoat.voiceinput

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Passes socket events to whoever owns the socket now: the standby while it waits, a session while it runs. */
internal class ForwardingListener : VoiceSocketListener {
    @Volatile var target: VoiceSocketListener? = null

    override fun onOpen() {
        target?.onOpen()
    }

    override fun onMessage(text: String) {
        target?.onMessage(text)
    }

    override fun onClosed() {
        target?.onClosed()
    }
}

/** A socket signed in by a [VoiceStandby]. */
class StandbySocket internal constructor(val socket: VoiceSocket, internal val relay: ForwardingListener)

/**
 * Keeps one socket signed in before the person presses the button, so a press
 * sends `start` and audio at once: no token, no TCP/TLS handshake, no sign-in.
 * A session takes the socket with [acquire] and gives it back with [release].
 *
 * Lock order: a session may call in while holding its own lock; this class never
 * calls a session while holding its lock.
 */
class VoiceStandby(
    url: String,
    token: (suspend () -> String?)? = null,
    private val socketFactory: VoiceSocketFactory = OkHttpVoiceSocket.Factory(),
    private val scope: CoroutineScope = VoiceSession.defaultScope,
    private val lingerMs: Long = 30_000,
) {
    @Volatile var url: String = url
    @Volatile var token: (suspend () -> String?)? = token

    private val lock = Any()
    private var holds = 0
    private var lingering = false
    private var idle: StandbySocket? = null
    private var opening: StandbySocket? = null
    private var pending = false
    private var busy = false
    private var refused = false
    private var suspended = false
    private var closed = false
    private var attempt = 0
    private var generation = 0L
    private val waiters = ArrayList<CompletableDeferred<StandbySocket?>>()
    private var retryJob: Job? = null
    private var lingerJob: Job? = null
    private var authJob: Job? = null

    val isReady: Boolean get() = synchronized(lock) { idle != null }

    /** Keep a socket ready until the returned function is called. */
    fun hold(): () -> Unit {
        synchronized(lock) {
            if (closed) return {}
            holds++
            lingering = false
            lingerJob?.cancel()
            ensure()
        }
        val released = AtomicBoolean(false)
        return {
            if (released.compareAndSet(false, true)) synchronized(lock) {
                holds--
                if (holds == 0 && !closed) {
                    lingering = true
                    lingerJob?.cancel()
                    lingerJob = scope.launch {
                        delay(lingerMs)
                        synchronized(lock) {
                            lingering = false
                            if (holds == 0) drop()
                        }
                    }
                }
            }
        }
    }

    /** A signed-in socket for one session, or null. Waits up to [waitMs] for a socket that is still signing in. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun acquire(waitMs: Long = 2_000): StandbySocket? {
        val waiter = synchronized(lock) {
            if (busy || closed) return null
            idle?.let {
                idle = null
                busy = true
                it.relay.target = null
                return it
            }
            if (!pending) return null
            CompletableDeferred<StandbySocket?>().also { waiters.add(it) }
        }
        try {
            withTimeoutOrNull(waitMs) { waiter.await() }?.let { return it }
            synchronized(lock) {
                waiters.remove(waiter)
                waiter.complete(null)
            }
            return waiter.await()
        } catch (e: CancellationException) {
            synchronized(lock) { waiters.remove(waiter) }
            if (!waiter.complete(null) && !waiter.isCancelled) waiter.getCompleted()?.let { release(it) }
            throw e
        }
    }

    /** A session gives back the socket it acquired: still open after `done` or `cancel`, or null when it closed. */
    fun release(socket: StandbySocket? = null): Unit = synchronized(lock) {
        busy = false
        if (socket != null) {
            if (wanted() && idle == null && opening == null) adopt(socket) else close(socket)
        }
        ensure()
    }

    /** Sign-in works again (a cold session was accepted, or the app came back): forget a refusal and reconnect now. */
    fun poke(): Unit = synchronized(lock) {
        refused = false
        attempt = 0
        retryJob?.cancel()
        retryJob = null
        ensure()
    }

    /** The app went to the background: close the waiting socket. A running session keeps its own. */
    fun suspend(): Unit = synchronized(lock) {
        if (suspended) return
        suspended = true
        drop()
    }

    fun resume() {
        synchronized(lock) {
            if (!suspended) return
            suspended = false
        }
        poke()
    }

    /** Close for good, for example on sign-out. */
    fun close(): Unit = synchronized(lock) {
        closed = true
        holds = 0
        lingering = false
        lingerJob?.cancel()
        drop()
    }

    private fun wanted(): Boolean = (holds > 0 || lingering) && !suspended && !closed

    private fun ensure() {
        if (!wanted() || refused || busy || idle != null || pending || retryJob != null) return
        open()
    }

    private fun open() {
        val gen = ++generation
        pending = true
        scope.launch {
            val value = try {
                token?.let { issue ->
                    issue()?.takeIf { it.isNotBlank() } ?: error("Voice ticket unavailable")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                synchronized(lock) {
                    if (gen != generation) return@launch
                    if (e is VoiceEndpointError) refused = true
                    failed()
                }
                return@launch
            }
            synchronized(lock) {
                if (gen != generation) return@launch
                if (!wanted()) {
                    settle(null)
                    return@launch
                }
                connect(value)
            }
        }
    }

    private fun connect(tokenValue: String?) {
        val relay = ForwardingListener()
        lateinit var standby: StandbySocket
        relay.target = object : VoiceSocketListener {
            override fun onOpen() = synchronized(lock) {
                if (opening !== standby) return
                if (!standby.socket.send(authMessage(tokenValue))) {
                    close(standby)
                    failed()
                }
            }

            override fun onMessage(text: String) = synchronized(lock) {
                if (opening !== standby) return
                when (val event = parseServerEvent(text)) {
                    ServerEvent.Authed -> {
                        authJob?.cancel()
                        opening = null
                        attempt = 0
                        settle(standby)
                    }
                    is ServerEvent.Error -> {
                        if (!event.retryable) refused = true
                        close(standby)
                        failed()
                    }
                    else -> Unit
                }
            }

            override fun onClosed() = synchronized(lock) {
                if (opening === standby) failed()
            }
        }
        val socket = try {
            socketFactory.connect(url, relay)
        } catch (_: Throwable) {
            failed()
            return
        }
        standby = StandbySocket(socket, relay)
        opening = standby
        authJob = scope.launch {
            delay(AUTH_TIMEOUT_MS)
            synchronized(lock) {
                if (opening === standby) {
                    close(standby)
                    failed()
                }
            }
        }
    }

    // The socket signed in (or null: it did not): hand it to a waiting session, or keep it.
    private fun settle(socket: StandbySocket?) {
        pending = false
        val waiting = ArrayList(waiters)
        waiters.clear()
        if (socket != null) {
            val first = waiting.removeFirstOrNull()
            if (first != null) {
                busy = true
                socket.relay.target = null
                if (!first.complete(socket)) {
                    busy = false
                    if (wanted()) adopt(socket) else close(socket)
                }
            } else if (wanted()) {
                adopt(socket)
            } else {
                close(socket)
            }
        }
        waiting.forEach { it.complete(null) }
    }

    private fun failed() {
        authJob?.cancel()
        opening = null
        settle(null)
        retry()
    }

    private fun retry() {
        if (!wanted() || refused || retryJob != null) return
        val delayMs = BACKOFF_MS[min(attempt, BACKOFF_MS.size - 1)]
        attempt++
        retryJob = scope.launch {
            delay(delayMs)
            synchronized(lock) {
                retryJob = null
                ensure()
            }
        }
    }

    // An idle signed-in socket. Events from an earlier session that still arrive are ignored.
    private fun adopt(socket: StandbySocket) {
        idle = socket
        socket.relay.target = object : VoiceSocketListener {
            override fun onOpen() = Unit

            override fun onMessage(text: String) {
                if (parseServerEvent(text) is ServerEvent.Error) synchronized(lock) { lost(socket) }
            }

            override fun onClosed() = synchronized(lock) { lost(socket) }
        }
    }

    private fun lost(socket: StandbySocket) {
        if (idle !== socket) return
        idle = null
        close(socket)
        retry()
    }

    private fun drop() {
        generation++
        retryJob?.cancel()
        retryJob = null
        authJob?.cancel()
        val wasIdle = idle
        val wasOpening = opening
        idle = null
        opening = null
        wasIdle?.let { close(it) }
        wasOpening?.let { close(it) }
        if (pending) settle(null)
    }

    private fun close(socket: StandbySocket) {
        socket.relay.target = null
        runCatching { socket.socket.close(1000) }
    }

    companion object {
        private val BACKOFF_MS = longArrayOf(1_000, 2_000, 5_000, 10_000, 30_000, 60_000)
        private const val AUTH_TIMEOUT_MS = 10_000L

        private val sharedLock = Any()
        private var shared: Pair<String, VoiceStandby>? = null

        /**
         * One standby for the app, signed in as [account]. A different account closes the old
         * socket first, so a dictation never runs as someone else.
         */
        fun shared(account: String, url: String, token: (suspend () -> String?)?, socket: VoiceSocketFactory, scope: CoroutineScope = VoiceSession.defaultScope): VoiceStandby = synchronized(sharedLock) {
            val current = shared
            if (current != null && current.first == account) {
                current.second.url = url
                current.second.token = token
                return current.second
            }
            current?.second?.close()
            val standby = VoiceStandby(url, token, socket, scope)
            shared = account to standby
            standby
        }

        /** Close the shared standby socket, for example on sign-out. */
        fun closeShared(): Unit = synchronized(sharedLock) {
            shared?.second?.close()
            shared = null
        }
    }
}
