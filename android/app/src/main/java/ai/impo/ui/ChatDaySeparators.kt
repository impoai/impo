package ai.impo.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import ai.impo.client.ConversationMessage
import ai.impo.client.ConversationRows
import ai.impo.client.OutgoingMessage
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
internal fun chatDayLabels(messages: List<ConversationMessage>, context: ChatDayContext): Map<String, String> =
    datedDayLabels(messages.map { it.id to it.createdAt }, context)

internal fun outgoingRowKey(row: OutgoingMessage) = "outgoing:${row.delivery.clientId}"

internal fun chatDayLabels(rows: ConversationRows, context: ChatDayContext): Map<String, String> =
    datedDayLabels(rows.listed.map { it.id to it.createdAt } + rows.local.map { outgoingRowKey(it) to it.createdAt } +
        rows.held.map { it.id to it.createdAt }, context)

private fun datedDayLabels(rows: List<Pair<String, String?>>, context: ChatDayContext): Map<String, String> {
    var previous: LocalDate? = null
    return buildMap {
        for ((id, createdAt) in rows) {
            val timestamp = createdAt ?: continue
            val day = runCatching { Instant.parse(timestamp).atZone(context.zone).toLocalDate() }.getOrNull() ?: continue
            if (day != previous) put(id, when (day) {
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
    Box(modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp), contentAlignment = Alignment.Center) {
    Text(label, color = Muted, fontSize = 11.sp, lineHeight = 16.sp, textAlign = TextAlign.Center,
        modifier = Modifier.background(LocalImpoColors.current.card, CircleShape).padding(horizontal = 12.dp, vertical = 4.dp).semantics { heading() })
    }
}

internal class ChatDayPresentation {
    var ids: List<String> = emptyList()
    var labels: Map<String, String> = emptyMap()
    val heights = mutableMapOf<String, Int>()
}

internal data class ChatDayScrollAnchor(val index: Int, val scrollOffset: Int)

/** Rows above the first visible one at which reading upward loads the earlier page. */
internal const val OlderAutoLoadRows = 3

/**
 * Where the conversation list must scroll after an earlier page was prepended so that the first
 * visible message stays at the same screen offset. Null when nothing was prepended or no earlier
 * message row was visible. [visible] holds each visible row's key and offset, top first;
 * [leadingRows] counts the rows before the first message in the new list; [removedHeading] is the
 * height of a day heading the prepend removed from that message.
 */
internal fun prependScrollAnchor(previousIds: List<String>, ids: List<String>, visible: List<Pair<Any, Int>>, leadingRows: Int,
    removedHeading: (String) -> Int = { 0 }): ChatDayScrollAnchor? {
    val previousFirst = previousIds.firstOrNull() ?: return null
    if (ids.indexOf(previousFirst) <= 0) return null
    val previous = previousIds.toHashSet()
    val (key, offset) = visible.firstOrNull { (key, _) -> key is String && key in previous } ?: return null
    val id = key as String
    val index = ids.indexOf(id).takeIf { it >= 0 } ?: return null
    return ChatDayScrollAnchor(index + leadingRows, -offset - removedHeading(id))
}
