package ai.impo.data

import ai.impo.R
import ai.impo.appString
import com.clerk.api.network.model.error.ClerkErrorResponse

internal fun signInFailure(response: ClerkErrorResponse?): String = appString(when (response?.errors?.firstOrNull()?.code) {
    "form_password_incorrect" -> R.string.sign_in_wrong_password
    "form_code_incorrect", "verification_failed" -> R.string.sign_in_wrong_code
    "verification_expired", "form_code_expired" -> R.string.sign_in_expired_code
    "too_many_requests", "form_code_attempts_exceeded" -> R.string.sign_in_try_later
    "form_identifier_not_found" -> R.string.sign_in_account_not_found
    "form_password_pwned", "form_password_length_too_short" -> R.string.sign_in_weak_password
    "sign_up_restricted_waitlist" -> R.string.phone_sign_in_impo_is_in_private_beta
    "session_exists" -> R.string.auth_controller_an_account_is_already_signed
    "unsupported_country_code" -> R.string.sign_in_no_text_codes
    null -> R.string.sign_in_check_connection
    else -> R.string.phone_sign_in_couldnt_sign_in_please_try
})
