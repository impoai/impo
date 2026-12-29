package ai.impo.notifications

import ai.impo.appString
import ai.impo.data.ApiTransport
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import ai.impo.AppLocale
import ai.impo.ImpoApplication
import ai.impo.ImpoFirebase
import ai.impo.MainActivity
import ai.impo.R
import ai.impo.client.*
import ai.impo.data.Account
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.encodeToString
import java.util.UUID

internal fun notificationPreferencesWithPending(saved: NotificationPreferences, edits: Map<String, Boolean>): NotificationPreferences =
    edits.entries.fold(saved) { preferences, (category, enabled) -> preferences.setting(category, enabled) }

private const val REGISTRATION_LIFE_MS = 7 * 24 * 60 * 60_000L
internal fun registrationIsOld(sentAt: Long, now: Long): Boolean = now - sentAt !in 0 until REGISTRATION_LIFE_MS

data class PushState(val preferences: NotificationPreferences = NotificationPreferences(), val loaded: Boolean = false, val busy: Boolean = false, val error: String? = null)

/** Native transport and OS presentation. Shared category/foreground policy lives on the server. */
class PushNotifications(private val app: ImpoApplication) {
    private val storage = app.getSharedPreferences("impo_push", Context.MODE_PRIVATE)
    private val network = Mutex()
    private val mutable = MutableStateFlow(PushState())
    val state = mutable.asStateFlow()
    private val mutableRoute = MutableStateFlow<AlertDestination?>(null)
    val route = mutableRoute.asStateFlow()
    private val mutableReceived = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** The category of each push this installation received, shown or not; read state refreshes on it. */
    val received = mutableReceived.asSharedFlow()
    @Volatile private var foreground = false
    private var account: Account? = null
    private var client: ImpoClient? = null
    private var token: String? = null
    private var pending = mutableMapOf<String, Boolean>()
    private var confirmed = NotificationPreferences()
    val configured: Boolean
    init {
        configured = ImpoFirebase.configured
        if (configured) ImpoFirebase.initialize(app)
        updateChannels()
        app.getSystemService(NotificationManager::class.java).let { manager ->
            NotificationChannels.superseded.forEach { manager.deleteNotificationChannel(it) }
        }
    }
    private fun updateChannels() {
        val manager = app.getSystemService(NotificationManager::class.java)
        for ((category, title) in listOf("chat" to app.getString(R.string.settings_main_chat_replies), "tasks" to app.getString(R.string.settings_task_replies), "scheduledTasks" to app.getString(R.string.common_triggers), "reminders" to app.getString(R.string.common_reminders), "brief" to app.getString(R.string.common_moments), "gadgets" to app.getString(R.string.settings_shared_gadgets), "family" to app.getString(R.string.common_group))) {
            // A reminder is due now, so it may peek on screen; the others wait quietly in the shade.
            val importance = if (category == "reminders") NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT
            val previous = if (category == "tasks" || category == "scheduledTasks") manager.getNotificationChannel("impo_${category}_v3") else null
            manager.createNotificationChannel(NotificationChannel(NotificationChannels.id(category), title, previous?.importance ?: importance)
                .apply {
                    if (previous != null) {
                        setSound(previous.sound, previous.audioAttributes)
                        enableVibration(previous.shouldVibrate())
                        enableLights(previous.shouldShowLights())
                    }
                    setShowBadge(NotificationChannels.showsBadge(category))
                })
        }
    }
    private fun persistentId(key: String): String = storage.getString(key, null) ?: UUID.randomUUID().toString().also { check(storage.edit().putString(key, it).commit()) }
    @Synchronized private fun revision(): Long = (storage.getLong("revision", 0) + 1).also { check(storage.edit().putLong("revision", it).commit()) }
    private fun preferenceKey() = "preferences_" + java.security.MessageDigest.getInstance("SHA-256").digest((account?.requestScope ?: "").toByteArray()).joinToString("") { "%02x".format(it) }
    private fun registration() = storage.getString("registration", null)
    @Synchronized fun configure(value: Account?) {
        client = value?.let { ApiTransport.client(it.baseUrl, app.auth.tokenProvider(it)) }
        if (account?.requestScope == value?.requestScope && value != null && registration() != null) return
        account = value
        if (value == null) {
            storage.edit().remove("scope").remove("registration").remove("registered").remove("activePreferences").remove("mainChatBadge").apply()
            confirmed = NotificationPreferences()
            pending.clear()
            mutable.value = PushState(); mutableRoute.value = null; cancelAlerts(); return
        }
        if (storage.getString("scope", null) != value.requestScope || registration() == null) {
            check(storage.edit().putString("scope", value.requestScope).putString("registration", UUID.randomUUID().toString()).commit()); mutableRoute.value = null; cancelAlerts()
        }
        val saved = runCatching { ProtocolJson.decodeFromString<NotificationPreferences>(storage.getString(preferenceKey(), "{}")!!) }.getOrDefault(NotificationPreferences())
        pending = runCatching { ProtocolJson.decodeFromString<Map<String, Boolean>>(storage.getString(preferenceKey() + "_pending", "{}")!!) }
            .getOrDefault(emptyMap()).filterKeys { it in NotificationPreferences.categories }.toMutableMap()
        confirmed = saved
        mutable.value = PushState(notificationPreferencesWithPending(confirmed, pending),
            loaded = storage.contains(preferenceKey()) || pending.isNotEmpty())
        persist()
        pending.filterValues { !it }.keys.forEach(::cancelAlerts)
        app.scope.launch { refresh() }
    }
    /**
     * Foreground presence comes from the open event stream (contracts/sync.md, Presence). Returning to
     * the foreground only checks whether the permission changed and sends any unsent preference.
     */
    fun foreground(value: Boolean) { foreground = value; if (value) configurationChanged() }
    fun configurationChanged() {
        updateChannels()
        app.scope.launch { refresh() }
    }
    fun installationId(): String? = if (account != null && registration() != null) persistentId("installation") else null
    fun newToken(value: String) { app.scope.launch { token = value; refresh() } }
    @Synchronized fun set(category: String, enabled: Boolean) {
        if (account == null || category !in NotificationPreferences.categories) return
        val previous = mutable.value
        val replaced = pending.put(category, enabled)
        mutable.value = previous.copy(preferences = notificationPreferencesWithPending(confirmed, pending), busy = true, error = null)
        if (!persist(durable = true)) {
            if (replaced == null) pending.remove(category) else pending[category] = replaced
            mutable.value = previous.copy(error = appString(R.string.notifications_notification_settings_couldnt_sync_your))
            persist()
            return
        }
        if (!enabled) cancelAlerts(category)
        app.scope.launch { refresh() }
    }
    private fun persist(durable: Boolean = false): Boolean {
        val editor = storage.edit()
            .putString(preferenceKey(), ProtocolJson.encodeToString(confirmed))
            .putString("activePreferences", ProtocolJson.encodeToString(mutable.value.preferences))
            .putString(preferenceKey() + "_pending", ProtocolJson.encodeToString(pending.toMap()))
        if (durable) return editor.commit()
        editor.apply()
        return true
    }
    suspend fun refresh() = network.withLock {
        val owner = account ?: return@withLock
        val api = client ?: return@withLock
        val registration = registration() ?: return@withLock
        fun current() = account?.requestScope == owner.requestScope && registration() == registration
        if (!current()) return@withLock
        mutable.value = mutable.value.copy(busy = pending.isNotEmpty())
        var sentEdit: Map.Entry<String, Boolean>? = null
        try {
            // Personal preferences do not depend on this phone obtaining an FCM token or registering it.
            // Foreground refresh handles transport registration separately from an explicit choice.
            for (edit in pending.toMap().entries) {
                sentEdit = edit
                val (category, value) = edit
                val saved = api.updateNotificationPreference(category, value)
                if (!current()) return@withLock
                if (pending[category] == value) pending.remove(category)
                confirmed = saved
                mutable.value = mutable.value.copy(preferences = notificationPreferencesWithPending(confirmed, pending), loaded = true, error = null)
                persist()
            }
            sentEdit = null
            val enabled = NotificationManagerCompat.from(app).areNotificationsEnabled()
            if (configured && enabled && token == null) {
                FirebaseMessaging.getInstance().isAutoInitEnabled = true
                // Settings and foreground presence must still sync when Play services is unavailable.
                token = try { withTimeoutOrNull(10_000) { FirebaseMessaging.getInstance().token.await() } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            }
            if (!current()) return@withLock
            val language = AppLocale.language(app)
            val sent = listOf(registration, if (enabled) token else null, enabled && configured, language).joinToString("|")
            if (storage.getString("registered", null) != sent || registrationIsOld(storage.getLong("registeredAt", 0), System.currentTimeMillis())) {
                api.registerPush(persistentId("installation"), persistentId("secret"), revision(), registration, if (enabled) token else null, enabled && configured, language)
                if (!current()) return@withLock
                storage.edit().putString("registered", sent).putLong("registeredAt", System.currentTimeMillis()).apply()
            }
            if (mutable.value.error != null) mutable.value = mutable.value.copy(error = null)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (current()) {
                val edit = sentEdit
                if (edit != null && error is ApiException && error.statusCode in setOf(400, 403, 404, 422) &&
                    pending[edit.key] == edit.value) {
                    pending.remove(edit.key)
                    mutable.value = mutable.value.copy(preferences = notificationPreferencesWithPending(confirmed, pending))
                    persist()
                }
                mutable.value = mutable.value.copy(error = appString(R.string.notifications_notification_settings_couldnt_sync_your))
                if (error is ApiException && error.code == "push_token_conflict" && configured) { FirebaseMessaging.getInstance().deleteToken(); token = null }
            }
        } finally { if (current()) mutable.value = mutable.value.copy(busy = false) }
    }
    /** Reads the categories again: on a `notificationSettings` notice and when the event stream (re)connects. */
    suspend fun refreshSettings() = network.withLock {
        val owner = account ?: return@withLock
        val api = client ?: return@withLock
        val registration = registration() ?: return@withLock
        fun current() = account?.requestScope == owner.requestScope && registration() == registration
        if (!current()) return@withLock
        try {
            val saved = api.notificationPreferences()
            if (!current()) return@withLock
            confirmed = saved
            mutable.value = mutable.value.copy(preferences = notificationPreferencesWithPending(confirmed, pending), loaded = true, error = null)
            persist()
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { if (current()) mutable.value = mutable.value.copy(error = appString(R.string.notifications_notification_settings_couldnt_sync_well)) }
    }
    fun registrationForSignOut(): String? = registration()
    suspend fun revokeSignedOut(api: ImpoClient, registration: String) = network.withLock {
        try { api.revokePush(persistentId("installation"), persistentId("secret"), revision(), registration) }
        catch (error: ApiException) { if (error.statusCode != 404) throw error }
        if (account != null || registration() != null) return@withLock
        token = null
        if (configured) {
            FirebaseMessaging.getInstance().isAutoInitEnabled = false
            try { withTimeoutOrNull(10_000) { FirebaseMessaging.getInstance().deleteToken().await() } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Server revocation is authoritative; retry on the next registration. */ }
        }
    }
    fun opened(intent: Intent) {
        val raw = intent.getStringExtra("impo.push.route") ?: return
        intent.removeExtra("impo.push.route")
        val route = runCatching { ProtocolJson.decodeFromString<PushRoute>(raw) }.getOrNull() ?: return
        if (route.isCurrent(registration())) mutableRoute.value = route.destination
    }
    fun open(destination: AlertDestination) { mutableRoute.value = destination }
    fun consumeRoute() { mutableRoute.value = null }
    @Volatile var switchedRoute: String? = null
    private fun shownAlerts(manager: NotificationManager) = manager.activeNotifications.associateBy { ShownAlert(it.tag, it.id, it.notification.channelId) }
    @Synchronized fun appBadge(count: Int) {
        updateBadge(count)
    }
    private fun updateBadge(count: Int?, incoming: ShownAlert? = null, clear: (List<ShownAlert>) -> List<ShownAlert> = { emptyList() }): Int {
        val manager = app.getSystemService(NotificationManager::class.java)
        val shown = shownAlerts(manager)
        val removed = clear(shown.keys.toList()).toSet()
        removed.forEach { manager.cancel(it.tag, it.id) }
        if (count == null) return 0
        storage.edit().putInt("mainChatBadge", count).apply()
        val chat = badgedAlerts(shown.keys.filterNot(removed::contains)).sortedByDescending { shown.getValue(it).notification.`when` }
        val numbers = chatBadgeNumbers(count, listOfNotNull(incoming) + chat)
        for (alert in chat) {
            if (alert == incoming) continue
            if (count == 0) { manager.cancel(alert.tag, alert.id); continue }
            val notification = shown.getValue(alert).notification
            val number = numbers.getValue(alert)
            if (notification.number == number) continue
            manager.notify(alert.tag, alert.id, android.app.Notification.Builder.recoverBuilder(app, notification).setNumber(number).setOnlyAlertOnce(true).build())
        }
        return incoming?.let(numbers::get) ?: 0
    }
    @Synchronized fun clearSession(sessionId: String, count: Int?) {
        updateBadge(count) { alertsOfSession(it, sessionId) }
    }
    @Synchronized fun clearStaleSessions(unread: List<SessionUnread>, count: Int?) {
        updateBadge(count) { staleSessionAlerts(it, unread) }
    }
    @Synchronized fun receive(data: Map<String, String>) {
        val message = PushMessage.parse(data, registration()) ?: return
        val count = backgroundMainChatBadge(data, registration(), foreground)
        if (message is PushMessage.Badge) {
            count?.let(::appBadge)
            mutableReceived.tryEmit("badge")
            return
        }
        if (message is PushMessage.Clear) {
            clearSession(message.sessionId, storage.getInt("mainChatBadge", -1).takeIf { it >= 0 })
            mutableReceived.tryEmit("clear")
            return
        }
        val alert = message as PushMessage.Alert
        val route = alert.route
        val seen = storage.getString("seen", "")!!.split(',').filter { it.isNotEmpty() }
        if (route.eventId in seen || !route.isCurrent(registration())) return
        check(storage.edit().putString("seen", (seen + route.eventId).takeLast(100).joinToString(",")).commit())
        mutableReceived.tryEmit(route.category)
        val chat = NotificationChannels.showsBadge(route.category)
        if (count != null && (!chat || count == 0)) {
            appBadge(count)
            if (chat) return
        }
        val preferences = runCatching { ProtocolJson.decodeFromString<NotificationPreferences>(storage.getString("activePreferences", "{}")!!) }.getOrDefault(NotificationPreferences())
        if ((foreground && !NotificationPreferences.showsInForeground(route.category)) || !preferences.enabled(route.category) || storage.getString("scope", null) == null || !NotificationManagerCompat.from(app).areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val intent = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            // Extras do not identify a PendingIntent; UUID hash codes can collide.
            .setAction("ai.impo.NOTIFICATION.${route.eventId}")
            .putExtra("impo.push.route", ProtocolJson.encodeToString(route))
        val pending = PendingIntent.getActivity(app, route.eventId.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(app, NotificationChannels.id(route.category)).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(alert.title).setContentText(alert.body).setStyle(NotificationCompat.BigTextStyle().bigText(alert.body))
            .setAutoCancel(true).setContentIntent(pending)
            .setGroup("impo_${route.category}")
            .apply {
                if (chat) {
                    val incoming = ShownAlert(route.tag, route.tag.hashCode(), NotificationChannels.id(route.category))
                    setNumber(updateBadge(count ?: storage.getInt("mainChatBadge", 0).coerceAtLeast(1), incoming))
                }
            }.build()
        NotificationManagerCompat.from(app).notify(route.tag, route.tag.hashCode(), notification)
    }
    private fun cancelAlerts(category: String? = null) {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.activeNotifications.filter { it.notification.channelId.startsWith("impo_") && (category == null || it.notification.channelId == NotificationChannels.id(category)) }
            .forEach { manager.cancel(it.tag, it.id) }
    }
}
class ImpoMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) { (application as ImpoApplication).push.newToken(token) }
    override fun onMessageReceived(message: RemoteMessage) { (application as ImpoApplication).push.receive(message.data) }
}
