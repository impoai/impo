package ai.impo.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/*
 * contracts/sync.md: the app fetches data when the server says it changed, never on a timer.
 * Everything here is pure or transport-only; the ViewModel decides what a notice refreshes.
 */

/**
 * One event of `GET /events`. [Version] and [Changed] describe the owner the stream is open for; [SessionChanged] is a
 * person event, which carries no version and is not replayed (contracts/sync.md, Person events). A `notice` is for a
 * running Desktop app only (contracts/notifications.md, Desktop notice), so this client ignores it like any unknown event.
 */
sealed interface SyncEvent {
    /** The first event of every connection: the account's current data version. */
    data class Version(val version: Long) : SyncEvent
    /** A committed change; empty [resources] means anything may have changed. */
    data class Changed(val version: Long, val resources: Set<String>, val deviceId: String? = null) : SyncEvent
    /**
     * The `readState` event: one of the person's cursors or followed sessions changed, in any space. [lastReadSeq] is
     * the cursor after one of their devices moved it; null when an item arrived or the person began to follow.
     */
    data class SessionChanged(val sessionId: String, val ownerId: String? = null, val lastReadSeq: Int? = null) : SyncEvent
    data class PresenceChanged(val person: MemberPresence) : SyncEvent
    /**
     * The account's message sync version (contracts/message-sync.md), on a stream opened with `Impo-Message-Sync: 1`:
     * on connection and when it advances. A wake-up for the sync engine; it never moves [Version]'s data version.
     */
    data class MessageSync(val version: Long) : SyncEvent
}

/** One SSE message with its event name ("message" when the server names none). */
data class SseMessage(val event: String, val data: String)

/** SSE framing with event names, on bytes so UTF-8 and CRLF splits are safe. Comment lines (keepalives) yield nothing. */
class SseMessageParser(private val maximumEventBytes: Int = 65_536) {
    private val line = ByteArrayOutputStream()
    private val dataLines = mutableListOf<String>()
    private var event = ""
    private var size = 0
    private var skipLF = false
    fun feed(bytes: ByteArray, count: Int = bytes.size): List<SseMessage> {
        require(count in 0..bytes.size)
        val messages = mutableListOf<SseMessage>()
        for (index in 0 until count) {
            val byte = bytes[index].toInt() and 255
            if (skipLF) { skipLF = false; if (byte == 10) continue }
            if (byte == 10 || byte == 13) { skipLF = byte == 13; endLine()?.let(messages::add) }
            else {
                line.write(byte)
                if (line.size() + size > maximumEventBytes) throw ProtocolException("SSE event exceeds limit")
            }
        }
        return messages
    }
    private fun endLine(): SseMessage? {
        val bytes = line.toByteArray()
        line.reset()
        val text = try { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().removePrefix("﻿") }
            catch (_: java.nio.charset.CharacterCodingException) { throw ProtocolException("Invalid UTF-8 in SSE") }
        if (text.isEmpty()) {
            val message = if (dataLines.isEmpty()) null else SseMessage(event.ifEmpty { "message" }, dataLines.joinToString("\n"))
            dataLines.clear(); event = ""; size = 0
            return message
        }
        if (text.startsWith(':')) return null
        val field = text.substringBefore(':')
        val value = if (':' in text) text.substringAfter(':').removePrefix(" ") else ""
        size += value.length + 1
        if (size > maximumEventBytes) throw ProtocolException("SSE event exceeds limit")
        when (field) { "event" -> event = value; "data" -> dataLines += value }
        return null
    }
}

