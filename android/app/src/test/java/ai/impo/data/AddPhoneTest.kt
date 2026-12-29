package ai.impo.data

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class AddPhoneTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    @Test fun skipKeepsOtherMetadataKeys() {
        val merged = skippedMetadata(JsonObject(mapOf("theme" to JsonPrimitive("dark"), PHONE_PROMPT_SKIPPED to JsonPrimitive(false))))
        assertEquals(JsonPrimitive("dark"), merged["theme"])
        assertEquals(JsonPrimitive(true), merged[PHONE_PROMPT_SKIPPED])
        assertEquals(JsonObject(mapOf(PHONE_PROMPT_SKIPPED to JsonPrimitive(true))), skippedMetadata(null))
    }
    @Test fun promptOnlyWithoutNumberOrSkip() {
        assertTrue(AccountPhone(null, false).shouldPrompt)
        assertFalse(AccountPhone(null, true).shouldPrompt)
        assertFalse(AccountPhone("+15551234567", false).shouldPrompt)
    }
    @Test fun numberIsVerifiedWithACode() = runTest {
        val service = FakeAddPhoneService()
        val flow = AddPhoneFlow(service)
        flow.verify("123456")
        assertTrue(service.verified.isEmpty())
        flow.sendCode("(555) 123-4567")
        assertEquals(listOf("+15551234567"), service.sent)
        assertEquals(PhoneStep.Code, flow.state.value.step)
        flow.verify(" 123456 ")
        assertEquals(listOf("123456"), service.verified)
        assertEquals(PhoneStep.Complete, flow.state.value.step)
    }
    @Test fun numberOnAnotherAccountStaysOnTheNumber() = runTest {
        val service = FakeAddPhoneService()
        service.sendFailure = "This number already belongs to another Impo account."
        val flow = AddPhoneFlow(service)
        flow.sendCode("+15551234567")
        assertEquals(PhoneStep.Number, flow.state.value.step)
        assertEquals(service.sendFailure, flow.state.value.error)
    }
    @Test fun notNowSavesTheSkip() = runTest {
        val service = FakeAddPhoneService()
        AddPhoneFlow(service).skip()
        assertEquals(1, service.skips)
    }
}

private class FakeAddPhoneService : AddPhoneService {
    val sent = mutableListOf<String>()
    val verified = mutableListOf<String>()
    var sendFailure: String? = null
    var skips = 0
    override suspend fun sendCode(phone: String) { sendFailure?.let { error(it) }; sent.add(phone) }
    override suspend fun resend() { sendFailure?.let { error(it) } }
    override suspend fun verify(code: String) { verified.add(code) }
    override suspend fun skip() { skips++ }
}
