package ai.impo.nativebridge

import ai.impo.client.NetworkTraffic
import com.nomoat.voiceinput.VoiceSocket
import com.nomoat.voiceinput.VoiceSocketFactory
import com.nomoat.voiceinput.VoiceSocketListener
import okio.utf8Size

internal class MeteredVoiceSockets(private val delegate: VoiceSocketFactory, private val traffic: NetworkTraffic = NetworkTraffic.shared) : VoiceSocketFactory {
    override fun connect(url: String, listener: VoiceSocketListener): VoiceSocket {
        val exchange = traffic.startSocket(url) ?: return delegate.connect(url, listener)
        val socket = delegate.connect(url, object : VoiceSocketListener {
            override fun onOpen() = listener.onOpen()
            override fun onMessage(text: String) { exchange.received(text.utf8Size()); listener.onMessage(text) }
            override fun onClosed() { exchange.end(); listener.onClosed() }
        })
        return object : VoiceSocket {
            override fun send(text: String): Boolean = socket.send(text).also { if (it) exchange.sent(text.utf8Size()) }
            override fun send(bytes: ByteArray): Boolean = socket.send(bytes).also { if (it) exchange.sent(bytes.size.toLong()) }
            override val queuedBytes: Long get() = socket.queuedBytes
            override fun close(code: Int) = socket.close(code)
        }
    }
}
