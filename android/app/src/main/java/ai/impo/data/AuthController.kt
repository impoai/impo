package ai.impo.data

import ai.impo.BuildConfig
import ai.impo.client.*
import com.clerk.api.Clerk
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.session.GetTokenOptions
import com.clerk.api.session.Session
import com.clerk.api.sso.OAuthProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.net.URI

data class Account(val id: String, val name: String, val email: String?, val baseUrl: String, val development: Boolean, val sessionId: String? = null,
    /** The active Family (contracts/family.md, Active context); null is the person's Personal context. */
    val context: ActiveContext? = null) {
    /** This particular login. Identity work (push, devices, deletion) belongs to it whatever the context. */
    val requestScope: String get() = "$baseUrl|$id|${sessionId ?: "development"}"
    /** This login in one context: owner data and in-flight owner work belong to it, so a switch resets them as a new login would. */
    val contextScope: String get() = "$requestScope|${context?.ownerId ?: "personal"}"
    /** The key of the active owner's local data: the account for Personal, the account and Family for a Family. */
    val dataKey: String get() = familyDataKey(id, context?.ownerId)
    internal fun requireCurrent(current: Account?, sdkUserId: String?, sdkSessionId: String?, followContext: Boolean = true) {
        val sameScope = if (followContext) current?.contextScope == contextScope else current?.requestScope == requestScope
        if (!sameScope || (!development && (sdkUserId != id || sdkSessionId != sessionId || sessionId == null)))
            throw AccountChangedException()
    }
}
/** The Family a login acts in; [name] is the one `GET /contexts` gave last, shown next to the account control. */
@kotlinx.serialization.Serializable data class ActiveContext(val ownerId: String, val name: String, val role: String? = null) {
    val isFamilyOwner: Boolean get() = role == "owner"
}
/**
 * The same login in the same context with newer details, such as the active Family's new name after a rename by
 * anyone: the screens take them over without starting the context again. Null when nothing changed, and for another
 * login or context, which starts everything again instead.
 */
internal fun sameContextUpdate(shown: Account?, next: Account?): Account? =
    next?.takeIf { shown != null && it.contextScope == shown.contextScope && it != shown }
