package ai.impo.billing

import ai.impo.client.AccountPlan
import ai.impo.client.ApiException
import ai.impo.client.GoogleBillingStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProBillingSessionTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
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
        /** The server's refusal for a purchase another Impo account holds. */
        var owned: String? = null
        var refused: ApiException? = null
        var wait: CompletableDeferred<Unit>? = null
        var statusGate: CompletableDeferred<Unit>? = null
        var statusFailure = false
        val submitted = mutableListOf<String>()
        val applied = mutableListOf<AccountPlan>()
        override suspend fun status(): GoogleBillingStatus {
            statusGate?.await()
            if (statusFailure) throw IllegalStateException("offline")
            return GoogleBillingStatus(available, "impo-alice", plan)
        }
        override suspend fun submit(token: String): AccountPlan {
            submitted += token; wait?.await()
            if (failure) throw IllegalStateException("Confirmation unavailable")
            owned?.let { throw ApiException(409, "subscription_owned_elsewhere", it) }
            refused?.let { throw it }
            return AccountPlan("pro", store = "google")
        }
        override suspend fun apply(plan: AccountPlan) { applied += plan; this.plan = plan }
    }
    @Test fun theKeptPlanShowsAtOnceAndAPurchaseStillAsksTheServerFirst() = runTest {
        val account = Account().apply { plan = AccountPlan("pro", store = "google") }
        val session = ProBillingSession(Store(), account, kept = AccountPlan("free")) { true }
        assertEquals("the kept plan, before any answer", AccountPlan("free"), session.state.value.plan)
        session.purchase { fail("The server says Pro now: no charge on the kept Free") }
        assertTrue(session.state.value.plan!!.isPro)
        assertEquals(listOf(AccountPlan("pro", store = "google")), account.applied)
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
        val refusal = "Impo Pro on this Google Play account belongs to another Impo account (b•••@example.com). Sign in with that account to use it, or subscribe with a different Google Play account."
        val account = Account().apply { owned = refusal }; val store = Store().apply { rows = listOf(PlayPurchase("bob-token", "impo-bob", false)) }
        val session = ProBillingSession(store, account) { true }
        session.purchase { fail("Play already holds this product") }
        // Asked by the person, the server says which account holds it; nothing is granted or bought.
        assertEquals(listOf("bob-token"), account.submitted); assertEquals(refusal, session.state.value.message)
        assertFalse(account.plan.isPro); assertTrue(account.applied.none { it.isPro }); assertTrue(session.state.value.manageGoogle)
    }
    @Test fun openingTheOfferDoesNotAskAboutAnotherAccountsPurchase() = runTest {
        val account = Account().apply { owned = "refused" }; val store = Store().apply { rows = listOf(PlayPurchase("bob-token", "impo-bob", false)) }
        val session = ProBillingSession(store, account) { true }
        session.open()
        assertTrue(account.submitted.isEmpty()); assertNotEquals("refused", session.state.value.message); assertTrue(session.state.value.manageGoogle)
    }
    @Test fun changingAccountDuringVerificationCannotApplyTheResult() = runTest {
        val account = Account().apply { wait = CompletableDeferred() }; val store = Store()
        var current = true
        val session = ProBillingSession(store, account) { current }
        val job = launch { session.received(listOf(PlayPurchase("bought", "impo-alice", false))) }
        runCurrent(); current = false; account.wait!!.complete(Unit); job.join()
        assertTrue(account.applied.none { it.isPro })
    }
    @Test fun aPlanConfirmedOnAnotherRailWinsOverAReadThatWasOnItsWay() = runTest {
        val gate = CompletableDeferred<Unit>()
        val account = Account().apply { statusGate = gate }
        val session = ProBillingSession(Store(), account, kept = AccountPlan("free")) { true }
        val buying = launch { session.purchase { fail("The other rail made this account Pro: no second charge") } }
        runCurrent()
        val web = AccountPlan("pro", store = "stripe")
        session.accept(web)
        assertEquals(web, session.state.value.plan)
        gate.complete(Unit); buying.join()
        assertEquals("the older Free answer does not replace it", web, session.state.value.plan)
        assertEquals(listOf(web), account.applied)

        account.statusGate = null; account.plan = AccountPlan("free")
        session.refresh()
        assertEquals("a read that starts later is the newer one", AccountPlan("free"), session.state.value.plan)
        val other = ProBillingSession(Store(), Account()) { false }
        other.accept(web)
        assertNull("another login's plan is never shown", other.state.value.plan)
    }
    @Test fun aRefusedTestPurchaseShowsTheServerMessage() = runTest {
        val account = Account().apply { refused = ApiException(403, "sandbox_purchase_not_allowed", "This was a test purchase. It does not unlock Impo Pro on this account, and nothing was charged.") }
        val store = Store().apply { rows = listOf(PlayPurchase("test-token", "impo-alice", false)) }
        val session = ProBillingSession(store, account) { true }
        session.refresh(true)
        assertEquals("This was a test purchase. It does not unlock Impo Pro on this account, and nothing was charged.", session.state.value.error)
        assertFalse(account.plan.isPro)
        account.refused = ApiException(500, "internal_error", "Database password rejected")
        session.refresh(true)
        assertEquals("Couldn't confirm your subscription with Impo. Please try Restore purchases.", session.state.value.error)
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
    @Test fun readingThePlanPageIsNotBusyAndSubscribeStillChecksFirst() = runTest {
        val gate = CompletableDeferred<Unit>()
        val account = Account().apply { statusGate = gate }
        val session = ProBillingSession(Store(), account, kept = AccountPlan("free")) { true }
        val opening = launch { session.open() }
        runCurrent()
        assertFalse("Subscribe and Restore stay usable while the plan is read", session.state.value.busy)
        assertEquals(AccountPlan("free"), session.state.value.plan)
        gate.complete(Unit); opening.join()
        assertFalse(session.state.value.busy)
        assertEquals(ProOffer("$19.99"), session.state.value.offer)

        account.statusFailure = true
        session.open()
        assertNull("a failed read while a plan is known shows no error", session.state.value.error)
        assertFalse(session.state.value.busy)
        val unknown = ProBillingSession(Store(), account) { true }
        unknown.open()
        assertNotNull("with no plan known the failure shows, with a retry", unknown.state.value.error)

        account.statusFailure = false; account.plan = AccountPlan("pro", store = "google")
        val stale = ProBillingSession(Store(), account, kept = AccountPlan("free")) { true }
        stale.purchase { fail("Subscribe asks the server first: no charge for someone already on Pro") }
        assertTrue(stale.state.value.plan!!.isPro)
    }
}
