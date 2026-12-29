package ai.impo.ui

import ai.impo.BuildConfig
import ai.impo.R
import ai.impo.appString
import ai.impo.data.ApkStage
import ai.impo.data.AppUpdates
import ai.impo.data.UpdatePolicy
import ai.impo.data.UpdateRow
import ai.impo.data.UpdateVersion
import ai.impo.data.keep
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal val appChannel: String get() =
    appString(if (BuildConfig.DISTRIBUTION == "play") R.string.updates_channel_play else R.string.updates_channel_apk)

@Composable
internal fun AppUpdateSettings(updates: AppUpdates) {
    val state by updates.page.collectAsState()
    val stage by updates.apkStage.collectAsState()
    val release = state.available
    val current = stage
    val row = if (!updates.downloadsApk) UpdatePolicy.row(release?.build, state.answered, state.checking, state.failed, 0, null, false, false)
        else UpdatePolicy.row(release?.build, state.answered, state.checking, state.failed, current?.release?.build ?: 0, current.keep(),
            (current as? ApkStage.Waiting)?.anyNetwork == true, current is ApkStage.Downloading)
    val version = release?.version ?: current?.release?.version.orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FormSection {
            Row(Modifier.fillMaxWidth().padding(vertical = 14.dp).testTag("updates.version"), verticalAlignment = Alignment.CenterVertically) {
                Text(appString(R.string.common_version), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = Muted, style = MaterialTheme.typography.bodyMedium)
                    Text(appChannel, color = Ink, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("updates.channel"))
                }
            }
            Text(when (row) {
                UpdateRow.CHECKING -> appString(R.string.updates_checking)
                UpdateRow.CHECK_FAILED -> appString(R.string.updates_check_failed)
                UpdateRow.CURRENT -> appString(R.string.updates_current)
                UpdateRow.AVAILABLE -> appString(R.string.updates_available_status, version)
                UpdateRow.WAITING_WIFI -> appString(R.string.updates_waiting_wifi, version)
                UpdateRow.DOWNLOADING -> appString(R.string.updates_downloading, version)
                UpdateRow.READY -> appString(R.string.updates_ready_status, version)
                UpdateRow.DOWNLOAD_FAILED -> appString(R.string.updates_download_failed)
            }, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.padding(bottom = 12.dp).testTag("updates.status"))
            val percent = (current as? ApkStage.Downloading)?.percent ?: 0
            if (row == UpdateRow.DOWNLOADING) {
                Row(Modifier.fillMaxWidth().padding(bottom = 16.dp).testTag("updates.progress"), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.weight(1f), color = Forest, trackColor = Border)
                    Text(java.text.NumberFormat.getPercentInstance().format(percent / 100.0), color = Muted, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                val offered = release ?: current?.release?.let { UpdateVersion(it.version, it.build, it) }
                val (label, action) = when (row) {
                    UpdateRow.AVAILABLE -> appString(R.string.common_update) to { offered?.let(updates::update) }
                    UpdateRow.WAITING_WIFI -> appString(R.string.updates_download_now) to { offered?.let(updates::download) }
                    UpdateRow.READY -> appString(R.string.updates_install) to { updates.install() }
                    UpdateRow.DOWNLOAD_FAILED -> appString(R.string.common_try_again) to { offered?.let(updates::download) }
                    else -> appString(R.string.updates_check) to { updates.checkNow() }
                }
                PrimaryCapsule(label, { action() }, Modifier.padding(bottom = if (row == UpdateRow.DOWNLOAD_FAILED) 8.dp else 16.dp).testTag("updates.action"),
                    enabled = row != UpdateRow.CHECKING)
                if (row == UpdateRow.DOWNLOAD_FAILED) {
                    SecondaryCapsule(appString(R.string.updates_download_browser), updates::openApkPage, Modifier.padding(bottom = 16.dp).testTag("updates.browser"))
                }
            }
        }
        FormSection(footer = appString(R.string.updates_footer)) {
            SettingsToggle(appString(R.string.updates_reminders), null, state.reminders, "updates.reminders", change = updates::reminders)
        }
    }
}

@Composable
internal fun AppUpdatePrompt(updates: AppUpdates, release: UpdateVersion?) {
    val offered = release ?: return
    if (updates.downloadsApk) {
        UpdateReadyBar(offered.version, onInstall = updates::install, onClose = { updates.later(offered) })
        return
    }
    AlertDialog(
        onDismissRequest = { updates.later(offered) },
        title = { Text(appString(R.string.app_update_available)) },
        text = { Text(appString(R.string.updates_prompt, offered.version, BuildConfig.VERSION_NAME)) },
        confirmButton = { TextButton(onClick = { updates.update(offered) }) { Text(appString(R.string.common_update)) } },
        dismissButton = { TextButton(onClick = { updates.later(offered) }) { Text(appString(R.string.common_later)) } },
    )
}

@Composable
private fun UpdateReadyBar(version: String, onInstall: () -> Unit, onClose: () -> Unit) {
    val colors = LocalImpoColors.current
    Surface(color = colors.raisedPaper, contentColor = colors.ink, shape = RoundedCornerShape(16.dp), shadowElevation = 3.dp,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp).testTag("update.ready")) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(appString(R.string.app_update_ready), style = MaterialTheme.typography.titleSmall)
                Text(appString(R.string.updates_ready_status, version), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            }
            TextButton(onClick = onInstall, modifier = Modifier.testTag("update.install")) {
                Text(appString(R.string.updates_install), color = colors.forest, style = MaterialTheme.typography.labelLarge)
            }
            IconButton(onClick = onClose, modifier = Modifier.testTag("update.close")) {
                Icon(ImpoIcons.X, appString(R.string.common_later), Modifier.size(18.dp), tint = colors.icon)
            }
        }
    }
}
