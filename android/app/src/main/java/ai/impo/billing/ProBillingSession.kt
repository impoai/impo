package ai.impo.billing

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
internal class ProBillingSession(private val store: PlayStore, private val account: ProAccount, private val isCurrent: () -> Boolean) {
    private val lock = Mutex()
    private val mutable = MutableStateFlow(ProBillingState())
    val state = mutable.asStateFlow()
    private var serverAccountId: String? = null

    suspend fun open() = operation {
        val status = status()
        if (!status.plan.isPro) {
            if (!status.available) { update { it.copy(error = "Google Play subscriptions are not available yet. Please try again later.") }; return@operation }
            val purchases = store.purchases(); checkCurrent()
            reconcile(purchases, explicit = false)
            val offer = store.offer(); checkCurrent(); update { it.copy(offer = offer) }
        }
    }
    suspend fun refresh(explicit: Boolean = false) = operation(silent = !explicit) {
        val status = status()
        if (!status.available) {
            if (explicit) update { it.copy(message = "Google Play subscriptions are not available yet.") }
            return@operation
        }
        val purchases = store.purchases(); checkCurrent()
        val restored = reconcile(purchases, explicit)
        if (explicit && !restored && !mutable.value.pending && !mutable.value.manageGoogle) update { it.copy(message = "No Google Play subscription was found for this Impo account.") }
    }
    suspend fun purchase(launch: suspend (String) -> Unit) = operation {
        val status = status()
        if (status.plan.isPro) { update { it.copy(message = "You're already on Impo Pro. Your plan applies on every device.") }; return@operation }
        if (!status.available) { update { it.copy(error = "Google Play subscriptions are not available yet.") }; return@operation }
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
        update { it.copy(error = if (cancelled || alreadyOwned) null else "Google Play couldn't complete the purchase. Please try again.",
            message = if (alreadyOwned) "This Google Play account already has a subscription. Use Restore purchases or Manage subscription." else null,
            manageGoogle = alreadyOwned || it.manageGoogle) }
    }
    private suspend fun status(): GoogleBillingStatus {
        val value = account.status(); checkCurrent()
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
            message = when { pending -> "Waiting for approval. Pro starts as soon as the purchase completes."
                found -> "Your Impo Pro subscription is ready on every device."
                manage -> it.message ?: "Manage your Google Play subscription to resume Pro."
                else -> it.message }) }
        return found
    }
    private suspend fun operation(silent: Boolean = false, block: suspend () -> Unit) = lock.withLock {
        checkCurrent()
        if (!silent) update { it.copy(busy = true, error = null, message = null) }
        try { block() }
        catch (timeout: kotlinx.coroutines.TimeoutCancellationException) { if (!silent || mutable.value.plan == null) update { it.copy(error = "Google Play took too long to respond. Please try again.") } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (!silent || mutable.value.plan == null) update { it.copy(error = when (error) {
                // The server names the account that holds this Google Play subscription, masked, and what to do (contracts/subscriptions.md).
                is ai.impo.client.ApiException -> if (error.code == "subscription_owned_elsewhere") error.message else "Couldn't confirm your subscription with Impo. Please try Restore purchases."
                else -> error.message ?: "Google Play is unavailable. Please try again."
            }) }
        } finally { if (!silent) update { it.copy(busy = false) } }
    }
    /** Asked by the person: the server names the account that holds this purchase, masked, and what to do (contracts/subscriptions.md). */
    private suspend fun ownerMessage(token: String): String {
        val refused = try { account.submit(token); null }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { (error as? ai.impo.client.ApiException)?.takeIf { it.code == "subscription_owned_elsewhere" }?.message }
        checkCurrent()
        return refused ?: "Impo Pro on this Google Play account belongs to another Impo account. Sign in with the account that subscribed to use it, or subscribe with a different Google Play account."
    }
    private suspend fun checkCurrent() { currentCoroutineContext().ensureActive(); if (!isCurrent()) throw AccountChangedException() }
    private fun update(change: (ProBillingState) -> ProBillingState) { if (isCurrent()) mutable.value = change(mutable.value) }
}
