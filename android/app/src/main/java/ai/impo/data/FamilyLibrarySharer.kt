package ai.impo.data

import ai.impo.BuildConfig
import ai.impo.client.ApiException
import ai.impo.client.FamilyChosenPhotos
import ai.impo.client.FamilyChosenQueue
import ai.impo.client.FamilyLibraryPlan
import ai.impo.client.FamilyLibraryRules
import ai.impo.client.FamilyLibraryStatus
import ai.impo.client.FamilyLibraryUpload
import ai.impo.client.FamilyPhotoLibraryId
import ai.impo.client.FamilyPhotoSharing
import ai.impo.client.ImpoClient
import ai.impo.client.addFamilyLibraryPhotos
import ai.impo.client.myFamilyLibrary
import ai.impo.client.removeFamilyLibraryPhotos
import ai.impo.photos.PhotoAccess
import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * Keeps the Family's copy of this person's photos current (contracts/family-everyday.md, Shared photos; the iOS
 * FamilyLibrarySharer), from this phone's library only ([FamilyPhotoLibraryId]):
 * - chosen photos: uploads the photos the person picked and has not shared yet (a queue kept per account and Family),
 *   at once and on any network. It never compares them with the library: a new photo is not added, and a deleted one
 *   stays shared until the person removes it.
 * - a range: while Impo is open, compares the photos taken since the chosen start (all of them for "All photos") with
 *   what it shared, removes what is gone, and uploads the rest newest first, over Wi-Fi (an unmetered network).
 * Each upload is a 640 px JPEG with no metadata, then the photo's row with its time, coordinates and place. Photos only:
 * MediaStore's images, never videos or screenshots; trashed and pending items and `.nomedia` folders, Android's hidden
 * photos, are not in MediaStore's image list. The asset id is the MediaStore content URI, as the photo index names a
 * photo. Only the impo.ai build on Android 10 or later reads the photo library ([available]). Coordinates and asset ids
 * are never logged.
 */
internal class FamilyLibrarySharer(context: Context) {
    data class State(
        val status: FamilyLibraryStatus = FamilyLibraryStatus.Idle,
        /** Impo sees only the photos the person selected (Android 14 and later): only those are shared. */
        val limited: Boolean = false,
        /** Chosen photos Impo cannot read now (outside a limited access): they wait in the queue until allowed. */
        val unreadable: Int = 0,
    )

    /** A photo of this phone's library, by its MediaStore content URI. */
    data class LocalPhoto(val id: String, val taken: Instant?)

    companion object {
        /**
         * The Google Play build declares no photo permission (src/play/AndroidManifest.xml: Play allows a chat app only
         * the Photo Picker), and MediaStore's photo reads here need Android 10.
         */
        val available: Boolean get() = BuildConfig.DISTRIBUTION == "apk" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        private const val PREFERENCES = "family_library"
        private const val LIBRARY_ID = "libraryId"

        fun queue(context: Context): FamilyChosenQueue {
            val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            return FamilyChosenQueue(object : FamilyChosenQueue.Store {
                override fun read(name: String) = preferences.getString(name, null)
                override fun write(name: String, value: String?) { preferences.edit().apply { if (value == null) remove(name) else putString(name, value) }.apply() }
                override fun names(): Collection<String> = preferences.all.keys
            })
        }

        /** Signing out or deleting the account removes its queues of chosen photos (the photos stay on the phone). */
        fun forget(context: Context, account: String) = queue(context).forget(account)

        /**
         * This phone's library id: derived from ANDROID_ID (FamilyPhotoLibraryId says why), so a reinstall keeps it. A
         * phone that gives no ANDROID_ID keeps a random one in the app's preferences instead, which a reinstall loses.
         */
        @SuppressLint("HardwareIds")
        fun libraryId(context: Context): String {
            val derived = FamilyPhotoLibraryId.of(runCatching { Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) }.getOrNull())
            if (derived != null) return derived
            val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            return preferences.getString(LIBRARY_ID, null) ?: UUID.randomUUID().toString().also { preferences.edit().putString(LIBRARY_ID, it).apply() }
        }

