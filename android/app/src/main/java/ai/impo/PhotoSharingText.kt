package ai.impo

import ai.impo.client.FamilyLibraryStatus
import ai.impo.client.FamilyPhotoSharing
import ai.impo.client.PhotoLife
import ai.impo.client.PhotoLifeStatement
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal object FamilyPhotoSharingText {
    val INTRO_CHOSEN get() = appString(R.string.group_photo_chosen_intro)

    val access get() = appString(R.string.group_photo_access_automatic)

    fun chosenLine(status: FamilyLibraryStatus): String? = (status as? FamilyLibraryStatus.Shared)?.count
        ?.let { appQuantity(R.plurals.group_photo_shared_count, it, it) }

    fun automaticAction(range: FamilyPhotoSharing): String = appString(when (range) {
        FamilyPhotoSharing.Year -> R.string.group_photo_share_year
        FamilyPhotoSharing.All -> R.string.group_photo_share_all
        else -> R.string.group_photo_share_recent
    })

    fun automaticWarning(range: FamilyPhotoSharing, family: String): String = appString(when (range) {
        FamilyPhotoSharing.Year -> R.string.group_photo_share_year_warning
        FamilyPhotoSharing.All -> R.string.group_photo_share_all_warning
        else -> R.string.group_photo_share_recent_warning
    }, family)

    fun rangeDetail(range: FamilyPhotoSharing): String = appString(when (range) {
        FamilyPhotoSharing.Year -> R.string.group_photo_range_year
        FamilyPhotoSharing.All -> R.string.group_photo_range_all
        FamilyPhotoSharing.Chosen, FamilyPhotoSharing.Off -> R.string.group_photo_range_chosen
        FamilyPhotoSharing.Recent -> R.string.group_photo_range_recent
    })

    fun statusLine(status: FamilyLibraryStatus, limited: Boolean, chosen: Boolean): String? {
        val message = when (status) {
            FamilyLibraryStatus.Idle, FamilyLibraryStatus.NeedsAccess -> return null
            is FamilyLibraryStatus.Working -> appString(R.string.group_photo_working, status.done, status.total)
            FamilyLibraryStatus.WaitingForWiFi -> return appString(R.string.group_photo_wait_for_wifi)
            is FamilyLibraryStatus.Shared -> if (chosen) return null else appQuantity(R.plurals.group_photo_shared_count, status.count, status.count)
            FamilyLibraryStatus.Failed -> return appString(R.string.group_photo_upload_failed)
        }
        return if (limited && !chosen) appString(R.string.group_photo_status_limited, message) else message
    }

    fun unreadable(count: Int) = appQuantity(R.plurals.group_photo_unreadable, count, count)

    fun skipped(picked: Int, kept: Int): String? {
        val skipped = picked - kept
        return skipped.takeIf { it > 0 }?.let { appQuantity(R.plurals.group_photo_skipped, it, it) }
    }

    fun stopMessage(family: String) = appString(R.string.group_photo_stop_message, family)

    fun elsewhere(range: FamilyPhotoSharing, apk: Boolean): String = appString(when (range) {
        FamilyPhotoSharing.Off -> if (apk) R.string.group_photo_elsewhere_apk else R.string.group_photo_elsewhere_play
        FamilyPhotoSharing.Chosen -> R.string.group_photo_elsewhere_chosen
        FamilyPhotoSharing.Recent -> R.string.group_photo_elsewhere_recent
        FamilyPhotoSharing.Year -> R.string.group_photo_elsewhere_year
        FamilyPhotoSharing.All -> R.string.group_photo_elsewhere_all
    })
}

internal data class PhotoLifeLine(val text: String, val evidence: List<String>)
internal data class PhotoLifeSection(val key: String, val title: String, val statements: List<PhotoLifeLine>)
internal data class PhotoLifeShown(
    val empty: Boolean,
    val summary: PhotoLifeLine?,
    val sections: List<PhotoLifeSection>,
    val state: String?,
    val sources: List<String>,
) {
    val count get() = sections.sumOf { it.statements.size }
}

internal object PhotoLifeText {
    val fields: List<Pair<String, String>> get() = listOf(
        "home" to appString(R.string.common_home),
        "places" to appString(R.string.photo_profile_places),
        "travel" to appString(R.string.photo_profile_travel),
        "interests" to appString(R.string.photo_profile_interests),
        "food" to appString(R.string.photo_profile_food),
        "routines" to appString(R.string.photo_profile_routines),
        "pets" to appString(R.string.photo_profile_pets),
        "social" to appString(R.string.photo_profile_company),
        "recent" to appString(R.string.photo_profile_recent),
    )

    fun shown(view: PhotoLife, zone: ZoneId = ZoneId.systemDefault()): PhotoLifeShown {
        fun line(value: PhotoLifeStatement) = PhotoLifeLine(value.text, value.evidence.mapNotNull { view.evidence[it.source]?.get(it.item)?.text })
        val sections = fields.mapNotNull { (key, title) ->
            view.profile.fields[key]?.takeIf { it.isNotEmpty() }?.let { PhotoLifeSection(key, title, it.map(::line)) }
        }
        val open = view.sources.filter { it.isOpen }
        val hasProfile = view.profile.summary != null || sections.isNotEmpty()
        val state = when {
            view.profile.status in setOf("pending", "running") -> appString(if (hasProfile) R.string.photo_profile_updating else R.string.photo_profile_writing)
            view.profile.status == "failed" -> appString(if (hasProfile) R.string.photo_profile_update_failed else R.string.photo_profile_create_failed)
            view.profile.stale -> appString(R.string.photo_profile_outdated)
            view.profile.hidden > 0 -> appQuantity(R.plurals.photo_remaining_statements, view.profile.hidden, view.profile.hidden)
            else -> null
        }
        val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(interfaceLocale()).withZone(zone)
        val sourceLines = open.mapIndexed { index, source ->
            buildList {
                add(if (open.size > 1) appString(R.string.photo_profile_iphone_number, index + 1) else appString(R.string.photo_profile_your_iphone))
                val coverage = source.coverage
                if (coverage == null) add(appString(R.string.photo_profile_no_photos_sent))
                else {
                    add(appQuantity(R.plurals.photo_profile_indexed, coverage.indexed, interfaceInteger(coverage.indexed)))
                    if (coverage.scope == "recent") add(appString(R.string.photo_text_recent_photos_only))
                    if (coverage.scope == "chosen") add(appString(R.string.photo_text_only_the_photos_you_chose))
                    if (coverage.access == "limited") add(appString(R.string.photo_text_only_the_photos_you_selected))
                    if (!coverage.complete) add(appString(R.string.photo_profile_index_incomplete))
                }
                val synced = source.syncedAt?.let { runCatching { date.format(Instant.parse(it)) }.getOrNull() }
                add(if (synced == null) appString(R.string.photo_profile_not_synced) else appString(R.string.photo_profile_synced_on, synced))
            }.joinToString(" · ")
        }
        return PhotoLifeShown(open.isEmpty(), view.profile.summary?.let(::line), sections, state, sourceLines)
    }
}
