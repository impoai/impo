package ai.impo.client

import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID

@Serializable data class NotificationPreferences(val chat: Boolean = true, val tasks: Boolean = true, val brief: Boolean = true, val scheduledTasks: Boolean = true, val reminders: Boolean = true, val gadgets: Boolean = true,
    /** Family invites and joins (contracts/family.md, Notifications); shown only while Family is visible. */
    val family: Boolean = true) {
    fun enabled(category: String) = when (category) { "chat" -> chat; "tasks" -> tasks; "scheduledTasks" -> scheduledTasks; "reminders" -> reminders; "brief" -> brief; "gadgets" -> gadgets; "family" -> family; else -> false }
    fun setting(category: String, value: Boolean) = when (category) {
        "chat" -> copy(chat = value); "tasks" -> copy(tasks = value); "scheduledTasks" -> copy(scheduledTasks = value); "reminders" -> copy(reminders = value); "brief" -> copy(brief = value)
        "gadgets" -> copy(gadgets = value); "family" -> copy(family = value); else -> error("Unknown notification category")
    }
    companion object {
        val categories = listOf("chat", "tasks", "scheduledTasks", "reminders", "brief", "gadgets", "family")
        /**
         * Reminders are alerts the person asked for at that time, and sharing alerts come from another person
         * (contracts/gadget-sharing.md), so they show while Impo is open too.
         */
        fun showsInForeground(category: String) = category == "reminders" || category == "gadgets" || category == "family"
    }
}
@Serializable data class PushRegistrationReceipt(val registrationId: String)
@Serializable data class PushRevocationReceipt(val revoked: Boolean)
/** Where an alert leads: a push that was tapped, or an in-app notice. [ownerId] is the space whose content it shows. */
data class AlertDestination(val category: String, val targetId: String, val ownerId: String? = null, val eventId: String? = null)

/**
 * One alert's payload (contracts/notifications.md, Payload). [ownerId] is the owner whose content the alert shows
 * (contracts/family.md, Notifications); [sessionId] is the session of a session alert, null for the other categories.
 */
@Serializable data class PushRoute(val eventId: String, val registrationId: String, val category: String, val targetId: String, val expiresAt: String, val ownerId: String? = null,
    val sessionId: String? = null) {
    fun isCurrent(registration: String?, now: Instant = Instant.now()) = registration == registrationId && runCatching { Instant.parse(expiresAt) > now }.getOrDefault(false)
    /** The notification's tag: a session alert takes its session's, so a newer one replaces the older; another alert its event's. */
    val tag: String get() = sessionId?.let(::sessionKey) ?: eventId
    val destination: AlertDestination get() = AlertDestination(category, targetId, ownerId, eventId)
    companion object {
        fun parse(data: Map<String, String>): PushRoute? = runCatching {
            require(data["version"] == "1" && data["category"] in NotificationPreferences.categories)
            listOf("eventId", "registrationId", "targetId").forEach { require(isUuid(data.getValue(it))) }
            Instant.parse(data.getValue("expiresAt"))
            val owner = data["ownerId"]?.takeIf(::isUuid)
            val session = data["sessionId"]?.takeIf { data["category"] in NotificationChannels.sessionAlerts && isUuid(it) }
            PushRoute(data.getValue("eventId"), data.getValue("registrationId"), data.getValue("category"), data.getValue("targetId"), data.getValue("expiresAt"), owner, session)
        }.getOrNull()
    }
}
private fun isUuid(value: String): Boolean = runCatching { UUID.fromString(value).toString() == value.lowercase() }.getOrDefault(false)

/**
 * One FCM data message (contracts/notifications.md, Payload). The three kinds are told apart by `type`: an alert has
 * none.
 */
