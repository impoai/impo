package ai.impo.notifications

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
import ai.impo.BuildConfig
import ai.impo.ImpoApplication
import ai.impo.MainActivity
import ai.impo.R
import ai.impo.client.*
import ai.impo.data.Account
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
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
    /**
     * True while the app holds the account's read state. A badge push then only triggers a read
     * (through [received]) that merges forward, so a count sent before a newer read here can't show.
     */
    @Volatile var readStateLive = false
    private var account: Account? = null
    private var client: ImpoClient? = null
    private var token: String? = null
    private var revoking = false
    private var pending = mutableMapOf<String, Boolean>()
    val configured: Boolean
    init {
        configured = listOf(BuildConfig.FIREBASE_APPID, BuildConfig.FIREBASE_APIKEY, BuildConfig.FIREBASE_SENDERID, BuildConfig.FIREBASE_PROJECTID).all { it.isNotBlank() }
        if (configured && FirebaseApp.getApps(app).isEmpty()) FirebaseApp.initializeApp(app, FirebaseOptions.Builder()
            .setApplicationId(BuildConfig.FIREBASE_APPID).setApiKey(BuildConfig.FIREBASE_APIKEY)
            .setGcmSenderId(BuildConfig.FIREBASE_SENDERID).setProjectId(BuildConfig.FIREBASE_PROJECTID).build())
        val manager = app.getSystemService(NotificationManager::class.java)
        NotificationChannels.superseded.forEach { manager.deleteNotificationChannel(it) }
        for ((category, title) in listOf("chat" to "Main Chat replies", "tasks" to "Conversation replies", "scheduledTasks" to "Triggers", "reminders" to "Reminders", "brief" to FeatureNames.moments, "gadgets" to "Shared gadgets", "family" to "Group")) {
            // A reminder is due now, so it may peek on screen; the others wait quietly in the shade.
            val importance = if (category == "reminders") NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT
            manager.createNotificationChannel(NotificationChannel(NotificationChannels.id(category), title, importance)
                .apply { setShowBadge(NotificationChannels.showsBadge(category)) })
        }
    }
    private fun persistentId(key: String): String = storage.getString(key, null) ?: UUID.randomUUID().toString().also { check(storage.edit().putString(key, it).commit()) }
    @Synchronized private fun revision(): Long = (storage.getLong("revision", 0) + 1).also { check(storage.edit().putLong("revision", it).commit()) }
    private fun preferenceKey() = "preferences_" + java.security.MessageDigest.getInstance("SHA-256").digest((account?.requestScope ?: "").toByteArray()).joinToString("") { "%02x".format(it) }
    private fun registration() = storage.getString("registration", null)
    fun configure(value: Account?) {
        client = value?.let { ApiTransport.client(it.baseUrl, app.auth.tokenProvider(it)) }
        if (account?.requestScope == value?.requestScope && value != null && !revoking && registration() != null) return
        account = value; revoking = false
        if (value == null) {
            storage.edit().remove("scope").remove("registration").remove("registered").remove("activePreferences").apply()
            mutable.value = PushState(); mutableRoute.value = null; cancelAlerts(); return
        }
        if (storage.getString("scope", null) != value.requestScope || registration() == null) {
            check(storage.edit().putString("scope", value.requestScope).putString("registration", UUID.randomUUID().toString()).commit()); mutableRoute.value = null; cancelAlerts()
        }
        val saved = runCatching { ProtocolJson.decodeFromString<NotificationPreferences>(storage.getString(preferenceKey(), "{}")!!) }.getOrDefault(NotificationPreferences())
        pending = runCatching { ProtocolJson.decodeFromString<Map<String, Boolean>>(storage.getString(preferenceKey() + "_pending", "{}")!!) }.getOrDefault(emptyMap()).toMutableMap()
        mutable.value = PushState(saved); persist()
        app.scope.launch { refresh() }
    }
    /**
     * Foreground presence comes from the open event stream (contracts/sync.md, Presence). Returning to
     * the foreground only checks whether the permission changed and sends any unsent preference.
     */
    fun foreground(value: Boolean) { foreground = value; if (value) app.scope.launch { refresh() } }
    fun installationId(): String? = if (account != null && registration() != null) persistentId("installation") else null
    fun newToken(value: String) { app.scope.launch { token = value; refresh() } }
    fun set(category: String, enabled: Boolean) {
        if (account == null || mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, error = null)
        pending[category] = enabled; persist()
        app.scope.launch { refresh() }
    }
    private fun persist() {
        val encoded = ProtocolJson.encodeToString(mutable.value.preferences)
        storage.edit().putString(preferenceKey(), encoded).putString("activePreferences", encoded)
            .putString(preferenceKey() + "_pending", ProtocolJson.encodeToString(pending.toMap())).apply()
    }
    suspend fun refresh() = network.withLock {
        val owner = account ?: return@withLock
        val api = client ?: return@withLock
        val registration = registration() ?: return@withLock
        fun current() = !revoking && account?.requestScope == owner.requestScope && registration() == registration
        if (!current()) return@withLock
        val edited = pending.isNotEmpty()
        mutable.value = mutable.value.copy(busy = edited)
        try {
            // Personal preferences do not depend on this phone obtaining an FCM token or registering it.
            // Foreground refresh handles transport registration separately from an explicit choice.
            for ((category, value) in pending.toMap()) {
                val saved = api.updateNotificationPreference(category, value)
                if (!current()) return@withLock
                if (pending[category] == value) pending.remove(category)
                mutable.value = mutable.value.copy(preferences = saved, loaded = true, error = null); persist()
                if (!value) cancelAlerts(category)
            }
            if (edited) return@withLock
            val enabled = NotificationManagerCompat.from(app).areNotificationsEnabled()
            if (configured && enabled && token == null) {
                FirebaseMessaging.getInstance().isAutoInitEnabled = true
                // Settings and foreground presence must still sync when Play services is unavailable.
                token = try { withTimeoutOrNull(10_000) { FirebaseMessaging.getInstance().token.await() } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            }
            if (!current()) return@withLock
            // The installation is sent only when its token, permission or enabled state changes.
            val sent = listOf(registration, if (enabled) token else null, enabled && configured).joinToString("|")
            if (storage.getString("registered", null) != sent) {
                api.registerPush(persistentId("installation"), persistentId("secret"), revision(), registration, if (enabled) token else null, enabled && configured)
                if (!current()) return@withLock
                storage.edit().putString("registered", sent).apply()
            }
            if (mutable.value.error != null) mutable.value = mutable.value.copy(error = null)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (current()) {
                if (edited && error is ApiException && error.statusCode in 400..499 && error.statusCode != 429) { pending.clear(); persist() }
                mutable.value = mutable.value.copy(error = "Notification settings couldn't sync. Your saved choices are unchanged. Please retry.")
                if (error is ApiException && error.code == "push_token_conflict" && configured) { FirebaseMessaging.getInstance().deleteToken(); token = null }
            }
        } finally { if (current()) mutable.value = mutable.value.copy(busy = false) }
    }
    /** Reads the categories again: on a `notificationSettings` notice and when the event stream (re)connects. */
    suspend fun refreshSettings() = network.withLock {
        val owner = account ?: return@withLock
        val api = client ?: return@withLock
        val registration = registration() ?: return@withLock
        fun current() = !revoking && account?.requestScope == owner.requestScope && registration() == registration
        if (!current()) return@withLock
        try {
            val saved = api.notificationPreferences()
            if (!current()) return@withLock
            mutable.value = mutable.value.copy(preferences = saved, loaded = true, error = null); persist()
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { if (current()) mutable.value = mutable.value.copy(error = "Notification settings couldn't sync. We'll retry when you're connected.") }
    }
    suspend fun revokeBeforeSignOut() {
        revoking = true
        try {
            network.withLock {
                val api = client ?: return@withLock
                val registration = registration() ?: return@withLock
                try { api.revokePush(persistentId("installation"), persistentId("secret"), revision(), registration) }
                catch (error: ApiException) { if (error.statusCode != 404) throw error }
                check(storage.edit().remove("scope").remove("registration").remove("registered").remove("activePreferences").commit())
                cancelAlerts(); token = null; mutableRoute.value = null
                if (configured) {
                    FirebaseMessaging.getInstance().isAutoInitEnabled = false
                    try { withTimeoutOrNull(10_000) { FirebaseMessaging.getInstance().deleteToken().await() } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Server revocation is authoritative; retry on the next registration. */ }
                }
            }
        } catch (error: Exception) { revoking = false; throw error }
    }
    fun opened(intent: Intent) {
        val raw = intent.getStringExtra("impo.push.route") ?: return
        intent.removeExtra("impo.push.route")
        val route = runCatching { ProtocolJson.decodeFromString<PushRoute>(raw) }.getOrNull() ?: return
        if (route.isCurrent(registration())) mutableRoute.value = route.destination
    }
    fun open(destination: AlertDestination) { mutableRoute.value = destination }
    fun consumeRoute() { mutableRoute.value = null }
    private fun shownAlerts(manager: NotificationManager) = manager.activeNotifications.associateBy { ShownAlert(it.tag, it.id, it.notification.channelId) }
    @Synchronized fun appBadge(count: Int) {
        storage.edit().putInt("appBadge", count).apply()
        val manager = app.getSystemService(NotificationManager::class.java)
        val shown = shownAlerts(manager)
        for (alert in badgedAlerts(shown.keys.toList())) {
            if (count == 0) { manager.cancel(alert.tag, alert.id); continue }
            val notification = shown.getValue(alert).notification
            if (notification.number == count) continue
            manager.notify(alert.tag, alert.id, android.app.Notification.Builder.recoverBuilder(app, notification).setNumber(count).setOnlyAlertOnce(true).build())
        }
    }
    @Synchronized fun clearSession(sessionId: String) {
        val manager = app.getSystemService(NotificationManager::class.java)
        alertsOfSession(shownAlerts(manager).keys.toList(), sessionId).forEach { manager.cancel(it.tag, it.id) }
    }
    @Synchronized fun clearStaleSessions(unread: List<SessionUnread>) {
        val manager = app.getSystemService(NotificationManager::class.java)
        staleSessionAlerts(shownAlerts(manager).keys.toList(), unread).forEach { manager.cancel(it.tag, it.id) }
    }
    @Synchronized fun receive(data: Map<String, String>) {
        val message = PushMessage.parse(data, registration()) ?: return
        if (message is PushMessage.Badge) { if (!readStateLive) appBadge(message.appBadge); mutableReceived.tryEmit("badge"); return }
        if (message is PushMessage.Clear) { clearSession(message.sessionId); mutableReceived.tryEmit("clear"); return }
        val alert = message as PushMessage.Alert
        val route = alert.route
        alert.appBadge?.let { storage.edit().putInt("appBadge", it).apply() }
        val seen = storage.getString("seen", "")!!.split(',').filter { it.isNotEmpty() }
        if (route.eventId in seen || !route.isCurrent(registration())) return
        check(storage.edit().putString("seen", (seen + route.eventId).takeLast(100).joinToString(",")).commit())
        mutableReceived.tryEmit(route.category)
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
            .apply { if (NotificationChannels.showsBadge(route.category)) setNumber(storage.getInt("appBadge", 0)) }.build()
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
