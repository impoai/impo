package ai.impo.nativebridge

import ai.impo.client.NetworkTraffic
import com.nomoat.voiceinput.VoiceSocket
import com.nomoat.voiceinput.VoiceSocketFactory
import com.nomoat.voiceinput.VoiceSocketListener
import org.junit.Assert.*
import org.junit.Test

class MeteredVoiceSocketsTest {
    private class FakeSocket : VoiceSocket {
        val sent = mutableListOf<Any>()
        var closed: Int? = null
        override fun send(text: String): Boolean = true.also { sent += text }
        override fun send(bytes: ByteArray): Boolean = true.also { sent += bytes }
        override val queuedBytes: Long = 0
        override fun close(code: Int) { closed = code }
    }

    private class Events : VoiceSocketListener {
        val seen = mutableListOf<String>()
        override fun onOpen() { seen += "open" }
        override fun onMessage(text: String) { seen += text }
        override fun onClosed() { seen += "closed" }
    }

    @Test fun theVoiceStreamIsOneRequestWithItsFrames() {
        val traffic = NetworkTraffic().also { it.enabled = true }
        val fake = FakeSocket()
        var inner: VoiceSocketListener? = null
        val events = Events()
        val socket = MeteredVoiceSockets(VoiceSocketFactory { _, listener -> inner = listener; fake }, traffic)
            .connect("wss://api.impo.ai/api/v1/voice/stream?ticket=t1", events)
        val listener = requireNotNull(inner)
        listener.onOpen()
        assertTrue(socket.send(ByteArray(3_200)))
        assertTrue(socket.send("""{"type":"end"}"""))
        listener.onMessage("你好")
        socket.close(1000)
        listener.onClosed()

        val endpoint = traffic.snapshot().endpoints.single()
        assertEquals("WS /api/v1/voice/stream", endpoint.key)
        assertEquals(1, endpoint.count)
        assertEquals(3_200L + 14, endpoint.sent)
        assertEquals(6L, endpoint.received)
        assertNotNull(endpoint.recent.single().durationMs)
        assertEquals(listOf("open", "你好", "closed"), events.seen)
        assertEquals(2, fake.sent.size); assertEquals(1000, fake.closed)
    }

    @Test fun withDebugModeOffTheSocketIsHandedBackAsItIs() {
        val traffic = NetworkTraffic()
        val fake = FakeSocket()
        val socket = MeteredVoiceSockets(VoiceSocketFactory { _, _ -> fake }, traffic).connect("wss://api.impo.ai/api/v1/voice/stream", Events())
        assertSame(fake, socket)
        assertTrue(traffic.snapshot().endpoints.isEmpty())
    }
}
