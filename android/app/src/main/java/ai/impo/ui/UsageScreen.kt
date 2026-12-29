package ai.impo.ui

import ai.impo.appString
import ai.impo.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import ai.impo.client.BoostRules
import ai.impo.client.GroupUsageRules
import ai.impo.client.Usage
import ai.impo.client.UsageWhy
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal fun usagePercentage(percent: Int): String = java.text.NumberFormat.getPercentInstance(ai.impo.interfaceLocale()).format(percent / 100.0)

internal fun usagePercentText(percent: Int) = appString(R.string.usage_1_s_used, usagePercentage(percent.coerceIn(0, 100)))
internal fun usageRowValue(usage: Usage?, failed: Boolean) = usage?.let { usagePercentText(it.percent) } ?: if (failed) appString(R.string.common_unavailable) else "…"
internal fun weekMoment(at: String, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = ai.impo.interfaceLocale()): Pair<String, String>? =
    runCatching {
        val local = Instant.parse(at).atZone(zone)
        local.format(DateTimeFormatter.ofPattern("EEEE", locale)) to local.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))
    }.getOrNull()
internal fun usageResetText(resetsAt: String, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = ai.impo.interfaceLocale()): String =
    weekMoment(resetsAt, zone, locale)?.let { (day, time) -> appString(R.string.usage_resets_1_s_2_s, day, time) }.orEmpty()
internal fun usageUsedUpNotice(group: Boolean) = appString(if (group) R.string.usage_group_used_up else R.string.usage_this_weeks_usage_is_used)
internal fun usageWhyText(why: UsageWhy) = when (why) {
    UsageWhy.Lighter -> usageUsedUpNotice(true)
    UsageWhy.Images -> appString(R.string.usage_group_spent_images)
    UsageWhy.NoRoom -> appString(R.string.usage_group_no_image)
}
internal fun usageFooter(group: Boolean) = appString(if (group) R.string.usage_group_footer else R.string.usage_personal_footer)

internal class SpaceRead<T>(private val scope: CoroutineScope, private val read: suspend () -> T) {
    private var shown by mutableStateOf<T?>(null)
    private var started = 0
    private var answered = 0
    var value: T?
        get() = shown
        set(next) { started += 1; answered = started; shown = next }
    var failed by mutableStateOf(false)
    suspend fun fresh(): T {
        started += 1
        val turn = started
        val answer = read()
        if (turn > answered) { answered = turn; shown = answer }
        failed = false
        return answer
    }
    fun load() {
        scope.launch {
            try {
                fresh()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
    }
}

@Composable internal fun <T> rememberSpaceRead(vm: AppViewModel, key: Any?, read: suspend () -> T): SpaceRead<T> {
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(read)
    val reader = remember(key) { SpaceRead(scope) { latest() } }
    OnResume { reader.load() }
    LaunchedEffect(reader) { vm.familyChanges.collect { reader.load() } }
    return reader
}

@Composable internal fun rememberUsageClock(resetsAt: String?): Instant {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(Instant.now(), resetsAt, lifecycle) {
        value = Instant.now()
        if (resetsAt != null) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            value = Instant.now()
            while (true) {
                delay((GroupUsageRules.nextLook(resetsAt, value) ?: break).toMillis())
                value = Instant.now()
            }
        }
    }
    return now
}

@Composable internal fun UsageScreen(vm: AppViewModel, state: AppState, go: (String) -> Unit, back: () -> Unit) {
    key(state.account?.contextScope) {
        Column(Modifier.fillMaxSize().testTag("usage")) {
            PageHeader(appString(R.string.usage_usage), back = back, space = settingsSpaceTitle(state.spaceName))
            Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 12.dp)) {
                val owner = state.activeFamily?.ownerId
                if (owner != null) GroupUsage(vm, state, owner, go) else PersonalUsage(vm, state, go)
            }
        }
    }
}

@Composable internal fun PersonalUsage(vm: AppViewModel, state: AppState, go: (String) -> Unit) {
    val usage = rememberSpaceRead(vm, state.account?.id) { vm.settingsAccountUsage() }
    val mine = rememberSpaceRead(vm, state.account?.id) { vm.myBoosts() }
    UsageCard(usage, group = false)
    mine.value?.let { boosts ->
        YourBoosts(vm, state, boosts, go, Modifier.padding(top = 12.dp)) { mine.value = it }
    }
    if (usage.value != null || mine.value != null) UsageFooter(group = false)
}

@Composable private fun GroupUsage(vm: AppViewModel, state: AppState, ownerId: String, go: (String) -> Unit) {
    val usage = rememberSpaceRead(vm, ownerId) { vm.groupUsage(ownerId) }
    val boosts = rememberSpaceRead(vm, ownerId) { vm.groupBoosts(ownerId) }
    UsageCard(usage, group = true)
    val count = usage.value?.boosts ?: boosts.value?.boosts?.size
    FormSection(modifier = Modifier.padding(top = 12.dp)) {
        if (count != null) {
            Row(Modifier.fillMaxWidth().padding(vertical = 14.dp).testTag("usage.boost.state"), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BoostBadge(count > 0, size = 18.dp)
                Text(boostStateText(count), style = MaterialTheme.typography.bodyLarge, color = Ink)
            }
            FormDivider()
        }
        boosts.value?.let { read ->
            BoostRules.boosters(read.boosts).forEach { booster ->
                BoosterRow(state, booster)
                FormDivider()
            }
        }
        SettingsValueRow(appString(R.string.boost_name), null, ImpoIcons.Zap, "boost", tagPrefix = "usage") { go(GroupRoutes.BOOST) }
    }
    if (usage.value != null || boosts.value != null) UsageFooter(group = true)
}

@Composable internal fun UsageCard(usage: SpaceRead<Usage>, group: Boolean) {
    val current = usage.value
    val now = rememberUsageClock(current?.resetsAt?.takeIf { group })
    when {
        current != null -> FormSection {
            Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(appString(R.string.usage_this_week), style = MaterialTheme.typography.bodyLarge, color = Ink, modifier = Modifier.weight(1f))
                    Text(usagePercentText(current.percent), style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.testTag("usage.percent"))
                }
                LinearProgressIndicator(progress = { current.percent.coerceIn(0, 100) / 100f }, modifier = Modifier.fillMaxWidth().testTag("usage.bar"),
                    color = if (current.usesLighterModel) MaterialTheme.colorScheme.error else Forest, trackColor = Border, gapSize = 0.dp, drawStopIndicator = {})
                Text(usageResetText(current.resetsAt), style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.testTag("usage.resets"))
                val why = if (group) GroupUsageRules.why(current, now)?.let(::usageWhyText) else if (current.usesLighterModel) usageUsedUpNotice(false) else null
                if (why != null) Text(why, style = MaterialTheme.typography.labelMedium, color = Ink, modifier = Modifier.testTag("usage.usedUp"))
            }
        }
        usage.failed -> Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(appString(R.string.usage_usage_is_unavailable_right_now), color = Muted, modifier = Modifier.testTag("usage.error"))
            SecondaryCapsule(appString(R.string.common_try_again), { usage.failed = false; usage.load() }, Modifier.testTag("usage.retry"), fill = false)
        }
        else -> Text(appString(R.string.common_loading), color = Muted, modifier = Modifier.padding(16.dp).testTag("usage.loading"))
    }
}

@Composable private fun UsageFooter(group: Boolean) {
    Text(usageFooter(group), color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("usage.footer"))
}
