package ai.impo.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import ai.impo.client.ConversationMessage
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

internal data class ChatDayContext(val today: LocalDate, val zone: ZoneId) {
    companion object {
        fun current(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()) =
            ChatDayContext(now.atZone(zone).toLocalDate(), zone)
    }
}

private val chatDayFormat = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)

/** Presentation only: keep the supplied message order, identities and timestamps intact. */
internal fun chatDayLabels(messages: List<ConversationMessage>, context: ChatDayContext): Map<String, String> {
    var previous: LocalDate? = null
    return buildMap {
        for (message in messages) {
            val timestamp = message.createdAt ?: continue
            val day = runCatching { Instant.parse(timestamp).atZone(context.zone).toLocalDate() }.getOrNull() ?: continue
            if (day != previous) put(message.id, when (day) {
                context.today -> "Today"
                context.today.minusDays(1) -> "Yesterday"
                else -> chatDayFormat.format(day)
            })
            previous = day
        }
    }
}

internal fun millisUntilNextChatDay(now: Instant, zone: ZoneId): Long =
    Duration.between(now, now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()).toMillis().coerceAtLeast(1)

/** Observe civil-clock changes only while the screen is resumed; no background work is scheduled. */
@Composable internal fun rememberChatDayContext(): ChatDayContext {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val value by produceState(ChatDayContext.current(), context, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val changes = Channel<Unit>(Channel.CONFLATED)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) { changes.trySend(Unit) }
            }
            ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            try {
                while (isActive) {
                    val now = Instant.now()
                    val zone = ZoneId.systemDefault()
                    value = ChatDayContext.current(now, zone)
                    withTimeoutOrNull(millisUntilNextChatDay(now, zone)) { changes.receive() }
                }
            } finally {
                context.unregisterReceiver(receiver)
                changes.close()
            }
        }
    }
    return value
}

@Composable internal fun ChatDaySeparator(label: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(bottom = 20.dp).semantics(mergeDescendants = true) { heading() },
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), thickness = .5.dp, color = Border)
        Text(label, color = Muted, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
        HorizontalDivider(Modifier.weight(1f), thickness = .5.dp, color = Border)
    }
}

internal class ChatDayPresentation {
    var ids: List<String> = emptyList()
    var labels: Map<String, String> = emptyMap()
    val heights = mutableMapOf<String, Int>()
}

internal data class ChatDayScrollAnchor(val index: Int, val scrollOffset: Int)
