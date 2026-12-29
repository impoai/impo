package ai.impo.client

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.BufferedSource
import okio.ByteString
import okio.ForwardingSource
import okio.buffer
import okio.utf8Size

data class TrafficCall(
    val startedAt: Long, val status: Int?, val received: Long, val sent: Long,
    val durationMs: Long?, val cancelled: Boolean, val failed: Boolean,
)

data class TrafficEndpoint(val key: String, val count: Int, val cancelled: Int, val received: Long, val sent: Long, val recent: List<TrafficCall>)

data class TrafficSnapshot(
    val since: Long, val now: Long, val requests: Int, val cancelled: Int, val received: Long, val sent: Long,
    val endpoints: List<TrafficEndpoint>,
) {
    val elapsedMs: Long get() = (now - since).coerceAtLeast(0)
    val perMinute: Double get() = requests * 60_000.0 / elapsedMs.coerceAtLeast(1_000)
}

class NetworkTraffic(private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private var period = 0
    private var since = clock()
    private var requests = 0
    private var cancelled = 0
    private var received = 0L
    private var sent = 0L
    private val endpoints = LinkedHashMap<String, EndpointLog>()

    @Volatile var enabled: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            reset()
        }

    val okHttp: OkHttpClient by lazy { install(OkHttpClient.Builder()).build() }

    fun install(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        if (builder.interceptors().none { it is TrafficCalls }) builder.addInterceptor(TrafficCalls(this))
        if (builder.networkInterceptors().none { it is TrafficWire }) builder.addNetworkInterceptor(TrafficWire)
        return builder
    }

    fun start(method: String, url: HttpUrl): TrafficExchange? = start(endpointKey(method, url))

    fun startSocket(url: String): TrafficExchange? {
        val http = when {
            url.startsWith("ws:", ignoreCase = true) -> "http:" + url.substring(3)
            url.startsWith("wss:", ignoreCase = true) -> "https:" + url.substring(4)
            else -> url
        }
        return http.toHttpUrlOrNull()?.let { start(endpointKey("WS", it)) }
    }

    fun webSocket(client: OkHttpClient, request: Request, listener: WebSocketListener): WebSocket {
        val exchange = start("WS", request.url) ?: return client.newWebSocket(request, listener)
        exchange.sent(request.headers.byteCount())
        val socket = TrafficWebSocket(exchange)
        socket.attach(client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                socket.attach(webSocket)
                exchange.status(response.code); exchange.received(response.headers.byteCount())
                listener.onOpen(socket, response)
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                socket.attach(webSocket); exchange.received(text.utf8Size()); listener.onMessage(socket, text)
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                socket.attach(webSocket); exchange.received(bytes.size.toLong()); listener.onMessage(socket, bytes)
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                socket.attach(webSocket); listener.onClosing(socket, code, reason)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                socket.attach(webSocket); exchange.end(); listener.onClosed(socket, code, reason)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                socket.attach(webSocket)
                response?.let { exchange.status(it.code) }
                exchange.end(cancelled = socket.cancelled, failed = !socket.cancelled)
                listener.onFailure(socket, t, response)
            }
        }))
        return socket
    }

    fun reset() = synchronized(lock) {
        period++
        since = clock()
        requests = 0; cancelled = 0; received = 0; sent = 0
        endpoints.clear()
    }

    fun snapshot(): TrafficSnapshot = synchronized(lock) {
        val now = clock()
        val rows = endpoints.values.map { log ->
            TrafficEndpoint(log.key, log.count, log.cancelled, log.received, log.sent, log.recent.map { it.call() })
        }.sortedWith(compareByDescending<TrafficEndpoint> { it.count }.thenByDescending { it.received }.thenBy { it.key })
        TrafficSnapshot(since, now, requests, cancelled, received, sent, rows)
    }

    private fun start(key: String): TrafficExchange? {
        if (!enabled) return null
        return synchronized(lock) {
            val record = TrafficRecord(period, clock())
            val log = endpoints.getOrPut(key) { EndpointLog(key) }
            log.count++; requests++
            log.recent.addLast(record)
            while (log.recent.size > RECENT_CALLS) log.recent.removeFirst()
            TrafficExchange(this, key, record)
        }
    }

    internal fun retried(exchange: TrafficExchange) {
        if (!enabled) return
        synchronized(lock) {
            if (exchange.record.period != period) return
            endpoints[exchange.key]?.let { it.count++; requests++ }
        }
    }

    internal fun add(exchange: TrafficExchange, receivedBytes: Long, sentBytes: Long) {
        if (!enabled || (receivedBytes <= 0 && sentBytes <= 0)) return
        synchronized(lock) {
            val log = endpoints.getOrPut(exchange.key) { EndpointLog(exchange.key) }
            log.received += receivedBytes.coerceAtLeast(0); log.sent += sentBytes.coerceAtLeast(0)
            received += receivedBytes.coerceAtLeast(0); sent += sentBytes.coerceAtLeast(0)
            exchange.record.received += receivedBytes.coerceAtLeast(0); exchange.record.sent += sentBytes.coerceAtLeast(0)
        }
    }

    internal fun status(exchange: TrafficExchange, code: Int) = synchronized(lock) { exchange.record.status = code }

    internal fun end(exchange: TrafficExchange, wasCancelled: Boolean, failed: Boolean) = synchronized(lock) {
        val record = exchange.record
        record.endedAt = clock(); record.cancelled = wasCancelled; record.failed = failed && !wasCancelled
        if (wasCancelled && enabled && record.period == period) {
            cancelled++
            endpoints[exchange.key]?.let { it.cancelled++ }
        }
    }

    private class EndpointLog(val key: String) {
        var count = 0
        var cancelled = 0
        var received = 0L
        var sent = 0L
        val recent = ArrayDeque<TrafficRecord>()
    }

    companion object {
        const val RECENT_CALLS = 20
        val shared = NetworkTraffic()

        fun endpointKey(method: String, url: HttpUrl): String {
            val segments = url.pathSegments.filter { it.isNotEmpty() }
            val path = segments.joinToString("/", prefix = "/") { templateSegment(it) }
            return if ("api" in segments) "$method $path" else "$method ${url.host}$path"
        }

        fun templateSegment(segment: String): String {
            val dot = segment.lastIndexOf('.')
            val extension = if (dot > 0 && segment.length - dot in 2..6 && segment.substring(dot + 1).all(Char::isLetterOrDigit)) segment.substring(dot) else ""
            val stem = segment.removeSuffix(extension)
            return if (isIdentifier(stem)) "{id}$extension" else segment
        }

        private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

        private fun isIdentifier(value: String): Boolean {
            if (value.isEmpty()) return false
            if (uuid.matches(value) || value.all(Char::isDigit)) return true
            val token = value.all { it.isLetterOrDigit() || it == '-' || it == '_' }
            return token && (value.length >= 20 || (value.length >= 6 && value.any(Char::isDigit)))
        }
    }
}

