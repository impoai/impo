package ai.impo.data

import ai.impo.client.ApiException
import ai.impo.client.FamilyCheckIn
import ai.impo.client.FamilyCheckInFix
import ai.impo.client.FamilyGeo
import ai.impo.client.FamilyLocationPoint
import ai.impo.client.FamilyLocationQueue
import ai.impo.client.ImpoClient
import ai.impo.client.reportFamilyLocations
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.Locale

/** What this phone lets the Family see (contracts/family-everyday.md, Map): its location permission and whether it is precise. */
internal enum class FamilyLocationAccess { Precise, Approximate, Off, NotAsked, LocationOff }

/** Read again whenever the app comes back: the person changes it in Settings. [asked] is whether the app asked before. */
internal fun familyLocationAccess(context: Context, asked: Boolean): FamilyLocationAccess {
    fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    val fine = granted(Manifest.permission.ACCESS_FINE_LOCATION); val coarse = granted(Manifest.permission.ACCESS_COARSE_LOCATION)
    val manager = context.getSystemService(LocationManager::class.java)
    return when {
        (fine || coarse) && manager != null && !androidx.core.location.LocationManagerCompat.isLocationEnabled(manager) -> FamilyLocationAccess.LocationOff
        fine -> FamilyLocationAccess.Precise
        coarse -> FamilyLocationAccess.Approximate
        asked -> FamilyLocationAccess.Off
        else -> FamilyLocationAccess.NotAsked
    }
}

internal fun familyLocationGranted(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

@SuppressLint("MissingPermission")
private fun requestFamilyFixes(context: Context, manager: LocationManager, intervalMillis: Long, listener: LocationListener): Boolean {
    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    if (!fine && !coarse) return false
    val providers = manager.allProviders.toSet()
    val wanted = when {
        Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in providers -> listOf(LocationManager.FUSED_PROVIDER)
        else -> listOfNotNull(LocationManager.GPS_PROVIDER.takeIf { fine && it in providers }, LocationManager.NETWORK_PROVIDER.takeIf { it in providers })
    }
    var started = false
    for (provider in wanted) {
        try {
            // Near ten metres, as iOS asks (kCLLocationAccuracyNearestTenMeters); approximate access stays coarse.
            if (Build.VERSION.SDK_INT >= 31) manager.requestLocationUpdates(provider,
                android.location.LocationRequest.Builder(intervalMillis).setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY).build(),
                ContextCompat.getMainExecutor(context), listener)
            else manager.requestLocationUpdates(provider, intervalMillis, 0f, listener, Looper.getMainLooper())
            started = true
        } catch (_: SecurityException) { } catch (_: IllegalArgumentException) { }
    }
    return started
}

private fun familyFixPoint(location: Location): FamilyLocationPoint? {
    if (!location.hasAccuracy()) return null
    val age = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000_000L
    if (age !in -5..120) return null
    return FamilyLocationPoint(latitude = location.latitude, longitude = location.longitude,
        accuracy = location.accuracy.toDouble(), at = Instant.ofEpochMilli(location.time))
}

internal class FamilyCheckIns(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("family_check_in", Context.MODE_PRIVATE)

    fun lastSent(key: String): Instant? = preferences.getLong(key, -1L).takeIf { it >= 0 }?.let(Instant::ofEpochMilli)

    fun sent(key: String, at: Instant = Instant.now()) { preferences.edit().putLong(key, at.toEpochMilli()).apply() }

    fun due(key: String, now: Instant = Instant.now()): Boolean = FamilyCheckIn.due(lastSent(key), now)

    companion object {
        fun key(baseUrl: String, accountId: String, familyId: String): String = "$baseUrl|$accountId|${familyId.lowercase(Locale.ROOT)}"
    }
}

internal class FamilyCheckInRunner(context: Context) {
    private val context = context.applicationContext
    private val manager = this.context.getSystemService(LocationManager::class.java)
    private val namer = FamilyPlaceNamer(this.context)
    val checkIns = FamilyCheckIns(this.context)

