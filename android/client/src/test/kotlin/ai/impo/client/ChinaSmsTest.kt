package ai.impo.client

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/** China SMS codes (contracts/china-sms.md); the same cases as Web china-sms.test.ts. */
class ChinaSmsTest {
    private fun error(status: Int, code: String) = MockResponse().setResponseCode(status).setBody("""{"error":{"code":"$code","message":"Wait a minute.","retryable":true}}""")

    @Test fun onlyMainlandMobileNumbersTakeTheChinaRoute() {
        assertTrue(ChinaSms.isChinaMobile("+8613912345678"))
        listOf("+14155550100", "+8612912345678", "+85291234567", "+861391234567").forEach { assertFalse(it, ChinaSms.isChinaMobile(it)) }
    }

    @Test fun signInSendsNoSessionAndReturnsTheTicket() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"expiresAt":"2026-12-02T08:05:00.000Z","resendAfter":60}"""))
            server.enqueue(MockResponse().setBody("""{"ticket":"t","created":true}"""))
            val base = server.url("/").toString()
            ChinaSms.sendSignInCode(base, "+8613912345678", language = "zh-CN")
            assertEquals("t", ChinaSms.signInTicket(base, "+8613912345678", "123456", language = "zh-TW"))
            val send = server.takeRequest()
            assertEquals("/api/v1/sign-in/china-sms/codes", send.path)
            assertNull(send.getHeader("Authorization"))
            assertEquals("zh-CN", send.getHeader("Accept-Language"))
            val ticket = server.takeRequest()
            assertEquals("/api/v1/sign-in/china-sms/tickets", ticket.path)
            assertEquals("zh-TW", ticket.getHeader("Accept-Language"))
            assertEquals("""{"phone":"+8613912345678","code":"123456"}""", ticket.body.readUtf8())
        }
    }

    @Test fun addingAPhoneSendsTheSessionToken() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"phone":"+8613912345678"}"""))
            ChinaSms.addPhone(server.url("/").toString(), "+8613912345678", "123456", "tok")
            val request = server.takeRequest()
            assertEquals("/api/v1/account/china-phone", request.path)
            assertEquals("Bearer tok", request.getHeader("Authorization"))
        }
    }

    @Test fun aServerWithoutChinaSmsFallsBackAndOtherRefusalsCarryTheMessage() = runBlocking {
        MockWebServer().use { server ->
            val base = server.url("/").toString()
            server.enqueue(error(503, "china_sms_unavailable"))
            assertTrue(runCatching { ChinaSms.sendSignInCode(base, "+8613912345678") }.exceptionOrNull() is ChinaSms.Unavailable)
            server.enqueue(error(404, "not_found"))
            assertTrue(runCatching { ChinaSms.sendSignInCode(base, "+8613912345678") }.exceptionOrNull() is ChinaSms.Unavailable)
            server.enqueue(error(429, "rate_limited").setHeader("Retry-After", "42"))
            val limited = runCatching { ChinaSms.sendSignInCode(base, "+8613912345678") }.exceptionOrNull() as ApiException
            assertEquals("rate_limited", limited.code)
            assertEquals("Wait a minute.", limited.message)
            assertEquals("42", limited.retryAfter)
        }
    }
}
