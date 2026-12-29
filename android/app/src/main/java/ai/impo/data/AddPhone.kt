package ai.impo.data

import ai.impo.userText
import ai.impo.appString
import ai.impo.R
import ai.impo.AppLocale
import ai.impo.BuildConfig
import ai.impo.client.ChinaSms
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.session.GetTokenOptions
import com.clerk.api.Clerk
import com.clerk.api.network.model.verification.Verification
import com.clerk.api.phonenumber.PhoneNumber
import com.clerk.api.phonenumber.attemptVerification
import com.clerk.api.phonenumber.prepareVerification
import com.clerk.api.user.User
import com.clerk.api.user.createPhoneNumber
import com.clerk.api.user.reload
import com.clerk.api.user.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** iOS, Web and Android read the same key, so a skip on one device counts on all of them. */
internal const val PHONE_PROMPT_SKIPPED = "phonePromptSkipped"

/** The signed-in user's verified phone number, and whether they declined to add one. */
data class AccountPhone(val number: String?, val promptSkipped: Boolean) {
    val shouldPrompt: Boolean get() = number == null && !promptSkipped
}

internal fun accountPhone(user: User): AccountPhone = AccountPhone(
    (user.primaryPhoneNumber?.takeIf { it.verified } ?: user.phoneNumbers.firstOrNull { it.verified })?.phoneNumber,
    (user.unsafeMetadata?.get(PHONE_PROMPT_SKIPPED) as? JsonPrimitive)?.content == "true",
)

private val PhoneNumber.verified: Boolean get() = verification?.status == Verification.Status.VERIFIED

/** unsafe_metadata is replaced whole on update, so the skip keeps every other key. */
internal fun skippedMetadata(current: JsonObject?): JsonObject =
    JsonObject((current ?: JsonObject(emptyMap())) + (PHONE_PROMPT_SKIPPED to JsonPrimitive(true)))

internal interface AddPhoneService {
    suspend fun sendCode(phone: String)
    suspend fun resend()
    suspend fun verify(code: String)
    suspend fun skip()
}

internal class ClerkAddPhoneService(private val apiBaseUrl: String = BuildConfig.API_BASE_URL) : AddPhoneService {
    private var pending: PhoneNumber? = null
    private var china: String? = null
    private fun user(): User = Clerk.user ?: error(appString(R.string.add_phone_sign_in_again_to_add))
    private suspend fun token(): String = when (val result = Clerk.auth.getToken(GetTokenOptions())) {
        is ClerkResult.Success -> result.value
        is ClerkResult.Failure -> error(appString(R.string.add_phone_sign_in_again_to_add))
    }

    override suspend fun sendCode(phone: String) {
        val user = user()
        china = null; pending = null
        if (ChinaSms.isChinaMobile(phone)) {
            try { ChinaSms.sendAddPhoneCode(apiBaseUrl, phone, token(), language = AppLocale.language()); china = phone; return }
            catch (unavailable: ChinaSms.Unavailable) { }
        }
        // A number left unverified by an earlier attempt is retried, not created twice.
        val number = user.phoneNumbers.firstOrNull { it.phoneNumber == phone }
            ?: user.createPhoneNumber(phone).phoneValueOrThrow()
        pending = number.prepareVerification().phoneValueOrThrow()
    }
    override suspend fun resend() {
        china?.let { ChinaSms.sendAddPhoneCode(apiBaseUrl, it, token(), language = AppLocale.language()); return }
        pending = (pending ?: error(appString(R.string.add_phone_enter_your_phone_number_first))).prepareVerification().phoneValueOrThrow()
    }
    override suspend fun verify(code: String) {
        china?.let { ChinaSms.addPhone(apiBaseUrl, it, code, token(), language = AppLocale.language()); refreshUserFlow(); return }
        val verified = (pending ?: error(appString(R.string.add_phone_enter_your_phone_number_first))).attemptVerification(code).phoneValueOrThrow()
        check(verified.verified) { appString(R.string.add_phone_that_code_didnt_work_check) }
        Clerk.user?.reload()
    }
    private suspend fun refreshUserFlow() { Clerk.session?.let { Clerk.auth.setActive(it.id, it.lastActiveOrganizationId) } }
    override suspend fun skip() {
        val user = user()
        user.update(User.UpdateParams(unsafeMetadata = skippedMetadata(user.unsafeMetadata).toString())).phoneValueOrThrow()
        Clerk.user?.reload()
    }
}

/** Adding a number to an account that's already signed in; it never changes the session. */
internal class AddPhoneFlow(private val service: AddPhoneService) : PhoneCodeFlow {
    private val mutable = MutableStateFlow(PhoneSignInState())
    override val state = mutable.asStateFlow()

    override fun startOver() {
        if (state.value.busy) return
        mutable.value = PhoneSignInState()
    }
    override suspend fun sendCode(input: String) = perform {
        val phone = normalizedPhoneOrThrow(input)
        service.sendCode(phone)
        mutable.update { it.copy(step = PhoneStep.Code, phone = phone, codeSent = true) }
    }
    override suspend fun resend() = perform {
        check(state.value.step == PhoneStep.Code) { appString(R.string.add_phone_enter_your_phone_number_first) }
        service.resend()
    }
    override suspend fun verify(code: String) = perform {
        check(state.value.codeSent) { appString(R.string.add_phone_send_a_verification_code_first) }
        require(code.trim().isNotEmpty()) { appString(R.string.add_phone_enter_your_verification_code) }
        service.verify(code.trim())
        mutable.update { it.copy(step = PhoneStep.Complete) }
    }
    /** Saves "Not now" on the Clerk user, so the prompt stays closed on every device. */
    suspend fun skip() = perform { service.skip() }
    private suspend fun perform(operation: suspend () -> Unit) {
        if (state.value.busy) return
        mutable.update { it.copy(busy = true, error = null) }
        try { operation() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { mutable.update { it.copy(error = failure.userText(appString(R.string.add_phone_couldnt_add_your_phone_number))) } }
        finally { mutable.update { it.copy(busy = false) } }
    }
}
