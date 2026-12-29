package ai.impo.ui

import ai.impo.FamilyText
import ai.impo.R
import ai.impo.appString
import ai.impo.client.FamilyInvite
import ai.impo.client.LookPerson
import ai.impo.client.familyInstant
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.displayName
import ai.impo.localePattern
import ai.impo.nativebridge.InviteContacts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.time.ZoneId

internal fun invitationExpiry(value: String?): String? =
    familyInstant(value)?.atZone(ZoneId.systemDefault())?.format(localePattern("yMMMd"))?.let { appString(R.string.invite_expires, it) }

@Composable internal fun GroupInvitationCard(vm: AppViewModel, state: AppState, invite: FamilyInvite) {
    val area = "familyInvites.${invite.id}"
    val joining = area in state.busy
    val busy = state.busy.any { it.startsWith("familyInvites.") }
    val consent = state.profile.aiConsent == true
    val family = invite.family.name.trim().ifEmpty { FamilyText.family }
    var disclosure by remember(invite.id) { mutableStateOf(false) }
    var allowing by remember(invite.id, state.account?.contextScope) { mutableStateOf(false) }
    var consentError by remember(invite.id, state.account?.contextScope) { mutableStateOf<String?>(null) }

    fun join() = vm.acceptFamilyInvite(invite) { group -> vm.openFamilyOffer(group) }

    fun accept() {
        consentError = null
        if (consent) return join()
        allowing = true
        vm.setAiConsent(true) { saved ->
            allowing = false
            if (saved) join() else consentError = appString(R.string.app_state_couldnt_record_your_choice_check)
        }
    }

    PaperCard(Modifier.testTag("family.invite.${invite.id}")) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                PersonAvatar(invite.from.displayName, invite.from.imageUrl, 40.dp)
                GroupInvitationDot(Modifier.align(Alignment.TopEnd))
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(appString(R.string.group_join_1_s_invited_you_to, invite.from.displayName, family), style = MaterialTheme.typography.titleMedium, color = Ink)
                invitationExpiry(invite.expiresAt)?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
            }
        }
        if (invite.family.people.isNotEmpty()) Row(Modifier.testTag("family.invite.people"), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            FacePile(invite.family.people.map { LookPerson(it.name, it.imageUrl) }, 30.dp)
            Text(familyInLine(invite.family.people.map { it.name }, family), style = MaterialTheme.typography.bodyMedium, color = Muted)
        }
        GroupRulesList(FamilyText.joinRules, Modifier.testTag("family.invite.rules"))
        if (!consent) Column(Modifier.testTag("family.invite.consent"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(ImpoIcons.ShieldCheck, null, Modifier.size(18.dp), tint = LocalImpoColors.current.iconStrong)
                Text(FamilyConsentText.title, style = MaterialTheme.typography.titleMedium, color = Ink)
            }
            Text(FamilyConsentText.summary(family), style = MaterialTheme.typography.bodyMedium, color = Muted)
            QuietCapsule(appString(if (disclosure) R.string.group_join_hide_the_full_details else R.string.group_join_everything_that_is_sent_and),
                { disclosure = !disclosure }, Modifier.testTag("family.invite.consent.details"), color = Forest)
            if (disclosure) AiDisclosureText()
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SecondaryCapsule(appString(R.string.common_decline), { vm.declineFamilyInvite(invite) }, Modifier.weight(1f).testTag("family.invite.decline"),
                enabled = !busy && !allowing)
            PrimaryCapsule(when {
                joining || allowing -> appString(R.string.common_joining)
                consent -> appString(R.string.common_accept)
                else -> appString(R.string.group_join_allow_and_join)
            }, ::accept, Modifier.weight(1f).testTag("family.invite.accept"), enabled = !busy && !allowing)
        }
        (consentError ?: state.errors[area])?.let { Text(it, color = Apricot, style = MaterialTheme.typography.labelMedium) }
    }
}

@Composable internal fun OpenWaitingInvite(state: AppState, inGroup: Boolean, open: (String) -> Unit) {
    val context = LocalContext.current
    val first = state.familyInvites.firstOrNull()?.id
    val account = state.account?.id
    val hasGroup = state.shareSpaces.any { it.ownerId != null }
    LaunchedEffect(first, account, inGroup, state.shareSpacesKnown, hasGroup) {
        val id = first ?: return@LaunchedEffect
        if (account == null || inGroup || !state.shareSpacesKnown || hasGroup) return@LaunchedEffect
        val opened = WaitingInvite.opened(InviteContacts.openedInvites(context, account), id) ?: return@LaunchedEffect
        InviteContacts.keepOpenedInvites(context, account, opened)
        open(id)
    }
}
