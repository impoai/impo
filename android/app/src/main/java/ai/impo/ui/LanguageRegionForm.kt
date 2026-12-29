package ai.impo.ui

import ai.impo.title
import ai.impo.detail
import ai.impo.text
import ai.impo.label
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import ai.impo.appString
import ai.impo.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.impo.client.DeviceRegion
import ai.impo.client.ProfileUpdate
import ai.impo.client.SpokenLanguages
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import java.time.ZoneId
import java.util.Locale

/**
 * Account language and region (contracts/client-protocol.md, Language and region), in Settings → Language & region.
 * The app's own text follows the device. Drawn as iOS LanguageRegionSections: Language and Region format are one row
 * each that opens a list, Also speak is a checklist, and Time zone has its switch.
 */
@Composable fun LanguageRegionForm(vm: AppViewModel, state: AppState) {
    val profile = state.profile
    val busy = "profile" in state.busy
    val owner = state.account?.contextScope
    val editable = state.mayEditAgent(owner)
    val locked = busy || !editable
    val primary = profile.languages.firstOrNull()
    val also = profile.languages.drop(1)
    val deviceLocale = ai.impo.AppLocale.systemLocale()
    val interfaceLocale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0] ?: Locale.US
    val deviceZone = ZoneId.systemDefault().id
    var choosing by rememberSaveable(owner, editable) { mutableStateOf<String?>(null) }
    var changing by remember(owner, editable) { mutableStateOf<String?>(null) }
    // A Family's region and time zone are set by hand: several people's devices share it, so there is no Automatic
    // choice (contracts/family.md, Profile; the server answers 400 to an Automatic flag in a Family).
    val family = state.activeFamily != null
    val localeAuto = profile.localeAuto && !family
    val zoneAuto = profile.timeZoneAuto && !family
    val languages = SpokenLanguages.tags.zip(stringArrayResource(R.array.language_region_autonyms))
    val languageName = { tag: String -> languages.firstOrNull { it.first == tag }?.second ?: Locale.forLanguageTag(tag).getDisplayName(interfaceLocale) }
    Column(Modifier.fillMaxWidth().testTag("languageRegion.list")) {
        OwnerSettingsNote(state, Modifier.padding(bottom = 8.dp))
        FormSection(footer = stringResource(R.string.nav_shell_reply_language_detail)) {
            ValueRow(stringResource(R.string.nav_shell_reply_language), primary?.let(languageName) ?: stringResource(R.string.common_not_set), "languageRegion.language", enabled = !locked) { choosing = "language" }
            BusyLine(busy && changing == "language")
            if (changing == "language") ErrorNotice(state.errors["profile"])
        }
        FormSection(stringResource(R.string.nav_shell_also_understands), stringResource(R.string.nav_shell_also_understands_detail)) {
            languages.filter { it.first != primary }.forEachIndexed { index, (tag, name) ->
                val checked = tag in also
                val enabled = !locked && primary != null && (checked || also.size < 2)
                if (index > 0) FormDivider()
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled, role = Role.Checkbox,
                    onValueChange = { on -> changing = "also"; vm.saveRegion(owner, ProfileUpdate(languages = listOf(primary!!) + if (on) also + tag else also - tag)) })
                    .testTag("languageRegion.also.$tag"), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = if (enabled) Ink else Muted, modifier = Modifier.weight(1f))
                    if (checked) Icon(ImpoIcons.Check, null, Modifier.size(18.dp), tint = Forest)
                }
            }
            BusyLine(busy && changing == "also")
            if (changing == "also") ErrorNotice(state.errors["profile"])
        }
        FormSection(stringResource(R.string.language_region_region_format)) {
            ValueRow(stringResource(R.string.language_region_region_format), if (localeAuto) stringResource(R.string.common_automatic) else profile.locale?.let { Locale.forLanguageTag(it).getDisplayName(interfaceLocale) } ?: stringResource(R.string.common_not_set),
                "languageRegion.region", enabled = !locked) { choosing = "region" }
            BusyLine(busy && changing == "region")
            if (changing == "region") ErrorNotice(state.errors["profile"])
        }
        FormSection(stringResource(R.string.language_region_time_zone), if (family) stringResource(R.string.language_region_these_are_the_groups_everyone)
            else stringResource(R.string.nav_shell_personal_region_detail)) {
            if (!family) {
                FormToggle(stringResource(R.string.common_automatic), profile.timeZoneAuto, "languageRegion.zone.auto", enabled = !locked) { on ->
                    changing = "zone"
                    vm.saveRegion(owner, if (on) ProfileUpdate(timeZone = deviceZone, timeZoneAuto = true) else ProfileUpdate(timeZone = profile.timeZone ?: deviceZone, timeZoneAuto = false))
                }
                FormDivider()
            }
            val zone = (if (zoneAuto) profile.timeZone ?: deviceZone else profile.timeZone)?.replace('_', ' ') ?: appString(R.string.common_not_set)
            if (zoneAuto) ValueRow(stringResource(R.string.language_region_time_zone), zone, "languageRegion.zone", chevron = false)
            else ValueRow(stringResource(R.string.language_region_time_zone), zone, "languageRegion.zone.choose", enabled = !locked) { choosing = "zone" }
            if (busy && changing == "zone") { FormDivider(); FormNote(stringResource(R.string.common_saving)) }
            if (changing == "zone") ErrorNotice(state.errors["profile"])
        }
    }
    if (changing == null) ErrorNotice(state.errors["profile"])
    if (!editable) return
    when (choosing) {
        "language" -> OptionPicker(stringResource(R.string.nav_shell_reply_language), languages.map { Triple(it.first, it.second, null) }, primary, "languageRegion.language", { choosing = null }) { tag ->
            if (tag != null && primary != tag) { changing = "language"; vm.saveRegion(owner, ProfileUpdate(languages = listOf(tag) + also.filter { it != tag })) }
        }
        "region" -> {
            // A region chosen on another client may be outside this list; it stays visible and selected.
            val tags = SpokenLanguages.tags + listOfNotNull(profile.locale?.takeIf { !localeAuto && it !in SpokenLanguages.tags })
            OptionPicker(stringResource(R.string.language_region_region_format), (if (family) emptyList() else listOf(Triple(null, stringResource(R.string.common_automatic), deviceLocale.getDisplayName(interfaceLocale)))) + tags.map { Triple(it, Locale.forLanguageTag(it).getDisplayName(interfaceLocale), null) },
                if (localeAuto) null else profile.locale, "languageRegion.region", { choosing = null }) { tag ->
                changing = "region"
                if (tag == null) { if (!profile.localeAuto) vm.saveRegion(owner, ProfileUpdate(locale = DeviceRegion.localeTag(deviceLocale), localeAuto = true)) }
                // In a Family the flag is always false already; sending it again is still valid.
                else if (localeAuto || profile.locale != tag) vm.saveRegion(owner, ProfileUpdate(locale = tag, localeAuto = false))
            }
        }
        "zone" -> TimeZonePicker(profile.timeZone, dismiss = { choosing = null }) { zone ->
            choosing = null
            changing = "zone"
            vm.saveRegion(owner, ProfileUpdate(timeZone = zone, timeZoneAuto = false))
        }
    }
}

