package ai.impo.ui

import ai.impo.BuildConfig
import ai.impo.modelSummary
import ai.impo.interfaceList
import ai.impo.displayName
import ai.impo.label
import ai.impo.appString
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.impo.client.AccountPlan
import ai.impo.FeatureNames
import ai.impo.client.NotificationPreferences
import ai.impo.client.SpeechInput
import ai.impo.R
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import ai.impo.data.StickerStore
import ai.impo.data.UserSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun settingsSpaceTitle(family: String?) = family?.let { appString(R.string.settings_group_space_1_s, it) } ?: appString(R.string.settings_your_space)
internal val SETTINGS_DEVICE get() = appString(R.string.settings_this_phone)
internal fun settingsMemoryCount(count: Int) = if (count == 0) appString(R.string.settings_no_memories) else ai.impo.appQuantity(R.plurals.settings_memory_count, count, count)
internal fun settingsItemCount(count: Int) = if (count == 0) appString(R.string.common_none) else ai.impo.interfaceInteger(count)
internal fun settingsNotificationCategories(family: Boolean) = listOf(
    "chat" to appString(R.string.settings_main_chat_replies), "tasks" to appString(R.string.settings_task_replies), "brief" to FeatureNames.moments,
    "scheduledTasks" to appString(R.string.common_triggers), "reminders" to appString(R.string.common_reminders), "gadgets" to appString(R.string.settings_shared_gadgets),
) + if (family) listOf("family" to appString(R.string.common_group)) else emptyList()
internal fun settingsNotifications(preferences: NotificationPreferences, family: Boolean, allowed: Boolean): String {
    if (!allowed) return appString(R.string.settings_off_on_this_phone)
    val values = settingsNotificationCategories(family).map { preferences.enabled(it.first) }
    return when { values.all { it } -> appString(R.string.settings_all_on); values.none { it } -> appString(R.string.settings_all_off); else -> appString(R.string.settings_some_off) }
}
@Composable internal fun speechInputName(value: String): String =
    stringResource(if (value == SpeechInput.DOUBAO) R.string.speech_input_doubao else R.string.speech_input_gemini)
internal fun settingsYouRows(voice: Boolean) = listOfNotNull(appString(R.string.common_notifications), appString(R.string.common_privacy_ai_data),
    appString(R.string.settings_voice_input).takeIf { voice }, appString(R.string.stickers_my_stickers))
internal object AppLanguage {
    private const val PER_APP_SDK = 33
    fun perApp(sdk: Int) = sdk >= PER_APP_SDK
    fun name() = appString(R.string.nav_shell_app_language_name)
    fun footer(sdk: Int) = appString(if (perApp(sdk)) R.string.nav_shell_app_language_footer else R.string.nav_shell_app_language_footer_phone)
}
internal fun settingsDeviceRows() = listOf(appString(R.string.common_appearance), appString(R.string.chat_read_replies_aloud), appString(R.string.settings_permissions),
    appString(R.string.storage_title))
internal fun settingsPrivacyRows() = listOf(appString(R.string.rewind_audio_choice_rewind_audio),
    appString(R.string.settings_usage_analytics), appString(R.string.settings_privacy_policy))
internal fun settingsAboutRows() = listOf(appString(R.string.settings_impo_on_your_other_devices), appString(R.string.settings_privacy_policy),
    appString(R.string.settings_terms_of_service), appString(R.string.settings_open_source_notices), appString(R.string.settings_debug))
internal fun settingsDebugValue(debug: Boolean) = if (debug) appString(R.string.common_on) else appString(R.string.common_off)
internal fun settingsPlanTier(plan: AccountPlan?): String? = when (plan?.tier) {
    "pro" -> appString(R.string.pro_plan_pro)
    "free" -> appString(R.string.settings_free)
    else -> null
}
internal fun settingsPanelParent(panel: String?): String? = when (panel) {
    "notices", "debug" -> "about"
    "planUsage" -> "plan"
    else -> null
}
/** A Family's effective plan must never become the person's account plan. */
internal fun personalPlanProfile(profile: UserSettings, family: Boolean, plan: AccountPlan?): UserSettings = when {
    !family -> profile
    plan != null -> profile.copy(planPro = plan.isPro, planExpiresAt = plan.expiresAt, planWillRenew = plan.willRenew == true,
        planStore = plan.store, planSince = plan.since, planEnvironment = plan.environment, planOtherStores = plan.otherStores)
    family -> profile.copy(planPro = false, planExpiresAt = null, planWillRenew = false, planStore = null, planSince = null, planEnvironment = null, planOtherStores = null)
    else -> profile
}

