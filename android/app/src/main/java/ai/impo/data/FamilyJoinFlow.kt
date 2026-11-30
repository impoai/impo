package ai.impo.data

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
class FamilyJoinFlow internal constructor(private val vm: AppViewModel, code: String? = null) {
    sealed interface Step {
        data object Code : Step
        data object Found : Step
        data class AlreadyInFamily(val reason: String) : Step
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
        val allowAI: Boolean = false,
    ) {
        val canCheck: Boolean get() = FamilyEverydayRules.normalizedCode(codeText) != null && !checking
    }

    private val scope = MainScope()
    private val mutable = MutableStateFlow(State(codeText = code?.let(FamilyEverydayRules::codeLetters).orEmpty()))
    val state: StateFlow<State> = mutable.asStateFlow()
    private var code: String? = null

    /** The code's letters only (see [FamilyEverydayRules.codeEdit]); the field draws the dash. */
    fun setCode(letters: String) = mutable.update { it.copy(codeText = FamilyEverydayRules.codeLetters(letters), codeError = null) }
    fun setAllowAI(value: Boolean) = mutable.update { it.copy(allowAI = value) }

    fun paste(text: String) {
        val found = FamilyEverydayRules.inviteIn(text) ?: FamilyEverydayRules.codeIn(text) ?: FamilyEverydayRules.normalizedCode(text)
        if (found == null) { mutable.update { it.copy(codeError = "What you copied isn't an invite code. Copy the code from your invite, then tap Paste.") }; return }
        mutable.update { it.copy(codeText = FamilyEverydayRules.codeLetters(found)) }
        check()
    }

    fun check() {
        val normalized = FamilyEverydayRules.normalizedCode(state.value.codeText)
        if (normalized == null) { mutable.update { it.copy(codeError = "An invite code has 8 letters and numbers, like ABCD-EF23.") }; return }
        if (state.value.checking) return
        mutable.update { it.copy(checking = true, codeError = null) }
        scope.launch {
            try {
                val found = checkInviteCode(vm.codeCheckBaseUrl, normalized)
                code = normalized
                mutable.update { it.copy(invite = found, joinError = null, step = Step.Found) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: ApiException) { mutable.update { it.copy(codeError = FamilyEverydayRules.message(error, vm.state.value.personalSetUp)) } }
            catch (error: Exception) { mutable.update { it.copy(codeError = "Couldn't check the code. Check your connection and try again.") } }
            finally { mutable.update { it.copy(checking = false) } }
        }
    }

    fun backToCode() = mutable.update { it.copy(step = Step.Code, joinError = null) }

    /** The person signs in on the app's own sign-in screen; the code stays with the app until they are signed in. */
    fun signInFirst() = mutable.update { it.copy(waitingForSignIn = true) }
    fun resumeAfterSignIn() = mutable.update { it.copy(waitingForSignIn = false, step = Step.Found) }

    /**
     * Signed in: record the AI choice when it was asked here, then redeem the code; the app reads the profile and
     * the Family and opens it. A retry after a lost answer returns the same Family.
     */
    fun join() {
        val code = code ?: return
        if (state.value.joining) return
        if (!vm.joinSignedIn) { signInFirst(); return }
        mutable.update { it.copy(joining = true, joinError = null) }
        scope.launch {
            try {
                vm.redeemFamilyCode(code, state.value.allowAI)
                mutable.update { it.copy(step = Step.Joined) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: ApiException) {
                if (error.code == "already_in_family" || error.code == "already_in_this_family") mutable.update { it.copy(step = Step.AlreadyInFamily(error.code)) }
                else mutable.update { it.copy(joinError = FamilyEverydayRules.message(error, vm.state.value.personalSetUp)) }
            } catch (error: Exception) { mutable.update { it.copy(joinError = error.message ?: "Couldn't join. Check your connection and try again.") } }
            finally { mutable.update { it.copy(joining = false) } }
        }
    }

    fun close() { scope.cancel() }
}
