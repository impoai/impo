package ai.impo.ui

import ai.impo.appQuantity
import ai.impo.appString
import androidx.compose.ui.res.stringResource
import ai.impo.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.impo.client.ProfileLinks
import ai.impo.client.ProfileResearch
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Profile links and research (contracts/client-protocol.md, Profile links and research): the public
 * identifiers a user shares, saved to the account, and what Impo found from them. Copy follows iOS.
 */
internal fun linkIcon(kind: ProfileLinks.Kind): ImageVector = when (kind) {
    ProfileLinks.Kind.GITHUB -> ImpoIcons.Code
    ProfileLinks.Kind.X -> ImpoIcons.MessageCircle
    ProfileLinks.Kind.LINKEDIN -> ImpoIcons.Briefcase
    ProfileLinks.Kind.INSTAGRAM -> ImpoIcons.Image
    ProfileLinks.Kind.WEBSITE -> ImpoIcons.Globe
    ProfileLinks.Kind.PHONE -> ImpoIcons.Smartphone
}

/** One text field per link kind. The caller owns the draft and decides when to save. */
@Composable internal fun ProfileLinksForm(links: ProfileLinks, onChange: (ProfileLinks) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = LocalImpoColors.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ProfileLinks.Kind.entries.forEachIndexed { index, kind ->
            val last = index == ProfileLinks.Kind.entries.lastIndex
            OutlinedTextField(links[kind] ?: "", { onChange(links.with(kind, it.take(300))) }, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("profile.links.${kind.key}").semantics { contentDescription = kind.title },
                enabled = enabled, singleLine = true, shape = RoundedCornerShape(14.dp),
                textStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp),
                leadingIcon = { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(start = 14.dp)) {
                    Icon(linkIcon(kind), null, Modifier.size(18.dp), tint = QuietIcon)
                    Text(kind.title, style = MaterialTheme.typography.titleMedium, color = Ink, modifier = Modifier.width(84.dp))
                } },
                placeholder = { Text(kind.placeholder, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                keyboardOptions = KeyboardOptions(keyboardType = when (kind) { ProfileLinks.Kind.PHONE -> KeyboardType.Phone; ProfileLinks.Kind.WEBSITE, ProfileLinks.Kind.LINKEDIN -> KeyboardType.Uri; else -> KeyboardType.Ascii },
                    imeAction = if (last) ImeAction.Done else ImeAction.Next, autoCorrectEnabled = false),
                colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = colors.raisedPaper, unfocusedContainerColor = colors.raisedPaper,
                    disabledContainerColor = colors.raisedPaper, unfocusedBorderColor = colors.borderStrong, focusedBorderColor = colors.forest))
        }
    }
}

private val linksSaver = androidx.compose.runtime.saveable.Saver<ProfileLinks, List<String?>>(
    save = { ProfileLinks.Kind.entries.map { kind -> it[kind] } },
    restore = { values -> ProfileLinks.Kind.entries.foldIndexed(ProfileLinks()) { index, links, kind -> links.with(kind, values.getOrNull(index)) } })

/** Whether an account that finished onboarding before links existed should be asked once (contracts/client-protocol.md). */
internal fun needsLinksPrompt(state: AppState, includeDevelopment: Boolean = false): Boolean =
    // Profile links are Personal only (contracts/family.md, Profile).
    state.activeFamily == null && state.profileLoaded && state.profile.onboarded && state.profile.linksPrompted == false && state.profile.links.isEmpty && (state.account?.development != true || includeDevelopment)

/** The one-time sheet over Main Chat for an existing account. A swipe away counts as Not now. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ProfileLinksPromptSheet(vm: AppViewModel, state: AppState, onDone: () -> Unit) {
    var draft by rememberSaveable(stateSaver = linksSaver) { mutableStateOf(ProfileLinks()) }
    var saving by remember { mutableStateOf(false) }
    val busy = saving || "profile" in state.busy
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = { if (!saving) { vm.skipLinksPrompt(); onDone() } }, sheetState = sheet, containerColor = Paper, contentColor = Ink,
        modifier = Modifier.testTag("links.prompt")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 22.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            BrandTile(56.dp)
            PageHeading(stringResource(R.string.profile_links_help_me_get_to_know), subtitle = stringResource(R.string.profile_links_share_a_public_profile_or, state.profile.agentName))
            ProfileLinksForm(draft, { draft = it }, enabled = !busy)
            ErrorNotice(state.errors["profile"])
            PrimaryCapsule(if (saving) stringResource(R.string.common_saving) else stringResource(R.string.common_save), { saving = true; vm.saveLinks(draft) { onDone() } }, Modifier.testTag("links.prompt.save"), enabled = !draft.isEmpty && !busy)
            QuietCapsule(stringResource(R.string.common_not_now), { vm.skipLinksPrompt(); onDone() }, Modifier.testTag("links.prompt.skip"), enabled = !saving)
        }
    }
    LaunchedEffect(state.errors["profile"]) { if (state.errors["profile"] != null) saving = false }
}

internal val profileLinksSaver get() = linksSaver

internal fun researchStatusText(assistant: String, research: ProfileResearch): String = when (research.kind) {
    ProfileResearch.Status.PENDING, ProfileResearch.Status.RUNNING -> appString(R.string.profile_links_1_s_is_looking_you, assistant)
    ProfileResearch.Status.COMPLETED -> if (research.found == false) appString(R.string.profile_links_nothing_public_matched_these_links) else {
        val day = research.completedAt?.let { runCatching { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(Instant.parse(it).atZone(ZoneId.systemDefault())) }.getOrNull() }
        appQuantity(R.plurals.profile_research_facts, research.facts.size, research.facts.size).let { facts ->
            if (day == null) appString(R.string.profile_research_summary, assistant, facts)
            else appString(R.string.profile_research_summary_dated, assistant, day, facts)
        }
    }
    ProfileResearch.Status.FAILED -> appString(R.string.profile_links_1_s_could_not_look, assistant)
    ProfileResearch.Status.NONE -> ""
}

/** First requests Impo suggests from what it found, on an empty Main Chat; a progress line while it looks. */
@Composable internal fun ProfileResearchOpening(assistantName: String, research: ProfileResearch?, enabled: Boolean, choose: (ProfileResearch, Int) -> Unit) {
    research ?: return
    if (research.inProgress) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("chat.research.progress"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Forest)
            Text(stringResource(R.string.profile_links_1_s_is_getting_to, assistantName), style = MaterialTheme.typography.labelMedium, color = Muted)
        }
    } else if (research.kind == ProfileResearch.Status.COMPLETED && research.suggestions.isNotEmpty()) {
        Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.profile_links_based_on_what_i_found), style = MaterialTheme.typography.titleLarge, color = Ink)
            research.summary?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            research.suggestions.forEachIndexed { index, suggestion ->
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled) { choose(research, index) }
                    .padding(horizontal = 12.dp, vertical = 8.dp).testTag("chat.research.suggestion.$index"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Icon(ImpoIcons.Sparkles, null, Modifier.size(24.dp), tint = LocalImpoColors.current.iconStrong) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(suggestion.title, style = MaterialTheme.typography.titleMedium, color = Ink)
                        Text(suggestion.body.ifBlank { suggestion.prompt }, style = MaterialTheme.typography.labelMedium, color = Muted)
                    }
                    Icon(ImpoIcons.ChevronRight, null, Modifier.size(14.dp), tint = QuietIcon)
                }
            }
        }
    }
}