/** Compact native rows keep the same labels, order and ownership as contracts/settings.md. */
@Composable internal fun SettingsIndex(
    vm: AppViewModel, state: AppState, notifications: Boolean, permissionNames: List<String>,
    appearance: String, panel: (String) -> Unit, go: (String) -> Unit, appLanguage: () -> Unit,
) {
    val context = LocalContext.current
    val push by vm.app.push.state.collectAsStateWithLifecycle()
    val phone by vm.auth.phone.collectAsStateWithLifecycle()
    val updates by vm.app.updates.page.collectAsStateWithLifecycle()
    val owner = state.account?.contextScope
    LaunchedEffect(owner) { vm.app.push.refreshSettings() }
    val person = personalPlanProfile(state.profile, state.activeFamily != null, state.billing.plan)
    val name = person.displayName.trim().ifEmpty { stringResource(R.string.common_account) }
    Row(Modifier.fillMaxWidth().impoReadingCard().clickable { panel("account") }.padding(16.dp).testTag("settings.account"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PersonAvatar(name, ownImageUrl(state), 46.dp, Modifier.testTag("settings.account.photo"))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            (phone?.number ?: state.account?.email)?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
        }
        if (person.planPro) Text(stringResource(R.string.common_pro_badge), style = MaterialTheme.typography.labelMedium,
            color = LocalImpoColors.current.onForest, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.background(Forest, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp))
        Icon(ImpoIcons.ChevronRight, null, Modifier.size(16.dp), tint = Muted)
    }
    Spacer(Modifier.height(10.dp))
    FormSection { SettingsValueRow(stringResource(R.string.settings_impo_pro), settingsPlanTier(state.billing.plan), ImpoIcons.Crown, "plan") { panel("plan") } }
    FormSection(stringResource(R.string.common_you), stringResource(R.string.settings_yours_in_every_space_and)) {
        SettingsValueRow(stringResource(R.string.common_notifications), if (push.loaded || !notifications) settingsNotifications(push.preferences, state.familyVisible, notifications) else "…", ImpoIcons.Bell, "notifications") { go("notifications") }
        FormDivider()
        SettingsValueRow(stringResource(R.string.common_privacy_ai_data), state.profile.aiConsent?.let { if (it) stringResource(R.string.settings_allowed) else stringResource(R.string.settings_not_allowed) } ?: "…", ImpoIcons.ShieldCheck, "aiDataSharing") { panel("ai") }
        FormDivider()
        SettingsValueRow(stringResource(R.string.settings_voice_input), state.profile.speechInput?.let { speechInputName(it) },
            ImpoIcons.Mic, "voiceInput") { panel("voice") }
        FormDivider()
        StickersRow(owner)
    }
    FormSection(SETTINGS_DEVICE, stringResource(R.string.settings_only_this_phone)) {
        SettingsValueRow(stringResource(R.string.nav_shell_app_language), AppLanguage.name(), ImpoIcons.Globe, "appLanguage", external = true, action = appLanguage)
        Text(AppLanguage.footer(android.os.Build.VERSION.SDK_INT), color = Muted, style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(start = 32.dp, bottom = 12.dp).testTag("settings.appLanguage.footer"))
        TextSizeRow { panel("textSize") }
        FormDivider()
        SettingsValueRow(stringResource(R.string.common_appearance), appearance, ImpoIcons.Contrast, "appearance") { panel("appearance") }
        FormDivider()
        AutoReadSetting()
        FormDivider()
        SettingsValueRow(stringResource(R.string.settings_permissions), interfaceList(permissionNames).ifEmpty { appString(R.string.settings_none_allowed) }, ImpoIcons.Lock, "device") { panel("device") }
        FormDivider()
        SettingsValueRow(stringResource(R.string.storage_title), null, ImpoIcons.Folder, "storage") { panel("storage") }
        FormDivider()
        SettingsValueRow(stringResource(R.string.updates_title),
            updates.available?.let { stringResource(R.string.updates_available_value, it.version) },
            ImpoIcons.Download, "updates") { panel("updates") }
        Text(stringResource(R.string.updates_installed, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, appChannel), color = Muted,
            style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 32.dp, bottom = 12.dp).testTag("settings.updates.installed"))
    }
    FormSection(stringResource(R.string.common_help)) {
        SettingsValueRow(stringResource(R.string.settings_help_support), null, ImpoIcons.CircleHelp, "help") { panel("help") }
        FormDivider()
        SettingsValueRow(stringResource(R.string.settings_rate_impo), null, ImpoIcons.Star, "rateImpo", external = true) { openPlayReviewListing(context) }
        FormDivider()
        SettingsValueRow(stringResource(R.string.settings_about_impo), stringResource(R.string.settings_apps_and_policies), ImpoIcons.Info, "about") { panel("about") }
    }
}

