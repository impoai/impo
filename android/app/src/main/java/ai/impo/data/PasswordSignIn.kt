package ai.impo.data

import ai.impo.userText
import ai.impo.appString
import ai.impo.R
import com.clerk.api.Clerk
import com.clerk.api.auth.types.MfaType
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.signin.*
import com.clerk.api.signup.SignUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal interface PasswordSignInService {
    suspend fun start(email: String, password: String?): SignIn
    suspend fun sendCode(attempt: SignIn, factor: Factor, secondFactor: Boolean): SignIn
    suspend fun verify(attempt: SignIn, code: String, factor: Factor, secondFactor: Boolean): SignIn
    suspend fun resetPassword(attempt: SignIn, password: String): SignIn
    suspend fun activate(sessionId: String)
}

internal class ClerkPasswordSignInService(private val prepare: suspend () -> Unit) : PasswordSignInService {
    override suspend fun start(email: String, password: String?): SignIn {
        prepare()
        return if (password == null) Clerk.auth.signIn { this.email = email }.let {
            if (it is ClerkResult.Failure && it.error?.errors?.firstOrNull()?.code == "form_identifier_not_found") throw EmailNotRegistered()
            it.valueOrThrow()
        }
        else Clerk.auth.signInWithPassword { identifier = email; this.password = password }.valueOrThrow()
    }
    override suspend fun sendCode(attempt: SignIn, factor: Factor, secondFactor: Boolean): SignIn = when (factor.strategy) {
        "reset_password_email_code" -> attempt.prepareFirstFactor(SignIn.PrepareFirstFactorParams.ResetPasswordEmailCode(emailAddressId = factor.emailAddressId.orEmpty())).valueOrThrow()
        "email_code" -> if (secondFactor) attempt.sendMfaEmailCode(factor.emailAddressId).valueOrThrow() else attempt.sendEmailCode(factor.emailAddressId).valueOrThrow()
        "phone_code" -> if (secondFactor) attempt.sendMfaPhoneCode(factor.phoneNumberId).valueOrThrow() else attempt.sendPhoneCode(factor.phoneNumberId).valueOrThrow()
        "totp", "backup_code" -> attempt
        else -> error(appString(R.string.password_sign_in_use_apple_or_google_to))
    }
    override suspend fun verify(attempt: SignIn, code: String, factor: Factor, secondFactor: Boolean): SignIn {
        if (!secondFactor) return attempt.verifyCode(code).valueOrThrow()
        val type = when (factor.strategy) {
            "email_code" -> MfaType.EMAIL_CODE
            "phone_code" -> MfaType.PHONE_CODE
            "totp" -> MfaType.TOTP
            "backup_code" -> MfaType.BACKUP_CODE
            else -> error(appString(R.string.password_sign_in_choose_another_verification_method))
        }
        return attempt.verifyMfaCode(code, type).valueOrThrow()
    }
    override suspend fun resetPassword(attempt: SignIn, password: String): SignIn =
        attempt.resetPassword(password, signOutOfOtherSessions = true).valueOrThrow()
    override suspend fun activate(sessionId: String) {
        val session = Clerk.auth.setActive(sessionId).valueOrThrow()
        check(session.id == sessionId && Clerk.session?.id == sessionId && Clerk.user?.id == session.user?.id) { appString(R.string.password_sign_in_your_session_changed_please_sign) }
    }
}

/** No Clerk account uses this email; an invited person signs up instead. */
internal class EmailNotRegistered : Exception()

private fun <T : Any> ClerkResult<T, ClerkErrorResponse>.valueOrThrow(): T = when (this) {
    is ClerkResult.Success -> value
    is ClerkResult.Failure -> throw IllegalStateException(signInFailure(error))
}

