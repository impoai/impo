package ai.impo.ui

import ai.impo.FamilyText
import ai.impo.R
import ai.impo.appQuantity
import ai.impo.appString
import ai.impo.client.Connector
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.displayName
import ai.impo.interfaceLocale
import ai.impo.reconnectNotice
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.Collator
import java.util.Locale

internal object ConnectorPages {
    fun active(connectors: List<Connector>): List<Connector> =
        connectors.filter { it.isCustom || it.status != "disconnected" }

    fun suggested(connectors: List<Connector>): List<Connector> =
        connectors.filter { !it.isCustom && it.featured && it.status == "disconnected" }

    fun catalog(connectors: List<Connector>, query: String, locale: Locale): List<Connector> {
        val text = query.trim()
        val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
        return connectors.filter {
            text.isEmpty() || it.name.contains(text, ignoreCase = true) ||
                it.toolkit.contains(text, ignoreCase = true) || it.description?.contains(text, ignoreCase = true) == true
        }.sortedWith { a, b -> collator.compare(a.name, b.name) }
    }
}

@Composable fun ConnectionsScreen(vm: AppViewModel, state: AppState, back: () -> Unit, onContinue: (() -> Unit)? = null, initialToolkit: String? = null) {
    key(state.account?.contextScope, initialToolkit) {
        ConnectionPages(vm, state, back, onContinue, initialToolkit)
    }
}

@Composable private fun ConnectionPages(vm: AppViewModel, state: AppState, back: () -> Unit, onContinue: (() -> Unit)?, initialToolkit: String?) {
    val context = LocalContext.current
    var catalog by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var toolkit by rememberSaveable { mutableStateOf(initialToolkit) }
    var customEditor by remember { mutableStateOf(false) }
    val shelfScroll = rememberLazyListState()
    val catalogScroll = rememberLazyListState()
    val selected = toolkit?.let { key -> state.connectors.firstOrNull { it.toolkit == key } }
    val busy = "connectors" in state.busy || "connectorsSave" in state.busy
    val refresh = {
        val current = toolkit
        if (current == null) vm.refreshConnectors() else vm.refreshConnection(current)
    }
    val open: (Connector) -> Unit = {
        vm.dismissError("connectorsSave")
        toolkit = it.toolkit
    }
    val goBack: () -> Unit = {
        when {
            toolkit != null && initialToolkit == null -> toolkit = null
            catalog -> { catalog = false; search = "" }
            else -> back()
        }
    }
    BackHandler(toolkit != null && initialToolkit == null || catalog, onBack = goBack)
    ShowsResource(vm, state.account?.contextScope, "connectors", load = false)
    key(state.account?.contextScope) { OnResume { vm.refreshConnectors() } }
    Column(Modifier.fillMaxSize().then(if (onContinue != null) Modifier.safeDrawingPadding() else Modifier)) {
        val title = selected?.name ?: when {
            catalog && toolkit == null -> appString(R.string.connector_all_apps)
            else -> appString(R.string.settings_apps)
        }
        PageHeader(title, back = goBack) {
            if (toolkit == null) IconButton(onClick = refresh, enabled = !busy) {
                Icon(ImpoIcons.RefreshCw, appString(R.string.settings_refresh_connections), tint = QuietIcon)
            }
        }
        BusyLine(busy)
        ErrorNotice(state.errors["profile"], if (!state.profileWorking) vm::retryProfile else null)
        if (toolkit != null) {
            key(toolkit) {
                ConnectorDetail(vm, state, selected, busy, refresh, { customEditor = true }) { openWeb(context, it) }
            }
        } else {
            val locale = interfaceLocale()
            val rows = remember(state.connectors, catalog, search, locale) {
                if (catalog) ConnectorPages.catalog(state.connectors, search, locale) else emptyList()
            }
            val active = remember(state.connectors) { ConnectorPages.active(state.connectors) }
            val suggested = remember(state.connectors) { ConnectorPages.suggested(state.connectors) }
            LazyColumn(
                Modifier.frostedScrollEdges().weight(1f).testTag("connections.list"),
                state = if (catalog) catalogScroll else shelfScroll,
                contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 8.dp, bottom = 24.dp),
            ) {
                if (!catalog && onContinue == null && state.spaceName != null) item {
                    FamilySpaceNote(state, Modifier.padding(bottom = 12.dp)) { FamilyText.connectionsNote }
                }
                if (!catalog && state.connectorsExpired > 0) item { ConnectorAttention(state.connectorsExpired) }
                if (!catalog && onContinue != null) item {
                    PageHeading(appString(R.string.settings_i_need_to_know_you))
                    SettingsEyebrow(appString(R.string.settings_on_this_android_device))
                    DeviceDataControls(vm, state)
                    HorizontalDivider(color = Border, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (catalog) StudyField(
                            search, { search = it }, appString(R.string.settings_search_apps), Modifier.testTag("connections.search"),
                            leadingIcon = { Icon(ImpoIcons.Search, null, tint = QuietIcon) },
                        ) else if (state.connectorsLoaded) Text(
                            appString(R.string.settings_connect_an_account_and_ask), style = MaterialTheme.typography.bodyMedium, color = Muted,
                        )
                        if (state.connectorCatalogUnavailable) FormNote(appString(R.string.settings_the_app_catalog_is_temporarily))
                        if (!catalog && state.customConnectorsAvailable) SecondaryCapsule(appString(R.string.settings_add_custom_connector), { customEditor = true })
                        ErrorNotice(state.errors["connectors"], refresh)
                        ErrorNotice(state.errors["connectorsSave"])
                    }
                }
                if (catalog) {
                    if (rows.isEmpty() && state.connectorsLoaded && !busy) item {
                        EmptyApps(search.trim())
                    }
                    connectorRows(rows, open)
                } else {
                    connectorRows(active, open)
                    if (suggested.isNotEmpty()) item { ConnectorSectionTitle(appString(R.string.connector_suggested)) }
                    connectorRows(suggested, open)
                    if (state.connectorsLoaded) item {
                        val count = state.connectors.size
                        SecondaryCapsule(
                            appQuantity(R.plurals.connector_browse_all, count, count),
                            { catalog = true }, Modifier.padding(top = 12.dp).testTag("connection.apps.browse"), icon = ImpoIcons.Search,
                        )
                    }
                }
            }
            if (onContinue != null && !catalog) Column(
                Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrimaryCapsule(
                    appString(if ("profile" in state.busy) R.string.common_saving else R.string.common_continue),
                    onContinue, Modifier.testTag("onboarding.finish"), enabled = "profile" !in state.busy,
                )
                FormNote(appString(R.string.settings_choose_what_to_share_all))
            }
        }
    }
    if (customEditor && (toolkit == null || selected?.isCustom == true)) {
        CustomConnectorDialog(initial = selected, state = state, vm = vm, dismiss = { customEditor = false }, browse = { openWeb(context, it) })
    }
}

