package ai.impo.data

import ai.impo.BuildConfig
import ai.impo.ImpoApplication
import ai.impo.MainActivity
import ai.impo.R
import ai.impo.client.AppRelease
import ai.impo.client.AppReleaseClient
import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class UpdateVersion(val version: String, val build: Int, val apk: AppRelease? = null)

internal data class UpdateAnswer(val version: UpdateVersion?)

internal data class UpdatePageState(
    val available: UpdateVersion? = null,
    val answered: Boolean = false,
    val checking: Boolean = false,
    val failed: Boolean = false,
    val reminders: Boolean = true,
)

internal class AppUpdates(private val app: ImpoApplication) {
    private enum class Check { OPEN, IN_USE, PAGE, MANUAL }

    private val play = if (BuildConfig.DISTRIBUTION == "play") PlayUpdates(app) else null
    private val apk = if (play == null) ApkUpdates(app, app.scope) else null
    private val client by lazy { AppReleaseClient() }
    private val preferences = app.getSharedPreferences("impo_app_update", Context.MODE_PRIVATE)
    private val answerKey = "answer.${BuildConfig.DISTRIBUTION}"
    private var answeredAt = preferences.getLong("$answerKey.time", 0)
    private val pageState = MutableStateFlow(UpdatePageState(
        available = preferences.getString("$answerKey.version", null)?.let {
            runCatching { Json.decodeFromString<UpdateVersion>(it) }.getOrNull()
        }?.takeIf { it.build > BuildConfig.VERSION_CODE },
        answered = answeredAt > 0,
        reminders = preferences.getBoolean("reminders", true),
    ))
    val page = pageState.asStateFlow()

    private val promptState = MutableStateFlow<UpdateVersion?>(null)
    val prompt = promptState.asStateFlow()
    val apkStage: StateFlow<ApkStage?> = apk?.stage ?: MutableStateFlow<ApkStage?>(null).asStateFlow()
    val downloadsApk: Boolean get() = apk != null
    private var activity: Activity? = null
    private var timer: Job? = null
    private var checker: Job? = null
    private val checks = ArrayDeque<Check>()
    private var installRequested = false
    private var debugFeed: String? = null
    private var debugPlay: String? = null
    private var debugOrigin: String? = null

    fun foreground(resumed: Activity, opening: Boolean) {
        activity = resumed
        when {
            opening -> request(Check.OPEN)
            untilDue() == 0L -> request(Check.IN_USE)
            else -> schedule()
        }
        offerReady(opening)
        resumeInstall(resumed)
    }

    fun background(paused: Activity) {
        if (activity !== paused) return
        activity = null
        timer?.cancel()
    }

    fun pageOpened() = request(Check.PAGE)
    fun checkNow() = request(Check.MANUAL)

    fun reminders(enabled: Boolean) {
        preferences.edit().putBoolean("reminders", enabled).apply()
        pageState.update { it.copy(reminders = enabled) }
        if (!enabled) promptState.value = null
    }

    fun later(release: UpdateVersion) {
        preferences.edit().putInt("$answerKey.laterBuild", release.build)
            .putLong("$answerKey.laterTime", System.currentTimeMillis()).apply()
        promptState.value = null
    }

    fun update(release: UpdateVersion) {
        promptState.value = null
        when {
            play != null -> activity?.let {
                if (!open("market://details?id=${it.packageName}")) open(playWebUrl(it.packageName))
            }
            release.apk?.downloadable != true -> openApkPage()
            apk?.stage?.value is ApkStage.Ready -> install()
            else -> download(release)
        }
    }

    fun download(release: UpdateVersion) {
        release.apk?.let { apk?.schedule(it, anyNetwork = true) }
    }