internal enum class PasswordStep { Credentials, ResetEmail, Code, NewPassword, Complete }
internal data class PasswordSignInState(
    val step: PasswordStep = PasswordStep.Credentials,
    val busy: Boolean = false,
    val error: String? = null,
    val factor: Factor? = null,
    val factors: List<Factor> = emptyList(),
    val codeSent: Boolean = false,
) {
    val codeHelp: String get() = when (factor?.strategy) {
        "totp" -> appString(R.string.password_sign_in_enter_the_code_from_your)
        "backup_code" -> appString(R.string.password_sign_in_enter_one_of_your_unused)
        "phone_code" -> appString(R.string.password_sign_in_enter_the_code_sent_to, factor.safeIdentifier ?: appString(R.string.password_sign_in_your_phone))
        else -> appString(R.string.password_sign_in_enter_code_sent_to_email, factor?.safeIdentifier ?: appString(R.string.password_sign_in_your_email))
    }
    val canResend: Boolean get() = factor?.strategy !in setOf("totp", "backup_code")
}

private val secondFactorStrategies = listOf("totp", "email_code", "phone_code", "backup_code")

internal sealed interface OAuthStep {
    data object SignedIn : OAuthStep
    data class Verify(val signIn: SignIn) : OAuthStep
    data class Stopped(val message: String) : OAuthStep
}

internal fun oauthStep(signIn: SignIn?, signUp: SignUp?): OAuthStep = when {
    signIn?.status == SignIn.Status.COMPLETE ->
        if (signIn.createdSessionId != null) OAuthStep.SignedIn else OAuthStep.Stopped(appString(R.string.password_sign_in_sign_in_did_not_create))
    signIn != null ->
        if (signIn.status in setOf(SignIn.Status.NEEDS_SECOND_FACTOR, SignIn.Status.NEEDS_CLIENT_TRUST) &&
            signIn.supportedSecondFactors.orEmpty().any { it.strategy in secondFactorStrategies }) OAuthStep.Verify(signIn)
        else OAuthStep.Stopped(appString(R.string.phone_sign_in_this_account_needs_another_verification))
    signUp?.status == SignUp.Status.COMPLETE ->
        if (signUp.createdSessionId != null) OAuthStep.SignedIn else OAuthStep.Stopped(appString(R.string.phone_sign_in_sign_up_did_not_create))
    signUp != null -> OAuthStep.Stopped(appString(R.string.oauth_sign_up_needs_more_details))
    else -> OAuthStep.Stopped(appString(R.string.password_sign_in_sign_in_did_not_create))
}

/** Incomplete verification never activates a session or bypasses account restoration. */
internal class PasswordSignInFlow(private val service: PasswordSignInService) {
    private val mutable = MutableStateFlow(PasswordSignInState())
    val state = mutable.asStateFlow()
    private var signIn: SignIn? = null
    private var secondFactor = false
    var fromOAuth = false
        private set

