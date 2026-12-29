package ai.impo.ui

import ai.impo.interfaceList
import ai.impo.appQuantity
import ai.impo.appString
import ai.impo.interfaceLocale
import ai.impo.client.familyInstant
import androidx.compose.ui.res.stringResource
import ai.impo.R
import ai.impo.client.Connector
import ai.impo.client.CustomConnectorDraft
import ai.impo.client.SkippedTool
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import java.util.UUID

private const val SKIPPED_TOOL_NAMES = 5

private fun skippedToolsText(tools: List<SkippedTool>): String? {
    if (tools.isEmpty()) return null
    val names = interfaceList(tools.take(SKIPPED_TOOL_NAMES).map { it.name })
    return appQuantity(R.plurals.connector_tools_skipped, tools.size, tools.size, if (tools.size > SKIPPED_TOOL_NAMES) "$names…" else names)
}

/** Secret fields are memory-only: no rememberSaveable, preferences, or query cache. */
@Composable
fun CustomConnectorDialog(initial: Connector?, state: AppState, vm: AppViewModel, dismiss: () -> Unit, browse: (String) -> Unit) {
    val id = remember { initial?.id ?: UUID.randomUUID().toString() }
    val current = state.connectors.firstOrNull { it.id == id } ?: initial
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var url by remember { mutableStateOf("") }
    var authType by remember { mutableStateOf(initial?.authType ?: "none") }
    var bearer by remember { mutableStateOf("") }
    var headers by remember { mutableStateOf(listOf("" to "")) }
    var error by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    val busy = "connectorsSave" in state.busy
    val canManage = current?.let { state.groupPermissions.managesItem(it.author) } ?: true
    val locked = busy || !canManage
    val modes = listOf("none" to stringResource(R.string.custom_connector_dialog_no_authentication), "bearer" to stringResource(R.string.custom_connector_dialog_bearer_token), "headers" to stringResource(R.string.custom_connector_dialog_custom_headers), "oauth" to "OAuth")
    Dialog(onDismissRequest = { if (!busy) dismiss() }) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().heightIn(max = 720.dp).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (current == null) stringResource(R.string.custom_connector_dialog_add_custom_connector) else stringResource(R.string.custom_connector_dialog_manage_connector), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.custom_connector_dialog_impo_connects_to_this_remote), style = MaterialTheme.typography.bodySmall)
                current?.let {
                    Text("${connectorStatus(it, showEmail = false)} · ${appQuantity(R.plurals.connector_tool_count, it.toolCount ?: 0, it.toolCount ?: 0)}")
                    skippedToolsText(it.skippedTools)?.let { skipped -> Text(skipped, style = MaterialTheme.typography.bodySmall) }
                    familyInstant(it.testedAt)?.let { tested ->
                        val stamp = java.time.format.DateTimeFormatter.ofLocalizedDateTime(java.time.format.FormatStyle.MEDIUM, java.time.format.FormatStyle.SHORT)
                            .withLocale(interfaceLocale()).withZone(java.time.ZoneId.systemDefault()).format(tested)
                        Text(stringResource(R.string.custom_connector_dialog_last_tested_1_s, stamp), style = MaterialTheme.typography.bodySmall)
                    }
                    if (it.pendingEdit) Text(stringResource(R.string.custom_connector_dialog_changes_are_not_active_until), style = MaterialTheme.typography.bodySmall)
                    ErrorNotice(it.error)
                }
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.custom_connector_dialog_name)) }, enabled = !locked, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text(if (current == null) stringResource(R.string.custom_connector_dialog_https_mcp_endpoint_url) else stringResource(R.string.custom_connector_dialog_replacement_url_optional)) }, placeholder = { Text(current?.url ?: "https://example.com/mcp") }, enabled = !locked, modifier = Modifier.fillMaxWidth(), singleLine = true)
                if (current != null) Text(stringResource(R.string.custom_connector_dialog_leave_the_endpoint_blank_to), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.custom_connector_dialog_authentication), style = MaterialTheme.typography.titleSmall)
                modes.forEach { (value, label) ->
                    Row {
                        RadioButton(selected = authType == value, onClick = { authType = value; bearer = ""; headers = listOf("" to "") }, enabled = !locked)
                        TextButton(onClick = { authType = value; bearer = ""; headers = listOf("" to "") }, enabled = !locked) { Text(label) }
                    }
                }
                if (authType == "bearer") OutlinedTextField(bearer, { bearer = it }, label = { Text(if (current == null) stringResource(R.string.custom_connector_dialog_bearer_token) else stringResource(R.string.custom_connector_dialog_replacement_token_optional)) }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false), enabled = !locked, modifier = Modifier.fillMaxWidth(), singleLine = true)
                if (authType == "headers") {
                    if (!current?.headerNames.isNullOrEmpty()) Text(stringResource(R.string.custom_connector_dialog_configured_1_s_leave_blank, current?.headerNames?.let { names -> interfaceList(names) } ?: ""), style = MaterialTheme.typography.bodySmall)
                    headers.forEachIndexed { index, header ->
                        OutlinedTextField(header.first, { value -> headers = headers.mapIndexed { i, row -> if (i == index) value to row.second else row } }, label = { Text(stringResource(R.string.custom_connector_dialog_header_1_s_name, index + 1)) }, enabled = !locked, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        OutlinedTextField(header.second, { value -> headers = headers.mapIndexed { i, row -> if (i == index) row.first to value else row } }, label = { Text(stringResource(R.string.custom_connector_dialog_header_1_s_value, index + 1)) }, enabled = !locked, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false), modifier = Modifier.fillMaxWidth(), singleLine = true)
                        if (headers.size > 1) TextButton(onClick = { headers = headers.filterIndexed { i, _ -> i != index } }, enabled = !locked) { Text(stringResource(R.string.custom_connector_dialog_remove_header)) }
                    }
                    TextButton(onClick = { headers = headers + ("" to "") }, enabled = !locked && headers.size < 16) { Text(stringResource(R.string.custom_connector_dialog_add_header)) }
                }
                if (authType == "oauth") Text(stringResource(R.string.custom_connector_dialog_sign_in_through_the_provider), style = MaterialTheme.typography.bodySmall)
                ErrorNotice(error ?: state.errors["connectorsSave"])
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (canManage) Button(onClick = {
                    val entries = headers.filter { it.first.isNotEmpty() || it.second.isNotEmpty() }.map { it.first.trim() to it.second }
                    if (entries.any { it.first.isBlank() || it.second.isEmpty() } || entries.map { it.first.lowercase() }.toSet().size != entries.size) {
                        error = appString(R.string.custom_connector_dialog_each_header_needs_a_unique)
                    } else {
                        error = null
                        vm.saveCustomConnector(id, CustomConnectorDraft(UUID.randomUUID().toString(), name, authType, current?.revision,
                            url.takeIf { it.isNotBlank() }, bearer.takeIf { authType == "bearer" && it.isNotEmpty() }, entries.toMap().takeIf { authType == "headers" && it.isNotEmpty() }), browse)
                        bearer = ""; url = ""; headers = listOf("" to "")
                    }
                }, enabled = !locked && name.isNotBlank() && (current != null || url.isNotBlank()), modifier = Modifier.fillMaxWidth()) { Text(if (authType == "oauth") stringResource(R.string.custom_connector_dialog_sign_in_and_save) else stringResource(R.string.custom_connector_dialog_test_and_save)) }
                current?.takeIf { canManage }?.let {
                    OutlinedButton(onClick = { vm.testCustomConnector(it) }, enabled = !locked, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.custom_connector_dialog_test_saved_connection)) }
                    TextButton(onClick = { deleting = true }, enabled = !locked) { Text(stringResource(R.string.custom_connector_dialog_delete_connection)) }
                }
                TextButton(onClick = dismiss, enabled = !busy) { Text(stringResource(R.string.common_done)) }
            }
        }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text(stringResource(R.string.custom_connector_dialog_delete_this_connection_question)) },
        text = { Text(stringResource(R.string.custom_connector_dialog_your_agent_will_lose_access)) },
        confirmButton = { TextButton(onClick = { deleting = false; current?.let { vm.deleteCustomConnector(it, dismiss) } }, enabled = !locked) { Text(stringResource(R.string.common_delete)) } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.common_cancel)) } })
}