    fun install() {
        val resumed = activity
        if (resumed == null) {
            installRequested = true
            return
        }
        val downloader = apk ?: return
        val ready = downloader.stage.value as? ApkStage.Ready ?: return
        promptState.value = null
        NotificationManagerCompat.from(app).cancel(NOTIFICATION)
        if (!downloader.canInstall()) {
            preferences.edit().putLong(PERMISSION_ASKED, System.currentTimeMillis()).apply()
            val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${resumed.packageName}"))
            if (runCatching { resumed.startActivity(settings) }.isSuccess) {
                Toast.makeText(resumed, app.getString(R.string.updates_allow_installs), Toast.LENGTH_LONG).show()
                return
            }
            preferences.edit().remove(PERMISSION_ASKED).apply()
        }
        downloader.install(resumed, ready.file)
    }

    fun openApkPage() {
        open("https://impo.ai/android.apk")
    }

    fun installIntent(intent: Intent?) {
        if (intent?.action == INSTALL_ACTION && apk != null) installRequested = true
    }

    internal suspend fun downloadInBackground(release: AppRelease, attempt: Int): ApkUpdates.Fetched {
        val downloader = apk ?: return ApkUpdates.Fetched.STOPPED
        val fetched = downloader.fetch(release, attempt)
        if (fetched == ApkUpdates.Fetched.READY) withContext(Dispatchers.Main) { downloaded(release) }
        return fetched
    }

    private fun downloaded(release: AppRelease) {
        val version = UpdateVersion(release.version, release.build, release)
        val reminders = pageState.value.reminders
        if (activity != null) {
            if (laterAllows(version, opening = false)) promptState.value = version
        } else if (UpdatePolicy.notifies(foreground = false, reminders, release.build, preferences.getInt(NOTIFIED, 0))) {
            if (notify(version)) preferences.edit().putInt(NOTIFIED, release.build).apply()
        }
    }

    private fun offerReady(opening: Boolean) {
        val ready = apk?.stage?.value as? ApkStage.Ready ?: return
        val version = UpdateVersion(ready.release.version, ready.release.build, ready.release)
        if (promptState.value?.build != version.build && laterAllows(version, opening)) promptState.value = version
        if (promptState.value != null) NotificationManagerCompat.from(app).cancel(NOTIFICATION)
    }

    private fun resumeInstall(resumed: Activity) {
        val downloader = apk ?: return
        val askedAt = preferences.getLong(PERMISSION_ASKED, 0)
        if (askedAt > 0) {
            preferences.edit().remove(PERMISSION_ASKED).apply()
            if (UpdatePolicy.resumesInstall(askedAt, System.currentTimeMillis(), downloader.canInstall())) installRequested = true
        }
        if (!installRequested) return
        installRequested = false
        if (activity === resumed) install()
    }

    private fun laterAllows(version: UpdateVersion, opening: Boolean): Boolean = UpdatePolicy.shouldPrompt(
        pageState.value.reminders, opening, preferences.getInt("$answerKey.laterBuild", 0) == version.build,
        System.currentTimeMillis(), preferences.getLong("$answerKey.laterTime", 0),
    )

