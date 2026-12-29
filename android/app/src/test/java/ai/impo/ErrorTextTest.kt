package ai.impo

import ai.impo.client.ApiException
import ai.impo.client.ProtocolException
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.UnknownHostException

class ErrorTextTest {
    private val fallback = "Couldn't load this."

    @Test fun serverMessagesShowAsTheServerWroteThem() {
        assertEquals("名字太长", ApiException(400, "invalid_name", "名字太长").userText(fallback))
    }

    @Test fun clientDiagnosticsShowTheLocalizedFallback() {
        assertEquals(fallback, ApiException(502, "http_error", "HTTP 502", serverMessage = null).userText(fallback))
        assertEquals(fallback, ApiException(500, "http_error", "", serverMessage = " ").userText(fallback))
        assertEquals(fallback, ProtocolException("Malformed application response").userText(fallback))
        assertEquals(fallback, UnknownHostException("Unable to resolve host \"api.impo.ai\"").userText(fallback))
        assertEquals(fallback, SerializationException("Unexpected JSON token").userText(fallback))
    }

    @Test fun appMessagesAreKept() {
        assertEquals("请先输入手机号码。", IllegalStateException("请先输入手机号码。").userText(fallback))
        assertEquals(fallback, IllegalStateException().userText(fallback))
    }
}
