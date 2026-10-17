package ai.impo.data

import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.serialization.ClerkResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaitlistTest {
    private fun failure(code: String) = ClerkResult.Failure<ClerkErrorResponse>(
        ClerkErrorResponse(listOf(Error(message = "refused", longMessage = "refused", code = code))),
        null, 422, ClerkResult.Failure.ErrorType.API, emptyMap(),
    )

    @Test fun recognizesClerkWaitlistRefusal() = assertTrue(isWaitlisted(failure("sign_up_restricted_waitlist")))

    @Test fun otherClerkErrorsAreNotWaitlist() = assertFalse(isWaitlisted(failure("form_identifier_not_found")))
}
