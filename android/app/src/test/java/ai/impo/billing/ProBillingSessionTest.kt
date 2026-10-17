package ai.impo.billing

import ai.impo.client.AccountPlan
import ai.impo.client.GoogleBillingStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProBillingSessionTest {
    private class Store : PlayStore {
        var rows = emptyList<PlayPurchase>()
        var queries = 0
        override suspend fun offer() = ProOffer("$19.99")
        override suspend fun purchases(): List<PlayPurchase> { queries++; return rows }
        override fun close() {}
    }
    private class Account : ProAccount {
        var plan = AccountPlan("free")
        var available = true
        var failure = false
        var wait: CompletableDeferred<Unit>? = null
        val submitted = mutableListOf<String>()
        val applied = mutableListOf<AccountPlan>()
        override suspend fun status() = GoogleBillingStatus(available, "impo-alice", plan)
        override suspend fun submit(token: String): AccountPlan {
            submitted += token; wait?.await()
            if (failure) throw IllegalStateException("Confirmation unavailable")
            return AccountPlan("pro", store = "google")
        }
        override suspend fun apply(plan: AccountPlan) { applied += plan; this.plan = plan }
    }
    @Test fun appleSubscriberNeverLaunchesAnotherPurchase() = runTest {
        val account = Account().apply { plan = AccountPlan("pro", store = "apple") }
        val store = Store(); val session = ProBillingSession(store, account) { true }
        session.purchase { fail("An existing subscriber must not be charged again") }
        assertEquals(0, store.queries)
        assertEquals("apple", account.plan.store)
    }
    @Test fun pendingPurchaseNeverGrantsOrLaunchesAgain() = runTest {
        val account = Account(); val store = Store().apply { rows = listOf(PlayPurchase("pending", "impo-alice", true)) }
        val session = ProBillingSession(store, account) { true }
        session.purchase { fail("A pending subscription must finish first") }
        assertTrue(session.state.value.pending); assertTrue(account.submitted.isEmpty()); assertFalse(account.plan.isPro)
    }
    @Test fun completedPurchaseGrantsOnlyTheServerResponse() = runTest {
        val account = Account(); val store = Store().apply { rows = listOf(PlayPurchase("bought", "impo-alice", false)) }
        val session = ProBillingSession(store, account) { true }
        session.refresh(true)
        assertEquals(listOf("bought"), account.submitted); assertTrue(account.plan.isPro)
    }
    @Test fun failedConfirmationCanBeRestoredWithoutRepurchasing() = runTest {
        val account = Account().apply { failure = true }
        val store = Store().apply { rows = listOf(PlayPurchase("same-token", "impo-alice", false)) }
        val session = ProBillingSession(store, account) { true }
        session.purchase { fail("Do not repurchase after a failed verification") }
        assertFalse(account.plan.isPro); assertNotNull(session.state.value.error)
        account.failure = false; session.refresh(true)
        assertTrue(account.plan.isPro); assertEquals(listOf("same-token", "same-token"), account.submitted)
    }
    @Test fun anotherImpoAccountCannotClaimOrRepurchaseThePlaySubscription() = runTest {
        val account = Account(); val store = Store().apply { rows = listOf(PlayPurchase("bob-token", "impo-bob", false)) }
        val session = ProBillingSession(store, account) { true }
        session.purchase { fail("Play already holds this product") }
        assertTrue(account.submitted.isEmpty()); assertFalse(account.plan.isPro); assertTrue(session.state.value.manageGoogle)
    }
    @Test fun changingAccountDuringVerificationCannotApplyTheResult() = runTest {
        val account = Account().apply { wait = CompletableDeferred() }; val store = Store()
        var current = true
        val session = ProBillingSession(store, account) { current }
        val job = launch { session.received(listOf(PlayPurchase("bought", "impo-alice", false))) }
        runCurrent(); current = false; account.wait!!.complete(Unit); job.join()
        assertTrue(account.applied.none { it.isPro })
    }
    @Test fun unavailableServerCannotLaunchACharge() = runTest {
        val account = Account().apply { available = false }; val store = Store()
        val session = ProBillingSession(store, account) { true }
        session.purchase { fail("Billing must be configured before purchase") }
        assertEquals(0, store.queries); assertNotNull(session.state.value.error)
    }
    @Test fun newPurchaseUsesTheServerAccountAndLocalizedPrice() = runTest {
        val session = ProBillingSession(Store(), Account()) { true }
        var owner: String? = null
        session.purchase { owner = it }
        assertEquals("impo-alice", owner); assertEquals("$19.99", session.state.value.offer?.price)
        session.storeResult(cancelled = true)
        assertNull(session.state.value.error)
    }
}
