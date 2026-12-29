package ai.impo.billing

import kotlinx.coroutines.flow.StateFlow

data class WebBillingState(
    val available: Boolean = false, val price: String? = null, val terms: String? = null,
    val manageNote: String? = null, val manageOther: String? = null, val attention: String? = null,
    val opening: String? = null, val checking: Boolean = false,
    val message: String? = null, val error: String? = null,
)

internal interface WebBilling {
    val state: StateFlow<WebBillingState>
    suspend fun open()
    suspend fun subscribe(show: (String) -> Unit): Boolean
    suspend fun manage(show: (String) -> Unit)
    suspend fun restore()
    suspend fun returned()
}

internal fun billedOnWeb(store: String?): Boolean = store != null && store != "apple" && store != "google"