@Composable private fun ConnectorSectionTitle(title: String) {
    Box(Modifier.padding(top = 16.dp, bottom = 6.dp)) { SettingsEyebrow(title) }
}

@Composable private fun ConnectorAttention(count: Int) {
    val colors = LocalImpoColors.current
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).background(colors.destructive, RoundedCornerShape(12.dp))
        .padding(horizontal = 14.dp, vertical = 10.dp).semantics(mergeDescendants = true) {}.testTag("connections.reconnect.notice"),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(reconnectNotice(count), color = colors.onDestructive, style = MaterialTheme.typography.titleSmall)
        Text(appString(R.string.connections_your_agent_cant_use_them), color = colors.onDestructive, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable private fun EmptyApps(query: String) {
    EmptyState(
        if (query.isEmpty()) appString(R.string.settings_no_apps_available_yet) else appString(R.string.settings_no_apps_match_1_s, query),
        appString(if (query.isEmpty()) R.string.settings_the_service_directory_is_empty else R.string.settings_try_another_app_name),
        icon = ImpoIcons.Link,
    )
}

private fun LazyListScope.connectorRows(connectors: List<Connector>, open: (Connector) -> Unit) {
    itemsIndexed(connectors, key = { _, connector -> connector.toolkit }) { index, connector ->
        val top = if (index == 0) 22.dp else 0.dp
        val bottom = if (index == connectors.lastIndex) 22.dp else 0.dp
        val shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
        Column(Modifier.fillMaxWidth().clip(shape).background(LocalImpoColors.current.card)) {
            if (index > 0) HorizontalDivider(color = Border, modifier = Modifier.padding(start = 62.dp))
            Row(
                Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(role = Role.Button) { open(connector) }
                    .padding(horizontal = 16.dp, vertical = 8.dp).testTag("connector.${connector.toolkit}"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ConnectorLogo(connector, 34)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(connector.name, style = MaterialTheme.typography.titleMedium, color = Ink)
                    val description = connector.description?.takeIf { it.isNotBlank() && connector.status == "disconnected" }
                    Text(description ?: connectorStatus(connector), style = MaterialTheme.typography.labelMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = if (connector.status == "connected") Forest else Muted)
                    ConnectorAuthor(connector)
                }
                if (connector.status == "connected") Icon(ImpoIcons.CircleCheck, null, Modifier.size(18.dp), tint = LocalImpoColors.current.success)
                Icon(ImpoIcons.ChevronRight, null, Modifier.size(14.dp), tint = QuietIcon)
            }
        }
    }
}

@Composable private fun ConnectorAuthor(connector: Connector) {
    connector.author?.takeIf { it.isFamily }?.let { author ->
        FormNote(appString(R.string.connector_connected_by, author.displayName))
    }
}

@Composable private fun ConnectorDetail(
    vm: AppViewModel, state: AppState, connector: Connector?, busy: Boolean,
    refresh: () -> Unit, editCustom: () -> Unit, authorize: (String) -> Unit,
) {
    var confirming by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().frostedScrollEdges().verticalScroll(rememberScrollState()).padding(22.dp).testTag("connections.detail"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        state.spaceName?.let { FamilySpaceNote(state) { FamilyText.connectionsNote } }
        ErrorNotice(state.errors["connectors"], refresh)
        ErrorNotice(state.errors["connectorsSave"])
        if (connector == null) {
            if (!busy && state.errors["connectors"] == null) {
                if (state.connectorsLoaded) FormNote(appString(R.string.connector_app_unavailable))
                SecondaryCapsule(appString(R.string.common_refresh), refresh)
            }
        } else {
            val canManage = state.groupPermissions.managesItem(connector.author)
            FormSection {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ConnectorLogo(connector, 46)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(connectorStatus(connector, showEmail = canManage), color = if (connector.status == "connected") Forest else Muted,
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("connection.${connector.toolkit}.status"))
                        ConnectorAuthor(connector)
                    }
                }
                connector.description?.takeIf(String::isNotBlank)?.let { FormNote(it) }
                if (connector.isCustom) {
                    SecondaryCapsule(appString(R.string.settings_manage), editCustom, enabled = !busy)
                } else {
                    if (connector.status != "connected" && (connector.status == "disconnected" || canManage)) {
                        val action = when (connector.status) {
                            "expired" -> R.string.settings_reconnect
                            else -> R.string.settings_connect
                        }
                        PrimaryCapsule(appString(action), { vm.connect(connector.toolkit, browse = authorize) },
                            Modifier.testTag("connection.${connector.toolkit}"), enabled = !busy)
                    }
                    SecondaryCapsule(appString(R.string.common_refresh), refresh, Modifier.testTag("connection.${connector.toolkit}.refresh"), enabled = !busy)
                    if (canManage && connector.status in setOf("connected", "pending", "expired")) {
                        TextButton(onClick = { confirming = true }, enabled = !busy, modifier = Modifier.testTag("connection.${connector.toolkit}.disconnect")) {
                            Text(appString(R.string.settings_disconnect), color = LocalImpoColors.current.destructive)
                        }
                    }
                    FormNote(appString(R.string.settings_authorize_in_the_secure_browser, connector.name))
                }
            }
            if (confirming && canManage) AlertDialog(
                onDismissRequest = { confirming = false },
                title = { Text(appString(R.string.settings_disconnect_1_s_question, connector.name)) },
                text = { Text(appString(R.string.settings_your_agent_will_no_longer)) },
                confirmButton = {
                    TextButton(onClick = {
                        confirming = false
                        vm.disconnect(connector.toolkit)
                    }, enabled = !busy) { Text(appString(R.string.settings_disconnect)) }
                },
                dismissButton = { TextButton(onClick = { confirming = false }) { Text(appString(R.string.common_cancel)) } },
            )
        }
    }
}
