package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import ai.impo.client.ApiException
import ai.impo.client.requiredDisplayName
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun RequiredNameScreen(vm: AppViewModel, state: AppState, busy: Boolean = false, onSaved: () -> Unit = {}) {
    var name by rememberSaveable { mutableStateOf(state.account?.name.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val validName = requiredDisplayName(name)
    val agent = state.profile.agentName
    fun submit() {
        val value = validName ?: return
        if (saving || busy) return
        saving = true
        error = null
        scope.launch {
            try {
                vm.saveRequiredName(value)
                onSaved()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                error = (failure as? ApiException)?.serverMessage?.takeIf { it.isNotBlank() }
                    ?: appString(R.string.required_name_couldnt_save_your_name_please)
            } finally { saving = false }
        }
    }

    BackHandler { }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState())
            .wrapContentWidth().widthIn(max = 560.dp)
            .padding(horizontal = 24.dp, vertical = 32.dp).testTag("account.requiredName"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(appString(R.string.required_name_what_should_people_call_you_question), style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
        Text(appString(R.string.required_name_your_name_shows_to_the, agent),
            style = MaterialTheme.typography.bodyLarge, color = Muted)
        OutlinedTextField(name, { name = it; error = null },
            Modifier.fillMaxWidth().testTag("account.requiredName.field"), label = { Text(appString(R.string.required_name_name)) },
            singleLine = true, enabled = !saving && !busy,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }))
        if (name.isNotBlank() && validName == null) {
            StatusLine(if (name.trim().length > 100) appString(R.string.required_name_use_at_most_100_characters) else appString(R.string.required_name_remove_the_unsupported_character), attention = true)
        }
        error?.let { StatusLine(it, attention = true) }
        val action = when {
            saving -> R.string.common_saving
            busy -> R.string.required_name_continuing
            error != null -> R.string.common_try_again
            else -> R.string.common_continue
        }
        PrimaryCapsule(appString(action), ::submit, Modifier.testTag("account.requiredName.continue"),
            enabled = validName != null && !saving && !busy)
    }
}
