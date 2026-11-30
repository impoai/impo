package ai.impo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.impo.client.AccountPlan
import ai.impo.client.FeatureNames
import ai.impo.client.NotificationPreferences
import ai.impo.client.SpeechInput
import ai.impo.client.SpokenLanguages
import ai.impo.R
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.UserSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

internal fun settingsSpaceTitle(family: String?) = family?.let { "Group space · $it" } ?: "Your space"
internal fun settingsSpaceFooter(family: String?, members: Int?) = family?.let {
    "Everyone in $it${members?.let { n -> " ($n people)" }.orEmpty()} sees and changes these."
} ?: "Only you see and change these. Switch spaces in the sidebar."
internal fun settingsHasPersonalRows(family: Boolean) = !family
internal const val SETTINGS_DEVICE = "This phone"
internal fun settingsMemoryCount(count: Int) = if (count == 0) "No memories" else "$count memories"
internal fun settingsItemCount(count: Int) = if (count == 0) "None" else count.toString()
internal fun settingsLanguages(languages: List<String>) = languages.joinToString(", ") { tag ->
    SpokenLanguages.all.firstOrNull { it.first == tag }?.second ?: Locale.forLanguageTag(tag).let { it.getDisplayName(it) }
}.ifEmpty { "Not set" }
internal fun settingsNotificationCategories(family: Boolean) = listOf(
    "chat" to "Main Chat replies", "tasks" to "Conversation replies", "brief" to FeatureNames.moments,
    "scheduledTasks" to "Triggers", "reminders" to "Reminders", "gadgets" to "Shared gadgets",
) + if (family) listOf("family" to "Group") else emptyList()
internal fun settingsNotifications(preferences: NotificationPreferences, family: Boolean, allowed: Boolean): String {
    if (!allowed) return "Off on this phone"
    val values = settingsNotificationCategories(family).map { preferences.enabled(it.first) }
    return when { values.all { it } -> "All on"; values.none { it } -> "All off"; else -> "Some off" }
}
@Composable internal fun speechInputName(value: String): String =
    stringResource(if (value == SpeechInput.DOUBAO) R.string.speech_input_doubao else R.string.speech_input_gemini)
internal fun settingsSpaceRows(vault: Boolean) = listOf("Agent", "Model", "Usage", "Language & region", FeatureNames.moments, "Memory") +
    (if (vault) listOf("Saved logins") else emptyList()) + "Shared links"
internal fun settingsDeviceRows(debug: Boolean) = listOf("Appearance", "Permissions", "Usage analytics") + if (debug) listOf("Debug") else emptyList()
/** A Family's effective plan must never become the person's account plan. */
internal fun personalPlanProfile(profile: UserSettings, family: Boolean, plan: AccountPlan?): UserSettings = when {
    !family -> profile
    plan != null -> profile.copy(planPro = plan.isPro, planExpiresAt = plan.expiresAt, planWillRenew = plan.willRenew == true,
        planStore = plan.store, planSince = plan.since, planEnvironment = plan.environment)
    family -> profile.copy(planPro = false, planExpiresAt = null, planWillRenew = false, planStore = null, planSince = null, planEnvironment = null)
    else -> profile
}

