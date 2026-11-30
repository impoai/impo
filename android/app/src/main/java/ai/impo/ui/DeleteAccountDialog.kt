package ai.impo.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.impo.client.AccountDeletionChallenge
import ai.impo.client.ApiException
import ai.impo.data.AppViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable fun DeleteAccountDialog(vm: AppViewModel, openFamily: (() -> Unit)? = null, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var challenge by remember { mutableStateOf<AccountDeletionChallenge?>(null) }
    var confirmation by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // A Family owner dissolves the Family first (contracts/family.md, Account deletion).
    var familyOwner by remember { mutableStateOf(false) }
    // Study confirmation: a paper card with the consequence, one solid destructive action and an adjacent Cancel.
    Dialog(onDismissRequest = { if (!busy) dismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(horizontal = 22.dp).fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = LocalImpoColors.current.card,
            border = BorderStroke(1.dp, Border), shadowElevation = 6.dp) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 26.dp, vertical = 26.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(ImpoIcons.Trash2, null, Modifier.size(32.dp), tint = LocalImpoColors.current.iconStrong)
                Text(if (challenge == null) "Delete your account?" else "One final confirmation", style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() })
                Text("This permanently deletes your conversations, triggers, Moments posts, memories and Rewinds, including audio waiting to upload on this device. Your connected apps will be disconnected.",
                    color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
                Text("You will be signed out immediately. Cloud cleanup normally finishes within 24 hours. This cannot be undone. Data in your connected apps stays in those apps.",
                    color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
                // iOS: a "Type DELETE to confirm." heading over a field whose placeholder is DELETE.
                if (challenge != null) {
                    Text("Type DELETE to confirm.", style = MaterialTheme.typography.titleLarge)
                    VaultTextField(confirmation, { confirmation = it }, Modifier.testTag("account-deletion.confirmation"), !busy, "DELETE",
                        androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Characters, autoCorrectEnabled = false))
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                if (familyOwner && openFamily != null) SecondaryCapsule("Open Group settings", { dismiss(); openFamily() }, Modifier.testTag("account-deletion.family"))
                val proceed = {
                    busy = true; error = null
                    scope.launch {
                        try {
                            val ready = challenge
                            if (ready == null) challenge = vm.prepareAccountDeletion()
                            else { vm.deleteAccount(ready, confirmation); dismiss() }
                        } catch (e: CancellationException) { throw e }
                          catch (e: Exception) {
                            familyOwner = e is ApiException && e.code == "family_owner"
                            error = if (e is ApiException) e.message else "Couldn't confirm account deletion. Check your connection and try again."
                            if (e is ApiException && e.statusCode == 409) { challenge = null; confirmation = "" }
                        } finally { busy = false }
                    }
                    Unit
                }
                // As iOS: the first step is the primary forest action; only the final one is destructive.
                if (challenge == null) PrimaryCapsule(if (busy) "Please wait…" else "Continue", proceed, Modifier.testTag("account-deletion.continue"), enabled = !busy)
                else DestructiveCapsule(if (busy) "Please wait…" else "Permanently delete account", proceed, Modifier.testTag("account-deletion.delete"),
                    enabled = !busy && confirmation == "DELETE")
                QuietCapsule("Cancel", dismiss, enabled = !busy)
            }
        }
    }
}

@Composable fun AccountDeletionStatusDialog(vm: AppViewModel) {
    val saved by vm.deletionReceipt.collectAsStateWithLifecycle()
    val cleanupError by vm.deletionCleanupError.collectAsStateWithLifecycle()
    var dismissedId by rememberSaveable { mutableStateOf<String?>(null) }
    val receipt = saved ?: return
    if (dismissedId == receipt.receipt.requestId) return
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var status by remember(receipt.receipt.requestId) { mutableStateOf(receipt.receipt.status) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = { dismissedId = receipt.receipt.requestId },
        title = { Text(if (status == "deleted") "Your account is deleted." else "Your account is closed.") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(if (status == "deleted") "Your account and its cloud cleanup are complete."
                 else "You have been signed out. Your account data is unavailable, and cloud cleanup is running. It normally finishes within 24 hours; you can check here for confirmation.")
            if (receipt.receipt.appleManualRevocationRequired) Text("Apple authorization could not be removed automatically. Remove Impo under Sign in with Apple in your Apple Account settings. This does not delay your Impo account deletion.")
            cleanupError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = { openWeb(context, "https://impo.ai/privacy/#delete") }) { Text("Privacy and retention details") }
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try { status = vm.checkAccountDeletion(); error = null }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "Couldn't check the status. Your deletion request is still saved; try again when you are online." }
                    finally { busy = false }
                }
            }) { Text(if (busy) "Checking…" else "Check deletion status") }
        } },
        confirmButton = { TextButton(onClick = { dismissedId = receipt.receipt.requestId }) { Text("Done") } })
}