    suspend fun checkIn(client: ImpoClient, key: String): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!familyLocationGranted(context)) return@withContext false
        val fix = fix() ?: return@withContext false
        val place = try { namer.name(fix.latitude, fix.longitude) } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
        try {
            client.reportFamilyLocations(listOf(fix.copy(place = place, named = true)))
            checkIns.sent(key)
            true
        } catch (error: CancellationException) { throw error } catch (_: Exception) { false }
    }

    private suspend fun fix(): FamilyLocationPoint? {
        val manager = manager ?: return null
        val chosen = FamilyCheckInFix()
        val good = CompletableDeferred<Unit>()
        val listener = LocationListener { location -> familyFixPoint(location)?.let { if (chosen.offer(it)) good.complete(Unit) } }
        if (!requestFamilyFixes(context, manager, 1_000L, listener)) return null
        try { withTimeoutOrNull(FamilyCheckIn.WAIT_SECONDS * 1_000) { good.await() } }
        finally { manager.removeUpdates(listener) }
        return chosen.best
    }
}

internal class FamilyLocationReporter(context: Context) {
    private val context = context.applicationContext
    private val manager = this.context.getSystemService(LocationManager::class.java)
    private val namer = FamilyPlaceNamer(this.context)
    private val checkIns = FamilyCheckIns(this.context)
    private var sentKey: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = FamilyLocationQueue()
    /** The account client while reporting; null stops. */
    private var client: ImpoClient? = null
    /** The account and Family the queued points belong to; another one drops them. */
    private var key: String? = null
    private var listening = false
    private var sendJob: Job? = null
    private var naming = false
    /** The last point a place was found for; a point within 50 m of it takes the same place. */
    private var lastNamed: Triple<Double, Double, String>? = null
    private val listener = LocationListener { location -> receive(location) }

    fun use(client: ImpoClient?, key: String?, sentKey: String? = null) {
        if (key != this.key) {
            sendJob?.cancel()
            queue.reset()
            lastNamed = null
            this.key = key
        }
        this.client = client
        this.sentKey = sentKey
        if (client == null) {
            sendJob?.cancel()
            stopListening()
            return
        }
        startListening()
        flush()
    }

    fun close() { stopListening(); client = null; scope.cancel() }

    /** Every fix arrives, also standing still, so the queue can refresh the point every 5 minutes; foreground only. */
    private fun startListening() {
        val manager = manager ?: return
        if (!familyLocationGranted(context)) { stopListening(); return }
        if (listening) return
        listening = requestFamilyFixes(context, manager, 15_000L, listener)
    }

    private fun stopListening() {
        if (!listening) return
        manager?.removeUpdates(listener)
        listening = false
    }

    private fun receive(location: Location) {
        if (client == null) return
        val point = familyFixPoint(location) ?: return
        if (queue.offer(point)) nameThenFlush()
    }

    /** Names waiting points one at a time, oldest first, then sends what is ready. A place that cannot be found does not hold a point back. */
    private fun nameThenFlush() {
        if (naming) return
        val point = queue.unnamed ?: run { flush(); return }
        val last = lastNamed
        if (last != null && FamilyGeo.distance(last.first, last.second, point.latitude, point.longitude) < 50) {
            queue.name(point.id, last.third)
            nameThenFlush()
            return
        }
        naming = true
        val key = key
        scope.launch {
            val place = try { namer.name(point.latitude, point.longitude) } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
            naming = false
            if (key == this@FamilyLocationReporter.key) {
                if (place != null) lastNamed = Triple(point.latitude, point.longitude, place)
                queue.name(point.id, place)
            }
            nameThenFlush()
        }
    }

    /** Sends waiting points, oldest first, one request at a time. */
    private fun flush() {
        val client = client ?: return
        val points = queue.next
        if (sendJob != null || points.isEmpty()) return
        val key = key
        val sentKey = sentKey
        sendJob = scope.launch(start = CoroutineStart.LAZY) {
            var more = false
            try {
                client.reportFamilyLocations(points)
                sentKey?.let { checkIns.sent(it) }
                if (key == this@FamilyLocationReporter.key) { queue.sent(points); more = queue.next.isNotEmpty() }
            } catch (error: CancellationException) { throw error }
            catch (error: ApiException) {
                // The server refused these points (a clock far ahead, or sharing turned off on another device):
                // sending them again cannot succeed.
                if ((error.statusCode == 400 || error.statusCode == 409) && key == this@FamilyLocationReporter.key) queue.sent(points)
            } catch (_: Exception) { }
            finally { sendJob = null }
            if (more) flush()
        }
        sendJob?.start()
    }
}
