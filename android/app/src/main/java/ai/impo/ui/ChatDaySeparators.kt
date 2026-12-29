package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.interfaceLocale
import ai.impo.localePattern
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import ai.impo.client.ConversationRow
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

internal data class ChatTimeContext(val today: LocalDate, val zone: ZoneId, val hour24: Boolean, val locale: java.util.Locale = java.util.Locale.US) {
    companion object {
        fun current(now: Instant, zone: ZoneId, hour24: Boolean, locale: java.util.Locale = java.util.Locale.US) =
            ChatTimeContext(now.atZone(zone).toLocalDate(), zone, hour24, locale)
    }
}

private const val ChatTimeLabelGapSeconds = 300L

internal class ChatRowKeys(rows: List<ConversationRow>) {
    val keys: List<String> = rows.map { it.key }
    private val keyById = rows.associate { it.message.id to it.key }
    private val idByKey = rows.associate { it.key to it.message.id }

    fun key(id: String) = keyById[id] ?: id
    fun messageId(key: String) = idByKey[key] ?: key
}

internal fun chatTimeRows(rows: List<ConversationRow>): List<Pair<String, String?>> = rows.map { it.key to it.shownAt }

/** Presentation only: keep the supplied message order, identities and timestamps intact. */
internal fun chatTimeLabels(rows: List<Pair<String, String?>>, context: ChatTimeContext): Map<String, String> {
    var last: ZonedDateTime? = null
    return buildMap {
        for ((id, createdAt) in rows) {
            val timestamp = createdAt ?: continue
            val time = runCatching { Instant.parse(timestamp).atZone(context.zone) }.getOrNull() ?: continue
            val previous = last
            if (previous != null && time.toLocalDate() == previous.toLocalDate() &&
                Duration.between(previous.toInstant(), time.toInstant()).seconds < ChatTimeLabelGapSeconds) continue
            put(id, timeLabelText(time, context))
            last = time
        }
    }
}

internal fun chatTimeLabel(createdAt: String?, context: ChatTimeContext): String? =
    createdAt?.let { runCatching { Instant.parse(it).atZone(context.zone) }.getOrNull() }?.let { timeLabelText(it, context) }

private fun timeLabelText(time: ZonedDateTime, context: ChatTimeContext): String {
    val day = time.toLocalDate()
    val locale = context.locale
    val clock = time.format(localePattern(if (context.hour24) "Hm" else "hm", locale))
    val daysAgo = context.today.toEpochDay() - day.toEpochDay()
    return when {
        daysAgo <= 0 -> clock
        daysAgo == 1L -> appString(R.string.chat_day_yesterday_time, clock)
        daysAgo < 7 -> appString(R.string.chat_day_date_time, day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, locale), clock)
        else -> appString(R.string.chat_day_date_time, day.format(localePattern(if (day.year == context.today.year) "Md" else "yMd", locale)), clock)
    }
}

internal fun millisUntilNextChatDay(now: Instant, zone: ZoneId): Long =
    Duration.between(now, now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()).toMillis().coerceAtLeast(1)

/** Observe civil-clock changes only while the screen is resumed; no background work is scheduled. */
@Composable internal fun rememberChatTimeContext(): ChatTimeContext {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val initial = remember(context) { ChatTimeContext.current(Instant.now(), ZoneId.systemDefault(), DateFormat.is24HourFormat(context), interfaceLocale()) }
    val value by produceState(initial, context, lifecycle) {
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
                    value = ChatTimeContext.current(now, zone, DateFormat.is24HourFormat(context), interfaceLocale())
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

@Composable internal fun ChatTimeLabel(label: String, modifier: Modifier = Modifier) {
    // A small capsule in the card colour keeps the label readable on the frosted background (contracts/frosted-look.md).
    Box(modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
        val colors = LocalImpoColors.current
        Text(label, Modifier.background(colors.card, CircleShape).border(0.5.dp, colors.glassEdge, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp).semantics { heading() },
            color = Muted, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1)
    }
}

internal const val ChatBottomKey = "chat:bottom"

internal fun chatListKeys(messages: List<String>, older: Boolean, opening: Boolean, header: Boolean,
    gaps: Map<Int, List<ai.impo.client.SyncGap>> = emptyMap()): List<String> = buildList {
    add(ChatBottomKey)
    for (index in messages.size downTo 0) {
        if (index < messages.size) add(messages[index])
        gaps[index]?.asReversed()?.forEach { add(chatGapKey(it)) }
    }
    if (older) add("older")
    if (opening) add("opening")
    if (header) add("header")
}

internal fun chatGapKey(gap: ai.impo.client.SyncGap) = "gap.${gap.beforeSequence}"

internal class ChatViewport {
    var keys: List<String> = emptyList()

    fun preserveOnChange(next: List<String>, visible: List<Pair<Any, Int>>): ChatDayScrollAnchor? {
        if (keys == next) return null
        val (key, offset) = visible.firstOrNull { (key, _) ->
            key is String && key != ChatBottomKey && key in next
        } ?: return null
        return ChatDayScrollAnchor(next.indexOfFirst { it == key }, -offset)
    }
}

internal data class ChatDayScrollAnchor(val index: Int, val scrollOffset: Int)

internal const val OlderAutoLoadRows = 3

internal fun nearConversationStart(totalRows: Int, lastVisibleIndex: Int?) =
    lastVisibleIndex != null && totalRows - 1 - lastVisibleIndex <= OlderAutoLoadRows