/** The sync event an SSE message carries; null for an event this client does not use. */
fun decodeSyncEvent(message: SseMessage): SyncEvent? {
    if (message.event !in setOf("version", "changed", "readState", "messageSync", "presence")) return null
    val data = try { ProtocolJson.parseToJsonElement(message.data).jsonObject } catch (_: Exception) { throw ProtocolException("Invalid sync event") }
    fun text(name: String): String? = (data[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    if (message.event == "presence") {
        val userId = text("userId") ?: throw ProtocolException("Presence event without member")
        val online = (data["online"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            ?: throw ProtocolException("Presence event without online state")
        return SyncEvent.PresenceChanged(MemberPresence(userId, online))
    }
    if (message.event == "readState") {
        val seq = (data["lastReadSeq"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it >= 0 }
        return SyncEvent.SessionChanged(text("sessionId") ?: throw ProtocolException("Read state event without session"), text("ownerId"), seq)
    }
    val version = (data["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0 } ?: throw ProtocolException("Sync event without version")
    if (message.event == "version") return SyncEvent.Version(version)
    if (message.event == "messageSync") return SyncEvent.MessageSync(version)
    val resources = (data["resources"] as? JsonArray ?: throw ProtocolException("Sync event without resources"))
        .mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content?.let(::syncResourceName) }.toSet()
    val deviceId = (data["deviceId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    return SyncEvent.Changed(version, resources, deviceId)
}

/** Conversation IDs are UUIDs; the server and the app may differ in case. */
fun syncResourceName(value: String): String =
    if (value.startsWith(CONVERSATION_RESOURCE)) CONVERSATION_RESOURCE + value.removePrefix(CONVERSATION_RESOURCE).lowercase() else value
const val CONVERSATION_RESOURCE = "conversation:"
fun conversationResource(taskId: String) = syncResourceName(CONVERSATION_RESOURCE + taskId)

/** The resources a client may show (contracts/sync.md, Resources), besides `conversation:<taskId>`. */
val SyncResources = setOf(
    "profile", "profileResearch", "readState", "today", "todaySettings", "notificationSettings", "tasks",
    "mainChat", "userModel", "memories", "gadgets", "schedules", "connectors", "rewind", "vault", "deviceInvocations",
    "deviceRecoveries", "browser", "photoLife", DRIVE_RESOURCE,
)
/** Notices that name these are for one device only. */
val DeviceSyncResources = setOf("deviceInvocations", "deviceRecoveries")

/**
 * What to refetch: everything shown ([all]) or the listed [resources]; [version] is the newest the notice covers. A
 * notice for everything keeps, in [newer], the resources that changed after its [version], each with its own version:
 * the stream's first `version` and a write's notice in the same moment read only what the write changed again.
 */
data class SyncNotice(val version: Long, val all: Boolean, val resources: Set<String> = emptySet(), val newer: Map<String, Long> = emptyMap()) {
    operator fun plus(other: SyncNotice): SyncNotice {
        if (!all && !other.all) return SyncNotice(maxOf(version, other.version), false, resources + other.resources)
        val base = if (!all) other else if (!other.all) this else if (version >= other.version) this else other
        val changes = listOf(this, other).flatMap { notice ->
            if (notice.all) notice.newer.entries.map { it.toPair() } else notice.resources.map { it to notice.version }
        }
        val after = changes.filter { it.second > base.version }.groupBy({ it.first }, { it.second }).mapValues { (_, versions) -> versions.max() }
        return SyncNotice(base.version, true, newer = after)
    }
}

/**
 * The version rules of contracts/sync.md for one account. It outlives each connection so that a
 * reconnect whose `version` equals the last applied one refetches nothing.
 */
class SyncTracker(private val deviceId: () -> String?) {
    var lastVersion: Long? = null; private set
    fun apply(event: SyncEvent): SyncNotice? {
        val last = lastVersion
        return when (event) {
            is SyncEvent.Version -> {
                lastVersion = event.version
                // A smaller version cannot happen on one server; refetching realigns the app either way.
                if (last == event.version) null else SyncNotice(event.version, all = true)
            }
            is SyncEvent.Changed -> {
                if (last != null && event.version <= last) return null
                lastVersion = event.version
                if (event.resources.isEmpty()) return SyncNotice(event.version, all = true)
                val own = deviceId()
                val resources = if (event.deviceId != null && own != null && !event.deviceId.equals(own, ignoreCase = true)) event.resources - DeviceSyncResources else event.resources
                if (resources.isEmpty()) null else SyncNotice(event.version, all = false, resources)
            }
            is SyncEvent.SessionChanged, is SyncEvent.MessageSync, is SyncEvent.PresenceChanged -> null
        }
    }
}

/**
 * Read for the person while a Group is open, from the account stream: what is the same in every space and that the
 * Group's own stream does not carry (notification settings, the read state of every space, invites to this person).
 */
val AccountSyncResources = setOf("notificationSettings", "readState", FAMILY_INVITES_RESOURCE)

/**
 * What one event of the account stream asks for. [pollDevice]: read this device's pending calls. [space]: the open
 * space is Personal, whose stream this is, so the event also goes to it. [account]: with a Group open, the
 * [AccountSyncResources] to read; [SyncNotice.all] when anything may have changed.
 */
data class AccountStreamStep(val pollDevice: Boolean = false, val space: Boolean = false, val account: SyncNotice? = null)

/**
 * The account stream (contracts/sync.md, Presence; contracts/family.md, Device tools): the person's Personal
 * `GET /events`, opened with this device's id while the app is in the foreground and kept open across Group switches.
 * Its connection keeps this device's presence, and its `deviceInvocations` name this device's pending calls from every
 * space, so a Group turn's call is claimed whatever space is open. Each connection reads the pending calls once, for
 * calls queued while the stream was closed. In Personal it is also the open space's stream. With a Group open, that
 * Group has its own stream without the device id (two streams never share an id), and only [AccountSyncResources] are
 * read from this one. Person events ([SyncEvent.SessionChanged]) come only on this stream; the caller handles them.
 * One instance per login: it outlives connections and switches.
 */
class AccountStream(deviceId: () -> String?) {
    private val tracker = SyncTracker(deviceId)
    /** The newest version this stream delivered: a switch to Personal starts the space from it. */
    val version: Long? get() = tracker.lastVersion

    fun apply(event: SyncEvent, personal: Boolean): AccountStreamStep = when (event) {
        is SyncEvent.Version -> {
            val before = tracker.lastVersion
            val notice = tracker.apply(event)
            AccountStreamStep(pollDevice = true, space = personal,
                account = notice?.takeIf { !personal && before != null }?.let { SyncNotice(it.version, all = true) })
        }
        is SyncEvent.Changed -> {
            val notice = tracker.apply(event)
            val shared = notice?.takeIf { !personal }?.let { if (it.all) it else it.copy(resources = it.resources intersect AccountSyncResources) }
            AccountStreamStep(pollDevice = notice != null && (notice.all || "deviceInvocations" in notice.resources), space = personal,
                account = shared?.takeIf { it.all || it.resources.isNotEmpty() })
        }
        is SyncEvent.SessionChanged, is SyncEvent.MessageSync, is SyncEvent.PresenceChanged -> AccountStreamStep()
    }
}

/** What one notice does: refetch what is on screen, mark the rest stale for when it is next shown. */
data class SyncPlan(val refresh: Set<String>, val stale: Set<String>)
fun planSync(notice: SyncNotice, shown: Set<String>, answered: Map<String, Long> = emptyMap()): SyncPlan {
    val named = if (notice.all) SyncResources + shown + notice.newer.keys else notice.resources
    // An answer read at a version at least as new as the notice already shows the change.
    val refresh = named.filter { it in shown && (answered[it] ?: -1) < maxOf(notice.version, notice.newer[it] ?: -1) }.toSet()
    return SyncPlan(refresh, named.filter { it !in shown }.toSet())
}

/** Reconnect after a broken stream: 1, 2, 4 … seconds, at most 30 (contracts/sync.md, Lifetime). */
fun syncReconnectDelayMillis(attempt: Int): Long = minOf(30_000L, 1_000L shl attempt.coerceIn(0, 5))

/** Notices that arrive within [windowMillis] of the first one are handled as one refetch. */
fun Flow<SyncNotice>.coalesced(windowMillis: Long = 250): Flow<SyncNotice> = channelFlow {
    val input = Channel<SyncNotice>(Channel.UNLIMITED)
    launch { try { collect { input.send(it) } } finally { input.close() } }
    while (true) {
        var merged = input.receiveCatching().getOrNull() ?: break
        withTimeoutOrNull(windowMillis) { for (next in input) merged += next }
        send(merged)
    }
}

/**
 * Keeps one `GET /events` connection open until cancelled, reconnecting after 1, 2, 4 … 30 s.
 * The attempt count resets once a connection delivers its first event.
 */
suspend fun runSyncStream(open: () -> Flow<SyncEvent>, onEvent: suspend (SyncEvent) -> Unit,
                          wait: suspend (Long) -> Unit = { delay(it) }, onConnected: (Boolean) -> Unit = {}): Nothing {
    var attempt = 0
    while (true) {
        var connected = false
        try { open().collect {
            if (!connected && it is SyncEvent.Version) { connected = true; onConnected(true) }
            attempt = 0
            onEvent(it)
        } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* A broken stream reconnects below; its first event realigns the app. */ }
        onConnected(false)
        wait(syncReconnectDelayMillis(attempt)); attempt++
    }
}

/**
 * The resource a first-page read answers, so its `Impo-Data-Version` can tell a later notice that
 * the change is already on screen. Older pages and filtered side lists answer nothing.
 */
fun syncResourceForRead(path: List<String>, query: Map<String, String>): String? {
    val paged = "cursor" in query || "before" in query || "authorSequences" in query || query["beforeSequence"]?.let { it != NEWEST_SEQUENCE.toString() } == true
    return when {
        paged -> null
        path == listOf("profile") -> "profile"
        path == listOf("profile", "research") -> "profileResearch"
        path == listOf("read-state") -> "readState"
        path == listOf("today", "briefs") -> "today"
        path == listOf("today", "settings") -> "todaySettings"
        path == listOf("notifications", "settings") -> "notificationSettings"
        path == listOf("tasks") && "echoNoteId" !in query -> "tasks"
        path == listOf("conversation") -> "mainChat"
        path.size == 3 && path[0] == "tasks" && path[2] == "conversation" -> conversationResource(path[1])
        path == listOf("user-model") -> "userModel"
        path == listOf("photo-life") -> "photoLife"
        path == listOf("gadgets") -> "gadgets"
        path == listOf("scheduled-tasks") -> "schedules"
        path == listOf("connectors") -> "connectors"
        path == listOf("vault") -> "vault"
        path == listOf("device-recoveries") -> "deviceRecoveries"
        path == listOf("family") -> FAMILY_RESOURCE
        path == listOf("family", "invites") -> FAMILY_INVITES_RESOURCE
        else -> null
    }
}