internal class TrafficRecord(val period: Int, val startedAt: Long) {
    var status: Int? = null
    var received = 0L
    var sent = 0L
    var endedAt: Long? = null
    var cancelled = false
    var failed = false
    fun call() = TrafficCall(startedAt, status, received, sent, endedAt?.let { it - startedAt }, cancelled, failed)
}

class TrafficExchange internal constructor(private val traffic: NetworkTraffic, internal val key: String, internal val record: TrafficRecord) {
    private val attempts = AtomicInteger(0)
    private val ended = AtomicBoolean(false)
    fun attempt() { if (attempts.incrementAndGet() > 1) traffic.retried(this) }
    fun sent(bytes: Long) = traffic.add(this, 0, bytes)
    fun received(bytes: Long) = traffic.add(this, bytes, 0)
    fun status(code: Int) = traffic.status(this, code)
    fun end(cancelled: Boolean = false, failed: Boolean = false) { if (ended.compareAndSet(false, true)) traffic.end(this, cancelled, failed) }
}

private class TrafficCalls(private val traffic: NetworkTraffic) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.header("Upgrade") != null) return chain.proceed(request)
        val exchange = traffic.start(request.method, request.url) ?: return chain.proceed(request)
        val response = try {
            chain.proceed(request.newBuilder().tag(TrafficExchange::class.java, exchange).build())
        } catch (error: IOException) {
            exchange.end(cancelled = chain.call().isCanceled(), failed = true); throw error
        } catch (error: RuntimeException) {
            exchange.end(failed = true); throw error
        }
        val body = response.body ?: return response.also { exchange.end() }
        return response.newBuilder().body(TrafficBody(body, chain.call(), exchange, wire = false)).build()
    }
}

private object TrafficWire : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val exchange = request.tag(TrafficExchange::class.java) ?: return chain.proceed(request)
        exchange.attempt()
        exchange.sent(request.headers.byteCount() + (request.body?.contentLength()?.coerceAtLeast(0) ?: 0))
        val response = chain.proceed(request)
        exchange.status(response.code)
        exchange.received(response.headers.byteCount())
        val body = response.body ?: return response
        return response.newBuilder().body(TrafficBody(body, chain.call(), exchange, wire = true)).build()
    }
}

private class TrafficBody(private val delegate: ResponseBody, private val call: Call, private val exchange: TrafficExchange, private val wire: Boolean) : ResponseBody() {
    private val counted: BufferedSource by lazy {
        object : ForwardingSource(delegate.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val read = try { super.read(sink, byteCount) } catch (error: IOException) {
                    if (!wire) exchange.end(cancelled = call.isCanceled(), failed = true)
                    throw error
                }
                if (wire && read > 0) exchange.received(read)
                if (!wire && read == -1L) exchange.end()
                return read
            }
            override fun close() {
                super.close()
                if (!wire) exchange.end(cancelled = call.isCanceled())
            }
        }.buffer()
    }
    override fun contentType(): MediaType? = delegate.contentType()
    override fun contentLength(): Long = delegate.contentLength()
    override fun source(): BufferedSource = counted
}

private class TrafficWebSocket(private val exchange: TrafficExchange) : WebSocket {
    @Volatile private var real: WebSocket? = null
    @Volatile var cancelled = false
        private set
    fun attach(socket: WebSocket) { if (real == null) real = socket }
    private val socket: WebSocket get() = checkNotNull(real)
    override fun request(): Request = socket.request()
    override fun queueSize(): Long = socket.queueSize()
    override fun send(text: String): Boolean = socket.send(text).also { if (it) exchange.sent(text.utf8Size()) }
    override fun send(bytes: ByteString): Boolean = socket.send(bytes).also { if (it) exchange.sent(bytes.size.toLong()) }
    override fun close(code: Int, reason: String?): Boolean = socket.close(code, reason)
    override fun cancel() { cancelled = true; socket.cancel() }
}
