package ai.impo.billing

import ai.impo.client.AccountPlan
import ai.impo.client.ImpoClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@Suppress("UNUSED_PARAMETER")
internal fun webBilling(api: ImpoClient, confirmed: suspend (AccountPlan) -> Unit, isCurrent: () -> Boolean): WebBilling = NoWebBilling

private object NoWebBilling : WebBilling {
    override val state = MutableStateFlow(WebBillingState()).asStateFlow()
    override suspend fun open() {}
    override suspend fun subscribe(show: (String) -> Unit) = false
    override suspend fun manage(show: (String) -> Unit) {}
    override suspend fun restore() {}
    override suspend fun returned() {}
}
