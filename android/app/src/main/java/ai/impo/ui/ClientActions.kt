package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import ai.impo.client.ClientAction

/** The platform adapter receives typed actions only from a user tap. */
@Composable fun ClientActions(actions: List<ClientAction>) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var notice by remember(actions.map { it.id }) { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        actions.forEach { action ->
            OutlinedButton(shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, Border), contentPadding = PaddingValues(12.dp),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 1.dp, pressedElevation = 1.dp),
                colors = ButtonDefaults.outlinedButtonColors(containerColor = RaisedPaper, contentColor = Ink), onClick = {
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    notice = try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(action.targetUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        null
                    } catch (_: android.content.ActivityNotFoundException) { appString(R.string.client_actions_no_app_is_available_to) }
                      catch (_: SecurityException) { appString(R.string.client_actions_couldnt_open_this_action_try) }
                }
            }, modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth().heightIn(min = 64.dp).testTag("message.action.${action.capability}")) {
                // Study action row: quiet tile, title and muted detail, then the outward arrow.
                val strong = LocalImpoColors.current.iconStrong
                Surface(shape = RoundedCornerShape(12.dp), color = Sage, modifier = Modifier.size(42.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(when { action.capability == "impo_navigate" -> ImpoIcons.Navigation; action.isVideo -> ImpoIcons.CirclePlay; else -> ImpoIcons.Link }, null, Modifier.size(21.dp), tint = strong)
                    }
                }
                Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp), horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(action.title, style = MaterialTheme.typography.titleMedium, color = Ink)
                    Text(action.detail, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 2)
                }
                Icon(ImpoIcons.ArrowUpRight, null, Modifier.size(18.dp), tint = strong)
            }
        }
        notice?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
    }
}
