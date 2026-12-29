package ai.impo.data

import com.clerk.api.signin.SignIn
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class TicketSignInTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private class FakeTicketService(var result: SignIn) : TicketSignInService {
        val started = mutableListOf<String>()
        val activated = mutableListOf<String>()
        override suspend fun start(ticket: String): SignIn { started += ticket; return result }
        override suspend fun activate(sessionId: String) { activated += sessionId }
    }

    @Test fun completeTicketActivatesOnlyTheCreatedSession() = runTest {
        val service = FakeTicketService(SignIn("attempt", SignIn.Status.COMPLETE, createdSessionId = "session_A"))
        completeTicketSignIn(" ticket_value\n", service)
        assertEquals(listOf("ticket_value"), service.started)
        assertEquals(listOf("session_A"), service.activated)
    }

    @Test fun incompleteTicketNeverActivatesASession() = runTest {
        val service = FakeTicketService(SignIn("attempt", SignIn.Status.NEEDS_SECOND_FACTOR, createdSessionId = "session_A"))
        val failure = runCatching { completeTicketSignIn("ticket_value", service) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertFalse(failure!!.message!!.contains("ticket_value"))
        assertTrue(service.activated.isEmpty())
    }

    @Test fun completeTicketWithoutSessionFails() = runTest {
        val service = FakeTicketService(SignIn("attempt", SignIn.Status.COMPLETE))
        assertTrue(runCatching { completeTicketSignIn("ticket_value", service) }.isFailure)
        assertTrue(service.activated.isEmpty())
    }

    @Test fun blankTicketNeverReachesClerk() = runTest {
        val service = FakeTicketService(SignIn("attempt", SignIn.Status.COMPLETE, createdSessionId = "session_A"))
        assertTrue(runCatching { completeTicketSignIn("  ", service) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(service.started.isEmpty())
        assertTrue(service.activated.isEmpty())
    }
}
