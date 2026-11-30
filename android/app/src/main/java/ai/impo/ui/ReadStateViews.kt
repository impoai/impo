package ai.impo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.impo.client.Marks
import ai.impo.client.chatMark
import ai.impo.client.sidebarButtonDescription
import ai.impo.client.UnreadMark
import ai.impo.client.sessionUnreadLabel

/**
 * The small red dot of new Today posts (contracts/read-state.md, Unread marks: a dot is always Today), with a paper
 * ring; it never changes the entry's size.
 */
@Composable internal fun UnreadDot(modifier: Modifier = Modifier) {
    Box(modifier.size(8.dp).background(LocalImpoColors.current.unreadRed, CircleShape).border(1.5.dp, Paper, CircleShape))
}

/** A Today dot, or a chat count in white on red; both float over the entry without changing its size. */
@Composable internal fun UnreadIndicator(mark: UnreadMark, modifier: Modifier = Modifier) {
    when (mark) {
        UnreadMark.None -> Unit
        UnreadMark.Dot -> UnreadDot(modifier)
        is UnreadMark.Count -> Box(modifier.heightIn(min = 17.dp).widthIn(min = 17.dp).background(LocalImpoColors.current.unreadRed, CircleShape).border(1.5.dp, Paper, CircleShape)
            .padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
            Text(mark.text, color = Color.White, fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"))
        }
    }
}

/** Above the first agent message after the read position, for this visit to Main Chat. Forest hairlines, as on iOS. */
@Composable internal fun NewMessagesSeparator(modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        HorizontalDivider(Modifier.weight(1f), thickness = 0.5.dp, color = Forest.copy(alpha = .35f))
        Text("New messages", color = Forest, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium))
        HorizontalDivider(Modifier.weight(1f), thickness = 0.5.dp, color = Forest.copy(alpha = .35f))
    }
}

/** A Today post the account had not read when this visit began: a label inside Today, forest like the separator. */
@Composable internal fun NewPostMark(modifier: Modifier = Modifier) {
    Row(modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(8.dp).background(Forest, CircleShape).border(1.5.dp, Paper, CircleShape))
        Text("New", color = Forest, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium))
    }
}

@Composable internal fun SidebarButton(marks: Marks, onClick: () -> Unit, tag: String, modifier: Modifier = Modifier, sidebarOpen: Boolean = false) {
    Box(modifier) {
        GlassCircleButton(ImpoIcons.Menu, if (sidebarOpen) "Open sidebar" else sidebarButtonDescription("Open sidebar", marks), onClick, Modifier.testTag(tag))
        if (!sidebarOpen) UnreadIndicator(chatMark(marks.sidebar), Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp).testTag("$tag.unread").clearAndSetSemantics { })
    }
}

@Composable internal fun SessionUnreadIndicator(mark: UnreadMark, modifier: Modifier = Modifier) {
    val label = sessionUnreadLabel(mark) ?: return
    UnreadIndicator(mark, modifier.clearAndSetSemantics { contentDescription = label })
}
