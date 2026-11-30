package ai.impo.ui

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
    val primary = profile.languages.firstOrNull()
    val also = profile.languages.drop(1)
    val deviceLocale = Locale.getDefault()
    val deviceZone = ZoneId.systemDefault().id
    var choosing by rememberSaveable { mutableStateOf<String?>(null) }
    var changing by remember { mutableStateOf<String?>(null) }
    // A Family's region and time zone are set by hand: several people's devices share it, so there is no Automatic
    // choice (contracts/family.md, Profile; the server answers 400 to an Automatic flag in a Family).
    val family = state.activeFamily != null
    val localeAuto = profile.localeAuto && !family
    val zoneAuto = profile.timeZoneAuto && !family
    val languageName = { tag: String -> SpokenLanguages.all.firstOrNull { it.first == tag }?.second ?: Locale.forLanguageTag(tag).displayName }
    Column(Modifier.fillMaxWidth().testTag("languageRegion.list")) {
        FormSection("Language") {
            ValueRow("Language", primary?.let(languageName) ?: "Not set", "languageRegion.language", enabled = !busy) { choosing = "language" }
            BusyLine(busy && changing == "language")
            if (changing == "language") ErrorNotice(state.errors["profile"])
        }
        FormSection("Also speak", "Voice input recognizes these languages.") {
            SpokenLanguages.all.filter { it.first != primary }.forEachIndexed { index, (tag, name) ->
                val checked = tag in also
                val enabled = !busy && primary != null && (checked || also.size < 2)
                if (index > 0) FormDivider()
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled, role = Role.Checkbox,
                    onValueChange = { on -> changing = "also"; vm.saveRegion(ProfileUpdate(languages = listOf(primary!!) + if (on) also + tag else also - tag)) })
                    .testTag("languageRegion.also.$tag"), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = if (enabled) Ink else Muted, modifier = Modifier.weight(1f))
                    if (checked) Icon(ImpoIcons.Check, null, Modifier.size(18.dp), tint = Forest)
                }
            }
            BusyLine(busy && changing == "also")
            if (changing == "also") ErrorNotice(state.errors["profile"])
        }
        FormSection("Region format") {
            ValueRow("Region format", if (localeAuto) "Automatic" else profile.locale?.let { Locale.forLanguageTag(it).displayName } ?: "Not set",
                "languageRegion.region", enabled = !busy) { choosing = "region" }
            BusyLine(busy && changing == "region")
            if (changing == "region") ErrorNotice(state.errors["profile"])
        }
        FormSection("Time zone", if (family) "These are the group's: everyone in it sees and changes the same ones. Language sets how Impo replies here, hears voice and writes the group's Moments posts and memories. Region sets date and number formats and the time zone for its Moments. Your own are in Personal."
            else "Language sets how Impo replies, transcribes your voice and writes Moments and memories. Region sets date and number formats and the time zone for Moments. The app's own text follows your device.") {
            if (!family) {
                FormToggle("Automatic", profile.timeZoneAuto, "languageRegion.zone.auto", enabled = !busy) { on ->
                    changing = "zone"
                    vm.saveRegion(if (on) ProfileUpdate(timeZone = deviceZone, timeZoneAuto = true) else ProfileUpdate(timeZone = profile.timeZone ?: deviceZone, timeZoneAuto = false))
                }
                FormDivider()
            }
            val zone = (if (zoneAuto) profile.timeZone ?: deviceZone else profile.timeZone)?.replace('_', ' ') ?: "Not set"
            if (zoneAuto) ValueRow("Time zone", zone, "languageRegion.zone", chevron = false)
            else ValueRow("Time zone", zone, "languageRegion.zone.choose", enabled = !busy) { choosing = "zone" }
            if (busy && changing == "zone") { FormDivider(); FormNote("Saving…") }
            if (changing == "zone") ErrorNotice(state.errors["profile"])
        }
    }
    if (changing == null) ErrorNotice(state.errors["profile"])
    when (choosing) {
        "language" -> OptionPicker("Language", SpokenLanguages.all.map { Triple(it.first, it.second, null) }, primary, "languageRegion.language", { choosing = null }) { tag ->
            if (tag != null && primary != tag) { changing = "language"; vm.saveRegion(ProfileUpdate(languages = listOf(tag) + also.filter { it != tag })) }
        }
        "region" -> {
            // A region chosen on another client may be outside this list; it stays visible and selected.
            val tags = SpokenLanguages.tags + listOfNotNull(profile.locale?.takeIf { !localeAuto && it !in SpokenLanguages.tags })
            OptionPicker("Region format", (if (family) emptyList() else listOf(Triple(null, "Automatic", deviceLocale.displayName))) + tags.map { Triple(it, Locale.forLanguageTag(it).displayName, null) },
                if (localeAuto) null else profile.locale, "languageRegion.region", { choosing = null }) { tag ->
                changing = "region"
                if (tag == null) { if (!profile.localeAuto) vm.saveRegion(ProfileUpdate(locale = DeviceRegion.localeTag(deviceLocale), localeAuto = true)) }
                // In a Family the flag is always false already; sending it again is still valid.
                else if (localeAuto || profile.locale != tag) vm.saveRegion(ProfileUpdate(locale = tag, localeAuto = false))
            }
        }
        "zone" -> TimeZonePicker(profile.timeZone, dismiss = { choosing = null }) { zone ->
            choosing = null
            changing = "zone"
            vm.saveRegion(ProfileUpdate(timeZone = zone, timeZoneAuto = false))
        }
    }
}

/** iOS LabeledContent in a Form: the label leads, the value trails in muted text, with a chevron when it opens a list. */
@Composable private fun ValueRow(title: String, value: String, tag: String, enabled: Boolean = true, chevron: Boolean = true, click: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).then(if (click != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = click) else Modifier).testTag(tag),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = Ink, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp), color = Muted, maxLines = 1)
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
    }, confirmButton = {}, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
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
    AlertDialog(onDismissRequest = dismiss, title = { Text("Time zone") }, containerColor = LocalImpoColors.current.card, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(search, { search = it.take(60) }, label = { Text("Search") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("languageRegion.zone.search"))
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(matches, key = { it }) { zone ->
                    OptionRow(zone.replace('_', ' '), null, zone == current, "languageRegion.zone.$zone") { choose(zone) }
                }
            }
            if (matches.isEmpty()) Text("No time zone matches.", color = Muted)
        }
    }, confirmButton = {}, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}
