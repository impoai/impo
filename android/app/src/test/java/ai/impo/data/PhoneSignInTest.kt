package ai.impo.data

import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import com.clerk.api.network.model.error.Error as ClerkError

class PhoneSignInTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    @Test fun phoneNumbersBecomeE164() {
        assertEquals("+15551234567", normalizedPhone("+1 (555) 123-4567"))
        assertEquals("+15551234567", normalizedPhone("555.123.4567"))
        assertEquals("+447700900123", normalizedPhone(" +44 7700 900123 "))
        assertNull(normalizedPhone("+1 "))
        assertNull(normalizedPhone("call me"))
    }
    @Test fun knownNumberSignsInAndActivatesOnlyTheCreatedSession() = runTest {
        val service = FakePhoneService()
        val flow = PhoneSignInFlow(service)
        flow.sendCode("+1 555 123 4567")
        assertEquals(listOf("in:+15551234567"), service.sent)
        assertEquals(PhoneStep.Code, flow.state.value.step)
        service.failure = "Incorrect code"
        flow.verify("000000")
        assertEquals("Incorrect code", flow.state.value.error)
        assertTrue(service.activated.isEmpty())
        service.failure = null
        flow.verify(" 123456 ")
        assertEquals("123456", service.code)
        assertEquals(listOf("session_A"), service.activated)
        assertEquals(PhoneStep.Complete, flow.state.value.step)
    }
    @Test fun newNumberSignsUpWithTheSameCodeStep() = runTest {
        val service = FakePhoneService(registered = false)
        val flow = PhoneSignInFlow(service)
        flow.sendCode("5551234567")
        assertEquals(listOf("in:+15551234567", "up:+15551234567"), service.sent)
        assertEquals(PhoneStep.Code, flow.state.value.step)
        assertNull(flow.state.value.error)
    }
    @Test fun failedDeliveryStaysOnTheNumberAndCannotVerify() = runTest {
        val service = FakePhoneService(registered = false)
        service.sendFailure = "Impo is in private beta. Join the waitlist at impo.ai."
        val flow = PhoneSignInFlow(service)
        flow.sendCode("+15551234567")
        assertEquals(PhoneStep.Number, flow.state.value.step)
        assertEquals(service.sendFailure, flow.state.value.error)
        flow.verify("123456")
        assertEquals(0, service.verifyCalls)
    }
    @Test fun aCountryWithoutTextCodesHasItsOwnSentence() {
        val refused: ClerkResult<String, ClerkErrorResponse> = ClerkResult.apiFailure(
            ClerkErrorResponse(listOf(ClerkError(message = "Clerk's own words", code = "unsupported_country_code")), null, ""),
        )
        val failure = assertThrows(IllegalStateException::class.java) { refused.phoneValueOrThrow() }
        assertEquals("Text codes aren't available in this country.", failure.message)
    }
    @Test fun invalidNumberSendsNothing() = runTest {
        val service = FakePhoneService()
        val flow = PhoneSignInFlow(service)
        flow.sendCode("+1 ")
        assertTrue(service.sent.isEmpty())
        assertNotNull(flow.state.value.error)
    }
}

private class FakePhoneService(private val registered: Boolean = true) : PhoneSignInService {
    val sent = mutableListOf<String>()
    var failure: String? = null
    var sendFailure: String? = null
    var code: String? = null
    var verifyCalls = 0
    val activated = mutableListOf<String>()
    override suspend fun sendSignInCode(phone: String) {
        sent.add("in:$phone")
        if (!registered) throw PhoneNotRegistered()
        sendFailure?.let { error(it) }
    }
    override suspend fun sendSignUpCode(phone: String) { sent.add("up:$phone"); sendFailure?.let { error(it) } }
    override suspend fun resend() { sendFailure?.let { error(it) } }
    override suspend fun verify(code: String): String { verifyCalls++; failure?.let { error(it) }; this.code = code; return "session_A" }
    override suspend fun activate(sessionId: String) { activated.add(sessionId) }
}
