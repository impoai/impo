package ai.impo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import ai.impo.client.DeviceRecovery
import ai.impo.client.DeviceRecoveryState

/** Sits under the reply whose device read timed out. Only pending and running requests are listed. */
@Composable internal fun DeviceRecoveryLine(
    recovery: DeviceRecovery, state: DeviceRecoveryState, deviceId: String?, interactive: Boolean,
    continueReading: (String) -> Unit, cancel: (String) -> Unit, reviewAccess: () -> Unit, canContinue: Boolean = true,
) {
    val busy = recovery.id in state.busy
    val pending = recovery.status == "pending"
    val retryContinue = recovery.id in state.unconfirmed
    val sameDevice = deviceId == recovery.deviceId
    val status = when {
        retryContinue -> "Continue wasn't confirmed"
        !pending -> "Continuing…"
        sameDevice -> "Ready to continue"
        deviceId == null -> "Checking this device"
        else -> "Continue on the original device"
    }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp).testTag("device-recovery.${recovery.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${recovery.title} · $status", style = MaterialTheme.typography.labelSmall, color = Muted, modifier = Modifier.weight(1f, fill = false))
            if (busy) ImpoLoadingIndicator(Modifier.padding(start = 8.dp).size(14.dp))
        }
        state.actionErrors[recovery.id]?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Muted) }
        Row {
            if (pending || retryContinue) TextButton(onClick = { continueReading(recovery.id) }, enabled = interactive && (canContinue || retryContinue) && !busy && sameDevice,
                modifier = Modifier.heightIn(min = 44.dp).testTag("device-recovery.continue.${recovery.id}")) { Text(if (retryContinue) "Retry Continue" else "Continue") }
            if ((pending || retryContinue) && (sameDevice || deviceId == null)) TextButton(onClick = reviewAccess, enabled = interactive && !busy,
                modifier = Modifier.heightIn(min = 44.dp)) { Text("Review access") }
            TextButton(onClick = { cancel(recovery.id) }, enabled = interactive && !busy, modifier = Modifier.heightIn(min = 44.dp)) { Text("Cancel") }
        }
    }
}
