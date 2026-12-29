package ai.impo.data

import ai.impo.appString
import ai.impo.R
import com.clerk.api.Clerk
import com.clerk.api.network.serialization.ClerkResult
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
            is ClerkResult.Failure -> throw IllegalStateException(signInFailure(result.error))
        }
    }
    override suspend fun activate(sessionId: String) {
        val session = when (val result = Clerk.auth.setActive(sessionId)) {
            is ClerkResult.Success -> result.value
            is ClerkResult.Failure -> throw IllegalStateException(signInFailure(result.error))
        }
        check(session.id == sessionId && Clerk.session?.id == sessionId && Clerk.user?.id == session.user?.id) { appString(R.string.ticket_sign_in_your_session_changed_please_sign) }
    }
}

/** Activates only the session this token created; the account flow that follows any sign-in stays authoritative. */
internal suspend fun completeTicketSignIn(ticket: String, service: TicketSignInService) {
    val token = ticket.trim()
    require(token.isNotEmpty()) { appString(R.string.ticket_sign_in_the_sign_in_token_is) }
    val attempt = service.start(token)
    check(attempt.status == SignIn.Status.COMPLETE) { appString(R.string.ticket_sign_in_this_sign_in_token_needs) }
    service.activate(attempt.createdSessionId ?: error(appString(R.string.ticket_sign_in_sign_in_did_not_create)))
}
