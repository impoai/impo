package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.client.KnownPerson
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal fun chosenInvitees(known: List<KnownPerson>, people: Set<String>): List<InviteCandidate> = known.filter { it.id in people }.map { InviteCandidate.Known(it) }

@Composable internal fun rememberKnownPeople(vm: AppViewModel, state: AppState): List<KnownPerson> {
    LaunchedEffect(state.account?.requestScope) { vm.loadKnownPeople() }
    val shown by vm.knownPeople.collectAsStateWithLifecycle()
    return shown?.takeIf { it.account == state.account?.id }?.people.orEmpty()
}

@Composable internal fun KnownPersonLabel(known: KnownPerson, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        PersonAvatar(known.person.name, known.person.imageUrl, 36.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(known.person.name, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (known.groups.isNotEmpty()) Text(KnownPeopleText.groups(known.groups), style = MaterialTheme.typography.labelMedium, color = Muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable internal fun KnownPeoplePicker(people: List<KnownPerson>, chosen: Set<String>, onChosen: (Set<String>) -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true) {
    if (people.isEmpty()) return
    val colors = LocalImpoColors.current
    var showsAll by remember { mutableStateOf(false) }
    val shown = InvitePicking.shown(people, showsAll, InvitePicking.KNOWN_SHOWN)
    Column(modifier.testTag("family.people"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsEyebrow(appString(R.string.invite_people_you_know))
        Column(Modifier.fillMaxWidth().invitePaper()) {
            shown.forEachIndexed { index, known ->
                val kept = known.id in chosen
                Row(Modifier.fillMaxWidth().toggleable(kept, enabled = enabled, role = Role.Checkbox) { onChosen(if (kept) chosen - known.id else chosen + known.id) }
                    .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp).testTag("family.people.${known.id}"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(if (kept) ImpoIcons.SquareCheck else ImpoIcons.Square, null, Modifier.size(20.dp), tint = if (kept) colors.forest else colors.icon)
                    KnownPersonLabel(known, Modifier.weight(1f))
                }
                if (index < shown.lastIndex) HorizontalDivider(Modifier.padding(start = 84.dp), color = Border, thickness = .5.dp)
            }
            if (shown.size < people.size) {
                HorizontalDivider(color = Border, thickness = .5.dp)
                TextButton({ showsAll = true }, Modifier.fillMaxWidth().heightIn(min = 44.dp).testTag("family.people.all")) {
                    Text(appString(R.string.invite_show_all, people.size), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = Forest)
                }
            }
        }
        Text(appString(R.string.invite_known_footer), style = MaterialTheme.typography.labelMedium, color = Muted)
    }
}
