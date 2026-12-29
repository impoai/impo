package ai.impo.ui

import ai.impo.R
import ai.impo.client.NetworkTraffic
import ai.impo.client.TrafficCall
import ai.impo.client.TrafficEndpoint
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable internal fun NetworkMeterSection(traffic: NetworkTraffic = NetworkTraffic.shared) {
    var snapshot by remember(traffic) { mutableStateOf(traffic.snapshot()) }
    var open by remember(traffic) { mutableStateOf<String?>(null) }
    LaunchedEffect(traffic) {
        while (isActive) { snapshot = traffic.snapshot(); delay(1_000) }
    }
    val requests = stringResource(R.string.more_requests)
    val received = stringResource(R.string.more_received)
    val cancelled = stringResource(R.string.more_cancelled)
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).testTag("settings.network"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Eyebrow(stringResource(R.string.more_network), Modifier.weight(1f))
            TextButton(onClick = { traffic.reset(); open = null; snapshot = traffic.snapshot() }, modifier = Modifier.testTag("settings.network.reset")) {
                Text(stringResource(R.string.more_reset))
            }
        }
        MeterRow(stringResource(R.string.more_since_reset), trafficElapsed(snapshot.elapsedMs), "settings.network.elapsed")
        MeterRow(requests, snapshot.requests.toString(), "settings.network.requests")
        MeterRow(cancelled, snapshot.cancelled.toString(), "settings.network.cancelled")
        MeterRow(stringResource(R.string.more_per_minute), trafficRate(snapshot.perMinute), "settings.network.rate")
        MeterRow(received, trafficBytes(snapshot.received), "settings.network.received")
        MeterRow(stringResource(R.string.more_sent), trafficBytes(snapshot.sent), "settings.network.sent")
        if (snapshot.endpoints.isNotEmpty()) {
            Row(Modifier.padding(top = 8.dp)) {
                Text("", Modifier.weight(1f))
                Text(requests, style = MaterialTheme.typography.labelSmall, color = Muted, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 64.dp))
                Text(received, style = MaterialTheme.typography.labelSmall, color = Muted, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 72.dp))
            }
            snapshot.endpoints.forEach { endpoint ->
                EndpointRow(endpoint, endpoint.key == open, cancelled) { open = if (open == endpoint.key) null else endpoint.key }
            }
        }
    }
}

@Composable private fun MeterRow(label: String, value: String, tag: String) {
    Row(Modifier.fillMaxWidth().testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = Ink)
    }
}

@Composable private fun EndpointRow(endpoint: TrafficEndpoint, open: Boolean, cancelled: String, toggle: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = toggle).padding(vertical = 4.dp).testTag("settings.network.endpoint"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text(endpoint.key, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, color = Ink, modifier = Modifier.weight(1f))
            Text(trafficCount(endpoint, cancelled), style = MaterialTheme.typography.labelMedium, color = Ink, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 64.dp))
            Text(trafficBytes(endpoint.received), style = MaterialTheme.typography.labelMedium, color = Ink, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 72.dp))
        }
        if (open) endpoint.recent.asReversed().forEach { call ->
            Text(trafficCallLine(call, cancelled), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = Muted,
                modifier = Modifier.padding(start = 12.dp).testTag("settings.network.call"))
        }
    }
}

internal fun trafficBytes(bytes: Long): String = when {
    bytes < 1_000 -> "$bytes B"
    bytes < 1_000_000 -> String.format(Locale.US, "%.1f KB", bytes / 1_000.0)
    bytes < 1_000_000_000 -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
    else -> String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
}

internal fun trafficElapsed(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1_000
    val hours = seconds / 3_600
    return if (hours > 0) String.format(Locale.US, "%d:%02d:%02d", hours, seconds % 3_600 / 60, seconds % 60)
    else String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
}

internal fun trafficRate(perMinute: Double): String = String.format(Locale.US, "%.1f", perMinute)

internal fun trafficDuration(ms: Long?): String = when {
    ms == null -> "…"
    ms < 1_000 -> "$ms ms"
    else -> String.format(Locale.US, "%.1f s", ms / 1_000.0)
}

internal fun trafficCount(endpoint: TrafficEndpoint, cancelled: String): String =
    if (endpoint.cancelled > 0) "${endpoint.count} · $cancelled ${endpoint.cancelled}" else endpoint.count.toString()

internal fun trafficCallLine(call: TrafficCall, cancelled: String, zone: ZoneId = ZoneId.systemDefault()): String {
    val time = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US).withZone(zone).format(Instant.ofEpochMilli(call.startedAt))
    val status = when {
        call.cancelled -> cancelled
        call.status != null -> call.status.toString()
        call.failed -> "✕"
        else -> "…"
    }
    return "$time · $status · ↓${trafficBytes(call.received)} ↑${trafficBytes(call.sent)} · ${trafficDuration(call.durationMs)}"
}