/** Compact native rows keep the same labels, order and ownership as contracts/settings.md. */
@Composable internal fun SettingsIndex(
    vm: AppViewModel, state: AppState, notifications: Boolean, permissionNames: List<String>,
    appearance: String, analytics: Boolean, setAnalytics: (Boolean) -> Unit, debug: Boolean,
    panel: (String) -> Unit, go: (String) -> Unit,
) {
    val push by vm.app.push.state.collectAsStateWithLifecycle()
    val models by vm.modelCatalog.collectAsStateWithLifecycle()
    val phone by vm.auth.phone.collectAsStateWithLifecycle()
    val owner = state.account?.contextScope
    var memories by remember(owner) { mutableStateOf<Int?>(null) }
    var shares by remember(owner) { mutableStateOf<Int?>(null) }
    var memoriesFailed by remember(owner) { mutableStateOf(false) }
    var sharesFailed by remember(owner) { mutableStateOf(false) }
    var usage by remember(owner) { mutableStateOf<ai.impo.client.Usage?>(null) }
    var usageFailed by remember(owner) { mutableStateOf(false) }
    LaunchedEffect(owner) {
        launch { try { memories = vm.settingsMemoryTotal() } catch (e: CancellationException) { throw e } catch (_: Exception) { memoriesFailed = true } }
        launch { try { shares = vm.shareLinks().size } catch (e: CancellationException) { throw e } catch (_: Exception) { sharesFailed = true } }
        launch { try { usage = vm.settingsUsage() } catch (e: CancellationException) { throw e } catch (_: Exception) { usageFailed = true } }
        vm.app.push.refreshSettings()
    }
    val person = personalPlanProfile(state.profile, state.activeFamily != null, state.billing.plan)
    val name = person.displayName.trim().ifEmpty { "Account" }
    Row(Modifier.fillMaxWidth().impoReadingCard().clickable { panel("account") }.padding(16.dp).testTag("settings.account"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(46.dp).clip(CircleShape).background(Sage), contentAlignment = Alignment.Center) {
            Text(name.take(1).uppercase(), color = Ink, style = MaterialTheme.typography.titleLarge)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            (phone?.number ?: state.account?.email)?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
        }
        if (person.planPro) Text("PRO", style = MaterialTheme.typography.labelMedium, color = Forest, fontWeight = FontWeight.SemiBold)
        Icon(ImpoIcons.ChevronRight, null, Modifier.size(16.dp), tint = Muted)
    }
    Spacer(Modifier.height(10.dp))
    FormSection(settingsSpaceTitle(state.spaceName), settingsSpaceFooter(state.spaceName,
        state.family?.takeIf { it.id == state.activeFamily?.ownerId }?.members)) {
        SettingsValueRow("Agent", state.profile.assistantName.trim().ifEmpty { "Impo" }, ImpoIcons.Sparkles, "agent") { go("assistant") }
        FormDivider()
        SettingsValueRow("Model", ai.impo.client.modelSummary(state.profile.mode, state.profile.model, models.models), ImpoIcons.Gauge, "model") { go("model") }
        FormDivider()
        SettingsValueRow("Usage", usageRowValue(usage, usageFailed), ImpoIcons.ChartPie, "usage") { go("usage") }
        FormDivider()
        SettingsValueRow("Language & region", settingsLanguages(state.profile.languages), ImpoIcons.Globe, "languageRegion") { go("language-region") }
        FormDivider()
        SettingsValueRow(FeatureNames.moments, state.briefSettings?.let { if (it.enabled) "Suggestions on" else "Suggestions off" } ?: "…", ImpoIcons.Aperture, "today") { go("brief-settings") }
        FormDivider()
        SettingsValueRow("Memory", memories?.let(::settingsMemoryCount) ?: if (memoriesFailed) "Unavailable" else "…", ImpoIcons.Brain, "memory") { go("about-you") }
        if (state.vaultEnabled) {
            FormDivider()
            SettingsValueRow("Saved logins", if (state.vaultLoaded) settingsItemCount(state.vaultLogins.size) else "…", ImpoIcons.KeyRound, "logins") { go("saved-logins") }
        }
        FormDivider()
        SettingsValueRow("Shared links", shares?.let(::settingsItemCount) ?: if (sharesFailed) "Unavailable" else "…", ImpoIcons.Link2, "shares") { go("shared-links") }
    }
    FormSection("You", "Yours in every space and on all your devices.") {
        SettingsValueRow("Notifications", if (push.loaded || !notifications) settingsNotifications(push.preferences, state.familyVisible, notifications) else "…", ImpoIcons.Bell, "notifications") { go("notifications") }
        FormDivider()
        SettingsValueRow("Privacy & AI data", state.profile.aiConsent?.let { if (it) "Allowed" else "Not allowed" } ?: "…", ImpoIcons.ShieldCheck, "aiDataSharing") { panel("ai") }
        state.profile.speechInput?.let { choice ->
            FormDivider()
            SettingsValueRow(stringResource(R.string.settings_voice_input), speechInputName(choice), ImpoIcons.Mic, "voiceInput") { panel("voice") }
        }
        FormDivider()
        SettingsValueRow("Group", familyRowDetail(state), ImpoIcons.Users, "family", wideValue = true) { go("family") }
    }
    FormSection(SETTINGS_DEVICE, "Only this phone.") {
        SettingsValueRow("Appearance", appearance, ImpoIcons.Contrast, "appearance") { panel("appearance") }
        FormDivider()
        SettingsValueRow("Permissions", permissionNames.joinToString(", ").ifEmpty { "None allowed" }, ImpoIcons.Lock, "device") { panel("device") }
        FormDivider()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(ImpoIcons.ChartColumn, null, Modifier.size(20.dp), tint = QuietIcon)
            Box(Modifier.weight(1f)) { FormToggle("Usage analytics", analytics, "settings.analytics", change = setAnalytics) }
        }
        if (debug) {
            FormDivider()
            SettingsValueRow("Debug", null, ImpoIcons.Wrench, "debug") { panel("debug") }
        }
    }
    FormSection("Help") {
        SettingsValueRow("Help & support", null, ImpoIcons.CircleHelp, "help") { panel("help") }
        FormDivider()
        SettingsValueRow("About Impo", "Apps and policies", ImpoIcons.Info, "about") { panel("about") }
    }
}

@Composable internal fun SettingsValueRow(label: String, value: String?, icon: ImageVector, tag: String, wideValue: Boolean = false, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = action).padding(vertical = 12.dp).testTag("settings.$tag"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(20.dp), tint = QuietIcon)
        Text(label, style = MaterialTheme.typography.bodyLarge, color = Ink, modifier = if (wideValue) Modifier else Modifier.weight(1f))
        if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = Muted, maxLines = if (wideValue) 1 else 2,
            textAlign = if (wideValue) TextAlign.End else TextAlign.Start, overflow = TextOverflow.Ellipsis,
            modifier = if (wideValue) Modifier.weight(1f) else Modifier.widthIn(max = 138.dp))
        Icon(ImpoIcons.ChevronRight, null, Modifier.size(14.dp), tint = Muted)
    }
}
