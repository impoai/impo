package ai.impo.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.impo.client.DeviceRecovery
import ai.impo.client.DeviceRecoveryState

/**
 * Sits under the reply whose device read timed out: a card that says what Impo needs from this
 * phone and offers the one action. Only pending and running requests are listed.
 */
@Composable internal fun DeviceRecoveryLine(
    recovery: DeviceRecovery, state: DeviceRecoveryState, deviceId: String?, interactive: Boolean,
    continueReading: (String) -> Unit, cancel: (String) -> Unit, reviewAccess: () -> Unit, canContinue: Boolean = true,
) {
    val busy = recovery.id in state.busy
    val pending = recovery.status == "pending"
    val retryContinue = recovery.id in state.unconfirmed
    val running = !pending && !retryContinue
    val sameDevice = deviceId == recovery.deviceId
    val offered = pending || retryContinue
    val status = when {
        retryContinue -> "Continue wasn't confirmed"
        running -> "Continuing…"
        sameDevice || deviceId == null -> "Needs your phone"
        else -> "Needs the device that asked"
    }
    // One sentence that says what happened and what the tap does.
    val guidance = state.actionErrors[recovery.id] ?: when {
        retryContinue -> "Retry sends it once."
        running -> "Impo is reading it now. The result arrives in this conversation."
        deviceId == null -> "Checking this device…"
        !sameDevice -> "Open Impo on the device that made this request to continue."
        !canContinue -> "Review this device's permissions, then tap Continue."
        else -> "This read timed out on your phone. Tap Continue to run it now."
    }
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(RaisedPaper, shape).border(BorderStroke(1.dp, Border), shape)
            .padding(16.dp).testTag("device-recovery.${recovery.id}"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Study status line: forest while it runs, apricot while it waits for the person.
        val tone = if (running) Forest else Apricot
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Box(Modifier.size(6.dp).background(tone, CircleShape))
            Text(status, fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = tone, modifier = Modifier.weight(1f, fill = false))
            if (busy) ImpoLoadingIndicator(Modifier.size(20.dp))
        }
        Text(recovery.title, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = Ink)
        Text(guidance, fontSize = 14.sp, lineHeight = 19.sp, color = Muted)
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            // iOS: a forest capsule (faded, not grey, when off), a quiet Cancel and a sage Review access, all 44dp at 16sp medium.
            val colors = LocalImpoColors.current
            if (offered) Button(
                onClick = { continueReading(recovery.id) }, enabled = interactive && (canContinue || retryContinue) && !busy && sameDevice,
                shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = Forest, contentColor = colors.onForest,
                    disabledContainerColor = Forest.copy(alpha = .45f), disabledContentColor = colors.onForest.copy(alpha = .8f)),
                contentPadding = PaddingValues(horizontal = 20.dp),
                modifier = Modifier.weight(1f).heightIn(min = 44.dp).testTag("device-recovery.continue.${recovery.id}"),
            ) { Text(if (retryContinue) "Retry Continue" else "Continue", fontSize = 16.sp, fontWeight = FontWeight.Medium) }
            TextButton(
                onClick = { cancel(recovery.id) }, enabled = interactive && !busy,
                colors = ButtonDefaults.textButtonColors(contentColor = Ink, disabledContentColor = Ink.copy(alpha = .45f)),
                modifier = Modifier.heightIn(min = 44.dp).then(if (offered) Modifier else Modifier.weight(1f)).testTag("device-recovery.cancel.${recovery.id}"),
            ) { Text("Cancel", fontSize = 16.sp, fontWeight = FontWeight.Medium) }
        }
        if (offered && (sameDevice || deviceId == null) && !canContinue) Button(
            onClick = reviewAccess, enabled = interactive && !busy, shape = CircleShape,
            colors = ButtonDefaults.buttonColors(containerColor = Sage, contentColor = Ink, disabledContainerColor = Sage.copy(alpha = .45f), disabledContentColor = Ink.copy(alpha = .45f)),
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).testTag("device-recovery.access.${recovery.id}"),
        ) { Text("Review access", fontSize = 16.sp, fontWeight = FontWeight.Medium) }
    }
}