/** Local data of a Family never shares a key with Personal data or another person's copy of the same Family. */
internal fun familyDataKey(accountId: String, ownerId: String?): String = if (ownerId == null) accountId else "$accountId|owner:$ownerId"
data class AuthState(val loading: Boolean = true, val account: Account? = null, val error: String? = null)
enum class SignInProvider { Google, Apple }
internal fun sessionTokenFailure(status: Session.SessionStatus): ApiException = when (status) {
    Session.SessionStatus.ABANDONED,
    Session.SessionStatus.ENDED,
    Session.SessionStatus.EXPIRED,
    Session.SessionStatus.REMOVED,
    Session.SessionStatus.REPLACED,
    Session.SessionStatus.REVOKED -> ApiException(401, "unauthorized", "Your session ended. Please sign in again.")
    Session.SessionStatus.PENDING -> ApiException(401, "unauthorized", "Complete sign-in to continue.")
    Session.SessionStatus.ACTIVE,
    Session.SessionStatus.UNKNOWN -> ApiException(503, "session_token_unavailable", "Couldn't connect to sign-in services. Check your connection and try again.", retryable = true)
}
class AuthController(private val store: SettingsStore, private val scope: CoroutineScope, val configured: Boolean) {
    private val mutable = MutableStateFlow(AuthState())
    val state = mutable.asStateFlow()
    /** The active context per account in this process; [switchContext] keeps it and the app persists it. */
    private val contexts = java.util.concurrent.ConcurrentHashMap<String, ActiveContext>()
    /** Null until Clerk has a user; development accounts never have one. */
    val phone: StateFlow<AccountPhone?> = if (configured) Clerk.userFlow.map { it?.let(::accountPhone) }.stateIn(scope, SharingStarted.Eagerly, null)
        else MutableStateFlow(null)
    private val developmentLock = kotlinx.coroutines.sync.Mutex()
    init {
        scope.launch {
            // A development identity named by the launch intent wins over the one saved on an earlier launch.
            val local = if (BuildConfig.DEBUG) developmentLock.withLock {
                store.developmentEndpoint()?.takeIf { mutable.value.account?.development != true }?.also { connectDevelopmentLocked(it, store.developmentUser() ?: "alice") }
            } else null
            if (local == null && mutable.value.account?.development != true && !configured) mutable.value = AuthState(loading = false)
            if (configured) combine(Clerk.isInitialized, Clerk.userFlow, Clerk.sessionFlow, store.deletedAccounts) { ready, user, session, deleted ->
                if (mutable.value.account?.development != true) {
                    // A URL this build refuses (ApiTransport) shows here, so no account reaches the code that builds clients.
                    val apiProblem = ApiTransport.problem(BuildConfig.API_BASE_URL)
                    val next = when {
                        !ready -> AuthState()
                        user == null || session == null -> AuthState(loading = false)
                        user.id in deleted -> AuthState(loading = false)
                        session.user?.id != user.id -> AuthState()
                        apiProblem != null -> AuthState(false, error = apiProblem)
                        else -> AuthState(false, Account(user.id, user.firstName.orEmpty(), user.emailAddresses?.firstOrNull()?.emailAddress ?: user.phoneNumbers.firstOrNull()?.phoneNumber, BuildConfig.API_BASE_URL, false, session.id,
                            context = contexts[user.id]))
                    }
                    // While Clerk refreshes the same user and session it can pass through "not ready" or a session
                    // whose user lags. That is not a sign-out: emitting it reset the whole account, onboarding included.
                    val current = mutable.value.account
                    if (!(next.loading && current != null && current.id == user?.id && current.sessionId == session?.id)) mutable.value = next
                }
            }.collect()
        }
    }
    /**
     * Makes [context] (null: Personal) the active owner of [account]'s login. Only an explicit choice, the fall
     * back on `owner_unavailable` and a notification tap call this. Returns false when the login changed.
     */
    fun switchContext(account: Account, context: ActiveContext?): Boolean {
        val current = mutable.value.account ?: return false
        if (current.requestScope != account.requestScope) return false
        if (context == null) contexts.remove(account.id) else contexts[account.id] = context
        if (current.context != context) mutable.value = mutable.value.copy(account = current.copy(context = context))
        return true
    }
    /** [user] is one of the server's fixed development identities (`instant-dev-alice`, `instant-dev-bob`). */
    suspend fun connectDevelopment(endpoint: String, user: String = "alice") = developmentLock.withLock { connectDevelopmentLocked(endpoint, user) }
    private suspend fun connectDevelopmentLocked(endpoint: String, user: String) {
        require(user in setOf("alice", "bob")) { "Unknown development identity" }
        check(BuildConfig.DEBUG) { "Development access is unavailable in release builds" }
        val uri = URI(endpoint.trim().trimEnd('/'))
        require(uri.host in setOf("localhost", "127.0.0.1", "10.0.2.2") && uri.scheme == "http" && uri.userInfo == null && uri.query == null && uri.fragment == null) { "Use a local development server (localhost or 10.0.2.2)." }
        val url = uri.toString()
        store.setDevelopmentEndpoint(url); store.setDevelopmentUser(user)
        val id = "development:$user:$url"
        mutable.value = AuthState(false, Account(id, "Developer", "Local development", url, true, context = contexts[id]))
    }
    suspend fun signIn(provider: SignInProvider) {
        if (!configured) { mutable.value = AuthState(false, error = "Set your Clerk publishable key and API URL to enable sign-in."); return }
        if (state.value.account != null) return
        if (Clerk.user?.id?.let { store.isDeleted(it) } == true) Clerk.auth.signOut()
        mutable.update { it.copy(error = null) }
        // The pinned SDK's Account Portal method sends no strategy and cannot
        // obtain a browser URL. Its supported OAuth flow also transfers new
        // users to sign-up and activates the session after the native callback.
        val oauth = when (provider) {
            SignInProvider.Google -> OAuthProvider.GOOGLE
            SignInProvider.Apple -> OAuthProvider.APPLE
        }
        when (val result = Clerk.auth.signInWithOAuth(oauth)) {
            is ClerkResult.Failure -> mutable.update {
                if (it.account != null) it
                else it.copy(loading = false, error = result.errorMessage)
            }
            is ClerkResult.Success -> Unit // SDK account flow is the authority, not browser dismissal.
        }
    }
    /**
     * Debug test aid (`impo.test.ticket`, android/README.md): signs in with a backend-minted Clerk sign-in token.
     * Clerk restores a saved session first; an account already signed in stays. The ticket is never logged.
     */
    suspend fun signInWithTicket(ticket: String) {
        check(BuildConfig.DEBUG) { "Ticket sign-in is unavailable in release builds" }
        if (!configured) { mutable.value = AuthState(false, error = "Set your Clerk publishable key and API URL to enable sign-in."); return }
        if (state.first { !it.loading }.account != null) return
        try { completeTicketSignIn(ticket, ClerkTicketSignInService { prepareCodeSignIn() }) }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { mutable.update { if (it.account != null) it else it.copy(loading = false, error = failure.message) } }
    }
    internal fun passwordSignInFlow() = PasswordSignInFlow(ClerkPasswordSignInService { prepareCodeSignIn() })
    internal fun phoneSignInFlow() = PhoneSignInFlow(ClerkPhoneSignInService { prepareCodeSignIn() })
    internal fun addPhoneFlow() = AddPhoneFlow(ClerkAddPhoneService())
    private suspend fun prepareCodeSignIn() {
        check(configured) { "Sign-in is unavailable in this build." }
        check(state.value.account == null) { "An account is already signed in." }
        if (Clerk.user?.id?.let { store.isDeleted(it) } == true) {
            when (val result = Clerk.auth.signOut()) {
                is ClerkResult.Failure -> error(result.errorMessage)
                is ClerkResult.Success -> Unit
            }
        }
        mutable.update { it.copy(error = null) }
    }
    suspend fun signOut() {
        val captured = mutable.value.account ?: return
        if (!captured.development && configured) when (val result = Clerk.auth.signOut(captured.sessionId)) {
            is ClerkResult.Failure -> throw IllegalStateException(result.errorMessage)
            is ClerkResult.Success -> Unit
        }
        if (mutable.value.account?.requestScope?.let { it != captured.requestScope } == true) return
        store.setDevelopmentEndpoint(null)
        if (mutable.value.account?.requestScope?.let { it != captured.requestScope } != true) mutable.value = AuthState(false)
    }
    suspend fun finishAccountDeletion(captured: Account) {
        if (mutable.value.account?.requestScope == captured.requestScope) mutable.value = AuthState(false)
        if (!captured.development && configured) Clerk.auth.signOut(captured.sessionId)
        if (captured.development) store.setDevelopmentEndpoint(null)
    }
    /**
     * The login's tokens, named with [dataKey]: every local store a client guards (a chat's outbox and cache, uploads)
     * checks it, so it is the key of the owner the client acts for. The shown context's key by default; a client pinned
     * to the Family in the everyday app passes the Family's, while the login check stays the shown account's.
     */
    fun tokenProvider(account: Account, dataKey: String = account.dataKey): TokenProvider =
        scopedTokenProvider(account, dataKey, followContext = true)

