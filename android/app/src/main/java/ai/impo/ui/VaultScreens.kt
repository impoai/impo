package ai.impo.ui

import ai.impo.userText
import ai.impo.appString
import ai.impo.FamilyText
import ai.impo.displayName
import ai.impo.title
import ai.impo.label
import androidx.compose.ui.res.stringResource
import ai.impo.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import ai.impo.client.VaultLoginDetail
import ai.impo.client.VaultLoginDraft
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import java.util.UUID

private val vaultSubtitle get() = appString(R.string.vault_your_agent_signs_in_to)

/** Saved logins (contracts/vault.md), Settings → Saved logins: the list carries no passwords. */
@Composable fun SavedLoginsTab(vm: AppViewModel, state: AppState, go: (String) -> Unit) {
    ShowsResource(vm, state.account?.contextScope, "vault")
    val loading = "vault" in state.busy
    val failure = state.errors["vault"]
    var deleting by remember(state.account?.contextScope) { mutableStateOf<ai.impo.client.VaultLogin?>(null) }
    deleting?.let { login ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(stringResource(R.string.vault_delete_this_login_question)) },
            text = { Text(stringResource(R.string.vault_agent_cant_sign_in_with_it)) },
            confirmButton = { TextButton({ deleting = null; vm.deleteVaultLogin(login.id) {} }, Modifier.testTag("vault.delete.confirm")) {
                Text(stringResource(R.string.vault_delete_login), color = MaterialTheme.colorScheme.error)
            } },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.common_cancel)) } })
    }
    LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("vault.list"), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // iOS SavedLoginsView: the line, the rows (or a quiet "No saved logins"), then Add login under them.
        item { Text(vaultSubtitle, color = Muted, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(bottom = 8.dp)) }
        if (state.spaceName != null) item { FamilySpaceNote(state, Modifier.padding(bottom = 8.dp)) { ai.impo.FamilyText.loginsNote } }
        if (failure != null) item { LoadFailureCard(failure) { vm.refreshVault() } }
        if (!state.vaultLoaded && loading) items(2) { Box(Modifier.padding(vertical = 8.dp)) { SkeletonCard() } }
        else if (state.vaultLoaded && state.vaultLogins.isEmpty() && failure == null) item {
            Text(stringResource(R.string.vault_no_saved_logins), color = Muted, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 12.dp).testTag("vault.empty"))
        }
        items(state.vaultLogins, key = { it.id }) { login ->
            val permissions = state.groupPermissions
            val byline = login.author?.takeIf { it.isFamily }?.let { stringResource(R.string.vault_saved_by, it.displayName) }
            val detail = listOfNotNull(login.username, login.websites.firstOrNull(), byline).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { null }
            if (permissions.editsOwnItem(login.author)) StudyRow(login.name, detail, ImpoIcons.Lock, Modifier.testTag("vault.${login.id}")) { go("vault/${login.id}") }
            else StudyRow(login.name, detail, ImpoIcons.Lock, Modifier.testTag("vault.${login.id}"), end = {
                if (permissions.managesItem(login.author)) IconButton({ deleting = login }, Modifier.size(44.dp).testTag("vault.${login.id}.delete"),
                    enabled = "vaultSave" !in state.busy) { Icon(ImpoIcons.Trash2, stringResource(R.string.vault_delete_login), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error) }
            })
        }
        state.errors["vaultSave"]?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium) } }
        item { PrimaryCapsule(stringResource(R.string.vault_add_login), { go("vault/new") }, Modifier.padding(top = 8.dp).testTag("vault.new"), icon = ImpoIcons.Plus) }
    }
}

/**
 * Add or edit one login. The password lives only in this screen's memory: it is not saved
 * in instance state, the view model's state or logs, and is dropped when the screen closes.
 */
