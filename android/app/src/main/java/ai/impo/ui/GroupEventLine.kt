package ai.impo.ui

import ai.impo.FamilyText
import ai.impo.R
import ai.impo.appString
import ai.impo.client.GroupEvent
import ai.impo.client.MessageAuthor
import ai.impo.displayName
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal fun groupEventLine(event: GroupEvent, author: MessageAuthor?, agent: String): String {
    val you = author?.self == true
    val name = author?.displayName ?: FamilyText.formerMember
    return when (event.kind) {
        GroupEvent.Kind.Joined -> if (you) appString(R.string.group_event_you_joined) else appString(R.string.group_event_joined, name)
        GroupEvent.Kind.OwnerChanged -> if (you) appString(R.string.group_event_you_owner) else appString(R.string.group_event_owner, name)
        GroupEvent.Kind.Boosted -> if (you) appString(R.string.group_event_you_boosted) else appString(R.string.group_event_boosted, name)
        GroupEvent.Kind.Renamed -> {
            val title = event.name.orEmpty()
            if (you) appString(R.string.group_event_you_renamed, title)
            else appString(R.string.group_event_renamed, if (event.userId == null) agent else name, title)
        }
    }
}

@Composable internal fun GroupEventLine(event: GroupEvent, author: MessageAuthor?, agent: String) {
    val colors = LocalImpoColors.current
    val shape = RoundedCornerShape(50)
    val boosted = event.kind == GroupEvent.Kind.Boosted
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
        Row(Modifier.background(colors.card, shape).border(0.5.dp, colors.glassEdge, shape)
            .padding(horizontal = 10.dp, vertical = 4.dp).semantics(mergeDescendants = true) { }
            .testTag("chat.message.groupEvent"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (boosted) Icon(ImpoIcons.ZapFill, null, Modifier.size(13.dp), tint = colors.forest)
            Text(groupEventLine(event, author, agent), color = if (boosted) colors.forest else Muted, style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center)
        }
    }
}
