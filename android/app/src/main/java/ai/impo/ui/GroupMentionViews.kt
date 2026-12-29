package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.GroupRowPreview
import ai.impo.client.FamilyPerson
import ai.impo.client.MainChatMentions
import ai.impo.client.MemberMention
import ai.impo.client.MentionRange
import ai.impo.client.mentionRanges
import ai.impo.client.MessageAuthor
import ai.impo.client.ShareSpace
import ai.impo.data.Account
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.ChatDrafts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal object GroupMuteWords {
    val mute: String get() = appString(R.string.group_mute_mute)
    val unmute: String get() = appString(R.string.group_mute_unmute)
    val detail: String get() = appString(R.string.group_mute_detail)
    val muted: String get() = appString(R.string.group_mute_muted)
    val mentioned: String get() = appString(R.string.group_row_mentioned)
    val draft: String get() = appString(R.string.group_row_draft)
    val jump: String get() = appString(R.string.chat_mention_jump)
    val jumpLabel: String get() = appString(R.string.chat_mention_jump_label)
    fun mention(name: String): String = appString(R.string.chat_mention_person, name)
}

@Composable internal fun rememberGroupDrafts(account: Account?, chatShown: Boolean): (ShareSpace) -> String? {
    val context = LocalContext.current.applicationContext
    val drafts = remember(context) { ChatDrafts(context) }
    val revision by ChatDrafts.revision.collectAsStateWithLifecycle()
    return remember(account, chatShown, revision) {
        val kept = mutableMapOf<String, String?>()
        val read: (ShareSpace) -> String? = { space ->
            val owner = space.ownerId ?: "personal"
            if (account == null || space.active && chatShown) null
            else kept.getOrPut(owner) { drafts.groupText(account, owner).takeIf { it.isNotBlank() } }
        }
        read
    }
}

internal fun groupRowSpoken(line: GroupRowPreview, message: String?): String? = when (line) {
    GroupRowPreview.Mentioned -> listOfNotNull(GroupMuteWords.mentioned, message).joinToString(" ")
    is GroupRowPreview.Draft -> GroupMuteWords.draft + " " + line.text
    GroupRowPreview.Message -> message
}

@Composable internal fun GroupRowLineText(line: GroupRowPreview, message: String?, modifier: Modifier, style: TextStyle) {
    val red = LocalImpoColors.current.unreadRed
    when (line) {
        GroupRowPreview.Message -> Text(message.orEmpty(), modifier, style = style, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        else -> Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            val draft = line is GroupRowPreview.Draft
            Text(if (draft) GroupMuteWords.draft else GroupMuteWords.mentioned, Modifier.testTag(if (draft) "group.row.draft" else "group.row.mentioned"),
                style = style, color = red, maxLines = 1)
            Text((line as? GroupRowPreview.Draft)?.text ?: message.orEmpty(), Modifier.weight(1f, fill = false), style = style, color = Muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable internal fun Modifier.groupRowPress(menuLabel: String?, open: () -> Unit, longPress: () -> Unit): Modifier {
    if (menuLabel == null) return clickable(role = Role.Button, onClick = open)
    val haptics = LocalHapticFeedback.current
    return combinedClickable(role = Role.Button, onClick = open, onLongClickLabel = menuLabel,
        onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); longPress() })
}

@Composable internal fun GroupRowMenu(expanded: Boolean, muted: Boolean, dismiss: () -> Unit, starred: Boolean = false, star: (() -> Unit)? = null, mute: () -> Unit) {
    DropdownMenu(expanded, dismiss) {
        if (star != null) GroupStarMenuItem(starred) { dismiss(); star() }
        DropdownMenuItem({ Text(if (muted) GroupMuteWords.unmute else GroupMuteWords.mute) }, { dismiss(); mute() },
            Modifier.testTag(if (muted) "group.row.unmute" else "group.row.mute"),
            leadingIcon = { Icon(if (muted) ImpoIcons.Bell else ImpoIcons.BellOff, null, Modifier.size(18.dp), tint = QuietIcon) })
    }
}

@Composable internal fun GroupMuteSwitch(vm: AppViewModel, state: AppState, owner: String) {
    SettingsToggle(GroupMuteWords.mute, GroupMuteWords.detail, state.groupMuted(owner), "family.mute") { vm.setGroupMuted(owner, it) }
}

internal val LocalMentionMember = compositionLocalOf<((MemberMention) -> Unit)?> { null }

internal fun MessageAuthor.personCardTarget(): FamilyPerson? {
    val id = userId?.takeIf { it.isNotBlank() } ?: return null
    if (self || kind != "member" || name.isBlank()) return null
    return FamilyPerson(id, name.trim(), imageUrl, pro = pro)
}

@Composable internal fun Modifier.authorActions(person: FamilyPerson?): Modifier {
    val mention = LocalMentionMember.current
    val openCard = LocalPersonCard.current
    if (person == null || (mention == null && openCard == null)) return this
    val haptics = LocalHapticFeedback.current
    val latestMention by rememberUpdatedState(mention)
    val latestOpen by rememberUpdatedState(openCard)
    val label = GroupMuteWords.mention(person.name)
    val target = MemberMention(person.userId, person.name)
    return pointerInput(person, openCard != null, mention != null) {
        detectTapGestures(
            onTap = if (openCard != null) ({ _ -> latestOpen?.invoke(person) }) else null,
            onLongPress = if (mention != null) ({ _ ->
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                latestMention?.invoke(target)
            }) else null,
        )
    }.semantics {
        contentDescription = if (openCard != null) person.name else label
        role = Role.Button
        if (openCard != null) onClick { openCard(person); true }
        if (mention != null) {
            onLongClick(label) { mention(target); true }
            customActions = listOf(CustomAccessibilityAction(label) { mention(target); true })
        }
    }.testTag("chat.message.author.picture")
}

internal fun AnnotatedString.withMentions(ranges: List<MentionRange>, links: List<MessageLink>, color: Color?): AnnotatedString {
    if (ranges.isEmpty()) return this
    val style = SpanStyle(fontWeight = FontWeight.Bold, color = color ?: Color.Unspecified)
    val base = this
    return buildAnnotatedString {
        append(base)
        for (range in ranges) {
            if (links.any { it.start < range.end && range.start < it.end }) continue
            addStyle(style, range.start, range.end)
        }
    }
}

internal fun mentionText(text: String, names: List<String>): List<MentionRange> =
    if (names.isEmpty()) emptyList() else MainChatMentions.mentionRanges(text, names)

@Composable internal fun MentionJumpButton(modifier: Modifier, onClick: () -> Unit) {
    val colors = LocalImpoColors.current
    Surface(onClick = onClick, modifier = modifier.defaultMinSize(44.dp, 44.dp).padding(4.dp)
        .semantics { contentDescription = GroupMuteWords.jumpLabel }.testTag("chat.mentionJump"),
        shape = RoundedCornerShape(18.dp), color = RaisedPaper, border = BorderStroke(0.8.dp, Border), shadowElevation = 4.dp) {
        Row(Modifier.defaultMinSize(minHeight = 36.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(GroupMuteWords.jump, style = MaterialTheme.typography.labelMedium, color = colors.unreadRed, maxLines = 1)
        }
    }
}
