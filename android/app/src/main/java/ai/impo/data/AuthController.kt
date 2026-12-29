package ai.impo.data

import ai.impo.appString
import ai.impo.R
import ai.impo.BuildConfig
import ai.impo.client.*
import com.clerk.api.Clerk
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.session.GetTokenOptions
import com.clerk.api.session.Session
import com.clerk.api.signin.get
import com.clerk.api.sso.OAuthProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
data class AuthState(val loading: Boolean = true, val account: Account? = null, val error: String? = null, val restoring: Boolean = false,
    val refused: Boolean = false)
internal fun keptLoginAccount(kept: KeptLogin?, baseUrl: String, deleted: Set<String>): Account? =
    kept?.takeIf { it.baseUrl == baseUrl && it.id.isNotBlank() && it.sessionId.isNotBlank() && it.id !in deleted }
        ?.let { Account(it.id, it.name, it.email, it.baseUrl, false, it.sessionId) }
internal fun keptLogin(account: Account?): KeptLogin? =
    account?.takeIf { !it.development }?.sessionId?.let { session -> KeptLogin(account.id, account.name, account.email, account.baseUrl, session) }
internal fun keepsShownAccount(ready: Boolean, next: AuthState, shown: Account?, userId: String?, sessionId: String?): Boolean =
    next.loading && shown != null && (!ready || shown.id == userId && shown.sessionId == sessionId)
internal fun signInRefused(ready: Boolean, next: AuthState): Boolean = ready && !next.loading && (next.account == null || next.refused) && next.error == null
internal fun lostSession(shown: Account?): AuthState =
    if (shown != null && !shown.development) AuthState(false, shown, refused = true) else AuthState(loading = false)
internal fun pendingSignOutsAfter(ready: Boolean, sessionId: String?, pending: List<PendingSignOut>): List<PendingSignOut> =
    if (!ready) pending else pending.filter { it.sessionId == sessionId }
internal fun pushRevokeRefused(status: Int): Boolean = status in 400..499 && status !in setOf(401, 408, 429)
internal fun signOutReachesServer(refused: Boolean, networkAvailable: Boolean?): Boolean = !refused && networkAvailable != false
internal fun beforeClerkIsReady(shown: AuthState, savedLogin: Boolean = true): AuthState =
    shown.takeIf { !it.loading && it.account == null } ?: if (savedLogin || shown.account != null) AuthState() else AuthState(loading = false)
private const val CLERK_WAIT_MILLIS = 15_000L
private const val SLOW_SIGN_IN_MILLIS = 1_000L
enum class SignInProvider {
    Google, Apple;

