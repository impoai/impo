package ai.impo.billing

import ai.impo.appString
import ai.impo.R
import android.app.Activity
import android.content.Context
import com.android.billingclient.api.*
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class GooglePlayStore(context: Context, private val received: (List<PlayPurchase>) -> Unit, private val result: (Boolean, Boolean) -> Unit) : PlayStore {
    private val connection = Mutex()
    private var closed = false
    private var product: ProductDetails? = null
    private var offerToken: String? = null
    private val billing = BillingClient.newBuilder(context.applicationContext)
        .setListener { response, purchases ->
            if (!closed) when (response.responseCode) {
                BillingClient.BillingResponseCode.OK -> received(purchases.orEmpty().mapNotNull(::purchase))
                else -> result(response.responseCode == BillingClient.BillingResponseCode.USER_CANCELED, response.responseCode == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED)
            }
        }
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection().build()

    private fun failure() = IllegalStateException(appString(R.string.google_play_store_google_play_is_unavailable_check))
    private suspend fun connect() = connection.withLock {
        check(!closed)
        if (billing.isReady) return@withLock
        withTimeout(15_000) { suspendCancellableCoroutine { continuation ->
            billing.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (!continuation.isActive) return
                    if (result.responseCode == BillingClient.BillingResponseCode.OK) continuation.resume(Unit) else continuation.resumeWithException(failure())
                }
                override fun onBillingServiceDisconnected() { /* The next foreground operation reconnects. */ }
            })
        } }
    }
    override suspend fun offer(): ProOffer {
        connect()
        val details = withTimeout(15_000) { suspendCancellableCoroutine<ProductDetails> { continuation ->
            billing.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(listOf(
                QueryProductDetailsParams.Product.newBuilder().setProductId(PRO_PRODUCT).setProductType(BillingClient.ProductType.SUBS).build()
            )).build()) { response, queried ->
                if (!continuation.isActive) return@queryProductDetailsAsync
                val found = queried.productDetailsList.firstOrNull { it.productId == PRO_PRODUCT }
                if (response.responseCode == BillingClient.BillingResponseCode.OK && found != null) continuation.resume(found)
                else continuation.resumeWithException(IllegalStateException(appString(R.string.google_play_store_impo_pro_isnt_available_from)))
            }
        } }
        val offer = details.subscriptionOfferDetails?.firstOrNull { it.basePlanId == PRO_BASE_PLAN && it.offerId == null }
        val phase = offer?.pricingPhases?.pricingPhaseList?.singleOrNull()?.takeIf { it.billingPeriod == "P1M" && it.recurrenceMode == ProductDetails.RecurrenceMode.INFINITE_RECURRING }
            ?: throw IllegalStateException(appString(R.string.google_play_store_the_monthly_plan_isnt_available))
        product = details; offerToken = offer.offerToken
        return ProOffer(phase.formattedPrice)
    }
    override suspend fun purchases(): List<PlayPurchase> {
        connect()
        return withTimeout(15_000) { suspendCancellableCoroutine { continuation ->
            billing.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).includeSuspendedSubscriptions(true).build()) { response, purchases ->
                if (!continuation.isActive) return@queryPurchasesAsync
                if (response.responseCode == BillingClient.BillingResponseCode.OK) continuation.resume(purchases.mapNotNull(::purchase))
                else continuation.resumeWithException(failure())
            }
        } }
    }
    fun launch(activity: Activity, accountId: String) {
        if (closed || activity.isFinishing || activity.isDestroyed) throw failure()
        val details = product ?: throw failure()
        val token = offerToken ?: throw failure()
        val params = BillingFlowParams.newBuilder().setObfuscatedAccountId(accountId).setProductDetailsParamsList(listOf(
            BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details).setOfferToken(token).build()
        )).build()
        val response = billing.launchBillingFlow(activity, params)
        if (response.responseCode != BillingClient.BillingResponseCode.OK) result(response.responseCode == BillingClient.BillingResponseCode.USER_CANCELED, response.responseCode == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED)
    }
    private fun purchase(value: Purchase): PlayPurchase? {
        if (PRO_PRODUCT !in value.products || value.purchaseState == Purchase.PurchaseState.UNSPECIFIED_STATE) return null
        return PlayPurchase(value.purchaseToken, value.accountIdentifiers?.obfuscatedAccountId,
            value.purchaseState == Purchase.PurchaseState.PENDING, value.isSuspended)
    }
    override fun close() { closed = true; product = null; offerToken = null; billing.endConnection() }
}
