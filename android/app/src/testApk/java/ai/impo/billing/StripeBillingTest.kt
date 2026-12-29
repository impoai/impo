package ai.impo.billing

import ai.impo.client.AccountPlan
import ai.impo.client.ApiException
import ai.impo.client.BillingPrice
import ai.impo.client.WebBillingStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.Locale

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class StripeBillingTest {
    @get:org.junit.Rule val translations: org.junit.rules.TestRule = ai.impo.TestAppCatalog()
    private val checkout = "https://checkout.stripe.com/c/pay/cs_test_a1#fid%2Bkey"
    private val portal = "https://billing.stripe.com/p/session/test_b2"
    private val monthly = BillingPrice(1999, "usd", "month")
    private val free = WebBillingStatus(available = true, price = monthly, plan = AccountPlan("free"))
    private val subscribed = WebBillingStatus(available = true, canManage = true, hasSubscription = true, price = monthly, plan = AccountPlan("pro", store = "stripe"))
    private val off = WebBillingStatus(available = false)

    private class Account(var status: WebBillingStatus, var url: String) : WebBillingAccount {
        var reads = 0
        var statusFailure: Exception? = null
        var linkFailure: Exception? = null
        var linkGate: CompletableDeferred<Unit>? = null
        var onRead: (Int) -> Unit = {}
        val links = mutableListOf<String>()
        val applied = mutableListOf<AccountPlan>()
        override suspend fun status(): WebBillingStatus { reads++; onRead(reads); statusFailure?.let { throw it }; return status }
        override suspend fun link(kind: String): String { links += kind; linkGate?.await(); linkFailure?.let { throw it }; return url }
        override suspend fun apply(plan: AccountPlan) { applied += plan }
    }
    private val noTab: (String) -> Unit = { fail("No browser tab may open: $it") }

    @Test fun whileTheServerHasNoWebBillingThePurchaseStaysWithGooglePlay() = runTest {
        val account = Account(off, checkout)
        val session = StripeBilling(account, { true })
        session.open()
        assertEquals(WebBillingState(), session.state.value)
        assertFalse("Google Play handles the purchase", session.subscribe(noTab))
        assertTrue(account.links.isEmpty()); assertTrue(account.applied.isEmpty())
        assertEquals(WebBillingState(), session.state.value)
        session.returned()
        assertEquals("nothing was opened, so a return reads nothing", 2, account.reads)
    }
    @Test fun anUnreadableStatusLeavesAFirstPurchaseToGooglePlayAndAKnownOneShowsTheFailure() = runTest {
        val account = Account(free, checkout).apply { statusFailure = IOException("offline") }
        val session = StripeBilling(account, { true })
        session.open()
        assertFalse(session.state.value.available); assertNull(session.state.value.error)
        assertFalse(session.subscribe(noTab))
        account.statusFailure = null; session.open()
        assertTrue(session.state.value.available)
        account.statusFailure = IOException("offline"); session.open()
        assertTrue("a failed read keeps what is shown", session.state.value.available)
        assertTrue("web billing is known here: no silent switch to Google Play", session.subscribe(noTab))
        assertEquals("Couldn't confirm your subscription with Impo. Please try Restore purchases.", session.state.value.error)
        assertTrue(account.links.isEmpty())
    }
    @Test fun subscribeShowsTheServerPriceAndOpensCheckoutOnce() = runTest {
        val account = Account(free, checkout).apply { linkGate = CompletableDeferred() }
        val session = StripeBilling(account, { true })
        session.open()
        assertEquals("$19.99", session.state.value.price)
        assertEquals("Auto-renews monthly until canceled. You pay by card on a secure page in your browser. Manage or cancel here at any time.", session.state.value.terms)
        assertNull(session.state.value.manageNote); assertNull(session.state.value.manageOther); assertNull(session.state.value.attention)
        val opened = mutableListOf<String>()
        val first = launch { assertTrue(session.subscribe { opened += it }) }
        runCurrent()
        assertEquals("Opening checkout…", session.state.value.opening)
        assertTrue("a second tap waits for the first", session.subscribe(noTab))
        account.linkGate!!.complete(Unit); first.join()
        assertEquals(listOf("checkout"), account.links); assertEquals(listOf(checkout), opened)
        assertNull(session.state.value.opening); assertNull(session.state.value.error)
        assertEquals(listOf(AccountPlan("free"), AccountPlan("free")), account.applied)
    }
    @Test fun aSubscriberOrAnUnpaidSubscriptionNeverOpensCheckout() = runTest {
        val account = Account(subscribed, checkout)
        val session = StripeBilling(account, { true })
        assertTrue(session.subscribe(noTab))
        assertTrue(account.links.isEmpty())
        assertEquals("Billed to your card. Your plan works on every device.", session.state.value.manageNote)
        assertEquals("Manage the impo.ai subscription", session.state.value.manageOther)
        assertNull(session.state.value.attention)
        account.status = subscribed.copy(plan = AccountPlan("free"))
        assertTrue(session.subscribe(noTab))
        assertTrue(account.links.isEmpty())
        assertEquals("Your subscription needs attention. Tap Manage subscription to check your payment.", session.state.value.attention)
    }
    @Test fun checkoutRefusalsShowTheServerMessageAndFollowTheContract() = runTest {
        val account = Account(free, checkout)
        val session = StripeBilling(account, { true })
        for ((status, code) in listOf(503 to "billing_unavailable", 403 to "sandbox_purchase_not_allowed", 403 to "session_required")) {
            account.linkFailure = ApiException(status, code, "The server says $code.")
            assertTrue(session.subscribe(noTab))
            assertEquals("The server says $code.", session.state.value.error)
        }
        account.linkFailure = IOException("offline")
        assertTrue(session.subscribe(noTab))
        assertEquals("Could not open billing. Please try again.", session.state.value.error)

        account.linkFailure = ApiException(409, "subscription_exists", "You already have a subscription. Manage it instead.")
        account.reads = 0
        account.onRead = { if (it == 2) account.status = subscribed }
        assertTrue(session.subscribe(noTab))
        assertNull("the plan now shows; no error beside it", session.state.value.error)
        assertTrue(account.applied.last().isPro)

        account.onRead = {}; account.status = free
        account.linkFailure = ApiException(503, "subscriptions_unavailable", "Web billing is unavailable.")
        assertFalse("web billing went away: Google Play handles the purchase", session.subscribe(noTab))
        assertFalse(session.state.value.available); assertNull(session.state.value.price); assertNull(session.state.value.error)
    }
    @Test fun onlyTheHostedBillingPagesOpen() = runTest {
        for (url in listOf("https://evil.example/c/pay", "http://checkout.stripe.com/c/pay", "https://user@checkout.stripe.com/c/pay",
            "https://checkout.stripe.com:8443/c/pay", "https://checkout.stripe.com.evil.example/", "intent://checkout.stripe.com/", "")) {
            assertNull(url, billingUrl(url))
            val account = Account(free, url)
            val session = StripeBilling(account, { true })
            assertTrue(session.subscribe(noTab))
            assertEquals("The billing link is invalid. Please try again.", session.state.value.error)
            session.returned()
            assertEquals("no tab opened, so a return reads nothing", 1, account.reads)
        }
        assertEquals(checkout, billingUrl(checkout)); assertEquals(portal, billingUrl(portal))
        val session = StripeBilling(Account(free, checkout), { true })
        assertTrue(session.subscribe { throw IllegalStateException("No browser") })
        assertEquals("Could not open billing. Please try again.", session.state.value.error)
    }
    @Test fun afterCheckoutAReturnReadsThePlanEveryThreeSecondsUntilItIsPro() = runTest {
        val account = Account(free, checkout)
        val session = StripeBilling(account, { true })
        assertTrue(session.subscribe { })
        assertEquals(1, account.reads)
        account.onRead = { if (it == 5) account.status = subscribed }
        val returning = launch { session.returned() }
        runCurrent()
        assertTrue(session.state.value.checking); assertNull("Subscribe stays usable while the plan is read", session.state.value.opening)
        session.returned()
        returning.join()
        assertEquals(5, account.reads); assertEquals(9_000, currentTime)
        assertTrue(account.applied.last().isPro)
        assertFalse(session.state.value.checking); assertNull(session.state.value.message)
        session.returned()
        assertEquals("later returns read once", 6, account.reads); assertEquals(9_000, currentTime)
    }
    @Test fun thirtySecondsWithoutAPaymentStopAndLeaveRestore() = runTest {
        val account = Account(free, checkout)
        val session = StripeBilling(account, { true })
        assertTrue(session.subscribe { })
        session.returned()
        assertEquals(1 + 1 + CHECKOUT_POLLS, account.reads); assertEquals(30_000, currentTime)
        assertEquals("No subscription was found for this Impo account. If you just paid, tap Restore purchases in a moment.", session.state.value.message)
        assertFalse(session.state.value.checking); assertNull(session.state.value.error)
        assertTrue(account.links.size == 1)

        account.status = subscribed
        session.restore()
        assertEquals(13, account.reads)
        assertNull("the plan shows; the notice goes", session.state.value.message)
        assertTrue(account.applied.last().isPro)
    }
    @Test fun anUnreadablePlanAfterCheckoutKeepsTrying() = runTest {
        val account = Account(free, checkout)
        val session = StripeBilling(account, { true })
        assertTrue(session.subscribe { })
        account.statusFailure = IOException("offline")
        account.onRead = { if (it == 4) { account.statusFailure = null; account.status = subscribed } }
        session.returned()
        assertEquals(4, account.reads); assertEquals(6_000, currentTime)
        assertNull(session.state.value.error); assertTrue(account.applied.last().isPro)
    }
    @Test fun anOldCheckoutIsReadOnceOnReturn() = runTest {
        var now = 0L
        val account = Account(free, checkout)
        val session = StripeBilling(account, { true }, clock = { now })
        assertTrue(session.subscribe { })
        now = CHECKOUT_WATCH_MILLIS + 1
        session.returned()
        assertEquals(2, account.reads); assertEquals(0, currentTime)
        assertNull(session.state.value.message)
    }
    @Test fun aSubscriberOpensThePortalAndTheReturnReadsOnce() = runTest {
        val account = Account(subscribed, portal)
        val session = StripeBilling(account, { true })
        session.open()
        val opened = mutableListOf<String>()
        session.manage { opened += it }
        assertEquals(listOf("portal"), account.links); assertEquals(listOf(portal), opened)
        account.status = subscribed.copy(plan = AccountPlan("pro", store = "stripe", willRenew = false))
        session.returned()
        assertEquals(2, account.reads); assertEquals(0, currentTime)
        assertEquals(false, account.applied.last().willRenew)

        account.linkFailure = ApiException(404, "billing_not_found", "No web billing account exists for this account.")
        account.status = free
        session.manage(noTab)
        assertEquals("No web billing account exists for this account.", session.state.value.error)
        assertNull("the status was read again", session.state.value.manageNote)
    }
    @Test fun restoreSaysWhenNothingIsFoundAndShowsAServerFailure() = runTest {
        val account = Account(free, checkout)
        val session = StripeBilling(account, { true })
        session.restore()
        assertEquals("No subscription was found for this Impo account. If you just paid, tap Restore purchases in a moment.", session.state.value.message)
        account.statusFailure = ApiException(503, "billing_unavailable", "Billing is temporarily unavailable. Please try again.")
        session.restore()
        assertEquals("Billing is temporarily unavailable. Please try again.", session.state.value.error)
        assertNull(session.state.value.message); assertFalse(session.state.value.checking)
    }
    @Test fun anotherLoginNeverGetsTheTabOrThePlan() = runTest {
        var current = true
        val account = Account(free, checkout).apply { linkGate = CompletableDeferred() }
        val session = StripeBilling(account, { current })
        val job = launch { session.subscribe(noTab) }
        runCurrent(); current = false; account.linkGate!!.complete(Unit); job.join()
        assertTrue(job.isCancelled)
        val stale = StripeBilling(Account(subscribed, checkout), { false })
        val read = launch { stale.open() }
        read.join()
        assertEquals(WebBillingState(), stale.state.value)
    }
    @Test fun thePriceIsTheServersMonthlyAmountInTheInterfaceLanguage() {
        assertEquals("$19.99", priceText(monthly, Locale.US))
        assertNull(priceText(monthly.copy(interval = "year"), Locale.US))
        assertNull(priceText(monthly.copy(currency = "not a currency"), Locale.US))
        val yen = priceText(BillingPrice(3000, "jpy", "month"), Locale.US)!!
        assertTrue(yen, yen.contains("3,000") && !yen.contains("."))
    }
}