    fun startOver(reset: Boolean = false) {
        if (state.value.busy) return
        signIn = null
        mutable.value = PasswordSignInState(step = if (reset) PasswordStep.ResetEmail else PasswordStep.Credentials)
    }
    suspend fun signIn(email: String, password: String) = perform {
        require(email.trim().isNotEmpty() && password.isNotEmpty()) { appString(R.string.password_sign_in_enter_your_email_and_password) }
        advance(service.start(email.trim(), password))
    }
    suspend fun sendReset(email: String) = perform {
        require(email.trim().isNotEmpty()) { appString(R.string.password_sign_in_enter_your_account_email) }
        val attempt = service.start(email.trim(), null)
        signIn = attempt
        val factor = attempt.supportedFirstFactors?.firstOrNull { it.strategy == "reset_password_email_code" }
            ?: error(appString(R.string.password_sign_in_this_account_has_no_password))
        secondFactor = false
        mutable.update { it.copy(factors = listOf(factor)) }
        prepare(factor)
    }
    /** Sends an email code to the account that uses [email]; false when no account does (sign up instead). */
    suspend fun startEmailCode(email: String): Boolean {
        if (state.value.busy) return true
        signIn = null
        mutable.value = PasswordSignInState(step = PasswordStep.Code, busy = true)
        return try { advance(service.start(email.trim(), null)); true }
        catch (missing: EmailNotRegistered) { false }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { mutable.update { it.copy(error = failure.userText(appString(R.string.password_sign_in_couldnt_send_the_code_please))) }; true }
        finally { mutable.update { it.copy(busy = false) } }
    }
    suspend fun continueOAuth(attempt: SignIn) {
        if (state.value.busy) return
        fromOAuth = true
        mutable.value = PasswordSignInState(step = PasswordStep.Code)
        perform { advance(attempt) }
    }
    suspend fun selectFactor(factor: Factor) = perform { prepare(factor) }
    suspend fun resend() = perform {
        state.value.factor?.takeIf { state.value.canResend }?.let { prepare(it) }
    }
    suspend fun verify(code: String) = perform {
        val attempt = signIn ?: error(appString(R.string.password_sign_in_start_signing_in_again))
        val factor = state.value.factor ?: error(appString(R.string.password_sign_in_choose_a_verification_method))
        check(state.value.codeSent) { appString(R.string.password_sign_in_send_a_verification_code_first) }
        require(code.trim().isNotEmpty()) { appString(R.string.password_sign_in_enter_your_verification_code) }
        advance(service.verify(attempt, code.trim(), factor, secondFactor))
    }
    suspend fun reset(password: String) = perform {
        check(state.value.step == PasswordStep.NewPassword) { appString(R.string.password_sign_in_verify_your_account_first) }
        require(password.isNotEmpty()) { appString(R.string.password_sign_in_enter_a_new_password) }
        advance(service.resetPassword(checkNotNull(signIn), password))
    }
    private suspend fun perform(operation: suspend () -> Unit) {
        if (state.value.busy) return
        mutable.update { it.copy(busy = true, error = null) }
        try { operation() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { mutable.update { it.copy(error = failure.userText(appString(R.string.password_sign_in_couldnt_sign_in_please_try))) } }
        finally { mutable.update { it.copy(busy = false) } }
    }
    private suspend fun prepare(factor: Factor) {
        val attempt = signIn ?: return
        mutable.update { it.copy(step = PasswordStep.Code, factor = factor, codeSent = false) }
        signIn = service.sendCode(attempt, factor, secondFactor)
        mutable.update { it.copy(codeSent = true) }
    }
    private suspend fun advance(attempt: SignIn) {
        currentCoroutineContext().ensureActive()
        signIn = attempt
        when (attempt.status) {
            SignIn.Status.COMPLETE -> {
                val sessionId = attempt.createdSessionId ?: error(appString(R.string.password_sign_in_sign_in_did_not_create))
                service.activate(sessionId)
                mutable.update { it.copy(step = PasswordStep.Complete) }
            }
            SignIn.Status.NEEDS_NEW_PASSWORD -> mutable.update { it.copy(step = PasswordStep.NewPassword) }
            SignIn.Status.NEEDS_FIRST_FACTOR, SignIn.Status.NEEDS_SECOND_FACTOR, SignIn.Status.NEEDS_CLIENT_TRUST -> {
                secondFactor = attempt.status != SignIn.Status.NEEDS_FIRST_FACTOR
                val available = (if (secondFactor) attempt.supportedSecondFactors else attempt.supportedFirstFactors).orEmpty()
                val strategies = if (secondFactor) secondFactorStrategies else listOf("email_code", "phone_code")
                val factors = strategies.flatMap { strategy -> available.filter { it.strategy == strategy } }
                mutable.update { it.copy(factors = factors) }
                prepare(factors.firstOrNull() ?: error(appString(R.string.password_sign_in_use_apple_or_google_to)))
            }
            else -> error(appString(R.string.password_sign_in_sign_in_could_not_finish))
        }
    }
}

internal val Factor.passwordFlowLabel: String get() = when (strategy) {
    "totp" -> appString(R.string.password_sign_in_authenticator_app)
    "backup_code" -> appString(R.string.password_sign_in_backup_code)
    "phone_code" -> appString(R.string.password_sign_in_text_message)
    else -> appString(R.string.password_sign_in_email_code)
}
