package ai.impo.data

import ai.impo.userText
import ai.impo.text
import ai.impo.appString
import ai.impo.R
import ai.impo.AppLocale
import ai.impo.BuildConfig
import ai.impo.client.ChinaSms
import com.clerk.api.Clerk
import com.clerk.api.auth.types.VerificationType
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.signin.SignIn
import com.clerk.api.signin.sendCode
import com.clerk.api.signin.verifyCode
import com.clerk.api.signup.SignUp
import com.clerk.api.signup.sendCode
import com.clerk.api.signup.verifyCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Clerk has no account for this phone number; the flow signs it up instead. */
internal class PhoneNotRegistered : Exception()

/** One SMS attempt at a time: sign-in for a known number, sign-up for a new one. */
internal interface PhoneSignInService {
    suspend fun sendSignInCode(phone: String)
    suspend fun sendSignUpCode(phone: String)
    suspend fun resend()
    /** The created session, once Clerk accepts the code. */
    suspend fun verify(code: String): String
    suspend fun activate(sessionId: String)
}

internal class ClerkPhoneSignInService(private val apiBaseUrl: String = BuildConfig.API_BASE_URL, private val prepare: suspend () -> Unit) : PhoneSignInService {
    private var signIn: SignIn? = null
    private var signUp: SignUp? = null
    private var phone = ""
    private var china = false

    override suspend fun sendSignInCode(phone: String) {
        prepare()
        signIn = null; signUp = null; china = false; this.phone = phone
        if (ChinaSms.isChinaMobile(phone)) {
            try { ChinaSms.sendSignInCode(apiBaseUrl, phone, language = AppLocale.language()); china = true; return }
            catch (unavailable: ChinaSms.Unavailable) { }
        }
        signIn = Clerk.auth.signInWithOtp { this.phone = phone }.phoneValueOrThrow()
    }
    override suspend fun sendSignUpCode(phone: String) {
        signIn = null; signUp = null; this.phone = phone
        val created = Clerk.auth.signUp { this.phone = phone }.phoneValueOrThrow()
        signUp = created.sendCode { this.phone = phone }.phoneValueOrThrow()
    }
    override suspend fun resend() {
        if (china) { ChinaSms.sendSignInCode(apiBaseUrl, phone, language = AppLocale.language()); return }
        signIn?.let { signIn = it.sendCode { phone = this@ClerkPhoneSignInService.phone }.phoneValueOrThrow(); return }
        signUp?.let { signUp = it.sendCode { phone = this@ClerkPhoneSignInService.phone }.phoneValueOrThrow(); return }
        error(appString(R.string.phone_sign_in_start_signing_in_again))
    }
    override suspend fun verify(code: String): String {
        if (china) {
            val signedIn = Clerk.auth.signInWithTicket(ChinaSms.signInTicket(apiBaseUrl, phone, code, language = AppLocale.language())).phoneValueOrThrow()
            if (signedIn.status != SignIn.Status.COMPLETE) error(appString(R.string.phone_sign_in_this_account_needs_another_verification))
            return signedIn.createdSessionId ?: error(appString(R.string.phone_sign_in_sign_in_did_not_create))
        }
        signIn?.let { attempt ->
            val verified = attempt.verifyCode(code).phoneValueOrThrow()
            signIn = verified
            if (verified.status != SignIn.Status.COMPLETE) error(appString(R.string.phone_sign_in_this_account_needs_another_verification))
            return verified.createdSessionId ?: error(appString(R.string.phone_sign_in_sign_in_did_not_create))
        }
        signUp?.let { attempt ->
            val verified = attempt.verifyCode(code, VerificationType.PHONE).phoneValueOrThrow()
            signUp = verified
            if (verified.status != SignUp.Status.COMPLETE) error(appString(R.string.phone_sign_in_sign_up_needs_more_details))
            return verified.createdSessionId ?: error(appString(R.string.phone_sign_in_sign_up_did_not_create))
        }
        error(appString(R.string.phone_sign_in_start_signing_in_again))
    }
    override suspend fun activate(sessionId: String) {
        val session = Clerk.auth.setActive(sessionId).phoneValueOrThrow()
        check(session.id == sessionId && Clerk.session?.id == sessionId && Clerk.user?.id == session.user?.id) { appString(R.string.phone_sign_in_your_session_changed_please_sign) }
    }
}

