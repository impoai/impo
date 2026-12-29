package ai.impo.billing

import ai.impo.R
import ai.impo.appString
import ai.impo.client.AccountChangedException
import ai.impo.client.AccountPlan
import ai.impo.client.ApiException
import ai.impo.client.BillingPrice
import ai.impo.client.ImpoClient
import ai.impo.client.WebBillingStatus
import ai.impo.interfaceLocale
import ai.impo.userText
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

private const val PROVIDER = "stripe"
private const val CHANNEL = "android_apk"
private val billingHosts = setOf("checkout.stripe.com", "billing.stripe.com")
internal const val CHECKOUT_POLL_MILLIS = 3_000L
internal const val CHECKOUT_POLLS = 10
internal const val CHECKOUT_WATCH_MILLIS = 30 * 60_000L

internal interface WebBillingAccount {
    suspend fun status(): WebBillingStatus
    suspend fun link(kind: String): String
    suspend fun apply(plan: AccountPlan)
}

internal fun webBilling(api: ImpoClient, confirmed: suspend (AccountPlan) -> Unit, isCurrent: () -> Boolean): WebBilling =
    StripeBilling(object : WebBillingAccount {
        override suspend fun status() = api.webBillingStatus(PROVIDER)
        override suspend fun link(kind: String) = api.webBillingLink(PROVIDER, kind, buildJsonObject { put("channel", CHANNEL) })
        override suspend fun apply(plan: AccountPlan) = confirmed(plan)
    }, isCurrent)

internal fun billingUrl(value: String): String? = value.takeIf {
    val url = it.toHttpUrlOrNull()
    url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.port == 443 && url.host in billingHosts
}

internal fun priceText(price: BillingPrice, locale: Locale = interfaceLocale()): String? = runCatching {
    require(price.interval == "month")
    val currency = Currency.getInstance(price.currency.uppercase(Locale.ROOT))
    val digits = currency.defaultFractionDigits.coerceAtLeast(0)
    NumberFormat.getCurrencyInstance(locale).apply { this.currency = currency; minimumFractionDigits = digits; maximumFractionDigits = digits }
        .format(price.amount.toBigDecimal().movePointLeft(digits))
}.getOrNull()

internal class StripeBilling(
    private val account: WebBillingAccount, private val isCurrent: () -> Boolean,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : WebBilling {
    private val mutable = MutableStateFlow(WebBillingState())
    override val state = mutable.asStateFlow()
    private val linking = Mutex()
    private val watching = Mutex()
    private var tabOpened = false
    private var checkoutAt: Long? = null
    private var checks = 0

    override suspend fun open() { if (quietRead() != null) update { it.copy(error = null) } }

    override suspend fun subscribe(show: (String) -> Unit): Boolean {
        if (!linking.tryLock()) return true
        try {
            val known = mutable.value.available
            update { it.copy(opening = appString(if (known) R.string.web_plan_opening_checkout else R.string.pro_plan_checking_your_subscription), error = null, message = null) }
            val status = try { read() } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
                if (!known) return false
                fail(error, R.string.pro_billing_session_couldnt_confirm_your_subscription_with); return true
            }
            if (!status.available) return false
            if (status.plan?.isPro == true || status.hasSubscription) return true
            update { it.copy(opening = appString(R.string.web_plan_opening_checkout)) }
            val url = try { account.link("checkout") } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
                when ((error as? ApiException)?.code) {
                    "subscriptions_unavailable" -> { update { unavailable(it) }; return false }
                    "subscription_exists" -> { val now = quietRead(); if (now?.plan?.isPro == true || now?.hasSubscription == true) return true }
                }
                fail(error, R.string.web_plan_could_not_open_billing); return true
            }
            checkCurrent()
            if (openTab(url, show)) checkoutAt = clock()
            return true
        } finally { update { it.copy(opening = null) }; linking.unlock() }
    }

    override suspend fun manage(show: (String) -> Unit) {
        if (!linking.tryLock()) return
        try {
            update { it.copy(opening = appString(R.string.web_plan_opening_billing), error = null, message = null) }
            val url = try { account.link("portal") } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
                if ((error as? ApiException)?.code == "billing_not_found") quietRead()
                fail(error, R.string.web_plan_could_not_open_billing); return
            }
            checkCurrent()
            openTab(url, show)
        } finally { update { it.copy(opening = null) }; linking.unlock() }
    }

    override suspend fun restore() = checking {
        update { it.copy(error = null, message = null) }
        try {
            val status = read()
            if (status.plan?.isPro != true && !status.hasSubscription) update { it.copy(message = appString(R.string.web_plan_no_subscription_found)) }
        } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) { fail(error, R.string.pro_billing_session_couldnt_confirm_your_subscription_with) }
    }

    override suspend fun returned() {
        if (!tabOpened || !watching.tryLock()) return
        try {
            checking {
                var status = quietRead()
                val started = checkoutAt ?: return@checking
                if (clock() - started > CHECKOUT_WATCH_MILLIS) { checkoutAt = null; return@checking }
                var polls = 0
                while (status?.plan?.isPro != true && polls++ < CHECKOUT_POLLS) {
                    delay(CHECKOUT_POLL_MILLIS); checkCurrent()
                    status = quietRead()
                }
                if (status?.plan?.isPro == true) checkoutAt = null
                else if (status?.hasSubscription != true) update { it.copy(message = appString(R.string.web_plan_no_subscription_found)) }
            }
        } finally { watching.unlock() }
    }

    private suspend fun read(): WebBillingStatus {
        val status = account.status(); checkCurrent()
        status.plan?.let { account.apply(it); checkCurrent() }
        val pro = status.plan?.isPro == true
        update { shown ->
            if (!status.available) unavailable(shown)
            else shown.copy(available = true, price = status.price?.let(::priceText), terms = appString(R.string.web_plan_auto_renews),
                manageNote = appString(R.string.web_plan_billed_by_card).takeIf { status.canManage },
                manageOther = appString(R.string.web_plan_manage_other).takeIf { status.canManage },
                attention = appString(R.string.web_plan_needs_attention).takeIf { status.hasSubscription && !pro },
                message = shown.message.takeIf { !pro })
        }
        return status
    }
    private suspend fun quietRead(): WebBillingStatus? =
        try { read() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
    private fun unavailable(shown: WebBillingState) = shown.copy(available = false, price = null, terms = null, manageNote = null, manageOther = null, attention = null)
    private fun openTab(url: String, show: (String) -> Unit): Boolean {
        val checked = billingUrl(url)
        if (checked == null) { update { it.copy(error = appString(R.string.web_plan_billing_link_invalid)) }; return false }
        try { show(checked) } catch (_: RuntimeException) { update { it.copy(error = appString(R.string.web_plan_could_not_open_billing)) }; return false }
        tabOpened = true
        return true
    }
    private suspend fun checking(block: suspend () -> Unit) {
        checks++; update { it.copy(checking = true) }
        try { block() } finally { checks--; update { it.copy(checking = checks > 0) } }
    }
    private fun fail(error: Exception, fallback: Int) = update { it.copy(error = error.userText(appString(fallback))) }
    private suspend fun checkCurrent() { currentCoroutineContext().ensureActive(); if (!isCurrent()) throw AccountChangedException() }
    private fun update(change: (WebBillingState) -> WebBillingState) { if (isCurrent()) mutable.value = change(mutable.value) }
}
