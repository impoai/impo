package ai.impo.ui

import ai.impo.client.Connector
import ai.impo.client.CustomConnectorDraft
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
    val busy = "connectors" in state.busy
    val modes = listOf("none" to "No authentication", "bearer" to "Bearer token", "headers" to "Custom headers", "oauth" to "OAuth")
    Dialog(onDismissRequest = { if (!busy) dismiss() }) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().heightIn(max = 720.dp).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (current == null) "Add custom connector" else "Manage connector", style = MaterialTheme.typography.titleLarge)
                Text("Impo connects to this remote MCP server to use its tools when you ask. Credentials stay on the Impo server.", style = MaterialTheme.typography.bodySmall)
                current?.let {
                    Text("${it.status} · ${it.toolCount ?: 0} tools")
                    it.testedAt?.let { tested -> Text("Last tested: $tested", style = MaterialTheme.typography.bodySmall) }
                    if (it.pendingEdit) Text("Changes are not active until the connection test succeeds.", style = MaterialTheme.typography.bodySmall)
                    ErrorNotice(it.error)
                }
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, enabled = !busy, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text(if (current == null) "HTTPS MCP endpoint URL" else "Replacement URL (optional)") }, placeholder = { Text(current?.url ?: "https://example.com/mcp") }, enabled = !busy, modifier = Modifier.fillMaxWidth(), singleLine = true)
                if (current != null) Text("Leave the endpoint blank to keep it. A new endpoint requires new credentials.", style = MaterialTheme.typography.bodySmall)
                Text("Authentication", style = MaterialTheme.typography.titleSmall)
                modes.forEach { (value, label) ->
                    Row {
                        RadioButton(selected = authType == value, onClick = { authType = value; bearer = ""; headers = listOf("" to "") }, enabled = !busy)
                        TextButton(onClick = { authType = value; bearer = ""; headers = listOf("" to "") }, enabled = !busy) { Text(label) }
                    }
                }
                if (authType == "bearer") OutlinedTextField(bearer, { bearer = it }, label = { Text(if (current == null) "Bearer token" else "Replacement token (optional)") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false), enabled = !busy, modifier = Modifier.fillMaxWidth(), singleLine = true)
                if (authType == "headers") {
                    if (!current?.headerNames.isNullOrEmpty()) Text("Configured: ${current?.headerNames?.joinToString()}. Leave blank to keep them, or replace the full set.", style = MaterialTheme.typography.bodySmall)
                    headers.forEachIndexed { index, header ->
                        OutlinedTextField(header.first, { value -> headers = headers.mapIndexed { i, row -> if (i == index) value to row.second else row } }, label = { Text("Header ${index + 1} name") }, enabled = !busy, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        OutlinedTextField(header.second, { value -> headers = headers.mapIndexed { i, row -> if (i == index) row.first to value else row } }, label = { Text("Header ${index + 1} value") }, enabled = !busy, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false), modifier = Modifier.fillMaxWidth(), singleLine = true)
                        if (headers.size > 1) TextButton(onClick = { headers = headers.filterIndexed { i, _ -> i != index } }, enabled = !busy) { Text("Remove header") }
                    }
                    TextButton(onClick = { headers = headers + ("" to "") }, enabled = !busy && headers.size < 16) { Text("Add header") }
                }
                if (authType == "oauth") Text("Sign in through the provider, then return here. The server verifies authorization.", style = MaterialTheme.typography.bodySmall)
                ErrorNotice(error ?: state.errors["connectors"])
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Button(onClick = {
                    val entries = headers.filter { it.first.isNotEmpty() || it.second.isNotEmpty() }.map { it.first.trim() to it.second }
                    if (entries.any { it.first.isBlank() || it.second.isEmpty() } || entries.map { it.first.lowercase() }.toSet().size != entries.size) {
                        error = "Each header needs a unique name and a value."
                    } else {
                        error = null
                        vm.saveCustomConnector(id, CustomConnectorDraft(UUID.randomUUID().toString(), name, authType, current?.revision,
                            url.takeIf { it.isNotBlank() }, bearer.takeIf { authType == "bearer" && it.isNotEmpty() }, entries.toMap().takeIf { authType == "headers" && it.isNotEmpty() }), browse)
                        bearer = ""; url = ""; headers = listOf("" to "")
                    }
                }, enabled = !busy && name.isNotBlank() && (current != null || url.isNotBlank()), modifier = Modifier.fillMaxWidth()) { Text(if (authType == "oauth") "Sign in and save" else "Test and save") }
                current?.let {
                    OutlinedButton(onClick = { vm.testCustomConnector(it) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Test saved connection") }
                    TextButton(onClick = { deleting = true }, enabled = !busy) { Text("Delete connection") }
                }
                TextButton(onClick = dismiss, enabled = !busy) { Text("Done") }
            }
        }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete this connection?") },
        text = { Text("Your agent will lose access. Revoke API keys or grants at the provider if needed.") },
        confirmButton = { TextButton(onClick = { deleting = false; current?.let { vm.deleteCustomConnector(it, dismiss) } }, enabled = !busy) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
}
