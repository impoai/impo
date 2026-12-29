package ai.impo.billing

import ai.impo.userText
import ai.impo.appString
import ai.impo.R
import ai.impo.client.AccountChangedException
import ai.impo.client.AccountPlan
import ai.impo.client.GoogleBillingStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val PRO_PRODUCT = "ai.impo.pro.monthly"
internal const val PRO_BASE_PLAN = "monthly"
data class ProOffer(val price: String)
data class ProBillingState(
    val plan: AccountPlan? = null, val offer: ProOffer? = null, val busy: Boolean = false, val pending: Boolean = false,
    val manageGoogle: Boolean = false, val message: String? = null, val error: String? = null,
)
internal data class PlayPurchase(val token: String, val accountId: String?, val pending: Boolean, val suspended: Boolean = false)
private val shownAsIs = setOf("subscription_owned_elsewhere", "sandbox_purchase_not_allowed")
internal interface PlayStore {
    suspend fun offer(): ProOffer
    suspend fun purchases(): List<PlayPurchase>
    fun close()
}
internal interface ProAccount {
    suspend fun status(): GoogleBillingStatus
    suspend fun submit(token: String): AccountPlan
    suspend fun apply(plan: AccountPlan)
}

/** An instance belongs to one Impo login. Store ownership alone never grants Pro. */
internal class ProBillingSession(private val store: PlayStore, private val account: ProAccount, kept: AccountPlan? = null, private val isCurrent: () -> Boolean) {
    private val lock = Mutex()
    private val mutable = MutableStateFlow(ProBillingState(plan = kept))
    val state = mutable.asStateFlow()
    private var serverAccountId: String? = null
    private var accepted = 0

    fun accept(plan: AccountPlan) { if (isCurrent()) { accepted++; update { it.copy(plan = plan) } } }
    suspend fun open() = operation(silent = true, fresh = true) {
        val status = status()
        if (!status.plan.isPro) {
            if (!status.available) { update { it.copy(error = appString(R.string.pro_billing_session_google_play_subscriptions_are_not)) }; return@operation }
            val purchases = store.purchases(); checkCurrent()
            reconcile(purchases, explicit = false)
            val offer = store.offer(); checkCurrent(); update { it.copy(offer = offer) }
        }
    }
    suspend fun refresh(explicit: Boolean = false) = operation(silent = !explicit) {
        val status = status()
        if (!status.available) {
            if (explicit) update { it.copy(message = appString(R.string.pro_billing_session_google_play_subscriptions_are_not_available)) }
            return@operation
        }
        val purchases = store.purchases(); checkCurrent()
        val restored = reconcile(purchases, explicit)
        if (explicit && !restored && !mutable.value.pending && !mutable.value.manageGoogle) update { it.copy(message = appString(R.string.pro_billing_session_no_google_play_subscription_was)) }
    }
    suspend fun purchase(launch: suspend (String) -> Unit) = operation {
        val status = status()
        if (status.plan.isPro) { update { it.copy(message = appString(R.string.pro_billing_session_youre_already_on_impo_pro)) }; return@operation }
        if (!status.available) { update { it.copy(error = appString(R.string.pro_billing_session_google_play_subscriptions_are_not_available)) }; return@operation }
        val purchases = store.purchases(); checkCurrent()
        if (reconcile(purchases, explicit = true) || mutable.value.pending || mutable.value.manageGoogle) return@operation
        // Refresh product details immediately before launch; cached offer tokens can become invalid.
        val offer = store.offer(); checkCurrent(); update { it.copy(offer = offer) }
        launch(status.accountId); checkCurrent()
    }
    suspend fun received(purchases: List<PlayPurchase>) = operation {
        status()
        reconcile(purchases, explicit = true)
    }
    fun storeResult(cancelled: Boolean, alreadyOwned: Boolean = false) {
        if (!isCurrent()) return
        update { it.copy(error = if (cancelled || alreadyOwned) null else appString(R.string.pro_billing_session_google_play_couldnt_complete_the),
            message = if (alreadyOwned) appString(R.string.pro_billing_session_this_google_play_account_already) else null,
            manageGoogle = alreadyOwned || it.manageGoogle) }
    }
    private suspend fun status(): GoogleBillingStatus {
        val mark = accepted
        val read = account.status(); checkCurrent()
        val value = mutable.value.plan?.takeIf { mark != accepted }?.let { read.copy(plan = it) } ?: read
        serverAccountId = value.accountId
        account.apply(value.plan); checkCurrent(); update { it.copy(plan = value.plan, error = null) }
        return value
    }
    private suspend fun reconcile(purchases: List<PlayPurchase>, explicit: Boolean): Boolean {
        var found = false
        var pending = false
        var manage = false
        for (purchase in purchases) {
            checkCurrent()
            if (purchase.accountId != null && purchase.accountId != serverAccountId) {
                // A Play account with an existing subscription must not be charged again under another Impo login.
                manage = true
                if (explicit) { val text = ownerMessage(purchase.token); update { it.copy(message = text) } }
                continue
            }
            if (purchase.pending) { pending = true; continue }
            val plan = account.submit(purchase.token); checkCurrent()
            account.apply(plan); checkCurrent(); update { it.copy(plan = plan) }
            found = plan.isPro || found
            manage = purchase.suspended || !plan.isPro || manage
        }
        update { it.copy(pending = pending, manageGoogle = manage,
            message = when { pending -> appString(R.string.pro_billing_session_waiting_for_approval_pro_starts)
                found -> appString(R.string.pro_billing_session_your_impo_pro_subscription_is)
                manage -> it.message ?: appString(R.string.pro_billing_session_manage_your_google_play_subscription)
                else -> it.message }) }
        return found
    }
    private suspend fun operation(silent: Boolean = false, fresh: Boolean = !silent, block: suspend () -> Unit) = lock.withLock {
        checkCurrent()
        if (fresh) update { it.copy(busy = !silent, error = null, message = null) }
        try { block() }
        catch (timeout: kotlinx.coroutines.TimeoutCancellationException) { if (!silent || mutable.value.plan == null) update { it.copy(error = appString(R.string.pro_billing_session_google_play_took_too_long)) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (!silent || mutable.value.plan == null) update { it.copy(error = when (error) {
                is ai.impo.client.ApiException -> if (error.code in shownAsIs) error.message else appString(R.string.pro_billing_session_couldnt_confirm_your_subscription_with)
                else -> error.userText(appString(R.string.pro_billing_session_google_play_is_unavailable_please))
            }) }
        } finally { if (!silent) update { it.copy(busy = false) } }
    }
    /** Asked by the person: the server names the account that holds this purchase, masked, and what to do (contracts/subscriptions.md). */
    private suspend fun ownerMessage(token: String): String {
        val refused = try { account.submit(token); null }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { (error as? ai.impo.client.ApiException)?.takeIf { it.code == "subscription_owned_elsewhere" }?.message }
        checkCurrent()
        return refused ?: appString(R.string.pro_billing_session_impo_pro_on_this_google)
    }
    private suspend fun checkCurrent() { currentCoroutineContext().ensureActive(); if (!isCurrent()) throw AccountChangedException() }
    private fun update(change: (ProBillingState) -> ProBillingState) { if (isCurrent()) mutable.value = change(mutable.value) }
}
