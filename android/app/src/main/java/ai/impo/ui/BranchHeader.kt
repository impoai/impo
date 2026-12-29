package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ai.impo.client.ConversationBranch

/** What a branch header says under its source line (`contracts/branches.md`). */
internal sealed interface BranchHeaderBody {
    data object Summarizing : BranchHeaderBody
    data class Text(val value: String) : BranchHeaderBody
}

internal fun branchHeaderBody(branch: ConversationBranch): BranchHeaderBody = when {
    branch.status == "ready" && !branch.summary.isNullOrBlank() -> BranchHeaderBody.Text(branch.summary!!)
    branch.status == "summarizing" -> BranchHeaderBody.Summarizing
    else -> BranchHeaderBody.Text(branch.excerpt)
}

/** The top of a branch: where it started (tap opens Main Chat) and what it was about. */
@Composable internal fun BranchHeader(branch: ConversationBranch, openMainChat: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("branch.header"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.branch_open_main_chat), onClick = openMainChat)
            .semantics(mergeDescendants = true) { contentDescription = appString(R.string.branch_from_main_chat) }.testTag("branch.source"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(ImpoIcons.GitBranch, null, Modifier.size(16.dp), tint = Muted)
            Text(stringResource(R.string.branch_from_main_chat), style = MaterialTheme.typography.labelMedium, color = Muted)
        }
        when (val body = branchHeaderBody(branch)) {
            BranchHeaderBody.Summarizing -> Row(Modifier.testTag("branch.summarizing"), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(14.dp), color = Muted, strokeWidth = 2.dp)
                Text(stringResource(R.string.branch_summarizing), style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
            is BranchHeaderBody.Text -> if (body.value.isNotBlank()) Text(body.value, style = MaterialTheme.typography.bodyMedium, color = Muted,
                modifier = Modifier.testTag("branch.summary"))
        }
    }
}