@Composable private fun StickersRow(owner: String?) {
    val saved by StickerStore.saved.collectAsStateWithLifecycle()
    val limit by StickerStore.limit.collectAsStateWithLifecycle()
    LaunchedEffect(owner) { StickerStore.loadSaved() }
    SettingsValueRow(stringResource(R.string.stickers_my_stickers), settingsStickerCount(saved.size, limit), ImpoIcons.Smile, "stickers", action = StickerStore::manage)
}

internal fun settingsStickerCount(count: Int, limit: Int): String? = if (count == 0) null else "$count / $limit"

@Composable private fun AutoReadSetting() {
    val context = LocalContext.current
    val autoRead = remember { AutoReadSwitch.of(context) }
    val on by autoRead.on.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(ImpoIcons.Volume2, null, Modifier.size(20.dp), tint = QuietIcon)
        Box(Modifier.weight(1f)) {
            FormToggle(stringResource(R.string.chat_read_replies_aloud), on, "chat.autoRead") { enabled ->
                if (enabled != autoRead.on.value) autoRead.toggle { ReplySpeech.stop() }
            }
        }
    }
}

@Composable internal fun UsageAnalyticsSetting(enabled: Boolean, change: (Boolean) -> Unit) {
    FormSection(footer = stringResource(R.string.settings_usage_analytics_hint)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(ImpoIcons.ChartColumn, null, Modifier.size(20.dp), tint = QuietIcon)
            Box(Modifier.weight(1f)) { FormToggle(stringResource(R.string.settings_usage_analytics), enabled, "settings.analytics", change = change) }
        }
    }
}

@Composable internal fun AgentLanguageRegionRow(open: () -> Unit) {
    FormSection { SettingsValueRow(stringResource(R.string.agent_language_region), null, ImpoIcons.Globe, "languageRegion", tagPrefix = "agent", action = open) }
}

@Composable internal fun SettingsValueRow(label: String, value: String?, icon: ImageVector, tag: String, external: Boolean = false,
    tagPrefix: String = "settings", action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = action).padding(vertical = 12.dp).testTag("$tagPrefix.$tag"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(20.dp), tint = QuietIcon)
        SettingsLabelAndValue(Modifier.weight(1f), { Text(label, style = MaterialTheme.typography.bodyLarge, color = Ink) },
            value?.let { shown -> { Text(shown, style = MaterialTheme.typography.bodyMedium, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis) } })
        Icon(if (external) ImpoIcons.ArrowUpRight else ImpoIcons.ChevronRight, null, Modifier.size(14.dp), tint = Muted)
    }
}

internal object SettingsRowFit {
    val ValueMax = 138.dp
    val Gap = 12.dp

    fun beside(width: Int, labelWord: Int, value: Int, gap: Int): Boolean = labelWord + gap + value <= width
}

@Composable private fun SettingsLabelAndValue(modifier: Modifier, label: @Composable () -> Unit, value: (@Composable () -> Unit)?) {
    Layout(listOf<@Composable () -> Unit>(label, value ?: {}), modifier) { (labels, values), constraints ->
        val width = constraints.maxWidth
        val gap = SettingsRowFit.Gap.roundToPx()
        val labelText = labels.first()
        val valueText = values.firstOrNull()
        val valueWidth = valueText?.maxIntrinsicWidth(Constraints.Infinity)?.coerceAtMost(SettingsRowFit.ValueMax.roundToPx()) ?: 0
        if (valueText == null || SettingsRowFit.beside(width, labelText.minIntrinsicWidth(Constraints.Infinity), valueWidth, gap)) {
            val shown = valueText?.measure(Constraints(maxWidth = valueWidth))
            val name = labelText.measure(Constraints(maxWidth = (width - (shown?.let { it.width + gap } ?: 0)).coerceAtLeast(0)))
            val height = maxOf(name.height, shown?.height ?: 0)
            layout(width, height) {
                name.place(0, (height - name.height) / 2)
                shown?.place(width - shown.width, (height - shown.height) / 2)
            }
        } else {
            val name = labelText.measure(Constraints(maxWidth = width))
            val shown = valueText.measure(Constraints(maxWidth = width))
            val top = 2.dp.roundToPx()
            layout(width, name.height + top + shown.height) { name.place(0, 0); shown.place(0, name.height + top) }
        }
    }
}
