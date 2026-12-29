package ai.impo.ui

import androidx.compose.ui.res.stringResource
import ai.impo.R
import ai.impo.title
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.impo.data.AppViewModel
import kotlinx.coroutines.launch

/** iOS NotificationsTodayView's first section: one switch per category, and a row when this phone has notifications off. */
@Composable fun NotificationCategories(vm: AppViewModel, offNotice: (@Composable () -> Unit)? = null) {
    val push by vm.app.push.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { vm.app.push.refreshSettings(); vm.app.push.refresh() }
    Column {
        BusyLine(push.busy || (!push.loaded && push.error == null))
        FormSection(stringResource(R.string.notification_settings_notify_me_about), stringResource(R.string.notification_settings_these_preferences_sync_across_your)) {
            val familyVisible by vm.state.collectAsStateWithLifecycle().let { state -> remember { derivedStateOf { state.value.familyVisible } } }
            // Family invites and joins (contracts/family.md, Notifications) only for an account that sees Family.
            val categories = settingsNotificationCategories(familyVisible)
            categories.forEachIndexed { index, (category, title) ->
                if (index > 0) FormDivider()
                FormToggle(title, push.preferences.enabled(category), "notifications.$category", enabled = push.loaded && !push.busy) { vm.app.push.set(category, it) }
            }
            if (offNotice != null) { FormDivider(); offNotice() }
            if (push.error != null) {
                FormDivider()
                ErrorNotice(push.error, { scope.launch { vm.app.push.refresh(); vm.app.push.refreshSettings() } })
            }
        }
    }
}
