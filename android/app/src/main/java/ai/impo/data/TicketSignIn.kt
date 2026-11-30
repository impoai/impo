package ai.impo.data

import com.clerk.api.Clerk
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.signin.SignIn

/**
 * Debug test aid, the Android side of iOS `--sign-in-ticket`: a Clerk sign-in token that the backend minted
 * (`POST /sign_in_tokens`) signs one account in without UI. No first-party screen calls it. The token is a
 * credential: it is never logged, saved or shown.
 */
internal interface TicketSignInService {
    suspend fun start(ticket: String): SignIn
    suspend fun activate(sessionId: String)
}

internal class ClerkTicketSignInService(private val prepare: suspend () -> Unit) : TicketSignInService {
    override suspend fun start(ticket: String): SignIn {
        prepare()
        return when (val result = Clerk.auth.signInWithTicket(ticket)) {
            is ClerkResult.Success -> result.value
            is ClerkResult.Failure -> throw IllegalStateException(result.errorMessage)
        }
    }
    override suspend fun activate(sessionId: String) {
        val session = when (val result = Clerk.auth.setActive(sessionId)) {
            is ClerkResult.Success -> result.value
            is ClerkResult.Failure -> throw IllegalStateException(result.errorMessage)
        }
        check(session.id == sessionId && Clerk.session?.id == sessionId && Clerk.user?.id == session.user?.id) { "Your session changed. Please sign in again." }
    }
}

/** Activates only the session this token created; the account flow that follows any sign-in stays authoritative. */
internal suspend fun completeTicketSignIn(ticket: String, service: TicketSignInService) {
    val token = ticket.trim()
    require(token.isNotEmpty()) { "The sign-in token is empty." }
    val attempt = service.start(token)
    check(attempt.status == SignIn.Status.COMPLETE) { "This sign-in token needs another verification step." }
    service.activate(attempt.createdSessionId ?: error("Sign-in did not create a session. Please try again."))
}