        private val images: Uri get() = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        private val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.VOLUME_NAME)

        /** A photo's capture time: when it was taken, else when it was added (as PhotoAssets reads it). */
        private fun taken(takenMs: Long, addedSeconds: Long): Instant? =
            takenMs.takeIf { it > 0 }?.let(Instant::ofEpochMilli) ?: addedSeconds.takeIf { it > 0 }?.let(Instant::ofEpochSecond)

        /** Photos taken since [start] (every photo when null), images only, no screenshots. A photo without a time is never after a start. */
        suspend fun photos(context: Context, start: Instant?): List<LocalPhoto> = withContext(Dispatchers.IO) {
            val found = ArrayList<LocalPhoto>()
            context.contentResolver.query(images, columns, null, null, "${MediaStore.MediaColumns.DATE_TAKEN} DESC")?.use { c ->
                while (c.moveToNext()) {
                    val time = taken(c.getLong(1), c.getLong(2))
                    if (start != null && (time == null || time.isBefore(start))) continue
                    if (FamilyLibraryRules.isScreenshot(c.getString(3), c.getString(4))) continue
                    val volume = c.getString(5) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
                    found += LocalPhoto(ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(volume), c.getLong(0)).toString(), time)
                }
            }
            found
        }

        /** The photos of these asset ids Impo may read now, by id: images only (and no screenshots, when [photosOnly]). */
        suspend fun readable(context: Context, ids: List<String>, photosOnly: Boolean = false): Map<String, LocalPhoto> = withContext(Dispatchers.IO) {
            ids.distinct().mapNotNull { id ->
                val uri = Uri.parse(id)
                if (uri.authority != MediaStore.AUTHORITY || "images" !in uri.pathSegments) return@mapNotNull null
                runCatching {
                    context.contentResolver.query(uri, columns, null, null, null)?.use { c ->
                        if (!c.moveToFirst() || (photosOnly && FamilyLibraryRules.isScreenshot(c.getString(3), c.getString(4)))) null
                        else LocalPhoto(id, taken(c.getLong(1), c.getLong(2)))
                    }
                }.getOrNull()
            }.associateBy { it.id }
        }

        /**
         * The photo upright at most 640 px per side, as a JPEG with no EXIF, GPS or other metadata, at most 1 MiB.
         * ImageDecoder applies the EXIF orientation while decoding, so the pixels are upright; Bitmap.compress writes
         * only the image, never the original's metadata. Null when the photo cannot be read now.
         */
        suspend fun thumbnail(context: Context, id: String): Triple<ByteArray, Int, Int>? = withContext(Dispatchers.IO) {
            ImageEncoder.preview(ImageDecoder.createSource(context.contentResolver, Uri.parse(id)))?.let { Triple(it.bytes, it.width, it.height) }
        }

        /**
         * Where the photo was taken, from its EXIF: MediaStore hides the location unless the app holds
         * ACCESS_MEDIA_LOCATION and asks for the original. Null without either.
         */
        suspend fun coordinates(context: Context, id: String): Pair<Double, Double>? = withContext(Dispatchers.IO) {
            // Family photo sharing requires Android 10. Android 9 has no original-media location API.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext null
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED) return@withContext null
            runCatching {
                context.contentResolver.openFileDescriptor(MediaStore.setRequireOriginal(Uri.parse(id)), "r")?.use { file ->
                    val exif = ExifInterface(file.fileDescriptor)
                    FamilyLibraryRules.exifCoordinates(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE), exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE_REF),
                        exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE), exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF))
                }
            }.getOrNull()
        }

    }

    private val context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val namer = FamilyPlaceNamer(this.context)
    private val chosen = queue(this.context)
    private val mutable = MutableStateFlow(State())
    val state: StateFlow<State> = mutable.asStateFlow()

    /** The client pinned to the Family (`Impo-Owner`) while sharing and Impo is in the foreground; null stops. */
    private var client: ImpoClient? = null
    /** The account (server and person) and the Family this work is for; another one stops it. */
    private var account: String? = null
    private var family: String? = null
    private val key: String? get() = family?.let { "$account|$it" }
    private var job: Job? = null
    private var again = false
    /** The range of the last pass: only a range follows library changes. */
    private var followsLibrary = false
    /** Places by cell of about 100 m; null when the phone found none. */
    private val places = HashMap<String, String?>()
    private var observer: ContentObserver? = null
    private var network: ConnectivityManager.NetworkCallback? = null
    private var settle: Job? = null

    /** Follows the app: a client while the person shares and Impo is in the foreground, or null to stop. */
    fun use(client: ImpoClient?, account: String?, family: String?) {
        if (account != this.account || family != this.family) {
            job?.cancel(); job = null; again = false; places.clear()
            this.account = account; this.family = family
            mutable.value = State()
        }
        this.client = client
        if (client == null || family == null) { job?.cancel(); job = null; stopWatching(); return }
        watch()
        sync()
    }

    /** Runs one pass, or one more after the running one. */
    fun sync() {
        if (client == null) return
        if (job != null) { again = true; return }
        val key = key
        lateinit var started: Job
        started = scope.launch(start = CoroutineStart.LAZY) {
            // A pass that was stopped (another account or Family, or the app left the foreground) leaves the next one alone.
            try { pass(key) } finally {
                if (job === started) {
                    job = null
                    if (again && client != null) { again = false; sync() }
                }
            }
        }
        job = started
        started.start()
    }

    /**
     * The person picked photos while sharing chosen photos: the photos newly picked are queued (before anything is sent,
     * so a stopped app keeps them), and with [replace] ("Choose again") shared ones no longer picked are removed; then
     * the queue uploads. Android's picker cannot open with the shared photos selected, so "Add photos" only adds.
     */
    suspend fun choose(picked: List<String>, replace: Boolean, client: ImpoClient, account: String, family: String, mayShare: () -> Boolean) {
        if (!mayShare()) return
        val library = libraryId(context)
        val mine = client.myFamilyLibrary(library)
        if (!mayShare()) return
        val queued = chosen.read(account, family)
        val change = if (replace) FamilyChosenPhotos.apply(picked, mine.assetIds, queued) else FamilyChosenPhotos.add(picked, mine.assetIds, queued)
        chosen.write(change.queue, account, family)
        for (part in change.remove.chunked(FamilyLibraryRules.REMOVALS)) {
            if (!mayShare()) return
            client.removeFamilyLibraryPhotos(part, library)
        }
        if (mayShare() && account == this.account && family == this.family) sync()
    }

    /** Before chosen photos turn on: the picked photos wait in the queue; a failed switch empties it again. */
    fun queueFirst(picked: List<String>, account: String, family: String) = chosen.write(picked, account, family)

    private fun status(value: FamilyLibraryStatus) = mutable.update { it.copy(status = value) }

    private suspend fun pass(key: String?) {
        val access = PhotoAccess.of(context)
        if (!access.canRead) { status(FamilyLibraryStatus.NeedsAccess); return }
        mutable.update { it.copy(limited = access == PhotoAccess.Limited) }
        val client = client ?: return
        val account = account ?: return; val family = family ?: return
        val library = libraryId(context)
        try {
            val mine = client.myFamilyLibrary(library)
            if (key != this.key) return
            followsLibrary = mine.range.followsLibrary
            if (mine.range == FamilyPhotoSharing.Off) { status(FamilyLibraryStatus.Idle); return }
            var shared = mine.assetIds.size
            val add: List<LocalPhoto>
            if (mine.range == FamilyPhotoSharing.Chosen) add = chosenToUpload(mine.assetIds, account, family, full = access == PhotoAccess.Full)
            else {
                mutable.update { it.copy(unreadable = 0) }
                // Only "All photos" shares without a start; a missing start never widens a narrower choice.
                if (mine.range != FamilyPhotoSharing.All && mine.from == null) { status(FamilyLibraryStatus.Failed); return }
                val local = photos(context, mine.from)
                val byId = local.associateBy { it.id }
                val plan = FamilyLibraryPlan.plan(local.map { FamilyLibraryPlan.Asset(it.id, it.taken) }, mine.assetIds)
                for (part in plan.remove.chunked(FamilyLibraryRules.REMOVALS)) {
                    shared -= client.removeFamilyLibraryPhotos(part, library)
                    if (key != this.key) return
                }
                add = plan.add.mapNotNull { byId[it.id] }
            }
            // The person picked chosen photos just now and waits for them: any network. A range goes over Wi-Fi.
            val anyNetwork = mine.range == FamilyPhotoSharing.Chosen
            var done = 0
            val ready = ArrayList<FamilyLibraryUpload>()
            suspend fun store() {
                if (ready.isEmpty()) return
                shared += client.addFamilyLibraryPhotos(ready.toList(), library)
                if (anyNetwork) chosen.remove(ready.map { it.assetId }, account, family)
                done += ready.size; ready.clear()
            }
            if (add.isNotEmpty()) status(FamilyLibraryStatus.Working(0, add.size))
            for (photo in add) {
                coroutineContext.ensureActive()
                if (key != this.key) return
                if (!anyNetwork && metered()) {
                    // Rows of thumbnails already uploaded go now; the rest waits for Wi-Fi.
                    store()
                    if (key == this.key) status(FamilyLibraryStatus.WaitingForWiFi)
                    return
                }
                // A photo that cannot be read now (moved, or a cloud original) is tried again next time.
                val thumbnail = thumbnail(context, photo.id)
                if (thumbnail == null) { done++; continue }
                val thumbnailId = UUID.randomUUID().toString()
                client.uploadAttachment(thumbnailId, "photo.jpg", "image/jpeg", thumbnail.first, purpose = "familyPhoto")
                val point = coordinates(context, photo.id)
                ready += FamilyLibraryUpload(assetId = photo.id, thumbnailId = thumbnailId, thumbnailWidth = thumbnail.second, thumbnailHeight = thumbnail.third,
                    takenAt = photo.taken, latitude = point?.first, longitude = point?.second, place = name(point))
                if (ready.size == FamilyLibraryRules.BATCH) {
                    store()
                    if (key != this.key) return
                    status(FamilyLibraryStatus.Working(done, add.size))
                }
            }
            store()
            if (key == this.key) status(FamilyLibraryStatus.Shared(maxOf(0, shared)))
        } catch (error: CancellationException) { throw error }
        catch (error: ApiException) {
            // 409: sharing was turned off on another device; nothing to do until it is on again.
            if (key == this.key) status(if (error.statusCode == 409) FamilyLibraryStatus.Idle else FamilyLibraryStatus.Failed)
        } catch (_: Exception) { if (key == this.key) status(FamilyLibraryStatus.Failed) }
    }

    /**
     * The queued chosen photos to upload, in the order picked. Those shared already leave the queue; a photo MediaStore
     * does not have is dropped with full access (deleted) and waits with limited access (perhaps outside it).
     */
    private suspend fun chosenToUpload(shared: Set<String>, account: String, family: String, full: Boolean): List<LocalPhoto> {
        val pending = FamilyChosenPhotos.pending(chosen.read(account, family), shared)
        chosen.remove(pending.done, account, family)
        val found = readable(context, pending.upload)
        val missing = pending.upload.filter { it !in found }
        if (full) { chosen.remove(missing, account, family); mutable.update { it.copy(unreadable = 0) } } else mutable.update { it.copy(unreadable = missing.size) }
        return pending.upload.mapNotNull { found[it] }
    }

    /** A metered network (mobile data, a hotspot): a range waits for Wi-Fi, as iOS waits on an expensive network. */
    private fun metered(): Boolean = context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true

    /** The place a photo was taken, named on the phone once per cell of about 100 m (FamilyPlaceNamer, as for location reports). */
    private suspend fun name(point: Pair<Double, Double>?): String? {
        val (latitude, longitude) = point ?: return null
        val cell = FamilyLibraryRules.placeCell(latitude, longitude)
        if (cell in places) return places[cell]
        val place = try { namer.name(latitude, longitude) } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
        places[cell] = place
        return place
    }

    /**
     * While in use: a new photo, a deletion or an edit lets a range compare again once the library settles, and chosen
     * photos look again only when the access may have grown; Wi-Fi coming back continues a range that waited for it.
     */
    private fun watch() {
        if (observer == null) {
            val watcher = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    settle?.cancel()
                    settle = scope.launch { delay(5_000); if (followsLibrary || mutable.value.unreadable > 0) sync() }
                }
            }
            if (runCatching { context.contentResolver.registerContentObserver(images, true, watcher) }.isSuccess) observer = watcher
        }
        if (network == null) {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
                        scope.launch { if (mutable.value.status == FamilyLibraryStatus.WaitingForWiFi) sync() }
                }
            }
            val manager = context.getSystemService(ConnectivityManager::class.java)
            if (manager != null && runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess) network = callback
        }
    }

    private fun stopWatching() {
        settle?.cancel(); settle = null
        observer?.let { runCatching { context.contentResolver.unregisterContentObserver(it) } }; observer = null
        network?.let { callback -> runCatching { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) } }; network = null
    }
}