    internal fun personalRewindTokens(account: Account): TokenProvider =
        scopedTokenProvider(account, account.id, followContext = false)

    private fun scopedTokenProvider(account: Account, dataKey: String, followContext: Boolean): TokenProvider = object : TokenProvider {
        override suspend fun token(): SessionToken = read(false)
        override suspend fun refresh(rejected: SessionToken): SessionToken = read(true)
        private suspend fun read(refresh: Boolean): SessionToken {
            account.requireCurrent(state.value.account, if (account.development) null else Clerk.user?.id, if (account.development) null else Clerk.session?.id, followContext)
            if (account.development) return SessionToken(dataKey, "instant-dev-${account.id.split(':').getOrElse(1) { "alice" }}")
            val result = Clerk.auth.getToken(GetTokenOptions(skipCache = refresh))
            // The SDK may change sessions while token acquisition is suspended.
            // Never tag a new account's credential with an earlier account ID.
            account.requireCurrent(state.value.account, Clerk.user?.id, Clerk.session?.id, followContext)
            return when (result) {
                is ClerkResult.Success -> SessionToken(dataKey, result.value)
                is ClerkResult.Failure -> throw sessionTokenFailure(Clerk.session?.status ?: Session.SessionStatus.UNKNOWN)
            }
        }
    }
}