internal fun <T : Any> ClerkResult<T, ClerkErrorResponse>.phoneValueOrThrow(): T = when (this) {
    is ClerkResult.Success -> value
    is ClerkResult.Failure -> when (error?.errors?.firstOrNull()?.code) {
        "form_identifier_not_found" -> throw PhoneNotRegistered()
        "form_identifier_exists" -> throw IllegalStateException(appString(R.string.phone_sign_in_this_number_already_belongs_to))
        "sign_up_restricted_waitlist" -> throw IllegalStateException(appString(R.string.phone_sign_in_impo_is_in_private_beta))
        else -> throw IllegalStateException(signInFailure(error))
    }
}

/** E.164 from what people type: spaces and punctuation drop, ten digits without a country code are +1. */
internal fun normalizedPhone(input: String): String? {
    val trimmed = input.trim()
    val digits = trimmed.filter { it.isDigit() }
    val e164 = when {
        trimmed.startsWith("+") -> "+$digits"
        digits.length == 10 -> "+1$digits"
        else -> "+$digits"
    }
    return e164.takeIf { trimmed.all { it.isDigit() || it in "+-() ." } && e164.length - 1 in 8..15 }
}

internal fun normalizedPhoneOrThrow(input: String): String =
    normalizedPhone(input) ?: error(appString(R.string.phone_sign_in_enter_your_phone_number_with))

internal enum class PhoneStep { Number, Code, Complete }
internal data class PhoneSignInState(
    val step: PhoneStep = PhoneStep.Number,
    val busy: Boolean = false,
    val error: String? = null,
    val phone: String = "",
    val codeSent: Boolean = false,
)

/** The number → SMS code screen both phone flows share. */
internal interface PhoneCodeFlow {
    val state: StateFlow<PhoneSignInState>
    fun startOver()
    suspend fun sendCode(input: String)
    suspend fun resend()
    suspend fun verify(code: String)
}

/** A code is sent before it can be verified, and only an accepted code activates a session. */
internal class PhoneSignInFlow(private val service: PhoneSignInService) : PhoneCodeFlow {
    private val mutable = MutableStateFlow(PhoneSignInState())
    override val state = mutable.asStateFlow()

    override fun startOver() {
        if (state.value.busy) return
        mutable.value = PhoneSignInState()
    }
    override suspend fun sendCode(input: String) = perform {
        val phone = normalizedPhoneOrThrow(input)
        try { service.sendSignInCode(phone) }
        catch (new: PhoneNotRegistered) { service.sendSignUpCode(phone) }
        mutable.update { it.copy(step = PhoneStep.Code, phone = phone, codeSent = true) }
    }
    override suspend fun resend() = perform {
        check(state.value.step == PhoneStep.Code) { appString(R.string.phone_sign_in_enter_your_phone_number_first) }
        service.resend()
        mutable.update { it.copy(codeSent = true) }
    }
    override suspend fun verify(code: String) = perform {
        check(state.value.codeSent) { appString(R.string.phone_sign_in_send_a_verification_code_first) }
        require(code.trim().isNotEmpty()) { appString(R.string.phone_sign_in_enter_your_verification_code) }
        val sessionId = service.verify(code.trim())
        currentCoroutineContext().ensureActive()
        service.activate(sessionId)
        mutable.update { it.copy(step = PhoneStep.Complete) }
    }
    private suspend fun perform(operation: suspend () -> Unit) {
        if (state.value.busy) return
        mutable.update { it.copy(busy = true, error = null) }
        try { operation() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { mutable.update { it.copy(error = failure.userText(appString(R.string.phone_sign_in_couldnt_sign_in_please_try))) } }
        finally { mutable.update { it.copy(busy = false) } }
    }
}
