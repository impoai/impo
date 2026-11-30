package ai.impo.ui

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import ai.impo.client.Usage
import ai.impo.client.FamilyText
import ai.impo.data.AppState
import ai.impo.data.AppViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal fun usagePercentText(percent: Int) = "${percent.coerceIn(0, 100)}% used"
internal fun usageRowValue(usage: Usage?, failed: Boolean) = usage?.let { usagePercentText(it.percent) } ?: if (failed) "Unavailable" else "…"
internal fun usageResetText(resetsAt: String, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
    runCatching {
        val at = Instant.parse(resetsAt).atZone(zone)
        "Resets ${at.format(DateTimeFormatter.ofPattern("EEEE", locale))} ${at.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))}"
    }.getOrDefault("")
internal fun usageFooter(pro: Boolean, group: Boolean = false) = if (group) {
    "The group owner's Personal space and all their groups share this subscription and weekly allowance."
} else {
    FamilyText.sharedBilling + if (pro) "" else " Impo Pro includes more every week."
}

@Composable internal fun UsageScreen(vm: AppViewModel, state: AppState, back: () -> Unit) {
    key(state.account?.contextScope) { UsagePage(vm, state, back) }
}

@Composable private fun UsagePage(vm: AppViewModel, state: AppState, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var usage by remember { mutableStateOf<Usage?>(null) }
    var failed by remember { mutableStateOf(false) }
    fun load() {
        scope.launch {
            try { usage = vm.settingsUsage(); failed = false }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
        }
    }
    OnResume { load() }
    Column(Modifier.fillMaxSize().testTag("usage")) {
        PageHeader("Usage", back = back, space = settingsSpaceTitle(state.spaceName))
        Column(Modifier.frostedScrollEdges().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 12.dp)) {
            val current = usage
            when {
                current != null -> FormSection(footer = usageFooter(state.profile.planPro, current.isGroupUsage)) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (current.isGroupUsage) "Group owner's usage" else "This week", style = MaterialTheme.typography.bodyLarge, color = Ink, modifier = Modifier.weight(1f))
                            Text(usagePercentText(current.percent), style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.testTag("usage.percent"))
                        }
                        LinearProgressIndicator(progress = { current.percent.coerceIn(0, 100) / 100f }, modifier = Modifier.fillMaxWidth().testTag("usage.bar"),
                            color = if (current.usesLighterModel) MaterialTheme.colorScheme.error else Forest, trackColor = Border)
                        Text(usageResetText(current.resetsAt), style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.testTag("usage.resets"))
                        if (current.usesLighterModel) {
                            val notice = if (current.isGroupUsage) "The group owner's weekly allowance is used up. Impo uses a lighter model until it resets."
                                else "This week's usage is used up. Impo uses a lighter model until it resets."
                            Text(notice, style = MaterialTheme.typography.labelMedium, color = Ink)
                        }
                        current.breakdown?.let { breakdown ->
                            Text("Personal · ${breakdown.personalPercent}% of allowance", style = MaterialTheme.typography.labelMedium, color = Muted)
                            Text("Groups you own · ${breakdown.groupsPercent}% of allowance", style = MaterialTheme.typography.labelMedium, color = Muted)
                        }
                    }
                }
                failed -> Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Usage is unavailable right now.", color = Muted, modifier = Modifier.testTag("usage.error"))
                    SecondaryCapsule("Try again", { failed = false; load() }, Modifier.testTag("usage.retry"), fill = false)
                }
                else -> Text("Loading…", color = Muted, modifier = Modifier.padding(16.dp).testTag("usage.loading"))
            }
        }
    }
}
