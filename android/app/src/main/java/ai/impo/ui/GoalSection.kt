package ai.impo.ui

import ai.impo.R
import ai.impo.client.UserModelThread
import ai.impo.interfaceLocale
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable internal fun GoalsHeader(count: Int) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 12.dp).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.goals_title).uppercase(interfaceLocale()), style = MaterialTheme.typography.labelSmall, color = Muted)
        Text(ai.impo.interfaceInteger(count), style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), color = Muted)
    }
}

@Composable internal fun GoalRow(goal: UserModelThread, finish: () -> Unit, remove: () -> Unit) {
    Row(Modifier.fillMaxWidth().testTag("goal.${goal.id}"), verticalAlignment = Alignment.Top) {
        IconButton(onClick = finish, modifier = Modifier.size(48.dp).testTag("goal.${goal.id}.done")) {
            Icon(ImpoIcons.Circle, stringResource(R.string.goals_done, goal.title), Modifier.size(20.dp), tint = QuietIcon)
        }
        Column(Modifier.weight(1f).padding(vertical = 12.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(goal.title, style = MaterialTheme.typography.bodyLarge, color = Ink)
            goal.summary?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Muted) }
            goal.endsAt?.let { Text(stringResource(R.string.about_you_text_due_1_s, aboutYouDay(it)), style = MaterialTheme.typography.labelMedium, color = Muted) }
        }
        IconButton(onClick = remove, modifier = Modifier.size(48.dp).testTag("goal.${goal.id}.remove")) {
            Icon(ImpoIcons.Trash2, stringResource(R.string.goals_remove), Modifier.size(17.dp), tint = QuietIcon)
        }
    }
}