sealed interface PushMessage {
    /** An alert to show. [appBadge] is the person's app badge when it was sent. */
    data class Alert(val route: PushRoute, val title: String, val body: String, val appBadge: Int?) : PushMessage
    /** A read on another device lowered the app badge. */
    data class Badge(val appBadge: Int) : PushMessage
    /** A cursor passed the alerts of [sessionId]: its notification goes (Clear on read). */
    data class Clear(val sessionId: String) : PushMessage
    companion object {
        /**
         * Null for a message this app does not show or act on: another version, an unknown `type`, an incomplete alert
         * (the server owns the copy, so nothing is substituted), or a badge or clear for another [registration].
         */
        fun parse(data: Map<String, String>, registration: String?): PushMessage? {
            if (data["version"] != "1") return null
            val mine = data["registrationId"] == null || data["registrationId"] == registration
            return when (data["type"]) {
                null -> {
                    val route = PushRoute.parse(data) ?: return null
                    val title = data["title"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                    val body = data["body"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                    Alert(route, title, body, appBadgeIn(data))
                }
                "badge" -> appBadgeIn(data)?.takeIf { mine }?.let(::Badge)
                "clear" -> data["sessionId"]?.takeIf { mine && isUuid(it) }?.let(::Clear)
                else -> null
            }
        }
    }
}

fun backgroundMainChatBadge(data: Map<String, String>, registration: String?, foreground: Boolean): Int? =
    if (!foreground && !registration.isNullOrBlank() && data["registrationId"] == registration && data["badgeScope"] == "mainChat")
        appBadgeIn(data) else null

fun chatBadgeNumbers(count: Int, latestFirst: List<ShownAlert>): Map<ShownAlert, Int> {
    if (count <= 0) return emptyMap()
    val alerts = badgedAlerts(latestFirst).distinct()
    return alerts.mapIndexed { index, alert ->
        alert to when {
            index == 0 -> (count - alerts.size + 1).coerceAtLeast(1)
            index < count -> 1
            else -> 0
        }
    }.toMap()
}

fun appBadgeIn(data: Map<String, String>): Int? = data["appBadge"]?.toIntOrNull()?.takeIf { it >= 0 }

object NotificationChannels {
    val categories = NotificationPreferences.categories
    /** The alerts that belong to one session and one item in it (contracts/notifications.md). */
    val sessionAlerts = setOf("chat", "tasks", "scheduledTasks")
    fun id(category: String) = when (category) {
        // Today stopped counting in the badge: its channel shows none, so it has a new ID.
        "brief" -> "impo_brief_v2"
        "tasks", "scheduledTasks" -> "impo_${category}_v4"
        "chat" -> "impo_chat_v3"
        else -> "impo_${category}_v2"
    }
    fun showsBadge(category: String) = category == "chat"
    val superseded = listOf("impo_chat", "impo_tasks", "impo_scheduledTasks", "impo_chat_v2", "impo_tasks_v2", "impo_scheduledTasks_v2", "impo_tasks_v3", "impo_scheduledTasks_v3", "impo_brief")
    val badged: Set<String> = categories.filter(::showsBadge).map(::id).toSet()
    val sessions: Set<String> = sessionAlerts.map(::id).toSet()
}

/** A notification in the shade, as far as these rules need it. */
data class ShownAlert(val tag: String?, val id: Int, val channelId: String?)

/** The notifications the app badge counts: they carry its number, and 0 removes them. */
fun badgedAlerts(shown: List<ShownAlert>): List<ShownAlert> = shown.filter { it.channelId in NotificationChannels.badged }

/** The notifications of one session, which a `clear` or a read on this device removes. */
fun alertsOfSession(shown: List<ShownAlert>, sessionId: String): List<ShownAlert> =
    shown.filter { it.channelId in NotificationChannels.sessions && it.tag != null && sessionKey(it.tag) == sessionKey(sessionId) }

/**
 * The session notifications left from before the app came to the foreground whose session has nothing unread any
 * more: a `clear` that never arrived (contracts/notifications.md, Clear on read). [unread] is the sessions of the last
 * `GET /read-state`; a list at its limit may leave sessions out, so it removes nothing.
 */
fun staleSessionAlerts(shown: List<ShownAlert>, unread: Collection<SessionUnread>): List<ShownAlert> {
    if (unread.size >= READ_STATE_SESSIONS) return emptyList()
    val waiting = unread.filter { it.unread }.map { sessionKey(it.sessionId) }.toSet()
    return shown.filter { it.channelId in NotificationChannels.sessions && it.tag != null && sessionKey(it.tag) !in waiting }
}
