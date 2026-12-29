package ai.impo.data

import ai.impo.client.AccountPlan
import ai.impo.client.ApiException
import ai.impo.client.ConnectorShelf
import kotlinx.serialization.Serializable

@Serializable data class KeptSpaceTools(val browser: Boolean? = null, val connectors: ConnectorShelf? = null)

@Serializable data class KeptAccountTools(val plan: AccountPlan? = null, val spaces: Map<String, KeptSpaceTools> = emptyMap()) {
    fun space(dataKey: String): KeptSpaceTools = spaces[dataKey] ?: KeptSpaceTools()
    fun withPlan(value: AccountPlan) = copy(plan = value)
    fun withBrowser(dataKey: String, enabled: Boolean) = copy(spaces = spaces + (dataKey to space(dataKey).copy(browser = enabled)))
    fun withConnectors(dataKey: String, shelf: ConnectorShelf?) = copy(spaces = spaces + (dataKey to space(dataKey).copy(connectors = shelf)))
}

internal object KeptToolRules {
    private val refused = setOf(401, 403)

    fun seedPlan(kept: AccountPlan?, personal: ProfileCache?): AccountPlan? = kept ?: personal?.takeIf { it.nameRequired != null }?.settings?.let {
        AccountPlan(if (it.planPro) "pro" else "free", it.planSince, it.planExpiresAt, it.planWillRenew, it.planStore, it.planEnvironment,
            it.planOtherStores?.let { true }, it.planOtherStores?.takeIf(List<String>::isNotEmpty))
    }

    fun browserAfter(error: Exception): Boolean? = if (error is ApiException && error.statusCode in refused) false else null

    fun state(state: AppState, tools: KeptSpaceTools): AppState {
        val kept = state.copy(browserEnabled = tools.browser ?: state.browserEnabled)
        return tools.connectors?.let(kept::withConnectorShelf) ?: kept
    }
}

internal fun AppState.withConnectorShelf(shelf: ConnectorShelf): AppState = copy(
    connectors = shelf.connectors, connectorsLoaded = true, connectorsExpired = shelf.expired,
    customConnectorsAvailable = shelf.customAvailable, connectorCatalogUnavailable = shelf.catalogUnavailable,
)

internal fun AppState.withoutConnectorShelf(): AppState = copy(
    connectors = emptyList(), connectorsLoaded = false, connectorsExpired = 0,
    customConnectorsAvailable = false, connectorCatalogUnavailable = false,
)