    companion object {
        internal fun offered(chinese: Boolean): List<SignInProvider> = if (chinese) listOf(Apple) else listOf(Apple, Google)
    }
}
internal fun sessionTokenFailure(status: Session.SessionStatus): ApiException = when (status) {
    Session.SessionStatus.ABANDONED,
    Session.SessionStatus.ENDED,
    Session.SessionStatus.EXPIRED,
    Session.SessionStatus.REMOVED,
    Session.SessionStatus.REPLACED,
    Session.SessionStatus.REVOKED -> ApiException(401, "unauthorized", appString(R.string.auth_controller_your_session_ended_please_sign))
    Session.SessionStatus.PENDING -> ApiException(401, "unauthorized", appString(R.string.auth_controller_complete_sign_in_to_continue))
    Session.SessionStatus.ACTIVE,
    Session.SessionStatus.UNKNOWN -> ApiException(503, "session_token_unavailable", appString(R.string.auth_controller_couldnt_connect_to_sign_in), retryable = true)
}
class AuthController(private val store: SettingsStore, private val scope: CoroutineScope, val configured: Boolean,
    private val revokePush: suspend (ImpoClient, String) -> Unit = { _, _ -> }) {
    private val mutable = MutableStateFlow(AuthState())
    val state = mutable.asStateFlow()
    /** The active context per account in this process; [switchContext] keeps it and the app persists it. */
    private val contexts = java.util.concurrent.ConcurrentHashMap<String, ActiveContext>()
    /** Null until Clerk has a user; development accounts never have one. */
    val phone: StateFlow<AccountPhone?> = if (configured) Clerk.userFlow.map { it?.let(::accountPhone) }.stateIn(scope, SharingStarted.Eagerly, null)
        else MutableStateFlow(null)
    private val developmentLock = kotlinx.coroutines.sync.Mutex()
    @Volatile private var savedLogin: KeptLogin? = null
    @Volatile private var pendingSignOuts: List<PendingSignOut> = emptyList()
    private val pendingSignOutsLock = kotlinx.coroutines.sync.Mutex()
    private var sendingSignOuts: kotlinx.coroutines.Job? = null
    private val retries = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    private val slowSignIn = flow { emit(false); delay(SLOW_SIGN_IN_MILLIS); emit(true) }
    val reconnecting: StateFlow<Boolean> = if (configured)
        combine(Clerk.isInitialized, Clerk.initializationError, slowSignIn) { ready, failure, slow -> !ready && (failure != null || slow) }
            .stateIn(scope, SharingStarted.Eagerly, false)
        else MutableStateFlow(false)
    init {
        if (configured) scope.launch { keepClerkTrying() }
        scope.launch {
            // A development identity named by the launch intent wins over the one saved on an earlier launch.
            val local = if (BuildConfig.DEBUG) developmentLock.withLock {
                store.developmentEndpoint()?.takeIf { mutable.value.account?.development != true }?.also { connectDevelopmentLocked(it, store.developmentUser() ?: "alice") }
            } else null
            if (local == null && mutable.value.account?.development != true && !configured) mutable.value = AuthState(loading = false)
            if (configured) {
                pendingSignOuts = store.pendingSignOuts()
                savedLogin = store.keptLogin()
                if (mutable.value.account == null && !Clerk.isInitialized.value && ApiTransport.problem(BuildConfig.API_BASE_URL) == null)
                    keptLoginAccount(savedLogin, BuildConfig.API_BASE_URL, store.deletedAccounts.first())?.let { kept ->
                        mutable.value = AuthState(false, kept.copy(context = contexts[kept.id]), restoring = true)
                    }
            }
            if (configured) combine(Clerk.isInitialized, Clerk.userFlow, Clerk.sessionFlow, store.deletedAccounts) { ready, user, session, deleted ->
                if (mutable.value.account?.development != true) {
                    // A URL this build refuses (ApiTransport) shows here, so no account reaches the code that builds clients.
                    val apiProblem = ApiTransport.problem(BuildConfig.API_BASE_URL)
                    val next = when {
                        !ready -> beforeClerkIsReady(mutable.value, savedLogin != null)
                        user == null || session == null -> lostSession(mutable.value.account)
                        user.id in deleted -> AuthState(loading = false)
                        pendingSignOuts.any { it.sessionId == session.id } -> AuthState(loading = false)
                        session.user?.id != user.id -> AuthState()
                        apiProblem != null -> AuthState(false, error = apiProblem)
                        else -> AuthState(false, Account(user.id, listOfNotNull(user.firstName, user.lastName).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" "), user.emailAddresses?.firstOrNull()?.emailAddress ?: user.phoneNumbers.firstOrNull()?.phoneNumber, BuildConfig.API_BASE_URL, false, session.id,
                            context = contexts[user.id]))
                    }
                    // While Clerk refreshes the same user and session it can pass through "not ready" or a session
                    // whose user lags. That is not a sign-out: emitting it reset the whole account, onboarding included.
                    if (!keepsShownAccount(ready, next, mutable.value.account, user?.id, session?.id)) {
                        mutable.value = next
                        if (signInRefused(ready, next)) saveLogin(null) else if (next.account != null) saveLogin(keptLogin(next.account))
                    }
                    if (ready && session != null && pendingSignOuts.any { it.sessionId == session.id }) sendPendingSignOuts()
                    updatePendingSignOuts { pendingSignOutsAfter(ready, session?.id, it) }
                }
            }.collect()
        }
    }
    private suspend fun keepClerkTrying() {
        var attempt = 0
        combine(Clerk.isInitialized, Clerk.initializationError) { ready, failure -> failure.takeIf { !ready } }.distinctUntilChanged().collectLatest { failure ->
            if (Clerk.isInitialized.value) attempt = 0
            if (failure == null) return@collectLatest
            while (!Clerk.isInitialized.value) {
                withTimeoutOrNull(syncReconnectDelayMillis(attempt++)) { retries.first() }
                if (!Clerk.isInitialized.value) Clerk.reinitialize()
            }
        }
    }
    fun retryNow() { retries.tryEmit(Unit) }
    fun retrySignIn() { if (mutable.value.refused) mutable.value = AuthState(false) }
    private suspend fun saveLogin(login: KeptLogin?) {
        if (login == savedLogin) return
        savedLogin = login
        store.saveKeptLogin(login)
    }
    private suspend fun updatePendingSignOuts(change: (List<PendingSignOut>) -> List<PendingSignOut>) = pendingSignOutsLock.withLock {
        val next = change(pendingSignOuts)
        if (next != pendingSignOuts) { pendingSignOuts = next; store.savePendingSignOuts(next) }
    }
    @Synchronized private fun sendPendingSignOuts() {
        if (sendingSignOuts?.isActive == true) return
        sendingSignOuts = scope.launch {
            var attempt = 0
            while (Clerk.isInitialized.value) {
                val record = pendingSignOuts.firstOrNull { it.sessionId == Clerk.session?.id } ?: break
                if (sendPendingSignOut(record)) break
                withTimeoutOrNull(syncReconnectDelayMillis(attempt++)) { retries.first() }
            }
        }
    }
    private suspend fun sendPendingSignOut(record: PendingSignOut): Boolean {
        val registration = record.pushRegistration
        if (registration != null) {
            val token = (Clerk.auth.getToken() as? ClerkResult.Success)?.value ?: return false
            if (Clerk.session?.id != record.sessionId) return false
            try { revokePush(ApiTransport.client(record.baseUrl, StaticTokenProvider(token, record.accountId)), registration) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (refused: ApiException) { if (!pushRevokeRefused(refused.statusCode)) return false }
            catch (_: Exception) { return false }
            updatePendingSignOuts { pending -> pending.map { if (it.sessionId == record.sessionId) it.copy(pushRegistration = null) else it } }
        }
        val ended = Clerk.auth.signOut(record.sessionId)
        if (ended is ClerkResult.Failure && ended.error == null) return false
        if (Clerk.session?.id == record.sessionId) Clerk.auth.signOut()
        return true
    }
    private suspend fun dropPendingSignOuts() {
        if (pendingSignOuts.isEmpty() || !Clerk.isInitialized.value) return
        synchronized(this) { sendingSignOuts }?.cancelAndJoin()
        if (Clerk.session?.id?.let { session -> pendingSignOuts.any { it.sessionId == session } } == true) Clerk.auth.signOut()
        updatePendingSignOuts { emptyList() }
    }
    private suspend fun awaitClerk() {
        if (Clerk.isInitialized.value) return
        withTimeoutOrNull(CLERK_WAIT_MILLIS) { combine(Clerk.isInitialized, Clerk.initializationError) { ready, failure -> ready || failure != null }.first { it } }
        if (!Clerk.isInitialized.value) throw ApiException(503, "session_token_unavailable", appString(R.string.auth_controller_couldnt_connect_to_sign_in), retryable = true)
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
        require(user in setOf("alice", "bob")) { appString(R.string.auth_controller_unknown_development_identity) }
        check(BuildConfig.DEBUG) { appString(R.string.auth_controller_development_access_is_unavailable_in) }
        val uri = URI(endpoint.trim().trimEnd('/'))
        require(uri.host in setOf("localhost", "127.0.0.1", "10.0.2.2") && uri.scheme == "http" && uri.userInfo == null && uri.query == null && uri.fragment == null) { appString(R.string.auth_controller_use_a_local_development_server) }
        val url = uri.toString()
        store.setDevelopmentEndpoint(url); store.setDevelopmentUser(user)
        val id = "development:$user:$url"
        mutable.value = AuthState(false, Account(id, appString(R.string.auth_controller_developer), appString(R.string.auth_controller_local_development), url, true, context = contexts[id]))
    }
    internal suspend fun signIn(provider: SignInProvider): PasswordSignInFlow? {
        if (!configured) { mutable.value = AuthState(false, error = appString(R.string.auth_controller_set_your_clerk_publishable_key)); return null }
        if (state.value.account != null) return null
        dropPendingSignOuts()
        if (Clerk.user?.id?.let { store.isDeleted(it) } == true) Clerk.auth.signOut()
        mutable.update { it.copy(error = null) }
        // The pinned SDK's Account Portal method sends no strategy and cannot
        // obtain a browser URL. Its supported OAuth flow also transfers new
        // users to sign-up and activates the session after the native callback.
        val oauth = when (provider) {
            SignInProvider.Google -> OAuthProvider.GOOGLE
            SignInProvider.Apple -> OAuthProvider.APPLE
        }
        val earlier = Clerk.auth.currentSignIn?.id
        val step = when (val result = Clerk.auth.signInWithOAuth(oauth)) {
            is ClerkResult.Failure -> unfinishedOAuth(earlier) ?: OAuthStep.Stopped(signInFailure(result.error))
            is ClerkResult.Success -> oauthStep(result.value.signIn, result.value.signUp)
        }
        when (step) {
            OAuthStep.SignedIn -> Unit // SDK account flow is the authority, not browser dismissal.
            is OAuthStep.Stopped -> mutable.update { if (it.account != null) it else it.copy(loading = false, error = step.message) }
            is OAuthStep.Verify -> if (state.value.account == null) return passwordSignInFlow().also { it.continueOAuth(step.signIn) }
        }
        return null
    }
    private suspend fun unfinishedOAuth(earlier: String?): OAuthStep.Verify? {
        val started = Clerk.auth.currentSignIn?.takeIf { it.id != earlier } ?: return null
        val attempt = (started.get() as? ClerkResult.Success)?.value ?: return null
        return oauthStep(attempt, null) as? OAuthStep.Verify
    }
    /**
     * Debug test aid (`impo.test.ticket`, android/README.md): signs in with a backend-minted Clerk sign-in token.
     * Clerk restores a saved session first; an account already signed in stays. The ticket is never logged.
     */
    suspend fun signInWithTicket(ticket: String) {
        check(BuildConfig.DEBUG) { appString(R.string.auth_controller_ticket_sign_in_is_unavailable) }
        if (!configured) { mutable.value = AuthState(false, error = appString(R.string.auth_controller_set_your_clerk_publishable_key)); return }
        if (state.first { !it.loading }.account != null) return
        try { completeTicketSignIn(ticket, ClerkTicketSignInService { prepareCodeSignIn() }) }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { mutable.update { if (it.account != null) it else it.copy(loading = false, error = failure.message) } }
    }
    internal fun passwordSignInFlow() = PasswordSignInFlow(ClerkPasswordSignInService { prepareCodeSignIn() })
    internal fun phoneSignInFlow() = PhoneSignInFlow(ClerkPhoneSignInService { prepareCodeSignIn() })
    internal fun addPhoneFlow() = AddPhoneFlow(ClerkAddPhoneService())
    private suspend fun prepareCodeSignIn() {
        check(configured) { appString(R.string.auth_controller_sign_in_is_unavailable_in) }
        check(state.value.account == null) { appString(R.string.auth_controller_an_account_is_already_signed) }
        dropPendingSignOuts()
        if (Clerk.user?.id?.let { store.isDeleted(it) } == true) {
            when (val result = Clerk.auth.signOut()) {
                is ClerkResult.Failure -> error(signInFailure(result.error))
                is ClerkResult.Success -> Unit
            }
        }
        mutable.update { it.copy(error = null) }
    }
    suspend fun signOut(pushRegistration: String? = null) {
        val captured = mutable.value.account ?: return
        val session = captured.sessionId?.takeIf { !captured.development && configured }
        if (session != null) updatePendingSignOuts { pending ->
            pending.filter { it.sessionId != session } + PendingSignOut(session, captured.id, captured.baseUrl, pushRegistration)
        }
        if (mutable.value.account?.let { it.requestScope != captured.requestScope } == true) return
        store.setDevelopmentEndpoint(null)
        saveLogin(null)
        if (mutable.value.account?.requestScope == captured.requestScope) mutable.value = AuthState(false)
        if (session != null && Clerk.isInitialized.value) sendPendingSignOuts()
    }
    suspend fun finishAccountDeletion(captured: Account) {
        if (mutable.value.account?.requestScope == captured.requestScope) mutable.value = AuthState(false)
        if (savedLogin?.id == captured.id) saveLogin(null)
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

    internal fun homeAskTokens(account: Account): TokenProvider =
        scopedTokenProvider(account, account.id, followContext = false)

    internal fun miniGameTokens(account: Account): TokenProvider =
        scopedTokenProvider(account, account.id, followContext = false)

    internal fun gadgetSetupTokens(account: Account): TokenProvider =
        scopedTokenProvider(account, account.dataKey, followContext = false)

    internal fun outgoingAttachmentTokens(account: Account, dataKey: String): TokenProvider =
        scopedTokenProvider(account, dataKey, followContext = false)

    private fun scopedTokenProvider(account: Account, dataKey: String, followContext: Boolean): TokenProvider = object : TokenProvider {
        override suspend fun token(): SessionToken = read(false)
        override suspend fun refresh(rejected: SessionToken): SessionToken = read(true)
        override fun keptAccountId(): String {
            val current = state.value.account
            val same = if (followContext) current?.contextScope == account.contextScope else current?.requestScope == account.requestScope
            if (!same || (!account.development && account.sessionId == null)) throw AccountChangedException()
            return dataKey
        }
        private suspend fun read(refresh: Boolean): SessionToken {
            if (!account.development) awaitClerk()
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