    private fun notify(version: UpdateVersion): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val manager = app.getSystemService(NotificationManager::class.java) ?: return false
        manager.createNotificationChannel(NotificationChannel(CHANNEL, app.getString(R.string.updates_title), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(app, NOTIFICATION,
            Intent(app, MainActivity::class.java).setAction(INSTALL_ACTION).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(app.getString(R.string.app_update_ready))
            .setContentText(app.getString(R.string.updates_ready_notification, version.version))
            .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).build()
        return runCatching { NotificationManagerCompat.from(app).notify(NOTIFICATION, notification) }.isSuccess
    }

    private fun open(url: String): Boolean = runCatching {
        val resumed = activity ?: return false
        resumed.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.isSuccess

    fun fixture(feed: String?, playBuild: String?, origin: String? = null) {
        if (BuildConfig.DEBUG) {
            debugFeed = feed
            debugPlay = playBuild
            debugOrigin = origin
        }
    }

    private fun untilDue(): Long = UpdatePolicy.untilDue(System.currentTimeMillis(), answeredAt)

    private fun schedule() {
        timer?.cancel()
        if (activity == null) return
        val delayMs = untilDue()
        if (delayMs == 0L) return
        timer = app.scope.launch {
            delay(delayMs)
            request(Check.IN_USE)
        }
    }

    private fun request(check: Check) {
        if (check == Check.MANUAL || (check == Check.PAGE && !pageState.value.answered)) {
            pageState.update { it.copy(checking = true, failed = false) }
        }
        if (check == Check.OPEN || check == Check.MANUAL || check !in checks) checks.addLast(check)
        if (checker?.isActive == true) return
        checker = app.scope.launch {
            while (checks.isNotEmpty()) {
                val origin = checks.removeFirst()
                if (origin != Check.IN_USE || untilDue() == 0L) {
                    receive(origin, updateResult { checkRelease() })
                }
            }
        }
    }

    private fun receive(origin: Check, answer: UpdateAnswer?) {
        val pageCheck = origin == Check.MANUAL || origin == Check.PAGE
        val pagePending = checks.any { it == Check.MANUAL || it == Check.PAGE }
        if (answer == null) {
            if (pageCheck) pageState.update { it.copy(checking = pagePending, failed = !pagePending) }
            return
        }
        answeredAt = System.currentTimeMillis()
        val release = answer.version
        val edit = preferences.edit().putLong("$answerKey.time", answeredAt)
        if (release == null) edit.remove("$answerKey.version")
        else edit.putString("$answerKey.version", Json.encodeToString(UpdateVersion.serializer(), release))
        edit.apply()
        pageState.update { it.copy(available = release, answered = true, checking = pagePending, failed = false) }
        if (promptState.value?.build != release?.build) promptState.value = null
        val offerable = if (apk == null) release != null else apkAnswered(release)
        if (!pageCheck && release != null && offerable && laterAllows(release, origin == Check.OPEN)) promptState.value = release
        schedule()
    }

    private fun apkAnswered(release: UpdateVersion?): Boolean {
        val downloader = apk ?: return false
        val stage = downloader.stage.value
        val artifact = release?.apk
        return when (UpdatePolicy.apkPlan(release?.build, artifact?.downloadable == true, stage?.release?.build ?: 0, stage.keep())) {
            ApkPlan.CLEAR -> {
                if (stage != null) downloader.discard()
                false
            }
            ApkPlan.OFFER -> true
            ApkPlan.HOLD -> false
            ApkPlan.DOWNLOAD -> {
                artifact?.let { downloader.schedule(it, anyNetwork = false) }
                false
            }
        }
    }

    private suspend fun checkRelease(): UpdateAnswer? {
        if (play != null) {
            val fixture = debugPlay
            if (fixture != null) return UpdateAnswer(fixture.toIntOrNull()?.takeIf { it > BuildConfig.VERSION_CODE }?.let { UpdateVersion(it.toString(), it) })
            return play.check(BuildConfig.VERSION_CODE)
        }
        val build = BuildConfig.VERSION_CODE
        val sdk = Build.VERSION.SDK_INT
        val feed = debugFeed
        val answer = if (feed == null) client.answer(build, sdk) else AppRelease.answer(feed, build, sdk, debugOrigin ?: AppRelease.APK_ORIGIN)
        return answer?.let { UpdateAnswer(it.release?.let { release -> UpdateVersion(release.version, release.build, release) }) }
    }

    private suspend fun <T> updateResult(action: suspend () -> T): T? = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    companion object {
        const val INSTALL_ACTION = "ai.impo.action.INSTALL_UPDATE"
        private const val CHANNEL = "app_updates"
        private const val NOTIFICATION = 7_301
        private const val NOTIFIED = "apk.notified"
        private const val PERMISSION_ASKED = "apk.permissionAskedAt"
    }
}