/** iOS LabeledContent in a Form: the label leads, the value trails in muted text, with a chevron when it opens a list. */
@Composable private fun ValueRow(title: String, value: String, tag: String, enabled: Boolean = true, chevron: Boolean = true, click: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).then(if (click != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = click) else Modifier).testTag(tag),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = Ink, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = Muted, modifier = Modifier.weight(1f, fill = false))
        if (chevron && click != null) Icon(ImpoIcons.ChevronRight, null, Modifier.size(16.dp), tint = QuietIcon)
    }
}

/** A single choice that closes once made (iOS OptionList): name, optional detail and a check on the current one. */
@Composable private fun OptionPicker(title: String, options: List<Triple<String?, String, String?>>, selected: String?, tag: String, dismiss: () -> Unit, choose: (String?) -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, containerColor = LocalImpoColors.current.card, text = {
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            items(options, key = { it.second }) { (value, name, detail) ->
                OptionRow(name, detail, value == selected, "$tag.${value ?: "auto"}") { dismiss(); choose(value) }
            }
        }
    }, confirmButton = {}, dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.common_cancel)) } })
}

@Composable private fun OptionRow(title: String, detail: String?, selected: Boolean, tag: String, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = click).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = Ink)
            detail?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
        }
        if (selected) Icon(ImpoIcons.Check, null, Modifier.size(18.dp), tint = Forest)
    }
}

@Composable private fun TimeZonePicker(current: String?, dismiss: () -> Unit, choose: (String) -> Unit) {
    val zones = remember { ZoneId.getAvailableZoneIds().sorted() }
    var search by rememberSaveable { mutableStateOf("") }
    val matches = remember(search) { search.trim().let { query -> zones.filter { it.contains(query, ignoreCase = true) || it.replace('_', ' ').contains(query, ignoreCase = true) } } }
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.language_region_time_zone)) }, containerColor = LocalImpoColors.current.card, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(search, { search = it.take(60) }, label = { Text(stringResource(R.string.common_search)) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("languageRegion.zone.search"))
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(matches, key = { it }) { zone ->
                    OptionRow(zone.replace('_', ' '), null, zone == current, "languageRegion.zone.$zone") { choose(zone) }
                }
            }
            if (matches.isEmpty()) Text(stringResource(R.string.language_region_no_time_zone_matches), color = Muted)
        }
    }, confirmButton = {}, dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.common_cancel)) } })
}
