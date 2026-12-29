package ai.impo.data

import ai.impo.userText
import ai.impo.familyCodeError
import ai.impo.text
import ai.impo.appString
import ai.impo.R
import ai.impo.AppLocale
import ai.impo.client.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Joining a Family with an invite code (contracts/family-everyday.md, Invite codes): the same steps as iOS
 * FamilyJoinFlow. The code is only an invitation: it shows who invited the person and to which Family. The person
 * then signs in the way the app always signs people in (phone, Google or email; any of them), and whoever is signed
 * in joins.
 */
class FamilyJoinFlow internal constructor(private val vm: AppViewModel, code: String? = null, checkedInvite: CodeInvite? = null) {
    sealed interface Step {
        data object Code : Step
        data object Found : Step
        data object Name : Step
        data object AlreadyInFamily : Step
        data object Joined : Step
    }
    data class State(
        val step: Step = Step.Code,
        val codeText: String = "",
        val checking: Boolean = false,
        val codeError: String? = null,
        val invite: CodeInvite? = null,
        val joining: Boolean = false,
        val joinError: String? = null,
        /** The person went to sign in; the code waits until they are signed in, then this screen comes back. */
        val waitingForSignIn: Boolean = false,
        val nameFor: String? = null,
    ) {
        val canCheck: Boolean get() = FamilyEverydayRules.normalizedCode(codeText) != null && !checking
    }

    private val scope = MainScope()
    private val mutable = MutableStateFlow(State(
        step = if (checkedInvite == null) Step.Code else Step.Found,
        codeText = code?.let(FamilyEverydayRules::codeLetters).orEmpty(),
        invite = checkedInvite,
    ))
    val state: StateFlow<State> = mutable.asStateFlow()
    private var code: String? = code.takeIf { checkedInvite != null }

    /** The code's letters only (see [FamilyEverydayRules.codeEdit]); the field draws the dash. */
    fun setCode(letters: String) = mutable.update { it.copy(codeText = FamilyEverydayRules.codeLetters(letters), codeError = null) }

    fun paste(text: String) {
        val found = FamilyEverydayRules.inviteIn(text) ?: FamilyEverydayRules.codeIn(text) ?: FamilyEverydayRules.normalizedCode(text)
        if (found == null) { mutable.update { it.copy(codeError = appString(R.string.family_join_flow_what_you_copied_isnt_an)) }; return }
        mutable.update { it.copy(codeText = FamilyEverydayRules.codeLetters(found)) }
        check()
    }

    fun check() {
        val normalized = FamilyEverydayRules.normalizedCode(state.value.codeText)
        if (normalized == null) { mutable.update { it.copy(codeError = appString(R.string.family_join_flow_an_invite_code_has_8)) }; return }
        if (state.value.checking) return
        mutable.update { it.copy(checking = true, codeError = null) }
        scope.launch {
            try {
                val found = checkInviteCode(vm.codeCheckBaseUrl, normalized, language = AppLocale.language())
                code = normalized
                mutable.update { it.copy(invite = found, joinError = null, step = Step.Found) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: ApiException) { mutable.update { it.copy(codeError = familyCodeError(error, vm.state.value.personalSetUp)) } }
            catch (error: Exception) { mutable.update { it.copy(codeError = appString(R.string.family_join_flow_couldnt_check_the_code_check)) } }
            finally { mutable.update { it.copy(checking = false) } }
        }
    }

    fun backToCode() = mutable.update { it.copy(step = Step.Code, joinError = null) }

    /** The person signs in on the app's own sign-in screen; the code stays with the app until they are signed in. */
    fun signInFirst() = mutable.update { it.copy(waitingForSignIn = true) }
    fun resumeAfterSignIn() = mutable.update { it.copy(waitingForSignIn = false, step = Step.Found) }

    fun continueAfterName() {
        if (state.value.nameFor != vm.state.value.account?.requestScope) return
        join(allowAI = false)
    }

    fun join(allowAI: Boolean) {
        val code = code ?: return
        val account = vm.state.value.account ?: return
        if (state.value.joining || !vm.joinSignedIn) return
        mutable.update { it.copy(joining = true, joinError = null) }
        scope.launch {
            try {
                if (vm.prepareFamilyJoin(allowAI)) {
                    mutable.update { it.copy(step = Step.Name, nameFor = account.requestScope) }
                    return@launch
                }
                vm.redeemFamilyCode(code)
                mutable.update { it.copy(step = Step.Joined) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: ApiException) {
                if (error.code == "already_in_this_family") mutable.update { it.copy(step = Step.AlreadyInFamily) }
                else mutable.update { it.copy(step = Step.Found, joinError = familyCodeError(error, vm.state.value.personalSetUp, it.invite)) }
            } catch (error: Exception) {
                mutable.update { it.copy(step = Step.Found, joinError = error.userText(appString(R.string.family_join_flow_couldnt_join_check_your_connection))) }
            } finally { mutable.update { it.copy(joining = false) } }
        }
    }

    fun close() { scope.cancel() }
}
