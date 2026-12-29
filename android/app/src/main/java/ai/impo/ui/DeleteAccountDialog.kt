package ai.impo.ui

import ai.impo.userText
import ai.impo.appString
import ai.impo.title
import ai.impo.text
import androidx.compose.ui.res.stringResource
import ai.impo.R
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.impo.client.AccountDeletionChallenge
import ai.impo.client.ApiException
import ai.impo.client.OwnerContext
import ai.impo.data.UserSettings
import ai.impo.data.AppViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun deletionSubscriptionLines(plan: UserSettings, loaded: Boolean): List<Int> = when {
    !loaded -> listOf(R.string.delete_account_subscription_unknown)
    !plan.planPro -> emptyList()
    else -> deletionStores(plan).map {
        when (it) {
            PlanStore.APPLE -> R.string.delete_account_subscription_apple
            PlanStore.GOOGLE -> R.string.delete_account_subscription_google
            PlanStore.WEB -> R.string.delete_account_subscription_website
        }
    }.ifEmpty { listOf(R.string.delete_account_subscription_unknown) }
}

@Composable fun DeleteAccountDialog(vm: AppViewModel, openFamily: ((OwnerContext) -> Unit)? = null, dismiss: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val listed = if (state.contextsRead) state.contexts else state.contexts.ifEmpty { state.kept.contexts }
    val owned = listed.firstOrNull { it.isFamilyOwner }
        ?: state.family?.takeIf { it.isFamilyOwner }?.let { OwnerContext(it.id, "family", it.name, "owner") }
    val plan = personalPlanProfile(state.profile, state.activeFamily != null, state.billing.plan)
    val planLoaded = state.billing.plan != null || state.activeFamily == null && state.profileLoaded
    LaunchedEffect(state.account?.requestScope) { vm.refreshContexts(); vm.openPlan() }
    val scope = rememberCoroutineScope()
    var challenge by remember { mutableStateOf<AccountDeletionChallenge?>(null) }
    var confirmation by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // Study confirmation: a paper card with the consequence, one solid destructive action and an adjacent Cancel.
    Dialog(onDismissRequest = { if (!busy) dismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(horizontal = 22.dp).fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = LocalImpoColors.current.card,
            border = BorderStroke(1.dp, Border), shadowElevation = 6.dp) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 26.dp, vertical = 26.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(ImpoIcons.Trash2, null, Modifier.size(32.dp), tint = LocalImpoColors.current.iconStrong)
                Text(if (challenge == null) stringResource(R.string.delete_account_dialog_delete_your_account_question) else stringResource(R.string.delete_account_dialog_one_final_confirmation), style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() })
                Text(stringResource(R.string.delete_account_dialog_this_permanently_deletes_your_chats),
                    color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
                Text(stringResource(R.string.delete_account_dialog_you_will_be_signed_out),
                    color = Muted, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
                val warnings = deletionSubscriptionLines(plan, planLoaded)
                if (warnings.isNotEmpty()) {
                    Text(warnings.map { stringResource(it) }.joinToString("\n\n"), color = Muted, modifier = Modifier.testTag("account-deletion.subscription"))
                    val managed = (if (planLoaded) deletionStores(plan) else emptyList()).filter { it != PlanStore.WEB }
                    managed.forEach { store ->
                        TextButton({ openWeb(context, if (store == PlanStore.GOOGLE) GOOGLE_MANAGE_URL else APPLE_MANAGE_URL) }) {
                            Text(stringResource(if (managed.size == 1) R.string.pro_plan_manage_subscription else if (store == PlanStore.GOOGLE) R.string.pro_plan_manage_google_play else R.string.pro_plan_manage_app_store))
                        }
                    }
                }
                if (challenge != null) {
                    Text(stringResource(R.string.delete_account_dialog_type_delete_to_confirm), style = MaterialTheme.typography.titleLarge)
                    VaultTextField(confirmation, { confirmation = it }, Modifier.testTag("account-deletion.confirmation"), !busy, "DELETE",
                        androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Characters, autoCorrectEnabled = false))
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                if (owned != null) {
                    Text(stringResource(R.string.parity_delete_group_owner, owned.name))
                    if (openFamily != null) SecondaryCapsule(stringResource(R.string.delete_account_dialog_open_group_settings),
                        { dismiss(); openFamily(owned) }, Modifier.testTag("account-deletion.family"))
                }
                val proceed = {
                    busy = true; error = null
                    scope.launch {
                        try {
                            val ready = challenge
                            if (ready == null) challenge = vm.prepareAccountDeletion()
                            else { vm.deleteAccount(ready, confirmation); dismiss() }
                        } catch (e: CancellationException) { throw e }
                          catch (e: Exception) {
                            if (e is ApiException && e.code == "family_owner") vm.refreshContexts()
                            error = e.userText(appString(R.string.delete_account_dialog_couldnt_confirm_account_deletion_check))
                            if (e is ApiException && e.statusCode == 409) { challenge = null; confirmation = "" }
                        } finally { busy = false }
                    }
                    Unit
                }
                // As iOS: the first step is the primary forest action; only the final one is destructive.
                if (challenge == null) PrimaryCapsule(if (busy) stringResource(R.string.delete_account_dialog_please_wait) else stringResource(R.string.common_continue), proceed, Modifier.testTag("account-deletion.continue"), enabled = !busy && owned == null)
                else DestructiveCapsule(if (busy) stringResource(R.string.delete_account_dialog_please_wait) else stringResource(R.string.delete_account_dialog_permanently_delete_account), proceed, Modifier.testTag("account-deletion.delete"),
                    enabled = !busy && owned == null && confirmation == "DELETE")
                QuietCapsule(stringResource(R.string.common_cancel), dismiss, enabled = !busy)
            }
        }
    }
}

@Composable fun AccountDeletionStatusDialog(vm: AppViewModel) {
    val saved by vm.deletionReceipt.collectAsStateWithLifecycle()
    val cleanupError by vm.deletionCleanupError.collectAsStateWithLifecycle()
    val receipt = saved ?: return
    val requestId = receipt.receipt.requestId
    val dismiss = { vm.dismissDeletionReceipt(requestId) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var status by remember(requestId) { mutableStateOf(receipt.receipt.status) }
    var busy by remember(requestId) { mutableStateOf(false) }
    var error by remember(requestId) { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(if (status == "deleted") appString(R.string.delete_account_dialog_your_account_is_deleted) else appString(R.string.delete_account_dialog_your_account_is_closed)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(if (status == "deleted") appString(R.string.delete_account_dialog_your_account_and_its_cloud)
                 else appString(R.string.delete_account_dialog_you_have_been_signed_out))
            if (receipt.receipt.appleManualRevocationRequired) Text(appString(R.string.delete_account_dialog_apple_authorization_could_not_be))
            cleanupError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = { openWeb(context, "https://impo.ai/privacy/#delete") }) { Text(appString(R.string.delete_account_dialog_privacy_and_retention_details)) }
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try { status = vm.checkAccountDeletion(requestId); error = null }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = appString(R.string.delete_account_dialog_couldnt_check_the_status_your) }
                    finally { busy = false }
                }
            }) { Text(if (busy) appString(R.string.delete_account_dialog_checking) else appString(R.string.delete_account_dialog_check_deletion_status)) }
        } },
        confirmButton = { TextButton(onClick = dismiss) { Text(appString(R.string.common_done)) } })
}
