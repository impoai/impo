package ai.impo.ui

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

private const val vaultSubtitle = "Your agent signs in to websites with these. It never sees your passwords."

/** Saved logins (contracts/vault.md), Settings → Saved logins: the list carries no passwords. */
@Composable fun SavedLoginsTab(vm: AppViewModel, state: AppState, go: (String) -> Unit) {
    ShowsResource(vm, state.account?.contextScope, "vault")
    val loading = "vault" in state.busy
    val failure = state.errors["vault"]
    LazyColumn(Modifier.frostedScrollEdges().fillMaxSize().testTag("vault.list"), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // iOS SavedLoginsView: the line, the rows (or a quiet "No saved logins"), then Add login under them.
        item { Text(vaultSubtitle, color = Muted, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(bottom = 8.dp)) }
        if (state.spaceName != null) item { FamilySpaceNote(state, Modifier.padding(bottom = 8.dp)) { ai.impo.client.FamilyText.loginsNote(it) } }
        if (failure != null) item { LoadFailureCard(failure) { vm.refreshVault() } }
        if (!state.vaultLoaded && loading) items(2) { Box(Modifier.padding(vertical = 8.dp)) { SkeletonCard() } }
        else if (state.vaultLoaded && state.vaultLogins.isEmpty() && failure == null) item {
            Text("No saved logins", color = Muted, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 12.dp).testTag("vault.empty"))
        }
        items(state.vaultLogins, key = { it.id }) { login ->
            StudyRow(login.name, listOf(login.username, login.websites.firstOrNull().orEmpty()).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { null },
                ImpoIcons.Lock, Modifier.testTag("vault.${login.id}")) { go("vault/${login.id}") }
        }
        item { PrimaryCapsule("Add login", { go("vault/new") }, Modifier.padding(top = 8.dp).testTag("vault.new"), icon = ImpoIcons.Plus) }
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
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; loadError = it.message ?: "Couldn't load this login." }
    }
    BackHandler(enabled = saving) { /* Keep the submitted command attached until the response arrives. */ }
    Column(Modifier.fillMaxSize()) {
        // iOS SavedLoginEditor: the title in the bar with Save at its end, and the fields as a grouped Form.
        PageHeader(if (creating) "Add login" else "Edit login", back = { if (deleting) deleting = false else if (!saving) back() }) {
            if (!deleting) TextButton(onClick = { vm.saveVaultLogin(saved?.id, newId, draft, saved?.password, back) }, enabled = editable && draft.valid,
                modifier = Modifier.testTag("vault.save"), colors = ButtonDefaults.textButtonColors(contentColor = Forest)) {
                Text(if (saving) "Saving…" else "Save", style = MaterialTheme.typography.labelLarge)
            }
        }
        if (deleting && saved != null) {
            BackHandler { deleting = false }
            Column(Modifier.weight(1f).frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 56.dp)) {
                DestructiveConfirmation(ImpoIcons.Trash2, "Delete this login?", "Your agent can no longer sign in to ${saved!!.name} with it. The website account is not changed.",
                    "Delete login", saving, onConfirm = { vm.deleteVaultLogin(id) { deleting = false; back() } }, onCancel = { deleting = false },
                    confirmTag = "vault.confirmDelete", error = state.errors["vaultSave"])
            }
            return@Column
        }
        Column(Modifier.weight(1f).frostedScrollEdges().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            ErrorNotice(loadError) { attempt++ }
            ErrorNotice(state.errors["vaultSave"])
            if (!ready && loadError == null) ImpoLoadingIndicator()
            FormSection {
                FormField(draft.name, { draft = draft.copy(name = it) }, "Name", Modifier.testTag("vault.name"), enabled = editable)
                FormDivider()
                FormField(draft.username, { draft = draft.copy(username = it) }, "Username", Modifier.testTag("vault.username"), enabled = editable,
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false))
                FormDivider()
                FormField(draft.password, { draft = draft.copy(password = it) }, "Password", Modifier.testTag("vault.password"), enabled = editable,
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    transformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation()) {
                    IconButton(onClick = { reveal = !reveal }, enabled = editable) {
                        Icon(if (reveal) ImpoIcons.EyeOff else ImpoIcons.Eye, if (reveal) "Hide password" else "Show password", Modifier.size(20.dp), tint = Muted)
                    }
                }
            }
            FormSection("Websites", "Your agent fills this login only on these websites and their subdomains.") {
                draft.websites.forEachIndexed { index, site ->
                    if (index > 0) FormDivider()
                    FormField(site, { value -> draft = draft.copy(websites = draft.websites.toMutableList().also { it[index] = value }) }, "example.com",
                        Modifier.testTag("vault.website.$index"), enabled = editable, keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)) {
                        if (draft.websites.size > 1) IconButton(onClick = { draft = draft.copy(websites = draft.websites.filterIndexed { i, _ -> i != index }) }, enabled = editable) {
                            Icon(ImpoIcons.Trash2, "Remove website", Modifier.size(16.dp), tint = Muted)
                        }
                    }
                }
                if (draft.websites.size < 10) {
                    FormDivider()
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(enabled = editable) { draft = draft.copy(websites = draft.websites + "") }.testTag("vault.addWebsite"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(ImpoIcons.Plus, null, Modifier.size(18.dp), tint = Forest)
                        Text("Add a website", style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = Forest)
                    }
                }
            }
            if (saved != null) FormSection {
                FormButton("Delete login", { deleting = true }, Modifier.testTag("vault.delete"), enabled = !saving, color = MaterialTheme.colorScheme.error)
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