@Composable fun VaultLoginEditor(vm: AppViewModel, state: AppState, id: String, back: () -> Unit) {
    val owner = state.account?.contextScope
    val creating = id == "new"
    var draft by remember(id, owner) { mutableStateOf(VaultLoginDraft()) }
    var saved by remember(id, owner) { mutableStateOf<VaultLoginDetail?>(null) }
    var loadError by remember(id, owner) { mutableStateOf<String?>(null) }
    var reveal by remember(id, owner) { mutableStateOf(false) }
    var deleting by remember(id, owner) { mutableStateOf(false) }
    val newId = remember(id, owner) { UUID.randomUUID().toString() }
    var attempt by remember(id, owner) { mutableIntStateOf(0) }
    val saving = "vaultSave" in state.busy
    val ready = creating || saved != null
    val editable = ready && !saving
    LaunchedEffect(id, owner, attempt) {
        vm.dismissError("vaultSave")
        if (creating) return@LaunchedEffect
        loadError = null
        runCatching { vm.vaultLogin(id) }
            .onSuccess { saved = it; draft = VaultLoginDraft.from(it) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; loadError = it.userText(appString(R.string.vault_couldnt_load_this_login)) }
    }
    BackHandler(enabled = saving) { /* Keep the submitted command attached until the response arrives. */ }
    Column(Modifier.fillMaxSize()) {
        // iOS SavedLoginEditor: the title in the bar with Save at its end, and the fields as a grouped Form.
        PageHeader(if (creating) stringResource(R.string.vault_add_login) else stringResource(R.string.vault_edit_login), back = { if (deleting) deleting = false else if (!saving) back() }) {
            if (!deleting) TextButton(onClick = { vm.saveVaultLogin(saved?.id, newId, draft, saved?.password, back) }, enabled = editable && draft.valid,
                modifier = Modifier.testTag("vault.save"), colors = ButtonDefaults.textButtonColors(contentColor = Forest)) {
                Text(if (saving) stringResource(R.string.common_saving) else stringResource(R.string.common_save), style = MaterialTheme.typography.labelLarge)
            }
        }
        if (deleting && saved != null) {
            BackHandler { deleting = false }
            Column(Modifier.weight(1f).frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 56.dp)) {
                DestructiveConfirmation(ImpoIcons.Trash2, stringResource(R.string.vault_delete_this_login_question), stringResource(R.string.vault_your_agent_can_no_longer, saved!!.name),
                    stringResource(R.string.vault_delete_login), saving, onConfirm = { vm.deleteVaultLogin(id) { deleting = false; back() } }, onCancel = { deleting = false },
                    confirmTag = "vault.confirmDelete", error = state.errors["vaultSave"])
            }
            return@Column
        }
        Column(Modifier.weight(1f).frostedScrollEdges().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            ErrorNotice(loadError) { attempt++ }
            ErrorNotice(state.errors["vaultSave"])
            if (!ready && loadError == null) ImpoLoadingIndicator()
            FormSection {
                FormField(draft.name, { draft = draft.copy(name = it) }, stringResource(R.string.vault_name), Modifier.testTag("vault.name"), enabled = editable)
                FormDivider()
                FormField(draft.username, { draft = draft.copy(username = it) }, stringResource(R.string.vault_username), Modifier.testTag("vault.username"), enabled = editable,
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false))
                FormDivider()
                FormField(draft.password, { draft = draft.copy(password = it) }, stringResource(R.string.common_password), Modifier.testTag("vault.password"), enabled = editable,
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    transformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation()) {
                    IconButton(onClick = { reveal = !reveal }, enabled = editable) {
                        Icon(if (reveal) ImpoIcons.EyeOff else ImpoIcons.Eye, if (reveal) stringResource(R.string.vault_hide_password) else stringResource(R.string.vault_show_password), Modifier.size(20.dp), tint = Muted)
                    }
                }
            }
            FormSection(stringResource(R.string.vault_websites), stringResource(R.string.vault_your_agent_fills_this_login)) {
                draft.websites.forEachIndexed { index, site ->
                    if (index > 0) FormDivider()
                    FormField(site, { value -> draft = draft.copy(websites = draft.websites.toMutableList().also { it[index] = value }) }, "example.com",
                        Modifier.testTag("vault.website.$index"), enabled = editable, keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)) {
                        if (draft.websites.size > 1) IconButton(onClick = { draft = draft.copy(websites = draft.websites.filterIndexed { i, _ -> i != index }) }, enabled = editable) {
                            Icon(ImpoIcons.Trash2, stringResource(R.string.vault_remove_website), Modifier.size(16.dp), tint = Muted)
                        }
                    }
                }
                if (draft.websites.size < 10) {
                    FormDivider()
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(enabled = editable) { draft = draft.copy(websites = draft.websites + "") }.testTag("vault.addWebsite"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(ImpoIcons.Plus, null, Modifier.size(18.dp), tint = Forest)
                        Text(stringResource(R.string.vault_add_a_website), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = Forest)
                    }
                }
            }
            if (saved != null) FormSection {
                FormButton(stringResource(R.string.vault_delete_login), { deleting = true }, Modifier.testTag("vault.delete"), enabled = !saving, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** The study field without its label, so the password field can add Show/Hide. */
@Composable internal fun VaultTextField(value: String, change: (String) -> Unit, modifier: Modifier, enabled: Boolean, placeholder: String?,
    keyboard: KeyboardOptions = KeyboardOptions.Default, transformation: VisualTransformation = VisualTransformation.None, trailing: (@Composable () -> Unit)? = null) {
    OutlinedTextField(value, change, modifier.fillMaxWidth(), enabled = enabled, singleLine = true, keyboardOptions = keyboard, visualTransformation = transformation,
        placeholder = placeholder?.let { { Text(it, color = Muted) } }, trailingIcon = trailing, shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = RaisedPaper, unfocusedContainerColor = RaisedPaper, disabledContainerColor = RaisedPaper,
            errorContainerColor = RaisedPaper, unfocusedBorderColor = Border, focusedBorderColor = Forest))
}
