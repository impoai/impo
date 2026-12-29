package ai.impo.data

import ai.impo.client.Family
import ai.impo.client.FamilyGeo
import ai.impo.client.FamilyLibraryPage
import ai.impo.client.FamilyLibraryPhoto
import ai.impo.client.FamilyMemberLocation
import ai.impo.client.FamilyTrail
import ai.impo.client.FamilyTrailLink
import ai.impo.client.GroupCoordinate
import ai.impo.client.GroupLocationControl
import ai.impo.client.ImpoClient
import ai.impo.client.setFixedGroupLocation
import ai.impo.client.familyLibrary
import ai.impo.client.familyLocations
import ai.impo.client.familyTrail
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.location.Address
import android.location.Geocoder
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.coroutines.resume

/**
 * What the Family's places screens read (contracts/family-everyday.md, Map and Shared photos): the server for the
 * signed-in account, or a fixture for hand checks. [scope] names the account, context and Family the answers belong
 * to; a screen that sees a new scope starts again.
 */
internal interface FamilyPlacesSource {
    val scope: String
    suspend fun locations(): List<FamilyMemberLocation>
    suspend fun setFixedLocation(point: GroupCoordinate): GroupLocationControl
    suspend fun trail(link: FamilyTrailLink): FamilyTrail
    suspend fun library(): FamilyLibraryPage
    suspend fun libraryPhotos(ids: List<String>): List<FamilyLibraryPhoto>
    /** A Family photo's thumbnail (`GET /files/upload_<id>`), with the viewer's own access. */
    suspend fun file(fileId: String): ByteArray
}

/** The server, on a client pinned to the open Family (`Impo-Owner`); in Personal, the person's Family. */
internal class ServerFamilyPlaces(override val scope: String, private val client: ImpoClient, private val files: File? = null) : FamilyPlacesSource {
    override suspend fun locations() = client.familyLocations()
    override suspend fun setFixedLocation(point: GroupCoordinate) = client.setFixedGroupLocation(point)
    override suspend fun trail(link: FamilyTrailLink) = client.familyTrail(link)
    override suspend fun library() = client.familyLibrary()
    override suspend fun libraryPhotos(ids: List<String>) = client.familyLibrary(ids)
    override suspend fun file(fileId: String) = DownloadedFiles.bytes(files, fileId) { client.familyFile(fileId) }
}

internal object FamilyPlaces {
    /** Hand checks only (a debug entry sets it): answers in place of the server. */
    @Volatile var fixture: FamilyPlacesSource? = null

    /**
     * The places of the open Family for reply cards, which have no view model of their own. The signed-in app keeps
     * it current ([ai.impo.ui.FamilyLocationReporting]); null while signed out or in no Family.
     */
    val current = MutableStateFlow<FamilyPlacesSource?>(null)

    /** The source for this account and Family, or null without both. */
    fun source(auth: AuthController, account: Account?, family: Family?, downloads: DownloadedFiles? = null): FamilyPlacesSource? {
        fixture?.let { return it }
        if (account == null || family == null) return null
        val owner = account.context?.ownerId ?: family.id
        val client = runCatching { ApiTransport.client(account.baseUrl, auth.tokenProvider(account), owner = owner) }.getOrNull() ?: return null
        return ServerFamilyPlaces("${account.contextScope}|$owner", client, downloads?.folder(account, owner))
    }

    /** Thumbnails read this run, decoded no larger than asked; the bytes they take, at most 32 MB. */
    private val thumbnails = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun clearThumbnails() = thumbnails.evictAll()

    /** A Family thumbnail decoded to at most [maximumPixels] on its longer side, from memory when read before. */
    suspend fun thumbnail(source: FamilyPlacesSource, fileId: String, maximumPixels: Int): Bitmap {
        val key = "${source.scope}|$fileId|$maximumPixels"
        thumbnails.get(key)?.let { return it }
        val bytes = source.file(fileId)
        val bitmap = withContext(Dispatchers.Default) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                val ratio = minOf(1.0, maximumPixels.toDouble() / maxOf(info.size.width, info.size.height))
                decoder.setTargetSize(maxOf(1, (info.size.width * ratio).toInt()), maxOf(1, (info.size.height * ratio).toInt()))
            }
        }
        thumbnails.put(key, bitmap)
        return bitmap
    }
}

/**
 * Names places on this phone (reverse geocoding, in the phone's language), one at a time. "National Stadium,
 * Chaoyang" or "Anding Road, Chaoyang": the named place or the street, then the district or city; the first address
 * line only when neither is known. Null when the phone has no geocoder or finds nothing.
 */
internal class FamilyPlaceNamer(context: Context) {
    private val geocoder = if (Geocoder.isPresent()) Geocoder(context.applicationContext, Locale.getDefault()) else null

    suspend fun name(latitude: Double, longitude: Double): String? {
        val geocoder = geocoder ?: return null
        val address = runCatching {
            if (Build.VERSION.SDK_INT >= 33) suspendCancellableCoroutine<Address?> { done ->
                geocoder.getFromLocation(latitude, longitude, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) { if (done.isActive) done.resume(addresses.firstOrNull()) }
                    override fun onError(errorMessage: String?) { if (done.isActive) done.resume(null) }
                })
            } else withContext(Dispatchers.IO) { @Suppress("DEPRECATION") geocoder.getFromLocation(latitude, longitude, 1)?.firstOrNull() }
        }.getOrNull() ?: return null
        return placeName(address)
    }

    companion object {
        fun placeName(address: Address): String? = ai.impo.client.FamilyPlaceName.of(address.featureName, address.subThoroughfare,
            address.thoroughfare, address.subLocality ?: address.locality ?: address.subAdminArea, address.getAddressLine(0))
    }
}

/** Place names for points the reporting phone could not name; a point within 50 m of one already named reuses its name. */
internal class FamilyPlaceNames(private val namer: FamilyPlaceNamer) {
    val names = MutableStateFlow<Map<String, String>>(emptyMap())
    private val named = mutableListOf<Triple<Double, Double, String>>()
    private val tried = mutableSetOf<String>()

    companion object { fun key(latitude: Double, longitude: Double) = "$latitude,$longitude" }

    /** Names each point once, oldest wish first; call from one coroutine. */
    suspend fun want(points: List<Pair<Double, Double>>) {
        for ((latitude, longitude) in points) {
            val key = key(latitude, longitude)
            if (key in names.value || !tried.add(key)) continue
            val near = named.firstOrNull { FamilyGeo.distance(it.first, it.second, latitude, longitude) < 50 }
            val name = near?.third ?: namer.name(latitude, longitude)?.also { named += Triple(latitude, longitude, it) }
            if (name != null) names.value = names.value + (key to name)
        }
    }
}
